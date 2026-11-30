use std::{
    collections::VecDeque,
    future::Future,
    sync::{Arc, Mutex},
    time::Duration,
};

use anyhow::{Result, bail};
use futures_util::{FutureExt, future::BoxFuture};
use tokio_util::sync::CancellationToken;

const MAX_MS: u64 = 31 * 60_000;
const HISTORY: usize = 10;
const LOG_LINES: usize = 40;

#[derive(Clone, Debug)]
pub struct Job {
    pub id: u64,
    pub kind: String,
    pub summary: String,
    pub state: &'static str,
    pub started_at: i64,
    pub ended_at: Option<i64>,
    pub progress: String,
    pub log: VecDeque<String>,
    pub result: Option<String>,
    pub owner: u64,
}

impl Job {
    fn visible(&self, id: Option<u64>, owner: Option<u64>) -> bool {
        id.is_none_or(|id| id == self.id) && owner.is_none_or(|owner| owner == self.owner)
    }

    pub fn format(&self) -> String {
        let seconds = (self.ended_at.unwrap_or_else(now_ms) - self.started_at + 500) / 1000;
        let mut lines = vec![format!(
            "job #{} {} [{}] {}s — {}",
            self.id, self.kind, self.state, seconds, self.summary
        )];
        if self.state == "running" {
            lines.push(format!("progress: {}", self.progress));
        }
        if let Some(result) = self.result.as_deref().filter(|s| !s.is_empty()) {
            lines.push(format!("result: {result}"));
        }
        if !self.log.is_empty() {
            lines.push("log:".into());
            lines.extend(
                self.log
                    .iter()
                    .skip(self.log.len().saturating_sub(8))
                    .map(|line| format!("  {line}")),
            );
        }
        lines.join("\n")
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}

#[derive(Clone)]
pub struct Context {
    pub token: CancellationToken,
    job: Arc<Mutex<Job>>,
}

impl Context {
    pub fn checkpoint(&self) -> Result<()> {
        if self.token.is_cancelled() {
            bail!("cancelled");
        }
        Ok(())
    }

    pub async fn sleep(&self, ms: u64) -> Result<()> {
        tokio::select! {
            biased;
            _ = self.token.cancelled() => bail!("cancelled"),
            _ = tokio::time::sleep(Duration::from_millis(ms)) => Ok(()),
        }
    }

    pub fn log(&self, message: impl Into<String>) {
        let mut job = self.job.lock().unwrap();
        if job.log.len() == LOG_LINES {
            job.log.pop_front();
        }
        job.log.push_back(message.into());
    }

    pub fn progress(&self, message: impl Into<String>) {
        self.job.lock().unwrap().progress = message.into();
    }
}

#[derive(Clone)]
struct Running {
    ctx: Context,
    done: CancellationToken,
}

#[derive(Default)]
struct State {
    next_id: u64,
    current: Option<Running>,
    history: VecDeque<Job>,
    held: Option<String>,
}

type OnFinish = Arc<dyn Fn(&Job) + Send + Sync>;
type OnStop = Arc<dyn Fn() -> BoxFuture<'static, ()> + Send + Sync>;

#[derive(Clone)]
pub struct Jobs {
    state: Arc<Mutex<State>>,
    on_finish: OnFinish,
    on_stop: OnStop,
    max_ms: u64,
}

pub struct BodyGuard(Arc<Mutex<State>>);

impl Drop for BodyGuard {
    fn drop(&mut self) {
        self.0.lock().unwrap().held = None;
    }
}

impl Jobs {
    pub fn new(on_finish: OnFinish, on_stop: OnStop) -> Self {
        Self {
            state: Arc::default(),
            on_finish,
            on_stop,
            max_ms: MAX_MS,
        }
    }

    pub fn hold(&self, what: &str, owner: u64) -> Result<BodyGuard> {
        let mut state = self.state.lock().unwrap();
        if let Some(current) = &state.current {
            let job = current.ctx.job.lock().unwrap();
            if job.owner == owner {
                bail!(
                    "Job #{} ({}) is running; wait for it or job_cancel it first.",
                    job.id,
                    job.kind
                );
            }
            bail!("Another MCP session is running a job; wait for it to finish.");
        }
        if let Some(held) = &state.held {
            bail!("{held} is running; wait for it to finish.");
        }
        state.held = Some(what.into());
        Ok(BodyGuard(self.state.clone()))
    }

