package com.bestnuts.shaderinsert.resource;

import java.util.Map;

/**
 * include 파일 소스. 키는 include 이름(예: {@code minecraft:fx/a.glsl}), 값은 LF로 정규화한 소스다.
 *
 * @param effective 리소스팩 스택에서 실제로 적용되는 소스
 * @param vanilla   바닐라 팩의 소스
 */
public record ShaderIncludes(Map<String, String> effective, Map<String, String> vanilla) {
	public static final ShaderIncludes EMPTY = new ShaderIncludes(Map.of(), Map.of());

	public IncludeExpander.Expanded expandEffective(String source) {
		return IncludeExpander.expand(source, effective::get);
	}

	public IncludeExpander.Expanded expandVanilla(String source) {
		return IncludeExpander.expand(source, vanilla::get);
	}
}
