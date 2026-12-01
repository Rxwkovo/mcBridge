use std::collections::{HashMap, HashSet, VecDeque};

use serde::Deserialize;

use super::*;
use crate::agent::store::{fmt_pos, fmt_seen, now_ms};

#[derive(Clone, Deserialize)]
pub(super) struct Recipe {
    #[serde(rename = "ref")]
    pub reference: String,
    known: bool,
    #[serde(rename = "type")]
    recipe_type: String,
    result: Product,
    ingredients: Vec<Vec<String>>,
    width: Option<u64>,
    height: Option<u64>,
    station: Option<String>,
}

#[derive(Clone, Deserialize)]
struct Product {
    id: String,
    count: u64,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Kind {
    Craft,
    Smelt,
    Other,
}

impl Kind {
    pub(super) fn name(self) -> &'static str {
        match self {
            Self::Craft => "craft",
            Self::Smelt => "smelt",
            Self::Other => "other",
        }
    }
}

impl Recipe {
    fn kind(&self) -> Kind {
        match self.recipe_type.as_str() {
            "crafting" => Kind::Craft,
            "smelting" | "blasting" | "smoking" | "campfire_cooking" => Kind::Smelt,
            _ => Kind::Other,
        }
    }

    fn needs_table(&self) -> bool {
        self.kind() == Kind::Craft
            && match (self.width, self.height) {
                (Some(w), Some(h)) => w > 2 || h > 2,
                _ => self.ingredients.len() > 4,
            }
    }
}

pub(super) struct Step {
    pub recipe: Recipe,
    pub id: String,
    pub quantity: u64,
    pub kind: Kind,
    pub needs_table: bool,
    inputs: Counts,
    times: u64,
}

#[derive(Default)]
pub(super) struct Plan {
    target: String,
    quantity: u64,
    pub steps: Vec<Step>,
    pub gather: Counts,
    pub uses: Counts,
    pub leftovers: Counts,
    locked: Vec<String>,
}

impl Plan {
    pub(super) fn format(&self) -> String {
        let verdict = if !self.gather.is_empty() {
            "needs materials first"
        } else if self.steps.is_empty() {
            "already in inventory"
        } else {
            "craftable now from inventory"
        };
        let mut lines = vec![format!(
            "# plan {} ×{} — {verdict}",
            short_id(&self.target),
            self.quantity
        )];
        if !self.uses.is_empty() {
            lines.push(format!(
                "uses from inventory: {}",
                format_counts(&self.uses)
            ));
        }
        if !self.gather.is_empty() {
            lines.push(format!("gather: {}", format_counts(&self.gather)));
        }
        if !self.locked.is_empty() {
            lines.push(format!(
                "locked recipes (not unlocked yet, recipe book cannot place them): {}",
                self.locked
                    .iter()
                    .map(|id| short_id(id))
                    .collect::<Vec<_>>()
                    .join(", ")
            ));
        }
        if !self.steps.is_empty() {
            lines.push("steps:".into());
        }
        let mut smelts = 0u64;
        for (i, step) in self.steps.iter().enumerate() {
            let station = match step.kind {
                Kind::Craft if step.needs_table => "crafting table",
                Kind::Craft => "inventory 2×2",
                Kind::Smelt => {
                    smelts = smelts.saturating_add(step.times);
                    &step.recipe.recipe_type
                }
                Kind::Other => step
                    .recipe
                    .station
                    .as_deref()
                    .map(short_id)
                    .unwrap_or(&step.recipe.recipe_type),
            };
            let repetitions = if step.times > 1 {
                format!(" ({} crafts)", step.times)
            } else {
                String::new()
            };
            lines.push(format!(
                "{}. {} {} ×{} ← {} [{station}]{repetitions}",
                i + 1,
                step.kind.name(),
                short_id(&step.id),
                step.quantity,
                format_counts(&step.inputs)
            ));
        }
        if smelts > 0 {
            let plural = if smelts == 1 { "" } else { "s" };
            lines.push(format!(
                "fuel: {smelts} smelt{plural} (1 coal or charcoal smelts 8, 1 plank 1.5)"
            ));
        }
        if !self.leftovers.is_empty() {
            lines.push(format!("leftovers: {}", format_counts(&self.leftovers)));
        }
        lines.join("\n")
    }
}

