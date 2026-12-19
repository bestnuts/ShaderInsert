package com.bestnuts.shaderinsert.effect;

import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode;
import io.github.douira.glsl_transformer.ast.node.abstract_node.InnerASTNode;
import io.github.douira.glsl_transformer.ast.traversal.ASTListener;
import io.github.douira.glsl_transformer.ast.traversal.ASTWalker;
import io.github.douira.glsl_transformer.ast.node.declaration.DeclarationMember;
import io.github.douira.glsl_transformer.ast.node.declaration.FunctionDeclaration;
import io.github.douira.glsl_transformer.ast.node.declaration.FunctionParameter;
import io.github.douira.glsl_transformer.ast.node.declaration.InterfaceBlockDeclaration;
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration;
import io.github.douira.glsl_transformer.ast.node.expression.ConditionExpression;
import io.github.douira.glsl_transformer.ast.node.expression.Expression;
import io.github.douira.glsl_transformer.ast.node.expression.LiteralExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.AssignmentExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.BooleanOrExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.EqualityExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.GreaterThanEqualExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.GreaterThanExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.InequalityExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.LessThanEqualExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.LessThanExpression;
import io.github.douira.glsl_transformer.ast.node.expression.unary.BooleanNotExpression;
import io.github.douira.glsl_transformer.ast.node.expression.unary.NegationExpression;
import io.github.douira.glsl_transformer.ast.node.expression.ReferenceExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.ArrayAccessExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.BinaryExpression;
import io.github.douira.glsl_transformer.ast.node.expression.binary.BooleanAndExpression;
import io.github.douira.glsl_transformer.ast.node.expression.unary.FunctionCallExpression;
import io.github.douira.glsl_transformer.ast.node.expression.unary.GroupingExpression;
import io.github.douira.glsl_transformer.ast.node.expression.unary.MemberAccessExpression;
import io.github.douira.glsl_transformer.ast.node.expression.unary.UnaryExpression;
import io.github.douira.glsl_transformer.ast.node.external_declaration.DeclarationExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.ExternalDeclaration;
import io.github.douira.glsl_transformer.ast.node.external_declaration.FunctionDefinition;
import io.github.douira.glsl_transformer.ast.node.statement.CompoundStatement;
import io.github.douira.glsl_transformer.ast.node.statement.Statement;
import io.github.douira.glsl_transformer.ast.node.statement.selection.SelectionStatement;
import io.github.douira.glsl_transformer.ast.node.statement.terminal.DeclarationStatement;
import io.github.douira.glsl_transformer.ast.node.statement.terminal.DiscardStatement;
import io.github.douira.glsl_transformer.ast.node.statement.terminal.ReturnStatement;
import io.github.douira.glsl_transformer.ast.print.ASTPrinter;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.query.RootSupplier;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 같은 define으로 전처리한 리소스팩 셰이더와 바닐라 셰이더를 AST로 비교해서 hook 단위 효과를 뽑는다(docs/design-b.md 3.2).
 * <p>
 * 비교 단위는 전역 선언과 {@code main()}의 최상위 문장이다.
 * <ol>
 *     <li>정사영 투영 검사({@code ProjMat[2][3] == 0.0})가 조건에 AND로 들어간 분기는 GUI 전용이다. Iris 월드 패스는
 *     원근 투영이라 이 조건이 항상 거짓이므로, 비교 전에 그 분기 본문을 비운다.</li>
 *     <li>{@code main()} 문장을 정규화한 토큰열로 짝짓는다. 똑같은 문장은 바닐라 코드다. 남은 바닐라 문장은 입력 이름
 *     하나를 다른 식별자로 바꾼 리소스팩 문장과 짝짓는다(예: {@code Position} → {@code pos}). 이 치환이 {@link Hook#VS_INPUT}과
 *     {@link Hook#FS_UV}의 근거다.</li>
 *     <li>hook이 읽는 값에서 거꾸로 따라가며(backward slice) 필요한 문장만 남긴다. 효과 코드가 읽는 varying은 버텍스 쪽에서도
 *     같은 방식으로 따라간다.</li>
 *     <li>분류하지 못한 차이는 주입하지 않고 {@link ProgramEffects#unclassified()}에 남긴다. 색을 덮어쓰고 바로 return하는
 *     프래그먼트 코드는 그대로 옮기지 않는다. 버텍스 {@code main()}이 일찍 돌아가는 프로그램은 두 {@code main()}을 통째로
 *     옮겨 표시된 픽셀의 albedo만 바꾼다({@link Hook#VS_OVERRIDE}).</li>
 * </ol>
 * 게임 클래스에 의존하지 않는다. glsl-transformer는 Iris가 번들한 것을 쓴다.
 */
public final class EffectExtractor {
	private EffectExtractor() {
	}

	/** 분석에 실패한 경우. 원인은 메시지에 담는다. */
	public static final class ExtractionException extends Exception {
		public ExtractionException(String message, @Nullable Throwable cause) {
			super(message, cause);
		}
	}

	private static final Pattern TOKEN = Pattern.compile(
		"(?:\\d+\\.\\d*|\\.\\d+|\\d+(?=[eE][+-]?\\d))(?:[eE][+-]?\\d+)?[fF]?(?:[lL][fF])?"
			+ "|0[xX][0-9a-fA-F]+[uU]?|\\d+[uU]?|[A-Za-z_]\\w*|\\S");
	private static final String CLIP = "gl_Position";
	private static final String VERTEX_COLOR = "Color";
	/** 프래그먼트로 옮긴 텍스처 뒤 색 효과 함수 이름. SymbolMapper가 {@code si_} 접두사를 붙인다 */
	static final String ALBEDO = "shaderinsertAlbedo";
	private static final Pattern FIELD_ASSIGNMENT = Pattern.compile("(\\w+)\\.(\\w+) = (.*);");
	/** 버텍스로 옮긴 틴트를 담는 지역 변수. SymbolMapper가 {@code si_} 접두사를 붙인다 */
	private static final String TINT = "shaderinsertTint";
	private static final Pattern COLOR_COPY = Pattern.compile("(\\w+) = Color;");
	private static final Pattern NO_ARGUMENT_CALL = Pattern.compile("(?:vec4 )?\\w+ = (\\w+)\\(\\);");
	private static final Pattern MULTIPLY = Pattern.compile("(\\w+) \\*= .*;");
	private static final Pattern RETURN_NAME = Pattern.compile("return (\\w+);");
	/** 프래그먼트 단계에서만 뜻이 있는 내장 이름과 함수 */
	private static final Set<String> FRAGMENT_ONLY = Set.of("gl_FragCoord", "gl_FrontFacing", "gl_PointCoord", "dFdx", "dFdy",
		"fwidth", "texture", "textureLod", "textureBias", "textureGrad", "texelFetch", "textureSize", "discard");
	/** 정점 텍스처 좌표를 그대로 출력에 옮기는 문장 */
	private static final Pattern UV_COPY = Pattern.compile("(\\w+) = UV0;");
	private static final Pattern LOCATION = Pattern.compile("location\\s*=\\s*(\\d+)");
	private static final Pattern LAYOUT = Pattern.compile("layout\\s*\\([^)]*\\)");
	private static final Pattern STRUCT_NAME = Pattern.compile("\\bstruct\\s+(\\w+)");
	private static final Pattern MEMBER_NAME = Pattern.compile("(\\w+)\\s*(?:\\[[^\\]]*\\])?\\s*;");
	private static final List<List<String>> ORTHOGRAPHIC_TESTS = List.of(
		tokens("ProjMat[2][3] == 0.0"), tokens("ProjMat[2][3] == 0"),
		tokens("0.0 == ProjMat[2][3]"), tokens("0 == ProjMat[2][3]"));
	private static final Set<String> TEXTURE_FUNCTIONS = Set.of("texture", "textureLod", "textureBias", "textureGrad");
	private static final String SAMPLER = "Sampler0";
	private static final String PROJECTION = "ProjMat";

	/**
	 * 리소스팩 쌍과 바닐라 쌍에서 효과를 뽑는다. 네 소스 모두 include를 펼치고 같은 매크로로 전처리한 결과여야 한다.
	 */
	public static ProgramEffects extract(String vanillaVertex, String packVertex, String vanillaFragment, String packFragment)
		throws ExtractionException {
		ASTParser parser = new ASTParser();
		parser.setThrowParseErrors(true);
		Unit vv = Unit.parse(parser, vanillaVertex, "vanilla vertex");
		Unit pv = Unit.parse(parser, packVertex, "pack vertex");
		Unit vf = Unit.parse(parser, vanillaFragment, "vanilla fragment");
		Unit pf = Unit.parse(parser, packFragment, "pack fragment");
		List<String> folded = new ArrayList<>(foldConstantVaryings(vv, vf));
		folded.addAll(foldConstantVaryings(pv, pf));
		for (Unit unit : List.of(vv, pv, vf, pf)) {
			unit.analyze();
		}
		ProgramEffects effects = new Analysis(vv, pv, vf, pf, folded, true).run();
		ProgramEffects base = effects.vertex().hooks().contains(Hook.VS_CLIP)
			// 그림자 패스와 클립 효과를 매핑할 수 없는 경우에 쓸 효과. 클립 계산 없이 다시 뽑는다.
			? new Analysis(vv, pv, vf, pf, folded, false).run() : null;
		if (hasEarlyReturn(pv) && effects.fragment().isEmpty()) {
			List<String> reasons = new ArrayList<>();
			ProgramEffects override = WholeOverride.build(vv, pv, pf, base == null ? effects : base, reasons);
			if (override != null) {
				return override;
			}
			List<String> unclassified = new ArrayList<>(effects.unclassified());
			reasons.forEach(reason -> unclassified.add("override left out: " + reason));
			effects = new ProgramEffects(effects.vertex(), effects.fragment(), effects.varyings(), List.copyOf(unclassified),
				effects.dropped());
		}
		return base == null ? effects : effects.withWithoutClip(base);
	}

	/** 리소스팩 버텍스 {@code main()}에 일찍 돌아가는 최상위 문장이 있는지(비운 GUI 분기 제외) */
	private static boolean hasEarlyReturn(Unit vertex) {
		return vertex.main.stream().anyMatch(statement -> statement.returns && statement.deadBranch == null);
	}

	/**
	 * {@link Hook#VS_OVERRIDE}와 {@link Hook#FS_OVERRIDE}: 리소스팩 버텍스와 프래그먼트 {@code main()}을 통째로 함수로 옮긴다.
	 * <p>
	 * 버텍스 {@code main()}의 {@code return;}마다 덮어쓰기 표시를 켠다. 셰이더팩은 표시가 켜진 정점의 색을 흰색으로 받고,
	 * 그 픽셀의 텍스처 값 대신 리소스팩 프래그먼트 {@code main()}이 만든 색을 albedo로 쓴다. 클립 좌표는 {@link Hook#VS_CLIP}처럼
	 * 바닐라 기본 식과 다를 때만 덮어쓴다(쿼드 확장, 숨김, 화면 고정 판). 바닐라 라이트맵은 흰색, 안개는 끈다(SymbolMapper).
	 * 조명과 안개는 셰이더팩이 하기 때문이다.
	 */
	private static final class WholeOverride {
		/** 덮어쓰기 표시 varying. 정점에서 일찍 돌아갔으면 1 */
		static final String FLAG = "shaderinsertOverride";
		private static final String VERTEX_MAIN = "shaderinsertVertexMain";
		private static final String FRAGMENT_MAIN = "shaderinsertFragmentMain";
		private static final String FRAGMENT_DONE = "shaderinsertFragmentDone";
		private static final String INPUT = "shaderinsertOverrideInput";
		private static final Pattern RETURN_VOID = Pattern.compile("\\breturn\\s*;");
		/** 바닐라 라이트맵 읽기. 조명은 셰이더팩이 하므로 흰색으로 둔다 */
		private static final Pattern LIGHTMAP = Pattern.compile("\\bsample_lightmap\\s*\\(\\s*Sampler2\\s*,\\s*UV2\\s*\\)");
		/** 바닐라 안개 함수(fog.glsl). 안개는 셰이더팩이 한다 */
		private static final String FOG = "apply_fog";

		private WholeOverride() {
		}

		/** 옮길 수 없으면 null이고 이유를 {@code reasons}에 남긴다 */
		static @Nullable ProgramEffects build(Unit vanillaVertex, Unit packVertex, Unit packFragment, ProgramEffects base,
											  List<String> reasons) {
			String clipDefault = vanillaClip(vanillaVertex);
			if (clipDefault == null) {
				reasons.add("vanilla vertex has no single gl_Position assignment");
				return null;
			}
			// 정사영 검사와 AND로 묶인 식은 월드 패스에서 거짓이다(GUI 전용 계산을 옮기지 않는다).
			packVertex.foldOrthographicConjunctions();
			packFragment.foldOrthographicConjunctions();
			String vertexBody = neutral(ASTPrinter.printCompact(packVertex.body).strip());
			vertexBody = RETURN_VOID.matcher(vertexBody).replaceAll(Matcher.quoteReplacement("{ " + FLAG + " = 1.0; return; }"));
			String fragmentBody = neutral(ASTPrinter.printCompact(packFragment.body).strip());
			Code vertex = Code.of(packVertex, vertexBody);
			Code fragment = Code.of(packFragment, fragmentBody);

			Io color = null;
			List<String> fragmentDeclarations = new ArrayList<>();
			for (Io output : packFragment.outputs.values()) {
				if (!fragment.used().contains(output.name)) {
					continue;
				}
				fragmentDeclarations.add(output.type + " " + output.name + output.array + ";");
				if (color == null || Integer.valueOf(0).equals(output.location)) {
					color = output;
				}
			}
			if (color == null || !color.type.equals("vec4") || !color.array.isEmpty()) {
				reasons.add("fragment writes no single vec4 color output");
				return null;
			}
			List<Varying> varyings = new ArrayList<>();
			Set<String> linked = new HashSet<>();
			for (String name : intersect(fragment.used(), packFragment.inputs.keySet())) {
				Io in = packFragment.inputs.get(name);
				Io out = packVertex.findOutput(in);
				if (out == null || !vertex.used().contains(out.name) || !linked.add(out.name)) {
					reasons.add("fragment input " + name + " is not written by the moved vertex code");
					return null;
				}
				varyings.add(new Varying(out.name, in.name, out.qualifiers, out.type, out.array, true));
			}
			varyings.add(new Varying(FLAG, FLAG, "flat", "float", "", true));
			List<String> vertexDeclarations = new ArrayList<>();
			for (Io output : packVertex.outputs.values()) {
				if (vertex.used().contains(output.name) && !linked.contains(output.name)) {
					vertexDeclarations.add(output.type + " " + output.name + output.array + ";");
				}
			}

			List<String> vertexGlobals = new ArrayList<>(vertexDeclarations);
			vertexGlobals.addAll(vertex.globals());
			vertexGlobals.add("void " + VERTEX_MAIN + "() " + vertexBody);
			Set<String> vertexExternals = new LinkedHashSet<>();
			for (String name : vertex.used()) {
				if (packVertex.uniforms.contains(name) || packVertex.inputs.containsKey(name)) {
					vertexExternals.add(name);
				}
			}
			for (String name : tokens(clipDefault)) {
				if (vanillaVertex.uniforms.contains(name) || vanillaVertex.inputs.containsKey(name)) {
					vertexExternals.add(name);
				}
			}
			vertexExternals.add(VERTEX_COLOR);
			StageEffects vertexStage = new StageEffects(List.copyOf(vertexGlobals),
				List.of(FLAG + " = 0.0;", VERTEX_MAIN + "();"),
				Map.of(VERTEX_COLOR, "(" + FLAG + " > 0.5 ? vec4(1.0) : " + VERTEX_COLOR + ")"), null,
				Set.copyOf(vertexExternals),
				Set.copyOf(EnumSet.of(Hook.VS_INPUT, Hook.VS_VARYING, Hook.VS_CLIP, Hook.VS_OVERRIDE)), clipDefault);

			List<String> fragmentGlobals = new ArrayList<>(fragmentDeclarations);
			fragmentGlobals.add("bool " + FRAGMENT_DONE + ";");
			fragmentGlobals.addAll(fragment.globals());
			fragmentGlobals.add("void " + FRAGMENT_MAIN + "() " + fragmentBody);
			fragmentGlobals.add("vec4 " + OVERRIDE_ALBEDO + "(vec4 " + INPUT + ") { if (" + FLAG + " < 0.5) { return " + INPUT
				+ "; } if (!" + FRAGMENT_DONE + ") { " + FRAGMENT_DONE + " = true; " + color.name + " = vec4(0.0); "
				+ FRAGMENT_MAIN + "(); } return " + color.name + "; }");
			Set<String> fragmentExternals = new LinkedHashSet<>(intersect(fragment.used(), packFragment.uniforms));
			StageEffects fragmentStage = new StageEffects(List.copyOf(fragmentGlobals), List.of(FRAGMENT_DONE + " = false;"),
				Map.of(), null, Set.copyOf(fragmentExternals), Set.of(Hook.FS_OVERRIDE));

			return new ProgramEffects(vertexStage, fragmentStage, List.copyOf(varyings), base.unclassified(), base.dropped(),
				base);
		}

		/**
		 * 셰이더팩이 대신하는 바닐라 계산을 지운다. 라이트맵 읽기는 흰색으로, {@code apply_fog(색, ...)}은 색 그대로 둔다.
		 * 안개 거리 varying과 안개 uniform을 넘기지 않아도 되게 한다.
		 */
		static String neutral(String text) {
			if (text.contains("sample_lightmap")) {
				text = LIGHTMAP.matcher(text).replaceAll("vec4(1.0)");
			}
			return text.contains(FOG) ? firstArgumentOnly(text, FOG) : text;
		}

		/** {@code function(a, b, ...)} 호출을 {@code (a)}로 바꾼다. 같은 이름의 함수 정의는 그대로 둔다 */
		private static String firstArgumentOnly(String text, String function) {
			Matcher matcher = Pattern.compile("(?<![\\w.])" + Pattern.quote(function) + "\\s*\\(").matcher(text);
			StringBuilder out = new StringBuilder();
			int position = 0;
			while (matcher.find(position)) {
				int open = matcher.end();
				int comma = -1;
				int close = -1;
				int depth = 0;
				for (int i = open; i < text.length() && close < 0; i++) {
					char c = text.charAt(i);
					if (c == '(' || c == '[') {
						depth++;
					} else if ((c == ')' || c == ']') && depth > 0) {
						depth--;
					} else if (c == ')') {
						close = i;
					} else if (c == ',' && depth == 0 && comma < 0) {
						comma = i;
					}
				}
				String before = text.substring(0, matcher.start()).stripTrailing();
				boolean definition = before.endsWith("vec4");
				if (close < 0 || comma < 0 || definition) {
					out.append(text, position, open);
					position = open;
					continue;
				}
				out.append(text, position, matcher.start()).append('(').append(text, open, comma).append(')');
				position = close + 1;
			}
			out.append(text, position, text.length());
			return out.toString();
		}

		/** 옮길 코드가 부르는 전역(함수, 상수, 구조체, 원형)을 고정점까지 모은 것. 전역 원문에도 {@link #neutral}을 적용한다 */
		private record Code(Set<String> used, List<String> globals) {
			static Code of(Unit pack, String body) {
				Set<String> used = new HashSet<>(identifiers(body));
				Map<Global, String> texts = new LinkedHashMap<>();
				Map<Global, Set<String>> reads = new HashMap<>();
				boolean changed = true;
				while (changed) {
					changed = false;
					for (Global global : pack.globals.values()) {
						if (global.kind != Kind.CODE || texts.containsKey(global) || intersect(global.defines, used).isEmpty()) {
							continue;
						}
						String text = neutral(global.text);
						texts.put(global, text);
						used.addAll(reads.computeIfAbsent(global, g -> text.equals(g.text) ? g.identifiers() : identifiers(text)));
						changed = true;
					}
				}
				List<String> globals = new ArrayList<>();
				for (Global global : pack.globals.values()) {
					String text = texts.get(global);
					if (text != null) {
						globals.add(text);
					}
				}
				return new Code(used, globals);
			}
		}

		/** 멤버 접근이 아닌 식별자 */
		private static Set<String> identifiers(String text) {
			List<String> tokens = tokens(text);
			Set<String> out = new HashSet<>();
			for (int i = 0; i < tokens.size(); i++) {
				if (isIdentifier(tokens.get(i)) && (i == 0 || !tokens.get(i - 1).equals("."))) {
					out.add(tokens.get(i));
				}
			}
			return out;
		}

		/** 바닐라가 {@code gl_Position}에 넣는 식. 없으면 null */
		private static @Nullable String vanillaClip(Unit vanillaVertex) {
			List<Stmt> writers = vanillaVertex.main.stream().filter(statement -> statement.writes.contains(CLIP)).toList();
			if (writers.size() != 1 || !writers.get(0).text.startsWith(CLIP + " = ") || !writers.get(0).text.endsWith(";")) {
				return null;
			}
			String text = writers.get(0).text;
			return text.substring(CLIP.length() + 3, text.length() - 1).strip();
		}
	}

	/** 덮어쓰기 표시가 켜진 픽셀의 셰이더팩 텍스처 값을 리소스팩 색으로 바꾸는 함수 이름. SymbolMapper가 {@code si_} 접두사를 붙인다 */
	static final String OVERRIDE_ALBEDO = "shaderinsertOverrideAlbedo";

	private static final class Analysis {
		private final Unit vanillaVertex, packVertex, vanillaFragment, packFragment;
		private final List<String> unclassified = new ArrayList<>();
		private final List<String> dropped = new ArrayList<>();

		/** {@link Hook#VS_CLIP}을 찾는다 */
		private final boolean clip;
		/** 프래그먼트에서 버텍스로 옮긴 틴트 계산. 없으면 null */
		private @Nullable Tint tint;

		Analysis(Unit vanillaVertex, Unit packVertex, Unit vanillaFragment, Unit packFragment, List<String> folded, boolean clip) {
			this.clip = clip;
			this.dropped.addAll(folded);
			this.vanillaVertex = vanillaVertex;
			this.packVertex = packVertex;
			this.vanillaFragment = vanillaFragment;
			this.packFragment = packFragment;
		}

		ProgramEffects run() {
			compareGlobals("vertex", vanillaVertex, packVertex);
			compareGlobals("fragment", vanillaFragment, packFragment);

			tint = tint();
			Kept fragment = fragment();
			Map<String, String> fragmentToVertex = new LinkedHashMap<>();
			Set<String> missing = new LinkedHashSet<>();
			int unclassifiedBefore = unclassified.size();
			int droppedBefore = dropped.size();
			Kept vertex = link(fragment, fragmentToVertex, missing);
			if (!missing.isEmpty() && tint != null && tint.albedo() != null) {
				// 텍스처 뒤 색 효과가 버텍스가 만들지 못하는 varying을 읽으면 그 효과만 빼고 팔레트 색 이동으로 돌아간다.
				unclassified.subList(unclassifiedBefore, unclassified.size()).clear();
				dropped.subList(droppedBefore, dropped.size()).clear();
				unclassified.add("fragment: albedo effect needs varying " + String.join(", ", missing)
					+ " that the kept vertex code does not write; left out");
				unclassifiedBefore = unclassified.size();
				tint = tint.withoutAlbedo();
				fragmentToVertex.clear();
				missing.clear();
				vertex = link(fragment, fragmentToVertex, missing);
			}
			if (!missing.isEmpty() && !fragment.statements.isEmpty()) {
				// 버텍스 효과 코드가 만들지 않는 varying을 읽는 프래그먼트 효과는 컴파일되지 않으므로 넣지 않는다.
				for (Stmt statement : fragment.statements) {
					unclassified.add("fragment: needs varying " + String.join(", ", missing)
						+ " that the kept vertex code does not write: " + statement.text);
				}
				fragment = new Kept(List.of(), Map.of(), null, EnumSet.noneOf(Hook.class), null);
				fragmentToVertex.clear();
				// 버텍스 분석을 다시 하므로 첫 분석이 남긴 기록은 지운다.
				List<String> notes = new ArrayList<>(unclassified.subList(unclassifiedBefore, unclassified.size()));
				unclassified.subList(unclassifiedBefore, unclassified.size()).clear();
				dropped.subList(droppedBefore, dropped.size()).clear();
				vertex = vertex(Set.of());
				notes.stream().filter(note -> note.startsWith("fragment: needs varying")).forEach(unclassified::add);
			}

			List<Varying> varyings = new ArrayList<>();
			Set<String> written = intersect(vertex.writes(), packVertex.outputs.keySet());
			if (vertex.clipDefault != null) {
				// 클립 계산이 부르는 함수 안에서 읽고 쓰는 출력도 선언해야 컴파일된다(예: waypoint의 lightColor).
				written.addAll(intersect(withGlobals(packVertex, vertex.reads()).used(), packVertex.outputs.keySet()));
			}
			for (String name : written) {
				Io out = packVertex.outputs.get(name);
				String fragmentName = null;
				for (Map.Entry<String, String> entry : fragmentToVertex.entrySet()) {
					if (entry.getValue().equals(name)) {
						fragmentName = entry.getKey();
					}
				}
				varyings.add(new Varying(name, fragmentName, out.qualifiers, out.type, out.array,
					!vanillaVertex.outputs.containsKey(name)));
			}

			Set<Hook> vertexHooks = EnumSet.noneOf(Hook.class);
			if (!vertex.inputReplacements.isEmpty() || tint != null) {
				vertexHooks.add(Hook.VS_INPUT);
			}
			if (!varyings.isEmpty()) {
				vertexHooks.add(Hook.VS_VARYING);
			}
			if (vertex.clipDefault != null) {
				vertexHooks.add(Hook.VS_CLIP);
			}
			if (vertexHooks.isEmpty() && !vertex.statements.isEmpty()) {
				// 입력도 바꾸지 않고 넘기는 값도 없는 버텍스 코드는 결과에 영향이 없다.
				for (Stmt statement : vertex.statements) {
					dropped.add("vertex: no effect: " + statement.text);
				}
				vertex = Kept.EMPTY;
			}
			return new ProgramEffects(
				stage(packVertex, vertex, vertexHooks, true),
				stage(packFragment, fragment, fragmentHooks(fragment), false),
				List.copyOf(varyings), List.copyOf(unclassified), List.copyOf(dropped));
		}

		/**
		 * 프래그먼트 효과 코드가 읽는 varying을 버텍스 쪽 이름으로 찾고 그것을 만드는 버텍스 코드를 고른다. 26.4 셰이더는 location으로 짝짓는다.
		 * 효과가 부르는 전역 함수 안에서 읽는 varying도 넘겨야 한다. 버텍스가 만들지 못하는 varying은 {@code missing}에 넣는다.
		 */
		private Kept link(Kept fragment, Map<String, String> fragmentToVertex, Set<String> missing) {
			Set<String> reads = new HashSet<>(fragment.reads());
			if (tint != null && tint.albedo() != null) {
				reads.addAll(tint.albedo().reads());
			}
			for (String name : intersect(withGlobals(packFragment, reads).used(), packFragment.inputs.keySet())) {
				Io in = packFragment.inputs.get(name);
				Io out = packVertex.findOutput(in);
				if (out == null) {
					missing.add(name);
				} else {
					fragmentToVertex.put(name, out.name);
				}
			}
			Kept vertex = vertex(new LinkedHashSet<>(fragmentToVertex.values()));
			Set<String> produced = vertex.writes();
			fragmentToVertex.forEach((fragmentName, vertexName) -> {
				if (!produced.contains(vertexName)) {
					missing.add(fragmentName);
				}
			});
			return vertex;
		}

		private void compareGlobals(String stage, Unit vanilla, Unit pack) {
			for (Global global : pack.globals.values()) {
				Global original = vanilla.globals.get(global.key);
				if (original != null && global.kind != Kind.OTHER && !original.tokens().equals(global.tokens())) {
					unclassified.add(stage + ": changed vanilla declaration " + global.key);
				}
			}
		}

		private Kept fragment() {
			Alignment alignment = Alignment.of(vanillaFragment, packFragment, vanillaFragment.inputs.keySet());
			alignment.reportRemoved("fragment", unclassified);

			String uv = null;
			Map<Stmt, Set<String>> anchors = new HashMap<>();
			for (Substitution substitution : alignment.substitutions) {
				for (Map.Entry<String, String> entry : substitution.mapping.entrySet()) {
					if (isTextureCoordinate(substitution.vanilla, entry.getKey()) && (uv == null || uv.equals(entry.getValue()))) {
						uv = entry.getValue();
						anchors.computeIfAbsent(substitution.pack, s -> new HashSet<>()).add(uv);
					} else {
						unclassified.add("fragment: replaced " + entry.getKey() + " with " + entry.getValue() + " in: "
							+ substitution.vanilla.text);
					}
				}
			}

			Set<Stmt> excluded = new HashSet<>();
			Set<Stmt> discards = new LinkedHashSet<>();
			for (Stmt statement : alignment.added) {
				if (statement.returns) {
					excluded.add(statement);
					unclassified.add("fragment: early return (manifest only): " + statement.text);
				} else if (!intersect(statement.writes, packFragment.outputs.keySet()).isEmpty()) {
					excluded.add(statement);
					unclassified.add("fragment: writes output: " + statement.text);
				} else if (statement.discardOnly) {
					discards.add(statement);
				}
			}

			List<Stmt> kept = slice(packFragment.main, anchors, discards, Set.of(), excluded);
			Set<Hook> hooks = EnumSet.noneOf(Hook.class);
			if (uv != null) {
				hooks.add(Hook.FS_UV);
			}
			if (kept.stream().anyMatch(discards::contains)) {
				hooks.add(Hook.FS_DISCARD);
			}
			reportUnused("fragment", alignment.added, kept, excluded, packFragment);
			return new Kept(kept, Map.of(), uv, hooks, null);
		}

		private Kept vertex(Set<String> neededVaryings) {
			Alignment alignment = Alignment.of(vanillaVertex, packVertex, vanillaVertex.inputs.keySet());
			alignment.reportRemoved("vertex", unclassified);

			Map<String, String> replacements = new LinkedHashMap<>();
			Map<Stmt, Set<String>> anchors = new HashMap<>();
			for (Substitution substitution : alignment.substitutions) {
				for (Map.Entry<String, String> entry : substitution.mapping.entrySet()) {
					String previous = replacements.putIfAbsent(entry.getKey(), entry.getValue());
					if (previous != null && !previous.equals(entry.getValue())) {
						unclassified.add("vertex: " + entry.getKey() + " replaced by both " + previous + " and " + entry.getValue());
					}
					anchors.computeIfAbsent(substitution.pack, s -> new HashSet<>()).add(entry.getValue());
				}
			}

			Set<Stmt> excluded = new HashSet<>();
			for (Stmt statement : alignment.added) {
				if (statement.returns) {
					excluded.add(statement);
					unclassified.add("vertex: early return: " + statement.text);
				}
			}
			Stmt clipStatement = clip ? clipStatement(alignment, excluded) : null;
			String clipDefault = null;
			if (clipStatement != null) {
				clipDefault = vanillaClip(replacements);
				if (clipDefault == null) {
					clipStatement = null;
				}
			}
			List<Stmt> kept = clipStatement == null
				? slice(packVertex.main, anchors, Set.of(), neededVaryings, excluded)
				: slice(packVertex.main, anchors, Set.of(clipStatement), neededVaryings, excluded, packVertex);
			if (clipStatement != null && !readsUniform(kept)) {
				// 카메라 행렬을 읽지 않는 클립 좌표는 화면에 고정된 도형이다(서버 팩 sky.vsh의 전체 화면 원판). 리소스팩 자신의
				// 프래그먼트가 픽셀마다 그리기 위한 것이라 셰이더팩에서는 정점 보간 값이 어긋나기만 한다.
				dropped.add("vertex: screen-fixed clip position that reads no uniform: " + clipStatement.text);
				clipStatement = null;
				clipDefault = null;
				kept = slice(packVertex.main, anchors, Set.of(), neededVaryings, excluded);
			}
			if (clipStatement != null) {
				// 텍스처 좌표를 받는 출력을 클립 계산이 바꾸면(waypoint가 그림 칸으로 옮김) 셰이더팩도 그 좌표를 읽게 한다.
				for (Stmt statement : kept) {
					Matcher matcher = UV_COPY.matcher(statement.text);
					if (matcher.matches() && packVertex.outputs.containsKey(matcher.group(1))) {
						replacements.putIfAbsent("UV0", matcher.group(1));
					}
				}
			}
			reportUnused("vertex", alignment.added, kept, excluded, packVertex);
			return new Kept(kept, replacements, null, EnumSet.noneOf(Hook.class), clipDefault);
		}

		private Set<Hook> fragmentHooks(Kept fragment) {
			Set<Hook> hooks = EnumSet.noneOf(Hook.class);
			hooks.addAll(fragment.hooks);
			if (tint != null && tint.albedo() != null) {
				hooks.add(Hook.FS_ALBEDO);
			}
			return hooks;
		}

		/** 문장들이 (부르는 전역 함수를 거쳐) uniform을 하나라도 읽는지 */
		private boolean readsUniform(List<Stmt> statements) {
			Set<String> reads = new HashSet<>();
			statements.forEach(statement -> reads.addAll(statement.reads));
			Set<String> used = withGlobals(packVertex, reads).used();
			return !intersect(used, packVertex.uniforms).isEmpty() || !intersect(used, vanillaVertex.uniforms).isEmpty();
		}

		/**
		 * 리소스팩이 클립 좌표를 직접 정하는 문장. {@code main()} 최상위에서 {@code gl_Position}을 쓰는 새 문장이 {@code gl_Position = 식;}
		 * 하나뿐이고 일찍 돌아오는 문장이 {@code gl_Position}을 쓰지 않을 때만 고른다. 아니면 null
		 */
		private @Nullable Stmt clipStatement(Alignment alignment, Set<Stmt> excluded) {
			List<Stmt> writers = alignment.added.stream()
				.filter(statement -> !excluded.contains(statement) && statement.writes.contains(CLIP))
				.toList();
			if (writers.size() != 1 || !writers.get(0).text.startsWith(CLIP + " = ")) {
				return null;
			}
			if (excluded.stream().anyMatch(statement -> statement.writes.contains(CLIP))) {
				unclassified.add("vertex: gl_Position is also written by an early return; clip effect left out");
				return null;
			}
			return writers.get(0);
		}

		/** 바닐라가 {@code gl_Position}에 넣는 식. 효과가 바꾼 정점 입력은 효과 쪽 이름으로 바꾼다. 없으면 null */
		private @Nullable String vanillaClip(Map<String, String> replacements) {
			List<Stmt> writers = vanillaVertex.main.stream().filter(statement -> statement.writes.contains(CLIP)).toList();
			if (writers.size() != 1 || !writers.get(0).text.startsWith(CLIP + " = ") || !writers.get(0).text.endsWith(";")) {
				return null;
			}
			String text = writers.get(0).text;
			String expression = text.substring(CLIP.length() + 3, text.length() - 1).strip();
			for (Map.Entry<String, String> entry : replacements.entrySet()) {
				expression = expression.replaceAll("\\b" + Pattern.quote(entry.getKey()) + "\\b",
					Matcher.quoteReplacement(entry.getValue()));
			}
			return expression;
		}

		/**
		 * 문장을 거꾸로 훑으며 필요한 값을 정의하는 문장만 남긴다. {@code anchors}의 이름은 그 문장 위치에서 필요해지고,
		 * {@code roots}는 무조건 남기며, {@code live}의 이름은 {@code main()} 끝에서 필요하다.
		 */
		private static List<Stmt> slice(List<Stmt> statements, Map<Stmt, Set<String>> anchors, Set<Stmt> roots,
										Set<String> live, Set<Stmt> excluded) {
			return slice(statements, anchors, roots, live, excluded, null);
		}

		/**
		 * @param through null이 아니면 남긴 문장이 부르는 전역 함수 안에서 읽는 이름까지 따라간다(그 단위의 전역)
		 */
		private static List<Stmt> slice(List<Stmt> statements, Map<Stmt, Set<String>> anchors, Set<Stmt> roots,
										Set<String> live, Set<Stmt> excluded, @Nullable Unit through) {
			Set<String> needed = new HashSet<>(live);
			Deque<Stmt> kept = new ArrayDeque<>();
			for (int i = statements.size() - 1; i >= 0; i--) {
				Stmt statement = statements.get(i);
				if (excluded.contains(statement)) {
					continue;
				}
				boolean keep = roots.contains(statement)
					|| !intersect(statement.defines(), needed).isEmpty();
				if (keep) {
					kept.addFirst(statement);
					needed.addAll(through == null ? statement.reads : readsThrough(through, statement.reads));
				}
				Set<String> anchored = anchors.get(statement);
				if (anchored != null) {
					needed.addAll(anchored);
				}
			}
			return List.copyOf(kept);
		}

		/**
		 * 남기지 않은 새 문장을 분류한다. 비운 분기, 쓰이지 않는 varying 쓰기, 그런 문장만 읽는 지역 변수 계산은 버림으로,
		 * 나머지는 미분류로 기록한다.
		 */
		private void reportUnused(String stage, List<Stmt> added, List<Stmt> kept, Set<Stmt> excluded, Unit pack) {
			Map<Stmt, String> dead = new LinkedHashMap<>();
			boolean changed = true;
			while (changed) {
				changed = false;
				for (Stmt statement : added) {
					if (kept.contains(statement) || excluded.contains(statement) || dead.containsKey(statement)) {
						continue;
					}
					String reason = deadReason(statement, pack, dead);
					if (reason != null) {
						dead.put(statement, reason);
						changed = true;
					}
				}
			}
			for (Stmt statement : added) {
				if (kept.contains(statement) || excluded.contains(statement)) {
					continue;
				}
				String reason = dead.get(statement);
				if (reason != null) {
					dropped.add(stage + ": " + reason + ": " + statement.text);
				} else {
					unclassified.add(stage + ": unclassified: " + statement.text);
				}
			}
		}

		private static @Nullable String deadReason(Stmt statement, Unit pack, Map<Stmt, String> dead) {
			if (statement.deadBranch != null) {
				return statement.deadBranch;
			}
			Set<String> defines = statement.defines();
			if (defines.isEmpty()) {
				return null;
			}
			if (pack.outputs.keySet().containsAll(defines)) {
				return "unused varying write";
			}
			for (String name : defines) {
				if (name.startsWith("gl_") || pack.outputs.containsKey(name)) {
					return null;
				}
				for (Stmt other : pack.main) {
					if (other != statement && !dead.containsKey(other) && other.reads.contains(name)) {
						return null;
					}
				}
			}
			return "unused local";
		}

		/**
		 * 프래그먼트 {@code main()}이 부르는 매개변수 없는 함수가 텍스처를 곱하기 전에 정점 색만으로 새 틴트를 계산하면(서버 팩 item의
		 * 팔레트 색), 그 계산을 버텍스로 옮겨 정점 입력 {@code Color}를 바꾼다. 셰이더팩도 텍스처에 정점 색을 곱하므로 같은 결과가 된다.
		 * 정점 색은 사각형 안에서 같다고 보고 정점마다 계산한다. 조건을 하나라도 벗어나면 null(옮기지 않는다).
		 */
		private @Nullable Tint tint() {
			// 1. 정점 Color를 그대로 복사하는 varying(프래그먼트 쪽 이름)
			Set<String> tintInputs = new HashSet<>();
			for (Stmt statement : packVertex.main) {
				Matcher copy = COLOR_COPY.matcher(statement.text);
				if (!copy.matches() || !packVertex.outputs.containsKey(copy.group(1))) {
					continue;
				}
				String output = copy.group(1);
				if (packVertex.main.stream().filter(other -> other.writes.contains(output)).count() != 1) {
					continue;
				}
				for (Io in : packFragment.inputs.values()) {
					Io out = packVertex.findOutput(in);
					if (out != null && out.name.equals(output)) {
						tintInputs.add(in.name);
					}
				}
			}
			if (tintInputs.isEmpty()) {
				return null;
			}
			for (Stmt call : packFragment.main) {
				Matcher matcher = NO_ARGUMENT_CALL.matcher(call.text);
				FunctionDefinition function = matcher.matches() ? packFragment.functions.get(matcher.group(1)) : null;
				if (function == null || !function.getFunctionPrototype().getParameters().isEmpty()) {
					continue;
				}
				Tint found = tintIn(function, tintInputs);
				if (found != null) {
					return found;
				}
			}
			return null;
		}

		private @Nullable Tint tintIn(FunctionDefinition function, Set<String> tintInputs) {
			List<Stmt> body = new ArrayList<>();
			for (Statement statement : function.getBody().getStatements()) {
				body.add(new Stmt(statement, packFragment.outParameters, Map.of()));
			}
			// 2. 함수가 돌려주는 변수(틴트)와, 텍스처 값을 그 변수에 곱하는 첫 문장 {@code c *= ...}.
			// 다른 변수(효과 바탕 등)에 텍스처를 먼저 곱해도 틴트는 돌려주는 변수로 정한다.
			Matcher returned = body.isEmpty() ? null : RETURN_NAME.matcher(body.get(body.size() - 1).text);
			if (returned == null || !returned.matches()) {
				return null;
			}
			String tint = returned.group(1);
			Set<String> textureValues = new HashSet<>();
			int multiply = -1;
			for (int i = 0; i < body.size() && multiply < 0; i++) {
				Stmt statement = body.get(i);
				if (statement.tokens.stream().anyMatch(TEXTURE_FUNCTIONS::contains)) {
					textureValues.addAll(statement.defines());
					continue;
				}
				Matcher matcher = MULTIPLY.matcher(statement.text);
				if (matcher.matches() && matcher.group(1).equals(tint) && !intersect(statement.reads, textureValues).isEmpty()) {
					multiply = i;
				}
			}
			if (multiply < 0) {
				return null;
			}
			// 3. 곱하기 전까지 틴트 값을 만드는 문장만 거꾸로 따라간다. 구조체 필드(a.b)는 따로 본다.
			Set<String> needed = new HashSet<>(Set.of(tint));
			Deque<Stmt> kept = new ArrayDeque<>();
			for (int i = multiply - 1; i >= 0; i--) {
				Stmt statement = body.get(i);
				FieldAccess access = FieldAccess.of(statement);
				boolean relevant = access.writes.stream().anyMatch(write -> needed.stream().anyMatch(n -> overlaps(write, n)))
					|| statement.declares.stream().anyMatch(d -> needed.contains("@" + d)
					|| needed.stream().anyMatch(n -> overlaps(d, n)));
				if (!relevant) {
					continue;
				}
				if (statement.returns || statement.tokens.contains("discard")) {
					return null;
				}
				kept.addFirst(statement);
				for (String killed : access.kills) {
					needed.removeIf(n -> n.equals(killed) || n.startsWith(killed + "."));
				}
				for (String declared : statement.declares) {
					needed.removeIf(n -> n.equals(declared) || n.startsWith(declared + ".") || n.equals("@" + declared));
				}
				needed.addAll(access.reads);
				for (String write : access.writes) {
					if (!statement.declares.contains(root(write))) {
						needed.add("@" + root(write));
					}
				}
			}
			// 4. 틴트를 실제로 바꾸는 문장이 있어야 하고, 프래그먼트에서만 쓸 수 있는 값은 읽지 않아야 한다.
			String result = tint;
			if (kept.stream().noneMatch(statement -> statement.writes.contains(result))
				|| kept.stream().noneMatch(statement -> statement.declares.contains(result))) {
				return null;
			}
			// 옮길 문장이 읽는 이름(필드와 스위즐 제외, 선언 타입 포함) 중 그 안에서 선언하지 않은 것
			Set<String> free = new HashSet<>();
			Set<String> locallyDeclared = new HashSet<>();
			for (Stmt statement : kept) {
				List<String> tokens = statement.tokens;
				for (int i = 0; i < tokens.size(); i++) {
					if (isIdentifier(tokens.get(i)) && (i == 0 || !tokens.get(i - 1).equals("."))) {
						free.add(tokens.get(i));
					}
				}
				locallyDeclared.addAll(statement.declares);
			}
			free.removeAll(locallyDeclared);
			needed.forEach(n -> free.add(root(n.startsWith("@") ? n.substring(1) : n)));
			free.removeAll(locallyDeclared);
			Set<String> forbidden = new HashSet<>(packFragment.inputs.keySet());
			forbidden.addAll(packFragment.uniforms);
			forbidden.addAll(FRAGMENT_ONLY);
			forbidden.removeAll(tintInputs);
			Closure closure = withGlobals(packFragment, free);
			if (!intersect(closure.used(), forbidden).isEmpty()
				|| kept.stream().anyMatch(statement -> statement.tokens.stream().anyMatch(FRAGMENT_ONLY::contains))) {
				return null;
			}
			// 5. 버텍스 코드: 지역 변수가 가리기 전의 틴트 varying은 정점 입력 Color로 바꿔 블록 하나로 넣는다.
			List<String> globals = new ArrayList<>();
			for (Global global : packFragment.globals.values()) {
				if (!closure.globals().contains(global)) {
					continue;
				}
				Global same = packVertex.globals.get(global.key);
				if (same == null) {
					globals.add(global.text);
				} else if (!same.tokens().equals(global.tokens())) {
					return null;
				}
			}
			// 같은 이름의 지역 변수가 varying을 가리면 그 뒤로는 지역 변수를 다른 이름으로 바꾼다(선언문의 초기값은 아직 varying이다).
			Map<String, String> names = new HashMap<>();
			tintInputs.forEach(input -> names.put(input, VERTEX_COLOR));
			StringBuilder block = new StringBuilder("{");
			for (Stmt statement : kept) {
				Map<String, String> locals = new HashMap<>();
				for (String declared : statement.declares) {
					if (tintInputs.contains(declared)) {
						locals.put(declared, TINT + "_" + declared);
					}
				}
				int equals = statement.text.indexOf('=');
				if (locals.isEmpty() || equals < 0) {
					names.putAll(locals);
					block.append(' ').append(SymbolMapper.rename(statement.text, names));
				} else {
					block.append(' ').append(SymbolMapper.rename(statement.text.substring(0, equals), locals))
						.append(SymbolMapper.rename(statement.text.substring(equals), names));
					names.putAll(locals);
				}
			}
			block.append(' ').append(TINT).append(" = ").append(SymbolMapper.rename(tint, names)).append("; }");
			Set<String> reads = new HashSet<>(free);
			reads.removeAll(tintInputs);
			reads.add(VERTEX_COLOR);
			return new Tint(List.of("vec4 " + TINT + ";", block.toString()), TINT, List.copyOf(globals), Set.copyOf(reads),
				albedo(body, multiply, tint));
		}

		/**
		 * 텍스처를 곱한 뒤에도 틴트를 바꾸는 문장(애니메이션 효과)이 있으면 함수 전체를 프래그먼트 함수 {@code shaderinsertAlbedo}로 옮긴다
		 * ({@link Hook#FS_ALBEDO}). 셰이더팩의 블록 텍스처 읽기를 이 함수로 감싸고 셰이더팩이 곱하는 정점 색은 흰색으로 둔다.
		 * 아무 데서도 읽지 않는 구조체 필드 대입과, 셰이더팩에서 만들 수 없는 varying(바닐라 조명 등)을 읽는 문장은 뺀다.
		 * 뺀 문장이 이름을 선언하면 옮기지 않는다(null).
		 */
		private @Nullable Albedo albedo(List<Stmt> body, int multiply, String tint) {
			boolean changes = false;
			for (int i = multiply + 1; i < body.size() - 1; i++) {
				changes |= body.get(i).writes.contains(tint);
			}
			if (!changes) {
				return null;
			}
			Set<String> locals = new HashSet<>();
			body.forEach(statement -> locals.addAll(statement.declares));
			List<Stmt> statements = new ArrayList<>(body.subList(0, body.size() - 1));
			// 쓰이지 않는 필드 대입을 고정점까지 뺀다(필드를 읽는 곳: 남은 문장과 그 문장이 부르는 함수).
			boolean removed = true;
			while (removed) {
				Set<String> fieldsRead = new HashSet<>();
				Set<String> reads = new HashSet<>();
				for (Stmt statement : statements) {
					Matcher assignment = FIELD_ASSIGNMENT.matcher(statement.text);
					List<String> tokens = assignment.matches() && locals.contains(assignment.group(1))
						? tokens(assignment.group(3)) : statement.tokens;
					fieldsRead.addAll(fieldsAfterDot(tokens));
					reads.addAll(statement.reads);
				}
				for (Global global : withGlobals(packFragment, reads).globals()) {
					if (!global.key.startsWith("struct ")) {
						fieldsRead.addAll(fieldsAfterDot(global.tokens()));
					}
				}
				removed = statements.removeIf(statement -> {
					Matcher assignment = FIELD_ASSIGNMENT.matcher(statement.text);
					return assignment.matches() && locals.contains(assignment.group(1)) && !fieldsRead.contains(assignment.group(2));
				});
			}
			// 같은 이름의 지역 변수가 선언되기 전에 읽는 이름은 바깥(varying, uniform, 전역)의 값이다.
			List<String> texts = new ArrayList<>();
			Set<String> reads = new HashSet<>();
			Set<String> declaredSoFar = new HashSet<>();
			for (Stmt statement : statements) {
				Set<String> outer = new HashSet<>(statement.reads);
				outer.removeAll(declaredSoFar);
				boolean unavailable = outer.stream()
					.anyMatch(name -> packFragment.inputs.containsKey(name) && unavailableVarying(name));
				if (unavailable) {
					if (!statement.declares.isEmpty()) {
						return null;
					}
					dropped.add("fragment: albedo effect reads a varying the shaderpack cannot get: " + statement.text);
					continue;
				}
				texts.add(statement.text);
				reads.addAll(outer);
				declaredSoFar.addAll(statement.declares);
			}
			if (!declaredSoFar.contains(tint)) {
				reads.add(tint);
			}
			String text = "vec4 " + ALBEDO + "(vec4 " + ALBEDO + "Input) { " + String.join(" ", texts) + " return " + tint + "; }";
			return new Albedo(text, Set.copyOf(reads));
		}

		/**
		 * 프래그먼트 입력을 만드는 버텍스 문장이 매핑할 수 없는 바닐라 심볼(조명 방향, 라이트맵 등)을 읽거나, 만드는 문장이 없으면 true.
		 */
		private boolean unavailableVarying(String fragmentInput) {
			Io out = packVertex.findOutput(packFragment.inputs.get(fragmentInput));
			if (out == null) {
				return true;
			}
			Set<String> reads = new HashSet<>();
			boolean written = false;
			for (Stmt statement : packVertex.main) {
				if (statement.writes.contains(out.name)) {
					written = true;
					reads.addAll(statement.reads);
				}
			}
			if (!written) {
				return true;
			}
			for (String name : withGlobals(packVertex, reads).used()) {
				boolean vanilla = vanillaVertex.uniforms.contains(name) || vanillaVertex.inputs.containsKey(name)
					|| packVertex.uniforms.contains(name) || packVertex.inputs.containsKey(name);
				if (vanilla && !SymbolMapper.isMapped(name, true)) {
					return true;
				}
			}
			return false;
		}

		private StageEffects stage(Unit pack, Kept kept, Set<Hook> hooks, boolean vertex) {
			Tint tint = vertex ? this.tint : null;
			Albedo albedo = !vertex && this.tint != null ? this.tint.albedo() : null;
			if (kept.statements.isEmpty() && kept.inputReplacements.isEmpty() && tint == null && albedo == null) {
				return StageEffects.EMPTY;
			}
			Set<String> reads = new HashSet<>();
			Map<String, String> inputs = new LinkedHashMap<>(kept.inputReplacements);
			List<String> prologue = new ArrayList<>();
			List<String> foreign = new ArrayList<>();
			if (tint != null && tint.albedo() != null) {
				// 색은 프래그먼트 효과 함수가 모두 만들므로 셰이더팩이 곱하는 정점 색은 흰색으로 둔다.
				inputs.put(VERTEX_COLOR, "vec4(1.0)");
			} else if (tint != null) {
				reads.addAll(tint.reads());
				prologue.addAll(tint.prologue());
				foreign.addAll(tint.globals());
				inputs.put(VERTEX_COLOR, tint.result());
			}
			if (albedo != null) {
				reads.addAll(albedo.reads());
			}
			for (Stmt statement : kept.statements) {
				reads.addAll(statement.reads);
			}
			reads.addAll(inputs.keySet());
			if (kept.clipDefault != null) {
				tokens(kept.clipDefault).stream().filter(EffectExtractor::isIdentifier).forEach(reads::add);
			}
			Closure closure = withGlobals(pack, reads);
			Set<String> used = closure.used();
			Set<Global> globals = closure.globals();
			Set<String> externals = new LinkedHashSet<>();
			for (String name : used) {
				if (pack.uniforms.contains(name) || vertex && pack.inputs.containsKey(name)) {
					externals.add(name);
				}
			}
			if (kept.clipDefault != null) {
				// 바닐라 기본 식은 리소스팩이 선언하지 않은 바닐라 심볼을 쓸 수 있다(서버 팩 sky.vsh는 ProjMat을 선언하지 않는다).
				for (String name : tokens(kept.clipDefault)) {
					if (vanillaVertex.uniforms.contains(name) || vanillaVertex.inputs.containsKey(name)) {
						externals.add(name);
					}
				}
			}
			kept.statements.forEach(statement -> prologue.add(statement.text));
			pack.globals.values().stream().filter(globals::contains).map(g -> g.text).forEach(foreign::add);
			if (albedo != null) {
				foreign.add(albedo.text());
			}
			return new StageEffects(List.copyOf(foreign), List.copyOf(prologue), Map.copyOf(inputs), kept.uvReplacement,
				Set.copyOf(externals), Set.copyOf(hooks), kept.clipDefault);
		}

		/** 효과 코드가 읽는 이름에, 그 코드가 부르는 전역 함수, 상수, 구조체와 그것들이 읽는 이름을 고정점까지 더한다. */
		private static Closure withGlobals(Unit pack, Set<String> reads) {
			Set<String> used = new HashSet<>(reads);
			Set<Global> globals = new HashSet<>();
			boolean changed = true;
			while (changed) {
				changed = false;
				for (Global global : pack.globals.values()) {
					if (global.kind == Kind.CODE && !globals.contains(global) && !intersect(global.defines, used).isEmpty()) {
						globals.add(global);
						used.addAll(global.identifiers());
						changed = true;
					}
				}
			}
			return new Closure(used, globals);
		}

		private record Closure(Set<String> used, Set<Global> globals) {
		}

		/**
		 * 문장이 읽는 이름에, 부르는 전역 함수 안에서 읽는 이름을 더한다. 함수 안에서 대입만 하는 이름({@code lightColor = vec4(1.0);})은
		 * 앞 문장의 값이 필요 없으므로 넣지 않는다. 복합 대입({@code uv -= d;})은 읽기다.
		 */
		private static Set<String> readsThrough(Unit pack, Set<String> reads) {
			Set<String> out = new HashSet<>(reads);
			for (Global global : withGlobals(pack, reads).globals()) {
				List<String> tokens = global.tokens();
				for (int i = 0; i < tokens.size(); i++) {
					String token = tokens.get(i);
					if (!isIdentifier(token) || i > 0 && tokens.get(i - 1).equals(".")) {
						continue;
					}
					boolean assignedOnly = i + 1 < tokens.size() && tokens.get(i + 1).equals("=")
						&& (i + 2 >= tokens.size() || !tokens.get(i + 2).equals("="));
					if (!assignedOnly) {
						out.add(token);
					}
				}
			}
			return out;
		}

		/** 바닐라 문장에서 {@code name}이 모두 {@code texture(Sampler0, name)}의 좌표 인자로만 쓰였는지 본다. */
		private static boolean isTextureCoordinate(Stmt statement, String name) {
			long uses = statement.tokens.stream().filter(name::equals).count();
			long coordinates = descendants(statement.node, FunctionCallExpression.class).stream()
				.filter(call -> call.getFunctionName() != null && TEXTURE_FUNCTIONS.contains(call.getFunctionName().getName()))
				.filter(call -> call.getParameters().size() >= 2
					&& referenceName(call.getParameters().get(0)).equals(SAMPLER)
					&& referenceName(call.getParameters().get(1)).equals(name))
				.count();
			return uses > 0 && uses == coordinates;
		}
	}

	/** 버텍스로 옮긴 틴트 계산: 버텍스 문장, 결과 변수, 필요한 프래그먼트 전역, 읽는 이름 */
	private record Tint(List<String> prologue, String result, List<String> globals, Set<String> reads,
						@Nullable Albedo albedo) {
		Tint withoutAlbedo() {
			return new Tint(prologue, result, globals, reads, null);
		}
	}

	/** 프래그먼트로 옮긴 텍스처 뒤 색 효과 함수와 그 함수가 읽는 이름 */
	private record Albedo(String text, Set<String> reads) {
	}

	private static Set<String> fieldsAfterDot(List<String> tokens) {
		Set<String> fields = new HashSet<>();
		for (int i = 1; i < tokens.size(); i++) {
			if (tokens.get(i - 1).equals(".") && isIdentifier(tokens.get(i))) {
				fields.add(tokens.get(i));
			}
		}
		return fields;
	}

	/**
	 * 문장이 읽고 쓰는 이름을 구조체 필드 한 단계까지 나눠 본다({@code data.color}). 스위즐도 필드처럼 보이지만
	 * {@link #overlaps}가 뿌리 이름과 겹치는 것으로 처리한다. {@code kills}는 값을 통째로 덮어쓰는 대상이다.
	 */
	private record FieldAccess(Set<String> reads, Set<String> writes, Set<String> kills) {
		private static final Pattern PLAIN_ASSIGNMENT = Pattern.compile("(\\w+(?:\\.\\w+)?) = (.*);");

		static FieldAccess of(Stmt statement) {
			Set<String> writes = new LinkedHashSet<>(statement.writes);
			Set<String> kills = new LinkedHashSet<>();
			List<String> readTokens = statement.tokens;
			Matcher plain = PLAIN_ASSIGNMENT.matcher(statement.text);
			if (statement.node instanceof DeclarationStatement) {
				int equals = readTokens.indexOf("=");
				readTokens = equals < 0 ? List.of() : readTokens.subList(equals + 1, readTokens.size());
			} else if (plain.matches()) {
				writes.remove(root(plain.group(1)));
				writes.add(plain.group(1));
				kills.add(plain.group(1));
				readTokens = tokens(plain.group(2));
			}
			Set<String> reads = new LinkedHashSet<>();
			for (int i = 0; i < readTokens.size(); i++) {
				String token = readTokens.get(i);
				if (!isIdentifier(token) || i > 0 && readTokens.get(i - 1).equals(".")) {
					continue;
				}
				if (i + 2 < readTokens.size() && readTokens.get(i + 1).equals(".") && isIdentifier(readTokens.get(i + 2))) {
					reads.add(token + "." + readTokens.get(i + 2));
				} else {
					reads.add(token);
				}
			}
			return new FieldAccess(reads, writes, kills);
		}
	}

	private static String root(String name) {
		int dot = name.indexOf('.');
		return dot < 0 ? name : name.substring(0, dot);
	}

	/** 두 이름(뿌리 또는 뿌리.필드)이 같은 값을 가리킬 수 있는지 */
	private static boolean overlaps(String a, String b) {
		if (!root(a).equals(root(b))) {
			return false;
		}
		return a.equals(b) || a.indexOf('.') < 0 || b.indexOf('.') < 0;
	}

	private record Kept(List<Stmt> statements, Map<String, String> inputReplacements, @Nullable String uvReplacement,
						Set<Hook> hooks, @Nullable String clipDefault) {
		static final Kept EMPTY = new Kept(List.of(), Map.of(), null, Set.of(), null);

		Set<String> reads() {
			Set<String> reads = new HashSet<>();
			statements.forEach(s -> reads.addAll(s.reads));
			return reads;
		}

		Set<String> writes() {
			Set<String> writes = new LinkedHashSet<>();
			statements.forEach(s -> writes.addAll(s.writes));
			return writes;
		}
	}

	private record Substitution(Stmt vanilla, Stmt pack, Map<String, String> mapping) {
	}

	/** 바닐라와 리소스팩 {@code main()} 문장의 짝. */
	private static final class Alignment {
		final List<Substitution> substitutions = new ArrayList<>();
		final List<Stmt> removed = new ArrayList<>();
		/** 짝이 없는 리소스팩 문장. 리소스팩 순서 */
		final List<Stmt> added = new ArrayList<>();

		static Alignment of(Unit vanilla, Unit pack, Set<String> substitutable) {
			Alignment alignment = new Alignment();
			Set<Stmt> matched = new HashSet<>();
			Map<List<String>, Deque<Stmt>> byTokens = new HashMap<>();
			for (Stmt statement : pack.main) {
				byTokens.computeIfAbsent(statement.tokens, t -> new ArrayDeque<>()).add(statement);
			}
			List<Stmt> unmatched = new ArrayList<>();
			for (Stmt statement : vanilla.main) {
				Deque<Stmt> same = byTokens.get(statement.tokens);
				if (same != null && !same.isEmpty()) {
					matched.add(same.poll());
				} else {
					unmatched.add(statement);
				}
			}
			Map<String, String> mapping = new HashMap<>();
			for (Stmt statement : unmatched) {
				Substitution found = null;
				for (Stmt candidate : pack.main) {
					if (matched.contains(candidate)) {
						continue;
					}
					Map<String, String> local = substitute(statement.tokens, candidate.tokens, substitutable, mapping);
					if (local != null) {
						found = new Substitution(statement, candidate, local);
						break;
					}
				}
				if (found == null) {
					alignment.removed.add(statement);
				} else {
					matched.add(found.pack);
					mapping.putAll(found.mapping);
					alignment.substitutions.add(found);
				}
			}
			for (Stmt statement : pack.main) {
				if (!matched.contains(statement)) {
					alignment.added.add(statement);
				}
			}
			return alignment;
		}

		/** 두 토큰열이 치환 가능한 입력 이름만 다르면 그 치환을 돌려준다. 앞서 정한 치환과 어긋나면 null. */
		private static @Nullable Map<String, String> substitute(List<String> vanilla, List<String> pack,
																Set<String> substitutable, Map<String, String> fixed) {
			if (vanilla.size() != pack.size()) {
				return null;
			}
			Map<String, String> local = new HashMap<>();
			for (int i = 0; i < vanilla.size(); i++) {
				String from = vanilla.get(i);
				String to = pack.get(i);
				if (from.equals(to)) {
					continue;
				}
				if (!substitutable.contains(from) || !isIdentifier(to)) {
					return null;
				}
				String previous = fixed.containsKey(from) ? fixed.get(from) : local.get(from);
				if (previous != null && !previous.equals(to)) {
					return null;
				}
				local.put(from, to);
			}
			return local.isEmpty() ? null : local;
		}

		void reportRemoved(String stage, List<String> unclassified) {
			for (Stmt statement : removed) {
				unclassified.add(stage + ": vanilla statement changed or removed: " + statement.text);
			}
		}
	}

	private enum Kind {
		/** 효과 코드와 함께 옮길 수 있는 함수, 상수, 구조체 */
		CODE,
		UNIFORM,
		INPUT,
		OUTPUT,
		OTHER
	}

	private static final class Global {
		final String key;
		final Kind kind;
		final Set<String> defines;
		final String text;
		/** 큰 함수 원문은 토큰화도 비싸므로 비교나 의존성 계산에 쓸 때만 만든다 */
		private @Nullable List<String> tokens;

		Global(String key, Kind kind, Set<String> defines, String text) {
			this.key = key;
			this.kind = kind;
			this.defines = defines;
			this.text = text;
		}

		List<String> tokens() {
			if (tokens == null) {
				tokens = EffectExtractor.tokens(text);
			}
			return tokens;
		}

		/** 이 선언이 읽는 이름. 구조체 필드 선언 이름은 값을 읽는 것이 아니므로 뺀다(같은 이름의 varying과 헷갈리지 않게) */
		Set<String> identifiers() {
			List<String> tokens = tokens();
			boolean struct = key.startsWith("struct ");
			Set<String> out = new HashSet<>();
			for (int i = 0; i < tokens.size(); i++) {
				String token = tokens.get(i);
				String next = i + 1 < tokens.size() ? tokens.get(i + 1) : "";
				if (isIdentifier(token) && !(struct && (next.equals(";") || next.equals(",") || next.equals("[")))) {
					out.add(token);
				}
			}
			return out;
		}
	}

	/** 단계 사이 입출력 선언 하나. */
	private record Io(String name, @Nullable Integer location, String qualifiers, String type, String array) {
	}

	private static final class Stmt {
		final Statement node;
		final String text;
		final List<String> tokens;
		final Set<String> declares = new LinkedHashSet<>();
		final Set<String> writes = new LinkedHashSet<>();
		final Set<String> reads = new HashSet<>();
		final boolean returns;
		final boolean discardOnly;
		/** 본문을 비운 분기(GUI 전용, 상수로 거짓)의 이유. 월드 패스에서 하는 일이 없다. 아니면 null */
		final @Nullable String deadBranch;

		Stmt(Statement node, Map<String, Set<Integer>> outParameters, Map<Statement, String> emptied) {
			this.node = node;
			this.text = ASTPrinter.printCompact(node).strip();
			this.tokens = tokens(text);
			for (String token : tokens) {
				if (isIdentifier(token)) {
					reads.add(token);
				}
			}
			if (node instanceof DeclarationStatement declaration
				&& declaration.getDeclaration() instanceof TypeAndInitDeclaration typed) {
				for (DeclarationMember member : typed.getMembers()) {
					declares.add(member.getName().getName());
				}
				// 선언하는 이름은 이 문장이 읽는 값이 아니다(GLSL 초기값은 새 변수 자신을 읽을 수 없다).
				reads.removeAll(declares);
			}
			for (ASTNode candidate : modifications(node)) {
				Expression target = candidate instanceof BinaryExpression binary ? binary.getLeft()
					: candidate instanceof UnaryExpression unary ? unary.getOperand() : null;
				String name = rootName(target);
				if (name != null) {
					writes.add(name);
				}
			}
			// 사용자 함수의 out/inout 자리에 넘긴 변수는 바뀐다. 오버로드는 구분하지 않고 같은 이름의 out 자리를 모두 본다.
			for (FunctionCallExpression call : descendants(node, FunctionCallExpression.class)) {
				Set<Integer> positions = call.getFunctionName() == null ? null
					: outParameters.get(call.getFunctionName().getName());
				if (positions == null) {
					continue;
				}
				for (int position : positions) {
					if (position < call.getParameters().size()) {
						String name = rootName(call.getParameters().get(position));
						if (name != null) {
							writes.add(name);
						}
					}
				}
			}
			this.returns = !descendants(node, ReturnStatement.class).isEmpty();
			this.discardOnly = node instanceof SelectionStatement selection && !selection.hasIfFalse()
				&& isDiscard(selection.getIfTrue());
			this.deadBranch = node instanceof SelectionStatement selection && !selection.hasIfFalse() ? emptied.get(selection) : null;
		}

		Set<String> defines() {
			Set<String> defines = new HashSet<>(declares);
			defines.addAll(writes);
			return defines;
		}

		private static boolean isDiscard(Statement statement) {
			if (statement instanceof DiscardStatement) {
				return true;
			}
			return statement instanceof CompoundStatement compound && compound.getStatements().size() == 1
				&& compound.getStatements().get(0) instanceof DiscardStatement;
		}
	}

	private static final class Unit {
		final Map<String, Global> globals = new LinkedHashMap<>();
		final Map<String, Io> inputs = new LinkedHashMap<>();
		final Map<String, Io> outputs = new LinkedHashMap<>();
		final Set<String> uniforms = new HashSet<>();
		/** 함수 이름 → out/inout 매개변수 위치 */
		final Map<String, Set<Integer>> outParameters = new HashMap<>();
		final List<Stmt> main = new ArrayList<>();
		/** 본문을 파싱한 사용자 함수 정의. 오버로드된 이름은 null */
		final Map<String, FunctionDefinition> functions = new HashMap<>();
		/** 첫 문장이 {@code if (조건) return 상수;}인 함수. 상수 인자로 호출하면 조건을 미리 계산할 수 있다 */
		final Map<String, Guard> guards = new HashMap<>();
		/** 매개변수 하나로 정사영 검사만 반환하는 함수(예: {@code bool guiOrtho(mat4 m) { return m[2][3] == 0.0; }}) */
		final Set<String> orthographicHelpers = new HashSet<>();

		private ASTParser parser;
		private CompoundStatement body;
		/** 본문을 비운 분기와 그 이유 */
		private final Map<Statement, String> emptied = new HashMap<>();
		/** 파싱 전에 생략한 큰 함수 본문. 정의가 나오는 순서와 같다 */
		private final Deque<String> elidedBodies = new ArrayDeque<>();

		static Unit parse(ASTParser parser, String source, String label) throws ExtractionException {
			// 큰 함수 본문은 분류에 쓰이지 않으므로 파싱하지 않고, 전역 텍스트를 만들 때 원문을 되돌린다(LargeFunctions).
			LargeFunctions.Result elided = LargeFunctions.elide(source);
			TranslationUnit tu;
			try {
				tu = parser.parseTranslationUnit(RootSupplier.DEFAULT, elided.source());
			} catch (RuntimeException e) {
				throw new ExtractionException(label + ": parse failed: " + e.getMessage(), e);
			}
			Unit unit = new Unit();
			unit.elidedBodies.addAll(elided.bodies());
			CompoundStatement body = null;
			int index = 0;
			for (ExternalDeclaration declaration : tu.getChildren()) {
				if (declaration instanceof FunctionDefinition definition
					&& definition.getFunctionPrototype().getName().getName().equals("main")) {
					body = definition.getBody();
				} else {
					unit.add(declaration, index++);
					if (declaration instanceof FunctionDefinition definition && isOrthographicHelper(definition)) {
						unit.orthographicHelpers.add(definition.getFunctionPrototype().getName().getName());
					}
					if (declaration instanceof FunctionDefinition definition) {
						Guard guard = Guard.of(definition);
						if (guard != null) {
							// 오버로드가 있으면 어느 정의인지 알 수 없으므로 쓰지 않는다.
							String name = definition.getFunctionPrototype().getName().getName();
							if (unit.guards.containsKey(name)) {
								unit.guards.put(name, null);
							} else {
								unit.guards.put(name, guard);
							}
						}
					}
				}
			}
			if (body == null) {
				throw new ExtractionException(label + ": no main()", null);
			}
			unit.parser = parser;
			unit.body = body;
			unit.dropOrthographicBranches();
			return unit;
		}

		/** AST를 다 고친 뒤 {@code main()} 최상위 문장을 분석한다. */
		void analyze() {
			for (Statement statement : body.getStatements()) {
				main.add(new Stmt(statement, outParameters, emptied));
			}
		}

		/**
		 * {@code main()} 안에서 늘 같은 상수만 대입되는 출력 이름과 그 값(GLSL 식). 다른 상수 출력을 그대로 대입하는 것도 상수로 본다.
		 * 성분 대입, 복합 대입, out 인자로 바뀌는 출력은 상수가 아니다.
		 */
		Map<String, String> constantOutputs() {
			Map<String, List<Expression>> values = new HashMap<>();
			Set<String> variable = new HashSet<>();
			for (ASTNode node : modifications(body)) {
				Expression target = node instanceof BinaryExpression binary ? binary.getLeft()
					: node instanceof UnaryExpression unary ? unary.getOperand() : null;
				String name = rootName(target);
				if (name == null || !outputs.containsKey(name)) {
					continue;
				}
				if (node instanceof AssignmentExpression plain && plain.getLeft() instanceof ReferenceExpression) {
					values.computeIfAbsent(name, n -> new ArrayList<>()).add(plain.getRight());
				} else {
					variable.add(name);
				}
			}
			for (FunctionCallExpression call : descendants(body, FunctionCallExpression.class)) {
				Set<Integer> positions = call.getFunctionName() == null ? null : outParameters.get(call.getFunctionName().getName());
				if (positions != null) {
					for (int position : positions) {
						if (position < call.getParameters().size()) {
							variable.add(rootName(call.getParameters().get(position)));
						}
					}
				}
			}
			Map<String, String> constants = new LinkedHashMap<>();
			boolean changed = true;
			while (changed) {
				changed = false;
				for (Map.Entry<String, List<Expression>> entry : values.entrySet()) {
					String name = entry.getKey();
					if (variable.contains(name) || constants.containsKey(name)) {
						continue;
					}
					String value = null;
					List<String> canonical = null;
					boolean constant = true;
					for (Expression expression : entry.getValue()) {
						String text = constantText(expression, constants);
						if (text == null || canonical != null && !canonical.equals(tokens(text))) {
							constant = false;
							break;
						}
						value = text;
						canonical = tokens(text);
					}
					if (constant && value != null) {
						constants.put(name, value);
						changed = true;
					}
				}
			}
			return constants;
		}

		/** 리터럴과 타입 생성자로만 된 식, 또는 이미 상수인 출력 하나를 그대로 쓴 식이면 그 값의 GLSL 표기. 아니면 null. */
		private static @Nullable String constantText(Expression expression, Map<String, String> constants) {
			Expression bare = expression;
			while (bare instanceof GroupingExpression group) {
				bare = group.getOperand();
			}
			if (bare instanceof ReferenceExpression reference) {
				return constants.get(reference.getIdentifier().getName());
			}
			if (!descendants(expression, ReferenceExpression.class).isEmpty()) {
				return null;
			}
			boolean namedCall = descendants(expression, FunctionCallExpression.class).stream()
				.anyMatch(call -> call.getFunctionName() != null);
			return namedCall ? null : ASTPrinter.printCompact(expression).strip();
		}

		/** {@code main()}에서 주어진 입력 이름을 상수 식으로 바꾸고, 그 결과 조건이 항상 거짓이 된 분기의 본문을 비운다. */
		void substituteInputs(Map<String, String> constants) {
			Root root = body.getRoot();
			for (ReferenceExpression reference : descendants(body, ReferenceExpression.class)) {
				String value = constants.get(reference.getIdentifier().getName());
				if (value != null && within(reference, body)) {
					reference.replaceByAndDelete(parser.parseExpression(root, "(" + value + ")"));
				}
			}
			// 상수 인자로 부른 가드 함수는 가드 조건이 참이면 그 반환 상수로 바꾼다.
			for (FunctionCallExpression call : descendants(body, FunctionCallExpression.class)) {
				Guard guard = call.getFunctionName() == null ? null : guards.get(call.getFunctionName().getName());
				if (guard == null || !within(call, body) || outParameters.containsKey(call.getFunctionName().getName())
					|| guard.parameters.size() != call.getParameters().size()) {
					continue;
				}
				String condition = guard.condition;
				for (int i = 0; i < guard.parameters.size(); i++) {
					String argument = ASTPrinter.printCompact(call.getParameters().get(i)).strip();
					condition = condition.replaceAll("\\b" + Pattern.quote(guard.parameters.get(i)) + "\\b",
						Matcher.quoteReplacement("(" + argument + ")"));
				}
				if (Boolean.TRUE.equals(evaluate(parser.parseExpression(root, condition)))) {
					call.replaceByAndDelete(parser.parseExpression(root, "(" + guard.result + ")"));
				}
			}
			for (SelectionStatement selection : descendants(body, SelectionStatement.class)) {
				if (within(selection, body) && conjuncts(selection.getCondition()).stream()
					.anyMatch(c -> Boolean.FALSE.equals(evaluate(c)))) {
					selection.setIfTrue(parser.parseStatement(root, "{}"));
					emptied.put(selection, "constant-false branch");
				}
			}
		}

		private void add(ExternalDeclaration declaration, int index) {
			String text;
			if (declaration instanceof FunctionDefinition definition && isElided(definition)) {
				String body = elidedBodies.poll();
				if (body == null) {
					throw new IllegalStateException("elided function body without original text");
				}
				text = ASTPrinter.printCompact(definition.getFunctionPrototype()).strip() + " " + body;
			} else {
				text = ASTPrinter.printCompact(declaration).strip();
			}
			if (declaration instanceof FunctionDefinition definition) {
				var prototype = definition.getFunctionPrototype();
				String name = prototype.getName().getName();
				functions.put(name, functions.containsKey(name) || isElided(definition) ? null : definition);
				for (int i = 0; i < prototype.getParameters().size(); i++) {
					var parameterQualifier = prototype.getParameters().get(i).getType().getTypeQualifier();
					List<String> qualifiers = parameterQualifier == null ? List.of() : tokens(ASTPrinter.printCompact(parameterQualifier));
					if (qualifiers.contains("out") || qualifiers.contains("inout")) {
						outParameters.computeIfAbsent(name, n -> new HashSet<>()).add(i);
					}
				}
				String parameters = prototype.getParameters().stream()
					.map(EffectExtractor::parameterType).collect(Collectors.joining(","));
				put(new Global("function " + name + "(" + parameters + ")", Kind.CODE, Set.of(name), text));
				return;
			}
			if (!(declaration instanceof DeclarationExternalDeclaration external)) {
				put(new Global("other " + index, Kind.OTHER, Set.of(), text));
				return;
			}
			var inner = external.getDeclaration();
			if (inner instanceof FunctionDeclaration prototype) {
				// 원형도 그 함수 이름을 정의하는 것으로 본다. 함께 옮겨야 정의보다 앞선 호출이 컴파일된다.
				put(new Global("prototype " + String.join(" ", tokens(text)), Kind.CODE,
					Set.of(prototype.getFunctionPrototype().getName().getName()), text));
			} else if (inner instanceof InterfaceBlockDeclaration block) {
				String qualifier = ASTPrinter.printCompact(block.getTypeQualifier());
				Set<String> members = new LinkedHashSet<>();
				Matcher matcher = MEMBER_NAME.matcher(ASTPrinter.printCompact(block.getStructBody()));
				while (matcher.find()) {
					members.add(matcher.group(1));
				}
				boolean uniform = tokens(qualifier).contains("uniform");
				if (uniform) {
					uniforms.addAll(members);
				}
				put(new Global("block " + block.getBlockName().getName(), uniform ? Kind.UNIFORM : Kind.OTHER, members, text));
			} else if (inner instanceof TypeAndInitDeclaration typed) {
				var type = typed.getType();
				String qualifier = type.getTypeQualifier() == null ? "" : ASTPrinter.printCompact(type.getTypeQualifier());
				List<String> qualifierTokens = tokens(qualifier);
				Set<String> names = new LinkedHashSet<>();
				for (DeclarationMember member : typed.getMembers()) {
					names.add(member.getName().getName());
				}
				if (names.isEmpty()) {
					Matcher matcher = STRUCT_NAME.matcher(text);
					String name = matcher.find() ? matcher.group(1) : "#" + index;
					put(new Global("struct " + name, Kind.CODE, Set.of(name), text));
					return;
				}
				Kind kind = qualifierTokens.contains("uniform") ? Kind.UNIFORM
					: qualifierTokens.contains("in") ? Kind.INPUT
					: qualifierTokens.contains("out") ? Kind.OUTPUT : Kind.CODE;
				put(new Global("variable " + String.join(",", names), kind, names, text));
				if (kind == Kind.UNIFORM) {
					uniforms.addAll(names);
				} else if (kind == Kind.INPUT || kind == Kind.OUTPUT) {
					Matcher location = LOCATION.matcher(qualifier);
					Integer number = location.find() ? Integer.valueOf(location.group(1)) : null;
					String rest = LAYOUT.matcher(qualifier).replaceAll(" ")
						.replaceAll("\\b(in|out)\\b", " ").trim().replaceAll("\\s+", " ");
					String typeName = ASTPrinter.printCompact(type.getTypeSpecifier()).strip();
					for (DeclarationMember member : typed.getMembers()) {
						String array = member.getArraySpecifier() == null ? ""
							: ASTPrinter.printCompact(member.getArraySpecifier()).strip();
						Io io = new Io(member.getName().getName(), number, rest, typeName, array);
						(kind == Kind.INPUT ? inputs : outputs).put(io.name, io);
					}
				}
			} else {
				put(new Global("other " + index, Kind.OTHER, Set.of(), text));
			}
		}

		private static boolean isElided(FunctionDefinition definition) {
			var statements = definition.getBody().getStatements();
			return statements.size() == 1
				&& ASTPrinter.printCompact(statements.get(0)).strip().equals(LargeFunctions.MARKER + "();");
		}

		private void put(Global global) {
			globals.putIfAbsent(global.key, global);
		}

		/** 조건의 AND 항 중 하나가 정사영 검사({@code ProjMat[2][3] == 0.0} 또는 그것만 반환하는 함수 호출)인지 본다. */
		private boolean isOrthographic(Expression condition) {
			for (Expression conjunct : conjuncts(condition)) {
				if (ORTHOGRAPHIC_TESTS.contains(tokens(ASTPrinter.printCompact(conjunct)))) {
					return true;
				}
				if (conjunct instanceof FunctionCallExpression call && call.getFunctionName() != null
					&& orthographicHelpers.contains(call.getFunctionName().getName())
					&& call.getParameters().size() == 1
					&& referenceName(call.getParameters().get(0)).equals(PROJECTION)) {
					return true;
				}
			}
			return false;
		}

		/**
		 * {@code main()} 안에서 정사영 검사가 AND 항으로 들어간 식을 {@code false}로 바꾼다({@code bool live = ProjMat[2][3] == 0.0 && f();}).
		 * 분석을 마친 뒤 {@link WholeOverride}가 본문을 통째로 옮기기 전에만 부른다.
		 */
		void foldOrthographicConjunctions() {
			Root root = body.getRoot();
			for (int pass = 0; pass < 256; pass++) {
				BooleanAndExpression and = descendants(body, BooleanAndExpression.class).stream()
					.filter(this::isOrthographic)
					.findFirst().orElse(null);
				if (and == null) {
					break;
				}
				and.replaceByAndDelete(parser.parseExpression(root, "(false)"));
			}
		}

		@Nullable Io findOutput(Io input) {
			if (input.location != null) {
				for (Io output : outputs.values()) {
					if (input.location.equals(output.location)) {
						return output;
					}
				}
				return null;
			}
			return outputs.get(input.name);
		}

		/**
		 * 조건에 정사영 투영 검사가 AND로 들어간 분기(GUI 전용)의 본문을 비우고, 같은 조건의 삼항 연산자는 거짓 쪽 값으로 바꾼다.
		 */
		private void dropOrthographicBranches() {
			Root root = body.getRoot();
			// 바꾼 식 안에 다른 삼항 연산자가 있을 수 있으므로 더 바꿀 것이 없을 때까지 반복한다.
			for (int pass = 0; pass < 64; pass++) {
				ConditionExpression ternary = descendants(body, ConditionExpression.class).stream()
					.filter(c -> isOrthographic(c.getCondition()))
					.findFirst().orElse(null);
				if (ternary == null) {
					break;
				}
				String fallback = ASTPrinter.printCompact(ternary.getFalseExpression()).strip();
				ternary.replaceByAndDelete(parser.parseExpression(root, "(" + fallback + ")"));
			}
			List<SelectionStatement> branches = descendants(body, SelectionStatement.class).stream()
				.filter(selection -> isOrthographic(selection.getCondition()))
				.toList();
			for (SelectionStatement selection : branches) {
				if (within(selection, body)) {
					selection.setIfTrue(parser.parseStatement(root, "{}"));
					emptied.put(selection, "GUI-only branch");
				}
			}
		}
	}

	/**
	 * 버텍스가 늘 같은 상수를 넘기는 varying(GUI 분기를 비운 뒤 흔히 생긴다)을 프래그먼트에서 그 상수로 바꾼다.
	 * 상수가 된 조건의 분기가 사라지고, 그 varying은 더 넘길 필요가 없어진다.
	 */
	private static List<String> foldConstantVaryings(Unit vertex, Unit fragment) {
		Map<String, String> constants = vertex.constantOutputs();
		Map<String, String> inputs = new LinkedHashMap<>();
		for (Io input : fragment.inputs.values()) {
			Io output = vertex.findOutput(input);
			if (output != null && constants.containsKey(output.name)) {
				inputs.put(input.name, constants.get(output.name));
			}
		}
		if (inputs.isEmpty()) {
			return List.of();
		}
		fragment.substituteInputs(inputs);
		List<String> notes = new ArrayList<>();
		inputs.forEach((name, value) -> notes.add("fragment: constant varying " + name + " = " + value));
		return notes;
	}

	/** 리터럴만으로 된 비교와 논리식의 값. 알 수 없으면 null. 결과는 Double 또는 Boolean이다. */
	private static @Nullable Object evaluate(Expression expression) {
		if (expression instanceof GroupingExpression group) {
			return evaluate(group.getOperand());
		}
		if (expression instanceof LiteralExpression literal) {
			if (literal.isBoolean()) {
				return literal.getBoolean();
			}
			if (literal.isFloatingPoint()) {
				return literal.getFloating();
			}
			return literal.isInteger() ? (double) literal.getInteger() : null;
		}
		if (expression instanceof NegationExpression negation) {
			return evaluate(negation.getOperand()) instanceof Double value ? -value : null;
		}
		if (expression instanceof BooleanNotExpression not) {
			return evaluate(not.getOperand()) instanceof Boolean value ? !value : null;
		}
		if (!(expression instanceof BinaryExpression binary)) {
			return null;
		}
		Object left = evaluate(binary.getLeft());
		Object right = evaluate(binary.getRight());
		if (binary instanceof BooleanAndExpression) {
			if (Boolean.FALSE.equals(left) || Boolean.FALSE.equals(right)) {
				return false;
			}
			return Boolean.TRUE.equals(left) && Boolean.TRUE.equals(right) ? Boolean.TRUE : null;
		}
		if (binary instanceof BooleanOrExpression) {
			if (Boolean.TRUE.equals(left) || Boolean.TRUE.equals(right)) {
				return true;
			}
			return Boolean.FALSE.equals(left) && Boolean.FALSE.equals(right) ? Boolean.FALSE : null;
		}
		if (left == null || right == null) {
			return null;
		}
		if (binary instanceof EqualityExpression) {
			return left.equals(right);
		}
		if (binary instanceof InequalityExpression) {
			return !left.equals(right);
		}
		if (!(left instanceof Double a) || !(right instanceof Double b)) {
			return null;
		}
		if (binary instanceof GreaterThanExpression) {
			return a > b;
		}
		if (binary instanceof GreaterThanEqualExpression) {
			return a >= b;
		}
		if (binary instanceof LessThanExpression) {
			return a < b;
		}
		if (binary instanceof LessThanEqualExpression) {
			return a <= b;
		}
		return null;
	}

	/** 함수 첫 문장의 {@code if (condition) return result;}. 매개변수 이름은 조건 안에서 인자로 바꾼다. */
	private record Guard(List<String> parameters, String condition, String result) {
		static @Nullable Guard of(FunctionDefinition definition) {
			var statements = definition.getBody().getStatements();
			if (statements.isEmpty() || !(statements.get(0) instanceof SelectionStatement selection) || selection.hasIfFalse()) {
				return null;
			}
			Statement branch = selection.getIfTrue();
			if (branch instanceof CompoundStatement compound && compound.getStatements().size() == 1) {
				branch = compound.getStatements().get(0);
			}
			if (!(branch instanceof ReturnStatement ret) || ret.getExpression() == null
				|| !(evaluate(ret.getExpression()) instanceof Boolean)) {
				return null;
			}
			List<String> parameters = new ArrayList<>();
			for (FunctionParameter parameter : definition.getFunctionPrototype().getParameters()) {
				if (parameter.getName() == null) {
					return null;
				}
				parameters.add(parameter.getName().getName());
			}
			return new Guard(parameters, ASTPrinter.printCompact(selection.getCondition()).strip(),
				ASTPrinter.printCompact(ret.getExpression()).strip());
		}
	}

	private static boolean isOrthographicHelper(FunctionDefinition definition) {
		var prototype = definition.getFunctionPrototype();
		var statements = definition.getBody().getStatements();
		if (prototype.getParameters().size() != 1 || prototype.getParameters().get(0).getName() == null
			|| statements.size() != 1 || !(statements.get(0) instanceof ReturnStatement ret) || ret.getExpression() == null) {
			return false;
		}
		String parameter = prototype.getParameters().get(0).getName().getName();
		List<String> body = tokens(ASTPrinter.printCompact(ret.getExpression())).stream()
			.map(token -> token.equals(parameter) ? PROJECTION : token)
			.toList();
		return ORTHOGRAPHIC_TESTS.contains(body);
	}

	private static List<Expression> conjuncts(Expression expression) {
		List<Expression> out = new ArrayList<>();
		Deque<Expression> pending = new ArrayDeque<>();
		pending.push(expression);
		while (!pending.isEmpty()) {
			Expression current = pending.pop();
			if (current instanceof BooleanAndExpression and) {
				pending.push(and.getRight());
				pending.push(and.getLeft());
			} else if (current instanceof GroupingExpression group) {
				pending.push(group.getOperand());
			} else {
				out.add(current);
			}
		}
		return out;
	}

	private static String parameterType(FunctionParameter parameter) {
		String type = ASTPrinter.printCompact(parameter.getType()).strip();
		return parameter.getArraySpecifier() == null ? type : type + ASTPrinter.printCompact(parameter.getArraySpecifier()).strip();
	}

	/**
	 * {@code within} 아래(자신 포함)의 {@code type} 노드. 셰이더 전체 인덱스의 노드마다 조상을 거슬러 올라가면 큰 셰이더에서 느리므로,
	 * 하위 트리의 내부 노드를 먼저 모으고 노드나 그 부모가 거기에 있는지로 판정한다.
	 */
	private static <N extends ASTNode> List<N> descendants(ASTNode within, Class<N> type) {
		Set<ASTNode> inner = Collections.newSetFromMap(new IdentityHashMap<>());
		inner.add(within);
		ASTWalker.walk(new ASTListener() {
			@Override
			public void enterEveryNode(InnerASTNode node) {
				inner.add(node);
			}
		}, within);
		return within.getRoot().nodeIndex.getStream(type)
			.filter(node -> inner.contains(node) || inner.contains(node.getParent()))
			.toList();
	}

	/** {@code within} 아래의 대입(복합 대입 포함)과 증감 식. */
	private static List<ASTNode> modifications(ASTNode within) {
		List<ASTNode> out = new ArrayList<>();
		ASTWalker.walk(new ASTListener() {
			@Override
			public void enterEveryNode(InnerASTNode node) {
				String type = node.getClass().getSimpleName();
				if (type.endsWith("AssignmentExpression") || type.startsWith("Increment") || type.startsWith("Decrement")) {
					out.add(node);
				}
			}
		}, within);
		return out;
	}

	private static boolean within(ASTNode node, ASTNode ancestor) {
		return node == ancestor || node.hasAncestor(ancestor);
	}

	private static String referenceName(Expression expression) {
		return expression instanceof ReferenceExpression reference ? reference.getIdentifier().getName() : "";
	}

	/** {@code a.xy}, {@code a[i]}, {@code (a)}처럼 쓰기 대상이 되는 식의 바탕 변수 이름. */
	private static @Nullable String rootName(@Nullable Expression expression) {
		Expression current = expression;
		while (current != null) {
			if (current instanceof ReferenceExpression reference) {
				return reference.getIdentifier().getName();
			} else if (current instanceof MemberAccessExpression member) {
				current = member.getOperand();
			} else if (current instanceof ArrayAccessExpression array) {
				current = array.getLeft();
			} else if (current instanceof GroupingExpression group) {
				current = group.getOperand();
			} else {
				return null;
			}
		}
		return null;
	}

	/** 비교용 토큰열. 실수 리터럴은 값으로 정규화한다({@code 1.0}, {@code 1.0f}, {@code 1e0}이 같다). */
	static List<String> tokens(String text) {
		List<String> out = new ArrayList<>();
		Matcher matcher = TOKEN.matcher(text);
		while (matcher.find()) {
			out.add(canonical(matcher.group()));
		}
		return out;
	}

	private static String canonical(String token) {
		char first = token.charAt(0);
		boolean numeric = Character.isDigit(first) || first == '.' && token.length() > 1;
		boolean hex = token.length() > 1 && (token.charAt(1) == 'x' || token.charAt(1) == 'X');
		if (numeric && !hex && (token.indexOf('.') >= 0 || token.indexOf('e') >= 0 || token.indexOf('E') >= 0)) {
			String digits = token.replaceAll("(?:[lL][fF]|[fF])$", "");
			try {
				return "#" + Double.parseDouble(digits);
			} catch (NumberFormatException e) {
				return token;
			}
		}
		return token;
	}

	static boolean isIdentifier(String token) {
		char first = token.charAt(0);
		return Character.isLetter(first) || first == '_';
	}

	private static Set<String> intersect(Collection<String> a, Collection<String> b) {
		Set<String> out = new LinkedHashSet<>(a);
		out.retainAll(b);
		return out;
	}
}
