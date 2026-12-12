package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.adapters.AeroAdapterProvider;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.WorkAreaPolicy;
import dev.mcpfabric.handlers.support.Levels;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3fc;
*///?}

/**
 * Read-only reflective adapter for Sable 2.0.4 and optional Create: Aeronautics / Simulated 1.3.3
 * on NeoForge 1.21.1. Never mutates physics state, never enables individual force tracking, and
 * fails closed when Sable is absent or unverified.
 */
//? if <1.21.2 {
/*final class NeoForgeSableAdapter {
	private static final int MAX_SUBLEVEL_PAGE = 64;
	private static final int MAX_SAMPLE_POINTS = 16;
	private static final int MAX_CATALOG_BLOCKS = 64;
	private static final int MAX_POINT_FORCES = 64;
	private static final long MAX_TEST_ASSEMBLE_VOLUME = 512;
	private static final long MAX_CONTROL_SCAN_VOLUME = 4096;
	private static final double MAX_TEST_IMPULSE_NORM = 500.0;

	private static final String PKG_SABLE = "dev.ryanhcode.sable.";
	private static final String PKG_AERO = "dev.eriksonn.aeronautics.";

	private NeoForgeSableAdapter() {}

	static JsonObject unavailability(String status, String message) {
		JsonObject out = new JsonObject();
		out.addProperty("schemaVersion", 1);
		out.addProperty("status", status);
		out.addProperty("message", message);
		out.add("environment", AeroAdapterProvider.describe(McpFabric.platform()));
		return out;
	}

	static String checkGate() {
		var platform = McpFabric.platform();
		String status = AeroAdapterProvider.status(platform);
		if (!"detected".equals(status)) return status;
		return "ok";
	}

	static JsonObject readCatalog(ServerLevel level, List<String> blockIds) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			return unavailability(gate, "The native telemetry fixture requires NeoForge 21.1.248, Sable 2.0.4, Create 6.0.10, Companion 1.6.0, and Aeronautics/Simulated 1.3.3.");
		}
		if (blockIds.size() > MAX_CATALOG_BLOCKS) {
			throw RpcException.badRequest("At most " + MAX_CATALOG_BLOCKS + " blockIds may be queried per call.");
		}
		try {
			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("dimension", Levels.dimensionId(level));
			out.add("realClock", readClock(level));
			out.add("dimensionPhysics", readDimensionPhysics(level));
			out.add("addonConfigs", readAddonConfigs());
			if (!blockIds.isEmpty()) {
				out.add("blocks", readBlockProperties(level, blockIds));
			}
			return out;
		} catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
			return unavailability("adapter_unavailable", "Sable catalog reflection failed: " + e.getClass().getSimpleName());
		}
	}

	static JsonObject listSubLevels(ServerLevel level, int offset, int limit) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			return unavailability(gate, "The native telemetry fixture requires NeoForge 21.1.248, Sable 2.0.4, Create 6.0.10, Companion 1.6.0, and Aeronautics/Simulated 1.3.3.");
		}
		if (offset < 0 || limit < 1 || limit > MAX_SUBLEVEL_PAGE) {
			throw RpcException.badRequest("offset must be >= 0 and limit must be 1.." + MAX_SUBLEVEL_PAGE + ".");
		}
		try {
			Object container = getSubLevelContainer(level);
			Object physicsSystem = getPhysicsSystem(level);
			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("dimension", Levels.dimensionId(level));
			out.add("realClock", readClock(level, physicsSystem));
			if (container == null) {
				out.addProperty("totalCount", 0);
				out.add("subLevels", new JsonArray());
				return out;
			}
			List<?> all = new ArrayList<>((Collection<?>) container.getClass().getMethod("getAllSubLevels").invoke(container));
			out.addProperty("totalCount", all.size());
			out.addProperty("offset", offset);
			out.addProperty("limit", limit);
			JsonArray items = new JsonArray();
			int end = Math.min(all.size(), offset + limit);
			for (int i = offset; i < end; i++) {
				items.add(serializeSubLevelSummary(all.get(i), physicsSystem, level));
			}
			out.add("subLevels", items);
			if (end < all.size()) out.addProperty("nextOffset", end);
			return out;
		} catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
			return unavailability("adapter_unavailable", "Sable sublevel listing failed: " + e.getClass().getSimpleName());
		}
	}

	static JsonObject readSubLevelState(ServerLevel level, UUID uuid, List<double[]> samplePoints) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			return unavailability(gate, "The native telemetry fixture requires NeoForge 21.1.248, Sable 2.0.4, Create 6.0.10, Companion 1.6.0, and Aeronautics/Simulated 1.3.3.");
		}
		if (samplePoints.size() > MAX_SAMPLE_POINTS) {
			throw RpcException.badRequest("At most " + MAX_SAMPLE_POINTS + " samplePoints may be queried per call.");
		}
		try {
			Object subLevel = findSubLevel(level, uuid);
			if (subLevel == null) {
				throw RpcException.notFound("Sub-level not found in dimension " + Levels.dimensionId(level) + ".");
			}
			Object physicsSystem = getPhysicsSystem(level);
			return serializeFullSubLevelState(level, subLevel, physicsSystem, samplePoints);
		} catch (RpcException e) {
			throw e;
		} catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
			return unavailability("adapter_unavailable", "Sable sublevel inspection failed: " + e.getClass().getSimpleName());
		}
	}

	static JsonObject sampleSubLevelForTrace(ServerLevel level, UUID uuid, double substepDtSeconds,
			int substepIndex, String clockSource) throws ReflectiveOperationException {
		Object subLevel = findSubLevel(level, uuid);
		if (subLevel == null) return null;
		Object physicsSystem = getPhysicsSystem(level);
		JsonObject out = new JsonObject();
		out.addProperty("gameTime", level.getGameTime());
		out.addProperty("nanoTime", System.nanoTime());
		out.addProperty("clockSource", clockSource);
		if (substepIndex >= 0) out.addProperty("substepIndex", substepIndex);
		out.addProperty("substepDtSeconds", substepDtSeconds);
		boolean paused = isPhysicsPaused(physicsSystem);
		out.addProperty("physicsPaused", paused);
		out.addProperty("removed", (Boolean) invoke0(subLevel, "isRemoved"));

		Object pose = invoke0(subLevel, "logicalPose");
		out.add("logicalPose", serializePose(pose));
		Object handle = getPhysicsHandle(physicsSystem, subLevel);
		Vector3d worldLin = handleVelocity(handle, "getLinearVelocity");
		Vector3d worldAng = handleVelocity(handle, "getAngularVelocity");
		out.add("rigidBodyWorldLinear", vecJson(worldLin));
		out.add("rigidBodyWorldAngular", vecJson(worldAng));

		Object massData = invoke0(subLevel, "getMassTracker");
		out.add("massSummary", serializeMassSummary(massData));
		out.add("queuedForceGroups", serializeForceGroups(subLevel, substepDtSeconds, paused, false));
		return out;
	}

	static JsonObject readClock(ServerLevel level) throws ReflectiveOperationException {
		return readClock(level, getPhysicsSystem(level));
	}

	static JsonObject readClock(ServerLevel level, Object physicsSystem) throws ReflectiveOperationException {
		JsonObject clock = new JsonObject();
		clock.addProperty("gameTime", level.getGameTime());
		clock.addProperty("tickDtSeconds", 0.05);
		int substeps = readSubstepsPerTick(physicsSystem);
		clock.addProperty("substepsPerTick", substeps);
		clock.addProperty("substepDtSeconds", 0.05 / substeps);
		clock.addProperty("physicsPaused", isPhysicsPaused(physicsSystem));
		return clock;
	}

	static int readSubstepsPerTick(Object physicsSystem) {
		if (physicsSystem == null) return 2;
		try {
			Object cfg = invoke0(physicsSystem, "getConfig");
			if (cfg != null) {
				Field f = cfg.getClass().getField("substepsPerTick");
				int v = f.getInt(cfg);
				if (v >= 1 && v <= 64) return v;
			}
		} catch (ReflectiveOperationException ignored) {
		}
		return 2;
	}

	static boolean isPhysicsPaused(Object physicsSystem) {
		if (physicsSystem == null) return false;
		try {
			Object val = invoke0(physicsSystem, "getPaused");
			return val instanceof Boolean b && b;
		} catch (ReflectiveOperationException e) {
			return false;
		}
	}

	static UUID subLevelUuid(Object subLevel) throws ReflectiveOperationException {
		return (UUID) invoke0(subLevel, "getUniqueId");
	}

	static Object findSubLevel(ServerLevel level, UUID uuid) throws ReflectiveOperationException {
		Object container = getSubLevelContainer(level);
		if (container == null) return null;
		Collection<?> all = (Collection<?>) container.getClass().getMethod("getAllSubLevels").invoke(container);
		for (Object sub : all) {
			if (uuid.equals(subLevelUuid(sub))) return sub;
		}
		return null;
	}

	private static Object getSubLevelContainer(ServerLevel level) throws ReflectiveOperationException {
		Class<?> holder = Class.forName(PKG_SABLE + "api.sublevel.SubLevelContainer");
		Class<?> serverContainer = Class.forName(PKG_SABLE + "api.sublevel.ServerSubLevelContainer");
		// Reflection's method enumeration also resolves the client-only overload on a dedicated server.
		var getter = MethodHandles.publicLookup().findStatic(holder, "getContainer",
				MethodType.methodType(serverContainer, ServerLevel.class));
		try {
			return getter.invoke(level);
		} catch (RuntimeException | Error e) {
			throw e;
		} catch (Throwable e) {
			throw new InvocationTargetException(e);
		}
	}

	private static Object getPhysicsSystem(ServerLevel level) throws ReflectiveOperationException {
		Class<?> sysClass = Class.forName(PKG_SABLE + "sublevel.system.SubLevelPhysicsSystem");
		return sysClass.getMethod("get", Level.class).invoke(null, level);
	}

	private static Object getPhysicsHandle(Object physicsSystem, Object subLevel) throws ReflectiveOperationException {
		if (physicsSystem == null || subLevel == null) return null;
		Class<?> subClass = Class.forName(PKG_SABLE + "sublevel.ServerSubLevel");
		return physicsSystem.getClass().getMethod("getPhysicsHandle", subClass).invoke(physicsSystem, subLevel);
	}

	private static JsonObject serializeSubLevelSummary(Object subLevel, Object physicsSystem, ServerLevel level)
			throws ReflectiveOperationException {
		JsonObject out = new JsonObject();
		out.addProperty("uuid", String.valueOf(subLevelUuid(subLevel)));
		Object name = invoke0(subLevel, "getName");
		out.add("name", name == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(String.valueOf(name)));
		out.addProperty("runtimeId", ((Number) invoke0(subLevel, "getRuntimeId")).intValue());
		out.addProperty("removed", (Boolean) invoke0(subLevel, "isRemoved"));
		out.add("logicalPose", serializePose(invoke0(subLevel, "logicalPose")));
		out.add("lastPose", serializePose(invoke0(subLevel, "lastPose")));

		Object handle = getPhysicsHandle(physicsSystem, subLevel);
		out.add("rigidBodyWorldLinear", vecJson(handleVelocity(handle, "getLinearVelocity")));
		out.add("rigidBodyWorldAngular", vecJson(handleVelocity(handle, "getAngularVelocity")));
		out.add("sableTickCachedLinear", vecJson(readVectorField(subLevel, "latestLinearVelocity")));
		out.add("sableTickCachedAngular", vecJson(readVectorField(subLevel, "latestAngularVelocity")));
		out.add("massSummary", serializeMassSummary(invoke0(subLevel, "getMassTracker")));
		out.add("plotBounds", serializePlotBounds(subLevel));
		out.add("atmosphereAtCoM", readAtmosphereAtPose(level, invoke0(subLevel, "logicalPose")));
		return out;
	}

	private static JsonObject serializeFullSubLevelState(ServerLevel level, Object subLevel, Object physicsSystem,
			List<double[]> samplePoints) throws ReflectiveOperationException {
		JsonObject out = new JsonObject();
		out.addProperty("schemaVersion", 1);
		out.addProperty("status", "ok");
		out.addProperty("dimension", Levels.dimensionId(level));
		out.addProperty("uuid", String.valueOf(subLevelUuid(subLevel)));
		Object name = invoke0(subLevel, "getName");
		out.add("name", name == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(String.valueOf(name)));
		out.addProperty("runtimeId", ((Number) invoke0(subLevel, "getRuntimeId")).intValue());
		out.addProperty("removed", (Boolean) invoke0(subLevel, "isRemoved"));
		out.addProperty("trackingIndividualQueuedForces", (Boolean) invoke0(subLevel, "isTrackingIndividualQueuedForces"));

		int substeps = readSubstepsPerTick(physicsSystem);
		double substepDt = 0.05 / substeps;
		boolean paused = isPhysicsPaused(physicsSystem);
		out.add("realClock", readClock(level, physicsSystem));

		Object pose = invoke0(subLevel, "logicalPose");
		out.add("logicalPose", serializePose(pose));
		out.add("lastPose", serializePose(invoke0(subLevel, "lastPose")));
		out.add("worldBoundingBox", serializeDoubleBounds(invoke0(subLevel, "boundingBox")));
		out.add("plotBounds", serializePlotBounds(subLevel));

		Object handle = getPhysicsHandle(physicsSystem, subLevel);
		Vector3d worldLin = handleVelocity(handle, "getLinearVelocity");
		Vector3d worldAng = handleVelocity(handle, "getAngularVelocity");
		Vector3d plotAng = null;
		if (worldAng != null && pose != null && invoke0(pose, "orientation") instanceof Quaterniondc q) {
			plotAng = new Vector3d(worldAng);
			new Quaterniond(q).conjugate().transform(plotAng);
		}
		JsonObject velocities = new JsonObject();
		velocities.add("rigidBodyWorldLinear", vecJson(worldLin));
		velocities.add("rigidBodyWorldAngular", vecJson(worldAng));
		velocities.add("rigidBodyPlotAngular", vecJson(plotAng));
		velocities.add("sableTickCachedLinear", vecJson(readVectorField(subLevel, "latestLinearVelocity")));
		velocities.add("sableTickCachedAngular", vecJson(readVectorField(subLevel, "latestAngularVelocity")));
		velocities.addProperty("velocityNote",
				"rigidBodyWorld* comes directly from Rapier RigidBodyHandle in m/s and rad/s; "
						+ "sableTickCached* is Sable's tick-end finite-difference cache.");
		out.add("velocities", velocities);

		if (!samplePoints.isEmpty()) {
			out.add("samplePointVelocities", samplePointVelocities(level, subLevel, pose, samplePoints));
		}

		out.add("atmosphereAtCoM", readAtmosphereAtPose(level, pose));
		out.add("mass", serializeFullMass(invoke0(subLevel, "getMassTracker")));
		out.add("selfMass", serializeFullMass(invoke0(subLevel, "getSelfMassTracker")));

		Object plot = invoke0(subLevel, "getPlot");
		if (plot != null) {
			Object contraptions = invoke0(plot, "getContraptions");
			out.addProperty("attachedContraptionCount", contraptions instanceof Collection<?> c ? c.size() : 0);
		}

		out.add("queuedForceGroups", serializeForceGroups(subLevel, substepDt, paused, true));
		out.add("balloons", readBalloonsForSubLevel(level, subLevel));
		return out;
	}

	private static JsonArray samplePointVelocities(ServerLevel level, Object subLevel, Object pose,
			List<double[]> samplePoints) throws ReflectiveOperationException {
		Class<?> sableClass = Class.forName(PKG_SABLE + "Sable");
		Object helper = sableClass.getField("HELPER").get(null);
		Class<?> accessClass = Class.forName(PKG_SABLE + "companion.SubLevelAccess");
		Method getVel = helper.getClass().getMethod("getVelocity", Level.class, accessClass, Vector3dc.class, Vector3d.class);
		Method transformPos = pose == null ? null : pose.getClass().getMethod("transformPosition", Vector3dc.class, Vector3d.class);

		JsonArray arr = new JsonArray();
		for (double[] pt : samplePoints) {
			Vector3d plotPt = new Vector3d(pt[0], pt[1], pt[2]);
			Vector3d worldVel = (Vector3d) getVel.invoke(helper, level, subLevel, plotPt, new Vector3d());
			Vector3d worldPt = transformPos == null ? null : (Vector3d) transformPos.invoke(pose, plotPt, new Vector3d());
			JsonObject row = new JsonObject();
			row.add("plotPoint", vecJson(plotPt));
			row.add("worldPoint", vecJson(worldPt));
			row.add("worldVelocity", vecJson(worldVel));
			arr.add(row);
		}
		return arr;
	}

	private static JsonObject readDimensionPhysics(ServerLevel level) throws ReflectiveOperationException {
		Class<?> dataClass = Class.forName(PKG_SABLE + "physics.config.dimension_physics.DimensionPhysicsData");
		Object active = dataClass.getMethod("of", Level.class).invoke(null, level);
		Object fallback = dataClass.getMethod("getDefault", Level.class).invoke(null, level);
		Vector3dc gravity = (Vector3dc) dataClass.getMethod("getGravity", Level.class).invoke(null, level);
		double universalDrag = ((Number) dataClass.getMethod("getUniversalDrag", ServerLevel.class).invoke(null, level)).doubleValue();
		Vector3fc magNorth = (Vector3fc) dataClass.getMethod("getMagneticNorth", Level.class).invoke(null, level);

		double basePressure = resolveOptionalDouble(invoke0(active, "basePressure"), invoke0(fallback, "basePressure"));
		Object curve = resolveOptionalObj(invoke0(active, "pressureFunction"), invoke0(fallback, "pressureFunction"));
		boolean ignoreChunks = (Boolean) invoke0(active, "ignoreChunks");
		int priority = ((Number) invoke0(active, "priority")).intValue();

		JsonObject out = new JsonObject();
		out.addProperty("priority", priority);
		out.addProperty("ignoreChunks", ignoreChunks);
		out.addProperty("universalDrag", universalDrag);
		out.add("baseGravity", vecJson(gravity));
		out.addProperty("basePressure", basePressure);
		if (magNorth != null) {
			JsonArray m = new JsonArray();
			m.add(magNorth.x());
			m.add(magNorth.y());
			m.add(magNorth.z());
			out.add("magneticNorth", m);
		}
		JsonArray knots = new JsonArray();
		if (curve != null && invoke0(curve, "getPoints") instanceof List<?> points) {
			for (Object pt : points) {
				JsonObject k = new JsonObject();
				k.addProperty("altitude", ((Number) invoke0(pt, "altitude")).doubleValue());
				k.addProperty("value", ((Number) invoke0(pt, "value")).doubleValue());
				k.addProperty("slope", ((Number) invoke0(pt, "slope")).doubleValue());
				knots.add(k);
			}
		}
		out.add("pressureCurveKnots", knots);
		out.addProperty("pressureCurveSemantics", "piecewise_cubic_hermite_clamped_endpoints");
		return out;
	}

	private static JsonObject readAtmosphereAtPose(ServerLevel level, Object pose) throws ReflectiveOperationException {
		JsonObject out = new JsonObject();
		if (pose == null || !(invoke0(pose, "position") instanceof Vector3dc pos)) {
			out.addProperty("status", "unavailable");
			return out;
		}
		Class<?> dataClass = Class.forName(PKG_SABLE + "physics.config.dimension_physics.DimensionPhysicsData");
		double pressure = ((Number) dataClass.getMethod("getAirPressure", Level.class, Vector3dc.class).invoke(null, level, pos)).doubleValue();
		Vector3dc gravity = (Vector3dc) dataClass.getMethod("getGravity", Level.class, Vector3dc.class).invoke(null, level, pos);
		out.addProperty("airPressure", pressure);
		out.add("gravity", vecJson(gravity));
		return out;
	}

	private static JsonArray readBlockProperties(ServerLevel level, List<String> blockIds) throws RpcException, ReflectiveOperationException {
		Class<?> helperClass = Class.forName(PKG_SABLE + "physics.config.block_properties.PhysicsBlockPropertyHelper");
		Class<?> liftClass = Class.forName(PKG_SABLE + "api.block.BlockSubLevelLiftProvider");
		Method getMass = helperClass.getMethod("getMass", BlockGetter.class, BlockPos.class, BlockState.class);
		Method getInertia = helperClass.getMethod("getInertia", BlockGetter.class, BlockPos.class, BlockState.class);
		Method getVolume = helperClass.getMethod("getVolume", BlockState.class);
		Method getFriction = helperClass.getMethod("getFriction", BlockState.class);
		Method getRestitution = helperClass.getMethod("getRestitution", BlockState.class);
		Method getFloatingScale = helperClass.getMethod("getFloatingScale", BlockState.class);
		Method getFloatingMaterial = helperClass.getMethod("getFloatingMaterial", BlockState.class);

		JsonArray out = new JsonArray();
		for (String rawId : blockIds) {
			ResourceLocation id = ResourceLocation.tryParse(rawId);
			if (id == null) throw RpcException.badRequest("Invalid block ID: " + rawId);
			Optional<Block> opt = BuiltInRegistries.BLOCK.getOptional(id);
			JsonObject row = new JsonObject();
			row.addProperty("blockId", id.toString());
			if (opt.isEmpty()) {
				row.addProperty("status", "not_found");
				out.add(row);
				continue;
			}
			Block block = opt.get();
			BlockState state = block.defaultBlockState();
			row.addProperty("status", "ok");
			row.addProperty("mass", ((Number) getMass.invoke(null, level, BlockPos.ZERO, state)).doubleValue());
			Object inertia = getInertia.invoke(null, level, BlockPos.ZERO, state);
			if (inertia instanceof Vec3 v) {
				JsonArray arr = new JsonArray();
				arr.add(v.x);
				arr.add(v.y);
				arr.add(v.z);
				row.add("inertiaDiagonal", arr);
			} else {
				row.add("inertiaDiagonal", JsonNull.INSTANCE);
			}
			row.addProperty("volume", ((Number) getVolume.invoke(null, state)).doubleValue());
			row.addProperty("friction", ((Number) getFriction.invoke(null, state)).doubleValue());
			row.addProperty("restitution", ((Number) getRestitution.invoke(null, state)).doubleValue());
			row.addProperty("floatingScale", ((Number) getFloatingScale.invoke(null, state)).doubleValue());
			Object mat = getFloatingMaterial.invoke(null, state);
			if (mat != null) {
				JsonObject fm = new JsonObject();
				fm.addProperty("preventSelfLift", (Boolean) invoke0(mat, "preventSelfLift"));
				fm.addProperty("scaleWithPressure", (Boolean) invoke0(mat, "scaleWithPressure"));
				fm.addProperty("scaleWithGravity", (Boolean) invoke0(mat, "scaleWithGravity"));
				fm.addProperty("liftStrength", ((Number) invoke0(mat, "liftStrength")).doubleValue());
				fm.addProperty("transitionSpeed", ((Number) invoke0(mat, "transitionSpeed")).doubleValue());
				fm.addProperty("slowVerticalFriction", ((Number) invoke0(mat, "slowVerticalFriction")).doubleValue());
				fm.addProperty("fastVerticalFriction", ((Number) invoke0(mat, "fastVerticalFriction")).doubleValue());
				fm.addProperty("slowHorizontalFriction", ((Number) invoke0(mat, "slowHorizontalFriction")).doubleValue());
				fm.addProperty("fastHorizontalFriction", ((Number) invoke0(mat, "fastHorizontalFriction")).doubleValue());
				row.add("floatingMaterial", fm);
			}
			if (liftClass.isInstance(block)) {
				JsonObject lift = new JsonObject();
				lift.addProperty("parallelDragScalar", ((Number) liftClass.getMethod("sable$getParallelDragScalar").invoke(block)).doubleValue());
				lift.addProperty("directionlessDragScalar", ((Number) liftClass.getMethod("sable$getDirectionlessDragScalar").invoke(block)).doubleValue());
				lift.addProperty("liftScalar", ((Number) liftClass.getMethod("sable$getLiftScalar").invoke(block)).doubleValue());
				Direction normal = (Direction) liftClass.getMethod("sable$getNormal", BlockState.class).invoke(block, state);
				lift.addProperty("defaultNormal", normal.getName());
				row.add("liftProvider", lift);
			}
			out.add(row);
		}
		return out;
	}

	private static JsonObject readAddonConfigs() {
		JsonObject out = new JsonObject();
		out.add("aeronautics", readAeroConfig());
		out.add("simulated", readSimConfig());
		return out;
	}

	private static JsonObject readAeroConfig() {
		JsonObject out = new JsonObject();
		try {
			Class<?> cfgClass = Class.forName(PKG_AERO + "config.AeroConfig");
			Object server = cfgClass.getMethod("server").invoke(null);
			Object physics = server.getClass().getField("physics").get(server);
			Object blocks = server.getClass().getField("blocks").get(server);
			out.addProperty("status", "ok");
			out.add("physics", readCatnipConfigFields(physics, List.of(
					"mountedPotatoCannonMagnitude", "propellerBearingThrust", "propellerBearingAirflowMult",
					"woodenPropellerThrust", "woodenPropellerAirflow", "andesitePropellerThrust",
					"andesitePropellerAirflow", "smartPropellerThrust", "smartPropellerAirflow",
					"hotAirStrength", "steamStrength")));
			out.add("blocks", readCatnipConfigFields(blocks, List.of(
					"breakBlocksOnCrystallize", "hotAirBurnerMaxHotAir", "hotAirBurnerMaxRange",
					"steamVentMaxHotAir", "steamVentMaxRange")));
		} catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
			out.addProperty("status", "unavailable");
		}
		return out;
	}

	private static JsonObject readSimConfig() {
		JsonObject out = new JsonObject();
		try {
			Class<?> svcClass = Class.forName("dev.simulated_team.simulated.service.SimConfigService");
			Object svc = svcClass.getField("INSTANCE").get(null);
			Object server = svcClass.getMethod("server").invoke(svc);
			Object physics = server.getClass().getField("physics").get(server);
			Object blocks = server.getClass().getField("blocks").get(server);
			Object assembly = server.getClass().getField("assembly").get(server);
			out.addProperty("status", "ok");
			out.add("physics", readCatnipConfigFields(physics, List.of("swivelBearingStiffness", "swivelBearingDamping", "swivelBearingFriction")));
			out.add("blocks", readCatnipConfigFields(blocks, List.of("maxSwivelBearingSpeed")));
			out.add("assembly", readCatnipConfigFields(assembly, List.of("disassemblyDegreeTolerance", "disassemblyMaxVelocity", "disassemblyMaxAngularVelocity", "disallowMidAirDisassembly")));
		} catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
			out.addProperty("status", "unavailable");
		}
		return out;
	}

	private static JsonObject readCatnipConfigFields(Object holder, List<String> names) {
		JsonObject out = new JsonObject();
		if (holder == null) return out;
		for (String name : names) {
			try {
				Object valObj = holder.getClass().getField(name).get(holder);
				if (valObj != null) {
					Object v = valObj.getClass().getMethod("get").invoke(valObj);
					if (v instanceof Number n) out.addProperty(name, n);
					else if (v instanceof Boolean b) out.addProperty(name, b);
					else if (v != null) out.addProperty(name, String.valueOf(v));
				}
			} catch (ReflectiveOperationException | RuntimeException ignored) {
			}
		}
		return out;
	}

	private static JsonObject readBalloonsForSubLevel(ServerLevel level, Object subLevel) {
		JsonObject out = new JsonObject();
		try {
			Class<?> mapClass = Class.forName(PKG_AERO + "content.blocks.hot_air.balloon.map.BalloonMap");
			Object worldAttached = mapClass.getField("MAP").get(null);
			Object map = worldAttached.getClass().getMethod("get", net.minecraft.world.level.LevelAccessor.class).invoke(worldAttached, level);
			Iterable<?> balloons = (Iterable<?>) map.getClass().getMethod("getBalloons").invoke(map);
			Class<?> serverBalloonClass = Class.forName(PKG_AERO + "content.blocks.hot_air.balloon.ServerBalloon");
			Class<?> plotClass = Class.forName(PKG_SABLE + "sublevel.plot.LevelPlot");
			Object plot = invoke0(subLevel, "getPlot");
			var plotContains = plot == null ? null : MethodHandles.publicLookup().findVirtual(
					plotClass, "contains", MethodType.methodType(boolean.class, double.class, double.class));

			JsonArray rows = new JsonArray();
			for (Object b : balloons) {
				if (!serverBalloonClass.isInstance(b)) continue;
				BlockPos controllerPos = (BlockPos) invoke0(b, "getControllerPos");
				if (controllerPos == null || plotContains == null) continue;
				boolean onSubLevel = (boolean) plotContains.invoke(plot, (double) controllerPos.getX(), (double) controllerPos.getZ());
				if (!onSubLevel) continue;
				JsonObject row = new JsonObject();
				row.addProperty("capacity", ((Number) invoke0(b, "getCapacity")).intValue());
				row.addProperty("totalFilledVolume", ((Number) invoke0(b, "getTotalFilledVolume")).doubleValue());
				row.addProperty("totalTargetVolume", ((Number) invoke0(b, "getTotalTargetVolume")).doubleValue());
				row.addProperty("totalVolumeChangePerTick", ((Number) invoke0(b, "getTotalVolumeChange")).doubleValue());
				row.addProperty("totalLift", ((Number) invoke0(b, "getTotalLift")).doubleValue());
				row.addProperty("valid", (Boolean) invoke0(b, "isValid"));
				if (invoke0(b, "getCenter") instanceof Vec3 c) {
					JsonArray center = new JsonArray();
					center.add(c.x);
					center.add(c.y);
					center.add(c.z);
					row.add("plotCenter", center);
				}
				rows.add(row);
			}
			out.addProperty("status", "ok");
			out.add("items", rows);
		} catch (Throwable e) {
			out.addProperty("status", "unavailable");
		}
		return out;
	}

	private static JsonObject serializeForceGroups(Object subLevel, double substepDtSeconds, boolean paused,
			boolean includePoints) throws ReflectiveOperationException {
		JsonObject out = new JsonObject();
		out.addProperty("snapshotScope", "last_stepped_substep_queued_groups_only");
		out.addProperty("staleWarning", paused);
		JsonArray excluded = new JsonArray();
		excluded.add("BlockSubLevelLiftProvider(LIFT,DRAG -> direct impulse)");
		excluded.add("FloatingBlockController(DRAG,LEVITATION -> direct impulse)");
		excluded.add("ReactionWheelManager(private ForceTotal)");
		excluded.add("MountedPotatoCannon(direct applyImpulseAtPoint)");
		excluded.add("RapierGravity_and_UniversalDrag(internal Rapier integration)");
		out.add("excludesDirectImpulsePaths", excluded);

		Object groupsObj = invoke0(subLevel, "getQueuedForceGroups");
		JsonArray groups = new JsonArray();
		Vector3d sumLastForce = new Vector3d();
		Vector3d sumLastTorque = new Vector3d();
		if (groupsObj instanceof Map<?, ?> map) {
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				Object qg = entry.getValue();
				Object ft = invoke0(qg, "getForceTotal");
				if (ft == null) continue;
				Vector3dc liveForce = asVec3(invoke0(ft, "getLocalForce"));
				Vector3dc liveTorque = asVec3(invoke0(ft, "getLocalTorque"));
				Vector3dc lastForce = asVec3(readPrivateField(ft, "lastLocalForce"));
				Vector3dc lastTorque = asVec3(readPrivateField(ft, "lastLocalTorque"));

				JsonObject g = new JsonObject();
				g.addProperty("group", forceGroupName(entry.getKey()));
				g.add("liveForceImpulse", vecJson(liveForce));
				g.add("liveTorqueImpulse", vecJson(liveTorque));
				g.add("lastLocalForceImpulse", vecJson(lastForce));
				g.add("lastLocalTorqueImpulse", vecJson(lastTorque));
				if (lastForce != null && substepDtSeconds > 0) {
					g.add("substepMeanForceN", vecJson(new Vector3d(lastForce).div(substepDtSeconds)));
				}
				if (lastTorque != null && substepDtSeconds > 0) {
					g.add("substepMeanTorqueNm", vecJson(new Vector3d(lastTorque).div(substepDtSeconds)));
				}
				if (lastForce != null) sumLastForce.add(lastForce);
				if (lastTorque != null) sumLastTorque.add(lastTorque);

				Object ptsObj = invoke0(qg, "getRecordedPointForces");
				int count = ptsObj instanceof List<?> l ? l.size() : 0;
				g.addProperty("recordedPointForcesCount", count);
				if (includePoints && ptsObj instanceof List<?> l) {
					JsonArray pts = new JsonArray();
					int cap = Math.min(MAX_POINT_FORCES, l.size());
					for (int i = 0; i < cap; i++) {
						Object pf = l.get(i);
						JsonObject p = new JsonObject();
						p.add("point", vecJson(asVec3(invoke0(pf, "point"))));
						p.add("impulse", vecJson(asVec3(invoke0(pf, "force"))));
						pts.add(p);
					}
					g.add("recordedPointForces", pts);
					if (l.size() > cap) g.addProperty("recordedPointForcesTruncated", true);
				}
				groups.add(g);
			}
		}
		out.add("groups", groups);
		out.add("sumLastLocalForceImpulse", vecJson(sumLastForce));
		out.add("sumLastLocalTorqueImpulse", vecJson(sumLastTorque));
		return out;
	}

	private static String forceGroupName(Object group) {
		if (group == null) return "unknown";
		try {
			Object name = invoke0(group, "name");
			if (name != null) {
				Object s = invoke0(name, "getString");
				if (s != null) return String.valueOf(s);
			}
		} catch (ReflectiveOperationException ignored) {
		}
		return String.valueOf(group);
	}

	private static JsonObject serializePose(Object pose) throws ReflectiveOperationException {
		if (pose == null) return null;
		JsonObject o = new JsonObject();
		o.add("position", vecJson(asVec3(invoke0(pose, "position"))));
		o.add("orientation", quatJson(invoke0(pose, "orientation")));
		o.add("scale", vecJson(asVec3(invoke0(pose, "scale"))));
		o.add("rotationPoint", vecJson(asVec3(invoke0(pose, "rotationPoint"))));
		return o;
	}

	private static JsonObject serializeMassSummary(Object massData) throws ReflectiveOperationException {
		if (massData == null) return null;
		JsonObject o = new JsonObject();
		o.addProperty("mass", ((Number) invoke0(massData, "getMass")).doubleValue());
		o.addProperty("inverseMass", ((Number) invoke0(massData, "getInverseMass")).doubleValue());
		o.add("centerOfMass", vecJson(asVec3(invoke0(massData, "getCenterOfMass"))));
		return o;
	}

	private static JsonObject serializeFullMass(Object massData) throws ReflectiveOperationException {
		JsonObject o = serializeMassSummary(massData);
		if (o == null) return null;
		o.add("inertiaTensorRowMajor", mat3Json(invoke0(massData, "getInertiaTensor")));
		o.add("inverseInertiaTensorRowMajor", mat3Json(invoke0(massData, "getInverseInertiaTensor")));
		return o;
	}

	private static JsonObject serializePlotBounds(Object subLevel) throws ReflectiveOperationException {
		Object plot = invoke0(subLevel, "getPlot");
		if (plot == null) return null;
		return serializeBox3i(invoke0(plot, "getBoundingBox"));
	}

	private static JsonObject serializeBox3i(Object box) throws ReflectiveOperationException {
		if (box == null) return null;
		JsonObject o = new JsonObject();
		o.addProperty("minX", ((Number) invoke0(box, "minX")).intValue());
		o.addProperty("minY", ((Number) invoke0(box, "minY")).intValue());
		o.addProperty("minZ", ((Number) invoke0(box, "minZ")).intValue());
		o.addProperty("maxX", ((Number) invoke0(box, "maxX")).intValue());
		o.addProperty("maxY", ((Number) invoke0(box, "maxY")).intValue());
		o.addProperty("maxZ", ((Number) invoke0(box, "maxZ")).intValue());
		return o;
	}

	private static JsonObject serializeDoubleBounds(Object box) throws ReflectiveOperationException {
		if (box == null) return null;
		JsonObject o = new JsonObject();
		o.addProperty("minX", ((Number) invoke0(box, "minX")).doubleValue());
		o.addProperty("minY", ((Number) invoke0(box, "minY")).doubleValue());
		o.addProperty("minZ", ((Number) invoke0(box, "minZ")).doubleValue());
		o.addProperty("maxX", ((Number) invoke0(box, "maxX")).doubleValue());
		o.addProperty("maxY", ((Number) invoke0(box, "maxY")).doubleValue());
		o.addProperty("maxZ", ((Number) invoke0(box, "maxZ")).doubleValue());
		return o;
	}

	private static Vector3d handleVelocity(Object handle, String method) {
		if (handle == null) return null;
		try {
			Vector3d dest = new Vector3d();
			handle.getClass().getMethod(method, Vector3d.class).invoke(handle, dest);
			return dest;
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}

	private static Vector3dc readVectorField(Object target, String name) {
		try {
			return asVec3(target.getClass().getField(name).get(target));
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}

	private static Field findDeclaredField(Class<?> cls, String name) {
		for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
			try {
				return cur.getDeclaredField(name);
			} catch (NoSuchFieldException ignored) {
			}
		}
		return null;
	}

	private static Object readPrivateField(Object target, String name) {
		if (target == null) return null;
		try {
			Field f = findDeclaredField(target.getClass(), name);
			if (f == null || !f.trySetAccessible()) return null;
			return f.get(target);
		} catch (ReflectiveOperationException | SecurityException e) {
			return null;
		}
	}

	private static void writePrivateField(Object target, String name, Object value) throws ReflectiveOperationException {
		if (target == null) throw new NoSuchFieldException(name);
		Field f = findDeclaredField(target.getClass(), name);
		if (f == null) throw new NoSuchFieldException(name + " on " + target.getClass().getName());
		f.setAccessible(true);
		f.set(target, value);
	}

	private static Object invoke0(Object target, String name) throws ReflectiveOperationException {
		if (target == null) return null;
		return target.getClass().getMethod(name).invoke(target);
	}

	private static double resolveOptionalDouble(Object primary, Object fallback) {
		if (primary instanceof Optional<?> o && o.isPresent() && o.get() instanceof Number n) return n.doubleValue();
		if (fallback instanceof Optional<?> o && o.isPresent() && o.get() instanceof Number n) return n.doubleValue();
		return Double.NaN;
	}

	private static Object resolveOptionalObj(Object primary, Object fallback) {
		if (primary instanceof Optional<?> o && o.isPresent()) return o.get();
		if (fallback instanceof Optional<?> o && o.isPresent()) return o.get();
		return null;
	}

	private static Vector3dc asVec3(Object obj) {
		return obj instanceof Vector3dc v ? v : null;
	}

	static JsonElement vecJson(Vector3dc v) {
		if (v == null || !Double.isFinite(v.x()) || !Double.isFinite(v.y()) || !Double.isFinite(v.z())) {
			return JsonNull.INSTANCE;
		}
		JsonArray a = new JsonArray();
		a.add(v.x());
		a.add(v.y());
		a.add(v.z());
		return a;
	}

	private static JsonElement quatJson(Object obj) {
		if (!(obj instanceof Quaterniondc q)
				|| !Double.isFinite(q.x()) || !Double.isFinite(q.y())
				|| !Double.isFinite(q.z()) || !Double.isFinite(q.w())) {
			return JsonNull.INSTANCE;
		}
		JsonObject o = new JsonObject();
		o.addProperty("x", q.x());
		o.addProperty("y", q.y());
		o.addProperty("z", q.z());
		o.addProperty("w", q.w());
		return o;
	}

	private static JsonElement mat3Json(Object obj) {
		if (!(obj instanceof Matrix3dc m)) return JsonNull.INSTANCE;
		double[] vals = {
				m.m00(), m.m10(), m.m20(),
				m.m01(), m.m11(), m.m21(),
				m.m02(), m.m12(), m.m22()
		};
		for (double v : vals) {
			if (!Double.isFinite(v)) return JsonNull.INSTANCE;
		}
		JsonArray a = new JsonArray();
		for (double v : vals) a.add(v);
		return a;
	}

	private static void requireWorldBoxInArea(WorkAreaPolicy.Area area, Object subLevel,
			Vector3dc originOverride, Quaterniondc orientOverride)
			throws ReflectiveOperationException, RpcException {
		Object pose = invoke0(subLevel, "logicalPose");
		Vector3dc pos = originOverride != null ? originOverride : (pose == null ? null : asVec3(invoke0(pose, "position")));
		Object orientRaw = orientOverride != null ? orientOverride : (pose == null ? null : invoke0(pose, "orientation"));
		if (pos == null || !Double.isFinite(pos.x()) || !Double.isFinite(pos.y()) || !Double.isFinite(pos.z())) {
			throw RpcException.unavailable("SubLevel position is unavailable or non-finite.");
		}
		int bx = (int) Math.floor(pos.x());
		int by = (int) Math.floor(pos.y());
		int bz = (int) Math.floor(pos.z());
		if (!area.bounds().contains(bx, by, bz)) {
			throw new RpcException("forbidden",
					"SubLevel position (" + bx + "," + by + "," + bz + ") is outside authorized area " + area.id() + ".");
		}
		Object plot = invoke0(subLevel, "getPlot");
		Object plotBox = plot == null ? null : invoke0(plot, "getBoundingBox");
		Object massData = invoke0(subLevel, "getMassTracker");
		Vector3dc com = massData == null ? null : asVec3(invoke0(massData, "getCenterOfMass"));
		if (!(orientRaw instanceof Quaterniondc orient) || !Double.isFinite(orient.lengthSquared())
				|| Math.abs(orient.lengthSquared() - 1.0) > 1e-5
				|| plotBox == null || com == null || !Double.isFinite(com.x())
				|| !Double.isFinite(com.y()) || !Double.isFinite(com.z())) {
			throw RpcException.unavailable("SubLevel bounds, orientation or center of mass unavailable.");
		}
		double pMinX = ((Number) invoke0(plotBox, "minX")).doubleValue();
		double pMinY = ((Number) invoke0(plotBox, "minY")).doubleValue();
		double pMinZ = ((Number) invoke0(plotBox, "minZ")).doubleValue();
		double pMaxX = ((Number) invoke0(plotBox, "maxX")).doubleValue() + 1.0;
		double pMaxY = ((Number) invoke0(plotBox, "maxY")).doubleValue() + 1.0;
		double pMaxZ = ((Number) invoke0(plotBox, "maxZ")).doubleValue() + 1.0;
		if (!(pMinX < pMaxX && pMinY < pMaxY && pMinZ < pMaxZ)) {
			throw RpcException.unavailable("SubLevel plot bounds are empty or invalid.");
		}
		Vector3d corner = new Vector3d();
		for (int ix = 0; ix < 2; ix++) {
			for (int iy = 0; iy < 2; iy++) {
				for (int iz = 0; iz < 2; iz++) {
					corner.set(
							(ix == 0 ? pMinX : pMaxX) - com.x(),
							(iy == 0 ? pMinY : pMaxY) - com.y(),
							(iz == 0 ? pMinZ : pMaxZ) - com.z());
					orient.transform(corner).add(pos);
					if (!Double.isFinite(corner.x) || !Double.isFinite(corner.y) || !Double.isFinite(corner.z)) {
						throw RpcException.unavailable("SubLevel world bounds are non-finite.");
					}
					int cx = (int) Math.floor(corner.x);
					int cy = (int) Math.floor(corner.y);
					int cz = (int) Math.floor(corner.z);
					if (!area.bounds().contains(cx, cy, cz)) {
						throw new RpcException("forbidden",
								"SubLevel bounding corner (" + cx + "," + cy + "," + cz + ") extends outside authorized area " + area.id() + ".");
					}
				}
			}
		}
	}

	static JsonObject assembleTestSubLevel(ServerLevel level, WorkAreaPolicy.Area area,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			throw RpcException.unavailable("Sable test primitives require a verified runtime (" + gate + ").");
		}
		if (minX > maxX || minY > maxY || minZ > maxZ) {
			throw RpcException.badRequest("Invalid assembly box bounds (min > max).");
		}
		long volume = ((long) maxX - minX + 1L) * ((long) maxY - minY + 1L) * ((long) maxZ - minZ + 1L);
		if (volume <= 0 || volume > MAX_TEST_ASSEMBLE_VOLUME) {
			throw RpcException.badRequest("Assembly box volume exceeds limit (" + MAX_TEST_ASSEMBLE_VOLUME + " blocks).");
		}
		if (!area.bounds().contains(minX, minY, minZ) || !area.bounds().contains(maxX, maxY, maxZ)) {
			throw new RpcException("forbidden", "Assembly box is outside authorized area " + area.id() + ".");
		}
		List<BlockPos> blocks = new ArrayList<>();
		for (int x = minX; x <= maxX; x++) {
			for (int y = minY; y <= maxY; y++) {
				for (int z = minZ; z <= maxZ; z++) {
					BlockPos p = new BlockPos(x, y, z);
					if (!level.isLoaded(p)) {
						throw RpcException.unavailable("Chunk at " + p + " is not loaded.");
					}
					if (!level.getBlockState(p).isAir()) {
						blocks.add(p);
					}
				}
			}
		}
		if (blocks.isEmpty()) {
			throw RpcException.badRequest("Assembly box contains only air blocks.");
		}
		try {
			Class<?> boxClass = Class.forName(PKG_SABLE + "companion.math.BoundingBox3i");
			Class<?> boxIface = Class.forName(PKG_SABLE + "companion.math.BoundingBox3ic");
			Class<?> subLevelClass = Class.forName(PKG_SABLE + "sublevel.ServerSubLevel");
			var fromMethod = MethodHandles.publicLookup().findStatic(
					boxClass, "from", MethodType.methodType(boxClass, Iterable.class));
			Object bounds = fromMethod.invoke(blocks);
			Class<?> helperClass = Class.forName(PKG_SABLE + "api.SubLevelAssemblyHelper");
			var assemble = MethodHandles.publicLookup().findStatic(
					helperClass, "assembleBlocks",
					MethodType.methodType(subLevelClass, ServerLevel.class, BlockPos.class, Iterable.class, boxIface));
			BlockPos origin = new BlockPos(minX, minY, minZ);
			Object subLevel = assemble.invoke(level, origin, blocks, bounds);
			if (subLevel == null) {
				throw RpcException.unavailable("Sable assembly returned null.");
			}
			MethodHandles.publicLookup()
					.findVirtual(subLevelClass, "updateMergedMassData", MethodType.methodType(void.class, float.class))
					.invoke(subLevel, 0.0f);
			Object physicsSystem = getPhysicsSystem(level);
			Object pipeline = invoke0(physicsSystem, "getPipeline");
			if (pipeline != null) {
				Class<?> pipelineClass = Class.forName(PKG_SABLE + "api.physics.PhysicsPipeline");
				MethodHandles.publicLookup()
						.findVirtual(pipelineClass, "onStatsChanged", MethodType.methodType(void.class, subLevelClass))
						.invoke(pipeline, subLevel);
			}
			UUID uuid = subLevelUuid(subLevel);
			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("areaId", area.id());
			out.addProperty("dimension", Levels.dimensionId(level));
			out.addProperty("uuid", uuid.toString());
			out.addProperty("blockCount", blocks.size());
			out.add("logicalPose", serializePose(invoke0(subLevel, "logicalPose")));
			out.add("mass", serializeFullMass(invoke0(subLevel, "getMassTracker")));
			return out;
		} catch (RpcException e) {
			throw e;
		} catch (Throwable e) {
			throw RpcException.unavailable("Sable test assembly failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	static JsonObject freezeTestSubLevel(ServerLevel level, WorkAreaPolicy.Area area, UUID uuid,
			Double x, Double y, Double z, double yawDeg, double pitchDeg, double rollDeg) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			throw RpcException.unavailable("Sable test primitives require a verified runtime (" + gate + ").");
		}
		try {
			Object subLevel = findSubLevel(level, uuid);
			if (subLevel == null) throw RpcException.notFound("Sub-level not found: " + uuid);
			requireWorldBoxInArea(area, subLevel, null, null);
			Object pose = invoke0(subLevel, "logicalPose");
			Vector3dc currentPos = pose == null ? null : asVec3(invoke0(pose, "position"));
			if (currentPos == null) throw RpcException.unavailable("SubLevel position unavailable.");

			double tx = x != null ? x : currentPos.x();
			double ty = y != null ? y : currentPos.y();
			double tz = z != null ? z : currentPos.z();
			if (!Double.isFinite(tx) || !Double.isFinite(ty) || !Double.isFinite(tz)
					|| !Double.isFinite(yawDeg) || !Double.isFinite(pitchDeg) || !Double.isFinite(rollDeg)) {
				throw RpcException.badRequest("Freeze coordinates and Euler angles must be finite.");
			}
			Vector3d targetPos = new Vector3d(tx, ty, tz);
			Quaterniond targetOrient = new Quaterniond()
					.rotateY(Math.toRadians(yawDeg))
					.rotateX(Math.toRadians(pitchDeg))
					.rotateZ(Math.toRadians(rollDeg));
			requireWorldBoxInArea(area, subLevel, targetPos, targetOrient);

			Object physicsSystem = getPhysicsSystem(level);
			Object handle = getPhysicsHandle(physicsSystem, subLevel);
			if (handle == null) throw RpcException.unavailable("RigidBodyHandle unavailable for sub-level " + uuid);

			Vector3d curLin = handleVelocity(handle, "getLinearVelocity");
			Vector3d curAng = handleVelocity(handle, "getAngularVelocity");
			if (curLin == null || curAng == null) {
				throw RpcException.unavailable("RigidBodyHandle velocities unavailable before freeze.");
			}

			Class<?> handleClass = Class.forName(PKG_SABLE + "api.physics.handle.RigidBodyHandle");
			var teleportMethod = MethodHandles.publicLookup().findVirtual(
					handleClass, "teleport", MethodType.methodType(void.class, Vector3dc.class, Quaterniondc.class));
			var addVelMethod = MethodHandles.publicLookup().findVirtual(
					handleClass, "addLinearAndAngularVelocity", MethodType.methodType(void.class, Vector3dc.class, Vector3dc.class));

			teleportMethod.invoke(handle, targetPos, targetOrient);
			addVelMethod.invoke(handle, new Vector3d(-curLin.x, -curLin.y, -curLin.z), new Vector3d(-curAng.x, -curAng.y, -curAng.z));
			invoke0(subLevel, "forceUpdateGlobalBounds");
			invoke0(subLevel, "updateBoundingBox");

			Vector3d residualLin = handleVelocity(handle, "getLinearVelocity");
			Vector3d residualAng = handleVelocity(handle, "getAngularVelocity");
			if (residualLin == null || residualAng == null) {
				throw RpcException.unavailable("RigidBodyHandle velocities unavailable after freeze.");
			}
			Object updatedPose = invoke0(subLevel, "logicalPose");

			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("areaId", area.id());
			out.addProperty("uuid", uuid.toString());
			out.add("logicalPose", serializePose(updatedPose));
			out.add("residualLinear", vecJson(residualLin));
			out.add("residualAngular", vecJson(residualAng));
			return out;
		} catch (RpcException e) {
			throw e;
		} catch (Throwable e) {
			throw RpcException.unavailable("Sable test freeze failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	static JsonObject impulseTestSubLevel(ServerLevel level, WorkAreaPolicy.Area area, UUID uuid,
			String space, Vector3d linear, Vector3d angular, boolean wake) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			throw RpcException.unavailable("Sable test primitives require a verified runtime (" + gate + ").");
		}
		if (!"plot".equals(space) && !"world".equals(space)) {
			throw RpcException.badRequest("space must be \"plot\" or \"world\".");
		}
		if (!Double.isFinite(linear.x) || !Double.isFinite(linear.y) || !Double.isFinite(linear.z)
				|| !Double.isFinite(angular.x) || !Double.isFinite(angular.y) || !Double.isFinite(angular.z)) {
			throw RpcException.badRequest("Impulse components must be finite.");
		}
		if (linear.length() > MAX_TEST_IMPULSE_NORM || angular.length() > MAX_TEST_IMPULSE_NORM) {
			throw RpcException.badRequest("Impulse norm exceeds safety limit (" + MAX_TEST_IMPULSE_NORM + ").");
		}
		try {
			Object subLevel = findSubLevel(level, uuid);
			if (subLevel == null) throw RpcException.notFound("Sub-level not found: " + uuid);
			requireWorldBoxInArea(area, subLevel, null, null);
			Object physicsSystem = getPhysicsSystem(level);
			Object handle = getPhysicsHandle(physicsSystem, subLevel);
			if (handle == null) throw RpcException.unavailable("RigidBodyHandle unavailable for sub-level " + uuid);

			Vector3d plotLin = new Vector3d(linear);
			Vector3d plotAng = new Vector3d(angular);
			if ("world".equals(space)) {
				Object pose = invoke0(subLevel, "logicalPose");
				Object orientObj = pose == null ? null : invoke0(pose, "orientation");
				if (!(orientObj instanceof Quaterniondc q)) {
					throw RpcException.unavailable("SubLevel orientation unavailable for world->plot rotation.");
				}
				Quaterniond inv = new Quaterniond(q).conjugate();
				inv.transform(plotLin);
				inv.transform(plotAng);
			}

			Vector3d beforeLin = handleVelocity(handle, "getLinearVelocity");
			Vector3d beforeAng = handleVelocity(handle, "getAngularVelocity");
			if (beforeLin == null || beforeAng == null) {
				throw RpcException.unavailable("RigidBodyHandle velocities unavailable before impulse.");
			}
			Class<?> handleClass = Class.forName(PKG_SABLE + "api.physics.handle.RigidBodyHandle");
			var applyImpulse = MethodHandles.publicLookup().findVirtual(
					handleClass, "applyLinearAndAngularImpulse",
					MethodType.methodType(void.class, Vector3dc.class, Vector3dc.class, boolean.class));
			applyImpulse.invoke(handle, plotLin, plotAng, wake);

			Vector3d afterLin = handleVelocity(handle, "getLinearVelocity");
			Vector3d afterAng = handleVelocity(handle, "getAngularVelocity");

			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("areaId", area.id());
			out.addProperty("uuid", uuid.toString());
			out.addProperty("space", space);
			out.add("beforeLinear", vecJson(beforeLin));
			out.add("afterLinear", vecJson(afterLin));
			out.add("deltaLinear", afterLin != null ? vecJson(new Vector3d(afterLin).sub(beforeLin)) : JsonNull.INSTANCE);
			out.add("beforeAngular", vecJson(beforeAng));
			out.add("afterAngular", vecJson(afterAng));
			out.add("deltaAngular", afterAng != null ? vecJson(new Vector3d(afterAng).sub(beforeAng)) : JsonNull.INSTANCE);
			return out;
		} catch (RpcException e) {
			throw e;
		} catch (Throwable e) {
			throw RpcException.unavailable("Sable test impulse failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	static JsonObject removeTestSubLevel(ServerLevel level, WorkAreaPolicy.Area area, UUID uuid) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			throw RpcException.unavailable("Sable test primitives require a verified runtime (" + gate + ").");
		}
		try {
			Object subLevel = findSubLevel(level, uuid);
			if (subLevel == null) throw RpcException.notFound("Sub-level not found: " + uuid);
			requireWorldBoxInArea(area, subLevel, null, null);
			Object container = getSubLevelContainer(level);
			if (container == null) throw RpcException.unavailable("SubLevelContainer unavailable.");
			Class<?> containerClass = Class.forName(PKG_SABLE + "api.sublevel.SubLevelContainer");
			Class<?> subLevelClass = Class.forName(PKG_SABLE + "sublevel.SubLevel");
			@SuppressWarnings({"unchecked", "rawtypes"})
			Class<? extends Enum> reasonClass = (Class<? extends Enum>) Class.forName(PKG_SABLE + "sublevel.storage.SubLevelRemovalReason");
			@SuppressWarnings("unchecked")
			Enum<?> removedReason = Enum.valueOf(reasonClass, "REMOVED");
			var removeMethod = MethodHandles.publicLookup().findVirtual(
					containerClass, "removeSubLevel", MethodType.methodType(void.class, subLevelClass, reasonClass));
			removeMethod.invoke(container, subLevel, removedReason);
			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("areaId", area.id());
			out.addProperty("uuid", uuid.toString());
			out.addProperty("removed", true);
			return out;
		} catch (RpcException e) {
			throw e;
		} catch (Throwable e) {
			throw RpcException.unavailable("Sable test removal failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	static JsonObject controlTestSubLevel(ServerLevel level, WorkAreaPolicy.Area area, UUID uuid,
			String action, int[] plotPos, Integer signalStrength, Integer targetVolume,
			Integer rpm, Boolean powered) throws RpcException {
		String gate = checkGate();
		if (!"ok".equals(gate)) {
			throw RpcException.unavailable("Sable test primitives require a verified runtime (" + gate + ").");
		}
		try {
			Object subLevel = findSubLevel(level, uuid);
			if (subLevel == null) throw RpcException.notFound("Sub-level not found: " + uuid);
			requireWorldBoxInArea(area, subLevel, null, null);
			Object plot = invoke0(subLevel, "getPlot");
			Object plotBox = plot == null ? null : invoke0(plot, "getBoundingBox");
			if (plot == null || plotBox == null) {
				throw RpcException.unavailable("SubLevel plot bounding box unavailable.");
			}
			int minX = ((Number) invoke0(plotBox, "minX")).intValue();
			int minY = ((Number) invoke0(plotBox, "minY")).intValue();
			int minZ = ((Number) invoke0(plotBox, "minZ")).intValue();
			int maxX = ((Number) invoke0(plotBox, "maxX")).intValue();
			int maxY = ((Number) invoke0(plotBox, "maxY")).intValue();
			int maxZ = ((Number) invoke0(plotBox, "maxZ")).intValue();

			Class<?> plotClass = Class.forName(PKG_SABLE + "sublevel.plot.LevelPlot");
			var plotContains = MethodHandles.publicLookup().findVirtual(
					plotClass, "contains", MethodType.methodType(boolean.class, double.class, double.class));

			if ("list_devices".equals(action)) {
				long volume = ((long) maxX - minX + 1L) * ((long) maxY - minY + 1L) * ((long) maxZ - minZ + 1L);
				boolean truncated = volume > MAX_CONTROL_SCAN_VOLUME;
				long scanned = 0;
				JsonArray devices = new JsonArray();
				scanLoop:
				for (int x = minX; x <= maxX; x++) {
					for (int y = minY; y <= maxY; y++) {
						for (int z = minZ; z <= maxZ; z++) {
							if (scanned >= MAX_CONTROL_SCAN_VOLUME) {
								truncated = true;
								break scanLoop;
							}
							scanned++;
							BlockPos pos = new BlockPos(x, y, z);
							BlockState state = level.getBlockState(pos);
							if (state.isAir()) continue;
							JsonObject dev = describePlotDevice(pos, state, level.getBlockEntity(pos));
							if (dev != null) devices.add(dev);
						}
					}
				}
				JsonObject out = new JsonObject();
				out.addProperty("schemaVersion", 1);
				out.addProperty("status", "ok");
				out.addProperty("areaId", area.id());
				out.addProperty("uuid", uuid.toString());
				out.addProperty("action", action);
				out.addProperty("scannedBlocks", scanned);
				out.addProperty("truncated", truncated);
				out.add("devices", devices);
				return out;
			}

			if (!"set_burner".equals(action) && !"set_motor_rpm".equals(action) && !"set_lever".equals(action)) {
				throw RpcException.badRequest("action must be \"list_devices\", \"set_burner\", \"set_motor_rpm\", or \"set_lever\".");
			}
			if (plotPos == null || plotPos.length != 3) {
				throw RpcException.badRequest("plotPos [x, y, z] is required for action " + action + ".");
			}
			int px = plotPos[0];
			int py = plotPos[1];
			int pz = plotPos[2];
			if (px < minX || px > maxX || py < minY || py > maxY || pz < minZ || pz > maxZ
					|| !((boolean) plotContains.invoke(plot, (double) px, (double) pz))) {
				throw new RpcException("forbidden",
						"plotPos (" + px + "," + py + "," + pz + ") is outside SubLevel plot bounds for " + uuid + ".");
			}
			BlockPos pos = new BlockPos(px, py, pz);
			BlockState state = level.getBlockState(pos);
			BlockEntity be = level.getBlockEntity(pos);

			JsonObject out = new JsonObject();
			out.addProperty("schemaVersion", 1);
			out.addProperty("status", "ok");
			out.addProperty("areaId", area.id());
			out.addProperty("uuid", uuid.toString());
			out.addProperty("action", action);
			out.add("plotPos", blockPosJson(pos));

			if ("set_burner".equals(action)) {
				if (signalStrength == null && targetVolume == null) {
					throw RpcException.badRequest("set_burner requires at least one of signalStrength or targetVolume.");
				}
				if (signalStrength != null && (signalStrength < 0 || signalStrength > 15)) {
					throw RpcException.badRequest("signalStrength must be between 0 and 15.");
				}
				if (targetVolume != null && (targetVolume < 0 || targetVolume > 5000)) {
					throw RpcException.badRequest("targetVolume must be between 0 and 5000.");
				}
				Class<?> burnerClass = loadOptionalClass(PKG_AERO + "content.blocks.hot_air.hot_air_burner.HotAirBurnerBlockEntity");
				Class<?> ventClass = loadOptionalClass(PKG_AERO + "content.blocks.hot_air.steam_vent.SteamVentBlockEntity");
				Class<?> scrollClass = loadOptionalClass("com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollValueBehaviour");
				Class<?> gasProviderClass = loadOptionalClass(PKG_AERO + "content.blocks.hot_air.BlockEntityLiftingGasProvider");
				if (be != null && burnerClass != null && burnerClass.isInstance(be)) {
					if (signalStrength != null) {
						setBooleanBlockProperty(level, pos, state, "powered", signalStrength > 0);
						MethodHandles.publicLookup()
								.findVirtual(burnerClass, "setSignalStrength", MethodType.methodType(void.class, int.class))
								.invoke(be, signalStrength.intValue());
						writePrivateField(be, "powered", signalStrength > 0);
					}
					if (targetVolume != null && scrollClass != null) {
						Object behaviour = readPrivateField(be, "hotAirAmountBehaviour");
						if (behaviour == null) throw RpcException.unavailable("hotAirAmountBehaviour unavailable on HotAirBurner.");
						MethodHandles.publicLookup()
								.findVirtual(scrollClass, "setValue", MethodType.methodType(void.class, int.class))
								.invoke(behaviour, targetVolume.intValue());
					}
					refreshGasProvider(be, gasProviderClass);
					JsonObject desc = describePlotDevice(pos, level.getBlockState(pos), be);
					if (desc != null) desc.entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
					return out;
				}
				if (be != null && ventClass != null && ventClass.isInstance(be)) {
					if (signalStrength != null) {
						setBooleanBlockProperty(level, pos, state, "powered", signalStrength > 0);
						writePrivateField(be, "rawSignalStrength", signalStrength.intValue());
						MethodHandles.publicLookup()
								.findVirtual(ventClass, "updateSignal", MethodType.methodType(void.class, int.class))
								.invoke(be, signalStrength.intValue());
					}
					if (targetVolume != null && scrollClass != null) {
						Object behaviour = readPrivateField(be, "steamAmountBehaviour");
						if (behaviour == null) throw RpcException.unavailable("steamAmountBehaviour unavailable on SteamVent.");
						MethodHandles.publicLookup()
								.findVirtual(scrollClass, "setValue", MethodType.methodType(void.class, int.class))
								.invoke(behaviour, targetVolume.intValue());
					}
					refreshGasProvider(be, gasProviderClass);
					JsonObject desc = describePlotDevice(pos, level.getBlockState(pos), be);
					if (desc != null) desc.entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
					return out;
				}
				throw RpcException.badRequest("Block at plotPos is not a HotAirBurner or SteamVent.");
			}

			if ("set_motor_rpm".equals(action)) {
				if (rpm == null || rpm < -256 || rpm > 256) {
					throw RpcException.badRequest("rpm must be an integer between -256 and 256.");
				}
				Class<?> motorClass = loadOptionalClass("com.simibubi.create.content.kinetics.motor.CreativeMotorBlockEntity");
				Class<?> scrollClass = loadOptionalClass("com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollValueBehaviour");
				if (be == null || motorClass == null || !motorClass.isInstance(be) || scrollClass == null) {
					throw RpcException.badRequest("Block at plotPos is not a CreativeMotorBlockEntity.");
				}
				Object behaviour = readPrivateField(be, "generatedSpeed");
				if (behaviour == null) throw RpcException.unavailable("generatedSpeed behaviour unavailable on CreativeMotor.");
				MethodHandles.publicLookup()
						.findVirtual(scrollClass, "setValue", MethodType.methodType(void.class, int.class))
						.invoke(behaviour, rpm.intValue());
				JsonObject desc = describePlotDevice(pos, level.getBlockState(pos), be);
				if (desc != null) desc.entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
				return out;
			}

			if (powered == null) {
				throw RpcException.badRequest("powered boolean is required for set_lever.");
			}
			if (!(state.getBlock() instanceof LeverBlock lever)) {
				throw RpcException.badRequest("Block at plotPos is not a LeverBlock.");
			}
			if (state.getValue(LeverBlock.POWERED) != powered.booleanValue()) {
				BlockState nextState = state.setValue(LeverBlock.POWERED, powered);
				level.setBlock(pos, nextState, 3);
				level.updateNeighborsAt(pos, lever);
				for (Direction dir : Direction.values()) {
					BlockPos adj = pos.relative(dir);
					if (adj.getX() >= minX && adj.getX() <= maxX
							&& adj.getY() >= minY && adj.getY() <= maxY
							&& adj.getZ() >= minZ && adj.getZ() <= maxZ
							&& (boolean) plotContains.invoke(plot, (double) adj.getX(), (double) adj.getZ())) {
						level.updateNeighborsAt(adj, lever);
					}
				}
			}
			out.addProperty("deviceType", "lever");
			out.addProperty("blockId", String.valueOf(BuiltInRegistries.BLOCK.getKey(lever)));
			out.addProperty("powered", powered);
			return out;
		} catch (RpcException e) {
			throw e;
		} catch (Throwable e) {
			throw RpcException.unavailable("Sable test control failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	private static void refreshGasProvider(BlockEntity be, Class<?> gasProviderClass) throws Throwable {
		if (gasProviderClass != null && gasProviderClass.isInstance(be)) {
			boolean canOutput = (boolean) MethodHandles.publicLookup()
					.findVirtual(gasProviderClass, "canOutputGas", MethodType.methodType(boolean.class))
					.invoke(be);
			if (canOutput) {
				MethodHandles.publicLookup()
						.findVirtual(gasProviderClass, "tickBalloonLogic", MethodType.methodType(void.class))
						.invoke(be);
			}
		}
		Class<?> syncedBe = loadOptionalClass("com.simibubi.create.foundation.blockEntity.SyncedBlockEntity");
		if (syncedBe != null && syncedBe.isInstance(be)) {
			MethodHandles.publicLookup().findVirtual(syncedBe, "notifyUpdate", MethodType.methodType(void.class)).invoke(be);
			MethodHandles.publicLookup().findVirtual(syncedBe, "sendData", MethodType.methodType(void.class)).invoke(be);
		} else {
			be.setChanged();
		}
	}

	private static void setBooleanBlockProperty(ServerLevel level, BlockPos pos, BlockState state, String propName, boolean value) {
		for (Property<?> p : state.getProperties()) {
			if (p instanceof BooleanProperty bp && propName.equals(p.getName())) {
				if (state.getValue(bp) != value) {
					level.setBlock(pos, state.setValue(bp, value), 2);
				}
				return;
			}
		}
	}

	private static JsonObject describePlotDevice(BlockPos pos, BlockState state, BlockEntity be) {
		String blockId = String.valueOf(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
		if (state.getBlock() instanceof LeverBlock) {
			JsonObject row = new JsonObject();
			row.addProperty("deviceType", "lever");
			row.addProperty("blockId", blockId);
			row.add("plotPos", blockPosJson(pos));
			row.addProperty("powered", state.getValue(LeverBlock.POWERED));
			return row;
		}
		if (be == null) return null;
		try {
			Class<?> burnerClass = loadOptionalClass(PKG_AERO + "content.blocks.hot_air.hot_air_burner.HotAirBurnerBlockEntity");
			if (burnerClass != null && burnerClass.isInstance(be)) {
				JsonObject row = new JsonObject();
				row.addProperty("deviceType", "hot_air_burner");
				row.addProperty("blockId", blockId);
				row.add("plotPos", blockPosJson(pos));
				row.addProperty("signalStrength", ((Number) MethodHandles.publicLookup()
						.findVirtual(burnerClass, "getSignalStrength", MethodType.methodType(int.class)).invoke(be)).intValue());
				Object scroll = readPrivateField(be, "hotAirAmountBehaviour");
				if (readPrivateField(scroll, "value") instanceof Number v) row.addProperty("targetVolume", v.intValue());
				row.addProperty("gasOutput", ((Number) MethodHandles.publicLookup()
						.findVirtual(burnerClass, "getGasOutput", MethodType.methodType(double.class)).invoke(be)).doubleValue());
				row.addProperty("canOutputGas", (boolean) MethodHandles.publicLookup()
						.findVirtual(burnerClass, "canOutputGas", MethodType.methodType(boolean.class)).invoke(be));
				Object balloon = MethodHandles.publicLookup()
						.findVirtual(burnerClass, "getBalloon", MethodType.methodType(Class.forName(PKG_AERO + "content.blocks.hot_air.balloon.Balloon")))
						.invoke(be);
				row.addProperty("balloonAttached", balloon != null);
				return row;
			}
			Class<?> ventClass = loadOptionalClass(PKG_AERO + "content.blocks.hot_air.steam_vent.SteamVentBlockEntity");
			if (ventClass != null && ventClass.isInstance(be)) {
				JsonObject row = new JsonObject();
				row.addProperty("deviceType", "steam_vent");
				row.addProperty("blockId", blockId);
				row.add("plotPos", blockPosJson(pos));
				if (readPrivateField(be, "signalStrength") instanceof Number s) row.addProperty("signalStrength", s.intValue());
				Object scroll = readPrivateField(be, "steamAmountBehaviour");
				if (readPrivateField(scroll, "value") instanceof Number v) row.addProperty("targetVolume", v.intValue());
				row.addProperty("gasOutput", ((Number) MethodHandles.publicLookup()
						.findVirtual(ventClass, "getGasOutput", MethodType.methodType(double.class)).invoke(be)).doubleValue());
				row.addProperty("canOutputGas", (boolean) MethodHandles.publicLookup()
						.findVirtual(ventClass, "canOutputGas", MethodType.methodType(boolean.class)).invoke(be));
				Object balloon = MethodHandles.publicLookup()
						.findVirtual(ventClass, "getBalloon", MethodType.methodType(Class.forName(PKG_AERO + "content.blocks.hot_air.balloon.Balloon")))
						.invoke(be);
				row.addProperty("balloonAttached", balloon != null);
				return row;
			}
			Class<?> motorClass = loadOptionalClass("com.simibubi.create.content.kinetics.motor.CreativeMotorBlockEntity");
			if (motorClass != null && motorClass.isInstance(be)) {
				JsonObject row = new JsonObject();
				row.addProperty("deviceType", "creative_motor");
				row.addProperty("blockId", blockId);
				row.add("plotPos", blockPosJson(pos));
				Object scroll = readPrivateField(be, "generatedSpeed");
				if (readPrivateField(scroll, "value") instanceof Number v) row.addProperty("rpm", v.intValue());
				row.addProperty("generatedSpeed", ((Number) MethodHandles.publicLookup()
						.findVirtual(motorClass, "getGeneratedSpeed", MethodType.methodType(float.class)).invoke(be)).doubleValue());
				return row;
			}
			Class<?> propClass = loadOptionalClass(PKG_AERO + "content.blocks.propeller.small.BasePropellerBlockEntity");
			if (propClass != null && propClass.isInstance(be)) {
				JsonObject row = new JsonObject();
				row.addProperty("deviceType", "propeller");
				row.addProperty("blockId", blockId);
				row.add("plotPos", blockPosJson(pos));
				if (readPrivateField(be, "rotationSpeed") instanceof Number r) row.addProperty("rotationSpeed", r.doubleValue());
				row.addProperty("thrust", ((Number) MethodHandles.publicLookup()
						.findVirtual(propClass, "getThrust", MethodType.methodType(double.class)).invoke(be)).doubleValue());
				row.addProperty("airflow", ((Number) MethodHandles.publicLookup()
						.findVirtual(propClass, "getAirflow", MethodType.methodType(double.class)).invoke(be)).doubleValue());
				row.addProperty("active", (boolean) MethodHandles.publicLookup()
						.findVirtual(propClass, "isActive", MethodType.methodType(boolean.class)).invoke(be));
				Direction dir = (Direction) MethodHandles.publicLookup()
						.findVirtual(propClass, "getBlockDirection", MethodType.methodType(Direction.class)).invoke(be);
				row.addProperty("direction", dir.getName());
				return row;
			}
		} catch (Throwable ignored) {
		}
		return null;
	}

	private static Class<?> loadOptionalClass(String name) {
		try {
			return Class.forName(name);
		} catch (ClassNotFoundException | LinkageError e) {
			return null;
		}
	}

	private static JsonArray blockPosJson(BlockPos pos) {
		JsonArray a = new JsonArray();
		a.add(pos.getX());
		a.add(pos.getY());
		a.add(pos.getZ());
		return a;
	}
}
*///?}
