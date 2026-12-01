use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
};

use anyhow::{Context, Result, bail};
use serde_json::{Value, json};
use tokio_util::sync::CancellationToken;

use super::store::{
    Store, brief_skills, distance, fmt_distance, fmt_items, fmt_pos, fmt_seen, format_goal_tree,
    format_memory, format_observe_report, now_ms, poi_title, short_dim, short_id,
};
use super::{Runtime, actions, array, full_id, item_counts, number, text};
use crate::bridge::BridgeError;

#[derive(Default)]
pub struct Session {
    sent: Mutex<HashMap<i64, i64>>,
}

impl Session {
    fn mark(&self, memory: &Value) {
        self.sent
            .lock()
            .unwrap()
            .insert(int(&memory["id"]), int(&memory["updatedAt"]));
    }

    fn has(&self, memory: &Value) -> bool {
        self.sent.lock().unwrap().get(&int(&memory["id"])) == Some(&int(&memory["updatedAt"]))
    }
}

fn int(value: &Value) -> i64 {
    value.as_i64().unwrap_or_else(|| number(value) as i64)
}

fn nonempty(value: &Value) -> Option<&str> {
    value.as_str().filter(|s| !s.is_empty())
}

fn items_or_empty(value: &Value, limit: usize, empty: &str) -> String {
    let items = fmt_items(value, limit);
    if items.is_empty() {
        empty.into()
    } else {
        items
    }
}

fn open_goal(goal: &Value) -> bool {
    matches!(text(&goal["status"]), "pending" | "active" | "blocked")
}

fn next_goal(goal: Option<Value>, fallback: &str) -> String {
    goal.map_or_else(
        || fallback.into(),
        |g| format!("next: #{} {}", g["goal"]["id"], text(&g["goal"]["title"])),
    )
}

fn memory_text(memory: &Value, distance: Option<f64>) -> String {
    format_memory(memory, distance, false, 160)
}

fn markers(memories: Vec<Value>) -> Value {
    let mut output = Vec::new();
    for memory in memories {
        let pos = &memory["pos"];
        if !pos.is_object() || memory["status"] == "gone" {
            continue;
        }
        let tagged = |s: &str| array(&memory["tags"]).iter().any(|t| t == s);
        let (rank, glyph, label) = if tagged("base") || tagged("home") {
            (0, "B", "base")
        } else if memory["kind"] == "event" && tagged("death") {
            (1, "!", "death")
        } else if tagged("portal") {
            (2, "P", "portal")
        } else if memory["kind"] == "container" {
            (4, "C", "storage")
        } else if tagged("workstation") {
            (5, "W", "workstation")
        } else if memory["kind"] == "place" && memory["auto"] != true {
            (3, "+", "remembered place")
        } else {
            continue;
        };
        output.push((
            rank,
            json!({"x":pos["x"],"z":pos["z"],"glyph":glyph,"label":label}),
        ));
    }
    output.sort_by_key(|(rank, _)| *rank);
    Value::Array(output.into_iter().map(|(_, marker)| marker).collect())
}

fn around(store: &Store, world: &str, at: &Value, span: f64) -> Result<Vec<Value>> {
    let (x, z) = (number(&at["x"]), number(&at["z"]));
    store.memory_in_box(
        world,
        text(&at["dim"]),
        x - span,
        x + span,
        z - span,
        z + span,
    )
}

pub(super) fn local_map(store: &Store, world: &str, at: &Value, radius: i64) -> Result<String> {
    let marks = markers(around(store, world, at, (radius * 16 + 16) as f64)?);
    store.map_render(world, text(&at["dim"]), at, radius, Some(&marks))
}

