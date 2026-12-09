package dev.mcpfabric.bridge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AeroReadAccessTest {
	@Test void readOnlyAeroTelemetryAllowedAndWritePrimitivesDenied() {
		for (String method : new String[]{
				"experimental.aeroCatalog",
				"experimental.aeroSublevels",
				"experimental.aeroSublevelState",
				"experimental.aeroTrace"
		}) {
			assertTrue(ReadAccess.allowed(method), method);
			assertTrue(AccessPolicy.allowed("READ_ONLY", false, method), method);
			assertTrue(AccessPolicy.allowed("REGION_BUILD", false, method), method);
		}
		for (String blocked : new String[]{
				"aero.test.freeze",
				"aero.test.impulse",
				"aero.assemble",
				"aero.configurePart",
				"aero.control"
		}) {
			assertFalse(ReadAccess.allowed(blocked), blocked);
			assertFalse(AccessPolicy.allowed("READ_ONLY", true, blocked), blocked);
			assertFalse(AccessPolicy.allowed("REGION_BUILD", true, blocked), blocked);
		}
	}
}
