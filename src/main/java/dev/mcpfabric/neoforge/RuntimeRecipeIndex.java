package dev.mcpfabric.neoforge;

import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.ProductionGraph;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.RecipeHolder;
import java.util.*;
import java.util.concurrent.*;

/** Server-thread copy, then immutable-only worker indexing. Reload abandons all old work. */
public final class RuntimeRecipeIndex implements AutoCloseable {
	private final MinecraftServer server;
	private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
		new ArrayBlockingQueue<>(1), r -> {
		var t = new Thread(r, "bridge-recipe-index"); t.setDaemon(true); return t;
	});
	private long epoch;
	private Iterator<RecipeHolder<?>> pending;
	private ArrayList<ProcessRecipe> rows;
	private Future<ProductionGraph> building;
	private ProductionGraph ready;
	private int failures;
	private String state = "cold";
	public RuntimeRecipeIndex(MinecraftServer server) { this.server = server; }
	public void invalidate() {
		checkThread(); epoch++;
		if (building != null) building.cancel(true);
		worker.purge();
		building = null; ready = null; pending = null; rows = null; failures = 0; state = "cold";
	}
	public void tick() {
		checkThread();
		if (state.equals("cold")) {
			pending = server.getRecipeManager().getRecipes().iterator(); rows = new ArrayList<>(); state = "copying";
		}
		if (pending != null) {
			long start = System.nanoTime(); int count = 0;
			while (count++ < 8 && System.nanoTime() - start < 2_000_000 && pending.hasNext()) {
				if (rows.size() >= 32768) { state = "truncated"; pending = null; break; }
				try { rows.add(RuntimeRecipeDecoder.decode(server, pending.next())); }
				catch (RuntimeException error) { failures++; }
			}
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
		}
	}
	public long epoch() { checkThread(); return epoch; }
	public String state() { checkThread(); return state; }
	public int decoded() { checkThread(); return rows == null ? 0 : rows.size(); }
	public int failures() { checkThread(); return failures; }
	public ProductionGraph current(long requestedEpoch) {
		checkThread(); return requestedEpoch == epoch ? ready : null;
	}
	private void checkThread() { if (!server.isSameThread()) throw new IllegalStateException("server thread required"); }
	@Override public void close() { checkThread(); invalidate(); worker.shutdownNow(); state = "closed"; }
}
