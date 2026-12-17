package com.bestnuts.shaderinsert.effect;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LargeFunctionsTest {
	@Test
	void onlyLargeTopLevelFunctionBodiesAreElided() {
		String big = "{ int r = 0; if (i < 1) { r = 1; } else { r = 2; } return r; }";
		String source = """
			#version 150
			#define BRACE {
			uniform Block { vec4 a; } block;
			struct S { int x; };
			const int[] TABLE = int[](1, 2);
			// comment with ) {
			/* block ) { comment */
			int small(int i) { return i; }
			int large(int i) %s
			void main() { int v = large(1) + small(2); { v++; } }
			""".formatted(big);

		LargeFunctions.Result result = LargeFunctions.elide(source, 40);

		assertEquals(List.of(big), result.bodies());
		assertTrue(result.source().contains("int large(int i) { " + LargeFunctions.MARKER + "(); }"), result.source());
		assertTrue(result.source().contains("int small(int i) { return i; }"), result.source());
		assertTrue(result.source().contains("uniform Block { vec4 a; } block;"), result.source());
		// main은 크기와 관계없이 남는다.
		assertTrue(result.source().contains("void main() { int v = large(1) + small(2); { v++; } }"), result.source());
	}

	@Test
	void mainIsNeverElided() {
		String source = "void main() { int a = 1; int b = 2; int c = 3; }";
		LargeFunctions.Result result = LargeFunctions.elide(source, 5);
		assertSame(source, result.source());
		assertTrue(result.bodies().isEmpty());
	}

	@Test
	void elidedFunctionKeepsOriginalTextAndDependencies() throws Exception {
		StringBuilder body = new StringBuilder("{\n    float v = 0.0;\n");
		for (int i = 0; i < 3000; i++) {
			body.append("    if (i == ").append(i).append(") { v = LIFT * ").append(i).append(".0; }\n");
		}
		body.append("    return v;\n}");
		String helper = "const float LIFT = 2.0;\nfloat table(int i) " + body + "\n";
		String vanillaVertex = """
			#version 150
			in vec3 Position;
			void main() {
			    gl_Position = vec4(Position, 1.0);
			}
			""";
		String packVertex = """
			#version 150
			in vec3 Position;
			%s
			void main() {
			    vec3 pos = Position + vec3(table(3));
			    gl_Position = vec4(pos, 1.0);
			}
			""".formatted(helper);
		String fragment = """
			#version 150
			out vec4 fragColor;
			void main() {
			    fragColor = vec4(1.0);
			}
			""";

		ProgramEffects effects = EffectExtractor.extract(vanillaVertex, packVertex, fragment, fragment);

		List<String> globals = effects.vertex().globals();
		assertEquals(2, globals.size(), globals.toString());
		assertTrue(globals.get(0).contains("LIFT"), globals.toString());
		assertTrue(globals.get(1).startsWith("float table(int i) {\n    float v = 0.0;"), globals.get(1).substring(0, 60));
		assertTrue(globals.get(1).endsWith("return v;\n}"));
	}
}
