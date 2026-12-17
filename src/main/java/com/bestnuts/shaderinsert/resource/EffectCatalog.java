package com.bestnuts.shaderinsert.resource;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.bestnuts.shaderinsert.effect.EffectExtractor;
import com.bestnuts.shaderinsert.effect.ProgramEffects;
import com.bestnuts.shaderinsert.effect.StageEffects;
import com.bestnuts.shaderinsert.effect.SymbolMapper;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 파이프라인별 리소스팩 효과를 뽑아 둔다.
 * <p>
 * 파이프라인의 버텍스, 프래그먼트 셰이더 중 하나라도 리소스팩이 바꿨으면, 양쪽을 include 펼치기와 그 파이프라인의 define으로
 * 전처리한 뒤 {@link EffectExtractor}로 비교한다. 같은 셰이더 쌍과 매크로 조합은 한 번만 계산한다.
 * 이 캐시는 스캔 결과 단위라 리소스 리로드로 스캔 결과가 바뀌면 비운다.
 * <p>
 * 추출(파싱과 비교)은 전처리 결과가 같으면 결과도 같으므로, 전처리된 소스 네 개를 키로 한 캐시를 따로 둔다.
 * 이 캐시는 스캔이 바뀌어도 유지해서, 매크로만 다르고 결과 소스가 같은 파이프라인과 같은 서버에 다시 들어갈 때의 추출을 건너뛴다.
 * glsl-transformer는 스레드 간 공유 상태가 있어 Iris 변환과 동시에 돌릴 수 없으므로 추출은 렌더 스레드에서 한다.
 */
public final class EffectCatalog {
	private EffectCatalog() {
	}

	/** 한 파이프라인의 추출 결과. 실패하면 effects는 null이고 error에 원인이 있다. */
	public record Outcome(Identifier vertex, Identifier fragment, @Nullable ProgramEffects effects, @Nullable String error,
						  long nanos, boolean reused) {
	}

	/** 전처리된 바닐라와 팩의 버텍스, 프래그먼트 소스 */
	private record Texts(String vanillaVertex, String packVertex, String vanillaFragment, String packFragment) {
	}

	/** 추출 결과 또는 실패 원인 */
	private record Extracted(@Nullable ProgramEffects effects, @Nullable String error) {
	}

	private static final int MAX_EXTRACTED = 256;

	private record Key(Identifier vertex, Identifier fragment, Map<String, String> macros) {
	}

