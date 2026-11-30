package dev.mcpfabric.compatibility;

/** Per-provider consecutive-failure breaker; timing is observational, never a hard timeout. */
public final class ProviderCircuit {
    private final int threshold;
    private final long slowNanos, cooldownNanos;
    private int failures;
    private long blockedAt;
    private boolean blocked;
    public ProviderCircuit(int threshold, long slowNanos, long cooldownNanos) {
        if (threshold < 1 || slowNanos < 1 || cooldownNanos < 1) throw new IllegalArgumentException();
        this.threshold = threshold; this.slowNanos = slowNanos; this.cooldownNanos = cooldownNanos;
    }
    public boolean allowed(long now) {
        if (!blocked) return true;
        if (now < blockedAt || now - blockedAt < cooldownNanos) return false;
        blocked = false; failures = 0; return true;
    }
    public void observe(long now, long elapsedNanos, boolean success, boolean invalidated) {
        if (blocked) return;
        if (elapsedNanos < 0 || elapsedNanos >= slowNanos) {
            blocked = true; blockedAt = now; return;
        }
        if (!success || invalidated) {
            if (++failures >= threshold) { blocked = true; blockedAt = now; }
        } else failures = 0;
    }
}
