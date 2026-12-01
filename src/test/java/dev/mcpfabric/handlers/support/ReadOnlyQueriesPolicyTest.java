package dev.mcpfabric.handlers.support;

import com.google.gson.JsonObject;
import dev.mcpfabric.bridge.AccessPolicy;
import dev.mcpfabric.bridge.Json;
import dev.mcpfabric.bridge.ReadAccess;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.config.McpConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadOnlyQueriesPolicyTest {
	@AfterEach
	void resetPause() {
		Takeover.setPaused(false);
	}

	@Test
	void screenSessionAndUiQueriesWorkReadOnlyWithoutControlOrToast() {
		long beforeActionMillis = Takeover.lastActionMillis();
		Takeover.setPaused(true);

		McpConfig cfg = new McpConfig();
		cfg.accessMode = "READ_ONLY";
		cfg.allowAdmin = false;
		cfg.enablePlayerControl = false;
		cfg.enableUiControl = true;

		RpcRouter router = new RpcRouter();
		router.setGuard(PausePolicy.guard(cfg));
		router.register("screen.get", ctx -> Json.ok("screen"));
		router.register("session.worlds", ctx -> Json.ok("worlds"));
		router.register("ui.widgets", ctx -> Json.ok("widgets"));

		for (String method : new String[] {"screen.get", "session.worlds", "ui.widgets"}) {
			assertTrue(ReadAccess.allowed(method), method);
			assertTrue(AccessPolicy.allowed("READ_ONLY", false, method), method);
			assertTrue(PausePolicy.allowedWhilePaused(method), method);
			JsonObject res = router.dispatch(method, new JsonObject());
			assertTrue(res.get("ok").getAsBoolean(), method + " failed: " + res);
		}
		assertEquals(beforeActionMillis, Takeover.lastActionMillis(), "read-only queries must not trigger Takeover.noteAction toast");
	}
}
