package dev.mcpfabric.neoforge.execution;

//? if <1.21.2 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcpfabric.neoforge.LogisticsHooks;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.logistics.funnel.FunnelBlockEntity", remap = false)
abstract class BeltFunnelLogisticsMixin {
	//? if <1.21.2 {
	/*@WrapOperation(method = "activateExtractingBeltFunnel", remap = false, require = 0, at = @At(value = "INVOKE",
		target = "Lcom/simibubi/create/content/kinetics/belt/behaviour/DirectBeltInputBehaviour;handleInsertion(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;Z)Lnet/minecraft/world/item/ItemStack;", remap = false))
	private ItemStack mechagent$observeBeltAcceptance(@Coerce Object target, ItemStack offered, Direction side,
			boolean simulated, Operation<ItemStack> original) {
		LogisticsHooks.Attempt sample = null;
		try { sample = LogisticsHooks.funnelToBelt((BlockEntity) (Object) this, target, offered, simulated); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native path.
		}
		var remainder = original.call(target, offered, side, simulated);
		try { LogisticsHooks.beltAccepted(sample, remainder); }
		catch (RuntimeException | LinkageError ignored) { // Keep the native result.
		}
		return remainder;
	}
	*///?}
}
