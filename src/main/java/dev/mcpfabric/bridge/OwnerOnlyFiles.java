package dev.mcpfabric.bridge;

import dev.mcpfabric.McpFabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Writes and restricts secret-bearing local files (config and bridge discovery) so only the
 * current user can read or modify them, at temp-file creation time and after atomic replacement.
 */
public final class OwnerOnlyFiles {
	static final Set<PosixFilePermission> POSIX_OWNER_RW = PosixFilePermissions.fromString("rw-------");

	private OwnerOnlyFiles() {}

	/**
	 * Writes {@code content} as UTF-8 via an owner-only temporary file in the same directory and
	 * replaces {@code target} atomically when supported.
	 *
	 * @return {@code true} if restrictive POSIX or Windows ACL permissions were verified on the
	 *     resulting file; {@code false} if the filesystem supports neither view.
	 */
	public static boolean writeAtomically(Path target, String content) throws IOException {
		Path absTarget = target.toAbsolutePath();
		Path parent = absTarget.getParent();
		if (parent == null) {
			throw new IOException("Target path has no parent directory: " + target);
		}
		Files.createDirectories(parent);

		String fileName = absTarget.getFileName().toString();
		String prefix = (fileName.length() >= 3 ? fileName : "mcpfabric") + ".";
		boolean hasPosix = Files.getFileAttributeView(parent, PosixFileAttributeView.class) != null;
		boolean hasAcl = !hasPosix && Files.getFileAttributeView(parent, AclFileAttributeView.class) != null;

		Path tmp = null;
		try {
			UserPrincipal aclOwner = null;
			if (hasPosix) {
				FileAttribute<Set<PosixFilePermission>> attr = PosixFilePermissions.asFileAttribute(POSIX_OWNER_RW);
				tmp = Files.createTempFile(parent, prefix, ".tmp", attr);
				Files.setPosixFilePermissions(tmp, POSIX_OWNER_RW);
			} else if (hasAcl) {
				aclOwner = resolveCurrentUser(parent.getFileSystem());
				if (aclOwner != null) {
					FileAttribute<List<AclEntry>> attr = aclAttribute(aclOwner);
					tmp = Files.createTempFile(parent, prefix, ".tmp", attr);
				} else {
					// Create empty temp file first (before any secret bytes), read its owner, then lock DACL.
					tmp = Files.createTempFile(parent, prefix, ".tmp");
					aclOwner = Files.getOwner(tmp);
				}
				applyOwnerAcl(tmp, aclOwner);
			} else {
				throw new IOException("The filesystem does not support private file permissions");
			}

			Files.writeString(tmp, content, StandardCharsets.UTF_8,
					StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);

			if (hasPosix) {
				Files.setPosixFilePermissions(tmp, POSIX_OWNER_RW);
			} else if (hasAcl) {
				applyOwnerAcl(tmp, aclOwner);
			}

			try {
				Files.move(tmp, absTarget, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, absTarget, StandardCopyOption.REPLACE_EXISTING);
			}

			if (hasPosix) {
				Files.setPosixFilePermissions(absTarget, POSIX_OWNER_RW);
				return isOwnerOnly(absTarget);
			}
			if (hasAcl) {
				applyOwnerAcl(absTarget, aclOwner);
				return isOwnerOnly(absTarget);
			}
			return false;
		} finally {
			if (tmp != null) {
				try {
					Files.deleteIfExists(tmp);
				} catch (IOException ignored) {
				}
			}
		}
	}

	/** Applies owner-only permissions to an existing regular file when supported. */
	public static boolean restrictExisting(Path path) throws IOException {
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)
				|| Files.isSymbolicLink(path)
				|| Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
			return false;
		}
		PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (posix != null) {
			posix.setPermissions(POSIX_OWNER_RW);
			return isOwnerOnly(path);
		}
		AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (acl != null) {
			UserPrincipal user = resolveCurrentUser(path.getFileSystem());
			if (user == null) user = acl.getOwner();
			applyOwnerAcl(path, user);
			return isOwnerOnly(path);
		}
		return false;
	}

	/** Verifies that {@code path} only permits access by its owner / current user. */
	public static boolean isOwnerOnly(Path path) throws IOException {
		PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (posix != null) {
			Set<PosixFilePermission> perms = posix.readAttributes().permissions();
			return perms.equals(POSIX_OWNER_RW);
		}
		AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (acl != null) {
			UserPrincipal user = resolveCurrentUser(path.getFileSystem());
			if (user == null) user = acl.getOwner();
			List<AclEntry> entries = acl.getAcl();
			if (entries.isEmpty()) return false;
			boolean hasUserAllow = false;
			for (AclEntry entry : entries) {
				if (entry.type() == AclEntryType.ALLOW) {
					if (!entry.principal().equals(user)) {
						return false;
					}
					hasUserAllow = true;
				}
			}
			return hasUserAllow;
		}
		return false;
	}

	/** Logs safely whether running inside Minecraft (SLF4J) or standalone NeoForge unit tests. */
	public static void logWarn(String message, Object... args) {
		try {
			McpFabric.LOGGER.warn(message, args);
		} catch (NoClassDefFoundError unavailable) {
			System.getLogger("mcpfabric").log(System.Logger.Level.WARNING, format(message, args));
		}
	}

	public static void logError(String message, Object... args) {
		try {
			McpFabric.LOGGER.error(message, args);
		} catch (NoClassDefFoundError unavailable) {
			System.getLogger("mcpfabric").log(System.Logger.Level.ERROR, format(message, args));
		}
	}

	public static void logInfo(String message, Object... args) {
		try {
			McpFabric.LOGGER.info(message, args);
		} catch (NoClassDefFoundError unavailable) {
			System.getLogger("mcpfabric").log(System.Logger.Level.INFO, format(message, args));
		}
	}

	public static void logDebug(String message, Object... args) {
		try {
			McpFabric.LOGGER.debug(message, args);
		} catch (NoClassDefFoundError unavailable) {
			System.getLogger("mcpfabric").log(System.Logger.Level.DEBUG, format(message, args));
		}
	}

	private static String format(String template, Object... args) {
		String s = template;
		for (Object arg : args) {
			int idx = s.indexOf("{}");
			if (idx < 0) break;
			s = s.substring(0, idx) + String.valueOf(arg) + s.substring(idx + 2);
		}
		return s;
	}

	private static UserPrincipal resolveCurrentUser(FileSystem fs) throws IOException {
		String userName = System.getProperty("user.name");
		if (userName == null || userName.isBlank()) return null;
		try {
			return fs.getUserPrincipalLookupService().lookupPrincipalByName(userName);
		} catch (UserPrincipalNotFoundException | UnsupportedOperationException e) {
			return null;
		}
	}

	private static List<AclEntry> ownerAcl(UserPrincipal user) {
		AclEntry entry = AclEntry.newBuilder()
				.setType(AclEntryType.ALLOW)
				.setPrincipal(user)
				.setPermissions(EnumSet.allOf(AclEntryPermission.class))
				.build();
		return List.of(entry);
	}

	private static FileAttribute<List<AclEntry>> aclAttribute(UserPrincipal user) {
		List<AclEntry> acl = ownerAcl(user);
		return new FileAttribute<>() {
			@Override
			public String name() {
				return "acl:acl";
			}

			@Override
			public List<AclEntry> value() {
				return acl;
			}
		};
	}

	private static void applyOwnerAcl(Path path, UserPrincipal user) throws IOException {
		AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (view == null) {
			throw new IOException("ACL view unavailable for " + path);
		}
		view.setAcl(ownerAcl(user));
	}
}
