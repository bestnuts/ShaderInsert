package com.bestnuts.shaderinsert.resource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 바닐라 셰이더 컴파일러(shaderc + GL_GOOGLE_include_directive)와 같은 규칙으로 {@code #include}를 펼친다.
 * <ul>
 *   <li>{@code <...>}와 {@code "..."} 모두 이름을 Identifier로 읽는다(상대 경로 없음, 네임스페이스 생략 시 minecraft).
 *       {@code minecraft:fx/a.glsl}은 {@code shaders/include/fx/a.glsl} 리소스다.</li>
 *   <li>조건부 컴파일은 아직 평가하지 않으므로 모든 {@code #include}를 펼친다. 실제 분기는 다음 단계의 define 전처리가 정한다.</li>
 *   <li>찾을 수 없는 파일은 {@code #error}로 바꾼다. 비활성 분기 안이면 전처리에서 무시되고, 활성 분기면 shaderc처럼 실패한다.</li>
 *   <li>순환 include는 펼치지 않는다. 순환이 있는 팩은 include guard에 기대고 있으므로, 다시 들어가는 쪽은 어차피 비어 있다.</li>
 * </ul>
 */
public final class IncludeExpander {
	private IncludeExpander() {
	}

	private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s*[<\"]([^>\"]*)[>\"].*$");
	private static final String DEFAULT_NAMESPACE = "minecraft";
	static final int MAX_DEPTH = 64;

	/**
	 * @param text     펼친 소스
	 * @param included 펼친 include 이름 (처음 나온 순서)
	 * @param missing  찾지 못한 include 이름
	 * @param cycles   순환이라 펼치지 않은 include 이름
	 */
	public record Expanded(String text, List<String> included, List<String> missing, List<String> cycles) {
		public boolean complete() {
			return missing.isEmpty();
		}
	}

	/**
	 * @param lookup include 이름(예: {@code minecraft:fx/a.glsl})으로 소스를 찾는다. 없으면 null.
	 */
	public static Expanded expand(String source, Function<String, String> lookup) {
		State state = new State(lookup);
		StringBuilder out = new StringBuilder(source.length() * 2);
		state.append(out, source);
		return new Expanded(out.toString(), List.copyOf(state.included), List.copyOf(state.missing),
			List.copyOf(state.cycles));
	}

	/** 줄바꿈 차이만으로 다른 파일로 보지 않도록 LF로 맞춘다. */
	public static String normalizeNewlines(String source) {
		return source.replace("\r\n", "\n").replace('\r', '\n');
	}

	/** include 지시문의 이름을 바닐라와 같은 Identifier 문자열로 바꾼다. */
	static String normalizeName(String name) {
		String trimmed = name.trim();
		return trimmed.indexOf(':') >= 0 ? trimmed : DEFAULT_NAMESPACE + ":" + trimmed;
	}

	private static final class State {
		final Function<String, String> lookup;
		final Deque<String> stack = new ArrayDeque<>();
		final Set<String> included = new LinkedHashSet<>();
		final Set<String> missing = new LinkedHashSet<>();
		final Set<String> cycles = new LinkedHashSet<>();

		State(Function<String, String> lookup) {
			this.lookup = lookup;
		}

		void append(StringBuilder out, String source) {
			for (String line : source.split("\n", -1)) {
				Matcher matcher = INCLUDE.matcher(line);
				if (!matcher.matches()) {
					out.append(line).append('\n');
					continue;
				}
				String name = normalizeName(matcher.group(1));
				if (stack.contains(name) || stack.size() >= MAX_DEPTH) {
					cycles.add(name);
					out.append("// shaderinsert: skipped recursive include <").append(name).append(">\n");
					continue;
				}
				String body = lookup.apply(name);
				if (body == null) {
					missing.add(name);
					out.append("#error shaderinsert: missing include <").append(name).append(">\n");
					continue;
				}
				included.add(name);
				out.append("// shaderinsert: begin include <").append(name).append(">\n");
				stack.push(name);
				append(out, normalizeNewlines(body));
				if (out.charAt(out.length() - 1) != '\n') {
					out.append('\n');
				}
				stack.pop();
				out.append("// shaderinsert: end include <").append(name).append(">\n");
			}
			// split은 마지막 줄 뒤에 빈 조각을 남긴다. 원문 끝의 줄바꿈 수를 그대로 두도록 하나를 되돌린다.
			out.setLength(out.length() - 1);
		}
	}
}
