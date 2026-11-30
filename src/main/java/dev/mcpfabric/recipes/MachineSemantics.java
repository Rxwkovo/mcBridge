package dev.mcpfabric.recipes;

import java.util.List;
import java.util.Map;

/** Versioned rules for machine selection, independent of a live world. */
public final class MachineSemantics {
	public static final String CREATE_VERSION = "6.0.10";
	public static final String SCHEMA = "mechagent:machine_semantics/v1";

	public enum Runtime { KINETIC, BASIN, IDENTITY_ONLY }
	public record Machine(String category, String block, String blockEntity, String structure,
			String power, String logistics, Runtime runtime, String contract) {}
	public record Requirement(String recipeType, List<Machine> alternatives, String scope) {}
	public record Step(String recipeId, Requirement requirement, String heat, List<String> unknownFields) {}

	private static Machine machine(String category, String id, String structure, String power, String logistics,
			Runtime runtime, String contract) {
		return new Machine(category, "create:" + id, "create:" + id, structure, power, logistics, runtime, contract);
	}

	private static final String ROTATION = "nonzero actual RPM and Create's configured minimum speed";
	private static final String BASIN = "native basin block entity two blocks below the machine; heat source one block below the basin";
	private static final String BASIN_IO = "ingredient and fluid matching in basin; filter and output acceptance depend on live configuration";
	private static final Machine PRESS = machine("mechanical_press", "mechanical_press",
		"depot, transport belt or item entity in the press work area", ROTATION,
		"pressing target and unobstructed output path", Runtime.KINETIC, "MechanicalPressBlockEntity; PressingBehaviour");
	private static final Machine CRUSHER = machine("crushing_wheels", "crushing_wheel_controller",
		"opposed powered wheel pair and valid controller between wheels", "wheel direction and nonzero controller crushing speed",
		"input enters wheel gap; output leaves along crushing direction", Runtime.IDENTITY_ONLY,
		"CrushingWheelControllerBlockEntity.findRecipe; CrushingWheelBlock.updateController");
	private static final Machine CRAFTER = machine("mechanical_crafter", "mechanical_crafter",
		"connected crafter grid with correct slot pattern and directed output", "rotational drive on connected grid",
		"one ingredient per occupied slot; valid grid and reachable output", Runtime.IDENTITY_ONLY,
		"RecipeGridHandler.tryToApplyRecipe");
	private static final Map<String, List<Machine>> CREATE = Map.ofEntries(
		Map.entry("create:pressing", List.of(PRESS)),
		Map.entry("create:compacting", List.of(machine("mechanical_press", "mechanical_press", BASIN, ROTATION,
			BASIN_IO, Runtime.BASIN, "BasinOperatingBlockEntity; MechanicalPressBlockEntity.matchStaticFilters"))),
		Map.entry("create:mixing", List.of(machine("mechanical_mixer", "mechanical_mixer", BASIN,
			ROTATION + "; MEDIUM speed category", BASIN_IO, Runtime.BASIN, "MechanicalMixerBlockEntity; BasinRecipe; HeatCondition"))),
		Map.entry("create:crushing", List.of(CRUSHER)),
		Map.entry("create:milling", List.of(machine("millstone", "millstone", "single millstone", ROTATION,
			"matching input and free native output inventory", Runtime.KINETIC, "MillstoneBlockEntity.tick"), CRUSHER)),
		Map.entry("create:cutting", List.of(new Machine("mechanical_saw", "create:mechanical_saw", "create:saw", "item-processing orientation",
			ROTATION, "item transport and optional item recipe filter", Runtime.KINETIC, "SawBlockEntity.getRecipes"))),
		Map.entry("create:deploying", List.of(machine("deployer", "deployer", "deployer facing the work position",
			ROTATION, "recipe-specific held item, operating mode and workpiece transport", Runtime.KINETIC, "DeployerBlockEntity.getRecipe"))),
		Map.entry("create:filling", List.of(machine("spout", "spout", "spout above an item transport or depot",
			"no direct rotational input", "matching fluid and amount, item, output transport", Runtime.IDENTITY_ONLY, "FillingBySpout"))),
		Map.entry("create:emptying", List.of(machine("item_drain", "item_drain", "item drain in the transport path",
			"no direct rotational input", "matching item and free output-fluid space", Runtime.IDENTITY_ONLY, "GenericItemEmptying; ItemDrainBlockEntity"))),
		Map.entry("create:mechanical_crafting", List.of(CRAFTER)),
		Map.entry("create:sequenced_assembly", List.of())
	);

	private MachineSemantics() {}

	public static Map<String, List<Machine>> catalogue() { return CREATE; }

	public static Requirement requirement(String recipeType) {
		if (CREATE.containsKey(recipeType)) {
			return new Requirement(recipeType, CREATE.get(recipeType),
				recipeType.equals("create:sequenced_assembly") ? "ordered_steps" : "native_create_category");
		}
		if (recipeType.equals("minecraft:crafting")) return new Requirement(recipeType, List.of(
			new Machine("crafting_grid", "minecraft:crafting_table", null, "crafting grid dimensions",
				"no rotational input", "pattern and remaining items depend on the recipe", Runtime.IDENTITY_ONLY,
				"Minecraft crafting recipe type"),
			CRAFTER), "vanilla_grid_or_conditional_crafter_configuration_and_recipe_filters");
		return new Requirement(recipeType, List.of(), "unsupported");
	}

	public static List<Step> steps(ProcessRecipe recipe) {
		return recipe.steps().stream().map(step -> new Step(step.id(), requirement(step.type()),
			step.conditions().get("heat"), step.unknownFields())).toList();
	}

	/** The base class is audited by v1.1-B; do not turn arbitrary decoder extensions into native machine matches. */
	public static boolean nativeContract(ProcessRecipe recipe) {
		return (recipe.decoder().equals("create-6.0.10") || recipe.decoder().equals("create-6.0.10-sequence"))
			&& "create_6.0.10_native".equals(recipe.conditions().get("machine_recipe_contract"))
			&& recipe.type().equals(recipe.serializer()) && !recipe.outputs().isEmpty()
			&& CREATE.containsKey(recipe.type())
			&& !recipe.status().equals("unsupported") && !recipe.status().equals("dynamic");
	}
}
