package dev.mcpfabric.recipes;

import java.util.List;
import java.util.Map;

/** Immutable metadata. Resource keys use item: or fluid: prefixes. */
public record ProcessRecipe(String id, String type, String serializer, String decoder,
		String status, List<Input> inputs, List<Output> outputs, List<String> unknownFields,
		Map<String, String> conditions, List<ProcessRecipe> steps) {
	public ProcessRecipe {
		inputs = List.copyOf(inputs); outputs = List.copyOf(outputs); unknownFields = List.copyOf(unknownFields);
		conditions = Map.copyOf(conditions); steps = List.copyOf(steps);
	}
	public ProcessRecipe(String id, String type, String serializer, String decoder, String status,
			List<Input> inputs, List<Output> outputs, List<String> unknownFields) {
		this(id, type, serializer, decoder, status, inputs, outputs, unknownFields, Map.of(), List.of());
	}
	public boolean hasCompleteDeclaredInputs() {
		return !status.equals("dynamic") && !status.equals("unsupported")
			&& !unknownFields.contains("custom_fluid_ingredient")
			&& !unknownFields.contains("component_sensitive_ingredient")
			&& steps.stream().allMatch(ProcessRecipe::hasCompleteDeclaredInputs);
	}
	public record Input(List<String> alternatives, long amount, String role, List<String> tags) {
		public Input { alternatives = List.copyOf(alternatives); tags = List.copyOf(tags); if (amount < 1) throw new IllegalArgumentException("amount"); }
		public Input(List<String> alternatives,long amount,String role) { this(alternatives,amount,role,List.of()); }
	}
	public record Output(String resource, long amount, Double probability) {
		public Output {
			if (amount < 1 || probability != null && (!Double.isFinite(probability) || probability < 0 || probability > 1))
				throw new IllegalArgumentException("output amount/probability");
		}
	}
}
