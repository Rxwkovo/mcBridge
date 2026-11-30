package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.recipes.ProcessRecipe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.crafting.Ingredient;
import java.util.*;
*///?}

/** Native value/tag decoding avoids invoking custom ingredient expansion or unbounded getItems. */
//? if <1.21.2 {
/*final class RecipeItemInputs {
	static ProcessRecipe.Input read(Ingredient ingredient,String role) {
		return read(ingredient,role,0,new int[]{0});
	}
	static boolean componentSensitive(Ingredient ingredient, int depth) {
		if (!ingredient.isCustom()) return false;
		if (depth > 8) return true;
		if (ingredient.getCustomIngredient().getClass() == net.neoforged.neoforge.common.crafting.CompoundIngredient.class
				&& ingredient.getCustomIngredient() instanceof net.neoforged.neoforge.common.crafting.CompoundIngredient compound)
			return compound.children().size() > 16 || compound.children().stream().anyMatch(child -> componentSensitive(child, depth + 1));
		return true;
	}
	private static ProcessRecipe.Input read(Ingredient ingredient,String role,int depth,int[] budget) {
		if(depth>8||++budget[0]>128)throw new IllegalArgumentException("ingredient tree budget");
		if(ingredient.isCustom()) {
			if (ingredient.getCustomIngredient().getClass() == net.neoforged.neoforge.common.crafting.DataComponentIngredient.class
					&& ingredient.getCustomIngredient() instanceof net.neoforged.neoforge.common.crafting.DataComponentIngredient component) {
				// Graph alternatives are resource IDs. The decoder's existing item_components caveat remains.
				if (component.items().size() > 256) throw new IllegalArgumentException("component ingredient limit");
				return new ProcessRecipe.Input(component.items().stream()
					.map(item -> "item:" + BuiltInRegistries.ITEM.getKey(item.value())).distinct().sorted().toList(), 1, role);
			}
			if(ingredient.getCustomIngredient().getClass() != net.neoforged.neoforge.common.crafting.CompoundIngredient.class
					|| !(ingredient.getCustomIngredient() instanceof net.neoforged.neoforge.common.crafting.CompoundIngredient compound))
				throw new IllegalArgumentException("custom ingredient");
			if(compound.children().size()>16)throw new IllegalArgumentException("compound limit");
			var choices=new TreeSet<String>();var tagNames=new TreeSet<String>();
			for(var child:compound.children()) {var input=read(child,role,depth+1,budget);choices.addAll(input.alternatives());tagNames.addAll(input.tags());if(choices.size()>256)throw new IllegalArgumentException("compound alternative limit");}
			return new ProcessRecipe.Input(List.copyOf(choices),1,role,List.copyOf(tagNames));
		}
		var values=ingredient.getValues();if(values.length>16)throw new IllegalArgumentException("ingredient value limit");
		var alternatives=new TreeSet<String>();var tags=new TreeSet<String>();
		for(var value:values) {
			if(value instanceof Ingredient.ItemValue item)alternatives.add("item:"+BuiltInRegistries.ITEM.getKey(item.item().getItem()));
			else if(value instanceof Ingredient.TagValue tag) {
				tags.add(tag.tag().location().toString());
				var members=BuiltInRegistries.ITEM.getTag(tag.tag());
				if(members.isPresent())for(var holder:members.get().stream().limit(257).toList()) {
					alternatives.add("item:"+BuiltInRegistries.ITEM.getKey(holder.value()));
					if(alternatives.size()>256)throw new IllegalArgumentException("tag alternative limit");
				}
			} else throw new IllegalArgumentException("unknown ingredient value");
		}
		return new ProcessRecipe.Input(List.copyOf(alternatives),1,role,List.copyOf(tags));
	}
}
*///?}