pub async fn run(
    rt: &Arc<Runtime>,
    session: &Session,
    owner: u64,
    closed: &CancellationToken,
    name: &str,
    args: &Value,
) -> Result<String> {
    match name {
        "agent_brief" => brief(rt, session, owner).await,
        "observe" => observe(rt, args).await,
        "map_view" => {
            let world = rt.world().await?;
            let (_, at) = rt.here().await?;
            rt.store(|store| local_map(store, &world, &at, int(&args["radius"])))
        }
        "surroundings" => surroundings(rt, args).await,
        "remember" => remember(rt, session, args).await,
        "recall" => recall(rt, session, args).await,
        "memory_update" => {
            let world = rt.world().await?;
            let id = int(&args["id"]);
            rt.store(|store| {
                if args["delete"] == true {
                    return Ok(if store.memory_delete(&world, id)? {
                        format!("deleted #{id}")
                    } else {
                        format!("#{id} not found")
                    });
                }
                Ok(store.memory_update(&world, id, args)?.map_or_else(
                    || format!("#{id} not found"),
                    |m| format!("updated {}", memory_text(&m, None)),
                ))
            })
        }
        "memory_verify" => verify(rt, args).await,
        "goal_add" | "goal_update" | "goal_list" => goals(rt, name, args).await,
        "plan_craft" => actions::plan_craft(rt, args).await,
        "get_recipes" => actions::get_recipes(&rt.bridge, args).await,
        "explore_next" => explore_next(rt, args).await,
        "travel_to" | "explore" | "collect_blocks" | "craft_item" => {
            start(rt, owner, closed, name, args).await
        }
        "job_status" | "job_cancel" => {
            let id = args.get("id").map(|id| int(id) as u64);
            if name == "job_status" {
                return Ok(rt
                    .jobs
                    .wait(id, wait_ms(args), Some(owner))
                    .await
                    .map_or_else(
                        || {
                            if rt.jobs.running().is_some() {
                                "no job of this session; another MCP session is running one".into()
                            } else {
                                "no jobs yet".into()
                            }
                        },
                        |job| job.format(),
                    ));
            }
            Ok(rt.jobs.cancel(id, Some(owner)).await.map_or_else(
                || {
                    if rt.jobs.running().is_some() {
                        "no running job of this session (another MCP session's job is running)"
                            .into()
                    } else {
                        "no running job".into()
                    }
                },
                |job| format!("cancelled job #{} ({})", job.id, job.kind),
            ))
        }
        "open_container" | "container_transfer" | "close_container" => {
            container(rt, owner, name, args).await
        }
        _ => bail!("Unknown agent tool {name}"),
    }
}

async fn brief(rt: &Runtime, session: &Session, owner: u64) -> Result<String> {
    let world = rt.world().await?;
    let (player, at) = rt.here().await?;
    let counts = rt.item_counts().await.unwrap_or_default();
    let job = rt.jobs.running();
    rt.store(|store| {
        let mut lines = vec![
            format!(
                "# brief · world {world} · memory {} entries · map {} chunks",
                store.memory_count(&world)?,
                store.map_count(&world, None)?
            ),
            format!(
                "you: {} {} · health {:.0}/{:.0} · food {} · {}",
                fmt_pos(&at),
                short_dim(text(&at["dim"])),
                number(&player["health"]),
                number(&player["maxHealth"]),
                player["food"],
                text(&player["gameMode"])
            ),
            format!("inventory: {}", items_or_empty(&counts, 20, "empty")),
        ];
        let goals = store.goal_all(&world)?;
        if let Some(next) = store.goal_next(&world)? {
            let goal = &next["goal"];
            let path = array(&next["path"])
                .iter()
                .chain(std::iter::once(goal))
                .map(|g| format!("#{} {}", g["id"], text(&g["title"])))
                .collect::<Vec<_>>()
                .join(" › ");
            let done = nonempty(&goal["doneWhen"])
                .map(|s| format!(" (done when: {s})"))
                .unwrap_or_default();
            lines.push(format!(
                "goal: {path}{done} · {} open",
                goals.iter().filter(|g| open_goal(g)).count()
            ));
        } else {
            lines.push(
                if goals.is_empty() {
                    "goals: none yet — set one with goal_add"
                } else {
                    "goals: all closed — add the next one with goal_add"
                }
                .into(),
            );
        }
        if let Some(job) = job {
            lines.push(if job.owner == owner {
                job.format()
            } else {
                "job: another MCP session is running one".into()
            });
        }
        if rt.scripts
            && let Some(skills) = brief_skills(&store.skill_list(&world)?, 8)
        {
            lines.push(skills);
        }
        let nearby = store.memory_recall(
            &world,
            &json!({"near":at,"radius":160,"limit":8,"kinds":["place","container","note","skill"]}),
        )?;
        if !nearby.is_empty() {
            lines.push("nearby memory:".into());
            for entry in nearby {
                let memory = &entry["memory"];
                lines.push(format!(
                    "  {}",
                    format_memory(memory, entry["distance"].as_f64(), false, 90)
                        .replace('\n', "\n  ")
                ));
                session.mark(memory);
            }
        }
        let (cx, cz) = super::store::chunk_of(&at);
        if store.map_has_around(&world, text(&at["dim"]), cx, cz, 5)? {
            lines.push(local_map(store, &world, &at, 5)?);
        } else {
            lines.push("map: nothing mapped here yet — run observe".into());
        }
        Ok(lines.join("\n"))
    })
}

