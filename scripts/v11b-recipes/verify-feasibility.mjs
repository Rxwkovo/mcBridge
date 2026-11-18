import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { Client } from '../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js';
import { StdioClientTransport } from '../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/stdio.js';

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const brass = 'create:mixing/brass_ingot';
const precision = 'create:sequenced_assembly/precision_mechanism';
const precisionItem = 'item:create:precision_mechanism';

export async function connect(config, token, execution = false, provenance = false, closure = false, planner = false) {
	const mcp = new Client({ name: 'v11c-acceptance', version: '1' });
	await mcp.connect(new StdioClientTransport({
		command: process.execPath,
		args: [path.resolve('mcp-server/dist/index.js')],
		env: { ...process.env, MCPFABRIC_URL: 'http://127.0.0.1:' + config.port, MCPFABRIC_TOKEN: token,
			MCPFABRIC_TOOLSETS: 'world,readonly', MECHAGENT_EXPERIMENTAL_RECIPES: 'true', MECHAGENT_EXPERIMENTAL_PRODUCTION: 'true',
			MECHAGENT_EXPERIMENTAL_EXECUTION: String(execution), MECHAGENT_EXPERIMENTAL_PROVENANCE: String(provenance),
			MECHAGENT_EXPERIMENTAL_LOGISTICS_CLOSURE: String(closure), MECHAGENT_EXPERIMENTAL_FACTORY_PLANNER: String(planner) },
		stderr: 'ignore',
	}));
	return mcp;
}

export async function checkPrecision(call, epoch, fullpack) {
	const recipe = await call('inspect_process_recipe', { epoch, recipeId: precision });
	const definition = await call('inspect_machine_semantics', { epoch, recipeId: precision });
	assert.equal(recipe.recipe.conditions.loops, '5');
	assert.ok(recipe.recipe.outputs.some(output => output.resource === precisionItem && Math.abs(output.probability - 0.8) < 1e-6));
	assert.ok(recipe.recipe.inputs.some(input => input.amount === 5 && input.alternatives.includes('item:create:cogwheel')));
	assert.ok(recipe.recipe.inputs.some(input => input.amount === 5 && input.alternatives.includes('item:create:large_cogwheel')));
	assert.ok(recipe.recipe.inputs.some(input => input.amount === 5 && input.alternatives.includes('item:minecraft:iron_nugget')));
	assert.deepEqual(definition.semantics.ordered_steps.flatMap(step => step.requirement.alternatives.map(machine => machine.category)),
		['deployer', 'deployer', 'deployer']);
	const assessment = await call('evaluate_production_route', { epoch, recipeId: precision, target: precisionItem });
	assert.equal(assessment.recipe_presence, 'present');
	assert.equal(assessment.world, 'unknown');
	assert.equal(assessment.processing, 'unknown');
	assert.equal(assessment.execution_authority, false);
	const graph = await capture(call, epoch, precisionItem, 6, 768);
	assert.ok(graph.routes.length > 0);
	if (fullpack) {
		assert.ok(graph.routes.length > 128);
		const compression = await call('inspect_process_recipe', { epoch, recipeId: 'create_compressed:mechanism_block' });
		const block = compression.recipe.outputs[0].resource;
		assert.ok(graph.first.stronglyConnected.some(group => group.includes(precisionItem) && group.includes(block)),
			'actual compression cycle must appear in the captured alternative graph');
		const chosen = { [precisionItem]: 'create_compressed:mechanism', [block]: 'create_compressed:mechanism_block' };
		const conversion = await call('query_recipe_graph', { epoch, target: precisionItem, amount: 10, depth: 1, routes: chosen });
		assert.equal(conversion.materials.unresolved[precisionItem], 'cycle_or_incomplete_graph');
		const imported = await call('query_recipe_graph', { epoch, target: precisionItem, amount: 10, depth: 1,
			routes: { ...chosen, [block]: '@external' } });
		assert.equal(imported.materials.rawInputs[block], 2);
	}
	const cycleIndependent = graph.first.probability_analysis.find(value => value.recipe === precision);
	assert.ok(cycleIndependent && cycleIndependent.expectedAttemptsToReachTarget === 1.25);
	return { recipe, definition, assessment, graph: { routes: graph.routes.length, pages: graph.pages,
		status: graph.first.traversalStatus, frontier: graph.first.frontier, computeNanos: graph.first.compute_nanos } };
}

