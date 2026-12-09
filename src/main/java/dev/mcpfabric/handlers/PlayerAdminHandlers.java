package dev.mcpfabric.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.MainThread;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.handlers.support.CommandParameters;
import dev.mcpfabric.handlers.support.Gates;
import dev.mcpfabric.handlers.support.CommandRunner;
import dev.mcpfabric.handlers.support.Levels;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;
import java.util.UUID;

/** Server-side player administration: list/get + teleport/gamemode/give/effect/message/kick. */
public final class PlayerAdminHandlers {
	private PlayerAdminHandlers() {}

	public static void register(RpcRouter router) {
		router.register("players.list", ctx -> onServer(server -> {
			JsonArray arr = new JsonArray();
			for (ServerPlayer p : server.getPlayerList().getPlayers()) {
				arr.add(describe(p));
			}
			JsonObject o = new JsonObject();
			o.addProperty("count", arr.size());
			o.add("players", arr);
			return o;
		}));

		router.register("players.get", ctx -> onServer(server -> describe(require(server, ctx.getString("player")))));

		router.register("players.teleport", ctx -> onAdminServer(server -> {
			ServerPlayer p = require(server, ctx.getString("player"));
			String name = CommandParameters.safePlayerName(playerName(p));
			double x = ctx.getDouble("x"), y = ctx.getDouble("y"), z = ctx.getDouble("z");
			boolean hasYaw = ctx.has("yaw"), hasPitch = ctx.has("pitch");
			if (hasYaw != hasPitch) {
				throw RpcException.badRequest("Provide both 'yaw' and 'pitch' together.");
			}
			StringBuilder tp = new StringBuilder("teleport ").append(name).append(' ')
					.append(CommandRunner.num(x)).append(' ').append(CommandRunner.num(y)).append(' ').append(CommandRunner.num(z));
			if (hasYaw) {
				tp.append(' ').append(CommandRunner.num(ctx.getDouble("yaw")))
						.append(' ').append(CommandRunner.num(ctx.getDouble("pitch")));
			}
			String cmd = tp.toString();
			if (ctx.has("dimension")) {
				ServerLevel targetLevel = Levels.resolve(server, ctx.getString("dimension"));
				cmd = "execute in " + Levels.dimensionId(targetLevel) + " run " + cmd;
			}
			return CommandRunner.run(server, cmd).toJson();
		}));

		router.register("players.setGameMode", ctx -> onAdminServer(server -> {
			ServerPlayer p = require(server, ctx.getString("player"));
			String name = CommandParameters.safePlayerName(playerName(p));
			CommandParameters.GameMode mode = CommandParameters.GameMode.parse(ctx.getString("mode"));
			return CommandRunner.run(server, "gamemode " + mode.id() + " " + name).toJson();
		}));

		router.register("players.give", ctx -> onAdminServer(server -> {
			ServerPlayer p = require(server, ctx.getString("player"));
			String name = CommandParameters.safePlayerName(playerName(p));
			String itemId = CommandParameters.canonicalId(ctx.getString("itemId"), "itemId");
			if (!Levels.isRegisteredItem(itemId)) {
				throw RpcException.badRequest("Unknown itemId: " + itemId);
			}
			String nbt = CommandParameters.itemDataSuffix(ctx.optString("nbt", ""));
			Gates.dataTags(nbt);
			int count = CommandParameters.requireRange(ctx.optInt("count", 1), 1, CommandParameters.MAX_GIVE_COUNT, "count");
			return CommandRunner.run(server, "give " + name + " " + itemId + nbt + " " + count).toJson();
		}));

		router.register("players.applyEffect", ctx -> onAdminServer(server -> {
			ServerPlayer p = require(server, ctx.getString("player"));
			String name = CommandParameters.safePlayerName(playerName(p));
			String effectId = CommandParameters.canonicalId(ctx.getString("effectId"), "effectId");
			if (!Levels.isRegisteredEffect(effectId)) {
				throw RpcException.badRequest("Unknown effectId: " + effectId);
			}
			int seconds = CommandParameters.requireRange(ctx.optInt("durationSeconds", 30), 1, CommandParameters.MAX_EFFECT_DURATION_SECONDS, "durationSeconds");
			int amplifier = CommandParameters.requireRange(ctx.optInt("amplifier", 0), 0, CommandParameters.MAX_EFFECT_AMPLIFIER, "amplifier");
			boolean hideParticles = !ctx.optBool("showParticles", true);
			String cmd = String.format(Locale.ROOT, "effect give %s %s %d %d %b",
					name, effectId, seconds, amplifier, hideParticles);
			return CommandRunner.run(server, cmd).toJson();
		}));

		router.register("players.message", ctx -> onAdminServer(server -> {
			String target = ctx.getString("player");
			String text = CommandParameters.singleLineText(ctx.getString("text"), "text", CommandParameters.MAX_MESSAGE_LENGTH);
			String selector;
			if (target.equalsIgnoreCase("@all") || target.equals("@a")) {
				selector = "@a";
			} else {
				selector = CommandParameters.safePlayerName(playerName(require(server, target)));
			}
			JsonObject component = new JsonObject();
			component.addProperty("text", text);
			String cmd = "tellraw " + selector + " " + component;
			return CommandRunner.run(server, cmd).toJson();
		}));

		router.register("players.kick", ctx -> onAdminServer(server -> {
			ServerPlayer p = require(server, ctx.getString("player"));
			String name = CommandParameters.safePlayerName(playerName(p));
			String reason = ctx.has("reason")
					? CommandParameters.singleLineText(ctx.getString("reason"), "reason", CommandParameters.MAX_REASON_LENGTH)
					: null;
			String cmd = "kick " + name + (reason != null && !reason.isBlank() ? " " + reason : "");
			return CommandRunner.run(server, cmd).toJson();
		}));
	}

