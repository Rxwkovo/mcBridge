package dev.mcpfabric.neoforge;

import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.recipes.ProcessRecipe;
//? if <1.21.2 {
/*import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient;
import java.util.function.Function;
*///?}
import java.util.*;

/** Generational Create 6.0.x metadata contract, with no static linkage to Create. Never calls matches/roll/assemble. */
final class Create610RecipeDecoder {
	private static final String ROOT = "com.simibubi.create.content.";
	private static final String PROCESS = ROOT + "processing.recipe.ProcessingRecipe";
	private static final String STANDARD_PROCESS = ROOT + "processing.recipe.StandardProcessingRecipe";
	private static final String STANDARD_SERIALIZER = STANDARD_PROCESS + "$Serializer";
	private static final String PROCESSING_SERIALIZER = ROOT + "processing.recipe.ProcessingRecipeSerializer";
	private static final String ITEM_APP = ROOT + "kinetics.deployer.ItemApplicationRecipe";
	private static final String ITEM_APP_SERIALIZER = ITEM_APP + "$Serializer";
	private static final String DEPLOYER_RECIPE = ROOT + "kinetics.deployer.DeployerApplicationRecipe";
	private static final String SEQUENCE = ROOT + "processing.sequenced.SequencedAssemblyRecipe";
	private static final String SEQUENCE_SERIALIZER = ROOT + "processing.sequenced.SequencedAssemblyRecipeSerializer";
	private static final String LEGACY_FLUID_INGREDIENT = "com.simibubi.create.foundation.fluid.FluidIngredient";
	private static final String LEGACY_FLUID_STACK = LEGACY_FLUID_INGREDIENT + "$FluidStackIngredient";
	private static final String LEGACY_FLUID_TAG = LEGACY_FLUID_INGREDIENT + "$FluidTagIngredient";
	private static final Map<String, String> CLASSES = Map.ofEntries(
		Map.entry(ROOT+"kinetics.mixer.MixingRecipe", "create:mixing"),
		Map.entry(ROOT+"kinetics.mixer.CompactingRecipe", "create:compacting"),
		Map.entry(ROOT+"kinetics.press.PressingRecipe", "create:pressing"),
		Map.entry(ROOT+"kinetics.crusher.CrushingRecipe", "create:crushing"),
		Map.entry(ROOT+"kinetics.millstone.MillingRecipe", "create:milling"),
		Map.entry(ROOT+"kinetics.saw.CuttingRecipe", "create:cutting"),
		Map.entry(DEPLOYER_RECIPE, "create:deploying"),
		Map.entry(ROOT+"fluids.transfer.FillingRecipe", "create:filling"),
		Map.entry(ROOT+"fluids.transfer.EmptyingRecipe", "create:emptying"),
		Map.entry(SEQUENCE, "create:sequenced_assembly"));

	static String decoderId(String createVersion, boolean sequence) {
		var parsed = CreateAdapterProvider.parseVersion(createVersion);
		if (parsed == null) return "create-unsupported";
		if (parsed.isVerifiedRuntime()) return sequence ? "create-6.0.10-sequence" : "create-6.0.10";
		return sequence ? "create-" + parsed.canonical() + "-sequence" : "create-" + parsed.canonical();
	}

	//? if <1.21.2 {
	/*static boolean supports(Recipe<?> recipe, String type, String serializer) {
		return supports(CreateAdapterProvider.SUPPORTED_VERSION, recipe, type, serializer);
	}

	static boolean supports(String createVersion, Recipe<?> recipe, String type, String serializer) {
		if (recipe == null || type == null || serializer == null) return false;
		var version = CreateAdapterProvider.parseVersion(createVersion);
		if (version == null) return false;
		var recipeSerializer = recipe.getSerializer();
		if (recipeSerializer == null) return false;
		var supers = new ArrayList<String>();
		for (Class<?> c = recipe.getClass(); c != null; c = c.getSuperclass()) supers.add(c.getName());
		return supportsContract(version, recipe.getClass().getName(), supers,
			recipeSerializer.getClass().getName(), type, serializer);
	}
	*///?}

	static boolean supportsContract(CreateAdapterProvider.Version version, String recipeClass, List<String> recipeSupers,
			String serializerClass, String type, String serializer) {
		if (version == null || recipeClass == null || recipeSupers == null || serializerClass == null
				|| type == null || serializer == null) return false;
		String expected = CLASSES.get(recipeClass);
		if (expected != null && (!expected.equals(type) || !type.equals(serializer))) return false;
		if (version.usesProcessingRecipeSerializer()) {
			if (expected == null) {
				// Unknown subclasses get only inherited audited metadata; overridden getters fail locally.
				return recipeSupers.contains(PROCESS) && serializerClass.equals(PROCESSING_SERIALIZER);
			}
			return SEQUENCE.equals(recipeClass)
				? serializerClass.equals(SEQUENCE_SERIALIZER)
				: serializerClass.equals(PROCESSING_SERIALIZER);
		}
		if (expected == null) {
			return recipeSupers.contains(STANDARD_PROCESS) && serializerClass.equals(STANDARD_SERIALIZER);
		}
		if (SEQUENCE.equals(recipeClass)) return serializerClass.equals(SEQUENCE_SERIALIZER);
		return DEPLOYER_RECIPE.equals(recipeClass)
			? serializerClass.equals(ITEM_APP_SERIALIZER)
			: serializerClass.equals(STANDARD_SERIALIZER);
	}

