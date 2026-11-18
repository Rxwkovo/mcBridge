package dev.mcpfabric.recipes;

import java.util.*;

/** Explicit route selection; shared demands are combined before batch rounding. No probability guarantees. */
public final class MaterialPlanner {
	public static final String EXTERNAL = "@external";
	public record Plan(String status, Map<String,Long> rawInputs, Map<String,Long> batches,
			Map<String,Long> surplus, Map<String,String> unresolved, String accounting,
			Map<String,Long> guaranteedCoproducts, Set<String> externalAcquisition, Map<String,Long> recipeBatches) {}
	private record Selected(ProcessRecipe recipe, long yield, List<ProcessRecipe.Input> inputs) {}
	private static String node(String resource, Map<String,Selected> selected) {
		var selection = selected.get(resource);
		return selection == null ? "input:" + resource : "recipe:" + selection.recipe().id();
	}
	public static Plan plan(ProductionGraph graph,String target,long quantity,Map<String,String> routes,Map<String,String> alternatives) {
		return plan(graph, target, quantity, routes, alternatives, () -> false);
	}
	public static Plan plan(ProductionGraph graph,String target,long quantity,Map<String,String> routes,Map<String,String> alternatives,
			java.util.function.BooleanSupplier stop) {
		if(quantity<1||quantity>1_000_000_000L||routes.size()>256||alternatives.size()>1024)throw new IllegalArgumentException("material budget");
		var selected=new TreeMap<String,Selected>();var unresolved=new TreeMap<String,String>();
		var external=new TreeSet<String>();
		var pending=new ArrayDeque<String>();pending.add(target);var visited=new HashSet<String>();
		while(!pending.isEmpty()) {
			if (stop.getAsBoolean()) { unresolved.put(target, "cancelled_or_deadline"); break; }
			String resource=pending.removeFirst();if(!visited.add(resource))continue;
			if(visited.size()>256){unresolved.put(resource,"node_budget");break;}
			String wanted=routes.get(resource);
			if(EXTERNAL.equals(wanted)){external.add(resource);continue;}
			var candidates=graph.find(resource);
			if(candidates.isEmpty()) {
				if(resource.equals(target))unresolved.put(resource,"target_producer_unresolved");
				else external.add(resource);
				continue;
			}
			var chosen=wanted==null?(candidates.size()==1?candidates.getFirst():null):candidates.stream().filter(r->r.id().equals(wanted)).findFirst().orElse(null);
			if(chosen==null){unresolved.put(resource,"route_selection_required");continue;}
			if (!chosen.hasCompleteDeclaredInputs()) {unresolved.put(resource,"incomplete_declared_inputs");continue;}
			var outputs=chosen.outputs().stream().filter(o->o.resource().equals(resource)).toList();
			if(outputs.isEmpty()||outputs.stream().anyMatch(o -> o.probability()==null||o.probability()!=1.0)){unresolved.put(resource,"uncertain_output_requires_probability_model");continue;}
			long yield=0;
			try {for(var output:outputs)yield=Math.addExact(yield,output.amount());}
			catch(ArithmeticException error){unresolved.put(resource,"numeric_overflow");continue;}
			var inputs=new ArrayList<ProcessRecipe.Input>();int n=0;
			for(var input:chosen.inputs()) {
				String key=chosen.id()+":"+n++;String choice=alternatives.get(key);
				if(choice==null&&input.alternatives().size()==1)choice=input.alternatives().getFirst();
				if(choice==null||!input.alternatives().contains(choice)){unresolved.put(resource,"ingredient_selection_required:"+key);continue;}
				if(input.role().equals("reusable_tool")){unresolved.put(resource,"reusable_tool_supply_not_consumption");continue;}
				inputs.add(new ProcessRecipe.Input(List.of(choice),input.amount(),input.role(),input.tags()));pending.addLast(choice);
			}
			selected.put(resource,new Selected(chosen,yield,List.copyOf(inputs)));
		}
		var groups=new TreeMap<String,List<String>>();
		for(String resource:visited)groups.computeIfAbsent(node(resource,selected),ignored->new ArrayList<>()).add(resource);
		for(var selection:selected.values())for(var input:selection.inputs()) {
			String resource=input.alternatives().getFirst();
			if(visited.add(resource)) {
				groups.put(node(resource,selected),new ArrayList<>(List.of(resource)));
				unresolved.put(resource,"node_budget");
			}
		}
		groups.values().forEach(Collections::sort);
		var indegree=new TreeMap<String,Integer>();for(String key:groups.keySet())indegree.put(key,0);
		for(var group:groups.values()) {
			var selection=selected.get(group.getFirst());
			if(selection==null)continue;
			for(var input:selection.inputs())indegree.merge(node(input.alternatives().getFirst(),selected),1,Integer::sum);
		}
		var queue=new ArrayDeque<String>();indegree.forEach((k,v)->{if(v==0)queue.add(k);});
		var demand=new TreeMap<String,Long>();demand.put(target,quantity);
		var raw=new TreeMap<String,Long>();var batches=new TreeMap<String,Long>();var surplus=new TreeMap<String,Long>();int processed=0;
		var coproducts=new TreeMap<String,Long>();var recipeBatches=new TreeMap<String,Long>();
		try {
			while(!queue.isEmpty()) {
				if (stop.getAsBoolean()) { unresolved.put(target, "cancelled_or_deadline"); break; }
				var group=groups.get(queue.removeFirst());processed++;
				String first=group.getFirst();var s=selected.get(first);
				if(s==null){
					long amount=demand.getOrDefault(first,0L);
					if(amount>0&&!unresolved.containsKey(first))raw.put(first,amount);
					continue;
				}
				long count=0;
				for(String resource:group) {
					long amount=demand.getOrDefault(resource,0L);
					if(amount>0)count=Math.max(count,1+(amount-1)/selected.get(resource).yield());
				}
				recipeBatches.put(s.recipe().id(),count);
				for(String resource:group) {
					batches.put(resource,count);
					long produced=Math.multiplyExact(count,selected.get(resource).yield());
					surplus.put(resource,Math.subtractExact(produced,demand.getOrDefault(resource,0L)));
				}
				for(var output:s.recipe().outputs()) {
					if(!group.contains(output.resource())&&output.probability()!=null&&output.probability()==1.0)
						coproducts.merge(output.resource(),Math.multiplyExact(count,output.amount()),Math::addExact);
				}
				for(var input:s.inputs()) {
					String dep=input.alternatives().getFirst();demand.merge(dep,Math.multiplyExact(count,input.amount()),Math::addExact);
					String dependency=node(dep,selected);
					if(indegree.merge(dependency,-1,Integer::sum)==0)queue.addLast(dependency);
				}
			}
		}catch(ArithmeticException error){unresolved.put(target,"numeric_overflow");}
		if(processed<indegree.size())unresolved.putIfAbsent(target,"cycle_or_incomplete_graph");
		return new Plan(unresolved.isEmpty()?"metadata_plan":"incomplete",Map.copyOf(raw),Map.copyOf(batches),Map.copyOf(surplus),Map.copyOf(unresolved),
			"Conditional on decoded metadata. Shared deterministic outputs of the same selected recipe share its batches. Unselected co-products are reported without consumption credit. Remainders and tool wear require separate semantics.",
			Map.copyOf(coproducts),Collections.unmodifiableSet(external),Map.copyOf(recipeBatches));
	}
}
