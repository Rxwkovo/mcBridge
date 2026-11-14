package dev.mcpfabric.compatibility;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class SnapshotAccumulatorTest {
    @Test void enforcesUtf8LimitAndCopiesResults() {
        var input=new JsonObject();input.addProperty("x","中");int size=input.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        var a=new SnapshotAccumulator(size);assertTrue(a.add(input));assertEquals(size,a.bytes());
        input.addProperty("x","changed");assertEquals("中",a.snapshot().get(0).getAsJsonObject().get("x").getAsString());
        assertFalse(a.add(input));assertEquals(size,a.bytes());
        var result=a.snapshot();result.get(0).getAsJsonObject().addProperty("x","tampered");
        assertEquals("中",a.snapshot().get(0).getAsJsonObject().get("x").getAsString());
        a.clear();assertEquals(0,a.bytes());assertEquals(0,a.snapshot().size());
    }
}
