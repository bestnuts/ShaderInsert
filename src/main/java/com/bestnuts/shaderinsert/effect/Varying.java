package com.bestnuts.shaderinsert.effect;

import org.jetbrains.annotations.Nullable;

/**
 * 버텍스에서 프래그먼트로 넘겨야 하는 값.
 * <p>
 * 26.4 셰이더는 varying을 {@code layout(location = N)}으로 짝짓는다. 셰이더팩 varying과 번호가 겹칠 수 있으므로
 * 주입할 때는 location을 지우고 이름으로만 잇는다. 그래서 단계별 이름을 따로 기록한다.
 *
 * @param vertexName   버텍스 셰이더의 out 이름
 * @param fragmentName 프래그먼트 셰이더의 in 이름. 프래그먼트가 읽지 않으면 null
 * @param qualifiers   location과 in/out을 뺀 한정자(예: {@code flat}). 없으면 빈 문자열
 * @param type         타입 이름
 * @param array        배열 지정자(예: {@code [4]}). 없으면 빈 문자열
 * @param added        바닐라에 없던 varying이면 true. false면 바닐라 varying을 효과 코드가 읽어서 함께 넘기는 것이다
 */
public record Varying(String vertexName, @Nullable String fragmentName, String qualifiers, String type, String array,
					  boolean added) {
}
