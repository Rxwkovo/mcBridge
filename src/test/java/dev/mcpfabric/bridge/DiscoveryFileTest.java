package dev.mcpfabric.bridge;

import dev.mcpfabric.config.McpConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoveryFileTest {
	@Test
	void discoveryFileIsCreatedWithOwnerOnlyPermissionsAndRemovedByOwnerPid(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("bridge.json");
		McpConfig cfg = new McpConfig();
		cfg.port = 25620;
		cfg.token = "discovery-secret-token";
		cfg.requireAuth = true;

		DiscoveryFile.write(cfg, file, "client", "fabric", "1.21.1");
		assertTrue(Files.isRegularFile(file));
		assertTrue(OwnerOnlyFiles.isOwnerOnly(file), "discovery file must be owner-only");
		String body = Files.readString(file);
		assertTrue(body.contains("\"url\":\"http://127.0.0.1:25620\""));
		assertTrue(body.contains("\"token\":\"discovery-secret-token\""));

		// Rewriting updates cleanly and preserves owner-only permissions.
		cfg.port = 25621;
		DiscoveryFile.write(cfg, file, "client", "neoforge", "1.21.1");
		assertTrue(OwnerOnlyFiles.isOwnerOnly(file));
		assertTrue(Files.readString(file).contains("\"url\":\"http://127.0.0.1:25621\""));

		DiscoveryFile.remove(file);
		assertFalse(Files.exists(file));
	}

	@Test
	void discoveryFileIsNotWrittenWhenDisabled(@TempDir Path dir) {
		Path file = dir.resolve("bridge.json");
		McpConfig cfg = new McpConfig();
		cfg.writeDiscoveryFile = false;
		DiscoveryFile.write(cfg, file, "client", "fabric", "1.21.1");
		assertFalse(Files.exists(file));
	}
}
