package dev.mcpfabric.neoforge.execution;

//? if <1.21.2 {
/*import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.mcpfabric.neoforge.ExecutionHooks;
import net.minecraft.world.level.block.entity.BlockEntity;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.processing.basin.BasinOperatingBlockEntity", remap = false)
abstract class BasinOperatorMixin {
	//? if <1.21.2 {
	/*@WrapMethod(method = "applyBasinRecipe", remap = false, require = 0)
	private void mechagent$captureBatch(Operation<Void> original) {
		ExecutionHooks.Batch batch = null;
		try { batch = ExecutionHooks.begin((BlockEntity) (Object) this); }
		catch (RuntimeException | LinkageError ignored) { // Observation may degrade independently.
		}
		boolean completed = false;
		try {
			original.call();
			completed = true;
		} finally {
			try { ExecutionHooks.end(batch, completed); }
			catch (RuntimeException | LinkageError ignored) { // Preserve the original operation.
			}
		}
	}
	*///?}
}
