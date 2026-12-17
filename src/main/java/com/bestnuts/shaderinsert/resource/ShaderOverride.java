package com.bestnuts.shaderinsert.resource;

import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

/**
 * 리소스팩이 바꾼 셰이더 파일 하나.
 *
 * @param location      리소스 위치 (예: {@code minecraft:shaders/core/entity.vsh})
 * @param kind          바닐라 대비 상태
 * @param packId        최종 적용되는(가장 위) 리소스팩
 * @param source        최종 적용되는 소스 (줄바꿈은 LF로 정규화)
 * @param vanillaSource 바닐라 원본. 바닐라에 없는 파일이면 null
 */
public record ShaderOverride(Identifier location, Kind kind, String packId, String source,
	@Nullable String vanillaSource) {

	public enum Kind {
		/** 바닐라에도 있는 파일을 다른 내용으로 덮어썼다. */
		MODIFIED,
		/** 바닐라에 없는 파일이다. 이전 버전 이름이거나 include로만 쓰이는 파일일 수 있다. */
		ADDED
	}

	public boolean isInclude() {
		return location.getPath().startsWith("shaders/include/");
	}
}
