package com.bestnuts.shaderinsert.inject;

import com.bestnuts.shaderinsert.effect.Hook;
import com.bestnuts.shaderinsert.effect.SymbolMapper.MappedStage;
import com.bestnuts.shaderinsert.effect.SymbolMapper.MappedVarying;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EffectInjectorTest {
	private static final String PACK_VERTEX = """
		#version 120
		#extension GL_ARB_shader_texture_lod : enable
		varying vec2 texCoord;
		attribute vec4 mc_Entity;
		void main() {
			texCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
			gl_Position = ftransform();
		}
		""";

	private static final String PACK_FRAGMENT = """
		#version 120
		varying vec2 texCoord;
		uniform sampler2D texture;
		uniform sampler2D normals;
		void main() {
			vec4 albedo = texture2D(texture, texCoord) * vec4(1.0);
			vec4 normal = texture2D(normals, texCoord);
			gl_FragData[0] = albedo + texture2DLod(texture, vec2(texCoord.x, max(texCoord.y, 0.0)), 0.0) * 0.0;
		}
		""";

	private static final List<MappedVarying> VARYINGS = List.of(new MappedVarying("si_part", "flat", "int", ""));

	@Test
	void vertexInputsAreReplacedAndEffectRunsBeforeShaderpackMain() throws Exception {
		MappedStage stage = new MappedStage(List.of("vec3 si_lift(vec3 si_p) { return si_p + 1.0; }"),
			List.of("vec3 si_pos = si_lift(gl_Vertex.xyz);", "si_part = 1;"),
			Map.of("Position", "si_pos", "UV0", "gl_MultiTexCoord0.xy * 0.5"), null,
			EnumSet.of(Hook.VS_INPUT, Hook.VS_VARYING), true);

		EffectInjector.Injected injected = EffectInjector.vertex(PACK_VERTEX, stage, VARYINGS, true);
		String out = injected.source();

		assertTrue(injected.notes().isEmpty(), injected.notes().toString());
		// 머리 선언은 #version과 #extension 뒤에 온다.
		assertTrue(out.startsWith("#version 120\n#extension GL_ARB_shader_texture_lod : enable\n// ShaderInsert\n"), out);
		assertTrue(out.contains("vec4 si_in_Vertex;"), out);
		assertTrue(out.contains("uniform sampler2D gtexture;"), out);
		assertTrue(out.contains("void si_packMain() {"), out);
		assertTrue(out.contains("texCoord = (gl_TextureMatrix[0] * si_in_MultiTexCoord0).xy;"), out);
		assertTrue(out.contains("gl_Position = (gl_ModelViewProjectionMatrix * si_in_Vertex);"), out);
		// 입력 선언 줄과 효과 코드의 바닐라 입력은 그대로다.
		assertTrue(out.contains("attribute vec4 mc_Entity;"), out);
		assertTrue(out.contains("""
			flat out int si_part;
			vec3 si_lift(vec3 si_p) { return si_p + 1.0; }
			void main() {
			    vec3 si_pos = si_lift(gl_Vertex.xyz);
			    si_part = 1;
			"""), out);
		assertTrue(out.contains("    si_in_MultiTexCoord0 = vec4(gl_MultiTexCoord0.xy * 0.5, 0.0, 1.0);\n"), out);
		assertTrue(out.contains("    si_in_Vertex = vec4(si_pos, 1.0);\n"), out);
		assertTrue(out.endsWith("    si_packMain();\n}\n"), out);
		assertFalse(out.contains("ftransform"), out);
	}

	@Test
	void coreInputDeclarationsAreKept() throws Exception {
		String pack = """
			#version 330 core
			in vec3 vaPosition;
			layout(location = 1) in vec2 vaUV0;
			out vec2 uv;
			void main() {
				uv = vaUV0;
				gl_Position = vec4(vaPosition, 1.0);
			}
			""";
		MappedStage stage = new MappedStage(List.of(), List.of("vec3 si_pos = gl_Vertex.xyz * 2.0;"),
			Map.of("Position", "si_pos"), null, EnumSet.of(Hook.VS_INPUT), false);

		String out = EffectInjector.vertex(pack, stage, List.of(), false).source();

		assertTrue(out.contains("in vec3 vaPosition;"), out);
		assertTrue(out.contains("gl_Position = vec4(si_in_Position, 1.0);"), out);
		assertTrue(out.contains("si_in_Position = si_pos;"), out);
		assertTrue(out.contains("uv = vaUV0;"), out);
	}

	@Test
	void fragmentUvReplacesOnlyAlbedoTextureCoordinates() throws Exception {
		MappedStage stage = new MappedStage(List.of(), List.of("if (si_part == 2) { discard; }", "vec2 si_uv = texCoord * 0.5;"),
			Map.of(), "si_uv", EnumSet.of(Hook.FS_DISCARD, Hook.FS_UV), false);
		EffectInjector.Samplers samplers = EffectInjector.Samplers.of(PACK_VERTEX, PACK_FRAGMENT);
		assertEquals("texture", samplers.fragment());
		assertFalse(samplers.declareFragment());

		EffectInjector.Injected injected = EffectInjector.fragment(PACK_FRAGMENT, stage, VARYINGS, samplers.fragment(),
			samplers.declareFragment());
		String out = injected.source();

		assertTrue(out.contains("vec4 albedo = texture2D(texture, si_out_uv) * vec4(1.0);"), out);
		assertTrue(out.contains("texture2DLod(texture, si_out_uv, 0.0)"), out);
		assertTrue(out.contains("vec4 normal = texture2D(normals, texCoord);"), out);
		assertTrue(out.contains("flat in int si_part;"), out);
		assertTrue(out.contains("""
			void main() {
			    if (si_part == 2) { discard; }
			    vec2 si_uv = texCoord * 0.5;
			    si_out_uv = si_uv;
			    si_packMain();
			}"""), out);
		assertEquals(List.of("FS_UV: replaced 2 texture read(s) of texture"), injected.notes());
	}

	@Test
	void shadowUniformsAreDeclaredOnlyWhenMissing() throws Exception {
		String pack = PACK_VERTEX.replace("varying vec2 texCoord;", "varying vec2 texCoord;\nuniform mat4 shadowModelView, shadowModelViewInverse;");
		MappedStage stage = new MappedStage(List.of(),
			List.of("vec3 si_pos = (shadowModelViewInverse * gl_Vertex).xyz;", "bool si_w = gbufferProjection[2][3] != 0.0;"),
			Map.of("Position", "(shadowModelView * vec4(si_pos, 1.0)).xyz"), null, EnumSet.of(Hook.VS_INPUT), false);

		String out = EffectInjector.vertex(pack, stage, List.of(), false).source();

		assertTrue(out.contains("uniform mat4 gbufferProjection;"), out);
		assertFalse(out.contains("uniform mat4 shadowModelView;"), out);
		assertFalse(out.contains("uniform mat4 shadowModelViewInverse;"), out);
		assertTrue(out.contains("si_in_Vertex = vec4((shadowModelView * vec4(si_pos, 1.0)).xyz, 1.0);"), out);
	}

	@Test
	void irisReservedNamesAreRejected() {
		MappedStage stage = new MappedStage(List.of(), List.of("vec4 si_p = iris_ProjMat[0];"), Map.of(), null,
			EnumSet.of(Hook.VS_VARYING), false);
		assertThrows(EffectInjector.InjectionException.class, () -> EffectInjector.vertex(PACK_VERTEX, stage, List.of(), false));
	}

	@Test
	void missingMainIsAnError() {
		MappedStage stage = new MappedStage(List.of(), List.of(), Map.of(), null, EnumSet.of(Hook.VS_VARYING), false);
		assertThrows(EffectInjector.InjectionException.class,
			() -> EffectInjector.vertex("#version 120\nvoid notMain() {}\n", stage, List.of(), false));
	}

	@Test
	void clipEpilogueRunsAfterShaderpackMainAndViewSizeIsDeclared() throws Exception {
		MappedStage stage = new MappedStage(List.of("vec4 si_clip;"),
			List.of("si_clip = vec4(1.0 / viewWidth, 0.0, 1.0, 1.0);"), Map.of(), null, EnumSet.of(Hook.VS_CLIP), false,
			List.of("gl_Position = si_clip;"));

		String out = EffectInjector.vertex(PACK_VERTEX, stage, List.of(), false).source();

		assertTrue(out.contains("uniform float viewWidth;"), out);
		assertFalse(out.contains("uniform float viewHeight;"), out);
		assertTrue(out.endsWith("""
			void main() {
			    si_clip = vec4(1.0 / viewWidth, 0.0, 1.0, 1.0);

			    si_packMain();
			    gl_Position = si_clip;
			}
			"""), out);
	}

	@Test
	void vertexColorInputIsReplacedInTheShaderpack() throws Exception {
		String pack = """
			#version 120
			varying vec4 tint;
			void main() {
				tint = gl_Color;
				gl_Position = ftransform();
			}
			""";
		MappedStage stage = new MappedStage(List.of(), List.of("vec4 si_tint = gl_Color * 0.5;"), Map.of("Color", "si_tint"),
			null, EnumSet.of(Hook.VS_INPUT), false);

		String out = EffectInjector.vertex(pack, stage, List.of(), false).source();

		assertTrue(out.contains("vec4 si_in_Color;"), out);
		assertTrue(out.contains("tint = si_in_Color;"), out);
		// 효과 코드는 원래 정점 색을 읽는다.
		assertTrue(out.contains("    vec4 si_tint = gl_Color * 0.5;\n    si_in_Color = si_tint;\n"), out);
	}

	@Test
	void albedoEffectWrapsTheShaderpackTextureReads() throws Exception {
		MappedStage stage = new MappedStage(
			List.of("vec4 si_shaderinsertAlbedo(vec4 si_shaderinsertAlbedoInput) { return vec4(fract(frameTimeCounter / 1200.0)); }"),
			List.of(), Map.of(), null, EnumSet.of(Hook.FS_ALBEDO), false);

		EffectInjector.Injected injected = EffectInjector.fragment(PACK_FRAGMENT, stage, List.of(), "texture", false);
		String out = injected.source();

		assertEquals(List.of("FS_ALBEDO: wrapped 2 texture read(s) of texture"), injected.notes());
		assertTrue(out.contains("vec4 si_shaderinsertAlbedo(vec4 color);\n"), out);
		assertTrue(out.contains("uniform float frameTimeCounter;"), out);
		assertTrue(out.contains("vec4 albedo = si_shaderinsertAlbedo(texture2D(texture, texCoord)) * vec4(1.0);"), out);
		assertTrue(out.contains("si_shaderinsertAlbedo(texture2DLod(texture, vec2(texCoord.x, max(texCoord.y, 0.0)), 0.0))"), out);
		// 다른 텍스처와 효과 함수 안의 읽기는 감싸지 않는다.
		assertTrue(out.contains("vec4 normal = texture2D(normals, texCoord);"), out);
	}
}
