import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { connect } from './verify-feasibility.mjs';

const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
const item = 'create:brass_ingot';
const p = (x, y, z = 0) => ({x, y, z});
const ingredients = (count = 1) => `{InputItems:{Size:9,Items:[{Slot:0,id:"minecraft:copper_ingot",count:${count}},{Slot:1,id:"create:zinc_ingot",count:${count}}]}}`;

export async function checkProvenance({config, token, epoch, noCreate, results, child, tickSample, closure = false, leaseIntent}) {
	const client = await connect(config, token, true, true, closure, closure);
	const records = [];
	const commands = (...rows) => child.stdin.write(rows.join('\n') + '\n');
	async function call(name, args, save = true, peer = client, allowError = false) {
		const start = performance.now();
		const response = await peer.callTool({name, arguments: args});
		if (save) records.push({name, args, ms: performance.now() - start, response});
		if (!allowError) assert.ok(!response.isError, JSON.stringify(response));
		return response.structuredContent ?? response;
	}
	const trace = (mode, args, save, peer, allowError) => call('trace_material_provenance',
		{epoch, mode, ...args}, save, peer, allowError);
	const create = async (positions, itemId = item, fluid = false, peer = client) => {
		for (let i=0; i<10; i++) {
			const result = await trace('start', {positions, [fluid?'fluidId':'itemId']:itemId}, true, peer);
			if(result.status !== 'budget_exhausted') { assert.equal(result.status, 'watching'); return result.handle; }
			await wait(60);
		}
		throw Error('start budget never opened');
	};
	const sample = async (handle, args = {}, save = true, peer = client) => {
		for (let i=0; i<10; i++) {
			const result = await trace('read', {handle, ...args}, save, peer);
			if(result.status !== 'budget_exhausted') return result;
			await wait(60);
		}
		throw Error('sampling budget never opened');
	};
	const mixer = x => [
		`setblock ${x} 97 0 create:basin`,
		`setblock ${x} 96 0 create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:3200}`,
		`setblock ${x} 99 0 create:mechanical_mixer`,
		`setblock ${x} 99 1 create:cogwheel[axis=y]`,
	];
	const drive = x => `setblock ${x} 98 1 create:creative_motor[facing=up]{ScrollValue:64}`;
	try {
		if(noCreate) {
			assert.equal((await trace('start',{itemId:item,positions:[p(0,80)]})).status,'create_not_loaded');
			return;
		}
		commands('forceload add 48 0 79 0',
			'setblock 52 93 0 minecraft:barrel','setblock 52 94 0 create:chute[facing=down]',
			'setblock 51 95 0 create:chute[facing=west]','setblock 53 95 0 create:chute[facing=east]',
			'setblock 51 96 0 create:depot','setblock 53 96 0 create:depot', ...mixer(50), ...mixer(54));
		await wait(1600);
		const positions=[p(50,97),p(54,97),p(51,96),p(53,96),p(51,95),p(53,95),p(52,94),p(52,93)];
		const handle=await create(positions), parallel=await create(positions);
		const stranger=await connect(config,config.token,true,true,closure,closure);
		try {
			assert.equal((await trace('read',{handle},true,stranger)).status,'unavailable_or_expired');
			assert.ok((await trace('start',{itemId:item,positions},true,client,true)).isError);
			assert.ok((await trace('start',{itemId:item,positions:[p(50,97),p(10000,97)]},true,stranger,true)).isError);
		} finally { await stranger.close(); }
		commands(`data merge block 50 97 0 ${ingredients()}`,`data merge block 54 97 0 ${ingredients()}`,drive(50),drive(54));
		let view;
		for(let i=0;i<55;i++) {
			view=(await sample(handle)).evidence;
			if(view?.balances?.['7']?.finalStock===4)break;
			await wait(200);
		}
		if (view?.balances?.['7']?.finalStock !== 4) for (const x of [50, 54]) {
			await call('inspect_create_kinetic',p(x,99));
			await call('inspect_block_entity',p(x,97));
		}
		assert.equal(view?.balances?.['7']?.finalStock,4,'native convergence should deliver both real outputs');
		const events=view.page.events;
		assert.equal(events.filter(e=>e.kind==='produced').length,2);
		assert.equal(events.filter(e=>e.source===0||e.source===1).filter(e=>e.kind==='transfer'&&e.parentSequence).length,2);
		const receipt=events.filter(e=>e.target===7&&e.committed>0).at(-1);
		assert.equal(view.ancestry[receipt.sequence].status,'ambiguous');
		assert.deepEqual(view.ancestry[receipt.sequence].candidateOrigins,[0,1]);
		assert.equal(view.ancestry[receipt.sequence].confirmedQuantity,0);
		assert.equal(view.balances['7'].unexplainedResidual,0);
		const peer=(await sample(parallel)).evidence;
		assert.equal(peer.balances['7'].finalStock,4);
		const page1=(await sample(handle,{limit:3})).evidence.page;
		const page2=(await sample(handle,{after:page1.nextAfter,untilSequence:page1.untilSequence,limit:3})).evidence.page;
		assert.ok(page2.events[0].sequence>page1.events.at(-1).sequence);
		const inspected=await call('inspect_block_entity',p(52,93));
		assert.equal(inspected.capabilities.items.contents.filter(x=>x.id===item).reduce((n,s)=>n+s.count,0),4);
		records.push({label:'dual_source',evidence:view,peerEventCount:peer.page.events.length});
		if (closure) {
			const pathView=(await sample(handle,{path:[0,2,4,6,7],untilSequence:view.page.untilSequence})).evidence;
			assert.equal(pathView.path.status,'all_legs_observed');
			assert.equal(pathView.path.lotContinuity,'unknown');
			assert.ok(pathView.path.legs.every(leg=>leg.committed>0));
			assert.deepEqual(pathView.page.events,(await sample(handle,{path:[0,2,4,6,7],untilSequence:view.page.untilSequence})).evidence.page.events);
			const selected='create:mixing/brass_ingot';
			const feasibility=await call('evaluate_production_route',{epoch,recipeId:selected,positions:{[selected]:p(50,99)}});
			const power=feasibility.stages[0].observation?.checks.find(c=>c.condition==='power');
			assert.ok(power?.observed?.actualRpm);
			records.push({label:'planner_native_path_comparison',path:pathView.path,power,delivery:receipt,
				scope:'measured_edge_quantities_only_no_sustainable_rate_or_shared_lot_confirmation'});
		}
		await trace('cancel',{handle});
		await trace('cancel',{handle:parallel});

		// One native barrel slot has room for 1 of the 2 offered items.
		const slots=[`{Slot:0b,id:"${item}",count:63}`,...Array.from({length:26},(_,i)=>`{Slot:${i+1}b,id:"minecraft:cobblestone",count:64}`)];
		commands(`data merge block 52 93 0 {Items:[${slots.join(',')}]}`);
		await wait(400);
		const limited=await create(positions);
		commands('setblock 50 98 1 minecraft:air',`data merge block 50 97 0 ${ingredients()}`,drive(50));
		let partial;
		for(let i=0;i<60;i++) {
			const sampled=(await sample(limited)).evidence;
			if(sampled?.page.events.some(e=>e.target===7&&e.outcome==='partial')) { partial=sampled; break; }
			await wait(200);
		}
		assert.ok(partial,'expected native partial acceptance');
		assert.equal(partial.balances['7'].finalStock,64);
		assert.equal(partial.page.events.find(e=>e.target===7&&e.outcome==='partial').committed,1);
		assert.equal(partial.balances['6'].finalStock,1);
		records.push({label:'partial_insert',evidence:partial});
		commands('setblock 52 93 0 minecraft:stone');
		await wait(250);
		assert.equal((await sample(limited)).status,'scope_changed');
		assert.equal((await sample(limited)).status,'unavailable_or_expired');

		commands('forceload add 128 0','setblock 128 95 0 minecraft:barrel');
		await wait(1000);
		const isolated = await create([p(128,95)]);
		const base = (await sample(isolated)).evidence;
		assert.equal(base.balances['0'].initial,0);
		commands(`item replace block 128 95 0 container.0 with ${item} 1`);
		await wait(250);
		const unobserved = (await sample(isolated)).evidence;
		assert.equal(unobserved.balances['0'].unexplainedResidual,1);
		assert.equal(unobserved.page.events.length,0);
		commands('forceload remove 128 0');
		let unloaded;
		for (let i=0; i<100; i++) {
			unloaded=(await sample(isolated,{},false)).status;
			if (unloaded==='scope_changed' || unloaded==='unavailable_or_expired') break;
			await wait(200);
		}
		assert.ok(['scope_changed','unavailable_or_expired'].includes(unloaded),'unloaded endpoint must retire its lease');
		const cold = await create([p(128,95)]);
		const coldView = (await sample(cold)).evidence;
		assert.equal(coldView.topology.nodes[0].kind,'unloaded');
		assert.deepEqual(coldView.balances,{});
		await trace('cancel',{handle:cold});
		records.push({label:'residual_and_unload',unobserved:unobserved.balances['0'],unloaded,cold:coldView.topology.nodes[0]});

		if (!process.argv.includes('--quick')) {
			// Existing native Belt behavior assembles the three blockstates and assigns a controller.
			commands('setblock 59 91 0 minecraft:barrel{Items:[{Slot:0b,id:"minecraft:iron_ingot",count:2}]}',
				'setblock 60 90 0 create:belt[facing=east,slope=horizontal,part=start]',
				'setblock 61 90 0 create:belt[facing=east,slope=horizontal,part=middle]',
				'setblock 62 90 0 create:belt[facing=east,slope=horizontal,part=end]',
				'setblock 60 90 1 create:creative_motor[facing=north]{ScrollValue:64}',
				'setblock 60 91 0 create:brass_belt_funnel[facing=east,shape=pushing]{Filter:{id:"minecraft:copper_ingot",count:1}}');
			await wait(1300);
			const beltPositions=[p(59,91),p(60,91),p(60,90),p(61,90),p(62,90)];
			const rejected=await create(beltPositions,'minecraft:iron_ingot');
			const rejectView=(await sample(rejected)).evidence;
			await wait(700);
			const blockedView=(await sample(rejected)).evidence;
			await trace('cancel',{handle:rejected});
			assert.equal(rejectView.topology.nodes[1].filter?.status,'item_id_rejected');
			assert.equal(blockedView.balances['0'].finalStock,2);
			// Build the same funnel unpowered with an initially empty source, so the lease precedes its first insertion.
			commands('setblock 60 91 0 minecraft:air','data merge block 59 91 0 {Items:[]}',
				'setblock 60 91 0 create:brass_belt_funnel[facing=east,shape=pushing]{Filter:{id:"minecraft:iron_ingot",count:1}}');
			await wait(600);
			const running=await create(beltPositions,'minecraft:iron_ingot');
			commands('item replace block 59 91 0 container.0 with minecraft:iron_ingot 2');
			let runningView;
			for(let i=0;i<25;i++) {
				runningView=(await sample(running)).evidence;
				if(runningView?.page.events.some(e=>e.source===1&&e.target===2&&e.committed>0))break;
				await wait(160);
			}
			assert.ok(runningView?.page.events.some(e=>e.source===1&&e.target===2&&e.committed>0),
				'expected direct native belt admission from the extracting funnel');
			await trace('cancel',{handle:running});
			commands('setblock 60 90 1 minecraft:air','setblock 60 90 1 create:creative_motor[facing=north]{ScrollValue:-64}');
			await wait(650);
			const reverse=await create(beltPositions,'minecraft:iron_ingot');
			const reverseView=(await sample(reverse)).evidence;
			await trace('cancel',{handle:reverse});
			assert.notEqual(runningView.topology.nodes[2].motion,reverseView.topology.nodes[2].motion);
			records.push({label:'belt_funnel',rejected:blockedView,accepted:runningView,reverse:reverseView});

			if (closure) {
				const full=[`{Slot:0b,id:"minecraft:iron_ingot",count:63}`,
					...Array.from({length:26},(_,i)=>`{Slot:${i+1}b,id:"minecraft:cobblestone",count:64}`)];
				commands('setblock 64 91 0 minecraft:barrel',
					...Array.from({length:5},(_,i)=>`setblock ${65+i} 90 0 create:belt[facing=east,slope=horizontal,part=${i===0?'start':i===4?'end':'middle'}]`),
					'setblock 65 90 1 create:creative_motor[facing=north]{ScrollValue:64}',
					'setblock 65 91 0 create:brass_belt_funnel[facing=east,shape=pushing]{Filter:{id:"minecraft:iron_ingot",count:1}}',
					`setblock 67 91 1 minecraft:barrel{Items:[${full.join(',')}]}`,
					'setblock 69 91 1 minecraft:barrel',
					'setblock 67 91 0 create:brass_belt_funnel[facing=north,shape=pulling]{Filter:{id:"minecraft:iron_ingot",count:1}}',
					'setblock 69 91 0 create:brass_belt_funnel[facing=north,shape=pulling]{Filter:{id:"minecraft:iron_ingot",count:1}}');
				await wait(1000);
				const watched=[p(65,91),p(65,90),p(67,90),p(67,91),p(67,91,1),p(69,90),p(69,91),p(69,91,1)];
				const split=await create(watched,'minecraft:iron_ingot');
				commands('item replace block 64 91 0 container.0 with minecraft:iron_ingot 2');
				let observed;
				for(let i=0;i<45;i++) {
					observed=(await sample(split,{limit:32})).evidence;
					if (observed?.balances?.['4']?.finalStock===64&&observed?.balances?.['7']?.finalStock===1) break;
					await wait(130);
				}
				records.push({label:'belt_split',evidence:observed});
				await trace('cancel',{handle:split});
				assert.equal(observed.balances['4'].finalStock,64);
				assert.equal(observed.balances['7'].finalStock,1);
				for (const target of [4,7]) assert.ok(observed.page.events.some(e=>e.target===target&&e.committed===1));
				assert.ok(observed.page.events.some(e=>e.target===4&&e.outcome==='partial'));
			}

			commands('setblock 58 85 4 create:fluid_tank{Size:1,Height:1,TankContent:{Fluid:{id:"minecraft:water",amount:4000}}}',
				'setblock 59 85 4 create:fluid_pipe','setblock 60 85 4 create:fluid_pipe',
				'setblock 61 85 4 create:mechanical_pump[facing=east]',
				'setblock 62 85 4 create:fluid_pipe','setblock 63 85 4 create:fluid_pipe',
				'setblock 64 85 4 create:fluid_tank','setblock 61 85 5 create:cogwheel[axis=x]');
			await wait(750);
			const fluidPositions=Array.from({length:7},(_,i)=>p(58+i,85,4));
			let fluid=await create(fluidPositions);
			const initial=(await sample(fluid)).evidence;
			await trace('cancel',{handle:fluid});
			assert.equal(initial.topology.nodes[0].fluidStock?.amount,4000,'fixture must contain 4000 mB before powering its pump');
			assert.equal(initial.topology.nodes[6].fluidStock?.amount,0);
			const fluidHandle=closure?await create(fluidPositions,'minecraft:water',true):null;
			commands('setblock 60 85 5 create:creative_motor[facing=east]{ScrollValue:64}');
			await wait(3500);
			fluid=await create(fluidPositions);
			const after=(await sample(fluid)).evidence;
			await trace('cancel',{handle:fluid});
			records.push({label:'fluid_scope',initial,after,provenance:'unknown_no_fluid_transfer_hook'});
			const pump=await call('inspect_create_kinetic',p(61,85,4));
			assert.ok(Math.abs(pump.rpm)>0,'isolated pump needs real rotational input');
			assert.equal(after.topology.nodes[6].fluidStock?.fluidId,'minecraft:water');
			assert.ok(after.topology.nodes[6].fluidStock?.amount>0);
			assert.equal(after.topology.nodes[6].fluidStock.amount+(after.topology.nodes[0].fluidStock?.amount??0),4000);
			assert.equal(after.page.events.length,0,'fluid stock cannot be reported as a direct transfer event');
			if (fluidHandle) {
				const receipt=(await sample(fluidHandle,{limit:32})).evidence;
				records.push({label:'fluid_native_receipt',evidence:receipt});
				assert.ok(receipt.page.events.some(e=>e.resource.unit==='mB'&&e.target===6&&e.committed>0&&e.source===-1));
				assert.equal(receipt.balances['6'].received,receipt.balances['6'].finalStock);
				assert.equal(receipt.balances['6'].unexplainedResidual,0);
				await trace('cancel',{handle:fluidHandle});
			}
		}

		commands('setblock 52 93 0 minecraft:barrel',
			'setblock 50 96 0 minecraft:air','setblock 54 96 0 minecraft:air',
			'setblock 50 96 0 create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:3200}',
			'setblock 54 96 0 create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:3200}');
		await wait(750);
		const idleStart=await tickSample('idle_start');
		await wait(15000);
		const idleEnd=await tickSample('idle_end');
		const watchA=await create(positions),watchB=await create(positions);
		for(const x of [50,54]) commands(`setblock ${x} 98 1 minecraft:air`,`data merge block ${x} 97 0 ${ingredients(48)}`,drive(x));
		const start=await tickSample('two_lease_start');
		const elapsed=performance.now(), latency=[], sampling=[];
		const duration=process.argv.includes('--quick')||process.argv.includes('--short')?5000:120000;
		while(performance.now()-elapsed<duration) {
			for(const h of [watchA,watchB]) {
				const t=performance.now();
				const sampleResult=await sample(h,{limit:8},false);
				assert.equal(sampleResult.status,'sampled');
				latency.push(performance.now()-t); sampling.push(sampleResult.observationNanos);
			}
			await wait(350);
		}
		const end=await tickSample('two_lease_end');
		const metrics=(await sample(watchA)).evidence.metrics;
		if(closure&&!process.argv.includes('--quick')&&!process.argv.includes('--short')) {
			const coverage=(await sample(watchA,{limit:32})).evidence.balanceCoverage;
			assert.ok(coverage.missingEvents>0&&coverage.gaps.length>0);
			records.push({label:'overflow_window',coverage});
		}
		for (const h of [watchA,watchB]) await trace('cancel',{handle:h});
		const stats=values=>{values.sort((a,b)=>a-b);return [.5,.95,.99,1].map(p=>values[Math.ceil(values.length*p)-1]);};
		records.push({label:'performance',count:latency.length,idleStart,idleEnd,start,end,metrics,
			latencyMs:stats(latency),observationNanos:stats(sampling),tps:(end.gameTick-start.gameTick)*1000/(end.wallMs-start.wallMs)});
		if (closure&&process.argv.includes('--soak')) {
			const second=await connect(config,config.token,true,true,true,true);
			const disconnected=await connect(config,config.token,true,true,true,true);
			let abandoned;
			try { abandoned=await create(positions,item,false,disconnected); }
			finally { await disconnected.close(); }
			const slots=await Promise.all([client,client,second].map(async peer=>({peer,id:await create(positions,item,false,peer)})));
			const overLimit=await trace('start',{itemId:item,positions},true,second,true);
			assert.ok(overLimit.isError);
			const first=await tickSample('four_lease_soak_start');
			const t0=performance.now();
			let closeTested=false, rotations=0, refill=-1, worstGaps=0;
			const times=[], observes=[];
			try {
				while (performance.now()-t0<215000) {
					const elapsed=performance.now()-t0;
					if(Math.floor(elapsed/48000)!==refill) {
						refill=Math.floor(elapsed/48000);
						commands('data merge block 52 93 0 {Items:[]}');
						for (const x of [50,54]) commands(`setblock ${x} 98 1 minecraft:air`,`setblock ${x} 96 0 minecraft:air`,
							`setblock ${x} 96 0 create:blaze_burner[blaze=kindled]{fuelLevel:1,burnTimeRemaining:3200}`,
							`data merge block ${x} 97 0 ${ingredients(32)}`,drive(x));
					}
					for (const slot of slots) {
						const sent=performance.now(), value=await sample(slot.id,{limit:8},false,slot.peer);
						if(value.status==='unavailable_or_expired') {
							assert.ok(elapsed>175000);
							slot.id=await create(positions,item,false,slot.peer); rotations++;
							continue;
						}
						assert.equal(value.status,'sampled');
						times.push(performance.now()-sent); observes.push(value.observationNanos);
						worstGaps=Math.max(worstGaps,value.evidence.balanceCoverage.missingEvents);
					}
					if (!closeTested&&elapsed>185000) {
						assert.equal((await sample(abandoned,{},true,second)).status,'unavailable_or_expired');
						const reused=await create(positions,item,false,second);
						await trace('cancel',{handle:reused},true,second);
						closeTested=true;
					}
					await wait(330);
				}
				assert.equal(rotations,3);
				assert.ok(closeTested&&worstGaps>0);
			} finally {
				for (const slot of slots) await trace('cancel',{handle:slot.id},true,slot.peer);
				await second.close();
			}
			const last=await tickSample('four_lease_soak_end');
			records.push({label:'four_lease_soak',first,last,samples:times.length,latencyMs:stats(times),observationNanos:stats(observes),
				worstGaps,rotations,abandonedReclaimed:closeTested,tps:(last.gameTick-first.gameTick)*1000/(last.wallMs-first.wallMs)});
		}
		if (leaseIntent) {
			const revokedHandle=await create(positions);
			const revokedPlan=await call('create_factory_plan',{mode:'start',epoch,target:'item:create:brass_ingot',depth:0});
			try {
				await writeFile(leaseIntent,'revoke\n');
				let denied;
				for (let i=0; i<30; i++) {
					denied=await trace('read',{handle:revokedHandle},true,client,true);
					if (denied.isError) break;
					await wait(100);
				}
				assert.ok(denied?.isError,'revoked credential should fail active reads');
				await wait(600);
			} finally { await writeFile(leaseIntent,'restore\n'); }
			await wait(700);
			assert.equal((await sample(revokedHandle)).status,'unavailable_or_expired');
			const gone=await call('create_factory_plan',{mode:'read',epoch,planId:revokedPlan.planId});
			assert.equal(gone.status,'unavailable_or_expired');
			records.push({label:'live_revocation_cleanup',lease:revokedHandle.length,plan:gone.status});
		}
		const beforeReload = await create(positions);
		const oldPlan = closure ? await call('create_factory_plan',{mode:'start',epoch,target:'item:create:brass_ingot',depth:0}) : null;
		commands('reload');
		let changed;
		for (let i=0; i<100; i++) {
			changed = await call('get_recipe_decoder_capabilities', {}, false);
			if (changed.epoch && changed.epoch !== epoch) break;
			await wait(200);
		}
		assert.ok(changed.epoch && changed.epoch !== epoch);
		assert.ok((await trace('read',{handle:beforeReload},true,client,true)).isError);
		const stale = await call('trace_material_provenance',{mode:'read',handle:beforeReload,epoch:changed.epoch});
		assert.equal(stale.status,'unavailable_or_expired');
		let planAfterReload;
		if(oldPlan) {
			const planRequest={mode:'read',planId:oldPlan.planId};
			assert.ok((await call('create_factory_plan',{...planRequest,epoch},true,client,true)).isError);
			planAfterReload=(await call('create_factory_plan',{...planRequest,epoch:changed.epoch})).status;
			assert.equal(planAfterReload,'unavailable_or_expired');
		}
		records.push({label:'reload',previousEpoch:epoch,currentEpoch:changed.epoch,status:stale.status,planAfterReload});
	} finally {
		await client.close();
		await writeFile(path.join(results,'provenance-mcp.json'),JSON.stringify(records,null,2));
	}
}
