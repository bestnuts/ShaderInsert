# ShaderInsert

리소스팩이 바꾼 코어 셰이더 효과(아이템 색 효과, 마커, 정점 이동 등)를 Iris 셰이더팩 안에서도 보이게 하는
Fabric **클라이언트** 모드입니다. 효과를 셰이더팩의 gbuffers 프로그램에 컴파일 단계에서 합치므로 추가 렌더 패스를 쓰지 않습니다.

> 아직 PoC(시험) 단계입니다. 모든 리소스팩 효과가 옮겨지지는 않으며, 확인한 환경도 아래 표에 적은 것뿐입니다.

## 필요한 것

| 항목 | 버전 |
| --- | --- |
| Minecraft Java | 26.4 |
| Fabric Loader | 0.20.1 이상 |
| Iris | 1.12.4 (이 버전에 고정) |
| Sodium | Iris가 요구하는 버전 |
| Java | 25 이상 |

## 설치

1. `shaderinsert-<버전>.jar`를 `.minecraft/mods` 폴더에 넣습니다.
2. 게임을 켜고 셰이더팩과 리소스팩을 평소처럼 켭니다. 따로 설정할 것은 없습니다.

셰이더팩이 꺼져 있거나 리소스팩이 코어 셰이더를 바꾸지 않으면 이 모드는 아무것도 하지 않습니다.

## 확인한 환경

| GPU | 운영체제 | 백엔드 | 결과 |
| --- | --- | --- | --- |
| NVIDIA GeForce RTX 5070 | Windows 11 | Vulkan | 확인함 |
| NVIDIA GeForce RTX 5070 | Windows 11 | OpenGL 3.3 | 확인함 |

AMD, Intel, 내장 그래픽, macOS는 아직 확인하지 않았습니다. 효과 컴파일에 실패하면 그 효과만 빠지고
셰이더팩의 원래 화면으로 그리도록 만들었지만, 이 동작도 위 환경에서만 확인했습니다.
다른 환경에서 써 보셨다면 결과를 [문제 보고](#문제-보고) 양식으로 알려 주시면 표에 추가하겠습니다.

## 설정

처음 실행하면 `.minecraft/config/shaderinsert-poc.properties`가 만들어집니다. 기본값 그대로 쓰면 됩니다.
값을 바꾼 뒤에는 게임을 다시 시작해야 적용됩니다.

| 키 | 기본값 | 설명 |
| --- | --- | --- |
| `targets` | 비어 있음(전부) | 효과를 옮길 파이프라인. 쉼표로 구분, `*`는 전부 |
| `logPipelines` | `false` | `true`면 옮긴 효과 코드와 파이프라인 교체를 자세히 로그에 남깁니다(문제 분석용) |
| `inject` | `effects` | 개발용. 바꾸지 마세요 |
| `probe`, `breakCompile` | 꺼짐 | 개발용. 바꾸지 마세요 |
| `dumpSources` | 비어 있음 | 적은 파이프라인의 합쳐진 셰이더 소스를 `.minecraft/shaderinsert-dump/`에 저장합니다(문제 분석용) |

## 로그 읽기

로그는 `.minecraft/logs/latest.log`에 있습니다. 셰이더팩을 불러올 때마다 아래 줄이 하나씩 남습니다.
게임 시작, 셰이더팩 변경, 리소스팩 변경(서버 팩을 받을 때 포함) 때마다 다시 불러오므로 여러 줄이 있을 수 있고,
문제가 보인 시점에 가장 가까운 마지막 줄을 보면 됩니다.

```text
[report] ShaderInsert 0.1.0-poc | Minecraft 26.4 | Iris 1.12.4+26.4-fabric | backend Vulkan | GPU ... | driver ... | shaderpack ... | resource pack pipelines 35 | extraction failures 0 | variants 114 | compile failures 0
```

| 항목 | 뜻 |
| --- | --- |
| `resource pack pipelines` | 셰이더팩이 덮어쓰는 것 중 리소스팩이 셰이더를 바꾼 파이프라인 수 |
| `extraction failures` | 리소스팩 셰이더를 읽거나 비교하지 못한 수 |
| `variants` | 효과를 합쳐 만든 셰이더 수 |
| `compile failures` | 그중 컴파일에 실패해서 빠진 수. 0이 아니면 그 효과는 화면에 나오지 않습니다 |

`[report]` 줄 바로 뒤에는 메모리 사용량 줄이 남습니다. 게임이 튕기거나 느려졌을 때, 셰이더팩을 다시 불러올 때마다
값이 계속 늘어나는지 보는 데 씁니다.

```text
[memory] heap 3200 / 7584 MiB (max 8192) | process commit 15000 MiB | system 9000 of 31801 MiB free | shaderpack pipelines held 1 | variant programs held 56
```

| 항목 | 뜻 |
| --- | --- |
| `heap` | Java 힙 사용량 / 확보량(최대) |
| `process commit` | 게임 프로세스가 확보한 메모리. Windows에서는 작업 관리자의 커밋 크기와 같고, 다른 운영체제에서는 가상 메모리 크기입니다 |
| `system` | 시스템 전체의 남은 실제 메모리 |
| `shaderpack pipelines held`, `variant programs held` | 이 모드가 들고 있는 셰이더팩 파이프라인 수와 변형 프로그램 수. 다시 불러와도 1과 같은 수로 유지돼야 합니다 |

`compile failures`가 0이 아니거나 `variant failed`, `could not inject effects` 같은 WARN/ERROR 줄이 있으면
보고해 주세요. 이런 경우에도 게임과 셰이더팩은 계속 동작하고, 해당 효과만 빠집니다.

## 문제 보고

[GitHub Issues](https://github.com/bestnuts/ShaderInsert/issues/new/choose)에서 "문제 보고" 양식을 써 주세요.

1. 문제가 생긴 뒤 게임을 끕니다.
2. `.minecraft/logs/latest.log`를 첨부합니다. 게임이 튕겼다면 `.minecraft/crash-reports/`의 파일도 함께 첨부합니다.
3. 로그의 `[report] ShaderInsert` 줄을 양식에 붙여 넣습니다.
4. 셰이더팩, 리소스팩(서버 팩이면 서버 주소), 무엇이 어떻게 보이는지 적고, 가능하면 스크린샷을 붙입니다.

개발자가 요청하면 설정 파일에서 `logPipelines=true`로 바꾸거나 `dumpSources=<파이프라인 이름>`을 적고
다시 실행한 로그와 `.minecraft/shaderinsert-dump/` 폴더를 보내 주세요. 분석이 끝나면 원래 값으로 되돌리면 됩니다.

## 개발

구조와 설계, 검증 현황은 [docs/design-b.md](docs/design-b.md)와 [docs/STATUS.md](docs/STATUS.md)에 있습니다.

```powershell
.\gradlew.bat build
.\gradlew.bat runClient
```

## 라이선스

[GNU Lesser General Public License v3.0](COPYING.LESSER)(LGPL-3.0-only)을 따릅니다.
LGPL-3.0은 [GNU General Public License v3.0](COPYING)에 추가 허가를 덧붙인 라이선스이므로 두 원문을 함께 둡니다.
이 모드를 모드팩에 넣거나 다른 모드에서 연동하는 것은 자유롭고, 이 모드 자체를 고쳐서 배포하면 고친 소스를 같은 라이선스로 공개해야 합니다.
