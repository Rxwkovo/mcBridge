package dev.mcpfabric.recipes;

import java.util.*;

/** Immutable exact-contract registry. Registration is trusted application code, never datapack code. */
public final class RecipeDecoderRegistry<T> {
	public record Contract(String minecraftVersion, String createVersion, String recipeType,
			String serializer, String recipeClass, String serializerClass) {}
	private final Map<Contract,T> entries;
	public RecipeDecoderRegistry(Map<Contract,T> entries) {
		if(entries.size()>64)throw new IllegalArgumentException("decoder registry limit");
		this.entries=Map.copyOf(entries);
	}
	public Optional<T> find(Contract contract) { return Optional.ofNullable(entries.get(contract)); }
	public RecipeDecoderRegistry<T> with(Contract contract,T decoder) {
		Objects.requireNonNull(contract);Objects.requireNonNull(decoder);
		if(entries.containsKey(contract))throw new IllegalArgumentException("duplicate decoder contract");
		var next=new HashMap<>(entries);next.put(contract,decoder);return new RecipeDecoderRegistry<>(next);
	}
	public Set<Contract> contracts() {return entries.keySet();}
}
