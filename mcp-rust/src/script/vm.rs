use std::{
    cell::{Cell, RefCell},
    collections::BTreeMap,
    rc::Rc,
    sync::{
        Arc,
        atomic::{AtomicU8, Ordering},
    },
    time::{Duration, Instant},
};

use rquickjs::{Context, Ctx, Error, Exception, Function, Promise, Runtime, Value as JsValue};
use serde_json::{Value, json};
use tokio::{runtime::Handle, sync::Notify, task::JoinSet};

use super::{HostError, Invoke};

const MEMORY: usize = 64 * 1024 * 1024;
const STACK: usize = 512 * 1024;
const CALL_LIMIT: usize = 2_000;
const LOG_LIMIT: usize = 16_000;
const RESULT_LIMIT: usize = 32_000;
const RPC_RESULT_LIMIT: usize = 8_000_000;
const SLICE: Duration = Duration::from_secs(5);

const PRELUDE: &str = r#"(function (rawCall, rawLog, rawSleep, argsJson, helpersJson) {
  "use strict";
  const show = (v) => {
    if (typeof v === "string") return v;
    if (v instanceof Error) return v.name + ": " + v.message;
    try {
      const s = JSON.stringify(v);
      return s === undefined ? String(v) : s;
    } catch (e) {
      return String(v);
    }
  };
  const call = (name, params) => {
    let text;
    try {
      text = JSON.stringify(params === undefined ? {} : params);
    } catch (e) {
      return Promise.reject(new TypeError("mc.call params must be JSON: " + e.message));
    }
    return rawCall(String(name), text === undefined ? "{}" : text).then((r) => {
      const o = JSON.parse(r);
      if (o.ok) return o.result;
      const e = new Error(o.error.message);
      e.name = o.error.name;
      if (o.error.code !== undefined) e.code = o.error.code;
      if (o.error.data !== undefined) e.data = o.error.data;
      throw e;
    });
  };
  const log = (...a) => rawLog(a.map(show).join(" "));
  const mc = { args: JSON.parse(argsJson), call, log, sleep: (ms) => rawSleep(Number(ms)).then(() => undefined) };
  for (const name of JSON.parse(helpersJson)) mc[name] = (params) => call(name, params);
  Object.freeze(mc);
  Object.defineProperty(globalThis, "mc", { value: mc });
  Object.defineProperty(globalThis, "console", { value: Object.freeze({ log, info: log, warn: log, error: log }) });
})"#;

#[derive(Clone, Copy)]
pub(super) enum Stop {
    Timeout = 1,
    Cpu,
    CallLimit,
    Cancelled,
}

pub(super) struct RunControl {
    started: Instant,
    deadline: Instant,
    slice_limit: Duration,
    reason: AtomicU8,
    stopped: Notify,
}

impl RunControl {
    pub(super) fn new(timeout: Duration) -> Self {
        let started = Instant::now();
        Self {
            started,
            deadline: started + timeout,
            slice_limit: SLICE,
            reason: AtomicU8::new(0),
            stopped: Notify::new(),
        }
    }

    pub(super) fn stop(&self, reason: Stop) {
        if self
            .reason
            .compare_exchange(0, reason as u8, Ordering::AcqRel, Ordering::Acquire)
            .is_ok()
        {
            self.stopped.notify_one();
        }
    }

    fn reason(&self) -> Option<Stop> {
        if Instant::now() >= self.deadline {
            self.stop(Stop::Timeout);
        }
        match self.reason.load(Ordering::Acquire) {
            1 => Some(Stop::Timeout),
            2 => Some(Stop::Cpu),
            3 => Some(Stop::CallLimit),
            4 => Some(Stop::Cancelled),
            _ => None,
        }
    }

