package com.bestnuts.shaderinsert.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.IrisPipelines;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.function.BiConsumer;

/** Iris가 prepare에 쓰는 (RenderPipeline, ShaderKey) 전체 매핑(메인, 그림자, 대체 키, Sodium)을 그대로 순회한다. */
@Mixin(IrisPipelines.class)
public interface IrisPipelinesInvoker {
	@Invoker("forEachMapping")
	static void shaderinsert$forEachMapping(IrisRenderingPipeline pipeline,
		BiConsumer<RenderPipeline, ShaderKey> consumer) {
		throw new AssertionError();
	}
}
