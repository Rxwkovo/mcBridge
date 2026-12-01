package fixture;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

/**
 * Isolated pre-1.21.9 capability boundary fixture (never packaged in the Bridge JAR).
 * Places a real vanilla chest and a barrel exposing read-only fluid and FE energy capabilities.
 */
@Mod("mechagent_rc2_transfer_fixture")
public final class TransferFixtureLegacy {
	private static final BlockPos CHEST_POS = new BlockPos(4, -60, 4);
	private static final BlockPos BARREL_POS = new BlockPos(6, -60, 4);

	private static final IFluidHandler READ_ONLY_FLUIDS = new IFluidHandler() {
		@Override public int getTanks() { return 2; }
		@Override public FluidStack getFluidInTank(int tank) {
			return tank == 0 ? new FluidStack(Fluids.WATER, 1250) : FluidStack.EMPTY;
		}
		@Override public int getTankCapacity(int tank) { return 4000; }
		@Override public boolean isFluidValid(int tank, FluidStack stack) { return false; }
		@Override public int fill(FluidStack resource, FluidAction action) { return 0; }
		@Override public FluidStack drain(FluidStack resource, FluidAction action) { return FluidStack.EMPTY; }
		@Override public FluidStack drain(int maxDrain, FluidAction action) { return FluidStack.EMPTY; }
	};

	private static final IEnergyStorage READ_ONLY_ENERGY = new IEnergyStorage() {
		@Override public int receiveEnergy(int toReceive, boolean simulate) { return 0; }
		@Override public int extractEnergy(int toExtract, boolean simulate) { return 0; }
		@Override public int getEnergyStored() { return 1500; }
		@Override public int getMaxEnergyStored() { return 10000; }
		@Override public boolean canExtract() { return false; }
		@Override public boolean canReceive() { return false; }
	};

	public TransferFixtureLegacy(IEventBus modBus) {
		modBus.addListener(this::onRegisterCapabilities);
		NeoForge.EVENT_BUS.addListener(this::onServerStarted);
	}

	private void onRegisterCapabilities(RegisterCapabilitiesEvent event) {
		event.registerBlockEntity(Capabilities.FluidHandler.BLOCK, BlockEntityType.BARREL, (be, side) -> {
			if (side == null && be.getBlockPos().equals(BARREL_POS)
					&& be.getLevel() != null && be.getLevel().dimension() == Level.OVERWORLD) {
				return READ_ONLY_FLUIDS;
			}
			return null;
		});
		event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, BlockEntityType.BARREL, (be, side) -> {
			if (side == null && be.getBlockPos().equals(BARREL_POS)
					&& be.getLevel() != null && be.getLevel().dimension() == Level.OVERWORLD) {
				return READ_ONLY_ENERGY;
			}
			return null;
		});
	}

	private void onServerStarted(ServerStartedEvent event) {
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
