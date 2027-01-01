#!/bin/bash
# 사용법: build.sh check | release
#   check    단위 테스트 + lint + 디버그 APK. 기능을 하나 끝낼 때마다 쓴다.
#   release  단위 테스트 + 서명된 APK + 서명 키·권한 확인 후 dist/에 복사한다.
# 종료 코드: 0 성공, 1 빌드·테스트·검사 실패, 2 환경이나 서명 키 누락, 64 사용법 오류
set -u
. "$(dirname "$0")/env.sh"

mode="${1:-}"
case "$mode" in check|release) ;; *) echo "사용법: build.sh check | release" >&2; exit 64 ;; esac

use_toolchain || exit 2
[ -x "$APP_DIR/gradlew" ] || { echo "앱 프로젝트가 없습니다: $APP_DIR" >&2; exit 2; }
if [ "$mode" = release ]; then
  { [ -f "$KEY_PROPS" ] && [ -s "$KEY_FINGERPRINT" ]; } || {
    echo "서명 키가 없습니다. 이미 배포한 적이 있으면 새로 만들지 말고 기존 키를 $KEY_DIR 에 되돌려 놓으세요." >&2
    exit 2
  }
fi

mkdir -p "$LOG_DIR"
log="$LOG_DIR/$(date +%Y%m%d-%H%M%S)-$mode.log"

run_gradle() {
  echo "실행: gradlew $*"
  if (cd "$APP_DIR" && ./gradlew --console=plain "$@") >>"$log" 2>&1; then return 0; fi
  echo "실패. 전체 로그: $log"
  grep -nE '^e: |error:|FAILED|What went wrong|Caused by|Lint found' "$log" | head -40
  echo "--- 로그 마지막 30줄 ---"
  tail -30 "$log"
  return 1
}

check_permissions() {
  # 라이브러리가 몰래 추가한 권한도 잡으려고 소스가 아니라 완성된 APK를 검사한다.
  local aapt perms bad
  aapt="$(sdk_tool aapt2)" || { echo "aapt2가 없어 권한을 확인하지 못했습니다." >&2; return 1; }
  perms="$("$aapt" dump permissions "$1")" || { echo "APK 권한을 읽지 못했습니다." >&2; return 1; }
  perms="$(printf '%s\n' "$perms" | sed -n "s/^uses-permission[^:]*: name='\([^']*\)'.*/\1/p" | sort -u)"
  echo "APK 권한: $(printf '%s' "${perms:-없음}" | tr '\n' ' ')"
  bad="$(printf '%s\n' "$perms" | grep -E '^android\.permission\.(INTERNET|(READ|WRITE|MANAGE)_EXTERNAL_STORAGE)$')"
  [ -z "$bad" ] || { echo "금지된 권한이 들어 있습니다: $(printf '%s' "$bad" | tr '\n' ' ')"; return 1; }
}

report_tests() {
  # 실행한 테스트 수를 보여준다. 0개면 통과로 보지 않는다.
  local dir="$APP_DIR/app/build/test-results/testDebugUnitTest" total skipped
  total="$(cat "$dir"/*.xml 2>/dev/null | grep -c '<testcase ')"
  skipped="$(cat "$dir"/*.xml 2>/dev/null | grep -c '<skipped')"
  echo "테스트: ${total}개 실행, 건너뜀 ${skipped}개"
  [ "$total" -gt 0 ] || { echo "실행된 테스트가 없습니다."; return 1; }
}

# --rerun은 바로 앞의 작업에만 적용된다. 없으면 코드가 그대로일 때 Gradle이 이전 결과를 재사용해
# 가끔 실패하는 테스트를 놓치고, 다시 확인한 것처럼 보인다.
if [ "$mode" = check ]; then
  run_gradle testDebugUnitTest --rerun lintDebug assembleDebug || exit 1
  apk="$(ls -t "$APP_DIR"/app/build/outputs/apk/debug/*.apk 2>/dev/null | head -1)"
  [ -n "$apk" ] || { echo "디버그 APK를 찾지 못했습니다."; exit 1; }
  report_tests || exit 1
  check_permissions "$apk" || exit 1
  echo "성공: $apk"
  exit 0
fi

# 이전 빌드의 APK를 새 결과로 착각하지 않도록 빌드 출력만 먼저 비운다.
rm -f "$APP_DIR"/app/build/outputs/apk/release/*.apk
run_gradle testDebugUnitTest --rerun assembleRelease "-PdiarySigningProperties=$KEY_PROPS" || exit 1
apk="$(ls -t "$APP_DIR"/app/build/outputs/apk/release/*.apk 2>/dev/null | head -1)"
[ -n "$apk" ] || { echo "배포용 APK를 찾지 못했습니다."; exit 1; }
report_tests || exit 1
check_permissions "$apk" || exit 1

signer="$(sdk_tool apksigner)" || { echo "apksigner가 없어 서명을 확인하지 못했습니다." >&2; exit 1; }
certs="$("$signer" verify --print-certs "$apk" 2>&1)" || { echo "APK 서명이 올바르지 않습니다."; echo "$certs"; exit 1; }
actual="$(printf '%s\n' "$certs" | sed -n 's/.*certificate SHA-256 digest: *\([0-9a-fA-F]*\).*/\1/p' | head -1 | tr 'A-F' 'a-f')"
expected="$(tr -d ':[:space:]' <"$KEY_FINGERPRINT" | tr 'A-F' 'a-f')"
if [ -z "$actual" ] || [ "$actual" != "$expected" ]; then
  echo "서명 키가 처음 만든 키와 다릅니다. 이 APK로는 기존 앱을 업데이트할 수 없습니다."
  echo "기대: $expected / 실제: ${actual:-읽지 못함}"
  exit 1
fi

badging="$("$(sdk_tool aapt2)" dump badging "$apk" | head -1)"
name="$(printf '%s' "$badging" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
code="$(printf '%s' "$badging" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p")"
[ -n "$name" ] && [ -n "$code" ] || { echo "APK 버전을 읽지 못했습니다."; exit 1; }
mkdir -p "$DIST_DIR"
out="$DIST_DIR/diary-$name-$code.apk"
cp "$apk" "$out" || exit 1
echo "성공: $out"
echo "서명 키 확인: 일치"
