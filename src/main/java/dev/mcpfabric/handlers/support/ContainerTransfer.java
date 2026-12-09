package dev.mcpfabric.handlers.support;

import dev.mcpfabric.bridge.RpcException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Exact, conservation-preserving container transfer logic (#13).
 *
 * <p>Whole stacks within the remaining transfer budget use {@code quickMove}; a stack larger than
 * the remaining budget is split through the cursor one item or exact fit at a time and any
 * unplaced remainder is returned to the source side so total item count is conserved.
 */
public final class ContainerTransfer {
	public interface Menu {
		int slotCount();
		boolean isPlayerSlot(int slot);
		boolean isResultSlot(int slot);
		boolean hasItem(int slot);
		String itemId(int slot);
		int count(int slot);
		boolean canReturnStack(int slot);
		boolean mayPlaceCarried(int destSlot);
		boolean matchesCarried(int destSlot);
		int destSpaceForCarried(int destSlot);
		boolean isCarriedEmpty();
		int carriedCount();
		void quickMove(int slot);
		void leftClick(int slot);
		void rightClick(int slot);
	}

	private ContainerTransfer() {}

	public static boolean parseDirection(String direction) throws RpcException {
		if ("take".equals(direction)) return true;
		if ("put".equals(direction)) return false;
		throw RpcException.badRequest("Param 'direction' must be 'take' or 'put'.");
	}

	public static int parseLimit(Integer count) throws RpcException {
		if (count == null) return Integer.MAX_VALUE;
		if (count < 1) throw RpcException.badRequest("Param 'count' must be at least 1.");
		return count;
	}

	public static Map<String, Integer> execute(Menu menu, boolean take, String itemFilter, int limit) throws RpcException {
		if (limit < 1) throw RpcException.badRequest("Param 'count' must be at least 1.");
		if (!menu.isCarriedEmpty()) {
			throw RpcException.badRequest("Cursor is holding an item; clear it before transferring.");
		}
		Map<String, Integer> moved = new LinkedHashMap<>();
		int total = 0;
		for (int slot = 0; slot < menu.slotCount() && total < limit; slot++) {
			boolean playerSlot = menu.isPlayerSlot(slot);
			if (take == playerSlot || menu.isResultSlot(slot) || !menu.hasItem(slot)) continue;
			String id = menu.itemId(slot);
			if (itemFilter != null && !itemFilter.equals(id)) continue;
			int before = menu.count(slot);
			if (before <= 0) continue;
			int remaining = limit - total;
			int n;
			if (before <= remaining) {
				menu.quickMove(slot);
				if (!menu.isCarriedEmpty()) {
					returnRemainder(menu, slot, take);
				}
				int after = menu.hasItem(slot) && id.equals(menu.itemId(slot)) ? menu.count(slot) : 0;
				n = Math.max(0, Math.min(remaining, before - after));
			} else {
				if (!menu.canReturnStack(slot)) continue;
				n = transferExactFromSlot(menu, slot, take, remaining);
			}
			if (n > 0) {
				total += n;
				moved.merge(id, n, Integer::sum);
			}
			if (!menu.isCarriedEmpty()) break;
		}
		return moved;
	}

	private static int transferExactFromSlot(Menu menu, int sourceSlot, boolean take, int need) {
		menu.leftClick(sourceSlot);
		if (menu.isCarriedEmpty()) return 0;
		int placed = 0;
		// Fill matching partial stacks on the destination side first, then empty destination slots.
		for (int pass = 0; pass < 2 && placed < need && !menu.isCarriedEmpty(); pass++) {
			boolean emptyPass = pass == 1;
			for (int d = 0; d < menu.slotCount() && placed < need && !menu.isCarriedEmpty(); d++) {
				if (take != menu.isPlayerSlot(d) || menu.isResultSlot(d)) continue;
				if (emptyPass ? menu.hasItem(d) : !menu.hasItem(d)) continue;
				if (!menu.mayPlaceCarried(d)) continue;
				if (!emptyPass && !menu.matchesCarried(d)) continue;
				int space = menu.destSpaceForCarried(d);
				if (space <= 0) continue;
				int toPut = Math.min(need - placed, Math.min(space, menu.carriedCount()));
				if (toPut <= 0) continue;
				if (toPut == menu.carriedCount()) {
					int beforeCarried = menu.carriedCount();
					menu.leftClick(d);
					int delta = beforeCarried - menu.carriedCount();
					if (delta > 0) placed += delta;
				} else {
					for (int k = 0; k < toPut && !menu.isCarriedEmpty() && placed < need; k++) {
						int beforeCarried = menu.carriedCount();
						menu.rightClick(d);
						int delta = beforeCarried - menu.carriedCount();
						if (delta <= 0) break;
						placed += delta;
					}
				}
			}
		}
		returnRemainder(menu, sourceSlot, take);
		return placed;
	}

	private static void returnRemainder(Menu menu, int sourceSlot, boolean take) {
		if (!menu.isCarriedEmpty()) {
			menu.leftClick(sourceSlot);
		}
		for (int pass = 0; pass < 2 && !menu.isCarriedEmpty(); pass++) {
			boolean emptyPass = pass == 1;
			for (int s = 0; s < menu.slotCount() && !menu.isCarriedEmpty(); s++) {
				if (take == menu.isPlayerSlot(s) || menu.isResultSlot(s)) continue;
				if (emptyPass ? menu.hasItem(s) : !menu.hasItem(s)) continue;
				if (!menu.mayPlaceCarried(s)) continue;
				if (!emptyPass && !menu.matchesCarried(s)) continue;
				menu.leftClick(s);
			}
		}
	}
}
