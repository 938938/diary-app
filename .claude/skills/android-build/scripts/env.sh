#!/bin/bash
# 다른 스크립트가 source로 읽는 공통 설정. macOS 기본 bash 3.2에서 동작해야 한다.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../../../.." && pwd)"
APP_DIR="${DIARY_APP_DIR:-$PROJECT_ROOT/diary-app}"
DIST_DIR="${DIARY_DIST_DIR:-$PROJECT_ROOT/dist}"
LOG_DIR="${DIARY_LOG_DIR:-$PROJECT_ROOT/_workspace/build-logs}"
# 서명 키는 프로젝트 밖에 둔다. 폴더를 지우거나 공유해도 키가 함께 사라지거나 새지 않는다.
KEY_DIR="${DIARY_KEY_DIR:-$HOME/.diary-app-signing}"
KEY_PROPS="$KEY_DIR/keystore.properties"
KEY_FINGERPRINT="$KEY_DIR/fingerprint.txt"

jdk_major() {
  # $1: JDK 홈. release 파일에서 주 버전을 읽는다. 1.8은 8로 바꾼다.
  [ -x "$1/bin/java" ] && [ -f "$1/release" ] || return 1
  sed -n 's/^JAVA_VERSION="\([^"]*\)".*/\1/p' "$1/release" | sed 's/^1\.//' | cut -d. -f1
}

find_jdk() {
  # 17, 21 순으로 찾고, 없으면 17 이상인 아무 JDK나 쓴다.
  local want home major fallback=""
  for want in 17 21 any; do
    for home in "${JAVA_HOME:-}" \
      /opt/homebrew/opt/openjdk@*/libexec/openjdk.jdk/Contents/Home \
      /usr/local/opt/openjdk@*/libexec/openjdk.jdk/Contents/Home \
      /Library/Java/JavaVirtualMachines/*/Contents/Home \
      "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home \
      "/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
      [ -n "$home" ] || continue
      major="$(jdk_major "$home")" || continue
      case "$major" in ''|*[!0-9]*) continue ;; esac
      if [ "$want" = any ]; then
        [ "$major" -ge 17 ] && { echo "$home"; return 0; }
      elif [ "$major" = "$want" ]; then
        echo "$home"; return 0
      fi
    done
  done
  return 1
}

find_sdk() {
  local dir
  for dir in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" \
    "$HOME/Library/Android/sdk" /opt/homebrew/share/android-commandlinetools; do
    [ -n "$dir" ] && [ -d "$dir/platforms" ] && { echo "$dir"; return 0; }
  done
  return 1
}

sdk_tool() {
  # $1: aapt2, apksigner 등. 설치된 build-tools 가운데 가장 높은 버전을 쓴다.
  local found
  found="$(ls -d "$ANDROID_HOME"/build-tools/*/"$1" 2>/dev/null | sort -V | tail -1)"
  [ -n "$found" ] && echo "$found"
}

use_toolchain() {
  JAVA_HOME="$(find_jdk)" || { echo "JDK 17 이상이 없습니다. doctor.sh로 확인하세요." >&2; return 2; }
  ANDROID_HOME="$(find_sdk)" || { echo "Android SDK가 없습니다. doctor.sh로 확인하세요." >&2; return 2; }
  export JAVA_HOME ANDROID_HOME
  export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
}
