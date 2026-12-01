use super::planner::{Kind, RecipeCache, Step, collect_recipes, plan};
use super::*;

const TABLE: &str = "minecraft:crafting_table";

pub(super) async fn craft(rt: &Runtime, ctx: &Context, args: &Value) -> Result<String> {
    let item = full_id(text(&args["item"]));
    let quantity = args["count"].as_u64().unwrap_or(1);
    let mut cache = RecipeCache::new();
    collect_recipes(&rt.bridge, &item, &mut cache, Some(ctx)).await?;
    let inventory = item_counts(&rt.bridge).await?;
    let p = plan(&item, quantity, &inventory, &cache, true);
    let mut shown = p.format();
    if !p.gather.is_empty() {
        bail!("missing materials:\n{shown}");
    }
    let mut steps = p.steps;

    // A 3×3 plan needs the materials for a table as well if none is available.
    if steps.iter().any(|step| step.needs_table) && !table_available(rt).await? {
        collect_recipes(&rt.bridge, TABLE, &mut cache, Some(ctx)).await?;
        let table = plan(TABLE, 1, &inventory, &cache, true);
        let mut remaining = inventory;
        for (id, used) in &table.uses {
            let after = count(&remaining, id).saturating_sub(*used);
            set_count(&mut remaining, id, after);
        }
        for (id, extra) in &table.leftovers {
            add_count(&mut remaining, id, *extra);
        }
        let after = plan(&item, quantity, &remaining, &cache, true);
        shown = format!("{}\n{}", table.format(), after.format());
        if !table.gather.is_empty() || !after.gather.is_empty() {
            bail!("missing materials (a crafting table is needed too):\n{shown}");
        }
        steps = table.steps;
        steps.extend(after.steps);
    }

    if let Some(manual) = steps.iter().find(|step| step.kind != Kind::Craft) {
        bail!(
            "the plan needs a {} step for {}, which is not automated yet — do it by hand, then craft again:\n{shown}",
            manual.kind.name(),
            short_id(&manual.id)
        );
    }
    if steps.is_empty() {
        return Ok(format!("already have {quantity}× {}", short_id(&item)));
    }

    let state = container_state(&rt.bridge).await?;
    let mut table = is_table_menu(&state);
    ctx.checkpoint()?;
    if state["open"].as_bool() == Some(true) && !table {
        rt.bridge.call("container.close", json!({})).await?;
    }
    let mut attempted_table = table;
    let result = async {
        for (i, step) in steps.iter().enumerate() {
            ctx.checkpoint()?;
            ctx.progress(format!(
                "step {}/{}: {} ×{}",
                i + 1,
                steps.len(),
                short_id(&step.id),
                step.quantity
            ));
            if step.needs_table && !table {
                attempted_table = true;
                open_table(rt, ctx).await?;
                table = true;
            }
            craft_step(&rt.bridge, ctx, step).await?;
        }
        Ok::<_, anyhow::Error>(())
    }
    .await;
    if attempted_table || result.is_err() {
        clear_grid(&rt.bridge).await?;
        if attempted_table {
            rt.bridge.call("container.close", json!({})).await?;
        }
    }
    result?;
    let now = count(&item_counts(&rt.bridge).await?, &item);
    let plural = if steps.len() == 1 { "" } else { "s" };
    Ok(format!(
        "crafted {} in {} step{plural}; you now have {now}",
        short_id(&item),
        steps.len()
    ))
}

async fn container_state(bridge: &Bridge) -> Result<Value> {
    Ok(bridge.call("container.state", json!({})).await?)
}

fn is_table_menu(state: &Value) -> bool {
    state["open"].as_bool() == Some(true) && text(&state["type"]).ends_with("crafting")
}

async fn table_available(rt: &Runtime) -> Result<bool> {
    if count(&item_counts(&rt.bridge).await?, TABLE) > 0 {
        return Ok(true);
    }
    let (_, scan, _, at) = rt
        .observe(&json!({ "radius": 2, "find": [TABLE], "findLimit": 4 }))
        .await?;
    let pos: Pos = serde_json::from_value(at)?;
    Ok(found(&scan)?.iter().any(|b| b.pos.distance(pos) <= 32.0))
}

