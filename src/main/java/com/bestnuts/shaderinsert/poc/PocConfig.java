package com.bestnuts.shaderinsert.poc;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * PoC 전용 설정. 나중에 리소스팩 스캔 결과(ResourceScanner)로 대체된다.
 * <p>
 * 값은 다음 순서로 정한다: {@code config/shaderinsert-poc.properties} 파일, JVM 시스템 속성, 기본값.
 * 파일이 없으면 기본값으로 만든다(JVM 인자를 넣을 수 없는 런처용).
 * <ul>
 *   <li>{@code targets}: 대상 파이프라인 필터. 파이프라인 ID 경로의 마지막 구간과 비교한다
 *       (예: {@code minecraft:pipeline/entity_cutout}). 26.4의 OIT 변형 접두사({@code oit_<stage>_})는 무시한다.
 *       {@code *}(기본값)이면 모든 파이프라인이다. {@code inject=effects}에서는 이 중 리소스팩 효과가 있는 것만 바꾼다.</li>
 *   <li>{@code logPipelines}: Iris가 덮어쓰는 파이프라인 ID와 키를 처음 한 번씩 로그로 남긴다.</li>
 *   <li>{@code probe}: 위험 확인용 시험 코드를 함께 주입한다({@link PocInjector}). location 없는 {@code flat int}/{@code vec4}
 *       varying과 정점 셰이더의 텍스처 읽기가 백엔드에서 동작하는지 화면 색으로 판정한다.</li>
 * </ul>
 */
public final class PocConfig {
	private static final String FILE_NAME = "shaderinsert-poc.properties";
	private static final String KEY_TARGETS = "targets";
	private static final String KEY_LOG_PIPELINES = "logPipelines";
	private static final String KEY_PROBE = "probe";
	private static final String KEY_INJECT = "inject";
	private static final String ALL = "*";
	private static final Pattern OIT_PREFIX = Pattern.compile("^oit_[a-z0-9]+_");

	private static final Properties FILE = load();

	private static final List<String> TARGETS = Arrays.stream(
			value(KEY_TARGETS, ALL).split(","))
		.map(String::trim)
		.filter(s -> !s.isEmpty())
		.toList();

	public static final boolean LOG_PIPELINES = Boolean.parseBoolean(value(KEY_LOG_PIPELINES, "false"));
	public static final boolean PROBE = Boolean.parseBoolean(value(KEY_PROBE, "false"));
	/** true: 리소스팩에서 뽑은 효과를 주입한다. false: PoC 하드코딩 주입(물결, 틴트, probe) */
	public static final boolean INJECT_EFFECTS = !"poc".equalsIgnoreCase(value(KEY_INJECT, "effects"));

	private static final Map<RenderPipeline, Boolean> CACHE = new IdentityHashMap<>();

	private PocConfig() {
	}

	public static List<String> targets() {
		return TARGETS;
	}

	public static String describe() {
		return "targets=" + TARGETS + ", inject=" + (INJECT_EFFECTS ? "effects" : "poc") + ", logPipelines=" + LOG_PIPELINES
			+ ", probe=" + PROBE;
	}

	public static boolean isTarget(RenderPipeline pipeline) {
		Boolean cached = CACHE.get(pipeline);
		if (cached == null) {
			String path = pipeline.getLocation().getPath();
			String last = OIT_PREFIX.matcher(path.substring(path.lastIndexOf('/') + 1)).replaceFirst("");
			cached = TARGETS.contains(ALL) || TARGETS.contains(last);
			CACHE.put(pipeline, cached);
		}
		return cached;
	}

	private static String value(String key, String fallback) {
		String fromFile = FILE.getProperty(key);
		if (fromFile != null && !fromFile.isBlank()) {
			return fromFile.trim();
		}
		return System.getProperty("shaderinsert.poc." + key, fallback);
	}

	private static Properties load() {
		Properties properties = new Properties();
		Path path = FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
		try {
			if (Files.exists(path)) {
				try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
					properties.load(reader);
				}
			} else {
				writeDefault(path);
			}
		} catch (IOException e) {
			ShaderInsertClient.LOGGER.warn("Could not read {}; using defaults", path, e);
		}
		return properties;
	}

	private static void writeDefault(Path path) throws IOException {
		Files.createDirectories(path.getParent());
		try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
			writer.write("""
				# ShaderInsert PoC settings. Restart the game after editing.
				# Pipeline filter (last segment of the pipeline id, comma separated, * for all).
				# With inject=effects only the filtered pipelines that use resource pack shader effects are replaced.
				# Leave empty to fall back to -Dshaderinsert.poc.targets or the default (*).
				targets=
				# true: log every pipeline Iris overrides together with its ShaderKey (once each).
				logPipelines=false
				# true: also inject the risk probe (flat int / vec4 varyings without location, texture read in the vertex shader).
				# Targets turn solid blue when both work, solid red when the vertex texture read returns 0, and stay unchanged if compilation fails.
				probe=false
				# effects: inject the effects extracted from resource pack shaders. poc: hard-coded PoC injection (wave, tint, probe).
				inject=effects
				""");
		}
	}
}
