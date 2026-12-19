package com.bestnuts.shaderinsert.iris;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.bestnuts.shaderinsert.effect.SymbolMapper;
import com.bestnuts.shaderinsert.inject.EffectInjector;
import com.bestnuts.shaderinsert.mixin.GlRenderBackendAccessor;
import com.bestnuts.shaderinsert.mixin.GlShaderBindingsAccessor;
import com.bestnuts.shaderinsert.mixin.IrisPipelinesInvoker;
import com.bestnuts.shaderinsert.mixin.ProgramSourceInvoker;
import com.bestnuts.shaderinsert.mixin.VulkanRenderBackendInvoker;
import com.bestnuts.shaderinsert.mixin.VulkanShaderCacheAccessor;
import com.bestnuts.shaderinsert.poc.PocConfig;
import com.bestnuts.shaderinsert.poc.PocDebug;
import com.bestnuts.shaderinsert.poc.PocInjector;
import com.bestnuts.shaderinsert.resource.EffectCatalog;
import com.bestnuts.shaderinsert.resource.ResourceScanner;
import com.bestnuts.shaderinsert.resource.ShaderScanResult;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.loader.api.FabricLoader;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.opengl.GlRenderBackend;
import net.irisshaders.iris.opengl.GlShaderBindings;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.vertices.IrisVertexFormats;
import net.irisshaders.iris.vulkan.VulkanRenderBackend;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 파이프라인별 전용 변형 프로그램을 관리한다.
 * <p>
 * Iris는 셰이더팩을 불러오는 동안(IrisRenderingPipeline 생성자)에만 ExtendedShader를 WorldRenderTargets에 등록할 수 있다.
 * 처음 attachment plan을 조회하는 순간 등록이 막힌다. 그래서 변형은 다음 순서로 만든다.
 * <ol>
 *   <li>{@link #buildVariants}: Iris가 ShaderMap을 만든 직후. 변형 ExtendedShader를 생성(등록)만 한다.</li>
 *   <li>{@link #prepareVariants}: IrisPipelines.preparePrograms 직후. Iris와 같은 시점에 prepare한다.</li>
 *   <li>{@link #preparePipelines}: IrisPipelines.preparePipelines 직후 (리사이즈 등으로 다시 불릴 수 있다).</li>
 * </ol>
 * 렌더링 중에는 {@link #get}으로 조회만 한다. 모든 접근은 렌더 스레드에서 일어난다.
 */
public final class VariantManager {
	private static final Map<IrisRenderingPipeline, Map<ShaderKey, ShaderRecipe>> RECIPES = new IdentityHashMap<>();
	private static final Map<IrisRenderingPipeline, Map<VariantKey, ExtendedShader>> VARIANTS = new IdentityHashMap<>();
	/** 변형을 만들 때 쓴 리소스 스캔 결과. 리소스 리로드 뒤 달라졌으면 파이프라인을 다시 만든다. */
	private static final Map<IrisRenderingPipeline, ShaderScanResult> BUILT_WITH = new IdentityHashMap<>();
	/** 변형이 하나라도 있는 파이프라인. 드로우마다 불리는 {@link #hasVariants}가 맵 조회 없이 걸러내도록 따로 둔다 */
	private static final Set<RenderPipeline> WITH_VARIANTS = Collections.newSetFromMap(new IdentityHashMap<>());

	/** 셰이더팩을 불러온 뒤 첫 컴파일 확인에서 한 줄 요약으로 남길 값. 남긴 뒤에는 비운다. */
	private record Summary(int resourcePackPipelines, int extractionFailures, int variants) {
	}

	@Nullable
	private static Summary pendingSummary;
	private static int lastResourcePackPipelines;
	private static int lastExtractionFailures;

	/** replay 중에는 기록 mixin이 다시 불려도 레시피(원본 소스)를 덮어쓰지 않는다. */
	private static boolean replaying;

	/** replay 중인 합성 폴백에 적용할 주입. ShaderSynthesizer 반환값을 바꿀 때 쓴다. */
	@Nullable
	private static ShaderRecipe.Kind synthesizing;

	private record VariantKey(RenderPipeline pipeline, ShaderKey key) {
	}

	/**
	 * 같은 키(같은 레시피)에 같은 소스를 넣은 변형. Iris도 한 키의 ExtendedShader를 매핑된 여러 파이프라인이 같이 쓰고
	 * 파이프라인마다 prepare(정점 포맷)와 preparePipelines를 부르므로, 이 단위로 한 번만 만들어 공유한다.
	 */
	private record SharedKey(ShaderKey key, @Nullable String vertex, @Nullable String geometry, @Nullable String tessControl,
							 @Nullable String tessEval, @Nullable String fragment) {
		static SharedKey of(ShaderKey key, ProgramSource source) {
			return new SharedKey(key, source.getVertexSource().orElse(null), source.getGeometrySource().orElse(null),
				source.getTessControlSource().orElse(null), source.getTessEvalSource().orElse(null),
				source.getFragmentSource().orElse(null));
		}
	}

	private VariantManager() {
	}

	public static void recordRecipe(IrisRenderingPipeline parent, ShaderRecipe recipe) {
		if (parent == null || replaying) {
			return;
		}
		RECIPES.computeIfAbsent(parent, p -> new EnumMap<>(ShaderKey.class)).put(recipe.key(), recipe);
	}

	public static void buildVariants(IrisRenderingPipeline iris) {
		BUILT_WITH.put(iris, ResourceScanner.latest());
		Set<RenderPipeline> withEffects = resolveEffects(iris);
		long start = System.nanoTime();
		Map<VariantKey, ExtendedShader> variants = new LinkedHashMap<>();
		Map<SharedKey, ExtendedShader> shared = new HashMap<>();
		IrisPipelinesInvoker.shaderinsert$forEachMapping(iris, (pipeline, key) -> {
			if (key == null || !PocConfig.isTarget(pipeline)) {
				return;
			}
			if (PocConfig.INJECT_EFFECTS && !withEffects.contains(pipeline)) {
				return;
			}
			VariantKey variantKey = new VariantKey(pipeline, key);
			if (!variants.containsKey(variantKey)) {
				ExtendedShader shader = create(iris, pipeline, key, shared);
				if (shader != null) {
					variants.put(variantKey, shader);
				}
			}
		});
		VARIANTS.put(iris, variants);
		refreshTargets();
		ShaderInsertClient.LOGGER.info("Built {} variant(s) for {} pipeline(s) of the shaderpack pipeline, {} compiled program(s) ({} ms)",
			variants.size(), variants.keySet().stream().map(VariantKey::pipeline).distinct().count(),
			distinct(variants.values()).size(), (System.nanoTime() - start) / 1_000_000);
		pendingSummary = new Summary(lastResourcePackPipelines, lastExtractionFailures, variants.size());
	}

	/**
	 * 셰이더팩이 덮어쓰는 파이프라인 중 리소스팩이 셰이더를 바꾼 것마다 효과를 뽑아 로그로 남기고,
	 * 주입할 효과가 있는 파이프라인을 돌려준다. 추출 결과는 캐시되므로 변형을 만들 때 다시 뽑지 않는다.
	 */
	private static Set<RenderPipeline> resolveEffects(IrisRenderingPipeline iris) {
		Set<RenderPipeline> withEffects = Collections.newSetFromMap(new IdentityHashMap<>());
		Set<RenderPipeline> pipelines = Collections.newSetFromMap(new IdentityHashMap<>());
		IrisPipelinesInvoker.shaderinsert$forEachMapping(iris, (pipeline, key) -> pipelines.add(pipeline));
		long start = System.nanoTime();
		int resolved = 0;
		int failed = 0;
		List<RenderPipeline> sorted = new ArrayList<>(pipelines);
		sorted.sort(Comparator.comparing(p -> p.getLocation().toString()));
		for (RenderPipeline pipeline : sorted) {
			EffectCatalog.Outcome outcome;
			try {
				outcome = EffectCatalog.resolve(pipeline);
			} catch (RuntimeException | LinkageError e) {
				// 추출 실패가 셰이더팩 로드를 막으면 안 된다. 라이브러리 클래스를 못 찾는 경우도 여기서 막는다.
				ShaderInsertClient.LOGGER.error("[effects] {}: extraction crashed", pipeline.getLocation(), e);
				failed++;
				continue;
			}
			if (outcome == null) {
				continue;
			}
			resolved++;
			if (outcome.effects() == null) {
				failed++;
				ShaderInsertClient.LOGGER.warn("[effects] {} ({}, {}): {}", pipeline.getLocation(), outcome.vertex(),
					outcome.fragment(), EffectCatalog.summary(outcome));
				continue;
			}
			if (!outcome.effects().isEmpty()) {
				withEffects.add(pipeline);
			}
			ShaderInsertClient.LOGGER.info("[effects] {} ({}, {}): {}", pipeline.getLocation(), outcome.vertex(),
				outcome.fragment(), EffectCatalog.summary(outcome));
			for (String line : EffectCatalog.details(outcome)) {
				if (PocConfig.LOG_PIPELINES) {
					ShaderInsertClient.LOGGER.info("[effects]   {}", line);
				} else {
					ShaderInsertClient.LOGGER.debug("[effects]   {}", line);
				}
			}
		}
		ShaderInsertClient.LOGGER.info("[effects] {} of {} shaderpack pipeline(s) use resource pack shaders, {} failed ({} ms)",
			resolved, pipelines.size(), failed, (System.nanoTime() - start) / 1_000_000);
		lastResourcePackPipelines = resolved;
		lastExtractionFailures = failed;
		return withEffects;
	}

	@Nullable
	private static ExtendedShader create(IrisRenderingPipeline iris, RenderPipeline pipeline, ShaderKey key,
										 Map<SharedKey, ExtendedShader> shared) {
		String id = pipeline.getLocation() + " -> " + key;
		ShaderRecipe recipe = RECIPES.getOrDefault(iris, Map.of()).get(key);
		if (recipe == null) {
			ShaderInsertClient.LOGGER.warn("[{}] no recipe recorded; skipping", id);
			return null;
		}

		String variantName = variantName(recipe.name(), pipeline);
		ProgramSource effectSource = null;
		if (PocConfig.INJECT_EFFECTS) {
			if (recipe.kind().isSynthesized()) {
				ShaderInsertClient.LOGGER.info("[{}] synthesized fallback program; effect injection not supported yet", id);
				return null;
			}
			effectSource = injectEffects(id, pipeline, recipe);
			if (effectSource == null) {
				return null;
			}
			ExtendedShader same = shared.get(SharedKey.of(key, effectSource));
			if (same != null) {
				ShaderInsertClient.LOGGER.info("[{}] same source as variant '{}'; sharing it", id, same.getName());
				return same;
			}
		}
		replaying = true;
		try {
			ExtendedShader shader;
			if (effectSource != null) {
				if (PocConfig.LOG_PIPELINES) {
					PocDebug.dump(variantName, effectSource);
				}
				shader = recipe.replayer().replay(variantName, effectSource).shader().get();
				shared.put(SharedKey.of(key, effectSource), shader);
			} else if (recipe.kind().isSynthesized()) {
				synthesizing = recipe.kind();
				try {
					shader = recipe.replayer().replay(variantName, null).shader().get();
				} finally {
					synthesizing = null;
				}
			} else {
				ProgramSource injected = PocInjector.inject(recipe.source(), !recipe.kind().isShadow());
				if (PocConfig.LOG_PIPELINES) {
					PocDebug.dump(variantName, injected);
				}
				shader = recipe.replayer().replay(variantName, injected).shader().get();
			}
			ShaderInsertClient.LOGGER.info("[{}] variant '{}' built from {} ({})", id, variantName, recipe.describe(),
				recipe.kind());
			return shader;
		} catch (Throwable t) {
			ShaderInsertClient.LOGGER.error("[{}] variant failed; falling back to Iris program", id, t);
			return null;
		} finally {
			replaying = false;
		}
	}

	/**
	 * 파이프라인의 리소스팩 효과를 셰이더팩 프로그램 소스에 넣는다. 효과가 없거나 넣을 수 없으면 null(변형을 만들지 않는다).
	 * 그림자 프로그램에는 버텍스 효과만 넣는다(정점이 움직이면 그림자도 따라가야 한다).
	 */
	@Nullable
	private static ProgramSource injectEffects(String id, RenderPipeline pipeline, ShaderRecipe recipe) {
		EffectCatalog.Outcome outcome = EffectCatalog.resolve(pipeline);
		if (outcome == null || outcome.effects() == null || outcome.effects().isEmpty()) {
			ShaderInsertClient.LOGGER.info("[{}] no resource pack effect to inject; using Iris program", id);
			return null;
		}
		ProgramSource source = recipe.source();
		boolean shadow = recipe.kind().isShadow();
		String vertex = source.getVertexSource().orElse(null);
		String fragment = source.getFragmentSource().orElse(null);
		if (vertex == null || (!shadow && fragment == null)) {
			ShaderInsertClient.LOGGER.warn("[{}] shaderpack program has no vertex or fragment source; skipping", id);
			return null;
		}
		EffectInjector.Samplers samplers = EffectInjector.Samplers.of(vertex, fragment);
		boolean zeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
		SymbolMapper.Mapped mapped = SymbolMapper.map(outcome.effects(), samplers.vertex(), samplers.fragment(), shadow,
			zeroToOne);
		if (!mapped.ok() && !shadow && outcome.effects().withoutClip() != null) {
			// 클립 효과나 통째 덮어쓰기를 매핑할 수 없으면 그것만 빼고 나머지 효과를 넣는다.
			ShaderInsertClient.LOGGER.warn("[{}] clip or override effect uses unsupported symbols {}; injecting the rest", id,
				mapped.unsupported());
			mapped = SymbolMapper.map(outcome.effects().withoutClip(), samplers.vertex(), samplers.fragment(), false,
				zeroToOne);
		}
		if (!mapped.ok()) {
			ShaderInsertClient.LOGGER.warn("[{}] effect uses unsupported symbols {}; using Iris program", id,
				mapped.unsupported());
			return null;
		}
		try {
			EffectInjector.Injected newVertex = EffectInjector.vertex(vertex, mapped.vertex(), mapped.varyings(),
				samplers.declareVertex());
			EffectInjector.Injected newFragment = shadow ? null : EffectInjector.fragment(fragment, mapped.fragment(),
				mapped.varyings(), samplers.fragment(), samplers.declareFragment());
			List<String> notes = new ArrayList<>(newVertex.notes());
			if (newFragment != null) {
				notes.addAll(newFragment.notes());
			}
			ShaderInsertClient.LOGGER.info("[{}] injecting {} ({}){}", id, shadow ? mapped.vertex().hooks()
				: outcome.effects().hooks(), shadow ? "shadow: vertex only" : "vertex + fragment",
				notes.isEmpty() ? "" : " " + notes);
			PocConfig.dumpSourcesIfRequested(pipeline, source.getName() + (shadow ? "_shadow" : ""), newVertex.source(),
				newFragment == null ? null : newFragment.source());
			return ProgramSourceInvoker.shaderinsert$new(
				source.getName(),
				PocConfig.breakCompileIfRequested(pipeline, newVertex.source()),
				source.getGeometrySource().orElse(null),
				source.getTessControlSource().orElse(null),
				source.getTessEvalSource().orElse(null),
				newFragment == null ? fragment : newFragment.source(),
				source.getDirectives(),
				source.getParent());
		} catch (EffectInjector.InjectionException e) {
			ShaderInsertClient.LOGGER.warn("[{}] could not inject effects: {}; using Iris program", id, e.getMessage());
			return null;
		}
	}

	/**
	 * WorldRenderTargets는 프로그램 이름을 등록 키로 쓰므로 원본과 다른 고유 이름을 붙인다.
	 * 예: {@code entities_cutout_diffuse__si_entity_cutout}
	 */
	private static String variantName(String original, RenderPipeline pipeline) {
		String path = pipeline.getLocation().getPath();
		return original + "__si_" + path.substring(path.lastIndexOf('/') + 1).replaceAll("[^a-z0-9_]", "_");
	}

	/** ShaderSynthesizer.vsh/fsh 반환값. 합성 폴백 replay 중일 때만 주입한다. */
	public static String transformSynthesized(String glsl, boolean fragment) {
		ShaderRecipe.Kind kind = synthesizing;
		if (kind == null) {
			return glsl;
		}
		if (fragment) {
			return kind.isShadow() ? glsl : PocInjector.injectFragment(glsl);
		}
		return PocInjector.injectVertex(glsl);
	}

	public static void prepareVariants(IrisRenderingPipeline iris) {
		forEachVariant(iris, "prepare",
			(key, shader) -> shader.prepare(IrisVertexFormats.getExtendedFormats(key.pipeline())));
	}

	public static void preparePipelines(IrisRenderingPipeline iris) {
		forEachVariant(iris, "preparePipelines", (key, shader) -> shader.preparePipelines(key.pipeline()));
	}

	/**
	 * Iris는 셰이더 컴파일 결과를 파이프라인 생성 끝에서 한꺼번에 확인하고(finishCompilation), 하나라도 실패하면 셰이더팩 전체를 끈다.
	 * Vulkan은 비동기 컴파일 작업을, OpenGL은 링크 결과 확인을 미뤄 둔다. 그 전에 변형 것만 먼저 확인해 실패한 변형을 빼고 버린다.
	 * Iris 자신의 실패는 그대로 두어 Iris가 처리하게 한다. 백엔드의 finishCompilation 맨 앞에서 부른다(RenderBackendFinishMixin).
	 * 그때는 파이프라인 생성 중이라 Iris 현재 파이프라인이 아직 없으므로 살아 있는 모든 변형을 본다.
	 */
	public static void dropFailedCompiles(Object renderBackend) {
		int compileFailures = checkCompiles(renderBackend);
		Summary summary = pendingSummary;
		if (summary != null) {
			pendingSummary = null;
			logSummary(summary, compileFailures);
			logMemory();
		}
	}

	/**
	 * 셰이더팩을 불러올 때마다 메모리 사용량을 한 줄로 남긴다. 다시 불러올 때마다 값이 계속 늘면 누수를 의심할 수 있게,
	 * 아직 들고 있는 셰이더팩 파이프라인 수와 변형 프로그램 수도 함께 남긴다.
	 * 프로세스 commit은 Windows에서 private bytes이고, 다른 운영체제에서는 가상 메모리 크기라 그대로 비교하지 않는다.
	 */
	private static void logMemory() {
		try {
			Runtime runtime = Runtime.getRuntime();
			long heapUsed = runtime.totalMemory() - runtime.freeMemory();
			String process = "unknown";
			String physical = "unknown";
			if (java.lang.management.ManagementFactory.getOperatingSystemMXBean()
				instanceof com.sun.management.OperatingSystemMXBean os) {
				process = mib(os.getCommittedVirtualMemorySize()) + " MiB";
				physical = mib(os.getFreeMemorySize()) + " of " + mib(os.getTotalMemorySize()) + " MiB free";
			}
			int programs = 0;
			for (Map<VariantKey, ExtendedShader> variants : VARIANTS.values()) {
				programs += distinct(variants.values()).size();
			}
			ShaderInsertClient.LOGGER.info("[memory] heap {} / {} MiB (max {}) | process commit {} | system {}"
					+ " | shaderpack pipelines held {} | variant programs held {}",
				mib(heapUsed), mib(runtime.totalMemory()), mib(runtime.maxMemory()), process, physical, VARIANTS.size(), programs);
		} catch (Throwable t) {
			ShaderInsertClient.LOGGER.warn("Could not write the memory summary", t);
		}
	}

	private static long mib(long bytes) {
		return bytes / (1024 * 1024);
	}

	/**
	 * 문제 보고에 붙일 한 줄 요약. 사용자가 이 줄만 복사해도 환경과 결과를 알 수 있게 한다.
	 * 실패해도 렌더링에 영향을 주지 않도록 예외는 삼킨다.
	 */
	private static void logSummary(Summary summary, int compileFailures) {
		try {
			var device = RenderSystem.getDevice().getDeviceInfo();
			ShaderInsertClient.LOGGER.info("[report] ShaderInsert {} | Minecraft {} | Iris {} | backend {} | GPU {} ({}) | driver {}"
					+ " | shaderpack {} | resource pack pipelines {} | extraction failures {} | variants {} | compile failures {}",
				modVersion("shaderinsert"), modVersion("minecraft"), modVersion("iris"), device.backendName(), device.name(),
				device.vendorName(), device.driverInfo(), Iris.getCurrentPackName(), summary.resourcePackPipelines(),
				summary.extractionFailures(), summary.variants(), compileFailures);
		} catch (Throwable t) {
			ShaderInsertClient.LOGGER.warn("Could not write the report summary", t);
		}
	}

	private static String modVersion(String id) {
		return FabricLoader.getInstance().getModContainer(id)
			.map(mod -> mod.getMetadata().getVersion().getFriendlyString())
			.orElse("unknown");
	}

	/** 실패한 변형 컴파일을 걸러내고 실패한 변형 수를 돌려준다. */
	private static int checkCompiles(Object renderBackend) {
		Set<String> names = new HashSet<>();
		VARIANTS.values().forEach(variants -> variants.values().forEach(shader -> names.add(shader.getName())));
		if (names.isEmpty()) {
			return 0;
		}
		// 변형 이름 -> 컴파일러 메시지. 한 변형에 실패한 작업이 여럿이어도 한 줄만 남긴다.
		Map<String, String> failures = new LinkedHashMap<>();
		int checked = 0;
		if (renderBackend instanceof VulkanRenderBackend backend) {
			Set<CompletableFuture<?>> pending = ((VulkanShaderCacheAccessor) ((VulkanRenderBackendInvoker) backend)
				.shaderinsert$getShaderCache()).shaderinsert$pending();
			for (CompletableFuture<?> future : List.copyOf(pending)) {
				checked++;
				try {
					future.join();
				} catch (Throwable error) {
					String failedName = null;
					String message = null;
					for (Throwable cause = error; cause != null && failedName == null; cause = cause.getCause()) {
						message = String.valueOf(cause.getMessage());
						failedName = variantNameIn(message, names);
					}
					if (failedName != null) {
						pending.remove(future);
						failures.putIfAbsent(failedName, message);
					}
				}
			}
		} else if (renderBackend instanceof GlRenderBackend backend) {
			Iterator<GlShaderBindings> shaders = ((GlRenderBackendAccessor) backend).shaderinsert$shaders().values()
				.iterator();
			while (shaders.hasNext()) {
				GlShaderBindings shader = shaders.next();
				String failedName = variantNameIn(((GlShaderBindingsAccessor) shader).shaderinsert$name(), names);
				if (failedName == null) {
					continue;
				}
				checked++;
				try {
					shader.finishCompilation();
				} catch (RuntimeException error) {
					// Iris finishCompilation이 실패한 프로그램에 하는 처리와 같다.
					shaders.remove();
					shader.close();
					failures.putIfAbsent(failedName, String.valueOf(error.getMessage()));
				}
			}
		}
		failures.forEach((name, message) -> ShaderInsertClient.LOGGER.error(
			"variant '{}' failed to compile; falling back to Iris program: {}", name, message.strip()));
		ShaderInsertClient.LOGGER.info("Checked {} compile(s) before Iris finishes compilation; {} variant(s) failed", checked,
			failures.size());
		if (failures.isEmpty()) {
			return 0;
		}
		Set<String> failedNames = failures.keySet();
		Set<ExtendedShader> failed = Collections.newSetFromMap(new IdentityHashMap<>());
		VARIANTS.values().forEach(variants -> variants.values().removeIf(shader -> {
			if (failedNames.contains(shader.getName())) {
				failed.add(shader);
				return true;
			}
			return false;
		}));
		// 공유한 변형은 그 변형을 쓰는 항목이 모두 빠졌을 때만 닫는다(이름이 같으면 모두 빠진다).
		for (ExtendedShader shader : failed) {
			try {
				shader.close();
			} catch (Throwable t) {
				ShaderInsertClient.LOGGER.warn("closing failed variant '{}' failed", shader.getName(), t);
			}
		}
		refreshTargets();
		return failures.size();
	}

	private static void forEachVariant(IrisRenderingPipeline iris, String step,
		java.util.function.BiConsumer<VariantKey, ExtendedShader> action) {
		Map<VariantKey, ExtendedShader> variants = VARIANTS.get(iris);
		if (variants == null) {
			return;
		}
		Set<ExtendedShader> failed = Collections.newSetFromMap(new IdentityHashMap<>());
		variants.entrySet().removeIf(entry -> {
			try {
				action.accept(entry.getKey(), entry.getValue());
				return false;
			} catch (Throwable t) {
				ShaderInsertClient.LOGGER.error("[{} -> {}] variant {} failed; falling back to Iris program",
					entry.getKey().pipeline().getLocation(), entry.getKey().key(), step, t);
				failed.add(entry.getValue());
				return true;
			}
		});
		if (!failed.isEmpty()) {
			// 공유한 변형은 그 변형을 쓰는 항목이 모두 빠졌을 때만 닫는다.
			failed.removeAll(distinct(variants.values()));
			failed.forEach(ExtendedShader::close);
			refreshTargets();
		}
	}

	/** text 안에 단어 경계로 나오는 변형 이름. 없으면 null */
	@Nullable
	static String variantNameIn(String text, Set<String> names) {
		for (String name : names) {
			int at = text.indexOf(name);
			while (at >= 0) {
				int end = at + name.length();
				boolean startOk = at == 0 || !isNameChar(text.charAt(at - 1));
				boolean endOk = end == text.length() || !isNameChar(text.charAt(end));
				if (startOk && endOk) {
					return name;
				}
				at = text.indexOf(name, at + 1);
			}
		}
		return null;
	}

	private static boolean isNameChar(char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}

	@Nullable
	public static ExtendedShader get(IrisRenderingPipeline iris, RenderPipeline pipeline, ShaderKey key) {
		Map<VariantKey, ExtendedShader> variants = VARIANTS.get(iris);
		return variants == null ? null : variants.get(new VariantKey(pipeline, key));
	}

	/** 드로우 때 교체를 시도할 파이프라인인지. 변형이 없는 파이프라인은 여기서 바로 원래 경로로 보낸다 */
	public static boolean hasVariants(RenderPipeline pipeline) {
		return WITH_VARIANTS.contains(pipeline);
	}

	public static void release(IrisRenderingPipeline iris) {
		Map<VariantKey, ExtendedShader> variants = VARIANTS.remove(iris);
		if (variants != null) {
			// 공유한 변형은 한 번만 닫는다.
			distinct(variants.values()).forEach(ExtendedShader::close);
		}
		RECIPES.remove(iris);
		BUILT_WITH.remove(iris);
		refreshTargets();
	}

	private static Set<ExtendedShader> distinct(Collection<ExtendedShader> shaders) {
		Set<ExtendedShader> set = Collections.newSetFromMap(new IdentityHashMap<>());
		set.addAll(shaders);
		return set;
	}

	private static void refreshTargets() {
		WITH_VARIANTS.clear();
		VARIANTS.values().forEach(variants -> variants.keySet().forEach(key -> WITH_VARIANTS.add(key.pipeline())));
	}

	/**
	 * 살아 있는 셰이더팩 파이프라인 중 하나라도 지금과 다른 리소스팩 셰이더로 변형을 만들었으면 Iris 파이프라인을 버린다.
	 * Iris가 다음 프레임에 파이프라인을 다시 만들면서 {@link #buildVariants}가 새 스캔 결과로 다시 실행된다.
	 * 서버 리소스팩처럼 셰이더팩보다 늦게 적용되는 리소스팩을 반영하려면 필요하다.
	 */
	public static void rebuildIfStale(ShaderScanResult scan) {
		boolean stale = BUILT_WITH.values().stream().anyMatch(built -> !sameShaders(built, scan));
		if (!stale) {
			return;
		}
		ShaderInsertClient.LOGGER.info("Resource pack shaders changed since the shaderpack pipeline was built; rebuilding it");
		try {
			Iris.getPipelineManager().destroyPipeline();
		} catch (RuntimeException e) {
			ShaderInsertClient.LOGGER.error("Could not rebuild the shaderpack pipeline; resource pack effects stay as before", e);
		}
	}

	private static boolean sameShaders(ShaderScanResult a, ShaderScanResult b) {
		return a == b || a.overrides().equals(b.overrides()) && a.includes().equals(b.includes());
	}
}
