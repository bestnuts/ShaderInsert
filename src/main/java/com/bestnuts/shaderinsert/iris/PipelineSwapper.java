package com.bestnuts.shaderinsert.iris;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.bestnuts.shaderinsert.poc.PocConfig;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisPipelines;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.vertices.ImmediateState;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * RenderSystem.getCompiledPipelineNullable 전체를 감싼다 (@WrapMethod).
 * Iris의 RETURN 주입보다 바깥에서 실행되므로 mixin priority 순서에 의존하지 않는다.
 * <ol>
 *   <li>대상이 아니거나 변형이 없으면 원래 경로(Iris 오버라이드 포함)를 그대로 쓴다.</li>
 *   <li>변형이 있으면 Iris의 bypass 플래그를 잠시 켜서 바닐라 원본 파이프라인을 받는다.</li>
 *   <li>그 원본으로 변형 ExtendedShader의 override를 만들어 돌려준다 (Iris와 같은 방식).</li>
 * </ol>
 */
public final class PipelineSwapper {
	private PipelineSwapper() {
	}

	private static final Set<RenderPipeline> LOGGED = Collections.newSetFromMap(new IdentityHashMap<>());

	public static CompiledRenderPipeline swap(RenderPipeline source, RenderPassLayout.Subpass subpass,
		Operation<CompiledRenderPipeline> original) {
		if (PocConfig.LOG_PIPELINES) {
			logOnce(source);
		}
		if (!PocConfig.isTarget(source)
			|| !(Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline iris)
			|| !iris.shouldOverrideShaders()
			|| ImmediateState.bypass
			|| ImmediateState.temporarilyIgnorePass) {
			return original.call(source, subpass);
		}

		ShaderKey key = IrisPipelines.getPipeline(iris, source);
		if (key == null || key.isShadow()) {
			return original.call(source, subpass);
		}

		ExtendedShader variant = VariantManager.getOrCreate(iris, source, key);
		if (variant == null) {
			return original.call(source, subpass);
		}

		CompiledRenderPipeline vanilla;
		ImmediateState.bypass = true;
		try {
			vanilla = original.call(source, subpass);
		} finally {
			ImmediateState.bypass = false;
		}

		if (vanilla instanceof FrontendRenderPipeline frontend) {
			return variant.override(source, frontend);
		}
		return vanilla;
	}

	private static void logOnce(RenderPipeline source) {
		if (Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline iris
			&& iris.shouldOverrideShaders() && LOGGED.add(source)) {
			ShaderInsertClient.LOGGER.info("[pipelines] {} -> {} (target={})", source.getLocation(),
				IrisPipelines.getPipeline(iris, source), PocConfig.isTarget(source));
		}
	}
}
