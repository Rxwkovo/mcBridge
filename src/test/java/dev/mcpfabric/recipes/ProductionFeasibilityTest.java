package dev.mcpfabric.recipes;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static dev.mcpfabric.recipes.ProductionFeasibility.*;
import static org.junit.jupiter.api.Assertions.*;

class ProductionFeasibilityTest {
	@Test void heatRulesDistinguishPassiveAndSuperheated() {
		assertEquals(Outcome.blocked, heat("HEATED", "SMOULDERING"));
		assertEquals(Outcome.satisfied, heat("HEATED", "FADING"));
		assertEquals(Outcome.blocked, heat("SUPERHEATED", "KINDLED"));
		assertEquals(Outcome.satisfied, heat("SUPERHEATED", "SEETHING"));
		assertEquals(Outcome.unknown, heat("HEATED", "modded_unknown"));
		assertEquals(Outcome.unknown, heat(null, "KINDLED"));
	}

	@Test void establishedBlockerTakesPrecedenceAndUnknownIsNotFeasible() {
		var power = new Check("power", Outcome.satisfied, "test", "meets_speed", null, Map.of());
		var output = new Check("output", Outcome.unknown, "test", "unverified", null, Map.of());
		var heat = new Check("heat", Outcome.blocked, "test", "unheated", null, Map.of());
		assertEquals(Status.unknown, summarize(List.of()));
		assertEquals(Status.unknown, summarize(List.of(output)));
		assertEquals(Status.partial, summarize(List.of(power, output)));
		assertEquals(Status.infeasible, summarize(List.of(heat, power, output)));
	}

	@Test void millingRetainsAlternateMachineButRejectsUnverifiedDecoderContract() {
		assertEquals(List.of("millstone", "crushing_wheels"), MachineSemantics.requirement("create:milling").alternatives()
			.stream().map(MachineSemantics.Machine::category).toList());
		assertFalse(MachineSemantics.nativeContract(new ProcessRecipe("mod:mill", "create:milling", "mod:serializer",
			"registered_extension", "exact", List.of(), List.of(new ProcessRecipe.Output("item:test:dust", 1, 1.0)), List.of())));
	}
}
