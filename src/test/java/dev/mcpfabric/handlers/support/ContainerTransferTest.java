package dev.mcpfabric.handlers.support;

import dev.mcpfabric.bridge.RpcException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerTransferTest {
	@Test
	void partialTransferLeavesAnExtractionOnlyStackInPlace() throws Exception {
		FakeMenu menu = new FakeMenu();
		menu.addContainerBlocked("minecraft:stone", 64);
		menu.addPlayer(null, 0, 64);
		assertTrue(ContainerTransfer.execute(menu, true, null, 5).isEmpty());
		assertEquals(64, menu.containerCount("minecraft:stone"));
		assertTrue(menu.isCarriedEmpty());
	}
	private static final class Stack {
		String id;
		int count;
		int maxStack;

		Stack(String id, int count, int maxStack) {
			this.id = id;
			this.count = count;
			this.maxStack = maxStack;
		}
	}

	private static final class SlotModel {
		final boolean player;
		final boolean result;
		final boolean blocked;
		Stack stack;

		SlotModel(boolean player, boolean result, boolean blocked, Stack stack) {
			this.player = player;
			this.result = result;
			this.blocked = blocked;
			this.stack = stack;
		}
	}

	private static final class FakeMenu implements ContainerTransfer.Menu {
		final List<SlotModel> slots = new ArrayList<>();
		Stack carried;

		void addContainer(String id, int count, int maxStack) {
			slots.add(new SlotModel(false, false, false, id == null ? null : new Stack(id, count, maxStack)));
		}

		void addContainerBlocked(String id, int count) {
			slots.add(new SlotModel(false, false, true, id == null ? null : new Stack(id, count, 64)));
		}

		void addResult(String id, int count) {
			slots.add(new SlotModel(false, true, true, id == null ? null : new Stack(id, count, 64)));
		}

		void addPlayer(String id, int count, int maxStack) {
			slots.add(new SlotModel(true, false, false, id == null ? null : new Stack(id, count, maxStack)));
		}

		void addPlayerBlocked(String id, int count) {
			slots.add(new SlotModel(true, false, true, id == null ? null : new Stack(id, count, 64)));
		}

		int totalItems(String id) {
			int sum = carried != null && carried.id.equals(id) ? carried.count : 0;
			for (SlotModel s : slots) {
				if (s.stack != null && s.stack.id.equals(id)) sum += s.stack.count;
			}
			return sum;
		}

		int containerCount(String id) {
			int sum = 0;
			for (SlotModel s : slots) {
				if (!s.player && s.stack != null && s.stack.id.equals(id)) sum += s.stack.count;
			}
			return sum;
		}

		int playerCount(String id) {
			int sum = 0;
			for (SlotModel s : slots) {
				if (s.player && s.stack != null && s.stack.id.equals(id)) sum += s.stack.count;
			}
			return sum;
		}

		@Override public int slotCount() { return slots.size(); }
		@Override public boolean isPlayerSlot(int slot) { return slots.get(slot).player; }
		@Override public boolean isResultSlot(int slot) { return slots.get(slot).result; }
		@Override public boolean hasItem(int slot) { return slots.get(slot).stack != null && slots.get(slot).stack.count > 0; }
		@Override public String itemId(int slot) { return slots.get(slot).stack.id; }
		@Override public int count(int slot) { return slots.get(slot).stack.count; }
		@Override public boolean canReturnStack(int slot) { return !slots.get(slot).blocked; }

		@Override
		public boolean mayPlaceCarried(int destSlot) {
			return !slots.get(destSlot).blocked && !slots.get(destSlot).result;
		}

		@Override
		public boolean matchesCarried(int destSlot) {
			SlotModel s = slots.get(destSlot);
			return s.stack != null && carried != null && s.stack.id.equals(carried.id) && s.stack.count < s.stack.maxStack;
		}

		@Override
		public int destSpaceForCarried(int destSlot) {
			SlotModel s = slots.get(destSlot);
			if (carried == null || s.blocked || s.result) return 0;
			if (s.stack == null) return carried.maxStack;
			if (!s.stack.id.equals(carried.id)) return 0;
			return Math.max(0, Math.min(s.stack.maxStack, carried.maxStack) - s.stack.count);
		}

		@Override public boolean isCarriedEmpty() { return carried == null || carried.count <= 0; }
		@Override public int carriedCount() { return carried == null ? 0 : carried.count; }

		@Override
		public void quickMove(int slot) {
			SlotModel src = slots.get(slot);
			if (src.stack == null || src.result) return;
			for (int pass = 0; pass < 2 && src.stack != null; pass++) {
				boolean emptyPass = pass == 1;
				for (SlotModel d : slots) {
					if (d.player == src.player || d.blocked || d.result) continue;
					if (emptyPass ? d.stack != null : (d.stack == null || !d.stack.id.equals(src.stack.id))) continue;
					if (d.stack == null) {
						d.stack = new Stack(src.stack.id, src.stack.count, src.stack.maxStack);
						src.stack = null;
						break;
					} else {
						int space = d.stack.maxStack - d.stack.count;
						int move = Math.min(space, src.stack.count);
						if (move > 0) {
							d.stack.count += move;
							src.stack.count -= move;
							if (src.stack.count == 0) {
								src.stack = null;
								break;
							}
						}
					}
				}
			}
		}

		@Override
		public void leftClick(int slot) {
			SlotModel s = slots.get(slot);
			if (carried == null) {
				if (s.stack != null) {
					carried = s.stack;
					s.stack = null;
				}
				return;
			}
			if (s.blocked || s.result) return;
			if (s.stack == null) {
				s.stack = carried;
				carried = null;
			} else if (s.stack.id.equals(carried.id)) {
				int space = Math.min(s.stack.maxStack, carried.maxStack) - s.stack.count;
				int move = Math.min(space, carried.count);
				s.stack.count += move;
				carried.count -= move;
				if (carried.count == 0) carried = null;
			}
		}

		@Override
		public void rightClick(int slot) {
			SlotModel s = slots.get(slot);
			if (carried == null || s.blocked || s.result) return;
			if (s.stack == null) {
				s.stack = new Stack(carried.id, 1, carried.maxStack);
				carried.count--;
				if (carried.count == 0) carried = null;
			} else if (s.stack.id.equals(carried.id) && s.stack.count < Math.min(s.stack.maxStack, carried.maxStack)) {
				s.stack.count++;
				carried.count--;
				if (carried.count == 0) carried = null;
			}
		}
	}

	@Test
	void exactTransferCapIsEnforcedAcrossPartialAndMultiStackTransfers() throws RpcException {
		FakeMenu menu = new FakeMenu();
		menu.addContainer("minecraft:diamond", 64, 64);
		menu.addPlayer(null, 0, 64);
		menu.addPlayer(null, 0, 64);

		Map<String, Integer> moved = ContainerTransfer.execute(menu, true, "minecraft:diamond", 10);
		assertEquals(10, moved.get("minecraft:diamond"));
		assertEquals(54, menu.containerCount("minecraft:diamond"));
		assertEquals(10, menu.playerCount("minecraft:diamond"));
		assertEquals(64, menu.totalItems("minecraft:diamond"));
		assertTrue(menu.isCarriedEmpty());

		// Multi-stack exact cap: 30 + 30 -> move 45
		FakeMenu multi = new FakeMenu();
		multi.addContainer("minecraft:iron_ingot", 30, 64);
		multi.addContainer("minecraft:iron_ingot", 30, 64);
		multi.addPlayer(null, 0, 64);
		multi.addPlayer(null, 0, 64);

		Map<String, Integer> movedMulti = ContainerTransfer.execute(multi, true, "minecraft:iron_ingot", 45);
		assertEquals(45, movedMulti.get("minecraft:iron_ingot"));
		assertEquals(15, multi.containerCount("minecraft:iron_ingot"));
		assertEquals(45, multi.playerCount("minecraft:iron_ingot"));
		assertEquals(60, multi.totalItems("minecraft:iron_ingot"));
		assertTrue(multi.isCarriedEmpty());
	}

	@Test
	void partialAndBlockedDestinationsConserveAllItems() throws RpcException {
		// Destination has only 5 free capacity (59 in stack of 64) and a blocked slot.
		FakeMenu partial = new FakeMenu();
		partial.addContainer("minecraft:coal", 40, 64);
		partial.addPlayer("minecraft:coal", 59, 64);
		partial.addPlayerBlocked(null, 0);

		Map<String, Integer> moved = ContainerTransfer.execute(partial, true, "minecraft:coal", 20);
		assertEquals(5, moved.get("minecraft:coal"));
		assertEquals(35, partial.containerCount("minecraft:coal"));
		assertEquals(64, partial.playerCount("minecraft:coal"));
		assertEquals(99, partial.totalItems("minecraft:coal"));
		assertTrue(partial.isCarriedEmpty());

		// Completely blocked put destination (e.g. ResultSlot + full/blocked slots).
		FakeMenu blocked = new FakeMenu();
		blocked.addResult(null, 0);
		blocked.addContainerBlocked(null, 0);
		blocked.addPlayer("minecraft:oak_planks", 32, 64);

		Map<String, Integer> movedBlocked = ContainerTransfer.execute(blocked, false, null, 10);
		assertTrue(movedBlocked.isEmpty());
		assertEquals(0, blocked.containerCount("minecraft:oak_planks"));
		assertEquals(32, blocked.playerCount("minecraft:oak_planks"));
		assertEquals(32, blocked.totalItems("minecraft:oak_planks"));
		assertTrue(blocked.isCarriedEmpty());
	}

	@Test
	void rejectsInvalidDirectionCountOrOccupiedCursor() {
		assertThrows(RpcException.class, () -> ContainerTransfer.parseDirection("sideways"));
		assertThrows(RpcException.class, () -> ContainerTransfer.parseLimit(0));
		assertThrows(RpcException.class, () -> ContainerTransfer.parseLimit(-3));

		FakeMenu occupied = new FakeMenu();
		occupied.addContainer("minecraft:stone", 16, 64);
		occupied.addPlayer(null, 0, 64);
		occupied.carried = new Stack("minecraft:dirt", 1, 64);
		RpcException ex = assertThrows(RpcException.class, () -> ContainerTransfer.execute(occupied, true, null, 5));
		assertEquals("bad_request", ex.code());
		assertEquals(16, occupied.containerCount("minecraft:stone"));
		assertEquals(1, occupied.carriedCount());
	}
}
