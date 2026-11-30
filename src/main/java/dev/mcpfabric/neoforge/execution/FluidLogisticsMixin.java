package dev.mcpfabric.neoforge.execution;

//? if <1.21.2 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mcpfabric.neoforge.LogisticsHooks;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.fluids.FluidNetwork", remap = false)
abstract class FluidLogisticsMixin {
	//? if <1.21.2 {
	/*@Shadow(remap = false) Level world;

	@WrapOperation(method = "tick", remap = false, require = 0, at = @At(value = "INVOKE",
		target = "Lnet/neoforged/neoforge/fluids/capability/IFluidHandler;fill(Lnet/neoforged/neoforge/fluids/FluidStack;Lnet/neoforged/neoforge/fluids/capability/IFluidHandler$FluidAction;)I", remap = false))
	private int mechagent$observeFill(IFluidHandler target, FluidStack offered, IFluidHandler.FluidAction action,
			Operation<Integer> original) {
		LogisticsHooks.FluidFill sample = null;
		if (action == IFluidHandler.FluidAction.EXECUTE) {
			try { sample = LogisticsHooks.beforeFluidFill(world, target, offered); }
			catch (RuntimeException | LinkageError ignored) { // Keep the original call.
			}
		}
		int filled = original.call(target, offered, action);
		try { LogisticsHooks.afterFluidFill(sample, filled); }
		catch (RuntimeException | LinkageError ignored) { // Keep the original return.
		}
		return filled;
	}
	*///?}
}
