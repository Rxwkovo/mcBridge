package dev.mcpfabric.recipes;

import com.google.gson.*;
import dev.mcpfabric.compatibility.ProbeTasks;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Owner-bound jobs over immutable recipe data. Registry operations stay on the calling server thread. */
public final class RecipeGraphJobs implements AutoCloseable {
	private static final long RESERVATION=4L*1024*1024;
	private final ProbeTasks<Job> jobs=new ProbeTasks<>(4,2,60_000_000_000L,4*RESERVATION);
	private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(3),r->{var t=new Thread(r,"bridge-recipe-graph");t.setDaemon(true);return t;});
	private static final Gson JSON=new Gson();
	private record Captured(JsonObject data, int[] edgeBytes) {}
	private static final class Job implements AutoCloseable {
		final long epoch;final BooleanSupplier authorized;volatile String state="pending";volatile Captured captured;volatile boolean cancelled;Future<?> future;
		Job(long epoch,BooleanSupplier authorized){this.epoch=epoch;this.authorized=authorized;}
		@Override public void close(){cancelled=true;if(future!=null)future.cancel(true);captured=null;state="cancelled";}
	}
	public String start(String owner,long epoch,ProductionGraph graph,String target,int depth,int limit,long amount,
			Map<String,String> routes,Map<String,String> alternatives,long now,BooleanSupplier authorized) {
		return start(owner,epoch,graph,target,depth,limit,0,amount,routes,alternatives,now,authorized);
	}
	public String start(String owner,long epoch,ProductionGraph graph,String target,int depth,int limit,int producerOffset,long amount,
			Map<String,String> routes,Map<String,String> alternatives,long now,BooleanSupplier authorized) {
		var job=new Job(epoch,authorized);var handle=jobs.create(owner,job,RESERVATION,now,authorized);if(handle.isEmpty())return null;
		try {job.future=worker.submit(()->{
			try {
				long start=System.nanoTime();var result=graph.query(target,depth,limit,producerOffset,()->job.cancelled||Thread.currentThread().isInterrupted()||System.nanoTime()-start>3_000_000_000L);
				if(job.cancelled)return;
				var data=new JsonObject();var body=JSON.toJsonTree(result).getAsJsonObject();body.addProperty("epoch",Long.toString(epoch));data.add("graph",body);
				data.add("materials",JSON.toJsonTree(MaterialPlanner.plan(graph,target,amount,routes,alternatives)));data.addProperty("compute_nanos",System.nanoTime()-start);
				data.add("probability_analysis",JSON.toJsonTree(graph.find(target).stream().limit(32).map(r->ProbabilityAnalysis.analyze(r,target,amount)).toList()));
				var edges=body.getAsJsonArray("routes");
				int[] bytes=new int[edges.size()];
				for(int i=0;i<bytes.length;i++)bytes[i]=edges.get(i).toString().getBytes(StandardCharsets.UTF_8).length;
				if(data.toString().getBytes(StandardCharsets.UTF_8).length>RESERVATION){job.state="result_budget_exceeded";return;}
				if(!job.cancelled){job.captured=new Captured(data,bytes);job.state="complete";}
			}catch(RuntimeException error){if(!job.cancelled)job.state="error";}
		});}catch(RejectedExecutionException error){jobs.cancel(owner,handle.get());worker.purge();return null;}
		return handle.get();
	}
	public JsonObject page(String owner,String id,long epoch,int offset,int limit,long now,BooleanSupplier authorized) {
		if(offset<0||limit<1||limit>50)throw new IllegalArgumentException("page budget");
		var found=jobs.get(owner,id,now,authorized);var response=new JsonObject();
		if(found.isEmpty()){response.addProperty("status","unavailable_or_expired");return response;}
		var job=found.get();if(job.epoch!=epoch){jobs.cancel(owner,id);response.addProperty("status","stale_epoch");return response;}
		response.addProperty("status",job.state);response.addProperty("epoch",Long.toString(epoch));
		var capture=job.captured;if(capture==null)return response;
		var data=capture.data();
		var graph=data.getAsJsonObject("graph");var all=graph.getAsJsonArray("routes");
		if(offset>all.size())throw new IllegalArgumentException("page offset");
		var page=new JsonArray();
		int next=offset, size=0;
		while(next<all.size()&&next-offset<limit) {
			var edge=all.get(next);
			int bytes=capture.edgeBytes()[next];
			if(next>offset&&size+bytes>256*1024)break;
			size+=bytes;page.add(edge.deepCopy());next++;
		}
		response.add("routes",page);response.addProperty("offset",offset);response.addProperty("total",all.size());
		if(next<all.size())response.addProperty("nextOffset",next);
		response.add("missing",graph.get("missing").deepCopy());response.add("cycles",graph.get("cycles").deepCopy());response.add("truncated",graph.get("truncated"));
		for(String key : new String[]{"stronglyConnected","frontier","omittedFrontier","traversalStatus"}) response.add(key,graph.get(key).deepCopy());
		response.add("probability_analysis",data.get("probability_analysis").deepCopy());response.add("materials",data.get("materials").deepCopy());response.add("compute_nanos",data.get("compute_nanos"));return response;
	}
	public boolean cancel(String owner,String id){boolean result=jobs.cancel(owner,id);worker.purge();return result;}
	public void expire(long now){jobs.expire(now);jobs.closeWhere(job->!job.authorized.getAsBoolean());worker.purge();}
	public void invalidate(){jobs.close();worker.purge();}
	@Override public void close(){invalidate();worker.shutdownNow();}
}
