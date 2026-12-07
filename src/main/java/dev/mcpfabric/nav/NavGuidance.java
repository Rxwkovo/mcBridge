package dev.mcpfabric.nav;

/**
 * Pure-Java waypoint advancement rules for {@code BotController} (#14).
 */
public final class NavGuidance {
	private NavGuidance() {}

	/**
	 * Whether walking/jumping/falling/swimming navigation may advance past {@code nodeY}.
	 * Gates vertical moves (jump, fall, swim rise, step-up/step-down dig) on player Y so
	 * horizontal proximity alone never skips a vertical transition.
	 */
	public static boolean canAdvanceWalk(NavPlanner.Move move, int prevY, int nodeY,
			double playerY, double horizDist, boolean settled) {
		if (horizDist >= 0.55) return false;
		if (move == NavPlanner.Move.SWIM) {
			if (nodeY > prevY) {
				return playerY >= nodeY - 0.35 && playerY <= nodeY + 0.75;
			}
			return playerY >= nodeY - 0.5 && playerY <= nodeY + 0.75;
		}
		if (move == NavPlanner.Move.JUMP || nodeY > prevY) {
			return playerY >= nodeY - 0.2 && playerY <= nodeY + 1.0;
		}
		if (move == NavPlanner.Move.FALL || nodeY < prevY) {
			return settled && playerY <= nodeY + 0.35 && playerY >= nodeY - 0.5;
		}
		return playerY >= nodeY - 0.25 && playerY <= nodeY + 0.9;
	}
}
