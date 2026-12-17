package com.bestnuts.shaderinsert.effect;

import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 버텍스와 프래그먼트 한 쌍에서 뽑은 효과.
 *
 * @param vertex       버텍스 단계 효과
 * @param fragment     프래그먼트 단계 효과
 * @param varyings     효과 코드가 단계 사이로 넘기는 값
 * @param unclassified 분류하지 못해 주입하지 않는 차이. 로그로만 남기고 필요하면 매니페스트로 보완한다
 * @param dropped      쓰이지 않아 버린 리소스팩 코드(예: 버린 효과만 읽는 varying 쓰기)
 * @param withoutClip  {@link Hook#VS_CLIP}이 있으면 그것을 빼고 뽑은 효과. 그림자 패스와, 클립 효과를 매핑할 수 없을 때 쓴다.
 *                     없으면 null
 */
public record ProgramEffects(StageEffects vertex, StageEffects fragment, List<Varying> varyings,
							 List<String> unclassified, List<String> dropped, @Nullable ProgramEffects withoutClip) {
	public ProgramEffects(StageEffects vertex, StageEffects fragment, List<Varying> varyings,
						  List<String> unclassified, List<String> dropped) {
		this(vertex, fragment, varyings, unclassified, dropped, null);
	}

	public ProgramEffects withWithoutClip(ProgramEffects base) {
		return new ProgramEffects(vertex, fragment, varyings, unclassified, dropped, base);
	}

	public Set<Hook> hooks() {
		Set<Hook> hooks = EnumSet.noneOf(Hook.class);
		hooks.addAll(vertex.hooks());
		hooks.addAll(fragment.hooks());
		return hooks;
	}

	public boolean isEmpty() {
		return vertex.isEmpty() && fragment.isEmpty();
	}
}
