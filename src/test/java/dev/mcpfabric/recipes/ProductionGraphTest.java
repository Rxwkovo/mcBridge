package dev.mcpfabric.recipes;

import org.junit.jupiter.api.Test;
import java.util.List;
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
}
