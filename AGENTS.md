# AGENTS.md

ShaderInsert는 리소스팩 코어 셰이더의 효과를 Iris 셰이더팩의 gbuffers 프로그램 안에 **단일 패스로 합쳐**
다시 컴파일하는 Fabric **클라이언트** 모드입니다.
대상은 Minecraft 26.4 + Fabric + Sodium + Iris이고, OpenGL과 Vulkan 백엔드를 모두 지원합니다.
작업 전 [docs/design-b.md](docs/design-b.md)와 [docs/STATUS.md](docs/STATUS.md)를 먼저 읽습니다.

## 문서 우선순위

문서가 이미 계약을 정의하고 있으므로 코드를 읽기 전에 해당 문서를 확인합니다.

| 질문 | 문서 |
| --- | --- |
| 왜 이 구조인가, Iris가 셰이더를 처리하는 방식, 리스크 | `docs/feasibility.md` |
| 구성 요소, hook 종류, 심볼 매핑, 변형 키, 성능 원칙 | `docs/design-b.md` |
| PoC 구조, 실행과 확인 절차, 알려진 한계 | `docs/poc.md` |
| 무엇이 실제로 검증되었고 다음 과제가 무엇인가 | `docs/STATUS.md` |

## 구조

- 단일 Gradle 모듈(Kotlin DSL), 패키지 `com.bestnuts.shaderinsert`.
  - `mixin`: Minecraft와 Iris 대상 mixin. 로직은 두지 않고 `iris` 패키지로 위임합니다.
  - `iris`: Iris 연동(`ShaderRecipe` 기록과 replay, `VariantManager`, `PipelineSwapper`).
  - `resource`: 리소스팩 셰이더 스캔(`ResourceScanner`)과 include 펼치기(`IncludeExpander`). `IncludeExpander`는 게임 클래스에 의존하지 않게 유지해서 단위 테스트로 검증한다.
  - `effect`: 리소스팩 셰이더와 바닐라 셰이더의 AST 비교로 hook 단위 효과를 뽑는다(`EffectExtractor`). 게임 클래스에 의존하지 않게 유지해서 단위 테스트로 검증한다.
  - `inject`: 이름을 바꾼 효과를 셰이더팩 원문에 넣는다(`EffectInjector`). 게임 클래스에 의존하지 않게 유지해서 단위 테스트로 검증한다.
  - `poc`: PoC 전용 코드(설정, 하드코딩 주입). `inject=poc`일 때만 하드코딩 주입을 쓴다.
- 26.4는 GPU 계층이 섞여 있습니다. `RenderPipeline`, `RenderSystem`, `VertexFormat`은 `com.mojang.blaze3d.*`이고,
  컴파일된 파이프라인, 텍스처, 버퍼는 `com.mojang.renderpearl.*`입니다.
  26.4용 Iris jar와 Iris GitHub 기본 브랜치(`26.3-new`)도 API가 다르므로, **항상 실제 jar를 기준**으로 봅니다.

### 설계 원칙 (ShaderLink와의 차이)

- 추가 렌더 패스, 추가 드로우콜, 셰이더 전체 재작성을 하지 않습니다. 효과는 셰이더팩 프로그램에 컴파일 단계에서 주입합니다.
- Iris는 여러 바닐라 파이프라인을 하나의 `ShaderKey`로 묶습니다. Iris의 공유 프로그램을 직접 바꾸지 않고,
  `(RenderPipeline, ShaderKey)` 단위의 전용 변형만 만들어 바꿔 끼웁니다.
- 주입은 Iris 1단계 변환 입력(GLSL 원문)에서만 합니다. 백엔드별 처리(UBO, binding, SPIR-V)는 Iris와 Minecraft에 맡깁니다.
  새 uniform이나 sampler는 Iris에 등록해야 Vulkan에서 배치됩니다.
- 변형 생성이 실패하면 그 변형만 버리고 Iris 원본을 씁니다. 대상이 화면에서 사라지거나 게임이 크래시 나면 안 됩니다.

### Mixin과 Iris 내부 의존은 컴파일러가 검증하지 않습니다

Mixin 대상 메서드와 필드, `@At(INVOKE)` 호출, Iris 내부 클래스 이름은 버전이 바뀌어도 컴파일이 통과합니다.
시그니처가 바뀐 대상은 **런타임에야** 실패합니다. Iris나 Minecraft 버전을 올릴 때는 대상 JAR 바이트코드
(`javap -p -c`)로 다음을 대조합니다.

- `ShaderCreator.create` 인자 목록 (`ShaderRecipe`와 `ShaderCreatorMixin`)
- `RenderSystem.getCompiledPipelineNullable` 시그니처와 오버로드 여부 (`@WrapMethod`는 이름으로 찾습니다)
- `ProgramSource` private 생성자, `ExtendedShader.override/prepare/preparePipelines`, `IrisPipelines.getPipeline`
- `ImmediateState.bypass` / `temporarilyIgnorePass`, `IrisRenderingPipeline.destroy`
- `GlRenderBackend.finishCompilation`/`VulkanRenderBackend.finishCompilation`, `GlRenderBackend.shaders`, `GlShaderBindings.name`/`finishCompilation`, `VulkanRenderBackend.getShaderCache`, `VulkanShaderCache.pending` (변형 컴파일 실패 걸러내기, `RenderBackendFinishMixin`)
- `WorldRenderPass.overridePipeline` 안의 `ShaderMap.getShader` 호출 (드로우 시점 재조회, `WorldRenderPassMixin`)
- `ShaderManager.loadConfigs(ResourceManager)` (리소스팩 셰이더 스캔 시점, `ShaderManagerMixin`)
- `ShaderManager.apply`와 `PipelineManager.destroyPipeline` (리소스팩 셰이더가 바뀌면 셰이더팩 파이프라인 재생성)
- `VanillaTransformer`, `VanillaCoreTransformer`가 넣는 UBO 블록 이름(`iris_transforms`, `iris_ProjMat`, `iris_globalInfo`, `iris_fogP`)과 `gl_Vertex`, `gl_MultiTexCoord0` 처리 (`SymbolMapper` 표)

