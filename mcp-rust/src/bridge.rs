use std::{env, fmt, path::PathBuf, time::Duration};

use anyhow::{Context, Result};
use reqwest::{Client, StatusCode, Url};
use serde::Deserialize;
use serde_json::{Value, json};

pub fn data_dir() -> PathBuf {
    env::var_os("MCPFABRIC_DATA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            let home = env::var_os("USERPROFILE").or_else(|| env::var_os("HOME"));
            PathBuf::from(home.unwrap_or_else(|| ".".into())).join(".mcpfabric")
        })
}

#[derive(Clone)]
pub struct Bridge {
    client: Client,
    url: Url,
    token: Option<String>,
    discovery: Option<PathBuf>,
}

#[derive(Deserialize)]
struct Discovery {
    url: String,
    token: Option<String>,
    pid: Option<u32>,
}

#[derive(Debug)]
pub struct BridgeError {
    pub code: String,
    pub(crate) message: String,
    pub(crate) data: Option<Value>,
}

impl fmt::Display for BridgeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        if self.code == "unreachable" {
            write!(f, "Bridge unreachable: {}", self.message)?;
        } else {
            write!(f, "Bridge error [{}]: {}", self.code, self.message)?;
        }
        if let Some(data) = &self.data {
            write!(f, "\n{data}")?;
        }
        Ok(())
    }
}

impl std::error::Error for BridgeError {}

fn error(code: &str, message: impl Into<String>) -> BridgeError {
    BridgeError {
        code: code.into(),
        message: message.into(),
        data: None,
    }
}

impl Bridge {
    pub async fn event_stream(&self) -> Result<reqwest::Response, BridgeError> {
        let (mut url, token) = self.target().await;
        let path = format!("{}/events", url.path().trim_end_matches('/'));
        url.set_path(&path);
        url.set_query(Some("types=chat,self_health,self_death,left_world"));
        let mut request = self
            .client
            .get(url)
            .header("accept", "text/event-stream")
            .header("content-type", "application/json")
            .timeout(Duration::from_secs(3600));
        if let Some(token) = token {
            request = request.bearer_auth(token);
        }
        let response = tokio::time::timeout(Duration::from_secs(15), request.send())
            .await
            .map_err(|_| error("unreachable", "Timed out connecting to events."))?
            .map_err(transport_error)?;
        if response.status().is_success() {
            Ok(response)
        } else {
            Err(error(
                "bad_response",
                format!("Event stream refused (HTTP {}).", response.status()),
            ))
        }
    }

    pub fn from_env() -> Result<Self> {
        let token = env::var("MCPFABRIC_TOKEN")
            .ok()
            .filter(|value| !value.is_empty());
        let discovery = token.is_none().then(|| {
            env::var_os("MCPFABRIC_DISCOVERY")
                .map(PathBuf::from)
                .unwrap_or_else(|| {
                    let home = env::var_os("USERPROFILE").or_else(|| env::var_os("HOME"));
                    PathBuf::from(home.unwrap_or_else(|| ".".into())).join(".mcpfabric/bridge.json")
                })
        });
        let timeout = env::var("MCPFABRIC_TIMEOUT_MS")
            .ok()
            .and_then(|v| v.parse().ok())
            .unwrap_or(15_000);
        let url = env::var("MCPFABRIC_URL").unwrap_or_else(|_| "http://127.0.0.1:25599".into());
        Self::new(&url, token, discovery, Duration::from_millis(timeout))
    }

    pub fn new(
        url: &str,
        token: Option<String>,
        discovery: Option<PathBuf>,
        timeout: Duration,
    ) -> Result<Self> {
        let url = Url::parse(url).context("Invalid MCPFABRIC_URL")?;
        anyhow::ensure!(
            allowed_url(&url),
            "MCPFABRIC_URL must be an HTTP(S) URL without embedded credentials, query or fragment"
        );
        let client = Client::builder()
            .timeout(timeout)
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .build()?;
        Ok(Self {
            client,
            url,
            token,
            discovery,
        })
    }

