/**
 * The full mcpfabric tool catalogue.
 *
 * This table is the single source of truth for the RPC contract on the TypeScript side: every
 * entry maps an MCP tool (snake_case name) to a bridge RPC `method` (namespaced, dotted) plus a
 * zod input schema. `src/index.ts` registers each entry generically. Keep this in sync with the
 * Java handler registry in the mod (`dev.mcpfabric.handlers.*`).
 */
import { z } from "zod";

/**
 * MCP tool hints. Every tool states all four, so clients never fall back to the spec defaults
 * (which assume a destructive, non-idempotent, open-world tool).
 */
export interface ToolAnnotations {
  readOnlyHint: boolean;
  destructiveHint: boolean;
  idempotentHint: boolean;
  /** The game counts as a closed world; true only where the call reaches other people (chat, kicks, servers). */
  openWorldHint: boolean;
}

/** Only reads the game. */
export const READ: ToolAnnotations = { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false };

/** Requires a separate opt-in on both MCP and Bridge; excluded from the v1.0 catalogue. */
export const EXPERIMENTAL_RECIPE_TOOLS: ToolDef[] = [
  { name: "get_recipe_decoder_capabilities", method: "experimental.recipeCapabilities", title: "Recipe decoder capabilities", description: "Experimental runtime recipe epoch, decoder coverage and bounded index progress. Partial metadata does not prove executable machine conditions.", inputSchema: {}, annotations: READ },
  { name: "inspect_process_recipe", method: "experimental.recipeInspect", title: "Inspect runtime process recipe", description: "Decode an active server recipe using audited contracts. Unknown fields stay explicit; does not execute or roll recipes.", inputSchema: { epoch: z.string().max(32), recipeId: z.string().max(256) }, annotations: READ },
  { name: "find_production_recipes", method: "experimental.recipeFind", title: "Find production routes", description: "Read a stable page of producers from the current immutable index. Supply item:namespace:id or fluid:namespace:id and the current epoch. Reload invalidates all pages.", inputSchema: { epoch: z.string().max(32), target: z.string().max(270), offset: z.number().int().min(0).max(32768).optional(), limit: z.number().int().min(1).max(50).optional() }, annotations: READ },
  { name: "query_recipe_graph", method: "experimental.recipeGraph", title: "Query production dependency graph", description: "Experimental bounded alternative-route graph. Reports missing dependencies and cycles; not a globally optimized bill of materials or a guarantee of production.", inputSchema: { epoch: z.string().max(32), mode: z.enum(["inline", "start", "page", "cancel"]).optional(), job: z.string().max(128).optional(), offset: z.number().int().min(0).optional(), limit: z.number().int().min(1).max(50).optional(), target: z.string().max(270).optional(), depth: z.number().int().min(0).max(12).optional(), maxRoutes: z.number().int().min(1).max(128).optional(), amount: z.number().int().min(1).max(1_000_000_000).optional(), routes: z.record(z.string().max(512), z.string().max(512)).optional(), alternatives: z.record(z.string().max(512), z.string().max(512)).optional() }, annotations: READ },
];
const worldPosition = z.object({ dimension: z.string().max(256).optional(),
  x: z.number().int().min(-30_000_000).max(30_000_000), y: z.number().int().min(-2048).max(2047),
  z: z.number().int().min(-30_000_000).max(30_000_000) });

/** Explicit opt-in, in addition to the runtime recipe tools. */
export const EXPERIMENTAL_PRODUCTION_TOOLS: ToolDef[] = [
  { name: "get_machine_semantics_capabilities", method: "experimental.machineSemanticsCapabilities", title: "Machine semantics capabilities", description: "Versioned native Create machine requirements and limits of live evidence.", inputSchema: {}, annotations: READ },
  { name: "inspect_machine_semantics", method: "experimental.machineSemanticsInspect", title: "Inspect machine requirements", description: "Inspect requirements for a live recipe ID, including ordered assembly steps, alternative devices and unknown conditions.", inputSchema: { epoch: z.string().max(32), recipeId: z.string().max(256) }, annotations: READ },
  { name: "evaluate_production_route", method: "experimental.productionEvaluate", title: "Evaluate selected production stages", description: "Read-only evidence about a selected recipe route segment. Dependencies are keyed by recipe ID in parent-before-child order. Bind explicit positions by recipe or assembly step ID. Returns confirmed blockers and unverified conditions without authorizing execution.", inputSchema: { epoch: z.string().max(32), recipeId: z.string().max(256), target: z.string().max(270).optional(),
    dependencies: z.record(z.string().max(256), z.object({ parentRecipeId: z.string().max(256) })).optional(),
    positions: z.record(z.string().max(256), worldPosition).optional() }, annotations: READ },
];

const executionPosition = z.object({
  x: z.number().int().min(-30_000_000).max(30_000_000),
  y: z.number().int().min(-2048).max(2047),
  z: z.number().int().min(-30_000_000).max(30_000_000),
});
export const EXECUTION_EVIDENCE_TOOL: ToolDef = {
  name: "evaluate_execution_chain", method: "experimental.executionEvidence", title: "Observe native execution evidence",
  description: "Experimental read-only Mixer and Depot observations, with Press and Deployer clocks when recipe identity is unavailable. Start, sample or cancel an owner-bound lease. Delivery requires an explicit adjacent receiver and audited native evidence.",
  inputSchema: { epoch: z.string().max(32), mode: z.enum(["start", "sample", "cancel"]), recipeId: z.string().max(256).optional(),
    position: executionPosition.optional(), receiver: executionPosition.optional(), dimension: z.string().max(256).optional(),
    handle: z.string().length(43).optional(), eventAfter: z.number().int().nonnegative().optional() }, annotations: READ,
};

export const MATERIAL_PROVENANCE_TOOL: ToolDef = {
  name: "trace_material_provenance", method: "experimental.materialProvenance", title: "Trace observed material transfers",
  description: "Read-only evidence graph for one unpatched item identity over explicitly scoped loaded coordinates. Separate direct receiving edges and local batch links from possible upstream sources and unexplained balance residuals.",
  inputSchema: { epoch: z.string().max(32), mode: z.enum(["start", "read", "cancel"]),
    itemId: z.string().max(256).optional(), positions: z.array(executionPosition).min(1).max(24).optional(),
    dimension: z.string().max(256).optional(), handle: z.string().length(43).optional(),
    after: z.number().int().nonnegative().optional(), untilSequence: z.number().int().nonnegative().optional(),
    limit: z.number().int().min(1).max(32).optional() }, annotations: READ,
};

const FACTORY_PLAN_TOOL: ToolDef = {
  name: "create_factory_plan", method: "experimental.factoryPlan", title: "Generate evidence-constrained factory candidates",
  description: "Experimental read-only planning from live recipe metadata. Start, read or cancel a bounded plan job. Evaluates candidate route constraints and leaves working capacity and physical layout for explicit verification.",
  inputSchema: { epoch: z.string().max(32), mode: z.enum(["start", "read", "cancel"]), planId: z.string().length(43).optional(),
    target: z.string().max(270).optional(), quantity: z.number().int().min(1).max(1_000_000_000).optional(),
    per: z.enum(["second", "minute", "hour"]).optional(), depth: z.number().int().min(0).max(12).optional(),
    graphLimit: z.number().int().min(1).max(96).optional(), candidateLimit: z.number().int().min(1).max(4).optional(),
    producerOffset: z.number().int().min(0).max(32768).optional(),
    routes: z.record(z.string().max(512), z.string().max(512)).optional(),
    alternatives: z.record(z.string().max(512), z.string().max(512)).optional(),
    initialMaterials: z.record(z.string().max(270), z.number().int().min(0).max(1_000_000_000)).optional(),
    preferMachines: z.array(z.string().regex(/^[a-z0-9_]{1,64}$/)).max(24).optional(),
    forbidMachines: z.array(z.string().regex(/^[a-z0-9_]{1,64}$/)).max(24).optional(),
    powerBudgetSu: z.number().min(0).max(1_000_000_000).optional(),
    area: z.object({ dimension: z.string().max(256), minimum: executionPosition, maximum: executionPosition }).optional() },
  annotations: READ,
};

export function recipeTools(production: boolean, execution = false, provenance = false,
  closure = false, planner = false): ToolDef[] {
  if (!production) return EXPERIMENTAL_RECIPE_TOOLS;
  return [...EXPERIMENTAL_RECIPE_TOOLS.map(def => def.method !== "experimental.recipeGraph" ? def : {
    ...def,
    description: def.description + " Start mode supports an opt-in capture budget and root producer offset. Page the captured graph and follow explicit frontier resources for separate subgraphs.",
    inputSchema: { ...def.inputSchema, captureRoutes: z.number().int().min(1).max(2048).optional(),
      producerOffset: z.number().int().min(0).max(32768).optional() },
  }), ...EXPERIMENTAL_PRODUCTION_TOOLS, ...(execution ? [EXECUTION_EVIDENCE_TOOL] : []),
    ...(execution && provenance ? [closure ? {
      ...MATERIAL_PROVENANCE_TOOL,
      description: MATERIAL_PROVENANCE_TOOL.description + " Optional fluidId observes audited native tank receipts. Path legs and lot continuity are reported independently.",
      inputSchema: { ...MATERIAL_PROVENANCE_TOOL.inputSchema, fluidId: z.string().max(256).optional(),
        path: z.array(z.number().int().min(0).max(23)).min(2).max(12).optional() },
    } : MATERIAL_PROVENANCE_TOOL] : []), ...(planner ? [FACTORY_PLAN_TOOL] : [])];
}
/** Changes the world or inventories in a way that cannot simply be undone; repeating it acts again. */
export const WRITE: ToolAnnotations = { readOnlyHint: false, destructiveHint: true, idempotentHint: false, openWorldHint: false };
/** Replaces state with the given value; repeating the same call changes nothing more. */
export const OVERWRITE: ToolAnnotations = { ...WRITE, idempotentHint: true };
/** Acts without destroying anything (moves the player, moves items, adds a note); repeating it acts again. */
export const ACT: ToolAnnotations = { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false };
/** Sets player input or session state; repeating the same call changes nothing more. */
export const STEER: ToolAnnotations = { ...ACT, idempotentHint: true };

