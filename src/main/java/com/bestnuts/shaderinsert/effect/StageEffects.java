package com.bestnuts.shaderinsert.effect;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 한 셰이더 단계에서 뽑은 효과. 코드는 모두 리소스팩(바닐라) 심볼 이름 그대로이고, 셰이더팩 이름으로 바꾸는 것은 SymbolMapper가 한다.
 *
 * @param globals           효과 코드가 쓰는 전역 선언(함수, 상수, 구조체). 리소스팩 소스 순서
 * @param prologue          {@code main()} 맨 앞에 넣을 문장. 리소스팩 소스 순서
 * @param inputReplacements {@link Hook#VS_INPUT}: 바닐라 정점 입력 이름 → 대체 값을 담은 지역 변수 이름
 * @param uvReplacement     {@link Hook#FS_UV}: 새 텍스처 좌표를 담은 지역 변수 이름. 없으면 null
 * @param externals         효과 코드가 읽는 바닐라 uniform, sampler, 정점 입력 이름
 * @param hooks             이 단계에서 쓰는 hook
 * @param clipDefault       {@link Hook#VS_CLIP}: 바닐라가 {@code gl_Position}에 넣는 식(효과의 입력 대체 이름으로 바꾼 것).
 *                          효과 코드는 {@code gl_Position}에 클립 좌표를 쓰고, 이 값과 다를 때만 셰이더팩 값을 덮어쓴다. 없으면 null
 */
public record StageEffects(List<String> globals, List<String> prologue, Map<String, String> inputReplacements,
						   @Nullable String uvReplacement, Set<String> externals, Set<Hook> hooks, @Nullable String clipDefault) {
	public static final StageEffects EMPTY = new StageEffects(List.of(), List.of(), Map.of(), null, Set.of(), Set.of());

	public StageEffects(List<String> globals, List<String> prologue, Map<String, String> inputReplacements,
						@Nullable String uvReplacement, Set<String> externals, Set<Hook> hooks) {
		this(globals, prologue, inputReplacements, uvReplacement, externals, hooks, null);
	}

	public boolean isEmpty() {
		return hooks.isEmpty();
	}
}
