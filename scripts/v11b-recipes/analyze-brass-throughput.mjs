import assert from 'node:assert/strict';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';

const directory = process.argv[2];
assert.ok(directory && process.argv.length === 3, 'Usage: node analyze-brass-throughput.mjs <run-directory>');
const read = name => readFile(path.join(directory, name), 'utf8');
const config = JSON.parse(await read('throughput-config.json'));
const rows = (await read('throughput-mcp.jsonl')).trimEnd().split('\n').map(line => JSON.parse(line));
const boundaries = rows.filter(row => row.type === 'boundary');
assert.deepEqual(boundaries.map(row => row.index), [-1, ...Array.from({ length: config.windows + 1 }, (_, i) => i)]);
assert.ok(!rows.some(row => row.error), 'Run has an MCP error');

const executionTool = 'evaluate_execution_chain';
const traceTool = 'trace_material_provenance';
const brass = 'create:brass_ingot';
const execution = rows.filter(row => row.tool === executionTool && row.args.mode === 'sample' && row.result.evidence);
const logistics = rows.filter(row => row.tool === traceTool && row.args.mode === 'read' && row.result.evidence);

function stats(samples) {
	const sorted = [...samples].sort((a, b) => a - b);
	const count = sorted.length;
	if (!count) return { count };
	const percentile = p => sorted[Math.ceil(p * count) - 1];
	return { count, min: sorted[0], p50: percentile(.5), p95: percentile(.95), p99: percentile(.99), max: sorted.at(-1) };
}

function uniqueEvents(samples, select, key) {
	const merged = new Map();
	for (const row of samples) {
		for (const event of select(row.result.evidence)) {
			const identity = key(event);
			const lease = row.args.handle;
			if (!merged.has(identity)) merged.set(identity, { event, leases: new Set() });
			const entry = merged.get(identity);
			assert.ok(!entry.leases.has(lease), 'A physical event collides within one lease or was paged twice');
			entry.leases.add(lease);
		}
	}
	return [...merged.values()].map(entry => entry.event).sort((a, b) => a.tick - b.tick);
}

const executionEvents = uniqueEvents(execution, evidence => evidence.events, e =>
	JSON.stringify([e.tick, e.stage, e.sourcePosition, e.destinationPosition, e.recipeId, e.stacks]));
const transfers = uniqueEvents(logistics, evidence => evidence.page.events, e =>
	JSON.stringify([e.tick, e.kind, e.source, e.target, e.outcome, e.offered, e.committed, e.adapterSource]));
const completed = executionEvents.filter(event => event.stage === 'output_produced');
const tracedProduction = transfers.filter(event => event.kind === 'produced' && event.source === 0);
const completedTicks = new Set(completed.map(event => event.tick));
assert.equal(completedTicks.size, completed.length, 'Expected one Mixer and at most one completed batch per Tick');
for (const batch of completed) {
	assert.deepEqual(batch.stacks, [{ item: brass, count: 2 }]);
}

// An advancing native timer projects the exact Tick of the observed successful apply.
// Keep the largest directly sampled countdown for each matching batch.
const countdowns = new Map();
for (const { result: { evidence } } of execution) {
	const remaining = evidence.clock?.remainingProcessTicks;
	if (evidence.processing !== 'confirmed_active_recipe_at_processing_phase' || !(remaining > 0)) continue;
	const completion = evidence.tick + remaining;
	if (completedTicks.has(completion)) countdowns.set(completion, Math.max(countdowns.get(completion) ?? 0, remaining));
}

function amount(inventory, item, slots = () => true) {
	const view = inventory.capabilities?.items;
	assert.equal(view?.status, 'available');
	assert.equal(view.truncated, false);
	return view.contents.filter(stack => stack.id === item && slots(stack.slot)).reduce((sum, stack) => sum + stack.count, 0);
}

