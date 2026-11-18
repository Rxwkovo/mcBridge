package dev.mcpfabric.neoforge.execution;

import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Keep experimental instrumentation out of the default class transformations. */
public final class ExecutionMixinGate implements IMixinConfigPlugin {
	@Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		boolean optedIn = Boolean.getBoolean("mechagent.experimentalRecipeIntelligence")
			&& Boolean.getBoolean("mechagent.experimentalProductionFeasibility")
			&& Boolean.getBoolean("mechagent.experimentalExecutionEvidence");
		if (!optedIn) return false;
		if (mixinClassName.endsWith("LogisticsMixin") && !Boolean.getBoolean("mechagent.experimentalMaterialProvenance")) return false;
		if ((mixinClassName.endsWith("FluidLogisticsMixin") || mixinClassName.endsWith("BeltDeliveryLogisticsMixin"))
				&& !Boolean.getBoolean("mechagent.experimentalLogisticsClosure")) return false;
		var mods = LoadingModList.get();
		return mods != null && mods.getMods().stream().anyMatch(mod ->
			mod.getModId().equals("create") && mod.getVersion().toString().equals("6.0.10"));
	}

	@Override public void onLoad(String mixinPackage) {}
	@Override public String getRefMapperConfig() { return null; }
	@Override public void acceptTargets(Set<String> mine, Set<String> others) {}
	@Override public List<String> getMixins() { return null; }
	@Override public void preApply(String name, ClassNode target, String mixin, IMixinInfo info) {}
	@Override public void postApply(String name, ClassNode target, String mixin, IMixinInfo info) {}
}
