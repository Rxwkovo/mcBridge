use std::collections::{HashMap, HashSet};

use rusqlite::params_from_iter;
use rusqlite::types::Value as Sql;

use super::*;

fn goal_row(row: &Row<'_>) -> rusqlite::Result<Value> {
    Ok(json!({
        "id": row.get::<_, i64>("id")?,
        "parentId": row.get::<_, Option<i64>>("parent_id")?,
        "title": row.get::<_, String>("title")?,
        "detail": row.get::<_, String>("detail")?,
        "doneWhen": row.get::<_, String>("done_when")?,
        "status": row.get::<_, String>("status")?,
        "priority": game_number(row.get::<_, f64>("priority")?),
        "outcome": row.get::<_, String>("outcome")?,
        "createdAt": row.get::<_, i64>("created_at")?,
        "updatedAt": row.get::<_, i64>("updated_at")?,
    }))
}

fn required_goal(id: i64, goal: Option<Value>) -> Result<Value> {
    goal.ok_or_else(|| anyhow::anyhow!("No goal #{id} in this world."))
}

impl Store {
    pub fn goal_add(&self, world: &str, goal: &Value) -> Result<Value> {
        self.transaction(|store| {
            let parent = goal["parentId"].as_i64();
            if let Some(parent) = parent {
                required_goal(parent, store.goal_get(world, parent)?)?;
            }
            let now = now_ms();
            let id = store.db.query_row(
                "INSERT INTO goals(world, parent_id, title, detail, done_when, status, priority, created_at, updated_at)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
                params![world, parent, s(&goal["title"]).trim(), s(&goal["detail"]).trim(), s(&goal["doneWhen"]).trim(),
                    goal["status"].as_str().unwrap_or("pending"), n(&goal["priority"]), now, now],
                |row| row.get(0),
            )?;
            required_goal(id, store.goal_get(world, id)?)
        })
    }

    pub fn goal_get(&self, world: &str, id: i64) -> Result<Option<Value>> {
        Ok(self
            .db
            .query_row(
                "SELECT * FROM goals WHERE world = ? AND id = ?",
                params![world, id],
                goal_row,
            )
            .optional()?)
    }

    pub fn goal_all(&self, world: &str) -> Result<Vec<Value>> {
        let mut stmt = self
            .db
            .prepare_cached("SELECT * FROM goals WHERE world = ? ORDER BY id")?;
        Ok(stmt
            .query_map([world], goal_row)?
            .collect::<rusqlite::Result<_>>()?)
    }

    pub fn goal_update(&self, world: &str, id: i64, patch: &Value) -> Result<Value> {
        self.transaction(|store| {
            let goal = required_goal(id, store.goal_get(world, id)?)?;
            if let Some(parent) = patch["parentId"].as_i64() {
                let mut next = Some(parent);
                let mut seen = HashSet::new();
                while let Some(ancestor) = next.filter(|ancestor| seen.insert(*ancestor)) {
                    if ancestor == id {
                        bail!("Goal #{parent} is inside #{id}; that would create a cycle.");
                    }
                    next = required_goal(ancestor, store.goal_get(world, ancestor)?)?["parentId"]
                        .as_i64();
                }
            }
            let mut sets = Vec::new();
            let mut args = Vec::new();
            let mut set = |column: &str, value: Sql| {
                sets.push(format!("{column} = ?"));
                args.push(value);
            };
            for (field, column) in [
                ("title", "title"),
                ("detail", "detail"),
                ("doneWhen", "done_when"),
                ("outcome", "outcome"),
                ("status", "status"),
            ] {
                if let Some(text) = patch[field].as_str() {
                    let text = if column == "status" {
                        text
                    } else {
                        text.trim()
                    };
                    set(column, text.to_owned().into());
                }
            }
            if let Some(priority) = patch["priority"].as_f64() {
                set("priority", priority.into());
            }
            if let Some(parent) = patch.get("parentId") {
                set("parent_id", parent.as_i64().map_or(Sql::Null, Sql::from));
            }
            if sets.is_empty() {
                return Ok(goal);
            }
            sets.push("updated_at = ?".to_owned());
            args.extend([now_ms().into(), world.to_owned().into(), id.into()]);
            store.db.execute(
                &format!(
                    "UPDATE goals SET {} WHERE world = ? AND id = ?",
                    sets.join(", ")
                ),
                params_from_iter(args),
            )?;
            required_goal(id, store.goal_get(world, id)?)
        })
    }

