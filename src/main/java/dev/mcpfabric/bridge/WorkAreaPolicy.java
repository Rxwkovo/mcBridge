package dev.mcpfabric.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.construction.ConstructionPolicy;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** One server-owned policy for all region operations. Cached parsing never caches a grant. */
public final class WorkAreaPolicy implements AutoCloseable {
	private static final int MAX_BYTES = 16_384;
	private static final int MAX_EDITS = 128;
	private static final long MAX_VOLUME = 65_536;
	private static final long DEFAULT_REFRESH_NANOS = 250_000_000L;
	private static final java.util.regex.Pattern RESOURCE_ID = java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
	private static final WorkAreaPolicy SHARED = new WorkAreaPolicy();

	@FunctionalInterface
	interface FileReader {
		byte[] read(Path file, int maxBytes) throws Exception;
	}

	public record Area(String id, String dimension, ConstructionPolicy.Bounds bounds, int maxBatch,
			String fingerprint, Set<String> allowedBlocks) {}
	private record Document(byte[] contents, Path world, Path worldReal, Map<String, Area> areas) {}
	private record CachedState(Path file, Path world, Path worldReal, Document doc, boolean valid, long refreshedAtNanos) {}

	private final FileReader reader;
	private final long refreshIntervalNanos;
	private final LongSupplier clock;
	private Document parsed;
	private Path cachedWorldInput, cachedWorldReal;
	private volatile CachedState hotState;
	private final AtomicBoolean refreshPending = new AtomicBoolean();
	private ExecutorService asyncRefresher;
	private WatchService watchService;
	private Path watchedDir, watchedFile, watchedWorld;
	private Thread watchThread;
	private boolean closed;

	public WorkAreaPolicy() {
		this(WorkAreaPolicy::defaultRead, DEFAULT_REFRESH_NANOS, System::nanoTime);
	}

	WorkAreaPolicy(FileReader reader, long refreshIntervalNanos, LongSupplier clock) {
		this.reader = Objects.requireNonNull(reader);
		this.refreshIntervalNanos = Math.max(1L, refreshIntervalNanos);
		this.clock = Objects.requireNonNull(clock);
	}

