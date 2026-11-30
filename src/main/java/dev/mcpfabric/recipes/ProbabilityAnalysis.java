package dev.mcpfabric.recipes;

import java.util.*;

/** Conditional metadata mathematics, never an execution guarantee or a recycling optimizer. */
public final class ProbabilityAnalysis {
	public record Analysis(String recipe, String status, String model, Double expectedYieldPerAttempt,
			Long minimumPossibleAttempts, Double expectedAttemptsToReachTarget, Map<String,Double> expectedConsumables,
			List<String> unresolved, String assumptions) {}
	public static Analysis analyze(ProcessRecipe recipe,String target,long requested) {
		if(requested<1||requested>1_000_000_000L)throw new IllegalArgumentException("requested amount");
		String model=recipe.conditions().getOrDefault("output_probability_model","declared_single_deterministic_result");
		var outputs=recipe.outputs().stream().filter(o->o.resource().equals(target)).toList();
		var unresolved=new ArrayList<String>();double mean=0;boolean known=!outputs.isEmpty();
		for(var output:outputs){if(output.probability()==null){known=false;break;}mean+=output.amount()*output.probability();}
		Double expectation=null;Long minimum=null;
		if(outputs.size()==1&&known) {
			var output=outputs.getFirst();double p=output.probability();
			if(p>0) {
				minimum=1+(requested-1)/output.amount();
				if(p==1)expectation=minimum.doubleValue();
				else if(model.equals("exclusive_weighted_result_pool")||model.equals("independent_per_item_bernoulli")&&output.amount()==1)expectation=minimum/p;
				else unresolved.add("completion_expectation_requires_full_batch_distribution");
			}else unresolved.add("zero_probability_target");
		}else unresolved.add("missing_unknown_or_multiple_target_entries");
		var consumables=new TreeMap<String,Double>();
		if(expectation!=null&&!Double.isFinite(expectation)) {expectation=null;unresolved.add("numeric_overflow");}
		if(!recipe.hasCompleteDeclaredInputs())unresolved.add("incomplete_declared_inputs");
		if(expectation!=null&&recipe.hasCompleteDeclaredInputs())for(var input:recipe.inputs()) {
			if(input.role().equals("reusable_tool")){unresolved.add("reusable_tool_supply_and_wear");continue;}
			if(input.alternatives().size()!=1){unresolved.add("ingredient_choice_required");continue;}
			String resource=input.alternatives().getFirst();
			double total=consumables.getOrDefault(resource,0.0)+expectation*input.amount();
			if(!Double.isFinite(total)){consumables.clear();unresolved.add("consumable_numeric_overflow");break;}
			consumables.put(resource,total);
		}
		return new Analysis(recipe.id(),expectation==null?"uncertain":"conditional_expectation",model,known?mean:null,minimum,expectation,
			Map.copyOf(consumables),List.copyOf(unresolved),"Independent attempts under declared recipe metadata; runtime completion, tools/remainders and recycling are not modeled. No finite guaranteed attempt count for probability below one.");
	}
}