export interface ToolDef {
  /** MCP tool name exposed to the model. */
  name: string;
  /** Bridge RPC method this tool forwards to. */
  method: string;
  /** Short human title. */
  title: string;
  /** Description shown to the model — be precise about behaviour and side requirements. */
  description: string;
  /** zod raw shape describing the tool arguments. */
  inputSchema: z.ZodRawShape;
  /** Hints surfaced to MCP clients. */
  annotations: ToolAnnotations;
  /** Rendering: "json" (default) returns text + structuredContent; "image" returns an image block. */
  kind?: "json" | "image";
  /**
   * Supervised request: the MCP server adds its supervisor session id and a growing sequence number
   * (see supervised.ts), so neither reaches the model.
   */
  supervised?: boolean;
  /**
   * The result can carry text other players or the world wrote (chat, names, titles, command
   * output): it is returned wrapped as untrusted data (see untrusted.ts).
   */
  untrusted?: boolean;
}

// ----- reusable schema fragments -------------------------------------------------------------

const vec3 = () => ({
  x: z.number().describe("X coordinate (east/west)."),
  y: z.number().describe("Y coordinate (height)."),
  z: z.number().describe("Z coordinate (north/south)."),
});

const dimensionOpt = {
  dimension: z
    .string()
    .optional()
    .describe('Dimension id, e.g. "minecraft:overworld", "minecraft:the_nether". Defaults to the current/overworld dimension.'),
};

const boundedDimensionOpt = {
  dimension: z
    .string()
    .max(256)
    .optional()
    .describe('Dimension id, e.g. "minecraft:overworld", "minecraft:the_nether". Defaults to the current/overworld dimension.'),
};

const playerRef = {
  player: z
    .string()
    .describe('Target player by name or UUID. Use "@all" where broadcasting is meaningful.'),
};

// ----- catalogue ------------------------------------------------------------------------------