Iris 버전은 `gradle.properties`와 `fabric.mod.json`의 `depends.iris`에 고정합니다. 바꿀 때는 위 대조를 다시 합니다.

## 빌드와 검증

개발 JDK는 25입니다(`C:/Program Files/Java/graalvm-jdk-25`). 시스템 기본 JDK가 21이면 `JAVA_HOME`을 지정합니다.

```powershell
.\gradlew.bat build
.\gradlew.bat runClient
.\gradlew.bat "-Pshaderinsert.graphics=vulkan" runClient
.\gradlew.bat "-Pshaderinsert.graphics=opengl" runClient
```

`-Pshaderinsert.graphics`(`default`, `opengl`, `vulkan`)는 Minecraft에 `--graphicsBackend`를 넘깁니다.
Iris는 이 인자가 아니라 `run/options.txt`의 `preferredGraphicsBackend`를 읽으므로, Vulkan을 확인할 때는 그 값도 맞춥니다.
PoC 대상과 로그는 `config/shaderinsert-poc.properties`(우선) 또는 JVM 인자 `-Dshaderinsert.poc.*`로 조정합니다.
외부 런처에서 확인할 때는 설정 파일을 씁니다.

## 작업 규칙

- **검증 수준을 구분해서 보고합니다.** 빌드 성공과 인게임 확인은 다릅니다.
  `docs/STATUS.md`의 용어(구현됨 / 자동 검증 / 인게임 확인 / 확인 대기)를 그대로 쓰고,
  사람이 화면으로 확인하지 않은 항목을 완료로 옮기지 않습니다.
- 렌더 동작을 바꾸면 `docs/STATUS.md`의 해당 행을, 설계 계약이 바뀌면 `docs/design-b.md`를 같이 갱신합니다.
- OpenGL과 Vulkan은 둘 다 지원 대상입니다. 백엔드 판정은 `GpuDevice.getDeviceInfo().backendName()`으로 하고,
  Vulkan에서 확인하지 않은 동작은 OpenGL 결과로 대신 판정하지 않습니다.
- 기능 추가와 구조 변경은 실제 사용과 검증 근거를 바탕으로 합니다. NeoForge는 현재 범위 밖입니다.
- 문서는 한국어로 작성하며, 보장할 수 없는 호환성을 단정하지 않습니다.

## 커밋 규칙

- 형식은 `<type>: <제목>`이며 한국어로 씁니다. type은 `feat`, `fix`, `refactor`, `docs`, `test`, `build`, `chore` 중에서 고릅니다.
- 제목은 무엇을 하는지 평서형 `~한다.`로 끝맺습니다. 예: `feat: 파이프라인별 변형 프로그램 교체를 추가한다.`
- 제목은 한 줄로 짧게 쓰고, 이유나 맥락이 필요하면 한 줄을 비운 뒤 본문에 적습니다. 본문도 `~한다` 평서형으로 씁니다.
- 특수문자는 ASCII 범위 안에서만 씁니다. 화살표, 가운뎃점, 말줄임표, 전각 기호, 이모지를 넣지 않습니다.
- 작성자를 드러내는 정보를 넣지 않습니다. `Co-Authored-By`, `Signed-off-by` 같은 트레일러, AI 도구나 모델 이름, 생성 도구 링크를 붙이지 않습니다.
- 디버깅용 로그와 임시 코드는 제거한 뒤 커밋합니다. PoC 전용 옵션(`shaderinsert.poc.*`)은 `poc` 패키지에 격리된 경우에만 허용합니다.
- 한 커밋에는 한 가지 목적만 담습니다. 관련 없는 변경이 작업 트리에 섞여 있으면 필요한 부분만 스테이징합니다.

## 렌더 코드 함정

- 셰이더팩 출력은 디퍼드 전제입니다. gbuffers 출력 0번이 항상 albedo라고 가정하지 않습니다(PoC 틴트는 확인용일 뿐입니다).
- 정점 위치를 바꾸는 효과는 그림자 패스(`SHADOW_*` 키)에도 같은 변형을 적용해야 그림자가 어긋나지 않습니다.
- depth 규약: 26.3 이후 메인 타겟과 Iris가 넘기는 깊이는 reversed depth입니다(가까울수록 큼, clear=0).
  `gl_Position.z`를 직접 건드리는 리소스팩 효과는 이 차이의 영향을 받습니다. 의심되면 추측하지 말고 깊이 버퍼를 직접 읽습니다.
- `ImmediateState.bypass`를 켜는 구간은 바닐라 원본을 받는 호출 하나로 한정하고, 반드시 `finally`에서 되돌립니다.
- 변형 프로그램은 Iris 파이프라인 인스턴스에 묶입니다. 셰이더팩 리로드 시 `IrisRenderingPipeline.destroy`에서 정리되는지 확인합니다.
