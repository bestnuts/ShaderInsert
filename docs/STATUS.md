# 현재 상태와 인수인계

기준일: 2026-12-18. 대상: Minecraft 26.4, Fabric Loader 0.20.1, Iris 1.12.4+mc26.4, Sodium 0.9.4.

## 상태를 읽는 기준

- 구현됨: 실행 경로가 코드에 존재합니다.
- 자동 검증: 기록된 빌드 또는 테스트가 통과했습니다.
- 인게임 확인: 명시한 환경에서 사람이 시각 결과를 확인했습니다.
- 확인 대기: 현재 변경본과 조건으로 검증 결과가 없습니다.

## 자동 검증 기준선

- 2026-12-18: `gradlew build` 통과. 단위 테스트 `IncludeExpanderTest` 5개, `ShaderPreprocessorTest` 3개, `EffectExtractorTest` 7개 통과(JUnit 5, 게임 클래스 없이 실행).
- 2026-12-17 인게임 1차 실행(HyperFarm 런처, Vulkan, BSL v10.1.9): mixin 적용, 크래시 없음.
  첫 드로우 시점에 변형을 만들다가 Iris가 `world attachments were sealed before shader discovery finished`로
  등록을 거부해서, 변형은 만들어지지 않고 Iris 원본으로 대체됐습니다. 대체 경로 자체는 설계대로 동작했습니다.
  이 결과로 변형 생성을 셰이더팩 로드 시점으로 옮겼습니다(아래 표).
- 2026-12-17 인게임 2차 실행(같은 환경): 로드 시점 생성으로 seal 오류는 사라졌습니다.
  대신 변형이 원본과 같은 프로그램 이름으로 등록되어 `duplicate attachment program`으로 6개 모두 거부됐고,
  Iris 원본으로 대체됐습니다(크래시 없음). 변형에 고유 이름(`<원본>__si_<파이프라인>`)을 붙이도록 고쳤습니다.
  `entity_cutout`은 ENTITIES_CUTOUT(_DIFFUSE), BLOCK_ENTITY_DIFFUSE, HAND_CUTOUT_DIFFUSE, HAND_WATER_DIFFUSE,
  SHADOW_ENTITIES_CUTOUT 키에 매핑되는 것을 로그로 확인했습니다.
- 2026-12-17 인게임 3차 실행(같은 환경): 변형 6개(PROGRAM 5, SHADOW 1)가 모두 생성되고 prepare/preparePipelines에서도
  오류가 없었습니다. 파이프라인 생성 시작부터 변형 생성 완료까지 약 2초(Iris 자체 컴파일 포함, 분리 측정 전).
  화면 결과(틴트, 물결, 그림자)는 사람이 확인하기 전까지 확인 대기입니다.
- 2026-12-17 인게임 4차 실행(Vulkan, BSL v10.1.9, 대상 entity_cutout + entity_translucent): 변형 11개 생성.
  교체 진단 로그에서 ENTITIES_CUTOUT(_DIFFUSE), ENTITIES_TRANSLUCENT, BE_TRANSLUCENT, BLOCK_ENTITY_DIFFUSE,
  HAND_CUTOUT_DIFFUSE, SHADOW_ENTITIES_CUTOUT 모두 hit. 주입 소스 덤프에서 main 감싸기와 출력 0번 틴트를 확인했습니다.
  그러나 화면에는 변화가 없었습니다(사람 확인). 원인: Iris `WorldRenderPass.overridePipeline`이 월드 패스에서
  파이프라인을 설정할 때 `ShaderMap.getShader`로 셰이더를 다시 찾고, 결과가 다르면 Iris 원본으로 덮어씁니다.
  `getCompiledPipelineNullable` 교체만으로는 변형이 드로우까지 남지 않습니다.
  `WorldRenderPassMixin`으로 이 재조회 결과를 변형으로 바꾸도록 수정했습니다.
- 2026-12-17 인게임 5차 실행(Vulkan, BSL v10.1.9): `WorldRenderPassMixin` 적용 후 엔티티에 PoC 효과가 화면에 적용됨을
  사람이 확인했습니다(인게임 확인). 물결과 그림자 일치, 같은 키를 쓰는 비대상 파이프라인(갑옷, 아이템) 유지,
  OpenGL은 아직 확인 대기입니다.
- 2026-12-17 인게임 6차 실행: ResourceScanner가 리소스 리로드마다 실행됨. 서버 리소스팩(HyperFarm) 적용 후
  minecraft 네임스페이스 core 셰이더 17개 MODIFIED(16개는 서버 팩, `terrain.vsh`는 fabric-renderer-api-v1 모드 팩),
  include 다수 ADDED. 이후 스캔 범위를 minecraft 네임스페이스로 좁혔습니다(iris, sodium 내부 셰이더 제외).
- 2026-12-17 오프라인 확인: 서버 팩 zip에서 꺼낸 `entity`, `item`, `text`의 vsh/fsh 6개를 `IncludeExpander`로 펼쳐
  include 누락과 순환 없이 펼쳐짐을 확인했습니다(`entity.vsh` 바닐라 199줄, 팩 596줄). `text`는 `vellum:` 네임스페이스
  include를 써서, include 수집 범위를 모든 네임스페이스로 넓혔습니다. 게임 안에서의 확인은 대기입니다.