export const TOOLS: ToolDef[] = [
  // ===== info ================================================================================
  {
    name: "get_status",
    method: "info.status",
    title: "Server/client status",
    description:
      "Get the current state of the running game: mod & Minecraft version, which side this bridge runs on (client / dedicated_server), whether an integrated server is present, whether the player is in a world, current dimension, and the list of available capability groups. Call this first to learn what you can do right now.",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "list_capabilities",
    method: "info.capabilities",
    title: "List capabilities",
    description:
      "List every capability group and whether it is currently available on this side (e.g. control/interact/vision/nav are client-only; players/command admin need a server). Useful to decide which tools will work.",
    inputSchema: {},
    annotations: READ,
  },

  { name: "get_environment_capabilities", method: "info.environmentCapabilities", title: "Discover environment", description: "Read loader and mod versions, Create adapter detection, registered RPCs, server policy and query budgets. Authorization is checked at each operation.", inputSchema: {}, annotations: READ },

  { name: "list_moving_structures", method: "world.listMovingStructures", title: "List moving structures", description: "Find loaded Create contraption entities intersecting a bounded box. Requires world vision.", inputSchema: { ...vec3(), ...dimensionOpt, radius: z.number().int().min(1).max(32).optional() }, annotations: READ },
  { name: "inspect_moving_structure", method: "world.inspectMovingStructure", title: "Inspect moving structure", description: "Observe one loaded Create contraption by entity UUID and dimension, including its sampled local-to-world transform.", inputSchema: { ...dimensionOpt, structureId: z.string().uuid() }, annotations: READ },
  { name: "get_structure_blocks", method: "world.getStructureBlocks", title: "Read moving structure blocks", description: "Read bounded local BlockStates and sampled world centers. Continue with the returned snapshotId and nextOffset within 30 seconds.", inputSchema: { ...dimensionOpt, structureId: z.string().uuid(), snapshotId: z.string().uuid().optional(), offset: z.number().int().min(0).max(512).optional(), limit: z.number().int().min(1).max(64).optional() }, annotations: READ },
  { name: "inspect_structure_motion", method: "world.inspectStructureMotion", title: "Inspect structure motion", description: "Read native current and previous anchors when available, along with the sampled transform and stall state.", inputSchema: { ...dimensionOpt, structureId: z.string().uuid() }, annotations: READ },

  // ===== world (read) ========================================================================
  { name: "create_factory_meter", method: "telemetry.createMeter", title: "Create factory meter", description: "Meter an authorized Create depot directly above a vanilla hopper for one item ID; this is not machine production.", inputSchema: { areaId: z.string().max(64), dimension: z.string().max(128), hopper: z.object(vec3()), itemId: z.string().max(256) }, annotations: WRITE },
  { name: "query_factory_meter", method: "telemetry.queryMeter", title: "Query factory meter", description: "Read the observed cumulative depot-to-hopper transfer count and coverage; persistence is asynchronous.", inputSchema: { meterId: z.string().max(64) }, annotations: READ },
  { name: "stop_factory_meter", method: "telemetry.stopMeter", title: "Stop factory meter", description: "Stop a meter in a server-authorized work area.", inputSchema: { meterId: z.string().max(64) }, annotations: WRITE },
  { name: "create_region_monitor", method: "telemetry.create", title: "Create region monitor", description: "Create a persistent monitor inside a server-authorized area.", inputSchema: { name: z.string().min(1).max(64), areaId: z.string().min(1).max(64), dimension: z.string(), min: z.object(vec3()), max: z.object(vec3()), intervalTicks: z.number().int().min(20).max(1200), includeCapabilities: z.boolean().optional(), includeKinetic: z.boolean().optional(), includeMovingStructures: z.boolean().optional() }, annotations: WRITE },
  { name: "update_region_monitor", method: "telemetry.update", title: "Update region monitor", description: "Replace a monitor configuration after server-side area authorization; a baseline gap is recorded.", inputSchema: { monitorId: z.string().max(64), name: z.string().min(1).max(64), areaId: z.string().min(1).max(64), dimension: z.string(), min: z.object(vec3()), max: z.object(vec3()), intervalTicks: z.number().int().min(20).max(1200), includeCapabilities: z.boolean().optional(), includeKinetic: z.boolean().optional(), includeMovingStructures: z.boolean().optional() }, annotations: WRITE },
  { name: "list_region_monitors", method: "telemetry.list", title: "List region monitors", description: "List persistent monitors in the current world.", inputSchema: {}, annotations: READ },
  { name: "get_region_monitor", method: "telemetry.get", title: "Get region monitor", description: "Read a monitor's current status.", inputSchema: { monitorId: z.string().max(64) }, annotations: READ },
  { name: "stop_region_monitor", method: "telemetry.pause", title: "Pause or resume monitor", description: "Pause or resume a persistent monitor.", inputSchema: { monitorId: z.string().max(64), paused: z.boolean() }, annotations: WRITE },
  { name: "query_region_history", method: "telemetry.history", title: "Query region history", description: "Read recent history, or request an asynchronous disk scan and repeat identical arguments while status is pending. Disk results are cached briefly and are not atomic.", inputSchema: { monitorId: z.string().max(64), sinceSequence: z.number().int().min(0).optional(), limit: z.number().int().min(1).max(100).optional(), disk: z.boolean().optional(), fromUtc: z.string().max(64).optional(), toUtc: z.string().max(64).optional(), eventType: z.enum(["sample", "gap"]).optional() }, annotations: READ },
  { name: "query_factory_metrics", method: "telemetry.metrics", title: "Query factory metrics", description: "Without a window returns latest per-position observations. With a window starts an async non-atomic disk aggregation; repeat identical arguments while pending. SU is cached stress, not energy; inventory net change is not production.", inputSchema: { monitorId: z.string().max(64), windowSeconds: z.number().int().min(1).max(86400).optional(), timeBasis: z.enum(["wall", "game_ticks"]).optional(), fromUtc: z.string().max(64).optional(), toUtc: z.string().max(64).optional(), fromTick: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER).optional(), toTick: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER).optional() }, annotations: READ },
  { name: "query_kinetic_history", method: "telemetry.kineticHistory", title: "Query kinetic history", description: "Read a bounded projection of raw kinetic samples by UTC range and sequence. Repeat identical requests while pending; cursor and limit count raw samples, not just kinetic entries.", inputSchema: { monitorId: z.string().max(64), sinceSequence: z.number().int().min(0).optional(), limit: z.number().int().min(1).max(100).optional(), fromUtc: z.string().max(64).optional(), toUtc: z.string().max(64).optional() }, annotations: READ },
  { name: "compare_factory_periods", method: "telemetry.comparePeriods", title: "Compare factory periods", description: "Compare two explicit UTC windows using independent non-atomic scans; repeat identical arguments while pending. Differences describe observed samples, not proven causes or throughput.", inputSchema: { monitorId: z.string().max(64), firstFromUtc: z.string().max(64), firstToUtc: z.string().max(64), secondFromUtc: z.string().max(64), secondToUtc: z.string().max(64) }, annotations: READ },
  { name: "get_runtime_catalog", method: "world.runtimeCatalog", title: "Read runtime catalog", description: "Page live item IDs, recipe IDs, tags, tag members or selected server data packs. Restart pagination after reload. Requires registry reading.", inputSchema: { kind: z.enum(["items", "recipe_ids", "item_tags", "block_tags", "data_packs"]), tagId: z.string().max(256).optional(), offset: z.number().int().min(0).max(65535).optional(), limit: z.number().int().min(1).max(100).optional() }, annotations: READ },
  { name: "inspect_active_recipe", method: "world.inspectRecipe", title: "Inspect active recipe", description: "Read one loaded server recipe by exact ID and optionally test a candidate item against its ingredients. Dynamic outputs and full recipe matches are not inferred.", inputSchema: { recipeId: z.string().max(256), inputItem: z.string().max(256).optional() }, annotations: READ },
  { name: "preview_batch_edit", method: "construction.preview", title: "Preview region edits", description: "Preview bounded edits in an authorized server-owned work area.", inputSchema: { areaId: z.string().max(96), dimension: z.string(), operations: z.array(z.object({ ...vec3(), blockId: z.string(), properties: z.record(z.string(),z.string()).optional(), expected: z.object({blockId:z.string(),properties:z.record(z.string(),z.string()).optional()}).optional() })).min(1).max(128) }, annotations: WRITE },
  { name: "commit_batch_edit", method: "construction.commit", title: "Commit region edits", description: "Commit a preview using an idempotency key; changes are non-atomic.", inputSchema: { previewId: z.string(), idempotencyKey: z.string().max(96) }, annotations: WRITE },
  { name: "get_edit_operation", method: "construction.query", title: "Get edit operation", description: "Query an existing region edit operation.", inputSchema: { operationId: z.string() }, annotations: READ },
  { name: "undo_edit_operation", method: "construction.undo", title: "Undo region edit", description: "Attempt conflict-checked state restoration; game side effects may remain.", inputSchema: { operationId: z.string(), idempotencyKey: z.string().max(96) }, annotations: WRITE },
  { name: "get_create_network_summary", method: "world.networkSummary", title: "Create network summary", description: "Read cached network totals without member traversal.", inputSchema: { ...vec3(), ...dimensionOpt }, annotations: READ },
  { name: "start_create_network_capture", method: "world.networkJobStart", title: "Start network capture", description: "Start bounded cross-tick capture; results are non-atomic and may be partial.", inputSchema: { ...vec3(), ...dimensionOpt, target: z.number().int().min(1).max(16384).optional() }, annotations: READ },
  { name: "get_create_network_capture", method: "world.networkJobStatus", title: "Network capture progress", description: "Get bounded capture progress and consistency status.", inputSchema: { jobId: z.string().max(64) }, annotations: READ },
  { name: "cancel_create_network_capture", method: "world.networkJobCancel", title: "Cancel network capture", description: "Cancel a capture and release its resources.", inputSchema: { jobId: z.string().max(64) }, annotations: READ },
  { name: "page_create_network_capture", method: "world.networkJobPage", title: "Page network capture", description: "Read sorted member pages of a completed or partial capture.", inputSchema: { jobId: z.string().max(64), offset: z.number().int().min(0).optional(), limit: z.number().int().min(1).max(64).optional() }, annotations: READ },
  {
    name: "inspect_create_network",
    method: "world.inspectCreateNetwork",
    title: "Inspect Create network",
    description: "Capture a bounded Create 6.0.10 network observation. Continue stable sorted pages with snapshotId and offset within 30 seconds; coordinates are ignored on continuation. sampleGameTime identifies capture time. Totals are Create caches and may be stale; captures can be incomplete. No topology is inferred.",
    inputSchema: { ...vec3(), ...dimensionOpt, snapshotId: z.string().max(64).optional(), offset: z.number().int().min(0).max(4095).optional(), limit: z.number().int().min(1).max(64).optional() },
    annotations: READ,
  },
  {
    name: "inspect_create_kinetic",
    method: "world.inspectCreateKinetic",
    title: "Inspect Create kinetic state",
    description: "Inspect a static-world Create 6.0.10 kinetic block entity, including actual speed and available cached network state. Does not support contraptions. Requires a loaded chunk and vision enabled.",
    inputSchema: { ...vec3(), ...dimensionOpt },
    annotations: READ,
  },
  {
    name: "inspect_block_entity",
    method: "world.inspectBlockEntity",
    title: "Inspect block entity",
    description: "Inspect a loaded block's state, entity type and bounded unsided NeoForge item, fluid and energy capabilities. Generic persistence serialization is unavailable because its intermediate allocation cannot be bounded. Capability providers may run mod code.",
    inputSchema: { ...vec3(), ...dimensionOpt, includePersistent: z.boolean().optional() },
    annotations: READ,
  },
  {
    name: "list_registered_blocks",
    method: "world.listRegisteredBlocks",
    title: "List registered blocks",
    description: "Query the live block registry with optional namespace and name/id filters. Returns legal state property values, paginated. Requires registry discovery enabled and a running server.",
    inputSchema: {
      modId: z.string().max(128).optional(),
      search: z.string().max(128).optional(),
      offset: z.number().int().min(0).max(2147483647).optional(),
      limit: z.number().int().min(1).max(200).optional(),
    },
    annotations: READ,
  },
  {
    name: "get_block",
    method: "world.getBlock",
    title: "Get block at position",
    description:
      "Read the block id, blockstate properties, fluid presence, light, hardness, game tick and block entity type if present. Persistent and runtime block entity data are not collected. Requires a loaded chunk.",
    inputSchema: { ...vec3(), ...dimensionOpt },
    annotations: READ,
  },
  {
    name: "get_blocks_region",
    method: "world.getBlocks",
    title: "Scan a cuboid region",
    description:
      "Scan one page of a cuboid on the game thread, visiting at most 4096 positions. If truncated, pass nextOffset as offset with the same bounds and filters. Pages can have different gameTime values and are not an atomic snapshot. Reports unloaded positions skipped.",
    inputSchema: {
      from: z.object(vec3()).describe("One corner of the cuboid."),
      to: z.object(vec3()).describe("Opposite corner of the cuboid."),
      includeAir: z.boolean().optional().default(false).describe("Include air blocks in the result."),
      maxBlocks: z.number().int().min(1).max(4096).optional().describe("Maximum returned blocks (at most 4096)."),
      offset: z.number().int().min(0).max(16777216).optional().describe("Position cursor returned as nextOffset by the previous page."),
      ...dimensionOpt,
    },
    annotations: READ,
  },
  {
    name: "find_blocks",
    method: "world.findBlocks",
    title: "Find nearby blocks by id",
    description:
      "Search a spherical radius around a center point for blocks matching any of the given ids (e.g. minecraft:diamond_ore). Searches outward from the center, so the nearest blocks are always covered; a scan budget of 250,000 positions may stop it early (truncated=true, searchedRadius tells how far it got). Returns matches sorted by distance. Only searches loaded chunks.",
    inputSchema: {
      center: z.object(vec3()).describe("Center of the search sphere."),
      radius: z.number().int().min(1).max(128).describe("Search radius in blocks."),
      blockIds: z.array(z.string()).min(1).describe('Block ids to match, e.g. ["minecraft:diamond_ore","minecraft:ancient_debris"].'),
      maxResults: z.number().int().min(1).max(1024).optional().default(64).describe("Maximum matches to return."),
      ...dimensionOpt,
    },
    annotations: READ,
  },
  {
    name: "get_time_and_weather",
    method: "world.getTimeAndWeather",
    title: "Time & weather",
    description:
      "Get the current day-time (0-24000), total game-time, day count, and weather (raining/thundering) for a dimension.",
    inputSchema: { ...dimensionOpt },
    annotations: READ,
  },
  {
    name: "list_dimensions",
    method: "world.getDimensions",
    title: "List dimensions",
    description: "List all dimensions present on the server and which one the player is currently in.",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "raycast",
    method: "world.raycast",
    title: "Raycast from a point",
    description:
      "Cast a ray and report the first block and/or entity it hits. Blocks are hit by their outline shape, as the crosshair sees them (a ray above a bottom slab passes), and the ray stops at unloaded chunks. Provide either an explicit direction vector or yaw/pitch angles. Great for 'what am I looking at' and line-of-sight checks.",
    inputSchema: {
      origin: z.object(vec3()).describe("Ray start position (usually an eye position)."),
      direction: z.object(vec3()).optional().describe("Ray direction vector (need not be normalized). Use this OR yaw/pitch."),
      yaw: z.number().optional().describe("Yaw in degrees (Minecraft convention). Use with pitch instead of direction."),
      pitch: z.number().optional().describe("Pitch in degrees (-90 up .. 90 down)."),
      maxDistance: z.number().min(0.1).max(256).optional().default(32).describe("Maximum ray length in blocks."),
      includeFluids: z.boolean().optional().default(false).describe("Treat fluids as hittable."),
      includeEntities: z.boolean().optional().default(true).describe("Also test entities along the ray."),
      ...dimensionOpt,
    },
    annotations: READ,
    untrusted: true,
  },

  // ===== world (write) =======================================================================
  {
    name: "set_block",
    method: "world.setBlock",
    title: "Set a block",
    description:
      "Place/replace the block at an exact position with the given block id (optionally with blockstate properties as a string like 'minecraft:oak_log[axis=y]'). Requires a server (integrated client or dedicated).",
    inputSchema: { ...vec3(), blockId: z.string().describe('Block id, optionally with state, e.g. "minecraft:stone" or "minecraft:oak_stairs[facing=east]".'), ...dimensionOpt },
    annotations: OVERWRITE,
  },
  {
    name: "fill_blocks",
    method: "world.fill",
    title: "Fill a region with a block",
    description:
      "Fill the cuboid between two corners with one block id. Volume is capped for safety. Requires a server.",
    inputSchema: {
      from: z.object(vec3()),
      to: z.object(vec3()),
      blockId: z.string().describe("Block id to fill with."),
      ...dimensionOpt,
    },
    annotations: OVERWRITE,
  },
  {
    name: "set_time",
    method: "world.setTime",
    title: "Set time of day",
    description: "Set the day-time (0-24000; 0=dawn, 6000=noon, 12000=dusk, 18000=midnight). Requires a server.",
    inputSchema: { time: z.number().int().min(0).max(24000).describe("Day-time in ticks (0-24000).") },
    annotations: OVERWRITE,
  },
  {
    name: "set_weather",
    method: "world.setWeather",
    title: "Set weather",
    description: "Set the weather. Requires a server.",
    inputSchema: {
      weather: z.enum(["clear", "rain", "thunder"]).describe("Target weather."),
      durationSeconds: z.number().int().min(1).optional().describe("How long the weather should last."),
    },
    annotations: OVERWRITE,
  },

  // ===== entities ============================================================================
  {
    name: "query_entities",
    method: "entities.query",
    title: "Query entities",
    description:
      "List entities, optionally filtered by a sphere (center+radius), entity type ids, living-only, and whether to include players. Dropped items include registry ID and count; item components are not collected. Requires vision.",
    inputSchema: {
      center: z.object(vec3()).optional().describe("Center of the search sphere; omit to use the position of the only player in that dimension (the world spawn when there is none or several; centerSource says which)."),
      radius: z.number().min(1).max(256).optional().default(32).describe("Search radius in blocks."),
      types: z.array(z.string()).optional().describe('Entity type ids to match, e.g. ["minecraft:zombie","minecraft:cow"].'),
      includePlayers: z.boolean().optional().default(true),
      onlyLiving: z.boolean().optional().default(false),
      maxResults: z.number().int().min(1).max(1000).optional().default(100),
      ...dimensionOpt,
    },
    annotations: READ,
    untrusted: true,
  },
  {
    name: "get_entity",
    method: "entities.get",
    title: "Get entity details",
    description: "Get detailed info about a single entity by UUID: type, position, velocity, health, equipment, NBT-derived attributes.",
    inputSchema: { uuid: z.string().describe("Entity UUID.") },
    annotations: READ,
    untrusted: true,
  },
  {
    name: "summon_entity",
    method: "entities.summon",
    title: "Summon entity",
    description: "Summon an entity of the given type at a position, optionally with SNBT data. Requires a server.",
    inputSchema: {
      type: z.string().describe('Entity type id, e.g. "minecraft:armor_stand".'),
      ...vec3(),
      nbt: z.string().optional().describe("Optional SNBT, e.g. '{NoGravity:1b}'."),
      ...dimensionOpt,
    },
    annotations: WRITE,
  },
  {
    name: "remove_entity",
    method: "entities.remove",
    title: "Remove entity",
    description: "Discard (remove) a non-player entity by UUID. Requires a server.",
    inputSchema: { uuid: z.string().describe("Entity UUID to remove.") },
    annotations: OVERWRITE,
  },

  // ===== players (admin, server-side) ========================================================
  {
    name: "list_players",
    method: "players.list",
    title: "List online players",
    description: "List all online players with name, UUID, position, dimension, health, food, game mode and ping. Requires a server.",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "get_player",
    method: "players.get",
    title: "Get player details",
    description: "Get detailed state for one online player. Requires a server.",
    inputSchema: { ...playerRef },
    annotations: READ,
  },
  {
    name: "teleport_player",
    method: "players.teleport",
    title: "Teleport player",
    description: "Teleport a player to coordinates (and optionally another dimension / facing). Requires a server.",
    inputSchema: { ...playerRef, ...vec3(), yaw: z.number().optional(), pitch: z.number().optional(), ...dimensionOpt },
    annotations: OVERWRITE,
  },
  {
    name: "set_gamemode",
    method: "players.setGameMode",
    title: "Set player game mode",
    description: "Set a player's game mode. Requires a server.",
    inputSchema: { ...playerRef, mode: z.enum(["survival", "creative", "adventure", "spectator"]) },
    annotations: OVERWRITE,
  },
  {
    name: "give_item",
    method: "players.give",
    title: "Give item to player",
    description: "Give an item stack to a player. Requires a server.",
    inputSchema: {
      ...playerRef,
      itemId: z.string().describe('Item id, e.g. "minecraft:diamond".'),
      count: z.number().int().min(1).max(6400).optional().default(1),
      nbt: z.string().optional().describe("Optional SNBT components."),
    },
    annotations: WRITE,
  },
  {
    name: "apply_effect",
    method: "players.applyEffect",
    title: "Apply status effect",
    description: "Apply a potion/status effect to a player. Requires a server.",
    inputSchema: {
      ...playerRef,
      effectId: z.string().describe('Effect id, e.g. "minecraft:speed".'),
      durationSeconds: z.number().int().min(1).optional().default(30),
      amplifier: z.number().int().min(0).max(255).optional().default(0),
      showParticles: z.boolean().optional().default(true),
    },
    annotations: WRITE,
  },
  {
    name: "message_player",
    method: "players.message",
    title: "Send system message",
    description: 'Send a system/chat message to a player ("@all" to broadcast). Requires a server.',
    inputSchema: { ...playerRef, text: z.string() },
    annotations: { ...ACT, openWorldHint: true },
  },
  {
    name: "kick_player",
    method: "players.kick",
    title: "Kick player",
    description: "Kick a player from the server. Requires a dedicated server.",
    inputSchema: { ...playerRef, reason: z.string().optional() },
    annotations: { ...OVERWRITE, openWorldHint: true },
  },

  // ===== command =============================================================================
  {
    name: "run_command",
    method: "command.run",
    title: "Run a server command",
    description:
      "Execute an arbitrary Minecraft command at operator permission level 4 (do NOT include the leading slash) and capture its feedback output. This is extremely powerful (/setblock, /summon, /give, /tp, /gamerule, /execute, datapacks, ...). Requires a server.",
    inputSchema: { command: z.string().describe('Command without the leading slash, e.g. "time set day".') },
    annotations: { ...WRITE, openWorldHint: true },
    untrusted: true,
  },

  // ===== chat ================================================================================
  {
    name: "send_chat",
    method: "chat.send",
    title: "Send chat message",
    description:
      "Send a chat message. On a client this is sent as the local player (a leading '/' runs a command as that player, and needs enableCommands); on a dedicated server it is broadcast.",
    inputSchema: { message: z.string() },
    annotations: { ...WRITE, openWorldHint: true },
  },
  {
    name: "show_message",
    method: "chat.showLocal",
    title: "Show a message to the player",
    description:
      "Client only. Show the local player a message from you, prefixed [AI], in their chat or on the action bar. Nothing is sent to the server or other players, so use it rather than send_chat to talk to the player. It works while the player has paused you (get_status reports aiPaused); formatting codes are removed and text is cut at 512 characters.",
    inputSchema: {
      text: z.string().min(1).max(2000).describe("The message."),
      actionBar: z.boolean().optional().describe("Show it briefly above the hotbar instead of in chat."),
    },
    annotations: ACT,
  },
  {
    name: "get_recent_chat",
    method: "chat.getRecent",
    title: "Get recent chat",
    description: "Return recently observed chat & system messages (most recent last).",
    inputSchema: { limit: z.number().int().min(1).max(500).optional().default(50) },
    annotations: READ,
    untrusted: true,
  },

  // ===== player (client local player) ========================================================
  {
    name: "get_self",
    method: "player.getState",
    title: "Get local player state",
    description:
      "Client-only. Full state of YOUR player: position, yaw/pitch, motion, health, food, saturation, air, XP, game mode, on-ground, in-fluid, selected hotbar slot, dimension.",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "get_inventory",
    method: "player.getInventory",
    title: "Get inventory",
    description: "Client-only. Full inventory: main slots, hotbar, armor, offhand, and the selected slot. Each item reports id, count and durability.",
    inputSchema: {},
    annotations: READ,
    untrusted: true,
  },
  {
    name: "get_equipment",
    method: "player.getEquipment",
    title: "Get equipment",
    description: "Client-only. Currently equipped items: main hand, off hand, helmet, chestplate, leggings, boots.",
    inputSchema: {},
    annotations: READ,
    untrusted: true,
  },
  {
    name: "get_status_effects",
    method: "player.getStatusEffects",
    title: "Get active effects",
    description: "Client-only. Active status effects on your player with amplifier and remaining duration.",
    inputSchema: {},
    annotations: READ,
  },

  // ===== control (client) ====================================================================
  {
    name: "set_movement",
    method: "control.setInput",
    title: "Set movement input",
    description:
      "Client-only. Set held movement inputs as booleans; they persist until changed (like holding keys). Any omitted field is left unchanged. Combine with look/look_at to walk somewhere. Use stop_movement to release everything.",
    inputSchema: {
      forward: z.boolean().optional(),
      back: z.boolean().optional(),
      left: z.boolean().optional(),
      right: z.boolean().optional(),
      jump: z.boolean().optional(),
      sneak: z.boolean().optional(),
      sprint: z.boolean().optional(),
    },
    annotations: STEER,
  },
  {
    name: "stop_movement",
    method: "control.stop",
    title: "Release all movement",
    description: "Client-only. Release all movement inputs (stop walking/jumping/sneaking/sprinting).",
    inputSchema: {},
    annotations: STEER,
  },
  {
    name: "look",
    method: "control.look",
    title: "Set/adjust look angles",
    description:
      "Client-only. Set absolute yaw/pitch, or apply relative deltas. Yaw: 0=south,-90=east,90=west,180=north. Pitch: -90=up, 90=down.",
    inputSchema: {
      yaw: z.number().optional().describe("Absolute yaw in degrees."),
      pitch: z.number().optional().describe("Absolute pitch in degrees (-90..90)."),
      deltaYaw: z.number().optional().describe("Relative yaw change in degrees."),
      deltaPitch: z.number().optional().describe("Relative pitch change in degrees."),
    },
    annotations: ACT,
  },
  {
    name: "look_at",
    method: "control.lookAt",
    title: "Look at a point",
    description: "Client-only. Rotate the player to face a world coordinate.",
    inputSchema: { ...vec3() },
    annotations: STEER,
  },
  {
    name: "jump",
    method: "control.jumpOnce",
    title: "Jump once",
    description: "Client-only. Perform a single jump.",
    inputSchema: {},
    annotations: ACT,
  },
  {
    name: "start_using_item",
    method: "control.startUsing",
    title: "Start using held item",
    description: "Client-only. Begin using/holding the right-click action of the held item (eat, draw bow, block with shield, etc.).",
    inputSchema: {},
    annotations: WRITE,
  },
  {
    name: "stop_using_item",
    method: "control.stopUsing",
    title: "Stop using held item",
    description: "Client-only. Release the right-click use action.",
    inputSchema: {},
    annotations: STEER,
  },

  // ===== interact (client) ===================================================================
  {
    name: "break_block",
    method: "interact.breakBlock",
    title: "Break a block",
    description:
      "Client-only. Break the block at a position. mode 'instant' breaks it at once: in creative through the normal break packet; in survival only on an integrated server with world writes enabled (the server breaks it). 'broke' is what the integrated server reports (null on a remote server). 'survival' performs realistic timed mining (must be reachable, ~within 5 blocks); it stops by itself when the block cannot break and reports a mining_finished event (see poll_events).",
    inputSchema: { ...vec3(), mode: z.enum(["instant", "survival"]).optional().default("survival") },
    annotations: WRITE,
  },
  {
    name: "place_block",
    method: "interact.placeBlock",
    title: "Place held block",
    description:
      "Client-only. Place the currently held block against the given position/face. Out of reach, nothing is sent (result OUT_OF_REACH). 'result' is the client's prediction; 'placed' is what the integrated server did (null on a remote server). Equip the desired block first with select_hotbar_slot.",
    inputSchema: { ...vec3(), face: z.enum(["up", "down", "north", "south", "east", "west"]).optional().default("up") },
    annotations: WRITE,
  },
  {
    name: "use_item",
    method: "interact.useItem",
    title: "Use item / right-click",
    description: "Client-only. Perform a right-click with the held item like the use key does: on the entity or block under the crosshair first, then the item on its own (e.g. eat, throw). 'target' says which one acted (entity, block or air).",
    inputSchema: {},
    annotations: WRITE,
  },
  {
    name: "attack_entity",
    method: "interact.attackEntity",
    title: "Attack entity",
    description: "Client-only. Attack (left-click) an entity by UUID. Out of reach, nothing is sent (result OUT_OF_REACH). With an integrated server, the answer reports what the server did: removed, and for living targets damaged and serverHealth.",
    inputSchema: { uuid: z.string() },
    annotations: WRITE,
    untrusted: true,
  },
  {
    name: "use_entity",
    method: "interact.useEntity",
    title: "Interact with entity",
    description: "Client-only. Right-click/interact with an entity by UUID (e.g. trade with a villager, mount a horse). Out of reach, nothing is sent (result OUT_OF_REACH); otherwise 'result' is the client's prediction.",
    inputSchema: { uuid: z.string() },
    annotations: WRITE,
    untrusted: true,
  },
  {
    name: "drop_held_item",
    method: "interact.dropItem",
    title: "Drop held item",
    description: "Client-only. Drop the held item (one, or the whole stack).",
    inputSchema: { wholeStack: z.boolean().optional().default(false) },
    annotations: ACT,
  },

  // ===== inventory (client) ==================================================================
  {
    name: "select_hotbar_slot",
    method: "inventory.selectHotbar",
    title: "Select hotbar slot",
    description: "Client-only. Select a hotbar slot (0-8) as the held item.",
    inputSchema: { slot: z.number().int().min(0).max(8) },
    annotations: STEER,
  },
  {
    name: "drop_slot",
    method: "inventory.dropSlot",
    title: "Drop a specific slot",
    description: "Client-only. Drop the contents of a specific inventory slot.",
    inputSchema: { slot: z.number().int().min(0).max(40).describe("Inventory slot index (0-8 hotbar, 9-35 main, 36-39 armor, 40 offhand)."), wholeStack: z.boolean().optional().default(true) },
    annotations: ACT,
  },
  {
    name: "swap_slots",
    method: "inventory.swapSlots",
    title: "Swap two inventory slots",
    description: "Client-only. Swap the items in two inventory slots via container clicks (player inventory must be the active screen-less context).",
    inputSchema: { slotA: z.number().int().min(0).max(45), slotB: z.number().int().min(0).max(45) },
    annotations: ACT,
  },

  // ===== vision (client) =====================================================================
  {
    name: "screenshot",
    method: "vision.screenshot",
    title: "Capture screenshot",
    description:
      "Client-only. Capture the current game framebuffer as a PNG image (at the game's current resolution) so a vision-capable model can literally see what the player sees. With marks: true, mobs and players in view get numbered labels (#1, #2, ...) on the image and a legend maps each number to its entity uuid, type and distance, so you can act on \"#2\" with attack_entity or use_entity.",
    inputSchema: {
      marks: z.boolean().optional().describe("Label the mobs and players in view with numbers and list them."),
    },
    annotations: READ,
    kind: "image",
  },
  {
    name: "describe_scene",
    method: "vision.describeScene",
    title: "Describe visible scene",
    description:
      "Client-only. Produce a structured, text description of what is visible: the block/entity directly under the crosshair, a grid of raycasts across the field of view, and nearby visible entities. A cheap alternative to a screenshot for non-vision models.",
    inputSchema: {
      maxDistance: z.number().min(1).max(128).optional().default(48),
      rayColumns: z.number().int().min(1).max(33).optional().default(9),
      rayRows: z.number().int().min(1).max(33).optional().default(5),
    },
    annotations: READ,
    untrusted: true,
  },

  // ===== navigation (client, A*) =============================================================
  {
    name: "navigate_to",
    method: "nav.pathTo",
    title: "Navigate to a position",
    description:
      "Client-only. Asynchronously move the player to a target position using A* pathfinding: walks, jumps up 1 block, drops down (at most 3 blocks unless into water), swims at the surface, climbs ladders and vines, and opens wooden doors and fence gates. Unless turned off it also digs through blocks with the best hotbar tool when going around is longer (never next to water or lava, never under its own feet, never bedrock or containers), and pillars up by jumping and placing cobblestone, dirt or similar from the hotbar. Returns immediately with the path's move counts; poll navigation_status (it reports the current move) and stop_navigation to cancel.",
    inputSchema: {
      ...vec3(),
      reachRadius: z.number().min(0).max(16).optional().default(1).describe("Stop when within this many blocks of the target."),
      sprint: z.boolean().optional().default(false),
      timeoutSeconds: z.number().int().min(1).max(600).optional().default(60),
      allowDig: z.boolean().optional().default(true).describe("Break blocks in the way when that is shorter than going around."),
      allowPillar: z.boolean().optional().default(true).describe("Pillar up on throwaway blocks (cobblestone, dirt, netherrack...) from the hotbar."),
      allowSwim: z.boolean().optional().default(true).describe("Swim across deep water."),
    },
    annotations: WRITE,
  },
  {
    name: "navigation_status",
    method: "nav.status",
    title: "Navigation status",
    description:
      "Client-only. Report whether navigation is active, the target, remaining distance/steps, the current move (walk, jump, fall, swim, climb, door, dig, pillar), and whether the bot appears stuck. When it ended, `state` says why (reached, timeout, dig_failed, unsafe_dig, no_blocks, pillar_failed, step_timeout, stopped).",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "stop_navigation",
    method: "nav.stop",
    title: "Stop navigation",
    description: "Client-only. Cancel any active navigation and release movement.",
    inputSchema: {},
    annotations: STEER,
  },

  // ===== session / menus (client) ============================================================
  {
    name: "get_screen",
    method: "screen.get",
    title: "Current screen",
    description:
      "Client-only. Report where the client is: inWorld, the open screen as a coarse kind (none, pause, chat, container, death, title, multiplayer, singleplayer, disconnected, connecting, loading, other), whether the game is paused, whether join_world can run now (canJoin), and the id of the world joined last in this game run. Call it when client tools fail with no_client_player or the player stops reacting.",
    inputSchema: {},
    annotations: READ,
    untrusted: true,
  },
  {
    name: "close_screen",
    method: "screen.close",
    title: "Close the open screen",
    description:
      "Client-only, in a world. Close the open screen: leaves the pause menu, chat or a container, and respawns the player on the death screen. Fails while a world is loading and outside a world (use join_world there).",
    inputSchema: {},
    annotations: ACT,
  },
  {
    name: "list_worlds",
    method: "session.worlds",
    title: "List worlds and servers",
    description:
      "Client-only. List what join_world can join: saved singleplayer worlds (worldId sp:<folder>, name, lastPlayed in ms, joinable), newest first, and the server list entries as opaque mp: ids (the same ids session/agent memory uses; addresses and entry names are never returned). Also returns lastWorldId, the world joined last in this game run.",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "join_world",
    method: "session.join",
    title: "Join a world or server",
    description:
      "Client-only, from the menus (title, multiplayer, disconnected, ... screens). Open a singleplayer world or connect to a server by worldId from list_worlds; without worldId, rejoin the world played last in this game run (after a kick, a server restart or a lost connection). Only servers in the server list, or the one played last, can be joined. Returns immediately: poll get_screen until inWorld is true.",
    inputSchema: {
      worldId: z.string().optional().describe('World id from list_worlds or get_screen, e.g. "sp:New World" or "mp:3f2a...". Omit to rejoin the last world.'),
    },
    annotations: { ...ACT, openWorldHint: true },
  },

  // ===== ui (client, needs enableUiControl) ==================================================
  {
    name: "get_ui",
    method: "ui.widgets",
    title: "List the widgets of the open screen",
    description:
      "Client-only, needs enableUiControl. List the widgets of the open screen in focus order: id, type (button, checkbox, cycle, slider, text_field, text, other), text, active, checked (checkboxes), value (text fields) and position in GUI coordinates. Works on the pause, title, death, options, advancements, statistics and confirmation screens, container screens and screens added by other mods; the world, server, chat, link, command block and other sensitive screens are refused (ui_refused). Custom-drawn parts such as inventory slots are not widgets: use the container tools for those.",
    inputSchema: {},
    annotations: READ,
    untrusted: true,
  },
  {
    name: "click_widget",
    method: "ui.click",
    title: "Click a widget",
    description:
      "Client-only, needs enableUiControl. Left-click a widget of the open screen, by id from get_ui or by its exact label (case-insensitive, must be unique). Returns the screen after the click. Refuses disabled widgets and the Quit Game, Realms and Reset Demo World buttons. For sliders, fraction picks the position (0 = left, 1 = right).",
    inputSchema: {
      widget: z.union([z.number().int().min(0), z.string()]).describe("Widget id from get_ui, or its exact label."),
      fraction: z.number().min(0).max(1).optional().describe("Where to click across the widget, 0..1 (default 0.5); sets a slider's value."),
    },
    annotations: ACT,
    untrusted: true,
  },
  {
    name: "set_text_field",
    method: "ui.setText",
    title: "Type into a text field",
    description:
      "Client-only, needs enableUiControl. Replace the text of a text field on the open screen (by id from get_ui or by label), for example a search box or an anvil's name field. Returns the value the field accepted (fields can cut or filter text).",
    inputSchema: {
      widget: z.union([z.number().int().min(0), z.string()]).describe("Widget id from get_ui, or its exact label."),
      text: z.string().max(256),
    },
    annotations: STEER,
    untrusted: true,
  },

  // ===== supervised (needs enableSupervisedControl) ==========================================
  {
    name: "supervised_status",
    method: "supervised.status",
    title: "Supervised mode status",
    description:
      "Needs enableSupervisedControl. Report the supervised mode: which operations can run on this side right now (with the reason when one cannot), open actions that must be reconciled before anything else, the latest actions and their outcomes, the approved saves, the allowed command roots, the keys supervised input holds, and the limits (grant lifetime, longest input sample).",
    inputSchema: {},
    annotations: READ,
  },
  {
    name: "supervised_stop",
    method: "supervised.stop",
    title: "Stop supervised actions",
    description:
      "STOP for the supervised mode; always available. No grant issued before this call admits anything any more, and any supervised input is released. It does not roll back effects that were already admitted.",
    inputSchema: {},
    annotations: STEER,
  },
  {
    name: "supervised_input",
    method: "supervised.input",
    title: "One supervised input sample",
    description:
      "Client-only, needs enableSupervisedControl. Hold one movement key (forward, back, left or right) for a few ticks (1-10, 20 ticks = 1 s), then release it. One call is one approved action: a new move needs a new call. Refused while the player holds that key, a screen is open, or movement/navigation runs. Answers with outcome applied, not_applied, interrupted (STOP, the key was released, the world or dimension changed) or uncertain, plus the position before and after.",
    inputSchema: {
      direction: z.enum(["forward", "back", "left", "right"]),
      ticks: z.number().int().min(1).max(10).optional().default(4).describe("How long to hold the key, in client ticks."),
    },
    annotations: ACT,
    supervised: true,
  },
  {
    name: "supervised_read_block",
    method: "supervised.readBlock",
    title: "Supervised block readback",
    description:
      "Needs enableSupervisedControl and an integrated or dedicated server. Read one block at an exact position as one supervised action. Answers with outcome applied and the block, or not_applied with the reason (for example an unloaded chunk).",
    inputSchema: {
      x: z.number().int(),
      y: z.number().int(),
      z: z.number().int(),
      ...dimensionOpt,
    },
    annotations: READ,
    supervised: true,
  },
  {
    name: "supervised_set_block",
    method: "supervised.setBlock",
    title: "Supervised block change",
    description:
      "Needs enableSupervisedControl and an integrated or dedicated server. Replace one block at an exact position, only if the block there is `expect` right now. Block state is allowed (oak_stairs[facing=north]), block data ({...}) is not. Answers with outcome applied (read back), not_applied (precondition failed, nothing changed) or uncertain (call supervised_reconcile, which reads the block again; the change is never retried automatically).",
    inputSchema: {
      x: z.number().int(),
      y: z.number().int(),
      z: z.number().int(),
      ...dimensionOpt,
      block: z.string().max(256).describe('The new block, e.g. "minecraft:stone" or "oak_stairs[facing=north]".'),
      expect: z.string().max(128).describe('The block id that must be there now, e.g. "minecraft:air".'),
    },
    annotations: WRITE,
    supervised: true,
  },
  {
    name: "supervised_command",
    method: "supervised.command",
    title: "Supervised command",
    description:
      "Needs enableSupervisedControl and an integrated or dedicated server. Run one server command whose first word is in supervisedCommands in mcpfabric.config.json (time and weather by default); see supervised_status for the list. Command data ({...}) is refused. Answers with outcome applied or not_applied and the command output; uncertain if the server did not answer in time.",
    inputSchema: {
      command: z.string().max(256).describe('The command without or with a leading slash, e.g. "time set day".'),
    },
    annotations: { ...WRITE, openWorldHint: true },
    supervised: true,
    untrusted: true,
  },
  {
    name: "supervised_enter_world",
    method: "supervised.enterWorld",
    title: "Enter an approved save",
    description:
      "Client-only, from the menus, needs enableSupervisedControl. Open a singleplayer save listed in supervisedWorlds in mcpfabric.config.json (worldId sp:<folder>, see supervised_status). Joining runs in the background: the outcome is pending, so call supervised_reconcile once get_screen shows inWorld (or after a few seconds) before doing anything else.",
    inputSchema: {
      worldId: z.string().describe('An approved save, e.g. "sp:Test World".'),
    },
    annotations: ACT,
    supervised: true,
  },
  {
    name: "supervised_leave_world",
    method: "supervised.leaveWorld",
    title: "Save and leave the world",
    description:
      "Client-only, needs enableSupervisedControl. Save and quit the singleplayer world the player is in, like the pause menu's Save and Quit; worldId must name that world. The outcome is pending until supervised_reconcile sees the title screen; that the save reached the disk is not verified.",
    inputSchema: {
      worldId: z.string().describe("The world the player is in, as get_screen reports it (lastWorldId)."),
    },
    annotations: ACT,
    supervised: true,
  },
  {
    name: "supervised_reconcile",
    method: "supervised.reconcile",
    title: "Reconcile a supervised action",
    description:
      "Needs enableSupervisedControl. Settle a supervised action whose outcome is pending or uncertain: reads the game again (the block, the world joined or left, the finished input sample) and reports the outcome. While any action is open, no other supervised action runs. If the outcome cannot be read back (a command), pass acknowledge: true to accept that it is unknown.",
    inputSchema: {
      actionId: z.string().describe('The actionId of the open action, e.g. "a3".'),
      acknowledge: z.boolean().optional().default(false).describe("Close the action as acknowledged when the readback cannot settle it."),
    },
    annotations: STEER,
    supervised: true,
  },
  // ===== events ==============================================================================
  {
    name: "poll_events",
    method: "events.getRecent",
    title: "Poll recent game events",
    description:
      "Return recently observed game events from the in-mod ring buffer (damage taken, entity spawn/death, block break/place, chat, dimension change, etc.). Filter by type and/or pass sinceId to get only events newer than one you've already seen.",
    inputSchema: {
      limit: z.number().int().min(1).max(500).optional().default(50),
      types: z.array(z.string()).optional().describe('Event type filter, e.g. ["chat","player_damage","entity_death"].'),
      sinceId: z.number().int().min(0).optional().describe("Only return events with id greater than this."),
    },
    annotations: READ,
    untrusted: true,
  },
];

