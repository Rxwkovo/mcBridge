use std::collections::{HashMap, HashSet};

use super::map::chunk_key;
use super::*;

struct PoiKind {
    kind: &'static str,
    tag: &'static str,
    importance: f64,
    cluster: f64,
}

fn ends_with_any(value: &str, endings: &[&str]) -> bool {
    endings.iter().any(|end| value.ends_with(end))
}

fn classify_poi(poi: &Value) -> Option<PoiKind> {
    let id = short_id(s(&poi["id"]));
    let place = |tag, importance, cluster| PoiKind {
        kind: "place",
        tag,
        importance,
        cluster,
    };
    if ends_with_any(id, &["nether_portal", "end_portal_frame", "end_gateway"]) {
        Some(place("portal", 0.8, 6.0))
    } else if id.ends_with("spawner") {
        Some(place("spawner", 0.7, 0.0))
    } else if id.ends_with("_bed") {
        Some(place("bed", 0.3, 1.0))
    } else if ends_with_any(
        id,
        &[
            "ender_chest",
            "crafting_table",
            "furnace",
            "smoker",
            "anvil",
            "enchanting_table",
            "smithing_table",
            "stonecutter",
            "brewing_stand",
            "grindstone",
            "loom",
            "cartography_table",
            "fletching_table",
            "beacon",
            "lectern",
            "composter",
        ],
    ) {
        Some(place("workstation", 0.5, 0.0))
    } else if poi["container"].as_bool() == Some(true)
        || ends_with_any(id, &["chest", "barrel", "shulker_box"])
    {
        Some(PoiKind {
            kind: "container",
            tag: "storage",
            importance: 0.6,
            cluster: if id.ends_with("chest") { 1.0 } else { 0.0 },
        })
    } else {
        None
    }
}

pub fn poi_title(id: &str) -> String {
    id.rsplit(':').next().unwrap_or(id).replace('_', " ")
}

// Per-scan index only. Search nearby columns, then use the original 3D
// distance test and input order so overlapping clusters keep their first hit.
#[derive(Default)]
struct PoiIndex<'a> {
    columns: HashMap<(&'a Value, i64, i64), Vec<(usize, &'a Value)>>,
}

fn column(coord: f64) -> i64 {
    (coord / 8.0).floor() as i64
}

impl<'a> PoiIndex<'a> {
    fn insert(&mut self, id: &'a Value, pos: &'a Value, index: usize) {
        let key = (id, column(n(&pos["x"])), column(n(&pos["z"])));
        self.columns.entry(key).or_default().push((index, pos));
    }

    fn first(&self, id: &Value, pos: &Value, radius: f64) -> Option<usize> {
        let x = n(&pos["x"]);
        let z = n(&pos["z"]);
        let mut best = None;
        for cx in column(x - radius)..=column(x + radius) {
            for cz in column(z - radius)..=column(z + radius) {
                if let Some(rows) = self.columns.get(&(id, cx, cz)) {
                    for &(index, prior) in rows {
                        if best.is_some_and(|limit| index >= limit) {
                            break;
                        }
                        if distance(prior, pos) <= radius {
                            best = Some(index);
                            break;
                        }
                    }
                }
            }
        }
        best
    }
}

impl Store {
    pub fn observe(&self, world: &str, scan: &Value) -> Result<Value> {
        self.transaction(|store| store.ingest(world, scan, now_ms()))
    }

