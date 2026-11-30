package dev.mcpfabric.neoforge.execution;

import java.util.List;
import java.util.Set;
//? if <1.21.2
/*import net.neoforged.fml.loading.LoadingModList;*/
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Keep experimental instrumentation out of the default class transformations. */
public final class ExecutionMixinGate implements IMixinConfigPlugin {
	@Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		//? if <1.21.2 {
		/*if (!CreateHookContract.enabled(mixinClassName,
				Boolean.getBoolean("mechagent.experimentalRecipeIntelligence"),
				Boolean.getBoolean("mechagent.experimentalProductionFeasibility"),
				Boolean.getBoolean("mechagent.experimentalExecutionEvidence"),
				Boolean.getBoolean("mechagent.experimentalMaterialProvenance"),
				Boolean.getBoolean("mechagent.experimentalLogisticsClosure"))) return false;
		var mods = LoadingModList.get();
		if (mods == null) return false;
		String minecraft = null, create = null;
		for (var mod : mods.getMods()) {
			if ("minecraft".equals(mod.getModId())) minecraft = String.valueOf(mod.getVersion());
			else if ("create".equals(mod.getModId())) create = String.valueOf(mod.getVersion());
		}
		return CreateHookContract.supports(minecraft, create);
		*///?} else
		return false;
	}

	@Override public void onLoad(String mixinPackage) {}
	@Override public String getRefMapperConfig() { return null; }
	@Override public void acceptTargets(Set<String> mine, Set<String> others) {}
	@Override public List<String> getMixins() { return null; }
	@Override public void preApply(String name, ClassNode target, String mixin, IMixinInfo info) {}
	@Override public void postApply(String name, ClassNode target, String mixin, IMixinInfo info) {}
}
