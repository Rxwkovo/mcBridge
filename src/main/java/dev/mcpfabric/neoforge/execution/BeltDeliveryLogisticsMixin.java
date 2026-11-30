package dev.mcpfabric.neoforge.execution;

//? if <1.21.2 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcpfabric.neoforge.LogisticsHooks;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.kinetics.belt.transport.BeltFunnelInteractionHandler", remap = false)
abstract class BeltDeliveryLogisticsMixin {
	//? if <1.21.2 {
	/*@WrapOperation(method = "checkForFunnels", remap = false, require = 0, at = @At(value = "INVOKE", ordinal = 1,
		target = "Lcom/simibubi/create/foundation/blockEntity/behaviour/inventory/InvManipulationBehaviour;insert(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;", remap = false))
	private static ItemStack mechagent$observeDelivery(@Coerce Object manipulation, ItemStack offered, Operation<ItemStack> original) {
		LogisticsHooks.Attempt sample = null;
		try { sample = LogisticsHooks.beltDelivery(manipulation, offered); }
		catch (RuntimeException | LinkageError ignored) { // Keep the original path.
		}
		var remainder = original.call(manipulation, offered);
		try { LogisticsHooks.beltDelivered(sample, remainder); }
		catch (RuntimeException | LinkageError ignored) { // Keep the original return.
		}
		return remainder;
	}
	*///?}
}
