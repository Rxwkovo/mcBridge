use std::{
    sync::{Arc, Mutex},
    time::Duration,
};

use anyhow::{Result, anyhow, bail};
use futures_util::future::BoxFuture;
use serde_json::{Value, json};

use crate::{agent::Runtime, bridge::Bridge};

mod vm;

use vm::{Run, RunControl, Stop};

pub struct HostError {
    pub code: String,
    pub message: String,
    pub data: Option<Value>,
}

pub type Invoke =
    Arc<dyn Fn(String, Value) -> BoxFuture<'static, Result<Value, HostError>> + Send + Sync>;

pub struct ScriptHost {
    bridge: Bridge,
    runtime: Option<Arc<Runtime>>,
    helpers: Arc<Vec<String>>,
    invoke: Invoke,
    active: Mutex<Option<Active>>,
}

struct Active {
    owner: u64,
    control: Arc<RunControl>,
}

/// Keep the body reservation until the worker and cleanup are finished, even if
/// the MCP client drops the future waiting for the result.
struct ScriptSlot(Arc<ScriptHost>);

impl Drop for ScriptSlot {
    fn drop(&mut self) {
        self.0.active.lock().unwrap().take();
    }
}

struct CancelOnDrop(Arc<RunControl>);

impl Drop for CancelOnDrop {
    fn drop(&mut self) {
        self.0.stop(Stop::Cancelled);
    }
}

impl ScriptHost {
    pub fn new(
        bridge: Bridge,
        runtime: Option<Arc<Runtime>>,
        helpers: Vec<String>,
        invoke: Invoke,
    ) -> Self {
        Self {
            bridge,
            runtime,
            helpers: Arc::new(helpers),
            invoke,
            active: Mutex::new(None),
        }
    }

    pub fn cancel_owner(&self, owner: u64) {
        if let Some(active) = self.active.lock().unwrap().as_ref()
            && active.owner == owner
        {
            active.control.stop(Stop::Cancelled);
        }
    }

    async fn run(self: &Arc<Self>, owner: u64, code: String, args: &Value) -> Result<Run> {
        let timeout = Duration::from_secs_f64(
            args["timeoutSeconds"]
                .as_f64()
                .unwrap_or(60.0)
                .clamp(1.0, 300.0),
        );
        let controls = Arc::new(RunControl::new(timeout));
        let body = {
            let mut active = self.active.lock().unwrap();
            if let Some(active) = active.as_ref() {
                if active.owner == owner {
                    bail!("a script of this session is still running; wait for it to finish");
                }
                bail!("another MCP session is running a script; wait for it to finish");
            }
            let body = self
                .runtime
                .as_ref()
                .map(|runtime| runtime.jobs.hold("A script", owner))
                .transpose()?;
            *active = Some(Active {
                owner,
                control: controls.clone(),
            });
            body
        };
        let _cancel = CancelOnDrop(controls.clone());
        let slot = ScriptSlot(self.clone());
        let script_args = args["args"].clone();
        let worker = tokio::spawn(async move {
            let _body = body;
            let helpers = slot.0.helpers.clone();
            let invoke = slot.0.invoke.clone();
            let run = tokio::task::spawn_blocking(move || {
                vm::run(&code, script_args, &helpers, invoke, controls)
            })
            .await;
            if run.as_ref().is_err() || run.as_ref().is_ok_and(|run| run.failed() && run.calls > 0)
            {
                for method in ["control.stop", "nav.stop", "interact.stopBreaking"] {
                    let _ = slot.0.bridge.call(method, json!({})).await;
                }
            }
            run
        });
        Ok(worker.await??)
    }

    pub async fn tool(
        self: &Arc<Self>,
        owner: u64,
        tool: &str,
        args: &Value,
    ) -> Result<(String, bool)> {
        if tool == "run_script" {
            let run = self
                .run(owner, string(args, "code")?.to_owned(), args)
                .await?;
            return Ok((run.format("script"), run.failed()));
        }
        let runtime = self
            .runtime
            .as_ref()
            .ok_or_else(|| anyhow!("skills need the agent runtime (MCPFABRIC_AGENT)"))?;
        let name = args["name"].as_str().unwrap_or_default();
        if tool == "save_skill" {
            let code = string(args, "code")?.to_owned();
            let (code, error) = tokio::task::spawn_blocking(move || {
                let error = vm::compile(&code).err();
                (code, error)
            })
            .await?;
            if let Some(error) = error {
                let mut text = format!("not saved: {}: {}", error.name, error.message);
                if let Some(stack) = error.stack {
                    text.push_str("\n  ");
                    text.push_str(stack.trim());
                }
                return Ok((text, true));
            }
            let world = runtime.world().await?;
            let description = string(args, "description")?;
            let created =
                runtime.store(|store| store.skill_save(&world, name, description, &code))?;
            let outcome = if created { "saved" } else { "replaced" };
            return Ok((
                format!(
                    "{outcome} skill {name} ({} chars)",
                    code.encode_utf16().count()
                ),
                false,
            ));
        }

        let world = runtime.world().await?;
        match tool {
            "list_skills" if name.is_empty() => {
                let skills = runtime.store(|store| store.skill_list(&world))?;
                if skills.is_empty() {
                    return Ok((
                        "no skills yet; keep a program that worked with save_skill".into(),
                        false,
                    ));
                }
                let mut lines = vec![format!("# skills · {}", skills.len())];
                lines.extend(skills.iter().map(format_skill));
                Ok((lines.join("\n"), false))
            }
            "list_skills" => {
                let skill = runtime.store(|store| store.skill_get(&world, name))?;
                Ok(match skill {
                    Some(skill) => (
                        format!("{}\n---\n{}", format_skill(&skill), string(&skill, "code")?),
                        false,
                    ),
                    None => (format!("no skill {name}"), true),
                })
            }
            "run_skill" => {
                let skill = runtime.store(|store| store.skill_get(&world, name))?;
                let Some(skill) = skill else {
                    return Ok((
                        format!("no skill {name}; list_skills shows the saved ones"),
                        true,
                    ));
                };
                let run = self
                    .run(owner, string(&skill, "code")?.to_owned(), args)
                    .await?;
                runtime.store(|store| store.skill_record_run(&world, name, !run.failed()))?;
                Ok((run.format(&format!("skill {name}")), run.failed()))
            }
            "delete_skill" => {
                let deleted = runtime.store(|store| store.skill_delete(&world, name))?;
                Ok(if deleted {
                    (format!("deleted skill {name}"), false)
                } else {
                    (format!("no skill {name}"), true)
                })
            }
            _ => bail!("unknown script tool {tool}"),
        }
    }
}

fn string<'a>(args: &'a Value, key: &str) -> Result<&'a str> {
    args[key]
        .as_str()
        .ok_or_else(|| anyhow!("{key} is required"))
}

fn format_skill(skill: &Value) -> String {
    let name = skill["name"].as_str().unwrap_or_default();
    let description = skill["description"]
        .as_str()
        .filter(|s| !s.is_empty())
        .unwrap_or("(no description)");
    let last = if let Some(ok) = skill["lastOk"].as_bool() {
        let count = skill["runs"].as_u64().unwrap_or(0);
        let plural = if count == 1 { "" } else { "s" };
        let outcome = if ok { "ok" } else { "failed" };
        format!("{count} run{plural}, last {outcome}")
    } else {
        "never run".into()
    };
    format!("{name} — {description} · {last}")
}
