package dev.mcpfabric.adapters;

import dev.mcpfabric.platform.Platform;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AeroAdapterProviderTest {
	private static final Map<String, String> RELEASES = Map.of(
			"neoforge", "21.1.248", "create", "6.0.10", "sable", "2.0.4",
			"sablecompanion", "1.6.0", "aeronautics", "1.3.3", "simulated", "1.3.3");

	private static final Map<String, String> SKYEXPLORER_PACK = Map.of(
			"neoforge", "21.1.248", "create", "6.0.10", "sable", "2.0.5",
			"sablecompanion", "1.6.0", "aeronautics", "1.3.2", "simulated", "1.3.2");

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

	@Test void acceptsThePublishedNativeFixturePack() {
		for (Map<String, String> pack : new Map[]{RELEASES, SKYEXPLORER_PACK}) {
			Platform fixture = platform("neoforge", "1.21.1", pack);
			assertEquals("detected", AeroAdapterProvider.status(fixture));
			assertTrue(AeroAdapterProvider.isVerifiedRuntime(fixture));
			assertFalse(AeroAdapterProvider.describe(fixture).get("writePrimitivesEnabled").getAsBoolean());
		}
	}

	@Test void rejectsMissingOrUntestedVersions() {
		assertEquals("unsupported_version", AeroAdapterProvider.status(null));
		assertEquals("unsupported_version", AeroAdapterProvider.status(platform("fabric", "1.21.1", RELEASES)));
		assertEquals("unsupported_version", AeroAdapterProvider.status(platform("neoforge", "1.21.8", RELEASES)));
		assertEquals("sable_not_loaded", AeroAdapterProvider.status(platform("neoforge", "1.21.1", Map.of())));
		assertEquals("unsupported_pack", AeroAdapterProvider.status(platform("neoforge", "1.21.1", Map.of("sable", "2.0.4"))));

		Map<String, String> mixed = new HashMap<>(RELEASES);
		mixed.put("sable", "2.0.5");
		assertEquals("unsupported_pack", AeroAdapterProvider.status(platform("neoforge", "1.21.1", mixed)));

		for (String version : new String[]{"1.0.5", "2.0.4-37", "2.0.7"}) {
			Map<String, String> changed = new HashMap<>(RELEASES);
			changed.put("sable", version);
			assertEquals("unverified_sable_version", AeroAdapterProvider.status(platform("neoforge", "1.21.1", changed)));
		}
	}
}
