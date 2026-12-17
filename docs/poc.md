# PoC: 파이프라인별 변형 프로그램 바꿔 끼우기

## 목적
- Iris가 공유 키(`ENTITIES_CUTOUT` 등)로 묶은 파이프라인 중 **특정 바닐라 파이프라인 하나만** 전용 변형 프로그램으로 바꿀 수 있는지 확인한다.
- 추가 패스 없이, 셰이더팩 gbuffers 프로그램에 코드를 주입해 다시 컴파일하는 경로가 **OpenGL과 Vulkan 둘 다**에서 동작하는지 확인한다.

## 구조
| 클래스 | 역할 |
|---|---|
| `mixin/ShaderCreatorMixin` | Iris `ShaderCreator`의 create / createShadow / createFallback / createFallbackShadow 호출을 `@WrapMethod`로 기록 |
| `iris/ShaderRecipe` | 기록한 호출(Operation) + 소스만 바꿔서 replay |
| `poc/PocInjector` | 하드코딩 주입: VS `gl_Position` 물결, FS 출력 0번 붉은 틴트. 그림자 프로그램은 VS만 |
| `mixin/ShaderSynthesizerMixin` | 합성 폴백 replay 중에만 `ShaderSynthesizer.vsh/fsh` 반환값에 주입 |
| `mixin/IrisRenderingPipelineMixin` | 생성자에서 `shaderMap` 대입 직후 변형 생성, `destroy`에서 정리 |
| `mixin/IrisPipelinesInvoker` + `IrisPipelinesMixin` | Iris 매핑 전체 순회, Iris와 같은 시점에 prepare / preparePipelines |
| `iris/VariantManager` | `(RenderPipeline, ShaderKey)`별 변형 생성, 준비, 조회, 정리. 실패한 변형만 버리고 Iris 원본 사용 |
| `mixin/RenderSystemMixin` + `iris/PipelineSwapper` | `@WrapMethod`로 `getCompiledPipelineNullable` 전체를 감싼다. 변형이 있으면 `ImmediateState.bypass`로 바닐라 원본을 받은 뒤 `variant.override(...)` |

### 변형 생성 시점 (중요)
Iris의 `WorldRenderTargets`는 처음 attachment plan을 조회하는 순간 프로그램 등록을 막는다.
`ExtendedShader` 생성자가 등록을 하므로, 변형은 **Iris 생성자에서 `ShaderMap`이 만들어진 직후**에만 만들 수 있다.
첫 드로우 시점에 만들면 `world attachments were sealed before shader discovery finished`로 실패한다(1차 인게임 실행에서 확인).
또 `WorldRenderTargets`는 프로그램 이름을 등록 키로 쓰므로, 변형은 원본과 다른 이름(`<원본>__si_<파이프라인>`)으로 replay한다.
같은 이름이면 `duplicate attachment program`으로 거부된다(2차 인게임 실행에서 확인).

## 실행
```
./gradlew runClient
```
1. `run/shaderpacks/`에 셰이더팩을 넣고(예: Complementary, BSL) Iris에서 켠다.
2. 엔티티(소, 좀비 등)를 소환한다. **`entity_cutout` 엔티티만 붉고 살짝 물결치면 성공**이다.
   같은 `ENTITIES_CUTOUT` 키를 쓰는 아이템이나 갑옷은 바뀌지 않아야 한다.
3. 옵션 → 비디오 설정 → Graphics API에서 OpenGL과 Vulkan을 바꿔 가며 같은 결과가 나오는지 확인한다.
4. 로그 확인:
   - `[pipelines] minecraft:pipeline/... -> KEY (target=...)`: 실제 파이프라인 ID와 Iris 키 목록
   - `Built N variant program(s)`: 셰이더팩 로드 때 만든 변형 수
   - `[... -> KEY] variant built from gbuffers_... (PROGRAM|SHADOW|FALLBACK)`: 변형 생성 성공
   - `variant failed`: 실패 원인 (이 경우 Iris 원본으로 자동 대체)

### PoC 설정
`config/shaderinsert-poc.properties`가 우선하고, 값이 비어 있으면 JVM 시스템 속성(`-Dshaderinsert.poc.*`), 그다음 기본값을 쓴다.
파일이 없으면 첫 실행 때 기본값으로 만든다. JVM 인자를 넣을 수 없는 런처에서는 이 파일을 고친 뒤 게임을 다시 시작한다.

```properties
targets=*
logPipelines=true
```

`targets`는 파이프라인 필터다(쉼표 구분, `*`는 전체이고 기본값). `inject=effects`에서는 이 중 리소스팩 효과가 있는 것만 바꾼다.
`inject=poc`에서는 필터에 든 파이프라인 전부에 하드코딩 주입을 하므로 `entity_cutout`처럼 좁혀서 쓴다.

개발 실행(`runClient`)은 `build.gradle.kts`의 `loom.runs.client` JVM 인자로도 지정할 수 있다.

### 위험 확인 시험 (`probe=true`)
design-b.md 3.2에 남긴 두 위험을 확인한다. 대상 파이프라인 변형에 다음을 더 주입한다.
- location 한정자 없는 `flat out int`와 `out vec4` varying을 VS에서 FS로 넘긴다.
- VS에서 셰이더팩의 기본 텍스처 sampler를 `textureSize`, `texelFetch`로 읽는다. VS에 선언이 없으면 `gtexture`를 선언한다.

판정(백엔드마다 따로 본다):

| 화면 | 뜻 |
|---|---|
| 대상 엔티티가 단색 파랑 | 두 기능 모두 동작 |
| 단색 빨강 | varying은 동작, VS 텍스처 크기가 0 (sampler가 VS에 배치되지 않음) |
| 원래 색 그대로 + `variant failed` 로그 | 컴파일 또는 링크 실패. 오류 메시지로 원인을 가린다 |

실패 원인을 좁히려면 Iris 설정 `enableDebugOptions=true`로 변환 후 소스(`patched_shaders`)를 함께 본다.

## 알려진 PoC 한계
- 주입은 정규식 기반이다. 실제 구현은 glsl-transformer AST로 교체한다.
- 변형 수만큼 셰이더팩 로드 시간이 늘어난다(측정 전).
