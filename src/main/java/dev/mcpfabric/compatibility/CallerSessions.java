package dev.mcpfabric.compatibility;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Internal capability sessions. Only authenticated server code may issue them. */
public final class CallerSessions {
    private record Entry(String owner, String credentialId, long started) {}
    private final Map<String,Entry> sessions = new HashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final int limit; private final int perCredentialLimit; private final long ttlNanos; private final Consumer<String> onClose;
    public CallerSessions(int limit, long ttlNanos) {
        this(limit,ttlNanos,ignored -> {});
    }
    public CallerSessions(int limit, long ttlNanos, Consumer<String> onClose) {
        this(limit,4,ttlNanos,onClose);
    }
    public CallerSessions(int limit, int perCredentialLimit, long ttlNanos, Consumer<String> onClose) {
        if(limit<1 || perCredentialLimit<1 || ttlNanos<1) throw new IllegalArgumentException();
        this.limit=limit; this.perCredentialLimit=perCredentialLimit; this.ttlNanos=ttlNanos; this.onClose=java.util.Objects.requireNonNull(onClose);
    }
    /** Credential id must be derived from successful authentication, never client params. */
    public Optional<String> issue(String credentialId,long now) {
        if(credentialId==null || credentialId.isBlank()) throw new IllegalArgumentException();
        expire(now); if(sessions.size()>=limit || sessions.values().stream().filter(e->e.credentialId.equals(credentialId)).count()>=perCredentialLimit)return Optional.empty();
        byte[] bytes=new byte[32]; String secret;
        do { random.nextBytes(bytes); secret=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); } while(sessions.containsKey(secret));
        sessions.put(secret,new Entry(UUID.randomUUID().toString(),credentialId,now)); return Optional.of(secret);
    }
    public Optional<String> owner(String secret,String authenticatedCredentialId,long now) {
        expire(now); Entry e=sessions.get(secret);
        if(e==null || authenticatedCredentialId==null || !e.credentialId.equals(authenticatedCredentialId))return Optional.empty();
        return Optional.of(e.owner);
    }
    public Optional<String> close(String secret,String authenticatedCredentialId,long now) {
        Optional<String> owner=owner(secret,authenticatedCredentialId,now);
        if(owner.isPresent()){sessions.remove(secret); onClose.accept(owner.get());} return owner;
    }
    public void expire(long now) {
        if(sessions.isEmpty())return;
        for(String secret : sessions.entrySet().stream().filter(e -> now<e.getValue().started || now-e.getValue().started>=ttlNanos).map(Map.Entry::getKey).toList()) {
            Entry e=sessions.remove(secret); if(e!=null)onClose.accept(e.owner);
        }
    }
    public void revokeInvalid(Predicate<String> valid) {
        if(sessions.isEmpty())return;
        for(String secret : sessions.entrySet().stream().filter(e -> !valid.test(e.getValue().credentialId)).map(Map.Entry::getKey).toList()) {
            Entry e=sessions.remove(secret); if(e!=null)onClose.accept(e.owner);
        }
    }
    public void clear() { for(Entry e : sessions.values().toArray(Entry[]::new))onClose.accept(e.owner); sessions.clear(); }
    public int size(){return sessions.size();}
}
