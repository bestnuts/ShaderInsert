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
 * <p>
 * {@link PocConfig#PROBE}가 켜져 있으면 설계의 두 위험을 확인하는 시험 코드를 더한다(design-b.md 3.2).
 * <ul>
 *   <li>location 한정자 없는 {@code flat out int}와 {@code out vec4} varying을 VS에서 FS로 넘긴다.</li>
 *   <li>VS에서 셰이더팩의 기본 텍스처 sampler를 {@code textureSize}와 {@code texelFetch}로 읽는다.
 *       VS에 선언이 없으면 {@code gtexture}를 선언한다.</li>
 * </ul>
 * FS는 원래 색을 버리고, 텍스처 너비가 0보다 크면 단색 파랑, 아니면 단색 빨강을 쓴다(스킨 색과 섞여 판정이 흐려지지 않게). 컴파일이나 링크가 실패하면 변형이 버려져 틴트가 없다.
 * 실제 구현은 glsl-transformer AST 기반 hook 주입(design-b.md 3.2~3.3)으로 대체된다.
 */
public final class PocInjector {
	private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
	private static final Pattern LAYOUT_OUT0 = Pattern.compile(
		"layout\\s*\\(\\s*location\\s*=\\s*0\\s*\\)\\s*out\\s+vec4\\s+(\\w+)");
	private static final Pattern PLAIN_OUT = Pattern.compile("(?m)^\\s*out\\s+vec4\\s+(\\w+)\\s*;");
	private static final String PACK_MAIN = "shaderinsert_packMain";
	private static final Pattern VS_SAMPLER = Pattern.compile(
		"\\buniform\\s+sampler2D\\s+(gtexture|texture|tex)\\s*;");
	private static final String PROBE_COLOR = "shaderinsert_probeColor";
	private static final String PROBE_WIDTH = "shaderinsert_probeWidth";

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
		if (!PocConfig.PROBE) {
			return wrapMain(vertex, "", VERTEX_EPILOGUE);
		}
		Matcher sampler = VS_SAMPLER.matcher(vertex);
		String samplerName = sampler.find() ? sampler.group(1) : "gtexture";
		String globals = "out vec4 " + PROBE_COLOR + ";\n"
			+ "flat out int " + PROBE_WIDTH + ";\n"
			+ (sampler.find(0) ? "" : "uniform sampler2D gtexture;\n");
		String epilogue = VERTEX_EPILOGUE
			+ "    " + PROBE_WIDTH + " = textureSize(" + samplerName + ", 0).x;\n"
			+ "    " + PROBE_COLOR + " = texelFetch(" + samplerName + ", ivec2(0), 0);\n";
		return wrapMain(vertex, globals, epilogue);
	}

	public static String injectFragment(String fragment) {
		String output = findFragmentOutput(fragment);
		if (!PocConfig.PROBE) {
			return wrapMain(fragment, "", "    " + output + ".rgb *= vec3(1.0, 0.35, 0.35);\n");
		}
		String globals = "in vec4 " + PROBE_COLOR + ";\n"
			+ "flat in int " + PROBE_WIDTH + ";\n";
		// 알파는 0 이상이므로 discard는 일어나지 않는다. 컴파일러가 varying을 지우지 못하게 하는 용도다.
		String epilogue = "    if (" + PROBE_COLOR + ".a < -1.0) discard;\n"
			+ "    " + output + ".rgb = " + PROBE_WIDTH + " > 0 ? vec3(0.0, 0.2, 1.0) : vec3(1.0, 0.0, 0.0);\n";
		return wrapMain(fragment, globals, epilogue);
	}

	static String wrapMain(String glsl, String globals, String epilogue) {
		Matcher matcher = MAIN.matcher(glsl);
		if (!matcher.find()) {
			throw new IllegalStateException("no main() found");
		}
		String renamed = matcher.replaceAll("void " + PACK_MAIN + "()");
		return renamed + "\n" + globals + "void main() {\n    " + PACK_MAIN + "();\n" + epilogue + "}\n";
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
