package dev.mcpfabric.recipes;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MaterialProvenanceTest {
	private final MaterialProvenance.Resource brass = new MaterialProvenance.Resource("item", "create:brass_ingot", "native_default_unpatched", "items");

	@Test void directReceiptAtAMergeDoesNotInventUniqueOrigin() {
		var log = new MaterialProvenance.Ledger(16);
		var first = log.append(1, "produced", "committed", 0, -1, brass, 2, 2, null, "local-A", "test");
		log.append(2, "transfer", "committed", 0, 2, brass, 2, 2, first.sequence(), "local-A", "test");
		var later = log.append(3, "transfer", "committed", 2, 3, brass, 2, 2, null, null, "test");
		assertEquals("unknown", log.ancestry(later).status());
		assertEquals(2, log.ancestry(later).unattributedQuantity());
		log.append(4, "produced", "committed", 1, -1, brass, 2, 2, null, "local-B", "test");
		log.append(4, "transfer", "committed", 1, 2, brass, 2, 2, null, null, "test");
		var merged = log.append(5, "transfer", "partial", 2, 4, brass, 4, 1, null, null, "test");
		assertEquals("ambiguous", log.ancestry(merged).status());
		assertEquals(java.util.List.of(0, 1), log.ancestry(merged).candidateOrigins());
		assertEquals(0, log.ancestry(merged).confirmedQuantity());
		assertEquals(1, log.ancestry(merged).unattributedQuantity());
		assertEquals(0, log.balance(2, brass, 0, 1).unexplainedResidual());
		assertEquals(1, log.balance(2, brass, 0, 2).unexplainedResidual());
	}

	@Test void pageFenceAndLostParentRemainExplicit() {
		var log = new MaterialProvenance.Ledger(2);
		var p = log.append(1, "produced", "committed", 0, -1, brass, 2, 2, null, "batch", "test");
		var receipt = log.append(2, "transfer", "partial", 0, 1, brass, 2, 1, p.sequence(), "batch", "test");
		assertEquals("provenance_confirmed", log.ancestry(receipt).status());
		var first = log.page(0, 2, 1);
		assertEquals(1L, first.nextAfter());
		log.append(3, "transfer", "rejected", 1, 2, brass, 2, 0, null, null, "test");
		assertEquals("unknown", log.ancestry(receipt).status());
		assertFalse(log.page(1, 2, 1).truncated());
		assertEquals(java.util.List.of(new MaterialProvenance.Gap(1, 1)), log.page(0, 2, 1).coverage().gaps());
		assertEquals(java.util.List.of(receipt), log.page(1, 2, 1).events());
	}

	@Test void positionalGapsAndIndependentNativeProofAreSeparatedFromPathCoverage() {
		var log = new MaterialProvenance.Ledger(8);
		var produced = log.append(1, "produced", "committed", 0, -1, brass, 2, 2, null, "local", "test");
		log.omitted();
		var receipt = log.append(2, "transfer", "committed", 0, 1, brass, 2, 2, produced.sequence(), "local", "test");
		log.append(3, "transfer", "partial", 1, 2, brass, 2, 1, null, null, "test");
		log.omitted();
		log.omitted();
		var tail = log.append(4, "transfer", "committed", 1, 3, brass, 1, 1, null, null, "test");
		assertEquals("independent_native_identity", log.ancestry(receipt).dependencyCoverage());
		assertTrue(log.ancestry(receipt).incompleteHistory());
		assertEquals("missing_events_can_affect_ancestry", log.ancestry(tail).dependencyCoverage());
		var path = log.path(java.util.List.of(0, 1, 2), tail.sequence());
		assertEquals("all_legs_observed", path.status());
		assertEquals("unknown", path.lotContinuity());
		assertEquals(java.util.List.of(new MaterialProvenance.Gap(2, 2), new MaterialProvenance.Gap(5, 6)), path.coverage().gaps());
		assertEquals(3, path.coverage().missingEvents());
	}
}
