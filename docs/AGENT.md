# Agent runtime

The separately gated v1.1-B recipe experiment offers `get_recipe_decoder_capabilities`, `inspect_process_recipe`, `find_production_recipes` and `query_recipe_graph`. Start by obtaining a current epoch; pass it as a string to subsequent calls. Reload invalidates old pages and graphs. Preserve alternative routes and partial/unknown fields; inventory capabilities do not establish machine recipe semantics. Optional `routes` maps resource keys to recipe IDs and `alternatives` maps `recipeId:inputIndex` to resource keys for metadata material planning. Co-products, remainders, wear and runtime feasibility are not automatically credited or guaranteed. Both experimental switches described in README are required; stable clients retain the existing tools and responses.

With v1.1-C also enabled, use `query_recipe_graph` with `mode: "start"` and optional `captureRoutes`, then read pages using the handle, epoch and `nextOffset`. For a truncated result, start a separate subgraph at a `frontier` resource and its `producerOffset`. Merge graph edges by resource and recipe ID under the same epoch. Report any omitted frontier entries and unresolved boundaries. `stronglyConnected` describes potential cycles among captured alternatives. The material planner accepts `"@external"` as an explicit acquisition choice and groups deterministic outputs from the same selected recipe before rounding its batches.

With the v1.1-D switches enabled, call `evaluate_execution_chain` in `start` mode with a current recipe Epoch, an explicit machine position and, for Mixer spout delivery, a selected adjacent Depot. Use the returned handle with `sample`. Advance `eventAfter` to the last event sequence actually received and cancel when finished. A recipe-bound mixer clock is direct state evidence. Progression compares two samples and remains an inference. A delivery observation proves the observed native transfer. Linking that transfer to a particular batch requires separate provenance.

With the v1.1-E switches enabled, call `trace_material_provenance` with `mode: "start"`, the current recipe `epoch`, one `itemId`, and up to 24 explicit `positions`. For `mode: "read"`, pass the returned `handle`. Keep `page.untilSequence` and use `page.nextAfter` as `after` to finish the same event window. Start a fresh read window for later events, then use `mode: "cancel"` when finished. Positions are represented by node numbers in events. A direct receiving edge proves a quantity for that edge only. Candidate origins can be ambiguous even when a receipt is confirmed. Check coverage, event gaps, sample Ticks and stock residuals. Use a fresh lease to observe a new topology or direction.

With F1 enabled, use `fluidId` in place of `itemId` for a native fluid receipt lease. A fluid event with `source: -1` confirms only the scoped target. For an item path, send a list of node numbers with `mode: "read"`. `all_legs_observed` reports the native evidence for each edge, while `lotContinuity` independently records what can be attributed across edges. Use the exact gap ranges for the requested sequence fence and balance interval.

With Planner v0 enabled, call `create_factory_plan` with `mode: "start"`, the current `epoch`, a resource key, `quantity` and `per`. Read or cancel via the returned `planId`. Use `routes` and `alternatives` to choose conditional supply assumptions. Follow `dependencyGraph.frontier` through the existing graph tool when the capture is partial. Check capacity in a measured production window and validate machine positions and transfers with the existing read-only tools.

Use `inspect_machine_semantics` for a selected live recipe. `evaluate_production_route` accepts a root `recipeId`, optional `target`, `dependencies` keyed by recipe ID in parent-before-child order, and `positions` keyed by selected recipe or assembly step ID. Each dependency specifies `parentRecipeId` and needs a known output matching a declared parent input. Prefer reporting the evidence and open conditions separately for the four layers `recipe_presence`, `static`, `world` and `processing`. A live speed check describes that device and tick. Input matching, output acceptance and active recipe remain unknown when no audited evidence supports them.

