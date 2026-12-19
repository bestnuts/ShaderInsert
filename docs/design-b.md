# B안 상세 설계: 셰이더팩 프로그램 안에 단일 패스로 합치기 (2026-12-17)

## 0. 문제 정의

- Iris가 켜지면 entity, item, armor, text 등 월드 렌더 파이프라인이 바닐라 코어 셰이더가 아니라
  **셰이더팩의 gbuffers 프로그램**(gbuffers_entities, gbuffers_hand, gbuffers_block …)으로 바뀐다.
  그래서 리소스팩 코어 셰이더 효과가 전부 사라진다.
- 이전 ShaderLink는 셰이더 코드를 한 번 더 작성해 **별도로 렌더링**했다. 패스와 드로우콜이 늘어서 성능이 나빴다.
- **목표**: 추가 패스나 드로우 없이, 리소스팩 효과를 셰이더팩 gbuffers 프로그램 **안에 컴파일 단계에서 합친다**.
  런타임 비용은 주입된 연산만큼만 든다.

## 1. 확인된 전제 (소스 기준)

### Iris (`26.3-new`)
- `MixinShaderManager_Overrides`: `RenderSystem.getCompiledPipelineNullable` RETURN에서 바닐라 `RenderPipeline`을
  `ShaderKey`의 `ExtendedShader`로 바꿔치기한다.
- `IrisPipelines`: **여러 파이프라인을 키 하나로 묶는다**.
  - 예: `ENTITY_CUTOUT`, `ENTITY_CUTOUT_CULL`, `ITEM_CUTOUT`, `ARMOR_CUTOUT_NO_CULL`, `WOLF_ARMOR_CRACKS`, `ARMOR_DECAL_CUTOUT_NO_CULL`
    → `getCutout(p)` → `ENTITIES_CUTOUT` / `BLOCK_ENTITY_DIFFUSE` / `HAND_CUTOUT_DIFFUSE` …
    (렌더 단계와 손 렌더링 상태에 따라 갈림)
  - 그림자 패스는 거의 다 `SHADOW_ENTITIES_CUTOUT` 하나로 간다.
  - → **Iris의 공유 프로그램에 그대로 주입하면 같은 키를 쓰는 다른 파이프라인까지 효과가 번진다.**
- `ShaderCreator.create(..., ShaderKey, ProgramSource, ...)` → `TransformPatcher.patchVanilla` (1단계 GLSL 변환)
  → `ExtendedShader` → `patchProgram` → `VulkanShaderPatcher` (2단계 백엔드 맞춤: UBO, push constant, binding, sampler heap).

### 26.4 바닐라 코어 셰이더
- 통합 셰이더 + define 방식이다: `core/entity.vsh/fsh`, `core/item.vsh/fsh`, `core/text.*`, `core/block.*`, `core/particle.*` …
  변형은 `ALPHA_CUTOUT`, `EMISSIVE`, `NO_OVERLAY`, `PER_FACE_LIGHTING`, `DISSOLVE`, `GLINT`, `APPLY_TEXTURE_MATRIX`, `OIT_*` 같은 define으로 고른다.
  → 리소스팩 `entity.vsh` 하나가 모든 엔티티 계열 파이프라인에 영향을 준다. 파이프라인 구분은 리소스팩 쪽 `#ifdef`가 한다.
- `#include <minecraft:xxx.glsl>` 문법을 쓴다(`#moj_import` 아님). uniform은 std140 UBO 블록이다:
  - `DynamicTransforms { ModelViewMat, TextureMat, ColorModulator, ModelOffset }`
  - `Projection { ProjMat }`
  - `Globals { CameraBlockPos, GlintAlpha, CameraOffset, GameTime, ScreenSize, MenuBlurRadius, UseRgss }`
  - 그 밖에 Fog, Lighting 블록
- 입력은 `layout(location=N) in`이다: `Position, Color, UV0, UV1(ivec2 overlay), UV2(ivec2 light), Normal`
  (item은 `UV3`가 있고 location이 다르다). 샘플러는 `Sampler0`(albedo), `Sampler1`(overlay), `Sampler2`(lightmap).

## 2. 핵심 아이디어

```
리소스팩 core/entity.vsh·fsh ──(바닐라 원본과 AST diff)──▶ 효과 IR (hook 단위)
                                                              │
         셰이더팩 gbuffers_entities.vsh·fsh (ProgramSource) ◀──┘ 정해진 hook 지점에 주입 (이름 변경 + 심볼 매핑)
                                                              │
               Iris 1단계 → 2단계(GL/Vulkan) → 전용 변형 ExtendedShader (파이프라인별)
```

1. **효과만 뽑는다**: 리소스팩 셰이더를 같은 이름의 **바닐라 원본과 비교**해서 바뀐 부분만 효과로 본다.
   바닐라의 조명, 안개, 오버레이 계산은 셰이더팩이 이미 하므로 버린다.
2. **셰이더팩 문맥으로 옮긴다**: 효과 코드를 셰이더팩 프로그램의 입력과 albedo 지점에 끼운다.
   셰이더팩의 라이팅, 그림자, 디퍼드 처리는 그대로 유지된다.
3. **파이프라인별 전용 변형 프로그램**: Iris 공유 키를 건드리지 않는다. 리소스팩이 실제로 덮어쓴 파이프라인에만
   `(바닐라 RenderPipeline, Iris가 고른 ShaderKey)` 쌍 단위로 변형을 따로 컴파일해서 바꿔 끼운다.

## 3. 구성 요소

### 3.1 ResourceScanner (리소스 리로드 시)
- 리소스팩 스택에서 `assets/minecraft/shaders/core/*.{vsh,fsh}`와 `include/*.glsl`을 모은다.
  바닐라 jar 원본과 해시를 비교해서 **바뀐 파일만** 대상으로 삼는다.
