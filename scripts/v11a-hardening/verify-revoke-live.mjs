import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));
if(!c.requireAuth||!c.readToken||!c.token||c.token===c.readToken)throw Error('distinct test credentials required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let fixture;
while(Date.now()-started<90000){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));break;}}catch{}await sleep(250);}
if(!fixture)throw Error('fresh fixture missing');
async function call(method,params={},token=c.readToken){let r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+token},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
async function retry(method,params={}){for(let i=0;i<30;i++){const r=await call(method,params);if(r.ok)return r;assert.equal(r.error.code,'budget_exhausted');await sleep(60);}throw Error('creation budget stayed exhausted');}
const opened=await retry('experimental.probeOpen');assert.equal(opened.ok,true);const session=opened.result.session,p=fixture.snapshot;
const job=await retry('experimental.probeCreate',{session,dimension:p.dimension,x:p.x,y:p.y,z:p.z});assert.equal(job.ok,true);
await fs.writeFile('server/revoke-read-token.trigger','revoke only in isolated JVM');
let after;for(let i=0;i<50;i++){await sleep(100);after=await call('experimental.probeNext',{session,job:job.result.job,sequence:0});if(after.http===401)break;}
assert.equal(after.http,401);
const other=await call('experimental.probeNext',{session,job:job.result.job,sequence:0},c.token);assert.equal(other.result.status,'unauthorized');
let stats;for(let i=0;i<50;i++){try{const st=await fs.stat('server/v11a-revoke-observation.json');if(st.mtimeMs>=runStarted-1000){stats=JSON.parse(await fs.readFile('server/v11a-revoke-observation.json','utf8'));break;}}catch{}await sleep(100);}
assert.ok(stats);assert.equal(stats.sessions,0);assert.equal(stats.jobs,0);assert.equal(stats.tracked_listeners,0);
const result={initial_read_authorized:true,after_revocation_http:after.http,full_token_cannot_adopt_session:other.result.status,post_revocation:stats};
await fs.writeFile('rpc-revoke-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
