package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.capabilities.Capabilities;
*///?}

/** Internal experimental reader. Not registered as an RPC; provider calls may have side effects. */
//? if <1.21.2 {
/*public final class UniversalCapabilityProbe {
    private UniversalCapabilityProbe() {}
*///?}
    /** Trusted server-side gate. Block ownership alone does not identify the registered provider. */
//? if <1.21.2 {
    /*public interface Gate { boolean allow(String blockId, String kind, Direction side); void observe(String blockId, String kind, Direction side, long elapsedNanos, boolean success, boolean invalidated); default String denialReason(){return "policy_unavailable";} }
    public static JsonObject sample(ServerLevel level, BlockPos pos, int offset, int limit, long budgetNanos, Gate gate) {
        return sample(level,pos,offset,limit,budgetNanos,gate,null);
    }
    static JsonObject sample(ServerLevel level, BlockPos pos, int offset, int limit, long budgetNanos, Gate gate, java.util.function.BooleanSupplier externalInvalidation) {
        if (gate == null || offset < 0 || offset >= 21 || limit < 1 || limit > 21 || budgetNanos < 1)
            throw new IllegalArgumentException("invalid pagination/budget");
        if (!level.getServer().isSameThread()) throw new IllegalStateException("server thread required");
        JsonObject out = new JsonObject();
        out.addProperty("schema_version",1);
        out.addProperty("tick",level.getGameTime());out.addProperty("source","neoforge_block_capability");
        String dimension=level.dimension().location().toString();
        if(dimension.length()>512){out.addProperty("status","error");out.addProperty("reason","dimension_id_too_long");return out;}
        out.addProperty("dimension",dimension);
        out.addProperty("x",pos.getX());out.addProperty("y",pos.getY());out.addProperty("z",pos.getZ());
        if (level.getServer().getLevel(level.dimension())!=level) { out.addProperty("status","unavailable");out.addProperty("reason","world_unavailable");return out; }
        if (!level.hasChunkAt(pos)) { out.addProperty("status","unavailable");out.addProperty("reason","chunk_unloaded");return out; }
        final var listenerActive=new java.util.concurrent.atomic.AtomicBoolean(true); final var capabilityChanged=new java.util.concurrent.atomic.AtomicBoolean();
        net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener listener=externalInvalidation==null?()->{if(!listenerActive.get())return false;capabilityChanged.set(true);return true;}:null;
        if(listener!=null)level.registerCapabilityListener(pos,listener);
        java.util.function.BooleanSupplier invalidated=externalInvalidation==null?capabilityChanged::get:externalInvalidation;
        try {
        var before=level.getBlockState(pos);var entity=level.getBlockEntity(pos);
        String blockIdentifier=BuiltInRegistries.BLOCK.getKey(before.getBlock()).toString();
        if(blockIdentifier.length()>512){out.addProperty("status","error");out.addProperty("reason","block_id_too_long");return out;}
        out.addProperty("block_id",blockIdentifier);
        String owner=BuiltInRegistries.BLOCK.getKey(before.getBlock()).getNamespace();
        JsonObject blockOwner=new JsonObject();blockOwner.addProperty("mod_id",owner);
        String ownerVersion=net.neoforged.fml.ModList.get().getModContainerById(owner).map(m->m.getModInfo().getVersion().toString()).orElse(null);
        if(ownerVersion==null || ownerVersion.length()>128){blockOwner.add("version",JsonNull.INSTANCE);if(ownerVersion!=null)blockOwner.addProperty("version_status","identifier_too_long");}else blockOwner.addProperty("version",ownerVersion);
        blockOwner.addProperty("identity_scope","block_registry_not_capability_provider");out.add("block_owner",blockOwner);
        if(entity==null)out.add("block_entity_type",JsonNull.INSTANCE);
        else {String type=BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()).toString();
            if(type.length()>512){out.add("block_entity_type",JsonNull.INSTANCE);out.addProperty("block_entity_type_status","identifier_too_long");}
            else out.addProperty("block_entity_type",type);}
        Direction[] sides={null,Direction.DOWN,Direction.UP,Direction.NORTH,Direction.SOUTH,Direction.WEST,Direction.EAST};
        JsonArray views=new JsonArray();long start=System.nanoTime();int i=offset;boolean changed=false;
        java.util.function.BooleanSupplier canContinue=()->System.nanoTime()-start<budgetNanos && !invalidated.getAsBoolean() && level.getServer().getLevel(level.dimension())==level && level.hasChunkAt(pos) && level.getBlockState(pos)==before && level.getBlockEntity(pos)==entity;
        for(;i<21 && i<offset+limit;i++) {
            if(!canContinue.getAsBoolean())break;
            JsonObject v=new JsonObject(); Direction side=sides[i/3];int kind=i%3;
            if(side==null)v.add("side",JsonNull.INSTANCE);else v.addProperty("side",side.getName());
            v.addProperty("kind",kind==0?"item":kind==1?"fluid":"energy");
            v.addProperty("shared_storage_identity","unknown");
            String kindName=kind==0?"item":kind==1?"fluid":"energy";
            String blockId=BuiltInRegistries.BLOCK.getKey(before.getBlock()).toString();
            if (!gate.allow(blockId,kindName,side)) { v.addProperty("status","policy_denied");v.addProperty("reason",gate.denialReason()); views.add(v); continue; }
            long viewStart=System.nanoTime(); boolean[] success={true};
            try {
                if(kind==0){var h=level.getCapability(Capabilities.ItemHandler.BLOCK,pos,side);if(h==null)v.addProperty("status","unavailable");else {
                    v.addProperty("status","available");JsonArray a=new JsonArray();v.add("contents",a);
                    if(!canContinue.getAsBoolean()){v.addProperty("truncated",true);v.add("slots",JsonNull.INSTANCE);}
                    else {int n=h.getSlots();if(n<0)throw new IllegalStateException("invalid slot count");v.addProperty("slots",n);v.addProperty("truncated",n>16);
                        for(int j=0;j<Math.min(n,16);j++){if(!canContinue.getAsBoolean()){v.addProperty("truncated",true);break;}
                            JsonObject e=new JsonObject();e.addProperty("slot",j);try{var st=h.getStackInSlot(j);String itemId=BuiltInRegistries.ITEM.getKey(st.getItem()).toString();if(itemId.length()>512)throw new IllegalStateException("item id too long");e.addProperty("id",itemId);e.addProperty("count",st.getCount());e.addProperty("status","available");}catch(RuntimeException ex){success[0]=false;e.addProperty("status","error");}a.add(e);}
                    }
                }}
                if(kind==1){var h=level.getCapability(Capabilities.FluidHandler.BLOCK,pos,side);if(h==null)v.addProperty("status","unavailable");else {
                    v.addProperty("status","available");JsonArray a=new JsonArray();v.add("contents",a);
                    if(!canContinue.getAsBoolean()){v.addProperty("truncated",true);v.add("tanks",JsonNull.INSTANCE);}
                    else {int n=h.getTanks();if(n<0)throw new IllegalStateException("invalid tank count");v.addProperty("tanks",n);v.addProperty("truncated",n>8);
                        for(int j=0;j<Math.min(n,8);j++){if(!canContinue.getAsBoolean()){v.addProperty("truncated",true);break;}
                            JsonObject e=new JsonObject();e.addProperty("tank",j);try{var f=h.getFluidInTank(j);String fluidId=BuiltInRegistries.FLUID.getKey(f.getFluid()).toString();if(fluidId.length()>512)throw new IllegalStateException("fluid id too long");e.addProperty("id",fluidId);e.addProperty("amount",f.getAmount());
                                if(!canContinue.getAsBoolean()){e.add("capacity",JsonNull.INSTANCE);e.addProperty("status","partial");v.addProperty("truncated",true);}
                                else {e.addProperty("capacity",h.getTankCapacity(j));e.addProperty("status","available");}
                            }catch(RuntimeException ex){success[0]=false;e.addProperty("status","error");}a.add(e);}
                    }
                }}
                if(kind==2){var h=level.getCapability(Capabilities.EnergyStorage.BLOCK,pos,side);if(h==null)v.addProperty("status","unavailable");else {
                    v.addProperty("unit","FE");
                    if(!canContinue.getAsBoolean()){v.addProperty("status","partial");v.add("stored",JsonNull.INSTANCE);v.add("capacity",JsonNull.INSTANCE);}
                    else {v.addProperty("stored",h.getEnergyStored());if(!canContinue.getAsBoolean()){v.addProperty("status","partial");v.add("capacity",JsonNull.INSTANCE);}else {v.addProperty("status","available");v.addProperty("capacity",h.getMaxEnergyStored());}}
                }}
            } catch(RuntimeException ex){success[0]=false;v=new JsonObject();v.addProperty("kind",kind==0?"item":kind==1?"fluid":"energy");if(side==null)v.add("side",JsonNull.INSTANCE);else v.addProperty("side",side.getName());v.addProperty("status","error");v.addProperty("reason","provider_or_getter_error");}
            gate.observe(blockId,kindName,side,System.nanoTime()-viewStart,success[0],invalidated.getAsBoolean());
            views.add(v);
            if(invalidated.getAsBoolean() || !level.hasChunkAt(pos) || level.getBlockState(pos)!=before || level.getBlockEntity(pos)!=entity){i++;changed=true;out.addProperty("consistency",invalidated.getAsBoolean()?"capability_invalidated":"changed_during_sample");break;}
        }
        if(invalidated.getAsBoolean() || level.getServer().getLevel(level.dimension())!=level || !level.hasChunkAt(pos) || level.getBlockState(pos)!=before || level.getBlockEntity(pos)!=entity){changed=true;out.addProperty("consistency",invalidated.getAsBoolean()?"capability_invalidated":"changed_during_sample");}
        out.add("views",views);out.addProperty("elapsed_ns",System.nanoTime()-start);out.addProperty("budget_ns",budgetNanos);out.addProperty("attempted",i-offset);out.addProperty("status",changed?"invalidated":i<21?"partial":"complete");if(i<21 && !changed)out.addProperty("next_offset",i);
        out.addProperty("budget_semantics","soft; cannot interrupt an in-progress provider");return out;
        } finally { listenerActive.set(false); java.lang.ref.Reference.reachabilityFence(listener); }
    }
}
*///?}
