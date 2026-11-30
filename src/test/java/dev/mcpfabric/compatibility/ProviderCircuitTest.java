package dev.mcpfabric.compatibility;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ProviderCircuitTest {
    @Test void tripsOnRepeatedSlowAndInvalidatedCallsThenRecovers() {
        var c = new ProviderCircuit(2, 20, 100);
        c.observe(1, 20, true, false); assertFalse(c.allowed(2));
        assertFalse(c.allowed(0)); assertTrue(c.allowed(101));
        c.observe(102, 1, true, true); assertTrue(c.allowed(103));
        c.observe(103, 1, false, false); assertFalse(c.allowed(150)); assertTrue(c.allowed(203));
        c.observe(204, 1, true, false); assertTrue(c.allowed(205));
    }
}
