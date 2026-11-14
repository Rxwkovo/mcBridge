package dev.mcpfabric.recipes;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
class RecipeDecoderRegistryTest {
	@Test void contractsUseVersionsTypeSerializerAndClassesNotModNamespace() {
		var key=new RecipeDecoderRegistry.Contract("1.21.1","6.0.10","addon:press","addon:standard","KnownRecipe","KnownSerializer");
		var registry=new RecipeDecoderRegistry<String>(Map.of()).with(key,"decoder");
		assertEquals("decoder",registry.find(key).orElseThrow());
		assertTrue(registry.find(new RecipeDecoderRegistry.Contract("1.21.1","6.0.11","addon:press","addon:standard","KnownRecipe","KnownSerializer")).isEmpty());
		assertTrue(registry.find(new RecipeDecoderRegistry.Contract("1.21.1","6.0.10","addon:press","addon:other","KnownRecipe","KnownSerializer")).isEmpty());
		assertTrue(registry.find(new RecipeDecoderRegistry.Contract("1.21.1","6.0.10","addon:press","addon:standard","OtherRecipe","KnownSerializer")).isEmpty());
		assertThrows(IllegalArgumentException.class,()->registry.with(key,"replacement"));
	}
}
