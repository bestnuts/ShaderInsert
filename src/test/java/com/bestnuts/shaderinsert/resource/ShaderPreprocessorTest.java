package com.bestnuts.shaderinsert.resource;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaderPreprocessorTest {
	private static final String SOURCE = """
		#version 330
		#extension GL_ARB_separate_shader_objects : require
		#ifdef ALPHA_CUTOUT
		#extension GL_EXT_inactive_when_missing : enable
		float cutout = ALPHA_CUTOUT;
		#else
		float cutout = 0.0;
		#endif
		#if defined(EMISSIVE) && !defined(NO_OVERLAY)
		int emissive;
		#endif
		void main() {}
		""";

	@Test
	void evaluatesDefinesAndKeepsGlslDirectives() {
		ShaderPreprocessor.Result result = ShaderPreprocessor.preprocess(SOURCE, Map.of("ALPHA_CUTOUT", "0.1", "EMISSIVE", ""));

		assertTrue(result.ok(), result.errors().toString());
		assertTrue(result.text().startsWith("#version 330\n#extension GL_ARB_separate_shader_objects : require\n"));
		assertTrue(result.text().contains("float cutout = 0.1;"));
		assertFalse(result.text().contains("float cutout = 0.0;"));
		assertTrue(result.text().contains("#extension GL_EXT_inactive_when_missing : enable"));
		assertTrue(result.text().contains("int emissive;"));
	}

	@Test
	void dropsInactiveBranchesIncludingExtensions() {
		ShaderPreprocessor.Result result = ShaderPreprocessor.preprocess(SOURCE, Map.of("NO_OVERLAY", ""));

		assertTrue(result.ok(), result.errors().toString());
		assertTrue(result.text().contains("float cutout = 0.0;"));
		assertFalse(result.text().contains("GL_EXT_inactive_when_missing"));
		assertFalse(result.text().contains("int emissive;"));
	}

	@Test
	void reportsErrorOnlyInActiveBranch() {
		String source = "#ifdef NEVER\n#error shaderinsert: missing include <minecraft:a.glsl>\n#endif\n"
			+ "#ifdef ALWAYS\n#error shaderinsert: missing include <minecraft:b.glsl>\n#endif\n";
		ShaderPreprocessor.Result result = ShaderPreprocessor.preprocess(source, Map.of("ALWAYS", ""));

		assertFalse(result.ok());
		assertTrue(result.errors().size() == 1 && result.errors().getFirst().contains("minecraft:b.glsl"), result.errors().toString());
	}
}
