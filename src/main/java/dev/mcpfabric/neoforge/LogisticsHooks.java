package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.recipes.MaterialProvenance;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.fluids.FluidStack;
*///?}

/** Samples only existing native calls; wrappers retain their arguments, return values and exceptions. */
//? if <1.21.2 {
/*public final class LogisticsHooks {
	private LogisticsHooks() {}
	public record Attempt(ServerLevel level, BlockPos from, BlockPos to, BlockEntity receiver,
			MaterialProvenance.Resource resource, int offered, long stockBefore, ItemStack buffer) {}
	public record Pickup(Attempt transfer, BlockEntity source, long sourceStock) {}
	public record FluidFill(ServerLevel level, MaterialProvenance.Resource resource, int offered,
			List<LogisticsService.FluidTarget> targets) {}

	public static FluidFill beforeFluidFill(Level world, Object handler, FluidStack stack) {
		var service = NeoForgeEntrypoint.logistics();
		if (service == null || !service.active() || !(world instanceof ServerLevel level)
				|| !level.getServer().isSameThread() || stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return null;
		var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(stack.getFluid());
		if (id == null) return null;
		var resource = new MaterialProvenance.Resource("fluid", id.toString(), "native_default_unpatched", "mB");
		var targets = service.fluidTargets(level, handler, resource);
		return targets.isEmpty() ? null : new FluidFill(level, resource, stack.getAmount(), targets);
	}

	public static void afterFluidFill(FluidFill sample, int filled) {
		if (sample == null || filled < 0 || filled > sample.offered) return;
		var service = NeoForgeEntrypoint.logistics();
		for (var target : sample.targets) service.fluidFilled(sample.level, target, sample.resource, sample.offered, filled);
	}

	private static ServerLevel scoped(BlockEntity from) {
		var service = NeoForgeEntrypoint.logistics();
		return service != null && from.getLevel() instanceof ServerLevel level && level.getServer().isSameThread()
			&& service.active() && service.watches(level, from.getBlockPos()) ? level : null;
	}

	static boolean watchesBasin(BlockEntity basin) { return scoped(basin) != null; }
	static void produced(BlockEntity basin, ItemStack nativeBuffer) {
		var level = scoped(basin);
		if (level != null) NeoForgeEntrypoint.logistics().produced(level, basin, nativeBuffer);
	}

	public static Attempt basin(BlockEntity basin, ItemStack offered, boolean simulate) {
		if (simulate) return null;
		var level = scoped(basin);
		if (level == null) return null;
		var target = LogisticsNative.basinTarget(basin);
		var original = LogisticsNative.singleBuffer(basin);
		if (original != null && (!original.is(offered.getItem()) || original.getCount() != offered.getCount()
				|| !original.getComponentsPatch().isEmpty())) original = null;
		return before(level, basin.getBlockPos(), target, offered, original);
	}

	public static Attempt chuteInsert(BlockEntity chute, ItemStack offered, boolean simulate, Direction side) {
		if (simulate) return null;
		var level = scoped(chute);
		return level == null ? null : before(level, chute.getBlockPos(), chute.getBlockPos().relative(side), offered, null);
	}

	private static Attempt before(ServerLevel level, BlockPos from, BlockPos to, ItemStack offered, ItemStack buffer) {
		if (to == null) return null;
		var resource = LogisticsNative.resource(offered);
		if (resource == null || !NeoForgeEntrypoint.logistics().resources(level, from, to).contains(resource)) return null;
		var receiver = ExecutionNative.loadedEntity(level, to);
		var stock = LogisticsNative.stock(receiver, resource);
		return stock == null ? null : new Attempt(level, from, to, receiver, resource, offered.getCount(), stock, buffer);
	}

	public static void inserted(Attempt attempt, ItemStack remainder, String convention) {
		inserted(attempt, remainder, convention, null);
	}

	public static void beltDelivered(Attempt attempt, ItemStack remainder) {
		if (attempt != null) inserted(attempt, remainder,
			"Create BeltFunnelInteractionHandler actual insert return and receiving stock", attempt.from.above());
	}

	private static void inserted(Attempt attempt, ItemStack remainder, String convention, BlockPos via) {
		if (attempt == null) return;
		if (!remainder.isEmpty() && !attempt.resource.equals(LogisticsNative.resource(remainder))) return;
		int moved = attempt.offered - remainder.getCount();
		if (moved < 0) return;
		var receiver = ExecutionNative.loadedEntity(attempt.level, attempt.to);
		if (receiver != attempt.receiver) return;
		Long after = LogisticsNative.stock(receiver, attempt.resource);
		if (after != null && after - attempt.stockBefore == moved)
			NeoForgeEntrypoint.logistics().transfer(attempt.level, attempt.from, attempt.to, attempt.resource,
				attempt.offered, moved, attempt.buffer, convention, via);
	}
*///?}

	/** In the regular-chute direct handoff branch the native call transfers the whole buffer. */
