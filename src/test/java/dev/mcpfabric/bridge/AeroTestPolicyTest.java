package dev.mcpfabric.bridge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AeroTestPolicyTest {
	private static final List<String> TEST_PRIMITIVE_METHODS = List.of(
			"experimental.aeroTestAssemble",
			"experimental.aeroTestFreeze",
			"experimental.aeroTestImpulse",
			"experimental.aeroTestControl",
			"experimental.aeroTestRemove");

	@Test void testPrimitivesAreExcludedFromReadAndRegionBuildModes() {
		for (String method : TEST_PRIMITIVE_METHODS) {
			assertFalse(ReadAccess.allowed(method), method + " must never be in ReadAccess");
			assertFalse(AccessPolicy.allowed("READ_ONLY", false, method), method + " must fail closed in READ_ONLY");
			assertFalse(AccessPolicy.allowed("READ_ONLY", true, method), method + " must fail closed in READ_ONLY even with allowAdmin");
			assertFalse(AccessPolicy.allowed("REGION_BUILD", false, method), method + " must fail closed in REGION_BUILD");
			assertFalse(AccessPolicy.allowed("REGION_BUILD", true, method), method + " must fail closed in REGION_BUILD even with allowAdmin");
			assertFalse(AccessPolicy.allowed("ADMIN", false, method), method + " must fail closed in ADMIN with allowAdmin=false");
			assertTrue(AccessPolicy.allowed("ADMIN", true, method), method + " is allowed only in ADMIN with allowAdmin=true");
		}
	}
}
