package dev.mcpfabric.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.bridge.OwnerOnlyFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Persistent configuration for the bridge, stored at {@code config/mcpfabric.config.json}.
 * An auth token is generated on first run and remains in the config file so it does not leak into
 * logs. Copy it into the MCP server's {@code MCPFABRIC_TOKEN} environment variable.
 */
public final class McpConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** Bind host. Keep on loopback unless you really know what you are doing. */
	public String host = "127.0.0.1";
	public int port = 25599;
	/** Shared secret required in the Authorization: Bearer header. */
	public volatile String token = "";
	/**
	 * When false, any program on this machine can use the bridge without the token. Web pages are still
	 * refused (they send an Origin header), but binding to loopback alone would not stop them.
	 */
	public volatile boolean requireAuth = true;
	/**
	 * A second bearer token that may only read the game (ReadAccess): give it to an observer, a
	 * dashboard or a model that should watch but not act. Generated on first run.
	 */
	public volatile String readToken = "";

	/** Max time a single RPC may block the game thread before timing out. */
	public int callTimeoutMs = 8000;

	/**
	 * Secret that turns a server address into an opaque world id (session.info), so the agent's memory
	 * stays per server without the address reaching the MCP client or its database. Generated on first
	 * run; never sent over the bridge.
	 */
	public String worldIdKey = "";

	/**
	 * Write the bridge address and token to ~/.mcpfabric/bridge.json while the game runs, so the MCP
	 * server connects without MCPFABRIC_TOKEN. The file is readable only by this user.
	 */
	public boolean writeDiscoveryFile = true;

	/**
	 * Record every call with a lasting effect (commands, world and entity edits, player admin, chat,
	 * interactions) in logs/mcpfabric-audit.jsonl next to the game's own logs.
	 */
	public boolean auditLog = true;

	// capability gates ------------------------------------------------------------------------
	public boolean enableWorldWrite = false;
	public boolean enableCommands = false;
	public boolean enablePlayerControl = false;
	public boolean enableVision = true;
	/** Allow discovery of registered block definitions, independently of world observation. */
	public boolean enableRegistryRead = true;
	/** Full-token authority. Unknown modes fail closed; readToken remains observation-only. */
	public volatile String accessMode = "READ_ONLY";
	public volatile boolean allowAdmin = false;
	public int networkMemberLimit = 4096;
	public int networkTickBudgetMicros = 1000;
	public int networkNodesPerTick = 128;
	public long networkGlobalBudgetBytes = 33554432L;
	/** Exact block-owner/version/block/capability rules for the opt-in experimental probe. */
	public List<ProbeRule> capabilityProbeRules = new ArrayList<>();
	public static final class ProbeRule {
		public String modId, version, blockId, capability, decision;
	}
	/** Generic control of game screens (ui.*). Off by default; also needs enablePlayerControl. */
	public boolean enableUiControl = false;
	/**
	 * Supervised mode (supervised.*): one narrow action per call under short-lived authority. Off by
	 * default. It is its own lock and does not need the flags above, so they can stay off.
	 */
	public boolean enableSupervisedControl = false;
	/** Save folders supervised_enter_world may open (disposable worlds). Empty: none. */
	public List<String> supervisedWorlds = new ArrayList<>();
	/** Command roots supervised_command may run; data ({...}) is refused in every command. */
	public List<String> supervisedCommands = new ArrayList<>(List.of("time", "weather"));
	/**
	 * Capability groups whose calls wait for the player to approve them in the game: "command",
	 * "world_write", "players_admin". Empty: none. Only a client can approve; on a dedicated server
	 * these groups are then refused.
	 */
	public List<String> requireApproval = new ArrayList<>();

	public transient Path source;

	public static McpConfig load() {
		Path dir = McpFabric.platform().configDir();
		return load(dir.resolve("mcpfabric.config.json"));
	}

	public static McpConfig load(Path file) {
		McpConfig cfg;
		boolean allowSave = true;
		if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
			OwnerOnlyFiles.logError("[mcpfabric] config path {} is not a regular file, using defaults", file);
			cfg = new McpConfig();
			allowSave = false;
		} else if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
			try {
				if (!OwnerOnlyFiles.restrictExisting(file)) throw new IOException("Cannot confirm private file permissions");
				try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
						var reader = new java.io.InputStreamReader(input, StandardCharsets.UTF_8)) {
					cfg = GSON.fromJson(reader, McpConfig.class);
				}
				if (cfg == null) cfg = new McpConfig();
			} catch (Exception e) {
				OwnerOnlyFiles.logError("[mcpfabric] failed to read config {}, using defaults ({})", file, e.getClass().getSimpleName());
				cfg = new McpConfig();
				allowSave = false;
			}
		} else {
			cfg = new McpConfig();
		}
		if (cfg.token == null || cfg.token.isBlank()) {
			cfg.token = UUID.randomUUID().toString().replace("-", "");
		}
		if (cfg.readToken == null || cfg.readToken.isBlank()) {
			cfg.readToken = UUID.randomUUID().toString().replace("-", "");
		}
		if (cfg.worldIdKey == null || cfg.worldIdKey.isBlank()) {
			cfg.worldIdKey = UUID.randomUUID().toString().replace("-", "");
		}
		if (cfg.capabilityProbeRules == null) cfg.capabilityProbeRules = new ArrayList<>();
		if (cfg.supervisedWorlds == null) cfg.supervisedWorlds = new ArrayList<>();
		if (cfg.supervisedCommands == null) cfg.supervisedCommands = new ArrayList<>();
		if (cfg.requireApproval == null) cfg.requireApproval = new ArrayList<>();
		if (allowSave) {
			cfg.source = file;
			cfg.save();
		}
		return cfg;
	}

	public void save() {
		try {
			if (source == null) {
				source = McpFabric.platform().configDir().resolve("mcpfabric.config.json");
			}
			boolean restricted = OwnerOnlyFiles.writeAtomically(source, GSON.toJson(this));
			if (!restricted) {
				OwnerOnlyFiles.logWarn("[mcpfabric] could not apply owner-only permissions to {}", source);
			}
		} catch (IOException | RuntimeException e) {
			OwnerOnlyFiles.logError("[mcpfabric] failed to write config {} ({})", source, e.getClass().getSimpleName());
		}
	}
}
