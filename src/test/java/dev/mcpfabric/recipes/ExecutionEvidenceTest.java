package dev.mcpfabric.recipes;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ExecutionEvidenceTest {
	@Test void clocksDistinguishProgressFromResetAndDoNotTreatGapsAsPause() {
		assertEquals("advanced", ExecutionEvidence.progression(1, 20, 5, 17));
		assertEquals("reset_or_new_batch", ExecutionEvidence.progression(1, 3, 5, 17));
		assertEquals("unchanged_in_observed_tick", ExecutionEvidence.progression(1, 7, 2, 7));
		assertEquals("unknown", ExecutionEvidence.progression(1, 7, 5, 7));
		assertEquals("unknown", ExecutionEvidence.progression(1, 7, 1, 7));
		assertEquals("unknown", ExecutionEvidence.progression(1, 7, 2, -1));
		assertEquals("unknown", ExecutionEvidence.progression(1, 7, 12, 1));
	}
}
