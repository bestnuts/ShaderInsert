package com.bestnuts.shaderinsert.inject;

import com.bestnuts.shaderinsert.effect.Hook;
import com.bestnuts.shaderinsert.effect.SymbolMapper;
import com.bestnuts.shaderinsert.effect.SymbolMapper.MappedStage;
import com.bestnuts.shaderinsert.effect.SymbolMapper.MappedVarying;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 이름을 바꾼 효과({@link SymbolMapper})를 셰이더팩 gbuffers 소스에 넣는다(docs/design-b.md 3.2, 3.4).
 * <p>
 * 입력은 Iris가 넘기는 셰이더팩 원문(include와 define 처리 뒤, Iris 1단계 변환 전)이다. 셰이더팩 {@code main()}은
 * {@code si_packMain()}으로 이름을 바꾸고, 새 {@code main()}이 효과 코드를 먼저 실행한 뒤 셰이더팩 본문을 부른다.
 * <ul>
 *   <li>{@code VS_INPUT}: 셰이더팩이 읽는 정점 입력({@code gl_Vertex}, {@code vaPosition}, {@code gl_MultiTexCoord0}, {@code vaUV0},
 *       {@code ftransform()})을 전역 {@code si_in_*} 값으로 바꾸고, 새 {@code main()}에서 효과의 대체 값을 넣는다.
 *       입력 선언 줄은 바꾸지 않는다.</li>
 *   <li>{@code FS_UV}: 셰이더팩이 블록 텍스처를 읽는 호출의 좌표 인자를 {@code si_out_uv}로 바꾼다.</li>
 *   <li>{@code FS_ALBEDO}, {@code FS_OVERRIDE}: 셰이더팩의 블록 텍스처 읽기를 효과 함수로 감싼다.</li>
 *   <li>{@code FS_DISCARD}와 나머지 효과 코드는 새 {@code main()} 앞부분에서 실행된다.</li>
 * </ul>
 * 게임 클래스에 의존하지 않으므로 단위 테스트로 검증한다. 넣을 수 없으면 {@link InjectionException}을 던지고,
 * 호출하는 쪽은 그 변형을 버리고 Iris 원본을 쓴다.
 */
public final class EffectInjector {
	private EffectInjector() {
	}

	public static final String PACK_MAIN = "si_packMain";
	public static final String UV_OUT = "si_out_uv";

	/** 주입 결과와, 효과 일부를 넣지 못한 이유 등 남길 기록 */
	public record Injected(String source, List<String> notes) {
	}

	public static final class InjectionException extends Exception {
		public InjectionException(String message) {
			super(message);
		}
	}

	private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
	// \\s*는 줄바꿈을 넘어가 큰 소스에서 역추적이 커지므로 같은 줄 안의 공백만 본다.
	private static final Pattern HEADER_LINE = Pattern.compile("^[ \\t]*#[ \\t]*(?:version|extension)\\b[^\\r\\n]*",
		Pattern.MULTILINE);
	private static final Pattern INPUT_DECLARATION = Pattern.compile(
		"^\\s*(?:layout\\s*\\([^)]*\\)\\s*)?(?:in|attribute)\\b");
	/** Iris가 셰이더팩 원문에서 거부하는 이름(TransformPatcher internalPrefixes) */
	private static final Pattern RESERVED = Pattern.compile("\\b(?:iris_\\w*|irisMain|moj_import)\\b");
	private static final Pattern UNIFORM = Pattern.compile("\\buniform\\s+\\w+\\s+([^;]*);");
	private static final Pattern FTRANSFORM = Pattern.compile("\\bftransform\\s*\\(\\s*\\)");
	private static final Pattern IDENTIFIER = Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*\\b");
	private static final Pattern ALBEDO_SAMPLER = Pattern.compile(
		"\\buniform\\s+sampler2D\\s+(gtexture|texture|tex)\\s*;");
	private static final List<String> TEXTURE_READS = List.of("texture", "texture2D", "textureLod", "texture2DLod",
		"textureGrad", "texture2DGradARB", "textureOffset", "textureLodOffset", "textureGradOffset");

	/** 셰이더팩이 정점 입력을 읽는 이름, 그 대체 전역의 타입과 효과 값(R)을 감싸는 식 */
	private record InputSlot(String packName, String global, String type, String wrap) {
	}

	private static final Map<String, List<InputSlot>> INPUT_SLOTS = Map.of(
		"Position", List.of(
			new InputSlot("gl_Vertex", "si_in_Vertex", "vec4", "vec4(R, 1.0)"),
			new InputSlot("vaPosition", "si_in_Position", "vec3", "R")),
		"UV0", List.of(
			new InputSlot("gl_MultiTexCoord0", "si_in_MultiTexCoord0", "vec4", "vec4(R, 0.0, 1.0)"),
			new InputSlot("vaUV0", "si_in_UV0", "vec2", "R")),
		"Color", List.of(
			new InputSlot("gl_Color", "si_in_Color", "vec4", "R"),
			new InputSlot("vaColor", "si_in_vaColor", "vec4", "R")));