fn find_ids(value: &Value) -> Option<Vec<String>> {
    value
        .as_array()
        .map(|ids| ids.iter().map(|id| full_id(text(id))).collect())
}

fn names(ids: &[String]) -> String {
    ids.iter()
        .map(|id| short_id(id))
        .collect::<Vec<_>>()
        .join("/")
}

fn nearest<'a>(items: &'a Value, at: &Value, radius: f64) -> Vec<&'a Value> {
    let mut items = array(items)
        .iter()
        .filter(|item| distance(at, item) <= radius)
        .collect::<Vec<_>>();
    items.sort_by(|a, b| distance(a, at).total_cmp(&distance(b, at)));
    items
}

async fn observe(rt: &Runtime, args: &Value) -> Result<String> {
    let ids = find_ids(&args["find"]);
    let mut scan_args = json!({"radius":args["radius"]});
    if let Some(ids) = &ids {
        scan_args["find"] = json!(ids);
        scan_args["findLimit"] = json!(24);
    }
    let (_, scan, report, at) = rt.observe(&scan_args).await?;
    let mut output = format_observe_report(&report, &at);
    if let Some(ids) = &ids {
        let found = nearest(&scan["found"], &at, f64::INFINITY);
        if found.is_empty() {
            output.push_str(&format!("\nfound: no {} in the scanned area", names(ids)));
        } else {
            let lines = found
                .iter()
                .take(12)
                .map(|block| {
                    format!(
                        "{} @ {} ({}{})",
                        short_id(text(&block["id"])),
                        fmt_pos(block),
                        fmt_distance(distance(block, &at)),
                        if block["exposed"] == false {
                            ", buried"
                        } else {
                            ""
                        },
                    )
                })
                .collect::<Vec<_>>();
            output.push_str(&format!("\nfound: {}", lines.join(" · ")));
            if found.len() > 12 {
                output.push_str(&format!(" +{} more", found.len() - 12));
            }
        }
    }
    Ok(output)
}

fn relative_line(player: &Value, target: &Value, label: &str) -> String {
    let yaw = number(&player["yaw"]).to_radians();
    let (sin, cos) = yaw.sin_cos();
    let dx = number(&target["x"]) - number(&player["x"]);
    let dz = number(&target["z"]) - number(&player["z"]);
    let ahead = -dx * sin + dz * cos;
    let right = -dx * cos - dz * sin;
    let up = number(&target["y"]) - number(&player["y"]);
    let clock = ((right.atan2(ahead) / std::f64::consts::TAU * 12.0 + 0.5).floor() as i64 - 1)
        .rem_euclid(12)
        + 1;
    let mut parts = Vec::new();
    for (amount, positive, negative) in [
        (ahead, "ahead", "behind"),
        (right, "right", "left"),
        (up, "up", "down"),
    ] {
        let step = amount.abs().round() as u64;
        if step > 0 {
            parts.push(format!(
                "{step} {}",
                if amount > 0.0 { positive } else { negative }
            ));
        }
    }
    let at = if parts.is_empty() {
        "right here".into()
    } else {
        parts.join(", ")
    };
    format!(
        "  {label}: {at} · {:.1} m ({clock} o'clock) · {}",
        distance(player, target),
        fmt_pos(target)
    )
}

