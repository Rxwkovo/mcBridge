package dev.mcpfabric.experiment;
import com.google.gson.JsonObject;
import java.lang.ref.WeakReference;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener;

/** Experimental one-position, one-owner cursor. Must be ticked on the same server thread. */
final class ProbeJob {
 private final WeakReference<ServerLevel> world;private final BlockPos pos;private final BlockState state;
 private final WeakReference<BlockEntity> entity;private final boolean hasEntity;private final long startTick;
 private final ICapabilityInvalidationListener listener;private boolean active=true,dirty=false;private String terminal="finished";private int offset;
 ProbeJob(ServerLevel level,BlockPos pos){if(!level.getServer().isSameThread()||!level.hasChunkAt(pos))throw new IllegalArgumentException("unloaded or wrong thread");world=new WeakReference<>(level);this.pos=pos.immutable();state=level.getBlockState(pos);BlockEntity be=level.getBlockEntity(pos);hasEntity=be!=null;entity=new WeakReference<>(be);startTick=level.getGameTime();listener=()->{if(!active)return false;dirty=true;return true;};level.registerCapabilityListener(this.pos,listener);}
 void cancel(){active=false;terminal="cancelled";}
 JsonObject step(int limit,long nanos){
  if(!active)return status(terminal);ServerLevel level=world.get();if(level==null){active=false;terminal="world_unavailable";return status(terminal);}
  if(!level.getServer().isSameThread())throw new IllegalStateException("server thread required");
  if(!level.hasChunkAt(pos)){active=false;terminal="chunk_unloaded";return status(terminal);}
  BlockEntity current=level.getBlockEntity(pos);if(dirty||level.getBlockState(pos)!=state||(hasEntity?entity.get()==null||entity.get()!=current:current!=null)){active=false;terminal="invalidated";return status(terminal);}
  JsonObject page=UniversalCapabilityProbe.sample(level,pos,offset,limit,nanos);page.addProperty("start_tick",startTick);page.addProperty("end_tick",level.getGameTime());page.addProperty("atomicity","non_atomic");
  if(dirty||page.get("status").getAsString().equals("invalidated")){active=false;terminal="invalidated";page.addProperty("status","invalidated");page.remove("next_offset");}
  else if(page.has("next_offset"))offset=page.get("next_offset").getAsInt();else active=false;
  java.lang.ref.Reference.reachabilityFence(listener);return page;
 }
 private static JsonObject status(String status){JsonObject o=new JsonObject();o.addProperty("status",status);return o;}
}
