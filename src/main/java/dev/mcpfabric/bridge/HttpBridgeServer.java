package dev.mcpfabric.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.mcpfabric.config.McpConfig;
import dev.mcpfabric.events.EventBus;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Embedded HTTP bridge built on the JDK's {@link HttpServer}. Routes:
 * <ul>
 *   <li>{@code GET  /health} — liveness, no auth</li>
 *   <li>{@code GET  /info}   — status snapshot (auth)</li>
 *   <li>{@code POST /rpc}    — JSON-RPC-style dispatch (auth)</li>
 *   <li>{@code GET  /events} — Server-Sent Events stream (auth)</li>
 * </ul>
 */
public final class HttpBridgeServer {
	/** Largest request body read; RPC calls are small JSON objects, NBT strings included. */
	private static final int MAX_BODY_BYTES = 1 << 20;
	static final int HTTP_BACKLOG = 64;
	static final int MAX_HTTP_THREADS = 40;
	static final int MAX_HTTP_QUEUE = 64;

	private final McpConfig cfg;
	private final RpcRouter router;
	private final EventBus events;
	private final SseHub sse;
	private final byte[] identitySalt = new byte[32];
	private final AtomicInteger probeLeases = new AtomicInteger();
	private final AtomicInteger probeRequests = new AtomicInteger();

	private HttpServer http;
	private ExecutorService executor;

	public HttpBridgeServer(McpConfig cfg, RpcRouter router, EventBus events, SseHub sse) {
		new java.security.SecureRandom().nextBytes(identitySalt);
		this.cfg = cfg;
		this.router = router;
		this.events = events;
		this.sse = sse;
	}

	public void start() throws IOException {
		http = HttpServer.create(new InetSocketAddress(cfg.host, cfg.port), HTTP_BACKLOG);

		AtomicInteger n = new AtomicInteger();
		ThreadFactory tf = r -> {
			Thread t = new Thread(r, "mcpfabric-http-" + n.incrementAndGet());
			t.setDaemon(true);
			return t;
		};
		ThreadPoolExecutor pool = new ThreadPoolExecutor(
				MAX_HTTP_THREADS, MAX_HTTP_THREADS,
				30L, TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(MAX_HTTP_QUEUE),
				tf,
				new ThreadPoolExecutor.AbortPolicy());
		pool.allowCoreThreadTimeOut(true);
		executor = pool;
		http.setExecutor(executor);

		http.createContext("/health", this::handleHealth);
		http.createContext("/info", this::handleInfo);
		http.createContext("/rpc", this::handleRpc);
		http.createContext("/events", this::handleEvents);
		if (Boolean.getBoolean("mechagent.experimentalCapabilityProbe")) http.createContext("/experimental/probe-lease", this::handleProbeLease);
		http.start();

		OwnerOnlyFiles.logInfo("[mcpfabric] HTTP bridge listening on http://{}:{}", cfg.host, port());
	}

	public int port() {
		return http != null ? http.getAddress().getPort() : cfg.port;
	}

	public void stop() {
		if (http != null) {
			http.stop(0);
			http = null;
		}
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	// --- handlers ----------------------------------------------------------------------------

	private void handleHealth(HttpExchange ex) throws IOException {
		JsonObject o = new JsonObject();
		o.addProperty("ok", true);
		o.addProperty("name", "mcpfabric");
		respond(ex, 200, Json.GSON.toJson(o));
	}

	private void handleInfo(HttpExchange ex) throws IOException {
		if (fromBrowser(ex) || !authorize(ex)) return;
		JsonObject env = router.dispatch("info.status", new JsonObject());
		// Return just the result for convenience; fall back to the envelope on error.
		Object result = env.has("result") ? env.get("result") : env;
		respond(ex, 200, Json.GSON.toJson(result));
	}

	private void handleRpc(HttpExchange ex) throws IOException {
		if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
			respond(ex, 405, Json.GSON.toJson(Json.envelopeError("method_not_allowed", "Use POST.", null)));
			return;
		}
		if (fromBrowser(ex)) return;
		Access access = access(ex);
		if (access == null) return;
		// A page can send a cross-site text/plain POST without a CORS preflight; JSON cannot.
		String type = ex.getRequestHeaders().getFirst("Content-Type");
		if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json")) {
			respond(ex, 415, Json.GSON.toJson(Json.envelopeError("unsupported_media_type", "Content-Type must be application/json.", null)));
			return;
		}