    fn error(&self, reason: Stop) -> ScriptError {
        match reason {
            Stop::Timeout => ScriptError::new(
                "Timeout",
                format!(
                    "stopped at the time limit ({} s)",
                    seconds(self.deadline - self.started)
                ),
            ),
            Stop::Cpu => ScriptError::new(
                "Timeout",
                format!(
                    "stopped after {} s of computation without awaiting mc.call or mc.sleep",
                    seconds(self.slice_limit)
                ),
            ),
            Stop::CallLimit => ScriptError::new(
                "CallLimit",
                format!("stopped at the call limit ({CALL_LIMIT} calls)"),
            ),
            Stop::Cancelled => ScriptError::new("Cancelled", "the run was cancelled"),
        }
    }
}

fn seconds(duration: Duration) -> f64 {
    (duration.as_secs_f64() * 10.0).round() / 10.0
}

#[derive(Debug)]
pub(super) struct ScriptError {
    pub name: String,
    pub message: String,
    pub stack: Option<String>,
    code: Option<String>,
}

impl ScriptError {
    fn new(name: &str, message: impl Into<String>) -> Self {
        Self {
            name: name.into(),
            message: message.into(),
            stack: None,
            code: None,
        }
    }

    fn engine(ctx: &Ctx<'_>, error: Error) -> Self {
        match error {
            Error::Allocation => Self::memory(),
            Error::Exception => Self::guest(ctx, ctx.catch()),
            error => Self::new("InternalError", error.to_string()),
        }
    }

    fn memory() -> Self {
        Self::new("OutOfMemory", "stopped at the memory limit (64 MiB)")
    }

    fn guest<'js>(ctx: &Ctx<'js>, value: JsValue<'js>) -> Self {
        if let Some(object) = value.as_object() {
            let read = |key: &str| object.get::<_, String>(key).ok();
            let message = read("message").unwrap_or_else(|| dump(ctx, value.clone()));
            if message.to_ascii_lowercase().contains("out of memory") {
                return Self::memory();
            }
            return Self {
                name: read("name").unwrap_or_else(|| "Error".into()),
                message,
                stack: read("stack")
                    .map(|s| s.trim_end().to_owned())
                    .filter(|s| !s.is_empty()),
                code: read("code"),
            };
        }
        if value.is_null() {
            return Self::memory();
        }
        let thrown = value
            .as_string()
            .and_then(|s| s.to_string().ok())
            .unwrap_or_else(|| dump(ctx, value));
        Self::new("Error", format!("uncaught {thrown}"))
    }
}

fn dump<'js>(ctx: &Ctx<'js>, value: JsValue<'js>) -> String {
    ctx.json_stringify(value)
        .ok()
        .flatten()
        .and_then(|s| s.to_string().ok())
        .unwrap_or_else(|| "undefined".into())
}

#[derive(Default)]
struct Logs {
    lines: Vec<String>,
    chars: usize,
    truncated: bool,
}

impl Logs {
    fn push(&mut self, mut line: String) {
        if self.truncated {
            return;
        }
        let chars = line.encode_utf16().count();
        let remaining = LOG_LIMIT.saturating_sub(self.chars);
        self.truncated = self.chars > LOG_LIMIT || chars > remaining;
        if self.truncated {
            line.truncate(clip(&line, remaining).len());
        }
        self.lines.push(line);
        self.chars += chars + 1;
    }
}

pub(super) struct Run {
    pub calls: usize,
    elapsed: Duration,
    logs: Logs,
    outcome: Result<String, ScriptError>,
}

impl Run {
    pub(super) fn failed(&self) -> bool {
        self.outcome.is_err()
    }

