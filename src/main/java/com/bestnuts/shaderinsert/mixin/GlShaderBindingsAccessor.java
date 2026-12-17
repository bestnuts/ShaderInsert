package com.bestnuts.shaderinsert.mixin;

import net.irisshaders.iris.opengl.GlShaderBindings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GlShaderBindings.class)
public interface GlShaderBindingsAccessor {
	@Accessor("name")
	String shaderinsert$name();
}
