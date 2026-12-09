package dev.mcpfabric.recipes;

import java.util.*;

/** Bounded hypergraph retaining route and ingredient alternatives. Contains no live game objects. */
public final class ProductionGraph {
	private final Map<String, List<ProcessRecipe>> producers;
	private final Map<String, ProcessRecipe> byId;
	private final String world;
	private final long epoch;
	public ProductionGraph(long epoch, Collection<ProcessRecipe> recipes) {
		this(null, epoch, recipes);
	}
	public ProductionGraph(String world, long epoch, Collection<ProcessRecipe> recipes) {
		if (recipes.size() > 32768) throw new IllegalArgumentException("recipe limit");
		this.world = world;
		this.epoch = epoch;
		var index = new TreeMap<String, List<ProcessRecipe>>();
		var recipesById = new HashMap<String, ProcessRecipe>();
		for (var recipe : recipes) {
			recipesById.put(recipe.id(), recipe);
			var seenOutputs = new HashSet<String>();
			for (var output : recipe.outputs()) {
				if (output.probability()!=null && output.probability()==0) continue;
				if (seenOutputs.add(output.resource())) index.computeIfAbsent(output.resource(), k -> new ArrayList<>()).add(recipe);
			}
		}
		index.replaceAll((key, list) -> list.stream().sorted(Comparator.comparing(ProcessRecipe::id)).toList());
		producers = Map.copyOf(index);
		byId = Map.copyOf(recipesById);
	}
	public String world() { return world; }
	public long epoch() { return epoch; }
	public List<ProcessRecipe> find(String resource) { return producers.getOrDefault(resource, List.of()); }
	public Optional<ProcessRecipe> recipe(String id) { return Optional.ofNullable(byId.get(id)); }
	public record Edge(String resource, String recipe, List<ProcessRecipe.Input> inputs) {}
	public record Boundary(String resource, int depth, int producerOffset, String reason) {}
	public record Graph(long epoch, List<Edge> routes, Set<String> missing, Set<String> cycles,
			boolean truncated, String materialStatus, List<List<String>> stronglyConnected,
			List<Boundary> frontier, int omittedFrontier, String traversalStatus) {}
	private record Visit(String resource, int depth) {}
	private record Search(String resource, Iterator<String> next) {}
	public Graph query(String target, int depth, int limit, java.util.function.BooleanSupplier cancelled) {
		return query(target, depth, limit, 0, cancelled);
	}
	public Graph query(String target, int depth, int limit, int producerOffset,
			java.util.function.BooleanSupplier cancelled) {
		if (depth < 0 || depth > 16 || limit < 1 || limit > 2048
				|| producerOffset < 0 || producerOffset > find(target).size()) throw new IllegalArgumentException("graph budget");
		var queue = new ArrayDeque<Visit>(); queue.add(new Visit(target, 0));
		var edges = new ArrayList<Edge>();
		var missing = new TreeSet<String>();
		var discovered = new HashSet<String>(); discovered.add(target);
		var links = new LinkedHashMap<String, Set<String>>();
		var frontier = new ArrayList<Boundary>();
		int omitted = 0, references = 0, work = 0;
		String stop = null;
		while (!queue.isEmpty()) {
			if (cancelled.getAsBoolean()) { stop = "cancelled_or_deadline"; break; }
			if (++work > 8192) { stop = "work_budget"; break; }
			var v = queue.removeFirst();
			var choices = find(v.resource());
			if (choices.isEmpty()) { missing.add(v.resource()); continue; }
			if (v.depth() > depth) {
				omitted += addBoundary(frontier, v, 0, "depth_budget");
				continue;
			}
			int start = v.depth() == 0 ? producerOffset : 0;
			for (int offset = start; offset < choices.size(); offset++) {
				var recipe = choices.get(offset);
				int count = recipe.inputs().stream().mapToInt(input -> input.alternatives().size()).sum();
				if (cancelled.getAsBoolean()) stop = "cancelled_or_deadline";
				else if (edges.size() == limit) stop = "route_budget";
				else if (count > 8192 - references) stop = "reference_budget";
				if (stop != null) {
					omitted += addBoundary(frontier, v, offset, stop);
					break;
				}
				references += count;
				edges.add(new Edge(v.resource(), recipe.id(), recipe.inputs()));
				var inputs = links.computeIfAbsent(v.resource(), ignored -> new TreeSet<>());
				for (var input : recipe.inputs()) for (String alternative : input.alternatives()) {
					inputs.add(alternative);
					if (discovered.add(alternative)) queue.addLast(new Visit(alternative, v.depth() + 1));
				}
			}
			if (stop != null) break;
		}
		if (stop != null) for (var v : queue) omitted += addBoundary(frontier, v, 0, stop);
		var groups = components(links);
		var cycles = new TreeSet<String>();
		for (var group : groups) cycles.addAll(group);
		boolean truncated = !frontier.isEmpty() || stop != null;
		return new Graph(epoch, List.copyOf(edges), Collections.unmodifiableSet(missing),
			Collections.unmodifiableSet(cycles), truncated, "route_selection_required_no_global_bill_of_materials",
			groups, List.copyOf(frontier), omitted, truncated ? "partial" : producerOffset > 0 ? "complete_segment" : "complete");
	}

