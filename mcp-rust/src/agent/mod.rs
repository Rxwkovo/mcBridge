pub(crate) mod actions;
pub(crate) mod dashboard;
pub(crate) mod jobs;
pub(crate) mod store;
pub(crate) mod tools;

use std::{
    path::PathBuf,
    sync::{Arc, Mutex, Weak},
    time::{Duration, Instant},
};

use anyhow::{Context, Result};
use futures_util::FutureExt;
use serde_json::{Value, json};
use tokio::sync::broadcast;

use self::{
    jobs::{Job, Jobs},
    store::Store,
};
use crate::bridge::{Bridge, data_dir};

pub struct Runtime {
    pub(crate) bridge: Bridge,
    pub(crate) jobs: Jobs,
    pub(crate) job_events: broadcast::Sender<Job>,
    pub(crate) scripts: bool,
    db_path: PathBuf,
    store: Mutex<Option<Store>>,
    world_override: Option<String>,
    world_cache: Mutex<Option<(String, Instant)>>,
    open_container: Mutex<Option<OpenContainer>>,
}

#[derive(Clone)]
struct OpenContainer {
    world: String,
    position: Value,
    block: String,
    menu: i64,
}

impl Runtime {
    pub fn new(bridge: Bridge, scripts: bool) -> Arc<Self> {
        let db_path = data_dir().join("agent.db");
        let world_override = std::env::var("MCPFABRIC_WORLD")
            .ok()
            .filter(|v| !v.is_empty());
        Arc::new_cyclic(|weak: &Weak<Self>| {
            let rt = weak.clone();
            let body = bridge.clone();
            let jobs = Jobs::new(
                Arc::new(move |job| {
                    if let Some(rt) = rt.upgrade() {
                        if let Err(error) = rt.record_job(job) {
                            eprintln!("[mcbridge] could not record job outcome: {error}");
                        }
                        let _ = rt.job_events.send(job.clone());
                    }
                }),
                Arc::new(move || {
                    let body = body.clone();
                    async move {
                        let _ = body.call("nav.stop", json!({})).await;
                        let _ = body.call("interact.stopBreaking", json!({})).await;
                    }
                    .boxed()
                }),
            );
            Self {
                bridge,
                jobs,
                job_events: broadcast::channel(16).0,
                scripts,
                db_path,
                store: Mutex::default(),
                world_override,
                world_cache: Mutex::default(),
                open_container: Mutex::default(),
            }
        })
    }

    pub fn store<T>(&self, f: impl FnOnce(&Store) -> Result<T>) -> Result<T> {
        let mut store = self.store.lock().unwrap();
        if store.is_none() {
            *store = Some(Store::open(&self.db_path)?);
        }
        f(store.as_ref().unwrap())
    }

    pub async fn world(&self) -> Result<String> {
        if let Some(id) = &self.world_override {
            return Ok(id.clone());
        }
        let now = Instant::now();
        let prior = self.world_cache.lock().unwrap().clone();
        if let Some((id, at)) = &prior
            && now.duration_since(*at) < Duration::from_secs(15)
        {
            return Ok(id.clone());
        }
        let id = match self.bridge.call("session.info", json!({})).await {
            Ok(info) => info["worldId"]
                .as_str()
                .context("Bridge did not return a world id")?
                .to_owned(),
            Err(err) if err.code == "unknown_method" => "default".to_owned(),
            Err(err)
                if matches!(
                    err.code.as_str(),
                    "no_client_player" | "not_in_world" | "no_server"
                ) =>
            {
                self.reset_world();
                return Err(err.into());
            }
            Err(err) => return prior.map(|(id, _)| id).ok_or_else(|| err.into()),
        };
        *self.world_cache.lock().unwrap() = Some((id.clone(), now));
        Ok(id)
    }

    pub fn reset_world(&self) {
        *self.world_cache.lock().unwrap() = None;
        *self.open_container.lock().unwrap() = None;
    }

    async fn container_world(&self) -> Result<String> {
        let current = self.bridge.call("session.info", json!({})).await;
        let world = current
            .as_ref()
            .ok()
            .and_then(|session| session["worldId"].as_str());
        let mut open = self.open_container.lock().unwrap();
        if open
            .as_ref()
            .is_some_and(|stored| Some(stored.world.as_str()) != world)
        {
            *open = None;
        }
        drop(open);
        current?["worldId"]
            .as_str()
            .map(str::to_owned)
            .context("Bridge did not return a world id")
    }

    pub async fn here(&self) -> Result<(Value, Value)> {
        let player = self.bridge.call("player.getState", json!({})).await?;
        let at =
            json!({"dim":player["dimension"], "x":player["x"], "y":player["y"], "z":player["z"]});
        Ok((player, at))
    }

    pub async fn observe(&self, options: &Value) -> Result<(String, Value, Value, Value)> {
        let world = self.world().await?;
        let scan = self.bridge.call("perception.scan", options.clone()).await?;
        let report = self.store(|store| store.observe(&world, &scan))?;
        let mut at = scan["player"].clone();
        anyhow::ensure!(
            at.is_object(),
            "Bridge scan did not return the player's position"
        );
        at["dim"] = scan["dimension"].clone();
        Ok((world, scan, report, at))
    }

    pub async fn item_counts(&self) -> Result<Value> {
        let inv = self.bridge.call("player.getInventory", json!({})).await?;
        Ok(item_counts(
            array(&inv["hotbar"]).iter().chain(array(&inv["main"])),
        ))
    }

    fn record_job(&self, job: &Job) -> Result<()> {
        let world = self
            .world_cache
            .lock()
            .unwrap()
            .as_ref()
            .map(|(id, _)| id.clone())
            .or_else(|| self.world_override.clone());
        if let Some(world) = world {
            self.store(|store| {
                store.memory_add(&world, &json!({
                "kind":"event", "title":format!("{} {}: {}", job.kind, job.state, job.summary),
                "body":job.result, "tags":["job",job.kind,job.state],
                "importance":if job.state == "failed" {0.5} else {0.3},
            }))
            })?;
        }
        Ok(())
    }
}

pub(crate) fn array(value: &Value) -> &[Value] {
    value.as_array().map(Vec::as_slice).unwrap_or_default()
}

pub(crate) fn text(value: &Value) -> &str {
    value.as_str().unwrap_or_default()
}

pub(crate) fn number(value: &Value) -> f64 {
    value.as_f64().unwrap_or_default()
}

pub(crate) fn full_id(id: &str) -> String {
    let id = id.trim().to_lowercase();
    if id.contains(':') {
        id
    } else {
        format!("minecraft:{id}")
    }
}

fn item_counts<'a>(items: impl IntoIterator<Item = &'a Value>) -> Value {
    let mut counts = serde_json::Map::new();
    for item in items {
        if let Some(id) = item["id"].as_str() {
            let count = counts.entry(id).or_insert(json!(0));
            *count = json!(
                count.as_i64().unwrap_or_default() + item["count"].as_i64().unwrap_or_default()
            );
        }
    }
    Value::Object(counts)
}
