package com.bestnuts.shaderinsert.effect;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SymbolMapperTest {
	private static StageEffects stage(List<String> globals, List<String> prologue, Map<String, String> inputs,
									  String uv, List<String> externals, Hook... hooks) {
		return new StageEffects(globals, prologue, inputs, uv, new LinkedHashSet<>(externals),
			hooks.length == 0 ? EnumSet.noneOf(Hook.class) : EnumSet.of(hooks[0], hooks));
	}

	@Test
	void mapsVanillaSymbolsAndPrefixesEffectSymbols() {
		StageEffects vertex = stage(
			List.of("const float SCALE = 2.0;", "vec3 lift(vec3 p) { return p * SCALE; }"),
			List.of("vec3 pos = lift(Position);", "marker = pos.xy * ProjMat[0][0] + TextureMat[0].xy + UV0;"),
			Map.of("Position", "pos"), null, List.of("Position", "ProjMat", "TextureMat", "UV0"),
			Hook.VS_INPUT, Hook.VS_VARYING);
		StageEffects fragment = stage(List.of(),
			List.of("vec2 uv = markerIn;", "if (uv.x > float(textureSize(Sampler0, 0).x) || ModelViewMat[0][0] < 0.0) { discard; }"),
			Map.of(), "uv", List.of("Sampler0", "ModelViewMat"), Hook.FS_DISCARD, Hook.FS_UV);
		ProgramEffects effects = new ProgramEffects(vertex, fragment,
			List.of(new Varying("marker", "markerIn", "flat", "vec2", "", true)), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "texture");

		assertTrue(mapped.ok(), mapped.unsupported().toString());
		assertEquals(List.of("const float si_SCALE = 2.0;", "vec3 si_lift(vec3 si_p) { return si_p * si_SCALE; }"),
			mapped.vertex().globals());
		assertEquals(List.of("vec3 si_pos = si_lift(gl_Vertex.xyz);",
				"si_marker = si_pos.xy * gl_ProjectionMatrix[0][0] + gl_TextureMatrix[0][0].xy + gl_MultiTexCoord0.xy;"),
			mapped.vertex().prologue());
		assertEquals(Map.of("Position", "si_pos"), mapped.vertex().inputReplacements());
		assertFalse(mapped.vertex().usesAlbedoSampler());
		assertEquals(List.of("vec2 si_uv = si_marker;",
				"if (si_uv.x > float(textureSize(texture, 0).x) || gl_ModelViewMatrix[0][0] < 0.0) { discard; }"),
			mapped.fragment().prologue());
		assertEquals("si_uv", mapped.fragment().uvReplacement());
		assertTrue(mapped.fragment().usesAlbedoSampler());
		assertEquals(List.of(new SymbolMapper.MappedVarying("si_marker", "flat", "vec2", "")), mapped.varyings());
		assertEquals("flat out vec2 si_marker;", mapped.varyings().get(0).declaration(true));
		assertEquals("flat in vec2 si_marker;", mapped.varyings().get(0).declaration(false));
	}

	@Test
	void shadowPassUndoesShadowModelViewAroundTheEffect() {
		StageEffects vertex = stage(List.of(),
			List.of("vec3 pos = Position - vec3(0.0, 1024.0, 0.0);", "bool world = ProjMat[2][3] != 0.0 && ModelViewMat[0][0] > -2.0;"),
			Map.of("Position", "pos"), null, List.of("Position", "ProjMat", "ModelViewMat"), Hook.VS_INPUT);
		ProgramEffects effects = new ProgramEffects(vertex, stage(List.of(), List.of(), Map.of(), null, List.of()),
			List.of(), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "tex", true);

		assertTrue(mapped.ok(), mapped.unsupported().toString());
		// Iris 그림자 패스의 정점은 그림자 시점 좌표라 카메라 기준 월드 좌표로 되돌려 효과에 넘기고, 결과는 다시 그림자 시점으로 보낸다.
		assertEquals(List.of("vec3 si_pos = (shadowModelViewInverse * gl_Vertex).xyz - vec3(0.0, 1024.0, 0.0);",
				"bool si_world = gbufferProjection[2][3] != 0.0 && gbufferModelView[0][0] > -2.0;"),
			mapped.vertex().prologue());
		assertEquals(Map.of("Position", "(shadowModelView * vec4(si_pos, 1.0)).xyz"), mapped.vertex().inputReplacements());
	}

	@Test
	void vertexColorMapsToGlColorOnlyInTheVertexStage() {
		// 서버 팩 end_sky: 정점 색을 varying으로 넘기고 프래그먼트에서 알파로 버린다.
		StageEffects vertex = stage(List.of(), List.of("texCoord0 = UV0;", "vertexColor = Color;"), Map.of(), null,
			List.of("Color", "UV0"), Hook.VS_VARYING);
		StageEffects fragment = stage(List.of(), List.of("if (Color.a == 0.0) { discard; }"), Map.of(), null,
			List.of("Color"), Hook.FS_DISCARD);
		ProgramEffects effects = new ProgramEffects(vertex, fragment,
			List.of(new Varying("texCoord0", "texCoord0", "", "vec2", "", false),
				new Varying("vertexColor", "vertexColor", "", "vec4", "", false)), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture");

		assertEquals(List.of("si_texCoord0 = gl_MultiTexCoord0.xy;", "si_vertexColor = gl_Color;"), mapped.vertex().prologue());
		// 프래그먼트에는 정점 입력이 없다.
		assertEquals(List.of("fragment: no mapping for vanilla symbol Color"), mapped.unsupported());
	}

	@Test
	void parameterNamedLikeABuiltinDoesNotRenameBuiltinCalls() {
		// 서버 팩 item: 프래그먼트 함수 매개변수 이름이 내장 함수 textureSize와 같다.
		StageEffects vertex = stage(List.of(), List.of("texSize = textureSize(Sampler0, 0);"), Map.of(), null,
			List.of("Sampler0"), Hook.VS_VARYING);
		StageEffects fragment = stage(List.of("vec2 scaled(vec2 uv, vec2 textureSize) { return uv * textureSize; }"),
			List.of("if (scaled(texSize, vec2(1.0)).x > textureSize(Sampler0, 0).x) { discard; }"), Map.of(), null,
			List.of("Sampler0"), Hook.FS_DISCARD);
		ProgramEffects effects = new ProgramEffects(vertex, fragment,
			List.of(new Varying("texSize", "texSize", "", "vec2", "", true)), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture");

		assertTrue(mapped.ok(), mapped.unsupported().toString());
		assertEquals(List.of("si_texSize = textureSize(gtexture, 0);"), mapped.vertex().prologue());
		assertEquals(List.of("vec2 si_scaled(vec2 si_uv, vec2 si_textureSize) { return si_uv * si_textureSize; }"),
			mapped.fragment().globals());
		assertEquals(List.of("if (si_scaled(si_texSize, vec2(1.0)).x > textureSize(gtexture, 0).x) { discard; }"),
			mapped.fragment().prologue());
	}

	@Test
	void unknownVanillaSymbolsAndNewUniformsAreUnsupported() {
		StageEffects vertex = stage(List.of("uniform sampler2D MaskSampler;"),
			List.of("vec3 n = Light0_Direction + vec3(texture(MaskSampler, UV0).r) * GameTime;"), Map.of("Position", "n"), null,
			List.of("Light0_Direction", "UV0", "GameTime"), Hook.VS_INPUT);
		StageEffects fragment = stage(List.of(), List.of("if (Position.x > 0.0) { discard; }"), Map.of(), null,
			List.of("Position"), Hook.FS_DISCARD);
		ProgramEffects effects = new ProgramEffects(vertex, fragment, List.of(), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture");

		assertFalse(mapped.ok());
		assertEquals(3, mapped.unsupported().size(), mapped.unsupported().toString());
		assertTrue(mapped.unsupported().stream().anyMatch(u -> u.contains("global uniform")), mapped.unsupported().toString());
		assertTrue(mapped.unsupported().contains("vertex: no mapping for vanilla symbol Light0_Direction"));
		// GameTime은 frameTimeCounter로 근사한다.
		assertTrue(mapped.vertex().prologue().get(0).contains("* fract(frameTimeCounter / 1200.0)"), mapped.vertex().prologue().toString());
		// 정점 입력은 버텍스 단계에서만 바꿀 수 있다.
		assertTrue(mapped.unsupported().contains("fragment: no mapping for vanilla symbol Position"));
	}

	@Test
	void renameLeavesMemberAccessAndLiteralsAlone() {
		Map<String, String> names = Map.of("pos", "si_pos", "E", "si_E");
		assertEquals("si_pos + v.pos + v . pos + 1.0E-5f + si_pos.xy",
			SymbolMapper.rename("pos + v.pos + v . pos + 1.0E-5f + pos.xy", names));
	}

	@Test
	void clipEffectWritesAGlobalThatReplacesGlPositionAfterTheShaderpack() {
		StageEffects vertex = new StageEffects(List.of(),
			List.of("vec4 clipPosition = ProjMat * ModelViewMat * vec4(Position, 1.0f);",
				"clipPosition.x *= ScreenSize.y / ScreenSize.x;", "gl_Position = clipPosition;"),
			Map.of(), null, new LinkedHashSet<>(List.of("ProjMat", "ModelViewMat", "Position", "ScreenSize")),
			EnumSet.of(Hook.VS_CLIP), "ProjMat * ModelViewMat * vec4(Position, 1.0)");
		StageEffects empty = stage(List.of(), List.of(), Map.of(), null, List.of());
		ProgramEffects base = new ProgramEffects(empty, empty, List.of(), List.of(), List.of());
		ProgramEffects effects = new ProgramEffects(vertex, empty, List.of(), List.of(), List.of()).withWithoutClip(base);

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture", false, true);

		assertTrue(mapped.ok(), mapped.unsupported().toString());
		assertEquals(List.of(
				"vec4 si_clipPosition = si_vanillaProjection(gl_ProjectionMatrix) * gl_ModelViewMatrix * vec4(gl_Vertex.xyz, 1.0f);",
				"si_clipPosition.x *= vec2(viewWidth, viewHeight).y / vec2(viewWidth, viewHeight).x;",
				"si_clip = si_clipPosition;",
				"si_clipDefault = si_vanillaProjection(gl_ProjectionMatrix) * gl_ModelViewMatrix * vec4(gl_Vertex.xyz, 1.0);"),
			mapped.vertex().prologue());
		assertEquals(List.of("if (si_clipChanged(si_clip, si_clipDefault)) { gl_Position = si_clipToPack(si_clip); }"),
			mapped.vertex().epilogue());
		// Vulkan(0~1): reversed depth를 되돌리는 Iris 변환의 역
		assertTrue(mapped.vertex().globals().contains("vec4 si_clipToPack(vec4 c) { c.z = c.w - 2.0 * c.z; return c; }"),
			mapped.vertex().globals().toString());
		assertTrue(SymbolMapper.map(effects, "gtexture", "gtexture", false, false).vertex().globals()
			.contains("vec4 si_clipToPack(vec4 c) { c.z = -c.z; return c; }"));

		// 그림자 패스에는 클립 효과를 넣지 않는다.
		SymbolMapper.Mapped shadow = SymbolMapper.map(effects, "gtexture", "gtexture", true, true);
		assertTrue(shadow.vertex().prologue().isEmpty(), shadow.vertex().prologue().toString());
		assertTrue(shadow.vertex().epilogue().isEmpty());
	}

	@Test
	void structFieldsKeepTheirNamesWhenAVaryingHasTheSameName() {
		// 서버 팩 item: 효과 구조체 필드 이름이 varying 이름(color)과 같다. 필드 접근(data.color)과 정의가 같이 남아야 한다.
		StageEffects vertex = stage(List.of("struct Data { vec4 color; vec2 uv[2], extra; };"),
			List.of("color = Color;", "{ Data data; data.color = Color; color = data.color; }"), Map.of(), null,
			List.of("Color"), Hook.VS_VARYING);
		ProgramEffects effects = new ProgramEffects(vertex, StageEffects.EMPTY,
			List.of(new Varying("color", null, "", "vec4", "", true)), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture");

		assertTrue(mapped.ok(), mapped.unsupported().toString());
		assertEquals(List.of("struct si_Data { vec4 color; vec2 uv[2], extra; };"), mapped.vertex().globals());
		assertEquals("{ si_Data si_data; si_data.color = gl_Color; si_color = si_data.color; }", mapped.vertex().prologue().get(1));
	}
}