/** Opt-in Sable / Aeronautics read-only telemetry tools gated behind MECHAGENT_EXPERIMENTAL_AERO=true. */
export const EXPERIMENTAL_AERO_TOOLS: ToolDef[] = [
  {
    name: "get_aero_catalog",
    method: "experimental.aeroCatalog",
    title: "Read Sable & Aeronautics physics catalog",
    description:
      "Needs -Dmechagent.experimentalAeroTelemetry=true, MECHAGENT_EXPERIMENTAL_AERO=true, enableVision and enableRegistryRead. Read Sable 2.0.4 and Create: Aeronautics / Simulated 1.3.3 physics catalog on NeoForge 1.21.1: substep clock, dimension gravity/air density/pressure curve metadata, addon config constants, and optional per-block mass/aerodynamics properties (max 64 blockIds). Fails closed with status metadata when Sable or expected mod versions are absent.",
    inputSchema: {
      ...boundedDimensionOpt,
      blockIds: z
        .array(z.string().max(256))
        .max(64)
        .optional()
        .describe('Optional block registry IDs to inspect (max 64), e.g. ["aeronautics:sail"].'),
    },
    annotations: READ,
    untrusted: true,
  },
  {
    name: "list_aero_sublevels",
    method: "experimental.aeroSublevels",
    title: "List Sable sublevels in dimension",
    description:
      "Needs -Dmechagent.experimentalAeroTelemetry=true, MECHAGENT_EXPERIMENTAL_AERO=true and enableVision. Page live Sable ServerSubLevel entries in a dimension (pose, bounding box, world velocity, mass/inertia summary, and untrusted user/mod-authored names). Fails closed when Sable is absent or unverified.",
    inputSchema: {
      ...boundedDimensionOpt,
      offset: z.number().int().min(0).max(65535).optional().describe("Pagination offset (>= 0, default 0)."),
      limit: z.number().int().min(1).max(64).optional().describe("Maximum sublevels to return (1..64, default 32)."),
    },
    annotations: READ,
    untrusted: true,
  },
  {
    name: "inspect_aero_sublevel_state",
    method: "experimental.aeroSublevelState",
    title: "Inspect Sable sublevel physics state",
    description:
      "Needs -Dmechagent.experimentalAeroTelemetry=true, MECHAGENT_EXPERIMENTAL_AERO=true and enableVision. Read instantaneous sublevel pose, world/local center of mass, effective mass and full 3x3 inertia tensor, linear/angular velocity, logical-vs-world point velocity samples (max 16 samplePoints), active point forces, and queued force groups separately from direct impulses (which do not appear in queuedForceGroups). Never mutates physics or enables force tracking.",
    inputSchema: {
      ...boundedDimensionOpt,
      uuid: z.string().uuid().describe("SubLevel UUID from list_aero_sublevels."),
      samplePoints: z
        .array(z.object(vec3()))
        .max(16)
        .optional()
        .describe("Optional logical sublevel coordinates to evaluate world transform and point velocity (max 16)."),
    },
    annotations: READ,
    untrusted: true,
  },
  {
    name: "trace_aero_sublevel",
    method: "experimental.aeroTrace",
    title: "Read native Sable substep trace",
    description:
      'Needs -Dmechagent.experimentalAeroTelemetry=true, MECHAGENT_EXPERIMENTAL_AERO=true and enableVision. Manage a bounded read-only trace lease attached to native Sable post-substep physics events (never treats Minecraft server ticks as substeps). mode="start" requires uuid (returns a 43-char handle, 30s TTL); mode="sample" requires handle and returns up to limit substep frames after sinceSequence; mode="stop" releases handle.',
    inputSchema: {
      mode: z.enum(["start", "sample", "stop"]).describe("Trace action: start a lease for uuid, sample captured native substep frames for handle, or stop handle."),
      ...boundedDimensionOpt,
      uuid: z.string().uuid().optional().describe('SubLevel UUID (required when mode="start").'),
      handle: z.string().length(43).optional().describe('43-character trace handle returned by mode="start" (required when mode="sample" or mode="stop").'),
      sinceSequence: z
        .number()
        .int()
        .min(0)
        .max(Number.MAX_SAFE_INTEGER)
        .optional()
        .describe('Return samples with sequence strictly greater than this cursor (mode="sample", default 0).'),
      limit: z
        .number()
        .int()
        .min(1)
        .max(200)
        .optional()
        .describe('Maximum substep samples to return per call (mode="sample", 1..200, default 100).'),
    },
    annotations: READ,
    untrusted: true,
  },
];

