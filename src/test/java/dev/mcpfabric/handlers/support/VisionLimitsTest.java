package dev.mcpfabric.handlers.support;

import dev.mcpfabric.bridge.RpcException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VisionLimitsTest {
	@Test
	void legalBoundariesAreAccepted() throws RpcException {
		assertEquals(1, VisionLimits.findBlocksRadius(1));
		assertEquals(128, VisionLimits.findBlocksRadius(128));
		assertEquals(1, VisionLimits.findBlocksMaxResults(1));
		assertEquals(1024, VisionLimits.findBlocksMaxResults(1024));

		assertEquals(0.1, VisionLimits.raycastMaxDistance(0.1));
		assertEquals(256.0, VisionLimits.raycastMaxDistance(256.0));

		assertEquals(1.0, VisionLimits.entitiesRadius(1.0));
		assertEquals(256.0, VisionLimits.entitiesRadius(256.0));
		assertEquals(1, VisionLimits.entitiesMaxResults(1));
		assertEquals(1000, VisionLimits.entitiesMaxResults(1000));

		assertEquals(1.0, VisionLimits.sceneMaxDistance(1.0));
		assertEquals(128.0, VisionLimits.sceneMaxDistance(128.0));
		assertEquals(1, VisionLimits.sceneRayColumns(1));
		assertEquals(33, VisionLimits.sceneRayColumns(33));
		assertEquals(1, VisionLimits.sceneRayRows(1));
		assertEquals(33, VisionLimits.sceneRayRows(33));

		assertEquals(256, VisionLimits.filterCount(256, "types"));
		assertEquals(32768L, RegionCursor.volume(32, 32, 32, VisionLimits.MAX_FILL_VOLUME));
	}

	@Test
	void extremeAndOutOfRangeParametersAreRejected() {
		for (int bad : new int[] {0, -1, 129, 50_000, Integer.MAX_VALUE}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.findBlocksRadius(bad)).code());
		}
		for (int bad : new int[] {0, -10, 1025, Integer.MAX_VALUE}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.findBlocksMaxResults(bad)).code());
		}
		for (double bad : new double[] {0.0, -5.0, 0.09, 256.1, 1e9, Double.NaN, Double.POSITIVE_INFINITY}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.raycastMaxDistance(bad)).code());
		}
		for (double bad : new double[] {0.0, -1.0, 0.99, 256.1, 1e9, Double.NaN, Double.NEGATIVE_INFINITY}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.entitiesRadius(bad)).code());
		}
		for (int bad : new int[] {0, -1, 1001, Integer.MAX_VALUE}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.entitiesMaxResults(bad)).code());
		}
		for (double bad : new double[] {0.0, 0.99, -1.0, 128.1, 1e9, Double.NaN, Double.POSITIVE_INFINITY}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.sceneMaxDistance(bad)).code());
		}
		for (int bad : new int[] {0, -1, 34, 1_000_000}) {
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.sceneRayColumns(bad)).code());
			assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.sceneRayRows(bad)).code());
		}
		assertEquals("bad_request", assertThrows(RpcException.class, () -> VisionLimits.filterCount(257, "blockIds")).code());
		assertThrows(IllegalArgumentException.class, () -> RegionCursor.volume(33, 32, 32, VisionLimits.MAX_FILL_VOLUME));
		assertThrows(IllegalArgumentException.class, () -> RegionCursor.volume(1_000_000, 1_000_000, 1_000_000, VisionLimits.MAX_FILL_VOLUME));
	}
}
