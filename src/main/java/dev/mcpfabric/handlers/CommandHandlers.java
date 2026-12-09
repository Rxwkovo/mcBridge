package dev.mcpfabric.handlers;

import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.MainThread;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.handlers.support.CommandParameters;
import dev.mcpfabric.handlers.support.CommandRunner;
import dev.mcpfabric.handlers.support.Gates;
import net.minecraft.server.MinecraftServer;

/** {@code command.run} — execute an arbitrary server command and capture its output. */
public final class CommandHandlers {
	private CommandHandlers() {}

	public static void register(RpcRouter router) {
		router.register("command.run", ctx -> {
			Gates.commands();
			MinecraftServer server = ServerHolder.get();
			if (server == null) throw dev.mcpfabric.bridge.RpcException.noServer();

			final String cmd = CommandParameters.commandRun(ctx.getString("command"));

			return MainThread.call(server, McpFabric.config().callTimeoutMs, () -> {
				Gates.commands();
				return CommandRunner.run(server, cmd).toJson();
			});
		});
	}
}
