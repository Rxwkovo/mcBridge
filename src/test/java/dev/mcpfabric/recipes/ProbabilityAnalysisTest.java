package dev.mcpfabric.recipes;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ProbabilityAnalysisTest {
	private ProcessRecipe recipe(int count,double chance,String model) {
		return new ProcessRecipe("test:r","test:t","test:s","test","partial",List.of(new ProcessRecipe.Input(List.of("item:cog"),5,"ingredient")),List.of(new ProcessRecipe.Output("item:target",count,chance)),List.of("runtime"),Map.of("output_probability_model",model),List.of());
	}
	@Test void weightedAttemptsUseNegativeBinomialExpectationNotGuaranteedYield() {
		var result=ProbabilityAnalysis.analyze(recipe(1,.8,"exclusive_weighted_result_pool"),"item:target",1);
		assertEquals(1.25,result.expectedAttemptsToReachTarget());assertEquals(6.25,result.expectedConsumables().get("item:cog"));assertEquals(1L,result.minimumPossibleAttempts());
		var batch=ProbabilityAnalysis.analyze(recipe(3,.5,"exclusive_weighted_result_pool"),"item:target",4);assertEquals(4.0,batch.expectedAttemptsToReachTarget());
	}
	@Test void perItemBatchMeanIsNotACompletionExpectation() {
		var result=ProbabilityAnalysis.analyze(recipe(3,.5,"independent_per_item_bernoulli"),"item:target",4);
		assertEquals(1.5,result.expectedYieldPerAttempt());assertNull(result.expectedAttemptsToReachTarget());assertTrue(result.expectedConsumables().isEmpty());
		assertNull(ProbabilityAnalysis.analyze(recipe(1,0,"exclusive_weighted_result_pool"),"item:target",1).expectedAttemptsToReachTarget());
	}
}