- 구현: 바닐라 `ShaderManager.loadConfigs`(리로드 준비 단계, 작업 스레드) RETURN에서 같은 `ResourceManager`로
  `listResourceStacks("shaders")`를 읽는다. overlay와 filter가 바닐라와 똑같이 반영된다. 스택의 마지막이 실제 적용 파일이고,
  같은 스택의 `vanilla` 팩 항목과 내용(LF 정규화)을 비교한다. 바닐라에 없는 파일은 ADDED로 따로 표시한다
  (이전 버전 이름 `rendertype_*`처럼 26.4가 읽지 않는 파일일 수 있다).
- 바뀐 파일 목록은 minecraft 네임스페이스만 남기지만, include 파일은 **모든 네임스페이스**에서 적용 소스와 바닐라 소스를 함께 모은다.
  실제 팩은 `#include <vellum:form.glsl>`처럼 다른 네임스페이스를 가리킨다.
- 선택 사항인 매니페스트 `assets/shaderinsert/inject.json`이 있으면 자동 분석보다 우선한다:
  어떤 hook인지, 어떤 파이프라인에 넣을지, 끌지 말지, uniform 매핑을 직접 적어 정밀하게 제어한다.
  → "리소스팩 내 정보 기반 필터링"이 이것이다.

### 3.2 EffectExtractor (AST diff → 효과 IR)
- 대상 파이프라인의 define 집합(`RenderPipeline`의 shader defines)으로 리소스팩 파일과 바닐라 파일을
  **똑같이 전처리**한 뒤 glsl-transformer로 파싱해서 diff한다. define마다 따로 처리하므로 `#ifdef` 분기는 컴파일 시점에 정해진다.
- 전처리 순서:
  1. **include 펼치기** (`IncludeExpander`, 구현됨): 26.4 바닐라는 shaderc의 `GL_GOOGLE_include_directive`로 include를 처리하고,
     `<...>`와 `"..."` 모두 이름을 Identifier로 읽는다(상대 경로 없음, 네임스페이스 생략 시 minecraft,
     `ns:a/b.glsl` → `ns:shaders/include/a/b.glsl`). 같은 규칙으로 리소스팩 쪽은 적용 소스, 바닐라 쪽은 바닐라 소스로 펼친다.
     조건부 컴파일은 아직 평가하지 않으므로 모든 include를 펼치고, 없는 파일은 `#error`로 바꿔 활성 분기에서만 실패하게 한다.
  2. **define 전처리** (`ShaderPreprocessor`, 구현됨): 26.4 `GlslCompiler`와 같은 매크로로 조건부 컴파일을 평가한다.
     파이프라인 `ShaderDefines`의 값은 `#define NAME VALUE`, 플래그는 `#define NAME`, 장치 정보에 따라
     `RENDERPEARL_DEPTH_IS_ZERO_TO_ONE`, `RENDERPEARL_EXPLICIT_DEPTH_INVARIANCE`, `RENDERPEARL_INSTANCE_INDEX_INCLUDES_BASE_INSTANCE`를
     넣는다(`PipelineMacros`). 전처리기는 Iris가 번들한 jcpp 1.4.14를 같은 버전으로 `compileOnly` 참조해서 쓴다.
     jcpp는 `#version`, `#extension`을 모르므로 Iris처럼 전처리 전에 다른 줄로 숨겼다가 되돌린다.
  3. **파싱과 비교** (`EffectExtractor`, 구현됨): Iris가 번들한 glsl-transformer 3.0.0-pre3로 AST를 만든다.
     jcpp처럼 같은 버전을 `compileOnly`로 참조한다(Maven Central 배포본과 클래스가 같고 `fabric.mod.json`만 다르다).
     규칙은 3.2.2에 정리한다.
- 효과 IR의 hook 종류:

| Hook | 의미 | 셰이더팩 쪽 주입 방식 |
|---|---|---|
| `VS_INPUT` | `Position/Color/UV0/UV1/UV2/Normal`을 모델 공간에서 변형 (정점 이동, 매직 컬러 해석 등) | `main()` 시작 부분에서 `si_in_*` 계산 → 셰이더팩의 해당 입력 참조를 전부 `si_in_*`로 이름 변경 |
| `VS_VARYING` | 리소스팩이 추가한 varying | `si_` 접두사로 VS/FS(+GS/TES 통과)에 추가 |
| `FS_ALBEDO` | `texture(Sampler0)` 뒤 색 변형 | 셰이더팩의 `gtexture` 샘플 호출을 `si_albedo(…)`로 감싼다 |
| `FS_DISCARD` | 조건부 discard | FS `main()` 맨 앞에 넣는다 |
| `FS_EMISSIVE` | 바닐라 `EMISSIVE` 또는 lightmap 무시 효과 | lightmap 좌표 입력을 최대값으로 바꾼다(대부분 팩에서 발광으로 동작) |
| `FS_UV` | 텍스처를 읽기 **전에** 좌표를 다시 계산 (팔다리 UV 재배치, 아틀라스 오프셋 등) | 셰이더팩의 `gtexture` 샘플 호출 좌표 인자를 `si_uv(…)`로 감싼다. 계산에 쓰는 varying은 `VS_VARYING`으로 함께 넘긴다 |
| `VS_CLIP` | 리소스팩이 `gl_Position`을 clip 공간에서 직접 정한다 (화면 가장자리 waypoint 마커, 스카이박스 등) | 효과 클립 좌표를 `si_clip`에 담고, 셰이더팩 `main()` 뒤에서 바닐라 기본 식(`si_clipDefault`)과 다를 때만 셰이더팩 깊이 규약으로 바꿔 `gl_Position`을 덮어쓴다. 그림자 패스에는 넣지 않는다. 아래 `VS_CLIP` 규칙 |
| `VS_OVERRIDE` | 리소스팩 버텍스 `main()`이 표식 조건에서 일찍 돌아가며 결과를 통째로 정한다 (서버 팩 text의 글자 효과 쿼드 확장, 폭죽 판, 대체 글자 숨김) | 리소스팩 버텍스 `main()` 전체를 함수로 옮겨 셰이더팩 `main()` 앞에서 실행하고, `return;`마다 덮어쓰기 표시(`flat` varying)를 켠다. 클립 좌표는 `VS_CLIP`과 같이 덮어쓰고, 표시된 정점의 색은 흰색으로 바꾼다. 아래 통째 덮어쓰기 규칙 |
| `FS_OVERRIDE` | `VS_OVERRIDE`로 표시된 픽셀의 색을 리소스팩 프래그먼트가 통째로 정한다 | 리소스팩 프래그먼트 `main()` 전체를 함수로 옮기고, 셰이더팩의 블록 텍스처 읽기를 `si_shaderinsertOverrideAlbedo(...)`로 감싸 표시된 픽셀만 그 결과로 바꾼다 |

