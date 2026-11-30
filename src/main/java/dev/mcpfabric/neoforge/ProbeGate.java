package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.compatibility.ProviderCircuit;
import dev.mcpfabric.compatibility.ProviderPolicy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.LongSupplier;
import net.minecraft.core.Direction;
*///?}

/** The block's owning mod is not proof of capability-provider identity. */
//? if <1.21.2 {
/*final class ProbeGate implements UniversalCapabilityProbe.Gate {
    private final ProviderPolicy policy; private final boolean batch;
    private final Function<String,String> versionForBlockMod; private final LongSupplier clock;
    private record CircuitKey(ProviderPolicy.Key policy,Direction side,boolean wholeCapability) {}
    private static final class CircuitEntry { final ProviderCircuit circuit=new ProviderCircuit(2,5_000_000L,30_000_000_000L); long used; }
    private final Map<CircuitKey,CircuitEntry> circuits=new HashMap<>();
    private final int maxCircuits;
    private String lastDenial="policy_unavailable";
    ProbeGate(ProviderPolicy policy, boolean batch, Function<String,String> versionForBlockMod, LongSupplier clock, int maxCircuits) {
        if(maxCircuits<1)throw new IllegalArgumentException();
        this.policy=policy;this.batch=batch;this.versionForBlockMod=versionForBlockMod;this.clock=clock;this.maxCircuits=maxCircuits;
    }
    private ProviderPolicy.Key key(String block,String kind) {
        String mod=block.contains(":") ? block.substring(0,block.indexOf(':')) : "minecraft";
        String version=versionForBlockMod.apply(mod);
        return new ProviderPolicy.Key(mod,version==null?"unknown":version,block,kind);
    }
    public boolean allow(String block,String kind,Direction side) {
        // NeoForge block capability APIs do not identify which mod registered a provider.
        // Thus unverified providers cannot be promoted to batch based on block ownership.
        if(batch){lastDenial="batch_provider_identity_unverified";return false;}
        ProviderPolicy.Key k;try{k=key(block,kind);}catch(RuntimeException invalid){lastDenial="invalid_provider_identity";return false;}
        if(!policy.permits(k,false)){lastDenial="disabled_by_policy";return false;}
        long now=clock.getAsLong();var groupKey=new CircuitKey(k,null,true);var group=circuits.get(groupKey);
        if(group==null){
            if(circuits.size()>=maxCircuits)circuits.entrySet().removeIf(e->now>=e.getValue().used && now-e.getValue().used>=60_000_000_000L && e.getValue().circuit.allowed(now));
            if(circuits.size()>=maxCircuits){lastDenial="circuit_capacity";return false;}group=new CircuitEntry();circuits.put(groupKey,group);
        }
        group.used=now;if(!group.circuit.allowed(now)){lastDenial="slow_capability_circuit_open";return false;}
        var circuitKey=new CircuitKey(k,side,false);var c=circuits.get(circuitKey);
        if(c==null){
            if(circuits.size()>=maxCircuits)circuits.entrySet().removeIf(e->now>=e.getValue().used && now-e.getValue().used>=60_000_000_000L && e.getValue().circuit.allowed(now));
            if(circuits.size()>=maxCircuits){lastDenial="circuit_capacity";return false;}c=new CircuitEntry();circuits.put(circuitKey,c);
        }
        c.used=now;boolean allowed=c.circuit.allowed(now);if(!allowed)lastDenial="circuit_open";return allowed;
    }
    public void observe(String block,String kind,Direction side,long elapsed,boolean success,boolean invalidated) {
        var k=key(block,kind);long now=clock.getAsLong();
        var c=circuits.get(new CircuitKey(k,side,false));if(c!=null)c.circuit.observe(now,elapsed,success,invalidated);
        if(elapsed<0 || elapsed>=5_000_000L){var group=circuits.get(new CircuitKey(k,null,true));if(group!=null)group.circuit.observe(now,elapsed,true,false);}
    }
    int trackedCircuits(){return circuits.size();}
    @Override public String denialReason(){return lastDenial;}
}
*///?}
