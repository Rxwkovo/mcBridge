use std::collections::{HashMap, HashSet};

use rusqlite::params_from_iter;

use super::*;

fn chunk_row(row: &Row<'_>) -> rusqlite::Result<Value> {
    Ok(json!({
        "dim": row.get::<_, String>("dim")?,
        "cx": row.get::<_, i64>("cx")?,
        "cz": row.get::<_, i64>("cz")?,
        "y": row.get::<_, Option<f64>>("surface_y")?.map(game_number),
        "biome": row.get::<_, Option<String>>("biome")?,
        "counts": read_json(row, row.as_ref().column_index("counts")?)?,
        "firstSeen": row.get::<_, i64>("first_seen")?,
        "seenAt": row.get::<_, i64>("seen_at")?,
    }))
}

pub fn chunk_of(pos: &Value) -> (i64, i64) {
    (
        (n(&pos["x"]) / 16.0).floor() as i64,
        (n(&pos["z"]) / 16.0).floor() as i64,
    )
}

pub(super) fn chunk_key(chunk: &Value) -> (i64, i64) {
    (integer(&chunk["cx"]), integer(&chunk["cz"]))
}

pub(super) fn is_rare(id: &str) -> bool {
    includes(id, &["diamond", "emerald", "ancient_debris"])
}

fn includes(value: &str, terms: &[&str]) -> bool {
    terms.iter().any(|term| value.contains(term))
}

pub(super) fn water_biome(biome: &str) -> bool {
    includes(biome, &["ocean", "river"])
}

impl Store {
    pub(super) fn map_upsert(
        &self,
        world: &str,
        dim: &str,
        chunks: &[Value],
        now: i64,
    ) -> Result<i64> {
        let mut exists = self.db.prepare_cached(
            "SELECT 1 FROM chunks WHERE world = ? AND dim = ? AND cx = ? AND cz = ?",
        )?;
        let mut upsert = self.db.prepare_cached(
            "INSERT INTO chunks(world, dim, cx, cz, surface_y, biome, counts, first_seen, seen_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
             ON CONFLICT(world, dim, cx, cz) DO UPDATE SET
               surface_y = excluded.surface_y, biome = excluded.biome, counts = excluded.counts, seen_at = excluded.seen_at",
        )?;
        let mut added = 0;
        for chunk in chunks {
            let coordinate = |key: &str| {
                chunk[key]
                    .as_i64()
                    .ok_or_else(|| anyhow::anyhow!("Scan chunk is missing integer {key}."))
            };
            let cx = coordinate("cx")?;
            let cz = coordinate("cz")?;
            if !exists.exists(params![world, dim, cx, cz])? {
                added += 1;
            }
            let counts = chunk
                .get("counts")
                .filter(|counts| !counts.is_null())
                .map_or_else(|| "{}".into(), Value::to_string);
            upsert.execute(params![
                world,
                dim,
                cx,
                cz,
                chunk["y"].as_f64(),
                chunk["biome"].as_str(),
                counts,
                now,
                now
            ])?;
        }
        Ok(added)
    }

    pub fn map_get(&self, world: &str, dim: &str, cx: i64, cz: i64) -> Result<Option<Value>> {
        Ok(self
            .db
            .query_row(
                "SELECT * FROM chunks WHERE world = ? AND dim = ? AND cx = ? AND cz = ?",
                params![world, dim, cx, cz],
                chunk_row,
            )
            .optional()?)
    }

    pub fn map_count(&self, world: &str, dim: Option<&str>) -> Result<i64> {
        Ok(if let Some(dim) = dim.filter(|dim| !dim.is_empty()) {
            self.db.query_row(
                "SELECT COUNT(*) FROM chunks WHERE world = ? AND dim = ?",
                params![world, dim],
                |row| row.get(0),
            )?
        } else {
            self.db.query_row(
                "SELECT COUNT(*) FROM chunks WHERE world = ?",
                [world],
                |row| row.get(0),
            )?
        })
    }