- 2026-12-17 인게임 7차 실행(Vulkan, NVIDIA 621.47, BSL v10.1.9, `probe=true`): 시험 코드가 든 변형 11개 생성, 교체 모두 hit,
  Vulkan 검증 경고 없음. 대상 엔티티가 단색 파랑으로 보임을 사람이 확인했습니다. location 없는 varying과
  VS 단계 sampler가 Vulkan에서 동작합니다. 같은 실행의 스캔 로그에 include 누락 경고는 없었습니다.
- 2026-12-17 인게임 8차 실행(OpenGL 3.3, NVIDIA 621.47, BSL v10.1.9, `probe=true`, ImmediatelyFast 함께 로드):
  변형 11개 생성, 교체 모두 hit, 오류 없음. 대상 엔티티가 단색 파랑으로 보임을 사람이 확인했습니다.
  OpenGL에서도 변형 교체가 화면에 반영되고, 두 위험 항목이 동작합니다.
- 2026-12-17 오프라인 확인: 서버 팩 `entity`, `item`, `text`의 vsh/fsh를 include 펼치기 후 `ShaderPreprocessor`로
  cutout(`ALPHA_CUTOUT=0.1`, `PER_FACE_LIGHTING`)과 translucent 조합으로 전처리했습니다. 팩과 바닐라 모두 오류 없이 끝났고,
  `#version`과 `#extension`이 보존되며 비활성 분기가 사라졌습니다(`entity.fsh` 바닐라 72줄, 팩 599줄, 빈 줄 제외).
  실제 파이프라인의 define 값은 게임 안에서 읽으므로, 이 조합은 근사입니다.
- 2026-12-18 오프라인 확인: 위 전처리 결과로 `EffectExtractor`를 실행했습니다. `entity`는 두 조합 모두 design-b 3.2.1 표와 같게
  분류됐습니다. `VS_INPUT`(`Position`을 `pos`로, `UV0`를 `modifiedUV`로), `VS_VARYING` 4개(추가 3개와 바닐라 `texCoord0`),
  `FS_UV`(`uv`), `FS_DISCARD`(`rigHidden`)이고, 초상 렌더링 분기는 GUI 전용으로 비우거나 early return으로 미분류 처리했습니다.
  `item`은 리그 디코드와 숨김 discard만 분류되고, 화면 좌표를 다시 쓰는 부분(`gl_Position = clipPosition` 등)은 미분류로 남았습니다.
  `text`는 `VS_INPUT`만 분류되고 나머지 35개는 미분류입니다. 시간은 JVM 첫 실행 약 270ms, 이후 `entity`, `item` 16~57ms,
  17,000줄인 `text` 410~580ms입니다(디스크 캐시 전, 한 스레드).
- 2026-12-18 인게임 9차 실행(Vulkan, BSL v10.1.9, 효과 추출 로그 연결): Iris는 셰이더팩 파이프라인을 게임 시작 직후 한 번만 만들고,
  서버 리소스팩이 적용된 뒤의 리소스 리로드에서는 다시 만들지 않았습니다. 그래서 추출은 서버 팩이 없는 스캔으로 실행되어
  `0 of 59`였고(실패 없음), 서버 팩 적용 뒤 스캔은 core 17개 MODIFIED를 잡았습니다. 변형도 같은 시점에만 만들 수 있으므로,
  리소스팩 셰이더가 바뀌면 `ShaderManager.apply` 끝에서 Iris 파이프라인을 버려 다시 만들게 했습니다(`PipelineManager.destroyPipeline`).
- 2026-12-18 인게임 10차 실행(Vulkan, BSL v10.1.9, 서버 리소스팩 적용): 서버 팩 스캔(core 17개 MODIFIED) 직후
  셰이더팩 파이프라인 재생성 로그가 한 번 나오고, 재생성된 파이프라인에서 추출이 실행됐습니다. Iris 매핑 59개 중 35개가 리소스팩 셰이더를 쓰고
  실패는 0개입니다(jcpp와 glsl-transformer가 게임 안에서 동작). entity 계열 18개는 모두 `VS_INPUT, VS_VARYING, FS_UV, FS_DISCARD`로
  오프라인 결과와 같게 분류됐습니다. 추출 시간은 합계 2818ms(렌더 스레드)이고 대부분 `text` 계열(조합당 430~570ms)과
  `end_sky`(321ms)입니다. `end_sky`가 쓰는 `position_tex_color`는 GUI용 코드가 `vellumGuiOrtho(ProjMat)` 함수로 정사영을 검사해서
  GUI 분기로 인식되지 않았고, GUI용 discard가 `FS_DISCARD`로 분류됐습니다(주입 전 수정 필요). 서버를 나갈 때의 재생성은 확인 대기입니다.
