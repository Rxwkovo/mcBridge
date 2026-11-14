import fs from 'node:fs/promises';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { randomBytes, createHash } from 'node:crypto';
import assert from 'node:assert/strict';
import net from 'node:net';
const repo=process.cwd(), root=path.join(repo,'integration-test/v11b-recipes'), server=path.join(root,'server');
const runId=new Date().toISOString().replace(/\D/g,'').slice(0,14)+'-'+randomBytes(3).toString('hex');
const results=path.join(root,'runs',runId);await fs.mkdir(results,{recursive:true});
const token=randomBytes(32).toString('hex'), port=25671, level='recipe-test-'+runId;
for(const candidate of [25571,port])await new Promise((resolve,reject)=>{const socket=net.createServer();socket.once('error',reject);socket.listen(candidate,'127.0.0.1',()=>socket.close(resolve));});
const original=path.join(repo,'integration-test/v11a-hardening/server');
const kubejs=process.argv.includes('--kubejs');
if(kubejs) {
 for(const name of ['kubejs-neoforge-2101.7.2-build.368.jar','rhino-2101.2.7-build.85.jar','architectury-13.0.8-neoforge.jar'])await fs.copyFile(path.join(repo,'integration-test/instance/mods',name),path.join(server,'mods',name));
 await fs.mkdir(path.join(server,'kubejs/server_scripts'),{recursive:true});
 await fs.writeFile(path.join(server,'kubejs/server_scripts/recipe_probe.js'),`ServerEvents.recipes(event => {
 event.remove({id: 'create:sequenced_assembly/precision_mechanism'});
 event.shapeless(Item.of('create:precision_mechanism', 2), ['minecraft:stone']).id('probe:kube_precision');
 event.replaceInput({id: 'minecraft:iron_ingot_from_iron_block'}, 'minecraft:iron_block', 'minecraft:dirt');
 event.replaceOutput({id: 'minecraft:iron_ingot_from_iron_block'}, 'minecraft:iron_ingot', 'create:precision_mechanism');
});\n`);
} else {
 // Remove only this harness's prior optional dependencies and script from its isolated directory.
 for(const name of ['kubejs-neoforge-2101.7.2-build.368.jar','rhino-2101.2.7-build.85.jar','architectury-13.0.8-neoforge.jar'])await fs.rm(path.join(server,'mods',name),{force:true});
 await fs.rm(path.join(server,'kubejs/server_scripts/recipe_probe.js'),{force:true});
}
for(const name of await fs.readdir(path.join(original,'mods')))if(name.endsWith('.jar')&&!name.includes('poc-experimental'))await fs.copyFile(path.join(original,'mods',name),path.join(server,'mods',name));
const jar=path.join(repo,'versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-1.0.0.jar');
await fs.copyFile(jar,path.join(server,'mods/bridge-experiment.jar'));
const mods={};for(const n of await fs.readdir(path.join(server,'mods')))mods[n]=createHash('sha256').update(await fs.readFile(path.join(server,'mods',n))).digest('hex');
await fs.writeFile(path.join(server,'eula.txt'),'eula=true\n');
await fs.writeFile(path.join(server,'server.properties'),`server-ip=127.0.0.1\nserver-port=25571\nlevel-name=${level}\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nmax-players=1\ngenerate-structures=false\nlevel-type=minecraft:flat\n`);
const config=JSON.parse(await fs.readFile(path.join(original,'config/mcpfabric.config.json'),'utf8'));
Object.assign(config,{host:'127.0.0.1',port,token:randomBytes(32).toString('hex'),readToken:token,requireAuth:true,enableRegistryRead:true,enableWorldWrite:false,enableCommands:false,enablePlayerControl:false});
await fs.writeFile(path.join(server,'config/mcpfabric.config.json'),JSON.stringify(config));
const java=path.join(repo,'.gradle-user/jdks/eclipse_adoptium-21-amd64-windows.2/bin/java.exe');
let log='',exited=false;const child=spawn(java,['-Xmx2G','-Dmechagent.experimentalRecipeIntelligence=true','-Duser.home='+server,'@libraries/net/neoforged/neoforge/21.1.248/win_args.txt','nogui'],{cwd:server,windowsHide:true,stdio:['pipe','pipe','pipe']});
const done=new Promise((resolve,reject)=>{child.once('error',reject);child.once('exit',(code,signal)=>{exited=true;resolve({code,signal});});});
for(const stream of [child.stdout,child.stderr])stream.on('data',d=>{log+=d;});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let records=[];
async function rpc(method,params={},credential=token){const start=performance.now();const response=await fetch(`http://127.0.0.1:${port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+credential},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});const body=await response.json();records.push({method,params,http:response.status,ms:performance.now()-start,body});return body;}
async function ready(oldEpoch){for(let i=0;i<480;i++){if(exited)throw Error('server exited');try{const r=await rpc('experimental.recipeCapabilities');if(r.ok&&['ready','partial','truncated'].includes(r.result.index_status)&&r.result.epoch!==oldEpoch)return r.result;}catch(error){if(exited)throw error;}await sleep(500);}throw Error('index readiness timeout');}
let failure;
try{
 const initial=await ready();console.log(JSON.stringify({runId,initial}));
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
 console.log(JSON.stringify({runId,epochChanged:true,originalRoutes:routes.result.total,alteredRoutes:altered.result.total}));
}catch(error){failure={name:error.name,message:error.message,stack:error.stack};console.error(error.message);}
finally{
 if(!exited)child.stdin.write('stop\n');
 const timer=setTimeout(()=>child.kill(),30000);const outcome=await done;clearTimeout(timer);
 await fs.writeFile(path.join(results,'server.log'),log);
 await fs.writeFile(path.join(results,'rpc.json'),JSON.stringify(records,null,2));
 const sources={};for(const directory of ['recipes','neoforge'])for(const n of await fs.readdir(path.join(repo,'src/main/java/dev/mcpfabric',directory))){if(!n.endsWith('.java')||(directory==='neoforge'&&!n.includes('Recipe')&&!n.includes('Entrypoint')))continue;const rel=`src/main/java/dev/mcpfabric/${directory}/${n}`;sources[rel]=createHash('sha256').update(await fs.readFile(path.join(repo,rel))).digest('hex');}
 await fs.writeFile(path.join(results,'manifest.json'),JSON.stringify({runId,level,kubejs,mods,sources,outcome,failure},null,2));
 console.log(JSON.stringify({results,outcome,failure}));
}
if(failure)process.exitCode=1;