		String body = readBody(ex);
		if (body == null) {
			respond(ex, 413, Json.GSON.toJson(Json.envelopeError("payload_too_large",
					"Request body exceeds " + MAX_BODY_BYTES + " bytes.", null)));
			return;
		}
		JsonElement parsed;
		try {
			parsed = Json.GSON.fromJson(body, JsonElement.class);
		} catch (Exception e) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "Body must be a JSON object.", null)));
			return;
		}
		if (parsed == null) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "Empty body.", null)));
			return;
		}
		if (!parsed.isJsonObject()) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "Body must be a JSON object.", null)));
			return;
		}
		JsonObject req = parsed.getAsJsonObject();

		JsonElement methodEl = req.get("method");
		if (methodEl == null || methodEl.isJsonNull()) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "Missing 'method'.", null)));
			return;
		}
		if (!methodEl.isJsonPrimitive() || !methodEl.getAsJsonPrimitive().isString()) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "'method' must be a string.", null)));
			return;
		}
		String method = methodEl.getAsString();
		if (method.isBlank()) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "Missing 'method'.", null)));
			return;
		}
		JsonElement paramsEl = req.get("params");
		if (paramsEl != null && !paramsEl.isJsonNull() && !paramsEl.isJsonObject()) {
			respond(ex, 400, Json.GSON.toJson(Json.envelopeError("bad_request", "'params' must be a JSON object.", null)));
			return;
		}
		JsonObject params = paramsEl != null && paramsEl.isJsonObject() ? paramsEl.getAsJsonObject() : new JsonObject();

		if (access == Access.READ && !ReadAccess.allowed(method)) {
			respond(ex, 403, Json.GSON.toJson(Json.envelopeError("forbidden",
					"This token may only read the game; '" + method + "' needs the full token.", null)));
			return;
		}
		RequestPrincipal principal = !cfg.requireAuth || cfg.token == null || cfg.token.isBlank()
				? RequestPrincipal.UNAUTHENTICATED : access == Access.READ ? RequestPrincipal.READ : RequestPrincipal.FULL;
		String credentialId = principal == RequestPrincipal.UNAUTHENTICATED ? null
				: credentialIdentity(ex.getRequestHeaders().getFirst("Authorization"));
		boolean probe=method!=null && method.startsWith("experimental.probe") && router.has(method);
		if(probe){int count;do{count=probeRequests.get();if(count>=32){respond(ex,503,Json.GSON.toJson(Json.envelopeError("busy","Experimental probe request limit reached.",null)));return;}}while(!probeRequests.compareAndSet(count,count+1));}
		try { JsonObject env = router.dispatch(method, params, principal, credentialId); respond(ex, 200, Json.GSON.toJson(env)); }
		finally { if(probe)probeRequests.decrementAndGet(); }
	}

	private void handleEvents(HttpExchange ex) throws IOException {
		if (fromBrowser(ex) || !authorize(ex)) return;

		Set<String> filter = parseTypeFilter(ex.getRequestURI().getQuery());
		// Each stream holds a worker thread for as long as the client stays connected.
		SseHub.Subscriber sub = sse.register(filter);
		if (sub == null) {
			respond(ex, 503, Json.GSON.toJson(Json.envelopeError("too_many_streams",
					"At most " + SseHub.MAX_SUBSCRIBERS + " event streams may be open at once.", null)));
			return;
		}
		ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
		ex.getResponseHeaders().set("Cache-Control", "no-cache");
		ex.getResponseHeaders().set("Connection", "keep-alive");
		try {
			ex.sendResponseHeaders(200, 0); // 0 => streaming, connection stays open
			try (OutputStream os = ex.getResponseBody()) {
				writeSse(os, ": connected, lastEventId=" + events.lastId() + "\n\n");
				while (true) {
					String event = sub.poll(15000);
					if (event == null) {
						writeSse(os, ": keepalive\n\n"); // comment heartbeat
					} else {
						writeSse(os, "data: " + event + "\n\n");
					}
				}
			}
		} catch (IOException | InterruptedException closed) {
			// client disconnected or thread interrupted
		} finally {
			sse.unregister(sub);
		}
	}

	/** Optional bounded lease: loss of the stream closes its experimental session. */
	private void handleProbeLease(HttpExchange ex) throws IOException {
		if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) { respond(ex,405,"{}"); return; }
		if (fromBrowser(ex)) return;
		Access access=access(ex); if(access==null)return;
		if(!cfg.requireAuth || cfg.token==null || cfg.token.isBlank()) { respond(ex,403,"{}"); return; }
		String session=ex.getRequestHeaders().getFirst("X-MechAgent-Probe-Session");
		if(session==null || session.length()!=43) { respond(ex,400,"{}"); return; }
		RequestPrincipal principal=access==Access.READ?RequestPrincipal.READ:RequestPrincipal.FULL;
		String credentialId=credentialIdentity(ex.getRequestHeaders().getFirst("Authorization"));
		JsonObject params=new JsonObject();params.addProperty("session",session);
		int count; do { count=probeLeases.get(); if(count>=8){respond(ex,503,"{}");return;} } while(!probeLeases.compareAndSet(count,count+1));
		try {
			if(!probeLeaseValid(params,principal,credentialId)) { respond(ex,403,"{}"); return; }
			ex.getResponseHeaders().set("Content-Type","text/event-stream; charset=utf-8");
			ex.getResponseHeaders().set("Cache-Control","no-store");
			ex.sendResponseHeaders(200,0);
			try(OutputStream out=ex.getResponseBody()){
				long started=System.nanoTime();
				while(System.nanoTime()-started<30_000_000_000L && probeLeaseValid(params,principal,credentialId)){writeSse(out,": lease\n\n");Thread.sleep(3000);}
			}
		} catch(IOException closed) {
			// Expected when the client disconnects.
		} catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
		finally {
			probeLeases.decrementAndGet();
			router.dispatch("experimental.probeClose",params,principal,credentialId);
			ex.close();
		}
	}

	private boolean probeLeaseValid(JsonObject params,RequestPrincipal principal,String credentialId) {
		JsonObject result=router.dispatch("experimental.probeLeaseCheck",params,principal,credentialId);
		return result.has("ok") && result.get("ok").getAsBoolean() && result.has("result") && result.get("result").isJsonObject()
				&& result.getAsJsonObject("result").has("valid") && result.getAsJsonObject("result").get("valid").getAsBoolean();
	}

	// --- helpers -----------------------------------------------------------------------------

	/**
	 * Refuses requests made by web pages. The bridge serves local MCP clients, which send no Origin;
	 * a browser always sends one on a cross-site request, and binding to loopback does not keep a page
	 * the user opens from reaching it.
	 */
	private static boolean fromBrowser(HttpExchange ex) throws IOException {
		if (ex.getRequestHeaders().getFirst("Origin") == null) return false;
		respond(ex, 403, Json.GSON.toJson(Json.envelopeError("forbidden",
				"Requests from web pages (with an Origin header) are refused: the bridge is for local MCP clients.", null)));
		return true;
	}

	/** What a request may do: the full token, the read-only token, or nothing (null, already answered). */
	enum Access { FULL, READ }

	private boolean authorize(HttpExchange ex) throws IOException {
		return access(ex) != null;
	}

	private Access access(HttpExchange ex) throws IOException {
		if (!cfg.requireAuth || cfg.token == null || cfg.token.isBlank()) {
			return Access.FULL;
		}
		String auth = ex.getRequestHeaders().getFirst("Authorization");
		if (auth != null && constantTimeEquals(auth, "Bearer " + cfg.token)) {
			return Access.FULL;
		}
		if (auth != null && cfg.readToken != null && !cfg.readToken.isBlank() && constantTimeEquals(auth, "Bearer " + cfg.readToken)) {
			return Access.READ;
		}
		ex.getResponseHeaders().set("WWW-Authenticate", "Bearer");
		respond(ex, 401, Json.GSON.toJson(Json.envelopeError("unauthorized", "Missing or invalid bearer token.", null)));
		return null;
	}

	private static boolean constantTimeEquals(String a, String b) {
		byte[] x = a.getBytes(StandardCharsets.UTF_8);
		byte[] y = b.getBytes(StandardCharsets.UTF_8);
		if (x.length != y.length) return false;
		int r = 0;
		for (int i = 0; i < x.length; i++) r |= x[i] ^ y[i];
		return r == 0;
	}

	private String credentialIdentity(String authorization) {
		try {
			var digest = java.security.MessageDigest.getInstance("SHA-256");
			digest.update(identitySalt);
			return java.util.HexFormat.of().formatHex(digest.digest(authorization.getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
	}

	/** Used on the server thread to revoke long-lived experimental work after token changes. */
	public boolean credentialIsActive(String id) {
		if (id == null || !cfg.requireAuth || cfg.token == null || cfg.token.isBlank()) return false;
		if (constantTimeEquals(id, credentialIdentity("Bearer " + cfg.token))) return true;
		return cfg.readToken != null && !cfg.readToken.isBlank()
				&& constantTimeEquals(id, credentialIdentity("Bearer " + cfg.readToken));
	}

	private static Set<String> parseTypeFilter(String query) {
		Set<String> filter = new HashSet<>();
		if (query != null) {
			for (String part : query.split("&")) {
				int eq = part.indexOf('=');
				if (eq > 0 && part.substring(0, eq).equals("types")) {
					for (String t : part.substring(eq + 1).split(",")) {
						if (!t.isBlank()) filter.add(t.trim());
					}
				}
			}
		}
		return filter;
	}

	/** The request body as text, or null when it is larger than {@link #MAX_BODY_BYTES}. */
	private static String readBody(HttpExchange ex) throws IOException {
		String declared = ex.getRequestHeaders().getFirst("Content-Length");
		try {
			if (declared != null && Long.parseLong(declared.trim()) > MAX_BODY_BYTES) return null;
		} catch (NumberFormatException ignored) {
			// no usable length: the read below still stops at the limit
		}
		try (InputStream is = ex.getRequestBody()) {
			byte[] bytes = is.readNBytes(MAX_BODY_BYTES + 1);
			return bytes.length > MAX_BODY_BYTES ? null : new String(bytes, StandardCharsets.UTF_8);
		}
	}

	private static void respond(HttpExchange ex, int code, String json) throws IOException {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		ex.sendResponseHeaders(code, bytes.length);
		try (OutputStream os = ex.getResponseBody()) {
			os.write(bytes);
		}
	}

	private static void writeSse(OutputStream os, String s) throws IOException {
		os.write(s.getBytes(StandardCharsets.UTF_8));
		os.flush();
	}
}
