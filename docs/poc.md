# PoC: 파이프라인별 변형 프로그램 바꿔 끼우기

## 목적
- Iris가 공유 키(`ENTITIES_CUTOUT` 등)로 묶은 파이프라인 중 **특정 바닐라 파이프라인 하나만** 전용 변형 프로그램으로 바꿀 수 있는지 확인한다.
- 추가 패스 없이, 셰이더팩 gbuffers 프로그램에 코드를 주입해 다시 컴파일하는 경로가 **OpenGL과 Vulkan 둘 다**에서 동작하는지 확인한다.

## 구조
| 클래스 | 역할 |
|---|---|
| `mixin/ShaderCreatorMixin` | Iris `ShaderCreator.create` 인자를 `ShaderRecipe`로 기록 |
| `iris/ShaderRecipe` | 기록한 인자 + 소스만 바꿔서 replay |
| `poc/PocInjector` | 하드코딩 주입: VS `gl_Position` 물결, FS 출력 0번 붉은 틴트 |
| `iris/VariantManager` | `(RenderPipeline, ShaderKey)`별 변형을 처음 요청될 때 만들고 캐시. 실패하면 Iris 원본 사용 |
| `mixin/RenderSystemMixin` + `iris/PipelineSwapper` | `@WrapMethod`로 `getCompiledPipelineNullable` 전체를 감싼다. 변형이 있으면 `ImmediateState.bypass`로 바닐라 원본을 받은 뒤 `variant.override(...)` |
| `mixin/IrisRenderingPipelineMixin` | 셰이더팩 파괴 시 변형 정리 |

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
   - `variant compiled from program 'gbuffers_...'`: 변형 생성 성공
   - `variant failed`: 실패 원인 (이 경우 Iris 원본으로 자동 대체)

대상 변경: `-Dshaderinsert.poc.targets=entity_cutout,item_cutout` (build.gradle.kts의 `loom.runs.client`)

## 알려진 PoC 한계
- 그림자 패스 변형은 아직 없다(정점 물결이 그림자에는 반영되지 않음).
- 셰이더팩에 해당 gbuffers 프로그램이 없어서 Iris가 합성 폴백을 쓰면 recipe가 없어 건너뛴다.
- 주입은 정규식 기반이다. 실제 구현은 glsl-transformer AST로 교체한다.
- 변형은 처음 그릴 때 컴파일되므로 한 번 끊김(hitch)이 생길 수 있다. 셰이더팩 로드 시 미리 컴파일하는 방식으로 개선할 예정이다.
