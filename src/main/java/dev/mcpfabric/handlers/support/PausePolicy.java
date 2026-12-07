package dev.mcpfabric.handlers.support;

import dev.mcpfabric.bridge.ReadAccess;
import dev.mcpfabric.bridge.AccessPolicy;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.bridge.ThrowingSupplier;
import dev.mcpfabric.config.McpConfig;

import java.util.Set;

/**
 * Central pause enforcement classification across all RPC routes.
 *
 * <p>Reads ({@link ReadAccess}) and explicit stop/local-feedback operations keep working while the
 * player has paused the AI; every other route (writes, movement, commands, supervised mutators) is
 * refused at dispatch and at execution.
 */
public final class PausePolicy {
	private static final ThreadLocal<Long> request = new ThreadLocal<>();
	private static final Set<String> ALLOWED_NON_READS = Set.of(
			"control.stop",
			"control.stopUsing",
			"interact.stopBreaking",
			"nav.stop",
			"supervised.stop",
			"chat.showLocal");

	private PausePolicy() {}

	public static boolean allowedWhilePaused(String method) {
		return method != null && (ReadAccess.allowed(method) || ALLOWED_NON_READS.contains(method));
	}

	public static void enforceDispatch(String method) throws RpcException {
		if (!allowedWhilePaused(method)) {
			Gates.notPaused();
		}
	}

	public static RpcRouter.Guard guard(McpConfig config) {
		return (method, params) -> {
			if (!AccessPolicy.allowed(config.accessMode, config.allowAdmin, method)) {
				throw new RpcException("forbidden", "RPC is not authorized in the configured access mode.");
			}
			enforceDispatch(method);
			Approvals.require(method, params, config.requireApproval, Approvals.TIMEOUT_SECONDS);
			checkTicket(ticket());
		};
	}

	public static <T> T withinRequest(String method, ThrowingSupplier<T> call) throws Exception {
		Long prior = request.get();
		if (!allowedWhilePaused(method) && prior == null) request.set(Takeover.generation());
		try {
			return call.get();
		} finally {
			if (prior == null) request.remove();
		}
	}

	public static Long ticket() { return request.get(); }

	public static void checkTicket(Long captured) throws RpcException {
		if (captured == null) return;
		Gates.notPaused();
		if (captured != Takeover.generation()) {
			throw RpcException.unavailable("The player took control after this action started. Start a new request if appropriate.");
		}
	}
}
