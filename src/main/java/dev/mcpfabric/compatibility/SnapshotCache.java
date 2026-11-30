package dev.mcpfabric.compatibility;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Server-thread confined cache of immutable serialized observations, never provider objects. */
public final class SnapshotCache {
    private record Entry(byte[] data, long generation, long created) {}
    private final int maxEntries;
    private final long maxBytes, ttlNanos;
    private long bytes;
    private final Map<String, Entry> entries = new LinkedHashMap<>(16, .75f, true);

    public SnapshotCache(int maxEntries, long maxBytes, long ttlNanos) {
        if (maxEntries < 1 || maxBytes < 1 || ttlNanos < 1) throw new IllegalArgumentException();
        this.maxEntries = maxEntries; this.maxBytes = maxBytes; this.ttlNanos = ttlNanos;
    }

    public boolean put(String key, long generation, long now, byte[] snapshot) {
        if (key == null || snapshot == null) throw new IllegalArgumentException();
        invalidate(key);
        if (snapshot.length > maxBytes) return false;
        entries.put(key, new Entry(snapshot.clone(), generation, now)); bytes += snapshot.length;
        while (entries.size() > maxEntries || bytes > maxBytes) invalidate(entries.keySet().iterator().next());
        return true;
    }

    /** Caller must freshly check chunk and device identity on the server thread before every hit. */
    public Optional<byte[]> get(String key, long generation, long now, boolean loadedAndIdentityMatches) {
        Entry entry = entries.get(key);
        if (entry == null) return Optional.empty();
        if (!loadedAndIdentityMatches || entry.generation != generation || now < entry.created || now - entry.created >= ttlNanos) {
            invalidate(key); return Optional.empty();
        }
        return Optional.of(entry.data.clone());
    }
    public void invalidate(String key) { Entry entry = entries.remove(key); if (entry != null) bytes -= entry.data.length; }
    public void clear() { entries.clear(); bytes = 0; }
    public int size() { return entries.size(); }
    public long bytes() { return bytes; }
}
