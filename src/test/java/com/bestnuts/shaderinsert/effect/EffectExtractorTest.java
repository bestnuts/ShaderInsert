package com.bestnuts.shaderinsert.effect;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 실제 서버 팩 entity 셰이더와 같은 구조를 줄인 입력으로 분류 규칙을 확인한다(docs/design-b.md 3.2.1).
 */
class EffectExtractorTest {
	private static final String VANILLA_VERTEX = """
		#version 330
		layout(std140) uniform Projection { mat4 ProjMat; };
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in vec3 Position;
		layout(location = 1) in vec2 UV0;
		layout(location = 0) out float vertexDistance;
		layout(location = 1) out vec2 texCoord0;
		float fog_distance(vec3 pos) { return length(pos); }
		void main() {
		    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
		    vertexDistance = fog_distance(Position);
		    texCoord0 = UV0;
		}
		""";

	private static final String VANILLA_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in float vertexDistance;
		layout(location = 1) in vec2 texCoord0;
		layout(location = 0) out vec4 fragColor;
		void main() {
		    vec4 color = texture(Sampler0, texCoord0);
		    if (color.a < 0.1) {
		        discard;
		    }
		    fragColor = color * ColorModulator;
		}
		""";

	/** 정점을 디코드해서 옮기고, 팔다리 번호를 넘기고, GUI 분기와 쓰이지 않는 varying을 가진 버텍스. */
	private static final String PACK_VERTEX = """
		#version 330
		layout(std140) uniform Projection { mat4 ProjMat; };
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in vec3 Position;
		layout(location = 1) in vec2 UV0;
		uniform sampler2D Sampler0;
		layout(location = 0) out float vertexDistance;
		layout(location = 1) out vec2 texCoord0;
		layout(location = 2) flat out int part;
		layout(location = 3) out vec3 marker;
		const float LIFT = 1024.0;
		float fog_distance(vec3 pos) { return length(pos); }
		vec3 decode(vec3 p, out int index) {
		    index = int(p.y / LIFT);
		    return p - vec3(0.0, LIFT * float(index), 0.0);
		}
		void main() {
		    int index;
		    vec3 pos = decode(Position, index);
		    if (ProjMat[2][3] == 0.0 && pos.z < -2.0) {
		        pos = vec3(0.0);
		    }
		    part = textureSize(Sampler0, 0).x == 64 ? index : 0;
		    marker = vec3(1.0);
		    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0f);
		    vertexDistance = fog_distance(pos);
		    texCoord0 = UV0;
		}
		""";

	/** 숨김 discard, 팔다리 UV 재배치, 색을 덮어쓰고 return하는 분기를 가진 프래그먼트. varying 이름이 버텍스와 다르다. */
	private static final String PACK_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in float vertexDistance;
		layout(location = 1) in vec2 texCoord0;
		layout(location = 2) flat in int limb;
		layout(location = 0) out vec4 fragColor;
		const float LIMB_COLUMNS = 8.0;
		vec2 remap(vec2 uv, int l) { return uv * 0.5 + vec2(float(l) / LIMB_COLUMNS, 0.0); }
		vec3 unused_helper(vec3 c) { return c.bgr; }
		void main() {
		    if (limb < 0) {
		        discard;
		    }
		    if (vertexDistance > 1000.0) {
		        fragColor = vec4(1.0, 0.0, 1.0, 1.0);
		        return;
		    }
		    vec2 uv = texCoord0;
		    if (limb > 0) {
		        uv = remap(uv, limb);
		    }
		    vec4 color = texture(Sampler0, uv);
		    if (color.a < 0.1) {
		        discard;
		    }
		    fragColor = color * ColorModulator;
		}
		""";

	@Test
	void classifiesEntityStyleEffects() throws Exception {
		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, PACK_VERTEX, VANILLA_FRAGMENT, PACK_FRAGMENT);

		assertEquals(Set.of(Hook.VS_INPUT, Hook.VS_VARYING, Hook.FS_UV, Hook.FS_DISCARD), effects.hooks());

		StageEffects vertex = effects.vertex();
		assertEquals(Map.of("Position", "pos"), vertex.inputReplacements());
		assertEquals(List.of(
			"int index;",
			"vec3 pos = decode(Position, index);",
			"part = textureSize(Sampler0, 0).x == 64 ? index : 0;",
			"texCoord0 = UV0;"), vertex.prologue());
		assertEquals(Set.of("Position", "UV0", "Sampler0"), vertex.externals());
		assertEquals(2, vertex.globals().size());
		assertTrue(vertex.globals().get(0).startsWith("const float LIFT"));
		assertTrue(vertex.globals().get(1).startsWith("vec3 decode("));

		StageEffects fragment = effects.fragment();
		assertEquals("uv", fragment.uvReplacement());
		assertEquals(List.of(
			"if (limb < 0) { discard; }",
			"vec2 uv = texCoord0;",
			"if (limb > 0) { uv = remap(uv, limb); }"), fragment.prologue());
		assertEquals(Set.of(), fragment.externals());
		assertEquals(2, fragment.globals().size(), fragment.globals().toString());

		// 프래그먼트의 limb는 location 2로 버텍스의 part와 짝지어진다. 바닐라 texCoord0도 효과 코드가 읽으므로 함께 넘긴다.
		assertEquals(List.of(
			new Varying("part", "limb", "flat", "int", "", true),
			new Varying("texCoord0", "texCoord0", "", "vec2", "", false)), effects.varyings());

		assertEquals(1, effects.unclassified().size(), effects.unclassified().toString());
		assertTrue(effects.unclassified().get(0).startsWith("fragment: early return"));
		assertTrue(effects.dropped().stream().anyMatch(d -> d.contains("unused varying write: marker")), effects.dropped().toString());
		assertTrue(effects.dropped().stream().anyMatch(d -> d.contains("GUI-only branch")), effects.dropped().toString());
	}

	@Test
	void orthographicHelperFunctionsAndTernariesAreGuiOnly() throws Exception {
		String vertex = VANILLA_VERTEX
			.replace("void main() {", """
				bool guiOrtho(mat4 m) { return m[2][3] == 0.0; }
				void main() {
				    vec3 pos = guiOrtho(ProjMat) ? vec3(0.0) : Position;
				    if (guiOrtho(ProjMat) && pos.z < 0.0) {
				        pos.z = 1.0;
				    }""")
			.replace("vec4(Position, 1.0)", "vec4(pos, 1.0)")
			.replace("fog_distance(Position)", "fog_distance(pos)");

		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, vertex, VANILLA_FRAGMENT, VANILLA_FRAGMENT);

		assertEquals(Map.of("Position", "pos"), effects.vertex().inputReplacements());
		assertEquals(List.of("vec3 pos = (Position);"), effects.vertex().prologue());
		assertTrue(effects.vertex().globals().isEmpty(), effects.vertex().globals().toString());
		assertTrue(effects.unclassified().isEmpty(), effects.unclassified().toString());
		assertTrue(effects.dropped().stream().anyMatch(d -> d.contains("GUI-only branch")), effects.dropped().toString());
	}

	@Test
	void constantVaryingsFoldAwayGuiOnlyFragmentCode() throws Exception {
		// GUI에서만 켜지는 표시 값이 월드에서는 늘 0이 되어, 그 값을 읽는 discard와 가드 함수 호출이 사라져야 한다.
		String vertex = VANILLA_VERTEX
			.replace("layout(location = 1) out vec2 texCoord0;", """
				layout(location = 1) out vec2 texCoord0;
				layout(location = 2) flat out float flag;
				layout(location = 3) flat out float copy;""")
			.replace("    texCoord0 = UV0;", """
				    texCoord0 = UV0;
				    flag = ProjMat[2][3] == 0.0 ? 1.0 : 0.0;
				    copy = flag;""");
		String fragment = VANILLA_FRAGMENT
			.replace("layout(location = 0) out vec4 fragColor;", """
				layout(location = 2) flat in float flag;
				layout(location = 3) flat in float marker;
				layout(location = 0) out vec4 fragColor;
				bool hidden(float mark, vec2 uv) {
				    if (mark < 0.5) {
				        return false;
				    }
				    return uv.x > 0.5;
				}""")
			.replace("void main() {", """
				void main() {
				    if (flag > 0.5) {
				        discard;
				    }
				    if (hidden(marker, texCoord0)) {
				        discard;
				    }""");

		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, vertex, VANILLA_FRAGMENT, fragment);

		assertTrue(effects.isEmpty(), effects.hooks().toString());
		assertTrue(effects.varyings().isEmpty(), effects.varyings().toString());
		assertTrue(effects.unclassified().isEmpty(), effects.unclassified().toString());
		assertTrue(effects.dropped().contains("fragment: constant varying flag = (0.0f)"), effects.dropped().toString());
		assertTrue(effects.dropped().contains("fragment: constant varying marker = (0.0f)"), effects.dropped().toString());
		assertEquals(2, effects.dropped().stream().filter(d -> d.contains("constant-false branch")).count(),
			effects.dropped().toString());
	}

	@Test
	void identicalShadersHaveNoEffects() throws Exception {
		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, VANILLA_VERTEX, VANILLA_FRAGMENT, VANILLA_FRAGMENT);

		assertTrue(effects.isEmpty());
		assertTrue(effects.unclassified().isEmpty(), effects.unclassified().toString());
		assertTrue(effects.dropped().isEmpty(), effects.dropped().toString());
	}

	@Test
	void literalSpellingAndFormattingAreNotEffects() throws Exception {
		String vertex = VANILLA_VERTEX.replace("vec4(Position, 1.0)", "vec4( Position , 1.0f )");
		String fragment = VANILLA_FRAGMENT.replace("color.a < 0.1", "color.a < 1e-1");

		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, vertex, VANILLA_FRAGMENT, fragment);

		assertTrue(effects.isEmpty());
		assertTrue(effects.unclassified().isEmpty(), effects.unclassified().toString());
	}

	@Test
	void colorChangesAfterSamplingAreLeftUnclassified() throws Exception {
		String fragment = VANILLA_FRAGMENT.replace("    if (color.a < 0.1) {",
			"    color.rgb *= vec3(1.0, 0.5, 0.5);\n    if (color.a < 0.1) {");

		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, VANILLA_VERTEX, VANILLA_FRAGMENT, fragment);

		assertTrue(effects.isEmpty());
		assertNull(effects.fragment().uvReplacement());
		assertEquals(1, effects.unclassified().size(), effects.unclassified().toString());
		assertTrue(effects.unclassified().get(0).contains("color.rgb *= vec3"));
	}

	@Test
	void parseErrorsAreReported() {
		EffectExtractor.ExtractionException error = org.junit.jupiter.api.Assertions.assertThrows(
			EffectExtractor.ExtractionException.class,
			() -> EffectExtractor.extract(VANILLA_VERTEX, "void main() { int = ; }", VANILLA_FRAGMENT, VANILLA_FRAGMENT));
		assertTrue(error.getMessage().startsWith("pack vertex"), error.getMessage());
		assertFalse(error.getMessage().isEmpty());
	}

	private static final String GUI_VANILLA_VERTEX = """
		#version 330
		layout(std140) uniform Projection { mat4 ProjMat; };
		layout(location = 0) in vec3 Position;
		layout(location = 1) in vec2 UV0;
		layout(location = 0) out vec2 texCoord0;
		void main() {
		    gl_Position = ProjMat * vec4(Position, 1.0);
		    texCoord0 = UV0;
		}
		""";

	private static final String GUI_VANILLA_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(location = 0) in vec2 texCoord0;
		layout(location = 0) out vec4 fragColor;
		void main() {
		    vec4 color = texture(Sampler0, texCoord0);
		    if (color.a == 0.0) {
		        discard;
		    }
		    fragColor = color;
		}
		""";

	/** 서버 팩 end_sky처럼 전역 함수가 버텍스에서 넘긴 varying(guiPosition)을 읽어 버린다. */
	private static final String GUI_PACK_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(location = 0) in vec2 texCoord0;
		layout(location = 1) in vec2 guiPosition;
		layout(location = 0) out vec4 fragColor;
		bool isExitButton(vec4 texel) {
		    return texel.a > 0.9 && guiPosition.x > 0.5;
		}
		void main() {
		    vec4 texel = texture(Sampler0, texCoord0);
		    if (texel.a == 0.0 || isExitButton(texel)) {
		        discard;
		    }
		    fragColor = texel;
		}
		""";

	@Test
	void varyingsReadInsideCalledGlobalFunctionsAreKept() throws Exception {
		String packVertex = """
			#version 330
			layout(std140) uniform Projection { mat4 ProjMat; };
			layout(location = 0) in vec3 Position;
			layout(location = 1) in vec2 UV0;
			layout(location = 0) out vec2 texCoord0;
			layout(location = 1) out vec2 guiPosition;
			void main() {
			    gl_Position = ProjMat * vec4(Position, 1.0);
			    texCoord0 = UV0;
			    guiPosition = Position.xy;
			}
			""";

		ProgramEffects effects = EffectExtractor.extract(GUI_VANILLA_VERTEX, packVertex, GUI_VANILLA_FRAGMENT, GUI_PACK_FRAGMENT);

		assertTrue(effects.fragment().hooks().contains(Hook.FS_DISCARD), effects.toString());
		assertTrue(effects.varyings().stream().anyMatch(v -> v.vertexName().equals("guiPosition")), effects.varyings().toString());
		assertTrue(effects.vertex().prologue().contains("guiPosition = Position.xy;"), effects.vertex().prologue().toString());
	}

	@Test
	void fragmentEffectNeedingAVaryingTheVertexEffectCannotWriteIsLeftOut() throws Exception {
		// guiPosition은 GUI에서만 돌아오는 분기 안에서 써서 효과 코드로 가져갈 수 없다.
		String packVertex = """
			#version 330
			layout(std140) uniform Projection { mat4 ProjMat; };
			layout(location = 0) in vec3 Position;
			layout(location = 1) in vec2 UV0;
			layout(location = 0) out vec2 texCoord0;
			layout(location = 1) out vec2 guiPosition;
			void main() {
			    gl_Position = ProjMat * vec4(Position, 1.0);
			    texCoord0 = UV0;
			    if (ProjMat[3][3] == 1.0) {
			        guiPosition = Position.xy;
			        return;
			    }
			}
			""";

		ProgramEffects whole = EffectExtractor.extract(GUI_VANILLA_VERTEX, packVertex, GUI_VANILLA_FRAGMENT, GUI_PACK_FRAGMENT);
		// 일찍 돌아가는 버텍스라 프로그램 전체를 덮어쓰기로 옮긴다. 그림자와 매핑 실패 때 쓰는 보통 분석은 그대로다.
		assertTrue(whole.hooks().contains(Hook.FS_OVERRIDE), whole.toString());
		ProgramEffects effects = whole.withoutClip();

		assertTrue(effects.fragment().isEmpty(), effects.fragment().toString());
		assertTrue(effects.varyings().isEmpty(), effects.varyings().toString());
		assertTrue(effects.unclassified().stream().anyMatch(n -> n.startsWith("fragment: needs varying guiPosition")),
			effects.unclassified().toString());
		assertEquals(1, effects.unclassified().stream().filter(n -> n.startsWith("vertex: early return")).count(),
			effects.unclassified().toString());
	}

	@Test
	void packThatComputesItsOwnClipPositionIsAClipEffect() throws Exception {
		String pack = VANILLA_VERTEX
			.replace("layout(location = 1) out vec2 texCoord0;", """
				layout(location = 1) out vec2 texCoord0;
				layout(std140) uniform Globals { vec2 ScreenSize; };
				bool make_marker(inout vec4 clip) {
				    if (texCoord0.x < 0.5) {
				        return false;
				    }
				    texCoord0 += vec2(0.25, 0.0);
				    clip = vec4(clip.xy / clip.w * (ScreenSize.y / ScreenSize.x), 1.0, 1.0);
				    return true;
				}""")
			.replace("    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);\n", "")
			.replace("    texCoord0 = UV0;\n", """
				    texCoord0 = UV0;
				    vec4 clipPosition = ProjMat * ModelViewMat * vec4(Position, 1.0f);
				    make_marker(clipPosition);
				    gl_Position = clipPosition;
				""");

		ProgramEffects effects = EffectExtractor.extract(VANILLA_VERTEX, pack, VANILLA_FRAGMENT, VANILLA_FRAGMENT);

		StageEffects vertex = effects.vertex();
		assertEquals(Set.of(Hook.VS_CLIP, Hook.VS_VARYING, Hook.VS_INPUT), vertex.hooks());
		assertEquals("ProjMat * ModelViewMat * vec4(Position, 1.0f)", vertex.clipDefault());
		assertEquals(List.of("texCoord0 = UV0;", "vec4 clipPosition = ProjMat * ModelViewMat * vec4(Position, 1.0f);",
			"make_marker(clipPosition);", "gl_Position = clipPosition;"), vertex.prologue());
		// 클립 계산이 옮긴 텍스처 좌표를 셰이더팩도 읽게 한다.
		assertEquals(Map.of("UV0", "texCoord0"), vertex.inputReplacements());
		assertEquals(List.of("texCoord0"), effects.varyings().stream().map(Varying::vertexName).toList());
		assertTrue(vertex.externals().contains("ScreenSize"), vertex.externals().toString());

		// 그림자 패스용: 클립 계산이 없으면 바닐라와 같으므로 효과가 없다.
		assertTrue(effects.withoutClip() != null && effects.withoutClip().isEmpty(), String.valueOf(effects.withoutClip()));
	}

	@Test
	void vanillaClipSymbolsTheResourcePackDoesNotDeclareAreStillExternals() throws Exception {
		String pack = """
			#version 330
			layout(std140) uniform Globals { vec2 ScreenSize; };
			layout(location = 0) in vec3 Position;
			void main() {
			    vec2 ring = dot(Position.xz, Position.xz) > 0.0 ? normalize(Position.xz) * ScreenSize.y / ScreenSize.x : vec2(0.0);
			    gl_Position = vec4(ring, 0.5, 1.0);
			}
			""";
		String vanilla = """
			#version 330
			layout(std140) uniform Projection { mat4 ProjMat; };
			layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
			layout(location = 0) in vec3 Position;
			void main() {
			    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
			}
			""";
		String fragment = """
			#version 330
			layout(location = 0) out vec4 fragColor;
			void main() {
			    fragColor = vec4(1.0);
			}
			""";

		StageEffects vertex = EffectExtractor.extract(vanilla, pack, fragment, fragment).vertex();

		assertTrue(vertex.hooks().contains(Hook.VS_CLIP), vertex.hooks().toString());
		assertEquals(Set.of("Position", "ScreenSize", "ProjMat", "ModelViewMat"), vertex.externals());
	}

	@Test
	void screenFixedClipPositionThatReadsNoUniformIsDropped() throws Exception {
		// 서버 팩 sky.vsh: 하늘 원판을 화면 고정 도형으로 펴고 sky.fsh가 픽셀마다 오로라를 그린다.
		String pack = """
			#version 330
			layout(location = 0) in vec3 Position;
			void main() {
			    vec2 ring = dot(Position.xz, Position.xz) > 0.0 ? normalize(Position.xz) * 4.0 : vec2(0.0);
			    gl_Position = vec4(ring, 0.5, 1.0);
			}
			""";
		String vanilla = """
			#version 330
			layout(std140) uniform Projection { mat4 ProjMat; };
			layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
			layout(location = 0) in vec3 Position;
			void main() {
			    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
			}
			""";
		String fragment = """
			#version 330
			layout(location = 0) out vec4 fragColor;
			void main() {
			    fragColor = vec4(1.0);
			}
			""";

		ProgramEffects effects = EffectExtractor.extract(vanilla, pack, fragment, fragment);

		assertTrue(effects.isEmpty(), effects.toString());
		assertTrue(effects.dropped().stream().anyMatch(note -> note.contains("screen-fixed clip position")),
			effects.dropped().toString());
	}

	private static final String TINT_VANILLA_VERTEX = """
		#version 330
		layout(std140) uniform Projection { mat4 ProjMat; };
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in vec3 Position;
		layout(location = 1) in vec4 Color;
		layout(location = 2) in vec2 UV0;
		layout(location = 0) out vec4 vertexColor;
		layout(location = 1) out vec2 texCoord0;
		void main() {
		    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
		    vertexColor = Color;
		    texCoord0 = UV0;
		}
		""";

	private static final String TINT_VANILLA_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in vec4 vertexColor;
		layout(location = 1) in vec2 texCoord0;
		layout(location = 0) out vec4 fragColor;
		void main() {
		    vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
		    fragColor = color;
		}
		""";

	/** 서버 팩 item처럼 정점 색 표식을 팔레트 색으로 바꾸고 텍스처를 곱하는 함수. 지역 변수가 varying 이름을 가린다. */
	private static final String TINT_PACK_FRAGMENT = """
		#version 330
		uniform sampler2D Sampler0;
		layout(std140) uniform DynamicTransforms { mat4 ModelViewMat; vec4 ColorModulator; };
		layout(location = 0) in vec4 color;
		layout(location = 1) in vec2 uv;
		layout(location = 0) out vec4 fragColor;
		struct Data { vec4 color; vec2 uv; };
		vec4 tinted() {
		    vec4 texColor = texture(Sampler0, uv);
		    Data data;
		    data.uv = uv;
		    data.color = color;
		    vec4 color = data.color;
		    ivec3 rgb = ivec3(floor(data.color.rgb * 255.0 + 0.5));
		    if (rgb.b == 0 && rgb.r >= 250) {
		        switch (rgb.r) {
		            case 250: color.rgb = vec3(179.0, 68.0, 108.0); break;
		        }
		        color.rgb /= 255.0;
		    }
		    color *= texColor * ColorModulator;
		    if (texColor.a < 0.1) {
		        discard;
		    }
		    return color;
		}
		void main() {
		    vec4 color = tinted();
		    fragColor = color;
		}
		""";

	private static final String TINT_PACK_VERTEX = TINT_VANILLA_VERTEX
		.replace("out vec4 vertexColor;", "out vec4 color;")
		.replace("out vec2 texCoord0;", "out vec2 uv;")
		.replace("vertexColor = Color;", "color = Color;")
		.replace("texCoord0 = UV0;", "uv = UV0;");

	@Test
	void vertexColorPaletteInAFragmentHelperMovesToTheVertexColorInput() throws Exception {
		ProgramEffects effects = EffectExtractor.extract(TINT_VANILLA_VERTEX, TINT_PACK_VERTEX, TINT_VANILLA_FRAGMENT,
			TINT_PACK_FRAGMENT);

		StageEffects vertex = effects.vertex();
		assertTrue(vertex.hooks().contains(Hook.VS_INPUT), vertex.hooks().toString());
		assertEquals("shaderinsertTint", vertex.inputReplacements().get("Color"));
		assertEquals("vec4 shaderinsertTint;", vertex.prologue().get(0));
		String block = vertex.prologue().get(1);
		// 가리기 전의 varying은 정점 입력으로, 가린 지역 변수는 다른 이름으로 바뀐다. 텍스처 이후 계산과 uv 복사는 옮기지 않는다.
		assertTrue(block.contains("data.color = Color;"), block);
		assertTrue(block.contains("vec4 shaderinsertTint_color = data.color;"), block);
		assertTrue(block.contains("case 250: shaderinsertTint_color.rgb = vec3(179.0f, 68.0f, 108.0f);"), block);
		assertTrue(block.endsWith("shaderinsertTint = shaderinsertTint_color; }"), block);
		assertFalse(block.contains("texColor") || block.contains("data.uv"), block);
		assertFalse(effects.fragment().hooks().contains(Hook.FS_ALBEDO), effects.fragment().hooks().toString());
		assertTrue(vertex.globals().stream().anyMatch(global -> global.startsWith("struct Data")), vertex.globals().toString());
	}

	@Test
	void tintThatReadsFragmentOnlyValuesStaysInTheFragment() throws Exception {
		String fragment = TINT_PACK_FRAGMENT.replace("if (rgb.b == 0 && rgb.r >= 250) {",
			"if (rgb.b == 0 && gl_FragCoord.x > 0.5) {");

		ProgramEffects effects = EffectExtractor.extract(TINT_VANILLA_VERTEX, TINT_PACK_VERTEX, TINT_VANILLA_FRAGMENT, fragment);

		assertFalse(effects.vertex().inputReplacements().containsKey("Color"), effects.vertex().toString());
	}

	@Test
	void colorEffectsAfterTheTextureMultiplyMoveToAnAlbedoFunction() throws Exception {
		// 서버 팩 item: 텍스처를 곱한 뒤 시간과 화면 좌표로 색을 바꾸고, 바닐라 조명 varying을 곱한다.
		String vertex = TINT_PACK_VERTEX
			.replace("out vec2 uv;", "out vec2 uv;\nlayout(location = 2) out vec4 lightColor;\nuniform sampler2D Sampler2;\nlayout(location = 3) in ivec2 UV2;")
			.replace("uv = UV0;", "uv = UV0;\n    lightColor = texelFetch(Sampler2, UV2 / 16, 0);");
		String fragment = TINT_PACK_FRAGMENT
			.replace("layout(location = 1) in vec2 uv;", """
				layout(location = 1) in vec2 uv;
				layout(location = 2) in vec4 lightColor;
				layout(std140) uniform Globals { float GameTime; };""")
			.replace("struct Data { vec4 color; vec2 uv; };", "struct Data { vec4 color; vec2 uv; vec4 lightColor; };")
			.replace("    data.color = color;\n", "    data.color = color;\n    data.lightColor = lightColor;\n")
			// 효과 바탕에 텍스처를 먼저 곱해도 틴트는 돌려주는 변수(color)다.
			.replace("    color *= texColor * ColorModulator;", """
				    vec4 background = vec4(1.0);
				    background *= texColor * ColorModulator;
				    color *= texColor * ColorModulator;""")
			.replace("    if (texColor.a < 0.1) {", """
				    color *= lightColor;
				    if (rgb.g == 254) {
				        color.rgb = background.rgb * vec3(fract(GameTime * 600.0 + gl_FragCoord.x));
				    }
				    if (texColor.a < 0.1) {""");

		ProgramEffects effects = EffectExtractor.extract(TINT_VANILLA_VERTEX, vertex, TINT_VANILLA_FRAGMENT, fragment);

		// 셰이더팩이 곱하는 정점 색은 흰색이고, 효과 함수가 원래 정점 색(varying)으로 색을 모두 만든다.
		assertEquals("vec4(1.0)", effects.vertex().inputReplacements().get("Color"));
		assertTrue(effects.vertex().prologue().contains("color = Color;"), effects.vertex().prologue().toString());
		assertTrue(effects.fragment().hooks().contains(Hook.FS_ALBEDO), effects.fragment().hooks().toString());
		String function = effects.fragment().globals().get(effects.fragment().globals().size() - 1);
		assertTrue(function.startsWith("vec4 shaderinsertAlbedo(vec4 shaderinsertAlbedoInput) { vec4 texColor = texture(Sampler0, uv);"),
			function);
		assertTrue(function.contains("GameTime * 600.0") && function.endsWith("return color; }"), function);
		assertTrue(function.contains("background *= texColor * ColorModulator;"), function);
		// 읽지 않는 필드 대입과 셰이더팩이 만들 수 없는 조명 varying은 뺀다.
		assertFalse(function.contains("lightColor") || function.contains("data.uv"), function);
		assertEquals(List.of("color", "uv"), effects.varyings().stream().map(Varying::vertexName).sorted().toList());
		assertTrue(effects.fragment().externals().contains("GameTime"), effects.fragment().externals().toString());
	}
}
