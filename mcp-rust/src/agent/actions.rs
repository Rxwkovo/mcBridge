mod craft;
mod motion;
mod planner;

use std::{future::Future, time::Duration};

use anyhow::{Result, anyhow, bail};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::time::{Instant, sleep};

use crate::bridge::{Bridge, BridgeError};

use super::{
    Runtime,
    jobs::Context,
    store::{fmt_distance, short_id},
};

pub(super) use motion::resolve_travel;
pub(super) use planner::{get_recipes, plan_craft};

const REACH: f64 = 4.5;
type Counts = Vec<(String, u64)>;

#[derive(Debug, Clone, Copy, Deserialize, Serialize)]
struct Pos {
    x: f64,
    y: f64,
    z: f64,
}

impl Pos {
    fn eye(self) -> Self {
        Self {
            y: self.y + 1.62,
            ..self
        }
    }

    fn center(self) -> Self {
        Self {
            x: self.x + 0.5,
            y: self.y + 0.5,
            z: self.z + 0.5,
        }
    }

    fn horizontal(self, other: Self) -> f64 {
        (self.x - other.x).hypot(self.z - other.z)
    }

    fn distance(self, other: Self) -> f64 {
        self.horizontal(other).hypot(self.y - other.y)
    }

    fn chunk(self) -> (i64, i64) {
        (
            (self.x / 16.0).floor() as i64,
            (self.z / 16.0).floor() as i64,
        )
    }

    fn key(self) -> (i64, i64, i64) {
        (
            self.x.floor() as i64,
            self.y.floor() as i64,
            self.z.floor() as i64,
        )
    }

