package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.handlers.support.Gates;
import dev.mcpfabric.handlers.support.Levels;
import dev.mcpfabric.recipes.MaterialProvenance;
import java.util.ArrayList;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
*///?}

//? if <1.21.2 {
/*final class LogisticsHandlers {
	private static final Gson JSON = new Gson();
	static boolean enabled() { return ExecutionEvidenceHandlers.enabled() && Boolean.getBoolean("mechagent.experimentalMaterialProvenance"); }
	static boolean closureEnabled() { return enabled() && Boolean.getBoolean("mechagent.experimentalLogisticsClosure"); }
	private LogisticsHandlers() {}

	static void register(RpcRouter router, Supplier<RuntimeRecipeIndex> indices) {
		router.register("experimental.materialProvenance", ctx -> RecipeHandlers.onServer(ctx, indices, index -> {
			Gates.vision();
			long epoch = RecipeHandlers.epoch(ctx);
			if (index.epoch() != epoch) throw new RpcException("stale_epoch", "Obtain the current recipe Epoch.");
			var body = new JsonObject();
			body.addProperty("schema", MaterialProvenance.SCHEMA);
			body.addProperty("epoch", Long.toString(epoch));
			body.addProperty("adapterVersion", "Create 6.0.10 / NeoForge");
			String create = CreateAdapterProvider.status(McpFabric.platform());
			if (!create.equals("detected")) { body.addProperty("status", create); return body; }
			if (!CreateAdapterProvider.isVerifiedRuntime(McpFabric.platform())) { body.addProperty("status", "unsupported_version"); return body; }
			var service = NeoForgeEntrypoint.logistics();
			if (service == null) throw RpcException.unavailable("Material provenance service unavailable.");
			String mode = ctx.getString("mode");
			long now = System.nanoTime();
			String owner = ctx.credentialId();
			if (mode.equals("start")) {
				String dimension = ctx.optString("dimension", "");
				boolean fluid = ctx.has("fluidId");
				if (fluid && (!closureEnabled() || ctx.has("itemId"))) throw RpcException.badRequest("Choose exactly one supported resource.");
				String resource = ctx.getString(fluid ? "fluidId" : "itemId");
				var id = resource.length() <= 256 ? ResourceLocation.tryParse(resource) : null;
				if (dimension.length() > 256 || id == null) throw RpcException.badRequest("Invalid dimension or item identifier.");
				var positions = new ArrayList<BlockPos>();
				for (var xyz : ctx.getVec3List("positions", LogisticsService.NODE_LIMIT)) {
					if (xyz[0] != Math.rint(xyz[0]) || xyz[1] != Math.rint(xyz[1]) || xyz[2] != Math.rint(xyz[2])
							|| Math.abs(xyz[0]) > 30_000_000 || Math.abs(xyz[2]) > 30_000_000 || xyz[1] < -2048 || xyz[1] > 2047)
						throw RpcException.badRequest("Expected bounded integer coordinates.");
					var p = new BlockPos((int) xyz[0], (int) xyz[1], (int) xyz[2]);
					if (positions.contains(p)) throw RpcException.badRequest("Duplicate position.");
					if (!positions.isEmpty() && positions.getFirst().distManhattan(p) > 64)
						throw RpcException.badRequest("Keep positions within 64 blocks of the first node.");
					positions.add(p);
				}
				if (positions.isEmpty()) throw RpcException.badRequest("At least one explicit node is required.");
				var level = Levels.resolve(ServerHolder.get(), dimension);
				var budget = index.feasibilityBudget();
				int tick = level.getServer().getTickCount();
				if (!budget.mayStart(tick)) { body.addProperty("status", "budget_exhausted"); return body; }
				long started = System.nanoTime();
				try {
					var watch = new LogisticsService.Watch(owner, level, positions, id.toString(), fluid);
					var handle = service.create(watch, now);
					if (handle == null) throw new RpcException("quota_exceeded", "Logistics lease quota exhausted.");
					body.addProperty("handle", handle);
					body.addProperty("ttlSeconds", 180);
					body.addProperty("status", "watching");
				} finally { budget.record(tick, 1, System.nanoTime() - started); }
				return body;
			}
			String handle = ctx.getString("handle");
			if (handle.length() != 43) throw RpcException.badRequest("Invalid handle.");
			if (mode.equals("cancel")) {
				body.addProperty("status", service.cancel(owner, handle) ? "cancelled" : "unavailable_or_expired"); return body;
			}
			if (!mode.equals("read")) throw RpcException.badRequest("Invalid mode.");
			var watch = service.get(owner, handle, now);
			if (watch == null) { body.addProperty("status", "unavailable_or_expired"); return body; }
			var level = Levels.resolve(ServerHolder.get(), watch.dimension);
			if (!watch.valid(level)) {
				service.cancel(owner, handle); body.addProperty("status", "scope_changed"); return body;
			}
			int tick = level.getServer().getTickCount();
			var budget = index.feasibilityBudget();
			if (!budget.mayStart(tick)) { body.addProperty("status", "budget_exhausted"); return body; }
			long started = System.nanoTime();
			try {
				var path = new ArrayList<Integer>();
				if (ctx.has("path")) {
					var value = ctx.params().get("path");
					if (!closureEnabled() || !value.isJsonArray() || value.getAsJsonArray().size() < 2 || value.getAsJsonArray().size() > 12)
						throw new IllegalArgumentException("path length");
					for (var node : value.getAsJsonArray()) {
						if (!node.isJsonPrimitive() || !node.getAsJsonPrimitive().isNumber()
								|| node.getAsDouble() != node.getAsInt() || node.getAsInt() < 0
								|| node.getAsInt() >= watch.nodes.size() || path.contains(node.getAsInt()))
							throw new IllegalArgumentException("path node");
						path.add(node.getAsInt());
					}
				}
				body.add("evidence", JSON.toJsonTree(service.show(watch, level, ctx.optLong("after", 0),
					ctx.optLong("untilSequence", watch.ledger.latest()), ctx.optInt("limit", 16), path)));
				body.addProperty("status", "sampled");
				body.addProperty("observationNanos", System.nanoTime() - started);
			} catch (IllegalArgumentException error) { throw RpcException.badRequest("Invalid event pagination."); }
			finally { budget.record(tick, 1, System.nanoTime() - started); }
			return body;
		}));
	}
}
*///?}
