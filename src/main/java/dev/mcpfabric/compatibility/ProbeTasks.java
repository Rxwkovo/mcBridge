package dev.mcpfabric.compatibility;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Consumer;

/** Server-thread confined registry. Owner identities must be supplied by trusted authentication. */
public final class ProbeTasks<T extends AutoCloseable> implements AutoCloseable {
    private record Entry<T>(String owner, T task, long created, long bytes) {}
    private final SecureRandom random = new SecureRandom();
    private final Map<String,Entry<T>> tasks = new HashMap<>();
    private final int maxGlobal, maxPerOwner;
    private final long ttlNanos, maxBytes;
    private long bytes;

    public ProbeTasks(int maxGlobal, int maxPerOwner, long ttlNanos, long maxBytes) {
        if (maxGlobal < 1 || maxPerOwner < 1 || ttlNanos < 1 || maxBytes < 1) throw new IllegalArgumentException();
        this.maxGlobal=maxGlobal; this.maxPerOwner=maxPerOwner; this.ttlNanos=ttlNanos; this.maxBytes=maxBytes;
    }
    /** Ownership transfer occurs only on success. Caller closes a task rejected here. */
    public Optional<String> create(String owner, T task, long cost, long now, BooleanSupplier authorized) {
        if (owner == null || owner.isBlank() || task == null || cost < 0 || authorized == null) throw new IllegalArgumentException();
        if (!canCreate(owner,cost,now,authorized)) return Optional.empty();
        byte[] entropy = new byte[32]; String id;
        do { random.nextBytes(entropy); id=Base64.getUrlEncoder().withoutPadding().encodeToString(entropy); } while(tasks.containsKey(id));
        tasks.put(id, new Entry<>(owner,task,now,cost)); bytes += cost; return Optional.of(id);
    }
    public boolean canCreate(String owner,long cost,long now,BooleanSupplier authorized) {
        if(owner==null || owner.isBlank() || cost<0 || authorized==null)throw new IllegalArgumentException();
        expire(now);
        return authorized.getAsBoolean() && tasks.size()<maxGlobal && cost<=maxBytes-bytes
                && tasks.values().stream().filter(e -> e.owner.equals(owner)).count()<maxPerOwner;
    }
    /** Authorization is reevaluated even for an existing handle. Denial closes the owned task. */
    public Optional<T> get(String owner, String id, long now, BooleanSupplier authorized) {
        expire(now); Entry<T> e=tasks.get(id);
        if (e == null || owner == null || !e.owner.equals(owner)) return Optional.empty();
        if (authorized == null || !authorized.getAsBoolean()) { remove(id); return Optional.empty(); }
        return Optional.of(e.task);
    }
    public boolean cancel(String owner, String id) {
        Entry<T> e=tasks.get(id); if(e==null || owner==null || !e.owner.equals(owner)) return false;
        remove(id); return true;
    }
    public void closeOwner(String owner) {
        for (String id : tasks.entrySet().stream().filter(e -> e.getValue().owner.equals(owner)).map(Map.Entry::getKey).toList()) remove(id);
    }
    public void visit(Consumer<T> action) { if(tasks.isEmpty())return;for(Entry<T> entry:tasks.values())action.accept(entry.task); }
    public long count(Predicate<T> predicate) { return tasks.values().stream().filter(e->predicate.test(e.task)).count(); }
    public void closeWhere(Predicate<T> predicate) {
        if(tasks.isEmpty())return;
        for(String id:tasks.entrySet().stream().filter(e->predicate.test(e.getValue().task)).map(Map.Entry::getKey).toList())remove(id);
    }
    public void expire(long now) {
        if(tasks.isEmpty())return;
        for (String id : tasks.entrySet().stream().filter(e -> now < e.getValue().created || now-e.getValue().created >= ttlNanos).map(Map.Entry::getKey).toList()) remove(id);
    }
    private void remove(String id) {
        Entry<T> e=tasks.remove(id); if(e==null)return; bytes-=e.bytes;
        try { e.task.close(); } catch (Exception ignored) { /* cleanup continues for all tasks */ }
    }
    public int size() { return tasks.size(); }
    public long bytes() { return bytes; }
    @Override public void close() { for (String id : tasks.keySet().toArray(String[]::new)) remove(id); }
}
