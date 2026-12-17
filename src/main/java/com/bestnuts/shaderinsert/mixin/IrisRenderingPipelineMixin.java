package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 셰이더팩 파이프라인이 파괴될 때(리로드, 팩 변경) 변형 프로그램도 같이 정리한다. */
@Mixin(IrisRenderingPipeline.class)
abstract class IrisRenderingPipelineMixin {
	@Inject(method = "destroy", at = @At("HEAD"))
	private void shaderinsert$releaseVariants(CallbackInfo ci) {
		VariantManager.release((IrisRenderingPipeline) (Object) this);
	}
}
