package com.bestnuts.shaderinsert.mixin;

import net.irisshaders.iris.vulkan.VulkanShaderCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Vulkan 비동기 컴파일 작업. 변형 컴파일 실패를 Iris가 기다리기 전에 걸러내려고 쓴다(VariantManager.dropFailedCompiles). */
@Mixin(VulkanShaderCache.class)
public interface VulkanShaderCacheAccessor {
	@Accessor("pending")
	Set<CompletableFuture<?>> shaderinsert$pending();
}
