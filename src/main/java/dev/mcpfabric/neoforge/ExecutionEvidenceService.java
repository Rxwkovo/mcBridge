package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.McpFabric;
import dev.mcpfabric.compatibility.ProbeTasks;
import dev.mcpfabric.recipes.ExecutionEvidence;
import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.ProductionFeasibility.Outcome;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
*///?}

/** Owner-bound, sample-on-request evidence leases. Only watched native output paths emit events. */
//? if <1.21.2 {
/*final class ExecutionEvidenceService implements AutoCloseable {
	static final long TTL = 60_000_000_000L;
	private static final int EVENT_CAP = 64;
	private static final long RESERVATION = 768 * 1024;
	private final ProbeTasks<Watch> tasks = new ProbeTasks<>(4, 2, TTL, 4 * RESERVATION);
	private final String worldSession = UUID.randomUUID().toString();

	record Event(long sequence, long tick, String stage, String evidenceClass, String source, String recipeId,
			List<Integer> sourcePosition, List<Integer> destinationPosition, List<ExecutionNative.Stock> stacks) {}

	static final class Watch implements AutoCloseable {
		final String owner, dimension, recipeId, deviceIdentity = UUID.randomUUID().toString();
		final BlockPos pos, basinPos, receiverPos;
		final WeakReference<BlockEntity> device, basin, receiver;
		final ArrayDeque<Event> events = new ArrayDeque<>();
		final String contract;
		ExecutionNative.Clock lastClock;
		long lastTick = Long.MIN_VALUE, lastSequence, sequence, lost;
		int lastEventTick = Integer.MIN_VALUE, eventsThisTick;

		Watch(String owner, ServerLevel level, BlockPos pos, BlockPos receiver, String recipeId, String contract) {
			this.owner = owner; this.recipeId = recipeId; this.contract = contract;
			this.dimension = level.dimension().location().toString();
			this.pos = pos; this.basinPos = mixer() ? pos.below(2) : pos; this.receiverPos = receiver;
			this.device = new WeakReference<>(ExecutionNative.loadedEntity(level, pos));
			this.basin = new WeakReference<>(mixer() ? ExecutionNative.loadedEntity(level, basinPos) : null);
			this.receiver = new WeakReference<>(receiver == null ? null : ExecutionNative.loadedEntity(level, receiver));
		}
		boolean mixer() { return contract.equals(ExecutionNative.MIXER); }

		boolean valid(ServerLevel level) {
			var entity = device.get();
			if (entity == null || entity != ExecutionNative.loadedEntity(level, pos)) return false;
			if (mixer() && (basin.get() == null || basin.get() != ExecutionNative.loadedEntity(level, basinPos))) return false;
			return receiverPos == null || receiver.get() != null && receiver.get() == ExecutionNative.loadedEntity(level, receiverPos);
		}

		void append(ServerLevel level, String stage, String source, String recipeId, List<ExecutionNative.Stock> stacks) {
			int tick = level.getServer().getTickCount();
			if (tick != lastEventTick) { lastEventTick = tick; eventsThisTick = 0; }
			if (++eventsThisTick > 4) { lost++; return; }
			if (events.size() == EVENT_CAP) { events.removeFirst(); lost++; }
			events.add(new Event(++sequence, level.getGameTime(), stage, "direct_observation", source, recipeId,
				point(basinPos), stage.equals("output_delivered") ? point(receiverPos) : null, List.copyOf(stacks)));
		}

		@Override public void close() { events.clear(); lastClock = null; }
	}

	String start(Watch watch, long now) {
		return tasks.create(watch.owner, watch, RESERVATION, now, () -> authorized(watch.owner)).orElse(null);
	}
	Watch get(String owner, String handle, long now) {
		return tasks.get(owner, handle, now, () -> authorized(owner)).orElse(null);
	}
	boolean cancel(String owner, String handle) { return tasks.cancel(owner, handle); }
	boolean active() { return tasks.size() > 0; }
	boolean watchesBasin(BlockEntity basin) { return tasks.count(w -> w.basin.get() == basin) > 0; }
	void expire(long now) { tasks.expire(now); tasks.closeWhere(w -> !authorized(w.owner)); }
	void unload(String dimension, int x, int z) {
		tasks.closeWhere(w -> w.dimension.equals(dimension) && (inChunk(w.pos, x, z) || inChunk(w.receiverPos, x, z)));
	}
	private static boolean inChunk(BlockPos p, int x, int z) { return p != null && p.getX() >> 4 == x && p.getZ() >> 4 == z; }
	void unload(String dimension) { tasks.closeWhere(w -> w.dimension.equals(dimension)); }
	static boolean authorized(String owner) {
		return McpFabric.config().enableRegistryRead && McpFabric.config().enableVision && McpFabric.readCredentialIsActive(owner);
	}
	@Override public void close() { tasks.close(); }
*///?}

	/** Called after a successful, non-simulated BasinRecipe apply with the actual accepted stacks. */