async fn surroundings(rt: &Runtime, args: &Value) -> Result<String> {
    let (player, _) = rt.here().await?;
    let radius = number(&args["radius"]);
    let limit = int(&args["limit"]) as usize;
    let compass = [
        "south",
        "south-west",
        "west",
        "north-west",
        "north",
        "north-east",
        "east",
        "south-east",
    ];
    let dir = (number(&player["yaw"]).rem_euclid(360.0) / 45.0).round() as usize % 8;
    let mut lines = vec![format!(
        "facing {} at {} · {}",
        compass[dir],
        fmt_pos(&player),
        if player["inWater"] == true {
            "in water"
        } else if player["onGround"] == true {
            "on ground"
        } else {
            "in the air"
        }
    )];
    let mut entities = rt
        .bridge
        .call("perception.entities", json!({"radius":radius,"kinds":[]}))
        .await?;
    if let Some(entities) = entities["entities"].as_array_mut() {
        entities.sort_by(|a, b| number(&a["distance"]).total_cmp(&number(&b["distance"])));
        for (section, kind) in [
            ("hostile", "hostile"),
            ("players", "player"),
            ("passive", "passive"),
            ("items", "item"),
        ] {
            let matches = entities
                .iter()
                .filter(|entity| entity["kind"] == kind)
                .collect::<Vec<_>>();
            if matches.is_empty() {
                continue;
            }
            lines.push(format!("{section}:"));
            for entity in matches.iter().take(limit) {
                let label = if entity["item"].is_object() {
                    format!(
                        "{} {}",
                        entity["item"]["count"],
                        short_id(text(&entity["item"]["id"]))
                    )
                } else {
                    let hp = entity["health"]
                        .as_f64()
                        .map(|hp| format!(" {hp:.0}hp"))
                        .unwrap_or_default();
                    format!("{}{hp}", short_id(text(&entity["type"])))
                };
                lines.push(relative_line(&player, entity, &label));
            }
            if matches.len() > limit {
                lines.push(format!("  +{} more", matches.len() - limit));
            }
        }
    }
    let ids = find_ids(&args["find"]);
    let mut scan_args = json!({"radius":(radius / 16.0).ceil().min(3.0) as u64});
    if let Some(ids) = &ids {
        scan_args["find"] = json!(ids);
        scan_args["findLimit"] = json!(64);
    }
    let scan = rt.bridge.call("perception.scan", scan_args).await?;
    let places = nearest(&scan["pois"], &player, radius);
    if !places.is_empty() {
        lines.push("places:".into());
        for place in places.into_iter().take(limit) {
            lines.push(relative_line(&player, place, short_id(text(&place["id"]))));
        }
    }
    if let Some(ids) = &ids {
        let found = nearest(&scan["found"], &player, radius);
        lines.push(if found.is_empty() {
            format!("blocks: no {} within {radius}", names(ids))
        } else {
            "blocks:".into()
        });
        for block in found.into_iter().take(limit) {
            let label = format!(
                "{}{}",
                short_id(text(&block["id"])),
                if block["exposed"] == false {
                    " (buried)"
                } else {
                    ""
                }
            );
            lines.push(relative_line(&player, block, &label));
        }
    }
    if lines.len() == 1 {
        lines.push(format!("nothing notable within {radius} blocks"));
    }
    Ok(lines.join("\n"))
}

async fn remember(rt: &Runtime, session: &Session, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    let mut memory = args.clone();
    if ["x", "y", "z"].into_iter().all(|key| args[key].is_number()) {
        let dim = match nonempty(&args["dimension"]) {
            Some(dim) => full_id(dim),
            None => text(&rt.here().await?.1["dim"]).into(),
        };
        memory["pos"] = json!({"dim":dim,"x":args["x"],"y":args["y"],"z":args["z"]});
    } else if args["here"].as_bool().unwrap_or(args["kind"] == "place") {
        memory["pos"] = rt.here().await?.1;
    }
    let memory = rt.store(|store| store.memory_add(&world, &memory))?;
    session.mark(&memory);
    let pos = &memory["pos"];
    let at = if pos.is_object() {
        format!(" @ {} {}", fmt_pos(pos), short_dim(text(&pos["dim"])))
    } else {
        String::new()
    };
    Ok(format!(
        "remembered #{} {} \"{}\"{at}",
        memory["id"],
        text(&memory["kind"]),
        text(&memory["title"])
    ))
}