- **`VS_CLIP` 규칙**:
  - 분류: 리소스팩 `main()` 최상위에서 `gl_Position`을 쓰는 새 문장이 `gl_Position = 식;` 하나뿐이고, 바닐라도 `gl_Position = 식;` 하나일 때만
    고른다. 일찍 돌아오는 문장이 `gl_Position`을 쓰면 고르지 않는다. 그 문장부터 거꾸로 따라가며 필요한 문장을 남기고, 부르는 전역 함수
    안에서 읽는 이름까지 따라간다(함수 안에서 대입만 하는 출력은 앞 값이 필요 없다). 클립 계산이 쓰는 출력도 varying으로 넘긴다.
  - 텍스처 좌표: 클립 계산이 `out = UV0;`로 받은 출력을 바꾸면(waypoint가 그림 칸으로 옮김) 셰이더팩의 `UV0` 입력도 그 출력으로 바꾼다.
  - 깊이 규약: 효과 코드의 `ProjMat`은 `gl_ProjectionMatrix`에서 Iris의 `iris_undoRevZ`를 되돌린 바닐라 투영(`si_vanillaProjection`)으로 바꾼다.
    그래서 효과 클립 좌표는 리소스팩이 기대하는 바닐라 규약(reversed depth, `hfReverseDepth` 같은 상수 깊이 포함)으로 나오고,
    덮어쓸 때 Iris `DepthTransformer`가 셰이더팩 `main()` 뒤에 하는 변환의 역(0~1: `z = w - 2z`, -1~1: `z = -z`)으로 셰이더팩 규약으로 바꾼다.
  - 덮어쓰기 조건: 같은 효과 입력으로 계산한 바닐라 기본 식과 성분 차이가 `1e-4 * max(|w|, 1)`보다 클 때만 덮어쓴다.
    평소 정점은 셰이더팩 `gl_Position`(TAA 지터 포함)을 그대로 쓴다.
  - 클립 계산이 (부르는 함수를 거쳐) uniform을 하나도 읽지 않으면 화면 고정 도형이므로 옮기지 않고 버린다.
    서버 팩 `sky.vsh`처럼 리소스팩 자신의 프래그먼트가 픽셀마다 그리기 위한 것이고, 셰이더팩에서는 정점 보간 값만 어긋난다(STATUS 28차).
  - 그림자와 대체 경로: 추출기는 클립 계산을 뺀 효과(`withoutClip`)도 함께 만든다. 그림자 패스와, 클립 효과를 매핑할 수 없는 경우에 쓴다.
  - 덮어쓴 정점은 셰이더팩의 조명과 안개를 그대로 거친다. 디퍼드 셰이더팩에서는 화면 마커가 바닐라와 다르게 보일 수 있다.
- 바닐라와 같은 코드(조명, 안개, 오버레이, OIT)는 제거한다. 분류가 확실하지 않은 diff는 **주입하지 않고 로그만 남긴다**.
  필요하면 매니페스트로 보완한다.
- `VS_VARYING` 규칙: 리소스팩은 `layout(location = N)`을 명시한다(26.4 바닐라 형식). 셰이더팩 varying과 번호가 겹칠 수 있으므로
  주입할 때 location 한정자를 지우고 `si_` 이름으로만 넘긴다. `flat` 같은 보간 한정자는 유지한다.
  Vulkan에서 location 없는 `flat int`/`vec4` varying이 동작함을 인게임으로 확인했다(STATUS 7차). OpenGL 3.3에서도 확인했다(STATUS 8차).
- 셰이더 단계별 sampler: 리소스팩 VS가 `Sampler0`을 읽으면(`textureSize`, `texelFetch`) 셰이더팩 VS에도 `gtexture`를 선언해야 한다.
  VS에 `uniform sampler2D gtexture;`를 선언하면 Iris가 Vulkan에서 VS 단계에도 배치함을 확인했다(STATUS 7차). OpenGL 3.3에서도 확인했다(STATUS 8차).
- 정점 색 틴트 이동(`VS_INPUT` `Color`): 프래그먼트 `main()`이 부르는 매개변수 없는 함수가 반환하는 변수에 텍스처를 곱하기(`c *= ...texColor...`) 전에
  정점 `Color`를 그대로 복사한 varying만으로 새 틴트를 계산하고 그 틴트를 반환하면, 그 계산을 버텍스로 옮겨 정점 입력 `Color`를 바꾼다
  (서버 팩 item의 팔레트 색 표식). 셰이더팩도 텍스처에 정점 색을 곱하므로 디퍼드 셰이더팩에서도 같은 결과가 된다.
  정점 색이 면 안에서 같다는 전제로 정점마다 계산한다. 계산이 프래그먼트 입력(복사한 varying 제외), uniform, `gl_FragCoord`,
  미분, 텍스처 읽기를 쓰거나 return, discard를 포함하면 옮기지 않는다. 텍스처를 곱한 뒤의 효과(애니메이션 등)는 옮기지 않는다.
  옮긴 코드는 블록 하나로 넣고, 복사한 varying을 가리는 같은 이름의 지역 변수는 `shaderinsertTint_` 이름으로 바꾼다.
  매퍼는 구조체 정의의 필드 이름을 바꾸지 않는다(필드 접근 `a.b`와 맞아야 하므로).
