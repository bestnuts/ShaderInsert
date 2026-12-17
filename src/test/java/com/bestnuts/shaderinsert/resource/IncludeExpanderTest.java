package com.bestnuts.shaderinsert.resource;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncludeExpanderTest {
	@Test
	void expandsNestedIncludesWithBothQuoteForms() {
		Map<String, String> files = Map.of(
			"minecraft:a.glsl", "float a;\n#include \"b.glsl\"\n",
			"minecraft:b.glsl", "float b;\n");
		IncludeExpander.Expanded result = IncludeExpander.expand("#version 330\n#include <minecraft:a.glsl>\nvoid main() {}\n", files::get);

		assertTrue(result.complete());
		assertEquals(List.of("minecraft:a.glsl", "minecraft:b.glsl"), result.included());
		assertTrue(result.text().contains("float a;\n// shaderinsert: begin include <minecraft:b.glsl>\nfloat b;\n"));
		assertTrue(result.text().startsWith("#version 330\n"));
		assertTrue(result.text().endsWith("void main() {}\n"));
	}

	@Test
	void missingIncludeBecomesPreprocessorError() {
		IncludeExpander.Expanded result = IncludeExpander.expand("#ifdef NEVER\n#include <fx/none.glsl>\n#endif\n", n -> null);

		assertFalse(result.complete());
		assertEquals(List.of("minecraft:fx/none.glsl"), result.missing());
		assertTrue(result.text().contains("#ifdef NEVER\n#error shaderinsert: missing include <minecraft:fx/none.glsl>\n#endif\n"));
	}

	@Test
	void recursiveIncludeIsNotExpandedAgain() {
		Map<String, String> files = Map.of(
			"minecraft:a.glsl", "#ifndef A\n#define A\n#include <b.glsl>\n#endif\n",
			"minecraft:b.glsl", "#include <a.glsl>\nfloat b;\n");
		IncludeExpander.Expanded result = IncludeExpander.expand("#include <a.glsl>\n", files::get);

		assertEquals(List.of("minecraft:a.glsl"), result.cycles());
		assertTrue(result.text().contains("float b;"));
	}

	@Test
	void leavesSourceWithoutIncludesUnchanged() {
		String withNewline = "#define X 1\n// #include <in/comment.glsl>\nint x = X;\n";
		String withoutNewline = "int y;";

		assertEquals(withNewline, IncludeExpander.expand(withNewline, n -> null).text());
		assertEquals(withoutNewline, IncludeExpander.expand(withoutNewline, n -> null).text());
	}

	@Test
	void includeWithoutTrailingNewlineDoesNotJoinNextLine() {
		Map<String, String> files = Map.of("minecraft:a.glsl", "float a;");
		String text = IncludeExpander.expand("#include <a.glsl>\nint b;\n", files::get).text();

		assertTrue(text.contains("float a;\n// shaderinsert: end include <minecraft:a.glsl>\nint b;\n"));
	}
}