	//? if <1.21.2 {
	/*static ProcessRecipe decode(String id, Recipe<?> recipe, String type, String serializer) throws ReflectiveOperationException {
		return decode(CreateAdapterProvider.SUPPORTED_VERSION, id, recipe, type, serializer);
	}

	static ProcessRecipe decode(String createVersion, String id, Recipe<?> recipe, String type, String serializer)
			throws ReflectiveOperationException {
		var version = CreateAdapterProvider.parseVersion(createVersion);
		if (version == null) throw new IllegalArgumentException("unsupported create version");
		if (!supports(createVersion, recipe, type, serializer)) throw new IllegalArgumentException("unsupported recipe contract");
		return decode(version, id, recipe, type, serializer);
	}

	private static ProcessRecipe decode(CreateAdapterProvider.Version version, String id, Recipe<?> recipe, String type,
			String serializer) throws ReflectiveOperationException {
		if (recipe.getClass().getName().equals(SEQUENCE)) return sequence(version, id, recipe, type, serializer);
		var inputs = new ArrayList<ProcessRecipe.Input>(); var unknown = new ArrayList<String>();
		for (var entry : bounded((List<?>) read(recipe, "getIngredients", PROCESS),16)) {
			var ingredient = (Ingredient) entry;
			inputs.add(itemInput(ingredient, "ingredient"));
			if (!unknown.contains("component_sensitive_ingredient") && RecipeItemInputs.componentSensitive(ingredient, 0))
				unknown.add("component_sensitive_ingredient");
		}
		for (var ingredient : bounded((List<?>) read(recipe,"getFluidIngredients",PROCESS),16)) {
			decodeFluidIngredient(version, ingredient, inputs, unknown, Create610RecipeDecoder::fluidId);
		}
		var outputs = outputs((List<?>) read(recipe,"getRollableResults",PROCESS),false);
		for (var fluid : bounded((List<?>) read(recipe,"getFluidResults",PROCESS),16)) {
			var s=(FluidStack) fluid;
			if(!s.isEmpty()) outputs.add(new ProcessRecipe.Output(fluidId(s),s.getAmount(),1.0));
		}
		var conditions = new TreeMap<String,String>();
		conditions.put("heat", read(recipe,"getRequiredHeat",PROCESS).toString());
		conditions.put("duration", read(recipe,"getProcessingDuration",PROCESS).toString());
		conditions.put("duration_unit", "recipe_processing_units_not_wall_time");
		conditions.put("processing_category",type);
		if (type.equals(CLASSES.get(recipe.getClass().getName()))) {
			conditions.put("machine_recipe_contract", contractTag(version));
		}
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
		if (type.equals("create:deploying")) conditions.put("keep_held_item",read(recipe,"shouldKeepHeldItem",ITEM_APP).toString());
		unknown.addAll(List.of("machine_speed_and_runtime_conditions", "item_components", "remaining_items"));
		return new ProcessRecipe(id,type,serializer,decoderId(version.canonical(), false), "partial", inputs,outputs,unknown,conditions,List.of());
	}
	*///?}

	interface FluidAccess {
		boolean isSizedIngredient(Object ingredient);
		String sizedIngredientClass(Object ingredient);
		Object[] sizedFluids(Object ingredient);
		int sizedAmount(Object ingredient);
		boolean isFluidStack(Object element);
		boolean isFluidEmpty(Object stack);
		String fluidId(Object stack);
	}

	//? if <1.21.2 {
	/*static void decodeFluidIngredient(CreateAdapterProvider.Version version, Object ingredient,
			List<ProcessRecipe.Input> inputs, List<String> unknown, Function<FluidStack, String> idLookup)
			throws ReflectiveOperationException {
		decodeFluidIngredient(version, ingredient, inputs, unknown, new FluidAccess() {
			@Override public boolean isSizedIngredient(Object value) { return value instanceof SizedFluidIngredient; }
			@Override public String sizedIngredientClass(Object value) { return ((SizedFluidIngredient) value).ingredient().getClass().getName(); }
			@Override public Object[] sizedFluids(Object value) { return ((SizedFluidIngredient) value).getFluids(); }
			@Override public int sizedAmount(Object value) { return ((SizedFluidIngredient) value).amount(); }
			@Override public boolean isFluidStack(Object value) { return value instanceof FluidStack; }
			@Override public boolean isFluidEmpty(Object value) { return ((FluidStack) value).isEmpty(); }
			@Override public String fluidId(Object value) { return idLookup.apply((FluidStack) value); }
		});
	}
	*///?}

