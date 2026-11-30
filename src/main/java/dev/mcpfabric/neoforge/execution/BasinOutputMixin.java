package dev.mcpfabric.neoforge.execution;

//? if <1.21.2 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcpfabric.neoforge.ExecutionHooks;
import dev.mcpfabric.neoforge.LogisticsHooks;
import java.util.List;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.items.IItemHandler;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.processing.basin.BasinBlockEntity", remap = false)
abstract class BasinOutputMixin {
	//? if <1.21.2 {
	/*@Inject(method = "acceptOutputs", at = @At("RETURN"), remap = false, require = 0)
	private void mechagent$sampleAccepted(List<ItemStack> items, List<FluidStack> fluids, boolean simulated, CallbackInfoReturnable<Boolean> result) {
		try { ExecutionHooks.accepted((BlockEntity) (Object) this, items, simulated, result.getReturnValueZ()); }
		catch (RuntimeException | LinkageError ignored) { // Preserve the native result.
		}
	}

	@WrapOperation(method = "tryClearingSpoutputOverflow", remap = false, require = 0,
		at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/items/ItemHandlerHelper;insertItemStacked(Lnet/neoforged/neoforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;", remap = false))
	private ItemStack mechagent$sampleInsertion(IItemHandler target, ItemStack offered, boolean simulated, Operation<ItemStack> original) {
		ExecutionHooks.Transfer transfer = null;
		LogisticsHooks.Attempt logistics = null;
		try { transfer = ExecutionHooks.beforeInsert((BlockEntity) (Object) this, offered, simulated); }
		catch (RuntimeException | LinkageError ignored) { // Observation may degrade independently.
		}
		try { logistics = LogisticsHooks.basin((BlockEntity) (Object) this, offered, simulated); }
		catch (RuntimeException | LinkageError ignored) { // Preserve the native path.
		}
		var remainder = original.call(target, offered, simulated);
		try { ExecutionHooks.afterInsert(transfer, remainder); }
		catch (RuntimeException | LinkageError ignored) { // Preserve the native result.
		}
		try { LogisticsHooks.inserted(logistics, remainder, "Create Basin native spout insertion and receiver stock"); }
		catch (RuntimeException | LinkageError ignored) { // Preserve the native result.
		}
		return remainder;
	}
	*///?}
}
