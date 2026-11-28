use rusqlite::params_from_iter;
use rusqlite::types::Value as Sql;

use super::*;

fn memory_row(row: &Row<'_>) -> rusqlite::Result<Value> {
    let tags: String = row.get("tags")?;
    let mut memory = json!({
        "id": row.get::<_, i64>("id")?,
        "world": row.get::<_, String>("world")?,
        "kind": row.get::<_, String>("kind")?,
        "title": row.get::<_, String>("title")?,
        "body": row.get::<_, String>("body")?,
        "tags": tags.split(' ').filter(|tag| !tag.is_empty()).collect::<Vec<_>>(),
        "importance": row.get::<_, f64>("importance")?,
        "status": row.get::<_, String>("status")?,
        "auto": row.get::<_, i64>("auto")? == 1,
        "createdAt": row.get::<_, i64>("created_at")?,
        "updatedAt": row.get::<_, i64>("updated_at")?,
        "observedAt": row.get::<_, i64>("observed_at")?,
    });
    if let (Some(dim), Some(x), Some(y), Some(z)) = (
        row.get::<_, Option<String>>("dim")?,
        row.get::<_, Option<i64>>("x")?,
        row.get::<_, Option<i64>>("y")?,
        row.get::<_, Option<i64>>("z")?,
    ) {
        memory["pos"] = json!({"dim": dim, "x": x, "y": y, "z": z});
    }
    if let Some(data) = row
        .get::<_, Option<String>>("data")?
        .filter(|v| !v.is_empty())
    {
        memory["data"] = parse_json(&data, row.as_ref().column_index("data")?)?;
    }
    if let Some(fingerprint) = row
        .get::<_, Option<String>>("fingerprint")?
        .filter(|v| !v.is_empty())
    {
        memory["fingerprint"] = json!(fingerprint);
    }
    Ok(memory)
}

fn norm_tags(value: &Value) -> String {
    let mut tags = Vec::new();
    for tag in value
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_str)
    {
        let tag = tag
            .to_lowercase()
            .split_whitespace()
            .collect::<Vec<_>>()
            .join("_");
        if !tag.is_empty() && !tags.contains(&tag) {
            tags.push(tag);
        }
    }
    tags.join(" ")
}

fn fts_query(text: &str) -> Option<String> {
    let stop = [
        "minecraft",
        "the",
        "a",
        "an",
        "of",
        "in",
        "on",
        "at",
        "to",
        "is",
        "are",
        "where",
        "what",
        "my",
        "i",
        "me",
        "and",
        "or",
        "for",
        "with",
        "near",
        "any",
        "some",
    ];
    let text = text.to_lowercase();
    let mut terms = Vec::new();
    for term in text.split(|c: char| !c.is_alphanumeric()) {
        if !term.is_empty() && !stop.contains(&term) && !terms.contains(&term) {
            terms.push(term);
            if terms.len() == 16 {
                break;
            }
        }
    }
    (!terms.is_empty()).then(|| {
        terms
            .iter()
            .map(|word| format!("\"{word}\"*"))
            .collect::<Vec<_>>()
            .join(" OR ")
    })
}

impl Store {
    pub fn memory_add(&self, world: &str, memory: &Value) -> Result<Value> {
        self.transaction(|store| store.memory_add_at(world, memory, now_ms()))
    }

    pub(super) fn memory_add_at(&self, world: &str, memory: &Value, now: i64) -> Result<Value> {
        let coordinates = memory
            .get("pos")
            .filter(|pos| !pos.is_null())
            .map(position)
            .transpose()?;
        let (dim, x, y, z) = coordinates.map_or((None, None, None, None), |(dim, x, y, z)| {
            (Some(dim), Some(x), Some(y), Some(z))
        });
        let id = self.db.query_row(
            "INSERT INTO memories(world, kind, title, body, tags, dim, x, y, z, data, fingerprint, importance, status, auto,
                                  created_at, updated_at, observed_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
            params![world, s(&memory["kind"]), s(&memory["title"]).trim(), s(&memory["body"]).trim(),
                norm_tags(&memory["tags"]), dim, x, y, z,
                memory.get("data").filter(|v| !v.is_null()).map(Value::to_string),
                memory["fingerprint"].as_str(), memory["importance"].as_f64().unwrap_or(0.5).clamp(0.0, 1.0),
                memory["status"].as_str().unwrap_or("valid"), memory["auto"].as_bool().unwrap_or(false), now, now, now],
            |row| row.get(0),
        )?;
        self.memory_get(world, id)?
            .ok_or_else(|| anyhow::anyhow!("Inserted memory #{id} is missing."))
    }

    pub fn memory_get(&self, world: &str, id: i64) -> Result<Option<Value>> {
        Ok(self
            .db
            .query_row(
                "SELECT * FROM memories WHERE world = ? AND id = ?",
                params![world, id],
                memory_row,
            )
            .optional()?)
    }

