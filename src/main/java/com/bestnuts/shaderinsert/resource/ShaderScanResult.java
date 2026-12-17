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
 * @param manifests 리소스팩별 {@code assets/shaderinsert/inject.json} (낮은 우선순위부터). 스키마는 아직 정하지 않았다.
 */
public record ShaderScanResult(List<ShaderOverride> overrides, Map<String, JsonElement> manifests) {
	public static final ShaderScanResult EMPTY = new ShaderScanResult(List.of(), Map.of());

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
