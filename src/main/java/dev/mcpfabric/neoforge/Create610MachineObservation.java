package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.handlers.support.Levels;
import dev.mcpfabric.recipes.MachineSemantics;
import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.ProductionFeasibility;
import dev.mcpfabric.recipes.ProductionFeasibility.Check;
import dev.mcpfabric.recipes.ProductionFeasibility.Outcome;
import dev.mcpfabric.recipes.ProductionFeasibility.Point;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.items.IItemHandler;
*///?}

/** Native, version-pinned snapshots. No capability providers, recipe matching or inventory mutations. */
//? if <1.21.2 {
/*final class Create610MachineObservation {
	private static final String CREATE = "com.simibubi.create.content.";
	private static final String BASIN = CREATE + "processing.basin.BasinBlockEntity";
	private static final Map<String, String> KINETIC_CLASSES = Map.of(
		"create:mechanical_mixer", CREATE + "kinetics.mixer.MechanicalMixerBlockEntity",
		"create:mechanical_press", CREATE + "kinetics.press.MechanicalPressBlockEntity",
		"create:millstone", CREATE + "kinetics.millstone.MillstoneBlockEntity",
		"create:mechanical_saw", CREATE + "kinetics.saw.SawBlockEntity",
		"create:deployer", CREATE + "kinetics.deployer.DeployerBlockEntity");
	private static final Map<String, String> KINETIC_BLOCKS = Map.of(
		"create:mechanical_mixer", CREATE + "kinetics.mixer.MechanicalMixerBlock",
		"create:mechanical_press", CREATE + "kinetics.press.MechanicalPressBlock",
		"create:millstone", CREATE + "kinetics.millstone.MillstoneBlock",
		"create:mechanical_saw", CREATE + "kinetics.saw.SawBlock",
		"create:deployer", CREATE + "kinetics.deployer.DeployerBlock");

	record Observation(Point position, String block, String blockEntity, String machine, List<Check> checks) {}

	private Create610MachineObservation() {}

	static Observation observe(ServerLevel level, BlockPos pos, ProcessRecipe recipe) {
		long wall = System.currentTimeMillis();
		var point = point(level, pos, wall);
		var checks = new ArrayList<Check>();
		var chunk = level.isInWorldBounds(pos) ? level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) : null;
		if (chunk == null) {
			checks.add(check("device", Outcome.unknown, "loaded_chunk_check", "position_unloaded_or_outside_world", point, Map.of()));
			return new Observation(point, null, null, null, List.copyOf(checks));
		}
		var state = chunk.getBlockState(pos);
		String block = Levels.blockId(state);
		var entity = chunk.getBlockEntities().get(pos);
		String type = entity == null || entity.isRemoved() ? null : BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString();
		var expected = MachineSemantics.requirement(recipe.type()).alternatives();
		var match = expected.stream().filter(machine -> machine.block().equals(block)).findFirst();
		if (match.isEmpty()) {
			checks.add(check("device", Outcome.blocked, "block_registry", "required_native_device_absent_at_supplied_position", point, Map.of("block", block)));
			return new Observation(point, block, type, null, List.copyOf(checks));
		}
		var machine = match.get();
		if (!machine.blockEntity().equals(type)) {
			checks.add(check("device", type == null ? Outcome.unknown : Outcome.blocked, "live_chunk_entity_map",
				type == null ? "block_entity_not_currently_instantiated" : "required_block_entity_type_differs", point, Map.of("block", block)));
			return new Observation(point, block, type, machine.category(), List.copyOf(checks));
		}
		checks.add(check("device", Outcome.satisfied, "block_and_block_entity_registry", "native_device_at_supplied_position", point, Map.of("block", block, "blockEntity", type)));
		if (machine.runtime() != MachineSemantics.Runtime.IDENTITY_ONLY) {
			try {
				if (!entity.getClass().getName().equals(KINETIC_CLASSES.get(block))
						|| !state.getBlock().getClass().getName().equals(KINETIC_BLOCKS.get(block)))
					throw new ReflectiveOperationException("unverified kinetic class");
				var power = CreateAdapterProvider.nativePower(entity);
				String reason = power.overstressed() ? "network_overstressed" : power.rpm() == 0 ? "actual_rpm_zero"
					: !power.minimumSpeedMet() ? "below_configured_minimum_speed" : "current_speed_meets_create_requirement";
				checks.add(check("power", reason.equals("current_speed_meets_create_requirement") ? Outcome.satisfied : Outcome.blocked,
					"Create KineticBlockEntity public getters", reason, point, Map.of("actualRpm", power.rpm(),
						"theoreticalRpm", power.theoreticalRpm(), "overstressed", power.overstressed(), "hasNetwork", power.hasNetwork(),
						"minimumSpeedMet", power.minimumSpeedMet(), "freshness", "last_applied_create_kinetic_state")));
			} catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
				checks.add(check("power", Outcome.unknown, "Create KineticBlockEntity public getters", "native_speed_contract_unavailable", point, Map.of()));
			}
		}
		if (machine.runtime() == MachineSemantics.Runtime.BASIN) basin(level, chunk, pos, recipe, wall, checks);
		else checks.add(check("structure", Outcome.unknown, machine.contract(), "work_area_or_machine_layout_unverified", point, Map.of()));
		if (checks.stream().noneMatch(check -> check.condition().equals("inputs")))
			checks.add(check("inputs", Outcome.unknown, "recipe_metadata", "ingredient_matching_and_supply_unverified", point, Map.of()));
		if (checks.stream().noneMatch(check -> check.condition().equals("output")))
			checks.add(check("output", Outcome.unknown, "recipe_metadata", "output_acceptance_and_routing_unverified", point, Map.of()));
		checks.add(check("processing", Outcome.unknown, "observation_scope", "no_direct_evidence_of_active_recipe_or_workpiece_progress", point, Map.of()));
		return new Observation(point, block, type, machine.category(), List.copyOf(checks));
	}

	private static void basin(ServerLevel level, LevelChunk chunk, BlockPos pos, ProcessRecipe recipe, long wall, List<Check> checks) {
		var basinPos = pos.below(2);
		var atBasin = point(level, basinPos, wall);
		if (!level.isInWorldBounds(basinPos)) {
			checks.add(check("structure", Outcome.unknown, "loaded_chunk_check", "basin_position_unavailable", atBasin, Map.of()));
			return;
		}
		var basin = chunk.getBlockEntities().get(basinPos);
		if (basin == null || basin.isRemoved() || !isNativeBasin(basin.getClass())) {
			boolean mayBePending = basin == null && chunk.getBlockState(basinPos).hasBlockEntity();
			checks.add(check("structure", mayBePending ? Outcome.unknown : Outcome.blocked, "BasinOperatingBlockEntity.getBasin",
				mayBePending ? "basin_block_entity_not_currently_instantiated" : "required_basin_block_entity_missing",
				atBasin, Map.of("verticalOffset", -2)));
			return;
		}
		checks.add(check("structure", Outcome.satisfied, "BasinOperatingBlockEntity.getBasin", "basin_in_native_work_position", atBasin, Map.of("verticalOffset", -2)));
		var heater = basinPos.below();
		var atHeater = point(level, heater, wall);
		String required = recipe.conditions().getOrDefault("heat", "unknown");
		if (level.isInWorldBounds(heater)) {
			try {
				var state = chunk.getBlockState(heater);
				var value = Class.forName(BASIN).getMethod("getHeatLevelOf", BlockState.class).invoke(null, state);
				String heat = ((Enum<?>) value).name();
				checks.add(check("heat", ProductionFeasibility.heat(required, heat), "BasinBlockEntity.getHeatLevelOf; HeatCondition.testBlazeBurner",
					"current_heat_source_block_state", atHeater, Map.of("required", required, "heatLevel", heat,
						"block", Levels.blockId(state), "freshness", "live_heat_source_not_cached_basin_value")));
			} catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
				checks.add(check("heat", Outcome.unknown, "Create basin heat contract", "heat_contract_unavailable", atHeater, Map.of("required", required)));
			}
		} else checks.add(check("heat", Outcome.unknown, "loaded_chunk_check", "heater_position_unavailable", atHeater, Map.of("required", required)));
		// A subclass may inherit basin placement semantics while changing its inventory contract.
		if (!recipe.inputs().isEmpty() && basin.getClass().getName().equals(BASIN)) {
			try {
				if (Boolean.TRUE.equals(basin.getClass().getMethod("isEmpty").invoke(basin)))
					checks.add(check("inputs", Outcome.blocked, "BasinBlockEntity.isEmpty",
						"native_basin_contains_no_items_or_fluids", atBasin, Map.of("scope", "native_basin_inventory")));
			} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) { // keep inputs unknown
			}
		}
		var state = chunk.getBlockState(basinPos);
		if (basin.getClass().getName().equals(BASIN)
				&& state.getBlock().getClass().getName().equals(CREATE + "processing.basin.BasinBlock")
				&& state.hasProperty(BlockStateProperties.FACING_HOPPER) && state.getValue(BlockStateProperties.FACING_HOPPER) == Direction.DOWN) {
			try {
				var handler = basin.getClass().getMethod("getOutputInventory").invoke(basin);
				if (handler instanceof IItemHandler inventory && handler.getClass().getName().equals(CREATE + "processing.basin.BasinInventory"))
					checkInternalOutput(recipe, inventory, atBasin, checks);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) { // keep output unknown
			}
		}
	}
*///?}

	/** Only a proof of rejection: an occupied slot with the same ID might still reject the components or amount. */
