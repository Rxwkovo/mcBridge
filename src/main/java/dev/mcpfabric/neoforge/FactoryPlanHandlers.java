package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.recipes.FactoryPlanner;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;

final class FactoryPlanHandlers {
	private FactoryPlanHandlers() {}

	static boolean enabled() {
		return Boolean.getBoolean("mechagent.experimentalRecipeIntelligence")
			&& Boolean.getBoolean("mechagent.experimentalProductionFeasibility")
			&& Boolean.getBoolean("mechagent.experimentalFactoryPlanner");
	}

	static void register(RpcRouter router, Supplier<RuntimeRecipeIndex> indices) {
		router.register("experimental.factoryPlan", ctx -> {
			String mode = ctx.getString("mode");
			long epoch = RecipeHandlers.epoch(ctx);
			var request = mode.equals("start") ? request(ctx) : null;
			return RecipeHandlers.onServer(ctx, indices, index -> {
				if (epoch != index.epoch()) throw new RpcException("stale_epoch", "Recipes changed; obtain the current epoch.");
				String owner = ctx.credentialId();
				long now = System.nanoTime();
				var jobs = index.plans();
				var authorized = (java.util.function.BooleanSupplier) () -> McpFabric.config().enableRegistryRead
					&& McpFabric.readCredentialIsActive(owner);
				var response = new JsonObject();
				if (mode.equals("start")) {
					var graph = index.current(epoch);
					if (graph == null) throw new RpcException("index_not_ready", "Obtain a current ready recipe index.");
					if (request.producerOffset() > graph.find(request.goal().resource()).size())
						throw RpcException.badRequest("Producer offset is out of range.");
					String id = jobs.start(owner, Long.toString(epoch), index.state(), graph, request, now, authorized);
					if (id == null) throw new RpcException("quota_exceeded", "Factory plan job budget exhausted.");
					response.addProperty("status", "accepted");
					response.addProperty("planId", id);
					response.addProperty("ttlSeconds", 120);
				} else {
					String id = ctx.getString("planId");
					if (id.length() != 43) throw RpcException.badRequest("Invalid plan ID.");
					if (mode.equals("read")) response = jobs.read(owner, id, now, authorized);
					else if (mode.equals("cancel")) response.addProperty("status", jobs.cancel(owner, id) ? "cancelled" : "unavailable_or_expired");
					else throw RpcException.badRequest("Invalid factory plan mode.");
					response.addProperty("planId", id);
				}
				response.addProperty("schema", FactoryPlanner.SCHEMA);
				response.addProperty("epoch", Long.toString(epoch));
				var contracts = new JsonObject();
				var platform = McpFabric.platform();
				contracts.addProperty("minecraft", platform.minecraftVersion());
				contracts.addProperty("create", CreateAdapterProvider.version(platform));
				contracts.addProperty("createStatus", CreateAdapterProvider.status(platform));
				response.add("contracts", contracts);
				return response;
			});
		});
	}

	private static FactoryPlanner.Request request(RpcContext ctx) throws RpcException {
		String target = RecipeHandlers.resource(ctx);
		long quantity = ctx.optLong("quantity", 1);
		String per = ctx.optString("per", "minute");
		int seconds = switch (per) {
			case "second" -> 1;
			case "minute" -> 60;
			case "hour" -> 3600;
			default -> throw RpcException.badRequest("Use a second, minute or hour interval.");
		};
		int depth = ctx.optInt("depth", 4), graphLimit = ctx.optInt("graphLimit", 64);
		int candidates = ctx.optInt("candidateLimit", 4), offset = ctx.optInt("producerOffset", 0);
		if (quantity < 1 || quantity > 1_000_000_000L || depth < 0 || depth > 12 || graphLimit < 1
				|| graphLimit > 96 || candidates < 1 || candidates > 4 || offset < 0 || offset > 32768)
			throw RpcException.badRequest("Invalid planner bounds.");
		var routes = RecipeHandlers.selections(ctx, "routes", 64);
		if (offset > 0 && routes.containsKey(target)) throw RpcException.badRequest("An explicit target route cannot use a producer offset.");
		Double power = ctx.has("powerBudgetSu") ? ctx.optDouble("powerBudgetSu", 0) : null;
		if (power != null && (power < 0 || power > 1_000_000_000)) throw RpcException.badRequest("Invalid SU budget.");
		return new FactoryPlanner.Request(new FactoryPlanner.Goal(target, quantity, per, seconds), depth, graphLimit,
			offset, candidates, routes, RecipeHandlers.selections(ctx, "alternatives", 96), stock(ctx),
			machines(ctx, "preferMachines"), machines(ctx, "forbidMachines"), power, area(ctx));
	}

	private static List<String> machines(RpcContext ctx, String key) throws RpcException {
		var names = ctx.getStringList(key);
		if (names.size() > 24 || names.stream().anyMatch(n -> !n.matches("[a-z0-9_]{1,64}")))
			throw RpcException.badRequest("Invalid machine category list.");
		return names;
	}

	private static Map<String, Long> stock(RpcContext ctx) throws RpcException {
		if (!ctx.has("initialMaterials")) return Map.of();
		var input = ctx.getObject("initialMaterials");
		if (input.size() > 32) throw RpcException.badRequest("Too many opening material entries.");
		var stock = new TreeMap<String, Long>();
		for (var entry : input.entrySet()) {
			var row = new JsonObject();
			row.addProperty("target", entry.getKey());
			row.add("quantity", entry.getValue());
			var decoded = new RpcContext("plannerMaterial", row);
			long quantity = decoded.optLong("quantity", -1);
			if (quantity < 0 || quantity > 1_000_000_000L) throw RpcException.badRequest("Invalid opening quantity.");
			stock.put(RecipeHandlers.resource(decoded), quantity);
		}
		return stock;
	}

	private static FactoryPlanner.Region area(RpcContext ctx) throws RpcException {
		if (!ctx.has("area")) return null;
		var area = new RpcContext("plannerArea", ctx.getObject("area"));
		String dimension = area.getString("dimension");
		if (dimension.length() > 256 || ResourceLocation.tryParse(dimension) == null) throw RpcException.badRequest("Invalid area dimension.");
		var low = position(area.getVec3("minimum"));
		var high = position(area.getVec3("maximum"));
		if (high.x() < low.x() || high.y() < low.y() || high.z() < low.z()
				|| high.x()-low.x() > 128 || high.y()-low.y() > 128 || high.z()-low.z() > 128)
			throw RpcException.badRequest("Invalid area ordering or extent.");
		return new FactoryPlanner.Region(dimension, low, high);
	}

	private static FactoryPlanner.Position position(double[] v) throws RpcException {
		if (v[0] != Math.rint(v[0]) || v[1] != Math.rint(v[1]) || v[2] != Math.rint(v[2])
				|| Math.abs(v[0]) > 30_000_000 || v[1] < -2048 || v[1] > 2047 || Math.abs(v[2]) > 30_000_000)
			throw RpcException.badRequest("Invalid area position.");
		return new FactoryPlanner.Position((int) v[0], (int) v[1], (int) v[2]);
	}
}
*///?}