    pub fn memory_update(&self, world: &str, id: i64, patch: &Value) -> Result<Option<Value>> {
        self.transaction(|store| store.memory_update_at(world, id, patch, now_ms()))
    }

    pub(super) fn memory_update_at(
        &self,
        world: &str,
        id: i64,
        patch: &Value,
        now: i64,
    ) -> Result<Option<Value>> {
        let Some(current) = self.memory_get(world, id)? else {
            return Ok(None);
        };
        let mut sets = Vec::new();
        let mut args = Vec::new();
        let mut set = |column: &str, value: Sql| {
            sets.push(format!("{column} = ?"));
            args.push(value);
        };
        for field in ["title", "body", "status", "fingerprint"] {
            if let Some(value) = patch[field].as_str() {
                let value = if matches!(field, "title" | "body") {
                    value.trim()
                } else {
                    value
                };
                if current[field].as_str() != Some(value) {
                    set(field, value.to_owned().into());
                }
            }
        }
        if let Some(value) = patch.get("tags") {
            let tags = norm_tags(value);
            if tags != norm_tags(&current["tags"]) {
                set("tags", tags.into());
            }
        }
        if let Some(value) = patch.get("pos") {
            let (dim, x, y, z) = position(value)?;
            if current["pos"] != json!({"dim": dim, "x": x, "y": y, "z": z}) {
                set("dim", dim.to_owned().into());
                set("x", x.into());
                set("y", y.into());
                set("z", z.into());
            }
        }
        if let Some(value) = patch.get("data")
            && current.get("data") != Some(value)
        {
            set("data", value.to_string().into());
        }
        if let Some(value) = patch["importance"].as_f64() {
            let value = value.clamp(0.0, 1.0);
            if current["importance"].as_f64() != Some(value) {
                set("importance", value.into());
            }
        }
        if !args.is_empty() {
            sets.push("updated_at = ?".to_owned());
            args.push(now.into());
        }
        if patch["observed"].as_bool() == Some(true) {
            sets.push("observed_at = ?".to_owned());
            args.push(now.into());
        }
        if sets.is_empty() {
            return Ok(Some(current));
        }
        args.extend([world.to_owned().into(), id.into()]);
        self.db.execute(
            &format!(
                "UPDATE memories SET {} WHERE world = ? AND id = ?",
                sets.join(", ")
            ),
            params_from_iter(args),
        )?;
        self.memory_get(world, id)
    }

    pub(super) fn memory_refresh(&self, world: &str, ids: &[i64], now: i64) -> Result<()> {
        let mut stmt = self
            .db
            .prepare_cached("UPDATE memories SET observed_at = ? WHERE world = ? AND id = ?")?;
        for id in ids {
            stmt.execute(params![now, world, id])?;
        }
        Ok(())
    }

    pub fn memory_delete(&self, world: &str, id: i64) -> Result<bool> {
        Ok(self.db.execute(
            "DELETE FROM memories WHERE world = ? AND id = ?",
            params![world, id],
        )? > 0)
    }

    pub fn memory_find_at(
        &self,
        world: &str,
        pos: &Value,
        kinds: Option<&[&str]>,
    ) -> Result<Option<Value>> {
        let (dim, x, y, z) = position(pos)?;
        let mut stmt = self.db.prepare_cached("SELECT * FROM memories WHERE world = ? AND dim = ? AND x = ? AND y = ? AND z = ? ORDER BY id")?;
        for row in stmt.query_map(params![world, dim, x, y, z], memory_row)? {
            let memory = row?;
            if kinds.is_none_or(|kinds| kinds.contains(&s(&memory["kind"]))) {
                return Ok(Some(memory));
            }
        }
        Ok(None)
    }

    pub fn memory_in_box(
        &self,
        world: &str,
        dim: &str,
        min_x: f64,
        max_x: f64,
        min_z: f64,
        max_z: f64,
    ) -> Result<Vec<Value>> {
        let mut stmt = self.db.prepare_cached("SELECT * FROM memories WHERE world = ? AND dim = ? AND x BETWEEN ? AND ? AND z BETWEEN ? AND ?")?;
        Ok(stmt
            .query_map(params![world, dim, min_x, max_x, min_z, max_z], memory_row)?
            .collect::<rusqlite::Result<_>>()?)
    }

    pub fn memory_count(&self, world: &str) -> Result<i64> {
        Ok(self.db.query_row(
            "SELECT COUNT(*) FROM memories WHERE world = ?",
            [world],
            |row| row.get(0),
        )?)
    }

