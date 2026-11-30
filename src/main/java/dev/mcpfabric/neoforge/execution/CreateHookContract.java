package dev.mcpfabric.neoforge.execution;

import java.util.Set;

/** Pure predicates used during transformation, before runtime services exist. */
final class CreateHookContract {
	/** Only live-verified Create versions may enable production/execution Mixin hooks; never guess 6.0.0-6.0.9 or 26.1. */
	private static final Set<String> VERIFIED_CREATE_VERSIONS = Set.of("6.0.10");

	private CreateHookContract() {}

	static boolean supports(String minecraft, String create) {
		return "1.21.1".equals(minecraft) && create != null && VERIFIED_CREATE_VERSIONS.contains(create);
	}

	static boolean enabled(String mixin, boolean recipes, boolean feasibility, boolean execution,
			boolean provenance, boolean closure) {
		if (!recipes || !feasibility || !execution) return false;
		return switch (mixin) {
			case "dev.mcpfabric.neoforge.execution.BasinOperatorMixin",
				"dev.mcpfabric.neoforge.execution.BasinOutputMixin" -> true;
			case "dev.mcpfabric.neoforge.execution.ChuteLogisticsMixin",
				"dev.mcpfabric.neoforge.execution.BeltFunnelLogisticsMixin" -> provenance;
			case "dev.mcpfabric.neoforge.execution.FluidLogisticsMixin",
				"dev.mcpfabric.neoforge.execution.BeltDeliveryLogisticsMixin" -> provenance && closure;
			default -> false;
		};
	}
}
