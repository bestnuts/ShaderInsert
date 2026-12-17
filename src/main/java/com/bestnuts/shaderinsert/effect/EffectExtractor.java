package com.bestnuts.shaderinsert.effect;

import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.abstract_node.ASTNode;
import io.github.douira.glsl_transformer.ast.node.declaration.DeclarationMember;
import io.github.douira.glsl_transformer.ast.node.declaration.FunctionDeclaration;
import io.github.douira.glsl_transformer.ast.node.declaration.FunctionParameter;
import io.github.douira.glsl_transformer.ast.node.declaration.InterfaceBlockDeclaration;
import io.github.douira.glsl_transformer.ast.node.declaration.TypeAndInitDeclaration;
import io.github.douira.glsl_transformer.ast.node.expression.Expression;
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
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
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
 *     프래그먼트 코드는 디퍼드 셰이더팩으로 옮길 수 없어 자동 분류하지 않는다.</li>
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
	private static final Pattern LOCATION = Pattern.compile("location\\s*=\\s*(\\d+)");
	private static final Pattern LAYOUT = Pattern.compile("layout\\s*\\([^)]*\\)");
	private static final Pattern STRUCT_NAME = Pattern.compile("\\bstruct\\s+(\\w+)");
	private static final Pattern MEMBER_NAME = Pattern.compile("(\\w+)\\s*(?:\\[[^\\]]*\\])?\\s*;");
	private static final List<List<String>> ORTHOGRAPHIC_TESTS = List.of(
		tokens("ProjMat[2][3] == 0.0"), tokens("ProjMat[2][3] == 0"),
		tokens("0.0 == ProjMat[2][3]"), tokens("0 == ProjMat[2][3]"));
	private static final Set<String> TEXTURE_FUNCTIONS = Set.of("texture", "textureLod", "textureBias", "textureGrad");
	private static final String SAMPLER = "Sampler0";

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
		return new Analysis(vv, pv, vf, pf).run();
	}

	private static final class Analysis {
		private final Unit vanillaVertex, packVertex, vanillaFragment, packFragment;
		private final List<String> unclassified = new ArrayList<>();
		private final List<String> dropped = new ArrayList<>();

		Analysis(Unit vanillaVertex, Unit packVertex, Unit vanillaFragment, Unit packFragment) {
			this.vanillaVertex = vanillaVertex;
			this.packVertex = packVertex;
			this.vanillaFragment = vanillaFragment;
			this.packFragment = packFragment;
		}

		ProgramEffects run() {
			compareGlobals("vertex", vanillaVertex, packVertex);
			compareGlobals("fragment", vanillaFragment, packFragment);

			Kept fragment = fragment();
			// 프래그먼트 효과 코드가 읽는 varying을 버텍스 쪽 이름으로 찾는다. 26.4 셰이더는 location으로 짝짓는다.
			Map<String, String> fragmentToVertex = new LinkedHashMap<>();
			for (String name : intersect(fragment.reads(), packFragment.inputs.keySet())) {
				Io in = packFragment.inputs.get(name);
				Io out = packVertex.findOutput(in);
				if (out == null) {
					unclassified.add("fragment: no vertex output for varying " + name);
				} else {
					fragmentToVertex.put(name, out.name);
				}
			}
			Kept vertex = vertex(new LinkedHashSet<>(fragmentToVertex.values()));

			List<Varying> varyings = new ArrayList<>();
			Set<String> written = intersect(vertex.writes(), packVertex.outputs.keySet());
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
			if (!vertex.inputReplacements.isEmpty()) {
				vertexHooks.add(Hook.VS_INPUT);
			}
			if (!varyings.isEmpty()) {
				vertexHooks.add(Hook.VS_VARYING);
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
				stage(packFragment, fragment, fragment.hooks, false),
				List.copyOf(varyings), List.copyOf(unclassified), List.copyOf(dropped));
		}

		private void compareGlobals(String stage, Unit vanilla, Unit pack) {
			for (Global global : pack.globals.values()) {
				Global original = vanilla.globals.get(global.key);
				if (original != null && global.kind != Kind.OTHER && !original.tokens.equals(global.tokens)) {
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
			return new Kept(kept, Map.of(), uv, hooks);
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
			List<Stmt> kept = slice(packVertex.main, anchors, Set.of(), neededVaryings, excluded);
			reportUnused("vertex", alignment.added, kept, excluded, packVertex);
			return new Kept(kept, replacements, null, EnumSet.noneOf(Hook.class));
		}

		/**
		 * 문장을 거꾸로 훑으며 필요한 값을 정의하는 문장만 남긴다. {@code anchors}의 이름은 그 문장 위치에서 필요해지고,
		 * {@code roots}는 무조건 남기며, {@code live}의 이름은 {@code main()} 끝에서 필요하다.
		 */
		private static List<Stmt> slice(List<Stmt> statements, Map<Stmt, Set<String>> anchors, Set<Stmt> roots,
										Set<String> live, Set<Stmt> excluded) {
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
					needed.addAll(statement.reads);
				}
				Set<String> anchored = anchors.get(statement);
				if (anchored != null) {
					needed.addAll(anchored);
				}
			}
			return List.copyOf(kept);
		}

		private void reportUnused(String stage, List<Stmt> added, List<Stmt> kept, Set<Stmt> excluded, Unit pack) {
			for (Stmt statement : added) {
				if (kept.contains(statement) || excluded.contains(statement)) {
					continue;
				}
				if (statement.guiOnly) {
					dropped.add(stage + ": GUI-only branch: " + statement.text);
					continue;
				}
				Set<String> defines = statement.defines();
				if (!defines.isEmpty() && pack.outputs.keySet().containsAll(defines)) {
					dropped.add(stage + ": unused varying write: " + statement.text);
				} else {
					unclassified.add(stage + ": unclassified: " + statement.text);
				}
			}
		}

		private StageEffects stage(Unit pack, Kept kept, Set<Hook> hooks, boolean vertex) {
			if (kept.statements.isEmpty() && kept.inputReplacements.isEmpty()) {
				return StageEffects.EMPTY;
			}
			Set<String> used = new HashSet<>();
			for (Stmt statement : kept.statements) {
				used.addAll(statement.reads);
			}
			used.addAll(kept.inputReplacements.keySet());
			// 효과 코드가 부르는 전역 함수, 상수, 구조체를 고정점까지 모은다.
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
			Set<String> externals = new LinkedHashSet<>();
			for (String name : used) {
				if (pack.uniforms.contains(name) || vertex && pack.inputs.containsKey(name)) {
					externals.add(name);
				}
			}
			return new StageEffects(
				pack.globals.values().stream().filter(globals::contains).map(g -> g.text).toList(),
				kept.statements.stream().map(s -> s.text).toList(),
				Map.copyOf(kept.inputReplacements), kept.uvReplacement, Set.copyOf(externals), Set.copyOf(hooks));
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

	private record Kept(List<Stmt> statements, Map<String, String> inputReplacements, @Nullable String uvReplacement,
						Set<Hook> hooks) {
		static final Kept EMPTY = new Kept(List.of(), Map.of(), null, Set.of());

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
		final List<String> tokens;

		Global(String key, Kind kind, Set<String> defines, String text) {
			this.key = key;
			this.kind = kind;
			this.defines = defines;
			this.text = text;
			this.tokens = tokens(text);
		}

		Set<String> identifiers() {
			return tokens.stream().filter(EffectExtractor::isIdentifier).collect(Collectors.toSet());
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
		/** 정사영 투영 분기만 있던 문장. 본문을 비웠으므로 월드 패스에서는 하는 일이 없다 */
		final boolean guiOnly;

		Stmt(Statement node, Map<String, Set<Integer>> outParameters, Set<Statement> emptied) {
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
			}
			Root root = node.getRoot();
			for (Map.Entry<Class<ASTNode>, ? extends Set<ASTNode>> entry : root.nodeIndex.index.entrySet()) {
				String type = entry.getKey().getSimpleName();
				boolean assignment = type.endsWith("AssignmentExpression");
				boolean step = type.startsWith("Increment") || type.startsWith("Decrement");
				if (!assignment && !step) {
					continue;
				}
				for (ASTNode candidate : entry.getValue()) {
					if (!within(candidate, node)) {
						continue;
					}
					Expression target = candidate instanceof BinaryExpression binary ? binary.getLeft()
						: candidate instanceof UnaryExpression unary ? unary.getOperand() : null;
					String name = rootName(target);
					if (name != null) {
						writes.add(name);
					}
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
			this.guiOnly = node instanceof SelectionStatement selection && emptied.contains(selection) && !selection.hasIfFalse();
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

		static Unit parse(ASTParser parser, String source, String label) throws ExtractionException {
			TranslationUnit tu;
			try {
				tu = parser.parseTranslationUnit(RootSupplier.DEFAULT, source);
			} catch (RuntimeException e) {
				throw new ExtractionException(label + ": parse failed: " + e.getMessage(), e);
			}
			Unit unit = new Unit();
			CompoundStatement body = null;
			int index = 0;
			for (ExternalDeclaration declaration : tu.getChildren()) {
				if (declaration instanceof FunctionDefinition definition
					&& definition.getFunctionPrototype().getName().getName().equals("main")) {
					body = definition.getBody();
				} else {
					unit.add(declaration, index++);
				}
			}
			if (body == null) {
				throw new ExtractionException(label + ": no main()", null);
			}
			Set<Statement> emptied = unit.dropOrthographicBranches(parser, body);
			for (Statement statement : body.getStatements()) {
				unit.main.add(new Stmt(statement, unit.outParameters, emptied));
			}
			return unit;
		}

		private void add(ExternalDeclaration declaration, int index) {
			String text = ASTPrinter.printCompact(declaration).strip();
			if (declaration instanceof FunctionDefinition definition) {
				var prototype = definition.getFunctionPrototype();
				String name = prototype.getName().getName();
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
			if (inner instanceof FunctionDeclaration) {
				put(new Global("prototype " + String.join(" ", tokens(text)), Kind.CODE, Set.of(), text));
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

		private void put(Global global) {
			globals.putIfAbsent(global.key, global);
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

		/** 조건에 정사영 투영 검사가 AND로 들어간 분기(GUI 전용)의 본문을 비운다. */
		private Set<Statement> dropOrthographicBranches(ASTParser parser, CompoundStatement body) {
			List<SelectionStatement> branches = descendants(body, SelectionStatement.class).stream()
				.filter(selection -> conjuncts(selection.getCondition()).stream()
					.anyMatch(c -> ORTHOGRAPHIC_TESTS.contains(tokens(ASTPrinter.printCompact(c)))))
				.toList();
			Root root = body.getRoot();
			Set<Statement> emptied = new HashSet<>();
			for (SelectionStatement selection : branches) {
				if (within(selection, body)) {
					selection.setIfTrue(parser.parseStatement(root, "{}"));
					emptied.add(selection);
				}
			}
			return emptied;
		}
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

	private static <N extends ASTNode> List<N> descendants(ASTNode within, Class<N> type) {
		return within.getRoot().nodeIndex.getStream(type).filter(node -> within(node, within)).toList();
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
