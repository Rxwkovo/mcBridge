//! Native storage using the same schema and per-world keys as the TypeScript runtime.
mod goals;
mod map;
mod memory;
mod observe;
#[cfg(test)]
mod tests;

use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use anyhow::{Result, bail};
use rusqlite::{Connection, OptionalExtension, Row, params};
use serde_json::{Value, json};

pub use goals::format_goal_tree;
pub use map::chunk_of;
pub use memory::format_memory;
pub use observe::{format_observe_report, poi_title};

pub struct Store {
    db: Connection,
}

impl Store {
    pub fn open(path: &Path) -> Result<Self> {
        if path != Path::new(":memory:")
            && let Some(parent) = path
                .parent()
                .filter(|parent| !parent.as_os_str().is_empty())
        {
            std::fs::create_dir_all(parent)?;
        }
        let mut db = Connection::open(path)?;
        db.busy_timeout(std::time::Duration::from_secs(3))?;
        db.execute_batch("PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;")?;
        let migrations = [
            include_str!("store/schema-1.sql"),
            include_str!("store/schema-2.sql"),
        ];
        let tx = db.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
        let version = tx.pragma_query_value(None, "user_version", |row| row.get::<_, u32>(0))?;
        for (index, sql) in migrations.iter().enumerate().skip(version as usize) {
            tx.execute_batch(sql)?;
            tx.pragma_update(None, "user_version", index as u32 + 1)?;
        }
        tx.commit()?;
        Ok(Self { db })
    }

    pub(super) fn transaction<T>(&self, action: impl FnOnce(&Self) -> Result<T>) -> Result<T> {
        if self.db.is_autocommit() {
            let tx = rusqlite::Transaction::new_unchecked(
                &self.db,
                rusqlite::TransactionBehavior::Immediate,
            )?;
            let value = action(self)?;
            tx.commit()?;
            return Ok(value);
        }

        self.db.execute_batch("SAVEPOINT agent_write")?;
        match action(self) {
            Ok(value) => {
                self.db.execute_batch("RELEASE agent_write")?;
                Ok(value)
            }
            Err(error) => {
                self.db
                    .execute_batch("ROLLBACK TO agent_write; RELEASE agent_write")?;
                Err(error)
            }
        }
    }

    pub fn kv_get(&self, world: &str, key: &str) -> Result<Option<Value>> {
        Ok(self
            .db
            .query_row(
                "SELECT value FROM kv WHERE world = ? AND key = ?",
                params![world, key],
                |row| read_json(row, 0),
            )
            .optional()?)
    }

    pub fn kv_set(&self, world: &str, key: &str, value: &Value) -> Result<()> {
        self.db.execute(
            "INSERT INTO kv(world, key, value) VALUES (?, ?, ?) ON CONFLICT(world, key) DO UPDATE SET value = excluded.value",
            params![world, key, value.to_string()],
        )?;
        Ok(())
    }

    pub fn skill_save(
        &self,
        world: &str,
        name: &str,
        description: &str,
        code: &str,
    ) -> Result<bool> {
        self.transaction(|store| {
            let existed = store.skill_get(world, name)?.is_some();
            let now = now_ms();
            store.db.execute(
                "INSERT INTO script_skills(world, name, description, code, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)
                 ON CONFLICT(world, name) DO UPDATE SET description = excluded.description, code = excluded.code, updated_at = excluded.updated_at",
                params![world, name, description, code, now, now],
            )?;
            Ok(!existed)
        })
    }

    pub fn skill_get(&self, world: &str, name: &str) -> Result<Option<Value>> {
        Ok(self
            .db
            .query_row(
                "SELECT * FROM script_skills WHERE world = ? AND name = ?",
                params![world, name],
                skill_row,
            )
            .optional()?)
    }

    pub fn skill_list(&self, world: &str) -> Result<Vec<Value>> {
        let mut stmt = self.db.prepare(
            "SELECT * FROM script_skills WHERE world = ? ORDER BY max(updated_at, coalesce(last_run_at, 0)) DESC, name",
        )?;
        Ok(stmt
            .query_map([world], skill_row)?
            .collect::<rusqlite::Result<Vec<_>>>()?)
    }

    pub fn skill_delete(&self, world: &str, name: &str) -> Result<bool> {
        Ok(self.db.execute(
            "DELETE FROM script_skills WHERE world = ? AND name = ?",
            params![world, name],
        )? > 0)
    }

    pub fn skill_record_run(&self, world: &str, name: &str, ok: bool) -> Result<()> {
        self.db.execute(
            "UPDATE script_skills SET runs = runs + 1, last_ok = ?, last_run_at = ? WHERE world = ? AND name = ?",
            params![ok, now_ms(), world, name],
        )?;
        Ok(())
    }
}

