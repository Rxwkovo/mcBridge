package dev.mcpfabric.handlers.support;

/**
 * The player's override. While the player has paused the AI (the mcpfabric key or
 * {@code /mcpfabric stop} on the client), {@link Gates#playerControl()} and
 * {@link Gates#supervised()} refuse every action, so jobs, scripts and single calls all stop at
 * their next step. Reads keep working. On a dedicated server nobody can pause, so it stays off.
 */
public final class Takeover {
	// The low bit is the pause state. Higher bits identify the last takeover.
	private static volatile long state;
	private static volatile long lastActionMillis;

	private Takeover() {}

	public static boolean paused() {
		return (state & 1) != 0;
	}

	public static synchronized void setPaused(boolean value) {
		if (value && !paused()) state += 3;
		else if (!value) state &= ~1L;
	}

	static long generation() { return state >>> 1; }

	/** An action passed the player-control gate: the client shows that the AI has control. */
	public static void noteAction() {
		lastActionMillis = System.currentTimeMillis();
	}

	public static long lastActionMillis() {
		return lastActionMillis;
	}
}
