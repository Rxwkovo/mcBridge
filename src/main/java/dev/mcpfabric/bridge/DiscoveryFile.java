package dev.mcpfabric.bridge;

import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.config.McpConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * {@code ~/.mcpfabric/bridge.json}: where the running bridge listens and its token, so the MCP server
 * connects without anyone copying the token by hand, whatever launcher or instance folder the game
 * runs from. It is a local file readable only by this user, like the config file the token comes
 * from; nothing about it goes over the bridge. The game that wrote it removes it when it stops.
 * {@code writeDiscoveryFile: false} turns it off.
 */
public final class DiscoveryFile {
	private DiscoveryFile() {}

	public static Path path() {
		return Path.of(System.getProperty("user.home"), ".mcpfabric", "bridge.json");
	}

	public static void write(McpConfig config) {
		write(config, path());
	}

	static void write(McpConfig config, Path file) {
		var platform = McpFabric.platform();
		write(config, file,
				platform != null && platform.isClient() ? "client" : "dedicated_server",
				platform != null ? platform.loader() : "unknown",
				platform != null ? platform.minecraftVersion() : "unknown");
	}

	static void write(McpConfig config, Path file, String side, String loader, String minecraftVersion) {
		if (!config.writeDiscoveryFile) return;
		try {
			JsonObject o = new JsonObject();
			String host = "0.0.0.0".equals(config.host) || "::".equals(config.host) ? "127.0.0.1" : config.host;
			if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
			o.addProperty("url", "http://" + host + ":" + config.port);
			if (config.requireAuth) o.addProperty("token", config.token);
			o.addProperty("pid", ProcessHandle.current().pid());
			o.addProperty("side", side);
			o.addProperty("loader", loader);
			o.addProperty("minecraftVersion", minecraftVersion);
			boolean restricted = OwnerOnlyFiles.writeAtomically(file, o.toString());
			if (!restricted) {
				OwnerOnlyFiles.logWarn("[mcpfabric] could not apply owner-only permissions to {}", file);
			}
		} catch (IOException | RuntimeException e) {
			OwnerOnlyFiles.logWarn("[mcpfabric] could not write {} ({})", file, e.getClass().getSimpleName());
		}
	}

	/** Removes the file if this process wrote it; another game may have written it since. */
	public static void remove() {
		remove(path());
	}

	static void remove(Path file) {
		try {
			if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) return;
			JsonObject o = Json.GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
			if (o != null && o.has("pid") && o.get("pid").getAsLong() == ProcessHandle.current().pid()) Files.deleteIfExists(file);
		} catch (IOException | RuntimeException e) {
			OwnerOnlyFiles.logDebug("[mcpfabric] could not remove {} ({})", file, e.getClass().getSimpleName());
		}
	}
}
