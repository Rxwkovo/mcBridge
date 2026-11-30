package dev.mcpfabric.adapters;

import dev.mcpfabric.platform.Platform;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CreateAdapterProviderTest {
	private static Platform platform(String loader, String mc, Map<String, String> mods) {
		return new Platform() {
			@Override public String loader() { return loader; }
			@Override public Path configDir() { return Path.of("."); }
			@Override public boolean isClient() { return false; }
			@Override public String minecraftVersion() { return mc; }
			@Override public String modVersion() { return "test"; }
			@Override public Map<String, String> loadedMods() { return mods; }
		};
	}

	@Test void parsesPublishedCreate60xVersionsStrictly() {
		for (int patch = 0; patch <= 10; patch++) {
			var parsed = CreateAdapterProvider.parseVersion("6.0." + patch);
			assertNotNull(parsed, "expected 6.0." + patch + " to parse");
			assertEquals("6.0." + patch, parsed.canonical());
			assertEquals(patch <= 5, parsed.usesProcessingRecipeSerializer());
			assertEquals(patch >= 6, parsed.usesStandardProcessingRecipe());
			assertEquals(patch <= 6, parsed.usesLegacyFluidIngredient());
			assertEquals(patch >= 7, parsed.usesSizedFluidIngredient());
			assertEquals(patch == 10, parsed.isVerifiedRuntime());
		}
		for (String bad : new String[]{null, "", "6.0", "6.0.11", "6.0.01", "6.0.10-beta", "6.0.10+local",
				"6.1.0", "5.1.6", "26.1", "26.1.0", " 6.0.10"}) {
			assertNull(CreateAdapterProvider.parseVersion(bad), "expected rejection for " + bad);
		}
	}

	@Test void statusAndVerifiedRuntimeGateAreFailClosed() {
		assertEquals("unsupported_version", CreateAdapterProvider.status(null));
		assertFalse(CreateAdapterProvider.isVerifiedRuntime(null));
		assertEquals("create_not_loaded", CreateAdapterProvider.status(platform("neoforge", "1.21.1", Map.of())));
		assertEquals("unsupported_version", CreateAdapterProvider.status(platform("fabric", "1.21.1", Map.of("create", "6.0.10"))));
		assertEquals("unsupported_version", CreateAdapterProvider.status(platform("neoforge", "26.1", Map.of("create", "6.0.10"))));
		assertEquals("unsupported_version", CreateAdapterProvider.status(platform("neoforge", "1.21.1", Map.of("create", "6.0.11"))));

		for (int patch = 0; patch <= 10; patch++) {
			Platform p = platform("neoforge", "1.21.1", Map.of("create", "6.0." + patch));
			assertEquals("detected", CreateAdapterProvider.status(p));
			assertEquals(patch == 10, CreateAdapterProvider.isVerifiedRuntime(p));
		}
	}
}
