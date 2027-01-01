#!/bin/bash
# 공개 저장소에 올리기 전에 커밋된 내용 전체(지난 커밋 포함)를 검사한다. 아무것도 바꾸지 않는다.
# 종료 코드: 0 이상 없음, 1 올리면 안 되는 내용 발견
set -u
cd "$(git rev-parse --show-toplevel)" || exit 1
self=".claude/skills/diary-app-orchestrator/scripts/check-public.sh"
found=0
report() { echo "[발견] $1"; printf '%s\n' "$2" | head -10; found=1; }

mails="$(git log --all --format='%ae%n%ce' | sort -u | grep -vE '@users\.noreply\.github\.com$|^noreply@')"
[ -z "$mails" ] || report "커밋에 실제 이메일이 남아 있음" "$(printf '%s\n' "$mails" | sed 's/^\(..\)[^@]*/\1***/')"

names="$(git log --all --name-only --format= | sort -u | grep -E '\.(p12|jks|keystore|pem|key|apk|db)$|(^|/)(keystore\.properties|local\.properties|\.env[^/]*|settings\.local\.json)$|^_workspace/|일기백업')"
[ -z "$names" ] || report "올리면 안 되는 파일" "$names"

# 내용이 그대로 출력되지 않도록 위치만 보여준다.
pattern='/Users/[A-Za-z0-9._-]+|-----BEGIN [A-Z ]*PRIVATE KEY|gh[opsu]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-ant-[A-Za-z0-9-]{10,}|AIza[0-9A-Za-z_-]{30,}|[A-Za-z0-9._%+-]+@(gmail|naver|daum|hanmail|kakao|icloud|outlook|hotmail)\.[a-z.]+|(storePassword|keyPassword)[[:space:]]*=[[:space:]]*"?[A-Za-z0-9]{8,}'
for rev in $(git rev-list --all); do
  hits="$(git grep -I -n -o -E "$pattern" "$rev" -- . ":(exclude)$self" 2>/dev/null | cut -d: -f1-3 | sort -u)"
  [ -z "$hits" ] || report "개인 경로, 이메일, 비밀값으로 보이는 내용 (커밋:파일:줄)" "$hits"
done

[ "$found" -eq 0 ] && { echo "이상 없음: 커밋 $(git rev-list --all --count)개 검사"; exit 0; }
echo "위 항목을 해결하기 전에는 올리지 않는다."
exit 1
