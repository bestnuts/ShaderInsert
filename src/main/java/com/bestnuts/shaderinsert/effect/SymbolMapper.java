package com.bestnuts.shaderinsert.effect;

import io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode;
import io.github.douira.glsl_transformer.ast.node.declaration.DeclarationMember;
import io.github.douira.glsl_transformer.ast.node.declaration.FunctionParameter;
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition;
import io.github.douira.glsl_transformer.ast.node.type.qualifier.StorageQualifier;
import io.github.douira.glsl_transformer.ast.node.type.specifier.FunctionPrototype;
import io.github.douira.glsl_transformer.ast.node.type.struct.StructDeclarator;
import io.github.douira.glsl_transformer.ast.node.type.struct.StructSpecifier;
import io.github.douira.glsl_transformer.ast.print.ASTPrinter;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.query.RootSupplier;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 추출한 효과의 바닐라 심볼을 Iris 셰이더팩 프로그램에서 쓸 이름으로 바꾼다(docs/design-b.md 3.3).
 * <p>
 * 결과는 Iris 1단계 변환의 입력(셰이더팩 GLSL 원문)에 넣을 코드다. 바닐라 정점 입력은 Iris의 compat 이름으로 바꾼다.
 * core와 compat 두 변환 경로가 모두 이 이름을 Iris 입력으로 바꾸고 선언도 직접 넣으므로, 우리가 선언을 더하지 않는다.
 * 바닐라 UBO 멤버는 Iris가 gbuffers 프로그램에 항상 넣는 UBO 블록의 멤버로 바꾼다. 그래서 새 uniform 등록이 필요 없다.
 * {@code ProjMat}은 Iris의 {@code projectionMatrix}(reversed depth를 되돌린 값)가 아니라 바닐라와 같은 {@code iris_ProjMat}을 쓴다.
 * <p>
 * 효과가 선언한 이름(전역 함수, 상수, 구조체, {@code main()} 지역 변수)과 varying은 셰이더팩 심볼과 겹치지 않게 {@code si_} 접두사를 붙인다.
 * 표에 없는 바닐라 심볼을 쓰거나 새 uniform을 선언하는 효과는 {@link Mapped#unsupported()}에 이유를 남기고, 주입하지 않는다.
 */
public final class SymbolMapper {
	private SymbolMapper() {
	}

	/** 효과 심볼에 붙이는 접두사 */
	public static final String PREFIX = "si_";

	/** 셰이더팩 프로그램에서 쓸 이름으로 바꾼 한 단계의 효과. */
	public record MappedStage(List<String> globals, List<String> prologue, Map<String, String> inputReplacements,
							  @Nullable String uvReplacement, Set<Hook> hooks, boolean usesAlbedoSampler) {
		public static final MappedStage EMPTY = new MappedStage(List.of(), List.of(), Map.of(), null, Set.of(), false);
	}

	/** 단계 사이로 넘기는 값. 버텍스와 프래그먼트 양쪽이 같은 {@code si_} 이름을 쓴다. location은 붙이지 않는다. */
	public record MappedVarying(String name, String qualifiers, String type, String array) {
		/** {@code out}/{@code in} 선언 한 줄 */
		public String declaration(boolean vertex) {
			String prefix = qualifiers.isEmpty() ? "" : qualifiers + " ";
			return prefix + (vertex ? "out " : "in ") + type + " " + name + array + ";";
		}
	}

	/**
	 * @param unsupported 바꿀 수 없는 심볼. 비어 있지 않으면 이 효과는 주입하지 않는다
	 */
	public record Mapped(MappedStage vertex, MappedStage fragment, List<MappedVarying> varyings, List<String> unsupported) {
		public boolean ok() {
			return unsupported.isEmpty();
		}
	}

	/** 바닐라 정점 입력. 버텍스 단계에서만 쓸 수 있다. */
	private static final Map<String, String> VERTEX_INPUTS = Map.of(
		"Position", "gl_Vertex.xyz",
		"UV0", "gl_MultiTexCoord0.xy");

	/** Iris가 gbuffers 프로그램에 항상 넣는 UBO 블록의 멤버(VanillaTransformer, VanillaCoreTransformer) */
	private static final Map<String, String> UNIFORMS = Map.ofEntries(
		Map.entry("ProjMat", "iris_ProjMat"),
		Map.entry("ModelViewMat", "iris_transforms.ModelViewMat"),
		Map.entry("TextureMat", "iris_transforms.TextureMat"),
		Map.entry("ColorModulator", "iris_transforms.ColorModulator"),
		Map.entry("ModelOffset", "iris_transforms.ModelOffset"),
		Map.entry("CameraBlockPos", "iris_globalInfo.CameraBlockPos"),
		Map.entry("GlintAlpha", "iris_globalInfo.GlintAlpha"),
		Map.entry("CameraOffset", "iris_globalInfo.CameraOffset"),
		Map.entry("GameTime", "iris_globalInfo.GameTime"),
		Map.entry("ScreenSize", "iris_globalInfo.ScreenSize"),
		Map.entry("MenuBlurRadius", "iris_globalInfo.MenuBlurRadius"),
		Map.entry("UseRgss", "iris_globalInfo.UseRgss"),
		Map.entry("FogColor", "iris_fogP.FogColor"),
		Map.entry("FogEnvironmentalStart", "iris_fogP.FogEnvironmentalStart"),
		Map.entry("FogEnvironmentalEnd", "iris_fogP.FogEnvironmentalEnd"),
		Map.entry("FogRenderDistanceStart", "iris_fogP.FogRenderDistanceStart"),
		Map.entry("FogRenderDistanceEnd", "iris_fogP.FogRenderDistanceEnd"),
		Map.entry("FogSkyEnd", "iris_fogP.FogSkyEnd"),
		Map.entry("FogCloudsEnd", "iris_fogP.FogCloudsEnd"));

	/** 블록 텍스처. 셰이더팩이 그 단계에서 쓰는 이름(gtexture, texture, tex)으로 바꾼다 */
	private static final String ALBEDO_SAMPLER = "Sampler0";

	private static final Pattern IDENTIFIER = Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*\\b");

	/**
	 * @param vertexSampler   셰이더팩 버텍스 단계의 블록 텍스처 이름. 선언이 없으면 주입기가 이 이름으로 선언한다
	 * @param fragmentSampler 셰이더팩 프래그먼트 단계의 블록 텍스처 이름
	 */
	public static Mapped map(ProgramEffects effects, String vertexSampler, String fragmentSampler) {
		List<String> unsupported = new ArrayList<>();
		Set<String> declared = new LinkedHashSet<>();
		Set<String> fields = new LinkedHashSet<>();
		declaredNames(effects.vertex(), "vertex", declared, fields, unsupported);
		declaredNames(effects.fragment(), "fragment", declared, fields, unsupported);

		Map<String, String> vertexNames = new HashMap<>();
		Map<String, String> fragmentNames = new HashMap<>();
		for (String name : declared) {
			vertexNames.put(name, PREFIX + name);
			fragmentNames.put(name, PREFIX + name);
		}
		List<MappedVarying> varyings = new ArrayList<>();
		for (Varying varying : effects.varyings()) {
			String name = PREFIX + varying.vertexName();
			vertexNames.put(varying.vertexName(), name);
			if (varying.fragmentName() != null) {
				fragmentNames.put(varying.fragmentName(), name);
			}
			varyings.add(new MappedVarying(name, varying.qualifiers(), varying.type(), varying.array()));
		}
		for (String field : fields) {
			if (vertexNames.containsKey(field) || fragmentNames.containsKey(field)) {
				unsupported.add("struct field " + field + " has the same name as a renamed symbol");
			}
		}

		MappedStage vertex = stage(effects.vertex(), "vertex", true, vertexSampler, vertexNames, declared, unsupported);
		MappedStage fragment = stage(effects.fragment(), "fragment", false, fragmentSampler, fragmentNames, declared,
			unsupported);
		return new Mapped(vertex, fragment, List.copyOf(varyings), List.copyOf(unsupported));
	}

	private static MappedStage stage(StageEffects stage, String label, boolean vertex, String sampler,
									 Map<String, String> renames, Set<String> declared, List<String> unsupported) {
		if (stage.isEmpty()) {
			return MappedStage.EMPTY;
		}
		Map<String, String> names = new HashMap<>(renames);
		boolean usesSampler = false;
		for (String external : stage.externals()) {
			if (declared.contains(external)) {
				unsupported.add(label + ": " + external + " is both a vanilla symbol and declared by the effect");
				continue;
			}
			String target = UNIFORMS.get(external);
			if (target == null && vertex) {
				target = VERTEX_INPUTS.get(external);
			}
			if (target == null && ALBEDO_SAMPLER.equals(external)) {
				target = sampler;
				usesSampler = true;
			}
			if (target == null) {
				unsupported.add(label + ": no mapping for vanilla symbol " + external);
				continue;
			}
			names.put(external, target);
		}
		List<String> globals = stage.globals().stream().map(text -> rename(text, names)).toList();
		List<String> prologue = stage.prologue().stream().map(text -> rename(text, names)).toList();
		Map<String, String> inputs = new LinkedHashMap<>();
		stage.inputReplacements().forEach((input, value) -> inputs.put(input, rename(value, names)));
		String uv = stage.uvReplacement() == null ? null : rename(stage.uvReplacement(), names);
		return new MappedStage(globals, prologue, inputs, uv, stage.hooks(), usesSampler);
	}

	/**
	 * 효과가 선언한 이름을 모은다. 전역 선언 중 uniform, in, out, buffer는 새 자원이라 등록 없이 쓸 수 없으므로 미지원으로 남긴다.
	 */
	private static void declaredNames(StageEffects stage, String label, Set<String> declared, Set<String> fields,
									  List<String> unsupported) {
		if (stage.isEmpty()) {
			return;
		}
		StringBuilder unit = new StringBuilder();
		for (String global : stage.globals()) {
			unit.append(global).append('\n');
		}
		unit.append("void si_prologue_() {\n");
		for (String statement : stage.prologue()) {
			unit.append(statement).append('\n');
		}
		unit.append("}\n");
		Root root;
		try {
			ASTParser parser = new ASTParser();
			parser.setThrowParseErrors(true);
			root = parser.parseTranslationUnit(RootSupplier.DEFAULT, unit.toString()).getRoot();
		} catch (RuntimeException e) {
			unsupported.add(label + ": effect code does not parse: " + e.getMessage());
			return;
		}
		for (FunctionPrototype prototype : nodes(root, FunctionPrototype.class)) {
			String name = prototype.getName().getName();
			if (!name.equals("si_prologue_")) {
				declared.add(name);
			}
		}
		for (FunctionParameter parameter : nodes(root, FunctionParameter.class)) {
			if (parameter.getName() != null) {
				declared.add(parameter.getName().getName());
			}
		}
		for (DeclarationMember member : nodes(root, DeclarationMember.class)) {
			declared.add(member.getName().getName());
		}
		for (StructSpecifier struct : nodes(root, StructSpecifier.class)) {
			if (struct.getName() != null) {
				declared.add(struct.getName().getName());
			}
		}
		for (StructDeclarator field : nodes(root, StructDeclarator.class)) {
			fields.add(field.getName().getName());
		}
		for (StorageQualifier qualifier : nodes(root, StorageQualifier.class)) {
			if (qualifier.hasAncestor(FunctionParameter.class) || qualifier.hasAncestor(FunctionDefinition.class)
				|| !qualifier.hasAncestor(DeclarationExternalDeclaration.class)) {
				continue;
			}
			switch (qualifier.storageType) {
				case CONST -> {
				}
				default -> unsupported.add(label + ": effect declares a global " + qualifier.storageType.name().toLowerCase()
					+ " (needs registration): " + text(qualifier));
			}
		}
	}

	private static String text(ASTNode node) {
		ASTNode declaration = node.getAncestor(DeclarationExternalDeclaration.class);
		return ASTPrinter.printCompact(declaration == null ? node : declaration)
			.strip();
	}

	private static <N extends ASTNode> List<N> nodes(Root root, Class<N> type) {
		return root.nodeIndex.getStream(type).toList();
	}

	/** 식별자 단위로 이름을 바꾼다. 멤버 접근과 스위즐({@code .name})은 바꾸지 않는다. */
	static String rename(String text, Map<String, String> names) {
		Matcher matcher = IDENTIFIER.matcher(text);
		StringBuilder out = new StringBuilder();
		while (matcher.find()) {
			String replacement = names.get(matcher.group());
			if (replacement == null || afterDot(text, matcher.start())) {
				continue;
			}
			matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	private static boolean afterDot(String text, int index) {
		for (int i = index - 1; i >= 0; i--) {
			char c = text.charAt(i);
			if (!Character.isWhitespace(c)) {
				return c == '.';
			}
		}
		return false;
	}
}
