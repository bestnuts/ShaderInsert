package com.bestnuts.shaderinsert.poc;

import com.bestnuts.shaderinsert.mixin.ProgramSourceInvoker;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PoC용 하드코딩 주입기. 셰이더팩 프로그램의 main()을 감싸서 눈에 보이는 효과를 붙인다.
 * <ul>
 *   <li>VS: gl_Position에 작은 물결 변형 (정점 단계 주입 확인용)</li>
 *   <li>FS: 출력 0번(대부분 albedo)에 붉은 틴트 (조각 단계 주입 확인용)</li>
 * </ul>
 * 그림자 프로그램에는 정점 변형만 넣는다(그림자가 같은 위치를 따라가도록).
 * 실제 구현은 glsl-transformer AST 기반 hook 주입(design-b.md 3.2~3.3)으로 대체된다.
 */
public final class PocInjector {
	private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
	private static final Pattern LAYOUT_OUT0 = Pattern.compile(
		"layout\\s*\\(\\s*location\\s*=\\s*0\\s*\\)\\s*out\\s+vec4\\s+(\\w+)");
	private static final Pattern PLAIN_OUT = Pattern.compile("(?m)^\\s*out\\s+vec4\\s+(\\w+)\\s*;");
	private static final String PACK_MAIN = "shaderinsert_packMain";

	private static final String VERTEX_EPILOGUE =
		"    gl_Position.y += sin(gl_Position.x / gl_Position.w * 20.0) * 0.01 * gl_Position.w;\n";

	private PocInjector() {
	}

	/**
	 * @param includeFragment false면 정점 셰이더만 바꾼다 (그림자 프로그램).
	 */
	public static ProgramSource inject(ProgramSource source, boolean includeFragment) {
		String vertex = source.getVertexSource()
			.orElseThrow(() -> new IllegalStateException("program has no vertex source: " + source.getName()));
		String fragment = source.getFragmentSource().orElse(null);
		if (includeFragment && fragment == null) {
			throw new IllegalStateException("program has no fragment source: " + source.getName());
		}

		String newVertex = injectVertex(vertex);
		String newFragment = includeFragment ? injectFragment(fragment) : fragment;

		return ProgramSourceInvoker.shaderinsert$new(
			source.getName(),
			newVertex,
			source.getGeometrySource().orElse(null),
			source.getTessControlSource().orElse(null),
			source.getTessEvalSource().orElse(null),
			newFragment,
			source.getDirectives(),
			source.getParent());
	}

	public static String injectVertex(String vertex) {
		return wrapMain(vertex, VERTEX_EPILOGUE);
	}

	public static String injectFragment(String fragment) {
		return wrapMain(fragment, "    " + findFragmentOutput(fragment) + ".rgb *= vec3(1.0, 0.35, 0.35);\n");
	}

	static String wrapMain(String glsl, String epilogue) {
		Matcher matcher = MAIN.matcher(glsl);
		if (!matcher.find()) {
			throw new IllegalStateException("no main() found");
		}
		String renamed = matcher.replaceAll("void " + PACK_MAIN + "()");
		return renamed + "\nvoid main() {\n    " + PACK_MAIN + "();\n" + epilogue + "}\n";
	}

	static String findFragmentOutput(String fragment) {
		if (fragment.contains("gl_FragData")) {
			return "gl_FragData[0]";
		}
		Matcher layout = LAYOUT_OUT0.matcher(fragment);
		if (layout.find()) {
			return layout.group(1);
		}
		Matcher plain = PLAIN_OUT.matcher(fragment);
		if (plain.find()) {
			return plain.group(1);
		}
		if (fragment.contains("gl_FragColor")) {
			return "gl_FragColor";
		}
		throw new IllegalStateException("could not find fragment output 0");
	}
}