async fn hold(bridge: &Bridge, ctx: &Context, item: &str) -> Result<()> {
    let inv = inventory(bridge).await?;
    ctx.checkpoint()?;
    if let Some(slot) = inv.hotbar.iter().find(|s| s.id == item) {
        bridge
            .call("inventory.selectHotbar", json!({ "slot": slot.slot }))
            .await?;
    } else if let Some(slot) = inv.main.iter().find(|s| s.id == item) {
        bridge
            .call(
                "inventory.swapSlots",
                json!({ "slotA": slot.slot, "slotB": inv.selected_slot }),
            )
            .await?;
    } else {
        bail!("no {} in inventory", short_id(item));
    }
    Ok(())
}

async fn place_by_player(bridge: &Bridge, ctx: &Context, item: &str) -> Result<Pos> {
    let player = player(bridge).await?;
    let (x, y, z) = player.pos.key();
    let offsets = [
        (1, 0),
        (-1, 0),
        (0, 1),
        (0, -1),
        (1, 1),
        (-1, -1),
        (1, -1),
        (-1, 1),
        (2, 0),
        (0, 2),
        (-2, 0),
        (0, -2),
    ];
    let mut positions = Vec::new();
    for (dx, dz) in offsets {
        let at = Pos {
            x: (x + dx) as f64,
            y: y as f64,
            z: (z + dz) as f64,
        };
        positions.extend(placement_probes(at));
    }
    let probes = blocks(bridge, &positions, false).await?;
    for [at, below] in probes.as_chunks::<2>().0 {
        if !at.loaded
            || !at.air
            || !below.loaded
            || below.air
            || !below
                .id
                .as_ref()
                .is_some_and(|id| !id.contains("water") && !id.contains("lava"))
        {
            continue;
        }
        hold(bridge, ctx, item).await?;
        bridge
            .call("control.lookAt", json!(below.pos.center()))
            .await?;
        ctx.checkpoint()?;
        bridge
            .call(
                "interact.placeBlock",
                json!({ "x": below.pos.x, "y": below.pos.y, "z": below.pos.z, "face": "up" }),
            )
            .await?;
        let placed = wait_for(Some(ctx), 2_000, 200, || async {
            let result = blocks(bridge, &[at.pos], false).await?;
            Ok(result
                .first()
                .filter(|b| b.id.as_deref() == Some(item))
                .map(|b| b.pos))
        })
        .await?;
        if let Some(pos) = placed {
            ctx.log(format!("placed {} at {}", short_id(item), pos.display()));
            return Ok(pos);
        }
    }
    bail!("found no free spot next to you to place {}", short_id(item))
}

