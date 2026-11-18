package dev.mcpfabric.neoforge;

import dev.mcpfabric.McpFabric;
import dev.mcpfabric.handlers.GameEvents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.minecraft.server.level.ServerLevel;

/**
 * NeoForge common entrypoint: wires NeoForge game events to the shared core. FML constructs it
 * before the client-only {@code NeoForgeClientEntrypoint}. Observers run at
 * {@link EventPriority#LOWEST} and skip cancelled events, so they see what actually happened, like
 * Fabric's post-action callbacks.
 */
@Mod(McpFabric.MOD_ID)
public final class NeoForgeEntrypoint {
	private static ProbeService probeService;
	private static RuntimeRecipeIndex recipeIndex;
	public NeoForgeEntrypoint(IEventBus modBus, ModContainer container, Dist dist) {
		McpFabric.init(new NeoForgePlatform(container, dist));
		if (Boolean.getBoolean("mechagent.experimentalCapabilityProbe")) ProbeHandlers.register(McpFabric.router(), () -> probeService);
		if (Boolean.getBoolean("mechagent.experimentalRecipeIntelligence")) RecipeHandlers.register(McpFabric.router(), () -> recipeIndex);
		if (Boolean.getBoolean("mechagent.experimentalRecipeIntelligence") && Boolean.getBoolean("mechagent.experimentalProductionFeasibility"))
			FeasibilityHandlers.register(McpFabric.router(), () -> recipeIndex);

		IEventBus bus = NeoForge.EVENT_BUS;
		bus.addListener(NeoForgeEntrypoint::onServerStarted);
		bus.addListener(NeoForgeEntrypoint::onServerStopping);
		bus.addListener(NeoForgeEntrypoint::onServerStopped);
		bus.addListener(NeoForgeEntrypoint::onServerTick);
		bus.addListener(NeoForgeEntrypoint::onChunkUnloaded);
		bus.addListener(NeoForgeEntrypoint::onLevelUnloaded);
		bus.addListener(NeoForgeEntrypoint::onDatapackSync);
		bus.addListener(EventPriority.LOWEST, NeoForgeEntrypoint::onChat);
		bus.addListener(NeoForgeEntrypoint::onPlayerJoin);
		bus.addListener(NeoForgeEntrypoint::onPlayerLeave);
		bus.addListener(EventPriority.LOWEST, NeoForgeEntrypoint::onDeath);
		bus.addListener(EventPriority.LOWEST, NeoForgeEntrypoint::onDamage);
	}

	private static void onServerStarted(ServerStartedEvent event) {
		McpFabric.onServerStarted(event.getServer());
		probeService = new ProbeService(event.getServer());
		if (Boolean.getBoolean("mechagent.experimentalRecipeIntelligence")) recipeIndex = new RuntimeRecipeIndex(event.getServer());
	}

	private static void onServerStopping(ServerStoppingEvent event) {
		if (probeService != null) { probeService.close(); probeService = null; }
		if (recipeIndex != null) { recipeIndex.close(); recipeIndex = null; }
		McpFabric.onServerStopping(event.getServer());
	}

	private static void onServerStopped(ServerStoppedEvent event) {
		McpFabric.onServerStopped(event.getServer());
	}

	private static void onServerTick(ServerTickEvent.Post event) {
		if (probeService != null) probeService.tick(System.nanoTime());
		if (recipeIndex != null) recipeIndex.tick();
		McpFabric.onServerTick(event.getServer());
	}
	private static void onDatapackSync(net.neoforged.neoforge.event.OnDatapackSyncEvent event) {
		if (event.getPlayer() != null) return;
		var index=recipeIndex;if(index==null)return;
		var server=event.getPlayerList().getServer();
		if(server.isSameThread())index.invalidate();
		else server.execute(()->{if(recipeIndex==index)index.invalidate();});
	}

	private static void onChunkUnloaded(ChunkEvent.Unload event) {
		if (!(event.getLevel() instanceof ServerLevel level)) return;
		var service=probeService; if(service==null)return;
		var pos=event.getChunk().getPos();
		if(level.getServer().isSameThread())service.chunkUnloaded(level,pos.x,pos.z);
		else level.getServer().execute(()->{if(probeService==service)service.chunkUnloaded(level,pos.x,pos.z);});
	}

	private static void onLevelUnloaded(LevelEvent.Unload event) {
		if (!(event.getLevel() instanceof ServerLevel level)) return;
		var service=probeService; if(service==null)return;
		if(level.getServer().isSameThread())service.worldUnloaded(level);
		else level.getServer().execute(()->{if(probeService==service)service.worldUnloaded(level);});
	}

	private static void onChat(ServerChatEvent event) {
		GameEvents.onChat(event.getPlayer(), event.getRawText());
	}

	private static void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
		GameEvents.onPlayerJoin(event.getEntity());
	}

	private static void onPlayerLeave(PlayerEvent.PlayerLoggedOutEvent event) {
		GameEvents.onPlayerLeave(event.getEntity());
	}

	private static void onDeath(LivingDeathEvent event) {
		if (!event.getEntity().level().isClientSide()) {
			GameEvents.onDeath(event.getEntity(), event.getSource());
		}
	}

	private static void onDamage(LivingIncomingDamageEvent event) {
		if (!event.getEntity().level().isClientSide()) {
			GameEvents.onDamage(event.getEntity(), event.getSource(), event.getAmount());
		}
	}
}
