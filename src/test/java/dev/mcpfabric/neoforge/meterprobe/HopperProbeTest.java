package dev.mcpfabric.neoforge.meterprobe;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HopperProbeTest {
	@Test void acceptsOnlyLiveVerifiedRuntimeWhitelist() {
		assertTrue(HopperProbe.supports("1.21.1", "6.0.10", "21.1.248"));
		for (int patch = 0; patch <= 9; patch++) {
			assertFalse(HopperProbe.supports("1.21.1", "6.0." + patch, "21.1.248"));
		}
		assertFalse(HopperProbe.supports("1.21.1", "6.0.11", "21.1.248"));
		assertFalse(HopperProbe.supports("1.21.1", "6.0.10", "21.1.247"));
		assertFalse(HopperProbe.supports("1.21.1", "6.0.10", "21.1.249"));
		assertFalse(HopperProbe.supports("26.1", "6.0.10", "21.1.248"));
		assertFalse(HopperProbe.supports(null, "6.0.10", "21.1.248"));
		assertFalse(HopperProbe.supports("1.21.1", null, "21.1.248"));
		assertFalse(HopperProbe.supports("1.21.1", "6.0.10", null));
	}
}
