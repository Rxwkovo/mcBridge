package dev.mcpfabric.nav;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NavGuidanceTest {
	@Test
	void jumpAndStepUpDigGateOnY() {
		// Still at prevY=64 while horizontally close to nodeY=65 -> must NOT advance.
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.JUMP, 64, 65, 64.0, 0.1, true));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.JUMP, 64, 65, 64.5, 0.2, false));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.DIG, 64, 65, 64.0, 0.1, true));
		// Once on top of the higher block -> advances.
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.JUMP, 64, 65, 65.0, 0.3, true));
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.DIG, 64, 65, 65.0, 0.3, true));
	}

	@Test
	void fallAndStepDownDigGateOnYAndSettled() {
		// At top edge (y=64) or mid-air (y=61.5) above nodeY=60 -> must NOT advance.
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.FALL, 64, 60, 64.0, 0.2, true));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.FALL, 64, 60, 61.5, 0.2, false));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.FALL, 64, 60, 60.1, 0.2, false));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.DIG, 64, 63, 64.0, 0.2, true));
		// Landed at nodeY -> advances.
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.FALL, 64, 60, 60.0, 0.2, true));
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.DIG, 64, 63, 63.0, 0.2, true));
	}

	@Test
	void swimRiseAndFlatWalkGateOnY() {
		// Underwater swim straight up (horiz == 0): must wait until player reaches nodeY.
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.SWIM, 60, 61, 60.0, 0.0, true));
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.SWIM, 60, 61, 60.8, 0.0, true));

		// Flat walk / door: advances on same Y, rejects wrong Y or far horizontal distance.
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.WALK, 64, 64, 64.0, 0.4, true));
		assertTrue(NavGuidance.canAdvanceWalk(NavPlanner.Move.DOOR, 64, 64, 64.0, 0.4, true));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.WALK, 64, 64, 66.0, 0.2, true));
		assertFalse(NavGuidance.canAdvanceWalk(NavPlanner.Move.WALK, 64, 64, 64.0, 0.6, true));
	}
}
