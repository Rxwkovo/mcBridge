package dev.mcpfabric.handlers.support;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcpfabric.bridge.RpcException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApprovalsTest {
	private static JsonObject json(String s) {
		return JsonParser.parseString(s).getAsJsonObject();
	}

	@Test
	void groupsCoverCommandsWorldEditsAndPlayerAdmin() {
		assertEquals("command", Approvals.groupOf("command.run", json("{\"command\":\"kill @e\"}")));
		assertEquals("command", Approvals.groupOf("chat.send", json("{\"message\":\"/op Steve\"}")));
		assertNull(Approvals.groupOf("chat.send", json("{\"message\":\"hello\"}")));
		assertEquals("world_write", Approvals.groupOf("world.fill", json("{}")));
		assertEquals("players_admin", Approvals.groupOf("players.kick", json("{}")));
		assertNull(Approvals.groupOf("control.look", json("{}")));
		for (String g : new String[] {"command", "world_write", "players_admin"}) assertTrue(Approvals.GROUPS.contains(g));
	}

	@Test
	void theSummaryShowsTheCommandAndCannotBeDisguised() {
		assertEquals("/kill @e", Approvals.summary("command.run", json("{\"command\":\"kill @e\"}")));
		assertEquals("/op Steve", Approvals.summary("chat.send", json("{\"message\":\"/op Steve\"}")));
		// The formatting code sign and the newline are dropped, so the text cannot pretend to be something else.
		assertEquals("/say hikclick", Approvals.summary("command.run", json("{\"command\":\"say hi\\u00a7kclick\\n\"}")));
		String longCmd = "say " + "x".repeat(400);
		assertEquals(163, Approvals.summary("command.run", json("{\"command\":\"" + longCmd + "\"}")).length());
		assertTrue(Approvals.summary("players.kick", json("{\"player\":\"Alex\"}")).startsWith("players.kick {\"player\":\"Alex\"}"));
	}

	@Test
	void answeringWithoutAnythingWaitingReturnsNull() {
		assertNull(Approvals.answer(0, true));
		assertNull(Approvals.answer(99, false));
		Approvals.denyAll();
		assertTrue(Approvals.pending().isEmpty());
	}

	@Test
	void concurrentApprovalsAreStrictlyBoundedAndRecoverAfterAnswering() throws Exception {
		int total = 12;
		CountDownLatch shownMax = new CountDownLatch(Approvals.MAX_PENDING);
		AtomicInteger rejected = new AtomicInteger();
		AtomicInteger approvedCount = new AtomicInteger();
		Approvals.onRequest(p -> shownMax.countDown());
		var pool = Executors.newFixedThreadPool(total);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < total; i++) {
				futures.add(pool.submit(() -> {
					try {
						Approvals.require("command.run", json("{\"command\":\"say hi\"}"), List.of("command"), 5);
						approvedCount.incrementAndGet();
					} catch (RpcException e) {
						if ("unavailable".equals(e.code())) rejected.incrementAndGet();
					}
				}));
			}
			assertTrue(shownMax.await(3, TimeUnit.SECONDS), "expected MAX_PENDING requests to enter queue");
			// Give the remaining threads a moment to hit the occupancy cap.
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
			while (rejected.get() < total - Approvals.MAX_PENDING && System.nanoTime() < deadline) {
				Thread.sleep(10);
			}
			assertEquals(Approvals.MAX_PENDING, Approvals.pending().size(), "pending occupancy must never exceed MAX_PENDING");
			assertEquals(total - Approvals.MAX_PENDING, rejected.get(), "excess concurrent requests must be rejected");

			while (Approvals.answer(0, true) != null) {
				// approve all pending
			}
			for (Future<?> f : futures) f.get(5, TimeUnit.SECONDS);
			assertEquals(Approvals.MAX_PENDING, approvedCount.get());
			assertTrue(Approvals.pending().isEmpty());

			// Recovery: a subsequent approval succeeds after occupancy drains.
			Approvals.onRequest(p -> Approvals.answer(p.id(), true));
			Approvals.require("command.run", json("{\"command\":\"say recovered\"}"), List.of("command"), 5);
			assertTrue(Approvals.pending().isEmpty());
		} finally {
			Approvals.denyAll();
			Approvals.onRequest(null);
			pool.shutdownNow();
		}
	}
}