    fn map_around(
        &self,
        world: &str,
        dim: &str,
        cx: i64,
        cz: i64,
        radius: i64,
    ) -> Result<Vec<Value>> {
        let mut stmt = self.db.prepare_cached(
            "SELECT * FROM chunks WHERE world = ? AND dim = ? AND cx BETWEEN ? AND ? AND cz BETWEEN ? AND ? ORDER BY cx, cz",
        )?;
        Ok(stmt
            .query_map(
                params![
                    world,
                    dim,
                    cx - radius,
                    cx + radius,
                    cz - radius,
                    cz + radius
                ],
                chunk_row,
            )?
            .collect::<rusqlite::Result<_>>()?)
    }

    pub fn map_has_around(
        &self,
        world: &str,
        dim: &str,
        cx: i64,
        cz: i64,
        radius: i64,
    ) -> Result<bool> {
        let mut stmt = self.db.prepare_cached(
            "SELECT 1 FROM chunks WHERE world = ? AND dim = ? AND cx BETWEEN ? AND ? AND cz BETWEEN ? AND ?",
        )?;
        Ok(stmt.exists(params![
            world,
            dim,
            cx - radius,
            cx + radius,
            cz - radius,
            cz + radius
        ])?)
    }

    pub fn map_frontier(
        &self,
        world: &str,
        dim: &str,
        from: &Value,
        options: &Value,
    ) -> Result<Vec<Value>> {
        let radius = options["radius"].as_i64().unwrap_or(32);
        let (pcx, pcz) = chunk_of(from);
        let known = self.map_around(world, dim, pcx, pcz, radius + 1)?;
        let known_coords: HashSet<_> = known.iter().map(chunk_key).collect();
        let dx = n(&options["heading"]["dx"]);
        let dz = n(&options["heading"]["dz"]);
        let length = dx.hypot(dz);
        let heading = (length > 1e-6).then(|| (dx / length, dz / length));
        let mut best: Vec<(f64, Value)> = Vec::new();
        let mut indices = HashMap::new();
        for chunk in &known {
            if chunk["y"].is_null() {
                continue;
            }
            let (cx, cz) = chunk_key(chunk);
            for (dx, dz) in [(1, 0), (-1, 0), (0, 1), (0, -1)] {
                let (x, z) = (cx + dx, cz + dz);
                if known_coords.contains(&(x, z)) {
                    continue;
                }
                let (ox, oz) = ((x - pcx) as f64, (z - pcz) as f64);
                let distance = ox.hypot(oz);
                if distance > radius as f64 {
                    continue;
                }
                let mut score = distance;
                if let Some((hx, hz)) = heading.filter(|_| distance > 0.0) {
                    score += (1.0 - (ox * hx + oz * hz) / distance) * 4.0;
                }
                if options["avoidWater"].as_bool() != Some(false) && water_biome(s(&chunk["biome"]))
                {
                    score += 6.0;
                }
                let candidate = || {
                    (
                        score,
                        json!({
                            "cx": x, "cz": z, "via": chunk, "score": score, "distanceChunks": distance,
                            "target": { "x": cx * 16 + 8, "y": chunk["y"], "z": cz * 16 + 8 },
                        }),
                    )
                };
                if let Some(&index) = indices.get(&(x, z)) {
                    let entry: &mut (f64, Value) = &mut best[index];
                    if score < entry.0 {
                        *entry = candidate();
                    }
                } else {
                    indices.insert((x, z), best.len());
                    best.push(candidate());
                }
            }
        }
        best.sort_by(|a, b| a.0.total_cmp(&b.0));
        Ok(best.into_iter().map(|(_, candidate)| candidate).collect())
    }

