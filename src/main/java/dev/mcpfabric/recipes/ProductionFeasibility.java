package dev.mcpfabric.recipes;

import java.util.List;
import java.util.Map;

/** Evidence aggregation only. A positive precondition never implies processing or execution authority. */
public final class ProductionFeasibility {
	public static final String SCHEMA = "mechagent:production_feasibility/v1";
	public enum Status { feasible, infeasible, unknown, partial, unsupported }
	public enum Outcome { satisfied, blocked, unknown }
	public record Point(String dimension, int x, int y, int z, long sampleTick, long observedAtMs) {}
	public record Check(String condition, Outcome outcome, String source, String reason,
			Point position, Map<String, Object> observed) {
		public Check { observed = Map.copyOf(observed); }
	}

	private ProductionFeasibility() {}

	public static Status summarize(List<Check> evidence) {
		if (evidence.stream().anyMatch(check -> check.outcome() == Outcome.blocked)) return Status.infeasible;
		boolean satisfied = evidence.stream().anyMatch(check -> check.outcome() == Outcome.satisfied);
		if (!satisfied) return Status.unknown;
		return evidence.stream().anyMatch(check -> check.outcome() == Outcome.unknown) ? Status.partial : Status.feasible;
	}

	public static Outcome heat(String required, String actual) {
		if ("NONE".equals(required)) return Outcome.satisfied;
		if (actual == null || !List.of("NONE", "SMOULDERING", "FADING", "KINDLED", "SEETHING").contains(actual))
			return Outcome.unknown;
		return switch (required == null ? "" : required) {
			case "HEATED" -> List.of("FADING", "KINDLED", "SEETHING").contains(actual) ? Outcome.satisfied : Outcome.blocked;
			case "SUPERHEATED" -> "SEETHING".equals(actual) ? Outcome.satisfied : Outcome.blocked;
			default -> Outcome.unknown;
		};
	}
}