const RAW_SUFFIXES: [&str; 12] = [
    "_log",
    "_wood",
    "_stem",
    "_hyphae",
    "cobblestone",
    "dirt",
    "sand",
    "gravel",
    "clay_ball",
    "string",
    "feather",
    "leather",
];
const RAW_COST: f64 = 3.0;
const MAX_DEPTH: usize = 12;

fn prefer_raw(id: &str) -> bool {
    RAW_SUFFIXES.iter().any(|suffix| id.ends_with(suffix))
}

pub(super) type RecipeCache = HashMap<String, Vec<Recipe>>;

struct Planner<'a> {
    recipes: &'a RecipeCache,
    initial: &'a Counts,
    stock: Counts,
    known_only: bool,
    cost_memo: HashMap<String, f64>,
    plan: Plan,
}

impl<'a> Planner<'a> {
    fn usable(&self, id: &str) -> (Vec<&'a Recipe>, bool) {
        let mut choices = self
            .recipes
            .get(id)
            .into_iter()
            .flatten()
            .filter(|r| r.result.id == id && r.result.count > 0 && !r.ingredients.is_empty())
            .collect::<Vec<_>>();
        if choices.iter().any(|r| r.kind() != Kind::Other) {
            choices.retain(|r| r.kind() != Kind::Other);
        }
        let has_known = choices.iter().any(|r| r.known);
        let locked = !choices.is_empty() && !has_known;
        if self.known_only || has_known {
            choices.retain(|r| r.known);
        }
        (choices, locked)
    }

    fn cost(&mut self, id: &str, depth: usize, visiting: &mut HashSet<String>) -> (f64, bool) {
        if count(&self.stock, id) > 0 {
            return (0.0, true);
        }
        if let Some(cost) = self.cost_memo.get(id) {
            return (*cost, true);
        }
        if visiting.contains(id) {
            return (f64::INFINITY, false);
        }
        if depth > MAX_DEPTH || prefer_raw(id) {
            return (RAW_COST, true);
        }
        let (recipes, _) = self.usable(id);
        if recipes.is_empty() {
            return (RAW_COST, true);
        }
        visiting.insert(id.to_owned());
        let mut best = f64::INFINITY;
        let mut all_acyclic = true;
        for recipe in recipes {
            let mut recipe_cost = 0.1;
            for alternatives in &recipe.ingredients {
                let mut slot = f64::INFINITY;
                for alternate in alternatives {
                    let (cost, acyclic) = self.cost(alternate, depth + 1, visiting);
                    slot = slot.min(cost);
                    all_acyclic &= acyclic;
                }
                recipe_cost += slot;
            }
            best = best.min(recipe_cost / recipe.result.count as f64);
        }
        visiting.remove(id);
        if all_acyclic {
            self.cost_memo.insert(id.to_owned(), best);
        }
        (best, all_acyclic)
    }

