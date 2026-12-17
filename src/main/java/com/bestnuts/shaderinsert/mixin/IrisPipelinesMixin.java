package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import net.irisshaders.iris.pipeline.IrisPipelines;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Iris가 자기 프로그램을 준비하는 시점에 변형 프로그램도 같이 준비한다. */
@Mixin(IrisPipelines.class)
abstract class IrisPipelinesMixin {
	@Inject(method = "preparePrograms", at = @At("RETURN"))
	private static void shaderinsert$prepareVariants(IrisRenderingPipeline pipeline, ShaderMap map, CallbackInfo ci) {
		VariantManager.prepareVariants(pipeline);
	}

	@Inject(method = "preparePipelines", at = @At("RETURN"))
	private static void shaderinsert$preparePipelines(IrisRenderingPipeline pipeline, ShaderMap map,
		CallbackInfo ci) {
		VariantManager.preparePipelines(pipeline);
	}
}
