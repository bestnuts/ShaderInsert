package com.bestnuts.shaderinsert.effect;

/**
 * 효과를 셰이더팩 프로그램에 넣는 지점. 자세한 주입 방식은 docs/design-b.md 3.2의 hook 표를 따른다.
 */
public enum Hook {
	/** 정점 입력을 다른 값으로 바꾼다. 셰이더팩의 입력 참조를 대체 값으로 바꿔 넣는다. */
	VS_INPUT,
	/** 리소스팩 코드가 단계 사이로 넘기는 값. location 없이 {@code si_} 이름으로 넘긴다. */
	VS_VARYING,
	/** 텍스처를 읽기 전에 좌표를 다시 계산한다. 셰이더팩의 텍스처 좌표 인자를 대체 값으로 바꾼다. */
	FS_UV,
	/** 조건부 discard. 프래그먼트 {@code main()} 맨 앞에 넣는다. */
	FS_DISCARD,
	/**
	 * 리소스팩이 클립 좌표를 직접 만든다(화면 가장자리 마커 등). 셰이더팩 {@code main()} 뒤에서, 효과가 만든 클립 좌표가
	 * 바닐라 기본 식과 다를 때만 셰이더팩 깊이 규약으로 바꿔 {@code gl_Position}을 덮어쓴다. 그림자 패스에는 넣지 않는다.
	 */
	VS_CLIP,
	/**
	 * 텍스처를 읽은 뒤 색을 바꾼다(리소스팩 아이템의 애니메이션 효과). 효과 함수 {@code si_shaderinsertAlbedo(vec4)}가 색을 모두 만들고,
	 * 셰이더팩의 블록 텍스처 읽기를 그 함수로 감싼다. 셰이더팩이 곱하는 정점 색은 버텍스에서 흰색으로 바꾼다.
	 */
	FS_ALBEDO,
	/**
	 * 리소스팩 버텍스 {@code main()}이 표식 조건에서 일찍 돌아가며 결과를 통째로 정하는 경우(서버 팩 text의 글자 효과, 폭죽 판,
	 * 대체 글자 숨김). 리소스팩 버텍스 {@code main()} 전체를 함수로 옮겨 셰이더팩 {@code main()} 앞에서 실행하고, 일찍 돌아간 정점에
	 * 덮어쓰기 표시(flat varying)를 남긴다. 클립 좌표는 {@link #VS_CLIP}과 같은 방식으로 덮어쓰고, 표시된 정점의 색은 흰색으로 둔다.
	 */
	VS_OVERRIDE,
	/**
	 * {@link #VS_OVERRIDE}로 표시된 픽셀은 리소스팩 프래그먼트 {@code main()} 전체를 실행한 색을 셰이더팩 albedo로 쓴다.
	 * 셰이더팩의 블록 텍스처 읽기를 {@code si_shaderinsertOverrideAlbedo(vec4)}로 감싼다. 조명과 안개는 셰이더팩이 한다.
	 */
	FS_OVERRIDE
}
