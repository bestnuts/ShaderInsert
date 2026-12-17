package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.irisshaders.iris.pipeline.fallback.ShaderSynthesizer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 합성 폴백 replay 중일 때만 Iris가 합성한 소스에 주입한다. 평소에는 반환값을 그대로 돌려준다. */
@Mixin(ShaderSynthesizer.class)
abstract class ShaderSynthesizerMixin {
	@ModifyReturnValue(method = "vsh", at = @At("RETURN"))
	private static String shaderinsert$injectVertex(String glsl) {
		return VariantManager.transformSynthesized(glsl, false);
	}

	@ModifyReturnValue(method = "fsh", at = @At("RETURN"))
	private static String shaderinsert$injectFragment(String glsl) {
		return VariantManager.transformSynthesized(glsl, true);
	}
}