	private static byte[] defaultRead(Path file, int maxBytes) throws Exception {
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException();
		try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			byte[] bytes = input.readNBytes(maxBytes + 1);
			if (bytes.length > maxBytes) throw new IllegalArgumentException();
			return bytes;
		}
	}

	public static Area require(MinecraftServer server, String id, String dimension) throws RpcException {
		return SHARED.require(McpFabric.platform().configDir().resolve("mechagent-construction.json"),
				server.getWorldPath(LevelResource.ROOT), id, dimension);
	}

	public static boolean contains(MinecraftServer server, String id, String dimension,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		try {
			var bounds = require(server, id, dimension).bounds();
			return bounds.contains(minX, minY, minZ) && bounds.contains(maxX, maxY, maxZ);
		} catch (RpcException e) { return false; }
	}

	/** Non-blocking hot-path lookup backed by WatchService and coalesced async reloads. */
	public static Area requireCached(MinecraftServer server, String id, String dimension) throws RpcException {
		return SHARED.requireCached(McpFabric.platform().configDir().resolve("mechagent-construction.json"),
				server.getWorldPath(LevelResource.ROOT), id, dimension);
	}

	/** Non-blocking hot-path bounds check for tick and hopper loops. */
	public static boolean containsCached(MinecraftServer server, String id, String dimension,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		try {
			var bounds = requireCached(server, id, dimension).bounds();
			return bounds.contains(minX, minY, minZ) && bounds.contains(maxX, maxY, maxZ);
		} catch (RpcException e) { return false; }
	}

	Area requireCached(Path file, Path world, String id, String dimension) throws RpcException {
		CachedState state = hotState;
		if (state == null || !Objects.equals(state.file(), file) || !Objects.equals(state.world(), world)) {
			state = initializeHot(file, world);
		} else if (clock.getAsLong() - state.refreshedAtNanos() >= refreshIntervalNanos) {
			scheduleAsyncRefresh(file, world);
		}
		if (state == null || !state.valid() || state.doc() == null) throw unavailable();
		return selectArea(state.doc(), state.worldReal(), id, dimension);
	}

	private synchronized CachedState initializeHot(Path file, Path world) {
		CachedState state = hotState;
		if (state != null && Objects.equals(state.file(), file) && Objects.equals(state.world(), world)) {
			return state;
		}
		ensureWatcher(file, world);
		return refreshHotSync(file, world);
	}

	synchronized CachedState refreshHotSync(Path file, Path world) {
		long now = clock.getAsLong();
		try {
			Path worldReal = resolveWorldReal(world);
			Document doc = loadDocument(file);
			CachedState next = new CachedState(file, world, worldReal, doc, true, now);
			hotState = next;
			return next;
		} catch (Exception e) {
			CachedState next = new CachedState(file, world, null, null, false, now);
			hotState = next;
			return next;
		}
	}

	private void scheduleAsyncRefresh(Path file, Path world) {
		if (closed || !refreshPending.compareAndSet(false, true)) return;
		ExecutorService exec = ensureRefresher();
		if (exec == null) {
			refreshPending.set(false);
			return;
		}
		try {
			exec.execute(() -> {
				try {
					if (!closed) {
						ensureWatcher(file, world);
						refreshHotSync(file, world);
					}
				} finally {
					refreshPending.set(false);
				}
			});
		} catch (RuntimeException e) {
			refreshPending.set(false);
		}
	}

	private synchronized ExecutorService ensureRefresher() {
		if (closed) return null;
		if (asyncRefresher == null) {
			asyncRefresher = Executors.newSingleThreadExecutor(r -> {
				Thread t = new Thread(r, "mcpfabric-policy-refresh");
				t.setDaemon(true);
				return t;
			});
		}
		return asyncRefresher;
	}

	private synchronized void ensureWatcher(Path file, Path world) {
		if (closed) return;
		watchedFile = file;
		watchedWorld = world;
		Path dir = file.toAbsolutePath().getParent();
		if (dir == null || !Files.isDirectory(dir) || Objects.equals(dir, watchedDir)) return;
		closeWatcherOnly();
		try {
			WatchService ws = FileSystems.getDefault().newWatchService();
			dir.register(ws, StandardWatchEventKinds.ENTRY_CREATE,
					StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
			watchService = ws;
			watchedDir = dir;
			Thread t = new Thread(() -> runWatchLoop(ws), "mcpfabric-policy-watch");
			t.setDaemon(true);
			watchThread = t;
			t.start();
		} catch (Exception ignored) {
			// Fallback periodic async refresh still picks up policy changes.
		}
	}

	private void runWatchLoop(WatchService ws) {
		try {
			while (!closed) {
				WatchKey key = ws.take();
				boolean relevant = false;
				Path target = watchedFile;
				Path targetName = target == null ? null : target.getFileName();
				for (WatchEvent<?> event : key.pollEvents()) {
					if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
						relevant = true;
						break;
					}
					Object ctx = event.context();
					if (ctx instanceof Path name && targetName != null && name.equals(targetName)) {
						relevant = true;
					}
				}
				boolean valid = key.reset();
				if (relevant && !closed) {
					Path file = watchedFile, world = watchedWorld;
					if (file != null && world != null) refreshHotSync(file, world);
				}
				if (!valid) break;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception ignored) {
			// WatchService closed on shutdown or directory removed.
		}
	}

	synchronized Area require(Path file, Path world, String id, String dimension) throws RpcException {
		long now = clock.getAsLong();
		try {
			Document doc = loadDocument(file);
			Path worldReal = resolveWorldReal(world);
			hotState = new CachedState(file, world, worldReal, doc, true, now);
			return selectArea(doc, worldReal, id, dimension);
		} catch (RpcException e) {
			throw e;
		} catch (Exception e) {
			hotState = new CachedState(file, world, null, null, false, now);
			throw unavailable();
		}
	}

	private Document loadDocument(Path file) throws Exception {
		byte[] bytes = reader.read(file, MAX_BYTES);
		if (bytes == null || bytes.length > MAX_BYTES) throw new IllegalArgumentException();
		if (parsed == null || !Arrays.equals(bytes, parsed.contents())) parsed = parse(bytes);
		return parsed;
	}

	private Path resolveWorldReal(Path world) throws Exception {
		if (!Objects.equals(world, cachedWorldInput) || cachedWorldReal == null) {
			cachedWorldReal = world.toRealPath();
			cachedWorldInput = world;
		}
		return cachedWorldReal;
	}

	private static Area selectArea(Document doc, Path worldReal, String id, String dimension) throws RpcException {
		if (worldReal == null || doc.worldReal() == null || !doc.worldReal().equals(worldReal)) throw unavailable();
		Area area = doc.areas().get(id);
		if (area == null || !area.dimension().equals(dimension)) throw unavailable();
		return area;
	}

	private static RpcException unavailable() {
		return RpcException.unavailable("No enabled, valid server-owned work area for this world and dimension.");
	}

	private void closeWatcherOnly() {
		if (watchService != null) {
			try { watchService.close(); } catch (Exception ignored) {}
			watchService = null;
		}
		if (watchThread != null) {
			watchThread.interrupt();
			watchThread = null;
		}
		watchedDir = null;
	}

	@Override
	public synchronized void close() {
		closed = true;
		closeWatcherOnly();
		if (asyncRefresher != null) {
			asyncRefresher.shutdownNow();
			asyncRefresher = null;
		}
	}

	private static Document parse(byte[] bytes) throws Exception {
		var root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
		if (!root.has("enabled") || !root.get("enabled").getAsBoolean()) throw new IllegalArgumentException();
		var limits = new RpcContext("limits", root);
		int maxBatch = limits.optInt("maxBatch", MAX_EDITS);
		long maxVolume = limits.optLong("maxVolume", MAX_VOLUME);
		if (maxBatch < 1 || maxBatch > MAX_EDITS || maxVolume < 1 || maxVolume > MAX_VOLUME)
			throw new IllegalArgumentException();
		Path world = Path.of(root.get("worldPath").getAsString());
		var entries = root.getAsJsonArray("areas");
		if (!world.isAbsolute() || entries.size() > 32) throw new IllegalArgumentException();
		String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		var areas = new HashMap<String, Area>();
		for (JsonElement entry : entries) {
			var a = entry.getAsJsonObject();
			String id = a.get("id").getAsString(), dimension = a.get("dimension").getAsString();
			if (!ConstructionPolicy.validKey(id) || !RESOURCE_ID.matcher(dimension).matches())
				throw new IllegalArgumentException();
			var lo = new RpcContext("min", a.getAsJsonObject("min"));
			var hi = new RpcContext("max", a.getAsJsonObject("max"));
			var bounds = new ConstructionPolicy.Bounds(lo.getInt("x"), lo.getInt("y"), lo.getInt("z"),
					hi.getInt("x"), hi.getInt("y"), hi.getInt("z"));
			long dx = (long) bounds.maxX() - bounds.minX() + 1;
			long dy = (long) bounds.maxY() - bounds.minY() + 1;
			long dz = (long) bounds.maxZ() - bounds.minZ() + 1;
			if (dx > maxVolume || dy > maxVolume / dx || dz > maxVolume / (dx * dy)) throw new IllegalArgumentException();
			Set<String> allowed = new HashSet<>();
			if (a.has("allowedBlocks")) {
				var blocks = a.getAsJsonArray("allowedBlocks");
				if (blocks.size() > 128) throw new IllegalArgumentException();
				for (JsonElement item : blocks) {
					if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
					String name = item.getAsString();
					if (!RESOURCE_ID.matcher(name).matches() || !allowed.add(name)) throw new IllegalArgumentException();
				}
			}
			if (areas.putIfAbsent(id, new Area(id, dimension, bounds, maxBatch, fingerprint, Set.copyOf(allowed))) != null)
				throw new IllegalArgumentException();
		}
		return new Document(bytes, world, world.toRealPath(), Map.copyOf(areas));
	}
}
