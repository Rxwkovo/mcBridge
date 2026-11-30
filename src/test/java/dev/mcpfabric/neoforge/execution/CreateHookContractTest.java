package dev.mcpfabric.neoforge.execution;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreateHookContractTest {
	private static final String PREFIX = "dev.mcpfabric.neoforge.execution.";

	@Test void selectsOnlyTheAuditedVersionPair() {
		assertTrue(CreateHookContract.supports("1.21.1", "6.0.10"));
		for (int patch = 0; patch <= 9; patch++)
			assertFalse(CreateHookContract.supports("1.21.1", "6.0." + patch));
		for (String create : new String[]{null, "6.0.11", "6.0.10-beta", "6.0.10+local", "26.1"})
			assertFalse(CreateHookContract.supports("1.21.1", create));
		for (String minecraft : new String[]{null, "1.20.1", "1.21", "1.21.2", "26.1"})
			assertFalse(CreateHookContract.supports(minecraft, "6.0.10"));
	}

	@Test void everyHookRequiresItsCompleteFlagGroup() {
		for (int flags = 0; flags < 32; flags++) {
			boolean recipes = (flags & 1) != 0, feasibility = (flags & 2) != 0, execution = (flags & 4) != 0;
			boolean provenance = (flags & 8) != 0, closure = (flags & 16) != 0;
			String[] hooks = {"BasinOperatorMixin", "BasinOutputMixin", "ChuteLogisticsMixin", "BeltFunnelLogisticsMixin",
				"FluidLogisticsMixin", "BeltDeliveryLogisticsMixin", "UnregisteredMixin"};
			int[] required = {7, 7, 15, 15, 31, 31, 63};
			for (int i = 0; i < hooks.length; i++)
				assertEquals((flags & required[i]) == required[i],
					CreateHookContract.enabled(PREFIX + hooks[i], recipes, feasibility, execution, provenance, closure),
					hooks[i] + " flags=" + flags);
		}
	}
}
