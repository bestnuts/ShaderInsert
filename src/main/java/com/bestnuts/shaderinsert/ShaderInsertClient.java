package com.bestnuts.shaderinsert;

import com.bestnuts.shaderinsert.poc.PocConfig;
import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ShaderInsertClient implements ClientModInitializer {
	public static final String MOD_ID = "shaderinsert";
	public static final Logger LOGGER = LoggerFactory.getLogger("ShaderInsert");

	@Override
	public void onInitializeClient() {
		LOGGER.info("ShaderInsert PoC loaded. Target pipelines: {}", PocConfig.targets());
	}
}
