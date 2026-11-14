import fs from 'node:fs/promises';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
import assert from 'node:assert/strict';
const started=Date.now(), config=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));
if(!config.requireAuth || !config.readToken || config.accessMode!=='READ_ONLY')throw Error('isolated read-only authentication required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
let fixture;
while(Date.now()-started<90000){
  try { const st=await fs.stat('server/v11-probe-fixture.json'); if(st.mtimeMs>=runStarted-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));break;} } catch {}
  await sleep(250);
}
if(!fixture)throw Error('fresh fixture did not appear');
const endpoint=`http://127.0.0.1:${config.port}/rpc`;
async function call(method,params={},token=config.readToken){
  const response=await fetch(endpoint,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+token},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});
  const value=await response.json();return {http:response.status,...value};
}
async function retryUnavailable(method,params={}){let value;for(let i=0;i<20;i++){value=await call(method,params);if(value.ok)return value;assert.equal(value.error.code,'budget_exhausted');await sleep(60);}throw Error('request remained unavailable');}
const bad=await call('experimental.probeOpen',{},'invalid');assert.equal(bad.http,401);
const a=await retryUnavailable('experimental.probeOpen'),b=await retryUnavailable('experimental.probeOpen');assert.equal(a.ok,true);assert.equal(b.ok,true);
const sa=a.result.session,sb=b.result.session;assert.notEqual(sa,sb);
const p=fixture.snapshot;
const created=await retryUnavailable('experimental.probeCreate',{session:sa,dimension:p.dimension,x:p.x,y:p.y,z:p.z});assert.equal(created.ok,true);
const job=created.result.job;const stolen=await call('experimental.probeNext',{session:sb,job,sequence:0});assert.equal(stolen.result.status,'unavailable');
const otherCredential=await call('experimental.probeNext',{session:sa,job,sequence:0},config.token);assert.equal(otherCredential.result.status,'unauthorized');
const future=await call('experimental.probeNext',{session:sa,job,sequence:1});assert.equal(future.result.status,'invalid_sequence');
const pair=await Promise.all([call('experimental.probeNext',{session:sa,job,sequence:0}),call('experimental.probeNext',{session:sa,job,sequence:0})]);const next=pair[0];assert.equal(next.result.status,'partial');assert.equal(pair[1].result.tick,next.result.tick);assert.ok(pair.some(x=>x.result.replayed===true));
const retry=await call('experimental.probeNext',{session:sa,job,sequence:0});assert.equal(retry.result.replayed,true);assert.equal(retry.result.tick,next.result.tick);
const skipped=await call('experimental.probeNext',{session:sa,job,sequence:2});assert.equal(skipped.result.status,'invalid_sequence');
const cancelled=await call('experimental.probeCancel',{session:sa,job});assert.equal(cancelled.result.cancelled,true);
const second=await retryUnavailable('experimental.probeCreate',{session:sa,dimension:p.dimension,x:p.x,y:p.y,z:p.z});assert.equal(second.ok,true);
let last,sequence=0;for(let i=0;i<60;i++){last=await call('experimental.probeNext',{session:sa,job:second.result.job,sequence});assert.equal(last.ok,true);if(last.result.status==='complete')break;if(last.result.status==='budget_exhausted')await sleep(60);else {assert.equal(last.result.status,'partial');sequence=last.result.next_sequence;}}
assert.equal(last.result.status,'complete');assert.ok(last.result.snapshot_id);
const lastRetry=await call('experimental.probeNext',{session:sa,job:second.result.job,sequence});assert.equal(lastRetry.result.replayed,true);assert.equal(lastRetry.result.snapshot_id,last.result.snapshot_id);
const snapshot=await call('experimental.probeSnapshot',{session:sa,snapshot:last.result.snapshot_id});assert.equal(snapshot.result.cache_status,'cached');assert.equal(snapshot.result.views.length,21);assert.equal(snapshot.result.atomicity,'non_atomic');
const stolenSnapshot=await call('experimental.probeSnapshot',{session:sb,snapshot:last.result.snapshot_id});assert.equal(stolenSnapshot.result.status,'unavailable');
const closed=await call('experimental.probeClose',{session:sa});assert.equal(closed.result.closed,true);
const after=await call('experimental.probeCreate',{session:sa,dimension:p.dimension,x:p.x,y:p.y,z:p.z});assert.equal(after.ok,false);
await call('experimental.probeClose',{session:sb});
const result={invalid_token_http:bad.http,distinct_sessions:true,cross_session:stolen.result.status,cross_credential:otherCredential.result.status,first_page:next.result.status,concurrent_retry_replayed:pair.some(x=>x.result.replayed===true),retry_replayed:retry.result.replayed,cancelled:cancelled.result.cancelled,cached_views:snapshot.result.views.length,cross_session_snapshot:stolenSnapshot.result.status,closed:closed.result.closed,reuse_closed_rejected:!after.ok,sample_tick:next.result.tick};
await fs.writeFile('rpc-hardening-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