- 텍스처 뒤 색 효과(`FS_ALBEDO`): 같은 함수에서 텍스처를 곱한 뒤에도 틴트를 바꾸는 문장이 있으면(서버 팩 item의 애니메이션 효과)
  함수 전체를 프래그먼트 함수 `shaderinsertAlbedo(vec4)`로 옮긴다. 주입기는 셰이더팩의 블록 텍스처 읽기 호출 전체를 이 함수로 감싸고
  (원형은 머리에 선언), 버텍스는 셰이더팩이 곱하는 정점 색을 `vec4(1.0)`으로 바꾼다. 효과 함수가 원래 정점 색(varying)으로 색을 모두 만든다.
  아무 데서도 읽지 않는 구조체 필드 대입과, 셰이더팩에서 만들 수 없는 varying(만드는 버텍스 문장이 매핑할 수 없는 바닐라 심볼을 읽음,
  예: 바닐라 조명)을 읽는 문장은 뺀다. 뺀 문장이 이름을 선언하면 옮기지 않는다. 버텍스가 효과의 varying을 만들지 못하면 이 효과만 빼고
  팔레트 색 이동으로 돌아간다. 셰이더팩의 조명과 안개는 이 색 위에 그대로 적용된다.
  틴트는 함수가 반환하는 변수로 정한다. 다른 변수(효과 바탕 등)에 텍스처를 먼저 곱해도 틴트로 보지 않는다.
  `GameTime`은 `fract(frameTimeCounter / 1200.0)`(바닐라와 같은 주기, 3600초 순환에서도 이어짐), `ColorModulator`는 `vec4(1.0)`으로 근사한다.
  구조체 필드 선언 이름은 의존성 계산에서 읽는 이름으로 보지 않는다(같은 이름의 varying과 헷갈리지 않게).
- **색을 통째로 바꾸고 바로 return하는 FS 코드**는 디퍼드 셰이더팩에서 그대로 옮길 수 없다(다른 출력 버퍼를 쓰지 않게 된다).
  `FS_ALBEDO`나 `FS_OVERRIDE`로 색만 바꾸고 셰이더팩 본문은 계속 실행하는 방식으로만 다룬다.
- **통째 덮어쓰기 규칙** (`VS_OVERRIDE`, `FS_OVERRIDE`):
  - 분류: 리소스팩 버텍스 `main()` 최상위에 일찍 돌아가는 문장이 있고(비운 GUI 분기 제외), 보통 분석이 프래그먼트 hook을 찾지 못했을 때 고른다.
    지금은 서버 팩 `text` 계열만 해당한다. 보통 분석 결과는 `withoutClip`으로 남겨 그림자 패스와 매핑 실패 때 쓴다.
  - 옮기는 코드: 버텍스와 프래그먼트 `main()` 본문 전체와, 거기서 (부르는 함수를 거쳐) 쓰는 전역 함수, 상수, 구조체, 원형이다.
    리소스팩 출력은 일반 전역 변수로 선언하고, 프래그먼트가 읽는 것만 location으로 짝지어 `si_` varying으로 넘긴다.
    짝이 없는 프래그먼트 입력이 있거나 프래그먼트의 `vec4` 색 출력이 하나로 정해지지 않으면 옮기지 않는다.
  - 정사영 검사가 AND 항으로 들어간 식(`bool live = ProjMat[2][3] == 0.0 && f();`)은 옮기기 전에 `false`로 바꾼다. GUI 전용 계산을 옮기지 않는다.
  - 셰이더팩이 대신하는 바닐라 계산은 지운다. `sample_lightmap(Sampler2, UV2)`는 `vec4(1.0)`, `apply_fog(색, ...)`은 `(색)`으로 바꾼다.
    조명과 안개는 셰이더팩이 하고, 안개 거리 varying과 라이트맵 입력을 넘기지 않아도 된다.
  - 버텍스: 새 `main()`이 표시를 0으로 두고 옮긴 함수를 부른다. 함수 안의 `return;`은 표시를 1로 켜고 돌아간다. `gl_Position` 쓰기는
    `VS_CLIP`처럼 `si_clip`으로 받아, 셰이더팩 `main()` 뒤에서 바닐라 기본 식과 다를 때만 덮어쓴다(쿼드 확장, 숨김, 화면 고정 판).
    셰이더팩이 읽는 정점 색은 표시가 켜진 정점만 흰색으로 바꾼다.
  - 프래그먼트: 감싼 함수는 표시가 꺼진 픽셀에 셰이더팩 텍스처 값을 그대로 돌려준다. 켜진 픽셀에서는 옮긴 프래그먼트 함수를 한 번만 실행해
    리소스팩 색 출력을 돌려준다. 리소스팩의 `discard`는 그대로 동작한다. 셰이더팩이 블록 텍스처를 읽지 않으면 변형을 만들지 않는다.
  - 한계: 덮어쓴 클립 좌표에는 셰이더팩의 TAA 지터가 없다. 리소스팩 varying이 셰이더팩 varying에 더해지므로(서버 팩 world 글자 21개,
    see-through 25개) 기기의 varying 한도를 넘으면 그 변형은 컴파일 실패로 걸러지고 Iris 원본을 쓴다. 색은 셰이더팩 조명을 거치므로
    밤이나 그늘에서 바닐라보다 어둡게 보일 수 있다.

#### 3.2.1 실제 사례: HyperFarm 서버 팩 `entity.vsh/fsh` (2026-12-17 분석)
ModelEngine 아바타 렌더링. include를 펼치면 바닐라 199/409줄이 596/1066줄이 된다.

| 리소스팩 코드 | 분류 |
|---|---|
| `rigUnmarked(Position, ...)`와 `SPACING` 칸 디코드로 팔다리 정점을 원래 위치로 옮기고, 이후 `gl_Position`과 fog에 `pos`를 쓴다 | `VS_INPUT` (Position 대체) |
| `layout(location = 8~11)` varying 4개 (`texCoord1`, `flat int limbPart`, `flat vec3 portraitColor`, `ownRig`) | `VS_VARYING` (location 제거) |
| 팔다리 번호와 슬림 판정(`texelFetch(Sampler0, ...)`)으로 `uv`를 다시 계산한 뒤 `texture(Sampler0, uv)` | `FS_UV` |
| `rigHidden(ownRig)`이면 discard | `FS_DISCARD` |
| `ProjMat[2][3] == 0.0`(직교 투영, GUI) 조건의 초상 렌더링과 색 덮어쓰기 후 return | GUI 전용. Iris 월드 패스에서는 조건이 거짓이므로 주입 대상에서 뺀다(VS는 분기 본문을 비우고, FS의 return 분기는 미분류로 버린다) |
| VS의 `textureSize(Sampler0, 0)` | VS 단계 sampler 필요 |

