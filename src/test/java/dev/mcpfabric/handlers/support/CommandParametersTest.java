package dev.mcpfabric.handlers.support;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcpfabric.bridge.RpcException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandParametersTest {
	@Test
	void gameModeAndWeatherEnumsCanonicalizeAndRejectInjections() throws RpcException {
		assertEquals("survival", CommandParameters.GameMode.parse("survival").id());
		assertEquals("creative", CommandParameters.GameMode.parse(" Creative ").id());
		assertEquals("adventure", CommandParameters.GameMode.parse("ADVENTURE").id());
		assertEquals("spectator", CommandParameters.GameMode.parse("spectator").id());
		for (String bad : new String[] {null, "", "   ", "survival @a", "creative\nop me", "god"}) {
			RpcException ex = assertThrows(RpcException.class, () -> CommandParameters.GameMode.parse(bad), String.valueOf(bad));
			assertEquals("bad_request", ex.code());
		}

		assertEquals("clear", CommandParameters.Weather.parse("clear").id());
		assertEquals("rain", CommandParameters.Weather.parse(" RAIN ").id());
		assertEquals("thunder", CommandParameters.Weather.parse("Thunder").id());
		for (String bad : new String[] {null, "", "storm", "clear 10s", "rain\nsay hi"}) {
			RpcException ex = assertThrows(RpcException.class, () -> CommandParameters.Weather.parse(bad), String.valueOf(bad));
			assertEquals("bad_request", ex.code());
		}
	}

	@Test
	void canonicalIdsNormalizeValidIdsAndRejectWhitespaceOrArguments() throws RpcException {
		assertEquals("minecraft:diamond", CommandParameters.canonicalId("diamond", "itemId"));
		assertEquals("minecraft:diamond_sword", CommandParameters.canonicalId(" Minecraft:Diamond_Sword ", "itemId"));
		assertEquals("create:brass_ingot", CommandParameters.canonicalId("create:brass_ingot", "itemId"));

		for (String bad : new String[] {
				null, "", "  ",
				"minecraft:diamond 64",
				"minecraft:diamond 64 @a",
				"minecraft:speed 999 255 true",
				"minecraft:cow ~ ~ ~",
				"minecraft:stone\nop attacker",
				"a:b:c",
				"../stone",
				"minecraft:" + "a".repeat(260)
		}) {
			RpcException ex = assertThrows(RpcException.class, () -> CommandParameters.canonicalId(bad, "itemId"), String.valueOf(bad));
			assertEquals("bad_request", ex.code());
		}
	}

	@Test
	void blockSpecsValidateSyntaxWithoutTrailingCommandArguments() throws RpcException {
		var plain = CommandParameters.blockSpec("stone", "blockId");
		assertEquals("minecraft:stone", plain.baseId());
		assertEquals("minecraft:stone", plain.commandToken());

		var withState = CommandParameters.blockSpec("Minecraft:Oak_Stairs[facing=north,half=top]", "blockId");
		assertEquals("minecraft:oak_stairs", withState.baseId());
		assertEquals("[facing=north,half=top]", withState.stateSuffix());
		assertEquals("minecraft:oak_stairs[facing=north,half=top]", withState.commandToken());

		var withNbt = CommandParameters.blockSpec("minecraft:chest[facing=south]{CustomName:'{\"text\":\"a b\"}'}", "blockId");
		assertEquals("minecraft:chest", withNbt.baseId());
		assertEquals("[facing=south]", withNbt.stateSuffix());
		assertEquals("{CustomName:'{\"text\":\"a b\"}'}", withNbt.nbtSuffix());

		for (String bad : new String[] {
				"minecraft:stone replace",
				"minecraft:stone destroy",
				"minecraft:stone\nop me",
				"minecraft:chest{Items:[]} destroy",
				"minecraft:chest{Items:[}",
				"minecraft:stone[facing=north] extra",
				"minecraft:stone{a:1}[facing=north]"
		}) {
			RpcException ex = assertThrows(RpcException.class, () -> CommandParameters.blockSpec(bad, "blockId"), bad);
			assertEquals("bad_request", ex.code());
		}
	}

	@Test
	void itemDataAndEntityNbtRejectTrailingTokensAndControlChars() throws RpcException {
		assertEquals("", CommandParameters.itemDataSuffix(null));
		assertEquals("", CommandParameters.itemDataSuffix(""));
		assertEquals("[minecraft:custom_name='\"hi\"']", CommandParameters.itemDataSuffix("[minecraft:custom_name='\"hi\"']"));
		assertEquals("{NoGravity:1b}", CommandParameters.entityNbt("{NoGravity:1b}"));
		assertNull(CommandParameters.entityNbt(null));

		for (String bad : new String[] {"[] 64", "{} extra", "not_nbt", "{a:'unterminated}", "{a:1}\n"}) {
			assertThrows(RpcException.class, () -> CommandParameters.itemDataSuffix(bad), bad);
			assertThrows(RpcException.class, () -> CommandParameters.entityNbt(bad), bad);
		}
	}

	@Test
	void playerNamesCommandsAndBoundsRejectInjectionsAndPreserveApprovals() throws RpcException {
		assertEquals("Steve_01", CommandParameters.safePlayerName("Steve_01"));
		for (String bad : new String[] {"", "@a", "Steve 1", "Steve\n"}) {
			assertThrows(RpcException.class, () -> CommandParameters.safePlayerName(bad), bad);
		}

		assertEquals("time set day", CommandParameters.commandRun(" /time set day "));
		assertThrows(RpcException.class, () -> CommandParameters.commandRun(""));
		assertThrows(RpcException.class, () -> CommandParameters.commandRun("say hi\nop attacker"));
		assertThrows(RpcException.class, () -> CommandParameters.commandRun("say " + "x".repeat(CommandParameters.MAX_COMMAND_LENGTH + 1)));

		assertEquals(64, CommandParameters.requireRange(64, 1, 6400, "count"));
		assertThrows(RpcException.class, () -> CommandParameters.requireRange(0, 1, 6400, "count"));
		assertThrows(RpcException.class, () -> CommandParameters.requireRange(6401, 1, 6400, "count"));

		// Preserve approval classification semantics
		JsonObject cmdParams = JsonParser.parseString("{\"command\":\"time set day\"}").getAsJsonObject();
		assertEquals("command", Approvals.groupOf("command.run", cmdParams));
		assertEquals("players_admin", Approvals.groupOf("players.teleport", new JsonObject()));
		assertEquals("world_write", Approvals.groupOf("world.setBlock", new JsonObject()));
	}
}
