package dev.mcpfabric.recipes;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FactoryPlannerTest {
	private static final String BRASS = "item:create:brass_ingot", COPPER = "item:minecraft:copper_ingot", ZINC = "item:create:zinc_ingot";
	private static final ProcessRecipe MIX = new ProcessRecipe("create:mixing/brass_ingot", "create:mixing", "create:mixing",
		"create-6.0.10", "partial", List.of(new ProcessRecipe.Input(List.of(COPPER), 1, "ingredient"),
		new ProcessRecipe.Input(List.of(ZINC), 1, "ingredient")), List.of(new ProcessRecipe.Output(BRASS, 2, 1.0)),
		List.of("native_timing"), Map.of("machine_recipe_contract","create_6.0.10_native","heat","HEATED"), List.of());

	private static FactoryPlanner.Request request(Map<String,String> routes) {
		return new FactoryPlanner.Request(new FactoryPlanner.Goal(BRASS, 100, "minute", 60), 2, 64, 0, 4,
			routes, Map.of(), Map.of(COPPER, 4L), List.of(), List.of(), 1024.0, null);
	}

	@Test void planUsesDecodedDeclaredAmountsAndKeepsUnmeasuredCapacityUnknown() {
		var graph = new ProductionGraph(7, List.of(MIX));
		var req = request(Map.of(BRASS, MIX.id(), COPPER, MaterialPlanner.EXTERNAL, ZINC, MaterialPlanner.EXTERNAL));
		var result = FactoryPlanner.plan(graph, "7", "ready", req, () -> false);
		var candidate = result.candidates().getFirst();
		assertEquals(50L, candidate.stages().getFirst().intervalBatches());
		assertEquals(50L, candidate.immediateInputBill().get(ZINC));
		assertEquals(46L, candidate.externalNetRequirement().get(COPPER));
		assertEquals("HEATED", candidate.stages().getFirst().process().getFirst().heat());
		assertTrue(candidate.checks().stream().anyMatch(c -> c.id().equals("machine_capacity") && c.state().equals("unknown")));
		assertEquals("partial_compute_budget", FactoryPlanner.plan(graph, "7", "ready", req, () -> true).status());
	}

	@Test void plannerJobsRecheckOwnerAndExplicitRevocationAndReleaseQuota() {
		var allowed = new AtomicBoolean(true);
		var graph = new ProductionGraph(7, List.of(MIX));
		try (var jobs = new FactoryPlanJobs()) {
			var first = jobs.start("one", "7", "ready", graph, request(Map.of()), 1, allowed::get);
			assertNotNull(first);
			assertNotNull(jobs.start("one", "7", "ready", graph, request(Map.of()), 1, allowed::get));
			assertNotNull(jobs.start("two", "7", "ready", graph, request(Map.of()), 1, ()->true));
			assertNotNull(jobs.start("two", "7", "ready", graph, request(Map.of()), 1, ()->true));
			assertNull(jobs.start("three", "7", "ready", graph, request(Map.of()), 1, ()->true));
			assertEquals("unavailable_or_expired", jobs.read("two",first,2,()->true).get("status").getAsString());
			allowed.set(false);
			jobs.expire(2);
			assertNotNull(jobs.start("three", "7", "ready", graph, request(Map.of()), 2, ()->true));
			assertEquals("unavailable_or_expired", jobs.read("one",first,2,()->true).get("status").getAsString());
			jobs.invalidate();
			assertEquals("unavailable_or_expired", jobs.read("one",first,2,()->true).get("status").getAsString());
		}
	}
}