async fn recall(rt: &Runtime, session: &Session, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    let here = rt.here().await.ok().map(|(_, at)| at);
    rt.store(|store| {
        if !array(&args["ids"]).is_empty() {
            let mut lines = Vec::new();
            for id in array(&args["ids"]).iter().map(int) {
                let Some(memory) = store.memory_get(&world, id)? else {
                    lines.push(format!("#{id}: not found"));
                    continue;
                };
                session.mark(&memory);
                let pos = &memory["pos"];
                let dist = here
                    .as_ref()
                    .filter(|at| pos.is_object() && at["dim"] == pos["dim"])
                    .map(|at| distance(at, pos));
                let mut output = format_memory(&memory, dist, true, 160);
                let data = &memory["data"];
                if data
                    .as_object()
                    .is_some_and(|data| data.keys().any(|key| key != "poi"))
                {
                    output.push_str(&format!("\n    data: {data}"));
                }
                lines.push(output);
            }
            return Ok(lines.join("\n"));
        }
        let mut options = args.clone();
        options["text"] = args["query"].clone();
        options["near"] = json!(here);
        if let Some(kind) = args["kind"].as_str() {
            options["kinds"] = json!([kind]);
        }
        let results = store.memory_recall(&world, &options)?;
        let title =
            nonempty(&args["query"]).map_or_else(|| "(nearby)".into(), |q| format!("\"{q}\""));
        let hits = results.len();
        let mut lines = vec![format!(
            "# recall {title} · {hits} hit{}",
            if hits == 1 { "" } else { "s" }
        )];
        let mut skipped = Vec::new();
        for result in results {
            let memory = &result["memory"];
            if args["fresh"] != true && session.has(memory) {
                skipped.push(format!("#{}", memory["id"]));
            } else {
                session.mark(memory);
                lines.push(memory_text(memory, result["distance"].as_f64()));
            }
        }
        if !skipped.is_empty() {
            lines.push(format!(
                "already sent: {} (fresh:true repeats them)",
                skipped.join(" ")
            ));
        }
        if let (Some(at), Some(query)) = (&here, nonempty(&args["query"])) {
            let terms = query
                .to_lowercase()
                .split(|c: char| !(c.is_ascii_alphanumeric() || c == '_'))
                .filter(|s| s.len() >= 3)
                .map(str::to_owned)
                .collect::<Vec<_>>();
            let resources = store.map_find_resources(&world, text(&at["dim"]), &terms, at, 5)?;
            if !resources.is_empty() {
                lines.push("counted in chunk scans:".into());
                for result in resources {
                    let chunk = &result["chunk"];
                    let (cx, cz) = (int(&chunk["cx"]), int(&chunk["cz"]));
                    lines.push(format!(
                        "  {} in chunk {cx},{cz} (~{} {}, {}, {})",
                        fmt_items(&result["matches"], 4),
                        cx * 16 + 8,
                        cz * 16 + 8,
                        fmt_distance(number(&result["distance"])),
                        fmt_seen(int(&chunk["seenAt"]), now_ms()),
                    ));
                }
            }
        }
        if lines.len() == 1 {
            lines.push("nothing found".into());
        }
        Ok(lines.join("\n"))
    })
}

async fn verify(rt: &Runtime, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    let (_, at) = rt.here().await?;
    let targets = rt.store(|store| {
        let mut targets = Vec::new();
        if array(&args["ids"]).is_empty() {
            return around(store, &world, &at, number(&args["radius"]));
        }
        for id in array(&args["ids"]).iter().map(int) {
            if let Some(memory) = store.memory_get(&world, id)? {
                targets.push(memory);
            }
        }
        Ok(targets)
    })?;
    let targets = targets
        .iter()
        .filter(|m| {
            m["pos"].is_object()
                && m["pos"]["dim"] == at["dim"]
                && nonempty(&m["fingerprint"]).is_some()
        })
        .collect::<Vec<_>>();
    if targets.is_empty() {
        return Ok("nothing to verify (no remembered blocks here)".into());
    }
    let mut probes = Vec::new();
    for targets in targets.chunks(500) {
        let positions = targets.iter().map(|m| &m["pos"]).collect::<Vec<_>>();
        let response = rt
            .bridge
            .call("perception.blocks", json!({"positions":positions}))
            .await?;
        probes.extend_from_slice(array(&response["blocks"]));
    }
    rt.store(|store| {
        let mut verdicts = Vec::new();
        let mut invalid = 0;
        for (i, memory) in targets.iter().enumerate() {
            let id = int(&memory["id"]);
            let probe = probes.get(i).unwrap_or(&Value::Null);
            let verdict = if probe["loaded"] != true {
                "unloaded".into()
            } else if probe["id"] == memory["fingerprint"] {
                store.memory_update(&world, id, &json!({"status":"valid","observed":true}))?;
                "valid".into()
            } else {
                invalid += 1;
                let status = if probe["air"] == true {
                    "gone"
                } else {
                    "changed"
                };
                store.memory_update(&world, id, &json!({"status":status}))?;
                format!(
                    "{status} (now {})",
                    short_id(probe["id"].as_str().unwrap_or("?"))
                )
            };
            verdicts.push(format!(
                "#{id} {} @ {}: {verdict}",
                text(&memory["title"]),
                fmt_pos(&memory["pos"])
            ));
        }
        Ok(format!(
            "# verify · {} checked · {invalid} invalid\n{}",
            targets.len(),
            verdicts.join("\n")
        ))
    })
}

