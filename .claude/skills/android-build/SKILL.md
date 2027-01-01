---
name: android-build
description: "일기 앱의 빌드 환경 점검, 테스트 실행, APK 생성, 서명 키 관리, 폰 설치를 스크립트로 처리한다. '빌드해줘', 'APK 뽑아줘', '폰에 설치해줘', '빌드가 왜 안 돼', '빌드 환경 확인해줘'에 사용한다. 기능 추가나 버그 수정처럼 코드를 바꾸는 요청은 diary-app-orchestrator가 맡는다."
---

# 일기 앱 빌드

프로젝트 루트에서 아래 스크립트를 실행한다. JDK와 SDK 위치는 스크립트가 스스로 찾으므로 `JAVA_HOME`을 바꾸지 않아도 된다. 이 Mac의 기본 Java는 11이라 `gradlew`를 직접 부르면 실패할 수 있다.

| 목적 | 명령 |
| --- | --- |
| 환경 점검(읽기만 함) | `.claude/skills/android-build/scripts/doctor.sh` |
| 테스트 + lint + 디버그 APK | `.claude/skills/android-build/scripts/build.sh check` |
| 배포용 APK | `.claude/skills/android-build/scripts/build.sh release` |
| 서명 키 만들기(최초 1회) | `.claude/skills/android-build/scripts/make-keystore.sh` |
| USB로 연결한 폰에 설치 | `.claude/skills/android-build/scripts/install.sh <APK>` |

- 종료 코드 0은 성공, 1은 빌드·테스트·검사 실패, 2는 환경이나 기기 문제다. 2는 코드를 고쳐서 해결할 수 없으므로 리더에게 알린다.
- 첫 빌드는 라이브러리를 내려받아 오래 걸린다. 백그라운드로 실행하고 완료 알림을 기다린다.
- 테스트는 코드가 그대로여도 매번 다시 실행하고 실행한 개수를 보여준다. 가끔 실패하는 테스트가 의심되면 여러 번 실행한다.
- 전체 로그는 `_workspace/build-logs/`에, 배포용 APK는 `dist/`에 남는다.
- 이 Mac은 메모리가 8GB다. 에뮬레이터보다 실제 폰으로 확인하고, `gradle.properties`의 `org.gradle.jvmargs`는 `-Xmx2g` 안팎으로 둔다.

## 환경이 없을 때

`doctor.sh`가 2로 끝나면 빠진 항목과 아래 명령을 사용자에게 보여주고, **설치와 SDK 라이선스 동의를 허락받은 뒤에** 실행한다. 라이선스는 사용자가 동의하는 계약이므로 대신 결정하지 않는다.

```sh
brew install openjdk@17
brew install --cask android-commandlinetools
SDK="$HOME/Library/Android/sdk"; mkdir -p "$SDK"
android --no-metrics --sdk="$SDK" sdk list --all     # 옵션이 다르면 `android sdk list --help`로 확인
android --no-metrics --sdk="$SDK" sdk install platform-tools platforms/android-<N> build-tools/<버전>
ls "$SDK/licenses"                                   # 동의 기록 확인
```

- `<N>`과 버전은 목록에서 확인한 안정 버전으로 채운다. 기억에 의존하면 이미 낡은 버전을 고르기 쉽다. `beta`, `rc`, `canary`는 쓰지 않는다.
- `sdkmanager`는 폐기되어 Android CLI(`android`)로 연결된다. 이 도구는 **묻지 않고** 설치한 패키지의 라이선스에 동의한 것으로 기록한다. 사용자는 기본 Android SDK 라이선스(`android-sdk-license`)만 허락했으므로, 시스템 이미지나 시험판처럼 다른 라이선스가 붙을 수 있는 패키지는 설치 전에 허락을 받는다.
- 이 도구는 기본으로 사용 통계를 구글에 보낸다. 사용자에게 거절하기로 했으므로 `--no-metrics`를 붙인다. `~/.androidrc`에도 같은 설정이 있다.

## 서명 키

안드로이드는 처음 설치한 앱과 서명 키가 같은 APK만 업데이트로 받아들인다. 키를 잃거나 바꾸면 앱을 지우고 다시 깔아야 하고, 이때 폰의 일기가 모두 사라진다.

- 키는 프로젝트 밖 `~/.diary-app-signing/`에 있다. 내용을 출력하거나 프로젝트로 복사하지 않는다.
- `make-keystore.sh`는 키가 이미 있으면 3으로 끝난다. 이때 기존 폴더를 옮기거나 지워서 우회하지 않는다.
- 키를 만든 뒤에는 폴더를 안전한 곳에 복사해 두라고 사용자에게 알린다.
- `build.sh release`가 지문 불일치로 실패하면 배포를 멈추고 원인을 보고한다.

## 폰에 설치

- 일기가 들어 있는 폰에서는 `adb uninstall`이나 `pm clear`를 실행하지 않는다. 일기가 지워진다.
- USB 디버깅을 쓰지 않는 사용자에게는 `dist/`의 APK를 폰으로 옮겨 파일 앱에서 여는 방법과 "출처를 알 수 없는 앱 설치" 허용을 안내한다.
- 삼성 갤럭시는 "보안 위험 자동 차단"(설정 → 보안 및 개인정보 보호)이 켜져 있으면 파일로 받은 APK 설치와 USB로 보내는 명령을 막을 수 있다. 설치가 막혔을 때만 잠시 끄고, **설치가 끝나면 다시 켜라고** 안내한다. ([삼성 안내](https://www.samsung.com/au/support/mobile-devices/protect-your-galaxy-device-with-the-new-auto-blocker-feature/))
- 디버그 APK는 앱 ID 끝에 `.debug`가 붙어 실제로 쓰는 앱과 따로 설치된다. 시험은 디버그 앱으로 한다.
