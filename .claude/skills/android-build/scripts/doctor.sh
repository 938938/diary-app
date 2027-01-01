#!/bin/bash
# 빌드 환경을 점검만 한다. 아무것도 설치하거나 바꾸지 않는다.
# 종료 코드: 0 빌드 가능, 2 필수 항목 누락
set -u
. "$(dirname "$0")/env.sh"

missing=0
ok()   { echo "[있음] $1"; }
need() { echo "[없음] $1"; missing=1; }
info() { echo "[참고] $1"; }

if jdk="$(find_jdk)"; then ok "JDK $(jdk_major "$jdk") - $jdk"; else need "JDK 17 이상"; fi

if sdk="$(find_sdk)"; then
  ok "Android SDK - $sdk"
  platforms="$(ls "$sdk/platforms" 2>/dev/null | tr '\n' ' ')"
  tools="$(ls "$sdk/build-tools" 2>/dev/null | tr '\n' ' ')"
  [ -n "$platforms" ] && ok "플랫폼: $platforms" || need "SDK 플랫폼(platforms)"
  [ -n "$tools" ] && ok "빌드 도구: $tools" || need "빌드 도구(build-tools)"
  [ -x "$sdk/platform-tools/adb" ] && ok "adb" || need "platform-tools(adb)"
  [ -s "$sdk/licenses/android-sdk-license" ] && ok "SDK 라이선스 동의 기록" || need "SDK 라이선스 동의"
else
  need "Android SDK (플랫폼, 빌드 도구, adb, 라이선스 동의 포함)"
fi

if [ -x "$APP_DIR/gradlew" ]; then ok "앱 프로젝트 - $APP_DIR"; else info "앱 프로젝트가 아직 없음 - $APP_DIR"; fi
if [ -f "$KEY_PROPS" ]; then ok "서명 키 - $KEY_DIR"; else info "서명 키가 아직 없음 (배포용 APK를 만들 때 필요)"; fi
info "디스크 여유: $(df -h "$HOME" | awk 'NR==2 {print $4}')"

if [ -n "${sdk:-}" ] && [ -x "$sdk/platform-tools/adb" ]; then
  count="$("$sdk/platform-tools/adb" devices 2>/dev/null | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')"
  info "연결된 기기: ${count}대"
fi

[ "$missing" -eq 0 ] && { echo "결과: 빌드할 수 있습니다."; exit 0; }
echo "결과: 없는 항목을 설치해야 빌드할 수 있습니다."
exit 2
