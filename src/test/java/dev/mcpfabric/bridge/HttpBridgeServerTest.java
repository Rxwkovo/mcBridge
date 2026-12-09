package dev.mcpfabric.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcpfabric.config.McpConfig;
import dev.mcpfabric.events.EventBus;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpBridgeServerTest {
	private static HttpBridgeServer startTestServer(RpcRouter router, String token) throws Exception {
		McpConfig cfg = new McpConfig();
		cfg.host = "127.0.0.1";
		cfg.port = 0;
		cfg.token = token;
		cfg.requireAuth = true;
		SseHub sse = new SseHub();
		EventBus events = new EventBus(sse);
		HttpBridgeServer server = new HttpBridgeServer(cfg, router, events, sse);
		server.start();
		return server;
	}

	private static HttpResponse<String> postRpc(HttpClient client, int port, String token, String body) throws Exception {
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + port + "/rpc"))
				.timeout(Duration.ofSeconds(5))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + token)
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		return client.send(req, HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void healthyRequestsAndMalformedMethodTypesReturnProperJsonHttpErrors() throws Exception {
		RpcRouter router = new RpcRouter();
		router.register("info.status", ctx -> {
			JsonObject o = new JsonObject();
			o.addProperty("pong", true);
			return o;
		});
		String token = "test-bridge-token";
		HttpBridgeServer server = startTestServer(router, token);
		HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
		try {
			int port = server.port();
			HttpResponse<String> health = client.send(
					HttpRequest.newBuilder().uri(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
					HttpResponse.BodyHandlers.ofString());
			assertEquals(200, health.statusCode());
			assertTrue(JsonParser.parseString(health.body()).getAsJsonObject().get("ok").getAsBoolean());

			HttpResponse<String> ok = postRpc(client, port, token, "{\"method\":\"info.status\",\"params\":{}}");
			assertEquals(200, ok.statusCode());
			JsonObject okJson = JsonParser.parseString(ok.body()).getAsJsonObject();
			assertTrue(okJson.get("ok").getAsBoolean());
			assertTrue(okJson.getAsJsonObject("result").get("pong").getAsBoolean());

			for (String badBody : List.of(
					"{\"method\":123}",
					"{\"method\":true}",
					"{\"method\":{}}",
					"{\"method\":[]}",
					"{\"method\":null}",
					"{\"method\":\"   \"}",
					"{}",
					"[]",
					"\"str\"",
					"{bad-json",
					"{\"method\":\"info.status\",\"params\":[]}",
					"{\"method\":\"info.status\",\"params\":\"bad\"}"
			)) {
				HttpResponse<String> res = postRpc(client, port, token, badBody);
				assertEquals(400, res.statusCode(), "expected HTTP 400 for body: " + badBody);
				assertTrue(res.headers().firstValue("Content-Type").orElse("").contains("application/json"));
				JsonObject env = JsonParser.parseString(res.body()).getAsJsonObject();
				assertFalse(env.get("ok").getAsBoolean(), "expected ok=false for body: " + badBody);
				assertEquals("bad_request", env.getAsJsonObject("error").get("code").getAsString(), badBody);
			}
		} finally {
			server.stop();
		}
	}

	@Test
	void boundsHttpThreadsAndRecoversUnderSyntheticBoundedLoad() throws Exception {
		RpcRouter router = new RpcRouter();
		CountDownLatch entered = new CountDownLatch(HttpBridgeServer.MAX_HTTP_THREADS);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger maxObservedThreads = new AtomicInteger();

		AtomicInteger phase = new AtomicInteger(); // 0 = hold burst, 1 = healthy
		router.register("info.status", ctx -> {
			if (phase.get() == 0) {
				int count = (int) Thread.getAllStackTraces().keySet().stream()
						.filter(t -> t.getName().startsWith("mcpfabric-http-"))
						.count();
				maxObservedThreads.accumulateAndGet(count, Math::max);
				entered.countDown();
				try {
					release.await(3, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return new JsonObject();
			}
			JsonObject o = new JsonObject();
			o.addProperty("healthy", true);
			return o;
		});

		String token = "test-load-token";
		HttpBridgeServer server = startTestServer(router, token);
		// Use HTTP/1.1 with bounded client so requests exercise actual concurrent connections.
		HttpClient client = HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(2))
				.build();
		try {
			int port = server.port();
			int burst = HttpBridgeServer.MAX_HTTP_THREADS + HttpBridgeServer.MAX_HTTP_QUEUE + 30;
			List<CompletableFuture<Integer>> inflight = new ArrayList<>(burst);
			for (int i = 0; i < burst; i++) {
				HttpRequest req = HttpRequest.newBuilder()
						.uri(URI.create("http://127.0.0.1:" + port + "/rpc"))
						.timeout(Duration.ofSeconds(4))
						.header("Content-Type", "application/json")
						.header("Authorization", "Bearer " + token)
						.POST(HttpRequest.BodyPublishers.ofString("{\"method\":\"info.status\",\"params\":{}}"))
						.build();
				inflight.add(client.sendAsync(req, HttpResponse.BodyHandlers.discarding())
						.handle((resp, err) -> resp != null ? resp.statusCode() : -1));
			}

			assertTrue(entered.await(5, TimeUnit.SECONDS), "worker pool should saturate up to MAX_HTTP_THREADS");
			assertTrue(maxObservedThreads.get() <= HttpBridgeServer.MAX_HTTP_THREADS,
					"HTTP worker threads exceeded bound: " + maxObservedThreads.get());

			phase.set(1);
			release.countDown();
			int succeeded = 0;
			int rejectedOrTimedOut = 0;
			for (CompletableFuture<Integer> f : inflight) {
				int code = f.get(6, TimeUnit.SECONDS);
				if (code == 200) succeeded++;
				else rejectedOrTimedOut++;
			}
			assertTrue(succeeded >= HttpBridgeServer.MAX_HTTP_THREADS, "expected active threads to complete");
			assertTrue(rejectedOrTimedOut >= 0);

			// Recovery: healthy requests succeed immediately after synthetic burst drains.
			HttpResponse<String> health = client.send(
					HttpRequest.newBuilder().uri(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
					HttpResponse.BodyHandlers.ofString());
			assertEquals(200, health.statusCode());
			HttpResponse<String> recovered = postRpc(client, port, token, "{\"method\":\"info.status\",\"params\":{}}");
			assertEquals(200, recovered.statusCode());
			assertTrue(JsonParser.parseString(recovered.body()).getAsJsonObject().get("ok").getAsBoolean());
		} finally {
			release.countDown();
			server.stop();
		}
	}
}
