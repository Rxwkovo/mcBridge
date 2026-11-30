package dev.mcpfabric.recipes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/** Candidate plans consume an immutable live-recipe index. All rates describe a requested interval. */
public final class FactoryPlanner {
	public static final String SCHEMA = "mechagent:factory_plan/v0";
	public record Position(int x, int y, int z) {}
	public record Region(String dimension, Position minimum, Position maximum) {}
	public record Goal(String resource, long quantity, String per, int seconds) {}
	public record Request(Goal goal, int depth, int graphLimit, int producerOffset, int candidateLimit,
			Map<String, String> routes, Map<String, String> alternatives, Map<String, Long> initialMaterials,
			List<String> preferMachines, List<String> forbidMachines, Double powerBudgetSu, Region area) {
		public Request {
			routes = Map.copyOf(routes); alternatives = Map.copyOf(alternatives);
			initialMaterials = Map.copyOf(initialMaterials);
			preferMachines = List.copyOf(preferMachines); forbidMachines = List.copyOf(forbidMachines);
		}
	}
	public record Stage(String recipe, String decoder, String metadataStatus, List<MachineSemantics.Step> process,
			List<ProcessRecipe.Input> inputs, List<ProcessRecipe.Output> outputs, Map<String, String> conditions,
			List<ProcessRecipe> orderedRecipeSteps, List<String> unknownFields, List<String> capacityParameters, Long intervalBatches) {}
	public record Edge(String from, String to, List<String> resourceChoices, long quantity, String quantityBasis,
			String direction, String evidence) {}
	public record Check(String id, String state, String evidence) {}
	public record Candidate(String producer, String status, List<Stage> stages, MaterialPlanner.Plan bom,
			Map<String, Long> immediateInputBill, Map<String, Long> unallocatedInitialMaterials,
			Map<String, Long> externalNetRequirement, Map<String, Long> cyclicFeedPerBatch,
			Map<String, Long> cyclicOpeningShortfall, ProbabilityAnalysis.Analysis probability, List<Edge> logistics,
			List<Check> checks) {}
	public record Plan(String schema, String epoch, Goal target, String indexStatus, String status,
			ProductionGraph.Graph dependencyGraph, List<Candidate> candidates, int totalProducers, Integer nextProducerOffset,
			Double powerBudgetSu, Region candidateArea, String capacityFormula, String scope) {}

	private FactoryPlanner() {}

	public static Plan plan(ProductionGraph graph, String epoch, String indexStatus, Request request, BooleanSupplier stop) {
		var goal = request.goal;
		var producers = graph.find(goal.resource());
		if (request.producerOffset > producers.size()) throw new IllegalArgumentException("producer offset");
		var dependencies = graph.query(goal.resource(), request.depth, request.graphLimit, request.producerOffset, stop);
		var candidates = new ArrayList<Candidate>();
		int offset = request.producerOffset;
		String explicit = request.routes.get(goal.resource());
		if (explicit != null && producers.stream().noneMatch(r -> r.id().equals(explicit)))
			throw new IllegalArgumentException("preferred root producer is not a producer of the target");
		var rootCandidates = explicit == null ? producers : producers.stream().filter(r -> r.id().equals(explicit)).toList();
		if (explicit != null) offset = 0;
		for (; offset < rootCandidates.size() && candidates.size() < request.candidateLimit && !stop.getAsBoolean(); offset++)
			candidates.add(candidate(graph, dependencies, request, rootCandidates.get(offset), stop));
		Integer next = offset < rootCandidates.size() ? offset : null;
		String status = stop.getAsBoolean() ? "partial_compute_budget"
			: candidates.isEmpty() ? "no_candidate_in_current_index"
			: dependencies.truncated() || !indexStatus.equals("ready") || next != null ? "partial" : "candidates";
		return new Plan(SCHEMA, epoch, goal, indexStatus, status, dependencies, List.copyOf(candidates),
			producers.size(), next, request.powerBudgetSu, request.area,
			"ceil(required_batches_per_interval * verified_effective_cycle_seconds / interval_seconds); use measured sustainable rate for shared machines and logistics",
			"read_only_metadata_and_audited_rules; verification uses explicit world positions through evaluate_production_route and trace_material_provenance");
	}

