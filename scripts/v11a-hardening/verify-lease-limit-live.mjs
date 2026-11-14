import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));if(!c.requireAuth||!c.readToken)throw Error('isolated auth required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let ready=false;while(Date.now()-started<90000){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){ready=true;break;}}catch{}await sleep(250);}if(!ready)throw Error('fixture missing');
async function call(method,params={}){const r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+c.readToken},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
async function retry(method,params={}){for(let i=0;i<30;i++){const r=await call(method,params);if(r.ok)return r;assert.equal(r.error.code,'budget_exhausted');await sleep(60);}throw Error('creation budget stayed exhausted');}
const opened=await retry('experimental.probeOpen');assert.equal(opened.ok,true);const session=opened.result.session;
const headers={'Authorization':'Bearer '+c.readToken,'X-MechAgent-Probe-Session':session};
const leases=await Promise.all(Array.from({length:8},()=>fetch(`http://127.0.0.1:${c.port}/experimental/probe-lease`,{headers,signal:AbortSignal.timeout(20000)})));assert.ok(leases.every(x=>x.status===200));
const extra=await fetch(`http://127.0.0.1:${c.port}/experimental/probe-lease`,{headers,signal:AbortSignal.timeout(10000)});assert.equal(extra.status,503);await extra.text();
await Promise.all(leases.map(async r=>{const reader=r.body.getReader();await reader.read();await reader.cancel();}));
let closed;for(let i=0;i<100;i++){await sleep(100);closed=await call('experimental.probeLeaseCheck',{session});if(closed.result?.valid===false)break;}assert.equal(closed.result.valid,false);
const result={opened:leases.length,extra_http:extra.status,session_closed:true};await fs.writeFile('rpc-lease-limit-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
