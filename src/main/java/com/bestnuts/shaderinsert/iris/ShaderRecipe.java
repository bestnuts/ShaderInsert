package com.bestnuts.shaderinsert.iris;

import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.programs.ShaderSupplier;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import org.jetbrains.annotations.Nullable;

/**
 * Iris가 ShaderCreator에 넘긴 호출 하나를 기록한 것.
 * {@link #replay}로 소스만 바꿔 같은 조건으로 다시 호출하면, Iris의 디렉티브, uniform, 블렌드 설정을 그대로 따르는
 * 변형 프로그램을 얻는다.
 *
 * @param name   Iris가 붙인 프로그램 이름. WorldRenderTargets 등록 키로 쓰이므로 변형은 다른 이름으로 replay해야 한다.
 * @param source 셰이더팩 프로그램 소스. 합성 폴백({@link Kind#FALLBACK}, {@link Kind#FALLBACK_SHADOW})이면 null이다.
 */
public record ShaderRecipe(ShaderKey key, Kind kind, String name, @Nullable ProgramSource source, Replayer replayer) {
	public enum Kind {
		/** ShaderCreator.create: 셰이더팩 gbuffers 프로그램 */
		PROGRAM,
		/** ShaderCreator.createShadow: 셰이더팩 shadow 프로그램 */
		SHADOW,
		/** ShaderCreator.createFallback: 셰이더팩에 프로그램이 없어 Iris가 합성한 소스 */
		FALLBACK,
		/** ShaderCreator.createFallbackShadow */
		FALLBACK_SHADOW;

		public boolean isShadow() {
			return this == SHADOW || this == FALLBACK_SHADOW;
		}

		public boolean isSynthesized() {
			return this == FALLBACK || this == FALLBACK_SHADOW;
		}
	}

	@FunctionalInterface
	public interface Replayer {
		/**
		 * @param name   변형 프로그램 이름 (원본과 달라야 한다)
		 * @param source 바꾼 소스. 합성 폴백이면 무시된다.
		 */
		ShaderSupplier replay(String name, @Nullable ProgramSource source) throws Exception;
	}

	public String describe() {
		return source != null ? source.getName() : "<synthesized " + key + ">";
	}
}
