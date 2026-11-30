package dev.mcpfabric.recipes;

/** Same-device clock comparison. The lease verifies identity, epoch and tick ordering first. */
public final class ExecutionEvidence {
	public static final String SCHEMA = "mechagent:execution_evidence/v1";
	private ExecutionEvidence() {}

	public static String progression(long earlierTick, int earlierRemaining, long tick, int remaining) {
		if (tick <= earlierTick || tick - earlierTick > 8 || earlierRemaining < 1 || remaining < 1) return "unknown";
		if (remaining < earlierRemaining) return "advanced";
		if (remaining > earlierRemaining) return "reset_or_new_batch";
		return tick == earlierTick + 1 ? "unchanged_in_observed_tick" : "unknown";
	}
}
