# ShaderInsert 타당성 조사 (2026-12-17)

목표: 리소스팩의 바닐라 코어 셰이더(`assets/minecraft/shaders/core/*`)를 모드가 골라내서,
Iris 셰이더팩이 켜져 있을 때 셰이더팩 프로그램에 넣고 다시 컴파일한다.
대상: MC Java 26.4 / Fabric / Sodium / Iris, OpenGL과 Vulkan 백엔드 둘 다.

## 1. 환경 사실관계

| 항목 | 내용 | 출처 신뢰도 |
|---|---|---|
| MC 26.2 | Vulkan 백엔드 실험 도입, 그래픽 API 옵션 추가 | 2차 기사 |
| MC 26.4 "Deep Freeze" (2026-12-08) | Vulkan이 기본값, OpenGL은 폴백(추후 제거 예정) | 2차 기사 |
| Vulkan 최소 요구 | Vulkan 1.2 + dynamic rendering + push descriptors | 2차 기사 (Mojang 26.2 노트 인용) |
| 렌더러 API | `com.mojang.renderpearl` (api / frontend / backend.vulkan 등), 백엔드 이름은 `GpuDevice.getDeviceInfo().backendName()` | **Iris 소스에서 직접 확인** |
| Iris | 기본 브랜치 `26.3-new`, Java 25, Loom 1.19.4, Sodium 0.9.3-beta.5, glsl-transformer 3.0.0-pre3. OpenGL과 Vulkan 둘 다 지원 (`GraphicsBackend`) | **소스 확인** |

## 2. Iris가 셰이더를 처리하는 방식 (소스 기준)

1. **바닐라 파이프라인 바꿔치기**: `MixinShaderManager_Overrides`가 `RenderSystem.getCompiledPipelineNullable`의
   반환값을 가로챈다. 셰이더팩이 켜져 있고 `IrisPipelines.getPipeline(iris, source)`가 `ShaderKey`를 돌려주면,
   바닐라 파이프라인 대신 Iris의 `ExtendedShader`를 쓴다.
   → **리소스팩 코어 셰이더가 셰이더팩과 함께 안 먹히는 근본 원인.** 키가 `null`인 파이프라인
   (주로 GUI 등)은 바닐라(=리소스팩) 셰이더가 그대로 쓰인다.
2. **1단계 GLSL 변환** `TransformPatcher.patchVanilla / patchSodium`: glsl-transformer AST로 호환 패치를 한다.
   입력은 `ProgramSource`(셰이더팩 gbuffers_* 소스)이고, 결과는 LRU 캐시에 들어간다.
3. **2단계 백엔드 맞춤** `TransformPatcher.patchProgram → VulkanShaderPatcher.patch`: Vulkan일 때
   uniform을 UBO/push constant로 내리고, `layout(set, binding)`과 sampler heap을 배치한다.
4. 최종 GLSL은 renderpearl 백엔드가 컴파일한다(Vulkan은 SPIR-V로 변환하는 것으로 추정, 26.4 디컴파일로 확인 필요).
   Iris는 Vulkan 파이프라인 캐시만 mixin으로 건드린다(`MixinVulkanRenderPipeline`).
5. Sodium 지형은 원래 바닐라 `terrain` 코어 셰이더를 쓰지 않는다. Iris가 없어도 리소스팩 지형 코어 셰이더는 효과가 없다.

## 3. 결론: 조건부로 가능

"코어 셰이더 파일 전체를 셰이더팩에 그대로 끼워 넣기"는 **불가능에 가깝다**:
- 계약이 서로 다르다. 코어 셰이더는 `ModelViewMat`, `ProjMat`, `Sampler0`, 단일 `fragColor`를 쓴다.
  셰이더팩 gbuffers는 `gbufferModelView`, `gtexture`, 다중 `colortex` 출력, 디퍼드 라이팅 전제를 쓴다.
  둘을 기계적으로 합치면 의미가 깨진다.
- 리소스팩 코어 셰이더는 "매직 컬러/좌표로 데이터를 전달하는" 해킹 용도가 많아서, 셰이더마다 의도가 다르다.

**가능한 설계 (권장 순서)**

