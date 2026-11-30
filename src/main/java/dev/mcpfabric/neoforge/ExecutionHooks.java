package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
*///?}

/** Observes existing native operations. The Bridge never initiates a transfer or recipe operation. */
//? if <1.21.2 {
/*public final class ExecutionHooks {
	private static final ThreadLocal<Batch> CURRENT = new ThreadLocal<>();
	private ExecutionHooks() {}

	public static final class Batch {
		final Batch prior;
		final ServerLevel level;
		final BlockEntity basin;
		final Recipe<?> recipe;
		final boolean emptyLogisticsBuffer;
		List<ExecutionNative.Stock> accepted = List.of();
		ItemStack logisticsBuffer;
		Batch(Batch prior, ServerLevel level, BlockEntity basin, Recipe<?> recipe) {
			this.prior = prior; this.level = level; this.basin = basin; this.recipe = recipe;
			this.emptyLogisticsBuffer = LogisticsHooks.watchesBasin(basin) && LogisticsNative.emptyBuffer(basin);
		}
	}

	public static Batch begin(BlockEntity mixer) {
		var service = NeoForgeEntrypoint.executionEvidence();
		if (service == null || !(mixer.getLevel() instanceof ServerLevel level)
				|| !level.getServer().isSameThread() || !ExecutionNative.exact(mixer, ExecutionNative.MIXER)) return null;
		var basin = ExecutionNative.loadedEntity(level, mixer.getBlockPos().below(2));
		if (!ExecutionNative.exact(basin, ExecutionNative.BASIN) || !service.watchesBasin(basin) && !LogisticsHooks.watchesBasin(basin)) return null;
		try {
			var recipe = ExecutionNative.selectedRecipe(mixer);
			if (recipe == null) return null;
			var batch = new Batch(CURRENT.get(), level, basin, recipe);
			CURRENT.set(batch);
			return batch;
		} catch (ReflectiveOperationException ignored) { return null; }
	}

	public static void accepted(BlockEntity basin, List<ItemStack> items, boolean simulated, boolean accepted) {
		if (simulated || !accepted) return;
		var batch = CURRENT.get();
		if (batch == null || basin != batch.basin || items.size() > 16) return;
		var contents = new ArrayList<ExecutionNative.Stock>();
		for (var stack : items) if (!stack.isEmpty()) contents.add(ExecutionNative.stock(stack, stack.getCount()));
		batch.accepted = List.copyOf(contents);
		if (batch.emptyLogisticsBuffer && items.size() == 1 && !items.getFirst().isEmpty()) {
			var buffered = LogisticsNative.singleBuffer(basin);
			var item = items.getFirst();
			if (buffered != null && buffered.is(item.getItem()) && buffered.getCount() == item.getCount()
					&& item.getComponentsPatch().isEmpty() && buffered.getComponentsPatch().isEmpty()) batch.logisticsBuffer = buffered;
		}
	}

	public static void end(Batch batch, boolean returnedNormally) {
		if (batch == null) return;
		if (batch.prior == null) CURRENT.remove(); else CURRENT.set(batch.prior);
		var service = NeoForgeEntrypoint.executionEvidence();
		if (returnedNormally && service != null && !batch.accepted.isEmpty())
			service.produced(batch.level, batch.basin, batch.recipe, batch.accepted);
		if (returnedNormally && batch.logisticsBuffer != null) LogisticsHooks.produced(batch.basin, batch.logisticsBuffer);
	}

	public record Transfer(ServerLevel level, BlockEntity basin, BlockPos target, BlockEntity receiver,
			ItemStack offered, int count, int matchingBefore) {}

	public static Transfer beforeInsert(BlockEntity basin, ItemStack offered, boolean simulated) {
		var service = NeoForgeEntrypoint.executionEvidence();
		if (simulated || service == null || !(basin.getLevel() instanceof ServerLevel level)
				|| !level.getServer().isSameThread() || !service.active() || !service.watchesBasin(basin) || offered.isEmpty()
				|| !offered.getComponentsPatch().isEmpty()) return null;
		var state = basin.getBlockState();
		if (!state.hasProperty(BlockStateProperties.FACING_HOPPER)) return null;
		var facing = state.getValue(BlockStateProperties.FACING_HOPPER);
		if (facing == Direction.DOWN) return null;
		var target = basin.getBlockPos().below().relative(facing);
		var receiver = ExecutionNative.loadedEntity(level, target);
		if (!ExecutionNative.exact(receiver, ExecutionNative.DEPOT)) return null;
		try {
			return new Transfer(level, basin, target, receiver, offered, offered.getCount(), nativeMatchingCount(receiver, offered));
		} catch (ReflectiveOperationException ignored) { return null; }
	}

	public static void afterInsert(Transfer transfer, ItemStack remainder) {
		if (transfer == null || transfer.matchingBefore() < 0) return;
		var service = NeoForgeEntrypoint.executionEvidence();
		if (service == null || ExecutionNative.loadedEntity(transfer.level(), transfer.target()) != transfer.receiver()) return;
		if (!remainder.isEmpty() && (!remainder.is(transfer.offered().getItem()) || !remainder.getComponentsPatch().isEmpty())) return;
		int moved = transfer.count() - remainder.getCount();
		if (moved <= 0) return;
		try {
			if (nativeMatchingCount(transfer.receiver(), transfer.offered()) - transfer.matchingBefore() == moved)
				service.delivered(transfer.level(), transfer.basin(), transfer.target(), ExecutionNative.stock(transfer.offered(), moved));
		} catch (ReflectiveOperationException ignored) { // Leave delivery unconfirmed.
		}
	}

	private static int nativeMatchingCount(BlockEntity receiver, ItemStack offered) throws ReflectiveOperationException {
		var held = ExecutionNative.depotStack(receiver);
		if (held.isEmpty() || !held.is(offered.getItem())) return 0;
		return held.getComponentsPatch().isEmpty() ? held.getCount() : -1;
	}
}
*///?}
