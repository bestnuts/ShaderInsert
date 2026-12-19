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
import java.util.HashSet;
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
 * 바닐라 UBO 멤버는 Iris가 자기 UBO 블록 멤버로 바꾸는 compat 이름({@code gl_ProjectionMatrix} 등)으로 바꾼다.
 * 그래서 새 uniform 등록이 필요 없다. Iris는 셰이더팩 원문의 {@code iris_} 이름을 거부하므로 내부 이름은 직접 쓰지 않는다.
 * <p>
 * 효과가 선언한 이름(전역 함수, 상수, 구조체, {@code main()} 지역 변수)과 varying은 셰이더팩 심볼과 겹치지 않게 {@code si_} 접두사를 붙인다.
 * 표에 없는 바닐라 심볼을 쓰거나 새 uniform을 선언하는 효과는 {@link Mapped#unsupported()}에 이유를 남기고, 주입하지 않는다.
 */
public final class SymbolMapper {
	private SymbolMapper() {
	}

	/** 효과 심볼에 붙이는 접두사 */
	public static final String PREFIX = "si_";

	/**
	 * 셰이더팩 프로그램에서 쓸 이름으로 바꾼 한 단계의 효과.
	 *
	 * @param epilogue 셰이더팩 {@code main()} 뒤에 실행할 문장({@link Hook#VS_CLIP})
	 */
	public record MappedStage(List<String> globals, List<String> prologue, Map<String, String> inputReplacements,
							  @Nullable String uvReplacement, Set<Hook> hooks, boolean usesAlbedoSampler,
							  List<String> epilogue) {
		public static final MappedStage EMPTY = new MappedStage(List.of(), List.of(), Map.of(), null, Set.of(), false);

		public MappedStage(List<String> globals, List<String> prologue, Map<String, String> inputReplacements,
						   @Nullable String uvReplacement, Set<Hook> hooks, boolean usesAlbedoSampler) {
			this(globals, prologue, inputReplacements, uvReplacement, hooks, usesAlbedoSampler, List.of());
		}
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

	/**
	 * 바닐라 정점 입력. 버텍스 단계에서만 쓸 수 있다.
	 * {@code Color}: Iris는 compat와 core 경로 모두 {@code gl_Color}를 {@code iris_Color * ColorModulator}로 바꾼다.
	 * 원래 정점 색만 꺼내는 공개 이름은 없으므로, {@code ColorModulator}가 기본값(흰색)일 때만 바닐라 {@code Color}와 같다.
	 */
	private static final Map<String, String> VERTEX_INPUTS = Map.of(
		"Position", "gl_Vertex.xyz",
		"UV0", "gl_MultiTexCoord0.xy",
		"Color", "gl_Color",
		// Iris VanillaTransformer와 VanillaCoreTransformer가 gl_Normal을 정점 법선 입력으로 바꾼다.
		"Normal", "gl_Normal");

	/**
	 * 바닐라 UBO 멤버에 대응하는 셰이더팩 쪽 이름. Iris는 셰이더팩 원문의 {@code iris_} 이름 참조를 거부하므로
	 * (TransformPatcher internalPrefixes) Iris가 직접 넣는 블록 멤버({@code iris_ProjMat} 등)는 쓸 수 없고,
	 * Iris가 compat와 core 경로 모두에서 그 멤버로 바꾸는 이름을 쓴다. GameTime과 ColorModulator는 근사 식으로, 안개 값은 안개를 끄는 값으로 바꾼다.
	 */
	private static final Map<String, String> UNIFORMS = Map.ofEntries(
		// Iris는 reversed depth를 되돌린 값을 준다. x, y, w 성분(원근 여부, 화면 비율)은 바닐라와 같고 깊이 성분만 다르다.
		Map.entry("ProjMat", "gl_ProjectionMatrix"),
		Map.entry("ModelViewMat", "gl_ModelViewMatrix"),
		Map.entry("TextureMat", "gl_TextureMatrix[0]"),
		Map.entry("ScreenSize", "vec2(viewWidth, viewHeight)"),
		// 바닐라 GameTime은 24000틱(1200초)마다 0에서 1로 돈다. frameTimeCounter는 3600초마다 0으로 돌아가므로 fract로 이어진다.
		Map.entry("GameTime", "fract(frameTimeCounter / 1200.0)"),
		// 셰이더팩용 공개 이름이 없다. 아이템과 엔티티는 대부분 흰색이므로 흰색으로 둔다.
		Map.entry("ColorModulator", "vec4(1.0)"),
		// 안개는 셰이더팩이 한다. 안개 색의 알파를 0으로 두면 바닐라 apply_fog는 색을 바꾸지 않는다.
		Map.entry("FogColor", "vec4(0.0)"),
		Map.entry("FogEnvironmentalStart", "0.0"),
		Map.entry("FogEnvironmentalEnd", "0.0"),
		Map.entry("FogRenderDistanceStart", "0.0"),
		Map.entry("FogRenderDistanceEnd", "0.0"),
		Map.entry("FogSkyEnd", "0.0"),
		Map.entry("FogCloudsEnd", "0.0"));

	/** 셰이더팩 블록 텍스처 읽기를 감싸는 효과 함수의 매핑된 이름({@link Hook#FS_ALBEDO}) */
	public static final String ALBEDO_FUNCTION = PREFIX + EffectExtractor.ALBEDO;

	/** 셰이더팩 블록 텍스처 읽기를 감싸는 덮어쓰기 함수의 매핑된 이름({@link Hook#FS_OVERRIDE}) */
	public static final String OVERRIDE_FUNCTION = PREFIX + EffectExtractor.OVERRIDE_ALBEDO;

	/** 바닐라 심볼을 셰이더팩 쪽 이름으로 바꿀 수 있는지 */
	public static boolean isMapped(String name, boolean vertex) {
		return UNIFORMS.containsKey(name) || ALBEDO_SAMPLER.equals(name) || vertex && VERTEX_INPUTS.containsKey(name);
	}

	/** 그림자 패스에서 {@code ProjMat} 대신 쓰는 카메라 투영. 셰이더팩에 선언이 없으면 주입기가 선언한다 */
	public static final String SHADOW_PROJECTION = "gbufferProjection";

	/**
	 * 그림자 패스의 바뀐 이름. Iris 그림자 패스는 엔티티 정점에 그림자 시점 행렬({@code shadowModelView})을 CPU에서 미리 곱하고
	 * GPU modelview는 단위 행렬로 둔다(ShadowRenderer.renderEntities). 그래서 {@code Position}을 {@code shadowModelViewInverse}로
	 * 카메라 기준 월드 좌표로 되돌려 효과에 넘기고, 효과가 바꾼 위치는 {@code shadowModelView}로 다시 곱한다.
	 * {@code ModelViewMat}은 메인 패스와 같은 카메라 시점({@code gbufferModelView})으로 바꾼다.
	 */
	private static final Map<String, String> SHADOW_NAMES = Map.of(
		"ProjMat", SHADOW_PROJECTION,
		"ModelViewMat", "gbufferModelView",
		"Position", "(shadowModelViewInverse * gl_Vertex).xyz");

	/** 주입 코드가 쓸 수 있는 셰이더팩 uniform과 타입. 셰이더팩에 선언이 없으면 주입기가 선언한다 */
	public static final Map<String, String> PACK_UNIFORMS = new LinkedHashMap<>();

	static {
		for (String name : List.of(SHADOW_PROJECTION, "gbufferModelView", "shadowModelView", "shadowModelViewInverse")) {
			PACK_UNIFORMS.put(name, "mat4");
		}
		PACK_UNIFORMS.put("viewWidth", "float");
		PACK_UNIFORMS.put("viewHeight", "float");
		PACK_UNIFORMS.put("frameTimeCounter", "float");
	}

	/** {@link Hook#VS_CLIP} 효과가 만든 클립 좌표(바닐라 깊이 규약)와 바닐라 기본 클립 좌표를 담는 전역 */
	public static final String CLIP = PREFIX + "clip";
	public static final String CLIP_DEFAULT = PREFIX + "clipDefault";

	/**
	 * {@link Hook#VS_CLIP} 효과에서 {@code ProjMat}으로 쓰는 바닐라 투영. Iris가 {@code gl_ProjectionMatrix}에 적용한
	 * {@code iris_undoRevZ}를 되돌려 reversed depth 투영을 다시 만든다. 효과의 클립 좌표가 바닐라 규약(리소스팩이 쓰는
	 * {@code hfReverseDepth} 같은 상수 깊이 포함) 그대로 나오게 하고, 셰이더팩 {@code main()} 뒤에서 셰이더팩 규약으로 바꾼다.
	 */
	private static final String VANILLA_PROJECTION = PREFIX + "vanillaProjection";

	private static List<String> clipGlobals(boolean zeroToOne) {
		String undo = zeroToOne ? "0.5 * (p[i][3] - p[i][2])" : "-p[i][2]";
		// Iris DepthTransformer가 셰이더팩 main() 뒤에 하는 변환의 역. 덮어쓴 값도 Iris 변환을 거쳐 바닐라 값으로 돌아간다.
		String toPack = zeroToOne ? "c.w - 2.0 * c.z" : "-c.z";
		return List.of(
			"vec4 " + CLIP + ";",
			"vec4 " + CLIP_DEFAULT + ";",
			"mat4 " + VANILLA_PROJECTION + "(mat4 p) { for (int i = 0; i < 4; i++) { p[i][2] = " + undo + "; } return p; }",
			"vec4 " + PREFIX + "clipToPack(vec4 c) { c.z = " + toPack + "; return c; }",
			"bool " + PREFIX + "clipChanged(vec4 a, vec4 b) { return any(greaterThan(abs(a - b), vec4(1.0e-4 * max(abs(b.w), 1.0)))); }");
	}

	private static final String CLIP_EPILOGUE = "if (" + PREFIX + "clipChanged(" + CLIP + ", " + CLIP_DEFAULT + ")) { gl_Position = "
		+ PREFIX + "clipToPack(" + CLIP + "); }";

	/** 블록 텍스처. 셰이더팩이 그 단계에서 쓰는 이름(gtexture, texture, tex)으로 바꾼다 */
	private static final String ALBEDO_SAMPLER = "Sampler0";

	private static final Pattern IDENTIFIER = Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*\\b");
	private static final Pattern STRUCT_OPEN = Pattern.compile("\\bstruct\\s+\\w+\\s*\\{");

	/**
	 * @param vertexSampler   셰이더팩 버텍스 단계의 블록 텍스처 이름. 선언이 없으면 주입기가 이 이름으로 선언한다
	 * @param fragmentSampler 셰이더팩 프래그먼트 단계의 블록 텍스처 이름
	 */
	public static Mapped map(ProgramEffects effects, String vertexSampler, String fragmentSampler) {
		return map(effects, vertexSampler, fragmentSampler, false);
	}

	/**
	 * @param shadow 그림자 패스 프로그램이면 true. {@code Position}과 {@code ModelViewMat}은 {@link #SHADOW_NAMES} 설명대로 바꾸고,
	 *               {@code ProjMat}을 카메라 투영({@code gbufferProjection})으로 바꾼다.
	 *               그림자 패스의 투영은 그림자 정사영이라, {@code ProjMat}으로 원근 여부를 보는 효과가 메인 패스와 다르게 동작하기 때문이다.
	 *               {@code gbufferProjection}은 reversed depth가 아니므로 깊이 성분은 바닐라와 다르다
	 */
	public static Mapped map(ProgramEffects effects, String vertexSampler, String fragmentSampler, boolean shadow) {
		return map(effects, vertexSampler, fragmentSampler, shadow, true);
	}

	/**
	 * @param zeroToOne 장치의 클립 깊이 범위가 0~1이면 true(Vulkan). {@link Hook#VS_CLIP}의 깊이 변환에 쓴다
	 */
	public static Mapped map(ProgramEffects effects, String vertexSampler, String fragmentSampler, boolean shadow,
							 boolean zeroToOne) {
		if (shadow && effects.withoutClip() != null) {
			// 클립 좌표를 바꾸는 효과(화면 마커 등)는 그림자에 그리지 않는다.
			effects = effects.withoutClip();
		}
		List<String> unsupported = new ArrayList<>();
		Set<String> declared = new LinkedHashSet<>();
		Set<String> callables = new HashSet<>();
		declaredNames(effects.vertex(), "vertex", declared, callables, unsupported);
		declaredNames(effects.fragment(), "fragment", declared, callables, unsupported);
		// 변수와 매개변수 이름은 호출 자리에 올 수 없다. 내장 함수와 이름이 같아도(예: 매개변수 textureSize) 호출은 바꾸지 않는다.
		Set<String> variables = new HashSet<>(declared);
		variables.removeAll(callables);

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
		MappedStage vertex = stage(effects.vertex(), "vertex", true, vertexSampler, vertexNames, variables, declared, unsupported, shadow,
			zeroToOne);
		MappedStage fragment = stage(effects.fragment(), "fragment", false, fragmentSampler, fragmentNames, variables, declared,
			unsupported, shadow, zeroToOne);
		return new Mapped(vertex, fragment, List.copyOf(varyings), List.copyOf(unsupported));
	}

	private static MappedStage stage(StageEffects stage, String label, boolean vertex, String sampler,
									 Map<String, String> renames, Set<String> variables, Set<String> declared, List<String> unsupported,
									 boolean shadow, boolean zeroToOne) {
		if (stage.isEmpty()) {
			return MappedStage.EMPTY;
		}
		Map<String, String> names = new HashMap<>(renames);
		boolean clip = vertex && stage.hooks().contains(Hook.VS_CLIP);
		if (clip) {
			names.put("gl_Position", CLIP);
		}
		boolean usesSampler = false;
		for (String external : stage.externals()) {
			if (declared.contains(external)) {
				unsupported.add(label + ": " + external + " is both a vanilla symbol and declared by the effect");
				continue;
			}
			String target = shadow && SHADOW_NAMES.containsKey(external) ? SHADOW_NAMES.get(external) : UNIFORMS.get(external);
			if (clip && external.equals("ProjMat")) {
				target = VANILLA_PROJECTION + "(gl_ProjectionMatrix)";
			}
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
		List<String> globals = new ArrayList<>();
		List<String> prologue = new ArrayList<>();
		List<String> epilogue = new ArrayList<>();
		if (clip) {
			globals.addAll(clipGlobals(zeroToOne));
		}
		stage.globals().forEach(text -> globals.add(rename(text, names, variables)));
		stage.prologue().forEach(text -> prologue.add(rename(text, names, variables)));
		if (clip) {
			if (stage.clipDefault() == null) {
				unsupported.add(label + ": clip effect without the vanilla clip expression");
			} else {
				prologue.add(CLIP_DEFAULT + " = " + rename(stage.clipDefault(), names, variables) + ";");
				epilogue.add(CLIP_EPILOGUE);
			}
		}
		Map<String, String> inputs = new LinkedHashMap<>();
		stage.inputReplacements().forEach((input, value) -> {
			String mapped = rename(value, names, variables);
			if (shadow && input.equals("Position")) {
				// 셰이더팩은 그림자 시점 좌표를 기대하므로 되돌린 좌표를 다시 그림자 시점으로 보낸다.
				mapped = "(shadowModelView * vec4(" + mapped + ", 1.0)).xyz";
			}
			inputs.put(input, mapped);
		});
		String uv = stage.uvReplacement() == null ? null : rename(stage.uvReplacement(), names, variables);
		return new MappedStage(List.copyOf(globals), List.copyOf(prologue), inputs, uv, stage.hooks(), usesSampler,
			List.copyOf(epilogue));
	}

	/**
	 * 효과가 선언한 이름을 모은다. 전역 선언 중 uniform, in, out, buffer는 새 자원이라 등록 없이 쓸 수 없으므로 미지원으로 남긴다.
	 */
	private static void declaredNames(StageEffects stage, String label, Set<String> declared, Set<String> callables,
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
				callables.add(name);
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
				callables.add(struct.getName().getName());
			}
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
		return rename(text, names, Set.of());
	}

	/**
	 * @param variables 호출 자리({@code name(})에서는 바꾸지 않는 이름(효과가 선언한 변수와 매개변수)
	 */
	static String rename(String text, Map<String, String> names, Set<String> variables) {
		Matcher matcher = IDENTIFIER.matcher(text);
		StringBuilder out = new StringBuilder();
		List<int[]> structBodies = structBodies(text);
		while (matcher.find()) {
			String replacement = names.get(matcher.group());
			if (replacement == null || afterDot(text, matcher.start())
				|| isFieldDeclarator(text, matcher.start(), matcher.end(), structBodies)
				|| variables.contains(matcher.group()) && beforeCall(text, matcher.end())) {
				continue;
			}
			matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	/** {@code struct 이름 { ... }} 본문의 범위들. 필드 이름은 멤버 접근({@code a.b})과 맞아야 하므로 바꾸지 않는다 */
	private static List<int[]> structBodies(String text) {
		List<int[]> bodies = new ArrayList<>();
		Matcher matcher = STRUCT_OPEN.matcher(text);
		while (matcher.find()) {
			int close = text.indexOf('}', matcher.end());
			if (close > 0) {
				bodies.add(new int[] {matcher.end(), close});
			}
		}
		return bodies;
	}

	private static boolean isFieldDeclarator(String text, int start, int end, List<int[]> structBodies) {
		for (int[] body : structBodies) {
			if (start >= body[0] && end <= body[1]) {
				int next = end;
				while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
					next++;
				}
				return next < text.length() && (text.charAt(next) == ';' || text.charAt(next) == ',' || text.charAt(next) == '[');
			}
		}
		return false;
	}

	private static boolean beforeCall(String text, int end) {
		for (int i = end; i < text.length(); i++) {
			char c = text.charAt(i);
			if (!Character.isWhitespace(c)) {
				return c == '(';
			}
		}
		return false;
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
