package com.bestnuts.shaderinsert.mixin;

import net.irisshaders.iris.vulkan.VulkanRenderBackend;
import net.irisshaders.iris.vulkan.VulkanShaderCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(VulkanRenderBackend.class)
public interface VulkanRenderBackendInvoker {
	@Invoker("getShaderCache")
	VulkanShaderCache shaderinsert$getShaderCache();
}
