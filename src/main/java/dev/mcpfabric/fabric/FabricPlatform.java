package dev.mcpfabric.fabric;

import dev.mcpfabric.McpFabric;
import dev.mcpfabric.platform.Platform;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;

final class FabricPlatform implements Platform {
	@Override
	public String loader() {
		return "fabric";
	}

	@Override
	public Path configDir() {
		return FabricLoader.getInstance().getConfigDir();
	}

	@Override
	public boolean isClient() {
		return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
	}

	@Override
	public String minecraftVersion() {
		return version("minecraft", "unknown");
	}

	@Override
	public String modVersion() {
		return version(McpFabric.MOD_ID, "dev");
	}

	private volatile java.util.Map<String, String> mods;

	@Override
	public synchronized java.util.Map<String, String> loadedMods() {
		if (mods == null) {
			var detected = new java.util.TreeMap<String, String>();
			FabricLoader.getInstance().getAllMods().forEach(mod ->
					detected.put(mod.getMetadata().getId(), mod.getMetadata().getVersion().getFriendlyString()));
			mods = java.util.Collections.unmodifiableMap(detected);
		}
		return mods;
	}

	@Override
	public String loaderVersion() {
		return version("fabricloader", null);
	}

	private static String version(String modId, String fallback) {
		return FabricLoader.getInstance()
				.getModContainer(modId)
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse(fallback);
	}
}
