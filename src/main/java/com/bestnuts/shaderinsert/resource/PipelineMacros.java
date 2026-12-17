package com.bestnuts.shaderinsert.resource;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import net.minecraft.client.renderer.ShaderDefines;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 26.4 바닐라 셰이더 컴파일러(GlslCompiler)가 넣는 매크로를 같은 규칙으로 만든다.
 * 파이프라인 define 값과 플래그, 그리고 장치 정보에 따른 {@code RENDERPEARL_*} 매크로다.
 */
public final class PipelineMacros {
	private PipelineMacros() {
	}

	public static Map<String, String> of(RenderPipeline pipeline) {
		Map<String, String> macros = new LinkedHashMap<>();
		DeviceInfo device = RenderSystem.getDevice().getDeviceInfo();
		if (device.isZZeroToOne()) {
			macros.put("RENDERPEARL_DEPTH_IS_ZERO_TO_ONE", "");
		}
		if (device.hintsAndWorkarounds().isExplicitDepthRequired()) {
			macros.put("RENDERPEARL_EXPLICIT_DEPTH_INVARIANCE", "");
		}
		if (device.features().shaderDrawParameters()) {
			macros.put("RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE", "");
		}
		ShaderDefines defines = pipeline.getShaderDefines();
		macros.putAll(defines.values());
		for (String flag : defines.flags()) {
			macros.put(flag, "");
		}
		return macros;
	}
}
