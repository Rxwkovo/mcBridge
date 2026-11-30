import {spawn} from 'node:child_process';import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const file='server/config/mcpfabric.config.json', original=await fs.readFile(file), config=JSON.parse(original);if(!config.requireAuth||!config.readToken)throw Error('isolated auth required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
async function run(version){
  config.capabilityProbeRules=[{modId:'minecraft',version,blockId:'minecraft:chest',capability:'item',decision:'DISABLED'}];await fs.writeFile(file,JSON.stringify(config,null,2));
  const started=Date.now(),child=spawn(process.execPath,['run-isolated.mjs','--enable-hardening-rpc'],{stdio:['ignore','pipe','pipe'],windowsHide:true});let output='';child.stdout.on('data',d=>output+=d);child.stderr.on('data',d=>output+=d);
  const done=new Promise((resolve,reject)=>{child.once('error',reject);child.once('close',code=>code===0?resolve(JSON.parse(output)):reject(Error('isolated run failed')));});
  try{
    let fixture;for(let i=0;i<400;i++){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=started-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));break;}}catch{}await sleep(250);}if(!fixture)throw Error('fixture missing');
    async function call(method,params={}){const r=await fetch(`http://127.0.0.1:${config.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+config.readToken},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return await r.json();}
    async function retry(method,params={}){for(let i=0;i<30;i++){const value=await call(method,params);if(value.ok)return value;assert.equal(value.error.code,'budget_exhausted');await sleep(60);}throw Error('creation budget stayed exhausted');}
    const open=await retry('experimental.probeOpen');assert.equal(open.ok,true);const session=open.result.session,p=fixture.snapshot;
    const created=await retry('experimental.probeCreate',{session,dimension:p.dimension,x:p.x,y:p.y,z:p.z+3});assert.equal(created.ok,true);
    const page=await call('experimental.probeNext',{session,job:created.result.job,sequence:0});assert.equal(page.ok,true);assert.equal(page.result.block_id,'minecraft:chest');
    const result={version,actual_block_version:page.result.block_owner.version,status:page.result.views[0].status,reason:page.result.views[0].reason??null};
    await call('experimental.probeClose',{session});result.run=(await done).runId;return result;
  } catch(error){child.kill();await done.catch(()=>{});throw error;}
}
try{
  const exact=await run('1.21.1'),mismatch=await run('1.21.2');assert.equal(exact.actual_block_version,'1.21.1');assert.equal(exact.status,'policy_denied');assert.equal(exact.reason,'disabled_by_policy');assert.notEqual(mismatch.status,'policy_denied');
  const result={exact,mismatch};await fs.writeFile('rpc-policy-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
} finally {await fs.writeFile(file,original);}