export interface LocalToolDef {
  name: string;
  title: string;
  description: string;
  inputSchema: z.ZodRawShape;
  annotations: ToolAnnotations;
}

const finiteVec3 = () => z.array(z.number().finite()).length(3);
const finiteMat3 = () => z.array(finiteVec3()).length(3);
const finiteQuat = () =>
  z.object({
    x: z.number().finite(),
    y: z.number().finite(),
    z: z.number().finite(),
    w: z.number().finite(),
  });

const aeroMassElementSchema = z.object({
  mass: z.number().finite().nonnegative(),
  center_plot: finiteVec3(),
  inertia_at_center_plot: finiteMat3(),
});

const aeroMassPropertiesSchema = z.object({
  mass: z.number().finite().positive(),
  center_plot: finiteVec3(),
  inertia_plot: finiteMat3(),
  inverse_inertia_plot: finiteMat3(),
});

const aeroAircraftSchema = z.object({
  mass: aeroMassPropertiesSchema.optional().describe("Pre-resolved Plot-space mass properties."),
  mass_elements: z
    .array(aeroMassElementSchema)
    .min(1)
    .max(512)
    .optional()
    .describe("Plot-space elements aggregated automatically if `mass` is omitted."),
  sails: z
    .array(
      z.object({
        pos_plot: finiteVec3(),
        normal_plot: finiteVec3(),
        k_parallel: z.number().finite().optional(),
        k_0: z.number().finite().optional(),
        k_lift: z.number().finite().optional(),
        symmetric: z.boolean().optional(),
      })
    )
    .max(512)
    .optional(),
  propellers: z
    .array(
      z.object({
        pos_plot: finiteVec3(),
        block_axis_plot: finiteVec3(),
        thrust_dir_plot: finiteVec3(),
        max_thrust: z.number().finite().nonnegative(),
        inflow_factor: z.number().finite().nonnegative(),
      })
    )
    .max(128)
    .optional(),
  balloons: z
    .array(
      z.object({
        center_plot: finiteVec3(),
        lift_factor: z.number().finite(),
        capacity: z.number().finite().nonnegative(),
        second_moment_plot: finiteMat3(),
      })
    )
    .max(128)
    .optional(),
  floating_blocks: z
    .array(
      z.object({
        pos_plot: finiteVec3(),
        lift_force: z.number().finite(),
        drag_coeff: z.number().finite().nonnegative(),
        scale_with_pressure: z.boolean().optional(),
      })
    )
    .max(512)
    .optional(),
});

