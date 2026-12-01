package dev.mcpfabric.handlers.support;

import dev.mcpfabric.bridge.RpcException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Typed validation and canonicalization for privileged command and world/entity write parameters.
 */
public final class CommandParameters {
	private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");
	private static final Pattern PATH = Pattern.compile("[a-z0-9_./-]+");
	private static final Pattern BLOCK_STATE = Pattern.compile("\\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*]");
	private static final int MAX_ID_LENGTH = 256;
	public static final int MAX_COMMAND_LENGTH = 32_500;
	public static final int MAX_GIVE_COUNT = 6400;
	public static final int MAX_EFFECT_DURATION_SECONDS = 1_000_000;
	public static final int MAX_EFFECT_AMPLIFIER = 255;
	public static final int MAX_TIME_TICKS = 24_000;
	public static final int MAX_WEATHER_DURATION_SECONDS = 1_000_000;
	public static final int MAX_REASON_LENGTH = 512;
	public static final int MAX_MESSAGE_LENGTH = 2000;
	public static final int MAX_NBT_LENGTH = 16_384;

	public enum GameMode {
		SURVIVAL("survival"),
		CREATIVE("creative"),
		ADVENTURE("adventure"),
		SPECTATOR("spectator");

		private final String id;

		GameMode(String id) {
			this.id = id;
		}

		public String id() {
			return id;
		}

		public static GameMode parse(String raw) throws RpcException {
			if (raw == null || raw.isBlank()) {
				throw RpcException.badRequest("Param 'mode' must be survival, creative, adventure, or spectator.");
			}
			String normalized = raw.strip().toLowerCase(Locale.ROOT);
			for (GameMode mode : values()) {
				if (mode.id.equals(normalized)) return mode;
			}
			throw RpcException.badRequest("Param 'mode' must be survival, creative, adventure, or spectator.");
		}
	}

	public enum Weather {
		CLEAR("clear"),
		RAIN("rain"),
		THUNDER("thunder");

		private final String id;

		Weather(String id) {
			this.id = id;
		}

		public String id() {
			return id;
		}

		public static Weather parse(String raw) throws RpcException {
			if (raw == null || raw.isBlank()) {
				throw RpcException.badRequest("weather must be clear|rain|thunder.");
			}
			String normalized = raw.strip().toLowerCase(Locale.ROOT);
			for (Weather w : values()) {
				if (w.id.equals(normalized)) return w;
			}
			throw RpcException.badRequest("weather must be clear|rain|thunder.");
		}
	}

	/** Validated block specification split into canonical base ID, optional state, and optional NBT. */
	public record BlockSpec(String baseId, String stateSuffix, String nbtSuffix) {
		public String commandToken() {
			return baseId + stateSuffix + nbtSuffix;
		}
	}

	private CommandParameters() {}

	/** Parse and canonicalize a resource identifier as {@code namespace:path}. */
	public static String canonicalId(String raw, String fieldName) throws RpcException {
		if (raw == null) throw RpcException.badRequest("Missing required param '" + fieldName + "'.");
		rejectControlChars(raw, fieldName);
		String s = raw.strip().toLowerCase(Locale.ROOT);
		if (s.isEmpty() || s.length() > MAX_ID_LENGTH) {
			throw RpcException.badRequest("Invalid " + fieldName + ": '" + raw + "'.");
		}
		int colon = s.indexOf(':');
		String namespace;
		String path;
		if (colon < 0) {
			namespace = "minecraft";
			path = s;
		} else {
			if (s.indexOf(':', colon + 1) >= 0) {
				throw RpcException.badRequest("Invalid " + fieldName + ": '" + raw + "'.");
			}
			namespace = s.substring(0, colon);
			path = s.substring(colon + 1);
		}
		if (!NAMESPACE.matcher(namespace).matches() || !PATH.matcher(path).matches()
				|| java.util.Arrays.stream(path.split("/", -1)).anyMatch(part -> part.equals(".") || part.equals(".."))) {
			throw RpcException.badRequest("Invalid " + fieldName + ": '" + raw + "'.");
		}
		return namespace + ":" + path;
	}

	/** Parse a block spec {@code id[state]{nbt}} without trailing tokens or whitespace. */
	public static BlockSpec blockSpec(String raw, String fieldName) throws RpcException {
		if (raw == null) throw RpcException.badRequest("Missing required param '" + fieldName + "'.");
		rejectControlChars(raw, fieldName);
		String s = raw.strip();
		if (s.isEmpty() || s.length() > MAX_ID_LENGTH + MAX_NBT_LENGTH) {
			throw RpcException.badRequest("Invalid " + fieldName + ".");
		}
		int bracket = s.indexOf('[');
		int brace = s.indexOf('{');
		int idEnd = s.length();
		if (bracket >= 0) idEnd = Math.min(idEnd, bracket);
		if (brace >= 0) idEnd = Math.min(idEnd, brace);
		if (brace >= 0 && bracket > brace) {
			throw RpcException.badRequest("Invalid " + fieldName + ": state properties must precede NBT.");
		}
		String baseId = canonicalId(s.substring(0, idEnd), fieldName);
		String stateSuffix = "";
		if (bracket >= 0) {
			int closeBracket = s.indexOf(']', bracket);
			if (closeBracket < 0 || (brace >= 0 && closeBracket > brace)) {
				throw RpcException.badRequest("Invalid block state in " + fieldName + ".");
			}
			stateSuffix = s.substring(bracket, closeBracket + 1).toLowerCase(Locale.ROOT);
			if (!BLOCK_STATE.matcher(stateSuffix).matches()) {
				throw RpcException.badRequest("Invalid block state in " + fieldName + ".");
			}
			if (brace < 0 && closeBracket != s.length() - 1) {
				throw RpcException.badRequest("Unexpected trailing characters in " + fieldName + ".");
			}
			if (brace >= 0 && brace != closeBracket + 1) {
				throw RpcException.badRequest("Unexpected characters between state and NBT in " + fieldName + ".");
			}
		}
		String nbtSuffix = "";
		if (brace >= 0) {
			nbtSuffix = singleBalancedToken(s.substring(brace), '{', '}', fieldName);
		}
		return new BlockSpec(baseId, stateSuffix, nbtSuffix);
	}

