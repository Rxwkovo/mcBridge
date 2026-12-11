package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.MainThread;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.bridge.WorkAreaPolicy;
import dev.mcpfabric.handlers.support.Gates;
import dev.mcpfabric.handlers.support.Levels;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3d;
*///?}

/**
 * Triple-gated flight sandbox test primitives for Sable on NeoForge 1.21.1.
 * Disabled unless {@code -Dmechagent.experimentalAeroTestPrimitives=true} is set, requires
 * {@code ADMIN} mode with {@code allowAdmin=true}, enforces K-pause, and restricts every
 * mutation and target sub-level strictly to an authorized {@link WorkAreaPolicy.Area}.
 */
//? if <1.21.2 {
/*final class AeroTestHandlers {
	static boolean enabled() {
		return Boolean.getBoolean("mechagent.experimentalAeroTestPrimitives");
	}

	private AeroTestHandlers() {}

	private interface ScopedWork {
		JsonElement run(ServerLevel level, WorkAreaPolicy.Area area) throws RpcException;
	}

	private static JsonElement onAuthorizedArea(RpcContext ctx, ScopedWork work) throws RpcException {
		if (!enabled()) {
			throw new RpcException("forbidden", "experimentalAeroTestPrimitives JVM flag is not enabled.");
		}
		var cfg = McpFabric.config();
		if (!"ADMIN".equals(cfg.accessMode) || !cfg.allowAdmin) {
			throw new RpcException("forbidden", "Aero flightSandbox test primitives require accessMode=ADMIN with allowAdmin=true.");
		}
		Gates.notPaused();
		MinecraftServer server = ServerHolder.get();
		if (server == null) throw RpcException.noServer();
		String areaId = ctx.getString("areaId");
		String dimension = ctx.optString("dimension", null);
		return MainThread.call(server, cfg.callTimeoutMs, () -> {
			Gates.notPaused();
			ServerLevel level = Levels.resolve(server, dimension);
			WorkAreaPolicy.Area area = WorkAreaPolicy.require(server, areaId, Levels.dimensionId(level));
			return work.run(level, area);
		});
	}

	private static UUID reqUuid(RpcContext ctx, String key) throws RpcException {
		try {
			return UUID.fromString(ctx.getString(key));
		} catch (IllegalArgumentException e) {
			throw RpcException.badRequest("Invalid UUID for " + key + ".");
		}
	}

	private static Vector3d optVec3(RpcContext ctx, String key) throws RpcException {
		if (!ctx.has(key)) return new Vector3d(0.0, 0.0, 0.0);
		JsonElement raw = ctx.params().get(key);
		if (raw.isJsonArray()) {
			JsonArray arr = raw.getAsJsonArray();
			if (arr.size() != 3) {
				throw RpcException.badRequest("Param '" + key + "' array must have exactly 3 numbers.");
			}
			double[] vals = new double[3];
			for (int i = 0; i < 3; i++) {
				JsonElement el = arr.get(i);
				if (el == null || !el.isJsonPrimitive() || el.getAsJsonPrimitive().isBoolean()) {
					throw RpcException.badRequest("Param '" + key + "[" + i + "]' must be a finite number.");
				}
				try {
					vals[i] = el.getAsDouble();
				} catch (NumberFormatException e) {
					throw RpcException.badRequest("Param '" + key + "[" + i + "]' must be a finite number.");
				}
				if (!Double.isFinite(vals[i])) {
					throw RpcException.badRequest("Param '" + key + "[" + i + "]' must be finite.");
				}
			}
			return new Vector3d(vals[0], vals[1], vals[2]);
		}
		if (raw.isJsonObject()) {
			double[] v = ctx.optVec3(key);
			return new Vector3d(v[0], v[1], v[2]);
		}
		throw RpcException.badRequest("Param '" + key + "' must be [x,y,z] or {x,y,z}.");
	}

	static void register(RpcRouter router) {
		router.register("experimental.aeroTestAssemble", ctx -> onAuthorizedArea(ctx, (level, area) -> {
			int minX = ctx.getInt("minX");
			int minY = ctx.getInt("minY");
			int minZ = ctx.getInt("minZ");
			int maxX = ctx.getInt("maxX");
			int maxY = ctx.getInt("maxY");
			int maxZ = ctx.getInt("maxZ");
			return NeoForgeSableAdapter.assembleTestSubLevel(level, area, minX, minY, minZ, maxX, maxY, maxZ);
		}));

		router.register("experimental.aeroTestFreeze", ctx -> onAuthorizedArea(ctx, (level, area) -> {
			UUID uuid = reqUuid(ctx, "uuid");
			Double x = ctx.has("x") ? ctx.getDouble("x") : null;
			Double y = ctx.has("y") ? ctx.getDouble("y") : null;
			Double z = ctx.has("z") ? ctx.getDouble("z") : null;
			double yaw = ctx.optDouble("yaw", 0.0);
			double pitch = ctx.optDouble("pitch", 0.0);
			double roll = ctx.optDouble("roll", 0.0);
			return NeoForgeSableAdapter.freezeTestSubLevel(level, area, uuid, x, y, z, yaw, pitch, roll);
		}));

		router.register("experimental.aeroTestImpulse", ctx -> onAuthorizedArea(ctx, (level, area) -> {
			UUID uuid = reqUuid(ctx, "uuid");
			String space = ctx.optString("space", "plot");
			Vector3d linear = optVec3(ctx, "linear");
			Vector3d angular = optVec3(ctx, "angular");
			boolean wake = ctx.optBool("wake", true);
			return NeoForgeSableAdapter.impulseTestSubLevel(level, area, uuid, space, linear, angular, wake);
		}));

		router.register("experimental.aeroTestRemove", ctx -> onAuthorizedArea(ctx, (level, area) -> {
			UUID uuid = reqUuid(ctx, "uuid");
			return NeoForgeSableAdapter.removeTestSubLevel(level, area, uuid);
		}));

		router.register("experimental.aeroTestControl", ctx -> onAuthorizedArea(ctx, (level, area) -> {
			UUID uuid = reqUuid(ctx, "uuid");
			String action = ctx.getString("action");
			int[] plotPos = optIntVec3(ctx, "plotPos");
			Integer signalStrength = ctx.has("signalStrength") ? ctx.getInt("signalStrength") : null;
			Integer targetVolume = ctx.has("targetVolume") ? ctx.getInt("targetVolume") : null;
			Integer rpm = ctx.has("rpm") ? ctx.getInt("rpm") : null;
			Boolean powered = ctx.has("powered") ? ctx.optBool("powered", false) : null;
			return NeoForgeSableAdapter.controlTestSubLevel(
					level, area, uuid, action, plotPos, signalStrength, targetVolume, rpm, powered);
		}));
	}

	private static int[] optIntVec3(RpcContext ctx, String key) throws RpcException {
		if (!ctx.has(key)) return null;
		JsonElement raw = ctx.params().get(key);
		if (raw == null || !raw.isJsonArray()) {
			throw RpcException.badRequest("Param '" + key + "' must be an integer array [x, y, z].");
		}
		JsonArray arr = raw.getAsJsonArray();
		if (arr.size() != 3) {
			throw RpcException.badRequest("Param '" + key + "' must have exactly 3 integers.");
		}
		int[] out = new int[3];
		for (int i = 0; i < 3; i++) {
			JsonElement el = arr.get(i);
			if (el == null || !el.isJsonPrimitive() || el.getAsJsonPrimitive().isBoolean()) {
				throw RpcException.badRequest("Param '" + key + "[" + i + "]' must be an integer.");
			}
			try {
				out[i] = el.getAsBigDecimal().intValueExact();
			} catch (NumberFormatException | ArithmeticException e) {
				throw RpcException.badRequest("Param '" + key + "[" + i + "]' must be a 32-bit integer.");
			}
		}
		return out;
	}
}
*///?}
