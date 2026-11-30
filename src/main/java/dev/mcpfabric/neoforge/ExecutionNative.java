package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.common.crafting.CompoundIngredient;
import net.neoforged.neoforge.common.crafting.DataComponentIngredient;
import net.neoforged.neoforge.items.IItemHandler;
*///?}

/** Create 6.0.10 contracts. Retains no third-party capabilities, components or chunk references. */
//? if <1.21.2 {
/*final class ExecutionNative {
	static final String ROOT = "com.simibubi.create.content.";
	static final String MIXER = ROOT + "kinetics.mixer.MechanicalMixerBlockEntity";
	static final String BASIN_OP = ROOT + "processing.basin.BasinOperatingBlockEntity";
	static final String BASIN = ROOT + "processing.basin.BasinBlockEntity";
	static final String DEPOT = ROOT + "logistics.depot.DepotBlockEntity";
	static final String SEQUENCE = ROOT + "processing.sequenced.SequencedAssemblyRecipe";
	static final String PRESS = ROOT + "kinetics.press.MechanicalPressBlockEntity";
	static final String DEPLOYER = ROOT + "kinetics.deployer.DeployerBlockEntity";
	private static final String PRESS_BEHAVIOUR = ROOT + "kinetics.press.PressingBehaviour";
	record Stock(String item, int count) {}
	record Clock(boolean running, int phaseTicks, int remainingProcessTicks, boolean selectedRecipeMatches) {
		boolean processing() { return running && selectedRecipeMatches && phaseTicks == 20 && remainingProcessTicks > 0; }
	}
	record Ingredients(String outcome, List<Integer> nativeSlots, String scope, String reason) {}

	private ExecutionNative() {}

	private static final class MixerFields {
		static final Field RUNNING = field(MIXER, "running", boolean.class);
		static final Field PHASE = field(MIXER, "runningTicks", int.class);
		static final Field REMAINING = field(MIXER, "processingTicks", int.class);
		static final Field RECIPE = field(BASIN_OP, "currentRecipe", Recipe.class);
	}

	private static Field field(String owner, String name, Class<?> fieldType) {
		try {
			var field = Class.forName(owner).getDeclaredField(name);
			return field.getType() == fieldType && field.trySetAccessible() ? field : null;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError error) { return null; }
	}

	private static Object observedField(Object instance, String owner, String name) throws ReflectiveOperationException {
		if (!instance.getClass().getName().equals(owner)) throw new ReflectiveOperationException("unknown_native_layout");
		var field = instance.getClass().getDeclaredField(name);
		if (!field.trySetAccessible()) throw new ReflectiveOperationException("native_field_unavailable");
		return field.get(instance);
	}

	static Map<String, Object> unboundClock(BlockEntity entity, String contract) throws ReflectiveOperationException {
		if (contract.equals(PRESS) && exact(entity, PRESS)) {
			var behaviour = entity.getClass().getMethod("getPressingBehaviour").invoke(entity);
			var mode = observedField(behaviour, PRESS_BEHAVIOUR, "mode");
			return Map.of("source", "Create MechanicalPressBlockEntity.getPressingBehaviour", "unit", "press_cycle_units",
				"running", observedField(behaviour, PRESS_BEHAVIOUR, "running"),
				"counter", observedField(behaviour, PRESS_BEHAVIOUR, "runningTicks"),
				"mode", mode instanceof Enum<?> value ? value.name() : "unknown");
		}
		if (contract.equals(DEPLOYER) && exact(entity, DEPLOYER)) {
			var state = observedField(entity, DEPLOYER, "state");
			return Map.of("source", "Create DeployerBlockEntity state and timer", "unit", "deployer_timer_units",
				"counter", observedField(entity, DEPLOYER, "timer"),
				"phase", state instanceof Enum<?> value ? value.name() : "unknown",
				"redstoneLocked", observedField(entity, DEPLOYER, "redstoneLocked"));
		}
		return Map.of("status", "unknown");
	}

	static BlockEntity loadedEntity(ServerLevel level, BlockPos pos) {
		var chunk = level.isInWorldBounds(pos) ? level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) : null;
		var entity = chunk == null ? null : chunk.getBlockEntities().get(pos);
		return entity != null && !entity.isRemoved() ? entity : null;
	}

	static boolean exact(BlockEntity entity, String name) { return entity != null && entity.getClass().getName().equals(name); }

	static Clock clock(BlockEntity entity, Recipe<?> activeRecipe) throws ReflectiveOperationException {
		if (!exact(entity, MIXER) || MixerFields.RECIPE == null || MixerFields.RUNNING == null
				|| MixerFields.PHASE == null || MixerFields.REMAINING == null)
			throw new ReflectiveOperationException("native_mixer_layout_unavailable");
		return new Clock(MixerFields.RUNNING.getBoolean(entity), MixerFields.PHASE.getInt(entity),
			MixerFields.REMAINING.getInt(entity), MixerFields.RECIPE.get(entity) == activeRecipe);
	}

	static IItemHandler nativeBasinInventory(BlockEntity basin, boolean output) throws ReflectiveOperationException {
		if (!exact(basin, BASIN)) throw new ReflectiveOperationException("unverified_basin");
		var inventory = basin.getClass().getMethod(output ? "getOutputInventory" : "getInputInventory").invoke(basin);
		if (!(inventory instanceof IItemHandler handler) || handler.getSlots() != 9
				|| !handler.getClass().getName().equals(ROOT + "processing.basin.BasinInventory"))
			throw new ReflectiveOperationException("unverified_basin_inventory");
		return handler;
	}

	static Stock stock(ItemStack stack, int count) {
		var item = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
		if (item.length() > 256) throw new IllegalArgumentException("execution evidence item identifier limit");
		return new Stock(item, count);
	}

	static Recipe<?> selectedRecipe(BlockEntity entity) throws ReflectiveOperationException {
		if (MixerFields.RECIPE == null) throw new ReflectiveOperationException("native_selected_recipe_unavailable");
		return (Recipe<?>) MixerFields.RECIPE.get(entity);
	}

	static ItemStack depotStack(BlockEntity depot) throws ReflectiveOperationException {
		if (!exact(depot, DEPOT)) throw new ReflectiveOperationException("unverified_depot");
		return (ItemStack) depot.getClass().getMethod("getHeldItem").invoke(depot);
	}

	static Ingredients ingredients(Recipe<?> active, BlockEntity basin, boolean declaresFluid) throws ReflectiveOperationException {
		var inputs = active.getIngredients();
		if (inputs.isEmpty() || inputs.size() > 16 || declaresFluid)
			return new Ingredients("unknown", List.of(), "native_basin_item_slots", "empty_oversize_or_fluid_contract");
		var input = nativeBasinInventory(basin, false);
		var output = nativeBasinInventory(basin, true);
		var slots = new ArrayList<ItemStack>(18);
		for (var inventory : List.of(input, output)) for (int i = 0; i < 9; i++) slots.add(inventory.getStackInSlot(i));
		int[] left = slots.stream().mapToInt(ItemStack::getCount).toArray();
		var assignments = new ArrayList<Integer>();
		int[] budget = {2048};
		for (Ingredient ingredient : inputs) {
			int chosen = -1;
			for (int slot = 0; slot < left.length; slot++) {
				if (left[slot] > 0 && matches(ingredient, slots.get(slot), 0, budget)) { chosen = slot; break; }
			}
			if (chosen < 0)
				return new Ingredients("blocked", List.copyOf(assignments), "native_basin_item_slots", "native_order_missing_matching_item_or_quantity");
			left[chosen]--;
			assignments.add(chosen);
		}
		return new Ingredients("satisfied", List.copyOf(assignments), "native_basin_item_slots", "native_match_slots_in_consumption_order");
	}

	private static boolean matches(Ingredient ingredient, ItemStack stack, int depth, int[] work) throws ReflectiveOperationException {
		if (depth > 8 || --work[0] < 0) throw new ReflectiveOperationException("ingredient_budget");
		if (ingredient.isCustom()) {
			var custom = ingredient.getCustomIngredient();
			if (custom.getClass() == DataComponentIngredient.class && custom instanceof DataComponentIngredient component) {
				if (!component.items().contains(stack.getItemHolder())) return false;
				if (component.isStrict()) throw new ReflectiveOperationException("strict_component_comparison_unverified");
				var constraints = component.components().asPatch().entrySet();
				if (constraints.size() > 8) throw new ReflectiveOperationException("component_constraint_budget");
				boolean matched = true;
				for (var entry : constraints) {
					if (entry.getKey() != DataComponents.DAMAGE && entry.getKey() != DataComponents.REPAIR_COST)
						throw new ReflectiveOperationException("unsupported_component_predicate");
					if (!(entry.getValue().orElse(null) instanceof Integer expected))
						throw new ReflectiveOperationException("unsupported_component_value");
					matched &= expected.equals(stack.get(entry.getKey()));
				}
				return matched;
			}
			if (custom.getClass() != CompoundIngredient.class || !(custom instanceof CompoundIngredient compound) || compound.children().size() > 16)
				throw new ReflectiveOperationException("unsupported_custom_or_component_ingredient");
			// Evaluate every branch to avoid treating unknown predicates as a proven negative.
			boolean match = false;
			for (Ingredient child : compound.children()) match |= matches(child, stack, depth + 1, work);
			return match;
		}
		var values = ingredient.getValues();
		if (values.length > 16) throw new ReflectiveOperationException("ingredient_value_budget");
		boolean match = false;
		for (var value : values) {
			if (value instanceof Ingredient.ItemValue item) match |= stack.is(item.item().getItem());
			else if (value instanceof Ingredient.TagValue tag) match |= stack.is(tag.tag());
			else throw new ReflectiveOperationException("unsupported_ingredient_value");
		}
		return match;
	}

	static Map<String, Object> workpiece(BlockEntity depot, Recipe<?> recipe, String recipeId, int steps, int loops)
			throws ReflectiveOperationException {
		if (!exact(depot, DEPOT) || !recipe.getClass().getName().equals(SEQUENCE) || steps < 1 || loops < 1)
			return Map.of("status", "unknown", "reason", "no_native_depot_or_sequence_contract");
		var stack = depotStack(depot);
		if (stack.isEmpty()) return Map.of("status", "empty");
		DataComponentType<?> markerType = BuiltInRegistries.DATA_COMPONENT_TYPE.get(ResourceLocation.parse("create:sequenced_assembly"));
		var marker = markerType == null ? null : stack.get(markerType);
		var type = marker == null ? null : marker.getClass();
		if (type == null || !type.getName().equals(SEQUENCE + "$SequencedAssembly"))
			return Map.of("status", "unknown", "reason", "assembly_marker_missing", "stack", stock(stack, stack.getCount()));
		int step = (Integer) type.getMethod("step").invoke(marker);
		String id = type.getMethod("id").invoke(marker).toString();
		var transitional = (ItemStack) recipe.getClass().getMethod("getTransitionalItem").invoke(recipe);
		if (!id.equals(recipeId) || !stack.is(transitional.getItem()) || step < 0 || step >= (long) steps * loops)
			return Map.of("status", "unknown", "reason", "marker_recipe_item_or_step_mismatch", "markerRecipe", id, "step", step);
		return Map.of("status", "marker_observed", "source", "Create DepotBlockEntity.getHeldItem and sequenced_assembly component",
			"stack", stock(stack, stack.getCount()), "completedSteps", step, "nextStepIndex", step % steps, "completedLoops", step / steps,
			"workpieceIdentity", "no_unique_instance_id");
	}
}
*///?}