    pub fn memory_recall(&self, world: &str, query: &Value) -> Result<Vec<Value>> {
        let limit = query["limit"].as_f64().unwrap_or(10.0).clamp(1.0, 100.0) as usize;
        let query_text = s(&query["text"]);
        let terms = fts_query(query_text);
        if terms.is_none() && !query_text.trim().is_empty() {
            return Ok(Vec::new());
        }
        let near = query.get("near").filter(|pos| !pos.is_null());
        let radius = query["radius"].as_f64();
        let mut filters = vec!["m.world = ?".to_owned()];
        let mut args: Vec<Sql> = terms.iter().cloned().map(Sql::from).collect();
        args.push(world.to_owned().into());
        if let Some(kinds) = query["kinds"].as_array().filter(|kinds| !kinds.is_empty()) {
            filters.push(format!("m.kind IN ({})", vec!["?"; kinds.len()].join(", ")));
            args.extend(kinds.iter().map(|kind| Sql::from(s(kind).to_owned())));
        }
        if query["includeGone"].as_bool() != Some(true) {
            filters.push("m.status != 'gone'".into());
        }
        if let (Some(near), Some(radius)) = (near, radius) {
            let x = n(&near["x"]);
            let z = n(&near["z"]);
            filters.push("m.dim = ? AND m.x BETWEEN ? AND ? AND m.z BETWEEN ? AND ?".into());
            args.extend([
                s(&near["dim"]).to_owned().into(),
                (x - radius).into(),
                (x + radius).into(),
                (z - radius).into(),
                (z + radius).into(),
            ]);
        }
        let filters = filters.join(" AND ");
        let sql = if terms.is_some() {
            format!(
                "SELECT m.*, bm25(memories_fts, 4.0, 1.0, 2.0) AS rank
                FROM memories_fts JOIN memories m ON m.id = memories_fts.rowid
                WHERE memories_fts MATCH ? AND {filters} ORDER BY rank LIMIT 300"
            )
        } else {
            format!(
                "SELECT m.*, 0.0 AS rank FROM memories m WHERE {filters} ORDER BY m.observed_at DESC LIMIT 1000"
            )
        };
        let mut stmt = self.db.prepare(&sql)?;
        let rows = stmt
            .query_map(params_from_iter(args), |row| {
                Ok((memory_row(row)?, row.get::<_, f64>("rank")?))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        let best = rows.iter().fold(0.0_f64, |best, (_, rank)| best.min(*rank));
        let tags = query["tags"]
            .as_array()
            .into_iter()
            .flatten()
            .map(|tag| json!(s(tag).to_lowercase()))
            .collect::<Vec<_>>();
        let now = now_ms();
        let mut scored = Vec::new();
        for (memory, rank) in rows {
            if !tags.iter().all(|tag| {
                memory["tags"]
                    .as_array()
                    .is_some_and(|have| have.contains(tag))
            }) {
                continue;
            }
            let dist = near
                .filter(|near| memory["pos"].is_object() && near["dim"] == memory["pos"]["dim"])
                .map(|near| distance(near, &memory["pos"]));
            if dist
                .zip(radius)
                .is_some_and(|(distance, radius)| distance > radius)
            {
                continue;
            }
            let recency =
                (-(now - integer(&memory["observedAt"])) as f64 / (7.0 * 86_400_000.0)).exp();
            let proximity = dist.map_or(0.0, |dist| (-dist / 200.0).exp());
            let penalty = match s(&memory["status"]) {
                "gone" => 0.4,
                "changed" => 0.1,
                _ => 0.0,
            };
            let importance = n(&memory["importance"]);
            let score = if terms.is_some() {
                let relevance = if best < 0.0 { rank / best } else { 0.0 };
                0.55 * relevance + 0.15 * recency + 0.2 * proximity + 0.1 * importance - penalty
            } else {
                0.45 * proximity + 0.3 * recency + 0.25 * importance - penalty
            };
            let mut result = json!({"memory": memory, "score": score});
            if let Some(dist) = dist {
                result["distance"] = json!(dist);
            }
            scored.push((score, result));
        }
        scored.sort_by(|a, b| b.0.total_cmp(&a.0));
        Ok(scored
            .into_iter()
            .take(limit)
            .map(|(_, result)| result)
            .collect())
    }
}

pub fn format_memory(
    memory: &Value,
    distance: Option<f64>,
    full: bool,
    body_chars: usize,
) -> String {
    let mut parts = vec![format!(
        "#{} {} \"{}\"",
        memory["id"],
        s(&memory["kind"]),
        s(&memory["title"])
    )];
    if let Some(pos) = memory.get("pos") {
        parts.push(format!("@ {} {}", fmt_pos(pos), short_dim(s(&pos["dim"]))));
    }
    if let Some(distance) = distance {
        parts.push(fmt_distance(distance));
    }
    parts.push(fmt_seen(integer(&memory["observedAt"]), now_ms()));
    let status = s(&memory["status"]);
    if status != "valid" {
        parts.push(status.to_uppercase());
    }
    let tags = memory["tags"]
        .as_array()
        .into_iter()
        .flatten()
        .map(s)
        .collect::<Vec<_>>();
    if !tags.is_empty() {
        parts.push(format!("[{}]", tags.join(" ")));
    }
    let text = s(&memory["body"]);
    let mut out = parts.join(" · ");
    if !text.is_empty() {
        let body = if full {
            text.to_owned()
        } else {
            truncate(text, body_chars)
        };
        out.push_str(&format!("\n    {}", body.replace('\n', "\n    ")));
    }
    out
}
