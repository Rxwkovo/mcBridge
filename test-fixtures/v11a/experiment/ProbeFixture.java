package dev.mcpfabric.experiment;

import com.google.gson.*;
import java.nio.file.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.*;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.items.ItemStackHandler;

/** Disposable-world fixture: never ship this source or its JAR. */
public final class ProbeFixture {
    public static void setModeForHardening(String next){mode=next;}
    public static void silentInventoryChangeForHardening(int count){HANDLER.setStackInSlot(0,count==0?ItemStack.EMPTY:new ItemStack(net.minecraft.world.item.Items.IRON_INGOT,count));}
    public static int slotOneCallsForHardening(){return slotOneCalls;}
    private static final DeferredRegister<Block> BLOCKS=DeferredRegister.create(Registries.BLOCK,"mcpfabric");
    private static final java.util.function.Supplier<Block> BLOCK=BLOCKS.register("poc_plain_block",()->new Block(BlockBehaviour.Properties.of()));
    private static int revokedAt=-1; private static boolean revokeObserved; private static int calls,transfers,slotOneCalls; private static boolean initialized, finished; private static String mode="normal";
    private static ProbeSnapshotCache unloadCache; private static net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener unloadWatch; private static final int[] unloadInvalidations={0}; private static ProbeJob unloadJob; private static BlockPos unloadPos; private static JsonObject unloadResult; private static ProbeJob crossTickJob; private static final JsonArray jobPages=new JsonArray(), deviceTimeline=new JsonArray(); private static long tickStart, perfStart; private static int perfTicks; private static BlockPos perfPos; private static ProbeSnapshotCache perfCache; private static final JsonArray tickMs=new JsonArray(), queryNs=new JsonArray(), memoryBytes=new JsonArray();
    private static final ItemStackHandler HANDLER=new ItemStackHandler(2){
        @Override public ItemStack getStackInSlot(int slot){if(slot==1)slotOneCalls++;if(mode.equals("slow_getter") && slot==0){long until=System.nanoTime()+20_000_000L;while(System.nanoTime()<until)Thread.onSpinWait();}if(slot==1 && !mode.equals("pure"))throw new IllegalStateException("fixture getter");return super.getStackInSlot(slot);}
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean sim){transfers++;throw new AssertionError("transfer forbidden");}
        @Override public ItemStack extractItem(int slot,int amount,boolean sim){transfers++;throw new AssertionError("transfer forbidden");}
    };
    public static void register(IEventBus bus){
        BLOCKS.register(bus);bus.addListener(ProbeFixture::capabilities);NeoForge.EVENT_BUS.addListener(ProbeFixture::tick); NeoForge.EVENT_BUS.addListener(ProbeFixture::preTick);
    }
    private static void capabilities(RegisterCapabilitiesEvent e){
        e.registerBlock(Capabilities.ItemHandler.BLOCK,(level,pos,state,be,side)->{
            if(!mode.equals("pure")){calls++;if(!initialized)initialized=true;}
            if(mode.equals("slow") && side==Direction.EAST) { long until=System.nanoTime()+20_000_000L;while(System.nanoTime()<until) Thread.onSpinWait(); }
            if(mode.equals("slow_revoke") && side==Direction.EAST) {Thread t=new Thread(()->{try{Thread.sleep(5);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}dev.mcpfabric.McpFabric.config().readToken="";},"isolated-probe-revoker");t.setDaemon(true);t.start();long until=System.nanoTime()+30_000_000L;while(System.nanoTime()<until)Thread.onSpinWait();}
            if(mode.equals("invalidate") && side==Direction.WEST) level.invalidateCapabilities(pos);
            if(mode.equals("replace") && side==Direction.WEST) level.setBlock(pos,Blocks.AIR.defaultBlockState(),3);
            if(side==Direction.NORTH)throw new IllegalStateException("fixture provider");
            return side==Direction.UP || side==Direction.DOWN ? HANDLER : null;
        },BLOCK.get());
    }
    private static void preTick(ServerTickEvent.Pre event){tickStart=System.nanoTime();}
    private static void tick(ServerTickEvent.Post event){
        if(finished && Boolean.getBoolean("mechagent.poc.perf")){performanceTick(event);return;}
        if(finished || !Boolean.getBoolean("mechagent.poc.fixture") || event.getServer().getTickCount()<60)return;
        finished=true;var server=event.getServer();var world=server.overworld();BlockPos p=world.getSharedSpawnPos().above(5);
        try{
            world.setBlock(p,BLOCK.get().defaultBlockState(),3);
            var out=new JsonObject();out.add("hardening",dev.mcpfabric.neoforge.ProbeHardeningFixture.run(world,p));calls=0;initialized=false;out.addProperty("fixture","no_block_entity");out.addProperty("before_tick",world.getGameTime());
            out.addProperty("provider_calls_before",calls);out.addProperty("initialized_before",initialized);out.add("cold_cache",new ProbeSnapshotCache(2,1000000L).get("pos",1,System.nanoTime()));
            out.add("snapshot",UniversalCapabilityProbe.sample(world,p,0,21,100000000L));
            out.addProperty("provider_calls_after",calls);out.addProperty("initialized_after",initialized);out.addProperty("transfer_calls",transfers);out.addProperty("after_tick",world.getGameTime());
            BlockPos unloaded=new BlockPos(30000000,100,30000000);out.addProperty("unloaded_before_loaded",world.hasChunkAt(unloaded));out.add("unloaded",UniversalCapabilityProbe.sample(world,unloaded,0,21,100000000L));out.addProperty("unloaded_after_loaded",world.hasChunkAt(unloaded));
            JsonArray devices=new JsonArray();
            for(String id:new String[]{"createaddition:electric_motor","createdieselgenerators:diesel_engine","tfmg:coke_oven"}) {
                var opt=BuiltInRegistries.BLOCK.getOptional(net.minecraft.resources.ResourceLocation.parse(id));
                JsonObject d=new JsonObject();d.addProperty("id",id);
                if(opt.isEmpty()){d.addProperty("status","mod_or_block_absent");devices.add(d);continue;}
                BlockPos q=p.offset(3+devices.size()*3,0,0);
                if(Boolean.getBoolean("mechagent.poc.preserveDevices")){JsonObject preserved=new JsonObject();preserved.addProperty("fixture_setup","preserved_existing_block_no_setup");preserved.addProperty("blockstate",world.getBlockState(q).toString());preserved.add("snapshot",UniversalCapabilityProbe.sample(world,q,0,21,100000000L));preserved.add("kinetic",dev.mcpfabric.adapters.CreateAdapterProvider.kinetic().inspect(world.getBlockEntity(q)));JsonArray savedViews=new JsonArray();savedViews.add(preserved);d.add("orientations",savedViews);devices.add(d);continue;}
                var state=opt.get().defaultBlockState();
                JsonArray orientations=new JsonArray();
                for(Direction facing:new Direction[]{Direction.NORTH,Direction.UP}) {
                    var oriented=state;
                    if(state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING)) oriented=state.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING,facing);
                    else if(state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING) && facing.getAxis().isHorizontal()) oriented=state.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING,facing);
                    else if(facing==Direction.UP) continue;
                    world.setBlock(q,oriented,3);JsonObject obs=new JsonObject();obs.addProperty("requested_facing",facing.getName());obs.addProperty("blockstate",oriented.toString());obs.add("snapshot",UniversalCapabilityProbe.sample(world,q,0,21,100000000L));
                    try{
                        var be=world.getBlockEntity(q);
                        if(id.equals("createaddition:electric_motor")){var h=world.getCapability(Capabilities.EnergyStorage.BLOCK,q,null);h.getClass().getMethod("setEnergy",int.class).invoke(h,2500);obs.addProperty("fixture_setup","setEnergy(2500), controlled direct state setup; no receiveEnergy call");}
                        if(id.equals("createdieselgenerators:diesel_engine")){var t=(net.neoforged.neoforge.fluids.capability.templates.FluidTank)be.getClass().getMethod("getTank").invoke(be);var fluid=BuiltInRegistries.FLUID.get(net.minecraft.resources.ResourceLocation.parse("createdieselgenerators:diesel"));t.setFluid(new net.neoforged.neoforge.fluids.FluidStack(fluid,1000));obs.addProperty("fixture_setup","setFluid(1000 mB diesel), controlled direct state setup; no fill call");}
                        if(id.equals("tfmg:coke_oven")){var a=(net.neoforged.neoforge.fluids.capability.templates.FluidTank)be.getClass().getField("primaryTank").get(be);var b=(net.neoforged.neoforge.fluids.capability.templates.FluidTank)be.getClass().getField("secondaryTank").get(be);a.setFluid(new net.neoforged.neoforge.fluids.FluidStack(net.minecraft.world.level.material.Fluids.WATER,500));b.setFluid(new net.neoforged.neoforge.fluids.FluidStack(net.minecraft.world.level.material.Fluids.LAVA,750));obs.addProperty("fixture_setup","setFluid water 500 mB and lava 750 mB; controlled state setup, not production");}
                        obs.add("configured_snapshot",UniversalCapabilityProbe.sample(world,q,0,21,100000000L));
                    }catch(ReflectiveOperationException | RuntimeException setupError){obs.addProperty("fixture_setup_error",setupError.getClass().getSimpleName());}
                    try{obs.add("kinetic",dev.mcpfabric.adapters.CreateAdapterProvider.kinetic().inspect(world.getBlockEntity(q)));}catch(RuntimeException ex){obs.addProperty("kinetic_status","error");}
                    if(id.equals("tfmg:coke_oven")){var up=world.getCapability(Capabilities.FluidHandler.BLOCK,q,Direction.UP);var none=world.getCapability(Capabilities.FluidHandler.BLOCK,q,null);var down=world.getCapability(Capabilities.FluidHandler.BLOCK,q,Direction.DOWN);obs.addProperty("up_equals_null_handler_reference",up==none);obs.addProperty("down_equals_null_handler_reference",down==none);obs.addProperty("identity_interpretation","reference identity only, not proof of backing storage independence");}
                    orientations.add(obs);
                }d.add("orientations",orientations);devices.add(d);
            }out.add("devices",devices);
            JsonObject diagnostics=new JsonObject();mode="pure";int pureBefore=calls;diagnostics.add("pure_sample",UniversalCapabilityProbe.sample(world,p,3,1,100000000L));diagnostics.addProperty("pure_counter_delta",calls-pureBefore);mode="normal";
            int[] invalidationCount={0}; var observer=BlockCapabilityCache.create(Capabilities.ItemHandler.BLOCK,world,p,Direction.UP,()->true,()->invalidationCount[0]++);observer.getCapability();
            mode="invalidate";int callBefore=calls;diagnostics.add("invalidation_sample",UniversalCapabilityProbe.sample(world,p,0,21,100000000L));diagnostics.addProperty("invalidation_provider_calls",calls-callBefore);diagnostics.addProperty("invalidation_listener_count",invalidationCount[0]);
            mode="normal";observer.getCapability();world.invalidateCapabilities(p);diagnostics.addProperty("invalidation_count_after_rearm",invalidationCount[0]);
            mode="slow";diagnostics.add("slow_sample",UniversalCapabilityProbe.sample(world,p,18,3,1_000_000L));mode="slow_getter";diagnostics.add("slow_getter_sample",UniversalCapabilityProbe.sample(world,p,3,1,1_000_000L));
            mode="normal";var cache=new ProbeSnapshotCache(2,1000000000L);long now=System.nanoTime();var saved=UniversalCapabilityProbe.sample(world,p,0,21,100000000L);cache.put("fixture",1,now,saved);diagnostics.add("cache_hit",cache.get("fixture",1,now+1));diagnostics.add("cache_generation_change",cache.get("fixture",2,now+2));cache.put("fixture",2,now,saved);diagnostics.add("cache_expired",cache.get("fixture",2,now+1000000000L));
            var invalidationJob=new ProbeJob(world,p);diagnostics.add("job_before_invalidation",invalidationJob.step(3,100000000L));world.invalidateCapabilities(p);int beforeInvalidStep=calls;diagnostics.add("job_after_invalidation",invalidationJob.step(3,100000000L));diagnostics.addProperty("job_invalidated_extra_calls",calls-beforeInvalidStep);
            var blockJob=new ProbeJob(world,p);diagnostics.add("job_before_replacement",blockJob.step(3,100000000L));world.setBlock(p,Blocks.STONE.defaultBlockState(),3);diagnostics.add("job_after_replacement",blockJob.step(3,100000000L));world.setBlock(p,BLOCK.get().defaultBlockState(),3);
            var watchedCache=new ProbeSnapshotCache(2,1000000000L);var cachedData=UniversalCapabilityProbe.sample(world,p,0,3,100000000L);long cacheNow=System.nanoTime();watchedCache.put("p",1,cacheNow,cachedData);int[] cacheInvalidations={0};net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener cacheWatch=()->{cacheInvalidations[0]++;watchedCache.invalidate("p");return true;};world.registerCapabilityListener(p,cacheWatch);world.invalidateCapabilities(p);diagnostics.addProperty("cache_listener_count",cacheInvalidations[0]);diagnostics.add("cache_after_invalidation",watchedCache.get("p",1,cacheNow+1));watchedCache.put("p",1,cacheNow,cachedData);int beforeReplaceInvalidations=cacheInvalidations[0];world.setBlock(p,Blocks.STONE.defaultBlockState(),3);diagnostics.addProperty("cache_replacement_listener_delta",cacheInvalidations[0]-beforeReplaceInvalidations);diagnostics.add("cache_after_block_replacement",watchedCache.get("p",2,cacheNow+2));world.setBlock(p,BLOCK.get().defaultBlockState(),3);java.lang.ref.Reference.reachabilityFence(cacheWatch);
            BlockPos bePos=p.offset(0,0,3);world.setBlock(bePos,Blocks.CHEST.defaultBlockState(),3);var beJob=new ProbeJob(world,bePos);diagnostics.add("be_job_before",beJob.step(3,100000000L));world.removeBlockEntity(bePos);diagnostics.add("be_job_after_removal",beJob.step(3,100000000L));
            var cancelJob=new ProbeJob(world,p);diagnostics.add("job_first_page",cancelJob.step(3,100000000L));int callsBeforeCancel=calls;cancelJob.cancel();diagnostics.add("job_after_cancel",cancelJob.step(3,100000000L));diagnostics.addProperty("provider_calls_after_cancel",calls-callsBeforeCancel);
            JsonArray timings=new JsonArray();for(int z=0;z<100;z++){JsonObject q=UniversalCapabilityProbe.sample(world,p,0,21,100000000L);timings.add(q.get("elapsed_ns"));}diagnostics.add("repeat_sample_ns",timings);
            mode="replace";diagnostics.add("replacement_sample",UniversalCapabilityProbe.sample(world,p,0,21,100000000L));mode="normal";out.add("diagnostics",diagnostics);
            Files.writeString(Path.of("v11-probe-fixture.json"),new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(out));
        }catch(Exception ex){ex.printStackTrace();}
        finally {if(Boolean.getBoolean("mechagent.poc.perf")){world.setBlock(p,BLOCK.get().defaultBlockState(),3);perfPos=p;perfCache=new ProbeSnapshotCache(2,60_000_000_000L);
            // Deliberate fixture-only setup: load a remote chunk, then release the ticket. The probe itself never loads chunks.
            try{world.setChunkForced(80,80,true);world.getChunk(80,80);unloadPos=new BlockPos(1280,100,1280);world.setBlock(unloadPos,BLOCK.get().defaultBlockState(),3);dev.mcpfabric.neoforge.ProbeHardeningFixture.beginRemote(world,unloadPos);unloadJob=new ProbeJob(world,unloadPos);unloadResult=new JsonObject();var unloadFirst=unloadJob.step(3,100000000L);unloadResult.add("first_page",unloadFirst);unloadCache=new ProbeSnapshotCache(2,60_000_000_000L);unloadCache.put("remote",1,System.nanoTime(),unloadFirst);unloadWatch=()->{unloadInvalidations[0]++;unloadCache.invalidate("remote");return true;};world.registerCapabilityListener(unloadPos,unloadWatch);unloadResult.addProperty("initially_loaded",world.hasChunkAt(unloadPos));if(!Boolean.getBoolean("mechagent.poc.delayUnload")){world.setChunkForced(80,80,false);unloadResult.addProperty("ticket_released",true);}}catch(RuntimeException ex){unloadResult=new JsonObject();unloadResult.addProperty("setup_error",ex.getClass().getSimpleName());}
            perfStart=System.nanoTime();}else server.halt(false);}
    }
    private static JsonObject guardedCacheRead(net.minecraft.server.level.ServerLevel world, BlockPos pos, ProbeSnapshotCache cache){
        if(!world.hasChunkAt(pos)){
            cache.invalidate("remote");
            JsonObject result=new JsonObject();result.addProperty("status","chunk_unloaded");return result;
        }
        return cache.get("remote",1,System.nanoTime());
    }
    private static void performanceTick(ServerTickEvent.Post event){
        if(Files.exists(Path.of("slow-getter.trigger"))){try{mode="slow_getter";Files.deleteIfExists(Path.of("slow-getter.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Files.exists(Path.of("normal-provider.trigger"))){try{mode="normal";Files.deleteIfExists(Path.of("normal-provider.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Files.exists(Path.of("slow-revoke.trigger"))){try{mode="slow_revoke";Files.deleteIfExists(Path.of("slow-revoke.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Boolean.getBoolean("mechagent.poc.delayUnload") && Files.exists(Path.of("reload-chunk.trigger"))){try{event.getServer().overworld().setChunkForced(80,80,true);Files.deleteIfExists(Path.of("reload-chunk.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Files.exists(Path.of("gc.trigger"))){try{System.gc();Files.deleteIfExists(Path.of("gc.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Files.exists(Path.of("stats.trigger"))){try{Files.writeString(Path.of("v11a-stats-observation.json"),dev.mcpfabric.neoforge.ProbeHardeningFixture.serviceStats().toString());Files.deleteIfExists(Path.of("stats.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Boolean.getBoolean("mechagent.poc.replace") && Files.exists(Path.of("replace-block.trigger"))){try{event.getServer().overworld().setBlock(perfPos,Blocks.STONE.defaultBlockState(),3);Files.deleteIfExists(Path.of("replace-block.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Boolean.getBoolean("mechagent.poc.delayUnload") && Files.exists(Path.of("unload-chunk.trigger"))){try{event.getServer().overworld().setChunkForced(80,80,false);unloadResult.addProperty("ticket_released",true);Files.deleteIfExists(Path.of("unload-chunk.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(Boolean.getBoolean("mechagent.poc.revoke") && Files.exists(Path.of("revoke-read-token.trigger"))){try{dev.mcpfabric.McpFabric.config().readToken="";revokedAt=perfTicks;Files.deleteIfExists(Path.of("revoke-read-token.trigger"));}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        if(revokedAt>=0 && perfTicks>revokedAt && !revokeObserved){try{Files.writeString(Path.of("v11a-revoke-observation.json"),dev.mcpfabric.neoforge.ProbeHardeningFixture.serviceStats().toString());revokeObserved=true;}catch(java.io.IOException ex){throw new RuntimeException(ex);}}
        var server=event.getServer();var world=server.overworld();int phaseLength=Boolean.getBoolean("mechagent.poc.long")?3000:Boolean.getBoolean("mechagent.poc.hold")?200:100;int totalTicks=phaseLength*4;int phase=perfTicks/phaseLength;
        if(unloadJob!=null && unloadResult!=null && !unloadResult.has("after_unload") && !world.hasChunkAt(unloadPos)){unloadResult.addProperty("unload_at_perf_tick",perfTicks);unloadResult.add("after_unload",unloadJob.step(3,100000000L));unloadResult.addProperty("loaded_after_step",world.hasChunkAt(unloadPos));unloadResult.addProperty("cache_listener_count",unloadInvalidations[0]);unloadResult.add("unguarded_cache_after_unload",unloadCache.get("remote",1,System.nanoTime()));unloadResult.add("guarded_cache_after_unload",guardedCacheRead(world,unloadPos,unloadCache));unloadResult.addProperty("loaded_after_guard",world.hasChunkAt(unloadPos));unloadResult.addProperty("hardening_snapshot_after_unload",dev.mcpfabric.neoforge.ProbeHardeningFixture.readRemote());unloadResult.addProperty("loaded_after_hardening",world.hasChunkAt(unloadPos));}
        if(perfTicks==1 || perfTicks==5 || perfTicks==20){for(int j=0;j<2;j++){BlockPos pos=perfPos.offset(3+j*3,0,0);JsonObject v=new JsonObject();v.addProperty("offset_tick",perfTicks);v.add("snapshot",UniversalCapabilityProbe.sample(world,pos,0,21,100000000L));v.add("kinetic",dev.mcpfabric.adapters.CreateAdapterProvider.kinetic().inspect(world.getBlockEntity(pos)));deviceTimeline.add(v);}}
        if(perfTicks>=totalTicks && perfTicks<totalTicks+7){if(perfTicks==totalTicks)crossTickJob=new ProbeJob(world,perfPos);jobPages.add(crossTickJob.step(3,100000000L));perfTicks++;return;}
        if(perfTicks>=totalTicks+7){try{JsonObject report=new JsonObject();report.addProperty("method","pre_to_post_event_duration_excludes_outside_listeners");report.addProperty("elapsed_ns_including_cross_tick_tail",System.nanoTime()-perfStart);report.addProperty("ticks",totalTicks);report.add("cross_tick_pages",jobPages);JsonArray later=new JsonArray();for(int j=0;j<3;j++){BlockPos q=perfPos.offset(3+j*3,0,0);JsonObject entry=new JsonObject();entry.add("snapshot",UniversalCapabilityProbe.sample(world,q,0,21,100000000L));try{entry.add("kinetic",dev.mcpfabric.adapters.CreateAdapterProvider.kinetic().inspect(world.getBlockEntity(q)));}catch(RuntimeException e){entry.addProperty("kinetic_status","error");}later.add(entry);}report.add("device_after_run",later);report.add("device_timeline",deviceTimeline);if(unloadResult!=null){if(unloadPos!=null)unloadResult.addProperty("loaded_at_end",world.hasChunkAt(unloadPos));report.add("chunk_unload",unloadResult);}report.add("hardening_workload",dev.mcpfabric.neoforge.ProbeHardeningFixture.performanceStats());report.add("tick_ms",tickMs);report.add("query_ns",queryNs);report.add("heap_used_bytes",memoryBytes);long gcCount=0,gcMs=0;for(var bean:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()){if(bean.getCollectionCount()>0)gcCount+=bean.getCollectionCount();if(bean.getCollectionTime()>0)gcMs+=bean.getCollectionTime();}report.addProperty("gc_count_process_cumulative",gcCount);report.addProperty("gc_ms_process_cumulative",gcMs);Files.writeString(Path.of("v11-probe-perf.json"),new GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(report));}catch(Exception e){e.printStackTrace();}server.halt(false);return;}
        long q=System.nanoTime();if(phase==1){dev.mcpfabric.neoforge.ProbeHardeningFixture.jobPage(world,perfPos);}else if(phase==2){if(perfTicks==phaseLength*2)dev.mcpfabric.neoforge.ProbeHardeningFixture.beginPerformanceCache(world,perfPos);dev.mcpfabric.neoforge.ProbeHardeningFixture.readPerformanceCache();}else if(phase==3){for(int j=0;j<3;j++)dev.mcpfabric.neoforge.ProbeHardeningFixture.direct(world,perfPos.offset(3+j*3,0,0));}long duration=System.nanoTime()-q;
        JsonObject item=new JsonObject();item.addProperty("phase",phase==0?"baseline":phase==1?"direct":phase==2?"cache":"multi_three_devices");item.addProperty("tick",world.getGameTime());item.addProperty("elapsed_ns",duration);queryNs.add(item);JsonObject t=new JsonObject();t.addProperty("phase",phase==0?"baseline":phase==1?"direct":phase==2?"cache":"multi_three_devices");t.addProperty("tick",world.getGameTime());t.addProperty("elapsed_ns",System.nanoTime()-tickStart);t.addProperty("vanilla_average_tick_ns",server.getAverageTickTimeNanos());t.addProperty("vanilla_smoothed_ms",server.getCurrentSmoothedTickTime());tickMs.add(t);if(perfTicks%20==0){JsonObject m=new JsonObject();m.addProperty("tick",world.getGameTime());m.addProperty("used",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());long gcC=0,gcT=0;for(var gc:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()){if(gc.getCollectionCount()>0)gcC+=gc.getCollectionCount();if(gc.getCollectionTime()>0)gcT+=gc.getCollectionTime();}m.addProperty("gc_count_cumulative",gcC);m.addProperty("gc_ms_cumulative",gcT);memoryBytes.add(m);}perfTicks++;
    }

}
