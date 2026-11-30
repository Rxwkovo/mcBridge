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
*///?}

/** Server-thread copy, then immutable-only worker indexing. Reload abandons all old work. */
//? if <1.21.2 {
/*public final class RuntimeRecipeIndex implements AutoCloseable {
	// The reference full pack reaches 17k recipes. This is an estimate, not a JVM heap bound.
	static final long MAX_METADATA_BYTES = 64L * 1024 * 1024;
	private final MinecraftServer server;
	private final RecipeGraphJobs graphJobs = new RecipeGraphJobs();
	private final FactoryPlanJobs plans = FactoryPlanHandlers.enabled() ? new FactoryPlanJobs() : null;
	private final TickBudget directReadBudget = new TickBudget(2, 2_000_000L);
	private final TickBudget feasibilityBudget = new TickBudget(8, 2_000_000L);
	private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
		new ArrayBlockingQueue<>(1), r -> {
		var t = new Thread(r, "bridge-recipe-index"); t.setDaemon(true); return t;
	});
	private long epoch = new java.security.SecureRandom().nextLong() & Long.MAX_VALUE;
	private Object manager;
	private Iterator<RecipeHolder<?>> pending;
	private ArrayList<ProcessRecipe> rows;
	private Future<ProductionGraph> building;
	private ProductionGraph ready;
	private int failures;
	private int totalRecipes;
	private boolean limitReached;
	private long inspectHits, inspectMisses;
	private long estimatedBytes, copyNanos, maxTickNanos, startedNanos, indexNanos;
	private final Map<String,Integer> coverage = new TreeMap<>();
	private String state = "cold";
	public RuntimeRecipeIndex(MinecraftServer server) { this.server = server; }
	public void invalidate() {
		checkThread(); epoch++;
		graphJobs.invalidate();
		if (plans != null) plans.invalidate();
		var evidence = NeoForgeEntrypoint.executionEvidence();
		if (evidence != null) evidence.close();
		var logistics = NeoForgeEntrypoint.logistics();
		if (logistics != null) logistics.close();
		manager = server.getRecipeManager();
		if (building != null) building.cancel(true);
		worker.purge();
		building = null; ready = null; pending = null; rows = null; failures = 0; totalRecipes = 0; state = "cold";
		limitReached = false; inspectHits = inspectMisses = 0;
		estimatedBytes=copyNanos=maxTickNanos=indexNanos=0;startedNanos=System.nanoTime();coverage.clear();
	}
	public void tick() {
		checkThread();
		graphJobs.expire(System.nanoTime());
		if (plans != null) plans.expire(System.nanoTime());
		refreshManager();
		if (state.equals("cold")) {
			var recipes = server.getRecipeManager().getRecipes();
			totalRecipes = recipes.size(); pending = recipes.iterator(); rows = new ArrayList<>(); state = "copying";
		}
		if (pending != null) {
			long start = System.nanoTime(); int count = 0;
			while (count++ < 8 && System.nanoTime() - start < 2_000_000 && pending.hasNext()) {
				if (rows.size() >= 32768) { limitReached = true; pending = null; break; }
				try {
					var row=RuntimeRecipeDecoder.decode(server, pending.next());
					long bytes=estimate(row);
					if(estimatedBytes+bytes>MAX_METADATA_BYTES) {limitReached=true;pending=null;break;}
					rows.add(row);estimatedBytes+=bytes;coverage.merge(row.decoder()+":"+row.status(),1,Integer::sum);
				}
				catch (RuntimeException error) { failures++; }
			}
			long elapsed=System.nanoTime()-start;copyNanos+=elapsed;maxTickNanos=Math.max(maxTickNanos,elapsed);
			if (pending != null && !pending.hasNext()) { pending = null; state = "indexing"; }
			if (pending == null) {
				state = "indexing";
				var copied = List.copyOf(rows); long capturedEpoch = epoch;
				try { building = worker.submit(() -> new ProductionGraph(capturedEpoch, copied)); }
				catch (RejectedExecutionException ex) { state = "worker_busy"; }
			}
		}
		if (building != null && building.isDone()) {
			try { ready = building.get(); state = limitReached ? "truncated" : failures == 0 ? "ready" : "partial"; }
			catch (InterruptedException ex) { Thread.currentThread().interrupt(); state = "error"; }
			catch (ExecutionException | CancellationException ex) { state = "error"; }
			building = null;
			indexNanos=System.nanoTime()-startedNanos;
		}
	}
	public long epoch() { checkThread(); return epoch; }
	void refreshManager() { checkThread(); if (manager != server.getRecipeManager()) invalidate(); }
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
		if (ready != null) {
			var cached = ready.recipe(id.toString());
			if (cached.isPresent()) { inspectHits++; return cached.get(); }
		}
		inspectMisses++;
		var holder = server.getRecipeManager().byKey(id).orElseThrow(() -> RpcException.notFound("Recipe not loaded."));
		int tick = server.getTickCount();
		if (!directReadBudget.mayStart(tick)) throw new RpcException("budget_exhausted", "Direct recipe inspection budget exhausted for this tick.");
		long start = System.nanoTime();
		try { return RuntimeRecipeDecoder.decode(server, holder); }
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
		checkThread(); return requestedEpoch == epoch ? ready : null;
	}
	private void checkThread() { if (!server.isSameThread()) throw new IllegalStateException("server thread required"); }
	@Override public void close() { checkThread(); invalidate(); graphJobs.close(); if (plans != null) plans.close(); worker.shutdownNow(); state = "closed"; }
}
*///?}