	private static final Object LOCK = new Object();
	private static ShaderScanResult cachedFor = ShaderScanResult.EMPTY;
	private static final Map<Key, Outcome> CACHE = new HashMap<>();
	private static final Map<Texts, Extracted> EXTRACTED = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Texts, Extracted> eldest) {
			return size() > MAX_EXTRACTED;
		}
	};

	/**
	 * 파이프라인이 쓰는 셰이더를 리소스팩이 바꾸지 않았으면 null. 결과는 스캔 결과가 바뀔 때까지 캐시된다.
	 */
	public static @Nullable Outcome resolve(RenderPipeline pipeline) {
		ShaderScanResult scan = ResourceScanner.latest();
		Identifier vertex = pipeline.getShaders().get(ShaderType.VERTEX);
		Identifier fragment = pipeline.getShaders().get(ShaderType.FRAGMENT);
		if (vertex == null || fragment == null) {
			return null;
		}
		ShaderOverride vertexOverride = scan.find(file(vertex, ShaderType.VERTEX));
		ShaderOverride fragmentOverride = scan.find(file(fragment, ShaderType.FRAGMENT));
		if (vertexOverride == null && fragmentOverride == null) {
			return null;
		}
		Key key = new Key(vertex, fragment, PipelineMacros.of(pipeline));
		synchronized (LOCK) {
			if (cachedFor != scan) {
				CACHE.clear();
				cachedFor = scan;
			}
			Outcome cached = CACHE.get(key);
			if (cached != null) {
				return cached;
			}
		}
		Outcome outcome = extract(scan, key, vertexOverride, fragmentOverride);
		synchronized (LOCK) {
			if (cachedFor == scan) {
				CACHE.put(key, outcome);
			}
		}
		return outcome;
	}

	private static Outcome extract(ShaderScanResult scan, Key key, @Nullable ShaderOverride vertexOverride,
								   @Nullable ShaderOverride fragmentOverride) {
		long start = System.nanoTime();
		try {
			Sources vertex = sources(scan, key.vertex, ShaderType.VERTEX, vertexOverride);
			Sources fragment = sources(scan, key.fragment, ShaderType.FRAGMENT, fragmentOverride);
			Texts texts = new Texts(
				preprocess(scan.includes().expandVanilla(vertex.vanilla).text(), key.macros, "vanilla " + key.vertex),
				preprocess(scan.includes().expandEffective(vertex.pack).text(), key.macros, "pack " + key.vertex),
				preprocess(scan.includes().expandVanilla(fragment.vanilla).text(), key.macros, "vanilla " + key.fragment),
				preprocess(scan.includes().expandEffective(fragment.pack).text(), key.macros, "pack " + key.fragment));
			Extracted extracted;
			synchronized (LOCK) {
				extracted = EXTRACTED.get(texts);
			}
			boolean reused = extracted != null;
			if (extracted == null) {
				try {
					extracted = new Extracted(EffectExtractor.extract(texts.vanillaVertex, texts.packVertex,
						texts.vanillaFragment, texts.packFragment), null);
				} catch (EffectExtractor.ExtractionException | RuntimeException e) {
					extracted = new Extracted(null, e.getMessage());
				}
				synchronized (LOCK) {
					EXTRACTED.put(texts, extracted);
				}
			}
			return new Outcome(key.vertex, key.fragment, extracted.effects, extracted.error, System.nanoTime() - start, reused);
		} catch (EffectExtractor.ExtractionException | RuntimeException e) {
			return new Outcome(key.vertex, key.fragment, null, e.getMessage(), System.nanoTime() - start, false);
		}
	}

	private record Sources(String vanilla, String pack) {
	}

	private static Sources sources(ShaderScanResult scan, Identifier id, ShaderType type, @Nullable ShaderOverride override)
		throws EffectExtractor.ExtractionException {
		if (override == null) {
			String source = scan.unchanged().get(file(id, type));
			if (source == null) {
				throw new EffectExtractor.ExtractionException("no source for " + file(id, type), null);
			}
			return new Sources(source, source);
		}
		if (override.vanillaSource() == null) {
			throw new EffectExtractor.ExtractionException("no vanilla " + override.location() + " to compare with", null);
		}
		return new Sources(override.vanillaSource(), override.source());
	}

	private static String preprocess(String source, Map<String, String> macros, String label)
		throws EffectExtractor.ExtractionException {
		ShaderPreprocessor.Result result = ShaderPreprocessor.preprocess(source, macros);
		if (!result.ok()) {
			throw new EffectExtractor.ExtractionException(label + ": preprocess failed: " + result.errors(), null);
		}
		return result.text();
	}

	/** 셰이더 id({@code minecraft:core/entity})를 파일 위치({@code minecraft:shaders/core/entity.vsh})로 바꾼다. */
	static Identifier file(Identifier shader, ShaderType type) {
		return Identifier.fromNamespaceAndPath(shader.getNamespace(), "shaders/" + shader.getPath() + type.getExtension());
	}

	/** 추출 결과 한 줄 요약. */
	public static String summary(Outcome outcome) {
		String time = String.format("%.1f ms%s", outcome.nanos() / 1e6, outcome.reused() ? ", reused" : "");
		if (outcome.effects() == null) {
			return "failed (" + time + "): " + outcome.error();
		}
		ProgramEffects effects = outcome.effects();
		String mapping = "";
		if (!effects.isEmpty()) {
			// 주입기가 아직 없어 셰이더팩의 블록 텍스처 이름 대신 기본 이름으로 매핑만 확인한다.
			SymbolMapper.Mapped mapped = SymbolMapper.map(effects, "gtexture", "gtexture");
			mapping = mapped.ok() ? " mapping=ok" : " mapping=unsupported" + mapped.unsupported();
		}
		return "hooks=" + effects.hooks() + " varyings=" + effects.varyings().size()
			+ " unclassified=" + effects.unclassified().size() + " dropped=" + effects.dropped().size() + mapping
			+ " (" + time + ")";
	}

	/** 추출 결과 상세. 주입될 코드와 미분류 차이를 모두 적는다. */
	public static List<String> details(Outcome outcome) {
		List<String> lines = new ArrayList<>();
		ProgramEffects effects = outcome.effects();
		if (effects == null) {
			return lines;
		}
		stage(lines, "vertex", effects.vertex());
		stage(lines, "fragment", effects.fragment());
		effects.varyings().forEach(v -> lines.add("varying " + v));
		effects.unclassified().forEach(u -> lines.add("unclassified " + u));
		effects.dropped().forEach(d -> lines.add("dropped " + d));
		return lines;
	}

	private static void stage(List<String> lines, String name, StageEffects stage) {
		if (stage.isEmpty()) {
			return;
		}
		lines.add(name + " hooks=" + stage.hooks() + " inputs=" + stage.inputReplacements() + " uv=" + stage.uvReplacement()
			+ " externals=" + stage.externals() + " globals=" + stage.globals().size());
		stage.prologue().forEach(s -> lines.add(name + " | " + s));
	}
}
