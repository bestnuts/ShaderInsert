package com.bestnuts.shaderinsert.poc;

import com.bestnuts.shaderinsert.ShaderInsertClient;
import net.fabricmc.loader.api.FabricLoader;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** logPipelines일 때 주입 직후(Iris 변환 전) 소스를 {@code <게임 폴더>/shaderinsert-debug/}에 저장한다. */
public final class PocDebug {
	private PocDebug() {
	}

	public static void dump(String variantName, ProgramSource source) {
		Path dir = FabricLoader.getInstance().getGameDir().resolve("shaderinsert-debug");
		try {
			Files.createDirectories(dir);
			write(dir.resolve(variantName + ".vsh"), source.getVertexSource().orElse(null));
			write(dir.resolve(variantName + ".fsh"), source.getFragmentSource().orElse(null));
		} catch (IOException e) {
			ShaderInsertClient.LOGGER.warn("Could not dump injected sources for {}", variantName, e);
		}
	}

	private static void write(Path path, String glsl) throws IOException {
		if (glsl != null) {
			Files.writeString(path, glsl, StandardCharsets.UTF_8);
		}
	}
}