- 2026-12-18 오프라인 확인: 정사영 검사만 반환하는 함수 호출과 삼항 연산자도 GUI 분기로 처리하도록 고친 뒤 `position_tex_color`를 다시 추출했습니다.
  GUI 분기 1개가 버려지고 `vellumGuiOrtho(ProjMat) ? A : B` 4곳이 `B`로 바뀌었습니다. 남은 discard 3개 중 2개는 월드에서 항상 0인 varying
  (`wheelItem`, `hitMark`)을 읽어 실제로는 동작하지 않고, `isExitButton(texel)`은 정사영 조건이 없어 바닐라에서도 엔드 하늘에 적용되는 코드입니다.
  `entity`, `item`, `text` 결과는 바뀌지 않았습니다. 게임 안에서의 확인은 대기입니다.
- 2026-12-18 오프라인 확인: 상수 varying 접기와 가드 함수 계산을 넣은 뒤 `position_tex_color`에서 `wheelItem`, `hitMark`, `hitCell`이 상수(0)로 접혀
  `wheelItem` discard와 `vellumHitQuad` discard가 사라졌습니다. 남은 효과는 바닐라 varying 2개(`texCoord0`, `vertexColor`)와
  `isExitButton` discard 하나이고, 미분류는 20개에서 16개로 줄었습니다. `entity`에서는 `portraitColor`가 상수로 접혔지만 조건이 성분 비교(`.x`)라
  초상 분기는 그대로 미분류입니다. `entity`, `item`, `text`의 hook은 바뀌지 않았습니다.
- 2026-12-18 추출 시간 오프라인 확인: glsl-transformer가 스레드 간 공유 상태를 가져 병렬 추출이 `ConcurrentModificationException`으로
  실패하므로 작업 스레드 이동은 하지 않았습니다. 대신 문장 분석이 셰이더 전체 인덱스를 문장마다 훑던 부분을 하위 트리 순회로 바꿔
  `text` 추출이 486ms에서 343ms로(JIT 예열 전 첫 실행 기준) 줄었고 분류 결과는 같습니다. 전처리 결과를 키로 한 추출 캐시를 더해
  같은 서버 재입장과 전처리 결과가 같은 파이프라인은 추출을 건너뜁니다.
- 2026-12-18 인게임 27차 실행(Vulkan, BSL, 서버 입장, PoC `breakCompile=sky_disc`): 컴파일 작업 292개를 먼저 기다려
  `sky_basic__si_sky_disc`의 실패 작업만 빼고 그 변형을 버림. 셰이더팩 유지, 이후 오류 없음(로그). Minecraft의 사전 컴파일 경고
  (`Failed to precompile render pipeline minecraft:pipeline/sky_disc`)는 그 전에 한 번 남는다.
- 2026-12-18 인게임 25~26차 실행(OpenGL 3.3, BSL, 서버 입장, PoC `breakCompile=sky_disc`로 일부러 컴파일 실패):
  - 25차: OpenGL도 Iris가 컴파일 결과를 파이프라인 생성 끝(`GlRenderBackend.finishCompilation`)에서 확인해서, 변형 하나의 실패로 셰이더팩 전체가 꺼졌습니다.
    `preparePipelines` 직후에 둔 확인은 실패한 변형을 잡지 못했습니다(이유는 확인하지 못함).
  - 26차: 확인 지점을 백엔드 `finishCompilation` 맨 앞으로 옮긴 뒤, 변형 프로그램 32개를 먼저 확인해 `sky_basic__si_sky_disc`만 버리고
    셰이더팩은 유지됨(로그). 이후 오류 없음.
- 2026-12-20 인게임 35차 실행(Vulkan, Complementary, 서버 입장): 게임을 켠 뒤 첫 셰이더팩 로딩에서 Vulkan 파이프라인 컴파일 823개에
  3분 48초가 걸려 그동안 화면이 멈춘 것처럼 보임(사람이 확인). 스레드 덤프로 보면 Render thread는 컴파일 확인에서 기다리고
  컴파일 스레드 8개가 NVIDIA 드라이버 `vkCreateGraphicsPipelines`를 실행 중이었다(교착 아님). 같은 세션에서 다시 불러오면 23개만
  컴파일한다(전날 로그). 변형 123개, 컴파일 실패 0개(로그). 컴파일 시간 중 변형 몫은 모드를 뺀 실행과 비교하지 않아 모른다.
- 2026-12-19 인게임 34차 실행(Vulkan, Lux, 서버 입장): 통째 덮어쓰기 첫 실행. `text_world` 계열 6개 파이프라인이 `VS_OVERRIDE`, `FS_OVERRIDE`로
  분류되고 매핑 미지원 0개, TEXT, TEXT_BE, HAND_TEXT, TEXT_INTENSITY 계열에 주입됨. 변형 123개, 확인 802개 중 컴파일 실패 0개(로그).
  새 varying이 가장 많은 see-through(25개)도 컴파일됨. **폭죽 판이 그려지고 waypoint 옆 대체 글자가 사라졌으며 나머지 글자도 정상으로 보임(사람이 확인)**.
