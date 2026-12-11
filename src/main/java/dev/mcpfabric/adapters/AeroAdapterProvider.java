package dev.mcpfabric.adapters;

import com.google.gson.JsonObject;
import dev.mcpfabric.platform.Platform;

import java.util.List;
import java.util.Map;

/** Selects the optional physics integration using the tested in-game mod versions. */
public final class AeroAdapterProvider {
	private static final String LOADER = "neoforge";
	private static final String MINECRAFT = "1.21.1";
	private static final List<Map<String, String>> SUPPORTED_PACKS = List.of(
			Map.of(
					"neoforge", "21.1.248",
					"create", "6.0.10",
					"sable", "2.0.4",
					"sablecompanion", "1.6.0",
					"aeronautics", "1.3.3",
					"simulated", "1.3.3"),
			Map.of(
					"neoforge", "21.1.248",
					"create", "6.0.10",
					"sable", "2.0.5",
					"sablecompanion", "1.6.0",
					"aeronautics", "1.3.2",
					"simulated", "1.3.2"));

	private AeroAdapterProvider() {}

	private static Map<String, String> selectPack(Map<String, String> mods) {
		if (mods != null) {
			for (Map<String, String> pack : SUPPORTED_PACKS) {
				if (mods.entrySet().containsAll(pack.entrySet())) {
					return pack;
				}
			}
			String sable = mods.get("sable");
			if (sable != null) {
				for (Map<String, String> pack : SUPPORTED_PACKS) {
					if (pack.get("sable").equals(sable)) {
						return pack;
					}
				}
			}
		}
		return SUPPORTED_PACKS.get(0);
	}

	public static String status(Platform platform) {
		if (platform == null || !LOADER.equals(platform.loader()) || !MINECRAFT.equals(platform.minecraftVersion())) {
			return "unsupported_version";
		}
		Map<String, String> mods = platform.loadedMods();
		String sable = mods.get("sable");
		if (sable == null) return "sable_not_loaded";
		boolean knownSable = SUPPORTED_PACKS.stream().anyMatch(pack -> pack.get("sable").equals(sable));
		if (!knownSable) return "unverified_sable_version";
		boolean matched = SUPPORTED_PACKS.stream().anyMatch(pack -> mods.entrySet().containsAll(pack.entrySet()));
		return matched ? "detected" : "unsupported_pack";
	}

	public static boolean isVerifiedRuntime(Platform platform) {
		return "detected".equals(status(platform));
	}

	public static JsonObject describe(Platform platform) {
		JsonObject out = new JsonObject();
		out.addProperty("id", "sable-aero-native");
		out.addProperty("status", status(platform));
		out.addProperty("verifiedRuntime", isVerifiedRuntime(platform));
		JsonObject required = new JsonObject();
		JsonObject detected = new JsonObject();
		Map<String, String> mods = platform == null ? Map.of() : platform.loadedMods();
		Map<String, String> pack = selectPack(mods);
		pack.forEach((id, version) -> {
			required.addProperty(id, version);
			if (mods.containsKey(id)) detected.addProperty(id, mods.get(id));
		});
		out.add("requiredMods", required);
		out.add("detectedMods", detected);
		out.addProperty("experimentalTelemetryEnabled",
				isVerifiedRuntime(platform) && Boolean.getBoolean("mechagent.experimentalAeroTelemetry"));
		out.addProperty("writePrimitivesEnabled",
				isVerifiedRuntime(platform) && Boolean.getBoolean("mechagent.experimentalAeroTestPrimitives"));
		return out;
	}
}