For cancellable graph queries, pass `mode: "start"` with the target and budgets. Use the returned job with `mode: "page"`, epoch, offset and limit; repeat pages read the same immutable result. `mode: "cancel"` releases the job. Jobs belong to the authenticated credential, expire after 60 seconds, and are discarded on reload or server shutdown. Obtain a fresh epoch and start a new job after reload. `mode: "inline"` remains a bounded single request; it does not create a persistent task.

When `-Dmechagent.experimentalAeroTelemetry=true` and `MECHAGENT_EXPERIMENTAL_AERO=true` are enabled on NeoForge 1.21.1 (with `Sable 2.0.4`, `Create 6.0.10`, `Companion 1.6.0`, and `Aeronautics/Simulated 1.3.3` verified), the Node MCP server adds four read-only `world` tools wrapped as `untrusted` data:
- `get_aero_catalog`: reads dimension physics, substep clock metadata, addon configs, and up to 64 `blockIds` (requires `enableVision` and `enableRegistryRead`).
- `list_aero_sublevels`: pages live Sable sublevels (`offset` >= 0, `limit` 1..64) with untrusted sublevel names and summary kinematics.
- `inspect_aero_sublevel_state`: inspects mass, local/world CoM, full 3x3 inertia, point velocity evaluations (`samplePoints` max 16), and queued force groups separately from direct impulses.
- `trace_aero_sublevel`: opens a 30s owner-scoped lease (`mode: "start"` with `uuid`) attached strictly to native Sable post-substep events (never server ticks), pages up to 200 samples (`mode: "sample"` with 43-char `handle`, `sinceSequence`, `limit`), and releases with `mode: "stop"`. When Sable/addon gates fail or a trace lease expires, tools return structured unavailability statuses rather than fabricating physics state.

The MCP server now includes an agent runtime on top of the bridge tools. The bridge tools are the
agent's "body": move, mine, look. The runtime adds the state an autonomous Minecraft agent needs to
work across many sessions:

- **long-term memory**: notes, places, storage contents, events and skills, with full-text search;
- **a persistent goal tree**;
- **a chunk-level world map** with exploration by frontier;
- **a crafting planner** over the game's own recipes, vanilla and modded;
- **background jobs** that run multi-step actions without the model driving every tick.

All of it is stored per world in one SQLite file (`~/.mcpfabric/agent.db`). The file is created the
first time an agent tool is called, not when the server starts. A new conversation can pick up
where the last one stopped. Call `agent_brief` first.

## Where things live

```
Claude / any MCP client ── reasoning, planning, deciding what to do next
        │ MCP
mcp-server (Node)
  ├─ tools.ts            bridge tools (thin forwarders)          "body" primitives
  └─ agent/              agent runtime                            "memory + cerebellum"
       memory.ts         memories + FTS5 search + ledger
       goals.ts          goal tree
       worldmap.ts       chunk map, frontier, ASCII map
       observe.ts        scan → map + places (incremental "index update")
       planner.ts        recipe graph → craft/smelt steps
       jobs.ts, skills.ts  travel / explore / collect / craft jobs
  └─ script/             code mode                                 programs instead of round trips
       sandbox.ts        QuickJS (WebAssembly) sandbox, limits
       tools.ts          run_script, skill tools, the call gate
       skills.ts         saved programs per world
        │ HTTP /rpc
mod (Fabric / NeoForge) ── perception, actions, tick-level executors (A* walking, mining)
```

The runtime lives in TypeScript and not in the mod on purpose. Every Java feature has to compile
for 14 Minecraft versions × 2 loaders, while the runtime is version-independent and can be unit
tested without a game. The mod only gained what needs game access:

