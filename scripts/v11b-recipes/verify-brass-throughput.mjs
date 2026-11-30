import assert from 'node:assert/strict';
import { open, readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { connect } from './verify-feasibility.mjs';

const recipeId = 'create:mixing/brass_ingot';
const copper = 'minecraft:copper_ingot';
const zinc = 'create:zinc_ingot';
const brass = 'create:brass_ingot';
const point = (x, y, z = 0) => ({ x, y, z });
const layout = {
	mixer: point(50, 99), cog: point(49, 99), motor: point(49, 98),
	basin: point(50, 97), burner: point(50, 96), depot: point(51, 96),
	sideChute: point(51, 95), downChute: point(52, 94), terminal: point(52, 93),
	copperFeed: point(50, 97, -1), zincFeed: point(50, 97, 1),
	copperStock: point(50, 98, -1), zincStock: point(50, 98, 1),
};
const outputPath = ['basin', 'depot', 'sideChute', 'downChute', 'terminal'];
const stacks = item => Array.from({ length: 8 }, (_, i) =>
	`{Slot:${i}b,id:"${item}",count:64}`).join(',');
const block = (name, state) => {
	const { x, y, z } = layout[name];
	return `setblock ${x} ${y} ${z} ${state}`;
};
const setup = [
	'forceload add 48 -1 63 15',
	block('terminal', 'minecraft:barrel'),
	block('downChute', 'create:chute[facing=down]'),
	block('sideChute', 'create:chute[facing=west]'),
	block('depot', 'create:depot'),
	block('basin', 'create:basin'),
	block('burner', 'create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:12000}'),
	block('mixer', 'create:mechanical_mixer'),
	block('cog', 'create:cogwheel[axis=y]'),
	block('copperFeed', 'minecraft:hopper[facing=south]'),
	block('zincFeed', 'minecraft:hopper[facing=north]'),
	block('copperStock', `minecraft:barrel{Items:[${stacks(copper)}]}`),
	block('zincStock', `minecraft:barrel{Items:[${stacks(zinc)}]}`),
];
const powerOn = block('motor', 'create:creative_motor[facing=up]{ScrollValue:64}');
const configDetails = {
	layout, outputPath, setup, powerOn, targetPerMinute: 100,
	warmupMs: 25000, windowMs: 60000, windows: 5, executionPollMs: 80,
	logisticsPollMs: 850, networkPollMs: 5000, rotateMs: 22000,
};

export async function checkBrassThroughput({ config, token, epoch, results, child, tickSample }) {
	const planned = JSON.parse(await readFile('docs/research/examples/v1.1f-brass-100-per-minute.json', 'utf8'));
	assert.deepEqual(planned.target, { resource: 'item:' + brass, quantity: 100, per: 'minute', seconds: 60 });
	const client = await connect(config, token, true, true, true);
	const log = await open(path.join(results, 'throughput-mcp.jsonl'), 'wx');
	const record = value => log.appendFile(JSON.stringify(value) + '\n');
	const now = () => performance.now();
	const writes = (...commands) => child.stdin.write(commands.join('\n') + '\n');
	const exec = (mode, args) => call('evaluate_execution_chain', { mode, epoch, ...args });
	const trace = (mode, args) => call('trace_material_provenance', { mode, epoch, ...args });

	async function call(tool, args) {
		const sentMs = now();
		const response = await client.callTool({ name: tool, arguments: args });
		const receivedMs = now();
		const value = response.structuredContent ?? response;
		await record({ tool, args, sentMs, receivedMs, ms: receivedMs - sentMs,
			result: value, ...(response.isError ? { error: true } : {}) });
		assert.ok(!response.isError, JSON.stringify(response));
		return value;
	}

	async function withBudget(request) {
		for (let attempt = 0; attempt < 10; attempt++) {
			const value = await request();
			if (value.status !== 'budget_exhausted') return value;
			await wait(60);
		}
		throw new Error('Observation budget did not reopen');
	}

	let watches;
	async function startWatches() {
		const execution = await withBudget(() => exec('start', {
			recipeId, position: layout.mixer, receiver: layout.depot,
		}));
		assert.equal(execution.status, 'watching');
		const logistics = await withBudget(() => trace('start', {
			itemId: brass, positions: outputPath.map(name => layout[name]),
		}));
		assert.equal(logistics.status, 'watching');
		return { execution: execution.handle, logistics: logistics.handle, startedMs: now(),
			executionAfter: 0, logisticsAfter: 0 };
	}

	async function readExecution(active) {
		let evidence;
		do {
			const value = await withBudget(() => exec('sample', {
				handle: active.execution, eventAfter: active.executionAfter,
			}));
			assert.equal(value.status, 'sampled');
			evidence = value.evidence;
			const last = evidence.events.at(-1)?.sequence ?? active.executionAfter;
			assert.ok(last > active.executionAfter || last === evidence.latestEventSequence);
			active.executionAfter = last;
		} while (active.executionAfter < evidence.latestEventSequence);
		return evidence;
	}

	async function readLogistics(active) {
		let evidence;
		let fence;
		do {
			const value = await withBudget(() => trace('read', {
				handle: active.logistics, after: active.logisticsAfter, limit: 32,
				...(fence === undefined ? {} : { untilSequence: fence }),
			}));
			assert.equal(value.status, 'sampled');
			evidence = value.evidence;
			fence = evidence.page.untilSequence;
			active.logisticsAfter = evidence.page.nextAfter ?? fence;
		} while (evidence.page.nextAfter !== undefined);
		return evidence;
	}

	async function cancel(active) {
		await exec('cancel', { handle: active.execution });
		await trace('cancel', { handle: active.logistics });
	}

	const inspect = name => call('inspect_block_entity', layout[name]);
	const network = () => call('get_create_network_summary', layout.mixer);
	async function boundary(index, scheduledMs) {
		const names = ['copperStock', 'zincStock', 'copperFeed', 'zincFeed', 'basin', 'terminal'];
		const [output, power, nativeTick, ...rows] = await Promise.all([
			readLogistics(watches), network(), tickSample('brass_boundary_' + index),
			...names.map(inspect),
		]);
		const data = {
			type: 'boundary', index, scheduledMs, recordedMs: now(),
			sampleTick: output.sampleTick, stocks: output.balances,
			inventories: Object.fromEntries(names.map((name, i) => [name, rows[i]])),
			power, nativeTick,
		};
		await record(data);
		console.log(JSON.stringify({ brassBoundary: index, tick: output.sampleTick,
			terminal: output.balances['4'].finalStock }));
		return data;
	}

	try {
		await writeFile(path.join(results, 'throughput-config.json'), JSON.stringify(configDetails, null, 2));
		const recipe = await call('inspect_process_recipe', { epoch, recipeId });
		assert.equal(recipe.recipe.conditions.heat, 'HEATED');
		assert.deepEqual(recipe.recipe.inputs.map(i => [i.alternatives, i.amount]), [
			[['item:' + copper], 1], [['item:' + zinc], 1],
		]);
		assert.ok(recipe.recipe.outputs.some(o => o.resource === 'item:' + brass && o.amount === 2 && o.probability === 1));
		writes(...setup);
		await wait(1600);
		for (const name of Object.keys(layout).filter(name => name !== 'motor')) {
			assert.equal((await inspect(name)).status, 'available', name);
		}
		watches = await startWatches();
		const preflight = await boundary(-1, now());
		assert.equal(preflight.stocks['4'].finalStock, 0, 'terminal must start without preloaded products');
		writes(powerOn);
		const poweredMs = now();
		await record({ type: 'power_on', poweredMs });
		const firstBoundary = poweredMs + configDetails.warmupMs;
		let nextExecution = poweredMs;
		let nextLogistics = poweredMs;
		let nextNetwork = poweredMs + 2000;
		for (let index = 0; index <= configDetails.windows;) {
			const schedule = firstBoundary + index * configDetails.windowMs;
			if (now() >= schedule) {
				await boundary(index++, schedule);
				continue;
			}
			if (now() - watches.startedMs >= configDetails.rotateMs) {
				const replacement = await startWatches();
				await readExecution(watches);
				await readLogistics(watches);
				await record({ type: 'rotation', previous: watches.startedMs, next: replacement.startedMs });
				await cancel(watches);
				watches = replacement;
			}
			if (now() >= nextExecution) {
				nextExecution = now() + configDetails.executionPollMs;
				await readExecution(watches);
			}
			if (now() >= nextLogistics) {
				nextLogistics = now() + configDetails.logisticsPollMs;
				await readLogistics(watches);
			}
			if (now() >= nextNetwork) {
				nextNetwork = now() + configDetails.networkPollMs;
				await network();
			}
			await wait(Math.max(1, Math.min(nextExecution, nextLogistics, nextNetwork, schedule) - now()));
		}
		await readExecution(watches);
		await readLogistics(watches);
	} finally {
		try {
			if (watches) await cancel(watches);
		} finally {
			await client.close();
			await log.close();
		}
	}
}