    fn ingest(&self, world: &str, scan: &Value, now: i64) -> Result<Value> {
        let dim = scan["dimension"]
            .as_str()
            .ok_or_else(|| anyhow::anyhow!("Scan is missing its dimension."))?;
        let chunks = scan["chunks"]
            .as_array()
            .ok_or_else(|| anyhow::anyhow!("Scan is missing its chunks."))?;
        let pois = scan["pois"]
            .as_array()
            .ok_or_else(|| anyhow::anyhow!("Scan is missing its points of interest."))?;
        let new_chunks = self.map_upsert(world, dim, chunks, now)?;
        let scanned: HashSet<_> = chunks.iter().map(chunk_key).collect();
        let mut kept: Vec<(&Value, PoiKind)> = Vec::new();
        let mut seen = PoiIndex::default();
        for poi in pois {
            let Some(kind) = classify_poi(poi) else {
                continue;
            };
            if seen.first(&poi["id"], poi, kind.cluster).is_some() {
                continue;
            }
            seen.insert(&poi["id"], poi, kept.len());
            kept.push((poi, kind));
        }

        let existing = if !scanned.is_empty() {
            let bounds = |axis: usize| {
                let coords = || scanned.iter().map(|&(x, z)| if axis == 0 { x } else { z });
                (
                    coords().min().unwrap_or_default() as f64 * 16.0,
                    coords().max().unwrap_or_default() as f64 * 16.0 + 15.0,
                )
            };
            let (min_x, max_x) = bounds(0);
            let (min_z, max_z) = bounds(1);
            self.memory_in_box(world, dim, min_x, max_x, min_z, max_z)?
        } else {
            Vec::new()
        };
        let mut remembered = PoiIndex::default();
        for (index, memory) in existing.iter().enumerate() {
            if memory["data"]["poi"].as_bool() == Some(true) && memory["pos"].is_object() {
                remembered.insert(&memory["fingerprint"], &memory["pos"], index);
            }
        }
        let mut added = Vec::new();
        let mut restored = Vec::new();
        let mut gone = Vec::new();
        let mut matched = HashSet::new();
        let mut refreshed = Vec::new();

        for (poi, kind) in kept {
            let at = json!({"dim": dim, "x": poi["x"], "y": poi["y"], "z": poi["z"]});
            position(&at)?;
            if let Some(index) = remembered.first(&poi["id"], &at, kind.cluster) {
                let hit = &existing[index];
                let id = integer(&hit["id"]);
                matched.insert(id);
                if hit["status"] == "valid" {
                    refreshed.push(id);
                    continue;
                }
                let updated = self.memory_update_at(
                    world,
                    id,
                    &json!({"status": "valid", "observed": true}),
                    now,
                )?;
                if let Some(updated) = updated.filter(|_| hit["status"] == "gone") {
                    restored.push(updated);
                }
            } else {
                let memory = self.memory_add_at(world, &json!({
                    "kind": kind.kind,
                    "title": poi_title(s(&poi["id"])),
                    "body": if kind.kind == "container" { "contents unknown (open_container to inspect)" } else { "" },
                    "tags": ["auto", kind.tag], "pos": at, "data": { "poi": true }, "fingerprint": poi["id"],
                    "importance": kind.importance, "auto": true,
                }), now)?;
                matched.insert(integer(&memory["id"]));
                added.push(memory);
            }
        }
        self.memory_refresh(world, &refreshed, now)?;

        // Absence is evidence only for a complete POI list in the memory's own chunk.
        if scan["truncated"].as_bool() != Some(true) {
            for memory in existing {
                let id = integer(&memory["id"]);
                if matched.contains(&id)
                    || memory["data"]["poi"].as_bool() != Some(true)
                    || !memory["pos"].is_object()
                    || memory["status"] == "gone"
                    || !scanned.contains(&chunk_of(&memory["pos"]))
                {
                    continue;
                }
                if let Some(updated) =
                    self.memory_update_at(world, id, &json!({"status": "gone"}), now)?
                {
                    gone.push(updated);
                }
            }
        }

        let mut resources = serde_json::Map::new();
        let mut nearest = serde_json::Map::<String, Value>::new();
        for chunk in chunks {
            let (cx, cz) = chunk_key(chunk);
            for (id, count) in chunk["counts"].as_object().into_iter().flatten() {
                if !ends_with_any(id, &["_ore", "ancient_debris", "_log", "_stem"]) {
                    continue;
                }
                let total = resources.get(id).map_or(0.0, n) + n(count);
                resources.insert(id.clone(), game_number(total));
                if ends_with_any(
                    id,
                    &[
                        "diamond_ore",
                        "emerald_ore",
                        "ancient_debris",
                        "gold_ore",
                        "lapis_ore",
                        "redstone_ore",
                        "iron_ore",
                        "copper_ore",
                    ],
                ) {
                    let (x, z) = (cx * 16 + 8, cz * 16 + 8);
                    let d = (x as f64 - n(&scan["player"]["x"]))
                        .hypot(z as f64 - n(&scan["player"]["z"]));
                    if nearest
                        .get(id)
                        .is_none_or(|previous| d < n(&previous["distance"]))
                    {
                        nearest.insert(id.clone(), json!({"x": x, "z": z, "distance": d}));
                    }
                }
            }
        }
        Ok(
            json!({"dim": dim, "chunks": chunks.len(), "newChunks": new_chunks, "knownChunks": self.map_count(world, Some(dim))?,
            "added": added, "restored": restored, "gone": gone, "resources": resources, "nearestRare": nearest}),
        )
    }
}

pub fn format_observe_report(report: &Value, here: &Value) -> String {
    let mut lines = vec![format!(
        "observed {} chunks ({} new) around {} {} · map knows {} chunks here",
        report["chunks"],
        report["newChunks"],
        fmt_pos(here),
        short_id(s(&report["dim"])),
        report["knownChunks"]
    )];
    let place = |memory: &Value| {
        let mut text = format!("#{} {}", memory["id"], s(&memory["title"]));
        if let Some(pos) = memory.get("pos") {
            text.push_str(&format!(
                " @ {} ({})",
                fmt_pos(pos),
                fmt_distance(distance(here, pos))
            ));
        }
        text
    };
    for (key, label, limit) in [
        ("added", "new places", 12),
        ("restored", "back again", usize::MAX),
        ("gone", "gone (no longer there)", usize::MAX),
    ] {
        if let Some(places) = report[key].as_array().filter(|places| !places.is_empty()) {
            let mut shown = places.iter().take(limit).map(place).collect::<Vec<_>>();
            if places.len() > limit {
                shown.push(format!("+{} more", places.len() - limit));
            }
            lines.push(format!("{label}: {}", shown.join(" · ")));
        }
    }

    let mut logs = 0.0;
    let mut ores = Vec::new();
    for (id, count) in report["resources"].as_object().into_iter().flatten() {
        let count = n(count);
        if ends_with_any(id, &["_log", "_stem"]) {
            logs += count;
        } else {
            let mut text = format!("{}×{count}", short_id(id));
            if let Some(near) = report["nearestRare"].get(id) {
                text.push_str(&format!(
                    " (nearest ~{} {}, {})",
                    near["x"],
                    near["z"],
                    fmt_distance(n(&near["distance"]))
                ));
            }
            ores.push((count, text));
        }
    }
    if !ores.is_empty() {
        ores.sort_by(|a, b| b.0.total_cmp(&a.0));
        let shown = ores
            .into_iter()
            .take(10)
            .map(|(_, text)| text)
            .collect::<Vec<_>>();
        lines.push(format!("ores in view: {}", shown.join(" · ")));
    }
    if logs > 0.0 {
        lines.push(format!("wood: {logs} log blocks"));
    }
    lines.join("\n")
}