    pub(super) fn format(&self, label: &str) -> String {
        let status = if self.failed() { "failed" } else { "ok" };
        let calls = self.calls;
        let plural = if calls == 1 { "" } else { "s" };
        let mut lines = vec![format!(
            "{label} {status} · {calls} call{plural} · {:.1} s",
            self.elapsed.as_secs_f64()
        )];
        match &self.outcome {
            Ok(result) => {
                let clipped = clip(result, RESULT_LIMIT);
                let marker = if clipped.len() < result.len() {
                    " …(truncated)"
                } else {
                    ""
                };
                lines.push(format!("result: {clipped}{marker}"));
            }
            Err(error) => {
                let code = error
                    .code
                    .as_ref()
                    .map(|code| format!(" [{code}]"))
                    .unwrap_or_default();
                lines.push(format!("error: {}{code}: {}", error.name, error.message));
                if let Some(stack) = &error.stack {
                    lines.extend(stack.lines().map(|line| format!("  {}", line.trim())));
                }
            }
        }
        let count = self.logs.lines.len();
        if count > 0 {
            let plural = if count == 1 { "" } else { "s" };
            let flag = if self.logs.truncated {
                ", truncated"
            } else {
                ""
            };
            lines.push(format!("log ({count} line{plural}{flag}):"));
            lines.extend(
                self.logs
                    .lines
                    .iter()
                    .map(|line| format!("  {}", line.replace('\n', "\n  "))),
            );
        }
        lines.join("\n")
    }
}

fn clip(text: &str, limit: usize) -> &str {
    let mut chars = 0;
    for (offset, c) in text.char_indices() {
        chars += c.len_utf16();
        if chars > limit {
            return &text[..offset];
        }
    }
    text
}

fn vm(
    control: &Arc<RunControl>,
    slice: Rc<Cell<Instant>>,
) -> Result<(Runtime, Context), ScriptError> {
    let runtime =
        Runtime::new().map_err(|err| ScriptError::new("InternalError", err.to_string()))?;
    runtime.set_memory_limit(MEMORY);
    runtime.set_max_stack_size(STACK);
    let control = control.clone();
    runtime.set_interrupt_handler(Some(Box::new(move || {
        if control.reason().is_some() {
            return true;
        }
        if slice.get().elapsed() >= control.slice_limit {
            control.stop(Stop::Cpu);
            return true;
        }
        false
    })));
    let context = Context::full(&runtime)
        .map_err(|err| ScriptError::new("InternalError", err.to_string()))?;
    Ok((runtime, context))
}

/// The constructor parses only the async body and cannot run a saved program.
/// This also verifies the source cannot close the wrapper used for line numbers.
fn compile_body<'js>(ctx: &Ctx<'js>, code: &str) -> rquickjs::Result<()> {
    let constructor: Function =
        ctx.eval("Object.getPrototypeOf(async function() {}).constructor")?;
    let _: Function = constructor.call((code,))?;
    Ok(())
}

pub(super) fn compile(code: &str) -> Result<(), ScriptError> {
    let control = Arc::new(RunControl::new(SLICE));
    let (_runtime, context) = vm(&control, Rc::new(Cell::new(Instant::now())))?;
    context.with(|ctx| {
        compile_body(&ctx, code).map_err(|err| {
            control
                .reason()
                .map(|reason| control.error(reason))
                .unwrap_or_else(|| ScriptError::engine(&ctx, err))
        })
    })
}

struct Queue<'js> {
    handle: Handle,
    jobs: JoinSet<(u64, String)>,
    resolvers: BTreeMap<u64, Function<'js>>,
    next_id: u64,
}

impl<'js> Queue<'js> {
    fn new() -> Self {
        Self {
            handle: Handle::current(),
            jobs: JoinSet::new(),
            resolvers: BTreeMap::new(),
            next_id: 0,
        }
    }

    fn push(
        &mut self,
        ctx: &Ctx<'js>,
        work: impl Future<Output = String> + Send + 'static,
    ) -> rquickjs::Result<Promise<'js>> {
        let (promise, resolve, _) = ctx.promise()?;
        let id = self.next_id;
        self.next_id += 1;
        self.resolvers.insert(id, resolve);
        self.jobs
            .spawn_on(async move { (id, work.await) }, &self.handle);
        Ok(promise)
    }

    fn next(
        &mut self,
        control: &RunControl,
    ) -> Result<Option<(Function<'js>, String)>, ScriptError> {
        let completion = self.handle.block_on(async {
            tokio::select! {
                biased;
                _ = control.stopped.notified() => None,
                _ = tokio::time::sleep_until(control.deadline.into()) => None,
                completion = self.jobs.join_next() => completion,
            }
        });
        match completion
            .transpose()
            .map_err(|err| ScriptError::new("InternalError", err.to_string()))?
        {
            Some((id, result)) => {
                let resolve = self
                    .resolvers
                    .remove(&id)
                    .ok_or_else(|| ScriptError::new("InternalError", "missing script promise"))?;
                Ok(Some((resolve, result)))
            }
            None => Ok(None),
        }
    }
}

