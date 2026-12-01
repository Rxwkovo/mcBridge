package dev.mcpfabric.telemetry;

import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.bridge.WorkAreaPolicy;
import dev.mcpfabric.handlers.support.Levels;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Server-thread transfer counter; the shared asynchronous journal owns disk durability. */
final class FactoryMeter {
	static final int MAX_METERS = 16;
	@FunctionalInterface
	interface PolicyAuthorizer {
		boolean allowed(String area, String dimension, TelemetryPolicy.Box bounds);
	}
	@FunctionalInterface
	interface DepotChecker {
		String verify(MinecraftServer owner, String dimension, BlockPos hopper, BlockPos source);
	}

	private final Map<String, JsonObject> meters = new LinkedHashMap<>();
	private final MinecraftServer owner;
	private final TelemetryJournal journal;
	private final LongSupplier sequence;
	private final PolicyAuthorizer syncAuthorizer;
	private final PolicyAuthorizer hotAuthorizer;
	private final BooleanSupplier supportedCheck;
	private final DepotChecker depotChecker;

	FactoryMeter(MinecraftServer owner, TelemetryJournal journal, LongSupplier sequence) {
		this(owner, journal, sequence,
				(area, dim, b) -> WorkAreaPolicy.contains(owner, area, dim, b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()),
				(area, dim, b) -> WorkAreaPolicy.containsCached(owner, area, dim, b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()),
				() -> McpFabric.platform().supportsFactoryMeter(),
				FactoryMeter::defaultVerifyDepot);
	}

	FactoryMeter(MinecraftServer owner, TelemetryJournal journal, LongSupplier sequence,
			PolicyAuthorizer syncAuthorizer, PolicyAuthorizer hotAuthorizer,
			BooleanSupplier supportedCheck, DepotChecker depotChecker) {
		this.owner = owner;
		this.journal = journal;
		this.sequence = sequence;
		this.syncAuthorizer = syncAuthorizer;
		this.hotAuthorizer = hotAuthorizer;
		this.supportedCheck = supportedCheck;
		this.depotChecker = depotChecker;
	}

	void recover(JsonObject state) {
		String id = state.get("meterId").getAsString();
		if (state.has("reclaimed") && state.get("reclaimed").getAsBoolean()) {
			meters.remove(id);
			return;
		}
		if (!meters.containsKey(id) && meters.size() >= MAX_METERS) {
			String stoppedId = oldestStoppedMeterId();
			if (stoppedId == null) throw new IllegalArgumentException("Too many meters");
			meters.remove(stoppedId);
		}
		meters.put(id, state.deepCopy());
	}

	void noteRestartGap() {
		for (JsonObject meter : meters.values()) {
			if (!meter.get("stopped").getAsBoolean()) meter.addProperty("coverage", "partial_restart_gap");
		}
	}

	private boolean authorized(String area, String dimension, TelemetryPolicy.Box bounds) {
		return bounds.valid(64) && syncAuthorizer.allowed(area, dimension, bounds);
	}

	private boolean authorizedHot(String area, String dimension, TelemetryPolicy.Box bounds) {
		return bounds.valid(64) && hotAuthorizer.allowed(area, dimension, bounds);
	}

	private String oldestStoppedMeterId() {
		for (Map.Entry<String, JsonObject> entry : meters.entrySet()) {
			if (entry.getValue().get("stopped").getAsBoolean()) return entry.getKey();
		}
		return null;
	}

	private static String defaultVerifyDepot(MinecraftServer owner, String dimension, BlockPos hopper, BlockPos source) {
		try {
			ServerLevel level = Levels.resolve(owner, dimension);
			if (!level.hasChunkAt(hopper) || !level.hasChunkAt(source)) return "unavailable:Chunk is not loaded.";
			if (!"minecraft:hopper".equals(Levels.blockId(level.getBlockState(hopper)))
					|| !"create:depot".equals(Levels.blockId(level.getBlockState(source)))) {
				return "not_applicable:Expected vanilla hopper beneath Create depot.";
			}
			return null;
		} catch (Exception ex) {
			return "unavailable:Dimension unavailable.";
		}
	}

