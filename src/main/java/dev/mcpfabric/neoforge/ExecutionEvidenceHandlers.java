package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.handlers.support.Gates;
import dev.mcpfabric.handlers.support.Levels;
import dev.mcpfabric.recipes.ExecutionEvidence;
import dev.mcpfabric.recipes.MachineSemantics;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
*///?}

//? if <1.21.2 {
/*final class ExecutionEvidenceHandlers {
	private static final Gson JSON = new Gson();

	static boolean enabled() {
		return Boolean.getBoolean("mechagent.experimentalRecipeIntelligence")
			&& Boolean.getBoolean("mechagent.experimentalProductionFeasibility")
			&& Boolean.getBoolean("mechagent.experimentalExecutionEvidence");
	}

	private ExecutionEvidenceHandlers() {}

	static void register(RpcRouter router, Supplier<RuntimeRecipeIndex> indexSupplier) {
		router.register("experimental.executionEvidence", ctx -> RecipeHandlers.onServer(ctx, indexSupplier, index -> {
			Gates.vision();
			long epoch = RecipeHandlers.epoch(ctx);
			if (index.epoch() != epoch) throw new RpcException("stale_epoch", "Obtain a current recipe epoch.");
			var response = new JsonObject();
			response.addProperty("schema", ExecutionEvidence.SCHEMA);
			response.addProperty("epoch", Long.toString(epoch));
			String createStatus = CreateAdapterProvider.status(McpFabric.platform());
			if (!createStatus.equals("detected")) { response.addProperty("status", createStatus); return response; }
			if (!CreateAdapterProvider.isVerifiedRuntime(McpFabric.platform())) { response.addProperty("status", "unsupported_version"); return response; }
			var service = NeoForgeEntrypoint.executionEvidence();
			if (service == null) throw RpcException.unavailable("Execution evidence service unavailable.");
			String owner = ctx.credentialId();
			long now = System.nanoTime();
			if (ctx.getString("mode").equals("start")) {
				var graph = index.current(epoch);
				if (graph == null) throw new RpcException("index_not_ready", "Wait for the live recipe index.");
				String recipeId = ctx.getString("recipeId");
				var id = recipeId.length() <= 256 ? ResourceLocation.tryParse(recipeId) : null;
				if (id == null) throw RpcException.badRequest("Invalid recipe ID.");
				var row = graph.recipe(id.toString()).orElse(null);
				String contract = row == null ? "" : switch (row.type()) {
					case "create:mixing" -> ExecutionNative.MIXER;
					case "create:pressing" -> ExecutionNative.PRESS;
					case "create:deploying" -> ExecutionNative.DEPLOYER;
					case "create:sequenced_assembly" -> ExecutionNative.DEPOT;
					default -> "";
				};
				if (contract.isEmpty() || !MachineSemantics.nativeContract(row)) {
					response.addProperty("status", "unsupported_recipe_contract"); return response;
				}
				String dim = ctx.optString("dimension", "");
				if (dim.length() > 256) throw RpcException.badRequest("Invalid dimension.");
				var level = Levels.resolve(ServerHolder.get(), dim);
				var pos = position(ctx, "position");
				var receiver = ctx.has("receiver") ? position(ctx, "receiver") : null;
				if (receiver != null && (!contract.equals(ExecutionNative.MIXER) || receiver.getY() != pos.getY() - 3
						|| Math.abs(receiver.getX() - pos.getX()) + Math.abs(receiver.getZ() - pos.getZ()) != 1))
					throw RpcException.badRequest("A receiver must be one horizontal block from the basin and one block below it.");
				var watch = new ExecutionEvidenceService.Watch(owner, level, pos, receiver, row.id(), contract);
				if (!watch.valid(level) || !ExecutionNative.exact(watch.device.get(), contract)
						|| watch.mixer() && !ExecutionNative.exact(watch.basin.get(), ExecutionNative.BASIN)) {
					response.addProperty("status", "position_unavailable_or_wrong_device");
					return response;
				}
				var handle = service.start(watch, now);
				if (handle == null) throw new RpcException("quota_exceeded", "Evidence lease quota exhausted.");
				response.addProperty("status", "watching");
				response.addProperty("handle", handle);
				response.addProperty("ttlSeconds", 60);
				return response;
			}
			String handle = ctx.getString("handle");
			if (handle.length() != 43) throw RpcException.badRequest("Invalid evidence handle.");
			if (ctx.getString("mode").equals("cancel")) {
				response.addProperty("status", service.cancel(owner, handle) ? "cancelled" : "unavailable_or_expired");
				return response;
			}
			if (!ctx.getString("mode").equals("sample")) throw RpcException.badRequest("Invalid evidence mode.");
			var watch = service.get(owner, handle, now);
			if (watch == null) { response.addProperty("status", "unavailable_or_expired"); return response; }
			var level = Levels.resolve(ServerHolder.get(), watch.dimension);
			if (!watch.valid(level)) {
				service.cancel(owner, handle);
				response.addProperty("status", "chain_ended_identity_or_load_state_changed"); return response;
			}
			long after = ctx.optLong("eventAfter", 0);
			if (after < 0 || after > watch.sequence) throw RpcException.badRequest("Invalid evidence cursor.");
			int tick = level.getServer().getTickCount();
			var budget = index.feasibilityBudget();
			if (!budget.mayStart(tick)) { response.addProperty("status", "budget_exhausted"); return response; }
			var active = level.getRecipeManager().byKey(ResourceLocation.parse(watch.recipeId)).orElse(null);
			var graph = index.current(epoch);
			var row = graph == null ? null : graph.recipe(watch.recipeId).orElse(null);
			if (active == null || row == null) { response.addProperty("status", "recipe_unavailable"); return response; }
			long started = System.nanoTime();
			try {
				response.add("evidence", JSON.toJsonTree(service.sample(watch, level, row, active.value(), after)));
				response.addProperty("status", "sampled");
			} catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
				response.addProperty("status", "native_observation_unavailable");
			} finally {
				long elapsed = System.nanoTime() - started;
				budget.record(tick, 1, elapsed);
				response.addProperty("observationNanos", elapsed);
			}
			return response;
		}));
	}

	private static BlockPos position(RpcContext ctx, String key) throws RpcException {
		var values = new RpcContext(ctx.method(), ctx.getObject(key));
		int x = values.getInt("x"), y = values.getInt("y"), z = values.getInt("z");
		if (Math.abs((long)x) > 30_000_000 || y < -2048 || y > 2047 || Math.abs((long)z) > 30_000_000)
			throw RpcException.badRequest("Position outside observation coordinate bounds.");
		return new BlockPos(x, y, z);
	}
}
*///?}
