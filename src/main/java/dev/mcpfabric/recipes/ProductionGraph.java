package dev.mcpfabric.recipes;

import java.util.*;

/** Bounded hypergraph retaining route and ingredient alternatives. Contains no live game objects. */
public final class ProductionGraph {
	private final Map<String, List<ProcessRecipe>> producers;
	private final Map<String, ProcessRecipe> byId;
	private final long epoch;
	public ProductionGraph(long epoch, Collection<ProcessRecipe> recipes) {
		if (recipes.size() > 32768) throw new IllegalArgumentException("recipe limit");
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
	public List<ProcessRecipe> find(String resource) { return producers.getOrDefault(resource, List.of()); }
	public Optional<ProcessRecipe> recipe(String id) { return Optional.ofNullable(byId.get(id)); }
	public record Edge(String resource, String recipe, List<ProcessRecipe.Input> inputs) {}
	public record Graph(long epoch, List<Edge> routes, Set<String> missing, Set<String> cycles,
			boolean truncated, String materialStatus) {}
	private record Visit(String resource, int depth, Set<String> path) {}
	public Graph query(String target, int depth, int limit, java.util.function.BooleanSupplier cancelled) {
		if (depth < 0 || depth > 16 || limit < 1 || limit > 2048) throw new IllegalArgumentException("graph budget");
		var queue = new ArrayDeque<Visit>(); queue.add(new Visit(target, 0, Set.of()));
		var edges = new ArrayList<Edge>(); var missing = new TreeSet<String>(); var cycles = new TreeSet<String>();
		var expanded = new HashSet<String>(); boolean truncated = false; int work = 0;
		while (!queue.isEmpty()) {
			if (cancelled.getAsBoolean() || ++work > 8192) { truncated = true; break; }
			var v = queue.removeFirst();
			if (v.path().contains(v.resource())) { cycles.add(v.resource()); continue; }
			if (v.depth() > depth) { truncated = true; continue; }
			if (!expanded.add(v.resource() + "@" + v.depth())) continue;
			var choices = find(v.resource()); if (choices.isEmpty()) missing.add(v.resource());
			var path = new HashSet<>(v.path()); path.add(v.resource());
			for (var recipe : choices) {
				if (edges.size() >= limit) { truncated = true; break; }
				edges.add(new Edge(v.resource(), recipe.id(), recipe.inputs()));
				for (var input : recipe.inputs()) for (String alternative : input.alternatives()) {
					if (queue.size() >= 8192) { truncated = true; break; }
					queue.addLast(new Visit(alternative, v.depth() + 1, Set.copyOf(path)));
				}
			}
			if (edges.size() >= limit && !queue.isEmpty()) { truncated = true; break; }
		}
		return new Graph(epoch, List.copyOf(edges), Set.copyOf(missing), Set.copyOf(cycles), truncated,
			"route_selection_required_no_global_bill_of_materials");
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
