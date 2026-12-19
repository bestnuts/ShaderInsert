package com.bestnuts.shaderinsert.effect;

import com.bestnuts.shaderinsert.inject.EffectInjector;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 서버 팩 text 셰이더(글자 효과의 쿼드 확장, 대체 글자 숨김)와 같은 구조를 줄인 입력으로 통째 덮어쓰기를 확인한다.
 */
class WholeOverrideTest {
	private static final String FOG = """
		layout(std140) uniform Fog { vec4 FogColor; float FogEnvironmentalStart; float FogEnvironmentalEnd; };
		vec4 apply_fog(vec4 inColor, float distance, float start, float end, vec4 fogColor) {
		    return vec4(mix(inColor.rgb, fogColor.rgb, clamp((distance - start) / (end - start), 0.0, 1.0) * fogColor.a), inColor.a);
		}
		""";

	private static final String VANILLA_VERTEX = """
		#version 330
		layout(std140) uniform Projection { mat4 ProjMat; };
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		vec4 sample_lightmap(sampler2D lightMap, ivec2 uv) { return texelFetch(lightMap, uv / 16, 0); }
		layout(location = 0) in vec3 Position;
		layout(location = 1) in vec4 Color;
		layout(location = 2) in vec2 UV0;
		layout(location = 3) in ivec2 UV2;
		uniform sampler2D Sampler2;
		layout(location = 0) out float vertexDistance;
		layout(location = 2) out vec4 vertexColor;
		layout(location = 3) out vec2 texCoord0;
		void main() {
		    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
		    vertexDistance = length(Position);
		    vertexColor = Color * sample_lightmap(Sampler2, UV2);
		    texCoord0 = UV0;
		}
		""";

	private static final String VANILLA_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		""" + FOG + """
		layout(location = 0) in float vertexDistance;
		layout(location = 2) in vec4 vertexColor;
		layout(location = 3) in vec2 texCoord0;
		layout(location = 0) out vec4 fragColor;
		void main() {
		    vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
		    if (color.a < 0.1) {
		        discard;
		    }
		    fragColor = apply_fog(color, vertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogColor);
		}
		""";

	/** 표식 색이면 쿼드를 넓히고 돌아가며, 대체 글자 색이면 숨기고 돌아간다. GUI 전용 계산은 정사영 검사와 AND로 묶였다 */
	private static final String PACK_VERTEX = """
		#version 330
		layout(std140) uniform Projection { mat4 ProjMat; };
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		vec4 sample_lightmap(sampler2D lightMap, ivec2 uv) { return texelFetch(lightMap, uv / 16, 0); }
		layout(location = 0) in vec3 Position;
		layout(location = 1) in vec4 Color;
		layout(location = 2) in vec2 UV0;
		layout(location = 3) in ivec2 UV2;
		uniform sampler2D Sampler0;
		uniform sampler2D Sampler2;
		layout(location = 0) out float vertexDistance;
		layout(location = 2) out vec4 vertexColor;
		layout(location = 3) out vec2 texCoord0;
		layout(location = 4) out vec4 lightColor;
		layout(location = 5) flat out float effect;
		layout(location = 6) out vec2 corner;
		bool marker(vec4 c) { return c.r > 0.94 && c.g > 0.94; }
		bool fallback(vec4 c) { return c.r < 0.25 && c.b > 0.24; }
		bool guiOnly(vec3 p) { return p.x > 1000.0; }
		int glyphCorner(sampler2D atlas, vec2 uv) { return textureSize(atlas, 0).x == 256 ? int(uv.x * 4.0) & 3 : 0; }
		void main() {
		    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
		    vertexDistance = length(Position);
		    lightColor = sample_lightmap(Sampler2, UV2);
		    vertexColor = Color * lightColor;
		    texCoord0 = UV0;
		    effect = 0.0;
		    corner = vec2(0.0);
		    bool live = ProjMat[2][3] == 0.0 && guiOnly(Position);
		    if (marker(Color) && !live) {
		        int c = glyphCorner(Sampler0, UV0);
		        corner = vec2(float(c & 1), float(c >> 1));
		        gl_Position.xy += (corner * 2.0 - 1.0) * 0.2;
		        effect = 1.0;
		        return;
		    }
		    if (fallback(Color)) {
		        gl_Position = vec4(0.0);
		        return;
		    }
		}
		""";

	private static final String PACK_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(std140) uniform Globals { float GameTime; };
		""" + FOG + """
		layout(location = 0) in float vertexDistance;
		layout(location = 2) in vec4 vertexColor;
		layout(location = 3) in vec2 texCoord0;
		layout(location = 4) in vec4 lightColor;
		layout(location = 5) flat in float effect;
		layout(location = 6) in vec2 corner;
		layout(location = 0) out vec4 fragColor;
		vec4 textFog(vec4 color) {
		    return apply_fog(color, vertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogColor);
		}
		void shadeText() {
		    vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
		    if (effect > 0.5) {
		        color = texture(Sampler0, texCoord0 + corner / 256.0) * vec4(fract(GameTime * 1200.0), 1.0, 1.0, 1.0) * lightColor;
		    }
		    if (color.a < 0.1) {
		        discard;
		    }
		    fragColor = textFog(color);
		}
		void main() {
		    shadeText();
		}
		""";

