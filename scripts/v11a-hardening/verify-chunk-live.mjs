import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));
if(!c.requireAuth||!c.readToken)throw Error('isolated authentication required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let ready=false;
while(Date.now()-started<90000){try{const st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){ready=true;break;}}catch{}await sleep(250);}if(!ready)throw Error('fixture missing');
async function call(method,params={}){const r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+c.readToken},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
async function retry(method,params={}){for(let i=0;i<60;i++){const value=await call(method,params);if(value.ok)return value;assert.ok(['budget_exhausted','chunk_unloaded'].includes(value.error.code));await sleep(60);}throw Error('request remained unavailable');}
const session=(await retry('experimental.probeOpen')).result.session, pos={session,dimension:'minecraft:overworld',x:1280,y:100,z:1280};
const pending=await retry('experimental.probeCreate',pos), complete=await retry('experimental.probeCreate',pos);assert.equal(pending.ok,true);assert.equal(complete.ok,true);
let first;for(let i=0;i<30;i++){first=await call('experimental.probeNext',{session,job:pending.result.job,sequence:0});if(first.result.status!=='budget_exhausted')break;await sleep(60);}assert.equal(first.result.status,'partial');
let page,sequence=0;for(let i=0;i<60;i++){page=await call('experimental.probeNext',{session,job:complete.result.job,sequence});if(page.result.status==='complete')break;if(page.result.status==='budget_exhausted')await sleep(60);else {assert.equal(page.result.status,'partial');sequence=page.result.next_sequence;}}
assert.equal(page.result.status,'complete');const snapshot=page.result.snapshot_id;assert.ok(snapshot);
const before=await call('experimental.probeSnapshot',{session,snapshot});assert.equal(before.result.cache_status,'cached');
await fs.writeFile('server/unload-chunk.trigger','release isolated test ticket');
let after;for(let i=0;i<100;i++){await sleep(100);after=await call('experimental.probeSnapshot',{session,snapshot});if(after.result.status==='unavailable'||after.result.status==='stale_or_unavailable')break;}
assert.ok(['unavailable','stale_or_unavailable'].includes(after.result.status));
const replay=await call('experimental.probeNext',{session,job:pending.result.job,sequence:0});assert.equal(replay.result.status,'chunk_unloaded');
const next=await call('experimental.probeNext',{session,job:pending.result.job,sequence:1});assert.equal(next.result.status,'chunk_unloaded');
let createWhileUnloaded;for(let i=0;i<20;i++){createWhileUnloaded=await call('experimental.probeCreate',pos);if(createWhileUnloaded.error?.code!=='budget_exhausted')break;await sleep(60);}assert.equal(createWhileUnloaded.error.code,'chunk_unloaded');
await fs.writeFile('server/reload-chunk.trigger','reload isolated test chunk');
let fresh;for(let i=0;i<80;i++){await sleep(100);fresh=await call('experimental.probeCreate',pos);if(fresh.ok)break;}assert.equal(fresh.ok,true);
const newPage=await call('experimental.probeNext',{session,job:fresh.result.job,sequence:0});assert.equal(newPage.result.status,'partial');
const oldAfterReload=await call('experimental.probeNext',{session,job:pending.result.job,sequence:1});assert.equal(oldAfterReload.result.status,'chunk_unloaded');
const oldSnapshotAfterReload=await call('experimental.probeSnapshot',{session,snapshot});assert.equal(oldSnapshotAfterReload.result.status,'unavailable');
await call('experimental.probeClose',{session});
const result={snapshot_before:before.result.cache_status,snapshot_after:after.result.status,replay_after:replay.result.status,pending_job_after:next.result.status,create_while_unloaded:createWhileUnloaded.error.code,new_job_after_reload:newPage.result.status,old_job_after_reload:oldAfterReload.result.status,old_snapshot_after_reload:oldSnapshotAfterReload.result.status};
await fs.writeFile('rpc-chunk-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
