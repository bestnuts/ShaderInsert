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
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * RenderSystem.getCompiledPipelineNullable 전체를 감싼다 (@WrapMethod).
 * Iris의 RETURN 주입보다 바깥에서 실행되므로 mixin priority 순서에 의존하지 않는다.
 * 변형은 셰이더팩 로드 때 미리 만들어지므로({@link VariantManager}) 여기서는 조회만 한다.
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
	private static final Set<String> DIAGNOSED = new HashSet<>();

	public static CompiledRenderPipeline swap(RenderPipeline source, RenderPassLayout.Subpass subpass,
		Operation<CompiledRenderPipeline> original) {
		if (PocConfig.LOG_PIPELINES) {
			logOnce(source);
		}
		if (!VariantManager.hasVariants(source)) {
			return original.call(source, subpass);
		}
		if (!(Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline iris)
			|| !iris.shouldOverrideShaders()) {
			diagnose(source, null, "skip: no active shaderpack pipeline");
			return original.call(source, subpass);
		}
		if (ImmediateState.bypass || ImmediateState.temporarilyIgnorePass) {
			diagnose(source, null, "skip: bypass=" + ImmediateState.bypass + " temporarilyIgnorePass="
				+ ImmediateState.temporarilyIgnorePass);
			return original.call(source, subpass);
		}

		ShaderKey key = IrisPipelines.getPipeline(iris, source);
		ExtendedShader variant = key == null ? null : VariantManager.get(iris, source, key);
		if (variant == null) {
			diagnose(source, key, "miss: no variant for this key");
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
			FrontendRenderPipeline swapped = variant.override(source, frontend);
			diagnose(source, key, "hit: variant '" + variant.getName() + "' -> " + swapped.name());
			return swapped;
		}
		diagnose(source, key, "miss: vanilla result is " + (vanilla == null ? "null" : vanilla.getClass().getName()));
		return vanilla;
	}

	/** logPipelines일 때 대상 파이프라인의 교체 결과를 (파이프라인, 키, 결과)마다 처음 한 번 남긴다. */
	private static void diagnose(RenderPipeline source, ShaderKey key, String result) {
		if (PocConfig.LOG_PIPELINES && DIAGNOSED.add(source.getLocation() + "|" + key + "|" + result)) {
			ShaderInsertClient.LOGGER.info("[swap] {} -> {}: {}", source.getLocation(), key, result);
		}
	}

	private static void logOnce(RenderPipeline source) {
		if (Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline iris
			&& iris.shouldOverrideShaders() && LOGGED.add(source)) {
			ShaderInsertClient.LOGGER.info("[pipelines] {} -> {} (variants={})", source.getLocation(),
				IrisPipelines.getPipeline(iris, source), VariantManager.hasVariants(source));
		}
	}
}
