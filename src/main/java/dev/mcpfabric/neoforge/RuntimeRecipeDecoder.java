package dev.mcpfabric.neoforge;

import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.adapters.CreateAdapterProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.*;
import java.util.*;

/** Explicit class contracts; unknown recipe code is never invoked for display results. */
public final class RuntimeRecipeDecoder {
	private RuntimeRecipeDecoder() {}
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
		if ("detected".equals(CreateAdapterProvider.status(McpFabric.platform())) && Create610RecipeDecoder.supports(recipe,type,serializer)) {
			try { return Create610RecipeDecoder.decode(id,recipe,type,serializer); }
			catch (ReflectiveOperationException | RuntimeException error) {
				return new ProcessRecipe(id,type,serializer,"create-6.0.10","partial",List.of(),List.of(),List.of("contract_read_failed:"+error.getClass().getSimpleName()));
			}
		}
		if (!serializer.equals(VANILLA.get(recipe.getClass().getName())))
			return new ProcessRecipe(id, type, serializer, "none", "unsupported", List.of(), List.of(), List.of("unknown_recipe_contract"));
		var inputs = new ArrayList<ProcessRecipe.Input>();
		if (recipe.getIngredients().size() > 16) return new ProcessRecipe(id, type, serializer, "vanilla-1.21.1", "partial", List.of(), List.of(), List.of("ingredient_limit"));
		var unknown = new ArrayList<String>();
		for (var ingredient : recipe.getIngredients()) {
			if(!ingredient.isCustom()&&ingredient.getValues().length==0)continue;
			try { inputs.add(RecipeItemInputs.read(ingredient,"ingredient")); }
			catch(IllegalArgumentException error) { return new ProcessRecipe(id,type,serializer,"vanilla-1.21.1","partial",inputs,List.of(),List.of("ingredient_budget_or_contract")); }
		}
		var result = recipe.getResultItem(server.registryAccess());
		var outputs = result.isEmpty() ? List.<ProcessRecipe.Output>of() : List.of(new ProcessRecipe.Output("item:" + BuiltInRegistries.ITEM.getKey(result.getItem()), result.getCount(), 1.0));
		// These fields must be present before a full process can be claimed exact.
		unknown.addAll(List.of("remaining_items", "machine_runtime_conditions", "item_components"));
		var conditions=new TreeMap<String,String>();conditions.put("processing_category",type);
		if(recipe instanceof AbstractCookingRecipe cooking) { conditions.put("duration",Integer.toString(cooking.getCookingTime()));conditions.put("duration_unit","game_ticks"); }
		else conditions.put("duration_status","not_specified_by_recipe");
		return new ProcessRecipe(id, type, serializer, "vanilla-1.21.1", "partial", inputs, outputs, unknown,conditions,List.of());
	}
}