	/** 이 단계에서 셰이더팩이 선언한 블록 텍스처 이름. 없으면 null */
	public static @Nullable String albedoSampler(String source) {
		Matcher matcher = ALBEDO_SAMPLER.matcher(source);
		return matcher.find() ? matcher.group(1) : null;
	}

	/**
	 * @param declareSampler 효과가 블록 텍스처를 읽는데 셰이더팩 이 단계에 선언이 없으면 true. {@code gtexture}로 선언한다
	 */
	public static Injected vertex(String pack, MappedStage stage, List<MappedVarying> varyings, boolean declareSampler)
		throws InjectionException {
		List<String> notes = new ArrayList<>();
		List<String> header = new ArrayList<>();
		List<String> assignments = new ArrayList<>();
		String code = pack;
		if (stage.hooks().contains(Hook.VS_INPUT)) {
			// 실행마다 같은 소스가 나오도록 이름순으로 넣는다(Map.of는 순회 순서가 실행마다 다르다).
			for (Map.Entry<String, String> entry : new TreeMap<>(stage.inputReplacements()).entrySet()) {
				List<InputSlot> slots = INPUT_SLOTS.get(entry.getKey());
				if (slots == null) {
					throw new InjectionException("no injection point for vertex input " + entry.getKey());
				}
				boolean found = false;
				for (InputSlot slot : slots) {
					boolean usesFtransform = slot.packName.equals("gl_Vertex") && FTRANSFORM.matcher(code).find();
					if (!containsIdentifier(code, slot.packName) && !usesFtransform) {
						continue;
					}
					found = true;
					if (usesFtransform) {
						// ftransform()은 Iris가 gl_Vertex로 정의하므로, 바꾼 입력을 쓰도록 같은 식으로 풀어 쓴다.
						code = FTRANSFORM.matcher(code)
							.replaceAll(Matcher.quoteReplacement("(gl_ModelViewProjectionMatrix * " + slot.global + ")"));
					}
					code = renameOutsideInputDeclarations(code, slot.packName, slot.global);
					header.add(slot.type + " " + slot.global + ";");
					assignments.add(slot.global + " = " + slot.wrap.replace("R", entry.getValue()) + ";");
				}
				if (!found) {
					notes.add("VS_INPUT " + entry.getKey() + ": shaderpack does not read it; replacement skipped");
				}
			}
		}
		if (declareSampler && stage.usesAlbedoSampler()) {
			header.add("uniform sampler2D gtexture;");
		}
		String used = String.join("\n", stage.globals()) + "\n" + String.join("\n", stage.prologue()) + "\n"
			+ String.join("\n", assignments);
		declarePackUniforms(pack, used, header);
		List<String> declarations = new ArrayList<>();
		for (MappedVarying varying : varyings) {
			declarations.add(varying.declaration(true));
		}
		String body = String.join("\n", indent(stage.prologue())) + "\n" + String.join("\n", indent(assignments));
		return new Injected(assemble(code, header, declarations, stage.globals(), body, stage.epilogue()), notes);
	}

