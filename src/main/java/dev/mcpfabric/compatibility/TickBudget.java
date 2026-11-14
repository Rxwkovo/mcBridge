package dev.mcpfabric.compatibility;

/** Server-thread-only cooperative budget. Cannot preempt an ongoing provider call. */
public final class TickBudget {
    private final int maxReads;
    private final long maxNanos;
    private long tick = Long.MIN_VALUE, elapsed;
    private int reads;
    public TickBudget(int maxReads, long maxNanos) {
        if(maxReads < 1 || maxNanos < 1) throw new IllegalArgumentException();
        this.maxReads=maxReads; this.maxNanos=maxNanos;
    }
    public boolean mayStart(long currentTick) {
        if(tick != currentTick) { tick=currentTick; reads=0; elapsed=0; }
        return reads < maxReads && elapsed < maxNanos;
    }
    public void record(long currentTick, int attempted, long nanos) {
        if(tick != currentTick || attempted < 0 || nanos < 0) throw new IllegalArgumentException();
        reads = attempted > Integer.MAX_VALUE - reads ? Integer.MAX_VALUE : reads + attempted;
        elapsed = nanos > Long.MAX_VALUE - elapsed ? Long.MAX_VALUE : elapsed + nanos;
    }
    public int remainingReads() { return Math.max(0, maxReads-reads); }
    public long remainingNanos() { return Math.max(0, maxNanos-elapsed); }
}
