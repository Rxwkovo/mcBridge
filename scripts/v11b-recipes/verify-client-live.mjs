import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { Client } from '../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js';
import { StdioClientTransport } from '../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/stdio.js';
import { checkPrecision } from './verify-feasibility.mjs';
import { checkPlanner } from './verify-planner.mjs';
const gameArg=process.argv.find(arg=>arg.startsWith('--game-dir='));
const game=path.resolve(gameArg?.slice('--game-dir='.length)??'integration-test/production-client/.minecraft/versions/Mechanomania');
const relative=path.relative(path.resolve('integration-test'),await fs.realpath(game));
if(!relative||relative.startsWith('..')||path.isAbsolute(relative))throw Error('Expected an isolated integration-test game directory');
const config=JSON.parse((await fs.readFile(path.join(game,'config/mcpfabric.config.json'),'utf8')).replace(/^\uFEFF/,''));
if(config.host!=='127.0.0.1'||!config.requireAuth||!config.readToken||config.enableWorldWrite||config.enableCommands||config.enablePlayerControl)throw Error('Unsafe isolated client configuration');
const planner=process.argv.includes('--planner');
const provenance=planner||process.argv.includes('--provenance');
const execution=provenance||process.argv.includes('--execution');
const feasibility=execution||process.argv.includes('--feasibility');
const results=path.resolve(planner?'integration-test/v11f-client/runs':provenance?'integration-test/v11e-client/runs':execution?'integration-test/v11d-client/runs':feasibility?'integration-test/v11c-client/runs':'integration-test/v11b-client/runs',new Date().toISOString().replace(/\D/g,'').slice(0,14)+'-'+randomBytes(3).toString('hex'));await fs.mkdir(results,{recursive:true});
const requireComplete=process.argv.includes('--require-complete');
const scanCatalog=process.argv.includes('--catalog');
const client=new Client({name:'v11b-readonly-acceptance',version:'1'});
const transport=new StdioClientTransport({command:process.execPath,args:[path.resolve('mcp-server/dist/index.js')],env:{...process.env,MCPFABRIC_URL:`http://127.0.0.1:${config.port}`,MCPFABRIC_TOKEN:config.readToken,MCPFABRIC_TOOLSETS:'world,readonly',MECHAGENT_EXPERIMENTAL_RECIPES:'true',MECHAGENT_EXPERIMENTAL_PRODUCTION:String(feasibility),MECHAGENT_EXPERIMENTAL_EXECUTION:String(execution),MECHAGENT_EXPERIMENTAL_PROVENANCE:String(provenance),MECHAGENT_EXPERIMENTAL_LOGISTICS_CLOSURE:String(planner),MECHAGENT_EXPERIMENTAL_FACTORY_PLANNER:String(planner)},stderr:'ignore'});
let records=[],failure;
async function call(name,args={}){const start=performance.now();const response=await client.callTool({name,arguments:args});records.push({name,args,ms:performance.now()-start,response});await fs.writeFile(path.join(results,'mcp.json'),JSON.stringify(records,null,2));return response;}
async function budgetedCall(name,args){
 for(let tries=0;tries<20;tries++){
  const value=await call(name,args);
  if(value.structuredContent?.status!=='budget_exhausted')return value;
  await new Promise(resolve=>setTimeout(resolve,100));
 }
 throw Error('World-read budget did not reopen');
}
try {
 await client.connect(transport);
 const tools=await client.listTools();assert.ok(tools.tools.some(t=>t.name==='query_recipe_graph'));
 let cap;
 for(let i=0;i<600;i++){const r=await call('get_recipe_decoder_capabilities');if(!r.isError&&['ready','partial','truncated'].includes(r.structuredContent?.index_status)){cap=r.structuredContent;break;}await new Promise(resolve=>setTimeout(resolve,1000));}
 assert.ok(cap,'integrated world index did not become ready');
 if(planner)await checkPlanner({config,token:config.readToken,epoch:cap.epoch,results,fullpack:true,client});
 await call('get_status');await call('get_environment_capabilities');
 const found=await call('find_production_recipes',{epoch:cap.epoch,target:'item:create:precision_mechanism'});assert.ok(!found.isError);assert.ok(found.structuredContent.total>0);
 const compressed=await call('inspect_process_recipe',{epoch:cap.epoch,recipeId:'create_compressed:mechanism'});
 assert.ok(!compressed.isError,'Create Compressed dismantling recipe must exist on the active server');
 assert.ok(compressed.structuredContent.recipe.outputs.some(output=>output.resource==='item:create:precision_mechanism'&&output.amount===9));
 const compression=await call('inspect_process_recipe',{epoch:cap.epoch,recipeId:'create_compressed:mechanism_block'});
 assert.ok(!compression.isError);assert.equal(compression.structuredContent.recipe.inputs.filter(i=>i.alternatives.includes('item:create:precision_mechanism')).reduce((sum,i)=>sum+i.amount,0),9);
 const brass=await call('inspect_process_recipe',{epoch:cap.epoch,recipeId:'kubejs:sequenced_assembly/precision_mechanism'});
 assert.ok(!brass.isError);
 assert.ok(brass.structuredContent.recipe.inputs.some(i=>i.alternatives.includes('item:create:precision_mechanism')));
 assert.ok(brass.structuredContent.recipe.outputs.some(o=>o.resource==='item:createages:brass_machine'));
 assert.ok(!brass.structuredContent.recipe.outputs.some(o=>o.resource==='item:create:precision_mechanism'));
 if(requireComplete) {
  assert.equal(cap.index_status,'ready');assert.equal(cap.decoded,cap.active_recipe_count);
  assert.ok(found.structuredContent.recipes.some(recipe=>recipe.id==='create_compressed:mechanism'),'complete reverse index must include dismantling');
 }
 for(const recipe of found.structuredContent.recipes)await call('inspect_process_recipe',{epoch:cap.epoch,recipeId:recipe.id});
 for(const recipeId of ['minecraft:iron_ingot_from_smelting_iron_ore','create:mixing/brass_ingot','create:pressing/iron_ingot','create:crushing/iron_ore','create:milling/wheat','create:cutting/bamboo_planks','create:deploying/andesite_alloy','create:filling/honey_bottle','create:emptying/honey_bottle','create:compacting/blaze_cake']) {
  await call('inspect_process_recipe',{epoch:cap.epoch,recipeId});
 }
 const graph=await call('query_recipe_graph',{epoch:cap.epoch,target:'item:create:precision_mechanism',depth:6,maxRoutes:128});assert.ok(!graph.isError);
 if(provenance) {
  assert.ok(tools.tools.some(t=>t.name==='trace_material_provenance'));
  const positions=[76,75,74].map(y=>({x:-448,y,z:30}));
  const trace=args=>budgetedCall('trace_material_provenance',{epoch:cap.epoch,...args});
  const start=await trace({mode:'start',itemId:'create:iron_sheet',positions});
  assert.equal(start.structuredContent?.status,'watching');
  const handle=start.structuredContent.handle;
  const sample=await trace({mode:'read',handle});
  assert.equal(sample.structuredContent?.status,'sampled');
  const evidence=sample.structuredContent.evidence;
  assert.equal(evidence.topology.nodes[0].kind,'depot');
  assert.ok(evidence.topology.edges.some(edge=>edge.relation==='physical_adjacency'));
  assert.equal(evidence.delivery,'unknown');
  assert.equal(evidence.page.events.length,0);
  await trace({mode:'cancel',handle});
 }
 if(execution) {
  assert.ok(tools.tools.some(t=>t.name==='evaluate_execution_chain'));
  for(const recipeId of ['create:filling/honey_bottle','create:mechanical_crafting/crushing_wheel']) {
   const view=await budgetedCall('evaluate_execution_chain',{epoch:cap.epoch,mode:'start',recipeId,position:{x:-448,y:78,z:30}});
   assert.equal(view.structuredContent?.status,'unsupported_recipe_contract');
  }
  const press='create:pressing/iron_ingot';
  const start=await budgetedCall('evaluate_execution_chain',{epoch:cap.epoch,mode:'start',recipeId:press,position:{x:-448,y:78,z:30}});
  assert.equal(start.structuredContent?.status,'watching');
  const sample=await budgetedCall('evaluate_execution_chain',{epoch:cap.epoch,mode:'sample',handle:start.structuredContent.handle});
  assert.equal(sample.structuredContent?.evidence?.clock?.unit,'press_cycle_units');
  assert.equal(sample.structuredContent.evidence.processing,'unknown');
  await call('evaluate_execution_chain',{epoch:cap.epoch,mode:'cancel',handle:start.structuredContent.handle});
 }
 if(feasibility) {
  const checkedCall=async (name,args)=>{const result=await budgetedCall(name,args);assert.ok(!result.isError,JSON.stringify(result));return result.structuredContent;};
  const precision=await checkPrecision(checkedCall,cap.epoch,true);
  const press='create:pressing/iron_ingot', position={x:-448,y:78,z:30};
  const existing=await call('get_block',position);
  let world;
  if(existing.structuredContent?.id==='create:mechanical_press') {
   const evaluation=await checkedCall('evaluate_production_route',{epoch:cap.epoch,recipeId:press,positions:{[press]:position}});
   const kinetic=await checkedCall('inspect_create_kinetic',position);
   const evidence=evaluation.stages[0].observation?.checks.find(check=>check.condition==='power');
   assert.ok(evidence);
   assert.equal(evidence.observed.actualRpm,kinetic.rpm);
   assert.equal(evidence.observed.theoreticalRpm,kinetic.theoreticalRpm);
   world={position,evaluation,kinetic};
  } else world={position,observed:existing.structuredContent??existing.content,status:'reference_machine_unavailable'};
  const unfamiliar=[];
  for(const recipeId of ['create:filling/honey_bottle','kubejs:sequenced_assembly/precision_mechanism','create:compacting/blaze_cake','create:cutting/bamboo_planks','create:mechanical_crafting/crushing_wheel']) {
   const response=await call('evaluate_production_route',{epoch:cap.epoch,recipeId});
   unfamiliar.push({recipeId,result:response.structuredContent,error:response.isError??false});
  }
  await fs.writeFile(path.join(results,'feasibility.json'),JSON.stringify({precision,world,unfamiliar},null,2));
 }
 if(scanCatalog) {
  const activeIds=new Set();let offset=0;
  for(let page=0;page<656;page++) {
   const view=await client.callTool({name:'get_runtime_catalog',arguments:{kind:'recipe_ids',offset,limit:100}});
   assert.ok(!view.isError);const data=view.structuredContent;
   assert.ok(!data.truncatedAtOffsetLimit);
   for(const id of data.ids){assert.ok(!activeIds.has(id),'live recipe ID pages repeated an entry');activeIds.add(id);}
   if(data.nextOffset==null)break;
   assert.ok(data.nextOffset>offset);offset=data.nextOffset;
   await new Promise(resolve=>setTimeout(resolve,50));
  }
  const end=await call('get_recipe_decoder_capabilities');assert.equal(end.structuredContent.epoch,cap.epoch);
  assert.ok(activeIds.has('create_compressed:mechanism'));
  if(requireComplete)assert.equal(activeIds.size,cap.active_recipe_count);
  await fs.writeFile(path.join(results,'catalog.json'),JSON.stringify({epoch:cap.epoch,activeCount:activeIds.size,indexedCount:cap.decoded,ids:[...activeIds].sort()},null,2));
 }
}catch(error){failure={name:error.name,message:error.message};console.error(error.message);}
finally {
 await client.close();const mods={};for(const name of await fs.readdir(path.join(game,'mods')))if(name.endsWith('.jar'))mods[name]=createHash('sha256').update(await fs.readFile(path.join(game,'mods',name))).digest('hex');
 await fs.writeFile(path.join(results,'manifest.json'),JSON.stringify({mods,failure,readOnly:true,requireComplete,scanCatalog,gameDirectory:path.relative(process.cwd(),game)},null,2));console.log(JSON.stringify({results,failure}));
}
if(failure)process.exitCode=1;
