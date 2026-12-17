package com.bestnuts.shaderinsert.iris;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.bestnuts.shaderinsert.poc.PocInjector;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.vertices.IrisVertexFormats;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 파이프라인별 전용 변형 프로그램을 관리한다.
 * 키는 (바닐라 RenderPipeline, Iris가 고른 ShaderKey)이고, Iris 셰이더팩 파이프라인 인스턴스별로 따로 관리한다.
 * 모든 접근은 렌더 스레드에서만 일어난다.
 */
public final class VariantManager {
	private static final Map<IrisRenderingPipeline, Map<ShaderKey, ShaderRecipe>> RECIPES = new IdentityHashMap<>();
	private static final Map<IrisRenderingPipeline, Map<VariantKey, Optional<ExtendedShader>>> VARIANTS =
		new IdentityHashMap<>();
	private static boolean replaying;

	private record VariantKey(RenderPipeline pipeline, ShaderKey key) {
	}

	private VariantManager() {
	}

	public static boolean isReplaying() {
		return replaying;
	}

	public static void recordRecipe(ShaderRecipe recipe) {
		if (recipe.parent() == null) {
			return;
		}
		RECIPES.computeIfAbsent(recipe.parent(), p -> new EnumMap<>(ShaderKey.class)).put(recipe.key(), recipe);
	}

	/**
	 * 변형 프로그램을 돌려준다. 처음 요청될 때 만들고, 실패하면 결과(빈 값)를 캐시해서 다시 시도하지 않는다.
	 */
	@Nullable
	public static ExtendedShader getOrCreate(IrisRenderingPipeline iris, RenderPipeline pipeline, ShaderKey key) {
		Map<VariantKey, Optional<ExtendedShader>> variants = VARIANTS.computeIfAbsent(iris, p -> new HashMap<>());
		VariantKey variantKey = new VariantKey(pipeline, key);
		Optional<ExtendedShader> cached = variants.get(variantKey);
		if (cached == null) {
			cached = Optional.ofNullable(create(iris, pipeline, key));
			variants.put(variantKey, cached);
		}
		return cached.orElse(null);
	}

	@Nullable
	private static ExtendedShader create(IrisRenderingPipeline iris, RenderPipeline pipeline, ShaderKey key) {
		String id = pipeline.getLocation() + " -> " + key;
		ShaderRecipe recipe = RECIPES.getOrDefault(iris, Map.of()).get(key);
		if (recipe == null) {
			ShaderInsertClient.LOGGER.warn("[{}] no recipe (shaderpack uses a synthesized fallback?); skipping", id);
			return null;
		}

		ExtendedShader shader = null;
		replaying = true;
		try {
			ProgramSource injected = PocInjector.inject(recipe.source());
			shader = recipe.replay(injected).shader().get();
			shader.prepare(IrisVertexFormats.getExtendedFormats(pipeline));
			shader.preparePipelines(pipeline);
			ShaderInsertClient.LOGGER.info("[{}] variant compiled from program '{}'", id, recipe.source().getName());
			return shader;
		} catch (Throwable t) {
			ShaderInsertClient.LOGGER.error("[{}] variant failed; falling back to Iris program", id, t);
			if (shader != null) {
				shader.close();
			}
			return null;
		} finally {
			replaying = false;
		}
	}

	public static void release(IrisRenderingPipeline iris) {
		Map<VariantKey, Optional<ExtendedShader>> variants = VARIANTS.remove(iris);
		if (variants != null) {
			variants.values().forEach(v -> v.ifPresent(ExtendedShader::close));
		}
		RECIPES.remove(iris);
	}
}
