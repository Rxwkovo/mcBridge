package dev.mcpfabric.experiment;

import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded per-server-thread snapshot cache; invalidation is supplied by the caller. */
final class ProbeSnapshotCache {
    record Entry(JsonObject snapshot, long generation, long createdNanos) {}
    private final int capacity; private final long ttlNanos;
    private final Map<String,Entry> entries=new LinkedHashMap<>(16,0.75f,true);
    ProbeSnapshotCache(int capacity,long ttlNanos){if(capacity<1||ttlNanos<1)throw new IllegalArgumentException();this.capacity=capacity;this.ttlNanos=ttlNanos;}
    void put(String key,long generation,long now,JsonObject snapshot){entries.put(key,new Entry(snapshot.deepCopy(),generation,now));while(entries.size()>capacity)entries.remove(entries.keySet().iterator().next());}
    JsonObject get(String key,long generation,long now){Entry e=entries.get(key);if(e==null)return status("miss");if(e.generation()!=generation){entries.remove(key);return status("invalidated");}if(now<e.createdNanos() || now-e.createdNanos()>=ttlNanos){entries.remove(key);return status("stale");}JsonObject result=e.snapshot().deepCopy();result.addProperty("cache_status","cached");result.addProperty("cache_age_ns",now-e.createdNanos());return result;}
    void invalidate(String key){entries.remove(key);} void clear(){entries.clear();}
    private static JsonObject status(String status){JsonObject r=new JsonObject();r.addProperty("cache_status",status);return r;}
}
