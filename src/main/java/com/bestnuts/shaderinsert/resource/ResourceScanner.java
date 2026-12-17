package com.bestnuts.shaderinsert.resource;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 리소스팩 스택에서 바닐라와 다른 셰이더 파일을 찾는다.
 * 바닐라 ShaderManager가 셰이더를 읽는 시점(리소스 리로드 준비 단계, 작업 스레드)에 호출된다.
 * 스택은 바닐라와 같은 ResourceManager에서 읽으므로 overlay와 filter가 그대로 반영된다.
 */
public final class ResourceScanner {
	private ResourceScanner() {
	}

	static final String VANILLA_PACK_ID = "vanilla";
	private static final String SHADER_ROOT = "shaders";
	private static final Identifier MANIFEST = Identifier.fromNamespaceAndPath("shaderinsert", "inject.json");

	private static volatile ShaderScanResult latest = ShaderScanResult.EMPTY;

	/** 마지막 리소스 리로드의 스캔 결과. 리로드 전에는 비어 있다. */
	public static ShaderScanResult latest() {
		return latest;
	}

	public static void scan(ResourceManager resources) {
		try {
			ShaderScanResult result = new ShaderScanResult(scanShaders(resources), readManifests(resources));
			latest = result;
			log(result);
		} catch (RuntimeException e) {
			latest = ShaderScanResult.EMPTY;
			ShaderInsertClient.LOGGER.error("Shader resource scan failed; no resource pack effects will be injected", e);
		}
	}

	private static List<ShaderOverride> scanShaders(ResourceManager resources) {
		List<ShaderOverride> overrides = new ArrayList<>();
		Map<Identifier, List<Resource>> stacks = resources.listResourceStacks(SHADER_ROOT, ResourceScanner::isShaderFile);
		for (Map.Entry<Identifier, List<Resource>> entry : stacks.entrySet()) {
			List<Resource> stack = entry.getValue();
			if (stack.isEmpty()) {
				continue;
			}
			// 스택은 낮은 우선순위부터 쌓인다. 마지막이 실제로 적용되는 파일이다.
			Resource top = stack.getLast();
			if (isVanilla(top)) {
				continue;
			}
			ShaderOverride override = compare(entry.getKey(), top, findVanilla(stack));
			if (override != null) {
				overrides.add(override);
			}
		}
		overrides.sort(Comparator.comparing(o -> o.location().toString()));
		return List.copyOf(overrides);
	}

	private static ShaderOverride compare(Identifier location, Resource top, Resource vanilla) {
		try {
			String source = normalize(top.readAllAsString());
			if (vanilla == null) {
				return new ShaderOverride(location, ShaderOverride.Kind.ADDED, top.sourcePackId(), source, null);
			}
			String vanillaSource = normalize(vanilla.readAllAsString());
			if (source.equals(vanillaSource)) {
				return null;
			}
			return new ShaderOverride(location, ShaderOverride.Kind.MODIFIED, top.sourcePackId(), source, vanillaSource);
		} catch (IOException e) {
			ShaderInsertClient.LOGGER.warn("Could not read shader {} from pack {}", location, top.sourcePackId(), e);
			return null;
		}
	}

	private static Map<String, JsonElement> readManifests(ResourceManager resources) {
		Map<String, JsonElement> manifests = new LinkedHashMap<>();
		for (Resource resource : resources.getResourceStack(MANIFEST)) {
			try {
				manifests.put(resource.sourcePackId(), JsonParser.parseString(resource.readAllAsString()));
			} catch (IOException | RuntimeException e) {
				ShaderInsertClient.LOGGER.warn("Ignoring invalid {} in pack {}", MANIFEST, resource.sourcePackId(), e);
			}
		}
		return manifests;
	}

	private static Resource findVanilla(List<Resource> stack) {
		for (Resource resource : stack) {
			if (isVanilla(resource)) {
				return resource;
			}
		}
		return null;
	}

	private static boolean isVanilla(Resource resource) {
		return VANILLA_PACK_ID.equals(resource.sourcePackId());
	}

	/** 바닐라 파이프라인이 쓰는 minecraft 네임스페이스만 본다. iris, sodium 같은 모드 내부 셰이더는 대상이 아니다. */
	private static boolean isShaderFile(Identifier location) {
		if (!Identifier.DEFAULT_NAMESPACE.equals(location.getNamespace())) {
			return false;
		}
		String path = location.getPath();
		return path.endsWith(".vsh") || path.endsWith(".fsh") || path.endsWith(".glsl");
	}

	/** 줄바꿈 차이만으로 바뀐 파일로 보지 않도록 LF로 맞춘다. */
	static String normalize(String source) {
		return source.replace("\r\n", "\n").replace('\r', '\n');
	}

	private static void log(ShaderScanResult result) {
		long modified = result.overrides().stream().filter(o -> o.kind() == ShaderOverride.Kind.MODIFIED).count();
		ShaderInsertClient.LOGGER.info("Shader resource scan: {} modified, {} added, {} manifest(s)",
			modified, result.overrides().size() - modified, result.manifests().size());
		int includes = 0;
		for (ShaderOverride override : result.overrides()) {
			if (override.isInclude()) {
				includes++;
				ShaderInsertClient.LOGGER.debug("[scan] {} {} (pack {})", override.kind(), override.location(), override.packId());
			} else {
				ShaderInsertClient.LOGGER.info("[scan] {} {} (pack {})", override.kind(), override.location(), override.packId());
			}
		}
		if (includes > 0) {
			ShaderInsertClient.LOGGER.info("[scan] {} include file(s) differ from vanilla (listed at debug level)", includes);
		}
	}
}
