use super::*;

const WORLD: &str = "sp:test";
const DIM: &str = "minecraft:overworld";

fn test_store() -> Result<Store> {
    Store::open(Path::new(":memory:"))
}

#[test]
fn preserves_fts_world_scope_and_observed_versions() -> Result<()> {
    let store = test_store()?;
    let memory = store.memory_add_at(WORLD, &json!({
        "kind": "container", "title": " Chest ", "body": "diamond×3", "tags": [" Storage  Chest ", "storage chest"],
        "pos": {"dim": DIM, "x": 20, "y": 64, "z": 0},
    }), 100)?;
    store.memory_add(
        "other",
        &json!({"kind":"note", "title":"diamond elsewhere"}),
    )?;
    let id = integer(&memory["id"]);
    assert_eq!(memory["tags"], json!(["storage_chest"]));
    let hits = store.memory_recall(WORLD, &json!({"text":"where is my \"diamond\"?", "near":{"dim": DIM,"x":0,"y":64,"z":0}, "radius":100}))?;
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0]["memory"]["id"], id);
    assert_eq!(hits[0]["distance"].as_f64(), Some(20.0));
    assert!(
        store
            .memory_recall(WORLD, &json!({"text":"the minecraft"}))?
            .is_empty()
    );

    store.memory_update_at(WORLD, id, &json!({"body":"cobblestone×64"}), 200)?;
    assert!(
        store
            .memory_recall(WORLD, &json!({"text":"diamond"}))?
            .is_empty()
    );
    let observed = store
        .memory_update_at(WORLD, id, &json!({"observed":true}), 300)?
        .unwrap();
    assert_eq!(observed["observedAt"], 300);
    assert_eq!(observed["updatedAt"], 200);
    store.memory_update_at(WORLD, id, &json!({"status":"gone"}), 400)?;
    assert!(
        store
            .memory_recall(WORLD, &json!({"text":"cobblestone"}))?
            .is_empty()
    );
    assert_eq!(
        store
            .memory_recall(WORLD, &json!({"text":"cobblestone", "includeGone":true}))?
            .len(),
        1
    );
    assert!(store.memory_delete(WORLD, id)?);
    assert!(
        store
            .memory_recall(WORLD, &json!({"text":"cobblestone", "includeGone":true}))?
            .is_empty()
    );
    Ok(())
}

#[test]
fn goals_choose_actionable_leaves_and_reject_cycles() -> Result<()> {
    let store = test_store()?;
    let root = store.goal_add(WORLD, &json!({"title":"Iron kit"}))?;
    let root_id = integer(&root["id"]);
    let wood = store.goal_add(WORLD, &json!({"title":"Get wood", "parentId": root_id}))?;
    let wood_id = integer(&wood["id"]);
    let iron = store.goal_add(
        WORLD,
        &json!({"title":"Find iron", "parentId":root_id, "priority":5}),
    )?;
    let iron_id = integer(&iron["id"]);
    assert_eq!(store.goal_next(WORLD)?.unwrap()["goal"]["id"], iron_id);
    store.goal_update(WORLD, wood_id, &json!({"status":"active"}))?;
    let next = store.goal_next(WORLD)?.unwrap();
    assert_eq!(next["goal"]["id"], wood_id);
    assert_eq!(next["path"], json!([root]));
    store.goal_update(
        WORLD,
        wood_id,
        &json!({"status":"done", "outcome":"8 logs"}),
    )?;
    store.goal_update(WORLD, iron_id, &json!({"status":"blocked"}))?;
    assert!(store.goal_next(WORLD)?.is_none());
    assert!(
        store
            .goal_update(WORLD, root_id, &json!({"parentId":iron_id}))
            .unwrap_err()
            .to_string()
            .contains("cycle")
    );
    assert!(
        format_goal_tree(&store.goal_all(WORLD)?, false, None).contains("1 closed goal hidden")
    );
    assert!(
        store
            .goal_add(
                "other",
                &json!({"title":"Invalid parent", "parentId":root_id})
            )
            .is_err()
    );
    assert!(store.goal_delete(WORLD, root_id)?);
    assert!(store.goal_all(WORLD)?.is_empty());
    Ok(())
}

#[test]
fn observation_rolls_back_then_reconciles_only_complete_scans() -> Result<()> {
    let store = test_store()?;
    let mut scan = json!({
        "dimension": DIM, "player": {"x": 8, "y": 64, "z": 8},
        "chunks": [{"cx": 0, "cz": 0, "y": 64, "biome":"minecraft:plains", "counts":{"minecraft:diamond_ore":2}}],
        "pois": [
            {"id":"minecraft:chest","x":2,"y":64,"z":1},
            {"id":"minecraft:chest","x":3,"y":64,"z":1},
        ],
        "truncated":false,
    });
    store.db.execute_batch(
        "CREATE TRIGGER reject_fixture BEFORE INSERT ON memories BEGIN SELECT RAISE(ABORT, 'fixture'); END;",
    )?;
    assert!(
        store
            .observe(WORLD, &scan)
            .unwrap_err()
            .to_string()
            .contains("fixture")
    );
    assert_eq!(store.map_count(WORLD, Some(DIM))?, 0);
    assert_eq!(store.memory_count(WORLD)?, 0);
    store.db.execute_batch("DROP TRIGGER reject_fixture;")?;

    let first = store.observe(WORLD, &scan)?;
    assert_eq!(first["newChunks"], 1);
    assert_eq!(first["resources"]["minecraft:diamond_ore"], 2);
    let added = first["added"].as_array().unwrap();
    assert_eq!(added.len(), 1);
    let id = integer(&added[0]["id"]);
    store
        .db
        .execute("UPDATE memories SET observed_at = 1 WHERE id = ?", [id])?;
    assert_eq!(store.observe(WORLD, &scan)?["added"], json!([]));
    let refreshed = store.memory_get(WORLD, id)?.unwrap();
    assert!(integer(&refreshed["observedAt"]) > 1);
    assert_eq!(refreshed["updatedAt"], added[0]["updatedAt"]);

    let pois = scan["pois"].take();
    scan["pois"] = json!([]);
    scan["truncated"] = json!(true);
    assert_eq!(store.observe(WORLD, &scan)?["gone"], json!([]));
    scan["truncated"] = json!(false);
    assert_eq!(store.observe(WORLD, &scan)?["gone"][0]["id"], id);
    scan["pois"] = pois;
    assert_eq!(store.observe(WORLD, &scan)?["restored"][0]["id"], id);
    Ok(())
}

