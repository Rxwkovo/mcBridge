import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));if(!c.requireAuth||!c.readToken||!c.token||c.token===c.readToken)throw Error('distinct test credentials required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let fixture;while(Date.now()-started<90000){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));break;}}catch{}await sleep(250);}if(!fixture)throw Error('fixture missing');
async function call(method,params,token){let r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+token},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
let creationThrottles=0;async function retryCreate(method,params,token){let v;for(let i=0;i<20;i++){v=await call(method,params,token);if(v.ok)return v;assert.equal(v.error.code,'budget_exhausted');creationThrottles++;await sleep(60);}throw Error('creation remained unavailable');}
const owners=[];for(const token of [c.readToken,c.token])for(let i=0;i<4;i++){let v=await retryCreate('experimental.probeOpen',{},token);owners.push({token,session:v.result.session});}
const p=fixture.snapshot,jobs=[];for(const owner of owners)for(let i=0;i<4;i++){let v=await retryCreate('experimental.probeCreate',{session:owner.session,dimension:p.dimension,x:p.x,y:p.y,z:p.z},owner.token);jobs.push({...owner,job:v.result.job});}
const results=await Promise.all(jobs.map(v=>call('experimental.probeNext',{session:v.session,job:v.job,sequence:0},v.token)));
const ticks={};let throttled=0;for(const x of results){assert.equal(x.ok,true);if(x.result.status==='budget_exhausted'){throttled++;continue;}assert.equal(x.result.status,'partial');const tick=x.result.tick;ticks[tick]=(ticks[tick]??0)+x.result.attempted;}
const max=Math.max(0,...Object.values(ticks));assert.ok(max<=32);assert.ok(Object.keys(ticks).length>0);
for(const owner of owners)await call('experimental.probeClose',{session:owner.session},owner.token);
const result={sessions:owners.length,jobs:jobs.length,creation_throttles:creationThrottles,throttled,ticks,max_attempts_per_tick:max};await fs.writeFile('rpc-budget-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
