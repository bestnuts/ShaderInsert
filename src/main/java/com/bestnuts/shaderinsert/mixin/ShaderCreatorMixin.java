package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.ShaderRecipe;
import com.bestnuts.shaderinsert.iris.ShaderRecipe.Kind;
import com.bestnuts.shaderinsert.iris.VariantManager;
import com.google.common.collect.ImmutableSet;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.state.FogMode;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderCreator;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.programs.ShaderSupplier;
import net.irisshaders.iris.pipeline.transform.Patch;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shadows.ShadowRenderTargets;
import net.irisshaders.iris.uniforms.FrameUpdateNotifier;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import org.spongepowered.asm.mixin.Mixin;

import java.util.function.Supplier;

/**
 * Iris가 world 프로그램을 만드는 네 경로의 호출을 기록한다.
 * 기록한 Operation을 소스만 바꿔 다시 호출(replay)하면 같은 조건의 변형 프로그램이 만들어진다.
 */
@Mixin(ShaderCreator.class)
abstract class ShaderCreatorMixin {
	@WrapMethod(method = "create")
	private static ShaderSupplier shaderinsert$recordProgram(WorldRenderingPipeline pipeline, String name,
		ShaderKey shaderKey, ProgramSource source, ProgramId programId, AlphaTest fallbackAlpha,
		VertexFormat vertexFormat, ShaderAttributeInputs inputs, FrameUpdateNotifier updateNotifier,
		IrisRenderingPipeline parent, Supplier<ImmutableSet<Integer>> flipped, FogMode fogMode, boolean isIntensity,
		boolean isFullbright, boolean isShadowPass, boolean isLines, CustomUniforms customUniforms, Patch patch,
		Operation<ShaderSupplier> original) {
		VariantManager.recordRecipe(parent, new ShaderRecipe(shaderKey, Kind.PROGRAM, name, source,
			(newName, newSource) -> original.call(pipeline, newName, shaderKey, newSource, programId, fallbackAlpha, vertexFormat,
				inputs, updateNotifier, parent, flipped, fogMode, isIntensity, isFullbright, isShadowPass, isLines,
				customUniforms, patch)));
		return original.call(pipeline, name, shaderKey, source, programId, fallbackAlpha, vertexFormat, inputs,
			updateNotifier, parent, flipped, fogMode, isIntensity, isFullbright, isShadowPass, isLines, customUniforms,
			patch);
	}

	@WrapMethod(method = "createShadow")
	private static ShaderSupplier shaderinsert$recordShadow(WorldRenderingPipeline pipeline, String name,
		ShaderKey shaderKey, ProgramSource source, ProgramId programId, Supplier<ShadowRenderTargets> shadowTargets,
		AlphaTest fallbackAlpha, VertexFormat vertexFormat, ShaderAttributeInputs inputs,
		FrameUpdateNotifier updateNotifier, IrisRenderingPipeline parent, Supplier<ImmutableSet<Integer>> flipped,
		FogMode fogMode, boolean isIntensity, boolean isFullbright, boolean isShadowPass, boolean isLines,
		CustomUniforms customUniforms, Patch patch, Operation<ShaderSupplier> original) {
		VariantManager.recordRecipe(parent, new ShaderRecipe(shaderKey, Kind.SHADOW, name, source,
			(newName, newSource) -> original.call(pipeline, newName, shaderKey, newSource, programId, shadowTargets, fallbackAlpha,
				vertexFormat, inputs, updateNotifier, parent, flipped, fogMode, isIntensity, isFullbright,
				isShadowPass, isLines, customUniforms, patch)));
		return original.call(pipeline, name, shaderKey, source, programId, shadowTargets, fallbackAlpha, vertexFormat,
			inputs, updateNotifier, parent, flipped, fogMode, isIntensity, isFullbright, isShadowPass, isLines,
			customUniforms, patch);
	}

	@WrapMethod(method = "createFallback")
	private static ShaderSupplier shaderinsert$recordFallback(String name, ShaderKey shaderKey, AlphaTest alpha,
		VertexFormat vertexFormat, BlendModeOverride blendModeOverride, IrisRenderingPipeline parent,
		FogMode fogMode, boolean entityLighting, boolean isGlint, boolean isText, boolean intensityTex,
		boolean isFullbright, Operation<ShaderSupplier> original) {
		VariantManager.recordRecipe(parent, new ShaderRecipe(shaderKey, Kind.FALLBACK, name, null,
			(newName, ignored) -> original.call(newName, shaderKey, alpha, vertexFormat, blendModeOverride, parent, fogMode,
				entityLighting, isGlint, isText, intensityTex, isFullbright)));
		return original.call(name, shaderKey, alpha, vertexFormat, blendModeOverride, parent, fogMode, entityLighting,
			isGlint, isText, intensityTex, isFullbright);
	}

	@WrapMethod(method = "createFallbackShadow")
	private static ShaderSupplier shaderinsert$recordFallbackShadow(String name, ShaderKey shaderKey,
		Supplier<ShadowRenderTargets> shadowTargets, AlphaTest alpha, VertexFormat vertexFormat,
		BlendModeOverride blendModeOverride, IrisRenderingPipeline parent, FogMode fogMode, boolean entityLighting,
		boolean isGlint, boolean isText, boolean intensityTex, boolean isFullbright,
		Operation<ShaderSupplier> original) {
		VariantManager.recordRecipe(parent, new ShaderRecipe(shaderKey, Kind.FALLBACK_SHADOW, name, null,
			(newName, ignored) -> original.call(newName, shaderKey, shadowTargets, alpha, vertexFormat, blendModeOverride, parent,
				fogMode, entityLighting, isGlint, isText, intensityTex, isFullbright)));
		return original.call(name, shaderKey, shadowTargets, alpha, vertexFormat, blendModeOverride, parent, fogMode,
			entityLighting, isGlint, isText, intensityTex, isFullbright);
	}
}
