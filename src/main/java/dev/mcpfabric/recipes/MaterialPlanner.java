package dev.mcpfabric.recipes;

import java.util.*;

/** Explicit route selection; shared demands are combined before batch rounding. No probability guarantees. */
public final class MaterialPlanner {
	public record Plan(String status, Map<String,Long> rawInputs, Map<String,Long> batches,
			Map<String,Long> surplus, Map<String,String> unresolved, String accounting) {}
	private record Selected(ProcessRecipe recipe, ProcessRecipe.Output output, List<ProcessRecipe.Input> inputs) {}
	public static Plan plan(ProductionGraph graph,String target,long quantity,Map<String,String> routes,Map<String,String> alternatives) {
		if(quantity<1||quantity>1_000_000_000L||routes.size()>256||alternatives.size()>1024)throw new IllegalArgumentException("material budget");
		var selected=new TreeMap<String,Selected>();var unresolved=new TreeMap<String,String>();
		var pending=new ArrayDeque<String>();pending.add(target);var visited=new HashSet<String>();
		while(!pending.isEmpty()) {
			String resource=pending.removeFirst();if(!visited.add(resource))continue;
			if(visited.size()>256){unresolved.put(resource,"node_budget");break;}
			var candidates=graph.find(resource);
			if(candidates.isEmpty()) {
				if(resource.equals(target))unresolved.put(resource,"target_producer_unresolved");
				continue;
			}
			String wanted=routes.get(resource);
			var chosen=wanted==null?(candidates.size()==1?candidates.getFirst():null):candidates.stream().filter(r->r.id().equals(wanted)).findFirst().orElse(null);
			if(chosen==null){unresolved.put(resource,"route_selection_required");continue;}
			if (!chosen.hasCompleteDeclaredInputs()) {unresolved.put(resource,"incomplete_declared_inputs");continue;}
			var outputs=chosen.outputs().stream().filter(o->o.resource().equals(resource)).toList();
			if(outputs.size()!=1||outputs.getFirst().probability()==null||outputs.getFirst().probability()!=1.0){unresolved.put(resource,"uncertain_output_requires_probability_model");continue;}
			var inputs=new ArrayList<ProcessRecipe.Input>();int n=0;
			for(var input:chosen.inputs()) {
				String key=chosen.id()+":"+n++;String choice=alternatives.get(key);
				if(choice==null&&input.alternatives().size()==1)choice=input.alternatives().getFirst();
				if(choice==null||!input.alternatives().contains(choice)){unresolved.put(resource,"ingredient_selection_required:"+key);continue;}
				if(input.role().equals("reusable_tool")){unresolved.put(resource,"reusable_tool_supply_not_consumption");continue;}
				inputs.add(new ProcessRecipe.Input(List.of(choice),input.amount(),input.role(),input.tags()));pending.addLast(choice);
			}
			selected.put(resource,new Selected(chosen,outputs.getFirst(),List.copyOf(inputs)));
		}
		var indegree=new TreeMap<String,Integer>();for(String resource:visited)indegree.put(resource,0);
		for(var s:selected.values())for(var input:s.inputs())indegree.merge(input.alternatives().getFirst(),1,Integer::sum);
		var queue=new ArrayDeque<String>();indegree.forEach((k,v)->{if(v==0)queue.add(k);});
		var demand=new TreeMap<String,Long>();demand.put(target,quantity);
		var raw=new TreeMap<String,Long>();var batches=new TreeMap<String,Long>();var surplus=new TreeMap<String,Long>();int processed=0;
		try {
			while(!queue.isEmpty()) {
				String resource=queue.removeFirst();processed++;long amount=demand.getOrDefault(resource,0L);var s=selected.get(resource);
				if(s==null){if(amount>0&&!unresolved.containsKey(resource))raw.put(resource,amount);continue;}
				long count=amount==0?0:1+(amount-1)/s.output().amount();batches.put(resource,count);
				surplus.put(resource,Math.subtractExact(Math.multiplyExact(count,s.output().amount()),amount));
				for(var input:s.inputs()) {
					String dep=input.alternatives().getFirst();demand.merge(dep,Math.multiplyExact(count,input.amount()),Math::addExact);
					if(indegree.merge(dep,-1,Integer::sum)==0)queue.addLast(dep);
				}
			}
		}catch(ArithmeticException error){unresolved.put(target,"numeric_overflow");}
		if(processed<indegree.size())unresolved.put(target,"cycle_or_incomplete_graph");
		return new Plan(unresolved.isEmpty()?"metadata_plan":"incomplete",Map.copyOf(raw),Map.copyOf(batches),Map.copyOf(surplus),Map.copyOf(unresolved),
			"Recipe metadata only; no runtime feasibility guarantee. Co-products are not credited; remainders and tool wear require separate semantics.");
	}
}
