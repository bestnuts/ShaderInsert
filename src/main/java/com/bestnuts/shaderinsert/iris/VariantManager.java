package com.bestnuts.shaderinsert.iris;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.bestnuts.shaderinsert.mixin.IrisPipelinesInvoker;
import com.bestnuts.shaderinsert.poc.PocConfig;
import com.bestnuts.shaderinsert.poc.PocDebug;
import com.bestnuts.shaderinsert.poc.PocInjector;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.vertices.IrisVertexFormats;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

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

	/** replay 중에는 기록 mixin이 다시 불려도 레시피(원본 소스)를 덮어쓰지 않는다. */
	private static boolean replaying;

	/** replay 중인 합성 폴백에 적용할 주입. ShaderSynthesizer 반환값을 바꿀 때 쓴다. */
	@Nullable
	private static ShaderRecipe.Kind synthesizing;

	private record VariantKey(RenderPipeline pipeline, ShaderKey key) {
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
		Map<VariantKey, ExtendedShader> variants = new LinkedHashMap<>();
		IrisPipelinesInvoker.shaderinsert$forEachMapping(iris, (pipeline, key) -> {
			if (key == null || !PocConfig.isTarget(pipeline)) {
				return;
			}
			VariantKey variantKey = new VariantKey(pipeline, key);
			if (!variants.containsKey(variantKey)) {
				ExtendedShader shader = create(iris, pipeline, key);
				if (shader != null) {
					variants.put(variantKey, shader);
				}
			}
		});
		VARIANTS.put(iris, variants);
		ShaderInsertClient.LOGGER.info("Built {} variant program(s) for shaderpack pipeline", variants.size());
	}

	@Nullable
	private static ExtendedShader create(IrisRenderingPipeline iris, RenderPipeline pipeline, ShaderKey key) {
		String id = pipeline.getLocation() + " -> " + key;
		ShaderRecipe recipe = RECIPES.getOrDefault(iris, Map.of()).get(key);
		if (recipe == null) {
			ShaderInsertClient.LOGGER.warn("[{}] no recipe recorded; skipping", id);
			return null;
		}

		String variantName = variantName(recipe.name(), pipeline);
		replaying = true;
		try {
			ExtendedShader shader;
			if (recipe.kind().isSynthesized()) {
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

	private static void forEachVariant(IrisRenderingPipeline iris, String step,
		java.util.function.BiConsumer<VariantKey, ExtendedShader> action) {
		Map<VariantKey, ExtendedShader> variants = VARIANTS.get(iris);
		if (variants == null) {
			return;
		}
		variants.entrySet().removeIf(entry -> {
			try {
				action.accept(entry.getKey(), entry.getValue());
				return false;
			} catch (Throwable t) {
				ShaderInsertClient.LOGGER.error("[{} -> {}] variant {} failed; falling back to Iris program",
					entry.getKey().pipeline().getLocation(), entry.getKey().key(), step, t);
				entry.getValue().close();
				return true;
			}
		});
	}

	@Nullable
	public static ExtendedShader get(IrisRenderingPipeline iris, RenderPipeline pipeline, ShaderKey key) {
		Map<VariantKey, ExtendedShader> variants = VARIANTS.get(iris);
		return variants == null ? null : variants.get(new VariantKey(pipeline, key));
	}

	public static void release(IrisRenderingPipeline iris) {
		Map<VariantKey, ExtendedShader> variants = VARIANTS.remove(iris);
		if (variants != null) {
			variants.values().forEach(ExtendedShader::close);
		}
		RECIPES.remove(iris);
	}
}
