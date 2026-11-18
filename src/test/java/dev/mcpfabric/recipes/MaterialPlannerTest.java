package dev.mcpfabric.recipes;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class MaterialPlannerTest {
	private ProcessRecipe recipe(String name,String output,int count,String... inputs) {
		return new ProcessRecipe(name,"test:type","test:serializer","test","exact",Arrays.stream(inputs).map(i->new ProcessRecipe.Input(List.of(i),1,"ingredient")).toList(),List.of(new ProcessRecipe.Output(output,count,1.0)),List.of());
	}
	@Test void sharedIntermediateIsRoundedAfterCombiningDemands() {
		var graph=new ProductionGraph(1,List.of(recipe("root","root",1,"b","c"),recipe("b","b",1,"d"),recipe("c","c",1,"d"),recipe("d","d",3,"raw")));
		var plan=MaterialPlanner.plan(graph,"root",1,Map.of(),Map.of());
		assertEquals("metadata_plan",plan.status());assertEquals(1L,plan.batches().get("d"));assertEquals(1L,plan.rawInputs().get("raw"));assertEquals(1L,plan.surplus().get("d"));
	}
	@Test void choicesAndCyclesAreNotSilentlyResolved() {
		var graph=new ProductionGraph(1,List.of(recipe("a","x",1,"y"),recipe("b","x",1,"z")));
		assertEquals("incomplete",MaterialPlanner.plan(graph,"x",1,Map.of(),Map.of()).status());
		assertEquals(1L,MaterialPlanner.plan(graph,"x",1,Map.of("x","b"),Map.of()).rawInputs().get("z"));
		var cycle=new ProductionGraph(1,List.of(recipe("a","x",1,"y"),recipe("b","y",1,"x")));
		assertEquals("cycle_or_incomplete_graph",MaterialPlanner.plan(cycle,"x",1,Map.of(),Map.of()).unresolved().get("x"));
	}
	@Test void absentTargetAndUnsupportedFluidDoNotProduceACompletePlan() {
		var noRoute=MaterialPlanner.plan(new ProductionGraph(1,List.of()),"unknown",1,Map.of(),Map.of());
		assertEquals("target_producer_unresolved",noRoute.unresolved().get("unknown"));
		assertTrue(noRoute.rawInputs().isEmpty());
		var incomplete=new ProcessRecipe("a","test:type","test:serializer","test","partial",
			List.of(new ProcessRecipe.Input(List.of("known"),1,"ingredient")),
			List.of(new ProcessRecipe.Output("target",1,1.0)),List.of("custom_fluid_ingredient"));
		var graph=new ProductionGraph(1,List.of(incomplete));
		assertEquals("incomplete_declared_inputs",MaterialPlanner.plan(graph,"target",1,Map.of(),Map.of()).unresolved().get("target"));
		assertTrue(ProbabilityAnalysis.analyze(incomplete,"target",1).expectedConsumables().isEmpty());
	}
}