| RPC | Side | What it returns |
|---|---|---|
| `session.info` | client / server | a stable world id: `sp:<save folder>`, `mp:<opaque id>` (an HMAC of the address with the mod's `worldIdKey`, so the address never leaves the game), `server:<level name>` |
| `perception.scan` | client | per-chunk surface height, biome and ore/log counts; points of interest (containers, workstations, beds, portals, spawners); positions of requested blocks |
| `perception.blocks` | client | block ids at positions, optionally with the best hotbar tool and whether it can harvest the block |
| `perception.entities` | client | nearby dropped items, hostile/passive mobs and players, nearest first |
| `container.open/state/click/transfer/close` | client | open a block's menu, read it, click or shift-click slots, move items in bulk |
| `recipes.query` | client | recipes producing given items: type, result, one list of accepted ids per slot, `known` (unlocked) |
| `craft.place` | client | place a recipe into the open crafting grid through the recipe book (needs `enablePlayerControl`; capability group `crafting`) |
| `interact.stopBreaking` | client | stop an unfinished survival mining action |

Perception reads the client's own copy of the world. It therefore works on vanilla multiplayer
servers, unlike the server-only `world.*` tools. It also sees through walls and as far as the loaded
chunks, so it is vision: `perception.*` needs `enableVision`, and `container.state` needs
`enablePlayerControl` like the other container methods.

## Memory: the codebase-index approach, applied to a world

The design borrows from the `codebase-index` workflow:

| codebase-index | agent memory |
|---|---|
| hybrid search, ranked, compact numbered output | FTS5/BM25 plus proximity, recency and importance, one compact line per memory with an `#id` to cite |
| `index update` after files change | `observe`: rescans loaded chunks, adds new places, marks vanished ones `gone` |
| evidence verification by content hash (`valid/changed/deleted`) | `memory_verify`: each place stores the block id it saw (a fingerprint) and is re-checked against the live world |
| session dedup: `(already sent)` | `recall` does not resend entries this MCP session already received (`fresh:true` repeats them) |

Kinds: `note`, `place`, `container` (last seen contents), `event` (every finished job is logged,
so earlier failures inform later plans), `skill` (a procedure that worked).

## Relative directions

Models confuse world axes easily, so `surroundings` describes what is near relative to where the
player looks: `zombie 20hp: 5 ahead, 3 left · 5.8 m (11 o'clock) · 4 64 6`. It lists hostile mobs,
players, passive mobs, dropped items, points of interest (containers, workstations, beds, portals)
and, with `find`, the blocks you name, nearest first. Each line ends with the coordinates for tools
that need them. It reads `perception.entities` and `perception.scan`, so it needs `enableVision`.

## Jobs

`travel_to`, `explore`, `collect_blocks` and `craft_item` start background jobs and return at once.
You can also pass `waitSeconds` to block for a while. Follow a job with `job_status`, which
long-polls, and stop it with `job_cancel`. Only one job runs at a time, because there is one body.
A job belongs to the MCP session that started it: other sessions cannot see or cancel it, and
closing the session (or its idle timeout in HTTP mode) cancels it. Any job stops after 31 minutes.

Every job checks health before each step. It stops with a clear reason when health drops to the
limit (6 by default), so the model can decide whether to retreat, eat or fight.

Jobs also have a **self-defence reflex**, the kind of "mode" Mindcraft runs underneath the language
model. While walking or mining, a job hits any hostile mob within melee range at the attack-cooldown
rate. The exception is creepers, since hitting one does not stop its fuse. Without the reflex, mobs
keep pushing the bot back until navigation gives up.

- **travel_to**: walks in segments of about 40 blocks, since the A* walker has a node budget. It
  fans out to the sides when the straight line is blocked and uses the mapped surface height of
  the chunks along the way. The walker (the same one behind `navigate_to`) walks, steps up one
  block, drops at most three blocks (more only into water or onto a ladder), swims at the surface,
  climbs ladders and vines, and opens wooden doors and fence gates. Where going around is longer it
  digs through blocks with the best hotbar tool, and it pillars up by jumping and placing
  cobblestone, dirt, netherrack or similar from the hotbar. Digging costs by break time, so it
  tunnels through dirt sooner than through stone. `allowDig`, `allowPillar` and `allowSwim` turn
  the moves off.
- **explore**: moves to the best frontier chunk, meaning an unexplored chunk next to an explored
  one. It keeps its previous direction and avoids water, remembers unreachable frontiers, and
  reports new chunks, places and ores.
- **collect_blocks**: finds the nearest *exposed* blocks, picks the best hotbar tool, and refuses
  blocks that no tool it has can harvest. When none are exposed, it tunnels to a buried one up to
  16 blocks away (`dig: false` turns that off). It walks within reach, mines and confirms the block broke.
  It then walks onto the dropped item where it actually landed, found through the entity list,
  because the pickup range is barely more than a block. At the end it sweeps up any drops that
  bounced away.
- **craft_item**: plans with unlocked recipes only, crafts the intermediates (planks → sticks →
  tool) through the recipe book, and uses the 2×2 grid or a crafting table. It walks to a table
  nearby, or places one from the inventory if there is none.

## Scripts and skills

A job is a fixed macro. For anything else that takes many bridge calls (scan an area and act on what
is there, loop until something changes, retry with a different tool), the model can write one short
JavaScript program and run it with `run_script`, instead of one tool round trip per step. The
program's intermediate results stay in the program and do not fill the model's context; only its
return value and its log come back.

```js
// walk to each coal ore within 12 blocks and start mining it
const me = await mc.get_self();
const { matches } = await mc.find_blocks({ center: me, radius: 12, blockIds: ["minecraft:coal_ore"] });
const visited = [];
for (const b of matches) {
  try {
    await mc.navigate_to({ x: b.x, y: b.y, z: b.z, reachRadius: 3 });
    let nav;
    do {
      await mc.sleep(250);
      nav = await mc.navigation_status();
    } while (nav.active);
    await mc.break_block({ x: b.x, y: b.y, z: b.z });
    visited.push([b.x, b.y, b.z, nav.state]);
  } catch (e) {
    mc.log("skipped", b, e.code);
  }
}
return visited;
```

**API inside the program.** The program is the body of an async function: `await` and `return`
work at the top level.

| | |
|---|---|
| `await mc.call(name, params)` | calls a bridge tool, by tool name (`get_self`) or RPC method (`player.getState`) |
| `await mc.<tool>(params)` | the same, one helper per bridge tool: `mc.get_self()`, `mc.find_blocks({...})`, ... |
| `mc.log(...)`, `console.log(...)` | records a log line (strings as is, other values as JSON) |
| `await mc.sleep(ms)` | waits; never past the time limit |
| `mc.args` | the JSON `args` passed to `run_script` / `run_skill` |

Parameters are checked against the tool's schema before anything is sent, with the same defaults
as the tool. A failed call throws an `Error` whose `code` is the bridge error code
(`capability_disabled`, `not_found`, ...) or one of `forbidden`, `unknown_method`,
`invalid_params`, `too_large`, and whose `data` carries the bridge's error data.

**What a program can reach.** Only the bridge methods of the tool catalogue (`mcp-server/src/tools.ts`):
every call goes through the bridge, so the mod's `enable*` locks apply exactly as for the tools.
`supervised.*` methods are refused, because supervised actions need the supervisor session that
only the `supervised_*` tools carry. The runtime's internal methods (`perception.*`, `container.*`,
...) are not in the catalogue and are refused too. The program runs in QuickJS compiled to
WebAssembly (`quickjs-emscripten`), in a fresh WebAssembly instance per run: no `require`,
`process`, `fetch`, file system, network or timers, and nothing survives from one run to the next.

