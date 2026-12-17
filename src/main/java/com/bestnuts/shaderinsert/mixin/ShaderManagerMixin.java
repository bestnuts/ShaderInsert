package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.VariantManager;
import com.bestnuts.shaderinsert.resource.ResourceScanner;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 바닐라가 셰이더 소스를 읽는 리로드 준비 단계에서 같은 ResourceManager로 리소스팩 셰이더를 스캔한다. */
@Mixin(ShaderManager.class)
public abstract class ShaderManagerMixin {
	@Inject(method = "loadConfigs", at = @At("RETURN"))
	private static void shaderinsert$scan(ResourceManager resources, CallbackInfoReturnable<?> cir) {
		ResourceScanner.scan(resources);
	}

	/**
	 * 바닐라가 새 셰이더를 적용한 직후(렌더 스레드). Iris는 리소스 리로드 때 셰이더팩 파이프라인을 다시 만들지 않으므로,
	 * 리소스팩 셰이더가 바뀌었으면 변형을 새 스캔 결과로 다시 만들도록 파이프라인을 버린다.
	 */
	@Inject(method = "apply", at = @At("TAIL"))
	private void shaderinsert$rebuildIfStale(CallbackInfo ci) {
		VariantManager.rebuildIfStale(ResourceScanner.latest());
	}
}
