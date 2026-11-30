package dev.mcpfabric.neoforge.execution;

//? if <1.21.2 {
/*import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcpfabric.neoforge.LogisticsHooks;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import org.spongepowered.asm.mixin.injection.At;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.logistics.chute.ChuteBlockEntity", remap = false)
abstract class ChuteLogisticsMixin {
	//? if <1.21.2 {
	/*@WrapMethod(method = "handleInput", remap = false, require = 0)
	private void mechagent$pickup(IItemHandler nativeHandler, float start, Operation<Void> original) {
		List<LogisticsHooks.Pickup> pickups = List.of();
		if (nativeHandler != null) {
			try { pickups = LogisticsHooks.chutePickup((BlockEntity) (Object) this, start); }
			catch (RuntimeException | LinkageError ignored) { // Keep the native inputs and operation.
			}
		}
		original.call(nativeHandler, start);
		try { LogisticsHooks.pickedUp(pickups); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native operation.
		}
	}

	@WrapMethod(method = "handleDownwardOutput", remap = false, require = 0)
	private boolean mechagent$handoff(boolean simulated, Operation<Boolean> original) {
		LogisticsHooks.Attempt sample = null;
		try { sample = LogisticsHooks.chuteNeighbor((BlockEntity) (Object) this, simulated); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native path.
		}
		boolean result = original.call(simulated);
		try { LogisticsHooks.chuteNeighborResult(sample, result); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native result.
		}
		return result;
	}

	@WrapOperation(method = "handleDownwardOutput", remap = false, require = 0, at = @At(value = "INVOKE",
		target = "Lnet/neoforged/neoforge/items/ItemHandlerHelper;insertItemStacked(Lnet/neoforged/neoforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;", remap = false))
	private ItemStack mechagent$insertDown(IItemHandler receiver, ItemStack offered, boolean simulated, Operation<ItemStack> original) {
		return mechagent$observeInsertion(receiver, offered, simulated, Direction.DOWN, original);
	}

	@WrapOperation(method = "handleUpwardOutput", remap = false, require = 0, at = @At(value = "INVOKE",
		target = "Lnet/neoforged/neoforge/items/ItemHandlerHelper;insertItemStacked(Lnet/neoforged/neoforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;", remap = false))
	private ItemStack mechagent$insertUp(IItemHandler receiver, ItemStack offered, boolean simulated, Operation<ItemStack> original) {
		return mechagent$observeInsertion(receiver, offered, simulated, Direction.UP, original);
	}

	@org.spongepowered.asm.mixin.Unique
	private ItemStack mechagent$observeInsertion(IItemHandler receiver, ItemStack offered, boolean simulated, Direction side, Operation<ItemStack> original) {
		LogisticsHooks.Attempt sample = null;
		try { sample = LogisticsHooks.chuteInsert((BlockEntity) (Object) this, offered, simulated, side); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native path.
		}
		var result = original.call(receiver, offered, simulated);
		try { LogisticsHooks.inserted(sample, result, "Create Chute native insertion and receiver stock"); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native remainder.
		}
		return result;
	}
	*///?}
}