    fn display(self) -> String {
        let round = |n: f64| (n + 0.5).floor() as i64;
        format!("{} {} {}", round(self.x), round(self.y), round(self.z))
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SelfState {
    #[serde(flatten)]
    pos: Pos,
    dimension: String,
    health: f64,
    max_health: f64,
    selected_slot: u64,
}

#[derive(Deserialize)]
struct Item {
    slot: u64,
    id: String,
    count: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Inventory {
    hotbar: Vec<Item>,
    main: Vec<Item>,
    selected_slot: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Probe {
    #[serde(flatten)]
    pos: Pos,
    loaded: bool,
    #[serde(default)]
    air: bool,
    id: Option<String>,
    hardness: Option<f64>,
    best_slot: Option<u64>,
    can_harvest: Option<bool>,
}

#[derive(Deserialize)]
struct Entity {
    #[serde(flatten)]
    pos: Pos,
    uuid: String,
    #[serde(rename = "type")]
    entity_type: String,
    distance: f64,
}

#[derive(Deserialize)]
struct Found {
    #[serde(flatten)]
    pos: Pos,
    exposed: Option<bool>,
}

async fn player(bridge: &Bridge) -> Result<SelfState> {
    Ok(serde_json::from_value(
        bridge.call("player.getState", json!({})).await?,
    )?)
}

async fn inventory(bridge: &Bridge) -> Result<Inventory> {
    Ok(serde_json::from_value(
        bridge.call("player.getInventory", json!({})).await?,
    )?)
}

async fn item_counts(bridge: &Bridge) -> Result<Counts> {
    let inventory = inventory(bridge).await?;
    let mut counts = Vec::new();
    for item in inventory.hotbar.into_iter().chain(inventory.main) {
        add_count(&mut counts, &item.id, item.count);
    }
    Ok(counts)
}

fn count(counts: &Counts, id: &str) -> u64 {
    counts
        .iter()
        .find(|(key, _)| key == id)
        .map_or(0, |(_, n)| *n)
}

fn set_count(counts: &mut Counts, id: &str, n: u64) {
    if let Some((_, value)) = counts.iter_mut().find(|(key, _)| key == id) {
        *value = n;
    } else {
        counts.push((id.to_owned(), n));
    }
}

fn add_count(counts: &mut Counts, id: &str, n: u64) {
    set_count(counts, id, count(counts, id).saturating_add(n));
}

fn format_counts(counts: &Counts) -> String {
    counts
        .iter()
        .map(|(id, n)| format!("{}×{n}", short_id(id)))
        .collect::<Vec<_>>()
        .join(" ")
}

fn format_item_list(counts: &Counts, limit: usize) -> String {
    let mut positive = counts.iter().filter(|(_, n)| *n > 0).collect::<Vec<_>>();
    positive.sort_by(|(_, a), (_, b)| b.cmp(a));
    let mut shown = positive
        .iter()
        .take(limit)
        .map(|(id, n)| format!("{}×{n}", short_id(id)))
        .collect::<Vec<_>>();
    if positive.len() > limit {
        shown.push(format!("+{} more", positive.len() - limit));
    }
    shown.join(" ")
}

fn full_id(id: &str) -> String {
    let id = id.trim().to_lowercase();
    if id.contains(':') {
        id
    } else {
        format!("minecraft:{id}")
    }
}

fn list(value: &Value) -> &[Value] {
    value.as_array().map_or(&[], Vec::as_slice)
}

fn text(value: &Value) -> &str {
    value.as_str().unwrap_or_default()
}

fn found(scan: &Value) -> Result<Vec<Found>> {
    match scan.get("found").filter(|v| !v.is_null()) {
        Some(value) => Ok(serde_json::from_value(value.clone())?),
        None => Ok(Vec::new()),
    }
}

async fn blocks(bridge: &Bridge, positions: &[Pos], tool: bool) -> Result<Vec<Probe>> {
    let mut params = json!({ "positions": positions });
    if tool {
        params["tool"] = json!(true);
    }
    let mut result = bridge.call("perception.blocks", params).await?;
    Ok(serde_json::from_value(result["blocks"].take())?)
}

async fn entities(bridge: &Bridge, radius: u64, kind: &str) -> Result<Vec<Entity>> {
    let mut result = bridge
        .call(
            "perception.entities",
            json!({ "radius": radius, "kinds": [kind] }),
        )
        .await?;
    Ok(serde_json::from_value(result["entities"].take())?)
}

async fn vitals(bridge: &Bridge, min_health: f64) -> Result<SelfState> {
    let state = player(bridge).await?;
    if state.health <= min_health {
        bail!(
            "stopped for safety: health {:.0}/{:.0} (limit {min_health}) — retreat, eat or heal first",
            state.health,
            state.max_health
        );
    }
    Ok(state)
}

async fn wait_for<T, F, Fut>(
    ctx: Option<&Context>,
    timeout_ms: u64,
    every_ms: u64,
    mut check: F,
) -> Result<Option<T>>
where
    F: FnMut() -> Fut,
    Fut: Future<Output = Result<Option<T>>>,
{
    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    loop {
        if let Some(ctx) = ctx {
            ctx.checkpoint()?;
        }
        let found = check().await?;
        if found.is_some() || Instant::now() >= deadline {
            return Ok(found);
        }
        if let Some(ctx) = ctx {
            ctx.sleep(every_ms).await?;
        } else {
            sleep(Duration::from_millis(every_ms)).await;
        }
    }
}

fn no_path(error: &BridgeError) -> bool {
    error.code == "not_found"
}

pub(in crate::agent) async fn open_container_at(
    bridge: &Bridge,
    ctx: Option<&Context>,
    pos: &Value,
    world: Option<&str>,
) -> Result<(Value, Value)> {
    let pos: Pos = serde_json::from_value(pos.clone())?;
    let mut result = bridge
        .call("perception.blocks", json!({"positions": [pos]}))
        .await?;
    let probe = result["blocks"]
        .get_mut(0)
        .map(Value::take)
        .unwrap_or(Value::Null);
    let id = text(&probe["id"]);
    if probe["loaded"].as_bool() != Some(true)
        || id.is_empty()
        || probe["air"].as_bool() == Some(true)
    {
        bail!("no block to open at {}", pos.display());
    }
    let player = player(bridge).await?;
    if player.pos.eye().distance(pos.center()) > REACH {
        bail!(
            "{} at {} is out of reach ({}); travel_to it first",
            short_id(id),
            pos.display(),
            fmt_distance(player.pos.distance(pos))
        );
    }
    let scope = world.map_or_else(|| json!({}), |id| json!({"expectedWorldId": id}));
    let current = bridge.call("container.state", scope.clone()).await?;
    if let Some(ctx) = ctx {
        ctx.checkpoint()?;
    }
    if current["open"].as_bool() == Some(true) {
        bridge.call("container.close", scope.clone()).await?;
    }
    bridge.call("control.lookAt", json!(pos.center())).await?;
    if let Some(ctx) = ctx {
        ctx.checkpoint()?;
    }
    let mut params = json!(pos);
    if let Some(id) = world {
        params["expectedWorldId"] = json!(id);
    }
    bridge.call("container.open", params).await?;
    let state = wait_for(ctx, 3_000, 200, || async {
        let state = bridge.call("container.state", scope.clone()).await?;
        Ok((state["open"].as_bool() == Some(true)).then_some(state))
    })
    .await?
    .ok_or_else(|| {
        anyhow!(
            "{} at {} did not open (blocked, locked or not a container)",
            short_id(id),
            pos.display()
        )
    })?;
    Ok((state, probe))
}

pub(super) async fn run(rt: &Runtime, ctx: &Context, kind: &str, args: &Value) -> Result<String> {
    ctx.checkpoint()?;
    match kind {
        "travel" => motion::travel(rt, ctx, args).await,
        "explore" => motion::explore(rt, ctx, args).await,
        "collect" => motion::collect(rt, ctx, args).await,
        "craft" => craft::craft(rt, ctx, args).await,
        other => bail!("unknown action job {other}"),
    }
}