#### 3.2.2 추출 규칙 (`EffectExtractor`)
- 입력은 같은 define으로 전처리한 리소스팩 vsh/fsh와 바닐라 vsh/fsh 한 쌍씩이다. 결과(`ProgramEffects`)는 바닐라 심볼 이름 그대로인
  GLSL 조각이고, 셰이더팩 이름으로 바꾸는 일은 SymbolMapper가 한다.
- **GUI 분기 제거**: 조건에 `ProjMat[2][3] == 0.0`이 AND로 들어간 `if`는 정사영 투영(GUI) 전용이다. Iris 월드 패스는 원근 투영이므로
  비교 전에 그 분기 본문을 비운다. 같은 조건의 삼항 연산자(`조건 ? A : B`)는 `B`로 바꾼다. 매개변수 하나로 이 검사만 반환하는 함수
  (예: 서버 팩의 `bool vellumGuiOrtho(mat4 m) { return m[2][3] == 0.0; }`)를 `ProjMat`으로 부르는 것도 같은 검사로 본다.
  등각 투영처럼 월드를 정사영으로 그리는 모드와는 맞지 않을 수 있다.
- **상수 varying 접기**: GUI 분기를 비우고 나면 버텍스가 늘 같은 상수만 넘기는 varying이 생긴다(서버 팩의 `wheelItem`, `hitMark`).
  버텍스 `main()`의 모든 대입이 같은 리터럴(또는 타입 생성자, 다른 상수 varying)이고 성분 대입, 복합 대입, out 인자 쓰기가 없으면 상수로 보고,
  프래그먼트에서 그 varying을 상수로 바꾼다. 그다음 리터럴만 남은 비교와 논리식을 계산해서 항상 거짓인 분기의 본문을 비운다.
  첫 문장이 `if (조건) return 참/거짓;`인 함수(예: `vellumHitQuad`)를 상수 인자로 부르면, 조건을 계산할 수 있을 때 호출을 그 반환값으로 바꾼다
  (오버로드가 있거나 out 매개변수가 있는 함수는 제외). 이렇게 쓰이지 않게 된 varying 쓰기와 지역 변수 계산은 버림(`dropped`)으로 기록한다.
- **전역 선언**: 함수(이름과 매개변수 타입), 변수(이름), 구조체, uniform 블록 단위로 비교한다. 바닐라에 있는 선언이 바뀌었으면 미분류로 남긴다.
  효과 코드가 실제로 부르는 함수, 상수, 구조체만 따라가서 옮긴다(바닐라에 있던 함수도 셰이더팩에는 없으므로 함께 옮긴다).
- **`main()` 문장 짝짓기**: 문장을 토큰열로 정규화해서(실수 리터럴은 값으로, `1.0`과 `1.0f`가 같다) 똑같으면 바닐라 코드로 본다.
  남은 바닐라 문장은 입력 이름만 다른 리소스팩 문장과 짝짓는다. 버텍스는 정점 입력, 프래그먼트는 varying 입력만 바뀔 수 있고,
  한 입력은 한 이름으로만 바뀌어야 한다. 짝이 없는 바닐라 문장은 미분류다.
- **hook 판정**:
  - 버텍스 입력 치환은 `VS_INPUT`이다(예: `vec4(Position, 1.0)` → `vec4(pos, 1.0f)`).
  - 프래그먼트에서 치환된 이름이 `texture(Sampler0, X)`의 좌표 인자로만 쓰였으면 `FS_UV`다. 다른 프래그먼트 치환은 미분류다.
  - 새 문장 중 `if (조건) discard;` 꼴은 `FS_DISCARD`다.
  - `return`이 든 새 문장, 출력(`fragColor` 등)에 쓰는 새 문장은 디퍼드 셰이더팩으로 옮길 수 없어 미분류로 버린다.
- **필요한 코드만 남기기**: hook이 읽는 값에서 거꾸로 따라가며(backward slice) 그 값을 정의하는 문장만 남긴다.
  사용자 함수의 `out`/`inout` 자리에 넘긴 변수는 그 호출에서 바뀐다고 본다. 프래그먼트 효과 코드가 읽는 varying은
  location으로 버텍스 out과 짝짓고(이름이 달라도 된다), 버텍스 쪽에서도 그 varying을 쓰는 문장까지 따라간다.
  바닐라 varying(예: `texCoord0`)도 효과 코드가 읽으면 함께 넘긴다. 효과 코드가 부르는 전역 함수 안에서 읽는 varying도
  같은 방법으로 넘긴다(서버 팩 `end_sky`의 `isExitButton`이 읽는 `guiPosition`, `exitButton`). 버텍스 효과 코드가 그 varying을
  쓰지 못하면(GUI에서만 돌아오는 분기 안에서만 쓰는 경우 등) 프래그먼트 효과를 넣지 않고 미분류로 남긴다.
- 어느 hook에도 쓰이지 않는 새 문장은 미분류(`unclassified`)로, 쓰이지 않는 varying 쓰기와 GUI 분기는 버림(`dropped`)으로 기록한다.
- **게임 연결** (`EffectCatalog`): 변형을 만드는 시점(`IrisRenderingPipeline` 생성자)에 Iris 매핑의 파이프라인마다
  `RenderPipeline.getShaders()`의 셰이더 id(`minecraft:core/entity`)를 파일 위치(`shaders/core/entity.vsh`)로 바꿔 스캔 결과에서 찾는다.
  26.4의 entity 파이프라인은 동적으로 만들어지므로 정적 목록 대신 Iris 매핑을 쓴다. 버텍스와 프래그먼트 중 한쪽만 바뀌었으면
  다른 쪽은 스캔 때 모아 둔 바닐라 소스를 양쪽에 쓴다. 결과는 (셰이더 쌍, 매크로) 단위로 캐시하고 스캔 결과가 바뀌면 비운다.
  추출 결과는 따로 전처리된 소스 네 개를 키로 캐시하고(최근 256개), 스캔이 바뀌어도 유지한다. 매크로만 다르고 전처리 결과가 같은
  파이프라인과, 같은 서버에 다시 들어갈 때의 추출은 이 캐시로 건너뛴다(로그에 `reused`).
