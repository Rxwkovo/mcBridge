package dev.mcpfabric.neoforge;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;

/** Isolated fixture only. This class must never be copied into a distribution artifact. */
public final class ProbeHardeningFixture {
    private static final ProbeGate PERFORMANCE_GATE=new ProbeGate(new dev.mcpfabric.compatibility.ProviderPolicy(java.util.Map.of()),false,ignored->"fixture",System::nanoTime,1024);
    private static ProbeSnapshot performanceCache;
    private static ProbeJob performanceJob;
    private static long calls,views,denied,errors,partial,cacheHits,cacheMisses,jobSteps,jobFinished;
    public static void jobPage(ServerLevel level,BlockPos pos){
        if(performanceJob==null)performanceJob=new ProbeJob(level,pos);
        var page=performanceJob.step(1,2_000_000L,PERFORMANCE_GATE);jobSteps++;
        if(!page.has("next_offset")){performanceJob.close();performanceJob=null;jobFinished++;}
    }
    public static JsonObject direct(ServerLevel level,BlockPos pos) {
        var result=UniversalCapabilityProbe.sample(level,pos,0,21,2_000_000L,PERFORMANCE_GATE);calls++;
        if(result.has("views"))for(var e:result.getAsJsonArray("views")){views++;String status=e.getAsJsonObject().get("status").getAsString();if(status.equals("policy_denied"))denied++;if(status.equals("error"))errors++;}
        if(result.has("status") && !result.get("status").getAsString().equals("complete"))partial++;return result;
    }
    public static void beginPerformanceCache(ServerLevel level,BlockPos pos){
        performanceCache=new ProbeSnapshot(level,pos,()->direct(level,pos).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),System.nanoTime(),300_000_000_000L,16_384);
    }
    public static void readPerformanceCache(){if(performanceCache.read(System.nanoTime()).isPresent())cacheHits++;else cacheMisses++;}
    public static JsonObject performanceStats(){var o=new JsonObject();o.addProperty("calls",calls);o.addProperty("views",views);o.addProperty("policy_denied",denied);o.addProperty("errors",errors);o.addProperty("partial_calls",partial);o.addProperty("job_steps",jobSteps);o.addProperty("jobs_finished",jobFinished);o.addProperty("cache_hits",cacheHits);o.addProperty("cache_misses",cacheMisses);o.addProperty("cache_listeners_tracked",performanceCache==null || cacheMisses>0?0:1);return o;}
    public static JsonObject serviceStats() {
        try {
            var f=NeoForgeEntrypoint.class.getDeclaredField("probeService");f.setAccessible(true);var stats=((ProbeService)f.get(null)).stats();
            var level=dev.mcpfabric.ServerHolder.get().overworld();var holderField=ServerLevel.class.getDeclaredField("capListenerHolder");holderField.setAccessible(true);
            Object holder=holderField.get(level);var mapField=holder.getClass().getDeclaredField("byChunkThenBlock");mapField.setAccessible(true);
            var chunks=(java.util.Map<?,?>)mapField.get(holder);int total=0,live=0;
            for(Object blockMap:chunks.values())for(Object set:((java.util.Map<?,?>)blockMap).values())for(Object ref:(java.util.Set<?>)set){total++;if(((java.lang.ref.WeakReference<?>)ref).get()!=null)live++;}
            stats.addProperty("registry_refs",total);stats.addProperty("registry_live",live);stats.addProperty("registry_cleared",total-live);return stats;
        }
        catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    private static ProbeSnapshot remote;
    public static void beginRemote(ServerLevel level,BlockPos pos) {
        remote=new ProbeSnapshot(level,pos,()->new byte[]{7},System.nanoTime(),60_000_000_000L,128);
    }
    public static boolean readRemote() { return remote.read(System.nanoTime()).isPresent(); }
    private static final UniversalCapabilityProbe.Gate GATE=new UniversalCapabilityProbe.Gate(){
        public boolean allow(String block,String kind,Direction side){return true;}
        public void observe(String block,String kind,Direction side,long nanos,boolean success,boolean invalidated){}
    };
    public static JsonObject run(ServerLevel level,BlockPos pos) {
        JsonObject out=new JsonObject();
        long[] clock={1};var policy=new dev.mcpfabric.compatibility.ProviderPolicy(java.util.Map.of());
        var realGate=new ProbeGate(policy,false,ignored->"test",()->clock[0],64);
        dev.mcpfabric.experiment.ProbeFixture.setModeForHardening("slow");
        out.add("slow_first",UniversalCapabilityProbe.sample(level,pos,18,1,5_000_000L,realGate));
        out.add("slow_blocked",UniversalCapabilityProbe.sample(level,pos,18,1,1_000_000L,realGate));
        clock[0]+=30_000_000_001L;dev.mcpfabric.experiment.ProbeFixture.setModeForHardening("normal");
        out.add("slow_recovered",UniversalCapabilityProbe.sample(level,pos,18,1,100_000_000L,realGate));
        out.add("getter_error_first",UniversalCapabilityProbe.sample(level,pos,3,1,100_000_000L,realGate));
        out.add("getter_error_second",UniversalCapabilityProbe.sample(level,pos,3,1,100_000_000L,realGate));
        out.add("getter_error_blocked",UniversalCapabilityProbe.sample(level,pos,3,1,100_000_000L,realGate));
        var slowGetterGate=new ProbeGate(policy,false,ignored->"test",System::nanoTime,64);
        dev.mcpfabric.experiment.ProbeFixture.setModeForHardening("slow_getter");int beforeSlotOne=dev.mcpfabric.experiment.ProbeFixture.slotOneCallsForHardening();
        out.add("slow_getter",UniversalCapabilityProbe.sample(level,pos,3,1,5_000_000L,slowGetterGate));
        out.add("slow_getter_blocked",UniversalCapabilityProbe.sample(level,pos,3,1,5_000_000L,slowGetterGate));
        out.addProperty("slow_getter_extra_slot1",dev.mcpfabric.experiment.ProbeFixture.slotOneCallsForHardening()-beforeSlotOne);
        dev.mcpfabric.experiment.ProbeFixture.setModeForHardening("normal");
        ProbeSnapshot silent=new ProbeSnapshot(level,pos,()->new byte[]{9},System.nanoTime(),5_000_000_000L,128);
        dev.mcpfabric.experiment.ProbeFixture.silentInventoryChangeForHardening(1);
        out.addProperty("silent_change_snapshot_still_readable",silent.read(System.nanoTime()).isPresent());
        dev.mcpfabric.experiment.ProbeFixture.silentInventoryChangeForHardening(0);silent.close();
        out.add("first_view",UniversalCapabilityProbe.sample(level,pos,0,1,100_000_000L,GATE));
        ProbeJob job=new ProbeJob(level,pos); out.add("page_before_invalidation",job.step(1,100_000_000L,GATE));
        level.invalidateCapabilities(pos); out.add("page_after_invalidation",job.step(1,100_000_000L,GATE));job.close();
        var state=level.getBlockState(pos);
        ProbeSnapshot snapshot=new ProbeSnapshot(level,pos,()->new byte[]{1,2},System.nanoTime(),5_000_000_000L,128);
        out.addProperty("snapshot_before_replacement",snapshot.read(System.nanoTime()).isPresent());
        level.setBlock(pos,Blocks.STONE.defaultBlockState(),3);
        out.addProperty("snapshot_after_replacement",snapshot.read(System.nanoTime()).isPresent());
        level.setBlock(pos,state,3);snapshot.close();
        BlockPos bePos=pos.offset(0,0,4);level.setBlock(bePos,Blocks.CHEST.defaultBlockState(),3);
        ProbeJob beJob=new ProbeJob(level,bePos);out.add("be_page_before",beJob.step(1,100_000_000L,GATE));
        ProbeSnapshot beCache=new ProbeSnapshot(level,bePos,()->new byte[]{1},System.nanoTime(),5_000_000_000L,128);
        level.removeBlockEntity(bePos);out.add("be_page_after",beJob.step(1,100_000_000L,GATE));
        out.addProperty("be_snapshot_after",beCache.read(System.nanoTime()).isPresent());beJob.close();beCache.close();
        return out;
    }
}
