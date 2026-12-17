package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.resource.ResourceScanner;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 바닐라가 셰이더 소스를 읽는 리로드 준비 단계에서 같은 ResourceManager로 리소스팩 셰이더를 스캔한다. */
@Mixin(ShaderManager.class)
public abstract class ShaderManagerMixin {
	@Inject(method = "loadConfigs", at = @At("RETURN"))
	private static void shaderinsert$scan(ResourceManager resources, CallbackInfoReturnable<?> cir) {
		ResourceScanner.scan(resources);
	}
}