async fn rpc(
    invoke: Invoke,
    name: String,
    params_json: String,
    control: Arc<RunControl>,
) -> String {
    if control.reason().is_some() {
        return "null".into();
    }
    let response = match serde_json::from_str::<Value>(&params_json) {
        Ok(params) => invoke(name.clone(), params).await,
        Err(error) => Err(HostError {
            code: "invalid_params".into(),
            message: error.to_string(),
            data: None,
        }),
    };
    let response = match response {
        Ok(result) => {
            let text = json!({"ok": true, "result": result}).to_string();
            let chars = text.encode_utf16().count();
            if chars <= RPC_RESULT_LIMIT {
                return text;
            }
            HostError {
                code: "too_large".into(),
                message: format!(
                    "the result of {name} is {} MB of JSON; ask for less (a smaller area, a limit)",
                    (chars + 500_000) / 1_000_000
                ),
                data: None,
            }
        }
        Err(error) => error,
    };
    let mut error =
        json!({"name": "BridgeError", "code": response.code, "message": response.message});
    if let Some(data) = response.data {
        error["data"] = data;
    }
    json!({"ok": false, "error": error}).to_string()
}

fn call_function<'js>(
    ctx: &Ctx<'js>,
    queue: &Rc<RefCell<Queue<'js>>>,
    control: Arc<RunControl>,
    calls: Rc<Cell<usize>>,
    invoke: Invoke,
) -> rquickjs::Result<Function<'js>> {
    let queue = Rc::downgrade(queue);
    Function::new(
        ctx.clone(),
        move |ctx: Ctx<'js>, name: String, params: String| {
            if control.reason().is_some() {
                return Err(Exception::throw_message(&ctx, "the script was stopped"));
            }
            if calls.get() >= CALL_LIMIT {
                control.stop(Stop::CallLimit);
                return Err(Exception::throw_message(
                    &ctx,
                    "the script exceeded the call limit",
                ));
            }
            calls.set(calls.get() + 1);
            let queue = queue
                .upgrade()
                .ok_or_else(|| Exception::throw_message(&ctx, "the script ended"))?;
            queue
                .borrow_mut()
                .push(&ctx, rpc(invoke.clone(), name, params, control.clone()))
        },
    )
}

fn sleep_function<'js>(
    ctx: &Ctx<'js>,
    queue: &Rc<RefCell<Queue<'js>>>,
    control: Arc<RunControl>,
) -> rquickjs::Result<Function<'js>> {
    let queue = Rc::downgrade(queue);
    Function::new(ctx.clone(), move |ctx: Ctx<'js>, ms: f64| {
        if control.reason().is_some() {
            return Err(Exception::throw_message(&ctx, "the script was stopped"));
        }
        let ms = if ms.is_finite() { ms.max(0.0) } else { 0.0 };
        let remaining = control.deadline.saturating_duration_since(Instant::now());
        let ms = ms.min(remaining.as_secs_f64() * 1000.0 + 1.0);
        let queue = queue
            .upgrade()
            .ok_or_else(|| Exception::throw_message(&ctx, "the script ended"))?;
        queue.borrow_mut().push(&ctx, async move {
            tokio::time::sleep(Duration::from_secs_f64(ms / 1000.0)).await;
            "null".into()
        })
    })
}

