#!/bin/bash
# 배포용 서명 키를 처음 한 번만 만든다. 이미 있으면 절대 덮어쓰지 않는다.
# 키가 바뀌면 기존 앱을 지워야 새 버전을 설치할 수 있고, 그때 폰의 일기가 모두 사라지기 때문이다.
# 종료 코드: 0 생성, 1 실패, 2 환경 누락, 3 이미 있음
set -u
. "$(dirname "$0")/env.sh"

if [ -d "$KEY_DIR" ] && [ -n "$(ls -A "$KEY_DIR" 2>/dev/null)" ]; then
  echo "이미 서명 키 폴더가 있어 만들지 않았습니다: $KEY_DIR"
  exit 3
fi
JAVA_HOME="$(find_jdk)" || { echo "JDK 17 이상이 없습니다." >&2; exit 2; }
keytool="$JAVA_HOME/bin/keytool"

umask 077
mkdir -p "$(dirname "$KEY_DIR")"
# 중간에 실패해도 반쪽짜리 키가 남지 않도록 임시 폴더에서 완성한 뒤 옮긴다.
tmp="$(mktemp -d "$KEY_DIR.tmp.XXXXXX")" || exit 1
trap 'rm -rf "$tmp"' EXIT

DIARY_STOREPASS="$(openssl rand -hex 24)" || exit 1
export DIARY_STOREPASS
"$keytool" -genkeypair -keystore "$tmp/diary.p12" -storetype PKCS12 -alias diary \
  -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=Diary App" \
  -storepass:env DIARY_STOREPASS || { echo "키를 만들지 못했습니다."; exit 1; }

"$keytool" -J-Duser.language=en -list -v -keystore "$tmp/diary.p12" -alias diary \
  -storepass:env DIARY_STOREPASS | sed -n 's/^[[:space:]]*SHA256: *//p' | head -1 >"$tmp/fingerprint.txt"
[ -s "$tmp/fingerprint.txt" ] || { echo "키 지문을 읽지 못했습니다."; exit 1; }

cat >"$tmp/keystore.properties" <<EOF
storeFile=$KEY_DIR/diary.p12
storePassword=$DIARY_STOREPASS
keyAlias=diary
keyPassword=$DIARY_STOREPASS
EOF

[ ! -d "$KEY_DIR" ] || rmdir "$KEY_DIR" || exit 1
mv "$tmp" "$KEY_DIR" || exit 1
trap - EXIT
echo "서명 키를 만들었습니다: $KEY_DIR"
echo "이 폴더를 통째로 USB나 비밀번호 관리자 등 안전한 곳에 복사해 두세요. 잃어버리면 앱을 업데이트할 수 없습니다."