const aeroAtmosphereSchema = z.object({
  gravity_world: finiteVec3().optional(),
  universal_drag: z.number().finite().nonnegative().optional(),
  knots: z
    .array(
      z.object({
        altitude: z.number().finite(),
        value: z.number().finite().nonnegative(),
        slope: z.number().finite(),
      })
    )
    .min(1)
    .max(128)
    .optional(),
});

const aeroFlightStateSchema = z.object({
  pos_world: finiteVec3(),
  orient: finiteQuat().optional(),
  vel_world: finiteVec3().optional(),
  omega_world: finiteVec3().optional(),
});

const aeroControlsSchema = z.object({
  throttle: z.number().finite().min(0).max(1).optional(),
});

/** Opt-in local Rust aero physics solver & 6-DoF simulator tools gated behind MECHAGENT_EXPERIMENTAL_AERO=true. */
export const EXPERIMENTAL_AERO_SOLVER_TOOLS: LocalToolDef[] = [
  {
    name: "aero_evaluate_static",
    title: "Evaluate Sable static aerodynamic balance",
    description:
      "Needs MECHAGENT_EXPERIMENTAL_AERO=true. Clean-room static force/torque evaluation matching Sable physics (including universal_drag steady-state balance), returning net world force, net plot torque, and per-subsystem impulse breakdown.",
    inputSchema: {
      aircraft: aeroAircraftSchema,
      atmosphere: aeroAtmosphereSchema.optional(),
      state: aeroFlightStateSchema,
      inputs: aeroControlsSchema.optional(),
      dt: z.number().finite().positive().max(1).optional().describe("Substep seconds (default 0.025)."),
    },
    annotations: READ,
  },
  {
    name: "aero_solve_trim",
    title: "Solve Sable hover or cruise trim",
    description:
      'Needs MECHAGENT_EXPERIMENTAL_AERO=true. Solve hover throttle or level-cruise pitch/throttle trim and longitudinal static pitch stability derivative d(tau_x)/d(pitch).',
    inputSchema: {
      mode: z.enum(["hover", "cruise"]),
      aircraft: aeroAircraftSchema,
      atmosphere: aeroAtmosphereSchema.optional(),
      altitude: z.number().finite(),
      orient: finiteQuat().optional().describe('Plot->World orientation for mode="hover".'),
      forward_speed: z.number().finite().nonnegative().optional().describe('Target forward speed along -Z in m/s for mode="cruise".'),
    },
    annotations: READ,
  },
  {
    name: "aero_simulate",
    title: "Run offline 6-DoF Sable flight simulation",
    description:
      "Needs MECHAGENT_EXPERIMENTAL_AERO=true. Run clean-room 40 Hz 6-DoF rigid-body simulation with implicit midpoint gyroscopic integration, Hermite pressure splines, and Sable sail/propeller/balloon/floating-block models (capped at 4000 substeps).",
    inputSchema: {
      aircraft: aeroAircraftSchema,
      atmosphere: aeroAtmosphereSchema.optional(),
      initial_state: aeroFlightStateSchema.optional(),
      inputs: aeroControlsSchema.optional(),
      sim_config: z
        .object({
          substeps_per_tick: z.number().int().min(1).max(10).optional(),
          ticks: z.number().int().min(1).max(2000).optional(),
          max_substeps: z.number().int().min(1).max(4000).optional(),
          sample_stride: z.number().int().min(1).max(4000).optional(),
        })
        .optional(),
    },
    annotations: READ,
  },
  {
    name: "aero_optimize_layout",
    title: "Optimize Sable aircraft layout and trim",
    description:
      "Needs MECHAGENT_EXPERIMENTAL_AERO=true. Evaluate up to 256 wing/tail/propeller/balloon candidates against trim, longitudinal static stability, added mass, and 1s perturbation checks, returning ranked explainable candidates and uncertainty notes.",
    inputSchema: {
      objective: z.enum(["hover_min_throttle", "cruise_min_throttle", "cruise_max_stability_margin"]),
      design_space: z.object({
        hull_elements: z.array(aeroMassElementSchema).min(1).max(512),
        altitude: z.number().finite().optional(),
        forward_speed: z.number().finite().nonnegative().optional(),
        wing_sail_counts: z.array(z.number().int().min(0).max(64)).max(16).optional(),
        wing_z_offsets: z.array(z.number().finite()).max(16).optional(),
        tail_sail_counts: z.array(z.number().int().min(0).max(64)).max(16).optional(),
        tail_z_arms: z.array(z.number().finite().nonnegative()).max(16).optional(),
        propeller_max_thrusts: z.array(z.number().finite().positive()).max(16).optional(),
        balloon_lift_factors: z.array(z.number().finite().nonnegative()).max(16).optional(),
        sail_unit_mass: z.number().finite().nonnegative().optional(),
        propeller_unit_mass: z.number().finite().nonnegative().optional(),
        balloon_mass_per_lift: z.number().finite().nonnegative().optional(),
        top_k: z.number().int().min(1).max(5).optional(),
      }),
      constraints: z
        .object({
          min_stability_margin: z.number().finite().nonnegative().optional(),
          max_pitch_deg: z.number().finite().positive().max(30).optional(),
          max_throttle: z.number().finite().min(0).max(1).optional(),
          max_added_mass: z.number().finite().nonnegative().optional(),
        })
        .optional(),
      atmosphere: aeroAtmosphereSchema.optional(),
    },
    annotations: READ,
  },
];

