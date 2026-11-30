# Factory Planner v0

## Decision

**Go for opt-in, read-only, evidence-constrained candidate planning. No-Go for verified plant sizing, automatic construction, or default catalogue exposure.** A planner result can be checked stage by stage. It has no execution authority.

## Contract and implementation

The plan payload follows [mechagent:factory_plan/v0](factory-planner-v0.schema.json). The RPC/MCP wrapper supplies the opaque plan ID, Epoch, runtime contracts, job status, wall/CPU timing and bytes. `create_factory_plan` accepts `start`, `read` and `cancel` modes. Java requires B/C and `-Dmechagent.experimentalFactoryPlanner=true`; MCP also requires B/C and `MECHAGENT_EXPERIMENTAL_FACTORY_PLANNER=true`. D, E and F1 are independent.

The server validates target, quantity and requested interval, route and ingredient selections, opening inventory, category preferences, optional SU constraint and candidate region. An explicit region stays a planning constraint. The planner worker consumes only the current immutable `ProductionGraph`, `ProcessRecipe`, and copied request. It reuses `MaterialPlanner` and `ProbabilityAnalysis`. The output separates decoded facts, audited machine categories, theory, and checks that need runtime evidence. No world object, recipe manager, mutable registry, or Capability handler goes to the worker. Physical validation remains in the existing explicit-position and logistics tools.

A capture has up to four alternate producers, 96 dependency edges, 24 rendered stages per candidate and 96 logical transport edges per candidate. A cooperative two-second deadline limits graph and BOM work. The serializer stops at the 512 KiB response budget; quotas reserve up to 2 MiB per task across four global tasks and two per owner. A worker runs one task at a time with a bounded queue. Plan leases expire after 120 seconds and are bound to owner and Epoch. Metadata queries use the existing service authorization; a plan has no broader vision or build access. Use candidate offsets and the existing graph frontier to inspect further sections. Partial indexes, graph cutoffs, unsupported decoders and missing capacity stay visible.

Material accounting aggregates selected deterministic shared demands before batch rounding. Explicit `@external` supplies are available to break an input cycle, and declared opening stock can cover external requirements. Reported immediate stage quantities are recipe-local. Opening intermediate-stock allocation across alternate routes and co-product/remainder reuse remain unimplemented. Sequenced production preserves native ordered recipe steps, loop counts, declared terminal result distributions and unknown conditions. The probability model is conditional on independent attempts and supplies no finite success guarantee for an 80% outcome.

The logistics graph makes ingredient buffers or selected upstream recipes feed candidate stations. Station outputs feed logical resource buffers. Edges preserve alternatives, quantities and direction. A geometric route, component admission, throughput and a runnable layout all require additional evidence.

## Mechanomania cases

The full-pack verifier reads live RecipeManager data through MCP. Its target is the exact isolated Minecraft 1.21.1, NeoForge 21.1.248, Create 6.0.10 and Mechanomania 1.1.13.1 profile with 17,324 indexed recipes.

**Brass, 100/minute.** Live producers include the native mixing recipe and the compacting and decompacting conversions. The chosen native `create:mixing/brass_ingot` declares one copper ingot plus one zinc ingot and two brass ingots, at `HEATED`. The candidate assumes externally supplied copper and zinc, so the per-minute bill is 50 of each for 50 declared batches. It proposes a Mixer, Basin, required heat source, rotation above Create's configured minimum, and input/output buffers. The request includes an illustrative 1,024 SU budget and a test area. No verified effective cycle or bus throughput supports a machine count or acceptance of this budget. For a single parallel machine type, the conditional sizing relation is `ceil(50 × effective_cycle_seconds / 60)` before allowing for downtime and logistics.

