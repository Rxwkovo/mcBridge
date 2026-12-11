package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.level.ServerLevel;
import org.joml.Vector3d;
*///?}

/**
 * Bounded, owner-scoped ring-buffer trace recorder for Sable SubLevel telemetry.
 * Performs zero work unless an explicit read-only trace lease is active.
 */
//? if <1.21.2 {
/*final class AeroTraceService {
	static final int MAX_LEASES = 2;
	static final int MAX_SAMPLES = 200;
	static final long TTL_NANOS = TimeUnit.SECONDS.toNanos(30);

	private static final SecureRandom RNG = new SecureRandom();
	private final Map<String, Lease> leases = new LinkedHashMap<>();

	private static final class Lease {
		final String handle;
		final String owner;
		final String dimension;
		final UUID subLevelUuid;
		final Deque<JsonObject> samples = new ArrayDeque<>();
		long expiresAtNanos;
		long nextSeq = 1;
		double[] prevLinear;
		double[] prevAngular;

		Lease(String handle, String owner, String dimension, UUID subLevelUuid, long nowNanos) {
			this.handle = handle;
			this.owner = owner;
			this.dimension = dimension;
			this.subLevelUuid = subLevelUuid;
			this.expiresAtNanos = nowNanos + TTL_NANOS;
		}
	}

	synchronized boolean hasActiveTraces() {
		return !leases.isEmpty();
	}

	synchronized String start(String owner, ServerLevel level, UUID subLevelUuid, long nowNanos) {
		expireLocked(nowNanos);
		if (leases.size() >= MAX_LEASES) return null;
		byte[] bytes = new byte[32];
		RNG.nextBytes(bytes);
		String handle = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		String dim = level.dimension().location().toString();
		leases.put(handle, new Lease(handle, owner, dim, subLevelUuid, nowNanos));
		return handle;
	}

	synchronized JsonObject sample(String owner, String handle, long sinceSequence, int limit, long nowNanos) {
		expireLocked(nowNanos);
		Lease lease = leases.get(handle);
		if (lease == null || !lease.owner.equals(owner)) return null;
		lease.expiresAtNanos = nowNanos + TTL_NANOS;
		JsonArray rows = new JsonArray();
		long latestSeq = lease.nextSeq - 1;
		for (JsonObject entry : lease.samples) {
			long seq = entry.get("seq").getAsLong();
			if (seq > sinceSequence) {
				rows.add(entry);
				if (rows.size() >= limit) break;
			}
		}
		JsonObject out = new JsonObject();
		out.addProperty("status", "ok");
		out.addProperty("handle", handle);
		out.addProperty("dimension", lease.dimension);
		out.addProperty("subLevelUuid", lease.subLevelUuid.toString());
		out.addProperty("bufferedSamples", lease.samples.size());
		out.addProperty("latestSequence", latestSeq);
		out.add("samples", rows);
		return out;
	}

	synchronized boolean stop(String owner, String handle) {
		Lease lease = leases.get(handle);
		if (lease == null || !lease.owner.equals(owner)) return false;
		leases.remove(handle);
		return true;
	}

	synchronized void onPhysicsSubstep(ServerLevel level, double substepTimeStep, int index) {
		expireLocked(System.nanoTime());
		String dimension = level.dimension().location().toString();
		for (Lease lease : leases.values()) {
			if (lease.dimension.equals(dimension)) {
				recordSample(lease, level, substepTimeStep, index, "sable_post_physics_substep");
			}
		}
	}

	synchronized void close() {
		leases.clear();
	}

	private void expireLocked(long nowNanos) {
		Iterator<Map.Entry<String, Lease>> it = leases.entrySet().iterator();
		while (it.hasNext()) {
			if (nowNanos >= it.next().getValue().expiresAtNanos) it.remove();
		}
	}

	private static void recordSample(Lease lease, ServerLevel level, double substepDt, int substepIdx, String source) {
		try {
			JsonObject row = NeoForgeSableAdapter.sampleSubLevelForTrace(level, lease.subLevelUuid, substepDt, substepIdx, source);
			if (row == null) return;
			row.addProperty("seq", lease.nextSeq++);
			double[] lin = extractVec3(row.get("rigidBodyWorldLinear"));
			double[] ang = extractVec3(row.get("rigidBodyWorldAngular"));
			if (lin != null && lease.prevLinear != null) {
				row.add("deltaWorldLinear", NeoForgeSableAdapter.vecJson(new Vector3d(
						lin[0] - lease.prevLinear[0], lin[1] - lease.prevLinear[1], lin[2] - lease.prevLinear[2])));
			}
			if (ang != null && lease.prevAngular != null) {
				row.add("deltaWorldAngular", NeoForgeSableAdapter.vecJson(new Vector3d(
						ang[0] - lease.prevAngular[0], ang[1] - lease.prevAngular[1], ang[2] - lease.prevAngular[2])));
			}
			lease.prevLinear = lin;
			lease.prevAngular = ang;
			if (lease.samples.size() >= MAX_SAMPLES) lease.samples.removeFirst();
			lease.samples.addLast(row);
		} catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
		}
	}

	private static double[] extractVec3(com.google.gson.JsonElement el) {
		if (el == null || !el.isJsonArray()) return null;
		JsonArray arr = el.getAsJsonArray();
		if (arr.size() != 3) return null;
		return new double[]{arr.get(0).getAsDouble(), arr.get(1).getAsDouble(), arr.get(2).getAsDouble()};
	}
}
*///?}
