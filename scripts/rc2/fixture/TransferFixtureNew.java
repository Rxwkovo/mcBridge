package fixture;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.transfer.energy.SimpleEnergyHandler;
import net.neoforged.neoforge.transfer.fluid.FluidResource;
import net.neoforged.neoforge.transfer.fluid.FluidStacksResourceHandler;
import net.neoforged.neoforge.transfer.transaction.TransactionContext;

/**
 * Isolated >=1.21.9 Transfer API boundary fixture (never packaged in the Bridge JAR).
 * Places a real vanilla chest and a barrel exposing read-only ResourceHandler<FluidResource> and EnergyHandler.
 */
@Mod("mechagent_rc2_transfer_fixture")
public final class TransferFixtureNew {
	private static final BlockPos CHEST_POS = new BlockPos(4, -60, 4);
	private static final BlockPos BARREL_POS = new BlockPos(6, -60, 4);

	private static final FluidStacksResourceHandler READ_ONLY_FLUIDS = new FluidStacksResourceHandler(2, 4000) {
		@Override public int insert(int index, FluidResource resource, int amount, TransactionContext tx) { return 0; }
		@Override public int extract(int index, FluidResource resource, int amount, TransactionContext tx) { return 0; }
	};
	private static final SimpleEnergyHandler READ_ONLY_ENERGY = new SimpleEnergyHandler(10000, 0, 0, 1500);

	public TransferFixtureNew(IEventBus modBus) {
		modBus.addListener(this::onRegisterCapabilities);
		NeoForge.EVENT_BUS.addListener(this::onServerStarted);
	}

	private void onRegisterCapabilities(RegisterCapabilitiesEvent event) {
		event.registerBlock(Capabilities.Fluid.BLOCK, (level, pos, state, be, side) -> {
			if (side == null && pos.equals(BARREL_POS)
					&& level != null && level.dimension() == Level.OVERWORLD) {
				return READ_ONLY_FLUIDS;
			}
			return null;
		}, Blocks.BARREL);
		event.registerBlock(Capabilities.Energy.BLOCK, (level, pos, state, be, side) -> {
			if (side == null && pos.equals(BARREL_POS)
					&& level != null && level.dimension() == Level.OVERWORLD) {
				return READ_ONLY_ENERGY;
			}
			return null;
		}, Blocks.BARREL);
	}

	private void onServerStarted(ServerStartedEvent event) {
		READ_ONLY_FLUIDS.set(0, FluidResource.of(Fluids.WATER), 1250);
		ServerLevel overworld = event.getServer().overworld();
		overworld.setChunkForced(0, 0, true);
		overworld.setBlock(CHEST_POS, Blocks.CHEST.defaultBlockState(), 3);
		if (overworld.getBlockEntity(CHEST_POS) instanceof ChestBlockEntity chest) {
			chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
			chest.setItem(2, new ItemStack(Items.DIAMOND, 3));
			chest.setChanged();
		}
		overworld.setBlock(BARREL_POS, Blocks.BARREL.defaultBlockState(), 3);
		if (overworld.getBlockEntity(BARREL_POS) instanceof BarrelBlockEntity barrel) {
			barrel.setItem(0, new ItemStack(Items.OAK_PLANKS, 12));
			barrel.setChanged();
		}
		overworld.invalidateCapabilities(BARREL_POS);
	}
}