    async fn target(&self) -> (Url, Option<String>) {
        if let Some(path) = &self.discovery
            && let Ok(bytes) = tokio::fs::read(path).await
            && bytes.len() <= 16 * 1024
            && let Ok(discovery) = serde_json::from_slice::<Discovery>(&bytes)
            && let Ok(url) = Url::parse(&discovery.url)
            && allowed_url(&url)
            && url.scheme() == "http"
            && url.path() == "/"
            && discovery.pid.filter(|pid| *pid > 0).is_none_or(alive)
        {
            return (url, discovery.token.filter(|value| !value.is_empty()));
        }
        (self.url.clone(), self.token.clone())
    }

    pub async fn call(&self, method: &str, params: Value) -> Result<Value, BridgeError> {
        let (mut url, token) = self.target().await;
        let path = format!("{}/rpc", url.path().trim_end_matches('/'));
        url.set_path(&path);
        let mut request = self
            .client
            .post(url)
            .json(&json!({ "method": method, "params": params }));
        if let Some(token) = token.as_deref() {
            request = request.bearer_auth(token);
        }
        let mut response = request.send().await.map_err(transport_error)?;
        let status = response.status();
        if matches!(status, StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN) {
            return Err(error(
                "unauthorized",
                "Bridge rejected the auth token or this credential lacks the required permission.",
            ));
        }
        const MAX_RESPONSE: usize = 32 * 1024 * 1024;
        let mut bytes = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(transport_error)? {
            if chunk.len() > MAX_RESPONSE - bytes.len() {
                return Err(error("bad_response", "Bridge response exceeded 32 MiB."));
            }
            bytes.extend_from_slice(&chunk);
        }
        let mut body: Value = serde_json::from_slice(&bytes).map_err(|_| {
            error(
                "bad_response",
                format!("Bridge returned a non-JSON response (HTTP {status})."),
            )
        })?;
        let object = body
            .as_object_mut()
            .ok_or_else(|| error("bad_response", "Bridge response is not an object."))?;
        if object.get("ok") == Some(&Value::Bool(true)) {
            Ok(object.remove("result").unwrap_or(Value::Null))
        } else {
            let mut failure = object.remove("error").unwrap_or(Value::Null);
            let mut result = error(
                failure["code"].as_str().unwrap_or("unknown"),
                failure["message"]
                    .as_str()
                    .unwrap_or("Unknown bridge error"),
            );
            result.data = failure
                .as_object_mut()
                .and_then(|object| object.remove("data"));
            Err(result)
        }
    }
}

fn transport_error(err: reqwest::Error) -> BridgeError {
    error(
        "unreachable",
        if err.is_timeout() {
            "Request to Minecraft timed out."
        } else {
            "Could not reach the configured Minecraft bridge."
        },
    )
}

fn allowed_url(url: &Url) -> bool {
    matches!(url.scheme(), "http" | "https")
        && url.host().is_some()
        && url.username().is_empty()
        && url.password().is_none()
        && url.query().is_none()
        && url.fragment().is_none()
}

#[cfg(windows)]
fn alive(pid: u32) -> bool {
    use windows_sys::Win32::{
        Foundation::{CloseHandle, ERROR_ACCESS_DENIED, GetLastError, STILL_ACTIVE},
        System::Threading::{GetExitCodeProcess, OpenProcess, PROCESS_QUERY_LIMITED_INFORMATION},
    };
    // The handle belongs to this call only and the status pointer remains valid until the call returns.
    unsafe {
        let process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if process.is_null() {
            return GetLastError() == ERROR_ACCESS_DENIED;
        }
        let mut status = 0;
        let running =
            GetExitCodeProcess(process, &mut status) != 0 && status == STILL_ACTIVE as u32;
        CloseHandle(process);
        running
    }
}

#[cfg(unix)]
fn alive(pid: u32) -> bool {
    let Ok(pid) = libc::pid_t::try_from(pid) else {
        return false;
    };
    // Signal zero checks existence and permission without sending a signal.
    (unsafe { libc::kill(pid, 0) == 0 })
        || std::io::Error::last_os_error().raw_os_error() == Some(libc::EPERM)
}

#[cfg(not(any(unix, windows)))]
fn alive(_pid: u32) -> bool {
    true
}