fn placement_probes(at: Pos) -> [Pos; 4] {
    // At a fractional standing height the floor and the feet can occupy the same block row.
    [
        Pos {
            y: at.y + 1.0,
            ..at
        },
        at,
        at,
        Pos {
            y: at.y - 1.0,
            ..at
        },
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tests_both_adjacent_support_heights() {
        let probes = placement_probes(Pos {
            x: 1.0,
            y: 64.0,
            z: 2.0,
        });
        assert_eq!(probes.map(|pos| pos.y), [65.0, 64.0, 64.0, 63.0]);
    }

    #[test]
    fn recognizes_inputs_that_must_not_be_dropped_by_closing_the_menu() {
        let state = json!({"slots": [{"slot": 0, "count": 4}, {"slot": 9, "count": 1}]});
        assert!(grid_has_inputs(&state, 1..=9));
        assert!(!grid_has_inputs(&state, 1..=4));
    }
}

async fn open_table(rt: &Runtime, ctx: &Context) -> Result<()> {
    let bridge = &rt.bridge;
    let state = container_state(bridge).await?;
    ctx.checkpoint()?;
    if is_table_menu(&state) {
        return Ok(());
    }
    if state["open"].as_bool() == Some(true) {
        bridge.call("container.close", json!({})).await?;
    }
    let (_, scan, _, at) = rt
        .observe(&json!({ "radius": 2, "find": [TABLE], "findLimit": 8 }))
        .await?;
    let origin: Pos = serde_json::from_value(at)?;
    let nearby = found(&scan)?
        .into_iter()
        .map(|b| b.pos)
        .filter(|b| b.distance(origin) <= 32.0)
        .min_by(|a, b| a.distance(origin).total_cmp(&b.distance(origin)));
    let table = if let Some(pos) = nearby {
        pos
    } else {
        if count(&item_counts(bridge).await?, TABLE) == 0 {
            bail!(
                "this recipe needs a crafting table: none within 32 blocks and none in the inventory (craft one from 4 planks)"
            );
        }
        place_by_player(bridge, ctx, TABLE).await?
    };
    if player(bridge).await?.pos.eye().distance(table.center()) > REACH - 0.3 {
        motion::travel_near(rt, ctx, table, 3.0).await?;
    }
    let (state, _) = open_container_at(bridge, Some(ctx), &json!(table), None).await?;
    if !is_table_menu(&state) {
        bail!(
            "the block at {} did not open a crafting menu",
            table.display()
        );
    }
    Ok(())
}

async fn quick_move(bridge: &Bridge, slot: u64) -> Result<()> {
    bridge
        .call(
            "container.click",
            json!({ "slot": slot, "mode": "quick_move", "button": 0 }),
        )
        .await?;
    Ok(())
}

async fn clear_grid(bridge: &Bridge) -> Result<()> {
    let state = container_state(bridge).await?;
    let slots = if is_table_menu(&state) {
        1..=9
    } else if state["open"].as_bool() == Some(false) {
        1..=4
    } else {
        return Ok(());
    };
    for item in list(&state["slots"]) {
        if let Some(slot) = item["slot"].as_u64().filter(|slot| slots.contains(slot)) {
            quick_move(bridge, slot).await?;
        }
    }
    if grid_has_inputs(&container_state(bridge).await?, slots) {
        bail!(
            "The inventory is full. Crafting inputs remain in the grid; make room before closing it."
        );
    }
    Ok(())
}

fn grid_has_inputs(state: &Value, slots: std::ops::RangeInclusive<u64>) -> bool {
    list(&state["slots"]).iter().any(|item| {
        item["slot"]
            .as_u64()
            .is_some_and(|slot| slots.contains(&slot))
            && item["count"].as_u64().is_some_and(|count| count > 0)
    })
}

async fn craft_step(bridge: &Bridge, ctx: &Context, step: &Step) -> Result<()> {
    let mut produced = 0;
    let mut stalls = 0;
    while produced < step.quantity {
        ctx.checkpoint()?;
        bridge
            .call(
                "craft.place",
                json!({ "ref": step.recipe.reference, "all": false }),
            )
            .await?;
        let ready = wait_for(Some(ctx), 2_500, 200, || async {
            let state = container_state(bridge).await?;
            Ok(list(&state["slots"])
                .iter()
                .any(|s| s["slot"].as_u64() == Some(0) && s["id"].as_str() == Some(&step.id))
                .then_some(()))
        })
        .await?;
        let before = count(&item_counts(bridge).await?, &step.id);
        ctx.checkpoint()?;
        if ready.is_some() {
            quick_move(bridge, 0).await?;
            ctx.sleep(200).await?;
        }
        let gained = count(&item_counts(bridge).await?, &step.id).saturating_sub(before);
        if gained > 0 {
            produced += gained;
            stalls = 0;
        } else {
            stalls += 1;
            if stalls == 3 {
                clear_grid(bridge).await?;
                bail!(
                    "could not craft {}: the recipe book would not fill the grid (missing items, locked recipe, or full inventory)",
                    short_id(&step.id)
                );
            }
        }
    }
    clear_grid(bridge).await?;
    ctx.log(format!("crafted {} ×{produced}", short_id(&step.id)));
    Ok(())
}