async function capture(call, epoch, target, depth, captureRoutes) {
	const start = await call('query_recipe_graph', { epoch, target, mode: 'start', depth, captureRoutes });
	const read = offset => call('query_recipe_graph', { epoch, mode: 'page', job: start.job, offset, limit: 25 });
	try {
		let first;
		for (let attempt = 0; attempt < 100; attempt++) {
			first = await read(0);
			if (first.status !== 'pending') break;
			await sleep(30);
		}
		assert.equal(first.status, 'complete');
		const routes = [...first.routes];
		let offset = first.nextOffset, pages = 1;
		while (offset != null) {
			const page = await read(offset);
			assert.equal(page.offset, offset);
			routes.push(...page.routes);
			offset = page.nextOffset;
			pages++;
		}
		assert.equal(routes.length, first.total);
		assert.equal(new Set(routes.map(edge => edge.resource + '|' + edge.recipe)).size, routes.length);
		assert.deepEqual(await read(0), first);
		return { first, routes, pages };
	} finally {
		assert.equal((await call('query_recipe_graph', { epoch, mode: 'cancel', job: start.job })).cancelled, true);
		assert.equal((await read(0)).status, 'unavailable_or_expired');
	}
}

export async function checkDedicated({ config, token, epoch, noCreate, results, child, tickSample }) {
	const mcp = await connect(config, token);
	const samples = [];
	const call = async (name, args = {}, record = true) => {
		const start = performance.now();
		const response = await mcp.callTool({ name, arguments: args });
		if (record) samples.push({ name, args, response, ms: performance.now() - start });
		assert.ok(!response.isError, JSON.stringify(response));
		return response.structuredContent;
	};
	const fixture = (...commands) => child.stdin.write(commands.join('\n') + '\n');
	const assess = async (recipeId, x, y, z, record) => {
		for (let attempt = 0; attempt < 10; attempt++) {
			const view = await call('evaluate_production_route', { epoch, recipeId, positions: { [recipeId]: { x, y, z } } }, record);
			if (view.stages[0].runtime_reason !== 'server_tick_observation_budget_exhausted') return view;
			await sleep(60);
		}
		throw Error('Observation budget never opened');
	};
	const inspect = (x, y, z, record = true) => assess(brass, x, y, z, record);
	try {
		const capabilities = await call('get_machine_semantics_capabilities');
		if (noCreate) {
			assert.equal(capabilities.create_status, 'create_not_loaded');
			const recipeId = 'minecraft:iron_ingot_from_iron_block';
			const result = await call('evaluate_production_route', { epoch, recipeId, positions: { [recipeId]: { x: 0, y: 70, z: 0 } } });
			assert.equal(result.recipe_presence, 'present');
			assert.equal(result.world, 'unknown');
			return;
		}
		assert.equal(capabilities.loaded_create_version, '6.0.10');
		await checkPrecision(call, epoch, false);
		const brassMetadata = await call('inspect_process_recipe', { epoch, recipeId: brass });
		assert.equal(brassMetadata.recipe.conditions.heat, 'HEATED');
		assert.ok(brassMetadata.recipe.inputs.some(input => input.alternatives.includes('item:minecraft:copper_ingot')));
		assert.ok(brassMetadata.recipe.inputs.some(input => input.alternatives.includes('item:create:zinc_ingot')));

		fixture('forceload add 32 0', 'setblock 32 97 0 create:basin', 'setblock 32 99 0 create:mechanical_mixer',
			'setblock 33 99 0 create:cogwheel[axis=y]', 'setblock 36 99 0 create:mechanical_mixer');
		await sleep(1500);
		const stopped = await inspect(32, 99, 0);
		const find = (result, name) => result.stages[0].observation.checks.find(value => value.condition === name);
		assert.equal(find(stopped, 'power').reason, 'actual_rpm_zero');
		assert.equal(find(stopped, 'heat').outcome, 'blocked');
		assert.equal(find(stopped, 'inputs').reason, 'native_basin_contains_no_items_or_fluids');
		assert.equal(find(await inspect(36, 99, 0), 'structure').reason, 'required_basin_block_entity_missing');
		assert.equal(find(await inspect(100000, 99, 100000), 'device').reason, 'position_unloaded_or_outside_world');

		fixture('setblock 32 96 0 create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:3200}',
			'setblock 33 98 0 create:creative_motor[facing=up]{ScrollValue:8}');
		await sleep(1400);
		const slow = await inspect(32, 99, 0);
		assert.equal(find(slow, 'power').reason, 'below_configured_minimum_speed');
		assert.equal(find(slow, 'heat').outcome, 'satisfied');
		fixture('setblock 33 98 0 air', 'setblock 33 98 0 create:creative_motor[facing=up]{ScrollValue:64}');
		await sleep(1500);
		const powered = await inspect(32, 99, 0);
		assert.equal(find(powered, 'power').outcome, 'satisfied');
		assert.equal(find(powered, 'heat').outcome, 'satisfied');
		assert.equal(powered.processing, 'unknown');
		fixture('data merge block 32 97 0 {InputItems:{Size:9,Items:[{Slot:0,id:"minecraft:copper_ingot",count:1},{Slot:1,id:"create:zinc_ingot",count:1}]}}');
		let output;
		for (let attempt = 0; attempt < 70; attempt++) {
			const observation = await call('inspect_block_entity', { x: 32, y: 97, z: 0 }, attempt % 10 === 0);
			if (observation.capabilities?.items?.contents?.some(stack => stack.id === 'create:brass_ingot')) { output = observation; break; }
			await sleep(200);
		}
		assert.ok(output, 'real mixer has to produce brass');
		assert.equal(output.capabilities.items.contents.filter(stack => stack.id === 'create:brass_ingot')
			.reduce((sum, stack) => sum + stack.count, 0), brassMetadata.recipe.outputs[0].amount);
		samples.push({ label: 'real_brass_output', output });
		const afterProduction = await inspect(32, 99, 0);
		assert.equal(afterProduction.processing, 'unknown', 'no direct recipe progress proof in evaluator');
		const full = Array.from({ length: 9 }, (_, slot) => `{Slot:${slot},id:"minecraft:cobblestone",count:64}`).join(',');
		fixture(`data merge block 32 97 0 {OutputItems:{Size:9,Items:[${full}]}}`);
		await sleep(600);
		const outputBlocked = await inspect(32, 99, 0);
		assert.equal(find(outputBlocked, 'output').reason, 'all_native_output_slots_occupied_by_other_items');
		fixture('data merge block 32 97 0 {OutputItems:{Size:9,Items:[]}}');

		const press = 'create:pressing/iron_ingot';
		fixture('forceload add 48 0 80 0', 'setblock 56 109 1 minecraft:soul_sand',
			'setblock 56 110 0 create:water_wheel[facing=east]',
			'setblock 56 110 1 minecraft:water', 'setblock 56 111 1 minecraft:water',
			'setblock 57 110 0 create:shaft[axis=x]',
			...Array.from({ length: 13 }, (_, i) => `setblock ${58 + i} 110 0 create:mechanical_press[facing=east]`));
		let overloaded;
		for (let attempt = 0; attempt < 16; attempt++) {
			await sleep(500);
			overloaded = await assess(press, 58, 110, 0, true);
			if (find(overloaded, 'power')?.reason === 'network_overstressed') break;
		}
		samples.push({ label: 'overloaded_network', output: await call('inspect_create_network', { x: 58, y: 110, z: 0 }) });
		assert.equal(find(overloaded, 'power').reason, 'network_overstressed');
		assert.equal(find(overloaded, 'power').observed.actualRpm, 0);
		assert.notEqual(find(overloaded, 'power').observed.theoreticalRpm, 0);

		for (const [label, measure] of [['idle', false], ['evaluation_10hz', true]]) {
			const begin = await tickSample(label + '_start'), start = performance.now();
			const latencies = [], observed = [];
			while (performance.now() - start < 25000) {
				if (measure) {
					const before = performance.now();
					const sample = await inspect(32, 99, 0, false);
					latencies.push(performance.now() - before);
					observed.push(sample.stages[0].observation_nanos);
				}
				await sleep(100);
			}
			const end = await tickSample(label + '_end');
			const stats = arr => {
				arr.sort((a, b) => a - b);
				const p = fraction => arr[Math.ceil(arr.length * fraction) - 1] ?? null;
				return { count: arr.length, p50: p(.5), p95: p(.95), p99: p(.99), max: arr.at(-1) ?? null };
			};
			samples.push({ label, begin, end, durationMs: end.wallMs - begin.wallMs, effectiveTps: (end.gameTick - begin.gameTick) * 1000 / (end.wallMs - begin.wallMs),
				latencyMs: stats(latencies), observationNs: stats(observed) });
		}
	} finally {
		await mcp.close();
		await fs.writeFile(path.join(results, 'feasibility-mcp.json'), JSON.stringify(samples, null, 2));
	}
}
