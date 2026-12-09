package dev.mcpfabric.config;

import dev.mcpfabric.bridge.OwnerOnlyFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpConfigTest {
	private static void assertActualOwnerOnlyPermissions(Path file) throws Exception {
		assertTrue(OwnerOnlyFiles.isOwnerOnly(file), "expected owner-only permissions on " + file);
		PosixFileAttributeView posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
		if (posix != null) {
			assertEquals(PosixFilePermissions.fromString("rw-------"), posix.readAttributes().permissions());
			return;
		}
		AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
		if (acl != null) {
			UserPrincipal user = file.getFileSystem().getUserPrincipalLookupService()
					.lookupPrincipalByName(System.getProperty("user.name"));
			List<AclEntry> entries = acl.getAcl();
			assertFalse(entries.isEmpty(), "Windows DACL should not be empty");
			for (AclEntry entry : entries) {
				if (entry.type() == AclEntryType.ALLOW) {
					assertEquals(user, entry.principal(), "unexpected ALLOW principal in DACL: " + entry.principal());
				}
			}
		}
	}

	private static void makePermissiveForTest(Path file) throws Exception {
		PosixFileAttributeView posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
		if (posix != null) {
			posix.setPermissions(PosixFilePermissions.fromString("rw-r--r--"));
			return;
		}
		AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
		if (acl != null) {
			UserPrincipal owner = acl.getOwner();
			UserPrincipal everyone = file.getFileSystem().getUserPrincipalLookupService()
					.lookupPrincipalByName("Everyone");
			List<AclEntry> broad = List.of(
					AclEntry.newBuilder()
							.setType(AclEntryType.ALLOW)
							.setPrincipal(owner)
							.setPermissions(EnumSet.allOf(AclEntryPermission.class))
							.build(),
					AclEntry.newBuilder()
							.setType(AclEntryType.ALLOW)
							.setPrincipal(everyone)
							.setPermissions(AclEntryPermission.READ_DATA, AclEntryPermission.READ_ATTRIBUTES)
							.build());
			acl.setAcl(broad);
		}
	}

	@Test
	void createsConfigWithRestrictivePermissionsAndNoLeftoverTempFiles(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("mcpfabric.config.json");
		McpConfig cfg = McpConfig.load(file);
		assertTrue(Files.isRegularFile(file));
		assertFalse(cfg.token.isBlank());
		assertFalse(cfg.readToken.isBlank());
		assertFalse(cfg.worldIdKey.isBlank());
		assertActualOwnerOnlyPermissions(file);

		try (var stream = Files.list(dir)) {
			List<Path> files = stream.toList();
			assertEquals(List.of(file), files, "expected no leftover temp files");
		}
	}

	@Test
	void normalRewritePreservesSettingsAndTightensPermissiveExistingFile(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("mcpfabric.config.json");
		String sentinel = "sentinel-secret-token-value-1234";
		Files.writeString(file, "{\"port\":25611,\"token\":\"" + sentinel + "\",\"enableVision\":false}",
				StandardCharsets.UTF_8);
		makePermissiveForTest(file);
		assertFalse(OwnerOnlyFiles.isOwnerOnly(file), "precondition: file should start overly permissive");

		McpConfig cfg = McpConfig.load(file);
		assertEquals(25611, cfg.port);
		assertEquals(sentinel, cfg.token);
		assertFalse(cfg.enableVision);
		assertActualOwnerOnlyPermissions(file);

		cfg.port = 25612;
		cfg.save();
		assertActualOwnerOnlyPermissions(file);
		McpConfig reloaded = McpConfig.load(file);
		assertEquals(25612, reloaded.port);
		assertEquals(sentinel, reloaded.token);
	}

	@Test
	void malformedAndUnsupportedCasesRecoverCleanlyWithoutSecretOutput(@TempDir Path dir) throws Exception {
		List<String> capturedLogs = new ArrayList<>();
		Logger jul = Logger.getLogger("mcpfabric");
		Handler handler = new Handler() {
			@Override public void publish(LogRecord record) {
				if (record != null && record.getMessage() != null) capturedLogs.add(record.getMessage());
			}
			@Override public void flush() {}
			@Override public void close() {}
		};
		jul.addHandler(handler);
		try {
			// Malformed JSON containing a secret-like literal recovers and secures the rewritten file.
			Path malformed = dir.resolve("malformed.config.json");
			String secretLeakProbe = "do-not-log-this-secret-98765";
			Files.writeString(malformed, "{\"token\":\"" + secretLeakProbe + "\", broken", StandardCharsets.UTF_8);
			makePermissiveForTest(malformed);

			McpConfig recovered = McpConfig.load(malformed);
			assertNotEquals(secretLeakProbe, recovered.token);
			assertFalse(recovered.token.isBlank());
			assertActualOwnerOnlyPermissions(malformed);

			// Unsupported path (directory instead of regular file) does not crash or leak generated secrets.
			Path dirTarget = dir.resolve("subdir");
			Files.createDirectory(dirTarget);
			McpConfig dirCfg = McpConfig.load(dirTarget);
			assertFalse(dirCfg.token.isBlank());
			assertFalse(OwnerOnlyFiles.restrictExisting(dirTarget));
			assertFalse(OwnerOnlyFiles.restrictExisting(dir.resolve("missing.json")));

			String joined = String.join("\n", capturedLogs);
			assertFalse(joined.contains(secretLeakProbe), "logs must not include config secret content");
			assertFalse(joined.contains(recovered.token), "logs must not include generated token");
			assertFalse(joined.contains(dirCfg.token), "logs must not include generated token");
		} finally {
			jul.removeHandler(handler);
		}
	}
}
