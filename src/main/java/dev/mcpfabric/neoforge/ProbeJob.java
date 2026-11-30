package dev.mcpfabric.neoforge;
//? if <1.21.2 {
/*import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener;
*///?}

/** Experimental one-position, one-owner cursor. Must be ticked on the same server thread. */
//? if <1.21.2 {
/*final class ProbeJob implements AutoCloseable {
 private final WeakReference<ServerLevel> world;private final BlockPos pos;private final BlockState state;
 private final WeakReference<BlockEntity> entity;private final boolean hasEntity;private final long startTick;
 private final ICapabilityInvalidationListener listener;private volatile boolean active=true,dirty=false,listening=true;private String terminal="finished";private int offset;
 private final java.util.function.BooleanSupplier invalidation=()->dirty;
 private final dev.mcpfabric.compatibility.SnapshotAccumulator collected=new dev.mcpfabric.compatibility.SnapshotAccumulator(16_384);private JsonObject completed;private boolean incomplete;
 private int nextSequence;private int lastSequence=-1;private JsonObject lastResponse;
 private static final int MAX_BYTES=16_384;
 ProbeJob(ServerLevel level,BlockPos pos){if(!level.getServer().isSameThread()||!level.hasChunkAt(pos))throw new IllegalArgumentException("unloaded or wrong thread");world=new WeakReference<>(level);this.pos=pos.immutable();state=level.getBlockState(pos);BlockEntity be=level.getBlockEntity(pos);hasEntity=be!=null;entity=new WeakReference<>(be);startTick=level.getGameTime();listener=()->{if(!listening)return false;dirty=true;listening=false;return false;};level.registerCapabilityListener(this.pos,listener);}
 void terminate(String reason){active=false;listening=false;terminal=reason;completed=null;lastResponse=null;collected.clear();}
 void cancel(){terminate("cancelled");}
 @Override public void close(){cancel();}
 boolean listening(){return listening;}
 String validity(){
  if(!active && !terminal.equals("finished"))return terminal;
  ServerLevel level=world.get();if(level==null)return "world_unavailable";
  if(!level.getServer().isSameThread())throw new IllegalStateException("server thread required");
  if(level.getServer().getLevel(level.dimension())!=level)return "world_unavailable";
  if(!level.hasChunkAt(pos))return "chunk_unloaded";
  BlockEntity current=level.getBlockEntity(pos);
  if(dirty || level.getBlockState(pos)!=state || (hasEntity?entity.get()==null || entity.get()!=current:current!=null))return "invalidated";
  return null;
 }
 JsonObject replay(int sequence){return sequence==lastSequence && lastResponse!=null?lastResponse.deepCopy():null;}
 boolean accepts(int sequence){return sequence==nextSequence && (active || lastResponse==null || lastResponse.has("next_offset"));}
 void record(int sequence,JsonObject response){lastSequence=sequence;lastResponse=response.deepCopy();nextSequence=sequence+1;}
 void worldUnloaded(ServerLevel target){if(world.get()==target)terminate("world_unavailable");}
 void chunkUnloaded(ServerLevel target,int x,int z){if(world.get()==target && (pos.getX()>>4)==x && (pos.getZ()>>4)==z)terminate("chunk_unloaded");}
 JsonObject step(int limit,long nanos,UniversalCapabilityProbe.Gate gate){
  if(!active)return status(terminal);ServerLevel level=world.get();if(level==null){active=false;listening=false;terminal="world_unavailable";return status(terminal);}
  if(!level.getServer().isSameThread())throw new IllegalStateException("server thread required");
  if(level.getServer().getLevel(level.dimension())!=level){active=false;listening=false;terminal="world_unavailable";return status(terminal);}
  if(!level.hasChunkAt(pos)){active=false;listening=false;terminal="chunk_unloaded";return status(terminal);}
  BlockEntity current=level.getBlockEntity(pos);if(dirty||level.getBlockState(pos)!=state||(hasEntity?entity.get()==null||entity.get()!=current:current!=null)){active=false;listening=false;terminal="invalidated";return status(terminal);}
  JsonObject page=UniversalCapabilityProbe.sample(level,pos,offset,limit,nanos,gate,invalidation);page.addProperty("start_tick",startTick);page.addProperty("end_tick",level.getGameTime());page.addProperty("atomicity","non_atomic");
  if(dirty||page.get("status").getAsString().equals("invalidated")){active=false;listening=false;terminal="invalidated";page.addProperty("status","invalidated");page.remove("next_offset");}
  else if(!page.has("views") || !page.get("views").isJsonArray()){active=false;listening=false;terminal="unavailable";page.remove("next_offset");}
  else {
   for(var view:page.getAsJsonArray("views")){
    JsonObject v=view.getAsJsonObject();String viewStatus=v.get("status").getAsString();
    if(viewStatus.equals("error") || viewStatus.equals("partial") || viewStatus.equals("policy_denied") || (v.has("truncated") && v.get("truncated").getAsBoolean()))incomplete=true;
    if(v.has("contents"))for(var item:v.getAsJsonArray("contents"))if(item.getAsJsonObject().has("status") && !item.getAsJsonObject().get("status").getAsString().equals("available"))incomplete=true;
    if(!collected.add(view)){active=false;listening=false;terminal="result_too_large";page.add("views",new JsonArray());page.addProperty("status",terminal);page.addProperty("reason","serialized_byte_limit");page.remove("next_offset");return page;}
   }
   if(page.has("next_offset"))offset=page.get("next_offset").getAsInt();
   else {active=false;completed=page.deepCopy();completed.add("views",collected.snapshot());completed.addProperty("atomicity","non_atomic");completed.addProperty("data_completeness",incomplete?"partial":"complete");}
  }
  java.lang.ref.Reference.reachabilityFence(listener);return page;
 }
 ProbeSnapshot snapshot(long now) {
  ServerLevel level=world.get();if(completed==null || level==null || dirty)throw new IllegalStateException("snapshot unavailable");
  if(!level.getServer().isSameThread() || level.getServer().getLevel(level.dimension())!=level || !level.hasChunkAt(pos))throw new IllegalStateException("snapshot unavailable");
  BlockEntity current=level.getBlockEntity(pos);
  if(level.getBlockState(pos)!=state || (hasEntity ? entity.get()==null || entity.get()!=current : current!=null))throw new IllegalStateException("device changed");
  byte[] data=completed.toString().getBytes(StandardCharsets.UTF_8);
  if(data.length>MAX_BYTES)throw new IllegalStateException("snapshot too large");
  return new ProbeSnapshot(level,pos,()->data,now,30_000_000_000L,MAX_BYTES);
 }
 private static JsonObject status(String status){JsonObject o=new JsonObject();o.addProperty("status",status);return o;}
}
*///?}
