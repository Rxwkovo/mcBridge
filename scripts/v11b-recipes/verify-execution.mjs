import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { connect } from './verify-feasibility.mjs';

const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
const brass = 'create:mixing/brass_ingot';
const precision = 'create:sequenced_assembly/precision_mechanism';
const pos = { x: 32, y: 99, z: 0 };
const receiver = { x: 33, y: 96, z: 0 };

export async function checkExecution({ config, token, epoch, noCreate, results, child, tickSample }) {
	const client = await connect(config, token, true);
	const records = [];
	const fixture = (...commands) => child.stdin.write(commands.join('\n') + '\n');
	async function call(name, args, activeClient = client, allowError = false) {
		const t = performance.now();
		const response = await activeClient.callTool({ name, arguments: args });
		records.push({ name, args, ms: performance.now() - t, response });
		if (!allowError) assert.ok(!response.isError, JSON.stringify(response));
		return response.structuredContent ?? response;
	}
	const run = (mode, args, activeClient, allowError) =>
		call('evaluate_execution_chain', { epoch, mode, ...args }, activeClient, allowError);
	const sample = async handle => {
		for (let attempt = 0; attempt < 8; attempt++) {
			const snapshot = await run('sample', { handle });
			if (snapshot.status !== 'budget_exhausted') return snapshot;
			await wait(60);
		}
		throw Error('sampling budget did not reopen');
	};
	try {
		if (noCreate) {
			assert.equal((await run('start', { recipeId: brass, position: pos })).status, 'create_not_loaded');
			return;
		}
		fixture('forceload add 32 0', 'setblock 33 96 0 create:depot', 'setblock 32 97 0 create:basin',
			'setblock 32 99 0 create:mechanical_mixer', 'setblock 33 99 0 create:cogwheel[axis=y]');
		await wait(1300);
		assert.ok((await run('start', { recipeId: brass, position: pos, receiver: { ...receiver, x: 400 } }, client, true)).isError);
		const started = await run('start', { recipeId: brass, position: pos, receiver });
		assert.equal(started.status, 'watching');
		const handle = started.handle;
		const sibling = await run('start', { recipeId: brass, position: pos, receiver });
		assert.equal(sibling.status, 'watching');
		assert.ok((await run('start', { recipeId: brass, position: pos, receiver }, client, true)).isError);
		await run('cancel', { handle: sibling.handle });
		const stranger = await connect(config, config.token, true);
		try { assert.equal((await run('sample', { handle }, stranger)).status, 'unavailable_or_expired'); }
		finally { await stranger.close(); }
		const empty = (await sample(handle)).evidence;
		assert.equal(empty.inputs.outcome, 'blocked');
		assert.ok(empty.preconditions.some(check => check.condition === 'heat' && check.outcome === 'blocked'));
		assert.ok(empty.preconditions.some(check => check.condition === 'power' && check.outcome === 'blocked'));
		fixture('data merge block 32 97 0 {InputItems:{Size:9,Items:[{Slot:0,id:"minecraft:copper_ingot",count:1},{Slot:1,id:"minecraft:dirt",count:1}]}}');
		await wait(300);
		assert.equal((await sample(handle)).evidence.inputs.outcome, 'blocked');
		fixture('setblock 32 96 0 create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:3200}',
			'data merge block 32 97 0 {InputItems:{Size:9,Items:[{Slot:0,id:"minecraft:copper_ingot",count:1},{Slot:1,id:"create:zinc_ingot",count:1}]}}');
		await wait(500);
		assert.equal((await sample(handle)).evidence.inputs.outcome, 'satisfied');
		fixture('setblock 33 98 0 create:creative_motor[facing=up]{ScrollValue:64}');
		let advancing = false, scheduled = false, produced, delivered;
		const until = performance.now() + 18000;
		while (performance.now() < until) {
			const value = await sample(handle);
			assert.equal(value.status, 'sampled', JSON.stringify(value));
			const e = value.evidence;
			scheduled ||= e.processing === 'confirmed_active_recipe_at_processing_phase';
			advancing ||= e.progression === 'advanced';
			produced ??= e.events.find(event => event.stage === 'output_produced' && event.recipeId === brass);
			delivered ??= e.events.find(event => event.stage === 'output_delivered');
			if (scheduled && advancing && produced && delivered) break;
			await wait(100);
		}
		assert.ok(scheduled && advancing, 'Expected an active, advancing clock for the exact live brass recipe');
		assert.ok(produced, 'Expected direct evidence of committed basin output');
		assert.ok(delivered, 'Expected direct evidence of a same-call depot stock increment');
		assert.deepEqual(produced.stacks, [{ item: 'create:brass_ingot', count: 2 }]);
		assert.deepEqual(delivered.stacks, produced.stacks);
		assert.ok(delivered.tick >= produced.tick);
		const observed = await call('inspect_block_entity', receiver);
		assert.ok(observed.capabilities.items.contents.some(stack => stack.id === 'create:brass_ingot' && stack.count === 2));
		assert.equal((await run('cancel', { handle })).status, 'cancelled');
		assert.equal((await run('sample', { handle })).status, 'unavailable_or_expired');
		fixture('data merge block 33 96 0 {HeldItem:{Item:{id:"minecraft:cobblestone",count:64}}}');
		await wait(600);
		const blocked = await run('start', { recipeId: brass, position: pos, receiver });
		assert.equal((await sample(blocked.handle)).evidence.outputPath.reason, 'depot_main_slot_occupied_by_incompatible_item');
		fixture('forceload add 31 0', 'setblock 31 97 0 minecraft:stone', 'setblock 31 96 0 create:depot');
		await wait(400);
		const wrongSide = await run('start', { recipeId: brass, position: pos, receiver: { ...receiver, x: 31 } });
		assert.equal((await sample(wrongSide.handle)).evidence.outputPath.reason, 'basin_port_targets_different_position');
		await run('cancel', { handle: wrongSide.handle });
		const unloaded = await run('start', { recipeId: brass, position: { x: 100000, y: 99, z: 100000 } });
		assert.equal(unloaded.status, 'position_unavailable_or_wrong_device');
		fixture('setblock 33 96 0 air');
		await wait(250);
		assert.equal((await sample(blocked.handle)).status, 'chain_ended_identity_or_load_state_changed');
		records.push({ label: 'end_tick_sample', sample: await tickSample('execution_end'), produced, delivered });
		fixture('setblock 35 96 0 create:depot', 'setblock 40 97 0 create:basin', 'setblock 40 99 0 create:mechanical_mixer');
		await wait(250);
		const sensitive = await run('start', { recipeId: 'execution_probe:damaged_tool', position: { x: 40, y: 99, z: 0 } });
		assert.equal(sensitive.status, 'watching');
		for (const damage of [6, 7]) {
			fixture(`data merge block 40 97 0 {InputItems:{Size:9,Items:[{Slot:0,id:"minecraft:iron_pickaxe",count:1,components:{"minecraft:damage":${damage}}}]}}`);
			await wait(250);
			assert.equal((await sample(sensitive.handle)).evidence.inputs.outcome, damage === 7 ? 'satisfied' : 'blocked');
		}
		await run('cancel', { handle: sensitive.handle });
		const workpiece = await run('start', { recipeId: precision, position: { x: 35, y: 96, z: 0 } });
		assert.equal((await sample(workpiece.handle)).evidence.workpiece.status, 'empty');
		const sequence = await call('inspect_process_recipe', { epoch, recipeId: precision });
		assert.equal(sequence.recipe.conditions.loops, '5');
		const resultPool = new Set(sequence.recipe.outputs.map(output => output.resource));
		fixture('data merge block 35 96 0 {HeldItem:{Item:{id:"create:golden_sheet",count:1}}}',
			'setblock 36 98 0 create:creative_motor[facing=west]{ScrollValue:128}');
		const supplies = ['create:cogwheel', 'create:large_cogwheel', 'minecraft:iron_nugget'];
		let last;
		for (let step = 1; step <= 15; step++) {
			const item = supplies[(step - 1) % 3];
			fixture('setblock 35 98 0 air',
				`setblock 35 98 0 create:deployer[facing=down,axis_along_first=true]{Mode:"USE",State:"WAITING",Inventory:[{Slot:0b,id:"${item}",count:1}]}`);
			let observed;
			for (let attempt = 0; attempt < 40; attempt++) {
				const evidence = (await sample(workpiece.handle)).evidence;
				const piece = evidence.workpiece;
				if (step < 15 && piece.status === 'marker_observed' && piece.completedSteps === step
					|| step === 15 && piece.status === 'unknown' && piece.stack && resultPool.has('item:' + piece.stack.item)) {
					observed = { tick: evidence.tick, piece }; break;
				}
				await wait(100);
			}
			assert.ok(observed, 'native assembly step ' + step + ' did not yield expected evidence');
			if (step < 15) {
				assert.equal(observed.piece.nextStepIndex, step % 3);
				assert.equal(observed.piece.completedLoops, Math.floor(step / 3));
			}
			if (step === 1) {
				await wait(850);
				assert.equal((await sample(workpiece.handle)).evidence.workpiece.completedSteps, 1);
				const clock = await run('start', { recipeId: 'create:deploying/cogwheel', position: { x: 35, y: 98, z: 0 } });
				assert.equal(clock.status, 'watching');
				const unbound = (await sample(clock.handle)).evidence;
				assert.equal(unbound.clock.unit, 'deployer_timer_units');
				assert.equal(unbound.processing, 'unknown');
				await run('cancel', { handle: clock.handle });
			}
			last = observed;
		}
		records.push({ label: 'controlled_sequence_outcome', last, interpretation: 'terminal item observed on isolated depot' });
		await run('cancel', { handle: workpiece.handle });

		const latencies = [], costs = [];
		const before = await tickSample('observation_load_start');
		const monitoring = await run('start', { recipeId: brass, position: pos });
		const bench = performance.now();
		while (performance.now() - bench < 20000) {
			const t = performance.now();
			const current = await sample(monitoring.handle);
			assert.equal(current.status, 'sampled');
			latencies.push(performance.now() - t);
			costs.push(current.observationNanos);
			await wait(100);
		}
		const after = await tickSample('observation_load_end');
		await run('cancel', { handle: monitoring.handle });
		const stats = values => {
			values.sort((a, b) => a - b);
			return [.50, .95, .99, 1].map(p => values[Math.ceil(p * values.length) - 1]);
		};
		records.push({ label: 'performance', count: latencies.length, before, after, latenciesMs: stats(latencies),
			observationNanos: stats(costs), tps: (after.gameTick - before.gameTick) * 1000 / (after.wallMs - before.wallMs) });

		const beforeReload = await run('start', { recipeId: brass, position: pos });
		fixture('reload');
		let newEpoch;
		for (let i = 0; i < 40; i++) {
			const caps = await call('get_recipe_decoder_capabilities', {});
			if (caps.epoch !== epoch) { newEpoch = caps.epoch; break; }
			await wait(150);
		}
		assert.ok(newEpoch, 'reload did not advance the recipe epoch');
		assert.ok((await run('sample', { handle: beforeReload.handle }, client, true)).isError);
		const cleared = await call('evaluate_execution_chain', { epoch: newEpoch, mode: 'sample', handle: beforeReload.handle });
		assert.equal(cleared.status, 'unavailable_or_expired');
	} finally {
		await client.close();
		await writeFile(path.join(results, 'execution-mcp.json'), JSON.stringify(records, null, 2));
	}
}