	/**
	 * @param sampler        효과와 셰이더팩이 블록 텍스처를 읽는 이름(선언이 없으면 {@code gtexture})
	 * @param declareSampler 셰이더팩 이 단계에 블록 텍스처 선언이 없으면 true
	 */
	public static Injected fragment(String pack, MappedStage stage, List<MappedVarying> varyings, String sampler,
									boolean declareSampler) throws InjectionException {
		List<String> notes = new ArrayList<>();
		List<String> header = new ArrayList<>();
		List<String> assignments = new ArrayList<>();
		String code = pack;
		if (stage.uvReplacement() != null) {
			int[] count = {0};
			code = replaceTextureCoordinates(code, sampler, UV_OUT, count);
			if (count[0] == 0) {
				notes.add("FS_UV: shaderpack does not read " + sampler + "; UV replacement skipped");
			} else {
				header.add("vec2 " + UV_OUT + ";");
				assignments.add(UV_OUT + " = " + stage.uvReplacement() + ";");
				notes.add("FS_UV: replaced " + count[0] + " texture read(s) of " + sampler);
			}
		}
		if (stage.hooks().contains(Hook.FS_ALBEDO)) {
			int[] count = {0};
			code = wrapTextureReads(code, sampler, SymbolMapper.ALBEDO_FUNCTION, count);
			if (count[0] == 0) {
				notes.add("FS_ALBEDO: shaderpack does not read " + sampler + "; albedo effect skipped");
			} else {
				// 효과 함수는 셰이더팩 코드 뒤에 붙으므로 앞에서 부를 수 있게 원형을 선언한다.
				header.add("vec4 " + SymbolMapper.ALBEDO_FUNCTION + "(vec4 color);");
				notes.add("FS_ALBEDO: wrapped " + count[0] + " texture read(s) of " + sampler);
			}
		}
		if (stage.hooks().contains(Hook.FS_OVERRIDE)) {
			int[] count = {0};
			code = wrapTextureReads(code, sampler, SymbolMapper.OVERRIDE_FUNCTION, count);
			if (count[0] == 0) {
				// 표시된 정점은 색이 흰색으로 바뀌므로, 덮어쓸 자리가 없으면 글자가 흰색으로만 나온다. 변형을 만들지 않는다.
				throw new InjectionException("FS_OVERRIDE: shaderpack does not read " + sampler);
			}
			header.add("vec4 " + SymbolMapper.OVERRIDE_FUNCTION + "(vec4 color);");
			notes.add("FS_OVERRIDE: wrapped " + count[0] + " texture read(s) of " + sampler);
		}
		if (declareSampler && stage.usesAlbedoSampler()) {
			header.add("uniform sampler2D gtexture;");
		}
		declarePackUniforms(pack, String.join("\n", stage.globals()) + "\n" + String.join("\n", stage.prologue()), header);
		List<String> declarations = new ArrayList<>();
		for (MappedVarying varying : varyings) {
			declarations.add(varying.declaration(false));
		}
		String body = String.join("\n", indent(stage.prologue())) + "\n" + String.join("\n", indent(assignments));
		return new Injected(assemble(code, header, declarations, stage.globals(), body, List.of()), notes);
	}

	/**
	 * 셰이더팩 main을 이름 바꾸고, 머리 선언({@code #version}과 {@code #extension} 뒤), 끝에 효과 전역과 새 main을 붙인다.
	 */
	private static String assemble(String code, List<String> header, List<String> declarations, List<String> globals,
								   String body, List<String> epilogue) throws InjectionException {
		String added = String.join("\n", header) + "\n" + String.join("\n", declarations) + "\n" + String.join("\n", globals)
			+ "\n" + body;
		Matcher reserved = RESERVED.matcher(added);
		if (reserved.find()) {
			throw new InjectionException("injected code uses Iris-reserved name " + reserved.group());
		}
		Matcher main = MAIN.matcher(code);
		int mains = 0;
		while (main.find()) {
			mains++;
		}
		if (mains != 1) {
			throw new InjectionException("expected one main(), found " + mains);
		}
		String renamed = MAIN.matcher(code).replaceAll("void " + PACK_MAIN + "()");
		int insertAt = 0;
		Matcher headerLine = HEADER_LINE.matcher(renamed);
		while (headerLine.find()) {
			insertAt = headerLine.end();
		}
		StringBuilder out = new StringBuilder();
		out.append(renamed, 0, insertAt);
		if (!header.isEmpty()) {
			out.append(insertAt == 0 ? "" : "\n").append("// ShaderInsert\n").append(String.join("\n", dedupe(header)))
				.append('\n');
		}
		out.append(renamed, insertAt, renamed.length());
		out.append("\n// ShaderInsert\n");
		for (String declaration : declarations) {
			out.append(declaration).append('\n');
		}
		for (String global : globals) {
			out.append(global).append('\n');
		}
		out.append("void main() {\n").append(body).append("\n    ").append(PACK_MAIN).append("();\n");
		for (String statement : indent(epilogue)) {
			out.append(statement).append('\n');
		}
		out.append("}\n");
		return out.toString();
	}

	private static List<String> dedupe(List<String> lines) {
		return List.copyOf(new LinkedHashSet<>(lines));
	}

	private static List<String> indent(List<String> lines) {
		return lines.stream().map(line -> "    " + line).toList();
	}

	/** {@code uniform mat4 a, name;}처럼 선언했는지. 선언 문장 하나 안에서만 찾는다 */
	/** 주입 코드가 쓰는 셰이더팩 uniform 중 셰이더팩이 선언하지 않은 것을 선언한다 */
	private static void declarePackUniforms(String pack, String used, List<String> header) {
		SymbolMapper.PACK_UNIFORMS.forEach((uniform, type) -> {
			if (containsIdentifier(used, uniform) && !declaresUniform(pack, uniform)) {
				header.add("uniform " + type + " " + uniform + ";");
			}
		});
	}

