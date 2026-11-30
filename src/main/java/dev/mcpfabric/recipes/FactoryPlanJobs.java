package dev.mcpfabric.recipes;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcpfabric.compatibility.ProbeTasks;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** One worker consuming immutable metadata. Access and task lifetimes are server-thread confined. */
public final class FactoryPlanJobs implements AutoCloseable {
	private static final int RESPONSE_BYTES = 512 * 1024;
	private static final long RESERVATION = 2L * 1024 * 1024;
	private static final long COMPUTE_NANOS = 2_000_000_000L;
	private static final long TTL = 120_000_000_000L;
	private static final Gson JSON = new Gson();
	private static final class ResultTooLarge extends RuntimeException {}
	private static final class BoundedResult extends Writer {
		final StringBuilder text = new StringBuilder();
		@Override public void write(char[] chars, int offset, int length) {
			if (length > RESPONSE_BYTES - text.length()) throw new ResultTooLarge();
			text.append(chars, offset, length);
		}
		@Override public void flush() {}
		@Override public void close() {}
	}
	private final ProbeTasks<Job> jobs = new ProbeTasks<>(4, 2, TTL, 4 * RESERVATION);
	private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
		new ArrayBlockingQueue<>(3), task -> {
			var thread = new Thread(task, "bridge-factory-plan");
			thread.setDaemon(true);
			return thread;
		});

	private record Result(String status, JsonObject plan, long nanos, long cpuNanos, int bytes) {}
	private static final class Job implements AutoCloseable {
		final BooleanSupplier authorized;
		volatile Result result;
		volatile boolean cancelled;
		Future<?> future;
		Job(BooleanSupplier authorized) { this.authorized = authorized; }
		@Override public void close() {
			cancelled = true;
			if (future != null) future.cancel(true);
			result = null;
		}
	}

	public String start(String owner, String epoch, String indexStatus, ProductionGraph graph,
			FactoryPlanner.Request request, long now, BooleanSupplier authorized) {
		var job = new Job(authorized);
		var handle = jobs.create(owner, job, RESERVATION, now, authorized);
		if (handle.isEmpty()) return null;
		try {
			job.future = worker.submit(() -> {
				long start = System.nanoTime();
				var bean = ManagementFactory.getThreadMXBean();
				long cpu = bean.getCurrentThreadCpuTime();
				try {
					var plan = FactoryPlanner.plan(graph, epoch, indexStatus, request, () -> job.cancelled
						|| Thread.currentThread().isInterrupted() || System.nanoTime() - start >= COMPUTE_NANOS);
					if (job.cancelled) return;
					var sink = new BoundedResult();
					JSON.toJson(plan, FactoryPlanner.Plan.class, sink);
					String serialized = sink.text.toString();
					int bytes = serialized.getBytes(StandardCharsets.UTF_8).length;
					if (bytes > RESPONSE_BYTES - 32) throw new ResultTooLarge();
					var body = JsonParser.parseString(serialized).getAsJsonObject();
					body.getAsJsonObject("dependencyGraph").addProperty("epoch", epoch);
					long elapsed = System.nanoTime() - start;
					long used = cpu >= 0 ? bean.getCurrentThreadCpuTime() - cpu : -1;
					if (!job.cancelled) job.result = new Result("complete", body, elapsed, used, bytes);
				} catch (ResultTooLarge ex) {
					if (!job.cancelled) job.result = new Result("result_budget_exceeded", null, System.nanoTime() - start, -1, 0);
				} catch (IllegalArgumentException ex) {
					if (!job.cancelled) job.result = new Result("invalid_route_selection", null, System.nanoTime() - start, -1, 0);
				} catch (RuntimeException ex) {
					if (!job.cancelled) job.result = new Result("error", null, System.nanoTime() - start, -1, 0);
				}
			});
		} catch (RejectedExecutionException ex) {
			cancel(owner, handle.get());
			return null;
		}
		return handle.get();
	}

	public JsonObject read(String owner, String id, long now, BooleanSupplier authorized) {
		var response = new JsonObject();
		var job = jobs.get(owner, id, now, authorized);
		if (job.isEmpty()) response.addProperty("status", "unavailable_or_expired");
		else {
			var result = job.get().result;
			if (result == null) response.addProperty("status", "pending");
			else {
				response.addProperty("status", result.status);
				if (result.plan != null) response.add("plan", result.plan);
				response.addProperty("computeNanos", result.nanos);
				if (result.cpuNanos >= 0) response.addProperty("computeCpuNanos", result.cpuNanos);
				response.addProperty("serializedPlanBytes", result.bytes);
			}
		}
		return response;
	}

	public boolean cancel(String owner, String id) {
		boolean cancelled = jobs.cancel(owner, id);
		worker.purge();
		return cancelled;
	}
	public void expire(long now) {
		jobs.expire(now);
		jobs.closeWhere(job -> !job.authorized.getAsBoolean());
		worker.purge();
	}
	public void invalidate() { jobs.close(); worker.purge(); }
	@Override public void close() { invalidate(); worker.shutdownNow(); }
}
