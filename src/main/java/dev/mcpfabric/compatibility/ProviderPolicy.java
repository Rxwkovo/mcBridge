package dev.mcpfabric.compatibility;

import java.util.Map;

/** Exact-match operator policy. No implicit trust across mod versions or devices. */
public final class ProviderPolicy {
    public record Key(String modId, String version, String blockId, String capability) {
        public Key {
            if (modId == null || modId.isBlank() || version == null || version.isBlank()
                    || blockId == null || blockId.isBlank() || capability == null || capability.isBlank()
                    || modId.length()>128 || version.length()>128 || blockId.length()>512 || capability.length()>16)
                throw new IllegalArgumentException();
        }
    }
    public enum Decision { DISABLED, SINGLE_ONLY, BATCH }
    private final Map<Key, Decision> rules;
    private final Decision fallback;
    public ProviderPolicy(Map<Key, Decision> rules) { this(rules,Decision.SINGLE_ONLY); }
    public ProviderPolicy(Map<Key, Decision> rules,Decision fallback) { this.rules = Map.copyOf(rules); this.fallback=java.util.Objects.requireNonNull(fallback); }
    public Decision decision(Key key) { return rules.getOrDefault(key, fallback); }
    public boolean permits(Key key, boolean batch) {
        Decision d=decision(key); return d == Decision.BATCH || (!batch && d == Decision.SINGLE_ONLY);
    }
}