#[test]
fn observation_handles_cross_column_clusters_and_distinct_stacked_blocks() -> Result<()> {
    let store = test_store()?;
    let mut scan = json!({
        "dimension": DIM, "player": {"x": 0, "y": 64, "z": 0},
        "chunks": [
            {"cx": -1, "cz": 0, "y": 64, "biome":"minecraft:plains", "counts":{}},
            {"cx": 0, "cz": 0, "y": 64, "biome":"minecraft:plains", "counts":{}}
        ],
        "pois": [
            {"id":"minecraft:chest","x":0,"y":64,"z":7},
            {"id":"minecraft:chest","x":-1,"y":64,"z":7},
            {"id":"minecraft:barrel","x":0,"y":64,"z":7},
            {"id":"minecraft:barrel","x":0,"y":65,"z":7},
            {"id":"minecraft:nether_portal","x":0,"y":64,"z":8},
            {"id":"minecraft:nether_portal","x":0,"y":64,"z":2}
        ],
        "truncated":false
    });
    let first = store.observe(WORLD, &scan)?;
    assert_eq!(first["added"].as_array().unwrap().len(), 4);
    scan["pois"].as_array_mut().unwrap().reverse();
    let second = store.observe(WORLD, &scan)?;
    assert_eq!(second["added"], json!([]));
    assert_eq!(second["gone"], json!([]));
    Ok(())
}

#[test]
fn map_keeps_frontier_and_resource_evidence() -> Result<()> {
    let store = test_store()?;
    let here = json!({"dim": DIM, "x": 8, "y": 64, "z": 8});
    let chunks = (-2..=2).flat_map(|cx| (-2..=2).map(move |cz| json!({
        "cx":cx, "cz":cz, "y":64, "biome": if cx == -2 {"minecraft:ocean"} else {"minecraft:plains"},
        "counts": if (cx,cz) == (1,1) {json!({"minecraft:diamond_ore":2})} else {json!({})},
    }))).collect::<Vec<_>>();
    assert_eq!(store.map_upsert(WORLD, DIM, &chunks, 100)?, 25);
    assert_eq!(store.map_upsert(WORLD, DIM, &chunks[..3], 200)?, 0);
    let east = store.map_frontier(WORLD, DIM, &here, &json!({"heading":{"dx":1,"dz":0}}))?;
    assert_eq!(east[0]["cx"], 3);
    let west = store.map_frontier(WORLD, DIM, &here, &json!({"heading":{"dx":-1,"dz":0}}))?;
    assert_ne!(west[0]["cx"], -3);
    let found = store.map_find_resources(WORLD, DIM, &["diamond".into()], &here, 5)?;
    assert_eq!(found[0]["chunk"]["cx"], 1);
    assert_eq!(found[0]["matches"], json!({"minecraft:diamond_ore":2}));
    assert_eq!(
        store
            .map_find_resources(WORLD, DIM, &["_ore".into()], &here, 5)?
            .len(),
        1
    );
    assert!(
        store
            .map_find_resources(WORLD, DIM, &["%ore".into()], &here, 5)?
            .is_empty()
    );
    assert_eq!(
        store.map_get(WORLD, DIM, -2, -2)?.unwrap()["firstSeen"],
        100
    );
    assert_eq!(store.map_get(WORLD, DIM, -2, -2)?.unwrap()["seenAt"], 200);
    let map = store.map_render(
        WORLD,
        DIM,
        &here,
        3,
        Some(&json!([{"x":40,"z":-24,"glyph":"B","label":"base"}])),
    )?;
    let rows = map.lines().collect::<Vec<_>>();
    assert_eq!(rows[4], "?~.@..?");
    assert_eq!(rows[2], "?~...B?");
    assert_eq!(rows[5], "?~..$.?");
    assert!(map.contains("B base"));
    Ok(())
}

#[test]
fn skills_preserve_run_counts_on_replacement_and_isolate_worlds() -> Result<()> {
    let store = test_store()?;
    assert!(store.skill_save(WORLD, "visit_base", "visit", "return 1;")?);
    store.skill_record_run(WORLD, "visit_base", false)?;
    assert!(!store.skill_save(WORLD, "visit_base", "updated", "return 2;")?);
    let skills = store.skill_list(WORLD)?;
    assert_eq!(skills[0]["runs"], 1);
    assert_eq!(skills[0]["lastOk"], false);
    assert_eq!(skills[0]["description"], "updated");
    assert!(store.skill_get("other", "visit_base")?.is_none());
    assert!(store.skill_delete(WORLD, "visit_base")?);
    assert!(store.skill_list(WORLD)?.is_empty());
    Ok(())
}