**Precision mechanism, 1/minute and route comparison.** The actual sequence uses five loops and three ordered Deployer jobs. Each attempt consumes one golden sheet and five small cogwheels, five large cogwheels and five iron nuggets under the decoded rules. The weighted pool gives an 80% target outcome and eight other outputs, including recovered feed candidates. The independent-trials conditional expectation is 1.25 attempts per desired item, 1.25 golden sheets and 6.25 each of the other three consumables before recycling. This is an expectation over attempts, with no guaranteed delivery in a minute. The workpiece marker, sequencing handoffs and measured cycle stay verification conditions rather than inferred machine capacity.

The alternate native dismantling route yields nine mechanisms from one compacted block. Closing that input through the active compression recipe leaves an unresolved cycle. For ten requested items, explicit external acquisition needs two blocks; one declared opening block leaves one block to acquire externally. The output distinguishes the first-batch seed from the full interval bill. Cyclic conversion is not a new source of mechanisms.

The [brass 100/minute plan](examples/v1.1f-brass-100-per-minute.json) and [precision mechanism plan](examples/v1.1f-precision-mechanism.json) contain the actual Mechanomania payloads, extracted with the job envelopes omitted. Both validate against the bundled schema. Epochs are historical.

## Plan-to-world verification

A dedicated test uses the same recipe in the Planner, then separately samples an explicitly named Mixer through `evaluate_production_route`. The device and Basin structure were present, its running drive was −64 actual and theoretical RPM without overload, and the Kindled burner satisfied `HEATED`. After the observed run the Basin was empty, giving a confirmed input blocker for the next batch. The downstream trace showed direct events on all four selected item boundaries. The shared Barrel received four ingots in that production window. Sustained 100/minute, stage-to-stage batch identity, machine count, continuous heat and sustainable buffer capacity remain unknown.

The full-pack run completed 21 plan jobs. Client round-trip P50/P95/P99 was 45.10/47.27/47.27 ms, including polling. The worker wall-time P50/P95/P99 was 1.50/4.94/13.57 ms. The Windows thread CPU clock was quantized at about 15.625 ms, including zero readings for short jobs. The named plans serialized from 27,775 to 65,536 bytes. These are serialized sizes and quota estimates rather than heap attribution. See F1 for native Tick and read latency measurements.

## Verification and reproduction

Implementation `08140dd551a0d1df09ef53106296e0e5106a50ca` on `v1.1f-logistics-planner`. NeoForge candidate SHA-256 `7413a89b836ec8a0925ef6b0851940503aa2aeaa7ba743a2392963de9800c088`. The candidate passes Java 159/159 for each loader, both loader builds, TypeScript and 134/134 MCP. A no-Create server still generated vanilla iron candidates and returned no indexed brass producer. A standalone shared model test checks a closed lease's ownership, revocation cleanup, quota and conditional arithmetic.

The dedicated server also retired a live Planner job after credential revocation and passed an independent live reload test. A stale Epoch rejected the read, while the new Epoch could not reopen the old plan ID. These tests used the same candidate JAR.

Run `node scripts/v11b-recipes/verify-fullpack-candidate.mjs --planner` for the active pack plans. Run `node scripts/v11b-recipes/verify-runtime.mjs --closure --short --soak` for the dedicated live comparison. Build from the repository root as described in the [F1 report](v1.1f-logistics-closure-report.md). The acceptance scripts capture inputs, epoch, job polling, provider index and raw response. Testing uses only disposable game directories. Existing untracked research, knowledge and RC1 scripts were preserved.

| Full-pack evidence under `integration-test/v11f-client/runs/20261118111715-a41f7c/` | SHA-256 |
| --- | --- |
| `planner-mcp.json` | `674452ac3346f514b8cfb743808a569af0b00b6019dbfa301b16e221e7d7e79f` |
| `mcp.json` | `2dfeeb3f197046d3b888632426167946c60bb43fba575c317316ec5a374e7267` |
| `manifest.json` | `16c994453f0cd493c85b39bba13319b1073873b5f444bd545024751223a9b77c` |
| `feasibility.json` | `e6af469850f020e9749cb3b91bb37600970d4d3fbe064552a0b8698df6089174` |
