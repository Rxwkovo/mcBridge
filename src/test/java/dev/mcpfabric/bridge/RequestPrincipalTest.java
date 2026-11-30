package dev.mcpfabric.bridge;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class RequestPrincipalTest {
    @Test void defaultContextHasNoTrustedIdentity() {
        var c=new RpcContext("x",new JsonObject());
        assertEquals(RequestPrincipal.UNAUTHENTICATED,c.principal()); assertNull(c.credentialId());
    }
    @Test void trustedContextPreservesCredentialClassAndIdentity() {
        var c=new RpcContext("x",new JsonObject(),RequestPrincipal.READ,"opaque");
        assertEquals(RequestPrincipal.READ,c.principal()); assertEquals("opaque",c.credentialId());
    }
}