	private static Candidate candidate(ProductionGraph graph, ProductionGraph.Graph dependencies, Request req,
			ProcessRecipe recipe, BooleanSupplier stop) {
		var routes = new TreeMap<>(req.routes);
		routes.put(req.goal.resource, recipe.id());
		var bom = MaterialPlanner.plan(graph, req.goal.resource, req.goal.quantity, routes, req.alternatives, stop);
		var probability = ProbabilityAnalysis.analyze(recipe, req.goal.resource, req.goal.quantity);
		var outputs = recipe.outputs().stream().filter(o -> o.resource().equals(req.goal.resource)).toList();
		Long batches = outputs.size() == 1 && Double.valueOf(1).equals(outputs.getFirst().probability())
			&& recipe.hasCompleteDeclaredInputs() ? probability.minimumPossibleAttempts() : null;
		var bill = new TreeMap<String, Long>();
		var cyclic = new TreeMap<String, Long>();
		var knownStock = new TreeMap<>(req.initialMaterials);
		var net = new TreeMap<String, Long>();
		for (var input : bom.rawInputs().entrySet()) {
			long credit = Math.min(input.getValue(), knownStock.getOrDefault(input.getKey(), 0L));
			if (credit > 0) knownStock.merge(input.getKey(), -credit, Math::addExact);
			net.put(input.getKey(), input.getValue() - credit);
		}
		var stages = new LinkedHashMap<String, Stage>();
		stages.put(recipe.id(), stage(recipe, req, batches));
		for (var entry : bom.recipeBatches().entrySet()) {
			if (stop.getAsBoolean()) break;
			graph.recipe(entry.getKey()).ifPresent(r -> stages.putIfAbsent(r.id(), stage(r, req, entry.getValue())));
			if (stages.size() >= 24) break;
		}
		var edges = new ArrayList<Edge>();
		var checks = new ArrayList<Check>();
		for (var cycle : dependencies.stronglyConnected()) if (cycle.contains(req.goal.resource)) {
			checks.add(new Check("reversible_cycle", "requires_seed_or_external_feed",
				"Potential SCC in active alternatives. This route requires an explicit breaking edge, opening inventory or external acquisition."));
			break;
		}
		boolean immediateOverflow = false;
		for (int i = 0; i < recipe.inputs().size(); i++) {
			var input = recipe.inputs().get(i);
			String choice = req.alternatives.get(recipe.id() + ":" + i);
			if (choice == null && input.alternatives().size() == 1) choice = input.alternatives().getFirst();
			if (choice == null || !input.alternatives().contains(choice) || input.role().equals("reusable_tool")) continue;
			try {
				String selectedInput = choice;
				if (dependencies.stronglyConnected().stream().anyMatch(s -> s.contains(req.goal.resource) && s.contains(selectedInput)))
					cyclic.merge(choice, input.amount(), Math::addExact);
				if (batches != null && recipe.hasCompleteDeclaredInputs()) bill.merge(choice, Math.multiplyExact(batches, input.amount()), Math::addExact);
			} catch (ArithmeticException overflow) { immediateOverflow = true; }
		}
		if (immediateOverflow) { bill.clear(); checks.add(new Check("material_numeric_bound", "unknown", "Exact per-interval bill exceeded integer arithmetic.")); }
		var opening = new TreeMap<String, Long>();
		cyclic.forEach((resource, qty) -> opening.put(resource, Math.max(0, qty - req.initialMaterials.getOrDefault(resource, 0L))));
		boolean blocked = false;
		for (var stage : stages.values()) {
			if (stop.getAsBoolean()) break;
			for (int i = 0; i < stage.inputs.size() && edges.size() < 96; i++) {
				var input = stage.inputs.get(i);
				String chosen = req.alternatives.get(stage.recipe + ":" + i);
				if (chosen == null && input.alternatives().size() == 1) chosen = input.alternatives().getFirst();
				boolean selected = chosen != null && input.alternatives().contains(chosen);
				var supply = selected ? routes.get(chosen) : null;
				String node = supply != null && stages.containsKey(supply) ? supply : selected ? "buffer:" + chosen : "alternatives:" + stage.recipe + ":" + i;
				edges.add(new Edge(node, stage.recipe, selected ? List.of(chosen) : input.alternatives(), input.amount(),
					input.role(), "toward_workstation", "candidate_requires_admission_filter_and_rate"));
			}
			for (var output : stage.outputs) {
				if (edges.size() >= 96) break;
				edges.add(new Edge(stage.recipe, "buffer:" + output.resource(), List.of(output.resource()), output.amount(),
					"declared_output_per_attempt", "away_from_workstation", "candidate_requires_actual_receipt"));
			}
			for (var step : stage.process) {
				if (step.requirement().alternatives().isEmpty()) checks.add(new Check("machine:" + step.recipeId(), "unknown", step.requirement().scope()));
				else if (step.requirement().alternatives().stream().allMatch(m -> req.forbidMachines.contains(m.category()))) {
					checks.add(new Check("machine:" + step.recipeId(), "blocked_by_requested_machine_policy", step.requirement().scope()));
					blocked = true;
				}
			}
			if (checks.size() >= 64) break;
		}
		checks.add(new Check("recipe_metadata", recipe.status(), recipe.decoder()));
		checks.add(new Check("machine_capacity", "unknown", "Measure effective cycle, parallel utilization and delivered throughput at the specified conditions."));
		checks.add(new Check("power_and_heat", "unknown", "Verify native RPM, SU headroom, heating and stability at each explicitly bound machine."));
		checks.add(new Check("output_logistics", "unknown", "Observe ordered transfer legs, receiving capacity and buffer balance; verify identity separately."));
		if (!recipe.steps().isEmpty()) checks.add(new Check("workpiece_continuity", "unknown",
			"Verify each native workpiece marker and ordered handoff over the declared loops before qualifying throughput."));
		if (req.powerBudgetSu != null) checks.add(new Check("requested_su_budget", "unknown",
			"Compare the supplied SU budget with measured demand at the tested RPM. Recipe metadata does not establish demand."));
		if (req.area != null) checks.add(new Check("candidate_area", "unknown", "Verify clearances, chunks and dynamical structure at explicit positions."));
		if (edges.size() == 96 || bom.recipeBatches().size() > stages.size())
			checks.add(new Check("rendered_plan_budget", "partial", "Inspect a deeper or narrower ProductionGraph segment for the remaining stages."));
		return new Candidate(recipe.id(), blocked ? "constraint_blocked" : "candidate_requires_validation", List.copyOf(stages.values()),
			bom, Map.copyOf(bill), Map.copyOf(knownStock), Map.copyOf(net), Map.copyOf(cyclic), Map.copyOf(opening),
			probability, List.copyOf(edges), List.copyOf(checks));
	}