async fn goals(rt: &Runtime, name: &str, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    rt.store(|store| {
        let id = int(&args["id"]);
        let mut patch = args.clone();
        if let Some(parent) = args.get("parent") {
            patch["parentId"] = if parent.is_null() {
                Value::Null
            } else {
                json!(int(parent))
            };
        }
        match name {
            "goal_add" => {
                if args["activate"] == true {
                    patch["status"] = json!("active");
                }
                let goal = store.goal_add(&world, &patch)?;
                let mut output = format!(
                    "added #{} [{}] {}",
                    goal["id"],
                    text(&goal["status"]),
                    text(&goal["title"])
                );
                if let Some(parent) = goal["parentId"].as_i64() {
                    output.push_str(&format!(" under #{parent}"));
                }
                if let Some(next) = store.goal_next(&world)? {
                    output.push('\n');
                    output.push_str(&next_goal(Some(next), ""));
                }
                Ok(output)
            }
            "goal_update" => {
                if args["delete"] == true {
                    return Ok(if store.goal_delete(&world, id)? {
                        format!("deleted #{id} and its subgoals")
                    } else {
                        format!("#{id} not found")
                    });
                }
                let goal = store.goal_update(&world, id, &patch)?;
                let mut lines = vec![format!(
                    "#{id} [{}] {}",
                    text(&goal["status"]),
                    text(&goal["title"])
                )];
                if let Some(parent) = goal["parentId"].as_i64()
                    && !open_goal(&goal)
                    && store
                        .goal_all(&world)?
                        .iter()
                        .filter(|g| g["parentId"] == parent)
                        .all(|g| !open_goal(g))
                {
                    lines.push(format!(
                        "all subgoals of #{parent} are closed — close #{parent} or add more"
                    ));
                }
                lines.push(next_goal(store.goal_next(&world)?, "no open goals left"));
                Ok(lines.join("\n"))
            }
            _ => {
                let goals = store.goal_all(&world)?;
                if goals.is_empty() {
                    return Ok("no goals yet — add one with goal_add".into());
                }
                let next = store.goal_next(&world)?.unwrap_or_default();
                let mut output =
                    format_goal_tree(&goals, args["all"] == true, next["goal"]["id"].as_i64());
                if let Some(detail) = nonempty(&next["goal"]["detail"]) {
                    output.push_str(&format!("\nnext detail: {detail}"));
                }
                Ok(output)
            }
        }
    })
}

async fn explore_next(rt: &Runtime, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    let (_, at) = rt.here().await?;
    let dim = text(&at["dim"]);
    rt.store(|store| {
        let heading = store.kv_get(&world, &format!("explore.heading.{dim}"))?;
        let frontier = store.map_frontier(&world, dim, &at, &json!({"heading":heading}))?;
        if frontier.is_empty() {
            return Ok(if store.map_count(&world, Some(dim))? == 0 {
                "the map is empty here — run observe first"
            } else {
                "no frontier within 32 chunks"
            }
            .into());
        }
        Ok(frontier
            .iter()
            .take(int(&args["count"]) as usize)
            .map(|front| {
                let target = &front["target"];
                let dx = number(&target["x"]) - number(&at["x"]);
                let dz = number(&target["z"]) - number(&at["z"]);
                let i = ((dx.atan2(-dz).to_degrees() / 45.0 + 0.5).floor() as i64).rem_euclid(8)
                    as usize;
                let dir = ["N", "NE", "E", "SE", "S", "SW", "W", "NW"][i];
                let via = nonempty(&front["via"]["biome"])
                    .map(|b| format!(", via {}", short_id(b)))
                    .unwrap_or_default();
                format!(
                    "chunk {},{} → walk to {} ({} {dir}{via})",
                    front["cx"],
                    front["cz"],
                    fmt_pos(target),
                    fmt_distance(distance(&at, target))
                )
            })
            .collect::<Vec<_>>()
            .join("\n"))
    })
}

