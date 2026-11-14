import fs from 'node:fs';
const file=process.argv[2];if(!file)throw Error('usage: node analyse-perf.mjs path/to/v11-probe-perf.json');
const p=JSON.parse(fs.readFileSync(file,'utf8'));
function summary(values){let a=values.slice().sort((x,y)=>x-y);return {samples:a.length,p50:a[Math.ceil(a.length*.5)-1],p95:a[Math.ceil(a.length*.95)-1],p99:a[Math.ceil(a.length*.99)-1],max:a.at(-1)};}
const phases={};for(const name of ['baseline','direct','cache','multi_three_devices']){
  phases[name]={query_ms:summary(p.query_ns.filter(x=>x.phase===name).map(x=>x.elapsed_ns/1e6)),pre_to_post_ms:summary(p.tick_ms.filter(x=>x.phase===name).map(x=>x.elapsed_ns/1e6)),vanilla_rolling_ms:summary(p.tick_ms.filter(x=>x.phase===name).map(x=>x.vanilla_average_tick_ns/1e6))};
}
const heaps=p.heap_used_bytes.map(x=>x.used);console.log(JSON.stringify({ticks:p.ticks,elapsed_seconds:p.elapsed_ns_including_cross_tick_tail/1e9,approx_tps_including_tail:(p.ticks+7)*1e9/p.elapsed_ns_including_cross_tick_tail,phases,heap_min:Math.min(...heaps),heap_max:Math.max(...heaps),gc_first:p.heap_used_bytes[0],gc_last:p.heap_used_bytes.at(-1),notes:'Vanilla MSPT is a rolling average; phases are sequential, not randomized. Baseline includes fixture setup and three device samples.'},null,2));
