package dev.mcpfabric.adapters;

import dev.mcpfabric.platform.Platform;

/** Selects optional Create integrations using loader metadata, without linking Create classes. */
public final class CreateAdapterProvider {
	public static final String SUPPORTED_VERSION = "6.0.10";
	public static final int MIN_PATCH = 0, MAX_PATCH = 10;
	private static final CreateKineticAdapter KINETIC = new CreateKineticAdapter();
	private static final KineticNetworkObserver NETWORK = new CreateNetworkAdapter();
	private static final class Moving {
		private static final MovingStructureObserver OBSERVER = new Create610MovingObserver();
	}

	/** Parsed Create 6.0.x version for 1.21.1 NeoForge generational contract selection. */
	public record Version(int major, int minor, int patch) {
		public boolean usesProcessingRecipeSerializer() { return patch <= 5; }
		public boolean usesStandardProcessingRecipe() { return patch >= 6; }
		public boolean usesLegacyFluidIngredient() { return patch <= 6; }
		public boolean usesSizedFluidIngredient() { return patch >= 7; }
		public boolean isVerifiedRuntime() { return patch == 10; }
		public String canonical() { return major + "." + minor + "." + patch; }
	}

	private CreateAdapterProvider() {}

	/** Parses published Create 6.0.0-6.0.10 versions strictly; rejects suffixes, leading zeros and other branches. */
	public static Version parseVersion(String version) {
		if (version == null || !version.startsWith("6.0.")) return null;
		String tail = version.substring(4);
		if (tail.isEmpty() || tail.length() > 2) return null;
		if (tail.length() == 2 && tail.charAt(0) == '0') return null;
		for (int i = 0; i < tail.length(); i++) {
			char c = tail.charAt(i);
			if (c < '0' || c > '9') return null;
		}
		int patch = Integer.parseInt(tail);
		return patch >= MIN_PATCH && patch <= MAX_PATCH ? new Version(6, 0, patch) : null;
	}

	public static String version(Platform platform) {
		return platform == null ? null : platform.loadedMods().get("create");
	}

	public static String status(Platform platform) {
		if (platform == null) return "unsupported_version";
		String version = version(platform);
		if (version == null) return "create_not_loaded";
		if (!"neoforge".equals(platform.loader()) || parseVersion(version) == null
				|| !"1.21.1".equals(platform.minecraftVersion())) return "unsupported_version";
		return "detected";
	}

	/** True only for versions with live server/JAR verification evidence (currently 6.0.10). */
	public static boolean isVerifiedRuntime(Platform platform) {
		if (!"detected".equals(status(platform))) return false;
		Version parsed = parseVersion(version(platform));
		return parsed != null && parsed.isVerifiedRuntime();
	}

	public static KineticObserver kinetic() { return KINETIC; }
	public record Power(float rpm, float theoreticalRpm, boolean overstressed, boolean hasNetwork, boolean minimumSpeedMet) {}
	/** Only for audited native devices; reads public getters and leaves network caches untouched. */
	public static Power nativePower(net.minecraft.world.level.block.entity.BlockEntity entity) throws ReflectiveOperationException {
		return KINETIC.nativePower(entity);
	}
	public static KineticNetworkObserver network() { return NETWORK; }
	public static MovingStructureObserver moving() { return Moving.OBSERVER; }
}