- 2026-12-18 인게임 33차 실행(OpenGL 3.3, Lux, 서버 입장): 변형 114개(27개 파이프라인, 47개 컴파일), 컴파일 실패 0개(로그).
  **OpenGL에서도 색이 흐르는 치장품 효과가 나오고, chrome 효과도 잘 나옴(사람이 확인)**.
- 2026-12-18 인게임 30~32차 실행(Vulkan, Lux, 서버 입장): 30차는 서버 팩 갱신으로 item 틴트 추출이 포기되어 화면이 그대로였고,
  31차는 `FS_ALBEDO`가 주입됐지만 `si_textureSize` 컴파일 오류로 item 변형이 걸러졌습니다. 32차에서 변형 114개, 확인 756개 모두
  컴파일 실패 0개(로그). **색이 흐르는 치장품 효과가 월드에서 나옴(사람이 확인)**.
- 2026-12-18 인게임 29차 실행(Vulkan, Lux, 서버 입장): `sky_disc`의 화면 고정 클립이 버려져 변형이 114개(27개 파이프라인, 47개 컴파일)로
  줄었고, 확인 284개 중 컴파일 실패 0개(로그). **하늘이 더 이상 흔들리지 않고, 화면 밖으로 나가면 가장자리에 붙는 waypoint 마커와
  텍스트 마커도 보임(사람이 확인)**. 서버 팩의 사용자 지정 하늘(오로라)은 셰이더팩에서 원래 보이지 않았음(사람이 확인).
- 2026-12-18 인게임 28차 실행(Vulkan, BSL 뒤 Lux로 교체, 서버 입장): 정점 색 틴트 이동 첫 실행. BSL은 변형 115개, 확인 292개,
  Lux는 확인 769개 모두 컴파일 실패 0개(로그). Lux에서 밤의 오로라와 낮의 구름이 시점 흔들림을 따라 흔들림(사람이 확인).
  서버 팩 `sky.vsh`가 하늘 원판을 카메라와 무관한 화면 고정 도형(`gl_Position = vec4(ring, 0.5, 1.0)`)으로 펴고 `sky.fsh`가
  픽셀마다 오로라를 그리는데, 셰이더팩에서는 그 프래그먼트 없이 화면 고정 위치만 옮겨져 Lux가 보간하는 정점 위치가 어긋났기 때문입니다.
  uniform을 하나도 읽지 않는 클립 계산은 `VS_CLIP`으로 옮기지 않고 버리게 했습니다(29차에서 확인).
- 2026-12-18 인게임 24차 실행(OpenGL 3.3, BSL, 서버 입장): 변형 115개(28개 파이프라인, 48개 컴파일, 875ms), 컴파일 오류 없음.
  **OpenGL에서도 화면 정상(사람이 확인)**. 효과 추출 1582ms(35개 파이프라인).
- 2026-12-18 인게임 23차 실행(Vulkan, BSL, 서버 입장): 변형 115개(28개 파이프라인, 48개 컴파일, 845ms), 컴파일 오류와 셰이더팩 꺼짐 없음.
  `sky_disc`, `item_cutout`, `item_translucent`를 포함한 대상이 모두 변형으로 교체됨(`hit`). **waypoint 마커가 셰이더팩에서 보임(사람이 확인)**.
- 2026-12-18 인게임 22차 실행(Vulkan, BSL, 서버 입장): `VS_CLIP` 첫 실행. `sky_disc` 변형이 `'ProjMat' : undeclared identifier`로
  컴파일에 실패했고, Iris가 파이프라인 생성 끝에서 모든 비동기 컴파일을 기다리다(`finishCompilation`) 예외를 받아 **셰이더팩 전체를 껐습니다**.
  서버 팩 `sky.vsh`가 `ProjMat`을 선언하지 않아 바닐라 기본 클립 식의 심볼이 매핑되지 않았기 때문입니다(추출기 수정).
  변형 하나의 실패로 셰이더팩이 꺼지지 않도록, Iris가 기다리기 전에 변형의 컴파일 작업을 먼저 기다려 실패한 변형만 버리게 했습니다.
- 2026-12-18 인게임 21차 실행(Vulkan, BSL, 서버 입장): `Color` 매핑으로 `end_sky`가 대상이 되어 변형이 27개 파이프라인에 114개
  (47개 컴파일)가 됐지만, `end_sky` 변형이 `'guiPosition' : undeclared identifier`로 컴파일에 실패했습니다(Iris 원본으로 대체, 크래시
  없음). 효과가 부르는 전역 함수 `isExitButton`이 읽는 varying을 추출기가 넘기지 않았기 때문입니다. 서버 팩의 waypoint(`item.vsh`의
  `make_waypoint`)는 `gl_Position`을 직접 바꾸는 효과라 미분류로 남아 셰이더팩에서 동작하지 않습니다.
- 2026-12-18 인게임 20차 실행(Vulkan, BSL, 서버 입장): 큰 함수 본문 생략 뒤 효과 추출이 1270ms(19차 2767ms), 변형 생성이
  655ms로 입장 때 멈춤 합계가 약 1.9초가 됐습니다(18차 약 9.7초). 분류 결과는 19차와 같고 실패와 모드 관련 오류는 없으며, 사람이 텍스트 화면 정상을 확인했습니다.