fn skill_row(row: &Row<'_>) -> rusqlite::Result<Value> {
    let mut skill = json!({
        "name": row.get::<_, String>("name")?,
        "description": row.get::<_, String>("description")?,
        "code": row.get::<_, String>("code")?,
        "runs": row.get::<_, i64>("runs")?,
        "createdAt": row.get::<_, i64>("created_at")?,
        "updatedAt": row.get::<_, i64>("updated_at")?,
    });
    if let Some(ok) = row.get::<_, Option<bool>>("last_ok")? {
        skill["lastOk"] = json!(ok);
    }
    if let Some(last) = row.get::<_, Option<i64>>("last_run_at")? {
        skill["lastRunAt"] = json!(last);
    }
    Ok(skill)
}

pub fn brief_skills(skills: &[Value], max: usize) -> Option<String> {
    if skills.is_empty() {
        return None;
    }
    let names = skills
        .iter()
        .take(max)
        .map(|skill| s(&skill["name"]))
        .collect::<Vec<_>>();
    let mut line = format!("skills (run_skill): {}", names.join(", "));
    if skills.len() > max {
        line.push_str(&format!(" +{} more (list_skills)", skills.len() - max));
    }
    Some(line)
}

fn read_json(row: &Row<'_>, index: usize) -> rusqlite::Result<Value> {
    let text: String = row.get(index)?;
    parse_json(&text, index)
}

fn parse_json(text: &str, index: usize) -> rusqlite::Result<Value> {
    serde_json::from_str(text).map_err(|e| {
        rusqlite::Error::FromSqlConversionFailure(index, rusqlite::types::Type::Text, Box::new(e))
    })
}

fn s(value: &Value) -> &str {
    value.as_str().unwrap_or_default()
}

fn n(value: &Value) -> f64 {
    value.as_f64().unwrap_or_default()
}

fn integer(value: &Value) -> i64 {
    value.as_i64().unwrap_or_else(|| n(value) as i64)
}

fn game_number(number: f64) -> Value {
    if number.fract() == 0.0 && number.abs() < i64::MAX as f64 {
        json!(number as i64)
    } else {
        json!(number)
    }
}

fn round(value: f64) -> i64 {
    (value + 0.5).floor() as i64
}

fn position(value: &Value) -> Result<(&str, i64, i64, i64)> {
    let Some(dim) = value["dim"].as_str() else {
        bail!("Position is missing its dimension.");
    };
    let coordinate = |key: &str| -> Result<i64> {
        value[key]
            .as_f64()
            .map(round)
            .ok_or_else(|| anyhow::anyhow!("Position is missing {key}."))
    };
    Ok((dim, coordinate("x")?, coordinate("y")?, coordinate("z")?))
}

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}

pub fn distance(a: &Value, b: &Value) -> f64 {
    let delta = |key: &str| n(&a[key]) - n(&b[key]);
    delta("x").hypot(delta("y")).hypot(delta("z"))
}

pub fn short_id(id: &str) -> &str {
    id.strip_prefix("minecraft:").unwrap_or(id)
}

pub fn short_dim(dim: &str) -> &str {
    let dim = short_id(dim);
    dim.strip_prefix("the_").unwrap_or(dim)
}

pub fn fmt_pos(p: &Value) -> String {
    format!(
        "{} {} {}",
        round(n(&p["x"])),
        round(n(&p["y"])),
        round(n(&p["z"]))
    )
}

pub fn fmt_distance(meters: f64) -> String {
    if meters >= 10_000.0 {
        format!("{:.1}km", meters / 1_000.0)
    } else {
        format!("{}m", round(meters))
    }
}

pub fn fmt_age(then: i64, now: i64) -> String {
    let seconds = round((now as f64 - then as f64) / 1_000.0).max(0);
    match seconds {
        0..=4 => "now".into(),
        5..=59 => format!("{seconds}s"),
        60..=3599 => format!("{}m", round(seconds as f64 / 60.0)),
        3600..=86399 => format!("{}h", round(seconds as f64 / 3_600.0)),
        _ => format!("{}d", round(seconds as f64 / 86_400.0)),
    }
}

pub fn fmt_seen(then: i64, now: i64) -> String {
    let age = fmt_age(then, now);
    if age == "now" {
        "seen just now".into()
    } else {
        format!("seen {age} ago")
    }
}

pub fn truncate(text: &str, max: usize) -> String {
    let flat = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if flat.encode_utf16().count() <= max {
        return flat;
    }
    String::from_utf16_lossy(
        &flat
            .encode_utf16()
            .take(max.saturating_sub(1))
            .collect::<Vec<_>>(),
    ) + "…"
}

pub fn fmt_items(items: &Value, limit: usize) -> String {
    let mut entries = items
        .as_object()
        .into_iter()
        .flatten()
        .filter_map(|(id, value)| {
            value
                .as_f64()
                .filter(|&count| count > 0.0)
                .map(|count| (id, count))
        })
        .collect::<Vec<_>>();
    entries.sort_by(|a, b| b.1.total_cmp(&a.1));
    let mut shown = entries
        .iter()
        .take(limit)
        .map(|(id, count)| format!("{}×{}", short_id(id), count))
        .collect::<Vec<_>>();
    if entries.len() > limit {
        shown.push(format!("+{} more", entries.len() - limit));
    }
    shown.join(" ")
}
