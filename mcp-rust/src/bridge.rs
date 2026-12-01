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
        let parsed = Url::parse(url).context("Invalid MCPFABRIC_URL")?;
        anyhow::ensure!(
            allowed_configured_url(url, &parsed),
            "MCPFABRIC_URL must be an HTTP(S) URL without embedded credentials, query, fragment, or ambiguous authority"
        );
        let client = Client::builder()
            .timeout(timeout)
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .build()?;
        Ok(Self {
            client,
            url: parsed,
            token,
            discovery,
        })
    }

    async fn target(&self) -> (Url, Option<String>) {
        if let Some(path) = &self.discovery
            && let Ok(bytes) = tokio::fs::read(path).await
            && let Some(target) = parse_discovery(&bytes, alive)
        {
            return target;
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
        if status.is_redirection() {
            return Err(error(
                "bad_response",
                format!("Bridge returned unexpected redirect (HTTP {status})."),
            ));
        }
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

fn has_ambiguous_url_chars(raw: &str) -> bool {
    raw.chars()
        .any(|c| c.is_control() || c.is_whitespace() || matches!(c, '@' | '\\' | '?' | '#'))
}

fn allowed_configured_url(raw: &str, url: &Url) -> bool {
    !has_ambiguous_url_chars(raw)
        && matches!(url.scheme(), "http" | "https")
        && url.host().is_some()
        && url.username().is_empty()
        && url.password().is_none()
        && url.query().is_none()
        && url.fragment().is_none()
        && url.port() != Some(0)
}

fn is_canonical_ipv4_loopback(host: &str) -> bool {
    let mut parts = host.split('.');
    let Some(first) = parts.next() else {
        return false;
    };
    let rest = [parts.next(), parts.next(), parts.next()];
    if parts.next().is_some() {
        return false;
    }
    let Some(octets) = [Some(first), rest[0], rest[1], rest[2]]
        .into_iter()
        .map(|part| {
            let part = part?;
            if part.is_empty()
                || part.len() > 3
                || !part.bytes().all(|b| b.is_ascii_digit())
                || (part.len() > 1 && part.starts_with('0'))
            {
                return None;
            }
            part.parse::<u8>().ok()
        })
        .collect::<Option<Vec<u8>>>()
    else {
        return false;
    };
    octets[0] == 127
}

fn parse_valid_port(port: &str) -> Option<u16> {
    if port.is_empty() || port.starts_with('0') || !port.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    port.parse::<u16>().ok().filter(|p| *p > 0)
}

pub(crate) fn parse_discovery_url(raw: &str) -> Option<Url> {
    if raw.is_empty() || has_ambiguous_url_chars(raw) {
        return None;
    }
    let (scheme, authority) = raw.split_once("://")?;
    if !scheme.eq_ignore_ascii_case("http") || authority.is_empty() || authority.contains('/') {
        return None;
    }
    let (raw_host, raw_port) = if let Some(rest) = authority.strip_prefix('[') {
        let close = rest.find(']')?;
        let host = &authority[..=close + 1];
        let after = &rest[close + 1..];
        let port = if after.is_empty() {
            None
        } else {
            Some(after.strip_prefix(':')?)
        };
        (host, port)
    } else if authority.contains(']') {
        return None;
    } else if let Some((host, port)) = authority.split_once(':') {
        if port.contains(':') {
            return None;
        }
        (host, Some(port))
    } else {
        (authority, None)
    };
    if let Some(port) = raw_port {
        parse_valid_port(port)?;
    }

    let url = Url::parse(raw).ok()?;
    if !allowed_configured_url(raw, &url) || url.scheme() != "http" || url.path() != "/" {
        return None;
    }
    let host_matches = if raw_host.eq_ignore_ascii_case("localhost") {
        url.host_str() == Some("localhost")
    } else if raw_host == "[::1]" {
        url.host_str() == Some("[::1]")
    } else if is_canonical_ipv4_loopback(raw_host) {
        url.host_str() == Some(raw_host)
    } else {
        false
    };
    host_matches.then_some(url)
}

fn parse_discovery<F>(bytes: &[u8], is_alive: F) -> Option<(Url, Option<String>)>
where
    F: Fn(u32) -> bool,
{
    if bytes.len() > 16 * 1024 {
        return None;
    }
    let discovery = serde_json::from_slice::<Discovery>(bytes).ok()?;
    let url = parse_discovery_url(&discovery.url)?;
    if !discovery.pid.filter(|pid| *pid > 0).is_none_or(is_alive) {
        return None;
    }
    Some((url, discovery.token.filter(|value| !value.is_empty())))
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

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::{
        io::{AsyncReadExt, AsyncWriteExt},
        net::TcpListener,
    };

    #[tokio::test]
    async fn event_stream_sends_accept_without_a_request_content_type() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let on_request = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut headers = Vec::new();
            while !headers.ends_with(b"\r\n\r\n") {
                headers.push(socket.read_u8().await.unwrap());
                assert!(headers.len() < 8192);
            }
            let headers = String::from_utf8(headers).unwrap().to_ascii_lowercase();
            assert!(headers.starts_with("get /events?"));
            assert!(headers.contains("accept: text/event-stream"));
            assert!(!headers.contains("\r\ncontent-type:"));
            socket.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 0\r\n\r\n").await.unwrap();
        });
        let bridge = Bridge::new(&url, None, None, Duration::from_secs(3)).unwrap();
        bridge.event_stream().await.unwrap();
        on_request.await.unwrap();
    }

    #[test]
    fn discovery_url_table_accepts_only_strict_loopback() {
        let cases = [
            ("http://127.0.0.1:25599", true),
            ("http://127.0.0.2:80", true),
            ("http://localhost:25599", true),
            ("http://LOCALHOST:25599", true),
            ("http://[::1]:25599", true),
            ("http://127.0.0.1", true),
            ("https://127.0.0.1:25599", false),
            ("http://evil.example:25599", false),
            ("http://localhost.evil.example:25599", false),
            ("http://169.254.169.254:80", false),
            ("http://192.168.1.10:25599", false),
            ("http://0.0.0.0:25599", false),
            ("http://[::]:25599", false),
            ("http://[::ffff:127.0.0.1]:25599", false),
            ("http://2130706433:25599", false),
            ("http://0177.0.0.1:25599", false),
            ("http://127.1:25599", false),
            ("http://0x7f000001:25599", false),
            ("http://user:pass@127.0.0.1:25599", false),
            ("http://@127.0.0.1:25599", false),
            ("http://127.0.0.1:25599@evil.example", false),
            ("http://127.0.0.1:25599/rpc", false),
            ("http://127.0.0.1:25599/", false),
            ("http://127.0.0.1:25599?x=1", false),
            ("http://127.0.0.1:25599#frag", false),
            ("http://127.0.0.1:25599\\@evil.example", false),
            ("http://127.0.0.1:0", false),
            ("http://127.0.0.1:", false),
            ("http://127.0.0.1:080", false),
            ("http://[::1%25eth0]:25599", false),
        ];

        for (raw, expected) in cases {
            assert_eq!(
                parse_discovery_url(raw).is_some(),
                expected,
                "discovery url case: {raw}"
            );
        }
    }

    #[test]
    fn configured_url_preserves_documented_transport_and_rejects_ambiguous_authorities() {
        assert!(Bridge::new("http://127.0.0.1:25599", None, None, Duration::from_secs(1)).is_ok());
        assert!(
            Bridge::new(
                "https://bridge.internal.example:25599",
                Some("tok".into()),
                None,
                Duration::from_secs(1)
            )
            .is_ok()
        );
        for bad in [
            "http://user:pass@127.0.0.1:25599",
            "http://@127.0.0.1:25599",
            "http://127.0.0.1:25599?x=1",
            "http://127.0.0.1:25599#frag",
            "http://127.0.0.1:25599\\bad",
            "http://127.0.0.1:0",
            "ftp://127.0.0.1:25599",
        ] {
            assert!(
                Bridge::new(bad, None, None, Duration::from_secs(1)).is_err(),
                "expected rejection for {bad}"
            );
        }
    }

    #[tokio::test]
    async fn call_refuses_redirects_without_forwarding_credentials() {
        let trap = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let trap_port = trap.local_addr().unwrap().port();
        let trap_hits = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let trap_hits_clone = trap_hits.clone();
        let trap_task = tokio::spawn(async move {
            while let Ok((mut sock, _)) = trap.accept().await {
                trap_hits_clone.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                let mut buf = [0u8; 512];
                let _ = sock.read(&mut buf).await;
                let _ = sock
                    .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}")
                    .await;
            }
        });

        let redir = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let redir_port = redir.local_addr().unwrap().port();
        let redir_task = tokio::spawn(async move {
            if let Ok((mut sock, _)) = redir.accept().await {
                let mut buf = [0u8; 1024];
                let _ = sock.read(&mut buf).await;
                let resp = format!(
                    "HTTP/1.1 307 Temporary Redirect\r\nLocation: http://127.0.0.1:{trap_port}/rpc\r\nContent-Type: application/json\r\nContent-Length: 25\r\n\r\n{{\"ok\":true,\"result\":true}}"
                );
                let _ = sock.write_all(resp.as_bytes()).await;
            }
        });

        let bridge = Bridge::new(
            &format!("http://127.0.0.1:{redir_port}"),
            Some("secret-token".into()),
            None,
            Duration::from_secs(2),
        )
        .unwrap();
        let err = bridge.call("info.status", json!({})).await.unwrap_err();
        assert_eq!(err.code, "bad_response");
        assert_eq!(
            trap_hits.load(std::sync::atomic::Ordering::SeqCst),
            0,
            "redirect target must never be contacted"
        );

        redir_task.abort();
        trap_task.abort();
    }
}
