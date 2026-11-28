use std::{env, path::PathBuf, sync::Arc, time::Duration};

use anyhow::{Context, Result};
use rmcp::{
    ClientHandler, RoleClient, RoleServer, ServiceExt,
    model::{CustomNotification, ServerNotification, Tool},
    service::{NotificationContext, Peer, RunningService},
    transport::TokioChildProcess,
};
use tokio::{
    process::Command,
    sync::{OnceCell, OwnedSemaphorePermit, Semaphore},
};

const CHANNEL: &str = "notifications/claude/channel";

#[derive(Clone)]
pub struct Legacy {
    path: PathBuf,
    channel: bool,
    client: Arc<OnceCell<Client>>,
    http_session: Option<Arc<Semaphore>>,
}

pub struct Client {
    pub connection: RunningService<RoleClient, Pipe>,
    pub tools: Vec<Tool>,
    _http_session: Option<OwnedSemaphorePermit>,
}

pub struct Pipe {
    downstream: Peer<RoleServer>,
    channel: bool,
}

impl ClientHandler for Pipe {
    async fn on_custom_notification(
        &self,
        notification: CustomNotification,
        _context: NotificationContext<RoleClient>,
    ) {
        if self.channel && notification.method == CHANNEL {
            let _ = self
                .downstream
                .send_notification(ServerNotification::CustomNotification(notification))
                .await;
        }
    }
}

impl Legacy {
    pub fn from_env(stdio: bool, http_session: Option<Arc<Semaphore>>) -> Option<Self> {
        let path = env::var_os("MCBRIDGE_LEGACY_ENTRY")
            .filter(|value| !value.is_empty())
            .map(PathBuf::from)?;
        let channel = stdio
            && env::var("MCPFABRIC_CHANNEL").is_ok_and(|value| {
                matches!(
                    value.to_ascii_lowercase().as_str(),
                    "1" | "true" | "on" | "yes"
                )
            });
        Some(Self {
            path,
            channel,
            client: Arc::new(OnceCell::new()),
            http_session,
        })
    }

    pub fn channel(&self) -> bool {
        self.channel
    }

    pub async fn close(self) {
        if let Ok(cell) = Arc::try_unwrap(self.client)
            && let Some(client) = cell.into_inner()
        {
            let _ = client.connection.cancel().await;
        }
    }

    pub async fn connect(
        &self,
        peer: Peer<RoleServer>,
        legacy_names: &[String],
    ) -> Result<&Client> {
        self.client
            .get_or_try_init(|| async {
                let permit = self
                    .http_session
                    .as_ref()
                    .map(|slot| {
                        slot.clone()
                            .try_acquire_owned()
                            .context("Another MCP session is using the legacy agent runtime")
                    })
                    .transpose()?;
                let mut command = Command::new(
                    env::var_os("MCBRIDGE_LEGACY_NODE").unwrap_or_else(|| "node".into()),
                );
                command.arg(&self.path).env("MCPFABRIC_TRANSPORT", "stdio");
                if !self.channel {
                    command.env("MCPFABRIC_CHANNEL", "false");
                }
                let transport = TokioChildProcess::new(command)
                    .context("Could not start the TypeScript compatibility process")?;
                let connection = tokio::time::timeout(
                    Duration::from_secs(10),
                    Pipe {
                        downstream: peer,
                        channel: self.channel,
                    }
                    .serve(transport),
                )
                .await
                .context("TypeScript compatibility startup timed out")??;
                let mut tools =
                    tokio::time::timeout(Duration::from_secs(10), connection.list_all_tools())
                        .await
                        .context("TypeScript compatibility tools/list timed out")??;
                tools.retain(|tool| legacy_names.iter().any(|name| name == tool.name.as_ref()));
                Ok(Client {
                    connection,
                    tools,
                    _http_session: permit,
                })
            })
            .await
    }
}
