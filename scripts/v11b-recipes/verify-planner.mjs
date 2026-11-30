import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import { connect } from './verify-feasibility.mjs';

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const copper = 'item:minecraft:copper_ingot', zinc = 'item:create:zinc_ingot';
const brass = 'item:create:brass_ingot', precision = 'item:create:precision_mechanism';

export async function checkPlanner({config, token, epoch, noCreate = false, results, fullpack = false, client: supplied}) {
	const client = supplied ?? await connect(config, token, false, false, false, true);
	const records = [], latency = [], compute = [];
	const summary = {};
	async function call(tool, args, peer = client) {
		const start = performance.now();
		const response = await peer.callTool({name:tool, arguments:args});
		records.push({tool, args, ms:performance.now() - start, response:response.structuredContent ?? response.content});
		assert.ok(!response.isError, JSON.stringify(response.content));
		return response.structuredContent;
	}
	const request = (mode, args, peer) => call('create_factory_plan',{epoch, mode, ...args}, peer);
	async function submit(args, checkOwner = false) {
		const t = performance.now();
		const {planId, status} = await request('start',args);
		assert.equal(status,'accepted');
		try {
			if (checkOwner && config.token) {
				const other = await connect(config,config.token,false,false,false,true);
				try { assert.equal((await request('read',{planId},other)).status,'unavailable_or_expired'); }
				finally { await other.close(); }
			}
			for (let n=0; n<80; n++) {
				const response = await request('read',{planId});
				if (response.status === 'pending') { await sleep(25); continue; }
				assert.equal(response.status,'complete');
				assert.equal(response.plan.schema,'mechagent:factory_plan/v0');
				assert.equal(response.plan.dependencyGraph.epoch,epoch);
				latency.push(performance.now()-t);
				compute.push(response.computeNanos);
				return response;
			}
			throw Error('Factory plan did not complete');
		} finally {
			assert.equal((await request('cancel',{planId})).status,'cancelled');
			assert.equal((await request('read',{planId})).status,'unavailable_or_expired');
		}
	}
	try {
		if (noCreate) {
			summary.vanilla=await submit({target:'item:minecraft:iron_ingot',quantity:9,depth:0,candidateLimit:2});
			const missing=await submit({target:brass,quantity:100,depth:0});
			assert.equal(missing.plan.status,'no_candidate_in_current_index');
			return summary;
		}
		const brassRoutes=await call('find_production_recipes',{epoch,target:brass,limit:32});
		const mixing=brassRoutes.recipes.find(r=>r.type==='create:mixing'&&r.inputs.some(i=>i.alternatives.includes(copper))
			&&r.inputs.some(i=>i.alternatives.includes(zinc))&&r.outputs.some(o=>o.resource===brass&&o.amount===2));
		assert.ok(mixing,'active runtime index must expose the native brass route');
		const alternatives={};
		for(let i=0;i<mixing.inputs.length;i++) {
			const choice=mixing.inputs[i].alternatives.find(r=>r===copper||r===zinc);
			if(choice) alternatives[mixing.id+':'+i]=choice;
		}
		summary.brass=await submit({target:brass,quantity:100,per:'minute',depth:2,graphLimit:40,
			routes:{[brass]:mixing.id,[copper]:'@external',[zinc]:'@external'},alternatives, powerBudgetSu:1024,
			area:{dimension:'minecraft:overworld',minimum:{x:48,y:93,z:0},maximum:{x:60,y:102,z:6}}},!fullpack);
		const candidate=summary.brass.plan.candidates[0];
		assert.equal(candidate.immediateInputBill[copper],50);
		assert.equal(candidate.immediateInputBill[zinc],50);
		assert.equal(candidate.bom.rawInputs[copper],50);
		assert.equal(candidate.bom.rawInputs[zinc],50);
		assert.equal(candidate.stages[0].intervalBatches,50);
		assert.equal(candidate.stages[0].process[0].heat,'HEATED');
		assert.ok(candidate.stages[0].process[0].requirement.alternatives.some(m=>m.category==='mechanical_mixer'));
		assert.ok(candidate.checks.some(c=>c.id==='machine_capacity'&&c.state==='unknown'));

		const production=await call('find_production_recipes',{epoch,target:precision,limit:32});
		const assembly=production.recipes.find(r=>r.type==='create:sequenced_assembly'&&r.conditions.loops==='5');
		assert.ok(assembly);
		summary.precision=await submit({target:precision,quantity:1,per:'minute',depth:2,graphLimit:96,
			routes:{[precision]:assembly.id}});
		const sequence=summary.precision.plan.candidates[0];
		assert.equal(sequence.probability.expectedAttemptsToReachTarget,1.25);
		assert.equal(sequence.stages[0].intervalBatches,undefined);
		assert.equal(sequence.stages[0].process.length,3);
		assert.equal(sequence.stages[0].orderedRecipeSteps.length,3);
		assert.ok(sequence.stages[0].orderedRecipeSteps.every(step=>step.inputs.length>0));
		assert.ok(sequence.stages[0].process.every(step=>step.requirement.alternatives.some(m=>m.category==='deployer')));
		summary.comparison=await submit({target:precision,quantity:10,depth:2,graphLimit:96});
		if(fullpack) {
			const reverse=production.recipes.find(r=>r.id==='create_compressed:mechanism');
			assert.ok(reverse);
			const compact=reverse.inputs[0].alternatives[0];
			const paired=await call('find_production_recipes',{epoch,target:compact,limit:32});
			const forward=paired.recipes.find(r=>r.inputs.some(i=>i.alternatives.includes(precision)));
			assert.ok(forward);
			summary.closedCycle=await submit({target:precision,quantity:10,depth:2,graphLimit:96,
				routes:{[precision]:reverse.id,[compact]:forward.id}});
			assert.equal(summary.closedCycle.plan.candidates[0].bom.unresolved[precision],'cycle_or_incomplete_graph');
			summary.seededCycle=await submit({target:precision,quantity:10,depth:2,graphLimit:96,
				routes:{[precision]:reverse.id,[compact]:'@external'},initialMaterials:{[compact]:1}});
			assert.equal(summary.seededCycle.plan.candidates[0].bom.rawInputs[compact],2);
			assert.equal(summary.seededCycle.plan.candidates[0].externalNetRequirement[compact],1);
		}
		for (let i=0; i<16; i++) await submit({target:i%2===0?brass:precision,quantity:100,depth:3,graphLimit:64,candidateLimit:2});
		return summary;
	} finally {
		if (!supplied) await client.close();
		const stats = values => [...values].sort((a,b)=>a-b).filter((_,i)=>[.5,.95,.99,1].some(p=>i===Math.ceil(values.length*p)-1));
		await writeFile(path.join(results,'planner-mcp.json'),JSON.stringify({summary,records,
			performance:{samples:latency.length,jobRoundTripMs:stats(latency),workerNanos:stats(compute)}},null,2));
	}
}
