---
description: yhlee.cloud 공개 GitHub 저장소 보안·개인정보 보호 및 Git 커밋/푸시 체크리스트
---

# yhlee.cloud Git & Public Repository Security Rules

이 워크스페이스는 공개 GitHub 저장소(`bulldak02/yhlee.cloud`, `main`)와 연동되어 있습니다.
**`git add` / `git commit` / `git push`, `README.md` 인수인계 작성, `docker-compose.yml`·CI 워크플로 수정 시 반드시 아래 규칙을 준수합니다.**

## 1. 절대 커밋·기록 금지 항목
- **시크릿·자격증명**: 모든 `.env` (`**/.env`, `**/.env.*`, 단 `.env.example` 제외), API 키(`GEMINI_API_KEY`, `VWORLD_API_KEY` 등), `SSO_INTERNAL_SECRET`, `SECRET_KEY`, `APK_DEPLOY_TOKEN`, `RSPAMD_CONTROLLER_PASSWORD`, 비밀번호 해시(`{SHA512-CRYPT}`, PBKDF2), `webmail/rspamd/local.d/worker-controller.inc`, `webmail/initial_users.txt`
- **서명 키·인증서**: `*.keystore`, `*.jks`, `.keystore_pass`, `keystore.properties`, `local.properties`, `*.pem`, `*.key`, `*.crt`, `*.p12`, `*.pfx`
- **운영 데이터·개인정보**: `**/data/`, `*.db*`, `*.sqlite*`, `**/dovecot-users`, `**/pending-users.json`, `**/user-profiles.json`, `**/push-tokens.json`, `**/read-receipts.json`, `**/backup/`, `*.log`, `*.plist`
- **빌드 산출물·대용량/개인 파일**: `*.apk`, `delivery-rider-android/out/`, `delivery-ledger-android/out/`, `tube-player-android/out/`, `arcade-web/roms/`, `arcade-web/roms-external/`, `arcade-web/media/`, `docker_http/htdocs/files/*.pdf`, 루트 `/*.txt`, `discord-bot/`, `mac-migration/`
- **웹 컨테이너 마운트 주의**: `tube-player-android/out/`은 `tube-web` 컨테이너(`/app/apk:ro`)에 마운트되므로 `out/` 내부에 `release.keystore`나 `.keystore_pass`를 절대 남기지 않습니다.

## 2. 문서·HTML·설정에 남기지 말아야 할 정보 (마스킹 규칙)
- **로컬 OS 계정명·절대경로 금지**: 코드·HTML·`README.md`·`docker-compose.yml`에 개인 홈 경로(`/Users/<계정명>/...`, `C:\Users\...`, `E:\...`)나 외장 드라이브 경로(`/Volumes/...`)를 직접 쓰지 말고 `<project-root>`, `<external-ssd>`, `<local-docs>` 또는 상대 경로를 사용합니다.
- **호스트 종속 볼륨 경로는 루트 `.env`로 분리**: 예) `arcade-web` 외장 롬 경로는 루트 `.env`(미추적)의 `ARCADE_EXTERNAL_ROMS_DIR`로 주입하고 `docker-compose.yml`에는 변수만 둡니다.
- **실제 공인/내부 IP·공유기 포트포워딩 상세 금지**: 문서에 홈서버 공인 IP나 사설 LAN IP(`192.168.x.x`)를 직접 적지 말고 `<PUBLIC_IP>`, `<LAN_HOST_IP>`로 표기합니다.
- **실제 타 사용자 계정명·개인정보 금지**: 테스트/검증 로그를 문서에 남길 때 실제 일반 사용자 ID, 전화번호, 실거주지/상세 주소가 포함되지 않도록 `<user>`, `010-1234-5678` 같은 플레이스홀더로 대체합니다.
- **프리뷰 스크린샷 주의**: 로그인/소개용 PNG 추가 시 실제 이메일·수익·전화번호·민감한 거주지 지도가 노출되지 않도록 목업 데이터·일반 지역 지도를 사용합니다.

## 3. Git 커밋 · 푸시 전 필수 점검 절차
1. `git status -s`로 추적 예정 파일에 `.env`, `user-profiles.json`, 키스토어, DB, APK, `out/`, 개인 파일이 섞이지 않았는지 확인합니다.
2. `git diff --staged`에서 실제 키·토큰·패스워드·로컬 홈 경로·공인/내부 IP·전화번호가 포함되지 않았는지 확인합니다.
3. 커밋 이메일이 GitHub noreply(`bulldak02@users.noreply.github.com`)인지 확인합니다(`git config user.email`).
4. **신규 개인정보/상태 파일 추가 시**: 컨테이너 볼륨이나 로컬 디렉터리에 새 JSON/DB/키 파일을 추가하면 같은 작업에서 루트 `.gitignore`에도 방어 패턴을 함께 추가합니다.

## 4. CI/CD 및 Android APK 배포 참고
- `.github/workflows/android-release.yml`은 서명된 APK를 `https://delivery.yhlee.cloud/api/webhook/apk/publish`로 직접 배포합니다.
- 공개 저장소에 APK가 자동 업로드되지 않도록 GitHub Release 백업 단계는 `vars.PUBLISH_GITHUB_RELEASE == 'true'` 옵트인으로 제한되어 있습니다(필요 시 GitHub Repository Variables에서만 활성화).
- `android-release.yml` 응답 로그(`cat /tmp/pub_resp.json`)에 토큰이나 민감정보가 출력되지 않도록 게시 API 응답 스키마를 유지합니다.

## 5. 인수인계 기록
- 작업 완료 및 검증 후 `webmail/README.md`의 `Next AI Note` 최상단에 변경·검증 요약을 남깁니다(민감정보·로컬 절대경로·실IP 제외).
