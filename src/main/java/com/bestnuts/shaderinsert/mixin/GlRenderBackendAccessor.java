package com.bestnuts.shaderinsert.mixin;

import net.irisshaders.iris.opengl.GlRenderBackend;
import net.irisshaders.iris.opengl.GlShaderBindings;
import net.irisshaders.iris.pipeline.transform.PatchedShader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** OpenGL이 컴파일 확인을 미뤄 둔 프로그램. 변형 컴파일 실패를 Iris가 확인하기 전에 걸러내려고 쓴다(VariantManager.dropFailedCompiles). */
@Mixin(GlRenderBackend.class)
public interface GlRenderBackendAccessor {
	@Accessor("shaders")
	Map<PatchedShader, GlShaderBindings> shaderinsert$shaders();
}