/** Triple-gated flight sandbox test primitives gated behind MECHAGENT_EXPERIMENTAL_AERO_TEST=true + ADMIN + WorkAreaPolicy. */
export const EXPERIMENTAL_AERO_TEST_TOOLS: ToolDef[] = [
  {
    name: "aero_test_assemble",
    method: "experimental.aeroTestAssemble",
    title: "Assemble bounded Sable test sublevel",
    description:
      "Needs -Dmechagent.experimentalAeroTestPrimitives=true, MECHAGENT_EXPERIMENTAL_AERO_TEST=true, accessMode=ADMIN with allowAdmin=true, unpaused AI, and WorkAreaPolicy area bounds. Assemble non-air blocks in [min..max] (max 512 volume) inside areaId into a physics sublevel.",
    inputSchema: {
      areaId: z.string().min(1).max(128).describe("Authorized WorkAreaPolicy areaId."),
      ...boundedDimensionOpt,
      minX: z.number().int(),
      minY: z.number().int(),
      minZ: z.number().int(),
      maxX: z.number().int(),
      maxY: z.number().int(),
      maxZ: z.number().int(),
    },
    annotations: WRITE,
  },
  {
    name: "aero_test_freeze",
    method: "experimental.aeroTestFreeze",
    title: "Teleport and zero-velocity freeze a test sublevel",
    description:
      "Needs -Dmechagent.experimentalAeroTestPrimitives=true, MECHAGENT_EXPERIMENTAL_AERO_TEST=true, accessMode=ADMIN with allowAdmin=true, and WorkAreaPolicy area bounds. Teleport sublevel inside areaId and cancel linear/angular velocity, returning residuals.",
    inputSchema: {
      areaId: z.string().min(1).max(128).describe("Authorized WorkAreaPolicy areaId."),
      ...boundedDimensionOpt,
      uuid: z.string().uuid().describe("Target SubLevel UUID."),
      x: z.number().finite().optional(),
      y: z.number().finite().optional(),
      z: z.number().finite().optional(),
      yaw: z.number().finite().optional().describe("Degrees."),
      pitch: z.number().finite().optional().describe("Degrees."),
      roll: z.number().finite().optional().describe("Degrees."),
    },
    annotations: ACT,
  },
  {
    name: "aero_test_impulse",
    method: "experimental.aeroTestImpulse",
    title: "Apply bounded test impulse to a sublevel",
    description:
      "Needs -Dmechagent.experimentalAeroTestPrimitives=true, MECHAGENT_EXPERIMENTAL_AERO_TEST=true, accessMode=ADMIN with allowAdmin=true, and WorkAreaPolicy area bounds. Apply plot or world impulse (max norm 500) to sublevel inside areaId and return before/after/delta velocities.",
    inputSchema: {
      areaId: z.string().min(1).max(128).describe("Authorized WorkAreaPolicy areaId."),
      ...boundedDimensionOpt,
      uuid: z.string().uuid().describe("Target SubLevel UUID."),
      space: z.enum(["plot", "world"]).optional().describe('Coordinate space for impulse vectors (default "plot").'),
      linear: finiteVec3().optional().describe("Linear impulse [x, y, z]."),
      angular: finiteVec3().optional().describe("Angular impulse [x, y, z]."),
      wake: z.boolean().optional(),
    },
    annotations: ACT,
  },
  {
    name: "aero_test_control",
    method: "experimental.aeroTestControl",
    title: "Inspect or actuate Aeronautics/Create devices in a test sublevel",
    description:
      "Needs -Dmechagent.experimentalAeroTestPrimitives=true, MECHAGENT_EXPERIMENTAL_AERO_TEST=true, accessMode=ADMIN with allowAdmin=true, unpaused AI, and WorkAreaPolicy area bounds. List controllable devices or actuate hot-air burner, steam vent, creative motor RPM, or lever state inside a test sublevel plot.",
    inputSchema: {
      areaId: z.string().min(1).max(128).describe("Authorized WorkAreaPolicy areaId."),
      ...boundedDimensionOpt,
      uuid: z.string().uuid().describe("Target SubLevel UUID."),
      action: z.enum(["list_devices", "set_burner", "set_motor_rpm", "set_lever"]),
      plotPos: z.array(z.number().int()).length(3).optional().describe("Target device block coordinates in SubLevel plot [x, y, z]."),
      signalStrength: z.number().int().min(0).max(15).optional().describe("Burner/vent signal strength (0..15) for set_burner."),
      targetVolume: z.number().int().min(0).max(5000).optional().describe("Burner/vent target gas volume (0..5000) for set_burner."),
      rpm: z.number().int().min(-256).max(256).optional().describe("Creative motor RPM (-256..256) for set_motor_rpm."),
      powered: z.boolean().optional().describe("Lever powered state for set_lever."),
    },
    annotations: ACT,
  },
  {
    name: "aero_test_remove",
    method: "experimental.aeroTestRemove",
    title: "Remove a test sublevel cleanly",
    description:
      "Needs -Dmechagent.experimentalAeroTestPrimitives=true, MECHAGENT_EXPERIMENTAL_AERO_TEST=true, accessMode=ADMIN with allowAdmin=true, and WorkAreaPolicy area bounds. Remove a sublevel whose pose lies inside areaId.",
    inputSchema: {
      areaId: z.string().min(1).max(128).describe("Authorized WorkAreaPolicy areaId."),
      ...boundedDimensionOpt,
      uuid: z.string().uuid().describe("Target SubLevel UUID to remove."),
    },
    annotations: WRITE,
  },
];