pub(super) fn run(
    code: &str,
    args: Value,
    helpers: &[String],
    invoke: Invoke,
    control: Arc<RunControl>,
) -> Run {
    let slice = Rc::new(Cell::new(Instant::now()));
    let calls = Rc::new(Cell::new(0));
    let logs = Rc::new(RefCell::new(Logs::default()));
    let outcome = vm(&control, slice.clone()).and_then(|(_runtime, context)| {
        context.with(|ctx| {
            let queue = Rc::new(RefCell::new(Queue::new()));
            let result = (|| {
                let initial = ctx.eval::<Function, _>(PRELUDE)?;
                let raw_call = call_function(&ctx, &queue, control.clone(), calls.clone(), invoke)?;
                let raw_sleep = sleep_function(&ctx, &queue, control.clone())?;
                let logs = logs.clone();
                let raw_log = Function::new(ctx.clone(), move |line: String| logs.borrow_mut().push(line))?;
                initial.call::<_, ()>((
                    raw_call,
                    raw_log,
                    raw_sleep,
                    args.to_string(),
                    serde_json::to_string(helpers).expect("strings serialize"),
                ))?;
                slice.set(Instant::now());
                compile_body(&ctx, code)?;
                let mut options = rquickjs::context::EvalOptions::default();
                options.strict = false;
                options.filename = Some("script.js".into());
                let source = format!("(async () => {{{code}\n}})().then((v) => JSON.stringify(v === undefined ? null : v) ?? \"null\")");
                ctx.eval_with_options::<Promise, _>(source, options)
            })();
            let main = result.map_err(|err| ScriptError::engine(&ctx, err))?;
            loop {
                if let Some(reason) = control.reason() {
                    return Err(control.error(reason));
                }
                slice.set(Instant::now());
                if let Err(error) = ctx.drain_jobs() {
                    return Err(match error.into_value(&ctx) {
                        Ok(value) => ScriptError::guest(&ctx, value),
                        Err(err) => ScriptError::engine(&ctx, err),
                    });
                }
                if let Some(result) = main.result::<String>() {
                    return result.map_err(|err| ScriptError::engine(&ctx, err));
                }
                if queue.borrow().jobs.is_empty() {
                    return Err(ScriptError::new("Error", "the script is waiting on a promise that nothing will settle (only mc.call and mc.sleep run in the background)"));
                }
                let completion = queue.borrow_mut().next(&control)?;
                if let Some((resolve, value)) = completion
                    && control.reason().is_none()
                {
                    slice.set(Instant::now());
                    resolve.call::<_, ()>((value,)).map_err(|err| ScriptError::engine(&ctx, err))?;
                }
            }
        })
    });
    let outcome = control
        .reason()
        .map(|reason| Err(control.error(reason)))
        .unwrap_or(outcome);
    Run {
        calls: calls.get(),
        elapsed: control.started.elapsed(),
        logs: logs.take(),
        outcome,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn execute(code: &'static str, control: Arc<RunControl>, invoke: Invoke) -> Run {
        tokio::task::spawn_blocking(move || {
            run(
                code,
                json!({"offset": 2}),
                &["get_self".into()],
                invoke,
                control,
            )
        })
        .await
        .unwrap()
    }

    fn bridge() -> Invoke {
        Arc::new(|name, params| {
            Box::pin(async move {
                if name == "get_self" {
                    return Ok(json!({"y": 64, "params": params}));
                }
                Err(HostError {
                    code: "capability_disabled".into(),
                    message: "locked".into(),
                    data: Some(json!({"reason": 1})),
                })
            })
        })
    }

    fn budget(seconds: u64) -> Arc<RunControl> {
        Arc::new(RunControl::new(Duration::from_secs(seconds)))
    }

    #[tokio::test]
    async fn parallel_helpers_and_bridge_errors() {
        let run = execute(
            r#"
const [self, again] = await Promise.all([mc.get_self(), mc.call("get_self", {a: 1})]);
await mc.sleep(5);
console.log("see", self.y, again.params);
let locked;
try { await mc.call("locked"); } catch (error) { locked = [error.code, error.data.reason]; }
return {y: self.y + mc.args.offset, locked};
"#,
            budget(2),
            bridge(),
        )
        .await;
        let formatted = run.format("script");
        assert!(!run.failed(), "{formatted}");
        assert_eq!(run.calls, 3);
        assert!(
            formatted.contains(r#"result: {"y":66,"locked":["capability_disabled",1]}"#),
            "{formatted}"
        );
        assert!(formatted.contains("see 64 {\"a\":1}"), "{formatted}");
    }

    #[tokio::test]
    async fn isolation_and_stack() {
        let run = execute(
            "return [typeof require, typeof process, typeof fetch, typeof setTimeout, typeof rawCall, Object.isFrozen(mc)]",
            budget(2), bridge()).await;
        assert_eq!(
            run.outcome.unwrap(),
            r#"["undefined","undefined","undefined","undefined","undefined",true]"#
        );
        let err = execute("await import('os')", budget(2), bridge()).await;
        assert!(err.failed());
        let err = execute("const o = null;\nreturn o.x;", budget(2), bridge())
            .await
            .outcome
            .unwrap_err();
        assert_eq!(err.name, "TypeError");
        let stack = err.stack.unwrap();
        assert!(stack.contains("script.js:2"), "{stack}");
        assert_eq!(compile("return }").unwrap_err().name, "SyntaxError");
        assert!(compile("throw new Error('never executed')").is_ok());
    }

    #[tokio::test]
    async fn timeout_cancel_and_unsettled_promise() {
        let run = execute(
            "while (true) {}",
            Arc::new(RunControl::new(Duration::from_millis(50))),
            bridge(),
        )
        .await;
        assert_eq!(run.outcome.unwrap_err().name, "Timeout");
        let run = execute("await new Promise(() => {});", budget(2), bridge()).await;
        assert!(
            run.outcome
                .unwrap_err()
                .message
                .contains("nothing will settle")
        );
        let control = budget(5);
        let job = tokio::spawn(execute(
            "await mc.sleep(5000); return 1",
            control.clone(),
            bridge(),
        ));
        tokio::time::sleep(Duration::from_millis(25)).await;
        control.stop(Stop::Cancelled);
        let run = tokio::time::timeout(Duration::from_secs(1), job)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(run.outcome.unwrap_err().name, "Cancelled");
    }

    #[tokio::test]
    async fn cpu_limit_applies_to_microtasks_and_thenables() {
        for code in [
            "const spin = () => Promise.resolve().then(spin); spin(); return 1;",
            "const cycle = { then(resolve) { resolve(cycle); } }; await cycle;",
        ] {
            let mut control = RunControl::new(Duration::from_secs(2));
            control.slice_limit = Duration::from_millis(60);
            let run = execute(code, Arc::new(control), bridge()).await;
            let error = run.outcome.unwrap_err();
            assert!(
                error.message.contains("computation without awaiting"),
                "{error:?}"
            );
        }
    }

    #[tokio::test]
    async fn memory_limit_applies_to_guest_allocations() {
        let run = execute(
            "const buffers = []; for (let i = 0; i < 100; i++) buffers.push(new Uint8Array(1024 * 1024));",
            budget(2),
            bridge(),
        )
        .await;
        assert_eq!(run.outcome.unwrap_err().name, "OutOfMemory");
    }

    #[tokio::test]
    async fn log_result_and_call_limits() {
        let run = execute(
            "mc.log('x'.repeat(18000)); return 'y'.repeat(40000);",
            budget(2),
            bridge(),
        )
        .await;
        assert!(run.logs.truncated);
        assert_eq!(run.logs.lines[0].len(), LOG_LIMIT);
        assert!(run.format("script").contains("…(truncated)"));
        let run = execute(
            "for (let i = 0; i <= 2000; i++) await mc.get_self();",
            budget(10),
            bridge(),
        )
        .await;
        assert_eq!(run.calls, CALL_LIMIT);
        assert_eq!(run.outcome.unwrap_err().name, "CallLimit");
    }
}
