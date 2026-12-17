package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderPass;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Iris는 월드 패스에서 파이프라인을 설정할 때 ShaderMap으로 셰이더를 다시 찾고, 결과가 다르면 Iris 원본으로 덮어쓴다.
 * 이 조회 결과를 해당 (파이프라인, 키)의 변형으로 바꿔야 변형이 실제 드로우에 남는다.
 */
@Mixin(value = WorldRenderPass.class, remap = false)
public abstract class WorldRenderPassMixin {
	@Shadow
	@Final
	private IrisRenderingPipeline iris;

	@ModifyExpressionValue(method = "overridePipeline", at = @At(value = "INVOKE",
		target = "Lnet/irisshaders/iris/pipeline/programs/ShaderMap;getShader(Lnet/irisshaders/iris/pipeline/programs/ShaderKey;)Lnet/irisshaders/iris/pipeline/programs/ExtendedShader;"))
	private ExtendedShader shaderinsert$useVariant(ExtendedShader shader, @Local RenderPipeline source,
		@Local ShaderKey key) {
		ExtendedShader variant = VariantManager.get(iris, source, key);
		return variant != null ? variant : shader;
	}
}
