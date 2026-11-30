use anyhow::Result;
use serde_json::{Value, json};

use super::store::{now_ms, short_id};
use super::{Runtime, array, number, text, tools::local_map};

pub const URI: &str = "ui://mcpfabric/dashboard.html";
pub const MIME: &str = "text/html;profile=mcp-app";
pub const HTML: &str = include_str!("../../web/agent-dashboard.html");

fn open(status: &Value) -> bool {
    matches!(text(status), "pending" | "active" | "blocked")
}

fn rows(goals: &[Value], next: &Value) -> Vec<Value> {
    fn walk(goals: &[Value], parent: &Value, depth: usize, next: &Value, rows: &mut Vec<Value>) {
        let mut siblings = goals
            .iter()
            .filter(|g| g["parentId"] == *parent)
            .collect::<Vec<_>>();
        siblings.sort_by_key(|g| {
            (
                -g["priority"].as_i64().unwrap_or_default(),
                g["id"].as_i64(),
            )
        });
        for goal in siblings {
            if rows.len() >= 30 {
                break;
            }
            if depth == 0
                && !open(&goal["status"])
                && now_ms() - goal["updatedAt"].as_i64().unwrap_or_default() > 6 * 3_600_000
            {
                continue;
            }
            rows.push(json!({
                "id":goal["id"], "title":goal["title"], "status":goal["status"],
                "depth":depth, "next":goal["id"] == *next,
            }));
            walk(goals, &goal["id"], depth + 1, next, rows);
        }
    }
    let mut rows = Vec::new();
    walk(goals, &Value::Null, 0, next, &mut rows);
    rows
}

pub async fn snapshot(rt: &Runtime) -> Result<(String, Value)> {
    let world = rt.world().await?;
    let (player, at) = rt.here().await?;
    let counts = rt.item_counts().await.unwrap_or_default();
    let status = rt
        .bridge
        .call("info.status", json!({}))
        .await
        .unwrap_or_default();
    let mut inventory = counts
        .as_object()
        .into_iter()
        .flatten()
        .map(|(id, count)| json!({"id":short_id(id), "count":count}))
        .collect::<Vec<_>>();
    inventory.sort_by_key(|item| -item["count"].as_i64().unwrap_or_default());
    inventory.truncate(36);
    let (goals, map) = rt.store(|store| {
        let next = store.goal_next(&world)?.unwrap_or_default();
        let goals = rows(&store.goal_all(&world)?, &next["goal"]["id"]);
        Ok((goals, local_map(store, &world, &at, 8)?))
    })?;
    let map = map.lines().collect::<Vec<_>>();
    let job = rt.jobs.running().map(|job| job.format());
    let mut snapshot = json!({
        "world":world, "at":{"dim":at["dim"],"x":number(&at["x"]).floor() as i64,
            "y":number(&at["y"]).floor() as i64,"z":number(&at["z"]).floor() as i64},
        "health":player["health"], "maxHealth":player["maxHealth"], "food":player["food"],
        "gameMode":player["gameMode"], "inventory":inventory, "goals":goals, "job":job,
        "map":{"header":map.first(),"rows":map.iter().skip(1).take(map.len().saturating_sub(2)).collect::<Vec<_>>(),
            "legend":map.last()},
        "takenAt":now_ms(),
    });
    if status["aiPaused"].is_boolean() {
        snapshot["aiPaused"] = status["aiPaused"].clone();
    }
    let open_count = array(&snapshot["goals"])
        .iter()
        .filter(|g| open(&g["status"]))
        .count();
    let at = &snapshot["at"];
    let summary = format!(
        "dashboard · world {world} · {} {} {} {}\nhealth {:.0}/{:.0} · food {} · {}{}\n{open_count} open goals · {}",
        at["x"],
        at["y"],
        at["z"],
        short_id(text(&at["dim"])),
        number(&snapshot["health"]),
        number(&snapshot["maxHealth"]),
        snapshot["food"],
        text(&snapshot["gameMode"]),
        if snapshot["aiPaused"] == true {
            " · AI paused by the player"
        } else {
            ""
        },
        job.as_deref()
            .and_then(|job| job.lines().next())
            .unwrap_or("no job running"),
    );
    Ok((summary, snapshot))
}

pub async fn stop(rt: &Runtime) -> String {
    let job = rt.jobs.cancel(None, None).await;
    let invoke = |method| rt.bridge.call(method, json!({}));
    let (nav, keys, mining, supervised) = tokio::join!(
        invoke("nav.stop"),
        invoke("control.stop"),
        invoke("interact.stopBreaking"),
        invoke("supervised.stop"),
    );
    let failures = [nav, keys, mining, supervised]
        .iter()
        .filter(|result| result.is_err())
        .count();
    let job = job
        .map(|job| format!(" job #{} ({})", job.id, job.kind))
        .unwrap_or_default();
    let failures = if failures > 0 {
        format!(" ({failures} of 4 stop calls failed; is the game running?)")
    } else {
        String::new()
    };
    format!("Stopped{job}: movement, navigation and mining released{failures}.")
}
