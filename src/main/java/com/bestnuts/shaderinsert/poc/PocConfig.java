package com.bestnuts.shaderinsert.poc;

import com.mojang.blaze3d.pipeline.RenderPipeline;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * PoC 전용 설정. 나중에 리소스팩 스캔 결과(ResourceScanner)로 대체된다.
 * <p>
 * 대상 파이프라인은 JVM 옵션 {@code -Dshaderinsert.poc.targets=entity_cutout,item_cutout}으로 바꿀 수 있다.
 * 값은 파이프라인 ID 경로의 마지막 구간과 비교한다 (예: {@code minecraft:pipeline/entity_cutout}).
 * 26.4의 OIT 변형 접두사({@code oit_<stage>_})는 무시한다.
 * <p>
 * {@code -Dshaderinsert.poc.logPipelines=true}이면 Iris가 덮어쓰는 파이프라인 ID와 키를 처음 한 번씩 로그로 남긴다.
 */
public final class PocConfig {
	private static final List<String> TARGETS = Arrays.stream(
			System.getProperty("shaderinsert.poc.targets", "entity_cutout").split(","))
		.map(String::trim)
		.filter(s -> !s.isEmpty())
		.toList();

	public static final boolean LOG_PIPELINES = Boolean.getBoolean("shaderinsert.poc.logPipelines");
	private static final Pattern OIT_PREFIX = Pattern.compile("^oit_[a-z0-9]+_");

	private static final Map<RenderPipeline, Boolean> CACHE = new IdentityHashMap<>();

	private PocConfig() {
	}

	public static List<String> targets() {
		return TARGETS;
	}

	public static boolean isTarget(RenderPipeline pipeline) {
		Boolean cached = CACHE.get(pipeline);
		if (cached == null) {
			String path = pipeline.getLocation().getPath();
			String last = OIT_PREFIX.matcher(path.substring(path.lastIndexOf('/') + 1)).replaceFirst("");
			cached = TARGETS.contains(last);
			CACHE.put(pipeline, cached);
		}
		return cached;
	}
}
