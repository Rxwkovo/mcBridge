package dev.mcpfabric.neoforge;

import dev.mcpfabric.adapters.CreateAdapterProvider;
import dev.mcpfabric.recipes.MachineSemantics;
import dev.mcpfabric.recipes.ProcessRecipe;
import org.junit.jupiter.api.Test;

import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Create610RecipeDecoderTest {
	private static final String ROOT = "com.simibubi.create.content.";
	private static final String PROCESS = ROOT + "processing.recipe.ProcessingRecipe";
	private static final String STANDARD = ROOT + "processing.recipe.StandardProcessingRecipe";
	private static final String STANDARD_SER = STANDARD + "$Serializer";
	private static final String PROCESSING_SER = ROOT + "processing.recipe.ProcessingRecipeSerializer";
	private static final String ITEM_APP_SER = ROOT + "kinetics.deployer.ItemApplicationRecipe$Serializer";
	private static final String SEQUENCE = ROOT + "processing.sequenced.SequencedAssemblyRecipe";
	private static final String SEQUENCE_SER = ROOT + "processing.sequenced.SequencedAssemblyRecipeSerializer";
	private static final String MIXING = ROOT + "kinetics.mixer.MixingRecipe";
	private static final String DEPLOYING = ROOT + "kinetics.deployer.DeployerApplicationRecipe";
	private static final String LEGACY_FLUID = "com.simibubi.create.foundation.fluid.FluidIngredient";
	private static final String LEGACY_FLUID_STACK = LEGACY_FLUID + "$FluidStackIngredient";
	private static final String LEGACY_FLUID_TAG = LEGACY_FLUID + "$FluidTagIngredient";
	private static final String LEGACY_FLUID_CUSTOM = LEGACY_FLUID + "$CustomAddonFluidIngredient";

	private record MockFluidStack(String fluidId, int amount) {
		boolean isEmpty() { return amount <= 0; }
	}

	private record MockSizedFluidIngredient(String innerClass, int amount, MockFluidStack[] fluids) {}

	private static final Create610RecipeDecoder.FluidAccess MOCK_FLUID_ACCESS = new Create610RecipeDecoder.FluidAccess() {
		@Override public boolean isSizedIngredient(Object value) { return value instanceof MockSizedFluidIngredient; }
		@Override public String sizedIngredientClass(Object value) { return ((MockSizedFluidIngredient) value).innerClass(); }
		@Override public Object[] sizedFluids(Object value) { return ((MockSizedFluidIngredient) value).fluids(); }
		@Override public int sizedAmount(Object value) { return ((MockSizedFluidIngredient) value).amount(); }
		@Override public boolean isFluidStack(Object value) { return value instanceof MockFluidStack; }
		@Override public boolean isFluidEmpty(Object value) { return ((MockFluidStack) value).isEmpty(); }
		@Override public String fluidId(Object value) { return ((MockFluidStack) value).fluidId(); }
	};

	@Test void selectsGenerationalSerializersAndFailsClosed() {
		// Bytecode-verified on 6.0.0, 6.0.4, 6.0.5: ProcessingRecipeSerializer + ProcessingRecipe hierarchy.
		for (int patch = 0; patch <= 5; patch++) {
			var v = CreateAdapterProvider.parseVersion("6.0." + patch);
			assertTrue(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, PROCESS), PROCESSING_SER, "create:mixing", "create:mixing"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), PROCESSING_SER, "create:deploying", "create:deploying"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, SEQUENCE, List.of(SEQUENCE), SEQUENCE_SER, "create:sequenced_assembly", "create:sequenced_assembly"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, PROCESS), STANDARD_SER, "create:mixing", "create:mixing"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), ITEM_APP_SER, "create:deploying", "create:deploying"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, "addon:CustomProc", List.of("addon:CustomProc", PROCESS), PROCESSING_SER, "addon:proc", "addon:proc"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, "addon:Other", List.of("addon:Other"), PROCESSING_SER, "addon:proc", "addon:proc"));
		}

		// Bytecode-verified on 6.0.6, 6.0.7, 6.0.10: StandardProcessingRecipe$Serializer + ItemApplicationRecipe$Serializer.
		for (int patch = 6; patch <= 10; patch++) {
			var v = CreateAdapterProvider.parseVersion("6.0." + patch);
			assertTrue(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, STANDARD, PROCESS), STANDARD_SER, "create:mixing", "create:mixing"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), ITEM_APP_SER, "create:deploying", "create:deploying"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, SEQUENCE, List.of(SEQUENCE), SEQUENCE_SER, "create:sequenced_assembly", "create:sequenced_assembly"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, STANDARD, PROCESS), PROCESSING_SER, "create:mixing", "create:mixing"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), STANDARD_SER, "create:deploying", "create:deploying"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, "addon:CustomStd", List.of("addon:CustomStd", STANDARD, PROCESS), STANDARD_SER, "addon:std", "addon:std"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, "addon:CustomProc", List.of("addon:CustomProc", PROCESS), STANDARD_SER, "addon:proc", "addon:proc"));
		}

		var v10 = CreateAdapterProvider.parseVersion("6.0.10");
		assertFalse(Create610RecipeDecoder.supportsContract(v10, MIXING, List.of(MIXING), STANDARD_SER, "create:crushing", "create:crushing"));
		assertFalse(Create610RecipeDecoder.supportsContract(v10, MIXING, List.of(MIXING), STANDARD_SER, "create:mixing", "create:other"));
		assertFalse(Create610RecipeDecoder.supportsContract(null, MIXING, List.of(MIXING), STANDARD_SER, "create:mixing", "create:mixing"));
	}

	@Test void decodesLegacyFluidIngredientIn600Through606AndRejectsMismatch() throws Exception {
		var loader = new LegacyFluidClassLoader();
		Object stackIng = loader.create(LEGACY_FLUID_STACK, 250, List.of(new MockFluidStack("fluid:minecraft:water", 250)));
		Object tagIng = loader.create(LEGACY_FLUID_TAG, 500, List.of(
			new MockFluidStack("fluid:minecraft:water", 1),
			new MockFluidStack("fluid:minecraft:lava", 1),
			new MockFluidStack("fluid:minecraft:empty", 0)));
		Object customIng = loader.create(LEGACY_FLUID_CUSTOM, 100, List.of());

		for (int patch = 0; patch <= 6; patch++) {
			var v = CreateAdapterProvider.parseVersion("6.0." + patch);
			var inputs = new ArrayList<ProcessRecipe.Input>();
			var unknown = new ArrayList<String>();
			Create610RecipeDecoder.decodeFluidIngredient(v, stackIng, inputs, unknown, MOCK_FLUID_ACCESS);
			Create610RecipeDecoder.decodeFluidIngredient(v, tagIng, inputs, unknown, MOCK_FLUID_ACCESS);
			Create610RecipeDecoder.decodeFluidIngredient(v, customIng, inputs, unknown, MOCK_FLUID_ACCESS);

			assertEquals(2, inputs.size());
			assertEquals(List.of("fluid:minecraft:water"), inputs.get(0).alternatives());
			assertEquals(250, inputs.get(0).amount());
			assertEquals("fluid_input", inputs.get(0).role());
			assertEquals(List.of("fluid:minecraft:lava", "fluid:minecraft:water"), inputs.get(1).alternatives());
			assertEquals(500, inputs.get(1).amount());
			assertEquals(List.of("custom_fluid_ingredient"), unknown);

			// Passing SizedFluidIngredient to 6.0.0-6.0.6 fails closed.
			var sized = new MockSizedFluidIngredient("net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient",
				250, new MockFluidStack[]{new MockFluidStack("fluid:minecraft:water", 250)});
			assertThrows(IllegalArgumentException.class, () ->
				Create610RecipeDecoder.decodeFluidIngredient(v, sized, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
		}
	}

	@Test void decodesSizedFluidIngredientIn607Through6010AndRejectsLegacy() throws Exception {
		var loader = new LegacyFluidClassLoader();
		Object legacyIng = loader.create(LEGACY_FLUID_STACK, 250, List.of(new MockFluidStack("fluid:minecraft:water", 250)));
		var single = new MockSizedFluidIngredient("net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient",
			300, new MockFluidStack[]{new MockFluidStack("fluid:minecraft:water", 300)});
		var tag = new MockSizedFluidIngredient("net.neoforged.neoforge.fluids.crafting.TagFluidIngredient",
			150, new MockFluidStack[]{new MockFluidStack("fluid:minecraft:water", 1), new MockFluidStack("fluid:minecraft:lava", 1)});
		var custom = new MockSizedFluidIngredient("net.neoforged.neoforge.fluids.crafting.DataComponentFluidIngredient",
			100, new MockFluidStack[]{new MockFluidStack("fluid:minecraft:water", 100)});

		for (int patch = 7; patch <= 10; patch++) {
			var v = CreateAdapterProvider.parseVersion("6.0." + patch);
			var inputs = new ArrayList<ProcessRecipe.Input>();
			var unknown = new ArrayList<String>();
			Create610RecipeDecoder.decodeFluidIngredient(v, single, inputs, unknown, MOCK_FLUID_ACCESS);
			Create610RecipeDecoder.decodeFluidIngredient(v, tag, inputs, unknown, MOCK_FLUID_ACCESS);
			Create610RecipeDecoder.decodeFluidIngredient(v, custom, inputs, unknown, MOCK_FLUID_ACCESS);

			assertEquals(2, inputs.size());
			assertEquals(List.of("fluid:minecraft:water"), inputs.get(0).alternatives());
			assertEquals(300, inputs.get(0).amount());
			assertEquals(List.of("fluid:minecraft:lava", "fluid:minecraft:water"), inputs.get(1).alternatives());
			assertEquals(150, inputs.get(1).amount());
			assertEquals(List.of("custom_fluid_ingredient"), unknown);

			// Passing legacy FluidIngredient to 6.0.7-6.0.10 fails closed.
			assertThrows(IllegalArgumentException.class, () ->
				Create610RecipeDecoder.decodeFluidIngredient(v, legacyIng, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
		}
	}

	@Test void rejectsOverriddenLegacyFluidGettersAndInvalidElements() throws Exception {
		var loader = new LegacyFluidClassLoader();
		var overrideLoader = new LegacyFluidClassLoader(true);
		Object badOverride = overrideLoader.create(LEGACY_FLUID_STACK, 250, List.of(new MockFluidStack("fluid:minecraft:water", 250)));
		Object badElement = loader.create(LEGACY_FLUID_STACK, 250, List.of("not-a-fluid-stack"));
		var v606 = CreateAdapterProvider.parseVersion("6.0.6");
		assertThrows(IllegalArgumentException.class, () ->
			Create610RecipeDecoder.decodeFluidIngredient(v606, badOverride, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
		assertThrows(IllegalArgumentException.class, () ->
			Create610RecipeDecoder.decodeFluidIngredient(v606, badElement, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
		assertThrows(IllegalArgumentException.class, () ->
			Create610RecipeDecoder.decodeFluidIngredient(v606, null, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
	}

	@Test void preserves6010DecoderIdentityAndKeepsUnverifiedVersionsOutOfNativeContract() {
		assertEquals("create-6.0.10", Create610RecipeDecoder.decoderId("6.0.10", false));
		assertEquals("create-6.0.10-sequence", Create610RecipeDecoder.decoderId("6.0.10", true));
		assertEquals("create-6.0.4", Create610RecipeDecoder.decoderId("6.0.4", false));
		assertEquals("create-6.0.5", Create610RecipeDecoder.decoderId("6.0.5", false));
		assertEquals("create-6.0.6-sequence", Create610RecipeDecoder.decoderId("6.0.6", true));
		assertEquals("create-unsupported", Create610RecipeDecoder.decoderId("6.0.11", false));

		var verified = new ProcessRecipe("create:mixing/test", "create:mixing", "create:mixing", "create-6.0.10", "partial",
			List.of(), List.of(new ProcessRecipe.Output("item:minecraft:iron_ingot", 1, 1.0)), List.of(),
			Map.of("machine_recipe_contract", "create_6.0.10_native"), List.of());
		assertTrue(MachineSemantics.nativeContract(verified));

		for (String ver : List.of("6.0.0", "6.0.4", "6.0.5", "6.0.6", "6.0.7")) {
			var unverified = new ProcessRecipe("create:mixing/test", "create:mixing", "create:mixing", "create-" + ver, "partial",
				List.of(), List.of(new ProcessRecipe.Output("item:minecraft:iron_ingot", 1, 1.0)), List.of(),
				Map.of("machine_recipe_contract", "create_" + ver + "_recipe_only"), List.of());
			assertFalse(MachineSemantics.nativeContract(unverified), "must keep " + ver + " out of native contract");
		}
	}

	@Test void distinguishes605Processing606HybridAnd607SizedBoundariesExplicitly() throws Exception {
		var loader = new LegacyFluidClassLoader();
		Object legacyIng = loader.create(LEGACY_FLUID_STACK, 250, List.of(new MockFluidStack("fluid:minecraft:water", 250)));
		var sized = new MockSizedFluidIngredient("net.neoforged.neoforge.fluids.crafting.SingleFluidIngredient",
			250, new MockFluidStack[]{new MockFluidStack("fluid:minecraft:water", 250)});

		// 6.0.0, 6.0.4, 6.0.5 all share ProcessingRecipeSerializer + legacy FluidIngredient.
		for (String ver : List.of("6.0.0", "6.0.4", "6.0.5")) {
			var v = CreateAdapterProvider.parseVersion(ver);
			assertTrue(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, PROCESS), PROCESSING_SER, "create:mixing", "create:mixing"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), PROCESSING_SER, "create:deploying", "create:deploying"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, STANDARD, PROCESS), STANDARD_SER, "create:mixing", "create:mixing"));
			assertFalse(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), ITEM_APP_SER, "create:deploying", "create:deploying"));
			var inputs = new ArrayList<ProcessRecipe.Input>();
			Create610RecipeDecoder.decodeFluidIngredient(v, legacyIng, inputs, new ArrayList<>(), MOCK_FLUID_ACCESS);
			assertEquals(1, inputs.size());
			assertThrows(IllegalArgumentException.class, () ->
				Create610RecipeDecoder.decodeFluidIngredient(v, sized, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
		}

		// 6.0.6 is the hybrid boundary: StandardProcessingRecipe$Serializer + ItemApplicationRecipe$Serializer + legacy FluidIngredient.
		var v606 = CreateAdapterProvider.parseVersion("6.0.6");
		assertTrue(Create610RecipeDecoder.supportsContract(v606, MIXING, List.of(MIXING, STANDARD, PROCESS), STANDARD_SER, "create:mixing", "create:mixing"));
		assertTrue(Create610RecipeDecoder.supportsContract(v606, DEPLOYING, List.of(DEPLOYING, PROCESS), ITEM_APP_SER, "create:deploying", "create:deploying"));
		assertFalse(Create610RecipeDecoder.supportsContract(v606, MIXING, List.of(MIXING, PROCESS), PROCESSING_SER, "create:mixing", "create:mixing"));
		var inputs606 = new ArrayList<ProcessRecipe.Input>();
		Create610RecipeDecoder.decodeFluidIngredient(v606, legacyIng, inputs606, new ArrayList<>(), MOCK_FLUID_ACCESS);
		assertEquals(1, inputs606.size());
		assertThrows(IllegalArgumentException.class, () ->
			Create610RecipeDecoder.decodeFluidIngredient(v606, sized, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));

		// 6.0.7 and 6.0.10 switch fluid ingredients to SizedFluidIngredient while keeping 6.0.6 recipe/serializer classes.
		for (String ver : List.of("6.0.7", "6.0.10")) {
			var v = CreateAdapterProvider.parseVersion(ver);
			assertTrue(Create610RecipeDecoder.supportsContract(v, MIXING, List.of(MIXING, STANDARD, PROCESS), STANDARD_SER, "create:mixing", "create:mixing"));
			assertTrue(Create610RecipeDecoder.supportsContract(v, DEPLOYING, List.of(DEPLOYING, PROCESS), ITEM_APP_SER, "create:deploying", "create:deploying"));
			var inputs = new ArrayList<ProcessRecipe.Input>();
			Create610RecipeDecoder.decodeFluidIngredient(v, sized, inputs, new ArrayList<>(), MOCK_FLUID_ACCESS);
			assertEquals(1, inputs.size());
			assertThrows(IllegalArgumentException.class, () ->
				Create610RecipeDecoder.decodeFluidIngredient(v, legacyIng, new ArrayList<>(), new ArrayList<>(), MOCK_FLUID_ACCESS));
		}
	}

	private static final class LegacyFluidClassLoader extends ClassLoader {
		private final Map<String, byte[]> classes;

		LegacyFluidClassLoader() {
			this(false);
		}

		LegacyFluidClassLoader(boolean overrideAmount) {
			super(Create610RecipeDecoderTest.class.getClassLoader());
			this.classes = compileLegacyFluids(overrideAmount);
		}

		@Override protected Class<?> findClass(String name) throws ClassNotFoundException {
			byte[] bytes = classes.get(name);
			if (bytes == null) throw new ClassNotFoundException(name);
			return defineClass(name, bytes, 0, bytes.length);
		}

		Object create(String className, int amount, List<?> stacks) throws Exception {
			Class<?> sub = loadClass(className);
			return sub.getConstructor(int.class, List.class).newInstance(amount, stacks);
		}

		private static Map<String, byte[]> compileLegacyFluids(boolean overrideAmount) {
			String overrideMethod = overrideAmount
				? "@Override public int getRequiredAmount() { return super.getRequiredAmount(); }"
				: "";
			String src = """
				package com.simibubi.create.foundation.fluid;
				import java.util.List;
				public abstract class FluidIngredient {
					private final int amount;
					private final List<?> stacks;
					public FluidIngredient(int amount, List<?> stacks) {
						this.amount = amount;
						this.stacks = stacks;
					}
					public int getRequiredAmount() { return amount; }
					public List<?> getMatchingFluidStacks() { return stacks; }
					public static final class FluidStackIngredient extends FluidIngredient {
						public FluidStackIngredient(int amount, List<?> stacks) { super(amount, stacks); }
						%s
					}
					public static final class FluidTagIngredient extends FluidIngredient {
						public FluidTagIngredient(int amount, List<?> stacks) { super(amount, stacks); }
					}
					public static final class CustomAddonFluidIngredient extends FluidIngredient {
						public CustomAddonFluidIngredient(int amount, List<?> stacks) { super(amount, stacks); }
					}
				}
				""".formatted(overrideMethod);
			var compiler = ToolProvider.getSystemJavaCompiler();
			assertNotNull(compiler, "JDK compiler required to compile synthetic FluidIngredient test classes");
			var diagnostics = new DiagnosticCollector<JavaFileObject>();
			var compiled = new HashMap<String, byte[]>();
			try (StandardJavaFileManager std = compiler.getStandardFileManager(diagnostics, null, null)) {
				var manager = new ForwardingJavaFileManager<>(std) {
					@Override public JavaFileObject getJavaFileForOutput(Location loc, String className, JavaFileObject.Kind kind, FileObject sibling) {
						return new SimpleJavaFileObject(URI.create("mem:///" + className.replace('.', '/') + kind.extension), kind) {
							@Override public OutputStream openOutputStream() {
								return new ByteArrayOutputStream() {
									@Override public void close() { compiled.put(className, toByteArray()); }
								};
							}
						};
					}
				};
				var unit = new SimpleJavaFileObject(URI.create("string:///com/simibubi/create/foundation/fluid/FluidIngredient.java"), JavaFileObject.Kind.SOURCE) {
					@Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return src; }
				};
				Boolean ok = compiler.getTask(null, manager, diagnostics, List.of(), null, List.of(unit)).call();
				assertTrue(Boolean.TRUE.equals(ok), () -> "Compilation failed: " + diagnostics.getDiagnostics());
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
			return compiled;
		}
	}
}
