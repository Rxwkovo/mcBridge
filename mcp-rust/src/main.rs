mod agent;
mod bridge;
mod channel;
mod mcp;
mod monitor;
mod screenshots;
mod script;
mod web;

use std::{env, net::Ipv4Addr, sync::Arc};

use anyhow::{Context, Result, bail};
use rmcp::ServiceExt;

use crate::{
    bridge::Bridge,
    mcp::{Extensions, FactoryAccess, Mcp},
    monitor::Monitor,
};

#[tokio::main]
async fn main() -> Result<()> {
    let transport = env::var("MCPFABRIC_TRANSPORT")
        .unwrap_or_else(|_| "stdio".into())
        .to_lowercase();
    let mut args = env::args().skip(1);
    let command = args.next().unwrap_or(transport);
    if command == "--help" || command == "-h" {
        println!(
            "mcbridge [serve | stdio]\n  serve  Start the local industrial monitor, web UI and streamable HTTP MCP\n  stdio  Start MCP over standard I/O, with monitoring data from the daemon"
        );
        return Ok(());
    }
    anyhow::ensure!(args.next().is_none(), "Unexpected command arguments");
    let bridge = Bridge::from_env()?;
    let catalogue = Arc::new(mcp::Catalogue::load()?);
    let extensions = Extensions::new(&bridge, &catalogue);
    let port = env::var("MCPFABRIC_HTTP_PORT")
        .ok()
        .map(|v| v.parse())
        .transpose()
        .context("Invalid MCPFABRIC_HTTP_PORT")?
        .unwrap_or(25600);
    match command.as_str() {
        "stdio" => {
            let server = Mcp::new(
                bridge,
                catalogue,
                extensions,
                FactoryAccess::remote(port)?,
                true,
            );
            let running = server.clone().serve(rmcp::transport::stdio()).await?;
            running.waiting().await?;
            server.close().await;
        }
        "serve" | "http" => {
            anyhow::ensure!(port != 0, "The local MCP HTTP port must be nonzero");
            let listener = tokio::net::TcpListener::bind((Ipv4Addr::LOCALHOST, port)).await?;
            let (monitor, factory) = Monitor::open()?;
            let worker = tokio::spawn(monitor.run(bridge.clone()));
            eprintln!("[mcbridge] http://127.0.0.1:{port}/ · MCP /mcp");
            let web = web::router(bridge, catalogue, extensions, factory, port);
            let result = axum::serve(listener, web)
                .with_graceful_shutdown(async {
                    let _ = tokio::signal::ctrl_c().await;
                })
                .await;
            worker.abort();
            result?;
        }
        _ => bail!("Use mcbridge serve or mcbridge stdio"),
    }
    Ok(())
}
