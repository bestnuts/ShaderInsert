package com.bestnuts.shaderinsert.effect;

import java.util.ArrayList;
import java.util.List;

/**
 * 파싱 전에 큰 최상위 함수의 본문을 표식 호출 하나로 바꾼다.
 * <p>
 * 리소스팩 셰이더에는 글꼴 비트맵을 if 트리로 펼친 수천 줄짜리 함수가 있어서 파싱이 추출 시간의 대부분을 차지한다.
 * 추출기는 함수 본문을 분류에 쓰지 않는다. 쓰는 것은 다음뿐이고, 본문을 바꿔도 결과가 같다.
 * <ul>
 *   <li>전역 텍스트(효과에 넣을 코드, 의존성, vanilla 비교): {@link EffectExtractor}가 원문을 되돌려 쓴다.</li>
 *   <li>out 매개변수: 프로토타입에서 읽으므로 남는다.</li>
 *   <li>조건 함수({@code Guard})와 정사영 도우미: 문장 한두 개짜리 함수만 해당하므로 큰 함수는 원래도 아니다.</li>
 * </ul>
 * 원문은 주석과 전처리 줄을 건너뛰며 중괄호 깊이로 나눈다. 최상위 {@code )} 바로 뒤의 {@code {}만 함수 본문으로 본다.
 */
final class LargeFunctions {
	/** 생략한 본문 대신 넣는 문장의 함수 이름 */
	static final String MARKER = "si_elidedBody";
	/** 이보다 긴 본문(문자 수)만 생략한다. 서버 팩 entity, item의 함수는 모두 이보다 훨씬 작다 */
	static final int THRESHOLD = 16 * 1024;

	/** @param bodies 생략한 본문 원문({@code {}부터 {@code }}까지), 원문에 나온 순서 */
	record Result(String source, List<String> bodies) {
	}

	private LargeFunctions() {
	}

	static Result elide(String source) {
		return elide(source, THRESHOLD);
	}

	static Result elide(String source, int threshold) {
		List<String> bodies = new ArrayList<>();
		StringBuilder out = null;
		int copied = 0;
		int depth = 0;
		int open = -1;
		int length = source.length();
		boolean lineStart = true;
		for (int i = 0; i < length; i++) {
			char c = source.charAt(i);
			if (c == '/' && i + 1 < length && source.charAt(i + 1) == '/') {
				i = lineEnd(source, i) - 1;
				continue;
			}
			if (c == '/' && i + 1 < length && source.charAt(i + 1) == '*') {
				int end = source.indexOf("*/", i + 2);
				i = end < 0 ? length : end + 1;
				continue;
			}
			if (c == '\n') {
				lineStart = true;
				continue;
			}
			if (lineStart && c == '#') {
				i = lineEnd(source, i) - 1;
				continue;
			}
			if (!Character.isWhitespace(c)) {
				lineStart = false;
			}
			if (c == '{') {
				if (depth == 0 && previousSignificant(source, i) == ')') {
					open = i;
				}
				depth++;
			} else if (c == '}') {
				depth--;
				if (depth == 0 && open >= 0) {
					int close = i + 1;
					if (close - open > threshold && !"main".equals(functionName(source, open))) {
						if (out == null) {
							out = new StringBuilder(length);
						}
						bodies.add(source.substring(open, close));
						out.append(source, copied, open).append("{ ").append(MARKER).append("(); }");
						copied = close;
					}
					open = -1;
				}
			}
		}
		if (out == null) {
			return new Result(source, List.of());
		}
		out.append(source, copied, length);
		return new Result(out.toString(), List.copyOf(bodies));
	}

	private static int lineEnd(String source, int from) {
		int end = source.indexOf('\n', from);
		return end < 0 ? source.length() : end;
	}

	private static char previousSignificant(String source, int before) {
		for (int i = before - 1; i >= 0; i--) {
			char c = source.charAt(i);
			if (!Character.isWhitespace(c)) {
				return c;
			}
		}
		return 0;
	}

	/** 본문 여는 중괄호 앞 매개변수 목록 바로 앞의 이름. 찾지 못하면 빈 문자열 */
	private static String functionName(String source, int open) {
		int i = open - 1;
		while (i >= 0 && source.charAt(i) != ')') {
			i--;
		}
		int parens = 0;
		for (; i >= 0; i--) {
			char c = source.charAt(i);
			if (c == ')') {
				parens++;
			} else if (c == '(' && --parens == 0) {
				break;
			}
		}
		int end = i - 1;
		while (end >= 0 && Character.isWhitespace(source.charAt(end))) {
			end--;
		}
		int start = end;
		while (start >= 0 && (Character.isLetterOrDigit(source.charAt(start)) || source.charAt(start) == '_')) {
			start--;
		}
		return end < 0 ? "" : source.substring(start + 1, end + 1);
	}
}
