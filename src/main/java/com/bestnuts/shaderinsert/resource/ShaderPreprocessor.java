package com.bestnuts.shaderinsert.resource;

import org.anarres.cpp.DefaultPreprocessorListener;
import org.anarres.cpp.LexerException;
import org.anarres.cpp.Preprocessor;
import org.anarres.cpp.Source;
import org.anarres.cpp.StringLexerSource;
import org.anarres.cpp.Token;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * include를 펼친 셰이더 소스의 조건부 컴파일과 매크로를 평가한다.
 * <p>
 * 리소스팩 쪽과 바닐라 쪽에 같은 매크로를 넣어야 diff가 실제 효과만 남는다. 매크로는 26.4 바닐라 컴파일러와 같게
 * 파이프라인 define 값({@code #define NAME VALUE}), 플래그({@code #define NAME}), 장치별 {@code RENDERPEARL_*}로 만든다.
 * <p>
 * jcpp는 GLSL의 {@code #version}, {@code #extension}을 모르므로, Iris처럼 전처리 전에 다른 줄로 숨겼다가 되돌린다.
 * 비활성 분기 안의 {@code #extension}은 함께 사라진다. 주석은 남기지 않는다(AST diff에 필요 없음).
 */
public final class ShaderPreprocessor {
	private ShaderPreprocessor() {
	}

	private static final Pattern DIRECTIVE = Pattern.compile("(?m)^[ \\t]*#[ \\t]*(version|extension)\\b(.*)$");
	private static final String MARKER = "__shaderinsert_directive_";
	private static final Pattern RESTORE = Pattern.compile("(?m)^[ \\t]*" + MARKER + "(version|extension)__(.*)$");

	/**
	 * @param text   전처리 결과. 실패하면 null
	 * @param errors {@code #error}와 전처리 오류 메시지. 비어 있지 않으면 바닐라 컴파일러도 실패할 소스다
	 */
	public record Result(String text, List<String> errors) {
		public boolean ok() {
			return text != null && errors.isEmpty();
		}
	}

	public static Result preprocess(String source, Map<String, String> macros) {
		List<String> errors = new ArrayList<>();
		String hidden = hideDirectives(IncludeExpander.normalizeNewlines(source));
		StringBuilder out = new StringBuilder(hidden.length());
		try (Preprocessor preprocessor = new Preprocessor()) {
			preprocessor.setListener(new DefaultPreprocessorListener() {
				@Override
				public void handleError(Source source, int line, int column, String msg) {
					errors.add(line + ":" + column + ": " + msg);
				}

				@Override
				public void handleWarning(Source source, int line, int column, String msg) {
					// 바닐라 컴파일러도 경고로는 실패하지 않는다.
				}
			});
			for (Map.Entry<String, String> macro : macros.entrySet()) {
				preprocessor.addMacro(macro.getKey(), macro.getValue());
			}
			preprocessor.addInput(new StringLexerSource(hidden, true));
			for (Token token = preprocessor.token(); token.getType() != Token.EOF; token = preprocessor.token()) {
				out.append(token.getText());
			}
		} catch (IOException | LexerException | RuntimeException e) {
			errors.add("preprocessing failed: " + e.getMessage());
			return new Result(null, List.copyOf(errors));
		}
		return new Result(restoreDirectives(out.toString()), List.copyOf(errors));
	}

	static String hideDirectives(String source) {
		Matcher matcher = DIRECTIVE.matcher(source);
		StringBuilder out = new StringBuilder(source.length());
		while (matcher.find()) {
			matcher.appendReplacement(out, Matcher.quoteReplacement(MARKER + matcher.group(1) + "__" + matcher.group(2)));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	static String restoreDirectives(String text) {
		Matcher matcher = RESTORE.matcher(text);
		StringBuilder out = new StringBuilder(text.length());
		while (matcher.find()) {
			matcher.appendReplacement(out, Matcher.quoteReplacement("#" + matcher.group(1) + matcher.group(2)));
		}
		matcher.appendTail(out);
		return out.toString();
	}
}
