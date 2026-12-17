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
			List.of("vec2 uv = markerIn;", "if (uv.x > float(textureSize(Sampler0, 0).x) || GameTime < 0.0) { discard; }"),
			Map.of(), "uv", List.of("Sampler0", "GameTime"), Hook.FS_DISCARD, Hook.FS_UV);
		ProgramEffects effects = new ProgramEffects(vertex, fragment,
			List.of(new Varying("marker", "markerIn", "flat", "vec2", "", true)), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "texture");

		assertTrue(mapped.ok(), mapped.unsupported().toString());
		assertEquals(List.of("const float si_SCALE = 2.0;", "vec3 si_lift(vec3 si_p) { return si_p * si_SCALE; }"),
			mapped.vertex().globals());
		assertEquals(List.of("vec3 si_pos = si_lift(gl_Vertex.xyz);",
				"si_marker = si_pos.xy * iris_ProjMat[0][0] + iris_transforms.TextureMat[0].xy + gl_MultiTexCoord0.xy;"),
			mapped.vertex().prologue());
		assertEquals(Map.of("Position", "si_pos"), mapped.vertex().inputReplacements());
		assertFalse(mapped.vertex().usesAlbedoSampler());
		assertEquals(List.of("vec2 si_uv = si_marker;",
				"if (si_uv.x > float(textureSize(texture, 0).x) || iris_globalInfo.GameTime < 0.0) { discard; }"),
			mapped.fragment().prologue());
		assertEquals("si_uv", mapped.fragment().uvReplacement());
		assertTrue(mapped.fragment().usesAlbedoSampler());
		assertEquals(List.of(new SymbolMapper.MappedVarying("si_marker", "flat", "vec2", "")), mapped.varyings());
		assertEquals("flat out vec2 si_marker;", mapped.varyings().get(0).declaration(true));
		assertEquals("flat in vec2 si_marker;", mapped.varyings().get(0).declaration(false));
	}

	@Test
	void unknownVanillaSymbolsAndNewUniformsAreUnsupported() {
		StageEffects vertex = stage(List.of("uniform sampler2D MaskSampler;"),
			List.of("vec3 n = Light0_Direction + vec3(texture(MaskSampler, UV0).r);"), Map.of("Position", "n"), null,
			List.of("Light0_Direction", "UV0"), Hook.VS_INPUT);
		StageEffects fragment = stage(List.of(), List.of("if (Position.x > 0.0) { discard; }"), Map.of(), null,
			List.of("Position"), Hook.FS_DISCARD);
		ProgramEffects effects = new ProgramEffects(vertex, fragment, List.of(), List.of(), List.of());

		SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture");

		assertFalse(mapped.ok());
		assertEquals(3, mapped.unsupported().size(), mapped.unsupported().toString());
		assertTrue(mapped.unsupported().stream().anyMatch(u -> u.contains("global uniform")), mapped.unsupported().toString());
		assertTrue(mapped.unsupported().contains("vertex: no mapping for vanilla symbol Light0_Direction"));
		// 정점 입력은 버텍스 단계에서만 바꿀 수 있다.
		assertTrue(mapped.unsupported().contains("fragment: no mapping for vanilla symbol Position"));
	}

	@Test
	void renameLeavesMemberAccessAndLiteralsAlone() {
		Map<String, String> names = Map.of("pos", "si_pos", "E", "si_E");
		assertEquals("si_pos + v.pos + v . pos + 1.0E-5f + si_pos.xy",
			SymbolMapper.rename("pos + v.pos + v . pos + 1.0E-5f + pos.xy", names));
	}
}