    fn select_recipe(
        &mut self,
        id: &str,
        depth: usize,
        path: &mut HashSet<String>,
    ) -> Option<&'a Recipe> {
        let (recipes, locked) = self.usable(id);
        if locked && !self.plan.locked.iter().any(|key| key == id) {
            self.plan.locked.push(id.to_owned());
        }
        let mut best = None;
        let mut best_cost = f64::INFINITY;
        for recipe in recipes {
            let cost = recipe
                .ingredients
                .iter()
                .map(|alternatives| {
                    alternatives
                        .iter()
                        .map(|alt| self.cost(alt, depth + 1, path).0)
                        .fold(f64::INFINITY, f64::min)
                })
                .sum::<f64>()
                / recipe.result.count as f64;
            if cost < best_cost {
                best = Some(recipe);
                best_cost = cost;
            }
        }
        best
    }

    fn select_missing_ingredient<'b>(
        &mut self,
        alternatives: &'b [String],
        depth: usize,
        path: &mut HashSet<String>,
    ) -> &'b str {
        let mut best = alternatives.first().map_or("", String::as_str);
        let mut best_cost = f64::INFINITY;
        for item in alternatives {
            let cost = self.cost(item, depth + 1, path).0;
            if cost < best_cost {
                best = item;
                best_cost = cost;
            }
        }
        best
    }

    fn obtain(&mut self, id: &str, quantity: u64, depth: usize, path: &mut HashSet<String>) {
        let available = count(&self.stock, id);
        let used = available.min(quantity);
        if used > 0 {
            set_count(&mut self.stock, id, available - used);
            let original = count(self.initial, id)
                .saturating_sub(count(&self.plan.uses, id))
                .min(used);
            if original > 0 {
                add_count(&mut self.plan.uses, id, original);
            }
        }
        let missing = quantity - used;
        if missing == 0 {
            return;
        }
        if depth >= MAX_DEPTH || prefer_raw(id) || !path.insert(id.to_owned()) {
            add_count(&mut self.plan.gather, id, missing);
            return;
        }
        if let Some(recipe) = self.select_recipe(id, depth, path) {
            let times = missing.div_ceil(recipe.result.count);
            let mut inputs = Vec::new();
            let slots = recipe
                .ingredients
                .iter()
                .filter(|slot| !slot.is_empty())
                .collect::<Vec<_>>();
            let mut deficits = Vec::new();
            let allocations = reserve_slots(&slots, &self.stock, times);
            for (alternatives, amounts) in slots.into_iter().zip(allocations) {
                let mut need = times;
                for ((item, _), taken) in self.stock.iter().zip(amounts) {
                    if taken > 0 {
                        add_count(&mut inputs, item, taken);
                        need -= taken;
                    }
                }
                if need > 0 {
                    deficits.push((alternatives, need));
                }
            }
            for (item, need) in &inputs {
                self.obtain(item, *need, depth + 1, path);
            }
            for (alternatives, need) in deficits {
                let item = self.select_missing_ingredient(alternatives, depth, path);
                self.obtain(item, need, depth + 1, path);
                add_count(&mut inputs, item, need);
            }
            let produced = times.saturating_mul(recipe.result.count);
            self.plan.steps.push(Step {
                recipe: recipe.clone(),
                id: id.to_owned(),
                quantity: produced,
                kind: recipe.kind(),
                needs_table: recipe.needs_table(),
                inputs,
                times,
            });
            add_count(&mut self.stock, id, produced - missing);
        } else {
            add_count(&mut self.plan.gather, id, missing);
        }
        path.remove(id);
    }
}

// Match slots against item quantities. An alternating path can move an earlier allocation
// to another tag member when a later slot needs the original item.
fn reserve_slots(slots: &[&Vec<String>], stock: &Counts, times: u64) -> Vec<Vec<u64>> {
    let slot_count = slots.len();
    let candidates = slots
        .iter()
        .map(|alternatives| {
            stock
                .iter()
                .enumerate()
                .filter_map(|(index, (item, _))| alternatives.contains(item).then_some(index))
                .collect::<Vec<_>>()
        })
        .collect::<Vec<_>>();
    let mut available = stock.iter().map(|(_, count)| *count).collect::<Vec<_>>();
    let mut assigned = vec![vec![0; stock.len()]; slot_count];
    for start in 0..slot_count {
        let mut need = times;
        while need > 0 {
            let mut parent = vec![None; slot_count + stock.len()];
            parent[start] = Some(start);
            let mut queue = VecDeque::from([start]);
            let mut free = None;
            while let Some(node) = queue.pop_front() {
                if node < slot_count {
                    for &item in &candidates[node] {
                        let next = slot_count + item;
                        if parent[next].is_none() {
                            parent[next] = Some(node);
                            queue.push_back(next);
                        }
                    }
                } else {
                    let item = node - slot_count;
                    if available[item] > 0 {
                        free = Some(node);
                        break;
                    }
                    for (slot, amounts) in assigned.iter().enumerate() {
                        if amounts[item] > 0 && parent[slot].is_none() {
                            parent[slot] = Some(node);
                            queue.push_back(slot);
                        }
                    }
                }
            }
            let Some(end) = free else { break };
            let mut amount = need.min(available[end - slot_count]);
            let mut node = end;
            while node != start {
                let previous = parent[node].unwrap();
                if node < slot_count {
                    amount = amount.min(assigned[node][previous - slot_count]);
                }
                node = previous;
            }
            available[end - slot_count] -= amount;
            need -= amount;
            let mut node = end;
            while node != start {
                let previous = parent[node].unwrap();
                if node < slot_count {
                    assigned[node][previous - slot_count] -= amount;
                } else {
                    assigned[previous][node - slot_count] += amount;
                }
                node = previous;
            }
        }
    }
    assigned
}

