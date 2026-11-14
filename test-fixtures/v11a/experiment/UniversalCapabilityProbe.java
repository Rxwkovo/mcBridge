package dev.mcpfabric.experiment;

import com.google.gson.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.capabilities.Capabilities;

/** Experimental only; invoke exclusively on the server thread. No handler is cached. */
public final class UniversalCapabilityProbe {
    private UniversalCapabilityProbe() {}
    public static JsonObject sample(ServerLevel level, BlockPos pos, int offset, int limit, long budgetNanos) {
        if (offset < 0 || offset >= 21 || limit < 1 || limit > 21 || budgetNanos < 1)
            throw new IllegalArgumentException("invalid pagination/budget");
        if (!level.getServer().isSameThread()) throw new IllegalStateException("server thread required");
        JsonObject out = new JsonObject();
        out.addProperty("dimension",level.dimension().location().toString());
        out.addProperty("x",pos.getX());out.addProperty("y",pos.getY());out.addProperty("z",pos.getZ());
        out.addProperty("tick",level.getGameTime());out.addProperty("source","neoforge_block_capability");
        if (!level.hasChunkAt(pos)) { out.addProperty("status","unavailable");out.addProperty("reason","chunk_unloaded");return out; }
        final boolean[] listenerActive={true}, capabilityChanged={false};
        net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener listener=()->{if(!listenerActive[0])return false;capabilityChanged[0]=true;return true;};
        level.registerCapabilityListener(pos,listener);
        var before=level.getBlockState(pos);var entity=level.getBlockEntity(pos);
        out.addProperty("block_id",BuiltInRegistries.BLOCK.getKey(before.getBlock()).toString());
        if(entity==null)out.add("block_entity_type",JsonNull.INSTANCE);
        else out.addProperty("block_entity_type",BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString());
        Direction[] sides={null,Direction.DOWN,Direction.UP,Direction.NORTH,Direction.SOUTH,Direction.WEST,Direction.EAST};
        JsonArray views=new JsonArray();long start=System.nanoTime();int i=offset;boolean changed=false;
        for(;i<21 && i<offset+limit;i++) {
            if(i>offset && System.nanoTime()-start>=budgetNanos)break;
            JsonObject v=new JsonObject(); Direction side=sides[i/3];int kind=i%3;
            if(side==null)v.add("side",JsonNull.INSTANCE);else v.addProperty("side",side.getName());
            v.addProperty("kind",kind==0?"item":kind==1?"fluid":"energy");
            v.addProperty("shared_storage_identity","unknown");
            try {
                if(kind==0){var h=level.getCapability(Capabilities.ItemHandler.BLOCK,pos,side);if(h==null)v.addProperty("status","unavailable");else {v.addProperty("status","available");int n=h.getSlots();v.addProperty("slots",n);v.addProperty("truncated",n>16);JsonArray a=new JsonArray();for(int j=0;j<Math.min(n,16);j++){JsonObject e=new JsonObject();e.addProperty("slot",j);try{var st=h.getStackInSlot(j);e.addProperty("id",BuiltInRegistries.ITEM.getKey(st.getItem()).toString());e.addProperty("count",st.getCount());e.addProperty("status","available");}catch(RuntimeException ex){e.addProperty("status","error");}a.add(e);}v.add("contents",a);}}
                if(kind==1){var h=level.getCapability(Capabilities.FluidHandler.BLOCK,pos,side);if(h==null)v.addProperty("status","unavailable");else {v.addProperty("status","available");int n=h.getTanks();v.addProperty("tanks",n);v.addProperty("truncated",n>8);JsonArray a=new JsonArray();for(int j=0;j<Math.min(n,8);j++){JsonObject e=new JsonObject();e.addProperty("tank",j);try{var f=h.getFluidInTank(j);e.addProperty("id",BuiltInRegistries.FLUID.getKey(f.getFluid()).toString());e.addProperty("amount",f.getAmount());e.addProperty("capacity",h.getTankCapacity(j));e.addProperty("status","available");}catch(RuntimeException ex){e.addProperty("status","error");}a.add(e);}v.add("contents",a);}}
                if(kind==2){var h=level.getCapability(Capabilities.EnergyStorage.BLOCK,pos,side);if(h==null)v.addProperty("status","unavailable");else {v.addProperty("status","available");v.addProperty("stored",h.getEnergyStored());v.addProperty("capacity",h.getMaxEnergyStored());v.addProperty("unit","FE");}}
            } catch(RuntimeException ex){v=new JsonObject();v.addProperty("kind",kind==0?"item":kind==1?"fluid":"energy");if(side==null)v.add("side",JsonNull.INSTANCE);else v.addProperty("side",side.getName());v.addProperty("status","error");v.addProperty("reason","provider_or_getter_error");}
            views.add(v);
            if(capabilityChanged[0] || !level.hasChunkAt(pos) || level.getBlockState(pos)!=before || level.getBlockEntity(pos)!=entity){i++;changed=true;out.addProperty("consistency",capabilityChanged[0]?"capability_invalidated":"changed_during_sample");break;}
        }
        out.add("views",views);out.addProperty("elapsed_ns",System.nanoTime()-start);out.addProperty("budget_ns",budgetNanos);out.addProperty("attempted",i-offset);out.addProperty("status",changed?"invalidated":i<21?"partial":"complete");if(i<21 && !changed)out.addProperty("next_offset",i);
        out.addProperty("budget_semantics","soft; cannot interrupt an in-progress provider");listenerActive[0]=false;java.lang.ref.Reference.reachabilityFence(listener);return out;
    }
}