- 2026-12-18 효과 추출 시간 오프라인 분석: 19차 추출 2767ms 중 약 2.1초가 `text_world` 계열 4개 조합(각 424~758ms)입니다.
  서버 팩 `text` 셰이더는 전처리 뒤에도 정점과 픽셀이 각각 약 1MB입니다. 글꼴 비트맵을 if 트리로 펼친 `vellumRow`(약 8200줄),
  `hfGlyphCorner`(약 1600줄) 같은 함수 때문입니다. JIT 예열 뒤 `text` 조합 하나의 추출은 336ms이고, 그중 파싱이 187ms입니다
  (entity 13ms, item 11ms). 이 큰 함수들은 미분류 문장에서만 불리고, 분류된 효과(`vec3 pos = Position;`)는 쓰지 않습니다.
- 2026-12-18 인게임 19차 실행(Vulkan, BSL, 서버 입장): 주입기 정규식 수정 뒤 변형 113개(46개 컴파일) 생성이 764ms로 줄었습니다
  (18차 6449ms). 효과 추출은 2767ms로, 입장 지연은 이제 추출이 대부분입니다. 실패와 모드 관련 오류는 없고, 사람이 화면 정상을 확인했습니다.
- 2026-12-18 인게임 18차 실행(Vulkan, BSL, 서버 입장): 같은 소스 변형 공유로 113개 변형이 46개 프로그램으로 컴파일됐지만 생성 시간은
  6449ms로 줄지 않았습니다. 새 컴파일이 거의 없는 구간도 초당 약 15건이라 병목은 주입 단계였고, 오프라인 측정에서
  `EffectInjector.vertex`가 변형마다 24ms 걸렸습니다(대부분 `#version` 줄을 찾는 정규식).
- 2026-12-18 인게임 17차 실행(Vulkan, BSL, 서버 입장): 대상을 리소스팩 효과 기준으로 넓힌 뒤 entity, item, `text_world` 계열 26개
  파이프라인에 변형 113개가 실패 없이 만들어졌습니다. 효과 추출 3048ms 뒤 변형 생성에 약 6초가 걸렸습니다. 덤프한 변형 소스 226개 중
  내용이 다른 것은 37개뿐이라, 같은 소스를 여러 파이프라인이 따로 컴파일하고 있습니다. 사람이 화면에서 이상이 없음을 확인했습니다.
- 2026-12-18 인게임 16차 실행(Vulkan, BSL, 서버 입장): 그림자 변형이 `Position`을 `shadowModelViewInverse`로 되돌려 효과를 적용하도록
  고친 뒤 변형 11개가 모두 만들어졌고, 사람이 화면에서 리그 그림자가 보이는 것을 확인했습니다. 모드 관련 오류 로그는 없습니다.
- 2026-12-18 인게임 15차 실행(Vulkan, BSL, 서버 입장): 매핑을 공개 이름(`gl_ProjectionMatrix`, `gl_ModelViewMatrix`, `gl_TextureMatrix[0]`)으로
  바꾼 뒤 주입 변형 11개(메인 9, 그림자 2)가 모두 만들어지고 드로우 때 교체됐습니다. 사람이 화면에서 리그가 보이는 것을 확인했습니다.
  모드 관련 오류 로그는 없습니다. 리그 그림자는 보이지 않았습니다(그림자 패스 좌표계 차이, 16차에서 수정 확인).
- 2026-12-18 인게임 14차 실행(Vulkan, BSL, 서버 입장): 주입기 첫 실행. 메인 패스 변형 9개가 모두
  `unsupported internal shader reference: iris_ProjMat`으로 실패해 Iris 원본으로 대체되었고 리그가 보이지 않았습니다(크래시 없음).
  Iris `TransformPatcher`가 셰이더팩 원문의 `iris_` 이름을 거부하기 때문이며, 그림자 변형 2개는 `gbufferProjection`을 써서 성공했습니다.
- 2026-12-18 인게임 13차 실행(Vulkan, 서버 입장): 매핑 로그 확인. hook이 있는 27개 파이프라인 중 entity 계열 18개, item 계열, `text_world` 계열 등
  26개가 `mapping=ok`, `end_sky`만 `Color` 미지원으로 오프라인 결과와 같습니다. 추출 합계 2447ms, 실패 0.
- 2026-12-18 인게임 12차 실행(Vulkan, 같은 게임에서 서버 입장, 퇴장, 재입장): 첫 입장 추출 합계 2421ms(10차 2818ms, 11차 3698ms),
  `text` 조합은 여전히 390~495ms입니다. 재입장 때는 35개 모두 `reused`로 합계 712ms였고, 남은 시간은 include 펼치기와 전처리입니다
  (`text` 조합당 약 100~117ms). 실패와 변형 오류는 없었습니다.