//? if <1.21.2 {
	/*public static Attempt chuteNeighbor(BlockEntity chute, boolean simulate) {
		if (simulate) return null;
		var level = scoped(chute);
		if (level == null || !ExecutionNative.exact(chute, LogisticsNative.CHUTE)) return null;
		var dir = chute.getBlockState().getOptionalValue(BlockStateProperties.FACING_HOPPER).orElse(Direction.DOWN);
		var pos = chute.getBlockPos().below();
		if (dir.getAxis().isHorizontal()) pos = pos.relative(dir.getOpposite());
		if (!NeoForgeEntrypoint.logistics().watches(level, pos)
				|| !ExecutionNative.exact(ExecutionNative.loadedEntity(level, pos), LogisticsNative.CHUTE)) return null;
		try {
			var stack = (ItemStack) chute.getClass().getMethod("getItem").invoke(chute);
			return before(level, chute.getBlockPos(), pos, stack, null);
		} catch (ReflectiveOperationException ignored) { return null; }
	}

	public static void chuteNeighborResult(Attempt attempt, boolean accepted) {
		if (attempt == null || !accepted) return;
		var source = ExecutionNative.loadedEntity(attempt.level, attempt.from);
		if (Long.valueOf(0).equals(LogisticsNative.stock(source, attempt.resource)))
			inserted(attempt, ItemStack.EMPTY, "Create regular Chute native buffer handoff");
	}

	public static List<Pickup> chutePickup(BlockEntity chute, float start) {
		var level = scoped(chute);
		if (level == null || !ExecutionNative.exact(chute, LogisticsNative.CHUTE) || start != 0 && start != 1) return List.of();
		var from = chute.getBlockPos().relative(start == 1 ? Direction.UP : Direction.DOWN);
		var service = NeoForgeEntrypoint.logistics();
		if (!service.watches(level, from)) return List.of();
		var source = ExecutionNative.loadedEntity(level, from);
		return service.resources(level, from, chute.getBlockPos()).stream().map(resource -> {
			var stock = LogisticsNative.stock(source, resource);
			var dest = LogisticsNative.stock(chute, resource);
			return stock != null && stock > 0 && dest != null && dest == 0
				? new Pickup(new Attempt(level, from, chute.getBlockPos(), chute, resource, 0, dest, null), source, stock) : null;
		}).filter(java.util.Objects::nonNull).toList();
	}

	public static void pickedUp(List<Pickup> picks) {
		var service = NeoForgeEntrypoint.logistics();
		for (var pickup : picks) {
			var attempt = pickup.transfer;
			if (ExecutionNative.loadedEntity(attempt.level, attempt.from) != pickup.source) continue;
			var remaining = LogisticsNative.stock(pickup.source, attempt.resource);
			var gained = LogisticsNative.stock(attempt.receiver, attempt.resource);
			if (remaining != null && gained != null && gained > 0 && pickup.sourceStock - remaining == gained)
				service.transfer(attempt.level, attempt.from, attempt.to, attempt.resource, gained.intValue(),
					gained.intValue(), null, "Create Chute native extraction and matching same-call buffer increase");
		}
	}

	public static Attempt funnelToBelt(BlockEntity funnel, Object nativeInput, ItemStack offered, boolean simulate) {
		if (simulate || !ExecutionNative.exact(funnel, LogisticsNative.FUNNEL)) return null;
		var level = scoped(funnel);
		if (level == null || !nativeInput.getClass().getName().equals(
				ExecutionNative.ROOT + "kinetics.belt.behaviour.DirectBeltInputBehaviour")) return null;
		var target = funnel.getBlockPos().below();
		var resource = LogisticsNative.resource(offered);
		if (resource == null || !NeoForgeEntrypoint.logistics().resources(level, funnel.getBlockPos(), target).contains(resource)) return null;
		var belt = ExecutionNative.loadedEntity(level, target);
		if (!ExecutionNative.exact(belt, LogisticsNative.BELT)) return null;
		try {
			var owner = nativeInput.getClass().getField("blockEntity");
			if (!owner.getDeclaringClass().getName().equals("com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour")
					|| owner.get(nativeInput) != belt) return null;
			return new Attempt(level, funnel.getBlockPos(), target, belt, resource, offered.getCount(), 0, null);
		} catch (ReflectiveOperationException ignored) { return null; }
	}

	public static Attempt beltDelivery(Object manipulation, ItemStack offered) {
		var service = NeoForgeEntrypoint.logistics();
		if (service == null || !service.active() || offered.isEmpty() || !manipulation.getClass().getName().equals(
				"com.simibubi.create.foundation.blockEntity.behaviour.inventory.InvManipulationBehaviour")) return null;
		try {
			var owner = manipulation.getClass().getField("blockEntity").get(manipulation);
			if (!(owner instanceof BlockEntity funnel) || !ExecutionNative.exact(funnel, LogisticsNative.FUNNEL)) return null;
			var level = scoped(funnel);
			if (level == null || !funnel.getBlockState().hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return null;
			var side = funnel.getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING);
			var belt = funnel.getBlockPos().below();
			var target = funnel.getBlockPos().relative(side.getOpposite());
			var resource = LogisticsNative.resource(offered);
			if (resource == null || !service.resources(level, List.of(belt, funnel.getBlockPos(), target)).contains(resource)
					|| !ExecutionNative.exact(ExecutionNative.loadedEntity(level, belt), LogisticsNative.BELT)) return null;
			return before(level, belt, target, offered, null);
		} catch (ReflectiveOperationException ignored) { return null; }
	}

	public static void beltAccepted(Attempt attempt, ItemStack remainder) {
		if (attempt == null || ExecutionNative.loadedEntity(attempt.level, attempt.to) != attempt.receiver) return;
		// Native belt-side callback for this path has a strict full-return/empty-return contract.
		if (!remainder.isEmpty() && (!attempt.resource.equals(LogisticsNative.resource(remainder))
				|| remainder.getCount() != attempt.offered)) return;
		NeoForgeEntrypoint.logistics().transfer(attempt.level, attempt.from, attempt.to, attempt.resource, attempt.offered,
			remainder.isEmpty() ? attempt.offered : 0, null, "Create extracting belt funnel native belt admission return");
	}
}
*///?}