fn wait_ms(args: &Value) -> u64 {
    (number(&args["waitSeconds"]) * 1000.0) as u64
}

async fn start(
    rt: &Arc<Runtime>,
    owner: u64,
    closed: &CancellationToken,
    name: &str,
    args: &Value,
) -> Result<String> {
    let (kind, summary, work) = match name {
        "travel_to" => {
            let (work, label) = actions::resolve_travel(rt, args).await?;
            ("travel", format!("to {label}"), work)
        }
        "explore" => ("explore", format!("{} legs", args["legs"]), args.clone()),
        "collect_blocks" => (
            "collect",
            format!(
                "{}× {}",
                args["count"],
                names(&find_ids(&args["blocks"]).unwrap_or_default())
            ),
            args.clone(),
        ),
        _ => (
            "craft",
            format!(
                "{}× {}",
                args["count"],
                short_id(&full_id(text(&args["item"])))
            ),
            args.clone(),
        ),
    };
    let runtime = rt.clone();
    let job = rt
        .jobs
        .start(kind.into(), summary, owner, closed, move |ctx| async move {
            actions::run(&runtime, &ctx, kind, &work).await
        })?;
    let ms = wait_ms(args);
    let job = if ms == 0 {
        job
    } else {
        rt.jobs
            .wait(Some(job.id), ms, Some(owner))
            .await
            .unwrap_or(job)
    };
    let mut output = job.format();
    if job.state == "running" {
        output.push_str("\n(poll job_status to follow it; job_cancel stops it)");
    }
    Ok(output)
}

fn record_container(
    rt: &Runtime,
    world: &str,
    pos: &Value,
    block_id: &str,
    state: &Value,
) -> Result<Value> {
    let items = item_counts(array(&state["slots"]));
    let body = items_or_empty(&items, 60, "empty");
    rt.store(|store| {
        store.transaction(|store| {
            let existing = store.memory_find_at(world, pos, Some(&["container", "place"]))?;
            let mut data = existing
                .as_ref()
                .and_then(|m| m["data"].as_object())
                .cloned()
                .unwrap_or_default();
            data.extend([
                ("poi".into(), json!(true)),
                ("items".into(), items),
                ("size".into(), state["size"].clone()),
            ]);
            if let Some(current) = existing {
                let id = int(&current["id"]);
                return Ok(store.memory_update(world, id, &json!({
                "body":body,"data":data,"fingerprint":block_id,"status":"valid","observed":true,
            }))?.unwrap_or(current));
            }
            store.memory_add(
                world,
                &json!({
                    "kind":"container","title":poi_title(block_id),"body":body,"tags":["storage"],
                    "pos":pos,"data":data,"fingerprint":block_id,"importance":0.6,
                }),
            )
        })
    })
}

