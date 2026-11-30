package dev.mcpfabric.compatibility;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.nio.charset.StandardCharsets;

/** Per-job serialized view budget; does not claim to measure JVM object overhead. */
public final class SnapshotAccumulator {
    private final int maxBytes;private int used;private final JsonArray values=new JsonArray();
    public SnapshotAccumulator(int maxBytes){if(maxBytes<1)throw new IllegalArgumentException();this.maxBytes=maxBytes;}
    public boolean add(JsonElement value){
        if(value==null)throw new IllegalArgumentException();
        int bytes=value.toString().getBytes(StandardCharsets.UTF_8).length;
        if(bytes>maxBytes-used)return false;
        values.add(value.deepCopy());used+=bytes;return true;
    }
    public JsonArray snapshot(){return values.deepCopy();}
    public int bytes(){return used;}
    public void clear(){while(!values.isEmpty())values.remove(values.size()-1);used=0;}
}
