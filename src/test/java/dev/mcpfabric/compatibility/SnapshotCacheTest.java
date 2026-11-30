package dev.mcpfabric.compatibility;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotCacheTest {
    @Test void checksIdentityGenerationAndExpiryAndCopiesData() {
        var cache = new SnapshotCache(2, 10, 100);
        byte[] data = {1, 2}; assertTrue(cache.put("a", 1, 10, data)); data[0] = 9;
        byte[] result = cache.get("a", 1, 11, true).orElseThrow(); assertEquals(1, result[0]); result[0] = 8;
        assertEquals(1, cache.get("a", 1, 12, true).orElseThrow()[0]);
        assertTrue(cache.get("a", 1, 13, false).isEmpty());
        cache.put("a", 1, 10, data); assertTrue(cache.get("a", 2, 13, true).isEmpty());
        cache.put("a", 1, 10, data); assertTrue(cache.get("a", 1, 110, true).isEmpty());
        assertEquals(0, cache.bytes());
    }
    @Test void enforcesEntryAndByteBounds() {
        var cache = new SnapshotCache(2, 3, 100);
        assertTrue(cache.put("a", 1, 0, new byte[2]));
        assertTrue(cache.put("b", 1, 0, new byte[2]));
        assertTrue(cache.get("a", 1, 1, true).isEmpty()); assertEquals(2, cache.bytes());
        assertFalse(cache.put("c", 1, 0, new byte[4]));
        cache.clear(); assertEquals(0, cache.size()); assertEquals(0, cache.bytes());
    }
}
