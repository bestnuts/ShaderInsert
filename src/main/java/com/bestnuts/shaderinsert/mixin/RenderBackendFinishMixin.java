package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import net.irisshaders.iris.opengl.GlRenderBackend;
import net.irisshaders.iris.vulkan.VulkanRenderBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Iris가 미뤄 둔 컴파일 결과를 확인하기 직전에 변형 것만 먼저 확인한다. 하나라도 실패하면 Iris가 셰이더팩 전체를 끄기 때문이다.
 * 로직은 VariantManager에 있다.
 */
@Mixin({GlRenderBackend.class, VulkanRenderBackend.class})
abstract class RenderBackendFinishMixin {
	@Inject(method = "finishCompilation", at = @At("HEAD"))
	private void shaderinsert$dropFailedVariants(CallbackInfo ci) {
		VariantManager.dropFailedCompiles(this);
	}
}
