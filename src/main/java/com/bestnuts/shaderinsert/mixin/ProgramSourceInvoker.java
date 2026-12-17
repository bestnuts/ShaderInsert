package com.bestnuts.shaderinsert.mixin;

import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 디렉티브를 다시 파싱하지 않고 소스만 바꾼 ProgramSource를 만들기 위한 private 생성자 호출기. */
@Mixin(ProgramSource.class)
public interface ProgramSourceInvoker {
	@Invoker("<init>")
	static ProgramSource shaderinsert$new(String name, String vertexSource, String geometrySource,
		String tessControlSource, String tessEvalSource, String fragmentSource, ProgramDirectives directives,
		ProgramSet parent) {
		throw new AssertionError();
	}
}