	private static Stage stage(ProcessRecipe recipe, Request req, Long batches) {
		var steps = MachineSemantics.nativeContract(recipe) || recipe.type().startsWith("minecraft:")
			&& recipe.decoder().equals("vanilla-1.21.1")
			? recipe.steps().isEmpty()
				? List.of(new MachineSemantics.Step(recipe.id(), MachineSemantics.requirement(recipe.type()),
					recipe.conditions().get("heat"), recipe.unknownFields()))
				: MachineSemantics.steps(recipe)
			: List.of(new MachineSemantics.Step(recipe.id(), new MachineSemantics.Requirement(recipe.type(), List.of(),
				"unsupported_machine_recipe_contract"), recipe.conditions().get("heat"), recipe.unknownFields()));
		var ordered = steps.stream().map(step -> {
			var ranking = Comparator.comparingInt((MachineSemantics.Machine m) -> req.forbidMachines.contains(m.category()) ? 2
				: req.preferMachines.contains(m.category()) ? 0 : 1);
			var requirement = step.requirement();
			return new MachineSemantics.Step(step.recipeId(), new MachineSemantics.Requirement(requirement.recipeType(),
				requirement.alternatives().stream().sorted(ranking).toList(), requirement.scope()), step.heat(), step.unknownFields());
		}).toList();
		return new Stage(recipe.id(), recipe.decoder(), recipe.status(), ordered, recipe.inputs(), recipe.outputs(),
			recipe.conditions(), recipe.steps(), recipe.unknownFields(), List.of("effective_cycle_seconds", "availability", "sustainable_logistics_rate"), batches);
	}
}