	static void decodeFluidIngredient(CreateAdapterProvider.Version version, Object ingredient,
			List<ProcessRecipe.Input> inputs, List<String> unknown, FluidAccess fluidAccess)
			throws ReflectiveOperationException {
		if (version == null) throw new IllegalArgumentException("unsupported create version");
		if (version.usesSizedFluidIngredient()) {
			if (!fluidAccess.isSizedIngredient(ingredient)) {
				throw new IllegalArgumentException("unexpected fluid ingredient contract: "
					+ (ingredient == null ? "null" : ingredient.getClass().getName()));
			}
			String ic = fluidAccess.sizedIngredientClass(ingredient);
			if (!ic.equals("net.neoforged.neoforge.fluids.crafting.TagFluidIngredient")
					&& !ic.equals("net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient")) {
				unknown.add("custom_fluid_ingredient");
				return;
			}
			var fluids = fluidAccess.sizedFluids(ingredient);
			if (fluids.length > 256) throw new IllegalArgumentException("fluid alternative limit");
			inputs.add(new ProcessRecipe.Input(
				Arrays.stream(fluids).map(fluidAccess::fluidId).distinct().sorted().toList(),
				fluidAccess.sizedAmount(ingredient), "fluid_input"));
			return;
		}
		if (ingredient == null || !hasSuperclass(ingredient.getClass(), LEGACY_FLUID_INGREDIENT)) {
			throw new IllegalArgumentException("unexpected legacy fluid ingredient contract: "
				+ (ingredient == null ? "null" : ingredient.getClass().getName()));
		}
		String ic = ingredient.getClass().getName();
		if (!ic.equals(LEGACY_FLUID_STACK) && !ic.equals(LEGACY_FLUID_TAG)) {
			unknown.add("custom_fluid_ingredient");
			return;
		}
		int amount = ((Number) read(ingredient, "getRequiredAmount", LEGACY_FLUID_INGREDIENT)).intValue();
		Object rawStacks = read(ingredient, "getMatchingFluidStacks", LEGACY_FLUID_INGREDIENT);
		if (!(rawStacks instanceof List<?> stacks)) {
			throw new IllegalArgumentException("unexpected legacy fluid stacks contract");
		}
		if (stacks.size() > 256) throw new IllegalArgumentException("fluid alternative limit");
		var alts = new TreeSet<String>();
		for (Object entry : stacks) {
			if (!fluidAccess.isFluidStack(entry)) {
				throw new IllegalArgumentException("unexpected legacy fluid stack element");
			}
			if (!fluidAccess.isFluidEmpty(entry)) alts.add(fluidAccess.fluidId(entry));
		}
		inputs.add(new ProcessRecipe.Input(List.copyOf(alts), amount, "fluid_input"));
	}

	//? if <1.21.2 {
	/*private static String fluidId(FluidStack stack) {
		return "fluid:" + BuiltInRegistries.FLUID.getKey(stack.getFluid());
	}
	*///?}

	private static String contractTag(CreateAdapterProvider.Version version) {
		return version.isVerifiedRuntime() ? "create_6.0.10_native" : "create_" + version.canonical() + "_recipe_only";
	}

	private static boolean hasSuperclass(Class<?> type, String target) {
		for (Class<?> c = type; c != null; c = c.getSuperclass()) {
			if (c.getName().equals(target)) return true;
		}
		return false;
	}

	//? if <1.21.2 {
	/*private static ProcessRecipe sequence(CreateAdapterProvider.Version version, String id, Recipe<?> recipe, String type,
			String serializer) throws ReflectiveOperationException {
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
			if(!supports(version.canonical(),step,st,ss) || st.equals(type)) throw new IllegalArgumentException("unsupported sequence step");
			var decoded=decode(version,id+"/step/"+n++,step,st,ss);steps.add(decoded);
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
			"processing_category",type, "machine_recipe_contract", contractTag(version));
		var unknown = new ArrayList<>(List.of("sequence_tool_reuse_and_remainders", "machine_runtime_conditions", "item_components"));
		if (RecipeItemInputs.componentSensitive(base, 0)) unknown.add("component_sensitive_ingredient");
		return new ProcessRecipe(id,type,serializer,decoderId(version.canonical(), true),"partial",inputs,outputs(pool,true),unknown,conditions,steps);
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
	*///?}
	private static List<?> bounded(List<?> list,int limit){if(list.size()>limit)throw new IllegalArgumentException("field limit");return list;}
	private static Object read(Object object,String method,String owner) throws ReflectiveOperationException {
		var m=object.getClass().getMethod(method);
		if(!m.getDeclaringClass().getName().equals(owner))throw new IllegalArgumentException("unverified getter override");
		return m.invoke(object);
	}
}
