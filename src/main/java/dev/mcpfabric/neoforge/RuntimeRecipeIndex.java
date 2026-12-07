package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.FactoryPlanJobs;
import dev.mcpfabric.recipes.ProductionGraph;
import dev.mcpfabric.recipes.RecipeGraphJobs;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.compatibility.TickBudget;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.RecipeHolder;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
*///?}

/** Server-thread copy, then immutable-only worker indexing. Reload abandons all old work. */
//? if <1.21.2 {
/*public final class RuntimeRecipeIndex implements AutoCloseable {
	// The reference full pack reaches 17k recipes. This is an estimate, not a JVM heap bound.
	static final long MAX_METADATA_BYTES = 64L * 1024 * 1024;
	record OpenedRecipes(int total, Iterator<Supplier<ProcessRecipe>> iterator) {}
	interface Source {
		boolean isSameThread();
		String worldId();
		Object managerKey();
		OpenedRecipes openRecipes();
		ProcessRecipe inspectDirect(String id) throws RpcException;
		int tickCount();
		void onInvalidate();
	}
	private record PendingBuild(String world, long epoch, List<ProcessRecipe> rows, boolean limitReached, int failures) {}
	private final Source source;
	private final RecipeGraphJobs graphJobs = new RecipeGraphJobs();
	private final FactoryPlanJobs plans = FactoryPlanHandlers.enabled() ? new FactoryPlanJobs() : null;
	private final TickBudget directReadBudget = new TickBudget(2, 2_000_000L);
	private final TickBudget feasibilityBudget = new TickBudget(8, 2_000_000L);
	private final ExecutorService worker;
	private final boolean ownsWorker;
	private long epoch = new java.security.SecureRandom().nextLong() & Long.MAX_VALUE;
	private String worldId;
	private Object manager;
	private Iterator<Supplier<ProcessRecipe>> pending;
	private ArrayList<ProcessRecipe> rows;
	private PendingBuild pendingBuild;
	private PendingBuild buildingSpec;
	private Future<ProductionGraph> building;
	private Future<ProductionGraph> retiring;
	private ProductionGraph ready;
	private int failures;
	private int totalRecipes;
	private boolean limitReached;
	private long inspectHits, inspectMisses;
	private long estimatedBytes, copyNanos, maxTickNanos, startedNanos, indexNanos;
	private final Map<String,Integer> coverage = new TreeMap<>();
	private String state = "cold";
	public RuntimeRecipeIndex(MinecraftServer server) {
		this(new ServerSource(server), defaultWorker(), true);
	}
	RuntimeRecipeIndex(Source source, ExecutorService worker, boolean ownsWorker) {
		this.source = Objects.requireNonNull(source, "source");
		this.worker = Objects.requireNonNull(worker, "worker");
		this.ownsWorker = ownsWorker;
	}
	private static ThreadPoolExecutor defaultWorker() {
		return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
			new ArrayBlockingQueue<>(1), r -> {
			var t = new Thread(r, "bridge-recipe-index"); t.setDaemon(true); return t;
		});
	}
	public void invalidate() {
		checkThread(); epoch++;
		graphJobs.invalidate();
		if (plans != null) plans.invalidate();
		source.onInvalidate();
		worldId = source.worldId();
		manager = source.managerKey();
		if (building != null) {
			building.cancel(true);
			if (!building.isDone()) retiring = building;
		}
		if (worker instanceof ThreadPoolExecutor pool) pool.purge();
		building = null; buildingSpec = null; pendingBuild = null;
		ready = null; pending = null; rows = null; failures = 0; totalRecipes = 0; state = "cold";
		limitReached = false; inspectHits = inspectMisses = 0;
		estimatedBytes=copyNanos=maxTickNanos=indexNanos=0;startedNanos=System.nanoTime();coverage.clear();
	}
	public void tick() {
		checkThread();
		if ("closed".equals(state)) return;
		graphJobs.expire(System.nanoTime());
		if (plans != null) plans.expire(System.nanoTime());
		refreshManager();
		if (state.equals("cold")) {
			var opened = source.openRecipes();
			totalRecipes = opened.total(); pending = opened.iterator(); rows = new ArrayList<>(); state = "copying";
		}
		if (pending != null) {
			long start = System.nanoTime(); int count = 0;
			while (count++ < 8 && System.nanoTime() - start < 2_000_000 && pending.hasNext()) {
				if (rows.size() >= 32768) { limitReached = true; pending = null; break; }
				try {
					var row = pending.next().get();
					long bytes=estimate(row);
					if(estimatedBytes+bytes>MAX_METADATA_BYTES) {limitReached=true;pending=null;break;}
					rows.add(row);estimatedBytes+=bytes;coverage.merge(row.decoder()+":"+row.status(),1,Integer::sum);
				}
				catch (RuntimeException error) { failures++; }
			}
			long elapsed=System.nanoTime()-start;copyNanos+=elapsed;maxTickNanos=Math.max(maxTickNanos,elapsed);
			if (pending != null && !pending.hasNext()) pending = null;
			if (pending == null) {
				pendingBuild = new PendingBuild(worldId, epoch, List.copyOf(rows), limitReached, failures);
			}
		}
		if (retiring != null && retiring.isDone()) retiring = null;
		if (pendingBuild != null && building == null) submitPendingBuild();
		if (building != null && building.isDone()) collectBuildResult();
	}
	private void submitPendingBuild() {
		PendingBuild spec = pendingBuild;
		if (spec == null) return;
		if (spec.epoch() != epoch || !Objects.equals(spec.world(), worldId)) {
			pendingBuild = null;
			return;
		}
		if (retiring != null && !retiring.isDone()) {
			state = "worker_busy";
			return;
		}
		retiring = null;
		state = "indexing";
		try {
			building = worker.submit(() -> new ProductionGraph(spec.world(), spec.epoch(), spec.rows()));
			buildingSpec = spec;
			pendingBuild = null;
		} catch (RejectedExecutionException ex) {
			state = "worker_busy";
		}
	}
	private void collectBuildResult() {
		Future<ProductionGraph> future = building;
		PendingBuild spec = buildingSpec;
		building = null;
		buildingSpec = null;
		try {
			ProductionGraph result = future.get();
			if (spec != null && spec.epoch() == epoch && Objects.equals(spec.world(), worldId)
					&& result != null && result.epoch() == epoch && Objects.equals(result.world(), worldId)) {
				ready = result;
				state = spec.limitReached() ? "truncated" : spec.failures() == 0 ? "ready" : "partial";
				indexNanos = System.nanoTime() - startedNanos;
			} else {
				ready = null;
				state = "error";
			}
		} catch (InterruptedException ex) { Thread.currentThread().interrupt(); state = "error"; }
		catch (ExecutionException | CancellationException ex) { state = "error"; }
	}
	public long epoch() { checkThread(); return epoch; }
	void refreshManager() {
		checkThread();
		if (!Objects.equals(worldId, source.worldId()) || manager != source.managerKey()) invalidate();
	}
	public RecipeGraphJobs jobs() {checkThread();return graphJobs;}
	FactoryPlanJobs plans() {checkThread();return plans;}
	TickBudget feasibilityBudget() {checkThread();return feasibilityBudget;}
	public String state() { checkThread(); return state; }
	public int decoded() { checkThread(); return rows == null ? 0 : rows.size(); }
	public int totalRecipes() { checkThread(); return totalRecipes; }
	public int failures() { checkThread(); return failures; }
	public Map<String,Integer> coverage() {checkThread();return Map.copyOf(coverage);}
	public Map<String,Long> metrics() {checkThread();return Map.of("estimated_metadata_bytes",estimatedBytes,"max_estimated_metadata_bytes",MAX_METADATA_BYTES,"copy_nanos",copyNanos,"max_copy_tick_nanos",maxTickNanos,"elapsed_build_nanos",indexNanos,"inspect_cache_hits",inspectHits,"inspect_cache_misses",inspectMisses);}
	ProcessRecipe inspect(ResourceLocation id) throws RpcException {
		checkThread();
		if (ready != null && ready.epoch() == epoch && Objects.equals(ready.world(), worldId)) {
			var cached = ready.recipe(id.toString());
			if (cached.isPresent()) { inspectHits++; return cached.get(); }
		}
		inspectMisses++;
		int tick = source.tickCount();
		if (!directReadBudget.mayStart(tick)) throw new RpcException("budget_exhausted", "Direct recipe inspection budget exhausted for this tick.");
		long start = System.nanoTime();
		try { return source.inspectDirect(id.toString()); }
		finally { directReadBudget.record(tick, 1, System.nanoTime() - start); }
	}
	private static long estimate(ProcessRecipe r) {
		long bytes=1024+r.id().length()*2L;
		for(var input:r.inputs()){bytes+=128;for(var alt:input.alternatives())bytes+=64+alt.length()*2L;}
		bytes+=r.outputs().size()*256L;
		for(var step:r.steps())bytes+=estimate(step);
		return bytes;
	}
	public ProductionGraph current(long requestedEpoch) {
		checkThread();
		if (requestedEpoch != epoch || ready == null) return null;
		if (ready.epoch() != epoch || !Objects.equals(ready.world(), worldId)) return null;
		return ready;
	}
	private void checkThread() { if (!source.isSameThread()) throw new IllegalStateException("server thread required"); }
	@Override public void close() {
		checkThread();
		invalidate();
		graphJobs.close();
		if (plans != null) plans.close();
		if (ownsWorker) worker.shutdownNow();
		state = "closed";
	}
	private static final class ServerSource implements Source {
		private final MinecraftServer server;
		ServerSource(MinecraftServer server) { this.server = server; }
		@Override public boolean isSameThread() { return server.isSameThread(); }
		@Override public String worldId() {
			return server.getWorldData().getLevelName() + "@" + Integer.toHexString(System.identityHashCode(server));
		}
		@Override public Object managerKey() { return server.getRecipeManager(); }
		@Override public OpenedRecipes openRecipes() {
			var recipes = server.getRecipeManager().getRecipes();
			var it = recipes.iterator();
			return new OpenedRecipes(recipes.size(), new Iterator<>() {
				@Override public boolean hasNext() { return it.hasNext(); }
				@Override public Supplier<ProcessRecipe> next() {
					RecipeHolder<?> holder = it.next();
					return () -> RuntimeRecipeDecoder.decode(server, holder);
				}
			});
		}
		@Override public ProcessRecipe inspectDirect(String id) throws RpcException {
			var holder = server.getRecipeManager().byKey(ResourceLocation.parse(id)).orElseThrow(() -> RpcException.notFound("Recipe not loaded."));
			return RuntimeRecipeDecoder.decode(server, holder);
		}
		@Override public int tickCount() { return server.getTickCount(); }
		@Override public void onInvalidate() {
			var evidence = NeoForgeEntrypoint.executionEvidence();
			if (evidence != null) evidence.close();
			var logistics = NeoForgeEntrypoint.logistics();
			if (logistics != null) logistics.close();
		}
	}
}
*///?}