//? if <1.21.2 {
	/*void produced(ServerLevel level, BlockEntity basin, Recipe<?> recipe, List<ExecutionNative.Stock> stacks) {
		tasks.visit(w -> {
			if (w.basin.get() == basin && authorized(w.owner) && w.valid(level)
					&& level.getRecipeManager().byKey(ResourceLocation.parse(w.recipeId)).map(h -> h.value() == recipe).orElse(false))
				w.append(level, "output_produced", "Create BasinRecipe.apply success and committed item list", w.recipeId, stacks);
		});
	}
*///?}

	/** Called after a real native spout insertion. Recipe provenance is not assigned to unlabelled buffers. */
//? if <1.21.2 {
	/*void delivered(ServerLevel level, BlockEntity basin, BlockPos target, ExecutionNative.Stock stack) {
		tasks.visit(w -> {
			if (w.basin.get() == basin && target.equals(w.receiverPos) && w.receiver.get() != null
					&& authorized(w.owner) && w.valid(level))
				w.append(level, "output_delivered", "Create native basin spout committed insertion; no batch identity", null, List.of(stack));
		});
	}

	Map<String, Object> sample(Watch watch, ServerLevel level, ProcessRecipe row, Recipe<?> activeRecipe, long after)
			throws ReflectiveOperationException {
		var result = new LinkedHashMap<String, Object>();
		long tick = level.getGameTime();
		result.put("schema", ExecutionEvidence.SCHEMA);
		result.put("worldSession", worldSession);
		result.put("deviceIdentity", watch.deviceIdentity);
		result.put("dimension", watch.dimension);
		result.put("device", point(watch.pos));
		result.put("recipeId", row.id());
		result.put("tick", tick);
		result.put("observedAtMs", System.currentTimeMillis());
		result.put("adapter", "create-6.0.10");
		result.put("atomicity", "single_tick_sample_with_separate_historical_events");
		if (watch.contract.equals(ExecutionNative.DEPOT)) {
			result.put("workpiece", ExecutionNative.workpiece(watch.device.get(), activeRecipe, row.id(), row.steps().size(),
				Integer.parseInt(row.conditions().getOrDefault("loops", "0"))));
			result.put("processing", "unknown");
			return result;
		}
		if (!watch.mixer()) {
			result.put("clock", ExecutionNative.unboundClock(watch.device.get(), watch.contract));
			result.put("processing", "unknown");
			result.put("reason", "native_clock_has_no_verified_recipe_identity");
			return result;
		}
		var clock = ExecutionNative.clock(watch.device.get(), activeRecipe);
		var basin = watch.basin.get();
		ExecutionNative.Ingredients inputs;
		try {
			inputs = ExecutionNative.ingredients(activeRecipe, basin, row.unknownFields().contains("custom_fluid_ingredient")
				|| row.inputs().stream().anyMatch(i -> i.role().equals("fluid_input")));
		} catch (ReflectiveOperationException error) {
			inputs = new ExecutionNative.Ingredients("unknown", List.of(), "native_basin_item_slots", error.getMessage());
		}
		var nativeState = Create610MachineObservation.observe(level, watch.pos, row);
		var preconditions = nativeState.checks().stream().filter(c -> c.condition().equals("power") || c.condition().equals("heat")
			|| c.condition().equals("structure")).toList();
		result.put("configured", "observed_native_machine_and_live_recipe_contract");
		result.put("inputs", inputs);
		result.put("preconditions", preconditions);
		var path = path(watch, basin, row);
		result.put("outputPath", path);
		boolean blocked = "blocked".equals(inputs.outcome()) || preconditions.stream().anyMatch(c -> c.outcome() == Outcome.blocked)
			|| "blocked".equals(path.get("status")) || nativeState.checks().stream().anyMatch(c -> c.condition().equals("output") && c.outcome() == Outcome.blocked);
		result.put("blocked", blocked ? "observed" : "unknown");
		result.put("internalOutput", nativeState.checks().stream().filter(c -> c.condition().equals("output")).toList());
		result.put("ready", !blocked && preconditions.size() == 3 && preconditions.stream().allMatch(c -> c.outcome() == Outcome.satisfied)
			&& inputs.outcome().equals("satisfied") ? "observed_prerequisites" : "unknown");
		result.put("fullRecipeMatch", "unknown_filters_remainders_provider_dispatch_and_output_predicates");
		result.put("processing", clock.processing() ? "confirmed_active_recipe_at_processing_phase" : "unknown");
		result.put("clock", clock);
		result.put("clockSource", "BasinOperatingBlockEntity.currentRecipe identity and MechanicalMixerBlockEntity native clocks");
		String progress = "unknown";
		if (clock.processing() && watch.lastClock != null && watch.lastClock.processing() && watch.lastSequence == watch.sequence)
			progress = ExecutionEvidence.progression(watch.lastTick, watch.lastClock.remainingProcessTicks(), tick, clock.remainingProcessTicks());
		result.put("progression", progress);
		result.put("progressionEvidenceClass", "inferred_from_direct_clock_samples");
		if (!progress.equals("unknown"))
			result.put("progressionWindow", List.of(watch.lastTick, tick));
		if (tick > watch.lastTick) { watch.lastTick = tick; watch.lastClock = clock; watch.lastSequence = watch.sequence; }
		var page = watch.events.stream().filter(event -> event.sequence() > after).limit(16).toList();
		result.put("events", page);
		result.put("lostEvents", watch.lost);
		result.put("latestEventSequence", watch.sequence);
		result.put("deliveryCorrelation", "no_unique_batch_link; same native source and specified receiver only");
		return result;
	}

	private static Map<String, Object> path(Watch watch, BlockEntity basin, ProcessRecipe recipe) {
		var state = basin.getBlockState();
		if (!state.hasProperty(BlockStateProperties.FACING_HOPPER)) return Map.of("status", "logistics_unknown");
		Direction facing = state.getValue(BlockStateProperties.FACING_HOPPER);
		if (facing == Direction.DOWN)
			return Map.of("status", watch.receiverPos == null ? "internal" : "blocked", "reason", "basin_configured_for_internal_output");
		var target = watch.basinPos.below().relative(facing);
		if (watch.receiverPos == null) return Map.of("status", "logistics_unknown", "portTarget", point(target));
		if (!target.equals(watch.receiverPos))
			return Map.of("status", "blocked", "reason", "basin_port_targets_different_position", "portTarget", point(target));
		var sink = watch.receiver.get();
		if (ExecutionNative.exact(sink, ExecutionNative.DEPOT)) {
			try {
				var stack = ExecutionNative.depotStack(sink);
				if (!stack.isEmpty() && recipe.outputs().stream().anyMatch(output -> Double.valueOf(1).equals(output.probability())
						&& output.resource().startsWith("item:") && !output.resource().equals("item:" + ExecutionNative.stock(stack, 0).item())))
					return Map.of("status", "blocked", "reason", "depot_main_slot_occupied_by_incompatible_item",
						"portTarget", point(target), "heldItem", ExecutionNative.stock(stack, stack.getCount()));
				return Map.of("status", "logistics_unknown", "reason", "depot_slot_observed_without_insertion_probe",
					"portTarget", point(target), "heldItem", stack.isEmpty() ? "empty" : ExecutionNative.stock(stack, stack.getCount()));
			} catch (ReflectiveOperationException error) {
				return Map.of("status", "logistics_unknown", "reason", "depot_contract_unavailable", "portTarget", point(target));
			}
		}
		if (sink != null && sink.getClass() == BarrelBlockEntity.class && sink instanceof BarrelBlockEntity barrel) {
			// Do not unpack loot-table state. A fixed, normal barrel has a bounded inventory.
			if (barrel.getLootTable() == null && barrel.getContainerSize() == 27) {
				var items = new ArrayList<ExecutionNative.Stock>();
				for (int i = 0; i < 27; i++) {
					var stack = barrel.getItem(i);
					if (!stack.isEmpty()) items.add(ExecutionNative.stock(stack, stack.getCount()));
				}
				for (var output : recipe.outputs()) if (output.resource().startsWith("item:") && Double.valueOf(1).equals(output.probability())
						&& items.size() == 27 && items.stream().noneMatch(slot -> ("item:" + slot.item()).equals(output.resource())))
					return Map.of("status", "blocked", "reason", "receiver_slots_occupied_by_other_items", "portTarget", point(target), "occupiedSlots", 27);
				return Map.of("status", "logistics_unknown", "reason", "receiver_stock_observed_without_insertion_probe",
					"portTarget", point(target), "receiverStock", items);
			}
		}
		return Map.of("status", "logistics_unknown", "reason", "receiver_inventory_contract_unverified", "portTarget", point(target));
	}

	private static List<Integer> point(BlockPos pos) { return List.of(pos.getX(), pos.getY(), pos.getZ()); }
}
*///?}
