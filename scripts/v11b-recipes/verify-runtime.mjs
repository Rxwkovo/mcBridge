import fs from 'node:fs/promises';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { randomBytes, createHash } from 'node:crypto';
import assert from 'node:assert/strict';
import net from 'node:net';
import { Client } from '../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js';
import { StdioClientTransport } from '../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/stdio.js';
import { checkDedicated } from './verify-feasibility.mjs';
import { checkExecution } from './verify-execution.mjs';
import { checkProvenance } from './verify-provenance.mjs';
import { checkPlanner } from './verify-planner.mjs';
import { buildLeaseFixture } from './fixture/build-lease-fixture.mjs';
const noCreate=process.argv.includes('--no-create');
const fullpack=process.argv.includes('--fullpack');
const kubejs=process.argv.includes('--kubejs');
const benchmark=process.argv.includes('--benchmark');
const large=process.argv.includes('--large');
const feasibility=process.argv.includes('--feasibility');
const execution=process.argv.includes('--execution');
const brassThroughput=process.argv.includes('--brass-throughput');
const closure=brassThroughput||process.argv.includes('--closure');
const soak=closure&&process.argv.includes('--soak')&&!noCreate;
const planner=closure||process.argv.includes('--planner');
const provenance=closure||process.argv.includes('--provenance');
if(noCreate&&fullpack)throw Error('Separate no-Create and fullpack scenarios');
if(brassThroughput && process.argv.length !== 3) throw Error('Run --brass-throughput as a standalone scenario');
const runId=new Date().toISOString().replace(/\D/g,'').slice(0,14)+'-'+randomBytes(3).toString('hex');
const repo=process.cwd(), root=path.join(repo,brassThroughput?'integration-test/v11f-throughput':planner?(noCreate?'integration-test/v11f-nocreate':closure?'integration-test/v11f-dedicated':'integration-test/v11f-planner'):provenance?(noCreate?'integration-test/v11e-nocreate':'integration-test/v11e-dedicated'):execution?(noCreate?'integration-test/v11d-nocreate':'integration-test/v11d-dedicated'):feasibility?(noCreate?'integration-test/v11c-nocreate':'integration-test/v11c-dedicated'):noCreate?'integration-test/v11b-nocreate':fullpack?'integration-test/v11b-fullpack':kubejs?'integration-test/v11b-kubejs':'integration-test/v11b-recipes'), server=path.join(root,brassThroughput?'server-'+runId:'server');
await fs.mkdir(path.join(server,'mods'),{recursive:true});await fs.mkdir(path.join(server,'config'),{recursive:true});
const results=path.join(root,'runs',runId);await fs.mkdir(results,{recursive:true});
const token=randomBytes(32).toString('hex'), port=brassThroughput?25692:planner?(noCreate?25690:closure?25689:25691):provenance?(noCreate?25684:25683):execution?(noCreate?25682:25681):feasibility?(noCreate?25678:25677):kubejs?25672:25671, gamePort=port-100, level='recipe-test-'+runId;
for(const candidate of [gamePort,port])await new Promise((resolve,reject)=>{const socket=net.createServer();socket.once('error',reject);socket.listen(candidate,'127.0.0.1',()=>socket.close(resolve));});
const original=path.join(repo,'integration-test/v11a-hardening/server');
try{await fs.lstat(path.join(server,'libraries'));}catch{await fs.symlink(path.join(original,'libraries'),path.join(server,'libraries'),'junction');}
if(noCreate&&kubejs)throw Error('Use separate no-Create and KubeJS scenarios');
if(fullpack&&kubejs)throw Error('Do not inject the synthetic KubeJS scenario into the fullpack copy');
if(fullpack) {
 for(const dir of ['config','defaultconfigs','kubejs'])await fs.cp(path.join(repo,'integration-test/instance',dir),path.join(server,dir),{recursive:true});
 for(const name of await fs.readdir(path.join(repo,'integration-test/instance/mods')))if(name.endsWith('.jar')&&name!=='mcpfabric-neoforge-0.9.1+1.21.1.jar')await fs.copyFile(path.join(repo,'integration-test/instance/mods',name),path.join(server,'mods',name));
}
if(kubejs) {
 for(const name of ['kubejs-neoforge-2101.7.2-build.368.jar','rhino-2101.2.7-build.85.jar','architectury-13.0.8-neoforge.jar'])await fs.copyFile(path.join(repo,'integration-test/instance/mods',name),path.join(server,'mods',name));
 await fs.mkdir(path.join(server,'kubejs/server_scripts'),{recursive:true});
 await fs.writeFile(path.join(server,'kubejs/server_scripts/recipe_probe.js'),`ServerEvents.recipes(event => {
 event.remove({id: 'create:sequenced_assembly/precision_mechanism'});
 event.shapeless(Item.of('create:precision_mechanism', 2), ['minecraft:stone']).id('probe:kube_precision');
 event.replaceInput({id: 'minecraft:iron_ingot_from_iron_block'}, 'minecraft:iron_block', 'minecraft:dirt');
 event.replaceOutput({id: 'minecraft:iron_ingot_from_iron_block'}, 'minecraft:iron_ingot', 'create:precision_mechanism');
 event.custom({type:'create:pressing',ingredients:[{item:'minecraft:iron_ingot'}],results:[{id:'create:iron_sheet',count:2}]}).id('probe:kube_pressing');
 event.custom({type:'kubejs:shapeless', ingredients:[{item:'minecraft:dirt'}], result:{id:'minecraft:diamond'}, 'kubejs:modify_result':'probe:never_run'}).id('probe:dynamic_output');
});
ServerEvents.modifyRecipeResult('probe:never_run', event => { console.log('PROBE_DYNAMIC_CALLBACK_EXECUTED'); return Item.of('minecraft:coal'); });\n`);
} else {
 // Remove only this harness's prior optional dependencies and script from its isolated directory.
 if(!fullpack)for(const name of ['kubejs-neoforge-2101.7.2-build.368.jar','rhino-2101.2.7-build.85.jar','architectury-13.0.8-neoforge.jar'])await fs.rm(path.join(server,'mods',name),{force:true});
 await fs.rm(path.join(server,'kubejs/server_scripts/recipe_probe.js'),{force:true});
}
if(!noCreate&&!fullpack)for(const name of await fs.readdir(path.join(original,'mods')))if(name.endsWith('.jar')&&!name.includes('poc-experimental'))await fs.copyFile(path.join(original,'mods',name),path.join(server,'mods',name));
const jar=path.join(repo,'versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-1.0.0.jar');
await fs.copyFile(jar,path.join(server,'mods/bridge-experiment.jar'));
const java=path.join(repo,'.gradle-user/jdks/eclipse_adoptium-21-amd64-windows.2/bin/java.exe');
const leaseIntent=soak?path.join(results,'lease-intent.txt'):null;
if(soak) {
 await fs.writeFile(leaseIntent,'restore\n');
 await buildLeaseFixture({repo,java,original,server,results,jar});
} else if (closure) await fs.rm(path.join(server,'mods/mechagent-f-lease-fixture.jar'),{force:true});
const mods={};for(const n of await fs.readdir(path.join(server,'mods')))mods[n]=createHash('sha256').update(await fs.readFile(path.join(server,'mods',n))).digest('hex');
const sources={};for(const directory of ['recipes','neoforge'])for(const n of await fs.readdir(path.join(repo,'src/main/java/dev/mcpfabric',directory))){if(!n.endsWith('.java')||(directory==='neoforge'&&!n.includes('Recipe')&&!n.includes('Entrypoint')))continue;const rel=`src/main/java/dev/mcpfabric/${directory}/${n}`;sources[rel]=createHash('sha256').update(await fs.readFile(path.join(repo,rel))).digest('hex');}
await fs.writeFile(path.join(server,'eula.txt'),'eula=true\n');
await fs.writeFile(path.join(server,'server.properties'),`server-ip=127.0.0.1\nserver-port=${gamePort}\nlevel-name=${level}\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nmax-players=1\ngenerate-structures=false\nlevel-type=minecraft:flat\n`);
if(execution&&!noCreate) {
 const pack=path.join(server,level,'datapacks/execution-probe');
 const recipes=path.join(pack,'data/execution_probe/recipe');
 await fs.mkdir(recipes,{recursive:true});
 await fs.writeFile(path.join(pack,'pack.mcmeta'),JSON.stringify({pack:{pack_format:48,description:'Isolated component predicate test'}}));
 await fs.writeFile(path.join(recipes,'damaged_tool.json'),JSON.stringify({type:'create:mixing',
  ingredients:[{type:'neoforge:components',items:'minecraft:iron_pickaxe',components:{'minecraft:damage':7},strict:false}],
  results:[{id:'minecraft:diamond',count:1}]}));
}
if(brassThroughput) {
 const hash=createHash('sha256').update(await fs.readFile(jar)).digest('hex');
 assert.equal(hash,'7413a89b836ec8a0925ef6b0851940503aa2aeaa7ba743a2392963de9800c088','Use the original v1.1-F validated JAR');
}
if(large) {
 if(noCreate||fullpack||kubejs)throw Error('Use --large with the native Create fixture');
 const pack=path.join(server,level,'datapacks/index-load');
 const recipes=path.join(pack,'data/probe_large/recipe');await fs.mkdir(recipes,{recursive:true});
 await fs.writeFile(path.join(pack,'pack.mcmeta'),JSON.stringify({pack:{pack_format:48,description:'Isolated scale fixture'}}));
 const recipe=JSON.stringify({type:'minecraft:crafting_shapeless',ingredients:[{tag:'minecraft:planks'}],result:{id:'minecraft:brick',count:1}});
 for(let offset=0;offset<14000;offset+=128) {
  await Promise.all(Array.from({length:Math.min(128,14000-offset)},(_,i)=>fs.writeFile(path.join(recipes,`${String(offset+i).padStart(5,'0')}.json`),recipe)));
 }
}
const config=JSON.parse(await fs.readFile(path.join(original,'config/mcpfabric.config.json'),'utf8'));
Object.assign(config,{host:'127.0.0.1',port,token:randomBytes(32).toString('hex'),readToken:token,requireAuth:true,enableRegistryRead:true,enableWorldWrite:false,enableCommands:false,enablePlayerControl:false});
await fs.writeFile(path.join(server,'config/mcpfabric.config.json'),JSON.stringify(config));
let log='',exited=false;const child=spawn(java,[fullpack?'-Xmx6G':'-Xmx2G',`-Xlog:gc:file=../runs/${runId}/gc.log:uptime,level,tags`,'-Dmechagent.experimentalRecipeIntelligence=true',...(feasibility||execution||provenance||planner?['-Dmechagent.experimentalProductionFeasibility=true']:[]),...(execution||provenance?['-Dmechagent.experimentalExecutionEvidence=true']:[]),...(provenance?['-Dmechagent.experimentalMaterialProvenance=true']:[]),...(closure?['-Dmechagent.experimentalLogisticsClosure=true']:[]),...(planner?['-Dmechagent.experimentalFactoryPlanner=true']:[]),...(leaseIntent?['-Dmechagent.fixture.leaseIntent='+leaseIntent]:[]),'-Duser.home='+server,'@libraries/net/neoforged/neoforge/21.1.248/win_args.txt','nogui'],{cwd:server,windowsHide:true,stdio:['pipe','pipe','pipe']});
const done=new Promise((resolve,reject)=>{child.once('error',reject);child.once('exit',(code,signal)=>{exited=true;resolve({code,signal});});});
for(const stream of [child.stdout,child.stderr])stream.on('data',d=>{log+=d;});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let records=[];
async function rpc(method,params={},credential=token){const start=performance.now();const response=await fetch(`http://127.0.0.1:${port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+credential},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});const body=await response.json();records.push({method,params,http:response.status,ms:performance.now()-start,body});return body;}
async function ready(oldEpoch){for(let i=0;i<480;i++){if(exited)throw Error('server exited');try{const r=await rpc('experimental.recipeCapabilities');if(r.ok&&['ready','partial','truncated'].includes(r.result.index_status)&&r.result.epoch!==oldEpoch)return r.result;}catch(error){if(exited)throw error;}await sleep(500);}throw Error('index readiness timeout');}
async function tickSample(label){
 const offset=log.length;child.stdin.write('tick query\ntime query gametime\n');
 for(let i=0;i<30;i++) {
  await sleep(100);
  const lines=log.slice(offset).split(/\r?\n/);
  const targetRate=lines.find(line=>/target tick rate/i.test(line));
  const observedMspt=lines.find(line=>/average time per tick/i.test(line));
  const gameTime=lines.map(line=>line.match(/The time is (\d+)/i)).find(Boolean);
  if(targetRate&&observedMspt&&gameTime)return {label,targetRate,observedMspt,gameTick:Number(gameTime[1]),wallMs:performance.now(),percentiles:lines.find(line=>line.includes('Percentiles:'))};
 }
 return {label,unavailable:true};
}
async function measure(epoch) {
 const measurements=[];
 const duration=20000,target='item:create:precision_mechanism';
 const mcp=new Client({name:'v11b-recipe-benchmark',version:'1'});
 await mcp.connect(new StdioClientTransport({command:process.execPath,args:[path.join(repo,'mcp-server/dist/index.js')],env:{...process.env,MCPFABRIC_URL:`http://127.0.0.1:${port}`,MCPFABRIC_TOKEN:token,MCPFABRIC_TOOLSETS:'world,readonly',MECHAGENT_EXPERIMENTAL_RECIPES:'true'},stderr:'ignore'}));
 try {
  for(const [label,tool,params] of [['idle',null,{}],['inspect','inspect_process_recipe',{epoch,recipeId:'create:mixing/brass_ingot'}],['find','find_production_recipes',{epoch,target}],['graph','query_recipe_graph',{epoch,target,depth:6,maxRoutes:128}]]) {
   const before=await tickSample(`${label}-start`),start=performance.now(),times=[];
   if(!tool)await sleep(duration);
   else while(performance.now()-start<duration) {
    const sent=performance.now();const result=await mcp.callTool({name:tool,arguments:params});assert.ok(!result.isError);times.push(performance.now()-sent);await sleep(100);
   }
   const wallMs=performance.now()-start,after=await tickSample(label);
   times.sort((a,b)=>a-b);
   const percentile=p=>times.length?times[Math.ceil(p*times.length)-1]:null;
   const effectiveTps=before.gameTick!=null&&after.gameTick!=null?(after.gameTick-before.gameTick)*1000/(after.wallMs-before.wallMs):null;
   measurements.push({label,transport:'mcp-stdio',wallMs,samples:times.length,p50:percentile(.5),p95:percentile(.95),p99:percentile(.99),max:times.at(-1)??null,effectiveTps,before,after});
  }
 }finally {await mcp.close();}
 await fs.writeFile(path.join(results,'performance.json'),JSON.stringify(measurements,null,2));
}
let failure;
try{
 const initial=await ready();console.log(JSON.stringify({runId,initial}));
 if(brassThroughput) {
  const {checkBrassThroughput}=await import('./verify-brass-throughput.mjs');
  await checkBrassThroughput({config,token,epoch:initial.epoch,results,child,tickSample});
 } else {
 if(planner)await checkPlanner({config,token,epoch:initial.epoch,noCreate,results});
 if(provenance)await checkProvenance({config,token,epoch:initial.epoch,noCreate,results,child,tickSample,closure,leaseIntent});
 if(!provenance&&execution)await checkExecution({config,token,epoch:initial.epoch,noCreate,results,child,tickSample});
 if(!execution && feasibility)await checkDedicated({config,token,epoch:initial.epoch,noCreate,results,child,tickSample});
 if(benchmark)await measure(initial.epoch);
 if(large) {
  assert.equal(initial.index_status,'ready');assert.equal(initial.active_recipe_count,initial.decoded);assert.ok(initial.decoded>=17000);
  const target='item:minecraft:brick';
  const first=await rpc('experimental.recipeFind',{epoch:initial.epoch,target,limit:3});assert.equal(first.ok,true);assert.ok(first.result.total>=14000);assert.ok(first.result.nextOffset);
  const next=await rpc('experimental.recipeFind',{epoch:initial.epoch,target,offset:first.result.nextOffset,limit:3});assert.equal(next.ok,true);
  assert.equal(new Set([...first.result.recipes,...next.result.recipes].map(r=>r.id)).size,6);
 }
 if(execution||provenance||planner) {
  // The dedicated execution function owns its scenario and MCP checks.
 } else if(noCreate) {
  assert.equal(initial.decoder_contracts.create_status,'create_not_loaded');
  const recipe=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'minecraft:iron_ingot_from_iron_block'});assert.equal(recipe.ok,true);
  assert.ok(recipe.result.recipe.outputs.some(o=>o.resource==='item:minecraft:iron_ingot'&&o.amount===9));
  const vanillaGraph=await rpc('experimental.recipeGraph',{epoch:initial.epoch,target:'item:minecraft:iron_ingot',maxRoutes:16});assert.equal(vanillaGraph.ok,true);
 } else if(fullpack) {
  await rpc('info.environmentCapabilities');
  const found=await rpc('experimental.recipeFind',{epoch:initial.epoch,target:'item:create:precision_mechanism'});assert.equal(found.ok,true);assert.ok(found.result.total>0,'fullpack precision production must have actual decoded routes');
  for(const recipe of found.result.recipes)await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:recipe.id});
  const graph=await rpc('experimental.recipeGraph',{epoch:initial.epoch,target:'item:create:precision_mechanism',depth:6,maxRoutes:128});assert.equal(graph.ok,true);
 } else {
 const routes=await rpc('experimental.recipeFind',{epoch:initial.epoch,target:'item:create:precision_mechanism'});assert.equal(routes.ok,true);
 if(!kubejs)assert.ok(routes.result.recipes.some(r=>r.id==='create:sequenced_assembly/precision_mechanism'),'native precision route must not disappear');
 else {
  assert.ok(!routes.result.recipes.some(r=>r.id==='create:sequenced_assembly/precision_mechanism'));
  const inspected=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'probe:kube_precision'});
  const modified=routes.result.recipes.find(r=>r.id==='probe:kube_precision');assert.ok(modified,'KubeJS producer must exist: '+JSON.stringify(inspected));
  assert.ok(modified.inputs[0].alternatives.includes('item:minecraft:stone'));
  assert.ok(modified.outputs.some(o=>o.resource==='item:create:precision_mechanism'));
  const overridden=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'minecraft:iron_ingot_from_iron_block'});
  assert.ok(overridden.result.recipe.inputs[0].alternatives.includes('item:minecraft:dirt'));
  assert.ok(overridden.result.recipe.outputs.some(o=>o.resource==='item:create:precision_mechanism'));
  const dynamic=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'probe:dynamic_output'});assert.equal(dynamic.ok,true);assert.equal(dynamic.result.recipe.status,'dynamic');assert.equal(dynamic.result.recipe.outputs.length,0);
  const diamond=await rpc('experimental.recipeFind',{epoch:initial.epoch,target:'item:minecraft:diamond'});assert.ok(!diamond.result.recipes.some(r=>r.id==='probe:dynamic_output'));
  const customPress=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'probe:kube_pressing'});assert.equal(customPress.ok,true);
  assert.equal(customPress.result.recipe.conditions.machine_category,'mechanical_press');assert.equal(customPress.result.recipe.outputs[0].amount,2);
 }
 const filling=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'create:filling/honey_bottle'});assert.equal(filling.ok,true);
 assert.ok(filling.result.recipe.inputs.some(i=>i.amount===250&&i.alternatives.includes('fluid:create:honey')),'250mB honey input');
 const emptying=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'create:emptying/honey_bottle'});assert.equal(emptying.ok,true);
 assert.ok(emptying.result.recipe.outputs.some(o=>o.resource==='fluid:create:honey'&&o.amount===250));
 const milling=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'create:milling/wheat'});assert.equal(milling.ok,true);
 assert.equal(milling.result.recipe.outputs.length,3);assert.ok(milling.result.recipe.outputs.some(o=>o.probability===0.25&&o.amount===2));
 assert.equal(milling.result.recipe.conditions.output_probability_model,'independent_per_item_bernoulli');
 const mixing=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:'create:mixing/brass_ingot'});assert.equal(mixing.ok,true);assert.equal(mixing.result.recipe.conditions.heat,'HEATED');
 const graph=await rpc('experimental.recipeGraph',{epoch:initial.epoch,target:'item:create:precision_mechanism',depth:4,maxRoutes:64});assert.equal(graph.ok,true);
 if(!kubejs) {
  const probability=graph.result.probability_analysis.find(r=>r.recipe==='create:sequenced_assembly/precision_mechanism');
  assert.equal(probability.expectedAttemptsToReachTarget,1.25);
  assert.equal(probability.expectedConsumables['item:create:cogwheel'],6.25);
 }
 const started=await rpc('experimental.recipeGraph',{epoch:initial.epoch,target:'item:create:precision_mechanism',mode:'start'});assert.equal(started.ok,true);
 const pageArgs={epoch:initial.epoch,mode:'page',job:started.result.job,offset:0,limit:1};let page;
 for(let i=0;i<100;i++){page=await rpc('experimental.recipeGraph',pageArgs);if(page.result.status!=='pending')break;await sleep(20);}
 assert.equal(page.result.status,'complete');assert.deepEqual(page.result,(await rpc('experimental.recipeGraph',pageArgs)).result);
 assert.equal((await rpc('experimental.recipeGraph',pageArgs,config.token)).result.status,'unavailable_or_expired');
 const cancelled=await rpc('experimental.recipeGraph',{epoch:initial.epoch,mode:'cancel',job:started.result.job});assert.equal(cancelled.result.cancelled,true);
 assert.equal((await rpc('experimental.recipeGraph',pageArgs)).result.status,'unavailable_or_expired');
 for(const recipe of routes.result.recipes) {
  const decoded=await rpc('experimental.recipeInspect',{epoch:initial.epoch,recipeId:recipe.id});
  if(recipe.type==='create:sequenced_assembly') {
   assert.equal(decoded.result.recipe.conditions.loops,'5');
   assert.ok(decoded.result.recipe.inputs.some(i=>i.amount===5&&i.alternatives.includes('item:create:cogwheel')));
  }
 }
 const pack=path.join(server,level,'datapacks/recipe-probe');await fs.mkdir(path.join(pack,'data/probe/recipe'),{recursive:true});
 await fs.writeFile(path.join(pack,'pack.mcmeta'),JSON.stringify({pack:{pack_format:48,description:'Isolated runtime recipe acceptance'}}));
 await fs.mkdir(path.join(pack,'data/probe/tags/item'),{recursive:true});
 const tagFile=path.join(pack,'data/probe/tags/item/feed.json');
 await fs.writeFile(tagFile,JSON.stringify({replace:true,values:['minecraft:dirt','minecraft:stone']}));
 const alternate=path.join(pack,'data/probe/recipe/alternate_precision.json');
 await fs.writeFile(alternate,JSON.stringify({type:'minecraft:crafting_shapeless',ingredients:[{tag:'probe:feed'}],result:{id:'create:precision_mechanism',count:2}}));
 child.stdin.write('reload\n');const changed=await ready(initial.epoch);
 const stale=await rpc('experimental.recipeFind',{epoch:initial.epoch,target:'item:create:precision_mechanism'});assert.equal(stale.error.code,'stale_epoch');
 const altered=await rpc('experimental.recipeFind',{epoch:changed.epoch,target:'item:create:precision_mechanism'});assert.ok(altered.result.recipes.some(r=>r.id==='probe:alternate_precision'));
 const added=altered.result.recipes.find(r=>r.id==='probe:alternate_precision');assert.deepEqual(added.inputs[0].tags,['probe:feed']);assert.equal(added.inputs[0].alternatives.length,2);
 await fs.writeFile(tagFile,JSON.stringify({replace:true,values:['minecraft:cobblestone']}));
 await fs.writeFile(alternate,JSON.stringify({type:'minecraft:crafting_shapeless',ingredients:[{tag:'probe:feed'}],result:{id:'create:precision_mechanism',count:3}}));
 child.stdin.write('reload\n');const replaced=await ready(changed.epoch);
 const replacement=await rpc('experimental.recipeInspect',{epoch:replaced.epoch,recipeId:'probe:alternate_precision'});
 assert.equal(replacement.result.recipe.outputs[0].amount,3);assert.deepEqual(replacement.result.recipe.inputs[0].alternatives,['item:minecraft:cobblestone']);
 await fs.unlink(alternate);child.stdin.write('reload\n');const removed=await ready(replaced.epoch);
 const afterRemoval=await rpc('experimental.recipeFind',{epoch:removed.epoch,target:'item:create:precision_mechanism'});assert.equal(afterRemoval.result.total,routes.result.total);
 const cached=await rpc('experimental.recipeInspect',{epoch:removed.epoch,recipeId:'create:mixing/brass_ingot'});assert.equal(cached.ok,true);
 assert.ok((await rpc('experimental.recipeCapabilities')).result.metrics.inspect_cache_hits>0,'exact recipe reads should hit the ready snapshot');
 console.log(JSON.stringify({runId,epochChanged:true,originalRoutes:routes.result.total,alteredRoutes:altered.result.total}));
 }
 assert.ok(!log.includes('PROBE_DYNAMIC_CALLBACK_EXECUTED'),'decoder must not execute result callbacks');
 }
}catch(error){failure={name:error.name,message:error.message,stack:error.stack};console.error(error.message);}
finally{
 if(!exited)child.stdin.write('stop\n');
 const timer=setTimeout(()=>child.kill(),30000);const outcome=await done;clearTimeout(timer);
 await fs.writeFile(path.join(results,'server.log'),log);
 await fs.writeFile(path.join(results,'rpc.json'),JSON.stringify(records,null,2));
 await fs.writeFile(path.join(results,'manifest.json'),JSON.stringify({runId,level,brassThroughput,kubejs,noCreate,fullpack,large,benchmark,feasibility,execution,provenance,mods,sources,outcome,failure},null,2));
 console.log(JSON.stringify({results,outcome,failure}));
}
if(failure)process.exitCode=1;
