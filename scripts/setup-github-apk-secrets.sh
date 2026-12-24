#!/usr/bin/env bash
# GitHub Actions 자동 서명 APK 빌드용 5개 시크릿 안전 등록 도우미
# - 비밀번호·키스토어를 화면이나 로그에 절대 출력하지 않고,
#   gh CLI가 로그인되어 있으면 자동 업로드, 아니면 클립보드(pbcopy)에 하나씩 복사해 줍니다.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
REPO="bulldak02/yhlee.cloud"

RIDER_KS="$ROOT_DIR/delivery-rider-android/release.keystore"
RIDER_PW="$ROOT_DIR/delivery-rider-android/.keystore_pass"
LEDGER_KS="$ROOT_DIR/delivery-ledger-android/release.keystore"
LEDGER_PW="$ROOT_DIR/delivery-ledger-android/.keystore_pass"
ENV_FILE="$ROOT_DIR/delivery-earnings/.env"

for f in "$RIDER_KS" "$RIDER_PW" "$LEDGER_KS" "$LEDGER_PW" "$ENV_FILE"; do
  if [ ! -f "$f" ]; then
    echo "❌ 필수 로컬 파일이 없습니다: $f" >&2
    exit 1
  fi
done

APK_DEPLOY_TOKEN="$(grep -E '^APK_DEPLOY_TOKEN=' "$ENV_FILE" | head -n1 | cut -d= -f2- | tr -d '\r\n')"
if [ -z "$APK_DEPLOY_TOKEN" ]; then
  echo "❌ $ENV_FILE 안에 APK_DEPLOY_TOKEN이 없습니다." >&2
  exit 1
fi

RIDER_KS_B64="$(base64 < "$RIDER_KS" | tr -d '\r\n')"
RIDER_PASS="$(tr -d '\r\n' < "$RIDER_PW")"
LEDGER_KS_B64="$(base64 < "$LEDGER_KS" | tr -d '\r\n')"
LEDGER_PASS="$(tr -d '\r\n' < "$LEDGER_PW")"

if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  echo "🔐 gh CLI로 $REPO GitHub Actions Secrets 5개를 자동 등록합니다..."
  printf '%s' "$APK_DEPLOY_TOKEN" | gh secret set APK_DEPLOY_TOKEN -R "$REPO"
  printf '%s' "$RIDER_KS_B64"     | gh secret set RIDER_KEYSTORE_B64 -R "$REPO"
  printf '%s' "$RIDER_PASS"       | gh secret set RIDER_KEYSTORE_PASS -R "$REPO"
  printf '%s' "$LEDGER_KS_B64"    | gh secret set LEDGER_KEYSTORE_B64 -R "$REPO"
  printf '%s' "$LEDGER_PASS"      | gh secret set LEDGER_KEYSTORE_PASS -R "$REPO"
  echo "✅ 5개 GitHub Actions Secrets 등록 완료!"
  exit 0
fi

echo "📋 gh CLI가 없어 macOS 클립보드(pbcopy) 모드로 진행합니다."
echo "   GitHub 웹 페이지: https://github.com/$REPO/settings/secrets/actions"
echo "   ('New repository secret' 클릭 후 Name 입력, Secret 칸에 ⌘V 붙여넣기)"
echo ""
if command -v open >/dev/null 2>&1; then
  open "https://github.com/$REPO/settings/secrets/actions"
fi

copy_step() {
  local name="$1"
  local value="$2"
  printf '%s' "$value" | pbcopy
  echo "▶ [$name] 값을 클립보드에 복사했습니다 (화면 미출력)."
  read -r -p "   GitHub에 붙여넣고 저장한 뒤 Enter를 누르세요... " _
}

copy_step "APK_DEPLOY_TOKEN"     "$APK_DEPLOY_TOKEN"
copy_step "RIDER_KEYSTORE_B64"   "$RIDER_KS_B64"
copy_step "RIDER_KEYSTORE_PASS"  "$RIDER_PASS"
copy_step "LEDGER_KEYSTORE_B64"  "$LEDGER_KS_B64"
copy_step "LEDGER_KEYSTORE_PASS" "$LEDGER_PASS"

printf '' | pbcopy
echo ""
echo "✅ 5개 시크릿 복사 완료 및 클립보드 초기화 완료!"
echo "   이제 GitHub Actions 탭에서 'Run workflow'를 누르거나 main에 푸시하면 자동 빌드·배포됩니다."