- **큰 함수 본문 생략** (`effect.LargeFunctions`): 파싱 전에 16KB가 넘는 최상위 함수(`main` 제외)의 본문을 표식 호출 하나로 바꾸고,
  전역 텍스트를 만들 때 원문을 되돌린다. 추출기는 함수 본문을 분류에 쓰지 않는다. 전역 텍스트와 의존성은 되돌린 원문으로 계산하고,
  out 매개변수는 프로토타입에서 읽으며, 조건 함수와 정사영 도우미는 문장 한두 개짜리 함수만 해당한다. 그래서 결과가 같다
  (서버 팩 8개 조합에서 생략 전후 결과가 같음을 확인). 경계는 주석과 전처리 줄을 건너뛰며 중괄호 깊이로 찾고,
  최상위 `)` 바로 뒤의 `{`만 함수 본문으로 본다. 전역 토큰은 비교나 의존성 계산에 쓸 때만 만든다.
- **스레드**: glsl-transformer는 파싱 중인 트리를 정적 필드(`Root.activeBuildRoots`)에 두므로 스레드 간에 안전하지 않다.
  같은 라이브러리를 쓰는 Iris 변환과 동시에 돌면 노드가 다른 트리에 등록될 수 있으므로, 추출을 작업 스레드나 병렬로 옮기지 않고
  렌더 스레드에서 한다(오프라인에서 병렬 추출 시 `ConcurrentModificationException` 확인).
- **늦게 적용되는 리소스팩**: Iris는 셰이더팩 파이프라인을 게임 시작 직후에 만들고, 리소스 리로드(서버 리소스팩 적용 등)에서는
  다시 만들지 않는다(STATUS 9차). 변형은 파이프라인 생성 때만 만들 수 있으므로, 바닐라 `ShaderManager.apply` 끝에서 스캔 결과가
  변형을 만들 때와 다르면 `PipelineManager.destroyPipeline()`으로 파이프라인을 버린다. Iris가 다음 프레임에 다시 만든다.

### 3.3 SymbolMapper (바닐라 → Iris/셰이더팩)
`effect.SymbolMapper`가 `ProgramEffects`를 Iris 1단계 변환 입력(셰이더팩 GLSL 원문)에 넣을 코드로 바꾼다. 표는 Iris 1.12.4 jar의
`VanillaTransformer`(compat 프로파일)와 `VanillaCoreTransformer`(core 프로파일)를 `javap`로 확인해 정했다.

| 바닐라 | 바꾼 이름 | 근거 |
| --- | --- | --- |
| `Position` (VS만) | `gl_Vertex.xyz` | 두 경로 모두 `gl_Vertex`를 `iris_Position`으로 바꾸고 선언도 넣는다 |
| `UV0` (VS만) | `gl_MultiTexCoord0.xy` | 두 경로 모두 `iris_UV0`로 바꾼다 |
| `Color` (VS만) | `gl_Color` | 두 경로 모두 `iris_Color * ColorModulator`로 바꾼다. 원래 정점 색만 꺼내는 공개 이름이 없어서 `ColorModulator`가 기본값(흰색)일 때만 바닐라와 같다 |
| `Normal` (VS만) | `gl_Normal` | 두 경로 모두 `iris_Normal`로 바꾼다 |
| `ProjMat` | `gl_ProjectionMatrix` (그림자 패스는 `gbufferProjection`, `VS_CLIP` 버텍스는 `si_vanillaProjection(gl_ProjectionMatrix)`) | Iris가 `iris_undoRevZ(iris_ProjMat)`로 바꾼다. 깊이 성분만 바닐라(reversed depth)와 다르고 x, y, w 성분은 같다 |
| `ModelViewMat` | `gl_ModelViewMatrix` | 두 경로 모두 `iris_transforms.ModelViewMat`으로 바꾼다 |
| `TextureMat` | `gl_TextureMatrix[0]` | 두 경로 모두 `iris_transforms.TextureMat`으로 바꾼다 |
| `ScreenSize` | `vec2(viewWidth, viewHeight)` | Iris 기본 uniform. 셰이더팩에 선언이 없으면 주입기가 선언한다 |
| `Sampler0` | 셰이더팩 그 단계의 블록 텍스처 이름(`gtexture`, `texture`, `tex`) | 없으면 주입기가 `gtexture`로 선언한다 |
| `FogColor`, `Fog*Start`, `Fog*End` 등 안개 값 | `vec4(0.0)`, `0.0` | 안개는 셰이더팩이 한다. 안개 색의 알파가 0이면 바닐라 `apply_fog`는 색을 바꾸지 않는다 |

- **Iris 내부 이름은 쓸 수 없다.** Iris `TransformPatcher`는 셰이더팩 원문에 `iris_`로 시작하는 이름, `irisMain`, `moj_import`가 있으면
  `unsupported internal shader reference`로 컴파일을 거부한다(STATUS 14차). 그래서 Iris가 자기 UBO 블록 멤버로 바꾸는 compat 이름만 쓴다.
  주입기는 주입 코드에 이 이름이 있으면 변형을 만들지 않는다.
- `GameTime`, `ColorModulator`, 안개 값은 Iris 내부 블록에는 있지만 같은 의미의 공개 이름이 없다. `GameTime`과 `ColorModulator`는
  item 애니메이션 효과(`FS_ALBEDO`)에 필요해서 근사 식(`fract(frameTimeCounter / 1200.0)`, `vec4(1.0)`)으로 바꾼다. uniform 등록은 하지 않는다.