### A. 선택적 우회 (난이도 낮음)
리소스팩이 덮어쓴 코어 셰이더를 감지한다(바닐라 jar 해시와 비교, 또는 리소스팩 메타데이터에 선언).
해당 `RenderPipeline`에 대해서는 Iris 오버라이드를 취소하고 리소스팩 셰이더를 쓴다.
- 구현: Iris mixin보다 나중에 실행되는 `getCompiledPipelineNullable` RETURN inject, 또는 `IrisPipelines.getPipeline` → `null`.
- 한계: 그 오브젝트는 셰이더팩 라이팅/그림자를 받지 못한다. colortex0에 "평면적으로" 그려진다.
- OpenGL과 Vulkan 둘 다 추가 작업이 없다(바닐라 경로).

### B. 스니펫 주입 + 재컴파일 (본 목표, 난이도 중상)
리소스팩에 선언 파일(예: `assets/<ns>/shaderinsert/*.json`)을 둔다.
"어떤 코어 셰이더의 어떤 훅(정점 변형, 색 변형, discard 조건 등)을 어떤 셰이더팩 프로그램 그룹에 넣을지"를 명시한다.
- 주입 지점: **1단계 입력(`ProgramSource` 또는 `patchVanilla/patchSodium` 진입)**.
  여기에 넣으면 2단계 Vulkan 리소스 변환이 새 uniform/sampler까지 자동으로 처리해서,
  **하나의 GLSL 경로로 OpenGL과 Vulkan을 둘 다 지원**할 수 있다.
- glsl-transformer(Iris가 이미 포함)로 AST를 조작한다. 함수 이름 충돌은 접두사를 붙여 피하고,
  `main()` 안 특정 지점(예: `gl_Position` 대입 직후, 최종 출력 대입 직전)에 호출을 삽입한다.
- 코어 셰이더 uniform 이름을 Iris uniform으로 매핑하는 표가 필요하다
  (`ModelViewMat`→`gbufferModelView`류, `GameTime`→`frameTimeCounter`류, `Sampler0`→`gtexture` 등).
- 주입 후 Iris의 `TransformPatcher` 캐시를 무효화하고 셰이더팩을 다시 불러온다(`Iris.reload()`).
- `ShaderKey` ↔ 바닐라 `RenderPipeline` ↔ 셰이더팩 프로그램(gbuffers_entities 등)의 대응표가 필요하다.

### C. 직접 SPIR-V / GL 프로그램 조작: 비권장
백엔드별로 따로 만들어야 하고, renderpearl 내부에 강하게 묶인다. 얻는 것이 없다.

## 4. 리스크

- **Iris 내부 API 의존**: 공개 API(`net.irisshaders.iris.api.v0`)에는 셰이더 소스 훅이 없다.
  mixin 대상(`TransformPatcher`, `IrisPipelines`, `ShaderCreator`)이 버전마다 바뀐다(26.3에서 대규모 Vulkan 재작성).
  → Iris 버전을 고정하고, 대상별로 실패해도 넘어가는 `@Pseudo`/조건부 mixin을 써야 한다.
- 26.4용 Iris 정식 소스 브랜치를 확인해야 한다(현재 기본 브랜치는 `26.3-new`, Modrinth에는 26.4 빌드가 있다고 함).
- 리소스팩 셰이더 품질에 따라 주입 후 컴파일이 실패할 수 있다 → 실패한 주입만 버리고 원본 셰이더팩으로 되돌리는 처리가 필수다.
- 라이선스: Iris LGPL-3.0, Sodium PolyForm Shield → mixin으로 연동하는 것은 문제가 없다. 코드를 복사하지 말 것.

## 5. 다음 단계 제안

1. Fabric 26.4 + Iris/Sodium 26.4 빌드로 Gradle(Kotlin DSL) 프로젝트 골격 만들기 (Java 25, Loom).
2. 26.4 디컴파일로 renderpearl 셰이더 로드 경로 확인 (`ShaderManager`, 코어 셰이더 GLSL→SPIR-V 경로).
3. PoC-A: 리소스팩 오버라이드 감지 + 선택적 우회.
4. PoC-B: `rendertype_entity_*` 한 종류에 대해 정점 변형 스니펫 하나를 주입하고, GL과 Vulkan에서 컴파일되는지 검증.

## 출처
- Iris 소스: https://github.com/IrisShaders/Iris (branch `26.3-new`)
- https://fosswire.org/news/minecraft-java-edition-264-deep-freeze-ships-with-vulkan-as
- https://speaway.com/articles/minecraft-java-opengl-to-vulkan
- https://modrinth.com/mod/iris/changelog
