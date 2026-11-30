package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.compatibility.SnapshotCache;
import java.lang.ref.WeakReference;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.ICapabilityInvalidationListener;
*///?}

/** One bounded cached snapshot, with explicit world and device validation on every read. */
//? if <1.21.2 {
/*final class ProbeSnapshot implements AutoCloseable {
    private final WeakReference<ServerLevel> level; private final BlockPos pos;
    private final BlockState state; private final WeakReference<BlockEntity> entity; private final boolean hadEntity;
    private final SnapshotCache cache; private final ICapabilityInvalidationListener listener;
    private final long createdNanos;
    private volatile boolean active=true; private final java.util.concurrent.atomic.AtomicLong generation=new java.util.concurrent.atomic.AtomicLong();
    ProbeSnapshot(ServerLevel level,BlockPos pos,Supplier<byte[]> sample,long now,long ttlNanos,long byteLimit) {
        if(!level.getServer().isSameThread() || level.getServer().getLevel(level.dimension())!=level || !level.hasChunkAt(pos))throw new IllegalArgumentException();
        this.level=new WeakReference<>(level);this.pos=pos.immutable();this.state=level.getBlockState(pos);
        BlockEntity be=level.getBlockEntity(pos);this.entity=new WeakReference<>(be);this.hadEntity=be!=null;
        this.cache=new SnapshotCache(1,byteLimit,ttlNanos);
        this.createdNanos=now;
        this.listener=()->{if(!active)return false;generation.incrementAndGet();return true;};
        level.registerCapabilityListener(this.pos,listener);
        try {
            byte[] data=sample.get();
            boolean valid=level.hasChunkAt(pos);
            if(valid){BlockEntity current=level.getBlockEntity(pos);valid=level.getBlockState(pos)==state && (hadEntity ? entity.get()!=null && entity.get()==current : current==null);}
            if(!valid || generation.get()!=0 || !cache.put("snapshot",0,now,data))throw new IllegalStateException("snapshot changed or exceeded limit");
        } catch(RuntimeException | Error ex) { close(); throw ex; }
    }
    Optional<byte[]> read(long now) {
        ServerLevel world=level.get();
        if(!active || world==null){close();return Optional.empty();}
        if(!world.getServer().isSameThread())throw new IllegalStateException("server thread required");
        boolean valid=world.getServer().getLevel(world.dimension())==world && world.hasChunkAt(pos);
        if(valid){BlockEntity current=world.getBlockEntity(pos);valid=world.getBlockState(pos)==state && (hadEntity ? entity.get()!=null && entity.get()==current : current==null);}
        long before=generation.get();Optional<byte[]> result=cache.get("snapshot",before,now,valid);
        if(generation.get()!=before){cache.clear();result=Optional.empty();}
        if(result.isEmpty())close();
        java.lang.ref.Reference.reachabilityFence(listener);return result;
    }
    @Override public void close(){active=false;cache.clear();}
    long ageNanos(long now){return Math.max(0,now-createdNanos);}
    boolean belongsTo(ServerLevel world){return level.get()==world;}
    boolean belongsToChunk(ServerLevel world,int x,int z){return belongsTo(world) && (pos.getX()>>4)==x && (pos.getZ()>>4)==z;}
}
*///?}
