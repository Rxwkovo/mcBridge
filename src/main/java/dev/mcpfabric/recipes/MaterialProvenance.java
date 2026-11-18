package dev.mcpfabric.recipes;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Finite evidence graph over actual events. Candidate paths never allocate stock to a source. */
public final class MaterialProvenance {
	public static final String SCHEMA = "mechagent:material_provenance/v1";
	public record Resource(String kind, String id, String components, String unit) {}
	public record Event(long sequence, long tick, String kind, String evidence, String outcome, int source,
			int target, Resource resource, int offered, int committed, Long parentSequence, String batchId, String adapterSource) {}
	public record Ancestry(String status, List<Integer> candidateOrigins, int confirmedQuantity, int unattributedQuantity,
			boolean incompleteHistory) {}
	public record Balance(long initial, long finalStock, long received, long sent, long produced, long unexplainedResidual) {}
	public record Page(List<Event> events, long untilSequence, Long nextAfter, boolean truncated, long omittedEvents) {}

	private MaterialProvenance() {}

	public static final class Ledger {
		private final ArrayDeque<Event> events = new ArrayDeque<>();
		private final int limit;
		private long next, gaps;
		public Ledger(int limit) {
			if (limit < 1 || limit > 256) throw new IllegalArgumentException("event capacity");
			this.limit = limit;
		}
		public long latest() { return next; }
		public long gaps() { return gaps; }
		public void omitted() { next++; gaps++; }
		public Event append(long tick, String kind, String outcome, int source, int target, Resource resource,
				int offered, int committed, Long parent, String batch, String adapter) {
			if (committed < 0 || offered < committed) throw new IllegalArgumentException("quantity");
			if (events.size() == limit) { events.removeFirst(); gaps++; }
			var event = new Event(++next, tick, kind, "direct", outcome, source, target, resource, offered, committed, parent, batch, adapter);
			events.addLast(event);
			return event;
		}
		public Page page(long after, long until, int size) {
			if (after < 0 || until > next || until < after || size < 1 || size > 32)
				throw new IllegalArgumentException("event page");
			var rows = events.stream().filter(e -> e.sequence > after && e.sequence <= until).limit(size + 1L).toList();
			var page = rows.subList(0, Math.min(size, rows.size()));
			boolean gap = after < until && (events.isEmpty() || events.getFirst().sequence > after + 1 || gaps > 0);
			Long cursor = rows.size() > size ? page.getLast().sequence : null;
			return new Page(List.copyOf(page), until, cursor, gap, gaps);
		}

		public Ancestry ancestry(Event receipt) {
			if (receipt.committed == 0 || receipt.target < 0)
				return new Ancestry("unknown", List.of(), 0, receipt.committed, gaps > 0);
			if (receipt.parentSequence != null && receipt.batchId != null) {
				var parent = events.stream().filter(e -> e.sequence == receipt.parentSequence && e.kind.equals("produced")
					&& e.resource.equals(receipt.resource) && e.committed >= receipt.committed
					&& e.source == receipt.source && receipt.batchId.equals(e.batchId)).findFirst();
				if (parent.isPresent())
					return new Ancestry("provenance_confirmed", List.of(parent.get().source), receipt.committed, 0, gaps > 0);
			}
			// Reverse-ordered reachability over directly witnessed receiving edges. Paths lack lot identity.
			var reachable = new LinkedHashSet<Integer>();
			reachable.add(receipt.source);
			var origins = new TreeSet<Integer>();
			var rows = new ArrayList<>(events);
			for (var predecessor : rows.reversed()) {
				if (predecessor.sequence >= receipt.sequence || predecessor.tick > receipt.tick
						|| predecessor.committed == 0 || !predecessor.resource.equals(receipt.resource)) continue;
				if (predecessor.kind.equals("produced") && reachable.contains(predecessor.source)) origins.add(predecessor.source);
				else if (predecessor.target >= 0 && reachable.contains(predecessor.target)) reachable.add(predecessor.source);
			}
			return new Ancestry(origins.size() > 1 ? "ambiguous" : "unknown", List.copyOf(origins), 0, receipt.committed, gaps > 0);
		}

		public Balance balance(int node, Resource resource, long initial, long finalStock) {
			long received = 0, sent = 0, produced = 0;
			for (var event : events) {
				if (!event.resource.equals(resource)) continue;
				if (event.kind.equals("produced") && event.source == node) produced += event.committed;
				else if (event.source == node) sent += event.committed;
				else if (event.target == node) received += event.committed;
			}
			return new Balance(initial, finalStock, received, sent, produced, finalStock - initial - received + sent - produced);
		}
	}
}