	/** The player's profile name. authlib's {@code GameProfile} became a record ({@code name()}) in 1.21.9. */
	private static String playerName(ServerPlayer p) {
		//? if <1.21.9 {
		return p.getGameProfile().getName();
		//?} else
		/*return p.getGameProfile().name();*/
	}

	private static ServerPlayer require(MinecraftServer server, String ref) throws RpcException {
		ServerPlayer p = find(server, ref);
		if (p == null) throw RpcException.notFound("No online player matching: " + ref);
		return p;
	}

	private static ServerPlayer find(MinecraftServer server, String ref) {
		try {
			UUID uuid = UUID.fromString(ref);
			return server.getPlayerList().getPlayer(uuid);
		} catch (IllegalArgumentException ignored) {
			return server.getPlayerList().getPlayerByName(ref);
		}
	}

	private static JsonObject describe(ServerPlayer p) {
		JsonObject o = new JsonObject();
		o.addProperty("name", playerName(p));
		o.addProperty("uuid", p.getUUID().toString());
		o.addProperty("x", p.getX());
		o.addProperty("y", p.getY());
		o.addProperty("z", p.getZ());
		o.addProperty("yaw", p.getYRot());
		o.addProperty("pitch", p.getXRot());
		//? if <1.21.11 {
		o.addProperty("dimension", p.level().dimension().location().toString());
		//?} else
		/*o.addProperty("dimension", p.level().dimension().identifier().toString());*/
		o.addProperty("health", p.getHealth());
		o.addProperty("maxHealth", p.getMaxHealth());
		o.addProperty("food", p.getFoodData().getFoodLevel());
		o.addProperty("gameMode", p.gameMode.getGameModeForPlayer().getName());
		o.addProperty("ping", p.connection.latency());
		o.addProperty("xpLevel", p.experienceLevel);
		return o;
	}

	private interface ServerWork {
		JsonElement run(MinecraftServer server) throws RpcException;
	}

	private static JsonElement onServer(ServerWork work) throws RpcException {
		MinecraftServer server = ServerHolder.get();
		if (server == null) throw RpcException.noServer();
		return MainThread.call(server, McpFabric.config().callTimeoutMs, () -> work.run(server));
	}

	private static JsonElement onAdminServer(ServerWork work) throws RpcException {
		Gates.commands();
		MinecraftServer server = ServerHolder.get();
		if (server == null) throw RpcException.noServer();
		return MainThread.call(server, McpFabric.config().callTimeoutMs, () -> {
			Gates.commands();
			return work.run(server);
		});
	}
}
