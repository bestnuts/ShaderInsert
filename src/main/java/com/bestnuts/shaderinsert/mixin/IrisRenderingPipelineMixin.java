package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(IrisRenderingPipeline.class)
abstract class IrisRenderingPipelineMixin {
	/**
	 * ShaderMap이 만들어진 직후 = Iris 프로그램이 모두 WorldRenderTargets에 등록된 뒤, 첫 attachment plan 조회(등록 봉인) 전.
	 * 변형 프로그램은 이 구간에서만 만들 수 있다.
	 */
	@Inject(method = "<init>", at = @At(value = "FIELD", opcode = org.objectweb.asm.Opcodes.PUTFIELD,
		target = "Lnet/irisshaders/iris/pipeline/IrisRenderingPipeline;shaderMap:Lnet/irisshaders/iris/pipeline/programs/ShaderMap;",
		shift = At.Shift.AFTER))
	private void shaderinsert$buildVariants(ProgramSet programSet, CallbackInfo ci) {
		VariantManager.buildVariants((IrisRenderingPipeline) (Object) this);
	}

	/** 셰이더팩 파이프라인이 파괴될 때(리로드, 팩 변경) 변형 프로그램도 같이 정리한다. */
	@Inject(method = "destroy", at = @At("HEAD"))
	private void shaderinsert$releaseVariants(CallbackInfo ci) {
		VariantManager.release((IrisRenderingPipeline) (Object) this);
	}
}
