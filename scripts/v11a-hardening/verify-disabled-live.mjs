import fs from 'node:fs/promises';import assert from 'node:assert/strict';
const started=Date.now(),c=JSON.parse(await fs.readFile('server/config/mcpfabric.config.json','utf8'));if(!c.requireAuth||!c.readToken)throw Error('isolated auth required');
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let ready=false;while(Date.now()-started<90000){try{let st=await fs.stat('server/v11-probe-fixture.json');if(st.mtimeMs>=started-1000){ready=true;break;}}catch{}await sleep(250);}if(!ready)throw Error('fixture missing');
const response=await fetch(`http://127.0.0.1:${c.port}/rpc`,{method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+c.readToken},body:JSON.stringify({method:'experimental.probeOpen',params:{}}),signal:AbortSignal.timeout(10000)});
const payload=await response.json();assert.equal(payload.ok,false);assert.equal(payload.error.code,'unknown_method');
const lease=await fetch(`http://127.0.0.1:${c.port}/experimental/probe-lease`,{headers:{'Authorization':'Bearer '+c.readToken},signal:AbortSignal.timeout(10000)});assert.equal(lease.status,404);
const result={rpc_error:payload.error.code,lease_http:lease.status};await fs.writeFile('rpc-disabled-result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