- 아직 표에 없는 것: `UV1`, `UV2`,
  `Sampler1`, `Sampler2`, `Light0_Direction` 등(통째 덮어쓰기는 라이트맵 읽기를 흰색으로 바꿔 쓰지 않는다). 이런 심볼을 쓰는 효과는 미지원(`unsupported`)으로 남기고 주입하지 않는다.
- 효과가 선언한 이름(전역 함수, 상수, 구조체, 함수 매개변수, `main()` 지역 변수)과 varying은 `si_` 접두사를 붙인다. 멤버 접근(`.name`)은 바꾸지 않는다.
  효과가 선언한 변수와 매개변수 이름은 호출 자리(`name(`)에서는 바꾸지 않는다(매개변수 `textureSize`가 내장 함수 호출을 바꾸지 않게).
  구조체 필드 이름이 바꾸는 이름과 같으면 미지원으로 남긴다.
- **새 uniform은 Iris uniform 시스템에 등록해야 한다.** Vulkan 2단계는 등록된 uniform만 UBO/push constant로 내린다.
  효과가 전역 `uniform`, `in`, `out`, `buffer`를 선언하면 미지원으로 남긴다. 서버 팩 `entity_cutout_dissolve`의 `DissolveMaskSampler`는
  효과에 들어가지 않고 미분류로 남아서 매핑 대상이 아니다.
- 그림자 패스의 투영은 그림자 정사영이므로, `ProjMat[2][3]`으로 원근 여부를 보는 효과가 메인 패스와 같게 동작하도록 그림자 변형에서는
  `ProjMat`을 카메라 투영 `gbufferProjection`으로 바꾼다(선언이 없으면 주입기가 선언한다).
- 그림자 패스의 정점 좌표계: Iris `ShadowRenderer`는 엔티티를 `createShadowModelView`의 PoseStack으로 그려 `shadowModelView`를
  CPU에서 미리 곱하고 GPU modelview는 단위 행렬로 둔다. 바닐라 효과는 `Position`이 카메라 기준 월드 좌표라고 보고 y축에 붙은 표식을
  빼므로, 그림자 변형에서는 `Position`을 `(shadowModelViewInverse * gl_Vertex).xyz`로 바꾸고 효과가 바꾼 위치를
  `shadowModelView`로 다시 곱해 셰이더팩에 넘긴다. `ModelViewMat`은 `gbufferModelView`로 바꾼다. 같은 드로우 안의 정점 계산이라
  추가 패스는 없다.

### 3.4 VariantCompiler + PipelineSwapper
- `VariantKey = (RenderPipeline, ShaderKey)`. 그림자 패스가 있으면 `SHADOW_*` 키 변형도 만든다.
  `VS_INPUT`(정점 이동) 효과가 있으면 그림자도 같이 움직여야 하기 때문이다.
- 생성: 셰이더팩의 `ProgramSource` 복사본에 효과를 주입한 뒤 `ShaderCreator.create(...)`를 재사용한다.
  Iris의 폴백 프로그램 해석(gbuffers_entities 없음 → textured_lit …)을 그대로 따르고, 합성된 폴백(`createFallback`)에도 대응한다.
- 바꿔 끼우기: `getCompiledPipelineNullable` RETURN mixin. **Iris보다 나중에 실행**(낮은 priority)되도록 해서,
  Iris가 고른 키를 그대로 받아 변형이 있을 때만 교체한다. 손(hand) 렌더처럼 실행 중에 키가 바뀌는 경우도 그대로 따라간다.
- **드로우 시점 재조회**: Iris `WorldRenderPass.overridePipeline`은 월드 패스에 파이프라인을 설정할 때
  `IrisPipelines.getPipeline(iris, source, phase)`와 `ShaderMap.getShader`로 셰이더를 다시 찾고, 결과가 다르면 원본으로 덮어쓴다.
  따라서 이 `getShader` 결과도 같은 (파이프라인, 키)의 변형으로 바꿔야 한다(`WorldRenderPassMixin`).
- **생성 시점 제약**: Iris `WorldRenderTargets`는 첫 attachment plan 조회 때 프로그램 등록을 막는다.
  따라서 변형은 `IrisRenderingPipeline` 생성자에서 `ShaderMap` 생성 직후에 만들고, 준비(prepare)는 Iris와 같은 시점에 한다.
  렌더 중 지연 생성은 할 수 없다.
- 셰이더팩 로드나 리소스 리로드 때 변형 맵을 다시 만든다(`Iris.reload()` 이벤트 연동).
- **주입기** (`inject.EffectInjector`): 입력은 Iris가 넘기는 셰이더팩 원문(include와 define 처리 뒤, Iris 1단계 변환 전)이다.
  셰이더팩 `main()`을 `si_packMain()`으로 바꾸고, 끝에 효과 전역, `si_` varying, 새 `main()`을 붙인다.
  새 `main()`은 효과 코드(prologue)를 먼저 실행하고 대체 값을 넣은 뒤 `si_packMain()`을 부른다.
  - `FS_ALBEDO`: 블록 텍스처 이름을 첫 인자로 받는 텍스처 읽기 호출 전체를 `si_shaderinsertAlbedo(...)`로 감싼다.
    `FS_OVERRIDE`도 같은 방식으로 `si_shaderinsertOverrideAlbedo(...)`로 감싼다.
    Iris는 sampler `texture`를 `gtexture`로 바꿀 때 함수 호출 이름은 건너뛰므로 효과 안의 `texture(texture, uv)`도 그대로 동작한다.
  - `VS_INPUT`: 셰이더팩 코드의 `gl_Vertex`, `vaPosition`, `gl_MultiTexCoord0`, `vaUV0`, `gl_Color`, `vaColor`를 전역 `si_in_*`로 바꾸고(입력 선언 줄은 그대로),
    `ftransform()`은 `(gl_ModelViewProjectionMatrix * si_in_Vertex)`로 풀어 쓴다. Iris가 `ftransform()`을 `gl_Vertex`로 정의하기 때문이다.
    `si_in_*` 선언은 `#version`과 `#extension` 바로 뒤에 둔다.
  - `FS_UV`: 블록 텍스처 이름(`texture`, `gtexture`, `tex`)을 첫 인자로 받는 텍스처 읽기 호출의 좌표 인자를 `si_out_uv`로 바꾼다.
    다른 텍스처(노멀, 스페큘러) 읽기는 바꾸지 않는다.
  - `FS_DISCARD`: 새 `main()` 앞부분에서 실행되므로 셰이더팩 본문 전에 버린다.
  - 그림자 프로그램(`SHADOW_*`)에는 버텍스만 넣고, `ProjMat`은 `gbufferProjection`으로 바꾼다(3.3).
  - 셰이더팩이 효과가 바꾸는 입력을 읽지 않으면 그 대체는 건너뛰고 로그에 남긴다. `main()`이 하나가 아니거나 매핑할 수 없으면 변형을 만들지 않는다.
  - 설정 `inject=effects`(기본)가 이 주입기를, `inject=poc`가 PoC 하드코딩 주입을 쓴다. `inject=effects`에서는 리소스팩 효과가 있는 파이프라인 전부가 대상이고,
    `targets`(기본 `*`)는 디버깅용 필터로만 쓴다. 드로우 때 교체는 변형이 실제로 만들어진 파이프라인 집합으로 거른다.
  - 같은 `ShaderKey`에 같은 주입 소스가 나오면 변형 하나를 여러 파이프라인이 공유한다. Iris도 한 키의 `ExtendedShader`를 매핑된
    파이프라인마다 `prepare(정점 포맷)`, `preparePipelines`로 준비해 같이 쓰므로 같은 방식이다. 준비 단계 실패로 한 파이프라인이
    빠져도 공유 변형은 마지막 사용처가 빠질 때만 닫는다.

