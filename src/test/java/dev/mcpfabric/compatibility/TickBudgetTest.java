package dev.mcpfabric.compatibility;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TickBudgetTest {
    @Test void overrunsStopFurtherCallsUntilNextTick() {
        var budget=new TickBudget(3,10);
        assertTrue(budget.mayStart(1)); budget.record(1,1,21);
        assertFalse(budget.mayStart(1)); assertEquals(0,budget.remainingNanos());
        assertTrue(budget.mayStart(2)); budget.record(2,3,1);
        assertFalse(budget.mayStart(2));
    }
}
