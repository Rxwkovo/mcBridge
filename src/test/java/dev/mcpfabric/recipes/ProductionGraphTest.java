package dev.mcpfabric.recipes;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class ProductionGraphTest {
	private ProcessRecipe recipe(String id, List<String> inputs, String output, long count, double probability) {
		return new ProcessRecipe(id, "test:type", "test:serializer", "test", "exact",
			inputs.isEmpty() ? List.of() : List.of(new ProcessRecipe.Input(inputs, 1, "ingredient")),
			List.of(new ProcessRecipe.Output(output, count, probability)), List.of());
	}
	@Test void preservesRoutesAndIngredientAlternatives() {
		var a = recipe("a", List.of("item:iron", "item:copper"), "item:plate", 1, 1);
		var b = recipe("b", List.of("fluid:metal"), "item:plate", 2, 1);
		var graph = new ProductionGraph(3, List.of(b, a));
		assertEquals(List.of(a,b), graph.find("item:plate"));
		var result = graph.query("item:plate", 4, 100, () -> false);
		assertEquals(3, result.epoch()); assertEquals(2, result.routes().size());
		assertEquals(3, result.missing().size()); assertFalse(result.truncated());
	}
	@Test void cyclesBudgetsAndCancellationAreExplicit() {
		var graph = new ProductionGraph(1, List.of(recipe("a", List.of("item:b"), "item:a",1,1), recipe("b",List.of("item:a"),"item:b",1,1)));
		assertTrue(graph.query("item:a", 8, 20, () -> false).cycles().contains("item:a"));
		assertTrue(graph.query("item:a", 0, 20, () -> false).truncated());
		assertTrue(graph.query("item:a", 8, 20, () -> true).truncated());
		assertTrue(graph.query("item:a", 8, 1, () -> false).truncated());
	}
	@Test void batchesDoNotTurnChanceIntoGuaranteedProduction() {
		assertEquals(3L, ProductionGraph.batches(recipe("x",List.of(),"item:a",4,1), "item:a",9).batches());
		assertNull(ProductionGraph.batches(recipe("x",List.of(),"item:a",4,.5), "item:a",9).batches());
		assertEquals("probabilistic", ProductionGraph.batches(recipe("x",List.of(),"item:a",4,.5), "item:a",9).status());
		assertThrows(IllegalArgumentException.class, () -> new ProcessRecipe.Output("item:a", 1, Double.NaN));
	}

	@Test void reversibleCompressionDoesNotInvalidateIndependentProduction() {
		String part = "item:create:precision_mechanism", block = "item:create_compressed:mechanism_block";
		var pack = new ProcessRecipe("pack", "test:type", "test:serializer", "test", "exact",
			List.of(new ProcessRecipe.Input(List.of(part), 9, "ingredient")),
			List.of(new ProcessRecipe.Output(block, 1, 1.0)), List.of());
		var unpack = recipe("unpack", List.of(block), part, 9, 1);
		var independent = recipe("make", List.of("item:raw"), part, 1, 1);
		var graph = new ProductionGraph(1, List.of(pack, unpack, independent));
		assertEquals(List.of(List.of(part, block)), graph.query(part, 6, 50, () -> false).stronglyConnected());
		assertEquals("incomplete", MaterialPlanner.plan(graph, part, 10, Map.of(part, "unpack"), Map.of()).status());
		assertEquals(Map.of("item:raw", 10L), MaterialPlanner.plan(graph, part, 10, Map.of(part, "make"), Map.of()).rawInputs());
		assertEquals(Map.of(block, 2L), MaterialPlanner.plan(graph, part, 10,
			Map.of(part, "unpack", block, MaterialPlanner.EXTERNAL), Map.of()).rawInputs());
	}

	@Test void resumesLargeProducerListAtExplicitOffset() {
		var recipes = IntStream.range(0, 420).mapToObj(i -> recipe("producer" + i, List.of("item:raw"), "item:part", 1, 1)).toList();
		var graph = new ProductionGraph(7, recipes);
		var first = graph.query("item:part", 2, 128, () -> false);
		var resume = first.frontier().stream().filter(b -> b.resource().equals("item:part")).findFirst().orElseThrow();
		assertEquals("partial", first.traversalStatus());
		assertEquals(128, resume.producerOffset());
		var second = graph.query(resume.resource(), 2, 512, resume.producerOffset(), () -> false);
		assertEquals("complete_segment", second.traversalStatus());
		assertEquals(graph.find("item:part").stream().map(ProcessRecipe::id).toList(),
			java.util.stream.Stream.concat(first.routes().stream(), second.routes().stream()).map(ProductionGraph.Edge::recipe).toList());
	}

	@Test void sharedDeterministicOutputsChargeInputOnce() {
		var split = new ProcessRecipe("split", "test:type", "test:serializer", "test", "exact",
			List.of(new ProcessRecipe.Input(List.of("item:ore"), 2, "ingredient")),
			List.of(new ProcessRecipe.Output("item:a", 2, 1.0), new ProcessRecipe.Output("item:b", 3, 1.0),
				new ProcessRecipe.Output("fluid:waste", 50, 1.0)), List.of());
		var join = new ProcessRecipe("join", "test:type", "test:serializer", "test", "exact",
			List.of(new ProcessRecipe.Input(List.of("item:a"), 1, "ingredient"), new ProcessRecipe.Input(List.of("item:b"), 4, "ingredient")),
			List.of(new ProcessRecipe.Output("item:target", 1, 1.0)), List.of());
		var plan = MaterialPlanner.plan(new ProductionGraph(1, List.of(split, join)), "item:target", 1, Map.of(), Map.of());
		assertEquals("metadata_plan", plan.status());
		assertEquals(Map.of("split", 2L, "join", 1L), plan.recipeBatches());
		assertEquals(Map.of("item:ore", 4L), plan.rawInputs());
		assertEquals(Map.of("fluid:waste", 100L), plan.guaranteedCoproducts());
		assertEquals(3L, plan.surplus().get("item:a"));
	}

	@Test void preservesWorldAndEpochMetadata() {
		var graph = new ProductionGraph("world-alpha", 42L, List.of(recipe("r1", List.of("item:ore"), "item:ingot", 1, 1)));
		assertEquals("world-alpha", graph.world());
		assertEquals(42L, graph.epoch());
		assertEquals(42L, graph.query("item:ingot", 2, 10, () -> false).epoch());
	}
}
