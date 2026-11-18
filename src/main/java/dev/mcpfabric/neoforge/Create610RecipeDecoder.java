package dev.mcpfabric.neoforge;

import dev.mcpfabric.recipes.ProcessRecipe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
import java.util.*;

/** Optional 6.0.10 metadata contract, with no static linkage to Create. Never calls matches/roll/assemble. */
final class Create610RecipeDecoder {
	private static final String ROOT = "com.simibubi.create.content.";
	private static final String PROCESS = ROOT + "processing.recipe.ProcessingRecipe";
	private static final String SEQUENCE = ROOT + "processing.sequenced.SequencedAssemblyRecipe";
	private static final Map<String, String> CLASSES = Map.ofEntries(
		Map.entry(ROOT+"kinetics.mixer.MixingRecipe", "create:mixing"),
		Map.entry(ROOT+"kinetics.mixer.CompactingRecipe", "create:compacting"),
		Map.entry(ROOT+"kinetics.press.PressingRecipe", "create:pressing"),
		Map.entry(ROOT+"kinetics.crusher.CrushingRecipe", "create:crushing"),
		Map.entry(ROOT+"kinetics.millstone.MillingRecipe", "create:milling"),
		Map.entry(ROOT+"kinetics.saw.CuttingRecipe", "create:cutting"),
		Map.entry(ROOT+"kinetics.deployer.DeployerApplicationRecipe", "create:deploying"),
		Map.entry(ROOT+"fluids.transfer.FillingRecipe", "create:filling"),
		Map.entry(ROOT+"fluids.transfer.EmptyingRecipe", "create:emptying"),
		Map.entry(SEQUENCE, "create:sequenced_assembly"));
	static boolean supports(Recipe<?> recipe, String type, String serializer) {
		String expected = CLASSES.get(recipe.getClass().getName());
		if (expected != null && (!expected.equals(type) || !type.equals(serializer))) return false;
		String sc = recipe.getSerializer().getClass().getName();
		if (expected == null) {
			boolean standard=false;
			for(Class<?> c=recipe.getClass();c!=null;c=c.getSuperclass())if(c.getName().equals(ROOT+"processing.recipe.StandardProcessingRecipe"))standard=true;
			// Unknown subclasses get only inherited audited metadata; overridden getters fail locally.
			return standard && sc.equals(ROOT+"processing.recipe.StandardProcessingRecipe$Serializer");
		}
		return sc.equals(ROOT+"processing.recipe.StandardProcessingRecipe$Serializer")
			|| sc.equals(ROOT+"kinetics.deployer.ItemApplicationRecipe$Serializer")
			|| sc.equals(ROOT+"processing.sequenced.SequencedAssemblyRecipeSerializer");
	}
	static ProcessRecipe decode(String id, Recipe<?> recipe, String type, String serializer) throws ReflectiveOperationException {
		if (recipe.getClass().getName().equals(SEQUENCE)) return sequence(id, recipe, type, serializer);
		var inputs = new ArrayList<ProcessRecipe.Input>(); var unknown = new ArrayList<String>();
		for (var entry : bounded((List<?>) read(recipe, "getIngredients", PROCESS),16)) {
			var ingredient = (Ingredient) entry;
			inputs.add(itemInput(ingredient, "ingredient"));
			if (!unknown.contains("component_sensitive_ingredient") && RecipeItemInputs.componentSensitive(ingredient, 0))
				unknown.add("component_sensitive_ingredient");
		}
		for (var ingredient : bounded((List<?>) read(recipe,"getFluidIngredients",PROCESS),16)) {
			var sized = (SizedFluidIngredient) ingredient;
			String ic = sized.ingredient().getClass().getName();
			if (!ic.equals("net.neoforged.neoforge.fluids.crafting.TagFluidIngredient") && !ic.equals("net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient")) {
				unknown.add("custom_fluid_ingredient"); continue;
			}
			var fluids = sized.getFluids(); if (fluids.length > 256) throw new IllegalArgumentException("fluid alternative limit");
			inputs.add(new ProcessRecipe.Input(Arrays.stream(fluids).map(s -> "fluid:"+BuiltInRegistries.FLUID.getKey(s.getFluid())).distinct().sorted().toList(), sized.amount(), "fluid_input"));
		}
		var outputs = outputs((List<?>) read(recipe,"getRollableResults",PROCESS),false);
		for (var fluid : bounded((List<?>) read(recipe,"getFluidResults",PROCESS),16)) {
			var s=(FluidStack) fluid;
			if(!s.isEmpty()) outputs.add(new ProcessRecipe.Output("fluid:"+BuiltInRegistries.FLUID.getKey(s.getFluid()),s.getAmount(),1.0));
		}
		var conditions = new TreeMap<String,String>();
		conditions.put("heat", read(recipe,"getRequiredHeat",PROCESS).toString());
		conditions.put("duration", read(recipe,"getProcessingDuration",PROCESS).toString());
		conditions.put("duration_unit", "recipe_processing_units_not_wall_time");
		conditions.put("processing_category",type);
		if (type.equals(CLASSES.get(recipe.getClass().getName()))) conditions.put("machine_recipe_contract", "create_6.0.10_native");
		String machine=switch(type) {
			case "create:mixing" -> "mechanical_mixer_with_basin";
			case "create:compacting" -> "mechanical_press_with_basin";
			case "create:pressing" -> "mechanical_press";
			case "create:crushing" -> "crushing_wheels_pair";
			case "create:milling" -> "millstone";
			case "create:cutting" -> "mechanical_saw";
			case "create:deploying" -> "deployer";
			case "create:filling" -> "spout";
			case "create:emptying" -> "item_drain";
			default -> "unknown_thin_adapter_required";
		};
		conditions.put("machine_category",machine);
		conditions.put("output_probability_model","independent_per_item_bernoulli");
		if (type.equals("create:deploying")) conditions.put("keep_held_item",read(recipe,"shouldKeepHeldItem",ROOT+"kinetics.deployer.ItemApplicationRecipe").toString());
		unknown.addAll(List.of("machine_speed_and_runtime_conditions", "item_components", "remaining_items"));
		return new ProcessRecipe(id,type,serializer,"create-6.0.10", "partial", inputs,outputs,unknown,conditions,List.of());
	}
	private static ProcessRecipe sequence(String id, Recipe<?> recipe, String type, String serializer) throws ReflectiveOperationException {
		var base=(Ingredient)read(recipe,"getIngredient",SEQUENCE);
		var input=itemInput(base,"assembly_base");
		var inputs=new ArrayList<ProcessRecipe.Input>();inputs.add(input);
		int loops=((Number)read(recipe,"getLoops",SEQUENCE)).intValue();
		if(loops<1||loops>1024)throw new IllegalArgumentException("assembly loop budget");
		var steps = new ArrayList<ProcessRecipe>(); int n=0;
		for (var wrapped : bounded((List<?>)read(recipe,"getSequence",SEQUENCE),32)) {
			var step=(Recipe<?>) read(wrapped,"getRecipe",ROOT+"processing.sequenced.SequencedRecipe");
			String st=String.valueOf(BuiltInRegistries.RECIPE_TYPE.getKey(step.getType()));
			String ss=String.valueOf(BuiltInRegistries.RECIPE_SERIALIZER.getKey(step.getSerializer()));
			if(!supports(step,st,ss) || st.equals(type)) throw new IllegalArgumentException("unsupported sequence step");
			var decoded=decode(id+"/step/"+n++,step,st,ss);steps.add(decoded);
			// In the audited assembly contracts, the first item input is the carried transitional item.
			boolean skippedCarrier=false;
			for(var extra:decoded.inputs()) {
				boolean item=extra.alternatives().stream().allMatch(x->x.startsWith("item:")) && !extra.role().equals("fluid_input");
				if(item&&!skippedCarrier){skippedCarrier=true;continue;}
				boolean reusable=st.equals("create:deploying")&&"true".equals(decoded.conditions().get("keep_held_item"));
				inputs.add(new ProcessRecipe.Input(extra.alternatives(),Math.multiplyExact(extra.amount(),reusable?1:loops),reusable?"reusable_tool":"assembly_step_consumable",extra.tags()));
			}
		}
		var field=recipe.getClass().getField("resultPool");
		if(!field.getDeclaringClass().getName().equals(SEQUENCE))throw new IllegalArgumentException("unknown result pool");
		var pool=bounded((List<?>)field.get(recipe),64);
		var conditions = Map.of("loops",Integer.toString(loops), "output_probability_model","exclusive_weighted_result_pool",
			"processing_category",type, "machine_recipe_contract", "create_6.0.10_native");
		var unknown = new ArrayList<>(List.of("sequence_tool_reuse_and_remainders", "machine_runtime_conditions", "item_components"));
		if (RecipeItemInputs.componentSensitive(base, 0)) unknown.add("component_sensitive_ingredient");
		return new ProcessRecipe(id,type,serializer,"create-6.0.10-sequence","partial",inputs,outputs(pool,true),unknown,conditions,steps);
	}
	private static ArrayList<ProcessRecipe.Output> outputs(List<?> pool,boolean weighted) throws ReflectiveOperationException {
		var outputs=new ArrayList<ProcessRecipe.Output>(); double total=0;
		for(var o:bounded(pool,64))total+=((Number)read(o,"getChance",ROOT+"processing.recipe.ProcessingOutput")).doubleValue();
		for(var o:pool) {
			var s=(ItemStack)read(o,"getStack",ROOT+"processing.recipe.ProcessingOutput");
			double chance=((Number)read(o,"getChance",ROOT+"processing.recipe.ProcessingOutput")).doubleValue();
			if(!s.isEmpty())outputs.add(new ProcessRecipe.Output("item:"+BuiltInRegistries.ITEM.getKey(s.getItem()),s.getCount(),weighted ? (total>0?chance/total:null):chance));
		}
		return outputs;
	}
	static ProcessRecipe.Input itemInput(Ingredient ingredient,String role) {
		return RecipeItemInputs.read(ingredient,role);
	}
	private static List<?> bounded(List<?> list,int limit){if(list.size()>limit)throw new IllegalArgumentException("field limit");return list;}
	private static Object read(Object object,String method,String owner) throws ReflectiveOperationException {
		var m=object.getClass().getMethod(method);
		if(!m.getDeclaringClass().getName().equals(owner))throw new IllegalArgumentException("unverified getter override");
		return m.invoke(object);
	}
}
