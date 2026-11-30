package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import dev.mcpfabric.handlers.support.Levels;
import dev.mcpfabric.recipes.MaterialProvenance;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
*///?}

/** Version-pinned native reads over explicitly scoped, currently loaded positions. */
//? if <1.21.2 {
/*final class LogisticsNative {
	static final String CHUTE = ExecutionNative.ROOT + "logistics.chute.ChuteBlockEntity";
	static final String BELT = ExecutionNative.ROOT + "kinetics.belt.BeltBlockEntity";
	static final String FUNNEL = ExecutionNative.ROOT + "logistics.funnel.FunnelBlockEntity";
	private LogisticsNative() {}

	private static final class BasinLayout {
		static final Field BUFFER = buffer();
		private static Field buffer() {
			try {
				var f = Class.forName(ExecutionNative.BASIN).getDeclaredField("spoutputBuffer");
				return f.getType() == List.class && f.trySetAccessible() ? f : null;
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) { return null; }
		}
	}

	static BlockState state(ServerLevel level, BlockPos pos) {
		if (!level.isInWorldBounds(pos)) return null;
		var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
		return chunk == null ? null : chunk.getBlockState(pos);
	}

	static BlockPos basinTarget(BlockEntity basin) {
		var state = basin.getBlockState();
		if (!state.hasProperty(BlockStateProperties.FACING_HOPPER)) return null;
		var side = state.getValue(BlockStateProperties.FACING_HOPPER);
		return side == Direction.DOWN ? null : basin.getBlockPos().below().relative(side);
	}

	static ItemStack singleBuffer(BlockEntity basin) {
		try {
			if (!ExecutionNative.exact(basin, ExecutionNative.BASIN) || BasinLayout.BUFFER == null) return null;
			var value = BasinLayout.BUFFER.get(basin);
			if (value instanceof List<?> list && list.size() == 1 && list.getFirst() instanceof ItemStack stack) return stack;
		} catch (ReflectiveOperationException | RuntimeException ignored) {}
		return null;
	}

	static boolean emptyBuffer(BlockEntity basin) {
		try {
			return ExecutionNative.exact(basin, ExecutionNative.BASIN) && BasinLayout.BUFFER != null
				&& BasinLayout.BUFFER.get(basin) instanceof List<?> list && list.isEmpty();
		} catch (ReflectiveOperationException | RuntimeException ignored) { return false; }
	}

	static MaterialProvenance.Resource resource(ItemStack stack) {
		if (stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return null;
		return new MaterialProvenance.Resource("item", ExecutionNative.stock(stack, 0).item(), "native_default_unpatched", "items");
	}

	static Long stock(BlockEntity entity, MaterialProvenance.Resource resource) {
		if (resource.kind().equals("fluid")) {
			var tank = tank(entity);
			if (tank == null) return null;
			var fluid = tank.getFluid();
			if (fluid.isEmpty()) return 0L;
			var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid.getFluid());
			if (id == null || !id.toString().equals(resource.id())) return 0L;
			return fluid.getComponentsPatch().isEmpty() ? (long) fluid.getAmount() : null;
		}
		try {
			if (ExecutionNative.exact(entity, ExecutionNative.DEPOT)) {
				var held = ExecutionNative.depotStack(entity);
				long count = amount(held, resource);
				// Local stock for the transfer endpoint is the main slot only.
				return count < 0 ? null : count;
			}
			if (ExecutionNative.exact(entity, CHUTE)) {
				var item = (ItemStack) entity.getClass().getMethod("getItem").invoke(entity);
				long count = amount(item, resource);
				return count < 0 ? null : count;
			}
			if (entity instanceof BarrelBlockEntity barrel && entity.getClass() == BarrelBlockEntity.class
					&& barrel.getLootTable() == null && barrel.getContainerSize() == 27) {
				long count = 0;
				for (int i = 0; i < 27; i++) {
					long qty = amount(barrel.getItem(i), resource);
					if (qty < 0) return null;
					count += qty;
				}
				return count;
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
		return null;
	}

	private static long amount(ItemStack item, MaterialProvenance.Resource resource) {
		if (item.isEmpty() || !ExecutionNative.stock(item, 0).item().equals(resource.id())) return 0;
		return item.getComponentsPatch().isEmpty() ? item.getCount() : -1;
	}

	record Facts(String block, String kind, String motion, String admission, BlockPos configuredTarget, BlockPos beltController) {}

	static Facts facts(BlockState state, BlockEntity entity, BlockPos position) {
		if (state == null) return new Facts("unknown", "unloaded", "unknown", "unknown", null, null);
		String id = Levels.blockId(state);
		try {
			if (ExecutionNative.exact(entity, ExecutionNative.BASIN))
				return new Facts(id, "basin", "native_spout_configuration", "unknown", basinTarget(entity), null);
			if (ExecutionNative.exact(entity, ExecutionNative.DEPOT))
				return new Facts(id, "depot", "stationary", "live_admission_unknown", null, null);
			if (ExecutionNative.exact(entity, CHUTE)) {
				float motion = (Float) entity.getClass().getMethod("getItemMotion").invoke(entity);
				var facing = state.getOptionalValue(BlockStateProperties.FACING_HOPPER).orElse(Direction.DOWN);
				BlockPos target = motion < 0 ? position.below() : motion > 0 ? position.above() : null;
				if (target != null && motion < 0 && facing.getAxis().isHorizontal()) target = target.relative(facing.getOpposite());
				return new Facts(id, "chute", motion < 0 ? "down" : motion > 0 ? "up" : "stopped", "live_admission_unknown", target, null);
			}
			if (ExecutionNative.exact(entity, BELT)) {
				var type = entity.getClass();
				float speed = (Float) type.getMethod("getBeltMovementSpeed").invoke(entity);
				var controller = (BlockPos) type.getMethod("getController").invoke(entity);
				var direction = (Direction) type.getMethod("getMovementFacing").invoke(entity);
				String motion = speed == 0 ? "stopped" : direction.getSerializedName();
				return new Facts(id, "belt", motion, "live_admission_unknown", speed == 0 ? null : position.relative(direction), controller);
			}
			if (ExecutionNative.exact(entity, FUNNEL)) {
				var facing = state.getOptionalValue(BlockStateProperties.FACING)
					.orElseGet(() -> state.getOptionalValue(BlockStateProperties.HORIZONTAL_FACING).orElse(null));
				boolean powered = state.getOptionalValue(BlockStateProperties.POWERED).orElse(false);
				var values = state.getValues();
				String mode = powered ? "redstone_paused" : "unknown";
				for (var value : values.entrySet())
					if (value.getKey().getName().equals("extracting") || value.getKey().getName().equals("shape"))
						if (!powered) mode = value.getKey().getName() + "_" + value.getValue();
				return new Facts(id, "funnel", mode, "filter_or_sided_admission_unknown",
					facing == null || powered ? null : position.relative(facing), null);
			}
			if (entity instanceof BarrelBlockEntity)
				return new Facts(id, "barrel", "stationary", "live_admission_unknown", null, null);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
		String kind = id.startsWith("create:") && (id.contains("fluid") || id.contains("pump")) ? "fluid_topology_only" : "unsupported";
		return new Facts(id, kind, "unknown", "unknown", null, null);
	}

	static Map<String, Object> position(BlockPos p) { return Map.of("x", p.getX(), "y", p.getY(), "z", p.getZ()); }

	static Map<String, Object> funnelFilter(BlockEntity entity, String block, MaterialProvenance.Resource resource) {
		if (!ExecutionNative.exact(entity, FUNNEL) || !List.of("create:brass_funnel", "create:brass_belt_funnel").contains(block))
			return Map.of("status", "unknown");
		try {
			var field = entity.getClass().getDeclaredField("filtering");
			if (!field.trySetAccessible()) return Map.of("status", "unknown");
			var behaviour = field.get(entity);
			if (behaviour == null || !behaviour.getClass().getName().equals(
					"com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour")) return Map.of("status", "unknown");
			var filter = (ItemStack) behaviour.getClass().getMethod("getFilter").invoke(behaviour);
			if (filter.isEmpty()) return Map.of("status", "empty_filter", "evidence", "direct");
			var identity = resource(filter);
			if (identity == null || filter.getItem().getClass() != Item.class)
				return Map.of("status", "unknown", "reason", "custom_or_patched_filter");
			return Map.of("status", identity.equals(resource) ? "item_id_allowed" : "item_id_rejected",
				"filterItem", identity.id(), "evidence", "audited_rule", "source", "Create plain FilterItemStack / ItemHelper.sameItem",
				"quantityAdmission", "unknown");
		} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) { return Map.of("status", "unknown"); }
	}

	private static boolean nativeTank(BlockEntity entity) {
		return ExecutionNative.exact(entity, ExecutionNative.ROOT + "fluids.tank.FluidTankBlockEntity");
	}

	static FluidTank tank(BlockEntity entity) {
		if (!nativeTank(entity)) return null;
		try {
			var type = entity.getClass();
			if (Boolean.TRUE.equals(type.getMethod("isController").invoke(entity))
					&& type.getMethod("getTankInventory").invoke(entity) instanceof FluidTank tank
					&& tank.getClass().getName().equals("com.simibubi.create.foundation.fluid.SmartFluidTank")) return tank;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
		return null;
	}

	static Map<String, Object> fluidStock(BlockEntity entity) {
		if (!nativeTank(entity)) return Map.of();
		try {
			if (!Boolean.TRUE.equals(entity.getClass().getMethod("isController").invoke(entity))) return Map.of("status", "shared_member_not_counted");
			var tank = tank(entity);
			if (tank != null) {
				var fluid = tank.getFluid();
				if (fluid.isEmpty()) return Map.of("status", "empty", "amount", 0, "unit", "mB");
				var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(fluid.getFluid()).toString();
				if (id.length() > 256) return Map.of("status", "unknown");
				return Map.of("status", "observed", "fluidId", id, "amount", fluid.getAmount(), "unit", "mB",
					"components", fluid.getComponentsPatch().isEmpty() ? "native_default_unpatched" : "unverified_patch");
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
		return Map.of("status", "unknown");
	}
}
*///?}
