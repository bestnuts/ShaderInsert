package com.bestnuts.shaderinsert.mixin;

import com.bestnuts.shaderinsert.iris.ShaderRecipe;
import com.bestnuts.shaderinsert.iris.VariantManager;
import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.irisshaders.iris.gl.blending.AlphaTest;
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
import net.irisshaders.iris.uniforms.FrameUpdateNotifier;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Supplier;

/** Iris가 gbuffers 프로그램을 만들 때 넘긴 인자를 기록한다 (나중에 replay하기 위해). */
@Mixin(ShaderCreator.class)
abstract class ShaderCreatorMixin {
	@Inject(method = "create", at = @At("HEAD"))
	private static void shaderinsert$recordRecipe(WorldRenderingPipeline pipeline, String name, ShaderKey shaderKey,
		ProgramSource source, ProgramId programId, AlphaTest fallbackAlpha, VertexFormat vertexFormat,
		ShaderAttributeInputs inputs, FrameUpdateNotifier updateNotifier, IrisRenderingPipeline parent,
		Supplier<ImmutableSet<Integer>> flipped, FogMode fogMode, boolean isIntensity, boolean isFullbright,
		boolean isShadowPass, boolean isLines, CustomUniforms customUniforms, Patch patch,
		CallbackInfoReturnable<ShaderSupplier> cir) {
		if (VariantManager.isReplaying()) {
			return;
		}
		VariantManager.recordRecipe(new ShaderRecipe(pipeline, name, shaderKey, source, programId, fallbackAlpha,
			vertexFormat, inputs, updateNotifier, parent, flipped, fogMode, isIntensity, isFullbright, isShadowPass,
			isLines, customUniforms, patch));
	}
}