pub(super) fn plan(
    item: &str,
    quantity: u64,
    inventory: &Counts,
    recipes: &RecipeCache,
    known_only: bool,
) -> Plan {
    let mut planner = Planner {
        recipes,
        initial: inventory,
        stock: inventory.clone(),
        known_only,
        cost_memo: HashMap::new(),
        plan: Plan {
            target: item.to_owned(),
            quantity,
            ..Plan::default()
        },
    };
    planner.obtain(item, quantity, 0, &mut HashSet::new());
    planner.plan.leftovers = planner
        .stock
        .into_iter()
        .filter_map(|(item, n)| {
            let extra = n.saturating_sub(count(inventory, &item));
            (extra > 0).then_some((item, extra))
        })
        .collect();
    planner.plan
}

#[cfg(test)]
mod allocation_tests {
    use super::*;

    fn fixture(slots: Value, stock: &[(&str, u64)]) -> Plan {
        let recipe: Recipe = serde_json::from_value(json!({
            "ref": "fixture", "known": true, "type": "crafting",
            "result": {"id": "fixture:output", "count": 1},
            "ingredients": slots
        }))
        .unwrap();
        let recipes = RecipeCache::from([("fixture:output".into(), vec![recipe])]);
        let inventory = stock
            .iter()
            .map(|(id, count)| ((*id).into(), *count))
            .collect();
        plan("fixture:output", 2, &inventory, &recipes, true)
    }

    #[test]
    fn mixed_tag_members_supply_multiple_slots_and_batches() {
        let plan = fixture(
            json!([["oak", "birch"], ["oak", "birch"]]),
            &[("oak", 1), ("birch", 3)],
        );
        assert!(plan.gather.is_empty());
        assert_eq!(count(&plan.uses, "oak"), 1);
        assert_eq!(count(&plan.uses, "birch"), 3);
    }

    #[test]
    fn restricted_slot_is_reserved_first_and_shortage_is_counted() {
        let slots = json!([["oak", "birch"], ["oak"]]);
        let plan = fixture(slots.clone(), &[("oak", 2), ("birch", 2)]);
        assert!(plan.gather.is_empty());
        let plan = fixture(slots, &[("oak", 2), ("birch", 1)]);
        assert_eq!(plan.gather.iter().map(|(_, count)| count).sum::<u64>(), 1);
    }

    #[test]
    fn reallocates_a_previous_tag_slot_when_tags_overlap() {
        let slots = json!([
            ["oak", "birch"],
            ["oak", "spruce"],
            ["oak", "spruce"],
            ["birch", "ash"]
        ]);
        let plan = fixture(
            slots,
            &[("oak", 2), ("birch", 2), ("spruce", 2), ("ash", 2)],
        );
        assert!(plan.gather.is_empty());
    }
}

async fn recipes(bridge: &Bridge, ids: &[String]) -> Result<Vec<Recipe>> {
    let mut result = bridge
        .call(
            "recipes.query",
            json!({ "items": ids, "includeUnknown": true }),
        )
        .await?;
    Ok(serde_json::from_value(result["recipes"].take())?)
}