//? if <1.21.2 {
	/*private static void checkInternalOutput(ProcessRecipe recipe, IItemHandler inventory, Point point, List<Check> checks) {
		int slots = inventory.getSlots();
		if (slots != 9) return;
		var occupied = new HashSet<String>();
		for (int i = 0; i < slots; i++) {
			var stack = inventory.getStackInSlot(i);
			if (stack.isEmpty()) return;
			occupied.add("item:" + BuiltInRegistries.ITEM.getKey(stack.getItem()));
		}
		for (var output : recipe.outputs()) {
			if (output.resource().startsWith("item:") && output.probability() != null && output.probability() == 1
					&& !occupied.contains(output.resource())) {
				checks.add(check("output", Outcome.blocked, "BasinBlockEntity.getOutputInventory; downward internal output path",
					"all_native_output_slots_occupied_by_other_items", point, Map.of("resource", output.resource(), "occupiedSlots", slots)));
				return;
			}
		}
	}

	private static boolean isNativeBasin(Class<?> type) {
		for (Class<?> current = type; current != null; current = current.getSuperclass()) if (current.getName().equals(BASIN)) return true;
		return false;
	}

	private static Point point(ServerLevel level, BlockPos pos, long wall) {
		return new Point(Levels.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(), level.getGameTime(), wall);
	}

	private static Check check(String condition, Outcome outcome, String source, String reason, Point point,
			Map<String, Object> observed) {
		return new Check(condition, outcome, source, reason, point, observed);
	}
}
*///?}
