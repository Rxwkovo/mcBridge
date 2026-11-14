package dev.mcpfabric.recipes;

import java.util.List;

/** Immutable metadata. Resource keys use item: or fluid: prefixes. */
public record ProcessRecipe(String id, String type, String serializer, String decoder,
		String status, List<Input> inputs, List<Output> outputs, List<String> unknownFields) {
	public ProcessRecipe {
		inputs = List.copyOf(inputs); outputs = List.copyOf(outputs); unknownFields = List.copyOf(unknownFields);
	}
	public record Input(List<String> alternatives, long amount, String role) {
		public Input { alternatives = List.copyOf(alternatives); if (amount < 1) throw new IllegalArgumentException("amount"); }
	}
	public record Output(String resource, long amount, Double probability) {
		public Output {
			if (amount < 1 || probability != null && (!Double.isFinite(probability) || probability < 0 || probability > 1))
				throw new IllegalArgumentException("output amount/probability");
		}
	}
}
