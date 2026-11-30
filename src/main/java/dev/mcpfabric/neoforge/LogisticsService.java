package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.compatibility.ProbeTasks;
import dev.mcpfabric.handlers.support.Levels;
import dev.mcpfabric.recipes.MaterialProvenance;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
*///?}

/** Server-thread leases over explicit coordinates. Neither topology nor events traverse the world. */
//? if <1.21.2 {
/*final class LogisticsService implements AutoCloseable {
	static final long TTL = 180_000_000_000L;
	static final int NODE_LIMIT = 24;
	private static final long BYTES = 768 * 1024;
	private final String session = UUID.randomUUID().toString();
	private final ProbeTasks<Watch> tasks = new ProbeTasks<>(4, 2, TTL, 4 * BYTES);

	record Endpoint(BlockPos position, BlockState state, WeakReference<BlockEntity> entity, boolean hasEntity, Long initialStock) {
		boolean same(ServerLevel level) {
			if (LogisticsNative.state(level, position) != state) return false;
			var loaded = ExecutionNative.loadedEntity(level, position);
			return hasEntity ? loaded != null && loaded == entity.get() : loaded == null;
		}
	}
	record Origin(WeakReference<ItemStack> stack, long sequence, String batch, int source, int[] remaining) {}
	record Captured(long tick, List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {}

	static final class Watch implements AutoCloseable {
		final String owner, dimension;
		final MaterialProvenance.Resource resource;
		final List<Endpoint> nodes;
		final Map<BlockPos, Integer> indices;
		final MaterialProvenance.Ledger ledger = new MaterialProvenance.Ledger(256);
		final ArrayDeque<Origin> origins = new ArrayDeque<>();
		final long openedTick;
		Captured topology;
		int lastTick = Integer.MIN_VALUE, perTick;
		long hookNanos, hookCalls, maxHookNanos;

		Watch(String owner, ServerLevel level, List<BlockPos> positions, String resourceId, boolean fluid) {
			this.owner = owner;
			dimension = Levels.dimensionId(level);
			openedTick = level.getGameTime();
			resource = new MaterialProvenance.Resource(fluid ? "fluid" : "item", resourceId, "native_default_unpatched",
				fluid ? "mB" : "items");
			var endpoints = new ArrayList<Endpoint>();
			var lookup = new HashMap<BlockPos, Integer>();
			for (var pos : positions) {
				if (lookup.putIfAbsent(pos, endpoints.size()) != null) throw new IllegalArgumentException("Duplicate node");
				var entity = ExecutionNative.loadedEntity(level, pos);
				endpoints.add(new Endpoint(pos, LogisticsNative.state(level, pos), new WeakReference<>(entity),
					entity != null, LogisticsNative.stock(entity, resource)));
			}
			nodes = List.copyOf(endpoints);
			indices = Map.copyOf(lookup);
			topology = capture(level);
		}

		boolean valid(ServerLevel level) {
			return dimension.equals(Levels.dimensionId(level)) && nodes.stream().allMatch(node -> node.same(level));
		}
		boolean authorized() { return ExecutionEvidenceService.authorized(owner); }

		boolean acceptsEvent(ServerLevel level) {
			int tick = level.getServer().getTickCount();
			if (lastTick != tick) { lastTick = tick; perTick = 0; }
			if (++perTick <= 16) return true;
			ledger.omitted();
			return false;
		}

		Captured capture(ServerLevel level) {
			var out = new ArrayList<Map<String, Object>>();
			var edges = new ArrayList<Map<String, Object>>();
			var facts = nodes.stream().map(n -> LogisticsNative.facts(n.state, n.entity.get(), n.position)).toList();
			for (int i = 0; i < nodes.size(); i++) {
				var node = nodes.get(i);
				var fact = facts.get(i);
				var row = new LinkedHashMap<String, Object>();
				row.putAll(Map.of("node", i, "position", LogisticsNative.position(node.position), "block", fact.block(),
					"kind", fact.kind(), "motion", fact.motion(), "admission", fact.admission()));
				if (fact.kind().equals("funnel")) row.put("filter", LogisticsNative.funnelFilter(node.entity.get(), fact.block(), resource));
				var fluid = LogisticsNative.fluidStock(node.entity.get());
				if (!fluid.isEmpty()) row.put("fluidStock", fluid);
				out.add(Map.copyOf(row));
				Integer target = fact.configuredTarget() == null ? null : indices.get(fact.configuredTarget());
				if (target != null) {
					boolean sameBelt = fact.beltController() != null && fact.beltController().equals(facts.get(target).beltController());
					String kind = sameBelt ? "same_native_belt_controller" : switch (fact.kind()) {
						case "basin" -> "configured_basin_spout";
						case "chute" -> "native_motion_output_candidate";
						default -> "direction_candidate";
					};
					edges.add(Map.of("source", i, "target", target, "relation", kind, "classification", "audited_rule",
						"topologyConnected", sameBelt ? "linked_by_native_controller" : "unknown",
						"transportPossible", "unknown"));
				}
				for (int j = i + 1; j < nodes.size(); j++) if (node.position.distManhattan(nodes.get(j).position) == 1)
					edges.add(Map.of("source", i, "target", j, "relation", "physical_adjacency", "transportPossible", "unknown"));
			}
			return new Captured(level.getGameTime(), List.copyOf(out), List.copyOf(edges));
		}

		@Override public void close() { origins.clear(); topology = null; }
	}

	String create(Watch watch, long now) {
		return tasks.create(watch.owner, watch, BYTES, now, watch::authorized).orElse(null);
	}
	Watch get(String owner, String handle, long now) {
		return tasks.get(owner, handle, now, () -> ExecutionEvidenceService.authorized(owner)).orElse(null);
	}
	boolean cancel(String owner, String handle) { return tasks.cancel(owner, handle); }
	boolean active() { return tasks.size() > 0; }
	void tick(long now) { tasks.expire(now); tasks.closeWhere(w -> !w.authorized()); }
	void unload(String dimension, Integer x, Integer z) {
		tasks.closeWhere(w -> w.dimension.equals(dimension) && (x == null || w.nodes.stream()
			.anyMatch(n -> n.position.getX() >> 4 == x && n.position.getZ() >> 4 == z)));
	}
	@Override public void close() { tasks.close(); }

	boolean watches(ServerLevel level, BlockPos position) {
		String dimension = Levels.dimensionId(level);
		return tasks.count(w -> w.dimension.equals(dimension) && w.indices.containsKey(position) && w.authorized()) > 0;
	}

	List<MaterialProvenance.Resource> resources(ServerLevel level, BlockPos a, BlockPos b) {
		return resources(level, List.of(a, b));
	}

	List<MaterialProvenance.Resource> resources(ServerLevel level, List<BlockPos> positions) {
		var matches = new java.util.LinkedHashSet<MaterialProvenance.Resource>();
		String dimension = Levels.dimensionId(level);
		tasks.visit(w -> {
			if (w.dimension.equals(dimension) && positions.stream().allMatch(w.indices::containsKey) && w.authorized())
				matches.add(w.resource);
		});
		return List.copyOf(matches);
	}

	void produced(ServerLevel level, BlockEntity basin, ItemStack buffered) {
		long start = System.nanoTime();
		var resource = LogisticsNative.resource(buffered);
		if (resource == null) return;
		tasks.visit(w -> {
			Integer source = w.indices.get(basin.getBlockPos());
			if (source == null || !w.dimension.equals(Levels.dimensionId(level)) || !w.resource.equals(resource)
					|| !w.authorized() || !w.nodes.get(source).same(level) || !w.acceptsEvent(level)) return;
			String batch = UUID.randomUUID().toString();
			var event = w.ledger.append(level.getGameTime(), "produced", "committed", source, -1, resource,
				buffered.getCount(), buffered.getCount(), null, batch, "Create BasinRecipe verified native buffer append");
			if (w.origins.size() == 32) w.origins.removeFirst();
			w.origins.addLast(new Origin(new WeakReference<>(buffered), event.sequence(), batch, source, new int[]{buffered.getCount()}));
			measure(w, start);
		});
	}

	void transfer(ServerLevel level, BlockPos from, BlockPos to, MaterialProvenance.Resource resource,
			int offered, int moved, ItemStack originalBuffer, String source) {
		transfer(level, from, to, resource, offered, moved, originalBuffer, source, null);
	}

	void transfer(ServerLevel level, BlockPos from, BlockPos to, MaterialProvenance.Resource resource,
			int offered, int moved, ItemStack originalBuffer, String source, BlockPos via) {
		long start = System.nanoTime();
		tasks.visit(w -> {
			Integer a = w.indices.get(from), b = w.indices.get(to);
			if (a == null || b == null || a.equals(b) || !w.dimension.equals(Levels.dimensionId(level))
					|| !w.resource.equals(resource) || !w.authorized() || !w.nodes.get(a).same(level)
					|| !w.nodes.get(b).same(level) || via != null && (!w.indices.containsKey(via)
						|| !w.nodes.get(w.indices.get(via)).same(level)) || !w.acceptsEvent(level)) return;
			var origin = moved == 0 || originalBuffer == null ? null : w.origins.stream().filter(o ->
				o.source == a && o.stack.get() == originalBuffer && o.remaining[0] == offered).findFirst().orElse(null);
			if (origin != null) origin.remaining[0] -= moved;
			String outcome = moved == 0 ? "rejected" : moved == offered ? "committed" : "partial";
			w.ledger.append(level.getGameTime(), "transfer", outcome, a, b, resource, offered, moved,
				origin == null ? null : origin.sequence, origin == null ? null : origin.batch, source, via == null ? null : w.indices.get(via));
			measure(w, start);
		});
	}

	record FluidTarget(Watch watch, int node, BlockEntity entity, long previous) {}
	List<FluidTarget> fluidTargets(ServerLevel level, Object nativeHandler, MaterialProvenance.Resource resource) {
		var found = new ArrayList<FluidTarget>();
		String dimension = Levels.dimensionId(level);
		tasks.visit(w -> {
			if (!w.resource.equals(resource) || !w.dimension.equals(dimension) || !w.authorized()) return;
			for (int i = 0; i < w.nodes.size(); i++) {
				var endpoint = w.nodes.get(i);
				var entity = endpoint.entity.get();
				if (LogisticsNative.tank(entity) != nativeHandler || !endpoint.same(level)) continue;
				Long before = LogisticsNative.stock(entity, resource);
				if (before != null) found.add(new FluidTarget(w, i, entity, before));
			}
		});
		return found;
	}

	void fluidFilled(ServerLevel level, FluidTarget target, MaterialProvenance.Resource resource, int offered, int committed) {
		long start = System.nanoTime();
		var watch = target.watch;
		if (!watch.authorized() || !watch.nodes.get(target.node).same(level)) return;
		Long after = LogisticsNative.stock(target.entity, resource);
		if (after == null || after - target.previous != committed || !watch.acceptsEvent(level)) return;
		watch.ledger.append(level.getGameTime(), "transfer", committed == offered ? "committed" : committed == 0 ? "rejected" : "partial",
			-1, target.node, resource, offered, committed, null, null, "Create FluidNetwork EXECUTE fill and same-call controller stock");
		measure(watch, start);
	}

	private static void measure(Watch watch, long start) {
		long elapsed = System.nanoTime() - start;
		watch.hookCalls++;
		watch.hookNanos += elapsed;
		watch.maxHookNanos = Math.max(watch.maxHookNanos, elapsed);
	}

	Map<String, Object> show(Watch w, ServerLevel level, long after, long until, int size, List<Integer> path) {
		var page = w.ledger.page(after, until, size);
		var ancestry = new LinkedHashMap<Long, MaterialProvenance.Ancestry>();
		for (var event : page.events()) if (event.kind().equals("transfer") && event.committed() > 0)
			ancestry.put(event.sequence(), w.ledger.ancestry(event));
		// Balances cover the whole live window, independently of event page fences.
		var balances = new LinkedHashMap<Integer, MaterialProvenance.Balance>();
		for (int i = 0; i < w.nodes.size(); i++) {
			var endpoint = w.nodes.get(i);
			Long stock = LogisticsNative.stock(endpoint.entity.get(), w.resource);
			if (stock != null && endpoint.initialStock != null) balances.put(i, w.ledger.balance(i, w.resource, endpoint.initialStock, stock));
		}
		var result = new LinkedHashMap<String, Object>();
		result.put("worldSession", session); result.put("dimension", w.dimension);
		result.put("resource", w.resource); result.put("openedTick", w.openedTick);
		result.put("sampleTick", level.getGameTime()); result.put("worldAtomicity", "opening_topology_and_cross_tick_event_window");
		result.put("topology", w.topology); result.put("page", page); result.put("ancestry", ancestry);
		result.put("topologyFreshness", "opening_tick_only; motion_can_change_without_a_block_replacement");
		result.put("delivery", page.events().stream().anyMatch(e -> e.kind().equals("transfer") && e.committed() > 0) ? "delivery_confirmed_on_listed_edges" : "unknown");
		result.put("balances", balances);
		result.put("balanceCoverage", w.ledger.coverage(0, w.ledger.latest()));
		result.put("balanceScope", w.resource.kind().equals("fluid") ? "native_controller_tanks_since_open; source_not_instrumented"
			: "depot_main_slot_chute_buffer_and_plain_barrel_since_open; residual_includes_unobserved_flows");
		if (!path.isEmpty()) result.put("path", w.ledger.path(path, until));
		result.put("filtering", "plain_brass_funnel_item_rule_at_opening; custom_and_quantity_admission_unknown");
		result.put("coverage", w.resource.kind().equals("fluid")
			? "audited_native_controller_receipt; upstream_unknown" : "audited_native_calls_for_unpatched_items_only; unobserved_paths_and_components_remain_unknown");
		result.put("metrics", Map.of("eventGaps", w.ledger.gaps(), "publishedSequence", w.ledger.latest(),
			"correlationRecords", w.origins.size(), "hookCalls", w.hookCalls, "hookNanos", w.hookNanos, "maxHookNanos", w.maxHookNanos));
		return result;
	}
}
*///?}
