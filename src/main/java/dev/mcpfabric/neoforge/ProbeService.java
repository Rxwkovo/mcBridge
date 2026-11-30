package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonObject;
import dev.mcpfabric.compatibility.CallerSessions;
import dev.mcpfabric.compatibility.ProbeTasks;
import dev.mcpfabric.compatibility.TickBudget;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.HashMap;
import java.nio.charset.StandardCharsets;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
*///?}

/** Internal, server-thread-confined coordinator. No public RPC is registered for this class. */
//? if <1.21.2 {
/*final class ProbeService implements AutoCloseable {
    record StartResult(String id,String failure) {
        static StartResult success(String id){return new StartResult(id,null);}
        static StartResult failure(String reason){return new StartResult(null,reason);}
    }
    private final MinecraftServer server;
    private static final long JOB_RESERVATION=131_072, SNAPSHOT_RESERVATION=65_536;
    private final ProbeTasks<ProbeJob> tasks = new ProbeTasks<>(64,4,30_000_000_000L,8_388_608);
    private final ProbeTasks<ProbeSnapshot> snapshots = new ProbeTasks<>(32,2,30_000_000_000L,2_097_152);
    private final CallerSessions sessions = new CallerSessions(64,30_000_000_000L,owner->{tasks.closeOwner(owner);snapshots.closeOwner(owner);});
    private final TickBudget budget = new TickBudget(32,2_000_000L);
    private final TickBudget creationBudget = new TickBudget(128,2_000_000L);
    private final ProbeGate gate = new ProbeGate(loadPolicy(),false,
            mod -> net.neoforged.fml.ModList.get().getModContainerById(mod).map(m -> m.getModInfo().getVersion().toString()).orElse("unknown"), System::nanoTime,1024);
    private static dev.mcpfabric.compatibility.ProviderPolicy loadPolicy() {
        var rules=new HashMap<dev.mcpfabric.compatibility.ProviderPolicy.Key,dev.mcpfabric.compatibility.ProviderPolicy.Decision>();
        try {
            var configured=dev.mcpfabric.McpFabric.config().capabilityProbeRules;
            if(configured==null || configured.size()>1024)throw new IllegalArgumentException();
            for(var r:configured) {
                var key=new dev.mcpfabric.compatibility.ProviderPolicy.Key(r.modId,r.version,r.blockId,r.capability);
                var decision=dev.mcpfabric.compatibility.ProviderPolicy.Decision.valueOf(r.decision);
                if(decision==dev.mcpfabric.compatibility.ProviderPolicy.Decision.BATCH || rules.putIfAbsent(key,decision)!=null)throw new IllegalArgumentException();
            }
            return new dev.mcpfabric.compatibility.ProviderPolicy(rules);
        } catch(RuntimeException invalid) {
            dev.mcpfabric.McpFabric.LOGGER.error("Invalid experimental capability probe policy; all probes disabled.");
            return new dev.mcpfabric.compatibility.ProviderPolicy(java.util.Map.of(),dev.mcpfabric.compatibility.ProviderPolicy.Decision.DISABLED);
        }
    }
    ProbeService(MinecraftServer server) { this.server=server; }
    private void thread() { if(!server.isSameThread())throw new IllegalStateException("server thread required"); }
    StartResult open(String authenticatedCredentialId, boolean currentlyAuthorized, long now) {
        thread();long tick=server.getTickCount();if(!creationBudget.mayStart(tick))return StartResult.failure("budget_exhausted");long started=System.nanoTime();
        try{if(!currentlyAuthorized || !dev.mcpfabric.McpFabric.readCredentialIsActive(authenticatedCredentialId))return StartResult.failure("unauthorized");
            return sessions.issue(authenticatedCredentialId,now).map(StartResult::success).orElseGet(()->StartResult.failure("quota_exceeded"));}
        finally{creationBudget.record(tick,1,Math.max(0,System.nanoTime()-started));}
    }
    StartResult create(String session, String credential, ServerLevel world, BlockPos pos, long now, BooleanSupplier authorized) {
        thread();long tick=server.getTickCount();if(!creationBudget.mayStart(tick))return StartResult.failure("budget_exhausted");long started=System.nanoTime();
        try { var owner=sessions.owner(session,credential,now);
        if(owner.isEmpty() || !dev.mcpfabric.McpFabric.readCredentialIsActive(credential) || !authorized.getAsBoolean())return StartResult.failure("unauthorized");
        if(world.getServer()!=server || server.getLevel(world.dimension())!=world)return StartResult.failure("world_unavailable");
        if(!world.hasChunkAt(pos))return StartResult.failure("chunk_unloaded");
        if(!tasks.canCreate(owner.get(),JOB_RESERVATION,now,authorized))return StartResult.failure(dev.mcpfabric.McpFabric.readCredentialIsActive(credential) && authorized.getAsBoolean()?"quota_exceeded":"unauthorized");
        ProbeJob job=new ProbeJob(world,pos);
        boolean accepted=false;
        try {Optional<String> id=tasks.create(owner.get(),job,JOB_RESERVATION,now,authorized);accepted=id.isPresent();return id.map(StartResult::success).orElseGet(()->StartResult.failure("unavailable"));}
        finally {if(!accepted)job.close();}
        } finally {creationBudget.record(tick,1,Math.max(0,System.nanoTime()-started));}
    }
    JsonObject step(String session, String credential, String id, int sequence, long now, BooleanSupplier authorized) {
        thread(); var owner=sessions.owner(session,credential,now);
        if(owner.isEmpty())return status("unauthorized");
        var job=tasks.get(owner.get(),id,now,()->dev.mcpfabric.McpFabric.readCredentialIsActive(credential) && authorized.getAsBoolean());
        if(job.isEmpty())return status("unavailable");
        String invalid=job.get().validity();if(invalid!=null){job.get().terminate(invalid);return status(invalid);}
        JsonObject replay=job.get().replay(sequence);if(replay!=null){String changed=job.get().validity();if(changed!=null){job.get().terminate(changed);return status(changed);}if(!stillAuthorized(session,credential,owner.get(),authorized)){tasks.closeOwner(owner.get());snapshots.closeOwner(owner.get());sessions.close(session,credential,System.nanoTime());return status("unauthorized");}replay.addProperty("replayed",true);replay.addProperty("freshness","unverified_provider_invalidation");return replay;}
        if(!job.get().accepts(sequence))return status("invalid_sequence");
        long tick=server.getTickCount(); if(!budget.mayStart(tick))return status("budget_exhausted");
        long start=System.nanoTime(); long elapsed; JsonObject result;
        try { result=job.get().step(1,budget.remainingNanos(),gate); }
        finally { elapsed=Math.max(0,System.nanoTime()-start);budget.record(tick,1,elapsed); }
        if(!stillAuthorized(session,credential,owner.get(),authorized)){tasks.closeOwner(owner.get());snapshots.closeOwner(owner.get());sessions.close(session,credential,System.nanoTime());return status("unauthorized");}
        String changedAfterSample=job.get().validity();if(changedAfterSample!=null){job.get().terminate(changedAfterSample);return status(changedAfterSample);}
        result.addProperty("service_elapsed_ns",elapsed);result.addProperty("tick_remaining_reads",budget.remainingReads());
        result.addProperty("tick_remaining_ns",budget.remainingNanos());
        if(!result.has("next_offset")){
            if("complete".equals(result.get("status").getAsString())) {
                try {
                    if(!snapshots.canCreate(owner.get(),SNAPSHOT_RESERVATION,System.nanoTime(),authorized))throw new IllegalStateException("snapshot quota");
                    ProbeSnapshot snapshot=job.get().snapshot(System.nanoTime());
                    boolean stored=false;
                    try {var snapshotId=snapshots.create(owner.get(),snapshot,SNAPSHOT_RESERVATION,System.nanoTime(),authorized);
                        stored=snapshotId.isPresent();if(stored)result.addProperty("snapshot_id",snapshotId.get());
                        else result.addProperty("snapshot_status","quota_exceeded");
                    } finally {if(!stored)snapshot.close();}
                } catch(RuntimeException snapshotFailure) {result.addProperty("snapshot_status","unavailable");}
            }
        }
        result.addProperty("sequence",sequence);if(result.has("next_offset"))result.addProperty("next_sequence",sequence+1);
        job.get().record(sequence,result);
        return result;
    }
    JsonObject snapshot(String session,String credential,String id,long now,BooleanSupplier authorized) {
        thread();var owner=sessions.owner(session,credential,now);if(owner.isEmpty())return status("unauthorized");
        var cached=snapshots.get(owner.get(),id,now,()->dev.mcpfabric.McpFabric.readCredentialIsActive(credential) && authorized.getAsBoolean());
        if(cached.isEmpty())return status("unavailable");
        var data=cached.get().read(now);
        if(data.isEmpty()){snapshots.cancel(owner.get(),id);return status("stale_or_unavailable");}
        if(!stillAuthorized(session,credential,owner.get(),authorized)){tasks.closeOwner(owner.get());snapshots.closeOwner(owner.get());sessions.close(session,credential,System.nanoTime());return status("unauthorized");}
        JsonObject result=JsonParser.parseString(new String(data.get(),StandardCharsets.UTF_8)).getAsJsonObject();
        result.addProperty("cache_status","cached");result.addProperty("cache_age_ns",cached.get().ageNanos(now));
        result.addProperty("freshness","unverified_provider_invalidation");return result;
    }
    boolean cancel(String session,String credential,String id,long now,BooleanSupplier authorized) {
        thread(); var owner=sessions.owner(session,credential,now);
        if(owner.isEmpty() || tasks.get(owner.get(),id,now,()->dev.mcpfabric.McpFabric.readCredentialIsActive(credential) && authorized.getAsBoolean()).isEmpty())return false;
        return tasks.cancel(owner.get(),id);
    }
    boolean closeSession(String session,String credential,long now) {
        thread(); return sessions.close(session,credential,now).isPresent();
    }
    private boolean stillAuthorized(String session,String credential,String owner,BooleanSupplier authorized){
        return dev.mcpfabric.McpFabric.readCredentialIsActive(credential) && authorized.getAsBoolean()
                && sessions.owner(session,credential,System.nanoTime()).filter(owner::equals).isPresent();
    }
    boolean validSession(String session,String credential,long now) {
        thread();return dev.mcpfabric.McpFabric.readCredentialIsActive(credential) && sessions.owner(session,credential,now).isPresent();
    }
    JsonObject stats(){
        thread();JsonObject o=new JsonObject();o.addProperty("sessions",sessions.size());o.addProperty("jobs",tasks.size());
        o.addProperty("snapshots",snapshots.size());o.addProperty("reserved_bytes",tasks.bytes()+snapshots.bytes());
        o.addProperty("tracked_listeners",tasks.count(ProbeJob::listening)+snapshots.size());o.addProperty("tracked_circuits",gate.trackedCircuits());return o;
    }
    void tick(long now) { thread(); sessions.revokeInvalid(dev.mcpfabric.McpFabric::readCredentialIsActive); sessions.expire(now); tasks.expire(now); snapshots.expire(now); }
    void chunkUnloaded(ServerLevel world,int x,int z){thread();tasks.visit(job->job.chunkUnloaded(world,x,z));snapshots.closeWhere(snapshot->snapshot.belongsToChunk(world,x,z));}
    void worldUnloaded(ServerLevel world){thread();tasks.visit(job->job.worldUnloaded(world));snapshots.closeWhere(snapshot->snapshot.belongsTo(world));}
    @Override public void close(){thread(); sessions.clear(); tasks.close(); snapshots.close();}
    private static JsonObject status(String value){var o=new JsonObject();o.addProperty("status",value);return o;}
}
*///?}
