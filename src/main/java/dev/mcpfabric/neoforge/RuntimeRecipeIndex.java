package dev.mcpfabric.neoforge;

import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.ProductionGraph;
import dev.mcpfabric.recipes.RecipeGraphJobs;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.RecipeHolder;
import java.util.*;
import java.util.concurrent.*;

/** Server-thread copy, then immutable-only worker indexing. Reload abandons all old work. */
public final class RuntimeRecipeIndex implements AutoCloseable {
	private final MinecraftServer server;
	private final RecipeGraphJobs graphJobs = new RecipeGraphJobs();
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
	private long estimatedBytes, copyNanos, maxTickNanos, startedNanos, indexNanos;
	private final Map<String,Integer> coverage = new TreeMap<>();
	private String state = "cold";
	public RuntimeRecipeIndex(MinecraftServer server) { this.server = server; }
	public void invalidate() {
		checkThread(); epoch++;
		graphJobs.invalidate();
		manager = server.getRecipeManager();
		if (building != null) building.cancel(true);
		worker.purge();
		building = null; ready = null; pending = null; rows = null; failures = 0; state = "cold";
		estimatedBytes=copyNanos=maxTickNanos=indexNanos=0;startedNanos=System.nanoTime();coverage.clear();
	}
	public void tick() {
		checkThread();
		graphJobs.expire(System.nanoTime());
		if (manager != server.getRecipeManager()) invalidate();
		if (state.equals("cold")) {
			pending = server.getRecipeManager().getRecipes().iterator(); rows = new ArrayList<>(); state = "copying";
		}
		if (pending != null) {
			long start = System.nanoTime(); int count = 0;
			while (count++ < 8 && System.nanoTime() - start < 2_000_000 && pending.hasNext()) {
				if (rows.size() >= 32768) { state = "truncated"; pending = null; break; }
				try {
					var row=RuntimeRecipeDecoder.decode(server, pending.next());
					long bytes=estimate(row);
					if(estimatedBytes+bytes>32L*1024*1024) {state="truncated";pending=null;break;}
					rows.add(row);estimatedBytes+=bytes;coverage.merge(row.decoder()+":"+row.status(),1,Integer::sum);
				}
				catch (RuntimeException error) { failures++; }
			}
			long elapsed=System.nanoTime()-start;copyNanos+=elapsed;maxTickNanos=Math.max(maxTickNanos,elapsed);
			if (pending != null && !pending.hasNext()) { pending = null; state = "indexing"; }
			if (pending == null) {
				var copied = List.copyOf(rows); long capturedEpoch = epoch;
				try { building = worker.submit(() -> new ProductionGraph(capturedEpoch, copied)); }
				catch (RejectedExecutionException ex) { state = "worker_busy"; }
			}
		}
		if (building != null && building.isDone()) {
			try { ready = building.get(); if (!state.equals("truncated")) state = failures == 0 ? "ready" : "partial"; }
			catch (InterruptedException ex) { Thread.currentThread().interrupt(); state = "error"; }
			catch (ExecutionException | CancellationException ex) { state = "error"; }
			building = null;
			indexNanos=System.nanoTime()-startedNanos;
		}
	}
	public long epoch() { checkThread(); return epoch; }
	public RecipeGraphJobs jobs() {checkThread();return graphJobs;}
	public String state() { checkThread(); return state; }
	public int decoded() { checkThread(); return rows == null ? 0 : rows.size(); }
	public int failures() { checkThread(); return failures; }
	public Map<String,Integer> coverage() {checkThread();return Map.copyOf(coverage);}
	public Map<String,Long> metrics() {checkThread();return Map.of("estimated_metadata_bytes",estimatedBytes,"copy_nanos",copyNanos,"max_copy_tick_nanos",maxTickNanos,"elapsed_build_nanos",indexNanos);}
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
	@Override public void close() { checkThread(); invalidate(); graphJobs.close(); worker.shutdownNow(); state = "closed"; }
}
