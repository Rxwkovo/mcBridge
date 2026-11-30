package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.compatibility.TickBudget;
import dev.mcpfabric.handlers.support.Gates;
import dev.mcpfabric.handlers.support.Levels;
import dev.mcpfabric.recipes.MachineSemantics;
import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.ProductionFeasibility;
import dev.mcpfabric.recipes.ProductionFeasibility.Outcome;
import dev.mcpfabric.recipes.ProductionFeasibility.Status;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
*///?}

/** Opt-in RPC layer. Read authorization and all world reads are checked on the server thread. */
//? if <1.21.2 {
/*final class FeasibilityHandlers {
	private static final Gson JSON = new Gson();
	private record Position(String dimension, BlockPos pos) {}

	private FeasibilityHandlers() {}

	static void register(RpcRouter router, Supplier<RuntimeRecipeIndex> service) {
		router.register("experimental.machineSemanticsCapabilities", ctx -> RecipeHandlers.onServer(ctx, service, index -> {
			var result = envelope(index);
			result.addProperty("machine_schema", MachineSemantics.SCHEMA);
			result.add("create_categories", JSON.toJsonTree(MachineSemantics.catalogue()));
			result.addProperty("world_policy", "explicit_positions_only; loaded_chunks_only; no Capability providers invoked");
			result.addProperty("world_budget", "8 machine observations per server tick, cooperative 2 ms between observations");
			result.addProperty("processing_policy", "unknown without direct evidence of active recipe or workpiece progress");
			return result;
		}));
		router.register("experimental.machineSemanticsInspect", ctx -> RecipeHandlers.onServer(ctx, service, index -> {
			var graph = current(index, ctx);
			var recipe = graph.recipe(recipeId(ctx)).orElseThrow(() -> RpcException.notFound("Recipe ID unavailable in current index."));
			var result = envelope(index);
			result.addProperty("machine_schema", MachineSemantics.SCHEMA);
			result.add("semantics", describe(recipe));
			return result;
		}));
		router.register("experimental.productionEvaluate", ctx -> RecipeHandlers.onServer(ctx, service, index -> {
			var graph = current(index, ctx);
			String id = recipeId(ctx);
			String target = ctx.optString("target", "");
			var root = graph.recipe(id);
			var result = envelope(index);
			result.addProperty("assessment_scope", "selected_stages_and_explicit_positions");
			result.addProperty("graph_completeness", "selected_segment_only");
			result.addProperty("execution_authority", false);
			if (root.isEmpty()) {
				result.addProperty("recipe_presence", "unknown_in_current_index");
				result.addProperty("static", "unknown");
				result.addProperty("world", "unknown");
				result.addProperty("processing", "unknown");
				return result;
			}
			if (!target.isEmpty() && (target.length() > 270 || root.get().outputs().stream().noneMatch(o -> o.resource().equals(target)
					&& (o.probability() == null || o.probability() > 0))))
				throw RpcException.badRequest("Selected root recipe has no known positive output for target.");
			if (!target.isEmpty()) result.addProperty("target", target);
			var selected = new LinkedHashMap<String, ProcessRecipe>();
			selected.put(id, root.get());
			var links = new JsonArray();
			for (var entry : entries(ctx, "dependencies", 7).entrySet()) {
				String childId = validId(entry.getKey());
				var parent = selected.get(new RpcContext(ctx.method(), entry.getValue()).getString("parentRecipeId"));
				var child = graph.recipe(childId).orElseThrow(() -> RpcException.notFound("Dependency recipe unavailable in current index."));
				if (parent == null || selected.containsKey(childId))
					throw RpcException.badRequest("Specify an earlier parent for each unique dependency, root first.");
				var shared = child.outputs().stream().filter(o -> o.probability() == null || o.probability() > 0)
					.map(ProcessRecipe.Output::resource).filter(resource -> parent.inputs().stream().anyMatch(input -> input.alternatives().contains(resource)))
					.distinct().sorted().toList();
				if (shared.isEmpty()) throw RpcException.badRequest("Dependency has no known output matching a declared parent input.");
				selected.put(childId, child);
				var edge = new JsonObject();
				edge.addProperty("parentRecipeId", parent.id()); edge.addProperty("recipeId", childId);
				edge.add("matchingResourceIds", JSON.toJsonTree(shared)); links.add(edge);
			}
			if (selected.values().stream().mapToInt(recipe -> 1 + recipe.steps().size()).sum() > 48)
				throw RpcException.badRequest("Stage budget exhausted. Evaluate a smaller route segment.");
			for (var recipe : List.copyOf(selected.values())) {
				for (var step : recipe.steps()) selected.putIfAbsent(step.id(), step);
			}
			var positions = entries(ctx, "positions", 8);
			if (!positions.isEmpty()) Gates.vision();
			var locations = new LinkedHashMap<String, Position>();
			for (var entry : positions.entrySet()) {
				if (!selected.containsKey(entry.getKey())) throw RpcException.badRequest("Position must bind a selected recipe or ordered assembly step.");
				locations.put(entry.getKey(), position(new RpcContext(ctx.method(), entry.getValue())));
			}
			var assessments = new JsonArray();
			boolean worldBlocked = false, hasWorldEvidence = false, someStatic = false, allStatic = true;
			long started = System.nanoTime();
			for (var recipe : selected.values()) {
				var stage = describe(recipe);
				String staticStatus = stage.get("static").getAsString();
				someStatic |= !staticStatus.equals("unsupported");
				allStatic &= staticStatus.equals("feasible");
				Status world = Status.unknown;
				if (positions.containsKey(recipe.id()) && MachineSemantics.nativeContract(recipe)
						&& !MachineSemantics.requirement(recipe.type()).alternatives().isEmpty()
						&& CreateAdapterProvider.isVerifiedRuntime(McpFabric.platform())) {
					var location = locations.get(recipe.id());
					var server = ServerHolder.get();
					var level = Levels.resolve(server, location.dimension());
					long tick = server.getTickCount();
					TickBudget budget = index.feasibilityBudget();
					if (budget.mayStart(tick)) {
						long sampleStart = System.nanoTime();
						var observation = Create610MachineObservation.observe(level, location.pos(), recipe);
						long nanos = System.nanoTime() - sampleStart;
						budget.record(tick, 1, nanos);
						stage.add("observation", JSON.toJsonTree(observation));
						stage.addProperty("observation_nanos", nanos);
						world = ProductionFeasibility.summarize(observation.checks().stream().filter(check -> !check.condition().equals("processing")).toList());
						worldBlocked |= world == Status.infeasible;
						hasWorldEvidence |= observation.checks().stream().anyMatch(check -> check.outcome() == Outcome.satisfied);
					} else stage.addProperty("runtime_reason", "server_tick_observation_budget_exhausted");
				} else stage.addProperty("runtime_reason", positions.containsKey(recipe.id()) ? "no_audited_runtime_contract" : "position_not_bound");
				stage.addProperty("world", world.name());
				stage.addProperty("processing", "unknown");
				assessments.add(stage);
			}
			result.addProperty("recipe_presence", "present");
			result.addProperty("static", allStatic ? "feasible" : someStatic ? "partial" : "unsupported");
			result.addProperty("world", worldBlocked ? "infeasible" : hasWorldEvidence ? "partial" : "unknown");
			result.addProperty("processing", "unknown");
			result.addProperty("world_snapshot_scope", "same_server_thread_call; Create kinetic flags may reflect last applied network update");
			result.addProperty("server_evaluation_nanos", System.nanoTime() - started);
			result.add("stages", assessments);
			result.add("selected_dependencies", links);
			return result;
		}));
	}

	private static JsonObject describe(ProcessRecipe recipe) {
		var definition = MachineSemantics.requirement(recipe.type());
		var result = new JsonObject();
		result.addProperty("recipeId", recipe.id());
		result.addProperty("decoder", recipe.decoder());
		result.addProperty("recipe_status", recipe.status());
		result.add("machine_requirement", JSON.toJsonTree(definition));
		result.add("processing_conditions", JSON.toJsonTree(recipe.conditions()));
		result.add("unknown_recipe_fields", JSON.toJsonTree(recipe.unknownFields()));
		result.add("ordered_steps", JSON.toJsonTree(MachineSemantics.steps(recipe)));
		if (MachineSemantics.nativeContract(recipe)) {
			result.addProperty("category_compatibility", "native_recipe_contract");
			result.addProperty("static", "exact".equals(recipe.status()) ? "feasible" : "partial");
		} else {
			result.addProperty("category_compatibility", definition.scope().equals("unsupported") ? "unsupported" : "conditional_recipe_contract");
			result.addProperty("static", definition.scope().equals("unsupported") || recipe.status().equals("unsupported") ? "unsupported" : "partial");
		}
		return result;
	}

	private static JsonObject envelope(RuntimeRecipeIndex index) {
		var result = new JsonObject();
		result.addProperty("schema", ProductionFeasibility.SCHEMA);
		result.addProperty("epoch", Long.toString(index.epoch()));
		result.addProperty("index_status", index.state());
		result.addProperty("source", "active_server_recipe_manager");
		result.addProperty("adapter_version", "create-" + MachineSemantics.CREATE_VERSION);
		result.addProperty("create_status", CreateAdapterProvider.status(McpFabric.platform()));
		String version = CreateAdapterProvider.version(McpFabric.platform());
		if (version != null) result.addProperty("loaded_create_version", version);
		result.addProperty("experimental", true);
		return result;
	}

	private static dev.mcpfabric.recipes.ProductionGraph current(RuntimeRecipeIndex index, RpcContext ctx) throws RpcException {
		long epoch = RecipeHandlers.epoch(ctx);
		var graph = index.current(epoch);
		if (graph == null) throw new RpcException(index.epoch() != epoch ? "stale_epoch" : "index_not_ready", "Obtain a current ready recipe epoch.");
		return graph;
	}

	private static String recipeId(RpcContext ctx) throws RpcException { return validId(ctx.getString("recipeId")); }
	private static String validId(String id) throws RpcException {
		if (id.length() > 256 || ResourceLocation.tryParse(id) == null) throw RpcException.badRequest("Invalid recipe ID.");
		return id;
	}

	private static LinkedHashMap<String, JsonObject> entries(RpcContext ctx, String name, int limit) throws RpcException {
		var result = new LinkedHashMap<String, JsonObject>();
		var value = ctx.optObject(name);
		if (value == null) return result;
		if (value.size() > limit) throw RpcException.badRequest("Too many " + name + ".");
		for (var entry : value.entrySet()) {
			validId(entry.getKey());
			if (!entry.getValue().isJsonObject()) throw RpcException.badRequest("Expected objects in " + name + ".");
			result.put(entry.getKey(), entry.getValue().getAsJsonObject());
		}
		return result;
	}

	private static Position position(RpcContext ctx) throws RpcException {
		String dimension = ctx.optString("dimension", "");
		int x = ctx.getInt("x"), y = ctx.getInt("y"), z = ctx.getInt("z");
		if (dimension.length() > 256 || Math.abs((long) x) > 30_000_000 || Math.abs((long) z) > 30_000_000 || y < -2048 || y > 2047)
			throw RpcException.badRequest("Position outside observation coordinate bounds.");
		return new Position(dimension, new BlockPos(x, y, z));
	}
}
*///?}
