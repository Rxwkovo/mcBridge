package dev.mcpfabric.handlers.support;

import com.google.gson.JsonObject;
import dev.mcpfabric.bridge.Json;
import dev.mcpfabric.bridge.MainThread;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.config.McpConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PausePolicyTest {
	private static final List<String> WRITE_ROUTES = List.of(
			"world.setBlock", "world.fill", "world.setTime", "world.setWeather",
			"entities.summon", "entities.remove",
			"players.teleport", "players.setGameMode", "players.give",
			"players.applyEffect", "players.message", "players.kick",
			"command.run", "chat.send",
			"construction.preview", "construction.commit", "construction.undo",
			"telemetry.createMeter", "telemetry.stopMeter", "telemetry.create", "telemetry.update", "telemetry.pause",
			"supervised.begin", "supervised.end", "supervised.readBlock", "supervised.setBlock",
			"supervised.command", "supervised.reconcile", "supervised.input",
			"supervised.enterWorld", "supervised.leaveWorld",
			"control.setInput", "control.jumpOnce", "control.look", "control.lookAt", "control.startUsing",
			"interact.breakBlock", "interact.placeBlock", "interact.useItem",
			"interact.attackEntity", "interact.useEntity", "interact.dropItem",
			"inventory.selectHotbar", "inventory.dropSlot", "inventory.swapSlots",
			"container.open", "container.click", "container.transfer", "container.close",
			"craft.place", "nav.pathTo",
			"screen.close", "session.join",
			"ui.click", "ui.setText",
			"future.writeAlias"
	);

	private static final List<String> READ_ROUTES = List.of(
			"info.status", "info.capabilities", "info.environmentCapabilities", "session.info",
			"world.getBlock", "world.getBlocks", "world.findBlocks", "world.getTimeAndWeather",
			"world.getDimensions", "world.raycast", "world.listRegisteredBlocks", "world.inspectRecipe",
			"entities.query", "entities.get", "players.list", "players.get",
			"chat.getRecent", "events.getRecent",
			"player.getState", "player.getInventory", "player.getEquipment", "player.getStatusEffects",
			"vision.screenshot", "vision.describeScene",
			"perception.scan", "perception.blocks", "perception.entities",
			"recipes.query", "nav.status",
			"screen.get", "ui.widgets", "session.worlds",
			"supervised.status", "construction.query",
			"telemetry.list", "telemetry.get", "telemetry.history", "telemetry.metrics", "telemetry.queryMeter"
	);

	private static final List<String> STOP_AND_LOCAL_ROUTES = List.of(
			"control.stop", "control.stopUsing", "interact.stopBreaking",
			"nav.stop", "supervised.stop", "chat.showLocal"
	);

	@AfterEach
	void resetPause() {
		Takeover.setPaused(false);
	}

	@Test
	void dispatchRefusesAllWritesWhilePausedAndAllowsReadsAndStops() {
		McpConfig cfg = new McpConfig();
		cfg.accessMode = "ADMIN";
		cfg.allowAdmin = true;

		RpcRouter router = new RpcRouter();
		router.setGuard(PausePolicy.guard(cfg));
		AtomicInteger writesExecuted = new AtomicInteger();
		AtomicInteger readsExecuted = new AtomicInteger();

		for (String route : WRITE_ROUTES) {
			router.register(route, ctx -> {
				writesExecuted.incrementAndGet();
				return Json.ok("wrote");
			});
		}
		for (String route : READ_ROUTES) {
			router.register(route, ctx -> {
				readsExecuted.incrementAndGet();
				return Json.ok("read");
			});
		}
		for (String route : STOP_AND_LOCAL_ROUTES) {
			router.register(route, ctx -> Json.ok("stopped"));
		}

		Takeover.setPaused(true);

		for (String route : WRITE_ROUTES) {
			assertFalse(PausePolicy.allowedWhilePaused(route), route);
			JsonObject env = router.dispatch(route, new JsonObject());
			assertFalse(env.get("ok").getAsBoolean(), "expected paused refusal for " + route);
			assertEquals("unavailable", env.getAsJsonObject("error").get("code").getAsString(), route);
		}
		assertEquals(0, writesExecuted.get(), "no write handler may run when paused");

		for (String route : READ_ROUTES) {
			assertTrue(PausePolicy.allowedWhilePaused(route), route);
			JsonObject env = router.dispatch(route, new JsonObject());
			assertTrue(env.get("ok").getAsBoolean(), "read should succeed while paused: " + route);
		}
		assertEquals(READ_ROUTES.size(), readsExecuted.get());

		for (String route : STOP_AND_LOCAL_ROUTES) {
			assertTrue(PausePolicy.allowedWhilePaused(route), route);
			JsonObject env = router.dispatch(route, new JsonObject());
			assertTrue(env.get("ok").getAsBoolean(), "stop/local should succeed while paused: " + route);
		}

		// Resuming allows next write
		Takeover.setPaused(false);
		JsonObject resumed = router.dispatch("world.setBlock", new JsonObject());
		assertTrue(resumed.get("ok").getAsBoolean());
		assertEquals(1, writesExecuted.get());
	}

	@Test
	void queuedTickExecutionRefusesIfPausedAfterDispatch() {
		List<Runnable> serverTickQueue = new ArrayList<>();
		AtomicInteger sideEffects = new AtomicInteger();

		// Dispatched before pause: passes dispatch gate and queues onto server tick.
		Takeover.setPaused(false);
		assertThrowsNothing(() -> PausePolicy.enforceDispatch("command.run"));
		serverTickQueue.add(() -> {
			try {
				Gates.notPaused();
				sideEffects.incrementAndGet();
			} catch (RpcException refused) {
				assertEquals("unavailable", refused.code());
			}
		});

		// Player triggers takeover before server tick drains the queue.
		Takeover.setPaused(true);
		serverTickQueue.forEach(Runnable::run);
		assertEquals(0, sideEffects.get(), "queued work must not mutate state after pause");
	}

	@Test
	void queuedWriteIsDiscardedEvenIfThePlayerResumesBeforeTheTick() throws Exception {
		var queued = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
		var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
		try {
			McpConfig config = new McpConfig();
			config.accessMode = "ADMIN";
			config.allowAdmin = true;
			RpcRouter router = new RpcRouter();
			router.setGuard(PausePolicy.guard(config));
			AtomicInteger writes = new AtomicInteger();
			router.register("world.setBlock", ctx -> MainThread.call(queued::add, 2000, () -> {
				writes.incrementAndGet();
				return Json.ok("wrote");
			}));
			var response = pool.submit(() -> router.dispatch("world.setBlock", new JsonObject()));
			Runnable task = queued.poll(2, java.util.concurrent.TimeUnit.SECONDS);
			org.junit.jupiter.api.Assertions.assertNotNull(task);
			Takeover.setPaused(true);
			Takeover.setPaused(false);
			task.run();
			assertEquals("unavailable", response.get().getAsJsonObject("error").get("code").getAsString());
			assertEquals(0, writes.get());
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void readOnlyAndRegionBuildModesPreserveAccessPolicyWithPause() {
		McpConfig ro = new McpConfig();
		ro.accessMode = "READ_ONLY";
		ro.allowAdmin = false;
		RpcRouter router = new RpcRouter();
		router.setGuard(PausePolicy.guard(ro));
		router.register("world.getBlock", ctx -> Json.ok("read"));
		router.register("construction.commit", ctx -> Json.ok("write"));

		Takeover.setPaused(true);
		assertTrue(router.dispatch("world.getBlock", new JsonObject()).get("ok").getAsBoolean());
		JsonObject forbidden = router.dispatch("construction.commit", new JsonObject());
		assertEquals("forbidden", forbidden.getAsJsonObject("error").get("code").getAsString());
	}

	@FunctionalInterface
	private interface ThrowingRunnable {
		void run() throws RpcException;
	}

	private static void assertThrowsNothing(ThrowingRunnable r) {
		try {
			r.run();
		} catch (RpcException e) {
			throw new AssertionError("Unexpected RpcException: " + e.code() + " " + e.getMessage(), e);
		}
	}
}