    pub fn start<F, FutureResult>(
        &self,
        kind: String,
        summary: String,
        owner: u64,
        session: &CancellationToken,
        run: F,
    ) -> Result<Job>
    where
        F: FnOnce(Context) -> FutureResult + Send + 'static,
        FutureResult: Future<Output = Result<String>> + Send + 'static,
    {
        let mut state = self.state.lock().unwrap();
        if session.is_cancelled() {
            bail!("Session closed");
        }
        if let Some(held) = &state.held {
            bail!("{held} is running; wait for it to finish.");
        }
        if let Some(current) = &state.current {
            let job = current.ctx.job.lock().unwrap();
            if job.owner == owner {
                bail!(
                    "Job #{} ({}) is still running; job_cancel it first.",
                    job.id,
                    job.kind
                );
            }
            bail!("Another MCP session is running a job; wait for it to finish.");
        }
        state.next_id += 1;
        let job = Job {
            id: state.next_id,
            kind,
            summary,
            state: "running",
            started_at: now_ms(),
            ended_at: None,
            progress: "starting".into(),
            log: VecDeque::new(),
            result: None,
            owner,
        };
        let running = Running {
            ctx: Context {
                token: session.child_token(),
                job: Arc::new(Mutex::new(job.clone())),
            },
            done: CancellationToken::new(),
        };
        state.current = Some(running.clone());
        let jobs = self.clone();
        tokio::spawn(jobs.run(running, run));
        Ok(job)
    }

    async fn run<F, FutureResult>(self, running: Running, run: F)
    where
        F: FnOnce(Context) -> FutureResult,
        FutureResult: Future<Output = Result<String>>,
    {
        // Keep the body reserved through cleanup so a new job cannot navigate during nav.stop.
        let token = running.ctx.token.clone();
        let work =
            std::panic::AssertUnwindSafe(async { run(running.ctx.clone()).await }).catch_unwind();
        tokio::pin!(work);
        let (state_name, result) = tokio::select! {
            biased;
            _ = token.cancelled() => {
                let settled = tokio::time::timeout(Duration::from_secs(5), &mut work).await;
                let result = match settled {
                    Ok(Ok(Ok(result))) => result,
                    _ => "cancelled".into(),
                };
                ("cancelled", result)
            }
            _ = tokio::time::sleep(Duration::from_millis(self.max_ms)) => {
                token.cancel();
                let _ = tokio::time::timeout(Duration::from_secs(5), &mut work).await;
                ("failed", format!("stopped at the job time limit ({} s)", self.max_ms / 1000))
            }
            result = &mut work => match result {
                Ok(Ok(message)) => ("done", message),
                Ok(Err(error)) => ("failed", error.to_string()),
                Err(_) => ("failed", "job panicked".into()),
            },
        };
        let finished = {
            let mut job = running.ctx.job.lock().unwrap();
            job.state = state_name;
            job.result = Some(result);
            job.ended_at = Some(now_ms());
            job.clone()
        };
        (self.on_stop)().await;
        if state_name != "cancelled" {
            (self.on_finish)(&finished);
        }
        {
            let mut state = self.state.lock().unwrap();
            state.current = None;
            state.history.push_front(finished);
            state.history.truncate(HISTORY);
        }
        running.done.cancel();
    }

    pub fn running(&self) -> Option<Job> {
        self.state
            .lock()
            .unwrap()
            .current
            .as_ref()
            .map(|current| current.ctx.job.lock().unwrap().clone())
    }

    fn current(&self, id: Option<u64>, owner: Option<u64>) -> Option<Running> {
        self.state
            .lock()
            .unwrap()
            .current
            .as_ref()
            .filter(|current| current.ctx.job.lock().unwrap().visible(id, owner))
            .cloned()
    }

    pub fn get(&self, id: Option<u64>, owner: Option<u64>) -> Option<Job> {
        let state = self.state.lock().unwrap();
        if let Some(current) = &state.current {
            let job = current.ctx.job.lock().unwrap();
            if job.visible(id, owner) {
                return Some(job.clone());
            }
        }
        state
            .history
            .iter()
            .find(|job| job.visible(id, owner))
            .cloned()
    }

    pub async fn cancel(&self, id: Option<u64>, owner: Option<u64>) -> Option<Job> {
        let running = self.current(id, owner)?;
        running.ctx.token.cancel();
        running.done.cancelled().await;
        Some(running.ctx.job.lock().unwrap().clone())
    }

    pub async fn wait(&self, id: Option<u64>, timeout_ms: u64, owner: Option<u64>) -> Option<Job> {
        if timeout_ms > 0
            && let Some(running) = self.current(id, owner)
        {
            let _ =
                tokio::time::timeout(Duration::from_millis(timeout_ms), running.done.cancelled())
                    .await;
        }
        self.get(id, owner)
    }
}
