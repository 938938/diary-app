#!/bin/bash
# 사용법: install.sh <APK 경로>
# USB로 연결한 폰에 설치한다. 기존 데이터를 유지하는 업데이트 설치만 하고, 앱을 지우지 않는다.
# 종료 코드: 0 설치, 1 설치 실패, 2 환경·기기 문제, 64 사용법 오류
set -u
. "$(dirname "$0")/env.sh"

apk="${1:-}"
[ -f "$apk" ] || { echo "사용법: install.sh <APK 경로>" >&2; exit 64; }
use_toolchain || exit 2
adb="$ANDROID_HOME/platform-tools/adb"
[ -x "$adb" ] || { echo "adb가 없습니다." >&2; exit 2; }

list="$("$adb" devices | awk 'NR>1 && NF>=2 {print $1, $2}')"
ready="$(printf '%s\n' "$list" | awk '$2=="device"' | wc -l | tr -d ' ')"
if printf '%s\n' "$list" | grep -q ' unauthorized$'; then
  echo "폰 화면에서 'USB 디버깅 허용'을 눌러 주세요."
fi
if [ "$ready" != 1 ]; then
  echo "설치할 수 있는 기기가 ${ready}대입니다. 한 대만 연결해 주세요."
  exit 2
fi

out="$("$adb" install -r "$apk" 2>&1)"; code=$?
echo "$out"
if [ $code -ne 0 ] || ! printf '%s' "$out" | grep -q Success; then
  case "$out" in
    *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
      echo "폰에 설치된 앱과 서명 키가 다릅니다. 앱을 지우면 일기가 모두 사라지므로 지우기 전에 반드시 앱에서 백업하세요." ;;
    *INSTALL_FAILED_VERSION_DOWNGRADE*)
      echo "폰에 더 높은 버전이 있습니다. versionCode를 올려 다시 빌드하세요." ;;
  esac
  exit 1
fi
echo "설치했습니다."
