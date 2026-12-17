package com.bestnuts.shaderinsert.iris;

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

import java.io.IOException;
import java.util.function.Supplier;

/**
 * Iris가 {@link ShaderCreator#create}에 넘긴 인자를 그대로 기록한 것.
 * 소스만 바꿔서 같은 조건으로 다시 호출(replay)하면, Iris의 폴백 해석, 디렉티브, uniform 설정을
 * 그대로 따르는 변형 프로그램을 얻을 수 있다.
 */
public record ShaderRecipe(
	WorldRenderingPipeline pipeline,
	String name,
	ShaderKey key,
	ProgramSource source,
	ProgramId programId,
	AlphaTest fallbackAlpha,
	VertexFormat vertexFormat,
	ShaderAttributeInputs inputs,
	FrameUpdateNotifier updateNotifier,
	IrisRenderingPipeline parent,
	Supplier<ImmutableSet<Integer>> flipped,
	FogMode fogMode,
	boolean isIntensity,
	boolean isFullbright,
	boolean isShadowPass,
	boolean isLines,
	CustomUniforms customUniforms,
	Patch patch
) {
	public ShaderSupplier replay(ProgramSource newSource) throws IOException {
		return ShaderCreator.create(pipeline, name, key, newSource, programId, fallbackAlpha, vertexFormat, inputs,
			updateNotifier, parent, flipped, fogMode, isIntensity, isFullbright, isShadowPass, isLines, customUniforms,
			patch);
	}
}
