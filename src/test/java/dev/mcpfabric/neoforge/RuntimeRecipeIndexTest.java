package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.recipes.ProcessRecipe;
import dev.mcpfabric.recipes.ProductionGraph;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeRecipeIndexTest {
	private static ProcessRecipe recipe(String id, String input, String output) {
		return new ProcessRecipe(id, "test:type", "test:serializer", "test", "exact",
			List.of(new ProcessRecipe.Input(List.of(input), 1, "ingredient")),
			List.of(new ProcessRecipe.Output(output, 1, 1.0)), List.of());
	}

	private static final class FakeSource implements RuntimeRecipeIndex.Source {
		String world = "world-a";
		Object manager = new Object();
		List<ProcessRecipe> recipes = List.of();
		boolean sameThread = true;
		int tickCount;
		@Override public boolean isSameThread() { return sameThread; }
		@Override public String worldId() { return world; }
		@Override public Object managerKey() { return manager; }
		@Override public RuntimeRecipeIndex.OpenedRecipes openRecipes() {
			var copy = List.copyOf(recipes);
			Iterator<Supplier<ProcessRecipe>> it = copy.stream().<Supplier<ProcessRecipe>>map(r -> () -> r).iterator();
			return new RuntimeRecipeIndex.OpenedRecipes(copy.size(), it);
		}
		@Override public ProcessRecipe inspectDirect(String id) throws RpcException {
			throw RpcException.notFound("not loaded");
		}
		@Override public int tickCount() { return tickCount; }
		@Override public void onInvalidate() {}
	}

	private static final class DeterministicWorker extends AbstractExecutorService {
		final List<ActiveTask<?>> active = new ArrayList<>();
		boolean busy;
		boolean rejectWhileBusy;
		ProductionGraph overrideResult;
		int submissions;

		private final class ActiveTask<T> extends CompletableFuture<T> implements java.util.concurrent.RunnableFuture<T> {
			private final Callable<T> callable;
			private boolean running;
			ActiveTask(Callable<T> callable) { this.callable = callable; }
			@Override public void run() {
				try { complete(callable.call()); }
				catch (Throwable t) { completeExceptionally(t); }
			}
			@Override public boolean cancel(boolean mayInterruptIfRunning) {
				if (running) return false; // Mimics non-interruptible CPU work already executing on worker thread.
				return super.cancel(mayInterruptIfRunning);
			}
		}

		@Override public void execute(Runnable command) {
			if (busy && rejectWhileBusy) throw new RejectedExecutionException("busy");
			submissions++;
			ActiveTask<?> task = (ActiveTask<?>) command;
			if (busy) {
				task.running = true;
				active.add(task);
			} else {
				task.run();
			}
		}
		void finishBusy() {
			busy = false;
			while (!active.isEmpty()) {
				ActiveTask<?> task = active.removeFirst();
				task.running = false;
				task.run();
			}
		}
		@Override protected <T> java.util.concurrent.RunnableFuture<T> newTaskFor(Callable<T> callable) {
			if (overrideResult != null) {
				@SuppressWarnings("unchecked")
				Callable<T> rigged = () -> (T) overrideResult;
				return new ActiveTask<>(rigged);
			}
			return new ActiveTask<>(callable);
		}
		@Override public void shutdown() {}
		@Override public List<Runnable> shutdownNow() { return List.of(); }
		@Override public boolean isShutdown() { return false; }
		@Override public boolean isTerminated() { return false; }
		@Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
	}

	@Test void retriesPendingGenerationWhenOverlappingBusyWorkExits() {
		var source = new FakeSource();
		source.recipes = List.of(recipe("r1", "item:iron", "item:plate"));
		var worker = new DeterministicWorker();
		worker.busy = true;
		worker.rejectWhileBusy = false;
		try (var index = new RuntimeRecipeIndex(source, worker, false)) {
			// Generation 1 copies and submits; task stays pending in worker because busy=true.
			index.tick();
			long epoch1 = index.epoch();
			assertEquals("indexing", index.state());
			assertEquals(1, worker.submissions);
			assertNull(index.current(epoch1));

			// Invalidate into Generation 2 while Generation 1 work has not exited yet.
			source.manager = new Object();
			source.recipes = List.of(recipe("r2", "item:copper", "item:wire"));
			index.tick();
			long epoch2 = index.epoch();
			assertNotEquals(epoch1, epoch2);
			assertEquals("worker_busy", index.state());
			assertEquals(1, worker.submissions);

			// Additional ticks while busy must remain worker_busy and not drop pending generation.
			index.tick();
			assertEquals("worker_busy", index.state());
			assertNull(index.current(epoch2));

			// Busy work exits; next tick retries pending Generation 2 and binds it cleanly.
			worker.finishBusy();
			index.tick();
			assertEquals("ready", index.state());
			assertEquals(2, worker.submissions);
			ProductionGraph graph = index.current(epoch2);
			assertNotNull(graph);
			assertEquals("world-a", graph.world());
			assertEquals(epoch2, graph.epoch());
			assertEquals(List.of(), graph.find("item:plate"));
			assertEquals(1, graph.find("item:wire").size());
			assertNull(index.current(epoch1));
		}
	}

	@Test void retriesAfterRejectedExecutionExceptionUntilWorkerAccepts() {
		var source = new FakeSource();
		source.recipes = List.of(recipe("r1", "item:coal", "item:coke"));
		var worker = new DeterministicWorker();
		worker.busy = true;
		worker.rejectWhileBusy = true;
		try (var index = new RuntimeRecipeIndex(source, worker, false)) {
			index.tick();
			long epoch1 = index.epoch();
			assertEquals("worker_busy", index.state());
			assertEquals(0, worker.submissions);

			// Still busy on tick 2: stays worker_busy without losing pending recipes.
			index.tick();
			assertEquals("worker_busy", index.state());
			assertEquals(0, worker.submissions);

			// Busy work finishes; tick 3 retries submission and completes ProductionGraph.
			worker.busy = false;
			index.tick();
			assertEquals("ready", index.state());
			assertEquals(1, worker.submissions);
			ProductionGraph graph = index.current(epoch1);
			assertNotNull(graph);
			assertEquals(1, graph.find("item:coke").size());
		}
	}

	@Test void discardsStaleOrWrongWorldGraphAndDropsSupersededPendingBuild() {
		var source = new FakeSource();
		source.recipes = List.of(recipe("r1", "item:sand", "item:glass"));
		var worker = new DeterministicWorker();
		try (var index = new RuntimeRecipeIndex(source, worker, false)) {
			// Inject a graph bound to a wrong world; RuntimeRecipeIndex must reject it.
			worker.overrideResult = new ProductionGraph("world-other", 1L, source.recipes);
			index.tick();
			long epochWrongWorld = index.epoch();
			assertEquals("error", index.state());
			assertNull(index.current(epochWrongWorld));

			// Inject a graph bound to current world but wrong generation epoch.
			source.manager = new Object();
			worker.overrideResult = new ProductionGraph("world-a", 1L, source.recipes);
			index.tick();
			long epochWrongGen = index.epoch();
			assertNotEquals(1L, epochWrongGen);
			assertEquals("error", index.state());
			assertNull(index.current(epochWrongGen));

			// Now switch world while pendingBuild is waiting in worker_busy; old pending build must not run.
			worker.overrideResult = null;
			worker.busy = true;
			worker.rejectWhileBusy = true;
			source.world = "world-b";
			source.recipes = List.of(recipe("old", "item:old", "item:old_out"));
			index.tick();
			long oldEpoch = index.epoch();
			assertEquals("worker_busy", index.state());

			// World switches to world-c before worker frees up.
			source.world = "world-c";
			source.recipes = List.of(recipe("new", "item:new", "item:new_out"));
			index.tick();
			long newEpoch = index.epoch();
			assertNotEquals(oldEpoch, newEpoch);
			assertEquals("worker_busy", index.state());

			worker.busy = false;
			index.tick();
			assertEquals("ready", index.state());
			ProductionGraph graph = index.current(newEpoch);
			assertNotNull(graph);
			assertEquals("world-c", graph.world());
			assertEquals(newEpoch, graph.epoch());
			assertEquals(List.of(), graph.find("item:old_out"));
			assertEquals(1, graph.find("item:new_out").size());
			assertNull(index.current(oldEpoch));
		}
	}
}
*///?}