**Limits.**

| Limit | Value |
|---|---|
| wall clock | `timeoutSeconds`, default 60, max 300 |
| memory | 64 MiB heap |
| calls | 2000 per run (refused calls count) |
| computation between two awaits | 5 s (the sandbox shares the server's event loop) |
| log | 16 KB, then cut |
| result | 32 KB of JSON, then cut; one bridge result handed to the program at most 8 MB |
| program | 64 KB |

When a limit stops a program it is interrupted, makes no further calls, and the server stops
movement, navigation and mining (`control.stop`, `nav.stop`, `interact.stopBreaking`) in case it
left them on; this also happens when a program fails after making calls. Closing the MCP session
stops its program. Only one program runs at a time, and never together with a job: `run_script`
is refused while a job runs, and jobs are refused while a program runs. The result reports
`ok`/`failed`, the call count, the duration, the returned JSON, the log, and the error with its
stack (`script.js:<line>`).

**Skills.** A program that worked can be kept with `save_skill` (name, description, code; the
code is compiled first and a syntax error is refused) and run again with `run_skill` and new
`args`. Skills are stored per world in `agent.db` (table `script_skills`) with their run count and
last outcome; `list_skills` lists them (with `name`, also the code), `delete_skill` removes one,
and `agent_brief` names them. They are not the `skill` memory kind, which is a note.

**Configuration.** `MCPFABRIC_SCRIPTS=0` removes all script tools. `run_script` needs only the
bridge and is served even with `MCPFABRIC_AGENT=0` (then there are no jobs to clash with); the
skill tools need the agent database and are only served with the runtime.

## Dashboard

`open_dashboard` is an [MCP App](https://modelcontextprotocol.io/extensions/apps): hosts that render
MCP Apps (Claude among them) show a live panel with the position, health and food, the running job,
the explored map, the goal tree and the inventory. It refreshes every 3 seconds while it is visible,
through the app-only tool `dashboard_state`. Its **STOP** button calls `dashboard_stop`, which cancels
the running job and stops navigation, mining, held keys and supervised input. The model does not see
these two tools. Other hosts get a short text summary from `open_dashboard`.

## Known limits

- The walker never digs a block next to water or lava, under its own feet, under sand or gravel
  that would fall on its head, nor bedrock, containers, ice or waterlogged blocks. It does not
  build bridges, swim under water, sprint-jump gaps, or move diagonally, and it pillars only with
  throwaway blocks that are in the hotbar. Doors it opens stay open. A path is planned once per
  segment against the blocks the client sees; when the world changes on the way, the step fails
  (`dig_failed`, `unsafe_dig`, `pillar_failed`) and the job plans again.
- Break times are estimated without enchantments or effects, so digging may be quicker than planned.
- On 1.21.2+ **multiplayer**, the client only sees the recipes it has unlocked. The rest cannot be
  planned or placed. In singleplayer, the integrated server's full recipe list is used for planning
  (`known: false` marks what the recipe book cannot place yet).
- Smelting and smithing steps are planned but not executed automatically.
- Drops are counted from the inventory difference. Loot tables live on the server, so the block →
  item mapping is not known in advance.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `MCPFABRIC_AGENT` | on | `0` / `false` / `off` serves only the bridge tools |
| `MCPFABRIC_DATA_DIR` | `~/.mcpfabric` | where `agent.db` lives |
| `MCPFABRIC_WORLD` | from the game | force a world id (e.g. to share memory between two saves) |
| `MCPFABRIC_SCRIPTS` | on | `0` / `false` / `off` removes `run_script` and the skill tools |

It requires Node.js ≥ 22.16 for `node:sqlite` with FTS5. From Node 24.15 on there is no
experimental warning; on earlier versions the runtime suppresses that one warning.

## Suggested loop for the model

1. `agent_brief`: where am I, what was I doing.
2. `goal_list`, or `goal_add` with a checkable `doneWhen` and concrete subgoals.
3. `recall` before searching the world. `plan_craft` before gathering.
4. Start a job (`collect_blocks`, `craft_item`, `travel_to`, `explore`) and follow it with
   `job_status`.
5. `observe` after arriving somewhere new. `remember` anything that matters: bases, dangers,
   player requests, procedures that worked.
6. `goal_update` with an outcome, then continue with the next goal.
7. For a sequence of many bridge calls, write one `run_script` program; keep it with `save_skill`
   when it worked, and reuse it with `run_skill`.
