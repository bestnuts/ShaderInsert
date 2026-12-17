package com.bestnuts.shaderinsert.resource;

import com.google.gson.JsonElement;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * 리소스 리로드 한 번의 스캔 결과.
 *
 * @param overrides 바닐라와 다른 셰이더 파일 (위치 순)
 * @param includes  include 파일의 적용 소스와 바닐라 소스. 효과 비교 전에 양쪽을 같은 규칙으로 펼치는 데 쓴다.
 * @param manifests 리소스팩별 {@code assets/shaderinsert/inject.json} (낮은 우선순위부터). 스키마는 아직 정하지 않았다.
 * @param unchanged 바닐라와 같은 minecraft 네임스페이스 셰이더 파일의 소스. 버텍스와 프래그먼트 중 한쪽만 바뀐 파이프라인을
 *                  비교할 때 바뀌지 않은 쪽으로 쓴다.
 */
public record ShaderScanResult(List<ShaderOverride> overrides, ShaderIncludes includes,
	Map<String, JsonElement> manifests, Map<Identifier, String> unchanged) {
	public static final ShaderScanResult EMPTY = new ShaderScanResult(List.of(), ShaderIncludes.EMPTY, Map.of(), Map.of());

	/**
	 * 바뀐 셰이더 파일의 리소스팩 쪽과 바닐라 쪽을 각각 include까지 펼친다.
	 * 바닐라에 없는 파일(ADDED)이면 vanilla는 null이다.
	 */
	public ExpandedPair expand(ShaderOverride override) {
		IncludeExpander.Expanded effective = includes.expandEffective(override.source());
		IncludeExpander.Expanded vanilla = override.vanillaSource() == null ? null
			: includes.expandVanilla(override.vanillaSource());
		return new ExpandedPair(override, effective, vanilla);
	}

	public record ExpandedPair(ShaderOverride override, IncludeExpander.Expanded effective,
		IncludeExpander.@Nullable Expanded vanilla) {
	}

	public List<ShaderOverride> modified() {
		return overrides.stream().filter(o -> o.kind() == ShaderOverride.Kind.MODIFIED).toList();
	}

	public @Nullable ShaderOverride find(Identifier location) {
		for (ShaderOverride override : overrides) {
			if (override.location().equals(location)) {
				return override;
			}
		}
		return null;
	}
}
