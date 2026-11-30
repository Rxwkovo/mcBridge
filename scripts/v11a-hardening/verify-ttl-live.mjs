import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));if(!c.requireAuth||!c.readToken)throw Error('isolated auth required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let fixture;while(Date.now()-started<90000){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));break;}}catch{}await sleep(250);}if(!fixture)throw Error('fixture missing');
async function call(method,params={}){let r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+c.readToken},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
async function retry(method,params={}){for(let i=0;i<30;i++){const r=await call(method,params);if(r.ok)return r;assert.equal(r.error.code,'budget_exhausted');await sleep(60);}throw Error('creation remained unavailable');}
const opened=await retry('experimental.probeOpen'),session=opened.result.session,p=fixture.snapshot;
const created=await retry('experimental.probeCreate',{session,dimension:p.dimension,x:p.x,y:p.y,z:p.z});assert.equal(created.ok,true);const before=Date.now();await sleep(30500);
const expired=await call('experimental.probeNext',{session,job:created.result.job,sequence:0});assert.equal(expired.result.status,'unauthorized');
await fs.writeFile('server/stats.trigger','snapshot isolated service counters');let stats;
for(let i=0;i<50;i++){try{let st=await fs.stat('server/v11a-stats-observation.json');if(st.mtimeMs>=before){stats=JSON.parse(await fs.readFile('server/v11a-stats-observation.json','utf8'));break;}}catch{}await sleep(100);}
assert.ok(stats);assert.equal(stats.sessions,0);assert.equal(stats.jobs,0);assert.equal(stats.tracked_listeners,0);
let result={elapsed_ms:Date.now()-before,after_expiry:expired.result.status,post_expiry:stats};await fs.writeFile('rpc-ttl-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
