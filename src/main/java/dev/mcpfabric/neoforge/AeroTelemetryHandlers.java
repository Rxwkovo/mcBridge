package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.MainThread;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.handlers.support.Gates;
import dev.mcpfabric.handlers.support.Levels;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
*///?}

/**
 * Opt-in read-only telemetry RPCs for Sable 2.0.4 + Create: Aeronautics / Simulated on NeoForge 1.21.1.
 * Disabled unless {@code -Dmechagent.experimentalAeroTelemetry=true} is set.
 */
//? if <1.21.2 {
/*final class AeroTelemetryHandlers {
	static boolean enabled() {
		return Boolean.getBoolean("mechagent.experimentalAeroTelemetry");
	}

	private AeroTelemetryHandlers() {}

	private interface Work {
		JsonElement run(MinecraftServer server) throws RpcException;
	}

	private static JsonElement onServer(Work work) throws RpcException {
		MinecraftServer server = ServerHolder.get();
		if (server == null) throw RpcException.noServer();
		return MainThread.call(server, McpFabric.config().callTimeoutMs, () -> {
			Gates.vision();
			return work.run(server);
		});
	}

	static void register(RpcRouter router, Supplier<AeroTraceService> traceSupplier) {
		router.register("experimental.aeroCatalog", ctx -> onServer(server -> {
			Gates.registryRead();
			ServerLevel level = Levels.resolve(server, ctx.optString("dimension", null));
			List<String> blockIds = ctx.getStringList("blockIds");
			return NeoForgeSableAdapter.readCatalog(level, blockIds);
		}));

		router.register("experimental.aeroSublevels", ctx -> onServer(server -> {
			ServerLevel level = Levels.resolve(server, ctx.optString("dimension", null));
			int offset = ctx.optInt("offset", 0);
			int limit = ctx.optInt("limit", 32);
			return NeoForgeSableAdapter.listSubLevels(level, offset, limit);
		}));

		router.register("experimental.aeroSublevelState", ctx -> onServer(server -> {
			ServerLevel level = Levels.resolve(server, ctx.optString("dimension", null));
			UUID uuid = parseUuid(ctx.getString("uuid"));
			List<double[]> samplePoints = ctx.has("samplePoints") ? ctx.getVec3List("samplePoints", 16) : List.of();
			return NeoForgeSableAdapter.readSubLevelState(level, uuid, samplePoints);
		}));

		router.register("experimental.aeroTrace", ctx -> onServer(server -> handleTrace(ctx, server, traceSupplier.get())));
	}

	private static JsonObject handleTrace(RpcContext ctx, MinecraftServer server, AeroTraceService service)
			throws RpcException {
		String gate = NeoForgeSableAdapter.checkGate();
		if (!"ok".equals(gate)) {
			return NeoForgeSableAdapter.unavailability(gate, "The native telemetry fixture mod versions are required.");
		}
		if (service == null) {
			throw RpcException.unavailable("Aero trace service unavailable.");
		}
		String mode = ctx.getString("mode");
		String owner = ctx.credentialId() == null ? "local" : ctx.credentialId();
		long now = System.nanoTime();
		return switch (mode) {
			case "start" -> {
				ServerLevel level = Levels.resolve(server, ctx.optString("dimension", null));
				UUID uuid = parseUuid(ctx.getString("uuid"));
				try {
					if (NeoForgeSableAdapter.findSubLevel(level, uuid) == null) {
						throw RpcException.notFound("Sub-level not found in dimension " + Levels.dimensionId(level) + ".");
					}
				} catch (RpcException e) {
					throw e;
				} catch (ReflectiveOperationException | LinkageError e) {
					throw RpcException.unavailable("Sable sub-level lookup failed: " + e.getClass().getSimpleName());
				}
				String handle = service.start(owner, level, uuid, now);
				if (handle == null) throw new RpcException("quota_exceeded", "Aero trace lease quota exhausted.");
				JsonObject out = new JsonObject();
				out.addProperty("schemaVersion", 1);
				out.addProperty("status", "tracing");
				out.addProperty("handle", handle);
				out.addProperty("ttlSeconds", 30);
				out.addProperty("maxSamples", AeroTraceService.MAX_SAMPLES);
				out.add("realClock", readClockSafe(level));
				yield out;
			}
			case "sample" -> {
				String handle = requireHandle(ctx);
				long since = ctx.optLong("sinceSequence", 0);
				int limit = ctx.optInt("limit", 100);
				if (since < 0 || limit < 1 || limit > AeroTraceService.MAX_SAMPLES) {
					throw RpcException.badRequest("sinceSequence must be >= 0 and limit must be 1.." + AeroTraceService.MAX_SAMPLES + ".");
				}
				JsonObject res = service.sample(owner, handle, since, limit, now);
				if (res == null) yield NeoForgeSableAdapter.unavailability("unavailable_or_expired", "Trace lease not found or expired.");
				res.addProperty("schemaVersion", 1);
				yield res;
			}
			case "stop" -> {
				String handle = requireHandle(ctx);
				JsonObject out = new JsonObject();
				out.addProperty("schemaVersion", 1);
				out.addProperty("status", service.stop(owner, handle) ? "stopped" : "unavailable_or_expired");
				yield out;
			}
			default -> throw RpcException.badRequest("Param 'mode' must be start, sample, or stop.");
		};
	}

	private static JsonObject readClockSafe(ServerLevel level) {
		try {
			return NeoForgeSableAdapter.readClock(level);
		} catch (ReflectiveOperationException e) {
			return new JsonObject();
		}
	}

	private static String requireHandle(RpcContext ctx) throws RpcException {
		String handle = ctx.getString("handle");
		if (handle.length() != 43) throw RpcException.badRequest("Invalid trace handle.");
		return handle;
	}

	private static UUID parseUuid(String raw) throws RpcException {
		try {
			return UUID.fromString(raw);
		} catch (IllegalArgumentException e) {
			throw RpcException.badRequest("Param 'uuid' must be a valid UUID.");
		}
	}
}
*///?}
