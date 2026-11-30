package dev.mcpfabric.compatibility;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ProviderPolicyTest {
    @Test void trustIsExactAndUnknownNeverRunsInBatch() {
        var key=new ProviderPolicy.Key("mod","1","mod:machine","item");
        var policy=new ProviderPolicy(Map.of(key,ProviderPolicy.Decision.BATCH));
        assertTrue(policy.permits(key,true));
        var newer=new ProviderPolicy.Key("mod","2","mod:machine","item");
        assertTrue(policy.permits(newer,false)); assertFalse(policy.permits(newer,true));
        var denied=new ProviderPolicy(Map.of(key,ProviderPolicy.Decision.DISABLED));
        assertFalse(denied.permits(key,false));
        assertThrows(IllegalArgumentException.class,()->new ProviderPolicy.Key("mod","1","x".repeat(513),"item"));
    }
}