    pub fn map_find_resources(
        &self,
        world: &str,
        dim: &str,
        terms: &[String],
        from: &Value,
        limit: usize,
    ) -> Result<Vec<Value>> {
        let terms = terms
            .iter()
            .map(|term| term.to_lowercase())
            .filter(|term| term.encode_utf16().count() >= 3)
            .collect::<Vec<_>>();
        if terms.is_empty() {
            return Ok(Vec::new());
        }
        let conditions = vec!["counts LIKE ? ESCAPE '!'"; terms.len()].join(" OR ");
        let mut stmt = self.db.prepare(&format!(
            "SELECT * FROM chunks WHERE world = ? AND dim = ? AND ({conditions}) ORDER BY cx, cz"
        ))?;
        let params = [world.to_owned(), dim.to_owned()]
            .into_iter()
            .chain(terms.iter().map(|term| {
                let literal = term
                    .replace('!', "!!")
                    .replace('%', "!%")
                    .replace('_', "!_");
                format!("%{literal}%")
            }));
        let rows = stmt.query_map(params_from_iter(params), chunk_row)?;
        let mut out = Vec::new();
        for row in rows {
            let chunk = row?;
            let matches = chunk["counts"]
                .as_object()
                .into_iter()
                .flatten()
                .filter(|(id, _)| terms.iter().any(|term| id.contains(term.as_str())))
                .map(|(id, count)| (id.clone(), count.clone()))
                .collect::<serde_json::Map<_, _>>();
            if matches.is_empty() {
                continue;
            }
            let (cx, cz) = chunk_key(&chunk);
            let dx = (cx * 16 + 8) as f64 - n(&from["x"]);
            let dz = (cz * 16 + 8) as f64 - n(&from["z"]);
            let distance = dx.hypot(dz);
            out.push((
                distance,
                json!({"chunk": chunk, "matches": matches, "distance": distance}),
            ));
        }
        out.sort_by(|a, b| a.0.total_cmp(&b.0));
        Ok(out.into_iter().take(limit).map(|(_, item)| item).collect())
    }

    pub fn map_render(
        &self,
        world: &str,
        dim: &str,
        centre: &Value,
        radius: i64,
        markers: Option<&Value>,
    ) -> Result<String> {
        let (cx, cz) = chunk_of(centre);
        let known: HashMap<_, _> = self
            .map_around(world, dim, cx, cz, radius)?
            .into_iter()
            .map(|chunk| (chunk_key(&chunk), chunk))
            .collect();
        let mut overlay = HashMap::new();
        for marker in markers.and_then(Value::as_array).into_iter().flatten() {
            overlay.entry(chunk_of(marker)).or_insert(marker);
        }
        let mut used = Vec::<(&str, &str)>::new();
        let (x0, z0) = ((cx - radius) * 16, (cz - radius) * 16);
        let mut lines = vec![format!(
            "north ↑ · 1 char = 1 chunk (16×16) · top-left block {x0} {z0}"
        )];
        for dz in -radius..=radius {
            let mut line = String::new();
            for dx in -radius..=radius {
                let key = (cx + dx, cz + dz);
                let (glyph, label) = if dx == 0 && dz == 0 {
                    ("@", "you")
                } else if let Some(marker) = overlay.get(&key) {
                    (s(&marker["glyph"]), s(&marker["label"]))
                } else if let Some(chunk) = known.get(&key) {
                    let rare = chunk["counts"]
                        .as_object()
                        .is_some_and(|counts| counts.keys().any(|id| is_rare(id)));
                    if rare {
                        ("$", "rare ores")
                    } else {
                        terrain(short_id(s(&chunk["biome"])))
                    }
                } else {
                    ("?", "unexplored")
                };
                line.push_str(glyph);
                if let Some(entry) = used.iter_mut().find(|entry| entry.0 == glyph) {
                    entry.1 = label;
                } else {
                    used.push((glyph, label));
                }
            }
            lines.push(line);
        }
        lines.push(
            used.into_iter()
                .map(|(glyph, label)| format!("{glyph} {label}"))
                .collect::<Vec<_>>()
                .join(" · "),
        );
        Ok(lines.join("\n"))
    }
}

fn terrain(biome: &str) -> (&'static str, &'static str) {
    if water_biome(biome) {
        ("~", "water")
    } else if includes(
        biome,
        &["peak", "mountain", "slope", "windswept", "stony", "jagged"],
    ) {
        ("^", "mountains")
    } else if includes(biome, &["snow", "ice", "frozen"]) {
        ("*", "snow/ice")
    } else if includes(biome, &["desert", "badlands", "savanna", "beach"]) {
        (":", "dry/sand")
    } else if includes(
        biome,
        &[
            "forest", "taiga", "jungle", "grove", "swamp", "mangrove", "cherry", "woodland",
        ],
    ) {
        ("T", "forest")
    } else {
        (".", "land")
    }
}