	private static ProgramEffects extract() throws Exception {
		return EffectExtractor.extract(VANILLA_VERTEX, PACK_VERTEX, VANILLA_FRAGMENT, PACK_FRAGMENT);
	}

	@Test
	void earlyReturningVertexMovesBothMainsAsFunctions() throws Exception {
		ProgramEffects effects = extract();
		assertTrue(effects.vertex().hooks().containsAll(List.of(Hook.VS_OVERRIDE, Hook.VS_CLIP, Hook.VS_INPUT)), effects.toString());
		assertEquals(java.util.Set.of(Hook.FS_OVERRIDE), effects.fragment().hooks());
		assertNotNull(effects.withoutClip(), "shadow and unmappable cases fall back to the ordinary analysis");
		assertFalse(effects.withoutClip().hooks().contains(Hook.VS_OVERRIDE));

		String vertex = String.join("\n", effects.vertex().globals());
		assertTrue(vertex.contains("void shaderinsertVertexMain()"), vertex);
		assertTrue(vertex.contains("{ shaderinsertOverride = 1.0; return; }"), vertex);
		assertEquals("ProjMat * ModelViewMat * vec4(Position, 1.0f)", effects.vertex().clipDefault());
		assertEquals("(shaderinsertOverride > 0.5 ? vec4(1.0) : Color)", effects.vertex().inputReplacements().get("Color"));
	}

	@Test
	void lightmapFogAndGuiOnlyCodeAreLeftToTheShaderpack() throws Exception {
		ProgramEffects effects = extract();
		String vertex = String.join("\n", effects.vertex().globals());
		assertTrue(vertex.contains("lightColor = vec4(1.0);"), vertex);
		assertFalse(effects.vertex().externals().contains("Sampler2"), effects.vertex().externals().toString());
		assertFalse(effects.vertex().externals().contains("UV2"));
		assertTrue(vertex.contains("bool live = (false);"), vertex);
		assertFalse(vertex.contains("guiOnly"), "GUI-only helper is not moved: " + vertex);

		String fragment = String.join("\n", effects.fragment().globals());
		assertTrue(fragment.contains("return (color);"), fragment);
		assertFalse(fragment.contains("vec4 apply_fog("), fragment);
		assertFalse(effects.fragment().externals().contains("FogColor"), effects.fragment().externals().toString());
		List<String> varyings = effects.varyings().stream().map(Varying::vertexName).toList();
		assertFalse(varyings.contains("vertexDistance"), varyings.toString());
		assertTrue(varyings.containsAll(List.of("effect", "corner", "lightColor", "vertexColor", "texCoord0", "shaderinsertOverride")),
			varyings.toString());
	}

	@Test
	void overrideIsInjectedAroundTheShaderpackAlbedoRead() throws Exception {
		SymbolMapper.Mapped mapped = SymbolMapper.map(extract(), "gtexture", "texture", false, true);
		assertTrue(mapped.ok(), mapped.unsupported().toString());

		String packVertex = """
			#version 120
			varying vec2 texCoord;
			varying vec4 color;
			void main() {
			    texCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
			    color = gl_Color;
			    gl_Position = ftransform();
			}
			""";
		String vertex = EffectInjector.vertex(packVertex, mapped.vertex(), mapped.varyings(), true).source();
		assertTrue(vertex.contains("flat out float si_shaderinsertOverride;"), vertex);
		assertTrue(vertex.contains("si_in_Color = (si_shaderinsertOverride > 0.5 ? vec4(1.0) : gl_Color);"), vertex);
		assertTrue(vertex.contains("si_shaderinsertVertexMain();"), vertex);
		assertTrue(vertex.indexOf("si_shaderinsertVertexMain();") < vertex.indexOf("si_packMain();"), vertex);
		assertTrue(vertex.contains("gl_Position = si_clipToPack(si_clip);"), vertex);

		String packFragment = """
			#version 120
			uniform sampler2D texture;
			varying vec2 texCoord;
			varying vec4 color;
			void main() {
			    vec4 albedo = texture2D(texture, texCoord) * color;
			    gl_FragData[0] = albedo;
			}
			""";
		String fragment = EffectInjector.fragment(packFragment, mapped.fragment(), mapped.varyings(), "texture", false).source();
		assertTrue(fragment.contains("si_shaderinsertOverrideAlbedo(texture2D(texture, texCoord)) * color"), fragment);
		assertTrue(fragment.contains("flat in float si_shaderinsertOverride;"), fragment);
		assertTrue(fragment.contains("si_shaderinsertFragmentDone = false;"), fragment);
		assertTrue(fragment.contains("void si_shaderinsertFragmentMain()"), fragment);
	}

	@Test
	void shaderpackWithoutAlbedoReadGetsNoVariant() throws Exception {
		SymbolMapper.Mapped mapped = SymbolMapper.map(extract(), "gtexture", "gtexture", false, true);
		String packFragment = """
			#version 120
			varying vec4 color;
			void main() {
			    gl_FragData[0] = color;
			}
			""";
		org.junit.jupiter.api.Assertions.assertThrows(EffectInjector.InjectionException.class,
			() -> EffectInjector.fragment(packFragment, mapped.fragment(), mapped.varyings(), "gtexture", true));
	}
}