	private static int addBoundary(List<Boundary> frontier, Visit visit, int offset, String reason) {
		if (frontier.size() >= 128) return 1;
		frontier.add(new Boundary(visit.resource(), visit.depth(), offset, reason));
		return 0;
	}

	/** SCCs of the captured alternative graph. A group is a potential cycle, not a verdict on each route. */
	private static List<List<String>> components(Map<String, Set<String>> links) {
		var reverse = new TreeMap<String, Set<String>>();
		links.forEach((from, neighbors) -> {
			reverse.computeIfAbsent(from, ignored -> new TreeSet<>());
			for (String to : neighbors) reverse.computeIfAbsent(to, ignored -> new TreeSet<>()).add(from);
		});
		var seen = new HashSet<String>();
		var order = new ArrayList<String>();
		var stack = new ArrayDeque<Search>();
		for (String root : reverse.keySet()) {
			if (!seen.add(root)) continue;
			stack.push(new Search(root, links.getOrDefault(root, Set.of()).iterator()));
			while (!stack.isEmpty()) {
				var top = stack.peek();
				if (!top.next().hasNext()) { order.add(stack.pop().resource()); continue; }
				String next = top.next().next();
				if (seen.add(next)) stack.push(new Search(next, links.getOrDefault(next, Set.of()).iterator()));
			}
		}
		seen.clear();
		var cycles = new ArrayList<List<String>>();
		var pending = new ArrayDeque<String>();
		for (String root : order.reversed()) {
			if (!seen.add(root)) continue;
			var group = new TreeSet<String>();
			pending.push(root);
			while (!pending.isEmpty()) {
				String next = pending.pop();
				group.add(next);
				for (String neighbor : reverse.get(next)) if (seen.add(neighbor)) pending.push(neighbor);
			}
			if (group.size() > 1 || links.getOrDefault(root, Set.of()).contains(root)) cycles.add(List.copyOf(group));
		}
		cycles.sort(Comparator.comparing(List::getFirst));
		return List.copyOf(cycles);
	}
	public record Batch(String status, Long batches, String note) {}
	public static Batch batches(ProcessRecipe r, String target, long amount) {
		if (amount < 1 || amount > 1_000_000_000L) throw new IllegalArgumentException("target amount");
		var outputs = r.outputs().stream().filter(o -> o.resource().equals(target)).toList();
		if (outputs.size() != 1 || !r.status().equals("exact"))
			return new Batch("uncertain", null, "Partial, dynamic or repeated outputs require an explicit model.");
		var o = outputs.getFirst();
		if (o.probability() == null || o.probability() == 0)
			return new Batch("uncertain", null, "No reliable positive output probability.");
		if (o.probability() < 1)
			return new Batch("probabilistic", null, "No finite guaranteed batches; mean yield is not completion expectation.");
		return new Batch("deterministic", 1 + (amount - 1) / o.amount(),
			"Per-route batches only; shared intermediates and remainders require planning.");
	}
}
