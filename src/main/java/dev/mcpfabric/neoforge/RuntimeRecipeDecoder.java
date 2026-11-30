package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.RecipeDecoderRegistry;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.adapters.CreateAdapterProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.*;
import java.util.*;
*///?}

/** Explicit class contracts; unknown recipe code is never invoked for display results. */
//? if <1.21.2 {
/*public final class RuntimeRecipeDecoder {
	private RuntimeRecipeDecoder() {}
	@FunctionalInterface public interface Decoder {
		ProcessRecipe decode(MinecraftServer server,RecipeHolder<?> holder);
	}
	private static volatile RecipeDecoderRegistry<Decoder> extensions=new RecipeDecoderRegistry<>(Map.of());
*///?}
	/** Trusted integration setup only. Exact runtime contracts cannot be replaced while a server is live. */
//? if <1.21.2 {
	/*public static synchronized void register(RecipeDecoderRegistry.Contract contract,Decoder decoder) {
		if(dev.mcpfabric.ServerHolder.get()!=null)throw new IllegalStateException("Register decoders before server start");
		extensions=extensions.with(contract,decoder);
	}
	public static Map<String,Object> capabilities() {
		return Map.ofEntries(
			Map.entry("vanilla_version","1.21.1"),
			Map.entry("vanilla_serializers",new TreeSet<>(VANILLA.values())),
			Map.entry("create_version","6.0.10"),
			Map.entry("create_supported_versions","6.0.0-6.0.10"),
			Map.entry("create_loaded_version",McpFabric.platform().loadedMods().getOrDefault("create","absent")),
			Map.entry("create_status",CreateAdapterProvider.status(McpFabric.platform())),
			Map.entry("create_types",List.of("mixing","pressing","crushing","milling","cutting","deploying","filling","emptying","compacting","sequenced_assembly")),
			Map.entry("kubejs_wrapper_version","2101.7.2-build.368"),
			Map.entry("kubejs_loaded_version",McpFabric.platform().loadedMods().getOrDefault("kubejs","absent")),
			Map.entry("extension_contracts",extensions.contracts()),
			Map.entry("unknown_contract_status","unsupported"),
			Map.entry("completeness","partial_metadata_not_runtime_feasibility"));
	}
	private static final Map<String, String> VANILLA = Map.ofEntries(
		Map.entry("net.minecraft.world.item.crafting.ShapedRecipe", "minecraft:crafting_shaped"),
		Map.entry("net.minecraft.world.item.crafting.ShapelessRecipe", "minecraft:crafting_shapeless"),
		Map.entry("net.minecraft.world.item.crafting.SmeltingRecipe", "minecraft:smelting"),
		Map.entry("net.minecraft.world.item.crafting.BlastingRecipe", "minecraft:blasting"),
		Map.entry("net.minecraft.world.item.crafting.SmokingRecipe", "minecraft:smoking"),
		Map.entry("net.minecraft.world.item.crafting.CampfireCookingRecipe", "minecraft:campfire_cooking"),
		Map.entry("net.minecraft.world.item.crafting.StonecutterRecipe", "minecraft:stonecutting"));
	public static ProcessRecipe decode(MinecraftServer server, RecipeHolder<?> holder) {
		if (!server.isSameThread()) throw new IllegalStateException("server thread required");
		var recipe = holder.value();
		String id = holder.id().toString();
		// Registry identity lookup uses the actual registered object, not its namespace as a decoder.
		String type = String.valueOf(BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType()));
		String serializer = String.valueOf(BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer()));
		var contract=new RecipeDecoderRegistry.Contract(McpFabric.platform().minecraftVersion(),CreateAdapterProvider.version(McpFabric.platform()),type,serializer,recipe.getClass().getName(),recipe.getSerializer().getClass().getName());
		var extension=extensions.find(contract);
		if(extension.isPresent()) {
			try {return extension.get().decode(server,holder);}
			catch(RuntimeException error) {return new ProcessRecipe(id,type,serializer,"registered_extension","partial",List.of(),List.of(),List.of("extension_read_failed:"+error.getClass().getSimpleName()));}
		}
		String createVersion = CreateAdapterProvider.version(McpFabric.platform());
		if ("detected".equals(CreateAdapterProvider.status(McpFabric.platform()))
				&& Create610RecipeDecoder.supports(createVersion, recipe, type, serializer)) {
			try { return Create610RecipeDecoder.decode(createVersion, id, recipe, type, serializer); }
			catch (ReflectiveOperationException | RuntimeException error) {
				return new ProcessRecipe(id, type, serializer, Create610RecipeDecoder.decoderId(createVersion, "create:sequenced_assembly".equals(type)),
					"partial", List.of(), List.of(), List.of("contract_read_failed:" + error.getClass().getSimpleName()));
			}
		}
		boolean kube=false;
		String kubeClass=recipe.getClass().getName();
		if("2101.7.2-build.368".equals(McpFabric.platform().loadedMods().get("kubejs")) && type.equals("minecraft:crafting") &&
				(kubeClass.equals("dev.latvian.mods.kubejs.recipe.special.ShapelessKubeJSRecipe") || kubeClass.equals("dev.latvian.mods.kubejs.recipe.special.ShapedKubeJSRecipe"))) {
			String shape=kubeClass.contains("Shapeless")?"shapeless":"shaped";
			if(serializer.equals("kubejs:"+shape) && recipe.getSerializer().getClass().getName().equals(kubeClass+"$SerializerKJS")) {
				try {
					var getter=recipe.getClass().getMethod("kjs$getModifyResult");
					if(!getter.getDeclaringClass().getName().equals(kubeClass))throw new ReflectiveOperationException();
					Object modifier=getter.invoke(recipe);
					if(modifier instanceof String text && !text.isEmpty())return new ProcessRecipe(id,type,serializer,"kubejs-2101.7.2-build.368","dynamic",List.of(),List.of(),List.of("dynamic_modify_result_callback_not_executed"));
					String nativeClass=shape.equals("shapeless")?ShapelessRecipe.class.getName():ShapedRecipe.class.getName();
					if(!recipe.getClass().getMethod("getIngredients").getDeclaringClass().getName().equals(nativeClass))throw new ReflectiveOperationException();
					kube=true;
				}catch(ReflectiveOperationException error){return new ProcessRecipe(id,type,serializer,"kubejs-2101.7.2-build.368","partial",List.of(),List.of(),List.of("wrapper_contract_unavailable"));}
			}
		}
		if (!kube && !serializer.equals(VANILLA.get(recipe.getClass().getName())))
			return new ProcessRecipe(id, type, serializer, "none", "unsupported", List.of(), List.of(), List.of("unknown_recipe_contract"));
		var inputs = new ArrayList<ProcessRecipe.Input>();
		if (recipe.getIngredients().size() > 16) return new ProcessRecipe(id, type, serializer, "vanilla-1.21.1", "partial", List.of(), List.of(), List.of("ingredient_limit"));
		var unknown = new ArrayList<String>();
		for (var ingredient : recipe.getIngredients()) {
			if(!ingredient.isCustom()&&ingredient.getValues().length==0)continue;
			try {
				inputs.add(RecipeItemInputs.read(ingredient,"ingredient"));
				if (!unknown.contains("component_sensitive_ingredient") && RecipeItemInputs.componentSensitive(ingredient, 0))
					unknown.add("component_sensitive_ingredient");
			}
			catch(IllegalArgumentException error) { return new ProcessRecipe(id,type,serializer,"vanilla-1.21.1","partial",inputs,List.of(),List.of("ingredient_budget_or_contract")); }
		}
		var result = recipe.getResultItem(server.registryAccess());
		var outputs = result.isEmpty() ? List.<ProcessRecipe.Output>of() : List.of(new ProcessRecipe.Output("item:" + BuiltInRegistries.ITEM.getKey(result.getItem()), result.getCount(), 1.0));
		// These fields must be present before a full process can be claimed exact.
		unknown.addAll(List.of("remaining_items", "machine_runtime_conditions", "item_components"));
		var conditions=new TreeMap<String,String>();conditions.put("processing_category",type);
		conditions.put("dynamic_result",kube?"not_proven_no_modify_result_callback":"false_for_audited_native_class");
		if(recipe instanceof AbstractCookingRecipe cooking) { conditions.put("duration",Integer.toString(cooking.getCookingTime()));conditions.put("duration_unit","game_ticks"); }
		else conditions.put("duration_status","not_specified_by_recipe");
		return new ProcessRecipe(id, type, serializer, kube?"kubejs-2101.7.2-build.368":"vanilla-1.21.1", "partial", inputs, outputs, unknown,conditions,List.of());
	}
}
*///?}