	private static boolean declaresUniform(String code, String name) {
		Matcher declaration = UNIFORM.matcher(code);
		while (declaration.find()) {
			if (containsIdentifier(declaration.group(1), name)) {
				return true;
			}
		}
		return false;
	}

	static boolean containsIdentifier(String code, String name) {
		return Pattern.compile("(?<![.\\w])" + Pattern.quote(name) + "\\b").matcher(code).find();
	}

	/** 입력 선언 줄({@code in}, {@code attribute})을 빼고 식별자를 바꾼다. 멤버 접근은 바꾸지 않는다. */
	static String renameOutsideInputDeclarations(String code, String from, String to) {
		StringBuilder out = new StringBuilder();
		for (String line : code.split("\n", -1)) {
			if (out.length() > 0) {
				out.append('\n');
			}
			// 대부분의 줄에는 바꿀 이름이 없다. 식별자 정규식은 이름이 있는 줄에만 돌린다.
			if (!line.contains(from) || INPUT_DECLARATION.matcher(line).find()) {
				out.append(line);
				continue;
			}
			Matcher matcher = IDENTIFIER.matcher(line);
			StringBuilder renamed = new StringBuilder();
			while (matcher.find()) {
				if (matcher.group().equals(from) && !afterDot(line, matcher.start())) {
					matcher.appendReplacement(renamed, Matcher.quoteReplacement(to));
				}
			}
			matcher.appendTail(renamed);
			out.append(renamed);
		}
		return out.toString();
	}

	private static boolean afterDot(String text, int index) {
		for (int i = index - 1; i >= 0; i--) {
			char c = text.charAt(i);
			if (!Character.isWhitespace(c)) {
				return c == '.';
			}
		}
		return false;
	}

	/** {@code read(sampler, coord, ...)} 호출의 두 번째 인자를 바꾼다. 괄호 깊이를 따라 인자 끝을 찾는다. */
	static String replaceTextureCoordinates(String code, String sampler, String replacement, int[] count) {
		Pattern call = Pattern.compile("\\b(" + String.join("|", TEXTURE_READS) + ")\\s*\\(\\s*" + Pattern.quote(sampler)
			+ "\\s*,");
		StringBuilder out = new StringBuilder();
		int position = 0;
		Matcher matcher = call.matcher(code);
		while (matcher.find(position)) {
			int start = matcher.end();
			int end = argumentEnd(code, start);
			if (end < 0) {
				break;
			}
			out.append(code, position, start).append(' ').append(replacement);
			position = end;
			count[0]++;
		}
		out.append(code, position, code.length());
		return out.toString();
	}

	/** {@code read(sampler, ...)} 호출 전체를 {@code function(...)}으로 감싼다. */
	static String wrapTextureReads(String code, String sampler, String function, int[] count) {
		Pattern call = Pattern.compile("\\b(" + String.join("|", TEXTURE_READS) + ")\\s*\\(\\s*" + Pattern.quote(sampler)
			+ "\\s*,");
		StringBuilder out = new StringBuilder();
		int position = 0;
		Matcher matcher = call.matcher(code);
		while (matcher.find(position)) {
			int end = matcher.end();
			while (end >= 0 && end < code.length() && code.charAt(end) != ')') {
				end = argumentEnd(code, end + (code.charAt(end) == ',' ? 1 : 0));
			}
			if (end < 0 || end >= code.length()) {
				break;
			}
			out.append(code, position, matcher.start()).append(function).append('(').append(code, matcher.start(), end + 1)
				.append(')');
			position = end + 1;
			count[0]++;
		}
		out.append(code, position, code.length());
		return out.toString();
	}

	/** {@code start}부터 시작하는 인자의 끝(최상위의 {@code ,} 또는 {@code )} 위치). 없으면 -1 */
	private static int argumentEnd(String code, int start) {
		int depth = 0;
		for (int i = start; i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '(' || c == '[') {
				depth++;
			} else if (c == ')' || c == ']') {
				if (depth == 0) {
					return i;
				}
				depth--;
			} else if (c == ',' && depth == 0) {
				return i;
			}
		}
		return -1;
	}

	/** 효과를 넣을 단계별 셰이더팩 블록 텍스처 이름. 선언이 없으면 {@code gtexture}를 쓰고 선언이 필요하다고 표시한다 */
	public record Samplers(String vertex, boolean declareVertex, String fragment, boolean declareFragment) {
		public static Samplers of(String vertexSource, @Nullable String fragmentSource) {
			String vertex = albedoSampler(vertexSource);
			String fragment = fragmentSource == null ? null : albedoSampler(fragmentSource);
			return new Samplers(vertex == null ? "gtexture" : vertex, vertex == null,
				fragment == null ? "gtexture" : fragment, fragment == null);
		}
	}
}