async fn container(rt: &Runtime, owner: u64, name: &str, args: &Value) -> Result<String> {
    let _body = rt.jobs.hold(name, owner)?;
    let previous = rt.open_container.lock().unwrap().clone();
    let world = rt.container_world().await?;
    let memory_world = rt.world_override.as_deref().unwrap_or(&world);
    let scope = json!({"expectedWorldId": world});
    match name {
        "open_container" => {
            *rt.open_container.lock().unwrap() = None;
            let (_, here) = rt.here().await?;
            let pos = json!({"dim":here["dim"],"x":number(&args["x"]).floor() as i64,
                "y":number(&args["y"]).floor() as i64, "z":number(&args["z"]).floor() as i64});
            let (state, probe) =
                match actions::open_container_at(&rt.bridge, None, &pos, Some(&world)).await {
                    Ok(result) => result,
                    Err(error) if error.downcast_ref::<BridgeError>().is_none() => {
                        return Ok(error.to_string());
                    }
                    Err(error) => return Err(error),
                };
            let id = text(&probe["id"]);
            let menu = state["containerId"]
                .as_i64()
                .context("Bridge did not return a container id")?;
            anyhow::ensure!(
                rt.container_world().await? == world,
                "World changed while opening the container"
            );
            *rt.open_container.lock().unwrap() = Some(super::OpenContainer {
                world: world.clone(),
                position: pos.clone(),
                block: id.into(),
                menu,
            });
            let memory = record_container(rt, memory_world, &pos, id, &state)?;
            let kind = nonempty(&state["type"]).map(short_id).unwrap_or("menu");
            let items = items_or_empty(&item_counts(array(&state["slots"])), 60, "empty");
            Ok(format!(
                "opened {} @ {} ({kind}, {} slots) · memory #{}\ncontents: {items}",
                short_id(id),
                fmt_pos(&pos),
                state["size"],
                memory["id"]
            ))
        }
        "container_transfer" => {
            anyhow::ensure!(
                previous.as_ref().is_none_or(|stored| stored.world == world),
                "World changed. Open the intended container before transferring."
            );
            let state = rt.bridge.call("container.state", scope.clone()).await?;
            let menu = state["containerId"]
                .as_i64()
                .context("Bridge did not return a container id")?;
            anyhow::ensure!(state["open"] == true, "No container is open");
            anyhow::ensure!(
                previous.as_ref().is_none_or(|stored| stored.menu == menu),
                "The open container changed. Open the intended container before transferring."
            );
            let mut params = args.clone();
            params["expectedWorldId"] = json!(world);
            params["expectedContainerId"] = json!(menu);
            if let Some(item) = nonempty(&params["item"]) {
                params["item"] = json!(full_id(item));
            } else {
                params.as_object_mut().unwrap().remove("item");
            }
            let transfer = rt.bridge.call("container.transfer", params).await?;
            let state = rt.bridge.call("container.state", scope).await?;
            let mut note = String::new();
            if state["open"] == true
                && let Some(stored) = previous
                && state["containerId"].as_i64() == Some(stored.menu)
                && rt.container_world().await? == world
            {
                let memory =
                    record_container(rt, memory_world, &stored.position, &stored.block, &state)?;
                note = format!(" · memory #{} updated", memory["id"]);
            }
            let verb = if args["direction"] == "take" {
                "took"
            } else {
                "put"
            };
            Ok(format!(
                "{verb} {}{note}\ncontainer now: {}",
                items_or_empty(&transfer["moved"], 24, "nothing"),
                items_or_empty(&item_counts(array(&state["slots"])), 60, "empty")
            ))
        }
        _ => {
            rt.bridge.call("container.close", scope).await?;
            *rt.open_container.lock().unwrap() = None;
            Ok("closed".into())
        }
    }
}

#[cfg(test)]
mod container_tests {
    use super::*;
    use axum::{Json, Router, routing::post};
    use std::sync::atomic::{AtomicUsize, Ordering};

    #[tokio::test]
    async fn container_calls_share_the_body_lock_and_reject_stale_worlds() {
        let writes = Arc::new(AtomicUsize::new(0));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let app = Router::new().route(
            "/rpc",
            post({
                let writes = writes.clone();
                move |Json(request): Json<Value>| {
                    let writes = writes.clone();
                    async move {
                        let result = match request["method"].as_str().unwrap() {
                            "session.info" => json!({"worldId": "world-b"}),
                            "container.state" => {
                                json!({"open": true, "containerId": 3, "slots": []})
                            }
                            "container.transfer" => {
                                assert_eq!(request["params"]["expectedWorldId"], "world-b");
                                assert_eq!(request["params"]["expectedContainerId"], 3);
                                writes.fetch_add(1, Ordering::Relaxed);
                                json!({"moved": {"minecraft:stone": 2}})
                            }
                            other => panic!("unexpected request: {other}"),
                        };
                        Json(json!({"ok": true, "result": result}))
                    }
                }
            }),
        );
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        let bridge =
            crate::bridge::Bridge::new(&url, None, None, std::time::Duration::from_secs(3))
                .unwrap();
        let runtime = Runtime::new(bridge, false);
        let params = json!({"direction": "take", "count": 2});

        let held = runtime.jobs.hold("navigation", 1).unwrap();
        assert!(
            container(&runtime, 2, "open_container", &params)
                .await
                .is_err()
        );
        drop(held);
        *runtime.open_container.lock().unwrap() = Some(super::super::OpenContainer {
            world: "world-a".into(),
            position: json!({}),
            block: "minecraft:chest".into(),
            menu: 3,
        });
        assert!(
            container(&runtime, 2, "container_transfer", &params)
                .await
                .is_err()
        );
        assert_eq!(writes.load(Ordering::Relaxed), 0);
        assert!(runtime.open_container.lock().unwrap().is_none());
        assert!(
            container(&runtime, 2, "container_transfer", &params)
                .await
                .unwrap()
                .contains("took")
        );
        assert_eq!(writes.load(Ordering::Relaxed), 1);
        server.abort();
    }
}
