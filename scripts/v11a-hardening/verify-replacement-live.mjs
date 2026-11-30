import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));
if(!c.requireAuth||!c.readToken)throw Error('isolated authentication required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let ready=false,fixture;
while(Date.now()-started<90000){try{const st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));ready=true;break;}}catch{}await sleep(250);}if(!ready)throw Error('fixture missing');
async function call(method,params={}){const r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+c.readToken},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
async function retry(method,params={}){for(let i=0;i<60;i++){const value=await call(method,params);if(value.ok)return value;assert.ok(['budget_exhausted','chunk_unloaded'].includes(value.error.code));await sleep(60);}throw Error('request remained unavailable');}
const session=(await retry('experimental.probeOpen')).result.session, pos={session,dimension:fixture.snapshot.dimension,x:fixture.snapshot.x,y:fixture.snapshot.y,z:fixture.snapshot.z};
const pending=await retry('experimental.probeCreate',pos), complete=await retry('experimental.probeCreate',pos);assert.equal(pending.ok,true);assert.equal(complete.ok,true);
let first;for(let i=0;i<30;i++){first=await call('experimental.probeNext',{session,job:pending.result.job,sequence:0});if(first.result.status!=='budget_exhausted')break;await sleep(60);}assert.equal(first.result.status,'partial');
let page,sequence=0;for(let i=0;i<60;i++){page=await call('experimental.probeNext',{session,job:complete.result.job,sequence});if(page.result.status==='complete')break;if(page.result.status==='budget_exhausted')await sleep(60);else {assert.equal(page.result.status,'partial');sequence=page.result.next_sequence;}}
assert.equal(page.result.status,'complete');const snapshot=page.result.snapshot_id;assert.ok(snapshot);
const before=await call('experimental.probeSnapshot',{session,snapshot});assert.equal(before.result.cache_status,'cached');
await fs.writeFile('server/replace-block.trigger','replace isolated test block');
let after;for(let i=0;i<100;i++){await sleep(100);after=await call('experimental.probeSnapshot',{session,snapshot});if(after.result.status==='unavailable'||after.result.status==='stale_or_unavailable')break;}
assert.ok(['unavailable','stale_or_unavailable'].includes(after.result.status));
const replay=await call('experimental.probeNext',{session,job:pending.result.job,sequence:0});assert.equal(replay.result.status,'invalidated');
const next=await call('experimental.probeNext',{session,job:pending.result.job,sequence:1});assert.equal(next.result.status,'invalidated');
await call('experimental.probeClose',{session});
const result={snapshot_before:before.result.cache_status,snapshot_after:after.result.status,replay_after:replay.result.status,pending_job_after:next.result.status};
await fs.writeFile('rpc-replacement-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
