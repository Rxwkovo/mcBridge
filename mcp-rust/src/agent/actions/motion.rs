use std::collections::HashSet;

use super::*;
use crate::agent::store::fmt_pos;

const SEGMENT: f64 = 40.0;
const BURIED_RANGE: f64 = 16.0;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct NavStatus {
    active: bool,
    state: String,
    remaining_nodes: Option<u64>,
    #[serde(rename = "move")]
    move_kind: Option<String>,
    distance: Option<f64>,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct TravelOptions {
    allow_dig: bool,
    allow_pillar: bool,
    allow_swim: bool,
    sprint: bool,
    reach: f64,
    min_health: f64,
}

impl Default for TravelOptions {
    fn default() -> Self {
        Self {
            allow_dig: true,
            allow_pillar: true,
            allow_swim: true,
            sprint: false,
            reach: 2.0,
            min_health: 6.0,
        }
    }
}

impl TravelOptions {
    fn no_route(self) -> String {
        let off = [
            (self.allow_dig, "digging"),
            (self.allow_swim, "swimming"),
            (self.allow_pillar, "pillaring"),
        ]
        .into_iter()
        .filter_map(|(allowed, name)| (!allowed).then_some(name))
        .collect::<Vec<_>>();
        if off.is_empty() {
            return "even digging, swimming and pillaring (needs cobblestone/dirt in the hotbar) found no way — pick another route".into();
        }
        let pronoun = if off.len() > 1 { "them" } else { "it" };
        format!(
            "{} not allowed — allow {pronoun}, pick another route or clear the way",
            off.join(", ")
        )
    }
}

#[derive(Default)]
struct Guard {
    last: Option<Instant>,
}

impl Guard {
    async fn check(&mut self, bridge: &Bridge, ctx: &Context) -> Result<bool> {
        ctx.checkpoint()?;
        if self
            .last
            .is_some_and(|last| last.elapsed() < Duration::from_millis(650))
        {
            return Ok(false);
        }
        self.last = Some(Instant::now());
        let Ok(nearby) = entities(bridge, 5, "hostile").await else {
            return Ok(false);
        };
        let Some(target) = nearby
            .into_iter()
            .find(|m| m.distance <= 3.2 && !m.entity_type.contains("creeper"))
        else {
            return Ok(false);
        };
        ctx.checkpoint()?;
        if let Ok(result) = bridge
            .call("interact.attackEntity", json!({ "uuid": target.uuid }))
            .await
            && result["ok"].as_bool() != Some(false)
        {
            ctx.log(format!(
                "hit {} @ {}",
                short_id(&target.entity_type),
                target.pos.display()
            ));
            return Ok(true);
        }
        Ok(false)
    }
}

async fn wait_navigation(bridge: &Bridge, ctx: &Context, timeout_ms: u64) -> Result<String> {
    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    let mut guard = Guard::default();
    let mut best = f64::INFINITY;
    let mut remaining = u64::MAX;
    let mut last_progress = Instant::now();
    loop {
        ctx.sleep(250).await?;
        if guard.check(bridge, ctx).await? {
            last_progress = Instant::now();
        }
        let state: NavStatus = serde_json::from_value(bridge.call("nav.status", json!({})).await?)?;
        if !state.active {
            return Ok(state.state);
        }
        let nodes = state.remaining_nodes.unwrap_or(remaining);
        if nodes < remaining || matches!(state.move_kind.as_deref(), Some("dig" | "pillar")) {
            remaining = remaining.min(nodes);
            last_progress = Instant::now();
        }
        if let Some(distance) = state.distance {
            if distance < best - 0.3 {
                best = distance;
                last_progress = Instant::now();
            } else if last_progress.elapsed() > Duration::from_secs(8) {
                bridge.call("nav.stop", json!({})).await?;
                return Ok("stuck".into());
            }
        }
        if Instant::now() > deadline {
            bridge.call("nav.stop", json!({})).await?;
            return Ok("timeout".into());
        }
    }
}

struct Waypoint {
    pos: Pos,
    reach: f64,
}

fn waypoints(
    rt: &Runtime,
    world: &str,
    player: &SelfState,
    target: Pos,
    reach: f64,
) -> Result<Vec<Waypoint>> {
    let pos = player.pos;
    let distance = pos.horizontal(target);
    let mut out = Vec::new();
    if distance <= SEGMENT {
        out.push(Waypoint { pos: target, reach });
    }
    if distance < 1.0 {
        return Ok(out);
    }
    let dx = (target.x - pos.x) / distance;
    let dz = (target.z - pos.z) / distance;
    let lengths = if distance <= SEGMENT {
        &[distance * 0.6][..]
    } else {
        &[SEGMENT, SEGMENT * 0.5][..]
    };
    let mut seen = out.iter().map(|w| w.pos.key()).collect::<HashSet<_>>();
    rt.store(|store| {
        for length in lengths {
            for degrees in [0.0_f64, 35.0, -35.0, 70.0, -70.0] {
                let (sin, cos) = degrees.to_radians().sin_cos();
                let x = pos.x + (dx * cos - dz * sin) * length;
                let z = pos.z + (dx * sin + dz * cos) * length;
                let mut at = Pos {
                    x: x.floor(),
                    y: pos.y.floor(),
                    z: z.floor(),
                };
                let (cx, cz) = at.chunk();
                let y = store
                    .map_get(world, &player.dimension, cx, cz)?
                    .and_then(|c| c["y"].as_f64());
                let snap = y.filter(|&y| (y - pos.y).abs() <= 6.0);
                if let Some(y) = snap {
                    let center = Pos {
                        x: cx as f64 * 16.0 + 8.0,
                        y,
                        z: cz as f64 * 16.0 + 8.0,
                    };
                    if center.horizontal(target) < distance - 4.0 {
                        at = center;
                    }
                }
                if at.horizontal(target) < distance - 2.0 && seen.insert(at.key()) {
                    out.push(Waypoint {
                        pos: at,
                        reach: if snap.is_some() { 4.0 } else { 6.0 },
                    });
                }
                if out.len() == 10 {
                    return Ok(());
                }
            }
        }
        Ok(())
    })?;
    Ok(out)
}

pub(in crate::agent) async fn resolve_travel(
    rt: &Runtime,
    args: &Value,
) -> Result<(Value, String)> {
    let world = rt.world().await?;
    let mut target = args.clone();
    let label;
    if let Some(id) = args["place"].as_i64() {
        let memory = rt
            .store(|store| store.memory_get(&world, id))?
            .filter(|m| m["pos"].is_object())
            .ok_or_else(|| anyhow!("#{id} is not a remembered place"))?;
        for (key, value) in memory["pos"].as_object().expect("position was checked") {
            target[key] = value.clone();
        }
        label = format!("#{id} {}", text(&memory["title"]));
    } else if let (Some(x), Some(z)) = (args["x"].as_f64(), args["z"].as_f64()) {
        let y = match args["y"].as_f64() {
            Some(y) => y,
            None => {
                let (_, at) = rt.here().await?;
                let (cx, cz) = (Pos { x, y: 0.0, z }).chunk();
                rt.store(|store| store.map_get(&world, text(&at["dim"]), cx, cz))?
                    .and_then(|chunk| chunk["y"].as_f64())
                    .or_else(|| at["y"].as_f64())
                    .ok_or_else(|| anyhow!("player height is unavailable"))?
            }
        };
        target["y"] = json!(y);
        label = Pos { x, y, z }.display();
    } else {
        bail!("give x and z (and optionally y), or place");
    }
    Ok((target, label))
}

pub(super) async fn travel(rt: &Runtime, ctx: &Context, args: &Value) -> Result<String> {
    let target: Pos = serde_json::from_value(args.clone())?;
    let options: TravelOptions = serde_json::from_value(args.clone())?;
    travel_to(rt, ctx, target, args["dim"].as_str(), options).await
}

pub(super) async fn travel_near(
    rt: &Runtime,
    ctx: &Context,
    target: Pos,
    reach: f64,
) -> Result<String> {
    travel_to(
        rt,
        ctx,
        target,
        None,
        TravelOptions {
            reach,
            ..TravelOptions::default()
        },
    )
    .await
}

async fn travel_to(
    rt: &Runtime,
    ctx: &Context,
    target: Pos,
    dim: Option<&str>,
    options: TravelOptions,
) -> Result<String> {
    let world = rt.world().await?;
    let first = player(&rt.bridge).await?;
    if let Some(dim) = dim.filter(|&dim| dim != first.dimension) {
        bail!(
            "target is in {dim} but you are in {}; use a portal first",
            first.dimension
        );
    }
    let mut failures = 0;
    let mut segments = 0;
    let mut failed = HashSet::new();
    for _ in 0..300 {
        ctx.checkpoint()?;
        let player = vitals(&rt.bridge, options.min_health).await?;
        let left = player.pos.distance(target);
        ctx.progress(format!("{} to {}", fmt_distance(left), target.display()));
        if left <= options.reach + 0.75 {
            let plural = if segments == 1 { "" } else { "s" };
            return Ok(format!(
                "arrived near {} after {segments} segment{plural}",
                target.display()
            ));
        }
        let candidates = waypoints(rt, &world, &player, target, options.reach)?;
        let mut started = None;
        for candidate in &candidates {
            ctx.checkpoint()?;
            let pos = candidate.pos;
            if failed.contains(&pos.key()) {
                continue;
            }
            let params = json!({
                "x": pos.x, "y": pos.y, "z": pos.z, "reachRadius": candidate.reach, "timeoutSeconds": 90,
                "sprint": options.sprint, "allowDig": options.allow_dig,
                "allowPillar": options.allow_pillar, "allowSwim": options.allow_swim,
            });
            match rt.bridge.call("nav.pathTo", params).await {
                Ok(_) => {
                    started = Some(pos);
                    break;
                }
                Err(err) if no_path(&err) => {
                    failed.insert(pos.key());
                }
                Err(err) => return Err(err.into()),
            }
        }
        let Some(started) = started else {
            failures += 1;
            ctx.log(format!(
                "no path from {} ({} waypoints tried)",
                player.pos.display(),
                candidates.len()
            ));
            if failures >= 3 {
                bail!(
                    "no route toward {} from {}: {}",
                    target.display(),
                    player.pos.display(),
                    options.no_route()
                );
            }
            ctx.sleep(400).await?;
            continue;
        };
        let end = wait_navigation(&rt.bridge, ctx, 95_000).await?;
        segments += 1;
        if end == "reached" {
            failures = 0;
            failed.clear();
        } else {
            failed.insert(started.key());
            failures += 1;
            ctx.log(format!("segment toward {} ended: {end}", started.display()));
            if failures >= 4 {
                bail!(
                    "navigation keeps failing near {} ({end})",
                    player.pos.display()
                );
            }
        }
        if segments % 3 == 0 {
            let _ = rt.observe(&json!({ "radius": 6 })).await;
        }
    }
    bail!("gave up after {segments} segments")
}

fn explore_report(
    report: &Value,
    places: &mut Vec<Value>,
    rare: &mut Counts,
    new_chunks: &mut u64,
    include_ore: bool,
) {
    *new_chunks += report["newChunks"].as_u64().unwrap_or_default();
    places.extend(list(&report["added"]).iter().cloned());
    if include_ore && let Some(resources) = report["resources"].as_object() {
        for (id, n) in resources {
            if id.ends_with("_ore") || id.ends_with("ancient_debris") {
                let maximum = count(rare, id).max(n.as_u64().unwrap_or_default());
                set_count(rare, id, maximum);
            }
        }
    }
}

fn explore_summary(
    why: &str,
    travelled: u64,
    new_chunks: u64,
    places: &[Value],
    rare: &Counts,
) -> String {
    let plural = if travelled == 1 { "" } else { "s" };
    let mut output = format!("{why}: {travelled} leg{plural}, +{new_chunks} chunks mapped");
    if !places.is_empty() {
        let places = places
            .iter()
            .take(15)
            .map(|m| {
                let pos = if m["pos"].is_null() {
                    "?".into()
                } else {
                    fmt_pos(&m["pos"])
                };
                format!("#{} {} @ {pos}", m["id"], text(&m["title"]))
            })
            .collect::<Vec<_>>()
            .join(" · ");
        output.push_str(&format!("\nnew places: {places}"));
    }
    if !rare.is_empty() {
        output.push_str(&format!("\nores seen: {}", format_item_list(rare, 24)));
    }
    output
}

pub(super) async fn explore(rt: &Runtime, ctx: &Context, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    let legs = args["legs"].as_u64().unwrap_or(4);
    let radius = args["radius"].as_u64().unwrap_or(48);
    let min_health = args["minHealth"].as_f64().unwrap_or(6.0);
    let mut places = Vec::new();
    let mut rare = Vec::new();
    let mut new_chunks = 0;
    let mut travelled = 0;
    for leg in 0..legs {
        ctx.checkpoint()?;
        let (_, _, report, at) = rt.observe(&json!({ "radius": 8 })).await?;
        explore_report(&report, &mut places, &mut rare, &mut new_chunks, true);
        let dim = text(&at["dim"]);
        let blocked_key = format!("explore.blocked.{dim}");
        let heading_key = format!("explore.heading.{dim}");
        let (mut blocked, next) = rt.store(|store| {
            let blocked = store
                .kv_get(&world, &blocked_key)?
                .and_then(|v| v.as_array().cloned())
                .unwrap_or_default();
            let mut options = json!({ "radius": radius });
            if let Some(heading) = store.kv_get(&world, &heading_key)? {
                options["heading"] = heading;
            }
            let next = store
                .map_frontier(&world, dim, &at, &options)?
                .into_iter()
                .find(|f| {
                    let key = format!("{},{}", f["cx"], f["cz"]);
                    !blocked.iter().any(|b| b.as_str() == Some(&key))
                });
            Ok((blocked, next))
        })?;
        let Some(next) = next else {
            return Ok(explore_summary(
                &format!("nothing left to explore within {radius} chunks"),
                travelled,
                new_chunks,
                &places,
                &rare,
            ));
        };
        let target: Pos = serde_json::from_value(next["target"].clone())?;
        let origin: Pos = serde_json::from_value(at.clone())?;
        rt.store(|store| {
            store.kv_set(
                &world,
                &heading_key,
                &json!({ "dx": target.x - origin.x, "dz": target.z - origin.z }),
            )
        })?;
        ctx.progress(format!(
            "leg {}/{legs} → {} (frontier chunk {},{})",
            leg + 1,
            target.display(),
            next["cx"],
            next["cz"]
        ));
        match travel_to(
            rt,
            ctx,
            target,
            None,
            TravelOptions {
                reach: 4.0,
                min_health,
                ..TravelOptions::default()
            },
        )
        .await
        {
            Ok(_) => travelled += 1,
            Err(err) => {
                ctx.checkpoint()?;
                let why = err.to_string();
                if !["no route", "navigation keeps failing", "gave up"]
                    .iter()
                    .any(|prefix| why.starts_with(prefix))
                {
                    return Err(err);
                }
                blocked.push(json!(format!("{},{}", next["cx"], next["cz"])));
                blocked.drain(..blocked.len().saturating_sub(500));
                rt.store(|store| store.kv_set(&world, &blocked_key, &Value::Array(blocked)))?;
                ctx.log(format!(
                    "frontier {},{} unreachable: {why}",
                    next["cx"], next["cz"]
                ));
            }
        }
    }
    let (_, _, report, _) = rt.observe(&json!({ "radius": 8 })).await?;
    explore_report(&report, &mut places, &mut rare, &mut new_chunks, false);
    Ok(explore_summary(
        "done", travelled, new_chunks, &places, &rare,
    ))
}

fn total(counts: &Counts) -> u64 {
    counts.iter().map(|(_, n)| *n).sum()
}

async fn collect_summary(
    bridge: &Bridge,
    prefix: &str,
    before: &Counts,
    broken: u64,
    quantity: u64,
    what: &str,
) -> Result<String> {
    let delta = item_counts(bridge)
        .await?
        .into_iter()
        .filter_map(|(id, n)| {
            let diff = n.saturating_sub(count(before, &id));
            (diff > 0).then_some((id, diff))
        })
        .collect::<Vec<_>>();
    let gained = if delta.is_empty() {
        "nothing".into()
    } else {
        format_item_list(&delta, 24)
    };
    Ok(format!(
        "{prefix}: broke {broken}/{quantity} {what}; inventory +{gained}"
    ))
}

pub(super) async fn collect(rt: &Runtime, ctx: &Context, args: &Value) -> Result<String> {
    let bridge = &rt.bridge;
    let ids = list(&args["blocks"])
        .iter()
        .map(|item| full_id(text(item)))
        .collect::<Vec<_>>();
    let quantity = args["count"].as_u64().unwrap_or(1);
    let radius = args["radius"].as_f64().unwrap_or(48.0);
    let dig = args["dig"].as_bool().unwrap_or(true);
    let min_health = args["minHealth"].as_f64().unwrap_or(6.0);
    let deadline = Instant::now() + Duration::from_secs(args["maxSeconds"].as_u64().unwrap_or(300));
    let before = item_counts(bridge).await?;
    let mut skip = HashSet::new();
    let mut broken = 0;
    let mut misses = 0;
    let what = ids
        .iter()
        .map(|item| short_id(item))
        .collect::<Vec<_>>()
        .join("/");
    let mut guard = Guard::default();
    let mut mined = Vec::new();

    while broken < quantity {
        ctx.checkpoint()?;
        if Instant::now() > deadline {
            bail!(
                "{}",
                collect_summary(
                    bridge,
                    "time limit reached",
                    &before,
                    broken,
                    quantity,
                    &what
                )
                .await?
            );
        }
        guard.check(bridge, ctx).await?;
        let state = vitals(bridge, min_health).await?;
        let eye = state.pos.eye();
        let (_, scan, _, _) = rt.observe(&json!({ "radius": (radius / 16.0).ceil().max(1.0) as u64, "find": ids, "findLimit": 64 })).await?;
        let candidates = found(&scan)?
            .into_iter()
            .filter(|b| !skip.contains(&b.pos.key()) && b.pos.distance(state.pos) <= radius)
            .collect::<Vec<_>>();
        let by_distance = |b: &&Found, c: &&Found| {
            eye.distance(b.pos.center())
                .total_cmp(&eye.distance(c.pos.center()))
        };
        let exposed = candidates
            .iter()
            .filter(|b| b.exposed != Some(false))
            .min_by(by_distance);
        let buried = if dig {
            candidates
                .iter()
                .filter(|b| b.exposed == Some(false) && b.pos.distance(state.pos) <= BURIED_RANGE)
                .min_by(by_distance)
        } else {
            None
        };
        let tunnel = exposed.is_none() && buried.is_some();
        let Some(block) = exposed.or(buried).map(|b| b.pos) else {
            let reason = if let Some(far) = candidates.first() {
                let hint = if dig {
                    "none within 16m to tunnel to — travel_to closer first"
                } else {
                    "and digging is off — dig toward it"
                };
                format!(
                    "only buried {what} left within {radius}m ({}, e.g. {}), {hint}",
                    candidates.len(),
                    far.pos.display()
                )
            } else {
                format!("no {what} within {radius}m — explore, or recall where you saw some")
            };
            bail!(
                "{}",
                collect_summary(bridge, &reason, &before, broken, quantity, &what).await?
            );
        };
        let Some(probe) = blocks(bridge, &[block], true)
            .await?
            .into_iter()
            .next()
            .filter(|b| b.loaded && !b.air && b.id.as_ref().is_some_and(|id| ids.contains(id)))
        else {
            skip.insert(block.key());
            continue;
        };
        let id = probe.id.as_deref().expect("block id was checked");
        if probe.can_harvest == Some(false) {
            let reason = format!(
                "{} drops nothing without the right tool, and no hotbar item can harvest it",
                short_id(id)
            );
            bail!(
                "{}",
                collect_summary(bridge, &reason, &before, broken, quantity, &what).await?
            );
        }
        ctx.checkpoint()?;
        if let Some(slot) = probe.best_slot.filter(|&slot| slot != state.selected_slot) {
            bridge
                .call("inventory.selectHotbar", json!({ "slot": slot }))
                .await?;
        }
        let center = block.center();
        let approach = if tunnel {
            state.pos.horizontal(center) > 1.6 || (state.pos.y - block.y).abs() > 1.5
        } else {
            eye.distance(center) > REACH - 0.3
        };
        if approach {
            let (verb, reach, timeout, wait) = if tunnel {
                ("tunnelling", 1.5, 90, 95_000)
            } else {
                ("walking", 3.5, 40, 45_000)
            };
            ctx.progress(format!("{verb} to {} @ {}", short_id(id), block.display()));
            ctx.checkpoint()?;
            match bridge.call("nav.pathTo", json!({
                "x": block.x, "y": block.y, "z": block.z, "reachRadius": reach, "timeoutSeconds": timeout, "allowDig": dig
            })).await {
                Ok(_) => { wait_navigation(bridge, ctx, wait).await?; }
                Err(err) if no_path(&err) => {}
                Err(err) => return Err(err.into()),
            }
            if player(bridge).await?.pos.eye().distance(center) > REACH - 0.2 {
                skip.insert(block.key());
                misses += 1;
                if misses > 10 {
                    bail!(
                        "{}",
                        collect_summary(
                            bridge,
                            "too many unreachable targets",
                            &before,
                            broken,
                            quantity,
                            &what
                        )
                        .await?
                    );
                }
                ctx.log(format!("could not get within reach of {}", block.display()));
                continue;
            }
        }

        ctx.progress(format!(
            "mining {} @ {} ({broken}/{quantity})",
            short_id(id),
            block.display()
        ));
        let carried = total(&item_counts(bridge).await?);
        ctx.checkpoint()?;
        bridge.call("control.lookAt", json!(center)).await?;
        ctx.checkpoint()?;
        bridge
            .call(
                "interact.breakBlock",
                json!({ "x": block.x, "y": block.y, "z": block.z, "mode": "survival" }),
            )
            .await?;
        let limit = (3_000.0 + probe.hardness.unwrap_or(1.0) * 6_000.0).clamp(0.0, 30_000.0) as u64;
        let deadline = Instant::now() + Duration::from_millis(limit);
        let did_break = loop {
            guard.check(bridge, ctx).await?;
            let changed = blocks(bridge, &[block], false)
                .await?
                .first()
                .is_some_and(|b| b.air || b.id.as_deref() != Some(id));
            if changed || Instant::now() >= deadline {
                break changed;
            }
            ctx.sleep(200).await?;
        };
        if !did_break {
            let _ = bridge.call("interact.stopBreaking", json!({})).await;
            skip.insert(block.key());
            ctx.log(format!(
                "{} @ {} did not break in {:.0}s",
                short_id(id),
                block.display(),
                limit as f64 / 1_000.0
            ));
            misses += 1;
            if misses > 10 {
                bail!(
                    "{}",
                    collect_summary(
                        bridge,
                        "too many blocks would not break",
                        &before,
                        broken,
                        quantity,
                        &what
                    )
                    .await?
                );
            }
            continue;
        }
        broken += 1;
        mined.push(block);
        ctx.log(format!("broke {} @ {}", short_id(id), block.display()));
        pick_up_drops(bridge, ctx, &[block], carried, 3, false).await?;
    }
    if !mined.is_empty() {
        pick_up_drops(
            bridge,
            ctx,
            &mined,
            total(&item_counts(bridge).await?),
            8,
            true,
        )
        .await?;
    }
    collect_summary(bridge, "done", &before, broken, quantity, &what).await
}

async fn pick_up_drops(
    bridge: &Bridge,
    ctx: &Context,
    spots: &[Pos],
    mut carried: u64,
    max_walks: usize,
    wait_for_spawn: bool,
) -> Result<bool> {
    let mut got = false;
    for _ in 0..max_walks {
        let mut drop = None;
        let attempts = if wait_for_spawn && !got { 3 } else { 1 };
        for attempt in 0..attempts {
            ctx.checkpoint()?;
            let Ok(nearby) = entities(bridge, 16, "item").await else {
                return Ok(got);
            };
            drop = nearby.into_iter().find(|e| {
                spots.iter().any(|spot| {
                    e.pos.horizontal(spot.center()) <= 4.0 && (e.pos.y - spot.y).abs() <= 4.0
                })
            });
            if drop.is_some() {
                break;
            }
            if attempt + 1 < attempts {
                ctx.sleep(250).await?;
            }
        }
        let Some(drop) = drop else { return Ok(got) };
        ctx.checkpoint()?;
        match bridge.call("nav.pathTo", json!({
            "x": drop.pos.x.floor(), "y": (drop.pos.y + 0.2).floor(), "z": drop.pos.z.floor(),
            "reachRadius": 0.5, "timeoutSeconds": 10, "allowDig": false, "allowPillar": false,
        })).await {
            Ok(_) => { wait_navigation(bridge, ctx, 12_000).await?; }
            Err(err) if no_path(&err) => {}
            Err(err) => return Err(err.into()),
        }
        let more = wait_for(Some(ctx), 1_500, 250, || async {
            let new_total = total(&item_counts(bridge).await?);
            Ok((new_total > carried).then_some(new_total))
        })
        .await?;
        if let Some(new_total) = more {
            got = true;
            carried = new_total;
        }
    }
    Ok(got)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::jobs::Jobs;
    use axum::{Json, Router, routing::post};
    use futures_util::FutureExt;
    use std::sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    };
    use tokio_util::sync::CancellationToken;

    #[tokio::test]
    async fn absent_drops_are_probed_once_per_block_and_retried_at_the_final_sweep() {
        let count = Arc::new(AtomicUsize::new(0));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let app = Router::new().route(
            "/rpc",
            post({
                let count = count.clone();
                move |Json(request): Json<Value>| {
                    let count = count.clone();
                    async move {
                        assert_eq!(request["method"], "perception.entities");
                        count.fetch_add(1, Ordering::Relaxed);
                        Json(json!({"ok": true, "result": {"entities": []}}))
                    }
                }
            }),
        );
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        let bridge = Bridge::new(&url, None, None, Duration::from_secs(3)).unwrap();
        let jobs = Jobs::new(Arc::new(|_| {}), Arc::new(|| async {}.boxed()));
        let activity = CancellationToken::new();
        let job = jobs
            .start(
                "fixture".into(),
                "drop probes".into(),
                1,
                &activity,
                move |ctx| async move {
                    let spots = [Pos {
                        x: 0.0,
                        y: 64.0,
                        z: 0.0,
                    }];
                    assert!(!pick_up_drops(&bridge, &ctx, &spots, 0, 3, false).await?);
                    assert_eq!(count.load(Ordering::Relaxed), 1);
                    assert!(!pick_up_drops(&bridge, &ctx, &spots, 0, 8, true).await?);
                    assert_eq!(count.load(Ordering::Relaxed), 4);
                    Ok("verified".into())
                },
            )
            .unwrap();
        let done = jobs.wait(Some(job.id), 5_000, Some(1)).await.unwrap();
        assert_eq!(done.result.as_deref(), Some("verified"));
        server.abort();
    }
}