	/** Validate optional item components {@code [...]} or legacy SNBT {@code {...}}. */
	public static String itemDataSuffix(String raw) throws RpcException {
		if (raw == null || raw.isEmpty()) return "";
		rejectControlChars(raw, "nbt");
		String s = raw.strip();
		if (s.isEmpty()) return "";
		if (s.length() > MAX_NBT_LENGTH) throw RpcException.badRequest("Param 'nbt' exceeds maximum length.");
		char first = s.charAt(0);
		if (first == '[') return singleBalancedToken(s, '[', ']', "nbt");
		if (first == '{') return singleBalancedToken(s, '{', '}', "nbt");
		throw RpcException.badRequest("Param 'nbt' must start with '[' or '{'.");
	}

	/** Validate optional SNBT compound {@code {...}} for entity summon. */
	public static String entityNbt(String raw) throws RpcException {
		if (raw == null) return null;
		rejectControlChars(raw, "nbt");
		String s = raw.strip();
		if (s.isEmpty()) throw RpcException.badRequest("Param 'nbt' must not be empty when provided.");
		if (s.length() > MAX_NBT_LENGTH) throw RpcException.badRequest("Param 'nbt' exceeds maximum length.");
		return singleBalancedToken(s, '{', '}', "nbt");
	}

	/** Validate a resolved online player profile name before command interpolation. */
	public static String safePlayerName(String name) throws RpcException {
		if (name == null || name.isBlank() || name.length() > 64 || name.startsWith("@")) {
			throw RpcException.badRequest("Player name is not safe for command dispatch.");
		}
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (c <= 0x20 || c == 0x7f) {
				throw RpcException.badRequest("Player name contains whitespace or control characters.");
			}
		}
		return name;
	}

	/** Validate a raw command string for {@code command.run}. */
	public static String commandRun(String raw) throws RpcException {
		if (raw == null) throw RpcException.badRequest("Missing required param 'command'.");
		String cmd = raw.strip();
		if (cmd.startsWith("/")) cmd = cmd.substring(1).stripLeading();
		if (cmd.isBlank()) throw RpcException.badRequest("Empty command.");
		if (cmd.length() > MAX_COMMAND_LENGTH) {
			throw RpcException.badRequest("Command exceeds maximum length (" + MAX_COMMAND_LENGTH + ").");
		}
		rejectControlChars(cmd, "command");
		return cmd;
	}

	/** Validate single-line text without control characters. */
	public static String singleLineText(String raw, String fieldName, int maxLength) throws RpcException {
		if (raw == null) throw RpcException.badRequest("Missing required param '" + fieldName + "'.");
		if (raw.length() > maxLength) {
			throw RpcException.badRequest("Param '" + fieldName + "' exceeds maximum length (" + maxLength + ").");
		}
		rejectControlChars(raw, fieldName);
		return raw;
	}

	public static int requireRange(int value, int min, int max, String fieldName) throws RpcException {
		if (value < min || value > max) {
			throw RpcException.badRequest("Param '" + fieldName + "' must be between " + min + " and " + max + ".");
		}
		return value;
	}

	private static void rejectControlChars(String s, String fieldName) throws RpcException {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c < 0x20 || c == 0x7f) {
				throw RpcException.badRequest("Param '" + fieldName + "' must not contain control characters.");
			}
		}
	}

	private static String singleBalancedToken(String s, char open, char close, String fieldName) throws RpcException {
		if (s.isEmpty() || s.charAt(0) != open) {
			throw RpcException.badRequest("Invalid " + fieldName + ": expected '" + open + "'.");
		}
		int depth = 0;
		char quote = 0;
		boolean escaped = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (quote != 0) {
				if (escaped) {
					escaped = false;
				} else if (c == '\\') {
					escaped = true;
				} else if (c == quote) {
					quote = 0;
				}
				continue;
			}
			if (c == '"' || c == '\'') {
				quote = c;
			} else if (c == open || c == '[' || c == '{') {
				depth++;
			} else if (c == close || c == ']' || c == '}') {
				depth--;
				if (depth < 0) throw RpcException.badRequest("Unbalanced delimiters in " + fieldName + ".");
				if (depth == 0) {
					if (i != s.length() - 1 || c != close) {
						throw RpcException.badRequest("Unexpected trailing characters in " + fieldName + ".");
					}
					return s;
				}
			}
		}
		throw RpcException.badRequest("Unterminated " + fieldName + ".");
	}
}