pub(super) async fn collect_recipes(
    bridge: &Bridge,
    target: &str,
    cache: &mut RecipeCache,
    ctx: Option<&Context>,
) -> Result<()> {
    let mut pending = vec![target.to_owned()];
    let mut seen = HashSet::new();
    while !pending.is_empty() && seen.len() < 200 {
        if let Some(ctx) = ctx {
            ctx.checkpoint()?;
        }
        pending.retain(|id| seen.insert(id.clone()));
        let missing = pending
            .iter()
            .filter(|id| !cache.contains_key(*id))
            .cloned()
            .collect::<Vec<_>>();
        if !missing.is_empty() {
            let fetched = recipes(bridge, &missing).await?;
            for id in missing {
                cache.insert(id, Vec::new());
            }
            for recipe in fetched {
                cache
                    .entry(recipe.result.id.clone())
                    .or_default()
                    .push(recipe);
            }
        }
        let mut next = Vec::new();
        let mut queued = HashSet::new();
        for id in pending.iter().filter(|id| !prefer_raw(id)) {
            for recipe in cache.get(id).into_iter().flatten() {
                for alternative in recipe.ingredients.iter().flatten() {
                    if !seen.contains(alternative) && queued.insert(alternative.clone()) {
                        next.push(alternative.clone());
                    }
                }
            }
        }
        pending = next;
    }
    Ok(())
}

pub(in crate::agent) async fn plan_craft(rt: &Runtime, args: &Value) -> Result<String> {
    let world = rt.world().await?;
    let item = full_id(text(&args["item"]));
    let quantity = args["count"].as_u64().unwrap_or(1);
    let mut cache = RecipeCache::new();
    collect_recipes(&rt.bridge, &item, &mut cache, None).await?;
    if cache.get(&item).is_none_or(Vec::is_empty) {
        return Ok(format!(
            "no recipe produces {} (it must be gathered, traded or looted)",
            short_id(&item)
        ));
    }
    let inventory = item_counts(&rt.bridge).await?;
    let p = plan(
        &item,
        quantity,
        &inventory,
        &cache,
        args["knownOnly"].as_bool().unwrap_or(false),
    );
    let mut output = p.format();
    if p.gather.is_empty() {
        return Ok(output);
    }
    let mut query = json!({ "kinds": ["container"], "limit": 100 });
    if let Ok((_, at)) = rt.here().await {
        query["near"] = at;
    }
    let records = rt.store(|store| store.memory_recall(&world, &query))?;
    let mut matches = 0;
    for record in records {
        let memory = &record["memory"];
        let have = p
            .gather
            .iter()
            .filter_map(|(id, _)| {
                let n = memory["data"]["items"][id].as_u64().unwrap_or(0);
                (n > 0).then(|| (id.clone(), n))
            })
            .collect::<Vec<_>>();
        if have.is_empty() {
            continue;
        }
        if matches == 0 {
            output.push_str("\nin remembered storage:");
        }
        let pos = if memory["pos"].is_null() {
            "?".into()
        } else {
            fmt_pos(&memory["pos"])
        };
        let seen = fmt_seen(memory["observedAt"].as_i64().unwrap_or_default(), now_ms());
        output.push_str(&format!(
            "\n  #{} {} @ {pos}: {} ({seen})",
            memory["id"],
            text(&memory["title"]),
            format_item_list(&have, 24)
        ));
        matches += 1;
        if matches == 5 {
            break;
        }
    }
    Ok(output)
}

pub(in crate::agent) async fn get_recipes(bridge: &Bridge, args: &Value) -> Result<String> {
    let item = full_id(text(&args["item"]));
    let mut lines = Vec::new();
    for recipe in recipes(bridge, std::slice::from_ref(&item))
        .await?
        .into_iter()
        .filter(|r| r.result.id == item)
        .take(12)
    {
        let ingredients = recipe
            .ingredients
            .iter()
            .map(|alternatives| {
                let mut ids = alternatives
                    .iter()
                    .take(3)
                    .map(|id| short_id(id))
                    .collect::<Vec<_>>();
                if alternatives.len() > 3 {
                    ids.push("…");
                }
                ids.join("|")
            })
            .collect::<Vec<_>>()
            .join(", ");
        let shape = match (recipe.width, recipe.height) {
            (Some(w), Some(h)) if w > 0 && h > 0 => format!(" {w}×{h}"),
            _ => String::new(),
        };
        let locked = if recipe.known { "" } else { " (locked)" };
        lines.push(format!(
            "{}{shape}{locked}: {}×{} ← {ingredients}",
            recipe.recipe_type,
            short_id(&recipe.result.id),
            recipe.result.count
        ));
    }
    if lines.is_empty() {
        return Ok(format!("no recipes produce {}", short_id(&item)));
    }
    Ok(lines.join("\n"))
}