## 4. OpenGL / Vulkan 호환

- 주입은 **Iris 1단계 입력(GLSL 원문)** 에서만 한다. SPIR-V, descriptor, push constant는 Iris 2단계와 renderpearl 백엔드가 처리한다.
  → 모드 코드에 백엔드별 분기가 거의 없다.
- 백엔드에 따라 신경 쓸 점:
  - Vulkan: 느슨한 uniform을 쓰면 안 된다. 새 uniform은 반드시 등록하고, 샘플러는 Iris sampler heap에 등록된 것만 쓴다.
  - `layout(location)`이 충돌하지 않게 한다. 추가 varying의 location은 Iris `LayoutTransformer`가 다시 배정하게 둔다.
  - 백엔드 확인은 `GpuDevice.getDeviceInfo().backendName()`(Iris `GraphicsBackend`와 같은 방식)으로 한다.

## 5. 성능 (ShaderLink와 비교)

| 항목 | ShaderLink | ShaderInsert B안 |
|---|---|---|
| 추가 렌더 패스 | 있음 | **없음** |
| 추가 드로우콜 | 있음 | **없음** |
| 셰이더 중복 작성 | 전체 재작성 | 효과 diff만 주입 |
| 런타임 비용 | 패스 비용 + 정점 재처리 | 주입된 ALU 몇 줄 |
| 컴파일 | — | 셰이더팩 로드 때 1회 (Iris 변환 캐시 + Vulkan 파이프라인 캐시) |
| 영향 범위 | — | 리소스팩이 실제로 바꾼 파이프라인의 변형만. 나머지는 Iris 원본 그대로 |

- 변형 수의 상한은 덮어쓴 파이프라인 수 × 그 파이프라인이 갈 수 있는 키 수(보통 3~4) + 그림자다.
  일반적인 리소스팩에서는 수십 개 이하다.
- 분석 결과는 `hash(리소스팩 셰이더, 바닐라 셰이더, 셰이더팩 프로그램, Iris 버전, 백엔드)`를 키로 디스크에 캐시해서
  재시작할 때 분석 비용을 없앤다.
- 런타임 분기를 쓰지 않는다. define 특수화와 변형 분리로 컴파일 시점에 정한다.

## 6. 실패 처리
- 변형마다 따로 시도한다: 파싱 검증 → 주입 → Iris 변환 → 백엔드 컴파일.
  어느 단계에서든 실패하면 **그 변형만 버리고 Iris 원본을 쓴다**. 오류 소스는 덤프한다(Iris `ShaderPrinter`와 같은 방식).
- Iris 내부 mixin 대상이 없으면 모드 기능 전체를 끄고 경고만 띄운다. 게임이 크래시 나면 안 된다.

## 7. 범위 밖 / 한계
- **Sodium 지형**(`terrain.*`): Sodium은 원래 자체 청크 셰이더를 쓴다. 이후 확장 후보로 두고 같은 방식(gbuffers_terrain)을 적용한다.
- **GUI 아이템과 HUD**: Iris가 덮어쓰지 않으므로 이미 리소스팩 셰이더로 동작한다(대상 아님).
- 바닐라 조명이나 안개 **결과값 자체**에 의존하는 효과(예: `lightMapColor`를 읽어 판정): 셰이더팩에서는 의미가 다르다.
  근사 매핑을 쓰거나 매니페스트로 처리한다.
- `post/` 셰이더(포스트 효과)는 별도 문제다.
- clip 공간을 직접 조작하는 트릭은 `VS_CLIP_OVERRIDE`로만 지원하고, 품질은 보장하지 않는다.

## 8. 마일스톤
1. Gradle(Kotlin DSL), Fabric Loom, Java 25 골격. Iris와 Sodium 26.4는 `modCompileOnly` + 런타임 dev 의존성으로 둔다.
2. PipelineSwapper 뼈대: 특정 파이프라인 하나(`ENTITY_CUTOUT`)를 수동으로 만든 변형으로 바꿔서 GL과 Vulkan 둘 다 동작하는지 확인.
3. 수동 매니페스트 기반 `VS_INPUT`과 `FS_ALBEDO` 주입 (자동 diff 없이).
4. EffectExtractor 자동 diff + 디스크 캐시.
5. 그림자 변형, 손(hand) 키, 폴백 프로그램 대응.
6. 대표 리소스팩과 셰이더팩(Complementary, BSL 등) 조합으로 호환성 매트릭스 테스트.