    pub fn goal_delete(&self, world: &str, id: i64) -> Result<bool> {
        Ok(self.db.execute(
            "DELETE FROM goals WHERE world = ? AND id = ?",
            params![world, id],
        )? > 0)
    }

    pub fn goal_next(&self, world: &str) -> Result<Option<Value>> {
        let goals = self.goal_all(world)?;
        let tree = children(&goals);
        let mut stack: Vec<(&Value, Vec<&Value>)> = tree
            .get(&None)
            .into_iter()
            .flatten()
            .rev()
            .map(|goal| (*goal, Vec::new()))
            .collect();
        while let Some((goal, mut path)) = stack.pop() {
            if !matches!(s(&goal["status"]), "active" | "pending") {
                continue;
            }
            let children = tree
                .get(&goal["id"].as_i64())
                .into_iter()
                .flatten()
                .filter(|child| is_open(child))
                .collect::<Vec<_>>();
            if children.is_empty() {
                return Ok(Some(json!({ "goal": goal, "path": path })));
            }
            path.push(goal);
            stack.extend(
                children
                    .into_iter()
                    .rev()
                    .map(|child| (*child, path.clone())),
            );
        }
        Ok(None)
    }
}

fn is_open(goal: &Value) -> bool {
    matches!(s(&goal["status"]), "pending" | "active" | "blocked")
}

fn children(goals: &[Value]) -> HashMap<Option<i64>, Vec<&Value>> {
    let mut children: HashMap<Option<i64>, Vec<&Value>> = HashMap::new();
    let ids: HashSet<_> = goals
        .iter()
        .filter_map(|goal| goal["id"].as_i64())
        .collect();
    for goal in goals {
        let parent = goal["parentId"].as_i64().filter(|id| ids.contains(id));
        children.entry(parent).or_default().push(goal);
    }
    for siblings in children.values_mut() {
        siblings.sort_by(|a, b| {
            (s(&b["status"]) == "active")
                .cmp(&(s(&a["status"]) == "active"))
                .then_with(|| n(&b["priority"]).total_cmp(&n(&a["priority"])))
                .then_with(|| integer(&a["id"]).cmp(&integer(&b["id"])))
        });
    }
    children
}

pub fn format_goal_tree(goals: &[Value], all: bool, next_id: Option<i64>) -> String {
    let tree = children(goals);
    let mut stack: Vec<_> = tree
        .get(&None)
        .into_iter()
        .flatten()
        .rev()
        .map(|goal| (*goal, 0))
        .collect();
    let mut lines = Vec::new();
    let mut hidden = 0;
    while let Some((goal, depth)) = stack.pop() {
        if !all && !is_open(goal) {
            hidden += 1;
            continue;
        }
        let mut line = format!(
            "{}#{} [{}] {}",
            "  ".repeat(depth),
            goal["id"],
            s(&goal["status"]),
            s(&goal["title"])
        );
        let priority = n(&goal["priority"]);
        if priority != 0.0 {
            line.push_str(&format!(" (p{priority})"));
        }
        let done_when = s(&goal["doneWhen"]);
        if !done_when.is_empty() {
            line.push_str(&format!(" — done when: {done_when}"));
        }
        let outcome = s(&goal["outcome"]);
        if !outcome.is_empty() {
            let prefix = if is_open(goal) { " · note: " } else { " → " };
            line.push_str(prefix);
            line.push_str(outcome);
        }
        if next_id.is_some() && goal["id"].as_i64() == next_id {
            line.push_str(" ◀ next");
        }
        lines.push(line);
        stack.extend(
            tree.get(&goal["id"].as_i64())
                .into_iter()
                .flatten()
                .rev()
                .map(|child| (*child, depth + 1)),
        );
    }
    if hidden > 0 {
        let plural = if hidden == 1 { "" } else { "s" };
        lines.push(format!(
            "({hidden} closed goal{plural} hidden; all=true shows them)"
        ));
    }
    lines.join("\n")
}