function snapshot(boundary) {
	const inventory = boundary.inventories;
	const stock = {};
	for (const [name, item] of [['copper', 'minecraft:copper_ingot'], ['zinc', 'create:zinc_ingot']]) {
		stock[name] = {
			supply: amount(inventory[name + 'Stock'], item),
			hopper: amount(inventory[name + 'Feed'], item),
			basin: amount(inventory.basin, item, slot => slot < 9),
		};
	}
	const output = Object.fromEntries(config.outputPath.slice(1).map((name, i) =>
		[name, boundary.stocks[String(i + 1)].finalStock]));
	output.basinSlots = amount(inventory.basin, brass, slot => slot >= 9);
	assert.equal(inventory.basin.capabilities.items.slots, 18, 'Expected a combined nine-input/nine-output Basin view');
	return { ...stock, brass: output, tick: boundary.sampleTick, terminalInventory: amount(inventory.terminal, brass),
		inventoryTicks: Object.fromEntries(Object.entries(inventory).map(([name, value]) => [name, value.gameTime])) };
}

function window(before, after) {
	const start = snapshot(before);
	const end = snapshot(after);
	const contains = tick => tick > start.tick && tick <= end.tick;
	const batches = completed.filter(event => contains(event.tick));
	const localExecution = execution.filter(row => contains(row.result.evidence.tick));
	const localLogistics = logistics.filter(row => contains(row.result.evidence.sampleTick));
	const localTransfers = transfers.filter(event => contains(event.tick) && event.kind === 'transfer');
	const production = batches.length * 2;
	const traceBatches = tracedProduction.filter(e => contains(e.tick));
	const brassDelta = Object.fromEntries(Object.keys(start.brass).map(key => [key, end.brass[key] - start.brass[key]]));
	const legs = config.outputPath.slice(1).map((destination, n) => {
		const events = localTransfers.filter(event => event.source === n && event.target === n + 1);
		return { from: config.outputPath[n], to: destination,
			committed: events.reduce((sum, e) => sum + e.committed, 0),
			partial: events.filter(e => e.outcome === 'partial').length,
			rejected: events.filter(e => e.outcome === 'rejected').length };
	});
	const receipt = legs.at(-1).committed;
	const elapsedMs = after.nativeTick.wallMs - before.nativeTick.wallMs;
	assert.ok(Number.isFinite(elapsedMs), 'Native tick timing did not return');
	const normalize = count => count * 60000 / elapsedMs;
	const network = rows.filter(row => row.tool === 'get_create_network_summary' && contains(row.result.gameTime))
		.map(row => row.result);
	const localMcp = rows.filter(row => row.tool && row.receivedMs > before.recordedMs && row.receivedMs <= after.recordedMs);
	const ticks = [...new Set(localExecution.map(row => row.result.evidence.tick))].sort((a, b) => a - b);
	const intervals = completed.flatMap((event, i) =>
		i && contains(event.tick) ? [event.tick - completed[i - 1].tick] : []);
	const blocking = localExecution.map(row => row.result.evidence);
	const supply = {};
	for (const name of ['copper', 'zinc']) {
		const delta = Object.fromEntries(Object.keys(start[name]).map(key => [key, end[name][key] - start[name][key]]));
		const consumed = -Object.values(delta).reduce((sum, n) => sum + n, 0);
		supply[name] = { delta, drawn: -delta.supply, fedToBasin: -delta.supply - delta.hopper,
			consumed, conservationResidual: consumed - batches.length };
	}
	return {
		window: after.index, wallSeconds: elapsedMs / 1000, gameTicks: end.tick - start.tick,
		start, end, batches: batches.length, production, receipt, brassDelta, legs, supply,
		conservation: { receiptMinusTerminalGain: receipt - brassDelta.terminal,
			receiptMinusIndependentTerminalGain: receipt - (end.terminalInventory - start.terminalInventory),
			executionMinusTracedProduction: production - traceBatches.reduce((sum, event) => sum + event.committed, 0),
			batchTicksAgree: JSON.stringify(batches.map(e => e.tick)) === JSON.stringify(traceBatches.map(e => e.tick)),
			productionMinusAllVisibleGain: production - Object.values(brassDelta).reduce((sum, n) => sum + n, 0) },
		ratePerMinute: { batches: normalize(batches.length), produced: normalize(production), receipt: normalize(receipt),
			copperFedToBasin: normalize(supply.copper.fedToBasin), zincFedToBasin: normalize(supply.zinc.fedToBasin) },
		tps: (after.nativeTick.gameTick - before.nativeTick.gameTick) * 1000 / elapsedMs,
		msptRolling100Ticks: after.nativeTick,
		clock: { intervals: stats(intervals), sampledCountdownTicks: stats(batches.map(e => countdowns.get(e.tick)).filter(n => n)),
			executionSamples: localExecution.length, exactRecipeSelected: blocking.filter(e => e.clock?.selectedRecipeMatches).length,
			advancing: blocking.filter(e => e.progression === 'advanced').length, uniqueSampleTicks: ticks.length,
			maxSampleGapTicks: Math.max(...[...ticks, end.tick].map((tick, i) => tick - (i ? ticks[i - 1] : start.tick))) },
		blocking: { input: blocking.filter(e => e.inputs.outcome === 'blocked').length,
			internalOutput: blocking.filter(e => e.internalOutput.some(o => o.outcome === 'blocked')).length,
			outputPath: blocking.filter(e => e.outputPath.status === 'blocked').length,
			preconditions: blocking.filter(e => e.preconditions.some(o => o.outcome === 'blocked')).length,
			heat: [...new Set(blocking.map(e => e.preconditions.find(o => o.condition === 'heat')?.outcome))],
			power: [...new Set(blocking.map(e => e.preconditions.find(o => o.condition === 'power')?.outcome))] },
		power: { networkSamples: network.length, status: [...new Set(network.map(e => e.status))],
			capacitySU: stats(network.map(e => e.capacitySU)), stressSU: stats(network.map(e => e.stressSU)),
			remainingSU: stats(network.map(e => e.remainingSU)), rpm: stats(network.map(e => e.anchor?.rpm)),
			theoreticalRpm: stats(network.map(e => e.anchor?.theoreticalRpm)), overloads: network.filter(e => e.anchor?.overstressed).length },
		events: { executionLostMax: Math.max(0, ...localExecution.map(row => row.result.evidence.lostEvents)),
			logisticsMissing: localLogistics.reduce((sum, row) => sum + row.result.evidence.page.coverage.missingEvents, 0),
			logisticsGapMax: Math.max(0, ...localLogistics.map(row => row.result.evidence.metrics.eventGaps)) },
		mcpLatencyMs: { all: stats(localMcp.map(row => row.ms)),
			execution: stats(localExecution.map(row => row.ms)), logistics: stats(localLogistics.map(row => row.ms)) },
	};
}

const windows = boundaries.slice(2).map((after, i) => window(boundaries[i + 1], after));
const total = windows.reduce((sum, row) => ({
	batches: sum.batches + row.batches, production: sum.production + row.production,
	receipt: sum.receipt + row.receipt, wallSeconds: sum.wallSeconds + row.wallSeconds,
}), { batches: 0, production: 0, receipt: 0, wallSeconds: 0 });
const analysis = {
	config, initial: snapshot(boundaries[0]), windows, total,
	leaseRotations: rows.filter(row => row.type === 'rotation').length,
	coveredWorldSessions: {
		execution: new Set(execution.map(row => row.result.evidence.worldSession)).size,
		logistics: new Set(logistics.map(row => row.result.evidence.worldSession)).size,
	},
	allWindowsReachedTarget: windows.every(row => row.ratePerMinute.receipt >= config.targetPerMinute),
};
await writeFile(path.join(directory, 'throughput-analysis.json'), JSON.stringify(analysis, null, 2) + '\n');
console.log(JSON.stringify({ total, leaseRotations: analysis.leaseRotations, allWindowsReachedTarget: analysis.allWindowsReachedTarget }));