	/** One explicitly scoped Create depot -> vanilla hopper output boundary. */
	JsonObject createMeter(String area, String dimension, BlockPos hopper, String item) {
		if (!supportedCheck.getAsBoolean()) return error("unsupported", "Factory Meter requires NeoForge 21.1.248 and Create 6.0.10.");
		if (area == null || !area.matches("[A-Za-z0-9_.-]{1,64}") || dimension == null || dimension.length() > 128 || hopper == null || item == null || item.length() > 256 || !item.matches("[a-z0-9_.-]+:[a-z0-9/._-]+")) return error("bad_request", "Invalid meter parameters.");
		BlockPos source = hopper.above();
		TelemetryPolicy.Box b = new TelemetryPolicy.Box(hopper.getX(), hopper.getY(), hopper.getZ(), source.getX(), source.getY(), source.getZ());
		if (!authorized(area, dimension, b)) return error("forbidden", "Both depot and hopper must be in the authorized area.");
		for (JsonObject old : meters.values()) if (!old.get("stopped").getAsBoolean() && matchesPosition(old, dimension, hopper)) return error("conflict", "A meter already covers this hopper.");
		String depotError = depotChecker.verify(owner, dimension, hopper, source);
		if (depotError != null) {
			int sep = depotError.indexOf(':');
			return error(depotError.substring(0, sep), depotError.substring(sep + 1));
		}
		if (meters.size() >= MAX_METERS) {
			String reclaimId = oldestStoppedMeterId();
			if (reclaimId == null) return error("capacity", "Meter limit reached.");
			JsonObject retired = new JsonObject();
			retired.addProperty("type", "meter_state");
			retired.addProperty("meterId", reclaimId);
			retired.addProperty("stopped", true);
			retired.addProperty("reclaimed", true);
			retired.addProperty("sequence", sequence.getAsLong());
			if (!journal.append(retired)) return error("persistence_unavailable", "Stopped meter reclamation was not queued.");
			meters.remove(reclaimId);
		}
		JsonObject state = new JsonObject(); state.addProperty("type", "meter_state"); state.addProperty("meterId", UUID.randomUUID().toString());
		state.addProperty("area", area); state.addProperty("dimension", dimension); state.add("hopper", position(hopper)); state.addProperty("itemId", item);
		state.addProperty("count", 0L); state.addProperty("stopped", false); state.addProperty("coverage", "partial_hook_not_yet_observed");
		state.addProperty("createdUtc", Instant.now().toString()); state.addProperty("source", "create_depot_to_vanilla_hopper");
		if (!saveMeter(state)) return error("persistence_unavailable", "Meter definition was not queued.");
		return meterView(state);
	}
	private static TelemetryPolicy.Box meterBounds(JsonObject m) {
		JsonObject p=m.getAsJsonObject("hopper"); int x=p.get("x").getAsInt(), y=p.get("y").getAsInt(), z=p.get("z").getAsInt();
		return new TelemetryPolicy.Box(x,y,z,x,y+1,z);
	}
	private static boolean matchesPosition(JsonObject m, String dim, BlockPos hopper) {
		if (!m.get("dimension").getAsString().equals(dim)) return false;
		JsonObject p = m.getAsJsonObject("hopper");
		return p.get("x").getAsInt() == hopper.getX()
				&& p.get("y").getAsInt() == hopper.getY()
				&& p.get("z").getAsInt() == hopper.getZ();
	}
	private boolean meterAuthorized(JsonObject m) { return authorized(m.get("area").getAsString(),m.get("dimension").getAsString(),meterBounds(m)); }
	private boolean meterAuthorizedHot(JsonObject m) { return authorizedHot(m.get("area").getAsString(),m.get("dimension").getAsString(),meterBounds(m)); }
	private boolean saveMeter(JsonObject state) {
		state.addProperty("sequence", sequence.getAsLong());
		if (!journal.append(state)) return false;
		meters.put(state.get("meterId").getAsString(), state.deepCopy()); return true;
	}
	private JsonObject meterView(JsonObject state) {
		JsonObject out=state.deepCopy(); out.addProperty("status",journal.failure()==null?"ok":"degraded");
		out.addProperty("persistence","queued_async_not_per_record_durable"); out.addProperty("droppedPersistenceRecords",journal.dropped());
		out.addProperty("measurement","measured_throughput_at_depot_to_hopper_boundary");
		out.addProperty("limitations","Not machine production or end-to-end output. Restart, unloaded chunks and unavailable observation create gaps."); return out;
	}
	JsonObject queryMeter(String id) {
		JsonObject m=meters.get(id);
		return m==null || !meterAuthorized(m)?error("not_found","No authorized meter with that id."):meterView(m);
	}
	JsonObject stopMeter(String id) {
		JsonObject m=meters.get(id);
		if (m==null || !meterAuthorized(m)) return error("not_found","No authorized meter with that id.");
		if (m.get("stopped").getAsBoolean()) return meterView(m);
		JsonObject next=m.deepCopy(); next.addProperty("stopped",true); next.addProperty("coverage","partial_stopped");
		if (!saveMeter(next)) return error("persistence_unavailable","Stop was not queued."); return meterView(next);
	}
	/** Called exclusively on server thread. Does not load chunks. */
	boolean meterCandidate(MinecraftServer server, String dim, BlockPos hopper) {
		if (meters.isEmpty() || server!=owner || !server.isSameThread()) return false;
		for (JsonObject m:meters.values()) if (!m.get("stopped").getAsBoolean() && matchesPosition(m, dim, hopper) && meterAuthorizedHot(m)) return true;
		return false;
	}
	void recordMeter(MinecraftServer server, String dim, BlockPos hopper, String item, long tick) {
		if (meters.isEmpty() || server != owner || !server.isSameThread()) return;
		for (JsonObject m : meters.values()) {
			if (m.get("stopped").getAsBoolean() || !matchesPosition(m, dim, hopper) || !m.get("itemId").getAsString().equals(item) || !meterAuthorizedHot(m)) continue;
			JsonObject next=m.deepCopy(); try { next.addProperty("count",Math.addExact(m.get("count").getAsLong(),1)); } catch (ArithmeticException ex) { m.addProperty("coverage","partial_counter_overflow"); return; }
			if ("partial_hook_not_yet_observed".equals(next.get("coverage").getAsString())) next.addProperty("coverage", "partial_boundary_only");
			next.addProperty("lastGameTick",tick); next.addProperty("lastTransferUtc",Instant.now().toString());
			if (!saveMeter(next)) { m.addProperty("coverage","partial_persistence_failure"); m.addProperty("count",next.get("count").getAsLong()); }
			return;
		}
	}

	private static JsonObject position(BlockPos pos) {
		var out = new JsonObject();
		out.addProperty("x", pos.getX());
		out.addProperty("y", pos.getY());
		out.addProperty("z", pos.getZ());
		return out;
	}

	private static JsonObject error(String code, String message) {
		var out = new JsonObject();
		out.addProperty("status", code);
		out.addProperty("message", message);
		return out;
	}
}