- 2026-12-18 인게임 11차 실행(Vulkan, BSL v10.1.9, 서버 입장 후 퇴장): 입장 때 서버 팩 스캔 뒤 재생성이 한 번 일어나고
  `end_sky`가 `varyings=2`, entity 계열이 4개 hook으로 오프라인 결과와 같게 분류됐습니다(35개, 실패 0, 추출 합계 3698ms).
  퇴장 때는 스캔이 시작 상태(1개 MODIFIED)로 돌아가면서 재생성 로그와 Iris의 `Destroying pipeline minecraft:overworld`가 나왔고,
  크래시나 변형 실패 로그는 없었습니다. 새 파이프라인은 다음 월드 입장 때 Iris가 만듭니다.
- Mixin 대상 시그니처는 Iris 1.12.4+mc26.4 jar와 26.4 client jar 바이트코드(`javap`)로 대조했습니다.

## 주요 현황

| 항목 | 현재 상태 | 남은 확인 |
| --- | --- | --- |
| ShaderCreator 인자 기록과 replay | 인게임 확인(5차, Vulkan): create 경로로 만든 변형이 화면에 적용됨 | createShadow 화면 확인, createFallback, createFallbackShadow 경로 |
| `(RenderPipeline, ShaderKey)` 변형 교체 | 인게임 확인(5차, Vulkan + BSL): 드로우 시점 재조회(`WorldRenderPassMixin`)까지 교체해야 화면에 반영됨 | 같은 키의 비대상 파이프라인 유지 화면 확인 |
| 효과 주입기 (`EffectInjector`) | 인게임 확인(15차, Vulkan + BSL): 서버 팩 entity 효과를 주입한 변형 11개(메인 9, 그림자 2)가 컴파일되고 교체되어 리그가 보임. 자동 검증(단위 테스트 5개) | OpenGL 화면 확인, item과 text 계열 대상 확대, 세부 화면(머리 숨김, 팔다리 UV, 그림자) 개별 확인 |
| 효과 대상 선정 | 인게임 확인(17차, Vulkan + BSL): 화면 정상(사람이 확인). 리소스팩 효과가 있는 35개 중 매핑되는 26개 파이프라인에 변형 113개가 실패 없이 만들어지고 교체됨(`end_sky`는 `Color` 미지원으로 제외) | OpenGL 화면 확인, 변형 생성 시간 약 6초 |
| 같은 소스 변형 공유 | 인게임 확인(19차, Vulkan + BSL): 화면 정상(사람이 확인). 18차 로그: 변형 113개를 46개 프로그램으로 컴파일, 실패 없음. 생성 시간은 6449ms로 그대로였고 원인은 주입기 정규식(아래 행) | - |
| 주입기 속도 | 인게임 로그 확인(19차, Vulkan + BSL): `#version` 줄 정규식의 줄바꿈 역추적을 없애 변형 113개(46개 컴파일) 생성이 6449ms에서 764ms로 줄어듦. BSL entity 정점 주입 24ms에서 1.3ms(오프라인) | 효과 추출 약 2.8초가 남은 입장 지연 |
| PoC 주입(VS 물결, FS 틴트) | 인게임 확인(5차 Vulkan, 8차 OpenGL은 probe 색으로 FS 주입 확인) | 물결 세부 확인 |
| 변형 실패 시 Iris 원본 대체 | 인게임 확인(1차, Vulkan): 생성 실패 시 크래시 없이 Iris 원본으로 그림 | prepare 단계 실패 시 동작 |
| 셰이더팩 리로드 시 변형 정리 | 구현됨(`destroy` HEAD) | 리로드 반복 시 누수와 크래시 여부 |
| 리소스팩 셰이더 변경 시 파이프라인 재생성 | 인게임 로그 확인(10차, 11차): 서버 입장 때와 퇴장 때 각각 한 번 재생성되고 새 스캔으로 추출됨, 크래시 없음 | 재생성 중 화면 끊김 체감, 퇴장 뒤 싱글 월드 입장 시 서버 팩 효과가 남지 않는지 |
| 그림자 변형 | 인게임 확인(16차, Vulkan + BSL): 리그 그림자가 보임. Iris 그림자 패스가 정점에 `shadowModelView`를 미리 곱하므로 좌표를 되돌린 뒤 효과를 적용하고 다시 곱함. 자동 검증(단위 테스트) | OpenGL 화면 확인, 그림자 세부 모양 확인 |
| 리소스팩 스캔(바닐라 비교, 매니페스트) | 구현됨. `ShaderManager.loadConfigs` RETURN에서 같은 ResourceManager로 `shaders/` 스택을 읽어 바닐라와 다른 파일(MODIFIED, ADDED)과 `inject.json`을 모음. 인게임 로그 확인(6차): 서버 리소스팩의 `entity.vsh/fsh`, `item.vsh/fsh` 등 core 16개 MODIFIED, include 다수 ADDED, 바닐라 판정 정상 | 매니페스트 스키마 미정 |
| include 펼치기 (`IncludeExpander`) | 구현됨. 자동 검증(단위 테스트 5개), 실제 서버 팩 6개 파일 오프라인 확인 | 인게임 스캔 로그에서 누락 경고 없음 확인 |
| 위험 확인: location 없는 varying, VS 텍스처 읽기 | 인게임 확인(7차 Vulkan, 8차 OpenGL 3.3, BSL): 대상 엔티티가 단색 파랑. `flat int` varying이 FS까지 전달되고 VS의 `textureSize(gtexture)`가 0보다 큼 | `vec4` varying은 컴파일과 링크만 확인(값 정확도는 미확인) |
| define 전처리 (`ShaderPreprocessor`, `PipelineMacros`) | 구현됨. 자동 검증(단위 테스트 3개), 실제 서버 팩 6개 파일을 대표 define 조합 2개로 오프라인 전처리해 오류 없음 확인 | 실제 파이프라인 define으로 인게임 확인(효과 추출과 함께 연결) |
| AST 효과 추출 (`EffectExtractor`, `EffectCatalog`) | 구현됨. 자동 검증(단위 테스트 7개), 실제 서버 팩 `entity`, `item`, `text` 오프라인 분류 확인. 셰이더팩 로드 때 리소스팩이 셰이더를 바꾼 파이프라인마다 실제 define으로 추출해 `[effects]` 로그로만 남김(주입에는 아직 쓰지 않음) | 인게임 로그 확인(10차): 35개 파이프라인, 실패 0, entity 계열 분류 일치. 함수로 감싼 정사영 검사는 오프라인으로 고침(인게임 확인 대기). 상수 varying 접기도 오프라인으로 확인. 추출 시간 단축은 인게임 로그 확인(12차: 첫 입장 2421ms, 재입장 712ms). 남은 것: 주입기 연결 |
| 큰 함수 본문 생략 (`LargeFunctions`) | 인게임 확인(20차, Vulkan + BSL): 텍스트 화면 정상(사람이 확인). 효과 추출 2767ms에서 1270ms, `text_world` 조합 520ms에서 198ms. 35개 분류 결과(hook, 미분류, 버림 수)가 19차와 같음. 자동 검증(단위 테스트 3개), 서버 팩 8개 조합 오프라인 결과 동일 | OpenGL 확인 |
| 심볼 매핑 (`SymbolMapper`) | 구현됨. 자동 검증(단위 테스트 3개), 실제 서버 팩 효과 오프라인 확인(entity, item, text 매핑됨, `position_tex_color`는 `Color` 미지원). `[effects]` 로그에 `mapping=` 결과를 남김(주입에는 아직 쓰지 않음). 인게임 로그 확인(13차): hook이 있는 27개 중 26개 `mapping=ok`, `end_sky`만 `Color` 미지원 | 주입 후 컴파일과 화면 확인 |
| `Color` 매핑 (`gl_Color`) | 구현됨. 자동 검증(단위 테스트). 21차에서 `end_sky` 변형이 `guiPosition` 미선언으로 컴파일 실패(Iris 원본으로 대체). 전역 함수 안에서 읽는 varying을 넘기지 않던 추출기 문제라 고침(오프라인에서 `guiPosition`, `exitButton` 전달 확인) | 인게임 확인(`end_sky` 컴파일, 엔드 하늘 화면) |
| `VS_CLIP` hook (waypoint 마커) | 인게임 확인(23차 Vulkan, 24차 OpenGL, BSL): waypoint 마커가 보이고 OpenGL 화면도 정상(사람이 확인). 컴파일 오류 없음, `sky_disc`와 `item` 변형 교체 확인(로그). 자동 검증(단위 테스트 4개) | 화면 밖 방향 가장자리 표시는 29차 Lux에서도 확인(사람이 확인). `end_sky`. 서버가 셰이더팩 사용자용으로 보내는 대체 글자(text 셰이더가 원래 숨김)가 마커와 함께 보이던 문제는 통째 덮어쓰기로 해결(34차, 사람이 확인) |
| 정점 색 틴트 이동 (item 팔레트 색) | 구현됨. 자동 검증(단위 테스트 4개), 실제 서버 팩 `item` 오프라인 확인(팔레트 66개 분기가 버텍스 `Color` 교체로 옮겨지고 BSL 변형 소스 파싱 통과). 텍스처를 곱한 뒤의 애니메이션 효과는 `FS_ALBEDO`가 맡음 | 인게임 확인(29차 Vulkan, Lux): 치장품 염색(팔레트 색)이 월드에서도 나옴(사람이 확인), 컴파일 실패 0개(로그). 색이 흐르는 애니메이션 효과는 아래 `FS_ALBEDO` 행 |
| 텍스처 뒤 색 효과 `FS_ALBEDO` (item 애니메이션) | 구현됨. 자동 검증(단위 테스트), 실제 서버 팩 `item` 오프라인 확인(효과 함수 추출, 조명 varying 문장 제외, BSL 변형 소스 파싱 통과). `GameTime`은 `frameTimeCounter`, `ColorModulator`는 흰색으로 근사. 30차: 서버 팩 갱신(효과 바탕 `background`에 텍스처를 먼저 곱함, `data.normal` 추가)으로 틴트를 `background`로 잘못 골라 염색과 효과가 모두 추출되지 않았다. 반환 변수를 틴트로 정하고 `Normal`을 `gl_Normal`로 매핑해 새 팩에서 다시 오프라인 확인(효과 함수 추출, BSL 변형 소스 파싱 통과). 31차(Vulkan, Lux): 주입은 됐지만 효과 함수 매개변수 `textureSize` 때문에 버텍스의 내장 `textureSize` 호출까지 `si_textureSize`로 바뀌어 item 변형이 컴파일 실패로 걸러졌다(화면은 Iris 원본). 호출 자리에서는 변수 이름을 바꾸지 않게 고쳤다. | 인게임 확인(32차 Vulkan, 33차 OpenGL 3.3, Lux): 색이 흐르는 치장품 효과와 chrome 효과가 월드에서 나옴(사람이 확인), 변형 114개 중 컴파일 실패 0개(로그). 발광과 블룸 효과는 지금은 필요 없어 확인하지 않음 |
| 통째 덮어쓰기 `VS_OVERRIDE`, `FS_OVERRIDE` (text 글자 효과) | 구현됨. 자동 검증(단위 테스트 4개), 실제 서버 팩 `text`의 world, see-through, grayscale 조합 오프라인 확인(덮어쓰기 hook 분류, 매핑 미지원 0개, Lux text 변형 소스 파싱 통과, 새 varying world 21개, see-through 25개, grayscale 18개). entity, item, `end_sky` 추출 결과는 바뀌지 않음(오프라인). 리소스팩 버텍스와 프래그먼트 `main()`을 통째로 옮겨, 일찍 돌아간 정점(Spheya 글자 효과, 폭죽 판, 대체 글자)만 클립 좌표와 albedo를 리소스팩 결과로 바꾼다. 라이트맵은 흰색, 안개는 끔 | 인게임 확인(34차 Vulkan, Lux): 폭죽 판이 그려지고 waypoint 옆 대체 글자가 사라짐, 나머지 글자도 정상으로 보임(사람이 확인). text_world 계열 6개 파이프라인 주입, 변형 123개 중 컴파일 실패 0개(로그). OpenGL 확인 대기 |
| 메모리 요약 로그 (`[memory]`) | 구현됨. `[report]` 줄 뒤에 Java 힙, 프로세스 commit(Windows는 private bytes), 시스템 남은 메모리, 들고 있는 셰이더팩 파이프라인 수와 변형 프로그램 수를 남김. 2026-12-20 Vulkan 크래시(NVIDIA 드라이버 안, GUI 그리기 중, 프로세스 commit 23GB, 시스템 여유 3.6GB)를 계기로 추가. 그 GUI 그리기에서는 Iris가 `ImmediateState.bypass`를 켜서 변형이 쓰이지 않음(Iris jar 바이트코드 확인) | 인게임 로그로 확인(35차 Vulkan, Complementary): 줄이 나옴(시작 시 commit 3,436MiB, 서버 팩과 셰이더팩 적용 뒤 12,490MiB, 보유 파이프라인 1, 프로그램 56). 확인 대기: 여러 번 다시 불러와도 보유 수와 commit이 늘지 않는지, 모드를 뺀 상태와의 차이 |
| 문제 보고용 한 줄 요약 로그 (`[report]`) | 구현됨. 셰이더팩을 불러온 뒤 첫 컴파일 확인에서 모드, Minecraft, Iris 버전, 백엔드, GPU, 드라이버, 셰이더팩, 효과 파이프라인 수, 추출 실패, 변형 수, 컴파일 실패를 한 줄로 남김. 인게임 로그로 확인(34차 Vulkan, Lux): 셰이더팩을 불러올 때마다 한 줄씩 나옴(시작 시 0개, 서버 팩 적용 뒤 파이프라인 35개, 변형 114개, 컴파일 실패 0개). 값이 같은 로그의 기존 줄들과 일치 | OpenGL에서는 확인 대기 |
| 변형 컴파일 실패 걸러내기 | OpenGL(26차)과 Vulkan(27차) 모두 일부러 실패시킨 `sky_disc` 변형만 버리고 셰이더팩이 유지됨(로그). 백엔드 `finishCompilation` 맨 앞에서 확인한다. PoC `breakCompile`로 재현한다 | 실패 뒤 화면(해 주변 원판이 셰이더팩 원본 모습) |
| 새 uniform 등록(Vulkan 배치) | 미구현. `GameTime`, `ColorModulator`, 안개 값을 쓰는 효과가 서버 팩에 없어 보류 | 필요한 효과가 생길 때 |
| 셰이더팩 로드 시 미리 생성 | 구현됨. Vulkan + BSL에서 생성과 준비 오류 없음을 로그로 확인(3차) | OpenGL, 로드 시간 증가 분리 측정 |
| 합성 폴백 변형 | 구현됨. replay 중에만 ShaderSynthesizer 반환값에 주입 | 해당 프로그램이 없는 셰이더팩으로 확인 |
