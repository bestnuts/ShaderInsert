package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.PipelineSwapper;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(RenderSystem.class)
abstract class RenderSystemMixin {
	@WrapMethod(method = "getCompiledPipelineNullable")
	private static CompiledRenderPipeline shaderinsert$swapVariant(RenderPipeline source,
		RenderPassLayout.Subpass subpass, Operation<CompiledRenderPipeline> original) {
		return PipelineSwapper.swap(source, subpass, original);
	}
}
