package dev.mcpfabric.adapters;

import com.google.gson.JsonObject;
import dev.mcpfabric.platform.Platform;

import java.util.Map;

/** Selects the optional physics integration using the tested in-game mod versions. */
public final class AeroAdapterProvider {
	private static final String LOADER = "neoforge";
	private static final String MINECRAFT = "1.21.1";
	private static final Map<String, String> SUPPORTED_MODS = Map.of(
			"neoforge", "21.1.248",
			"create", "6.0.10",
			"sable", "2.0.4",
			"sablecompanion", "1.6.0",
			"aeronautics", "1.3.3",
			"simulated", "1.3.3");

	private AeroAdapterProvider() {}

	public static String status(Platform platform) {
		if (platform == null || !LOADER.equals(platform.loader()) || !MINECRAFT.equals(platform.minecraftVersion())) {
			return "unsupported_version";
		}
		Map<String, String> mods = platform.loadedMods();
		String sable = mods.get("sable");
		if (sable == null) return "sable_not_loaded";
		if (!SUPPORTED_MODS.get("sable").equals(sable)) return "unverified_sable_version";
		return mods.entrySet().containsAll(SUPPORTED_MODS.entrySet()) ? "detected" : "unsupported_pack";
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
		SUPPORTED_MODS.forEach((id, version) -> {
			required.addProperty(id, version);
			if (mods.containsKey(id)) detected.addProperty(id, mods.get(id));
		});
		out.add("requiredMods", required);
		out.add("detectedMods", detected);
		out.addProperty("experimentalTelemetryEnabled",
				isVerifiedRuntime(platform) && Boolean.getBoolean("mechagent.experimentalAeroTelemetry"));
		out.addProperty("writePrimitivesEnabled", false);
		return out;
	}
}

