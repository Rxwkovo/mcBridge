import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const runStarted=JSON.parse(await fs.readFile('server/current-run.json','utf8')).startedAt;
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));
if(!c.requireAuth||!c.readToken)throw Error('isolated auth required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let fixture;
while(Date.now()-started<90000){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=runStarted-1000){fixture=JSON.parse(await fs.readFile('server/v11-probe-fixture.json','utf8'));break;}}catch{}await sleep(250);}if(!fixture)throw Error('fresh fixture missing');
async function call(method,params={}){let r=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+c.readToken},body:JSON.stringify({method,params}),signal:AbortSignal.timeout(10000)});return {http:r.status,...await r.json()};}
async function retry(method,params={}){for(let i=0;i<30;i++){const r=await call(method,params);if(r.ok)return r;assert.equal(r.error.code,'budget_exhausted');await sleep(60);}throw Error('creation budget stayed exhausted');}
const opened=await retry('experimental.probeOpen'),session=opened.result.session,p=fixture.snapshot;
const created=await retry('experimental.probeCreate',{session,dimension:p.dimension,x:p.x,y:p.y,z:p.z});assert.equal(created.ok,true);
const wrong=await fetch(`http://127.0.0.1:${c.port}/experimental/probe-lease`,{headers:{'Authorization':'Bearer '+c.token,'X-MechAgent-Probe-Session':session},signal:AbortSignal.timeout(10000)});assert.equal(wrong.status,403);await wrong.text();
const controller=new AbortController();const lease=await fetch(`http://127.0.0.1:${c.port}/experimental/probe-lease`,{headers:{'Authorization':'Bearer '+c.readToken,'X-MechAgent-Probe-Session':session},signal:controller.signal});assert.equal(lease.status,200);
const reader=lease.body.getReader();await reader.read();const disconnectedAt=Date.now();await reader.cancel();controller.abort();
let check;for(let i=0;i<100;i++){await sleep(100);check=await call('experimental.probeLeaseCheck',{session});if(check.result?.valid===false)break;}
assert.equal(check.result.valid,false);const next=await call('experimental.probeNext',{session,job:created.result.job,sequence:0});assert.equal(next.result.status,'unauthorized');
const result={lease_wrong_credential_http:wrong.status,lease_http:lease.status,after_disconnect:next.result.status,cleanup_ms:Date.now()-disconnectedAt};
await fs.writeFile('rpc-disconnect-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
