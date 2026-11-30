package dev.mcpfabric.recipes;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.TreeSet;

/** Finite evidence graph over actual events. Candidate paths never allocate stock to a source. */
public final class MaterialProvenance {
	public static final String SCHEMA = "mechagent:material_provenance/v1";
	public record Resource(String kind, String id, String components, String unit) {}
	public record Event(long sequence, long tick, String kind, String evidence, String outcome, int source,
			int target, Resource resource, int offered, int committed, Long parentSequence, String batchId, String adapterSource, Integer via) {}
	public record Ancestry(String status, List<Integer> candidateOrigins, int confirmedQuantity, int unattributedQuantity,
			boolean incompleteHistory, String dependencyCoverage) {}
	public record Balance(long initial, long finalStock, long received, long sent, long produced, long unexplainedResidual) {}
	public record Gap(long firstSequence, long lastSequence) {}
	public record Coverage(long afterSequence, long untilSequence, long retainedEvents, long missingEvents, List<Gap> gaps) {}
	public record Page(List<Event> events, long untilSequence, Long nextAfter, boolean truncated, long omittedEvents,
			Coverage coverage) {}
	public record Leg(int source, int target, long committed, List<Long> evidenceSequences) {}
	public record Path(String status, String lotContinuity, List<Leg> legs, Coverage coverage) {}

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
			return append(tick,kind,outcome,source,target,resource,offered,committed,parent,batch,adapter,null);
		}
		public Event append(long tick, String kind, String outcome, int source, int target, Resource resource,
				int offered, int committed, Long parent, String batch, String adapter, Integer via) {
			if (committed < 0 || offered < committed) throw new IllegalArgumentException("quantity");
			if (events.size() == limit) { events.removeFirst(); gaps++; }
			var event = new Event(++next, tick, kind, "direct", outcome, source, target, resource, offered, committed, parent, batch, adapter, via);
			events.addLast(event);
			return event;
		}
		public Page page(long after, long until, int size) {
			if (after < 0 || until > next || until < after || size < 1 || size > 32)
				throw new IllegalArgumentException("event page");
			var rows = events.stream().filter(e -> e.sequence > after && e.sequence <= until).limit(size + 1L).toList();
			var page = rows.subList(0, Math.min(size, rows.size()));
			var coverage = coverage(after, until);
			Long cursor = rows.size() > size ? page.getLast().sequence : null;
			return new Page(List.copyOf(page), until, cursor, coverage.missingEvents > 0, gaps, coverage);
		}

		public Coverage coverage(long after, long until) {
			var missing = new ArrayList<Gap>();
			long want = after + 1, retained = 0;
			for (var event : events) {
				if (event.sequence <= after) continue;
				if (event.sequence > until) break;
				if (event.sequence > want) missing.add(new Gap(want, event.sequence - 1));
				want = event.sequence + 1;
				retained++;
			}
			if (want <= until) missing.add(new Gap(want, until));
			return new Coverage(after, until, retained, until - after - retained, List.copyOf(missing));
		}

		public Path path(List<Integer> nodes, long until) {
			var coverage = coverage(0, until);
			var legs = new ArrayList<Leg>();
			for (int i = 1; i < nodes.size(); i++) {
				int from = nodes.get(i - 1), to = nodes.get(i);
				var proofs = events.stream().filter(e -> e.sequence <= until && e.kind.equals("transfer")
					&& e.source == from && e.target == to && e.committed > 0).toList();
				legs.add(new Leg(from, to, proofs.stream().mapToLong(Event::committed).sum(),
					proofs.stream().map(Event::sequence).toList()));
			}
			long covered = legs.stream().filter(leg -> leg.committed > 0).count();
			String status = covered == legs.size() ? "all_legs_observed" : covered > 0 ? "partial" : "unknown";
			return new Path(status, "unknown", List.copyOf(legs), coverage);
		}

		public Ancestry ancestry(Event receipt) {
			boolean partial = coverage(0, receipt.sequence).missingEvents > 0;
			if (receipt.committed == 0 || receipt.target < 0 || receipt.source < 0)
				return new Ancestry("unknown", List.of(), 0, receipt.committed, partial, "source_not_observed");
			if (receipt.parentSequence != null && receipt.batchId != null) {
				var parent = events.stream().filter(e -> e.sequence == receipt.parentSequence && e.kind.equals("produced")
					&& e.resource.equals(receipt.resource) && e.committed >= receipt.committed
					&& e.source == receipt.source && receipt.batchId.equals(e.batchId)).findFirst();
				if (parent.isPresent() && parent.get().sequence < receipt.sequence && parent.get().tick <= receipt.tick)
					return new Ancestry("provenance_confirmed", List.of(parent.get().source), receipt.committed, 0, partial,
						"independent_native_identity");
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
			return new Ancestry(origins.size() > 1 ? "ambiguous" : "unknown", List.copyOf(origins), 0, receipt.committed,
				partial, partial ? "missing_events_can_affect_ancestry" : "missing_identity_continuity");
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
