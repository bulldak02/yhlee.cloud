# yhlee.cloud 웹메일

Flask 기반 웹메일 클라이언트입니다. 메일 서버는 같은 `mailnet` 네트워크의
Dovecot(IMAP)과 Sendmail(SMTP) 컨테이너를 사용하고, 외부 HTTPS는 Caddy가
TLS를 종료한 뒤 내부 HTTP로 전달합니다.

- 웹메일(메인 HTTPS): <https://mail.yhlee.cloud/> · <https://mail.yhlee.cloud:8082/>
- 관리자 페이지: <https://mail.yhlee.cloud/admin>
- 정적 홈페이지(웹서비스): <https://yhlee.cloud/> · <https://www.yhlee.cloud/>
- 스택: Flask 3.1, Gunicorn, Caddy 2(자동 TLS), Rspamd 3.8 + Dovecot Sieve, passlib(SHA512-CRYPT), Dovecot passwd-file, Pending Users JSON

> 현재 공유기에 443 포워딩이 없어 **외부에서는 `https://mail.yhlee.cloud:8082/`로 접속**한다.
> 443을 열면 위의 표준 주소를 그대로 쓸 수 있다. 아래 "네트워크·방화벽 요구사항" 참고.

---

## 📌 계정(ID) 생성 및 관리 구조

### 1. 계정 및 대기자 파일 위치
- **방식**: Dovecot `passwd-file` 방식 + 관리자 승인 대기 JSON
- **파일 경로**:
  - **활성 계정 파일 (`USERS_FILE`)**:
    - `webmail` 컨테이너: `/var/mail/dovecot-users`
    - `dovecot` 컨테이너: `/var/spool/mail/dovecot-users` (심볼릭 링크 `/etc/dovecot/users`와 연결)
  - **가입 승인 대기자 파일 (`PENDING_USERS_FILE`)**:
    - `webmail` 컨테이너: `/var/mail/pending-users.json`
  - **스토리지**: Docker 볼륨 `mailspool` (`/var/mail` ↔ `/var/spool/mail`)을 통해 실시간 공유 및 영구 보존
- **계정 라인 포맷**:
  ```text
  <username>:{SHA512-CRYPT}<hash>:1000:12::/home/vmail/%u
  ```
  - UID: `1000` (vmail), GID: `12` (mail)

### 2. 관리자 권한 (`ADMIN_USERS`)
- 기본 관리자: `yhlee`, `root` (환경변수 `ADMIN_USERS=yhlee,root`로 변경 가능)
- 관리자 권한 보유자는 헤더에 `관리자` 뱃지가 표시되며, 사이드바에 `🛡️ 관리자` 메뉴 및 대기자 수 뱃지가 노출됩니다.
- 일반 사용자가 `/admin`에 접근 시 접근 거부 및 받은편지함으로 리다이렉트됩니다.

### 3. 회원가입 승인제 흐름
```
[사용자] /signup 가입 신청
   ↓
[시스템] 비밀번호 SHA512-CRYPT 해싱 후 /var/mail/pending-users.json 에 'pending' 상태로 저장
   ↓ (dovecot-users 에는 아직 추가되지 않으므로 로그인 불가)
[사용자 로그인 시도] → "관리자의 가입 승인을 대기 중입니다" 안내 표시
   ↓
[관리자] /admin 접속 → '가입 승인 대기 목록'에서 [✅ 승인] 클릭
   ↓
[시스템] dovecot-users에 정식 계정 라인 추가, 메일홈/스풀 생성, pending-users.json에서 제거
   ↓
[사용자] 정상 로그인 및 웹메일 이용 가능
```

---

## 🛠️ 기능 목록

- **계정/보안**: 로그인/로그아웃, 회원가입(관리자 승인제), 관리자 대시보드(`/admin`), 비밀번호 변경, 아이디 저장 쿠키
- **관리자 기능 (`/admin`)**:
  - 통계 카드: 활성 계정 수, 승인 대기자 수, 도메인 정보
  - **가입 승인 대기 관리**: 신청자 목록 확인, [✅ 승인], [❌ 거절]
  - **사용자 계정 관리**: 계정 목록 확인, [🔑 비밀번호 강제 변경/재설정], [🗑️ 계정 삭제] (본인 및 관리자 삭제 방지)
- **메일함**: 받은편지함, 보낸편지함, 임시보관함, 휴지통, 스팸함 (IMAP 연동)
- **메일 목록**: 읽음/안읽음, 중요 표시(별표), 첨부파일 유무(📎) 아이콘, 페이징
- **메일 열람**: HTML/텍스트 뷰 모드 전환, 자동 높이 조절 iframe
- **첨부파일 & 이미지 수신**:
  - 본문 인라인 이미지(`cid:`)의 Base64 Data URI 자동 치환
  - 첨부파일 목록에서 이미지 썸네일 카드, `🔍 미리보기`(새 창), `💾 다운로드` 제공
  - PDF 문서 인라인 미리보기 지원
  - 한글 파일명 RFC 2047 및 RFC 5987 표준 인코딩 지원
- **메일 작성 및 첨부파일 발송**:
  - 네이버 메일 스타일 파일 첨부 바 및 드래그 앤 드롭 영역
  - 다중 파일 선택, 첨부 파일 목록 실시간 표시, 개별 삭제(`✕`), 총 용량 계산 (최대 25MB)
  - `EmailMessage.add_attachment()`를 통한 표준 MIME 멀티파트 메일 생성
  - Sendmail(SMTP:25) 발송 및 IMAP `Sent`(보낸편지함) 자동 보관

---

## 🚀 빌드 · 실행 방법

`mailnet` 네트워크와 `mailspool` 볼륨이 이미 실행 중이어야 합니다.

### 1) 웹메일(Flask) 컨테이너

```powershell
cd "<windows-project-root>\webmail"
docker build -t webmail:v9 .

docker rm -f webmail
docker run -d --name webmail `
  --network mailnet `
  --restart unless-stopped `
  --security-opt no-new-privileges:true `
  --cap-drop ALL --cap-add CHOWN --cap-add DAC_OVERRIDE --cap-add FOWNER `
  -e MAIL_DOMAIN=yhlee.cloud `
  -e IMAP_HOST=dovecot `
  -e SMTP_HOST=sendmail `
  -e USERS_FILE=/var/mail/dovecot-users `
  -e DOVECOT_AUTH_GID=97 `
  -e ADMIN_USERS=yhlee,root `
  -e SECRET_KEY='<32자 이상 무작위 비밀값>' `
  -e SESSION_COOKIE_SECURE=1 `
  -v mailspool:/var/mail `
  webmail:v9
```

웹메일 컨테이너에는 **호스트 포트를 게시하지 않는다.** 외부 노출은 Caddy만
담당하며, 앱은 `mailnet` 내부에서만 접근된다. `SECRET_KEY`는 컨테이너마다
새로 생성한다.

```powershell
python -c "import secrets; print(secrets.token_urlsafe(48))"
```

`SESSION_COOKIE_SECURE=1`이므로 평문 HTTP로는 세션 쿠키가 전송되지 않는다.
로컬에서 HTTP로 디버깅해야 할 때만 임시로 `0`을 쓰고, 끝나면 HTTPS 구성으로
되돌린다.

### 2) HTTPS 역방향 프록시(Caddy)

`caddy/Caddyfile`이 인증서 자동 발급·갱신, HTTP→HTTPS 리다이렉트, 보안 헤더,
`webmail`/`snappymail`/`http` 컨테이너 프록시를 담당한다.

```powershell
docker rm -f caddy
docker run -d --name caddy --network mailnet --restart unless-stopped `
  -p 80:80 -p 8081:80 -p 443:443 -p 8082:443 -p 443:443/udp `
  -v "<windows-project-root>\webmail\caddy\Caddyfile:/etc/caddy/Caddyfile:ro" `
  -v caddy_data:/data -v caddy_config:/config `
  caddy:2-alpine
```

| 호스트 포트 | Caddy 포트 | 용도 |
| --- | --- | --- |
| 80 | 80 | ACME HTTP-01 챌린지 + HTTPS 리다이렉트 |
| 8081 | 80 | 공유기의 기존 `WAN 80 → 8081` 포워딩 경로(같은 HTTP 서버) |
| 443 | 443 | 표준 HTTPS (공유기 443 포워딩 필요) |
| 8082 | 443 | 기존 웹메일 포트를 HTTPS로 유지하는 호환 경로 |

- `caddy_data` 볼륨에 인증서와 ACME 계정 키가 저장된다. 이 볼륨을 지우면
  인증서를 다시 발급받는다(Let's Encrypt 발급 한도 주의).
- `8081` 매핑은 이 호스트의 공유기가 `WAN 80`을 `8081`로 전달하고 있어서
  필요하다. 공유기를 `WAN 80 → 80`으로 바꾸면 `-p 80:80`만으로도 동작한다.
- `8082` 매핑 덕분에 기존 `http://…:8082` 주소를 `https://…:8082`로 바꿔
  그대로 사용할 수 있다. 443 포워딩이 끝나면 `8082` 매핑은 제거해도 된다.

### 3) 보조 웹 컨테이너 (`http` — 포트폴리오 정적 웹/PDF 서버)

```powershell
docker rm -f http
docker run -d --name http --network mailnet --restart unless-stopped `
  --read-only `
  --tmpfs /usr/local/apache2/logs:rw,noexec,nosuid,size=16m `
  --security-opt no-new-privileges:true `
  --cap-drop ALL --cap-add NET_BIND_SERVICE --cap-add SETGID --cap-add SETUID `
  --memory 256m --pids-limit 128 `
  -v "<windows-project-root>\docker_http\htdocs:/usr/local/apache2/htdocs:ro" `
  -v "<windows-project-root>\docker_http\conf\httpd.conf:/usr/local/apache2/conf/httpd.conf:ro" `
  httpd
```

정적 홈페이지(`yhlee.cloud`, `www.yhlee.cloud`)는 호스트에 직접 공개하지 않고 Caddy를 통해서만
HTTPS로 제공한다. `docker_http/conf/httpd.conf`로 디렉터리 리스팅(`mod_autoindex`),
`mod_status`, 비허용 메서드(GET/HEAD 외), 백업/숨김 파일 접근을 차단한다. (SnappyMail은 제거되었으며 `mail.yhlee.cloud`는 Flask 웹메일로 연결됨)

### 4) 네트워크·방화벽 요구사항

- `yhlee.cloud`, `mail.yhlee.cloud`, `www.yhlee.cloud`의 A 레코드가 이 호스트의
  공인 IP를 가리켜야 한다.
- 공유기에서 `WAN 80 → <LAN_HOST_IP>:8081`(현재 구성),
  `WAN 443 → <LAN_HOST_IP>:443`, `WAN 8082 → <LAN_HOST_IP>:8082`가 필요하다.
- **현재 443 포워딩이 없어 외부에서는 `https://yhlee.cloud:8082/`로 접속한다.**
  표준 `https://yhlee.cloud/`를 쓰려면 공유기에 443 포워딩을 추가해야 한다.

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

### 인수인계 기록 규칙 (필수)
- 이 프로젝트를 수정한 작업자는 **검증이 끝난 뒤 반드시 이 섹션을 업데이트**해야 한다.
- 새 항목은 날짜와 순번을 붙여 최상단에 추가하고, 변경 파일·변경 이유·보안/운영 영향·실행한 검증·남은 작업 또는 배포 절차를 기록한다.
- 비밀값, 비밀번호, 액세스 토큰, 실제 사용자 메일 주소, 로컬 OS 절대경로, 공인/내부 IP 등 민감 정보는 이 문서에 절대 기록하지 않는다(상세 Git 체크리스트는 루트 `AGENTS.md` 참고).

### [2027-01-02 #156] 양쪽 Android 퀵 오버레이에 `📷 단속` 후면카메라 제보 아이콘 및 ON/OFF 토글 추가 (`v2.1.56` · `v1.7.57`)
- **변경 파일**: `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,MainActivity.kt}},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 양쪽 안드로이드 앱의 플로팅 퀵 오버레이(자유 배치·묶음 바)에 **`📷 단속`** 후면카메라 제보 아이콘(원탭 제보·측정 중 탭 시 취소·650ms 길게 누르면 직전 제보 취소, 개별 좌표 저장·초기화 포함)과 `🎛️ 퀵 오버레이 설정` 내 ON/OFF 선택 토글(`show_camera`, 기본 ON)을 동일 패리티로 추가.
- **검증**: 양쪽 코드 패리티·OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.56` code 70 / `v1.7.57` code 76) 빌드·게시·DEX 검증.

### [2027-01-02 #155] 배달 대시보드 웹(`?v=20270102a`) 및 양쪽 Android 앱(`v2.1.55` · `v1.7.56`) 연도별 조회·기간 직접 선택 추가
- **변경 파일**: `delivery-earnings/{src/handlers.rs,static/{index.html,styles.css,app.js},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/rider/MainActivity.kt},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/ledger/{MainActivity.kt,LocalLedgerDb.kt}},README.md}`, `webmail/README.md`
- **내용**:
  - 웹(`delivery.yhlee.cloud`): 대시보드 필터 바에 **`올해`** 프리셋과 **연도별 이동(`< [연도 선택] >`)**, 콜·사이클 분석 탭에 `올해` 프리셋을 추가하고 `/api/webhook/dashboard` 목록 상한을 연간 조회에 맞게 확장(`earnings 400`, `fuel/rides 150`, `maint 100`).
  - 양쪽 Android 앱: 홈 필터 바 하단에 **`◀ | 📆 연도 | ▶` + `🗓 기간 선택`** 바를 추가(`PeriodFilter.YEAR` / `CUSTOM_RANGE`, 시작일·종료일 달력 + 빠른 기간 6종 프리셋, 당일 포함 구간 실시간 시급 연동, 로컬 DB `listEarnings` 상한 500건 확장).
- **검증**: `node --check`, `delivery-earnings:arm64` 빌드(`cargo test --release`)·배포(`health=200`, `?v=20270102a`), OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.55` code 69 / `v1.7.56` code 75) 빌드·게시·DEX 검증.

### [2027-01-02 #154] 상단 운행 알림 배너 오늘 총 금액 실시간 표시 (`v2.1.54` · `v1.7.55`) 및 웹 DB 1월 오파밍 5건 정리
- **변경 파일**: `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderRideService.kt,RiderAccessibilityService.kt,RiderFloatingHudService.kt}},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,RideTrackerService.kt,LocalAccessibilityService.kt,FloatingHudService.kt}},README.md}`, `webmail/README.md`
- **내용**:
  - 양쪽 안드로이드 앱의 상단 고정 운행 알림 배너(`RiderRideService`·`RideTrackerService`)에 **`총 XX,XXX원 · 상태 · 운행시간 · 주행거리`**(`BigTextStyle` 포함)를 실시간 표시하도록 추가. 웹앱은 `/api/webhook/today-summary` 기준값 + 배달 완료 즉시 로컬 델타 합산(동기화 완료 시 서버 권위값으로 정합화), 로컬앱은 `LocalLedgerDb.getSummary(today, today)` + 배달 완료 즉시 반영으로 양쪽 모두 무지연·다중 운행 합산·날짜 롤오버 대응.
  - `delivery-earnings/data/earnings.db`에 남아 있던 `2027-01-02~06` 과거 쿠팡 중복 오파밍 4건 및 `2027-01-01` 배민 어제 캐시 오수집 1건(총 5건)을 컨테이너 정지 상태에서 삭제·WAL 체크포인트(`PRAGMA integrity_check=ok`) 후 재기동(실제 `2027-01-01` 쿠팡 26건·`157,249원` 및 `2026-01-01~06` 원본 보존 확인).
- **검증**: 양쪽 코드 패리티·OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.54` code 68 / `v1.7.55` code 74) 빌드·게시·DEX 검증.

### [2027-01-02 #153] 오락실(`arcade.yhlee.cloud`) 초시공영웅전설 2 & 외전 북방밀사(2-CD) 등록 및 EmulatorJS 멀티디스크 버그 수정
- **변경 파일**: `arcade-web/{Dockerfile,src/{catalog.rs,handlers.rs},static/{player.html,player.js},README.md}`, `webmail/README.md`
- **내용**: 외장 M.2 SSD의 `dos/super2_dos/`·`dos/super2sp_dos/` 원본을 `raw_backup/`으로 보관하고 CUE 대소문자 보정·`.iso→.bin` 중복 디스크 정리·CD 이미지/OGG 무압축(`ZIP_STORED`)·최상단 `0_PLAY.BAT`(`/l` 옵션으로 SciTech 모드 분석 스킵)을 적용한 `dos/super2_dos.zip`(`301.98 MB`)·`dos/super2sp_dos.zip`(`455.02 MB`, 2-CD) 생성. 또한 멀티디스크 실행 시 `setupDisksMenu()`가 `this.allSettings` 초기화 전에 호출돼 `Failed to start game`으로 중단되던 EmulatorJS v4.2.3 업스트림 버그를 `Dockerfile`에서 패치하고 캐시 무효화(`player.js?v=9`, `emulator.min.js?v=20270102`, `.js/.css` `no-cache`)를 적용, `catalog.rs` 메타데이터·테스트 및 크롭 타이틀 썸네일 2종 추가.
- **검증**: `zipfile.testzip()`, `node --check`, `cargo test --release`, `arcade-web:arm64` 배포(`924 visible, 194 auto-hidden, 56 BIOS`, `health=200`, 비로그인 `401`, 패치 2건 확인), 실제 `dosbox_pure` WASM(Chrome 헤드리스)으로 두 게임 모두 `C:\0_PLAY.BAT` → SVGA 타이틀·메뉴 진입(`disks=1` / `disks=2`) 실구동 검증 및 `docker builder prune -af`(`13.21 GB` 회수).

### [2027-01-02 #152] 오락실(`arcade.yhlee.cloud`) 영웅전설 2 (PC DOS 한글판) 패키징·등록 및 실구동 검증
- **변경 파일**: `arcade-web/{src/catalog.rs,README.md}`, `webmail/README.md`
- **내용**: 외장 M.2 SSD의 `dos/loh2_kr/` 원본을 `raw_backup/loh2_kr`로 이동 보관하고 `DOSBox-Pure`용 클린 ZIP(`dos/loh2_kr.zip`, `245.96 MB`, `CD/ED2.bin` 무압축 저장으로 WASM O(1) 시크 지원 + `PLAY.BAT`)을 생성. `catalog.rs`에 `loh2_kr` → `영웅전설 2 (PC DOS 한글판)`(`RPG`, `Falcom / 만트라`, `1995`, `dos`) 메타데이터·테스트를 등록하고 인게임 스냅샷 썸네일(`media/snaps/loh2_kr.png`)을 추가.
- **검증**: `unzip -tq`, `cargo test --release` 및 `arcade-web:arm64` 배포(`922 visible, 194 auto-hidden, 56 BIOS`, `health=200`, 비로그인 `401`), 실제 `dosbox_pure` WASM(Chrome 헤드리스)으로 `ED2.cue` `D:` 자동 마운트 → `C:\ED2\ED2.COM` → `서장 평화로운 날` 본편(엘아스타) 진입 실구동 확인.

### [2027-01-01 #151] 조리대기 5분 경과 시 3초 오버레이 알림 팝업 추가 (`v2.1.53` · `v1.7.54`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,RideStateBus.kt,LocalAccessibilityService.kt,RideTrackerService.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,RiderRideStateBus.kt,RiderAccessibilityService.kt,RiderRideService.kt}},README.md}`, `webmail/README.md`
- **내용**: 양쪽 안드로이드 앱에 건별 조리대기 5분(300초) 경과 감지(`currentCookOrderElapsedSec`, `checkCookWaitFiveMinAlert`, 연속 매장 픽업·상태 전환 시 자동 리셋)와 주황색 강조 팝업 `DeliveryEventPopup.showCookWaitAlert()`(**`[조리5분] ⏰ 조리대기 5분 경과`**, 플랫폼·매장명·주문번호 표시, `durationMs = 3_000L` 3초 자동 닫힘, 화면 꺼짐 상태였다면 켠 직후 표시)를 추가.
- **검증**: 양쪽 `DeliveryEventPopup.kt` 패리티 및 OPSEC 점검 후 `main` 푸시, GitHub Actions 양쪽 서명 APK(`v2.1.53` code 67 / `v1.7.54` code 73) 빌드·게시·DEX 검증.

### [2027-01-01 #150] 배달 중 중간 추가 콜 제시금액 합산 누락 및 사이클 건수 불일치 오경보 수정 (`v2.1.52` · `v1.7.53`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,LocalAccessibilityService.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderAccessibilityService.kt}},README.md}`, `webmail/README.md`
- **원인**: 배달 진행 중 쿠팡 상단 미니 콜 배너(`X,XXX원 | X.Xkm 주문 N건`) 포맷이 `extractOfferFeeAndOrders`의 `^...원$` 앵커 및 `stopIdx` 조기 중단에 걸려 파싱되지 않고, 단독 `수락`/`추가수락` 버튼 및 기존 배달 화면 유지 중 20초 캐시 만료로 추가 콜 제시금액이 누락됨. 이어 사이클 완료 시 `expectedOrders`(2건)와 실제 완료 건수(3건)를 비교하지 않아 2건 제시액 vs 3건 합계로 거짓 금액차이 경보가 울리는 문제가 발생.
- **조치 내용**:
  - 양쪽 앱에 `COUPANG_INLINE_OFFER_REGEX` 기반 배달중 상단 미니 배너 실시간 캐싱(단순 클릭 시 상세 열기로만 캐시 보강), 한 줄 파이프 포맷 파싱, 확장 수락 버튼(`수락`·`추가수락`·`배달추가`·`경로에추가`·`즉시배정`) 및 `"주문이 추가"`/`"배달이 추가"`/`"추가 배정"` 자동 확정(45초 윈도우) 추가.
  - `RideStateBus` / `RiderRideStateBus`에 `lastCompletedCycleExpectedOrders` 일치 검증(`ordersMatched`)을 추가해 미수집 추가 콜이 합류한 경우에도 건수 불일치 거짓 경보 차단.
- **검증**: OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.52` code 66 / `v1.7.53` code 72) 빌드·게시·DEX 검증.

### [2027-01-01 #149] 배민 새 날 어제 캐시 `오늘 수입` 가짜 1건 기록 차단, `inferYear` 미래 날짜 방지 및 웹 DB 과거 오기입 5건 정리 (`v2.1.51` · `v1.7.52`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},README.md}`, `webmail/README.md`
- **원인**: 새 날(06:00 이후) 배민커넥트 첫 실행 시 지도 하단 `오늘 수입`이 `0원`으로 새로고침되기 직전 잠깐 노출되는 어제 캐시 금액을 `cacheBaeminMapTodayIncome → syncBaeminFromMapTodayIncome`이 즉시 오늘 `1건`으로 저장하고, `0원`일 때 스캔 루프가 즉시 중단되지 않는 문제가 있었음. 또한 `inferYear`가 `today.plusDays(7)`까지 당해연도로 판정해 연초 과거 내역이 미래 날짜로 오기입될 수 있었음.
- **조치 내용**:
  - 양쪽 앱의 `cacheBaeminMapTodayIncome`에서 `0원` 감지 시 즉시 종료·`baeminMapZeroSeenDate` 기록 및 프로모션/등급 문구 경계 강화.
  - 당일 `0원` 확인·배민 완료 이력이 없을 때는 어제 최종 금액과 동일한 캐시 값을 무시하고, 첫 비제로 금액도 3초 이상 동일 유지(`>= 1,000원`)될 때만 반영하도록 차단.
  - `inferYear` 미래 허용 기준을 `today.plusDays(7)`에서 `today`로 조정하고, 웹 DB(`delivery-earnings/data/earnings.db`)에 `2026-12-01` 연도 추정 오류로 중복 저장돼 있던 `2027-01-01~06` 쿠팡 5건(실제 `2026-01-01~06`과 완전 중복 확인) 삭제 정리.
- **검증**: 웹 DB `2027-01-01` 이후 오기입 0건 및 `2026-01-01~06` 원본 보존 확인, OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.51` code 65 / `v1.7.52` code 71) 빌드·게시·DEX 검증.

### [2026-12-31 #148] 연속 후속콜 뒤 지도 복귀 시 배달료·사이클 합계 과다 집계 및 다중 운행 `event_key` 충돌 수정 (`v2.1.50` · `v1.7.51`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},README.md}`, `webmail/README.md`
- **원인**: 연속 후속콜을 수행하는 동안 대기 지도 화면을 거치지 않아 `lastCoupangTodayMapPay` / `lastBaeminTodayMapPay` 기준값이 오래된 상태로 남아, 이후 지도로 복귀할 때 지도 증가분(`pay - prevSameDayPay`)에 이미 배너로 집계된 직전 N건 금액이 통째로 합산되어 단건 배달료 및 사이클 합계가 크게 부풀려지는 버그 확인. 추가로 하루 다중 운행 시 `event_key`(`cycle|날짜|순번`) 충돌로 이전 세션 사이클 행이 덮어써지는 문제도 함께 발견.
- **조치 내용**:
  - 양쪽 앱에 `recordDeliveryForMapBaseline()`(`*KnownFeeSumSinceMap`, `*UnpricedSinceMap`)을 도입해 지도 기준선 대비 배너 기집계 합계를 차감한 순수 증가분만 계산하고(부분 갱신 시 잔액 보존), 미확정 1건 이하·`1,000~25,000원` 범위일 때만 지도 차액을 단건 배달료로 반영(배민 재시작 구 기준선 차단 포함).
  - `cycle`·`deliver`·`mismatch` `event_key`에 운행 시작시각(`startedAtText`)을 포함해 같은 날 오전/오후 운행 간 충돌 제거.
- **검증**: 웹 DB 오집계 2건(단건·사이클 합계) 정정, OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.50` code 64 / `v1.7.51` code 70) 빌드·게시·DEX 검증.

### [2026-12-31 #147] `YhTube` 음영지역/VPN 전환 DNS 오류(`Unable to resolve host`) 자동 복구·90초 버퍼링 및 한국어 설명/추천제목 보완 (`v1.0.8`)
- **변경 파일**: `tube-player-android/app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/{data/{NewPipeDownloader.kt,YouTubeRepository.kt},player/{PlaybackController.kt,TubePlaybackService.kt}}}`, `webmail/README.md`
- **원인**: 이동 중 엘리베이터·지하·LTE/VPN 일시 단절로 `UnknownHostException(Unable to resolve host "www.youtube.com")`이 발생하면 `loadAndPrepare()`가 재시도 없이 즉시 실패 상태에 멈춰 신호 복구 후에도 수동 `다시 시도`가 필요했음. 또한 `next(hl=ko)`가 무작위 추천 목록을 반환해 일부 한국 채널 추천 영상이 영어로 남거나 본문 설명이 영어 자동번역으로 노출됨.
- **조치 내용**:
  - `TubePlaybackService.kt`: `DefaultLoadControl` 버퍼를 `30초~90초`로 확장(초기 재생 1초 유지)해 오디오 전용 기준 90초 음영지역을 끊김 없이 통과.
  - `PlaybackController.kt`: `loadAndPrepare()`에 일시 DNS/네트워크 오류 3회 자동 백오프 재시도(`1.2s/2.5s/4.5s`) 추가 및 `ConnectivityManager.registerDefaultNetworkCallback` + VPN 무음 복구 6초 주기 폴백으로 네트워크 복구 즉시 중단 위치에서 자동 이어재생.
  - `NewPipeDownloader.kt`·`YouTubeRepository.kt`: `ConsistentIpFamilyDns` 1회 350ms DNS 재시도 추가, `next(hl=ko)`에서 한국어 원본 설명(`attributedDescription`) 수집·적용, 누락된 한국 채널 추천 영상의 원본 제목을 경량 병렬 `oEmbed`(최대 1.8초 제한)로 보완.
- **검증**: OPSEC 점검 후 `main` 푸시, GitHub Actions `yhtube-v1.0.8.apk` (code 9) 서명 빌드·릴리즈 게시 및 `tube.yhlee.cloud` 자동 반영 확인.

### [2026-12-31 #146] 사이클 완료 시 누적 조리대기 시간 계산·팝업·앱/웹 분석 로그 표시 (`v2.1.49` · `v1.7.50` · `?v=20261231a`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,LocalLedgerDb.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,QueueDbHelper.kt,MainActivity.kt}},README.md}`, `delivery-earnings/{src/db.rs,static/{index.html,app.js},README.md}`, `webmail/README.md`
- **내용**:
  - 양쪽 안드로이드 앱의 `RideStateBus` / `RiderRideStateBus`에 `cycleStartWaitCookSec`·`cycleLoggedCookWaitSec`·`recordPickupCookWaitForCycle()`을 추가해 단일·묶음·중간 픽업 합류·후속 콜 앵커링·수동 전환을 포함한 사이클 구간 누적 조리대기 시간(`cycleCookWaitSec`)을 산출.
  - 배달 완료 팝업(`DeliveryEventPopup.kt`)의 사이클 카드에 **`🍳 조리대기 X분 Y초 · 운행 X분 Y초`** 스트립을 추가하고(바로 픽업 시 `0초 (바로 픽업)`, 진행 중 누적 조리대기 포함), 지연 배달료 업그레이드 경로(`DELIVER_UPGRADE`, 쿠팡/배민 지도 수입 차액 보강)에도 동일 값을 보존.
  - `logCycleCompleted`·로컬 SQLite(`LocalLedgerDb`/`QueueDbHelper`)·웹 DB(`delivery-earnings/src/db.rs`)·웹 `📊 콜·사이클 분석`(`app.js?v=20261231a`)까지 `cook_wait_sec`를 일관 저장·표시(동일 `event_key` 제자리 갱신 및 CSV 내보내기 포함).
- **검증**: `node --check`, `delivery-earnings` 컨테이너 재빌드(`cargo test --release` 통과)·라이브 HTTPS 번들 확인, OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK 빌드·게시·DEX 검증.

### [2026-12-31 #145] 휴식(`PAUSED`) 전환 시 퀵 오버레이·미니 HUD 자동 숨김 및 복귀 시 자동 재표시 (`v2.1.48` · `v1.7.49`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,RideTrackerService.kt,LocalAccessibilityService.kt,FloatingHudService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,RiderRideService.kt,RiderAccessibilityService.kt,RiderFloatingHudService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 양쪽 앱의 퀵 오버레이 설정(`showQuickOverlaySettingsDialog`)에 **`⏸ 휴식 시 퀵 오버레이 자동 숨김`**(기본 ON)과 **`⏸ 휴식 시 미니 HUD도 함께 숨김`**(선택 ON/OFF) 옵션을 추가. `휴식` 전환(`ACTION_SET_PHASE`) 시 쿠팡·배민·볼륨·추가 앱 오버레이를 즉시 숨기고, `콜대기`·`조리대기`·`배달중` 수동 전환 또는 쿠팡/배민 버튼 클릭 자동 재개 시 원래 위치에 자동 복원.
- **검증**: 양쪽 앱 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 자동 게시·APK 무결성 검증.

### [2026-12-31 #144] `YhTube` 한국 유튜버 영상 제목 영어 자동번역·영문 업로드 날짜 표기 수정 (`v1.0.7`)
- **변경 파일**: `tube-player-android/app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/data/{NewPipeDownloader.kt,YouTubeRepository.kt}}}`, `webmail/README.md`
- **원인**: `NewPipeExtractor v0.27.2`의 `YoutubeService.SUPPORTED_LANGUAGES`가 영문 파서 호환을 위해 `en-GB` 단일 언어만 허용하도록 고정되어 있어, 앱에서 `Localization("ko", "KR")`을 설정해도 모든 YouTube `search`/`next`/`browse` 요청이 `"hl":"en-GB"`로 전송됨. 그 결과 YouTube가 한국 유튜버 영상 제목을 영어 자동번역으로 반환하고 날짜도 `5 days ago` 영문으로 표시됨.
- **조치 내용**:
  - `NewPipeDownloader.kt`: `youtubei/v1/{search,next,browse}` 요청 시 기존 `en-GB` 응답은 그대로 `NewPipeExtractor`에 전달해 조회수·구독자·채널 탭(`Videos`)·`TimeAgoParser` 파싱 안정성을 100% 유지하면서, 동일 HTTP/2 풀에서 병렬 `"hl":"ko"` + `Accept-Language: ko-KR,ko;q=0.9` 트윈 요청으로 `videoId → 원본 한국어 제목`을 수집·캐싱(`koreanTitleCache`, 최대 1,200건, 1.2초 타임아웃 안전 폴백).
  - `YouTubeRepository.kt`: `toVideoItem()` 및 `getVideoDetails()`에서 `NewPipeDownloader.getKoreanTitle()` 우선 적용, `formatUploadDateText()`에서 영문 상대 시각(`5 days ago`, `Streamed 3 hours ago` 등)을 한국어(`5일 전`, `스트리밍 3시간 전`)로 자동 변환.
- **검증**: OPSEC 점검 후 `main` 푸시, GitHub Actions `yhtube-v1.0.7.apk` (code 8) 서명 빌드·릴리즈 게시 및 `tube.yhlee.cloud` 자동 반영 확인.

### [2026-12-30 #143] `delivery-rider-android` (`v1.7.48`) · `delivery-ledger-android` (`v2.1.47`) 2건 묶음배달 1건 사이클 조기종료·금액차이 오경보 수정
- **변경 파일**: `delivery-rider-android/{README.md,app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderAccessibilityService.kt}}}`, `delivery-ledger-android/{README.md,app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,LocalAccessibilityService.kt}}}`, `webmail/README.md`
- **원인**: 2건 묶음 콜(`제시 8,142원`, `2건`) 수락 시 `offerOrders` 건수가 사이클 상태(`cycleExpectedOrders`)에 저장되지 않아, `픽업1→배달1→픽업2→배달2` 교차 동선이나 같은 매장 2차 픽업 누락(`DELIVERING` 상태 유지 중 2번째 픽업 미처리)·쿠팡 `배달 완료` 버튼 클릭의 `WAIT_CALL` 강제 전환 시 1건 완료 직후 잔여 건수가 0으로 판정되어 1건 사이클로 조기 종료되고 제시 2건 합계와 비교해 오경보가 발생함.
- **조치 내용**: 두 앱 공통으로 ① `cycleExpectedOrders`·`AcceptedOfferFee(platform, totalOrders)` 기반 묶음 미완료 건수(`unfulfilledBundleOrders`) 반영(후속 콜 앵커링·중간 픽업 합류·취소 시 초기화 포함) ② `DELIVERING` 상태 연속/2차 픽업 및 4초 쿨다운 내 픽업의 `recordSilentPickupStateLocked` 누락 방지(`batchLastMilestone=PICKUP` 갱신 포함) ③ 쿠팡 `배달 완료` 버튼 클릭 시 `hasRemainingSamePlatformOrder()`로 잔여 묶음 주문 보호 ④ `extractOfferFeeAndOrders` 다건 표기 인식 확장 적용.
- **검증**: OPSEC 점검 후 `main` 푸시, GitHub Actions(`android-release.yml`) 양쪽 서명 APK(`web v1.7.48` code 67 / `local v2.1.47` code 61) 빌드·`delivery.yhlee.cloud` 자동 게시 검증.

### [2026-12-30 #142] `YhTube` `ERROR_CODE_IO_BAD_HTTP_STATUS`(YouTube VisionOS HTTP 403) 다단계 자동 복구 및 스트림 프로토콜 개선 (`v1.0.6`)
- **변경 파일**: `tube-player-android/app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/{model/Models.kt,data/{NewPipeDownloader.kt,YouTubeRepository.kt},player/{YoutubeChunkedDataSource.kt,PlaybackController.kt}}}`, `webmail/README.md`
- **원인**: 2026년 12월 말 기준 YouTube가 `VISIONOS` 클라이언트의 `/videoplayback` 적응형 스트림에 간헐적 HTTP 403(`poToken` 검증 강화, 특히 재생 시작 직후·약 59초 경과 시·VPN/모바일 LTE 환경)을 반환하는 현상이 발생하며, 기존 `v1.0.5`는 15초 쿨다운 내 1회 동일 DASH 재시도만 수행해 즉시 오류 화면으로 중단됨. 또한 듀얼스택 LTE/VPN IP 패밀리 불일치(`ip=` 서명 불일치), `ProgressiveMediaSource`에 `rangeParameterEnabled=true` 오적용, VisionOS HLS 경로의 User-Agent 미일치·무범위 POST·HTTP 416 미처리가 겹쳐 실패율을 높였음.
- **조치 내용**:
  - `NewPipeDownloader.kt`: InnerTube API와 미디어 스트리밍 공용 `ConsistentIpFamilyDns`(IPv4 우선·IPv6 폴백) 적용으로 듀얼스택 LTE/VPN `ip=` 서명 불일치 차단, Firefox UA 최신화(`rv:153.0`), `evictIdleConnections()` 추가.
  - `YoutubeChunkedDataSource.kt`: VisionOS UA에 `Localization("ko", "KR")` 일치 적용 및 `/c/VISIONOS/`·`hls_` 매니페스트 URL 포함, 무범위 `POST` 차단(`range=0-` 명시), `POST` HTTP 403/400/405 수신 시 즉시 표준 `GET + Range:` 헤더 자동 폴백, HTTP 416 EOF 정상 처리.
  - `PlaybackController.kt`·`YouTubeRepository.kt`·`Models.kt`: `ProgressiveMediaSource` 전용 `ytProgressiveDataSourceFactory(rangeParameterEnabled=false)` 분리, 비라이브 영상에서도 `details.hlsUrl`(`HlsMediaSource`) 자동 폴백(오디오 전용 시 비디오 트랙 비활성화·선호 오디오 언어 유지) 및 대체 오디오 코덱(`fallbackAudioStreams`) 폴백 구현. 오류 시 **최대 4단계 자동 복구**(세션 재발급 `forceRefresh` + 소켓 플러시 + VisionOS HLS 전환 + 대체 코덱 Progressive 전환)와 정상 재생 10초 유지 시 복구 카운터 자동 리셋으로 장시간 재생 중 반복되는 59초 403도 무중단 대응. 최종 실패 시 정확한 HTTP 상태 코드(예: `HTTP 403`) 및 원인 안내 표시.
- **검증**: 로컬 Docker(`--platform linux/amd64`) 서명 Release APK(`v1.0.6`, code 7, 5.02 MB) 빌드·R8 패키징 성공 확인(`out/` 내 키스토어 미포함 확인), OPSEC 점검 후 `main` 푸시 및 GitHub Actions `yhtube-v1.0.6` 릴리즈·`tube.yhlee.cloud` 자동 반영 확인 예정.

### [2026-12-30 #139] `YhTube`(`tube-player-android`) 및 `tube-web`(`tube.yhlee.cloud`) 보안 점검·하드닝 패치
- **변경 파일**: `tube-web/{.dockerignore,app/{app.py,static/{app.js,index.html}}}`, `tube-player-android/{Dockerfile,README.md,app/src/main/java/cloud/yhlee/tube/data/AppUpdater.kt}`, `.github/workflows/tube-player-android.yml`, `AGENTS.md`, `webmail/README.md`
- **점검 결과**:
  - `tube-player-android/`(커밋 `7c7ca3a`~`30a9925`) 및 `tube-web/`(커밋 `7ffffed`~`397570a`)·GitHub Releases·빌드 APK 내부 전수 점검 결과 **API 키·시크릿·서명 키·개인정보·로컬 경로/IP 유출 0건** 확인.
- **조치 내용**:
  - **서명 키 웹 컨테이너 마운트 제거**: `tube-player-android/out/release.keystore`(중복본) 삭제(`tube-player-android/release.keystore` 원본 `0600` 유지) 및 `tube-player-android/Dockerfile` 기본 `export` 스테이지에서 `release.keystore` 복사 제거(최초 키 생성 시에만 `--target export-keystore` 사용). `AGENTS.md` 및 `tube-player-android/README.md`에 `out/` 키스토어 미보관 규칙 반영.
  - **`tube-web` 보안 하드닝**: 세션/상태 쿠키를 `__Host-tube_session`·`__Host-tube_sso_state`(`Secure; HttpOnly; SameSite=Lax`)로 격상, `POST /api/auth/logout`에 `X-Requested-With: fetch` + `Origin`/`Sec-Fetch-Site` 엄격 CSRF 검증 적용(`app.js?v=20261230c`), `GET /api/release?refresh=1` 캐시 강제 갱신을 관리자 세션+15초 쿨다운으로 제한(미인증 GitHub API 레이트리밋 고갈 방지), APK 캐싱 시 `https://github.com/bulldak02/yhlee.cloud/releases/download/` 출처 고정·Fail-Closed SHA-256·`PK\x03\x04`/`APK Sig Block 42` 검증 및 워커별 고유 임시 파일 적용, `tube-web/.dockerignore` 추가.
  - **`AppUpdater.kt` 보안 강화**: 64자리 SHA-256 필수 검증(Fail-Closed), 다운로드 출처 고정(`https://github.com/bulldak02/yhlee.cloud/releases/download/`), `followSslRedirects(false)` + HTTPS 최종 URL 확인, 파일명 경로 탐색 차단(`canonicalFile` 검증), ZIP/`APK Sig Block 42` 서명 블록 검사 추가(기존 문구 수정분 보존).
  - **CI 워크플로 정리**: `.github/workflows/tube-player-android.yml`의 GitHub Releases 게시 단계 출력 변수를 `env:`로 안전 전달하도록 개선.
- **검증**: `py_compile`/`node --check`, `tube-web:arm64` 재빌드·기동, 컨테이너 `/app/apk` 내 `release.keystore` 부재 확인, 라이브 `https://tube.yhlee.cloud/` `200`, 미인증 `/api/download/latest` `401`, 로그아웃 무헤더/교차출처 `403`·동일출처 `200`, SSO 로그인 `__Host-tube_sso_state` 쿠키(`Secure; HttpOnly`) 발급 확인.

### [2026-12-30 #141] `YhTube` 다중 오디오(AI 자동 더빙) 영어 음성 선택 버그 수정 및 음성 트랙 선택기 추가 (`v1.0.5`)
- **변경 파일**: `tube-player-android/app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/{model/Models.kt,data/{SettingsStore.kt,YouTubeRepository.kt},player/PlaybackController.kt,ui/{components/PlayerOverlay.kt,screens/SettingsScreen.kt}}}`, `webmail/README.md`
- **내용**: YouTube AI 자동 더빙이 포함된 영상에서 오디오 스트림을 비트레이트만으로 정렬해 영어 더빙 트랙(`DUBBED`)이 자동 선택되던 버그를 해결. `AudioTrackType.ORIGINAL` 및 한국어(`ko`) 트랙을 최우선으로 자동 선택하도록 정렬·트랙별 중복 제거를 구현하고, 다중 음성 트랙 영상에서 플레이어 내 **음성 트랙(언어) 선택 시트**와 설정의 **`외국 영상 한국어 더빙 우선`** 옵션을 추가.
- **검증**: OPSEC 점검 후 `main` 푸시, GitHub Actions 서명 Release APK(`yhtube-v1.0.5.apk`, code 6) 빌드·릴리즈 게시 및 `tube.yhlee.cloud` 자동 반영 확인.

### [2026-12-30 #140] `YhTube` 업데이트 UI 문구 정리·업데이터 보안 강화 및 인앱 업데이트 검증 배포 (`v1.0.4`)
- **변경 파일**: `tube-player-android/{Dockerfile,README.md,app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/{data/AppUpdater.kt,ui/screens/SettingsScreen.kt}}}`, `webmail/README.md`
- **내용**: 설정 화면(`최신 업데이트 확인` / `최신 버전을 확인하는 중...`)과 업데이터 오류 문구(`업데이트 서버 응답 오류`)에서 불필요한 `GitHub` 문구를 제거하고, `AppUpdater` Fail-Closed SHA-256·HTTPS·허용 출처·APK 서명 블록 검증 및 `Dockerfile` 기본 `export` 단계 키스토어 제외를 포함해 `v1.0.4` (`versionCode 5`)로 배포하여 인앱 자동 업데이터(`v1.0.3 → v1.0.4`)와 `tube.yhlee.cloud` 자동 동기화를 검증.
- **검증**: OPSEC 점검 후 `main` 푸시, GitHub Actions 서명 Release APK(`yhtube-v1.0.4.apk`, code 5) 빌드·릴리즈 게시 및 `https://tube.yhlee.cloud/api/release` 자동 반영 확인.

### [2026-12-30 #139] `tube.yhlee.cloud` 설치 차단 가이드를 고해상도 2x Retina Android UI PNG 스크린샷 5종으로 교체 (`?v=20261230e`)
- **변경 파일**: `tube-web/app/{app.py,static/{index.html,styles.css,img/play-protect-{quick,step1,step2,step3,galaxy}.png}}`, `webmail/README.md`
- **내용**: 기존 단순 SVG 도식 4종을 삭제하고 실제 Android 15 Material You Google Play 스토어·Play 프로텍트 및 삼성 갤럭시 One UI `보안 위험 자동 차단` 화면을 2x Retina(`824×1280`)로 정밀 렌더링한 PNG 스크린샷 5종(`방법 A` 1장, `방법 B` 3장, `방법 C 갤럭시 One UI` 1장)으로 교체. 모든 이미지는 실사용자 정보 없는 목업(`사용자 / user@example.com`)만 사용.
- **검증**: 5종 PNG 시각 검수 완료, `docker compose up -d --build tube-web` 재배포 및 라이브 `https://tube.yhlee.cloud/img/play-protect-*.png` HTTP 200 확인, OPSEC 점검 후 `main` 푸시 완료.

### [2026-12-30 #138] `tube.yhlee.cloud` Google Play 프로텍트 해제 & 갤럭시 설치 차단 상세 시각 가이드 추가 (`?v=20261230d`)
- **변경 파일**: `tube-web/app/{app.py,static/{index.html,styles.css,img/play-protect-{quick,step1,step2,step3}.svg}}`, `webmail/README.md`
- **내용**: APK 최초 설치 시 발생하는 Google Play 프로텍트 차단 해결 가이드 섹션(`#play-protect`)과 한국어 Android 화면 도식 SVG 4종(`방법 A: 세부정보 더보기 → 무시하고 설치`, `방법 B: Play 스토어 프로필 → Play 프로텍트 → 설정(⚙️) → 앱 검사 OFF → 사용 중지`) 및 삼성 갤럭시 One UI `보안 위험 자동 차단` 안내를 추가. `/img/<name>` 화이트리스트 엔드포인트 적용 및 모바일 `minmax(0, 1fr)` 무잘림 반응형 검증.
- **검증**: `docker compose up -d --build tube-web` 재배포, 라이브 `https://tube.yhlee.cloud/` `?v=20261230d` 및 4종 SVG(`/img/play-protect-*.svg`) HTTP 200 확인, OPSEC 점검 후 `tube-web`만 커밋·푸시(`tube-player-android` 문구 수정은 다음 앱 빌드 시 포함 예정으로 로컬 대기).

### [2026-12-30 #137] `tube.yhlee.cloud` 모바일 퍼스트 반응형 UX 개선 (`?v=20261230b`)
- **변경 파일**: `tube-web/app/static/{index.html,styles.css,app.js}`, `webmail/README.md`
- **내용**: 스마트폰 접속 중심으로 `tube.yhlee.cloud` 레이아웃을 모바일 반응형으로 고도화. 노치·제스처바 안전 여백(`viewport-fit=cover`, `env(safe-area-inset-*)`), 상단 퀵바 가로 스크롤 페이드 힌트, 모바일 섹션 빠른 이동 필(`주요 기능`·`설치/사용법`·`제스처`·`릴리즈`), 컴팩트 아이콘 좌측형 기능 카드, 1행 정렬 제스처 조작표, 48~50px 터치 타겟, 스크롤 시 하단에 자동 노출되는 고정 원탭 다운로드/로그인 바(`IntersectionObserver` 연동) 및 360px 초소형 화면 대응 추가.
- **검증**: `docker compose up -d --build tube-web` 재배포 후 라이브 `https://tube.yhlee.cloud/` `?v=20261230b` 응답·정적 자산(`200`)·OPSEC 점검 및 `main` 푸시 완료.

### [2026-12-30 #136] `tube.yhlee.cloud` SSO 통합 로그인 전용 `YhTube` APK 배포·안내 포털 구축 (`tube-web/`)
- **변경 파일**: `tube-web/{Dockerfile,requirements.txt,app/{app.py,static/{index.html,styles.css,app.js}}}`, `auth-sso/{src/security.rs,static/index.html}`, `docker-compose.yml`, `webmail/caddy/Caddyfile`, `docker_http/htdocs/index.html`, `README.md`, `webmail/README.md`
- **내용**:
  - **`tube-web` 서비스 신설(`127.0.0.1:8090`, ARM64 `python:3.12-slim` + Flask/Gunicorn, `read_only: true`, `cap_drop: ALL`)**: `YhTube` 주요 기능·설치 방법·제스처 조작표·자동 업데이트 안내·릴리즈 히스토리를 제공하는 전용 다운로드 포털 구축.
  - **SSO 전용 다운로드 강제**: `auth-sso` 화이트리스트(`ALLOWED_CLIENTS`)에 `tube`(`https://tube.yhlee.cloud/api/auth/sso/callback`)를 등록하고 내부 `ssonet` 백채널 코드 교환 + SQLite WAL 256-bit 세션 쿠키(`HttpOnly`/`Secure`/`SameSite=Lax`) 검증을 적용해, 미인증 요청(`/api/download/*`)은 `401 Unauthorized`로 원천 차단. 로그인 완료 사용자에게만 GitHub Releases(`yhtube-v*`) 최신 서명 APK(SHA-256 검증 + 로컬 읽기 전용 마운트 폴백)를 스트리밍 제공.
  - **Caddy·포털 연동**: `webmail/caddy/Caddyfile`에 `tube.yhlee.cloud` 리버스 프록시(자동 TLS·엄격한 CSP·`/api/download/*` 압축 제외) 추가, `yhlee.cloud` 메인 홈페이지 및 `auth.yhlee.cloud` 로그인 포털에 바로가기 추가. (외부 DNS 레코드는 사용자가 직접 등록 예정)
- **검증**: `auth-sso` `cargo test --release`(Open Redirect 테스트 포함) + `tube-web` 컨테이너 기동, `caddy validate`·리로드, `/health`·`/api/release`(`yhtube-v1.0.3`)·미인증 `/api/download/latest`(`401`)·SSO 리다이렉트·화이트리스트(`303`/`400`)·정적 자산(`200`) 및 OPSEC 점검 후 `main` 푸시 완료.

### [2026-12-30 #135] `YhTube` GitHub Releases 기반 인앱 자동 업데이터 추가 (`v1.0.3`)
- **변경 파일**: `tube-player-android/app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/xml/file_paths.xml,java/cloud/yhlee/tube/{data/AppUpdater.kt,ui/{MainActivity.kt,screens/{MainApp.kt,SettingsScreen.kt}}}}}`, `webmail/README.md`
- **내용**: `AppUpdater`를 구현해 앱 실행 시(30분 쿨다운) 및 설정 화면 수동 버튼으로 `bulldak02/yhlee.cloud` GitHub Releases의 `yhtube-v*` 최신 서명 릴리즈를 자동 확인. 새 버전 감지 시 상단 업데이트 배너·설정 화면에서 원탭 다운로드, 릴리즈 노트의 SHA-256 해시 무결성 검증, `REQUEST_INSTALL_PACKAGES` 권한 안내 및 `FileProvider`를 통한 즉시 인앱 업데이트 설치를 지원.
- **검증**: Docker BuildKit 서명 Release APK `v1.0.3` 빌드·서명 검증 및 OPSEC 점검 후 `main` 푸시, GitHub Actions 서명 Release APK 빌드 및 첫 GitHub Release(`yhtube-v1.0.3`) 자동 게시 검증 완료.

### [2026-12-30 #134] `YhTube` 초반 재생·구간 탐색(Seek) 속도 대폭 개선 — YouTube 인메모리 DASH 매니페스트 & `&range=` 청크 스트리밍 적용 (`v1.0.2`)
- **변경 파일**: `tube-player-android/{Dockerfile,app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/{TubeApplication.kt,model/Models.kt,data/{NewPipeDownloader.kt,YouTubeRepository.kt},player/{YoutubeChunkedDataSource.kt,PlaybackController.kt,TubePlaybackService.kt}}}}`, `webmail/README.md`
- **내용**:
  - **초반 로딩(약 1분) 및 탐색 지연 근본 원인 해결**: 기존 `ProgressiveMediaSource` + 일반 `GET`(403 시 `Range` 헤더 유지 `POST` 재시도) 방식이 YouTube CDN의 전체 파일 스로틀링과 `POST /videoplayback`의 `Range` 헤더 무시(`200 OK` 0바이트부터 `skipFully`)를 유발하던 문제를 근본 제거.
  - **인메모리 DASH + `&range=` 청크 전송 구현**: `YoutubeProgressiveDashManifestCreator` / `YoutubeOtfDashManifestCreator`로 적응형 영상·오디오 스트림을 인메모리 DASH MPD로 변환해 Media3 `DashMediaSource`로 재생하고, 전용 `YoutubeChunkedDataSource`로 YouTube 네이티브 `POST + &range=start-end + &rn=N` 청크 요청을 전송해 초기 로딩과 임의 구간 탐색을 즉시 응답 수준으로 단축.
  - **추가 속도 최적화**: `DefaultLoadControl`(초기 재생 버퍼 `1.0s`, 재버퍼 `2.0s`), `SeekParameters.CLOSEST_SYNC`(가장 가까운 키프레임 즉시 스냅), H.264(`avc1`) > VP9 > AV1 하드웨어 디코더 우선 코덱 선택, HLS/DASH/Progressive 전 스트림 지원, OkHttp HTTP/2 커넥션 풀링 및 `VideoDetails` 15분 인메모리 LRU 캐시 적용.
- **검증**: Docker BuildKit 서명 Release APK `v1.0.2` 빌드·서명 검증 및 OPSEC 점검 후 `main` 푸시·GitHub Actions 빌드 통과 확인.

### [2026-12-30 #133] `YhTube` 일시정지 후 재개 먹통 수정 및 다크 테마 텍스트·상태바 여백·HTML 설명 개선 (`v1.0.1`)
- **변경 파일**: `tube-player-android/app/{build.gradle.kts,src/main/java/cloud/yhlee/tube/{player/PlaybackController.kt,data/YouTubeRepository.kt,ui/{MainActivity.kt,components/PlayerOverlay.kt,screens/MainApp.kt}}}`, `webmail/README.md`
- **내용**:
  - **일시정지 후 재개 무반응 수정**: 일시정지 상태로 앱을 백그라운드에 두면 Android가 유휴 `MediaSessionService`를 종료해 `_playerInstance`가 `null`이 된 뒤 `togglePlayPause()`가 무반응이 되던 버그를 해결. `detachService()`에서 만료된 `MediaController` 참조를 정리하고, `MainActivity.onResume()` 시 자동 재연결, `togglePlayPause()`/`play()`/`retryCurrent()` 호출 시 서비스 자동 재기동 + 저장 위치(`positionMs`) 자동 복구 및 20분 이상 경과/스트림 오류 시 YouTube 서명 URL 자동 재추출 후 이어재생을 구현.
  - **실기기 UI 버그 3건 함께 수정**: `MainApp` 및 `ExpandedPlayerScreen`에 다크 `Surface(color, contentColor)`를 적용해 제목·채널명·추천 헤더가 검정색으로 안 보이던 문제 해결, `enableEdgeToEdge` + `statusBarsPadding()`/`navigationBarsPadding()` 적용으로 상단 상태바·하단 내비게이션 바 겹침 제거, `HtmlCompat.fromHtml`로 영상/채널 설명의 `<br>`/`<a>` 원시 HTML 태그 정리 및 ISO-8601 업로드 날짜 `YYYY.MM.DD` 포맷 적용.
- **검증**: Docker BuildKit 서명 Release APK `v1.0.1` 빌드·서명 검증 및 OPSEC 점검 후 `main` 푸시·GitHub Actions 빌드 통과 확인.

### [2026-12-30 #132] 개인용 네이티브 YouTube 플레이어 앱 `YhTube` 신설 (`tube-player-android/` · `v1.0.0`)
- **변경 파일**: `tube-player-android/**`, `.github/workflows/tube-player-android.yml`, `.gitignore`, `README.md`, `webmail/README.md`
- **내용**: `NewPipeExtractor v0.27.2` + `AndroidX Media3(ExoPlayer 1.5.1)` + `Jetpack Compose(Material 3)` 기반 개인용 광고 없는 네이티브 Android 앱(`cloud.yhlee.tube`, `compileSdk 35`, Kotlin `2.5.0`, Gradle `8.14.9`, AGP `8.13.2`) 구축. `MediaSessionService` 백그라운드 재생·오디오 전용 모드·알림/헤드셋 컨트롤, Android PiP(자동 전환 + 리모트 액션) 및 `SYSTEM_ALERT_WINDOW` 드래그/크기 조절 플로팅 팝업 창, 화질(최대 4K)·배속·자막(CC)·화면 제스처(밝기/볼륨/±10초/잠금)·수면 타이머, SHA-256 프리픽스 프라이버시 SponsorBlock 자동 스킵(시크바 구간 표시 + 되돌리기), 로그인 없는 로컬 SQLite(WAL) 구독 피드·시청기록(이어보기)·즐겨찾기·재생목록·JSON 백업/복원, 외부 YouTube 링크 공유/열기 인텐트를 모두 구현. `.github/workflows/tube-player-android.yml`로 푸시 시 APK 자동 빌드·Actions Artifact 업로드(서명 시크릿 미등록 시 Debug 폴백, `TUBE_KEYSTORE_B64`/`TUBE_KEYSTORE_PASS` 등록 시 서명 Release 빌드 및 옵트인 GitHub Releases 게시)를 구성하고 루트 `.gitignore`에 `tube-player-android/out/` 및 Java 소스 패키지 예외를 반영.
- **검증**: Docker BuildKit(`gradle:8.14-jdk17`, BuildKit secret 주입)으로 R8 경량화·서명 Release APK(`yhtube-release.apk`, 4.8 MB) 빌드 및 ZIP/APK v2·v3 서명 블록 무결성 검증 완료, OPSEC 점검 후 `main` 푸시 및 GitHub Actions 실행 확인.

### [2026-12-30 #133] `📷 단속제보` 설정 오열림 수정 및 30초 GPS 진행방향 자동계산 후면카메라 등록 (`v2.1.46` · `v1.7.47`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RearCameraNavEngine.kt,RideTrackerService.kt,FloatingHudService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RearCameraNavEngine.kt,RiderRideService.kt,RiderFloatingHudService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 양쪽 앱 홈 `📷 단속제보` 버튼이 비운행·GPS 미수신 상태에서 후면단속 설정 다이얼로그를 열던 문제를 해결해 항상 단속제보를 직접 실행하도록 변경(설정은 `⚙️ 설정` 탭 전담, 길게 누르기=최근 제보 취소/목록 보기). `RearCameraNavEngine`에 정차 시 미초기화 35초 GPS 이력 버퍼 및 교차로 회전 분리·원형 벡터 평균 기반 30초 진행방향 산출(`estimateTravelHeading`)을 추가하고, 운행 중 직전 30초 궤적으로 즉시 등록하거나 비운행·정차 중 제보 시 현재 위치 고정 후 최대 30초간 GPS를 수집(`📡 측정 30초` 카운트다운)해 후면카메라 단속 방향을 자동 계산·등록하도록 구현.
- **검증**: 양쪽 앱 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 자동 게시·APK 무결성 검증.

### [2026-12-30 #132] 오락실 PC DOS (`DOSBox-Pure`) 모바일 전용 실 키보드 터치 패드 탑재 (`player.js?v=8` · `app.js?v=12`)
- **변경 파일**: `arcade-web/{static/{player.html,player.js,styles.css,index.html,app.js},README.md}`, `webmail/README.md`
- **내용**: 모바일에서 《영웅전설 4》 등 PC DOS 게임 실행 시 기본 RetroPad 가상 패드(조이스틱 신호)가 메뉴·인게임 키보드 입력을 전달하지 못하던 문제를 해결. DOS 모드에서 기본 가상 패드를 자동 비활성화하고, `#emu-root` Emscripten 키보드 리스너로 실제 PC 키보드 이벤트(`▲▼◀▶` 4방향·슬라이드, `Enter`, `Space`, `ESC`, `우클릭`, `⏩ 1x/3x/6x`, 확장키 `1~4/Y/N/Tab/⌫/F2/F4`, 숨김/복원, 상단 `⌨️ DOS 패드` 토글)를 75ms 최소 홀드 보장으로 직결 전송하는 전용 터치 패드(`z-index: 50`, 전체화면 유지·☰ 메뉴 비충돌)를 구현.
- **검증**: 모바일 터치 헤드리스 Chrome 실 `dosbox_pure` WASM + `loh4_kr.zip` 메뉴·인게임 조작 실구동 검증, `cargo test --release`·`arcade-web:arm64` 배포·HTTPS 및 OPSEC 점검 완료.

### [2026-12-29 #131] 콜·픽업·완료·사이클 전용 분석 개편 — 노이즈/`ok` 제거 및 시각·거리·시간·가격·효율 통합 (`?v=20261229b` · `v2.1.45` · `v1.7.46`)
- **변경 파일**: `delivery-earnings/{src/{models.rs,db.rs,handlers.rs},static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalLedgerDb.kt,LocalAccessibilityService.kt,BackupManager.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{QueueDbHelper.kt,RiderAccessibilityService.kt,MainActivity.kt},src/main/res/layout/activity_main.xml},README.md}`, `webmail/README.md`
- **내용**: 웹 대시보드(`📊 콜·사이클 분석`)와 로컬/웹 연동 안드로이드 앱 양쪽에서 분석에 불필요한 `운행상태`·`배달화면`·`미션화면` 노이즈 행과 `ok` 상태 표기를 완전히 제거하고, `콜수락`·`픽업`(이동거리·시간·조리대기)·`완료`(건별 거리·시간·가격)·`사이클`(합계·제시금액·구간)·`금액차이`만 구조화 컬럼(`fee_won`, `expected_fee_won`, `cook_wait_sec`, `order_code`, `store_name`, `event_key`)으로 수집·동기화. 지연 배달료 업그레이드 시 `event_key` 제자리 갱신(Upsert)으로 중복·`0원` 행을 방지하며, km당 단가(`원/km`)·환산 시급·21컬럼 분석용 CSV를 웹·앱 일관 제공.
- **검증**: `delivery-earnings` `cargo test --release`·Docker 재빌드·라이브 DB 노이즈 정리 및 기존 사이클 금액 백필·HTTPS `?v=20261229b` 확인 완료, OPSEC 점검 후 `main` 푸시 및 GitHub Actions 양쪽 서명 APK(`v2.1.45` / `v1.7.46`) 빌드·게시 확인.

### [2026-12-29 #130] 사이클 제시 금액 vs 완료 합계 불일치 감지 · `삐용삐용삐용` 사이렌 경고음 (`v2.1.44` · `v1.7.45`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 배민(`총 합계`/`배달료`/`N건 모두 수락`)·쿠팡(`즉시배정` 상단 합계/`수락 후 경로 변경` 중간 추가 콜/`주문 상세` 캐시 유지) 콜 제안 금액을 수락 시 자동 기록하고, 중간 픽업 합류 콜은 현재 사이클 예상 합계에 합산·후속 콜은 다음 사이클 예상 합계로 자동 이관(`deferredOfferFees`). 사이클 완료 시 전체 건의 실제 합계(지연 배달료 업그레이드 포함)와 제시 합계가 다르면 `AudioTrack` 3연속 **`삐용삐용삐용`** 사이렌 경고음 + 팝업 차액 강조 경고(`🚨 금액 차이 ±X,XXX원 (제시 → 실정산)`) + `금액차이` 활동 로그(웹 연동 앱은 웹 동기화 포함)를 발동하며, 차이가 없으면 기존 일반 팝업으로 진행. 설정 내 `🚨 금액차이 경고음 테스트` 버튼 추가.
- **검증**: 양쪽 앱 `DeliveryEventPopup` 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 자동 게시·APK 무결성 확인.

### [2026-12-29 #129] 웹 연동 앱 화면 캡처 허용 (`FLAG_SECURE` 제거 · `v1.7.44`)
- **변경 파일**: `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/MainActivity.kt},README.md}`, `webmail/README.md`
- **내용**: `delivery-rider-android`의 `MainActivity`에 적용돼 있던 `WindowManager.LayoutParams.FLAG_SECURE`를 제거해 앱 화면 스크린샷 및 화면 녹화가 가능하도록 변경 (`delivery-ledger-android`는 기존에도 미적용).
- **검증**: 양쪽 앱 `FLAG_SECURE` 0건·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 자동 게시 검증 완료.

### [2026-12-29 #128] 배달 완료 팝업 사이클 박스 확대·거리/시간 색상 강조 및 사이클 합계 금액 합산 표시 (`v2.1.43` · `v1.7.43`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 배달 완료 팝업의 사이클 영역을 2행 확대 카드 박스로 개편해 시인성을 높이고(1행 제목 `14dp` + 우측 **`합계 X,XXX원`** 골드 배지 `15dp`, 2행 **거리 하늘색 `#38BDF8` `17dp` · 시간 주황색 `#FDBA74` `17dp`** + `다음 콜 ▶` 칩), 양쪽 운행 상태 버스(`RideStateBus` / `RiderRideStateBus`)에 `recordDeliveryFeeForCycle`를 구현해 다건 사이클 배달료 합산 및 지연 배달료 업그레이드(배너·지도 수입 차분) 시에도 완료 사이클 합계 금액이 누락 없이 합산·갱신되도록 반영.
- **검증**: 양쪽 앱 `DeliveryEventPopup` 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-29 #127] 활동 로그 · 사이클 분석 시스템 구축 (웹 `📋 활동로그` 탭 · 로컬/웹 연동 앱 보관 확장·필터·CSV·웹 자동 동기화 · `v2.1.42` / `v1.7.42`)
- **변경 파일**: `delivery-earnings/{src/{models.rs,db.rs,handlers.rs,main.rs},static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalLedgerDb.kt,LocalAccessibilityService.kt,BackupManager.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/rider/{QueueDbHelper.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**:
  - **웹 (`delivery.yhlee.cloud`)**: `activity_logs` 테이블(구조화 사이클 지표 + SHA-256 중복 방지), `POST /api/webhook/activity-logs`, `GET/POST /api/activity-logs`, `DELETE /api/activity-logs/:id`, `GET /api/activity-logs/export/csv` 추가 및 상단 **`📋 활동로그`** 탭(기간 프리셋·구분/플랫폼/검색 필터·사이클 KPI 4종·메모 기록·CSV 다운로드) 신설(`?v=20261229a`).
  - **로컬 앱 (`v2.1.42`)**: `activity_logs` 스키마 `v5` 구조화 및 보관 한도 `80 → 3,000건` 확장, `로그` 탭에 사이클 분석 요약 카드·카테고리 필터·메모 기록·분석용 CSV 저장 추가.
  - **웹 연동 앱 (`v1.7.42`)**: `sync_logs` 스키마 `v3` 구조화 및 보관 한도 `40 → 1,000건` 확장, `사이클`/`운행상태` 로그를 `POST /api/webhook/activity-logs`로 웹에 자동 동기화(오프라인 대기열 지원), 로그 화면에 사이클 요약·카테고리 필터·CSV 저장·웹 분석 바로가기 추가.
- **검증**: `docker compose up -d --build delivery-earnings`(`cargo test --release` 포함) + 실서버 `activity_logs` API·HTML 검증, OPSEC 스캔 후 `main` 푸시 및 GitHub Actions(`.github/workflows/android-release.yml`) 서명 APK 빌드·게시·무결성 확인 완료.

### [2026-12-29 #126] 단속 DB·CSV 메뉴 중복 정리, 로컬 DB 중복 자동 제거 및 단속 경고 거리 `100m` 추가 (`v2.1.41` · `v1.7.41`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/ledger/{MainActivity.kt,LocalLedgerDb.kt,RearCameraNavEngine.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{MainActivity.kt,QueueDbHelper.kt,RearCameraNavEngine.kt}},README.md}`, `webmail/README.md`
- **내용**: 양쪽 앱 `단속 DB · CSV · 음성` 팝업(`showCameraHubDialog`)에서 바깥 `⚙️ 설정` 화면과 중복되던 오버레이·HUD·팝업 설정·미리보기 5개 항목을 정리하고, 로컬 SQLite 단속 지점 중복 자동 정리(`deduplicateRearCameras`, 반대편 차선 방향 쌍은 보존)를 동기화·목록 진입 시 자동 적용. 후면단속 경고 거리 순환에 **`100m`** (`100/200/300/500m`)를 추가하고 `RearCameraNavEngine`에서 `alertRadiusM <= 150` 시 속도 가변 확장 없이 100m 기준 정확 발동 및 근접 2차 경고(65m 이하·1차와 3초 이상 분리)로 충돌을 방지.
- **검증**: 양쪽 앱 `RearCameraNavEngine`·DB 중복 제거 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-29 #125] 콜 시작→픽업(중간 합류)→완료 사이클 추적 및 후속 콜 시작점 앵커링 (`v2.1.40` · `v1.7.40`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 단건·중간 픽업 합류(동일 앱 묶음 및 배민·쿠팡 동시 운행 교차 합류)·후속 콜을 구분해 사이클별 건수·거리·소요시간을 계산하는 사이클 상태 머신을 양쪽 앱(`RideStateBus` / `RiderRideStateBus`)에 구현.
  - 중간 픽업 합류: 보유 주문 완료 전 다른 주문을 픽업하면 최초 콜 시작점(`cycleStartKm`/`DurationSec`)을 유지하고 건수를 합산해, 보유 주문이 0건이 되는 시점에 N건 사이클로 일괄 완료 집계(진행 중 `⏳ 사이클 진행중 · X건 완료 (Y건 남음) · 누적 ...`).
  - 후속 콜 앵커링: 앞 보유 건이 모두 완료된 시점에 후속 콜이 대기 중이면 앞 사이클을 완료 처리(`🔄 사이클 #N 완료 (K건) · X.Xkm · XX분 · 다음 콜 시작`)함과 동시에 방금 모두 완료한 지점/시각을 다음 사이클 시작점으로 자동 앵커링.
  - 배달 완료 팝업 3행 사이클 배너 추가(배달료 지연 업그레이드 시에도 사이클 배너 유지), 완료 사이클 로컬 `activity_logs`(`사이클`) 자동 기록 및 설정 팝업 미리보기 반영.
- **검증**: 양쪽 앱 `DeliveryEventPopup`·상태 버스 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-29 #124] 내비게이션형 후면단속 정밀 감지 엔진(`RearCameraNavEngine`) 도입 및 남북로 좌표 보정 (`v2.1.39` · `v1.7.39`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RearCameraNavEngine.kt,RideTrackerService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RearCameraNavEngine.kt,RiderRideService.kt}},README.md}`, `delivery-earnings/src/camera_sync.rs`, `webmail/README.md`
- **내용**: 기존 단일 방위각 콘(65°·측면 85m)·180초 묵은 방위각·단일 프레임 즉시 알림으로 발생하던 반대편 차선·교차로·평행 측도 오경보를 해결하기 위해 내비게이션 5중 검증 엔진(`RearCameraNavEngine`)을 양쪽 앱에 전면 도입.
  - GPS 이동 궤적 + 유턴/45° 급회전 즉시 스냅, 정차 후 12m 재출발 변위 검증, GPS 베어링↔변위 교차 검증(지하차도 스파이크 차단), **카메라 도로 축 수직 이격(`camCrossTrack` ≤22~36m) + 방위각 일치(≤30°) + 주행 CPA + 우측통행 편향**, 다중 프레임 단조 접근 확증(≥2~3회·≥10~22m), GPS `1초/5m` 정밀 폴링 적용.
  - 실제 주행 궤적·VWorld 지도 대조로 44m 서쪽 공터에 찍혀 있던 남북로 후면단속(`#294`·`#295`) 좌표·방위각(`1°`/`181°`)을 실차로에 정밀 스냅(`camera_sync.rs` + 운영 DB 반영).
- **검증**: 10종 내비 시뮬레이션(반대차선·유턴·지하차도 스파이크·대각 교차로·평행 측도·회전 직후 진입 등) 10/10 통과 + 전체 실제 GPS 세션 리플레이 오경보 0건 확인, `delivery-earnings` 컨테이너 재빌드 및 GitHub Actions(`.github/workflows/android-release.yml`) APK 빌드·서명·자동 게시 검증 완료.

### [2026-12-29 #123] 알림 팝업 계속 표시(유지) 설정 및 즉시 닫기 `확인` 버튼 추가 (`v2.1.38` · `v1.7.38`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: 픽업·배달완료·후면단속 팝업 모두에 `FLAG_NOT_TOUCH_MODAL` + 즉시 닫기 **`확인`** 버튼을 추가해 10초 등 타이머가 남아 있어도 `확인`을 누르면 바로 사라지도록 개선. `DeliveryEventPopup.isKeepOpen` 설정 및 `⏱ 팝업 시간·투명도 설정` 내 **📌 확인 누를 때까지 팝업 계속 표시** 스위치·`계속` 프리셋·상태 요약(`계속표시`)을 양쪽 앱 동일 반영.
- **검증**: 양쪽 앱 팝업 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-29 #122] 픽업·배달완료 팝업 B안(좌우 2칸 비교형) 개편 및 주문번호별 픽업→완료 거리·시간 추적 (`v2.1.37` · `v1.7.37`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`, `webmail/README.md`
- **내용**: `RideStateBus` / `RiderRideStateBus`에 주문번호별 독립 추적(`trackedOrders`, 쿠팡 `2771KD` / 배민 `T2IV0000-6DW1`→`#6DW1`)을 구현해 픽업 시 `접수→픽업` 집계 및 픽업 기준점(`pickedUpKm`, `pickedUpDurationSec`)을 스탬프하고, 배달 완료 시 해당 주문번호의 **`픽업→완료` 실배달 거리·소요시간**을 계산. `DeliveryEventPopup`을 **B안(상단 우측 주문번호 칩 + 좌우 2칸 비교 박스: 좌 직전 구간 / 우 주문번호별 거리·시간)**으로 전면 개편하고 완료 배너 업그레이드 및 설정 미리보기까지 양쪽 앱 동일 반영.
- **검증**: 양쪽 앱 `DeliveryEventPopup`·상태 버스 패리티·OPSEC 점검 후 `main` 푸시, GitHub Actions(`.github/workflows/android-release.yml`) 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-28 #121] 미션보상금·정비비용 입력 `step="100"` HTML5 유효성 버그 수정 (`delivery.yhlee.cloud`)
- **변경 파일**: `delivery-earnings/static/index.html`, `webmail/README.md`
- **내용**: `mission-amount`(`min="1" step="100"`)에서 `10000`원 등 정액 입력 시 HTML5 step 검증이 `1 + 100k`(`9901`, `10001`)만 허용해 저장이 차단되던 버그를 `step="1"`로 수정. `maint-cost`(`step="100"`)도 1원 단위 실결제 금액 입력이 가능하도록 `step="1"`로 통일.
- **검증**: `docker compose up -d --build delivery-earnings`(`cargo test --release` 포함) 및 `https://delivery.yhlee.cloud/` 실서빙 HTML(`mission-amount`·`maint-cost` `step="1"`) 확인 완료.

### [2026-12-27 #120] 배달 로그인 웹사이트 신규 기능 소개·미리보기 갤러리 업데이트 (`delivery.yhlee.cloud`)
- **변경 파일**: `delivery-earnings/{src/handlers.rs,static/{index.html,app.js,styles.css,previews/overlay-popup.png}}`, `webmail/README.md`
- **내용**: `delivery.yhlee.cloud` 로그인 랜딩 페이지에 최신 앱 기능(① 픽업·배달완료 구간별 주행거리·순수 이동시간 4단 팝업 및 2~10초·투명도 슬라이더, ② 쿠팡·배민·볼륨(`+`/`−`)+설치 앱 최대 8개 퀵 오버레이 자유배치/묶음바 2열·위치잠금, ③ 전용 `⚙️ 설정` 경계선 카드 UI) 소개를 추가.
  - 익명 샘플 목업 프리뷰 `static/previews/overlay-popup.png`(`1200×740`) 신규 제작 및 `src/handlers.rs` `/previews/overlay-popup.png` 임베드 라우트 등록.
  - 히어로 미리보기 5번째 탭(`🎛 퀵 오버레이·팝업`), 상단 배지·사용 가이드 STEP 03~04, 전용 앱 2종 비교표(+2행), 핵심 기능 카드(6→8개, 4×2/2×4 반응형 그리드) 및 캐시 버스터(`?v=20261227a`) 반영.
- **검증**: `node --check app.js`, `docker compose up -d --build delivery-earnings`(`cargo test --release` 포함), 로컬(`127.0.0.1:8080`) 및 외부(`https://delivery.yhlee.cloud/`) HTML·JS·CSS·`/previews/overlay-popup.png`(HTTP 200) 실서빙 확인, OPSEC 점검 완료.

### [2026-12-27 #119] 퀵 오버레이 다른 앱 자유 추가·검색 선택 목록 양쪽 앱 지원 (`v2.1.36` · `v1.7.36`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,MainActivity.kt}},README.md}`
- **내용**: Android 11+ 공식 `<queries>` `MAIN/LAUNCHER` 쿼리를 추가해 추가 권한 없이 휴대폰의 모든 실행 가능 앱을 검색·체크(최대 8개, 라이더 추천 앱 ★ 상단 우선 정렬, 실제 앱 아이콘 표시)해 퀵 오버레이에 추가/삭제할 수 있도록 구현. 자유 배치(개별 드래그·좌표 저장) 및 묶음 바(항목 7개 이상 시 자동 2열 컴팩트 그리드) 모두 지원.
- **검증**: XML·Kotlin 구문·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 자동 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #118] 로컬 앱 전용 `⚙️ 설정` 화면 신설 & 웹앱 설정 경계선·버튼 구분 개편 (`v2.1.35` · `v1.7.35`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/ledger/MainActivity.kt},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/res/drawable/{bg_settings_card.xml,bg_settings_card_highlight.xml},src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/rider/MainActivity.kt},README.md}`
- **내용**: 로컬 앱 상단 헤더에 `⚙️ 설정` 버튼과 6개 테두리 카드로 구성된 전용 `settingsSection` 화면(뒤로가기 지원)을 신설해 퀵 오버레이·팝업·HUD·단속·자동수집·세금/백업·업데이트 설정을 한눈에 찾도록 개선. 웹앱은 `page_settings_hub` 모든 카드에 테두리 drawable(`bg_settings_card`·`bg_settings_card_highlight`)과 내부 구분선을 적용하고 최상단에 퀵 오버레이/팝업/HUD 카드를 배치했으며, 경계선 없던 `showCameraHubDialog()` 목록을 섹션별 테두리 버튼 카드로 교체.
- **검증**: XML·Kotlin 구문·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 자동 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #117] 퀵 오버레이 쿠팡·배민 아이콘 전체화면 확대 긴급 수정 (`v2.1.34` · `v1.7.34`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/QuickOverlayService.kt},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderQuickOverlayService.kt},README.md}`
- **내용**: `createAppBubble()` 내부 `FrameLayout` 자식의 `MATCH_PARENT`가 `WRAP_CONTENT` 오버레이 창에서 전체 화면 높이로 팽창하던 문제를 수정. 모든 자식 뷰에 명시적 `sizePx × sizePx` 적용 + 자유 배치 창 `WindowManager.LayoutParams(estW, estH)` 고정으로 정확한 정원 크기(`40~68dp`) 보장.
- **검증**: Kotlin 구문·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 자동 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #116] 쿠팡·배민 원탭 전환 + 볼륨 조절(+/-) 퀵 오버레이 양쪽 앱 추가 (`v2.1.33` · `v1.7.33`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,MainActivity.kt,RideTrackerService.kt,LocalAccessibilityService.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,MainActivity.kt,RiderRideService.kt,RiderAccessibilityService.kt}},README.md}`
- **내용**: Android 11+ `<queries>`에 `com.coupang.mobile.eats.courier`·`com.woowahan.bros`를 등록하고, 실제 앱 아이콘 기반 원탭 전환 + `AudioManager` 볼륨(`+`/`−`) 플로팅 오버레이 서비스(`QuickOverlayService` / `RiderQuickOverlayService`)를 양쪽 앱에 동일 구현. 자유 배치(개별 드래그) / 묶음 바(일괄 드래그), 운행 중 자동 / 항상 표시, 버튼별 ON/OFF, 볼륨 대상(미디어/벨소리/알림음), 크기(`40~68dp`)·불투명도(`25~100%`)·위치 잠금·위치 초기화 옵션을 모두 제공(기본 꺼짐).
- **검증**: Kotlin 구문·XML·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 자동 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #115] 픽업·배달완료 팝업 기본 5초 연장 및 시간·투명도 설정 UI 추가 (`v2.1.32` · `v1.7.32`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}},README.md}`
- **내용**: 픽업·배달완료 팝업 기본 노출 시간을 `5초`로 늘리고, `delivery_popup_prefs` SharedPreferences 기반으로 표시 시간(`2~10초`, 프리셋 `3/5/7/10초`) 및 불투명도(`30~100%`, 기본 `95%`, 프리셋 `40/60/80/100%`, 실시간 알파 반영 + 다이얼로그 내 미리보기)를 슬라이더로 조절할 수 있는 `⏱ 팝업 시간·투명도 설정` 메뉴를 양쪽 앱에 추가(불투명도는 `CameraAlertPopup`에도 공용 적용).
- **검증**: Kotlin 구문·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 자동 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #114] 픽업·배달완료 팝업 구간별 이동시간·총 소요시간 추가 및 4단 팝업 크기 확장 (`v2.1.31` · `v1.7.31`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}},README.md}`
- **내용**: `RideStateBus` / `RiderRideStateBus` 1초 타이머에서 구간 순수 이동시간(`batchLegMoveSec`, 조리대기 중 실주행 `>=6km/h` 보정)과 배치 전체 소요시간(`batchElapsedSec`)을 추적하고, `DeliveryEventPopup`을 3~4단 넉넉한 카드(`screenW - 16dp`, 최대 `440dp`, 최소 높이 `112dp/94dp/76dp`, 노출 `4.2초`)로 확장해 구간 거리+이동시간 행과 누적/총 요약 행(`⏱ 누적 ...` / `🏁 N건 총 ...`)을 분리 표시하도록 양쪽 앱 동시 반영.
- **검증**: Kotlin 구문·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #113] 픽업·배달완료 팝업 구간별 GPS 주행거리 표시(콜→픽업 · 픽업→픽업 · 픽업→배달 · 배달→배달) (`v2.1.30` · `v1.7.30`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}},README.md}`
- **내용**: 기존 배치 최종 완료 시 총 주행거리만 표시하던 방식을 구간별 마일스톤(`CALL`/`PICKUP`/`DELIVER`) 추적으로 확장. 픽업 완료 팝업에 `콜→픽업` / 다건 연속 `픽업→픽업 (누적)` / 추가 콜 `배달→픽업 (누적)` 구간 거리를 표시하고, 배달 완료 팝업에도 `픽업→배달 (총/누적)` 및 다건 최종 `배달→배달 · N건 총` 거리를 모두 표시하도록 양쪽 앱에 동일 적용.
- **검증**: Kotlin 구문·OPSEC 검증 후 GitHub `main` 푸시, `.github/workflows/android-release.yml` 자동 빌드·서명 및 `https://delivery.yhlee.cloud` 자동 게시·APK 무결성 확인.

### [2026-12-27 #112] 픽업·배달완료·후면카메라 팝업 박스 확장 및 글자 잘림 수정 (`v2.1.29` · `v1.7.29`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt}},README.md}`
- **내용**: `WRAP_CONTENT` + 고정 `maxWidth` + `maxLines=1` + 시스템 `sp` 배율 조합으로 3줄 완료 팝업(금액·주행거리·상호명)이 좁아 글자가 잘리던 문제를 해결. 화면 폭 기준 카드 너비(`screenW - 20dp`, `300~420dp`), 텍스트 컬럼 `weight=1f`, `maxLines=2`, `COMPLEX_UNIT_DIP` 폰트 크기·최소 높이(`88dp`/`74dp`) 및 여백을 양쪽 앱 `DeliveryEventPopup`·`CameraAlertPopup`에 일괄 적용.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-27 #111] 배달 수락~최종 완료 주행거리 계산 및 마지막 완료 팝업 표시 (`v2.1.28` · `v1.7.28`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`
- **내용**: 콜 수락(`주문 수락`/`배차수락`) 또는 `콜대기 → 배달중/조리대기` 진입 시점의 GPS 누적 거리를 기준으로 최종 배달 완료 시점까지의 실제 이동 거리를 계산해 마지막 완료 팝업에 강조 줄(`📍 주행 X.Xkm` / 2건 이상 묶음은 중간 건에서 리셋하지 않고 마지막 건 종료 시 `📍 N건 주행 X.Xkm`)로 표시. 금액 업그레이드 팝업(`DELIVER_UPGRADE`/지도 차액 보강)에서도 주행거리를 보존하고, 미성사 수락 자동 정리(`clearStaleUnstartedBatch`) 및 미리보기·진단 로그(`dist=`) 반영.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-26 #110] 쿠팡 복귀 직후 기본 대기 지도 순간 노출 가짜 배달완료 원천 차단 & 상호명 `'원'` 파서 수정 (`v2.1.27` · `v1.7.27`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},README.md}`
- **내용**: ① 쿠팡 복귀 시 `오프라인` 스켈레톤 직후 ~1초간 기본 대기 지도(`온라인 상태입니다`/`대기 주문 탭`)가 깜빡일 때 `isWaitingScreen`이 가짜 `배달 완료(0원)`를 띄우던 문제를 4.5초 복귀 가드 + 8초 연속 유지 디바운스 + 실제 촬영·전달 제출(`배달 완료 사진`/`밀어서 배달 완료`/`촬영`/`직접 전달했나요`) 또는 지도 수입(`￦`/`오늘 수입`) 증가 근거 필수 조건으로 원천 차단 ② `extractStoreName`에서 `contains("원")`을 `WON_REGEX`로 바꾸고 UI 라벨(`주문 번호` 등)을 제외해 `'원'`이 포함된 매장명이 정상 표시되도록 수정.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-26 #109] 쿠팡 앱 복귀 `오프라인` 스켈레톤 가짜 배달완료·취소 알림 오인식·다건 픽업 중복 차단 (`v2.1.26` · `v1.7.26`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,LocalAccessibilityService.kt,DeliveryEventPopup.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderAccessibilityService.kt,DeliveryEventPopup.kt}},README.md}`
- **내용**: ① 다른 앱에서 쿠팡으로 복귀할 때 잠깐 렌더링되는 `지도/NAVER/오프라인` 스켈레톤이 `isWaitingScreen`으로 오판되어 매 복귀마다 가짜 `배달 완료(0원)` 팝업·완료 건수 부풀림·조리대기 타이머 초기화를 유발하던 버그를 수정(`오프라인` 단독 조건 제거 + 스켈레톤/네트워크 오류 팝업 선제 무시) ② 주문 취소 알림(`현재 주문이 취소되었습니다 / 보상금 지급, 배달 완료율 영향 없음`)의 `DELIVER_COMPLETE` 오인식 및 가짜 `픽업 완료(0초)`·`pickedUp=true` 오염 차단(`isCancelNotice` 및 `classifyCtaText` 제외어 확장) ③ `pickedUpOrderKeys`로 이미 픽업한 주문의 중복 픽업 팝업 차단 및 다건 후속 픽업 이동 시 `markHeadingToStore` 추가 ④ 팝업·덤프에 `[로컬]`/`[웹]` 태그 추가 및 `더 넓은 지역에서 찾는 중`·`신규배차를 켜고 배달을 시작하세요` 반복 덤프 60초 1회 억제.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-26 #108] 쿠팡 신규주문 OFF 토스트 픽업 오인식 차단 (`v2.1.25` · `v1.7.25`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},README.md}`
- **내용**: 쿠팡 신규 주문 그만 받기 직후 하단에 표시되는 안내 스낵바 `"남은 배달 완료 후 운행을 종료합니다."`가 `DELIVER_COMPLETE` CTA로 오인되어 가짜 `픽업 완료` 팝업을 띄우던 버그를 `classifyCtaText` 안내문 제외(`남은배달`/`운행`/`종료`/`합니다`/`습니다`/`그만`)와 쿠팡 `픽업` 화면 이중 가드로 차단.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-25 #107] 후면카메라 알림 사각지대 해소 & 바로 픽업 팝업 보강 (`v2.1.24` · `v1.7.24`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideTrackerService.kt,LocalAccessibilityService.kt,LocalLedgerDb.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideService.kt,RiderAccessibilityService.kt,QueueDbHelper.kt}},README.md}`
- **내용**: ① 후면카메라 주행 방위각 만료 30초→180초(신호대기 후 유지), 교차로 진입 사각지대(90m→30m) 해소, 커브·지하차도 허용 범위(`accuracy<=75m`, `relAngle<=48°`, `camBearing<=65°`, `speed>=6km/h`) 완화 및 `[POPUP] CAM` 덤프 로깅 추가 ② 공유 카메라 동기화 시 반대 방향 카메라 누락 방지 ③ 매장 도착 후 조리대기 없이 곧장 픽업한 경우에도 `픽업 완료 · 바로 픽업` 3.5초 팝업이 뜨도록 보강.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-25 #106] 픽업·배달완료·후면카메라 팝업 미표시 근본 수정 (`TYPE_ACCESSIBILITY_OVERLAY`, `v2.1.23` · `v1.7.23`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}},README.md}`
- **내용**: 실운행 덤프에서 `PICKUP`/`DELIVER` 감지는 정확히 성공(`shown=true`)했으나 실제 화면에 팝업이 보이지 않던 원인을 해결. ① `AccessibilityService` 호스트 기반 **`TYPE_ACCESSIBILITY_OVERLAY`** 최우선 사용으로 Android 12+ `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`·비시각적 `applicationContext` 제약 우회(미연결 시 `WindowContext` + `TYPE_APPLICATION_OVERLAY` 폴백) ② `alpha=0f` 사전 애니메이션 투명 고착 제거(`alpha=1f` + `Animation_Toast` 3.5초) ③ 메인 스레드 동기 `addView` 실제 결과(`ok:a11y`/`ok:overlay`/`fail:...`)를 `[POPUP]` 로그 및 미리보기 토스트에 반영 ④ 마이페이지 배너 회전에 따른 동일 파싱 덤프 60초 1회 억제.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-25 #105] 배민 수익 파밍·비운행 화면 보호·2단계 전달완료·2콜 개별 조리대기 전면 보강 (`v2.1.22` · `v1.7.22`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalAccessibilityService.kt,LocalLedgerDb.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},README.md}`
- **내용**: ① 배민 `배달내역` 과거 완료 행의 `전달완료` 배지가 CTA로 잡혀 `배달중`·유령 완료(+1건)를 유발하던 비운행 보호 구멍을 `isStrictNonRideScreen`으로 원천 차단 ② 배민 06:00 운행일 경계(`baeminBusinessDate`), `마이페이지` 탭 550ms 레이스 가드, `배달내역`·지도 `오늘 수입` 교차검증 및 기본 `오늘` 탭 수집 복구 ③ 배민 `배달완료/배달료` 배너 및 지도 `오늘 수입` 증가분으로 당일 수익 실시간 자동 보강(공식 합계 승격 지원) ④ 배민 1차/2차 `전달 완료` 확인창 분리(1.8초 폴백), 시트 접힘 주문 전환 감지, 2콜 개별 조리대기시간 계산, 배민 대기화면 덤프 60초 1회 억제.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-25 #104] 쿠팡·배민 다건 픽업/배달완료 3초 팝업 오발동 및 미표시 근본 수정 (`v2.1.21` · `v1.7.21`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,RideStateBus.kt,LocalAccessibilityService.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,RiderRideStateBus.kt,RiderAccessibilityService.kt}},README.md}`
- **내용**: ① 다건 배달 완료(`orderCompleted=true`)·사진 촬영/전달 화면에서 픽업 팝업 오발동 원천 차단 및 완료 팝업 2.8초 덮어쓰기 보호 ② 쿠팡 접힌 매장 픽업 시트 `WAIT_COOK` 감지·2콜 연속 픽업 주문코드 전환 감지·쿠팡 가게명 추출·운행 중 `380ms` 빠른 스캔 ③ 2차 연속 배달 완료(25초 이내) 주문코드 `completionKey` 보강·쿠팡 지도 `￦` 수입 증가분 차액 보강 ④ 진단 로그 대기화면 반복 도배 방지(60초 1회)·`48KB` 확장·`[POPUP]` 이벤트 기록.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-25 #103] 배달 픽업완료(조리대기시간)·배달완료(배달료) 3초 플로팅 팝업 추가 (`v2.1.20` · `v1.7.20`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RideStateBus.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RiderRideStateBus.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}},README.md}`
- **내용**: 운행 중 배민·쿠팡에서 픽업 완료 시 측정된 조리대기시간과 가게명을, 배달 완료 시 추출한 배달료(가격)와 누적 완료 건수를 배민·쿠팡 앱 위에 터치 투과(`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`) 오버레이 팝업으로 **3초간** 띄웠다 자동 제거되도록 구현(후면카메라 팝업과 자동 위치 회피, 버튼 클릭 직후 뜨는 완료 배너·지도 수입 증가분으로 배달료 즉시 보강)하고 양쪽 앱 설정에 미리보기 버튼 추가.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 서명 빌드 및 `https://delivery.yhlee.cloud` 자동 게시·무결성 검증.

### [2026-12-25 #102] GitHub 공개 저장소 시크릿·개인정보 전수 점검 및 OPSEC/`.gitignore`/CI 하드닝 + `AGENTS.md` 공유 규칙 추가
- **변경 파일**: `AGENTS.md`(신규), `.gitignore`, `.env.example`(신규), `docker-compose.yml`, `.github/workflows/android-release.yml`, `arcade-web/{static/index.html,README.md}`, `delivery-earnings/README.md`, `delivery-ledger-android/README.md`, `delivery-rider-android/README.md`, `docker_http/README.md`, `mac-monitor/README.md`, `omok-web/README.md`, `tetris-web/README.md`, `webmail/README.md`
- **점검 결과**:
  - 전체 16개 커밋·232개 추적 파일·프리뷰 이미지 18개·GitHub Releases·Actions 로그 전수 점검 결과 **실제 API 키·비밀번호·해시·키스토어·`.env`·운영 DB 유출 0건** 확인(커밋 이메일도 전부 GitHub noreply).
- **조치 내용**:
  - **로컬 경로·IP·계정명 마스킹**: `arcade-web/static/index.html`의 빈 안내 문구에서 로컬 홈 절대경로 제거(`arcade-web/roms/`), `docker-compose.yml` 외장 M.2 SSD 롬 마운트를 루트 `.env`(`ARCADE_EXTERNAL_ROMS_DIR`, `.gitignore` 제외) 변수로 분리하고 `.env.example` 추가, 전 하위 `README.md`의 로컬 홈/Windows/외장 SSD 경로·공인 IP·내부 LAN IP·타 사용자 계정명 플레이스홀더 치환.
  - **`.gitignore` 보강**: 최근 추가된 `**/user-profiles.json`과 `**/local.properties`, `**/keystore.properties`, `delivery-rider-android/out/`, `delivery-ledger-android/out/`, `arcade-web/roms-external/`, `**/backup/`, `**/*.plist` 추가.
  - **CI 워크플로 개선**: `.github/workflows/android-release.yml`의 공개 GitHub Release APK 백업 단계를 `vars.PUBLISH_GITHUB_RELEASE == 'true'` 옵트인으로 전환(`delivery.yhlee.cloud` 자동 게시·인앱 업데이터는 기존대로 유지).
  - **세션 간 공유 규칙 (`AGENTS.md`)**: 향후 Git 커밋·푸시 및 문서 작성 시 모든 작업 세션(`ae1bf32d-ad12-409d-aec0-97d85a9dbd30` 포함)이 자동 참조할 보안·개인정보 체크리스트를 루트 `AGENTS.md`에 영구 기록.
- **참고/후속 선택 사항**:
  - 기존 공개 GitHub Releases 4건(`rider-v1.7.18/19`, `ledger-v2.1.18/19`) 삭제나 프리뷰 지도(`delivery-earnings/static/previews/{route-map,camera-hud}.png`) 지역 교체 여부는 운영자 판단에 따라 별도 진행.
  - 과거 Git 커밋 히스토리에는 시크릿 유출이 없으나 문서상 옛 IP/로컬 경로까지 완전 삭제가 필요하면 별도로 히스토리 재작성(`git filter-repo`) 검토.

### [2026-12-25 #101] 전 서비스 회원가입(웹메일·SSO / 배달 / 오락실) 이름·전화번호·개인정보 수집 이용 동의 필수화 (`?v=20261225b`)
- **변경 파일**: `webmail/{app/app.py,app/templates/{base,signup,admin}.html,app/static/style.css,README.md}`, `delivery-earnings/{src/{models,db,handlers,mail}.rs,static/{index.html,styles.css,app.js},README.md}`, `arcade-web/{src/{db,handlers,mail}.rs,static/{index.html,styles.css,app.js},README.md}`
- **내용**:
  - **웹메일·SSO (`/signup`, `/admin`)**: 이름(2~30자)·전화번호(9~11자리 정규화)·「개인정보 보호법」 제15조 기준 수집·이용 동의서 및 필수 체크박스 추가, `pending-users.json` 및 승인 후 소유자 전용 프로필 저장소(`/var/mail/user-profiles.json`, `0600`)에 보존하고 계정 삭제·거절 시 지체 없이 파기. 가입 알림 메일과 `/admin` 대기/활성 계정 표에 이름·전화번호 표시.
  - **배달 수익 대시보드 (`delivery-earnings`)** 및 **오락실 (`arcade-web`)**: `users` SQLite 테이블에 `full_name`·`phone`·`privacy_agreed_at` 자동 마이그레이션, 백엔드 필수 검증(`400`), 가입 알림 메일·승인 확인 페이지·관리자 모달 표시 연동(오락실 프라이빗 로그인 외형 유지).
- **검증**: `py_compile`/`node --check`/`cargo test --release`, 3개 컨테이너 재배포, 실 HTTPS 폼 렌더링(`200`), 이름 누락·전화번호 오류·동의 미체크 `400` 차단 6건, `webmail` 검증기 테스트, SQLite 컬럼 마이그레이션 및 `docker builder prune -af`(여유 `36 GiB`) 확인.

### [2026-12-25 #100] 배달·오목/장기/체스·웹메일·통합 SSO 로그인 화면 실사용 이미지 미리보기 & 사용 가이드 전면 개편 (오락실 비공개 유지)
- **생성/변경 파일**: `delivery-earnings/{src/{handlers,main}.rs,static/{index.html,styles.css,app.js,previews/*.png},README.md}`, `omok-web/{src/{handlers,main}.rs,static/{index.html,janggi.html,chess.html,styles.css,previews/*.png},README.md}`, `webmail/{app/templates/{base,login}.html,app/static/{style.css,img/preview-webmail.png},README.md}`, `auth-sso/{src/{handlers,main}.rs,static/{index.html,styles.css,app.js,previews/*.png},README.md}`
- **내용**:
  - **배달 수익 대시보드 (`delivery.yhlee.cloud`)**: 가장 공들인 2컬럼 랜딩 + 4종 실사용 화면 탭(통합 대시보드·VWorld GPS 경로/MP4·후면단속 2초 팝업/HUD·자동화/OCR) + 클릭 확대 라이트박스 + 3분 시작 가이드(4단계) + Android 2종 앱 비교표 + 6대 기능 상세 카드 구성.
  - **한글 오목 · 장기 · 체스 (`omok.yhlee.cloud`, `/janggi`, `/chess`)**: 종목별 실제 대국 화면 미리보기, 3종 보드게임 전환 탭, 4단계 사용 가이드를 스티키 SSO 로그인 카드와 나란히 배치.
  - **웹메일 (`mail.yhlee.cloud/login`)**: 받은편지함(안읽음 볼드·수신 확인) + 스마트폰 실시간 푸시 미리보기(`preview-webmail.png`)와 3단계 시작 가이드 추가(기존 회원가입 화면·CSRF·비밀번호 토글·Caps Lock 경고 유지).
  - **통합 로그인 (`auth.yhlee.cloud`)**: 5개 공개 서비스(배달·웹메일·오목·장기·체스) 전환 미리보기 탭과 3단계 SSO 이용 가이드 추가(자체 `/previews/:name` 서빙으로 `img-src 'self'` CSP 유지).
  - **저작권 보호**: `arcade-web`은 일절 수정하지 않고 기존 비공개 상태 그대로 유지했으며, 타 사이트 로그인 전 쇼케이스에도 오락실을 노출하지 않음.
- **검증**: JS 문법 점검(`node --check`), 3개 Rust 컨테이너 `cargo test --release` + `webmail` 재빌드·기동, 10개 페이지/헬스 및 13개 미리보기 PNG(`200 image/png`)·미존재 `404` 확인, `arcade-web` 변경 0건 확인, `docker builder prune -af` 정리(여유 `36 GiB`).

### [2026-12-25 #99] 배민·쿠팡 앱 위 2초 후면단속 경고 팝업 오버레이 추가 (`v2.1.19` · `v1.7.19`, GitHub Actions 첫 자동 배포)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{CameraAlertPopup.kt,RideTrackerService.kt,MainActivity.kt}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{CameraAlertPopup.kt,RiderRideService.kt,MainActivity.kt}},README.md}`
- **내용**: 운행 중 전방 후면단속 1차 예고·2차 감속 경고 시 미니 HUD 켜짐 여부와 무관하게 배민·쿠팡 앱 상단에 터치를 방해하지 않는 제한속도 표지판형 경고 팝업을 2.2초간 띄웠다 사라지게 구현하고, 후면단속 설정에 미리보기 버튼 추가.
- **검증**: GitHub `main` 푸시 후 `.github/workflows/android-release.yml` 클라우드 자동 빌드 → `delivery.yhlee.cloud` 자동 게시·무결성 통과 확인.

### [2026-12-24 #98] GitHub Actions 자동 서명 APK 빌드·게시 파이프라인 + 양쪽 폰 앱 백그라운드 자동 업데이터 (`delivery-earnings` · `v2.1.18` · `v1.7.18`)
- **변경 파일**: `.github/workflows/android-release.yml`, `scripts/setup-github-apk-secrets.sh`, `docker-compose.yml`, `delivery-earnings/{Cargo.toml,src/{main.rs,handlers.rs,ocr.rs},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{xml/file_paths.xml,layout/activity_main.xml},java/cloud/yhlee/ledger/{AppUpdater.kt,AppUpdateWorker.kt,AuthClient.kt,SecureAuthStore.kt,MainActivity.kt}}},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{xml/file_paths.xml,layout/activity_main.xml},java/cloud/yhlee/rider/{AppUpdater.kt,AppUpdateWorker.kt,BootReceiver.kt,MainActivity.kt}}},out/version.json,README.md}`
- **내용**: ① `.github/workflows/android-release.yml` 구축(`main` 푸시 시 변경된 앱만 `ubuntu-latest` x86_64에서 기존 서명 키로 ~1~2분 빌드 → ZIP·`APK Sig Block 42`·SHA-256 검증 → `POST https://delivery.yhlee.cloud/api/webhook/apk/publish` 자동 게시 + GitHub Release 백업; 시크릿 미등록 시 실패 대신 안내 노티스 출력) 및 로컬 안전 시크릿 복사 스크립트 `scripts/setup-github-apk-secrets.sh` 추가 ② `delivery-earnings`에 상수 시간 `APK_DEPLOY_TOKEN` 검증·서명/SHA-256/다운그레이드 검사·원자적 교체 게시 API 및 `version_code`·`sha256` 조회/다운로드 API 추가 ③ 양쪽 안드로이드 앱에 `WorkManager` 4시간 백그라운드 감지·사전 다운로드·SHA-256 검증·알림 및 홈 상단 원탭 설치 배너(`FileProvider` + `REQUEST_INSTALL_PACKAGES`) 탑재.
- **검증**: `delivery-earnings:arm64` `cargo test --release`·배포(`health=200`, `MOUNT_WRITABLE=OK`), 실HTTPS 게시 테스트(`401`/`400`/`200`), `local v2.1.18` (`2,245,376 bytes`)·`web v1.7.18` (`2,244,388 bytes`) ZIP·v2/v3 서명 블록·SHA-256 통과, `/app/apk-local`·`/app/apk`·외장 SSD 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `37 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #97] 배민 마이페이지 자동수집 오차단 버그 수정 + 웹 연동 앱 동기화 직후 자동 새로고침 (`v2.1.17` · `v1.7.17`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderAccessibilityService,RiderNotificationService,RetryWorker,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: ① 배민 `마이페이지` 하단의 `"정산내역"` 메뉴 버튼과 백그라운드 React Native 지도 스택 때문에 `parseBaeminMyPage`가 항상 `0건`으로 차단되던 버그를 양쪽 앱 모두 수정(`isStrictSettlementDetailScreen`·`isForegroundMapScreen`)하고, 지도 `오늘 수입` 영구 캐시·`오늘`/`어제` 클릭 추적 및 즉시 재스캔 추가 ② 웹 연동 앱에서 웹훅 동기화가 방금 완료되었을 때 `MainActivity`가 `onResume()`/1초 틱에서 즉시 대시보드를 재조회(`lastServerSyncAtMs`)하도록 보강.
- **검증**: `local v2.1.17` (`2,082,701 bytes`)·`web v1.7.17` (`2,232,036 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `delivery-earnings` 헬스체크 `200`, `docker builder prune -af`(내장 SSD 여유 `36 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #96] 후면단속카메라 내비게이션형 전방 예측 경고 + 웹 지도 보기 모달 (`delivery-earnings` `?v=20261224d` · `v2.1.16` · `v1.7.16`)
- **변경 파일**: `delivery-earnings/{src/camera_sync.rs,static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/RideTrackerService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderRideService.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: ① 양쪽 Android 앱의 후면단속 알림을 단순 원형 반경에서 **내비게이션형 전방 코리더(`≤38°`/측면 `≤50~70m`) + 단속 방위각 일치(`≤55°`) + 실제 접근·속도(`≥10km/h`)·통과 잠금 + 과속 시에만 2차 감속 경고**로 전면 교체하고 제보 시 주행 방위각 자동 기록 추가 ② 파주 운정 6개 단속 지점 방위각 보강 및 웹 대시보드 `🗺️ 지도에서 보기` VWorld 인터랙티브 단속 지도 모달 추가.
- **검증**: `delivery-earnings:arm64` `cargo test --release`·배포(`health=200`, `app.js?v=20261224d`), `local v2.1.16` (`2,082,137 bytes`)·`web v1.7.16` (`2,230,884 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `35 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #95] 운행 종료 저장 조기 취소(유실) 버그 수정 + 15초 자동 임시저장·중단 자동복구 (`v2.1.15` · `v1.7.15`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus,RideTrackerService,MainActivity}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRideService,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 운행 종료 직후 `stopSelf()` → `onDestroy()` → `bgExecutor.shutdownNow()`가 실행되며 DB 저장·웹훅 업로드 스레드를 중도 취소하던 치명적 버그를 수정(저장·전송·대기열 적재 완료 후 `stopSelf()` 호출 및 graceful `shutdown()`). 또한 운행 중 15초마다·단계 변경마다 원자적 임시 파일(`active_ride_draft.json` / `active_rider_draft.json`)을 기록해 앱 업데이트·OS 강제종료 시에도 다음 실행에서 미저장 운행을 자동 복구하도록 구현.
- **검증**: `local v2.1.15` (`2,080,373 bytes`)·`web v1.7.15` (`2,228,956 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `37 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #94] 배민 완료 수익 자동수집 보강 + 당일 다회 운행 1개 통합 지도·동영상 (`delivery-earnings` `?v=20261224c` · `v2.1.14` · `v1.7.14`)
- **변경 파일**: `delivery-earnings/{src/{main.rs,handlers.rs},static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalAccessibilityService,RouteVideoExporter,RideTimelineView,MainActivity}.kt},gradle.properties,out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderAccessibilityService,ApiClient,RiderRouteVideoExporter,RiderRouteMapView,MainActivity}.kt},gradle.properties,out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **배민 완료 수익 누락 해결**: 양쪽 Android 앱에 배민 실시간 지도 `오늘 수입` 캐싱 + `마이페이지` 요약(`완료건수 · 수입`) 3중 날짜 검증 파서 + `배달내역` 로딩 지연 시 `650ms` 1회 자동 재스캔(`700ms` 빠른 재시도 창) + 과거 배달 상세 영수증 `배달중` 오인 차단(`isReceiptDetail`) 적용.
  - **당일 여러 회 운행 1개 통합 지도·동영상**: 웹 대시보드(`mergeRideSessionsForDate` + 테이블 통합 행 + 모달 전환 버튼), 로컬 앱(`mergeDailySessions`), 웹 연동 앱(`GET /api/webhook/rides-by-date/:work_date` + `mergeDailyDetails`) 3곳 모두에서 같은 날 나눠 운행한 기록을 시간순 통합(휴식 구간 `[lat, lng, 1]` 점프선·파란선 번짐 차단, 마커 번호 1번부터 연속 재부여)해 단일 PNG/MP4로 생성 가능하도록 구현.
- **검증**: `delivery-earnings:arm64` `cargo test --release`·배포(`health=200`, `app.js?v=20261224c`), `local v2.1.14` (`2,078,809 bytes`)·`web v1.7.14` (`2,226,600 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `34 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #93] 미니 HUD 투명도 조절 + 후면단속 오제보 취소·삭제·동기화 정리 (`delivery-earnings` · `v2.1.13` · `v1.7.13`)
- **변경 파일**: `delivery-earnings/{src/{models.rs,db.rs,handlers.rs,main.rs},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{SecureAuthStore,FloatingHudService,LocalLedgerDb,CameraSyncClient,RideTrackerService,MainActivity}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{SecureStore,RiderFloatingHudService,QueueDbHelper,ApiClient,RiderRideService,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 양쪽 Android 앱에 미니 HUD 투명도 조절(HUD 상단 `◐` 원터치 순환 + 앱 내 `25~100%` 실시간 슬라이더)과 잘못 제보한 후면단속 지점 취소/목록 삭제(HUD `📷` 길게 누르기·`↩️ 방금 제보 취소`·`📋 등록 지점 보기 · 삭제` → 서버 `POST /api/cameras/delete-near`·`/api/webhook/camera/delete-near` 동시 삭제) 및 공유 DB 동기화 시 웹 삭제 지점 자동 정리(`replaceSharedCameras`)를 통합 적용.
- **검증**: `delivery-earnings:arm64` `cargo test --release`·배포(`health=200`, 미인증 신규 API `401`), `local v2.1.13` (`2,072,349 bytes`)·`web v1.7.13` (`2,219,168 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.518 GB` 회수, 내장 SSD 여유 `35 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #92] `delivery.yhlee.cloud` 후면단속카메라 공공데이터포털 주간 자동 등록 및 브이월드 주소 검색 추가 (`?v=20261224`)
- **생성·변경 파일**: `delivery-earnings/{src/{camera_sync.rs,models.rs,db.rs,handlers.rs,main.rs},static/{index.html,app.js},README.md}`
- **내용**: `delivery-earnings` 서버가 경찰청 `전국무인교통단속카메라표준데이터`(`data.go.kr`, `pk=15028200`)에서 주정차 CCTV를 제외한 전국 후면·양방향 단속카메라 및 경기북부(파주·고양) 공개 후면지점을 기동 시·매주 자동 등록하도록 구현(`POST /api/cameras/auto-sync` 수동/지역 전체 동기화 및 `GET /api/cameras/geocode` 브이월드 주소→좌표 검색, EUC-KR CSV 자동 감지 포함). 양쪽 Android 앱은 별도 재빌드 없이 운행 시작 시 기존 `/api/cameras`·`/api/webhook/cameras`로 자동 동기화.
- **검증**: `node --check`, `cargo test --release` 통과, `delivery-earnings:arm64` 배포 직후 자동 동기화 실측(`44,933건 스캔 → 298건 자동 등록`), `health=200`, 미인증 신규 2개 API `401`, `docker builder prune -af`(`1.788 GB` 회수, 내장 SSD 여유 `38 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-24 #91] 배민 대기화면 `배달중` 고정 버그 수정 · 콜 수락 후 운행 시작 즉시 감지 (`v2.1.12` · `v1.7.12`)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService,RideTrackerService}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService,RiderRideService}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 배민 실시간 대기 지도(`지도`+`NAVER`) 하단 시트의 `프로모션`·`배달미션`·`마이페이지` 문구가 `NON_RIDE_SCREEN_MARKERS`에 걸려 `배달중 → 콜대기` 복귀를 막던 버그를 해결(`!isLiveMapScreen && ctas.isEmpty()`, `신규배차를 켜고`·`오프라인` 대기 마커 보강, 지도 화면 미션 자동덤프 제외). 또한 콜 수락 후 운행 시작 시 `lastPhaseSwitchMs = 0L` + `requestImmediatePhaseScan()`(`0ms`/`800ms`)으로 즉시 활성 주문을 감지하고, 수동 `배달중` 전환 시 `activeOrderPlatform` 초기화·동일 단계 확인 시 25초 보호 즉시 해제·명시적 완료 팝업 `bypassClickHold = true`를 양쪽 APK에 반영.
- **검증**: `local v2.1.12` (`2,067,489 bytes`)·`web v1.7.12` (`2,214,848 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local`·`/app/apk`(`health=200`) 및 외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(`2.728 GB` 회수, 내장 SSD 여유 `37 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-23 #90] 배달 완료건수 공식 일치 + 유령 중복 카운트 차단 + 모바일 배터리 절전 통합 패치 (`webmail` SSE · `delivery-earnings` `?v=20261223b` · `v2.1.11` · `v1.7.11`)
- **변경 파일**: `webmail/{Dockerfile,app/app.py}`, `delivery-earnings/{static/{app.js,index.html},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/res/xml/accessibility_service_config.xml,src/main/java/cloud/yhlee/ledger/{RideStateBus,RouteVideoExporter,MainActivity,RideTrackerService,FloatingHudService,LocalAccessibilityService}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/res/xml/accessibility_service_config.xml,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRouteVideoExporter,MainActivity,RiderRideService,RiderFloatingHudService,RiderAccessibilityService,MailPushClient,MailPushService}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **공식 완료건수 우선 일치 & 유령 중복 카운트 차단**: 웹·로컬 APK·웹 연동 APK 3곳의 지도·PNG·동영상에서 당일 공식 수입 건수(`dayDeliveries > 0`)를 최우선 표시해 `34건` vs 공식 `32건` 불일치를 즉시 해소하고, 양쪽 `RideStateBus`에 배달 완료 직후 25초간 닫히는 배달 화면 잔상으로 인한 `WAIT_CALL → DELIVERING` 유령 역전환 차단을 추가.
  - **모바일 배터리 절전 최적화**: ① 양쪽 운행 서비스에서 `GPS_PROVIDER`(`4s / 12m`) 사용 시 `NETWORK_PROVIDER` 동시 요청을 제거해 `Google Play 서비스` NLP/Wi-Fi·셀 스캔 배터리 소모 대폭 감소 + 알림바 갱신 `15s` ② 양쪽 플로팅 HUD `ACTION_SCREEN_OFF` 시 완전 정지 및 화면 켜짐 시 적응형 주기(운행 `1s` / 대기 `5s`, 웹 HUD HTTP 폴링 `45s`/`120s`, 로컬 DB 리로드 `15s`/`30s`) ③ 양쪽 접근성 서비스 화면 꺼짐 즉시 중단 + `rootInActiveWindow` IPC 전 스로틀(`0ms`/`500ms`/`1.1s`/`3.5s`) + `notificationTimeout="500"` ④ `webmail` Gunicorn `--timeout 300` 및 `/api/push/stream` SSE `240s` 사이클 / `45s` keepalive / `3.0s` 스캔(클라이언트 `readTimeout 90s`, 재연결 대기 `2s`)으로 LTE 라디오 깨어남 최소화.
- **운영 영향**: `webmail` 컨테이너 재생성으로 기존 웹메일 브라우저 인메모리 세션은 재로그인이 필요하며, 모바일 푸시 토큰(`/var/mail/push-tokens.json`)은 영속 유지되어 자동 재연결됨.
- **검증**: `node --check`, `py_compile`, `delivery-earnings:arm64`·`webmail:arm64` 재배포(`delivery/health=200`, 미인증 `/api/rides=401`, `app.js?v=20261223b`, `mail/login=200`, 미인증 `/api/push/stream=401`), `local v2.1.11` (`2,066,593 bytes`)·`web v1.7.11` (`2,213,696 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.561 GB` 회수, 내장 SSD 여유 `35 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-23 #89] 배달 동선 동영상 하단 4열 운행 요약표 아웃트로 + 웹·양쪽 APK 전체 시간 시·분 단위 통일 (`v2.1.10` · `v1.7.10` · `?v=20261223`)
- **변경 파일**: `delivery-earnings/{static/{app.js,index.html},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{MainActivity,RouteVideoExporter}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{MainActivity,RiderRouteVideoExporter}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 웹·로컬 APK·웹 연동 APK 3곳의 동영상 마지막 4초 하단 아웃트로 카드에 `운행시간 · 콜대기 · 조리대기 · 배달중` 4열 시·분 요약표 + 3색 단계 비율 바 + `yhlee.cloud` + `주행거리 · 완료건수`를 통합 표시하고, 웹 표/KPI/모달/PNG/타이머와 양쪽 앱의 모든 `N분` 표기를 `X시간 Y분`(`140분 → 2시간 20분`)으로 통일.
- **검증**: `node --check`, `delivery-earnings:arm64` `cargo test --release`·배포(`health=200`, 미인증 `401`, `app.js?v=20261223`), `local v2.1.10` (`2,065,917 bytes`)·`web v1.7.10` (`2,213,168 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.516 GB` 회수, 내장 SSD 여유 `35 GiB`) 및 `github.com/bulldak02/yhlee.cloud` 푸시 확인.

### [2026-12-23 #88] 전체 홈서버 스택·Android 앱 소스 공개 GitHub 저장소(`https://github.com/bulldak02/yhlee.cloud`) 보안 감사 및 초기 푸시
- **생성·변경 파일**: `.gitignore`, `README.md`, `{auth-sso,delivery-earnings,webmail}/.env.example`, `webmail/rspamd/local.d/worker-controller.inc.example`
- **내용**:
  - 루트 `.gitignore`로 모든 `.env`, Android 서명 키(`release.keystore`, `.keystore_pass`), 실제 비밀번호 해시 파일(`webmail/initial_users.txt`, `webmail/rspamd/local.d/worker-controller.inc`), 운영 SQLite DB·로그(`*/data/`, `*.db*`, `*.log`), 대용량 바이너리(`*.apk`, `arcade-web/{roms,media,tools/fbneo_arcade.dat}`, `docker_http/htdocs/files/*.pdf`), 개인/별도 폴더(`discord-bot/`, `mac-migration/`, `/*.txt`)를 완전 차단하고 `.env.example` 3종·`worker-controller.inc.example`·아키텍처 루트 `README.md`를 추가.
  - 저장소 로컬 Git 작성자 이메일을 프라이버시 주소(`bulldak02@users.noreply.github.com`)로 설정하고, 기존 등록 SSH 키(`~/.ssh/id_ed25519`)로 `git@github.com:bulldak02/yhlee.cloud.git` (`main`)에 푸시.
- **검증**: 209개 스테이징 파일 대상 금지 파일명·정규식 해시/토큰 검사 및 로컬 실제 비밀값 14종 메모리 교차 대조(유출 0건) 통과, `git push -u origin main` (`7af9b92`, `827.96 KiB`) 및 GitHub 원격 반영 확인.

### [2026-12-22 #87] 배달 동선 동영상·지도 8건 끊김 근본 해결 + `yhlee.cloud` 엔딩 아웃트로 추가 (웹·서버 · 로컬 `v2.1.9` · 웹 연동 `v1.7.9`)
- **변경 파일**: `delivery-earnings/{src/{main.rs,db.rs},static/{app.js,index.html},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus,RideTrackerService,RouteVideoExporter,RideTimelineView}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRideService,RiderRouteVideoExporter,RiderRouteMapView}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **원인 및 수정**:
  - 실제 `earnings.db` 12/22 38건(`159.5km`) 운행 분석 결과, 양쪽 APK의 `trackPoints.size < 600` 상한(`600 × 35m = 21km ≈ 8건`) 때문에 9~38건 경로가 잘리고 마커가 전부 마지막 점(`599`)에 몰려 8건에서 영상이 급종료되던 문제를 확인.
  - 양쪽 APK 경로 기록을 `10,000점` 자동 데시메이션 + 마커 정점 보존 `2,400점` 균등 리샘플링·마커 상한 `800개`로 확장하고, 서버(`delivery-earnings`)도 `webhook_routes` `512KB`·`track_json` `256KB`·`events_json` `64KB` 및 중복 운행 방지로 상향.
  - 이미 600점으로 잘려 저장된 과거 운행도 3개 플랫폼 모두 `reconstructTruncatedTail`로 마커 좌표 간 자동 보간 복원 + 누적 거리(`cumDist`) 등속 재생 + 동적 길이(`14~24초`) + 타일 예열 확장(`RGB_565`·최대 280장) + `MediaCodec` `drain()` 안정화 + 우하단 `yhlee.cloud` 배지 및 마지막 3초 **`yhlee.cloud`** 페이드인 엔딩 시그니처 카드를 적용.
- **검증**: `node --check`, `earnings.db` `id=11/7/3` 복원 수학 검증 통과, `delivery-earnings:arm64` `cargo test --release`·배포(`health=200`, 미인증 `401`, `app.js?v=20261222` 확인), `local v2.1.9` (`2,064,989 bytes`)·`web v1.7.9` (`2,212,304 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.516 GB` 회수, 내장 SSD 여유 `36 GiB`) 확인.

### [2026-12-22 #86] `arcade-web` `mailnet` 네트워크 연결 및 OpenDKIM `trusted.hosts` 복구 (오락실 가입 알림 메일 미발송 해결)
- **변경 파일**: `docker-compose.yml`, `webmail/sendmail/trusted.hosts`, `arcade-web/README.md`
- **원인 및 수정**: `webnet`/`ssonet` 네트워크 분리 작업 중 `arcade-web`에서 `mailnet` 연결이 누락돼 가입 신청 시 `sendmail:25` DNS 조회 실패(`Name or service not known`)로 알림 메일이 발송되지 않던 문제를 해결. `docker-compose.yml`의 `arcade-web`에만 최소 권한으로 `mailnet`을 재연결하고(`auth-sso`/`omok-web`은 `webnet`+`ssonet` 유지), `webmail/sendmail/trusted.hosts`에 `arcade-web.mailnet`을 추가해 DKIM 서명을 보장(`access`의 외부 `RELAY` 권한은 미부여 유지).
- **검증**: `arcade-web` 재생성·`sendmail` 재빌드/재기동(`opendkim`·`sendmail` `25/tcp` 정상), `arcade-web` 네트워크에서 `sendmail`·`auth-sso` DNS 해석 확인, `GreetPause` 우회(`47.3 ms`), 외부 릴레이 거부(`550 5.7.1 Relaying denied`), 누락됐던 `tts` 가입 알림 재발송 실측(`2226.1 ms`, `DKIM-Signature` 추가, `rspamd -0.10/15.00`, `INBOX` 정상 도착), `https://arcade.yhlee.cloud/api/health` `200`·비로그인 `/api/games` `401`, `docker builder prune -af`(`3.877 GB` 정리) 확인.

### [2026-12-21 #85] `arcade.yhlee.cloud` 전체화면 `ESC` 게임 메뉴 전달(`F9`/`Alt+Enter` + `Keyboard Lock`) 및 DOS 포인터 잠금 해제
- **변경 파일**: `arcade-web/static/{index.html,app.js,player.html,player.js}`, `arcade-web/README.md`
- **내용**: DOS 모드 기본값을 `dosbox_pure_mouse_input: "direct"`, `lockMouse: "disabled"`, `EJS_Buttons.rightClick: false`(+ 기존 `localStorage` 1회 마이그레이션)로 변경하고, 전체화면 전환을 `F9`/`Alt+Enter`로 분리하며 진입 시 `navigator.keyboard.lock(["Escape"])`를 적용해 전체화면·창모드 모두에서 `ESC` 1회 입력이 《영웅전설 4》 등 게임 메뉴로 바로 들어가도록 개선(`app.js?v=10`, `player.js?v=7`).
- **검증**: `node --check`, `cargo test --release`, `dosbox_pure` WASM 실구동 통과, `arcade-web:arm64` 배포(`921 visible`, `health=200`, 비로그인 `401`), `docker builder prune -af` 정리 확인.

### [2026-12-21 #84] `arcade.yhlee.cloud` 플레이어 `⏩ 배속 (1x/3x/6x · F8)` 버튼 추가 및 DOS 캔버스 포커스 개선
- **변경 파일**: `arcade-web/static/{index.html,app.js,player.html,player.js}`, `arcade-web/README.md`
- **내용**: 스킵 키가 없는 고전 PC DOS RPG 오프닝·대사 빨리감기를 위해 플레이어 상단 바에 `⏩ 1x/3x/6x` 토글 버튼 및 `F8` 단축키를 추가하고, DOS 모드 `pointerdown`이 `<canvas>` 포인터락·포커스를 간섭하지 않도록 정리(`app.js?v=9`, `player.js?v=6`).
- **검증**: `node --check`, `cargo test --release` 통과, `arcade-web:arm64` 배포(`921 visible`, `health=200`, 비로그인 `401`, `btn-fast-forward` 확인), `docker builder prune -af` 정리 확인.

### [2026-12-21 #83] `arcade.yhlee.cloud` 영웅전설 4: 주홍물방울 (PC DOS 한글판) 추가 및 대용량 ROM 청크 스트리밍 적용
- **변경 파일**: `arcade-web/{Cargo.toml,src/{catalog.rs,handlers.rs},static/{app.js,index.html},README.md}`, `webmail/caddy/Caddyfile`
- **내용**: 외장 M.2 SSD에 복사된 만트라 IBM PC MS-DOS 한글판 `영웅전설 4`를 중복 `EFFECT.zip`·Windows 보조도구·불필요한 PC-98 BIOS 없이 `dos/loh4_kr.zip`(`420 MB`, 원본은 `raw_backup/loh4_kr` 보존, `DRIVER.EXE` MSCDEX 체크 패치·`GAME.INI` BGM 드라이브 `'D'→'C'` 보정·`SOUNDRV.COM`→`SBPRO.COM` 교체·`.RAW` BGM 무압축 저장·루트 `PLAY.BAT`)으로 패키징해 등록. `arcade-web`의 ROM/BIOS 전송을 64KB 청크 스트리밍(`ReaderStream` + `Content-Length`)으로 전환하고 `Caddyfile`에서 `/api/roms/*`·`/api/bios/*`를 `encode` 제외 처리해 420MB ROM 전송 시 컨테이너 저메모리(`6.85 MiB`) 및 EmulatorJS 진행률·IndexedDB 캐싱을 보장.
- **검증**: `unzip -tq`, `node --check`, `caddy validate/reload`, `cargo test --release` 및 실제 `dosbox_pure-thread-wasm` Chrome 실구동(`PLAY.BAT`→타이틀 메뉴→인게임 진입) 통과, `arcade-web:arm64` 배포(`921 visible`, `dos:loh4_kr` 등록, 오탐 중첩 ZIP 4건 자동 제거), `health=200`, 비로그인 `401` 유지, `docker builder prune -af`(`1.93 GB` 정리, 내장 SSD 여유 `39 GiB`) 확인.

### [2026-12-21 #82] `sendmail` 내부 GreetPause 예외에 `arcade-web.mailnet` 추가 (오락실 가입 알림 SMTP 5초 타임아웃 해결)
- **변경 파일**: `webmail/sendmail/access`
- **원인 및 수정**: `sendmail.mc`의 스팸 방어 `FEATURE('greet_pause', '5000')` 예외 목록에 `arcade-web.mailnet`이 누락돼 오락실 전용 가입 신청 알림 메일이 `5s` 타임아웃에 걸리던 문제를 해결. 외부 릴레이(`RELAY`) 권한은 부여하지 않고 최소 권한으로 `GreetPause:arcade-web.mailnet 0`(및 `auth-sso.mailnet`, `omok-web.mailnet`)만 추가 후 `sendmail` 재빌드·재기동.
- **검증**: `sendmail` `25/tcp`·`opendkim`·`rsyslogd` 정상, `makemap -u hash /etc/mail/access.db` 반영 확인, `arcade-web` 컨테이너에서 `sendmail:25` 실제 `EHLO → MAIL FROM → RCPT TO:<yhlee@yhlee.cloud>` `250 OK` 전체 **`145ms`** 완료 확인, `docker builder prune -af` 정리(내장 SSD 여유 `41 GiB`).

### [2026-12-21 #81] `omok.yhlee.cloud/janggi` 한글 장기 · `omok.yhlee.cloud/chess` 정통 체스 구축 및 바로가기 연동
- **변경 파일**: `omok-web/{src/{chess.rs,janggi.rs,board_room.rs,board_handlers.rs,db.rs,lobby.rs,handlers.rs,main.rs},static/{janggi.html,chess.html,board.css,board.js,index.html,omok.js},README.md}`, `docker_http/htdocs/index.html`, `webmail/app/templates/base.html`, `auth-sso/static/index.html`
- **내용**: DNS 추가 없이 즉시 접속 가능하도록 `omok-web`에 한글 장기(`/janggi`, 4대 포진·궁성 대각선·포 다리·멱·빅장·한수 쉼·덤 1.5)와 FIDE 정통 체스(`/chess`, 캐슬링·앙파상·승진·체크메이트·스테일메이트) 네이티브 Rust 엔진·3단계 AI·WebSocket 1:1 멀티 대전·게임별 랭킹·통합 접속자/채팅 라운지(`/ws/lobby`)를 통합 구축하고, 홈페이지·웹메일·SSO 포털 상단 바에 `장기`·`체스` 바로가기를 추가.
- **검증**: `node --check`·정적 CSP/XSS 점검 및 `cargo test --release`(장기 5종·체스 4종·오목·로비 단위 테스트 전체) 통과, `omok-web`(`RAM 1.9MiB/192MiB`)·`webmail`·`auth-sso` 배포, 외부 HTTPS `/janggi`·`/chess` `200`, 미인증 API `401`·CSRF `403`·WS CSWSH `403`/`401` 확인, `docker builder prune -af` 정리.

### [2026-12-21 #80] 가입 신청 메일·핸드폰 푸시 알림(웹메일·SSO·오락실) + 안읽은 메일 볼드/읽음 얇게 구분 + 수신 확인 메뉴 추가
- **변경 파일**: `webmail/app/{app.py,static/style.css,templates/{base.html,signup.html,inbox.html,message.html,compose.html,receipts.html,settings.html,admin.html}}`, `arcade-web/src/{mail.rs,main.rs,handlers.rs}`, `auth-sso/static/index.html`, `arcade-web/README.md`
- **내용**:
  - **가입 신청 관리자 메일·모바일 푸시 알림**: 웹메일/SSO(`/signup`, `auth-sso`에서 `?from=sso` 구분 전달) 및 오락실(`arcade-web` `POST /api/auth/register` → 신규 `src/mail.rs` RFC 2047 UTF-8 + `Date`/`Message-ID` SMTP 클라이언트) 가입 신청 접수 시 내부 `sendmail:25`로 관리자 메일함(`ADMIN_NOTIFY_EMAIL`, 기본 `yhlee@yhlee.cloud`)에 즉시 발송. 메일 도착 시 `/api/push/stream` SSE가 핸드폰 메일 앱 푸시를 자동 트리거(배달 대시보드도 기존 `mail.rs`로 동일 동작).
  - **안읽은 메일 볼드 / 읽은 메일 얇게 구분**: IMAP `FLAGS` 파싱(인라인+트레일러 모두 검사) 및 메일 열람 시 명시적 `+FLAGS \Seen` + 카운트 재조회 순서 보정, 툴바 `👁️ 읽음` / `📩 안읽음` 수동 토글(`POST /mark-read`) 추가, PC·모바일 공통으로 안읽은 메일(`font-weight: 700~800` + 초록 점 + 연녹색 좌측 강조)과 읽은 메일(`font-weight: 400` + 연한 회색) 대비를 명확히 분리(`style.css?v=20261221`).
  - **수신 확인 메뉴 (`/receipts`, `/t/<token>.gif`)**: 사이드바 `보낸편지함` 하단에 `✅ 수신 확인` 메뉴 추가, 메일 작성 시 `수신 확인 사용` 기본 체크. 발송 시 수신자별 고유 128-bit 추적 토큰(`read-receipts.json`, `0o600` 원자적 저장, 사용자당 최근 300건)을 발급해 외부 메일은 1×1 투명 GIF 픽셀(`/t/<token>.gif`, 무존재 오라클 방지·발신자 본인 열람 제외)로, 내부 `@yhlee.cloud` 메일은 열람 시 서버 직접 훅(`Message-ID` 매칭)으로 정확히 기록하며 보낸편지함 상세 화면에도 수신 확인 배너 표시.
- **검증**: `py_compile`, `cargo test --release`(`arcade-web::mail::tests` 포함), `webmail`·`auth-sso`·`arcade-web` 배포, 컨테이너 내 SMTP 핸드셰이크·수신확인 생명주기(본인 제외·픽셀·내부 훅·소유권 삭제)·MIME 라운드트립·전체 Jinja 템플릿 컴파일 통과, 외부 HTTPS(`/login`, `/static/style.css?v=20261221`, 미인증 `/receipts` `302`, `/t/<32hex>.gif` `200 43B`, `auth.yhlee.cloud` `?from=sso`, `arcade` `health=200` · `920 visible`) 및 모바일 푸시 스트림(`/api/push/stream` `200`) 재연결 확인, `docker builder prune -af`(`2.51 GB` 회수, 내장 SSD 여유 `39 GiB`).

### [2026-12-17 #79] `omok.yhlee.cloud` 실시간 접속 중인 아이디 목록 & 전체/대국실 채팅 추가
- **변경 파일**: `omok-web/{src/{lobby.rs,main.rs,handlers.rs,room.rs},static/{index.html,styles.css,omok.js},README.md}`
- **내용**: 인증·CSWSH(`verify_same_origin`) 보호 `/ws/lobby` 및 `/api/lobby`를 신설해 멀티 탭 안전한 실시간 접속자 아이디·닉네임·활동 상태(`로비`/`AI 대국`/공개방 원클릭 입장·관전/`비공개방` 코드 미노출) 목록창과 전체·대국실 전환 실시간 채팅(최근 60건 메모리 히스토리, 200자·제어문자 필터, 분당 20회 레이트리밋, `textContent` 전용 렌더링, 한글 IME Enter 보호, `?v=20261217`)을 구현·배포.
- **검증**: `node --check` 및 `cargo test --release` 통과, `omok-web:arm64` 배포(`RAM 3.2MiB/192MiB`), `health=200`, 미인증 `/api/lobby` `401`, `Origin` 누락 `/ws/lobby` `403`, 세션 누락 `/ws/lobby` `401`, `https://omok.yhlee.cloud/` `200` 확인, `docker builder prune -af`(`1.55 GB` 회수, 맥 내장 SSD 여유 `24 GiB`).

### [2026-12-16 #78] `arcade.yhlee.cloud` 1,000+ 대량 롬셋 대응 (`LIMIT 5000` · QSound 자동 연동 · 실행 불가 롬 자동 숨김)
- **변경 파일**: `arcade-web/{src/{catalog.rs,db.rs},static/{app.js,index.html},README.md}`
- **내용**: 외장 M.2 SSD 대량 MAME 롬 추가에 맞춰 `list_games` `LIMIT 500 → 5000` 확장 + `DocumentFragment` 렌더링(`?v=7`), ZIP 끝부분 고속 무결성·CPS2/QSound 시그니처 검사로 캡콤 QSound 21종에 `qsound_hle,qsound` 자동 연동, 손상 ZIP(`kof98umh`)·FBNeo 미지원 133종·부모 롬 누락 분할 클론 30종·BIOS 누락 12종·CPS3 CHD 스텁 2종 자동 숨김을 적용(누락 파일 추가 시 15초 내 자동 복원).
- **검증**: `cargo test --release` 통과, `arcade-web:arm64` 배포(`907 visible, 205 auto-hidden, 53 BIOS`, `health=200`, 비로그인 `401`), `docker builder prune -af`(`1.90 GB` 회수, 맥 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-16 #77] 주유 알림 파밍 확장 — `에스지에너지` · 우리카드 마스킹 `주식회사 에스*` 통합 인식 (서버 · 로컬 `v2.1.8` · 웹 연동 `v1.7.8`)
- **변경 파일**: `delivery-earnings/{src/webhook.rs,Dockerfile,README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalNotificationService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderNotificationService.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 우리카드 마스킹 주유 알림(`주식회사 에스*`)과 카카오페이·삼성페이 원명 알림(`주식회사 에스지에너지`) 및 `에스오일`을 모두 주유 파밍 대상에 추가하고 가맹점명을 `에스지에너지`로 통일해 교차 앱 중복 저장을 방지. `총누적`/`잔액` 금액 제외 및 `Notification.EXTRA_TEXT_LINES` 멀티라인 알림 수집을 함께 보강.
- **검증**: `delivery-earnings:arm64` `cargo test --release` 통과·재배포(`health=200`, 미인증 `/api/webhook/fuel` `401`), `local v2.1.8` (`2,061,389 bytes`) · `web v1.7.8` (`2,209,020 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(외장 SSD 키스토어 제거), `docker builder prune -af`(`4.49 GB` 회수, 내장 SSD 여유 `22 GiB`) 확인.

### [2026-12-16 #76] 로컬(`v2.1.7`)·웹 연동(`v1.7.7`) 양쪽 APK 배민 2건 이상 묶음배달 고유 주문키(2줄 결합) 및 다건 완료 팝업 감지 수정
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 배민 2건 묶음배달에서 `주문정보` 첫 줄(`T2IV0000`)이 두 매장에 동일해 1차 픽업 후 2차 매장(`가게 도착`) 이동 중에도 `조리대기`에 머물던 문제를 `주문정보` 2줄 결합 고유 주문키(`T2IV0000-6DW1` vs `T2IV0000-6C3B`, 폴백 `store:가게명`)로 해결하고, 배민 다건 완료 팝업(`배달완료` + `배달료` + `배달 이어서 하기`)의 완료(+1)·전달 마커 기록 및 주문키 기반 중복 차단을 양쪽 APK에 동시 배포.
- **검증**: `local v2.1.7` (`2,060,921 bytes`) · `web v1.7.7` (`2,208,884 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(외장 SSD 키스토어 제거), `docker builder prune -af` 확인.

### [2026-12-15 #75] 로컬(`v2.1.6`)·웹 연동(`v1.7.6`) 양쪽 APK 배민커넥트 콜 수락·QR 픽업·배달중·타 앱 간섭 5대 버그 정밀 수정
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 배민 실제 운행 덤프(`d=30/n=149`, QR 픽업 및 배달 중 신규 콜 팝업 포함)로 확인된 5대 원인을 동시 수정: ① 배민 하단 위치안내문(`배차 수락시점부터...`)이 `OFFER_POPUP_MARKERS`에 부분일치해 매번 조기 반환되던 문제 제거(`OFFER_BUTTON_EXACT_LINES` 단독 줄 정확 매칭으로 `배달리스트` 대기 탭·배달 중 신규 배차 팝업만 정확 차단) ② 배민 메인 CTA 컨테이너(`ai-mode-delivery-status-cta-button`) 내부 버튼(`가게 도착`/`픽업 완료`/`전달 사진 촬영`) `isVisibleToUser` 무관 최우선 수집 ③ QR/바코드 픽업 인식 및 QR 스캔 직후 `전달 사진 촬영`/`전달지로 이동해주세요` 0.5초 내 즉시 `배달중` 전환 ④ 동일 주문 `가게 도착` 잔상 역전환 방지 ⑤ `activeOrderPlatform` 도입으로 배민·쿠팡 동시 사용 시 타 앱 대기화면 간섭 차단.
- **검증**: `local v2.1.6` (`2,060,357 bytes`) · `web v1.7.6` (`2,208,364 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(외장 SSD 키스토어 제거), `docker builder prune -af`(`2.73 GB` 회수, 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-15 #74] 로컬(`v2.1.5`)·웹 연동(`v1.7.5`) 양쪽 APK 배민커넥트 조리대기 자동감지 수정 (깊은 뷰 탐색 확장 · 콜 제안 오탐 차단)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 배민커넥트 React Native Bottom Sheet 버튼이 `depth > 25` 제한에 잘려 `[CTA]`가 누락되던 문제를 탐색 깊이 `25 → 64`(노드 상한 `2500`, 클릭 탐색 `4 → 10`) 확장 및 `COOK_WAIT_STATUS_MARKERS`·비활성 픽업 버튼 감지로 해결하고, 수락 전 콜 제안 팝업(`2건 모두 수락`/`모두 거절`) 배달중 오탐 차단 및 대기 문구 `"가까운 배차를 찾고"`를 보강해 양쪽 APK에 동시 배포.
- **검증**: `local v2.1.5` (`2,058,805 bytes`) · `web v1.7.5` (`2,206,788 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(외장 SSD 키스토어 제거), `docker builder prune -af`(`2.73 GB` 회수, 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-14 #73] `arcade.yhlee.cloud` 가입·로그인·중앙 SSO 얽힘 해소 (SSO 자동 연동 · `SameSite=Lax` · UI 분리)
- **변경 파일**: `arcade-web/{src/{db.rs,security.rs,handlers.rs},static/{index.html,styles.css,app.js},README.md}`, `auth-sso/static/index.html`
- **내용**: 이미 메일 관리자 승인을 거친 중앙 SSO 계정이 오락실에서 `unapproved`로 튕기던 문제를 `upsert_sso_user()` 자동 승인·연동(`rejected` 차단은 유지)으로 정리하고, 세션 쿠키를 `SameSite=Lax`로 통일, 비밀번호 최소 8자(영문+숫자)·`@yhlee.cloud` 자동 제거·만료 리다이렉트(`/?sso_error=expired`)를 적용. 로그인 화면은 상단 **통합 로그인(SSO)**과 하단 **오락실 전용 로그인/가입 신청**으로 명확히 분리하고 관리자 **`👥 계정 관리 (대기 N)`** 배지를 추가.
- **검증**: `arcade-web:arm64`·`auth-sso:arm64` `cargo test` 통과 및 배포(`107 visible`), SSO `303` 리다이렉트·만료 리다이렉트·비로그인 `401` 차단 확인, 빌드 캐시 `2.30 GB` 정리(맥 내장 SSD 여유 `25 GiB`).

### [2026-12-14 #72] 한글 오락실 런처(`arcade.yhlee.cloud`) PC DOS (`DOSBox-Pure`) 자체 호스팅 코어 탑재 및 대항해시대 2 한글판 연동
- **변경 파일**: `webmail/caddy/Caddyfile`, `arcade-web/{Dockerfile,src/{catalog.rs,db.rs},static/{index.html,player.html,app.js,player.js},README.md}`
- **내용**: `arcade-web`에 자체 호스팅 `dosbox_pure` WASM 코어(`1.8 MB`) + `emulator.min.js` `"dos"` `.zip` 무압축 전달 패치(`["arcade","mame","dos"]`) + `Caddyfile` `Cross-Origin-Embedder-Policy: require-corp`(`SharedArrayBuffer` 활성화)를 추가하고, `dos/` 하위 `.zip`/`.dosz` 자동 인식 · `EJS_threads` DOS 전용 활성화 · DOS 키보드/마우스 직결 입력 · `uw2_kr`/`unchartd`/`newhoriz` 한글 사전 매핑을 완료(`?v=5`).
- **검증**: `caddy validate/reload`, `cargo test --release`, `arcade-web:arm64` 배포(`107 visible`), `dos:uw2_kr`(`대항해시대 2 (PC DOS 한글판)`) 등록, `COOP+COEP+CORP` 헤더 및 비로그인 코어/API `401` 차단, 빌드 캐시 `1.91 GB` 정리(맥 내장 SSD 여유 `26 GiB`) 확인.

### [2026-12-14 #71] `arcade-web` FBNeo 9,010종 BIOS/부모롬 자동 연동(`fbneo_index.tsv`) 및 15초 자동 롬 재스캔 적용 (`doubledr` 수정)
- **변경 파일**: `arcade-web/{src/{fbneo_index.tsv,catalog.rs,db.rs,main.rs},README.md}`
- **내용**: `doubledr.zip`(네오지오)이 BIOS 미연동으로 RetroArch 메인 메뉴에 떨어지던 문제를 계기로, 공식 FBNeo DAT 9,010종 인덱스(`fbneo_index.tsv`)를 내장해 어떤 신규 롬을 M2 SSD에 추가해도 `romof` 체인 기반 BIOS·부모롬·공식 게임명·제작사·연도·클론 판별이 자동 적용되도록 개선했고, 15초 주기 백그라운드 폴더 감시로 버튼 클릭 없이 자동 재스캔되도록 업그레이드.
- **검증**: `cargo test --release` 통과, `arcade-web:arm64` 재배포(`104 visible, 3 auto-hidden, 47 BIOS`), `doubledr` `bios_name=neogeo` 정상 등록, 비로그인 `401` 유지, 빌드 캐시 정리(`1.89 GB` 회수, 내장 SSD 여유 `25 GiB`) 확인.

### [2026-12-14 #70] 맥 내장 SSD 대용량 Docker 잔여물 정리 (`+14 GiB` 확보)
- **내용**: 미사용 Docker 이미지 3종(`lscr.io/linuxserver/mame:latest` `2.86 GB`, `delivery-rider-android-builder:latest` `3.49 GB`, `rust:1-slim` `1.01 GB`)과 과거 Android 빌드에서 남은 고아 익명 Gradle 캐시 볼륨 8개(`7.99 GB`) + 미사용 `mame-server_mame_config`(`15 MB`)를 삭제하고 빌드 캐시를 정리. 운영 중인 12개 컨테이너와 6개 핵심 볼륨(`mailspool`, `dkimkeys`, `caddy_data`, `caddy_config`, `rspamd_data`, `lmtpsock`)은 전부 보존.
- **검증**: `Docker.raw` 실제 점유 `19 GB → 5.0 GB` 축소, 맥 내장 SSD 여유 용량 **`13 GiB → 27 GiB`**(`+14 GiB`, 사용률 `39%`), `docker system df` 상 Images `1.46 GB` · Local Volumes `131 MB` · Build Cache `0 B`, 전체 12개 서비스 정상 가동 확인.

### [2026-12-14 #69] 한글 오락실 웹 런처(`arcade.yhlee.cloud`) 외장 M.2 SSD 113종 검증 롬셋 통합 · 다중 BIOS/디바이스 주입 · 한글 사전 103종 완비
- **변경 파일**: `docker-compose.yml`, `arcade-web/{src/{catalog.rs,db.rs},static/{index.html,player.html,app.js,player.js},README.md}`
- **내용**:
  - `arcade-web`에 외장 M.2 SSD의 MAME `0.289` 100% 검증 롬셋(`<external-ssd>/mac/mame-server/mame/roms:/app/roms/fbneo_m2:ro`, 현재는 루트 `.env`의 `ARCADE_EXTERNAL_ROMS_DIR`로 분리)을 읽기 전용 마운트하고 내장 SSD 중복 롬 약 `1.16 GB`를 정리(단일 원본 공유, `mem_limit: 512m`).
  - `FBNeo` WASM 코어에서 101종 중 99종이 CRC 일치하는 점을 활용해 61종 한글 메타데이터·초성 검색을 보완하고, 다중 디바이스/BIOS/부모롬(`neogeo`, `qsound_hle`, `namco50~54`, `namco62`, `ym2413`, `votrsc01a`, `m68705p5`, `vulcan`)을 `player.js`에서 Emscripten 가상 FS 루트로 병렬 주입하도록 확장. WASM 미지원 `mk4`(MAME 0.289 전용)와 불완전 HEX 파일 2종은 자동 숨김.
- **검증**: `arcade-web:arm64` 재빌드·기동(`103 visible, 3 auto-hidden, 47 BIOS`), 103종 한글명·12종 보조 BIOS 매핑 누락 0건, 비로그인 `401` Default-Deny 유지, 전체 13개 컨테이너 `Up`·7개 HTTPS 도메인 정상 및 `docker builder prune -af`(`1.14 GB` 회수) 확인.

### [2026-12-14 #68] 외장 SSD MAME Docker 서버(`<external-ssd>/mac/mame-server`) ARM64 네이티브 구축 및 exFAT 소켓·오디오 보정
- **변경 파일**: `<external-ssd>/mac/mame-server/{docker-compose.yml,README.md}`
- **내용**:
  - `lscr.io/linuxserver/mame:latest` (`arm64` 네이티브, `2.83 GB`, 내장 MAME `0.289`) 이미지를 pull하고 컨테이너(`mame`)를 기동.
  - 최초 기동 로그에서 외장 M.2 SSD(`exFAT`)에 `./config:/config`를 직접 마운트할 경우 `dbus-daemon`·`pulseaudio` UNIX 소켓 생성이 `Operation not supported`로 실패하고 Selkies가 `--audio-enabled=false`로 떨어지는 문제를 확인. `/config`만 Docker 네임드 볼륨(`mame_config:/config`, 리눅스 ext4)으로 분리하고 대용량 ROM(`./mame:/mame:ro`, `984 MB`, 100개)은 외장 SSD 읽기 전용 마운트를 유지하도록 `docker-compose.yml`을 수정·재기동.
  - 보안 정책에 따라 공인 인터넷/Caddy(`*.yhlee.cloud`)에는 노출하지 않고 로컬(`localhost:3001`)·홈 LAN(`3000/3001`) 전용으로 유지.
- **검증**: `mame` 컨테이너 `Up` → `113/113 OK (BAD 0)` 검증 완료 후, 사용자 요청에 따라 `arcade-web`으로 ROM을 통합하고 `mame` 컨테이너는 `docker compose down`으로 상시 중지 처리(이미지·`mame_config` 볼륨 및 외장 SSD ROM 113종 보존, `arcade-web`의 `/app/roms/fbneo_m2:ro` 정상 유지 확인).

### [2026-12-13 #67] 배달 웹(`delivery.yhlee.cloud`) · 로컬 APK(`v2.1.4`) · 웹 연동 APK(`v1.7.4`) 브이월드 지도·PNG·타임랩스 영상 **Full HD(1080p · 10 Mbps)** 화질 업그레이드 및 글자 깨짐 해결
- **변경 파일**: `delivery-earnings/{static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideTimelineView,RouteVideoExporter,MainActivity}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRouteMapView,RiderRouteVideoExporter,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **로컬(`v2.1.4`) & 웹 연동(`v1.7.4`) APK**: Android `drawBitmap`에 바이리니어 필터(`FILTER_BITMAP_FLAG | DITHER_FLAG`)와 텍스트 `SUBPIXEL_TEXT_FLAG`를 적용하고 타일 확대 배율을 `1.0~1.25×`로 조정해 한글 도로명 계단 현상을 제거. PNG 저장은 백그라운드 타일 선로딩 기반 **Full HD `1080×1560` 무손실 PNG**, 동영상 저장은 **Full HD `1080×1920 @ 10 Mbps` 30fps H.264**(타일 180장 선로딩 + 720p `6 Mbps` 인코더 안전 폴백)로 상향.
  - **웹 대시보드 (`delivery.yhlee.cloud`, `?v=20261213f`)**: PNG(`1080×1466`)·영상(`1080×1920 @ 10 Mbps`, `scaleFactor=1.25`, `imageSmoothingQuality="high"`, 타일 180장 예열)을 Full HD로 업그레이드하고 빈 운행 테이블 안내 문구를 `"웹 연동 앱에서"`로 보정.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, `20261213f` 라이브 반영), `local v2.1.4` (`2,058,249 bytes`) 및 `web v1.7.4` (`2,206,292 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영(외장 SSD 키스토어 제거) 및 `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `13Gi`) 확인.

### [2026-12-13 #66] 배달 웹(`delivery.yhlee.cloud`) · 로컬 APK(`v2.1.3`) · 웹 연동 APK(`v1.7.3`) 브이월드 동선 **`📸 이미지(PNG)`** 및 **`🎬 타임랩스 동영상(MP4)`** 저장 기능 통합 배포
- **변경 파일**: `delivery-earnings/{static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideTimelineView,RouteVideoExporter,MainActivity}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRouteMapView,RiderRouteVideoExporter,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **로컬(`v2.1.3`) & 웹 연동(`v1.7.3`) APK**: 운행 동선 지도 다이얼로그에 **`📸 이미지 (PNG)`** (`MediaStore` → `Pictures/배달장부/`) 및 Android 내장 하드웨어 `MediaCodec(H.264)` + `MediaMuxer` 기반 **`🎬 동영상 (MP4)`** (`720×1280`, 30fps, `Movies/배달장부/`) 원터치 저장을 추가. 사전 타일 예열 → 인트로 요약 → 부드러운 카메라 추적(빨간 라이더 점 + 파란 배달 구간 + 상단 실시간 건수·수익·거리·시간 카운터 + 🟨/⬛ 번호·말풍선) → 줌아웃 피날레까지 외부 SDK 없이 100% 기기 내 인코딩 구현.
  - **웹 대시보드 (`delivery.yhlee.cloud`)**: `#ride-map-modal`에 **`🎬 동영상 저장`** (`<canvas>.captureStream(30)` + `MediaRecorder`)을 추가해 브라우저에서도 동일한 동선 타임랩스 영상을 생성·다운로드 가능하도록 배포(`?v=20261213e`).
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, `btn-map-export-video`·`exportRideMapVideo` 라이브 확인), `local v2.1.3` (`2,054,721 bytes`) 및 `web v1.7.3` (`2,202,168 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영 및 `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #65] 배달 웹(`delivery.yhlee.cloud`) **`🛵 운행·단속` (`tab-ride`)** 탭 클릭 핸들러 누락 수정 및 전체 버튼 전수 감사
- **변경 파일**: `delivery-earnings/{static/{app.js,index.html},README.md}`
- **내용**: `bindEvents()`에서 누락된 `tab-ride` 클릭 이벤트(`switchView("ride")`)를 추가하고 정적 자산 쿼리(`?v=20261213d`)를 갱신해 재배포. HTML 전체 `<button id>` 전수 감사로 나머지 버튼 정상 연결 확인.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`), 라이브 `/app.js?v=20261213d` 내 `tab-ride` 핸들러 반영 및 빌드 캐시 정리 확인.

### [2026-12-13 #64] 로컬(`v2.1.2`)·웹 연동(`v1.7.2`) 양쪽 APK 2콜·3콜 묶음배달 조리대기·배달완료 자동감지 3대 버그 수정
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 실제 3콜 묶음배달 화면 덤프 분석으로 확인된 3대 버그(① 1차 매장 픽업 후 2차 매장 `매장 도착`/`픽업+주문 번호` 이동 중 `조리대기`에 갇히던 문제 → 주문코드 변화 감지 + `WAIT_COOK → DELIVERING` 즉시 전환 및 1차 픽업 마커 기록 ② `"실제 배달을 완료하신 후 사진 촬영을 진행해 주세요."` 팝업이 `콜대기`로 오인식되던 문제 → 사진 안내 팝업 제외 및 완료 배너 엄격화 ③ 묶음배달 중간 완료 팝업 `다음 배달 시작하기` 시 `콜대기` 오전환 및 연속 완료 누락 → `배달중` 유지 + `completionKey` 주문별 고유 카운트)를 양쪽 APK에 동시 수정·배포.
- **검증**: `local v2.1.2` (`2,038,353 bytes`) 및 `web v1.7.2` (`2,185,816 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영 및 `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #63] 배달 웹(`delivery.yhlee.cloud`) · 로컬 APK(`v2.1.1`) · 웹 연동 APK(`v1.7.1`) 국토교통부 브이월드(VWorld) 베이스맵 전면 전환
- **변경 파일**: `docker-compose.yml`, `delivery-earnings/{.gitignore,src/handlers.rs,static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideTimelineView,MainActivity}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRouteMapView,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 브이월드 API 키를 서버 전용 `.env`(`0600`, Git 제외)에만 주입해 `delivery-earnings` 타일 프록시가 국토교통부 브이월드 베이스맵을 영구 디스크 캐시와 함께 서빙(장애 시 OSM 자동 폴백)하도록 전환하고, 로컬(`v2.1.1`)·웹 연동(`v1.7.1`) 양쪽 APK도 API 키 없이 기존 세션/Bearer 인증으로 홈서버 프록시에서 브이월드 지도를 받아 기기 캐싱(`출처: 국토교통부 브이월드`)하도록 통합 업그레이드·배포.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, 미인증 `/api/map-tiles/*` `401`, 인증 실측 `x-map-attribution: vworld` · `256×256 PNG` · `tile_cache/vworld` 저장 확인), `local v2.1.1` (`2,037,461 bytes`) 및 `web v1.7.1` (`2,184,652 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영 및 `docker builder prune -af`(`4.1GB` 회수, 내장 SSD 여유 `13GiB`) 확인.

### [2026-12-13 #62] 배달 웹(`delivery.yhlee.cloud`) · 로컬 APK(`v2.1.0`) · 웹 연동 APK(`v1.7.0`) 무료 실제 한국 도로 지도(OSM) 기반 픽업/배달 동선 시각화 통합 적용
- **변경 파일**: `delivery-earnings/{src/{db,handlers,main}.rs,static/{index.html,styles.css,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus,RideTimelineView,MainActivity}.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRouteMapView,ApiClient,MainActivity}.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **웹 대시보드 (`delivery.yhlee.cloud`)**: Default-Deny 세션/Bearer 인증 + 대한민국 좌표 검증 + 영구 디스크 캐시 기반 무료 OpenStreetMap 한국어 도로 타일 프록시(`GET /api/map-tiles/:z/:x/:y`, `VWORLD_API_KEY` 설정 시 브이월드 자동 전환)와 `GET /api/webhook/ride/:id`를 추가하고, `#ride-map-modal`을 상단 다크 요약 카드 + 드래그/확대/축소 실제 도로 지도 캔버스 + 번호형 🟨픽업/⬛전달 마커 + 클릭 말풍선 콜아웃(`[쿠팡/배민] [픽업/전달] 조리 N초`) + 구간 파란 하이라이트 + `📸 이미지 저장`(PNG)으로 업그레이드(CSP 엄격 유지).
  - **로컬(`v2.1.0`, `versionCode 14`) & 웹 연동(`v1.7.0`, `versionCode 19`) APK**: 양쪽 `RideStateBus`에 플랫폼·순번·조리대기 초·시각·GPS 인덱스 메타를 기록하고, 네이티브 OSM 타일 캐시 지도 뷰(`RideTimelineView`·`RiderRouteMapView`)를 도입해 **`🛵운행`** 탭의 운행 카드 탭 시 실제 도로 지도 위 픽업/배달 동선과 말풍선 콜아웃을 즉시 확인 가능하도록 통합 배포.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, 미인증 `/api/map-tiles/*`·`/api/webhook/ride/1` `401`), `local v2.1.0` (`2,035,985 bytes`) 및 `web v1.7.0` (`2,182,784 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk-local`·`/app/apk`·외장 SSD 동시 반영 및 `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #61] 웹 연동 APK(`v1.6.0`) 실시간 수익 대시보드 전면 개편·통합 `⚙️ 설정` 허브 분리 및 서버 웹훅 대시보드 API 추가
- **변경 파일**: `delivery-earnings/{src/{handlers,main}.rs,README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/{res/layout/activity_main.xml,java/cloud/yhlee/rider/{ApiClient,MainActivity}.kt}},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: `delivery-earnings`에 Bearer 인증 기반 `GET /api/webhook/dashboard` 및 빠른 등록 API 3종(`/api/webhook/earning`, `/api/webhook/fuel-entry`, `/api/webhook/maintenance`)을 추가·배포하고, `delivery-rider-android v1.6.0` 메인 화면을 `배달장부 로컬`과 동일한 실시간 수익·달력·주유·정비·운행 대시보드로 전면 개편했으며 기존 5개 설정·로그 카드는 우측 상단 **`⚙️ 설정`** 허브 안으로 통합.
- **검증**: `delivery-earnings:arm64` 재배포(`GET /api/health` `200`, 신규 4개 API 미인증 `401`), `delivery-rider-notifier.apk v1.6.0` (`2,169,260 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk`·외장 SSD 동시 반영 및 `docker builder prune -af`(`3.0GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #60] 로컬(`v2.0.5`)·웹 연동(`v1.5.4`) 양쪽 APK 콜 수락 즉시 `콜대기` 종료 + 배달 오토바이 상단바·앱 아이콘 적용
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{drawable/{ic_stat_scooter,ic_launcher_bg,ic_launcher_fg}.xml,mipmap-anydpi-v26/{ic_launcher,ic_launcher_round}.xml},java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService,RideTrackerService}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{drawable/{ic_stat_scooter,ic_launcher_bg,ic_launcher_fg}.xml,mipmap-anydpi-v26/{ic_launcher,ic_launcher_round}.xml},java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService,RiderRideService}.kt}},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 콜 수락 후 매장 이동이 시작되면 즉시 `콜대기`를 종료하고 `배달중(픽업이동, pickedUp=false)`으로 전환(배정 취소 시 완료 오카운트 차단)하며 쿠팡 완료 정산 팝업(`기본 수수료`)을 즉시 인식하도록 완성. 상단 알림바 아이콘(`ic_stat_scooter`) 및 적응형 런처 아이콘(로컬=에메랄드 배달통, 웹 연동=스카이블루 배달통 오토바이)도 양쪽 앱에 동시 적용·배포.
- **검증**: `local v2.0.5` (`2,027,529 bytes`) 및 `web v1.5.4` (`2,131,216 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local`·`/app/apk` 및 외장 SSD 동시 반영, `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #59] 로컬(`v2.0.4`)·웹 연동(`v1.5.3`) 양쪽 APK 쿠팡이츠 `고객님께 배달중` 접힌 화면 즉시 전환 반영
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 실제 쿠팡이츠 운행 덤프에서 확인된 `밀어서 픽업 완료` 직후 접힌 시트 헤더(`[desc] 고객님께 배달중`)를 감지해 `조리대기 → 배달중`으로 즉시 전환하고, 쿠팡 대기화면(`가까운 주문을 찾는 중`)과 활성 주문 마커를 양쪽 앱에 동시 보강·배포.
- **검증**: `local v2.0.4` (`2,023,840 bytes`) 및 `web v1.5.3` (`2,127,535 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local`·`/app/apk` 및 외장 SSD 동시 반영, `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #58] 로컬(`v2.0.3`)·웹 연동(`v1.5.2`) 양쪽 APK 배민·쿠팡 실제 덤프 기반 치명 버그 4종 해결
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/ledger/{LocalAccessibilityService,MainActivity}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/rider/RiderAccessibilityService.kt}},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 실제 배민·쿠팡 화면 덤프 분석으로 확인된 4가지 치명 버그(① 플로팅 아이콘의 홈 화면 오인식 → `rootPkg` 엄격 검증 + 동일 앱 보조 창 수집 ② 배민 상단 `배차대기중_상단_마이페이지_버튼`에 걸려 감지가 즉시 중단되던 문제 → 밑줄 내부 ID 필터링 ③ `button-base`/`TakePhotoGuideConfirm` 클릭 시 영문 ID 조기 반환 → 자식/부모 한글 우선 추출 + `[CLICK]` 진단 로그 ④ 배민 대기화면 숨김 `픽업 완료 되었습니다` 오탐 차단 + `배차를 받아보세요`/`온라인 상태입니다` 대기화면 정확 인식 + 로컬 덤프 `복사` 버튼)를 양쪽 앱에 동시 수정·배포.
- **검증**: `local v2.0.3` (`2,023,704 bytes`) 및 `web v1.5.2` (`2,127,287 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local`·`/app/apk` 및 외장 SSD 동시 반영, `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #57] 로컬(`v2.0.2`)·웹 연동(`v1.5.1`) 양쪽 APK `매장 도착 → 조리대기 / 픽업 완료 → 배달중` CTA 기반 감지 전면 개선
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/ledger/{LocalAccessibilityService,RideStateBus,FloatingHudService}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/rider/{RiderAccessibilityService,RiderRideStateBus,RiderFloatingHudService}.kt}},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 배민·쿠팡 주문 카드의 정적 `전달지`·`문 앞에`·`운행 중` 오탐을 완전히 제거하고, 실제 클릭 자식노드 텍스트 + 화면 최하단 활성 CTA 버튼(`isEnabled` 상속·Y좌표 하단 우선·슬라이드 포함, `450ms` 감지)으로 `매장 도착 → 조리대기`, `픽업 완료 → 배달중`, `전달/배달 완료 → 콜대기(+1건)` 전환 정확도를 개선. 버튼 클릭 직후 10초 역전환 방지 및 플로팅 HUD 1초 갱신 적용.
- **검증**: `local v2.0.2` (`2,022,576 bytes`) 및 `web v1.5.1` (`2,125,759 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local`·`/app/apk` 및 외장 SSD 동시 반영, `docker builder prune -af`(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #56] 배달 웹(`delivery.yhlee.cloud`) 및 웹 연동 APK(`delivery-rider-android` `v1.5.0`) 기능 전면 동기화 (로컬 `v2.0.1` 동급화)
- **변경 파일**: `delivery-earnings/{src/{models,db,handlers,main}.rs,static/{index.html,styles.css,app.js},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{xml/accessibility_service_config.xml,layout/activity_main.xml},java/cloud/yhlee/rider/{SecureStore,QueueDbHelper,ApiClient,RiderAccessibilityService,RiderRideStateBus,RiderRideService,RiderFloatingHudService,MainActivity}.kt}},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **웹 대시보드 (`delivery.yhlee.cloud`)**: `ride_sessions`에 `track_json`·`events_json` 컬럼 추가, Bearer 웹훅 4종(`/api/webhook/ride`·`/api/webhook/cameras`·`/api/webhook/camera`·`/api/webhook/today-summary`) 신설, **`🛵 운행·단속`** 탭에 웹 실시간 운행 스톱워치(`콜대기`/`조리대기`/`배달중`/`휴식` + `localStorage` 유지) 및 **`🗺️ 경로`** SVG GPS 경로 타임라인 모달 추가, **`🔧 정비 관리`**에 GPS 누적거리 기반 추정 적산거리·교체 잔여 km(`⚠️ 교체초과`/`⚠️ 임박`) 배지 자동 연동.
  - **웹 연동 APK (`delivery-rider-notifier.apk` `v1.5.0`, `versionCode 13`)**: 로컬 `v2.0.1`의 실시간 GPS 운행 추적(종료 시 웹 자동 업로드 + 오프라인 대기열), 배민·쿠팡 전체 화면+버튼 클릭(`typeViewClicked`) 자동감지, `휴식` 모드, 드래그 가능 미니 플로팅 HUD(웹 오늘 실제 수익·시급 실시간 표시), 후면단속카메라 TTS 음성 경고·1탭 서버 제보·공유 DB 동기화·공공 CSV 가져오기를 전면 이식.
- **검증**: `delivery-earnings:arm64` 재빌드·배포(`HTTP 200`, 미인증 신규 웹훅 4종 전부 `401` 차단), `delivery-rider-notifier.apk` `v1.5.0` (`2,122,979 bytes`) ZIP·v2/v3 서명 블록 통과, `/app/apk`·외장 SSD 동시 반영 및 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #55] `배달장부 로컬` APK `v2.0.1` 배포 (콜대기·조리대기·배달중 자동감지 전면 수정 + 휴식 모드·단계 스톱워치)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/{res/{xml/accessibility_service_config.xml,layout/activity_main.xml},java/cloud/yhlee/ledger/{LocalAccessibilityService,RideStateBus,FloatingHudService,MainActivity}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`
- **내용**: 기존 `v2.0.0`에서 화면 앞 25줄 절단 및 하단 버튼 문구(`픽업 완료`/`전달 완료`) 역전으로 콜대기·조리대기 상태가 잘못 누적되던 버그를 해결. 배민·쿠팡 전체 화면 스캔 + 실제 버튼 클릭(`typeViewClicked`) 즉시 감지 + 이력화면 오탐 제외 + `휴식(일시정지)` 모드 + 현재 단계 경과 스톱워치·활성 버튼 하이라이트를 적용해 빌드·배포.
- **검증**: `v2.0.1` (`2,019,256 bytes`) ZIP·v2/v3 서명 검증 통과, `/app/apk-local`·외장 SSD 동시 반영 및 빌드 캐시 정리(내장 SSD 여유 `15GiB`) 확인.

### [2026-12-13 #54] 맥 호스트 & Docker 실시간 성능·용량·네트워크 모니터링 및 관리자 유지보수 대시보드(`mac-monitor`) 구축
- **생성·변경 파일**: `mac-monitor/{server.py,static/{index.html,styles.css,app.js},README.md}`, `~/Library/LaunchAgents/cloud.yhlee.mac-monitor.plist`, `webmail/caddy/Caddyfile`, `auth-sso/{src/security.rs,static/{index.html,app.js},README.md}`
- **내용**:
  - macOS Apple M1 호스트의 실제 지표(CPU·Load·상위 프로세스, 통합 RAM·메모리 압박·스왑, APFS 내장 SSD `/System/Volumes/Data`·외장 M.2 SSD·`Docker.raw`, `en0` 실시간 RX/TX·지연시간·TCP 상태, 7개 HTTPS 서비스 헬스, Docker 컨테이너별 CPU/RAM/I/O/PIDs 및 `system df`)를 수집하는 순수 Python 3 표준 라이브러리 데몬을 `127.0.0.1:8089`(`launchd` 자동 실행)에 구축.
  - DNS 추가 없이 `https://auth.yhlee.cloud/monitor/`(Caddy `handle_path /monitor/*` → `host.docker.internal:8089`, `X-Via-Caddy: 1`)로 연결하고, 모든 외부 요청은 `auth-sso` `role == "admin"` 세션 검증(미인증 HTML `302`·API `401`·일반 계정 `403`), 유지보수 액션(`빌드 캐시 정리`, `미사용 이미지 정리`, `컨테이너 재시작`, `로그 뷰어`)은 `shell=False` 화이트리스트+CSRF 검증+확인 모달 적용, 엄격 CSP(`script-src 'self'; style-src 'self'`, `style=`/`onclick=`/`innerHTML` `0건`) 준수.
- **검증**: `launchd` 상시 기동(`state = running`), `caddy validate/reload` 통과, `auth-sso:arm64` 재배포, 8개 전 HTTPS URL `200`·12개 전 컨테이너 `Up`, 미인증 `/monitor/` `302`·`/monitor/api/metrics` `401`·`/monitor/api/docker/prune-builder` `401`·CSRF 누락 `403`·컨테이너명 인젝션 `400` 차단 및 실시간 지표 정상 수집 확인.

### [2026-12-12 #53] 배달 웹(`delivery.yhlee.cloud`) 및 `배달장부 로컬` APK(`v2.0.0`) 드림라이더 스타일 Pro 5대 기능 전면 통합
- **변경 파일**: `delivery-earnings/{src/{models,db,handlers,main}.rs,static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/layout/activity_main.xml,java/cloud/yhlee/ledger/{SecureAuthStore,LocalLedgerDb,LocalAccessibilityService,RideStateBus,CameraSyncClient,RideTrackerService,FloatingHudService,RideTimelineView,MainActivity}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`
- **내용**: 타 앱 코드 복제 없이 공개된 라이더 핵심 편의 5대 기능(① 실시간 운행타이머·시급·콜/조리대기 자동감지 ② 원천징수 3.3%+고용/산재보험 세금 자동 차감 ③ 화면 위 드래그 가능 미니 플로팅 HUD ④ GPS 후면단속카메라 TTS 음성 안전알림+지인 공유 서버 DB/공공데이터 CSV ⑤ GPS 주행거리·`원/km`·경로 타임라인 뷰 및 `🔧정비` 교체 잔여 km 자동 연동)을 웹 백엔드/UI와 `배달장부 로컬 v2.0.0`에 독자 아키텍처로 통합 구현·배포.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, 미인증 `/api/tax/settings`·`/api/rides`·`/api/cameras` `401` 차단), `delivery-ledger-local.apk` `v2.0.0` (`2,015,728 bytes`) ZIP·v2/v3 서명 검증 통과, `/app/apk-local`·외장 SSD 동시 반영 및 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-11 #52] 배민 `정산내역` 미션 오인식 원천 차단(서버·로컬 APK `v1.3.2`·웹 연동 APK `v1.4.2`) 및 서버 DB 오탐 정리
- **변경 파일**: `delivery-earnings/{src/handlers.rs,README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalAccessibilityService,LocalNotificationService}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderAccessibilityService,RiderNotificationService}.kt}},out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**: 배민 `정산내역` 화면의 주간 세후 입금액(`24,061원`, `122,543원` 등)이 미션보상금으로 오인식되던 문제를 해결. 양쪽 앱에 `isSettlementScreen()` 차단·`"정산내역"` 제거·100원 단위 검증·미래 지급예정일 배제를 적용하고, `delivery-earnings` `POST /api/webhook/mission`에도 100원 단위·정산 키워드 서버 방어를 추가했으며 `earnings.db`의 기존 정산 오탐 14건을 백업 후 정리.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`), `local v1.3.2` (`1,978,332 bytes`) 및 `web v1.4.2` (`2,093,307 bytes`) ZIP·v2/v3 서명 검증 통과, `/app/apk`·`/app/apk-local`·외장 SSD 동시 반영 및 빌드 캐시 정리(내장 SSD 여유 `15GiB`) 확인.

### [2026-12-11 #51] 배달 웹(`delivery.yhlee.cloud`) 및 `배달장부 로컬` APK(`v1.3.1`) 순수익 계산에 정비비 자동 차감 일괄 반영
- **변경 파일**: `delivery-earnings/{static/{index.html,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/{res/layout/activity_main.xml,java/cloud/yhlee/ledger/{LocalLedgerDb,MainActivity}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`
- **내용**: 웹 대시보드와 로컬 APK 양쪽의 총 순수익(실수령) 및 월간 달력 집계 공식을 `배달 수익 - 주유비 - 정비비`로 통일. 웹 상단 지출 벤토 카드에 주유비·정비비 통합 표시 및 `정비 →` 바로가기 추가, 정비 저장·삭제 시 대시보드 KPI 자동 갱신; 로컬 APK `v1.3.1`은 히어로 순수익·3열 `주유·정비 지출` KPI·달력 일별 `netReal`(`🔧` 배지·음수 축약 표기) 반영.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, UI 마커 라이브 확인), `delivery-ledger-local.apk` `v1.3.1` (`1,977,992 bytes`) ZIP·v2/v3 서명 검증 통과, `/app/apk-local`·외장 SSD 동시 반영 및 빌드 캐시 정리(내장 SSD 여유 `14GiB` 유지) 확인.

### [2026-12-11 #50] 배달 웹 대시보드(`delivery.yhlee.cloud`) 및 `배달장부 로컬` APK(`v1.3.0`) `🔧 정비 관리` 기능 일괄 추가
- **변경 파일**: `delivery-earnings/{src/{models,db,handlers,main}.rs,static/{index.html,styles.css,app.js},README.md}`, `delivery-ledger-android/{app/{build.gradle.kts,src/main/{res/layout/activity_main.xml,java/cloud/yhlee/ledger/{LocalLedgerDb,BackupManager,MainActivity}.kt}},out/{delivery-ledger-local.apk,version.json},README.md}`
- **내용**: 라이더 차량/오토바이 정비 이력(`날짜·주행거리km·분류·상세항목·비용·정비소·다음 교체 예정km/날짜·메모`, 분류별 다음 교체 km 자동 추천)을 웹 대시보드 **`🔧 정비 관리`** 탭 및 로컬 APK **`🔧정비`** 탭(JSON v2 백업·복원 및 엑셀 CSV 포함)에 동시 구현·배포.
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`, 미인증 `/api/maintenance` `401`), `delivery-ledger-local.apk` `v1.3.0` (`1,976,848 bytes`) ZIP·v2/v3 서명 검증 통과 및 `/app/apk-local`·외장 SSD 동시 반영 확인.

### [2026-12-10 #49] 로컬(`v1.2.1`)·웹 연동(`v1.4.1`) 양쪽 APK 미션보상금 이중 적립 수정 및 `오늘미션`·`MM.DD` 인식 보강
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt},out/{delivery-ledger-local.apk,version.json},README.md}`, `delivery-rider-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt},out/{delivery-rider-notifier.apk,version.json}}`
- **내용**: 같은 미션 카드가 다른 제목으로 2번 잡히던 버그를 금액(`원`) 줄 기준·인접 카드 경계 분리 파서와 고정 키(`mission|platform|date|amount|#ordinal`)로 근본 해결하고, 날짜 없는 `오늘미션`·`MM.DD` 점 날짜·단어형 달성(`달성`/`성공`) 인식을 추가. `earnings.db`의 기존 `2026-12-09` 배민 중복 `35,000원` 정리 및 `#1` 키 동기화 완료.
- **검증**: `local v1.2.1` (`1,969,588 bytes`) 및 `web v1.4.1` (`2,092,963 bytes`) ZIP·v2/v3 서명 검증 통과, `delivery-earnings` `/app/apk`·`/app/apk-local` 및 외장 SSD 동시 반영 확인.

### [2026-12-10 #48] 배달 웹 대시보드(`delivery.yhlee.cloud`) 및 웹 연동 앱(`delivery-rider-android` `v1.4.0`) 미션보상금 자동 파밍·빠른 등록 일괄 적용
- **변경 파일**: `delivery-earnings/{src/{models,db,handlers,main}.rs,static/{index.html,styles.css,app.js},README.md}`, `delivery-rider-android/{Dockerfile,app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderNotificationService,RiderAccessibilityService}.kt},out/{delivery-rider-notifier.apk,version.json}}`
- **내용**: `delivery-earnings`에 `mission_claims` 중복 방지 테이블, `POST /api/webhook/mission`, `POST /api/earnings/mission`, 상단 `🏆 + 미션` 빠른 등록 모달을 추가하고, 웹 연동 Android 앱(`v1.4.0`)에도 배민·쿠팡 미션 달성 알림/화면 자동 파밍을 구현해 동일 서명 키로 빌드·배포.
- **검증**: `delivery-earnings:arm64` 재배포·비로그인 `401` 확인, `delivery-rider-notifier.apk` (`v1.4.0`, `2,092,687 bytes`) ZIP·v2/v3 서명 검증 통과 및 `/app/apk`(웹 `v1.4.0`)·`/app/apk-local`(로컬 `v1.2.0`) 양쪽 최신 반영 확인.

### [2026-12-10 #47] `배달장부 로컬` APK `v1.2.0` 배포 (배민·쿠팡 미션보상금 자동 파밍 + 중복 방지 DB + 빠른 미션 등록)
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalLedgerDb,LocalNotificationService,LocalAccessibilityService,MainActivity}.kt},out/version.json,README.md}`
- **내용**: `mission_claims` 중복 방지 테이블(`DB v2`), 배민·쿠팡 미션 달성 알림 및 배달미션/프로모션 화면 읽기 전용 파서(광고/미달성 키워드 제외 + 미인식 미션 화면 자동 진단 덤프), 빠른 미션보상금 등록 버튼을 구현해 동일 서명 키로 빌드·배포.
- **검증**: `v1.2.0` (`1,969,216 bytes`) ZIP·v2/v3 서명 블록 검증 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 즉시 반영, 빌드 캐시 정리 확인.

### [2026-12-09 #46] `배달장부 로컬` APK `v1.1.0` 업그레이드 (버튼형 설정·달력 보기·하루 탐색·월 목표·일별 차트) 및 웹/외장 SSD 즉시 배포
- **변경 파일**: `delivery-ledger-android/{app/{build.gradle.kts,src/main/{res/layout/activity_main.xml,java/cloud/yhlee/ledger/{SecureAuthStore,LocalLedgerDb,DailyBarChartView,MainActivity}.kt}},out/version.json,README.md}`
- **내용**: 자동수집·백업/복원 팝업을 고대비 컬러 버튼 UI로 교체하고, 웹 `delivery.yhlee.cloud` 수준으로 `📅 달력` 보기 탭·`◀ 전날 / 날짜 선택 / 다음날 ▶` 하루 탐색·`어제` 프리셋·월 목표 달성률 바·배민/쿠팡 비중 바·일별 누적 막대 차트를 추가해 동일 서명 키(`release.keystore`)로 빌드·배포.
- **검증**: `v1.1.0` (`1,961,464 bytes`) ZIP·v2/v3 서명 검증 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리 후 내장 SSD 여유 `19GB` 유지 확인.

### [2026-12-09 #45] `delivery.yhlee.cloud` 앱 다운로드 창에 웹 연동 APK · 완전 로컬 APK 구분 배포 연동
- **변경 파일**: `docker-compose.yml`, `delivery-earnings/{src/{handlers.rs,main.rs},static/{index.html,styles.css,app.js},README.md}`, `delivery-ledger-android/out/version.json`
- **내용**: `delivery-earnings`에 `./delivery-ledger-android/out:/app/apk-local:ro` 마운트 및 인증 필수 `GET /api/app/download/local`을 추가하고, 웹 **📱 앱 다운로드** 모달을 **☁️ 웹 연동 버전(`delivery-rider-notifier.apk`)**과 **📱 완전 로컬 버전(`delivery-ledger-local.apk`)** 2카드 비교 UI로 개편.
- **검증**: `delivery-earnings:arm64` 재배포 후 `/app/apk`·`/app/apk-local` 읽기 권한 확인, 비로그인 `401` 차단 및 라이브 HTML 양쪽 다운로드 링크 반영 확인.

### [2026-12-09 #44] 지인 배포용 완전 로컬 DB + 승인 계정 로그인 Android APK (`delivery-ledger-android` · `cloud.yhlee.ledger` `v1.0.0`) 구축·빌드 및 Docker 디스크 캐시 27GB 정리
- **생성 폴더·파일**: `delivery-ledger-android/{Dockerfile,build.gradle.kts,settings.gradle.kts,gradle.properties,README.md,app/{build.gradle.kts,proguard-rules.pro,src/main/{AndroidManifest.xml,res/{layout/activity_main.xml,values/strings.xml,xml/accessibility_service_config.xml},java/cloud/yhlee/ledger/{SecureAuthStore,AuthClient,LocalLedgerDb,BackupManager,LocalAccessibilityService,LocalNotificationService,MainActivity}.kt}}}`
- **내용**:
  - 기존 개인용 앱(`cloud.yhlee.rider`, 메일 알림 포함)과 별도 패키지로 분리된 지인 배포용 완전 로컬 배달 장부 APK 구축.
  - `delivery.yhlee.cloud` 승인 계정 로그인·가입신청·12시간 온라인 세션 재검증·7일 오프라인 유예(`Keystore AES-256-GCM`)만 서버와 통신하고, 수익·주유·로그 데이터는 100% 폰 내부 SQLite DB(`delivery_ledger.db`)에만 저장.
  - 앱 내 대시보드(오늘/7일/이번달/전체 KPI·배민/쿠팡 비중·CRUD), 배민/쿠팡 화면·주유 알림 로컬 자동수집, SHA-256 무결성 검증 JSON 백업/복원(병합·덮어쓰기) + UTF-8 BOM CSV 내보내기 + 7일 롤링 자동 스냅샷 구현.
  - Docker BuildKit `--target export --output` 방식으로 `<external-ssd>/delivery-ledger-apk/delivery-ledger-local.apk` 및 `delivery-ledger-android/out/delivery-ledger-local.apk`로 1.95MB 서명 APK 추출 후 미사용 빌드 캐시 `27.07GB` 정리 완료(내장 SSD 여유 `156MB` → `23GB` 회복).
- **검증**: APK ZIP 무결성(`734` 엔트리·`classes.dex`·`AndroidManifest.xml`) 및 v2/v3 서명 블록(`APK Sig Block 42`, `1,949,508 bytes`) 확인, 12개 전 컨테이너 `Up` 및 7개 HTTPS 도메인 전부 `HTTP 200` 확인.

### [2026-12-09 #43] 전체 7개 웹서비스 공통 최상단 고정(`sticky`/`fixed`) 한 줄 서비스 링크 바 일괄 적용
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`, `webmail/app/{templates/base.html,static/style.css}`, `delivery-earnings/static/{index.html,styles.css}`, `auth-sso/static/{index.html,styles.css}`, `omok-web/static/{index.html,styles.css}`, `tetris-web/static/{index.html,styles.css}`, `arcade-web/static/{index.html,styles.css}`
- **내용**:
  - `www.yhlee.cloud`에 도입한 네이버 모바일 스타일 1줄 고정 알약형 링크 바(`.quick-bar-wrap` / `.quick-bar`)를 `mail`·`delivery`·`auth`·`omok`·`tetris`·`arcade`까지 전체 7개 웹서비스에 통일 적용(9개 항목: 아이콘 3종 `메일`·`배달`·`블로그` | 구분선 | 텍스트 6종 `홈`·`로그인`·`오목`·`테트리스`·`오락실`·`GitHub`, 현재 접속 서비스 `.qb-active` 하이라이트).
  - 내부 `*.yhlee.cloud` 이동은 동일 탭 전환, 외부 링크(`블로그`·`GitHub`)만 새 탭(`noopener noreferrer`). `webmail`은 상단 고정 바(`52px`, `z-index: 110`)에 맞춰 `.header`(`top: 52px`)·`.layout`/`sidebar`/`toolbar`(`108px`)·`.auth-page` 오프셋 보정, 다크 테마 5개 앱은 다크 글래스 알약형 + 모달보다 낮은 `z-index`(35~80) 적용, `delivery` 인쇄 시 자동 숨김, 전 서비스 인라인 스타일/JS 0% 유지.
- **검증**: 6개 컨테이너(`webmail`, `delivery-earnings`, `auth-sso`, `omok-web`, `tetris-web`, `arcade-web`) 병렬 재빌드(Rust 단위 테스트 통과)·재기동, 12개 전 컨테이너 `Up`, 7개 HTTPS 도메인(`www`/`yhlee`, `mail`, `delivery`, `auth`, `omok`, `tetris`, `arcade`) 전부 `HTTP 200` · `bar=1 items=9 active=1` 확인.

### [2026-12-09 #42] `www.yhlee.cloud` 상단 배너를 네이버 모바일 스타일 한 줄 고정(`sticky`) 컴팩트 링크 바로 개편
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`
- **내용**: 기존 대형 2×3/3×2 타일 배너(`.quick-banner`)를 제거하고, 스크롤을 내려도 상단에 고정(`position: sticky; top: 0`)되는 슬림 1줄 알약형 링크 바(`.quick-bar-wrap` / `.quick-bar`, 높이 ~46px)로 교체. 좌측에 컬러 SVG 아이콘+라벨 3종(`메일`·`배달`·`블로그`), 구분선 우측에 텍스트 바로가기 5종(`로그인`·`오목`·`테트리스`·`오락실`·`GitHub`)을 배치하고 모바일 가로 스와이프·우측 페이드 힌트·`@media print` 숨김·Zero-JS/인라인 스타일 0%(Caddy CSP) 유지.
- **검증**: `https://www.yhlee.cloud/` · `https://yhlee.cloud/` · `style.css?v=20261209b` HTTP `200`, `.qb-item` 8종 반영, 인라인 `<script>`/`style=` `0건` 확인.

### [2026-12-09 #41] SSO A안 확정(`delivery`·`arcade`·`omok` 통합 연동 / `mail` 보안 분리 유지) 및 전 스택 Zero Trust 라이브 점검 완료
- **변경 파일**: `delivery-earnings/{src/{auth,handlers,main}.rs,static/{index.html,styles.css,app.js},README.md}`, `arcade-web/{Cargo.toml,src/{security,handlers,main}.rs,static/{index.html,styles.css,app.js},README.md}`, `auth-sso/{static/index.html,README.md}`, `docker-compose.yml`
- **내용**:
  - **A안 아키텍처 유지**: `mail.yhlee.cloud`는 Dovecot Master User를 절대 열지 않고 독립 로그인으로 완전 격리 유지(웹메일 침해·권한 상승 경로 원천 차단). 대신 `delivery.yhlee.cloud`와 `arcade.yhlee.cloud`에 `auth.yhlee.cloud` OAuth2 Authorization Code SSO를 추가해 기존 `omok.yhlee.cloud`와 함께 3개 앱 원클릭 SSO 통합 완료.
  - **Strict Default-Deny**: `delivery`·`arcade` 모두 각 SQLite DB의 기존 승인(`approved`) 계정만 SSO 로그인 허용(미등록·미승인 메일 계정 자동 프로비저닝 금지, `/?sso_error=unapproved` 차단).
  - **`auth.yhlee.cloud` 포털 런처**: 로그인 완료 화면에서 `delivery`(`/api/auth/sso/login`)·`omok`(`/api/auth/sso/start`)·`arcade`(`/api/auth/sso/login`) 직결 링크와 `웹메일 (보안 분리)` 안내 제공.
- **Zero Trust 라이브 검증 결과 (전 항목 통과)**:
  - Default-Deny 미인증 차단: `delivery` `/api/summary`·`/api/app/info`(`401`), `arcade` `/api/games`·`/player`(`401`), `omok` `/api/rooms`(`401`), `mail` `/inbox`(`302`)·`/api/push/poll`(`401`).
  - Login CSRF / Open Redirect / 내부 백채널 격리: `delivery`·`arcade` state 누락·위조(`403`) 및 코드 위조(`401`), `auth` Open Redirect(`400`)·`client=mail`(`400`), Caddy 외부 `/internal/sso/exchange`(`404`), 내부 `X-Forwarded-For`(`403`)·시크릿 누락/오류(`401`).
  - 웹메일 격리: `dovecot doveconf -n` 기준 Master User(`auth_master_user_separator`/`master=yes`) 미설정 확인, `auth-sso`의 `/var/mail` 마운트 읽기 전용(`rw=false`).
  - 최소 권한·네트워크 격리: 12개 ARM64 컨테이너 정상 기동, 외부 `0.0.0.0` 포트는 `caddy`(80/443)와 `sendmail`(25)만 개방(모든 앱 `127.0.0.1`/내부 `mailnet` 전용, `dovecot` IMAP 내부 전용), Rust 앱 5종 `read_only: true`·`cap_drop: [ALL]`·`no-new-privileges:true`·non-root `appuser`·메모리/PID 제한 확인, 7개 HTTPS 도메인 전부 `200` + `HSTS`·`CSP` 확인.

### [2026-12-09 #40] `www.yhlee.cloud` 최상단 모바일 친화 운영 서버 바로가기 배너 추가
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`
- **내용**: 모바일 즐겨찾기 접근성을 위해 페이지 최상단(`.quick-banner`)에 큼직한 6종 운영 서버 바로가기 타일(`웹메일`·`배달 수입` 최우선 배치, `통합 로그인`, `한글 오목`, `테트리스`, `오락실 런처`)을 추가. 데스크톱 3×2 · 모바일 2×3(`min-height: 74px`, 좌측 컬러 악센트 바, 터치 `:active` 피드백) 반응형 적용, 인쇄(`@media print`) 시 자동 숨김, Zero-JS·인라인 스타일 0% 유지.
- **검증**: `https://www.yhlee.cloud/` · `https://yhlee.cloud/` · `style.css?v=20261209` HTTP `200`, 6종 타일 반영 및 인라인 스크립트/스타일 `0건` 확인.

### [2026-12-08 #39] `www.yhlee.cloud` 콘텐츠 방향 조정 — Docker 서버 운영 & AI 활용 구축 중심으로 개편
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`
- **내용**:
  - 과도한 경력 어필 및 네트워크 현장 강조 문구를 제거하고, 실제 강점인 **개인 Docker 서버(ARM64 12개 컨테이너) 운영**과 **AI 도구를 적극 활용한 서비스 구축·보안 점검·운영 방식**을 최상단 중심 콘텐츠로 재배치.
  - 구성: **01 운영 중인 Docker 서버**(스택 요약 + 6개 서브도메인 디렉터리) → **02 AI 활용 구축·운영 방식**(컨테이너 하드닝·AI 협업 개발·배포 전 취약점 검증·재현 가능한 문서화) → **03 보안·클라우드 프로젝트 보고서**(PDF 5종) → **04 배경·자격·학력**(담백한 5행 요약).
  - 웜 페이퍼 2컬럼 에디토리얼 톤, Zero-JS·인라인 스타일 0%(Caddy CSP 완전 준수), 개인정보 미노출 유지.
- **검증**: `https://www.yhlee.cloud/` · `https://yhlee.cloud/` · `style.css?v=20261208b` · PDF 다운로드 HTTP `200`, 인라인 `<script>`/`style=` `0건` 확인.

### [2026-12-08 #38] `www.yhlee.cloud` 개인 포트폴리오 에디토리얼 전면 리뉴얼 (이력서 기반 · Figma 시안 반영)
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`
- **내용**:
  - 기존 다크 네온·이모지·글래스모피즘 템플릿 느낌을 완전히 제거하고, 웜 페이퍼(`#F7F6F3`) + 차콜 잉크(`#18181B`) + 딥 네이비(`#1E3A5F`) 기반의 2컬럼 스티키 레일 에디토리얼 포트폴리오로 전면 개편(Figma 시안 제작·2차 시각 검수 후 1:1 구현).
  - 이력서 핵심 경력 반영: 13년 4개월 현장 인프라 경력 타임라인(한수원 본사 데이터센터·명화공업·한국석유공사·울산광역시청·HP 서비스센터·현대중공업·공군 전산운영중대), 5종 보안·클라우드 PDF 보고서 인덱스, 직접 운영 중인 6개 홈랩 서비스 디렉터리, 4분류 보유 기술표, IT/클라우드 자격증(NCP Professional/Associate·정보처리산업기사 등)·전문 교육(MS Cybersecurity School 930h·CCNA 3과정·OpenStack·AWS·Docker/K8s·아이티윌 910h)·학력 정리.
  - 개인정보(휴대폰·주소·생년·희망연봉·운전면허) 및 기존 네이버 `N` 임시 아바타 이미지 제거, 인쇄용 `@media print` 이력서 레이아웃 추가, Zero-JS·인라인 스타일 0% 유지(Caddy CSP 완전 준수).
- **검증**: `https://www.yhlee.cloud/` · `https://yhlee.cloud/` · `style.css?v=20261208` · 5종 PDF 보고서 전부 HTTP `200`, 인라인 `<script>`/`style=`/이벤트 핸들러 `0건`, 개인 민감정보 노출 `0건` 확인.

### [2026-12-08 #37] Figma MCP 디자인 시안 제작 및 `delivery.yhlee.cloud` v2 UI 리뉴얼 배포
- **변경 파일**: `delivery-earnings/static/{index.html,styles.css,app.js}`, `delivery-earnings/README.md`
- **내용**: Figma MCP로 `배달 수익 통합 대시보드 v2 리뉴얼` 디자인 토큰·컴포넌트·대시보드/로그인 시안을 제작 및 시각 검수한 뒤 `delivery-earnings` 프론트엔드에 1:1 반영(2단 글래스 헤더 + CSS `<details>` 도구 드롭다운, 60:40 목표·주유 벤토 그리드, 히어로 순수익 KPI 카드, 오로라 글래스 로그인 화면, 인라인 JS 핸들러 0건 유지).
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·기동, `https://delivery.yhlee.cloud/` 및 정적 자산·`/api/health` HTTP `200`, 인라인 핸들러 `0건` 확인.

### [2026-12-07 #36] 안드로이드 앱 연동용 새 메일 실시간(SSE)·초절전(Poll) 푸시 알림 API 추가
- **변경 파일**: `webmail/app/app.py`, `webmail/Dockerfile`, `webmail/caddy/Caddyfile`, `delivery-rider-android/{app/src/main/{AndroidManifest.xml,res/layout/activity_main.xml,java/cloud/yhlee/rider/{MailNotifier,MailPushClient,MailPushService,MailCheckWorker,BootReceiver,SecureStore,MainActivity}.kt},app/build.gradle.kts,out/{delivery-rider-notifier.apk,version.json},README.md}`
- **내용**:
  - **서버 푸시 API (`mail.yhlee.cloud/api/push/*`)**:
    - `POST /api/push/token/login`: `{SHA512-CRYPT}` 검증·Rate-Limit 후 256-bit 전용 알림 토큰 발급(서버 `/var/mail/push-tokens.json` `0600`에 SHA-256 해시만 저장, 사용자당 최대 5기기). 브라우저 `Origin` 헤더가 있는 요청은 기존 CSRF 검증을 그대로 유지해 브라우저 CSRF를 차단.
    - `POST /api/push/token/revoke`: 기기 토큰 폐기. 계정 삭제(`delete_user`) 및 비밀번호 변경(`update_password`) 시에도 해당 사용자의 모든 푸시 토큰을 자동 폐기.
    - `GET /api/push/poll?cursor=<ino>:<size>` 및 `GET /api/push/stream?cursor=<ino>:<size>`(SSE): `/var/mail/<username>` mbox 파일에서 이전 오프셋 이후 새로 추가된 바이트만 경량 스캔해 헤더(`From`/`Subject`/`Date`/`Message-ID`, RFC2047 디코딩)만 반환(`X-Spam: Yes` 및 Dovecot 내부 데이터 제외, 본문·첨부 미전송). SSE는 1.5초 주기 감지·15초 keepalive·55초 주기 정상 `event: reconnect` 사이클로 Gunicorn 타임아웃 방지.
  - **인프라**: `webmail/Dockerfile` Gunicorn 스레드를 `--threads 16 --timeout 120`으로 증설하고, `Caddyfile`에서 `/api/push/stream` 경로만 압축 제외 + `flush_interval -1`로 실시간 스트리밍 전달.
  - **안드로이드 앱 (`v1.3.0`, `versionCode 6`)**: 배달 앱(`cloud.yhlee.rider`) 내 독립된 **yhlee.cloud 메일 알림** 카드 추가. 모드 3종(**실시간 1~3초 · 기본값** / **초절전 15분 WorkManager** / **끄기**) 전환, Keystore 암호화 토큰 보관(비밀번호 미저장), 알림 탭 시 `https://mail.yhlee.cloud/inbox` 이동.
- **검증**: `py_compile`, `caddy validate/reload`, `webmail:arm64` 재빌드·기동, 미인증 `401`·브라우저 `Origin` CSRF `400`·오인증 `401`, 컨테이너 내부 합성 mbox 단위 테스트(한글 RFC2047 디코딩·스팸 필터·커서 멱등성 통과), `apksigner` v2 서명 검증 및 `versionCode=6`/`1.3.0` 확인, `delivery-earnings` `/app/apk/` 마운트 반영 및 전체 7개 HTTPS 도메인 `200 OK` 확인.

### [2026-12-07 #35] 중앙 메일 SSO 서버(`auth-sso`, `auth.yhlee.cloud`) 및 실시간 한글 오목(`omok-web`, `omok.yhlee.cloud`) 신규 구축
- **생성·변경 파일**: `auth-sso/{Cargo.toml,Dockerfile,.gitignore,src/{main,security,db,handlers}.rs,static/{index.html,styles.css,app.js},README.md}`, `omok-web/{Cargo.toml,Dockerfile,.gitignore,src/{main,rules,ai,room,db,security,handlers}.rs,static/{index.html,styles.css,omok.js},README.md}`, `docker-compose.yml` (11·12번째 ARM64 컨테이너), `webmail/caddy/Caddyfile`, `docker_http/htdocs/{index.html,style.css}`
- **내용**:
  - **`auth-sso` (IdP, 포트 `8088`)**: 기존 메일 계정(`/var/mail/dovecot-users`, `mailspool:/var/mail:ro` 읽기 전용 + `GID 97`)의 `{SHA512-CRYPT}` 해시를 직접 인증하는 OAuth2 Authorization Code 중앙 SSO 서버 구축. 256-bit 영구 SQLite 세션(`__Host-yhlee_sso`), 하드코딩된 클라이언트·리다이렉트 화이트리스트(`omok`, 향후 `arcade`·`delivery`), 60초 1회용 코드, 내부 `mailnet` 전용 `/internal/sso/exchange`(Caddy 외부 `404` + `X-Forwarded-For` 거부 + 256-bit `SSO_INTERNAL_SECRET` 상수시간 검증).
  - **`omok-web` (포트 `8087`)**: `auth.yhlee.cloud` SSO Default-Deny 로그인 연동(콜백 `AppendHeaders`로 세션·state 쿠키 동시 처리, `state` Login CSRF 방어), 15×15 렌주룰(흑 3·3/4·4/장목 금수) 및 자유룰, 초·중·고급 3단계 네이티브 Rust AI(고급 VCF + Iterative Deepening Alpha-Beta + Zobrist TT), WebSocket 실시간 1:1 멀티 대전(공개 로비·6자리 초대 코드·턴 타이머·관전·재대국 흑백 교대·고정 빠른 인사·CSWSH `Origin` 검증), SQLite 전적·랭킹 보드, 정적 포털(`yhlee.cloud`) 카드 추가.
- **검증**: 양쪽 Rust 단위 테스트 통과(`auth-sso` 3건, `omok-web` 7건), 컨테이너 하드닝(`read_only`, `cap_drop: ALL`, non-root `appuser`, `mailspool:ro`) 확인, Open Redirect `400`·외부 `/internal/*` `404`·XFF `403`·CSRF `403`·비로그인 `401`·WS CSWSH `403` 확인, E2E 통합 테스트(SSO 백채널 교환+코드 재사용 `401` 차단+초/중/고 AI+힌트/무르기+2클라이언트 WebSocket 5목 승리+재대국 흑백 교대) 전부 통과, 전체 7개 HTTPS 도메인(`yhlee.cloud`, `mail`, `delivery`, `tetris`, `arcade`, `auth`, `omok`) Let's Encrypt 정식 인증서 `200 OK` 확인.

### [2026-12-07 #34] 정적 포털(`yhlee.cloud`) 하단 푸터 연락처 및 저작권 문구 반영
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`
- **내용**: 하단 `.site-footer`에 클릭 가능한 연락처 이메일(`mailto:`) 링크와 `Copyright © 2026 이영희 (yhlee.cloud). All rights reserved.` 문구를 추가(Zero-JS · 인라인 스타일 0% 유지).
- **검증**: `https://yhlee.cloud/` · `/style.css` HTTP `200`, 인라인 `<script>`/`style=` 0건 및 라이브 푸터 반영 확인.

### [2026-12-07 #33] `yhlee.cloud` 외부 권한 DNS를 `hosting.co.kr` → Cloudflare 무료 DNS로 무중단 이관 완료
- **변경 대상**: 외부 도메인 레지스트리 NS (`cheryl.ns.cloudflare.com`, `peyton.ns.cloudflare.com`) 및 Cloudflare DNS 존 (`yhlee.cloud`, 10개 레코드 전부 `DNS Only` 회색 구름)
- **내용**:
  - `A` 6종(`@`, `www`, `mail`, `delivery`, `tetris`, `arcade` → `<PUBLIC_IP>`), `MX`, `TXT` 3종(SPF, DMARC, DKIM `mail._domainkey`)을 Cloudflare에 선반영 후 `.cloud` 레지스트리 네임서버를 교체.
  - 메일(`mail` A / SMTP 25포트) 및 Caddy Let's Encrypt 자동 갱신 호환을 위해 전 레코드 `DNS Only` 유지.
- **검증**: `whois yhlee.cloud` Cloudflare NS 2개 반영 확인, `cheryl.ns.cloudflare.com` 직접 질의 10/10 레코드 정상 응답 확인, 6개 HTTPS 엔드포인트(`yhlee.cloud`, `www`, `mail`, `delivery`, `tetris`, `arcade`) 전부 `200 OK` 무중단 확인.

### [2026-12-07 #32] 오락실 런처(`arcade.yhlee.cloud`) 아케이드 BIOS `Uint8Array` 가상 FS 직접 주입 수정
- **변경 파일**: `arcade-web/{static/player.js,README.md}`
- **내용**:
  - `EmulatorJS v4.2.3`의 `EJS_biosUrl`(`File` 전달 시 `t.split` 예외) 및 `EJS_externalFiles`(`ArrayBuffer` 0바이트 기록) 버그를 우회해, 아케이드 코어(`fbneo`, `mame2003_plus`) 실행 시 `EJS_Runtime` 초기화 직후 `mod.FS.writeFile("/" + biosName, new Uint8Array(buf))`로 `/neogeo.zip` 등 BIOS 원본을 가상 FS 루트에 정확히 주입하도록 수정.
- **검증**: Chrome CDP 테스트로 `neogeo.zip` + `mslug3.zip` FBNeo 무오류 부팅 확인, `arcade-web:arm64` 재빌드·기동(`1 BIOS`) 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #31] 오락실 런처(`arcade.yhlee.cloud`) 아케이드 BIOS `.zip` 무압축 전달 및 `mame/` 코어 우선순위 수정
- **변경 파일**: `arcade-web/{static/player.js,src/catalog.rs,README.md}`
- **내용**:
  - `fbneo`/`mame2003_plus` 실행 시 BIOS(`.zip`)가 압축 해제되지 않고 `/neogeo.zip` 등 원본 아카이브로 가상 FS에 전달되도록 `EJS_dontExtractBIOS = true` + `File` 객체 방식으로 수정(BIOS 미배치 시 404 오류도 방지).
  - `roms/mame/` 폴더 내 롬이 사전 기본값(`fbneo`)으로 덮어쓰이지 않고 `mame2003_plus`로 유지되도록 개선.
- **검증**: `node --check`, `arcade-web:arm64` 재빌드·기동 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #30] 오락실 런처(`arcade.yhlee.cloud`) 코인/스타트 키 바인딩 및 iframe 키보드 포커스 수정
- **변경 파일**: `arcade-web/{static/{player.js,app.js,index.html},README.md}`
- **내용**:
  - EmulatorJS 기본 코인 키가 `v`로 설정돼 `Shift`가 동작하지 않던 문제를 `EJS_defaultControls`(`Shift`=코인, `Enter`=시작) 및 `5`/`V`(코인)·`1`(시작) 보조 단축키·기존 `localStorage` 자동 마이그레이션으로 해결하고, 게임 시작/클릭/키 입력 시 iframe `#emu-root`로 포커스가 자동 이동하도록 개선.
- **검증**: `node --check`, `arcade-web:arm64` 재빌드·기동 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #29] 오락실 런처(`arcade.yhlee.cloud`) 미새로고침 탭 ROM 파일명 자동 보정 및 MAME 2003+ 롬 정합화
- **변경 파일**: `arcade-web/{src/handlers.rs,static/{player.js,index.html,styles.css},roms/mame/{circus,robotbwl,targ}.zip,README.md}`
- **내용**:
  - 구버전 탭에서 `/api/roms/:id`로 호출해도 `player.js`가 `HEAD`의 `x-rom-filename` 헤더로 `/api/roms/:id/:filename`을 자동 해석해 RetroArch `Main Menu` 폴백을 원천 차단하고, 플레이어 하단 조작법 안내 바(`.player-footer`)를 상시 표시하도록 개선.
  - `mamedev.org` 공식 무료 롬 3종(`circus`, `robotbwl`, `targ`)의 내부 파일명을 MAME 2003+ CRC32 정합 이름으로 재패키징.
- **검증**: Chrome CDP 테스트로 `gridlee.zip`·`celeste_classic.gba` 정상 게임 부팅 확인, `arcade-web:arm64` 재빌드·기동 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #28] 오락실 런처(`arcade.yhlee.cloud`) EmulatorJS 코어 압축 해제 멈춤 및 ROM 파일명 인식 수정
- **변경 파일**: `webmail/caddy/Caddyfile`, `arcade-web/{Dockerfile,src/{db,main,handlers}.rs,static/{app,player}.js,README.md}`
- **내용**:
  - `EmulatorJS v4.2.3`의 `extract7z.js`/`extractzip.js` `blob:` Web Worker가 `cwrap`에서 `eval()`을 호출해 `Decompress Game Core` 단계에서 멈추던 문제를 해결. 보안을 위해 `arcade.yhlee.cloud`의 CSP를 경로별로 분리해 메인 런처(`/`)는 `script-src 'self'`·`worker-src 'none'`으로 강화하고, 격리된 플레이어 iframe(`/player`)에만 `'unsafe-eval' 'wasm-unsafe-eval' blob:`을 한정 허용.
  - `MAME2003+`/`FBNeo` 등 코어가 가상 FS에서 정확한 롬 파일명(`sidetrac.zip`, `celeste_classic.gba`, `neogeo.zip`)을 인식하도록 `/api/roms/:id/:filename` 라우트·`rom_filename` 필드·`cores/reports/*.json`(IndexedDB 코어 캐시)을 추가.
- **검증**: `caddy validate/reload`, `arcade-web:arm64` 재빌드·테스트 통과, `/` vs `/player` CSP 분리 및 비로그인 `401` 차단 유지, 전체 5개 HTTPS 도메인 `200` 확인.

### [2026-12-06 #27] 개인 로그인 전용 한글 오락실 웹 런처 (`arcade-web`, `arcade.yhlee.cloud`) 신규 구축
- **변경 파일**: `arcade-web/{Cargo.toml,Dockerfile,src/{main,security,catalog,db,handlers}.rs,static/{index.html,styles.css,app.js,player.html,player.js},README.md}`, `docker-compose.yml`, `webmail/caddy/Caddyfile`, `docker_http/htdocs/{index.html,style.css}`
- **내용**:
  - Rust(Axum + SQLite) + 자체 호스팅 `EmulatorJS v4.2.3`(핵심 6코어: `fbneo`, `mame2003_plus`, `snes9x`, `fceumm`, `mgba`, `genesis_plus_gx`) 기반 개인 전용 한글 오락실 웹 런처 구축(10번째 ARM64 네이티브 컨테이너 `arcade-web`) 및 정적 포털(`yhlee.cloud`) 최상단 **운영 서비스** 2×2 그리드에 `한글 오락실 런처` (`PRIVATE` 배지, `https://arcade.yhlee.cloud`) 카드 추가.
  - Default-Deny 로그인 게이트(최초 가입자 `admin` 자동 승인, 이후 승인제), Argon2 + 256-bit OS CSPRNG 세션(`SameSite=Strict`), CSRF 미들웨어, DB ID 화이트리스트 + `canonicalize()` Path Traversal 차단, 120종+ 한글 오락실 사전·초성 검색·BIOS/클론/마작 자동 숨김 스캐너, 컨테이너 하드닝(`read_only`, `cap_drop: ALL`, `no-new-privileges`, `mem_limit: 256m`, `pids_limit: 96`, `roms`/`media` `:ro`) 적용.
- **검증**: Rust 단위 테스트 통과, `https://arcade.yhlee.cloud/` Let's Encrypt 정식 TLS 인증서 발급·HTTP/2 `200`·보안 헤더 확인, 보호 API·플레이어·EmulatorJS 코어 9종 비로그인 `401` 차단, CSRF `403` 차단, 기존 4개 HTTPS 도메인(`yhlee.cloud`, `mail`, `delivery`, `tetris`) 모두 `200` 정상 유지 확인.

### [2026-12-06 #26] 정적 포털(`yhlee.cloud`) 디자인 리뉴얼 및 섹션 재배치
- **변경 파일**: `docker_http/htdocs/{index.html,style.css}`
- **내용**:
  - 상단 프로필(이름) 헤더 내 중복 링크 버튼 제거 및 글래스모피즘 히어로 카드로 리뉴얼.
  - **운영 서비스**(기존 `운영 클라우드 서비스`) 섹션을 최상단으로 이동해 웹메일·배달대행 수입분석·네온 테트리스 3종을 개별 컬러 테마·`LIVE` 상태 배지·호버 인터랙션 카드로 구성.
  - 하단 외부 링크에서 이력서 카드 제거 후 블로그·GitHub 2열(`.grid-2`) 레이아웃으로 정리(Zero-JS · 인라인 스타일 0% 유지, Caddy CSP 완전 준수).
- **검증**: `https://yhlee.cloud/` · `https://www.yhlee.cloud/` · `/style.css` HTTP `200`, 인라인 `<script>`/`style=` 0건, `이력서`·`nav-group` 미포함 및 최상단 `운영 서비스` 3종 노출 확인.

### [2026-12-06 #25] 테트리스 플레이 전 이름 필수 입력 및 서버 세션 바인딩 추가
- **변경 파일**: `tetris-web/src/{security.rs,handlers.rs}`, `tetris-web/static/{index.html,styles.css,game.js}`, `tetris-web/README.md`
- **내용**:
  - `POST /api/game/start` 시 플레이어 이름을 검증·세션에 고정 바인딩하고, 게임 종료 시 서버 리플레이 검증과 랭킹 등록을 자동 처리하도록 개선(시작 전 이름 미입력 차단, 종료 시 이름 변조 방지).
- **검증**: `tetris-web:arm64` 재빌드·배포 후 `https://tetris.yhlee.cloud/api/game/start` 빈 값/XSS `400` 차단 및 정상 닉네임 `200` 바인딩 확인.

### [2026-12-06 #24] 보안 중심 웹 테트리스 (`tetris-web`, `tetris.yhlee.cloud`) 신규 구축
- **변경 파일**: `tetris-web/{Cargo.toml,Dockerfile,src/{main,security,engine,db,handlers}.rs,static/{index.html,styles.css,game.js},README.md}`, `docker-compose.yml`, `webmail/caddy/Caddyfile`, `docker_http/htdocs/index.html`
- **내용**:
  - Rust(Axum + SQLite) + 순수 HTML5 Canvas 기반 웹 테트리스 아케이드 신규 구축(9번째 ARM64 네이티브 컨테이너 `tetris-web`) 및 정적 포털(`yhlee.cloud`) 상단 내비게이션·운영 클라우드 서비스 3열 카드에 `https://tetris.yhlee.cloud` 링크 추가(Zero-JS / 인라인 스타일 0%).
  - OS CSPRNG 일회용 세션 + Mulberry32 7-Bag 시드 + 서버 SRS BFS 리플레이 검증 안티치트, 엄격한 CSP(`script-src 'self'`, `style-src 'self'`, 인라인 JS/CSS 0%), XSS-free DOM 렌더링, CSRF 미들웨어, 컨테이너 하드닝(`read_only`, `cap_drop: ALL`, `no-new-privileges`, `mem_limit: 128m`, `pids_limit: 64`) 적용.
- **검증**: Rust 단위 테스트 6/6 통과, `https://tetris.yhlee.cloud/` Let's Encrypt 정식 TLS 인증서 발급·HTTP/2 `200`·엄격한 CSP/HSTS/COOP/CORP 헤더 확인, `/api/health`·`/api/scores`·`/api/game/start`(`200`), CSRF(`403`)·XSS 닉네임(`400`)·공중 배치 위조(`422`)·세션 재사용(`401`) 차단 확인, 기존 `yhlee.cloud`·`mail.yhlee.cloud`·`delivery.yhlee.cloud` 모두 `200` 정상 유지 확인.

### [2026-12-06 #23] 보안 점검 패치 8~9번 적용 (컨테이너 전면 하드닝·Sendmail 플러딩 제한·잔여 백업/키스토어 정리)
- **변경 파일**: `docker-compose.yml`, `webmail/sendmail/sendmail.mc`, `delivery-rider-android/{Dockerfile,app/build.gradle.kts,.gitignore,.dockerignore,README.md}`
- **내용**:
  - **전 컨테이너 보안 하드닝**: 8개 전체 컨테이너에 `no-new-privileges:true`, `mem_limit`(256m~512m), `pids_limit: 128` 적용; `caddy`(`NET_BIND_SERVICE`만 허용) 및 `rspamd`(`SETUID`/`SETGID`/`CHOWN`/`DAC_OVERRIDE`만 허용)에 `cap_drop: ALL` 추가.
  - **Sendmail 포트 25 플러딩·대용량 방어**: `sendmail.mc`에 `MaxMessageSize=36700160`(35MB), `MaxDaemonChildren=20`, `ConnectionRateThrottle=10`, `MaxRecipientsPerMessage=50`, `BadRcptThrottle=3`, `Timeout.command/datablock=2m` 추가 후 재빌드.
  - **호스트/시크릿 정리**: 이관 잔여 백업 폴더 `mac-bundle/` 삭제, `webmail/.env` CRLF 제거(`0600` 유지), `delivery-rider-android` 키스토어 하드코딩 비밀번호 제거 및 BuildKit 시크릿(`.keystore_pass`, `0600`) 분리.
- **검증**: 전체 8개 컨테이너 `running` 및 `docker inspect` 보안 플래그 확인, `sendmail.cf` 컴파일 옵션·`opendkim`/`rsyslogd`/`sendmail` 정상 기동, `rspamd configtest`(`syntax OK`), `webmail → dovecot` IMAP NOOP 및 `webmail → sendmail` SMTP `250 OK`, macOS 방화벽(`State = 1`)·스텔스 모드 ON 적용 후 외부 HTTPS 4개 도메인(`200`) 및 외부 SMTP `25` 포트 정상 도달 확인.

### [2026-12-06 #22] 보안 점검 패치 1~7번 일괄 적용 (`delivery-earnings` 및 `webmail`)
- **변경 파일**: `delivery-earnings/{Cargo.toml,src/{auth,webhook,mail,ocr,db,handlers,main}.rs,static/app.js,README.md}`, `webmail/app/app.py`
- **내용**:
  - **`delivery-earnings`**: 비인증 회원가입 SMTP 명령 주입 차단(이메일 엄격 검증 + `mail.rs` dot-stuffing), `getrandom` OS CSPRNG 256-bit 토큰/솔트 전환, 가입 승인 페이지 HTML 이스케이프 및 `GET` 확인→`POST` 확정 분리, Gemini API 키 `x-goog-api-key` 헤더화 및 오류 메시지 정제, 웹훅 토큰 우선 인증·사용자별 레이트리밋·만료 버킷 정리, `Origin`/`Sec-Fetch-Site`/`X-Requested-With` CSRF 미들웨어 추가, `app.js` 인라인 `onclick` 전면 제거(Caddy CSP `script-src 'self'` 완전 준수).
  - **`webmail`**: `update_password()`가 `dovecot-users` 홈 경로를 `/home/vmail/%u`로 덮어쓰던 버그를 `{VMAIL_HOME}/{username}`으로 수정, Docker Desktop NAT(`192.168.65.1`) 환경의 IP 공유 잠금 완화를 위해 `LOGIN_IP_MAX_ATTEMPTS` 기본값을 `120`으로 상향(계정별 `LOGIN_MAX_ATTEMPTS=10` 유지), `download_attachment()` 응답에 `Content-Security-Policy: default-src 'none'; sandbox` 헤더 추가.
- **검증**: `delivery-earnings:arm64`·`webmail:arm64` 재빌드·재기동 후 전체 8개 컨테이너 정상 확인, `delivery.yhlee.cloud` CRLF/HTML 가입 차단(400)·CSRF 차단(403)·Android OkHttp/Webhook 호환(401)·인라인 `onclick` 0건 확인, `mail.yhlee.cloud/login`(200) 및 `/var/mail/dovecot-users` 권한(`0640`, `root:97`) 확인.

### [2026-12-06 #21] 배달웹 로그인 전용 Android APK 다운로드 배포 연동
- **변경 파일**: `docker-compose.yml`, `delivery-earnings/src/{handlers.rs,main.rs}`, `delivery-earnings/static/{index.html,app.js}`, `delivery-rider-android/out/version.json`, 각 프로젝트 `README.md`
- **내용**:
  - `./delivery-rider-android/out:/app/apk:ro` 읽기 전용 마운트 + 로그인 사용자 전용 `GET /api/app/info`, `GET /api/app/download` API 및 웹 상단 `📱 앱 다운로드` 모달 추가. 향후 APK 빌드 후 `out/` 파일만 교체하면 서버 재시작 없이 즉시 배포됨.
- **검증**: `/app/apk` 마운트·권한, 비로그인 `401` 차단, 라이브 HTML 반영 확인.

### [2026-12-06 #20] 주유 파밍 운행 수단(`오토바이` / `자동차`) 선택 지원 (백엔드·웹·Android `v1.2.2`)
- **변경 파일**: `delivery-earnings/src/{db.rs,models.rs,handlers.rs,main.rs}`, `delivery-earnings/static/{index.html,app.js}`, `delivery-rider-android/app/src/main/{java/cloud/yhlee/rider/{SecureStore,RiderNotificationService,MainActivity}.kt,res/layout/activity_main.xml}`, `delivery-rider-android/app/build.gradle.kts`, 각 프로젝트 `README.md`
- **내용**:
  - 계정별 `vehicle_type` (`motorcycle` / `car`) 설정 및 `GET/PUT /api/fuel/settings` 추가. `car` 모드 시 웹훅·수동등록·영수증 OCR 모두 20,000원 이상 주유 자동 파밍 허용.
  - 웹 대시보드 **주유 관리** 탭 및 Android 앱(`v1.2.2`) 양쪽에 오토바이/자동차 선택 UI 추가.
- **검증**: `delivery-earnings` 재배포·라이브 확인 및 `delivery-rider-notifier.apk` (`v1.2.2`) 빌드 완료.

### [2026-12-06 #19] 배달 대시보드 `오늘`·`어제` 및 하루씩 이동 검색 UI 추가
- **변경 파일**: `delivery-earnings/static/{index.html,app.js,styles.css}`, `delivery-earnings/README.md`
- **내용**:
  - 대시보드 기간 필터에 `어제` 프리셋 및 일별 이동 컨트롤(`< 전날` · `[날짜 선택]` · `다음날 >`) 추가. 월 단위 외 하루 단위 탐색·비교를 원클릭으로 지원(Caddy CSP `script-src 'self'` 준수).
- **검증**: `delivery-earnings` ARM64 재빌드·배포 후 `https://delivery.yhlee.cloud/` 및 `/app.js` 라이브 반영 확인.

### [2026-12-06 #18] 배달 앱 초절전 최적화 (`delivery-rider-android` `v1.2.1`)
- **변경 파일**: `delivery-rider-android/app/src/main/res/xml/accessibility_service_config.xml`, `RiderAccessibilityService.kt`, `MainActivity.kt`, `activity_main.xml`, `app/build.gradle.kts`, `delivery-rider-android/README.md`
- **내용**:
  - `android:packageNames="com.woowahan.bros,com.coupang.mobile.eats.courier"` OS 단 패키지 필터 추가로 타 앱 사용·대기 시 CPU 소모 0% 달성.
  - 이벤트 간격 완화(`notificationTimeout="1500"`, 내부 스로틀 `2500ms`), `flagReportViewIds` 제거, 지도 화면 등 미파싱 상태의 상시 디스크 덤프 I/O 제거(진단용 전체 덤프 체크박스 기본 OFF).
- **검증**: `v1.2.1`(`versionCode 4`) APK 빌드 및 `ADB_LIBUSB=1 ~/.local/bin/adb install -r`로 Galaxy S24 Ultra 설치·기동 확인.

### [2026-12-06 #17] 배달 앱 화면 자동 수집(`AccessibilityService`) 및 스마트 Upsert API 구축
- **요청/변경 이유**:
  - 배민커넥트·쿠팡이츠 배달파트너 앱의 배달 완료·일별 수익 내역을 캡처 차단(`FLAG_SECURE`) 환경에서도 안전하게 대시보드(`delivery.yhlee.cloud`)로 자동 수집하기 위해 순수 읽기 전용 접근성 자동 동기화 파이프라인 구축.
- **변경 파일**:
  - `delivery-earnings/src/{models.rs,db.rs,handlers.rs,main.rs}`: `POST /api/webhook/screen-sync` 엔드포인트 추가(Bearer Webhook 토큰 인증, `(user_id, work_date, platform)` 기준 스마트 Upsert — 신규 생성, 당일 건수/금액 증가 시 갱신, `명세서`/프로모션/공제가 이미 있는 정산 확정일은 덮어쓰기 방지).
  - `delivery-rider-android/app/src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt` 및 `res/xml/accessibility_service_config.xml`, `AndroidManifest.xml`, `MainActivity.kt`, `activity_main.xml`, `app/build.gradle.kts` (`v1.2.0`, `versionCode 3`):
    - `canPerformGestures="false"` 순수 읽기 전용 접근성 서비스 추가(매크로 탐지 우회 불필요, 터치/클릭 권한 0%).
    - 배민커넥트(`com.woowahan.bros`) `배달내역` 화면(`운행일`, `배달건`, `배달료 합계`) 및 쿠팡이츠 배달파트너(`com.coupang.mobile.eats.courier`) `내 수입` 화면(`MM/DD 요일 배달 N건 X원`) 자동 파싱 후 `/api/webhook/screen-sync` 전송(오프라인 시 `QueueDbHelper` 2시간 재전송 대기열 적재).
    - 기존 `RiderNotificationService` 주유소 결제 알림 자동 기록(`/api/webhook/fuel`, 2만 원 이상 자동차 주유 자동 제외)과 동일 앱에서 동시 동작.
  - `delivery-rider-android/release.keystore`: 향후 업데이트 서명 유지를 위해 로컬 보존(`0600`, Git/공유 금지).
  - `delivery-earnings/README.md`, `delivery-rider-android/README.md`: 각 프로젝트 단독 작업용 인수인계 메모 추가.
- **실행한 검증**:
  - `delivery-earnings` ARM64 재빌드·배포 후 `https://delivery.yhlee.cloud/api/health` (`200`), `POST /api/webhook/screen-sync` 토큰 미제공 `401` 확인.
  - Docker(`--platform linux/amd64`)로 `delivery-rider-notifier.apk` (`v1.2.0`) 빌드 및 macOS `ADB_LIBUSB=1 ~/.local/bin/adb install -r`로 Galaxy S24 Ultra(`SM_S928N`)에 Play Protect 차단 없이 설치·기동 확인.
- **남은 작업 / 운영 주의**:
  - macOS 26.x + Samsung USB 3.0 환경에서 `adb` 기본 백엔드는 `transaction aborted`가 발생할 수 있으므로 반드시 `ADB_LIBUSB=1`을 붙여 실행한다.
  - 배민/쿠팡 앱 UI 텍스트 구조 변경 시 앱 하단 **덤프 복사**로 최신 텍스트 트리를 확인해 `RiderAccessibilityService.kt` 정규식을 갱신한다.

### [2026-12-06 #16] macOS Apple Silicon(ARM64) 네이티브 Docker 스택 전면 재구성 및 이관 완료
- **요청/변경 이유**:
  - Windows 호스트에서 macOS(Apple Silicon ARM64)로 전체 Docker 스택을 이관하면서, Rosetta 2(`linux/amd64`) 에뮬레이션 의존성과 Windows 전용 베이스 이미지(`rocky-dovecot`, `rocky-sendmail`, `rocky-dns`)를 제거하고 모든 8개 서비스를 ARM64 네이티브로 재구성.
- **변경 파일**:
  - `<project-root>/docker-compose.yml` (신규 통합 Compose): 8개 서비스(`caddy`, `http`, `delivery-earnings`, `rspamd`, `dovecot`, `sendmail`, `webmail`, `rocky-dns`) 통합 정의, `http`/`webmail`/`delivery-earnings`/`dovecot`/`rocky-dns` 보안 하드닝 플래그(`read_only`, `cap_drop: ALL`, `no-new-privileges`, 리소스 제한) 반영, 운영 볼륨 6종 `external: true` 보호.
  - `webmail/dovecot/Dockerfile`: `rockylinux:9` 기반 독립 ARM64 빌드로 전환(`vmail` UID 1000 / `mail` GID 12 / `dovecot` GID 97 보장, 자체 서명 TLS 인증서, Sieve 컴파일, `/etc/dovecot/users` 심볼릭 링크).
  - `webmail/sendmail/Dockerfile` 및 설정 파일(`sendmail.mc`, `opendkim.conf`, `key.table`, `signing.table`, `trusted.hosts`, `rsyslog.conf`, `entry.sh`): `rockylinux:9` + EPEL/CRB 기반 독립 ARM64 빌드로 전환(`opendkim`, `rspamd` milter, `greet_pause 5000`, `access.db`, `cyrusv2` LMTP, `/var/spool/mqueue`, `hostname: mail.yhlee.cloud` 적용).
  - `dns/` (`Dockerfile`, `named.conf`, `zones.conf`, zone 파일 2종, `entrypoint.sh`): `rockylinux:9` 기반 독립 ARM64 BIND9 빌드로 전환(Open Resolver 차단 유지, `127.0.0.1:15353` 바인딩).
  - `delivery-earnings/Dockerfile`: `rust:1-slim`(Debian Trixie)과 GLIBC 일치를 위해 런타임 베이스 이미지를 `debian:trixie-slim`으로 변경.
  - `docker_http/`: 정적 포트폴리오 웹/PDF 및 하드닝 `httpd.conf`를 `<project-root>/docker_http`로 배치, `webmail/.dockerignore`에 `.env`·`sendmail/`·`rspamd/` 추가, 환경변수는 `webmail/.env`(권한 `0600`)로 분리.
- **호스트/운영 설정**:
  - MacBook 내부 IP `<LAN_HOST_IP>` 고정 및 공유기 포트포워딩(`80`, `443`, `25`) 이관.
  - macOS 잠자기 방지(`pmset -c sleep 0 disablesleep 1`) 적용.
  - Docker Desktop 4.101.0 `Allow privileged port mapping`(`AllowPrivilegedPortFallback: true`) 활성화로 1024 미만 특권 포트(`80`, `443`, `25`) 외부 접속 허용.
- **실행한 검증**:
  - 기존 컨테이너·이미지·네트워크·볼륨 완전 초기화 후 6개 운영 볼륨(`mailspool`, `dkimkeys`, `caddy_data`, `caddy_config`, `rspamd_data`, `lmtpsock`) 복원 및 전체 ARM64 빌드/기동.
  - 8개 컨테이너 모두 `arm64` 아키텍처·`Up` 상태 확인(`rocky-dns` healthy).
  - 설정/데몬 검증: `httpd -t` (`Syntax OK`), `rspamadm configtest` (`syntax OK`), `doveadm user <admin> <user>` 사서함 격리 확인, `dovecot`(`anvil`/`log`/`config`/`stats`/`auth`) 및 `sendmail`(`rsyslogd`/`opendkim`/`sendmail`) 데몬 정상, `webmail → dovecot:143` IMAP `NOOP OK` 및 `webmail → sendmail:25` SMTP `250 2.0.0 OK` 확인, 기존 DKIM 개인키 보존 확인, `dig @127.0.0.1 -p 15353 www.example.local` (`192.168.0.20`).
  - 외부 HTTPS 검증: `https://yhlee.cloud/`, `https://www.yhlee.cloud/`, `https://mail.yhlee.cloud/login`, `https://delivery.yhlee.cloud/`, `https://www.yhlee.cloud/files/01-system-pentest-report.pdf` 모두 HTTP 200; `/files/` 404 및 `POST /` 405 차단 확인.
- **남은 작업 / 운영 주의**:
  - 일상 운영은 `<project-root>`에서 `docker compose up -d` / `docker compose ps`로 통합 관리한다.
  - `discord-bot/`은 별도 Python 호스트 봇 프로젝트이며 Docker 스택에 포함하지 않았다(필요 시 macOS `launchd`로 별도 등록).

### [2026-12-04 #15] 포트폴리오 웹 리뉴얼, Word→PDF 직접 다운로드 전환 및 정적 웹 보안 하드닝
- **요청/변경 이유**:
  - 기존 `yhlee.cloud` 정적 페이지의 외부 `naver.me` 포트폴리오 링크를 로컬 Word(`.docx`) 보고서 5종(PDF 변환)으로 대체해 자체 서버에서 직접 다운로드할 수 있도록 구성하고, 정적 웹·다운로드 구간 전반의 보안을 강화.
- **변경 파일**:
  - `docker_http/htdocs/files/*.pdf` (신규 5종, Word COM `IncludeDocProps=False`로 개인/로컬 메타데이터 제거 변환):
    1. `01-system-pentest-report.pdf` ← `<local-docs>/1/시스템모의해킹_이영희.docx` (64p, 10.3 MB)
    2. `02-azure-infra-m365-defender.pdf` ← `<local-docs>/2/2팀_Azure_클라우드_인프라_및_M365_Defender_보안_구축.docx` (93p, 7.2 MB)
    3. `03-hybrid-cloud-security.pdf` ← `<local-docs>/3/2팀_하이브리드_클라우드_보안구축.docx` (87p, 5.0 MB)
    4. `04-azure-data-app-security.pdf` ← `<local-docs>/4/2팀_Azure_클라우드_데이터_및_App보안.docx` (82p, 5.5 MB)
    5. `05-azure-behavior-detection-response.pdf` ← `<local-docs>/5/2팀_Azure_클라우드_행위기반_보안탐지_및_대응.docx` (70p, 4.7 MB)
  - `docker_http/htdocs/index.html`, `docker_http/htdocs/style.css`:
    - 5개 보안 프로젝트 제목·내용에 맞춘 포트폴리오 페이지로 리뉴얼(서비스·이력서·블로그·GitHub 링크 유지).
    - Zero-JS, Zero inline style, 외부 CDN 무의존 구조로 설계해 `'unsafe-inline'` 없는 엄격한 CSP 적용 가능하도록 구성. 푸터의 `Apache httpd (docker)` 서버 노출 문구 제거.
  - `docker_http/backup/`: 웹루트에 노출돼 있던 `index.html.bak`을 `htdocs/` 밖으로 이동하고 기존 `index.html` 및 원본 `httpd.conf.orig` 백업 보관.
  - `docker_http/conf/httpd.conf` (신규):
    - `mod_autoindex`, `mod_status`, `ScriptAlias /cgi-bin/` 제거, `Options None`, `AllowOverride None`, `AllowMethods GET HEAD`, `ServerTokens Prod`, `ServerSignature Off`, `TraceEnable Off`, `FileETag None`, `LimitRequestBody 1024`, `FilesMatch`로 숨김/백업/원본 오피스 확장자 차단.
  - `webmail/caddy/Caddyfile` (`yhlee.cloud, www.yhlee.cloud` 블록):
    - `GET`/`HEAD` 외 메서드 `405` 차단, 숨김/백업 파일·디렉터리 인덱스(`/files/`, `/img/`) 및 `/files/` 하위 비-PDF 경로 `404` 차단.
    - 정적 페이지 CSP를 `default-src 'none'; style-src 'self'; img-src 'self'; script-src 'none'`으로 강화(`'unsafe-inline'` 제거) + `COOP`/`CORP: same-origin` 추가.
    - `/files/*.pdf`에 `Content-Security-Policy: default-src 'none'; sandbox`, `X-Robots-Tag: noindex, nofollow`, 프로젝트별 RFC 5987 한글 파일명 `Content-Disposition: attachment` 적용.
  - `docker_http/README.md`: `http` 폴더 단독 작업 시 참고용 요약 인수인계 메모 추가.
- **컨테이너 반영**:
  - `http` 컨테이너를 기존 보안 플래그(`--read-only`, `--cap-drop ALL`, `--security-opt no-new-privileges:true`, `--memory 256m`, `--pids-limit 128`) + `conf\httpd.conf:ro` 마운트로 재생성 후 `caddy reload` 적용.
- **실행한 검증**:
  - `docker exec http httpd -t` (`Syntax OK`), `docker exec caddy caddy validate` (`Valid configuration`).
  - HTTPS(`--resolve` 127.0.0.1:443) 검증: `yhlee.cloud/`, `www.yhlee.cloud/`, `/style.css` HTTP 200 및 보안 헤더 확인; PDF 5종 모두 HTTP 200, `%PDF-1.7` 매직바이트, `application/pdf`, `attachment` 한글 파일명, `sandbox` CSP, `noindex` 확인.
  - 공격 표면 검증: `/files/`, `/img/`, `/index.html.bak`, `/.env`, `/.htaccess`, `/files/test.docx`, `/files/..%2findex.html` 모두 404 차단; `POST`/`PUT`/`DELETE`/`TRACE`/`OPTIONS` 모두 405 차단; `mailnet` 내부에서 `http:80` 직접 호출 시에도 디렉터리 리스팅(404), 비허용 메서드(405), dotfile(403) 차단 확인.
  - 회귀 검증: `https://mail.yhlee.cloud/login` (200), `https://delivery.yhlee.cloud/` (200) 정상.
- **남은 작업 / 운영 주의**:
  - 향후 포트폴리오 PDF를 추가·교체할 때는 (1) Word를 `IncludeDocProps=False`로 PDF 변환해 `docker_http/htdocs/files/`에 ASCII 슬러그명으로 저장, (2) `caddy/Caddyfile`에 해당 파일의 RFC 5987 `Content-Disposition` 헤더 추가 후 `caddy reload`, (3) `htdocs/index.html`에 링크 추가. `htdocs/` 안에는 `.bak`/`.docx`/숨김 파일을 절대 두지 않는다.

### [2026-12-03 #14] 루트 도메인(`yhlee.cloud`)을 정적 웹서비스(`http`)로 연결
- **변경 내용**:
  - `caddy/Caddyfile`: `yhlee.cloud`(@ 루트 도메인)을 `webmail:8082`에서 분리해 `www.yhlee.cloud`와 함께 `http://http:80`(Apache 정적 웹서비스)으로 프록시하도록 변경. 웹메일은 `mail.yhlee.cloud` 전용으로 유지.
- **검증**:
  - `caddy reload` 후 응답 타이틀 검증:
    - `https://yhlee.cloud/` → `이영희 프로필 — yhlee.cloud`
    - `https://www.yhlee.cloud/` → `이영희 프로필 — yhlee.cloud`
    - `https://mail.yhlee.cloud/login` → `로그인 — yhlee.cloud 메일`

### [2026-11-30 #13] Sendmail 로그 정리 및 스팸 봇 차단(`GreetPause`) 적용
- **변경 내용**:
  - `sendmail/Dockerfile`: `sendmail.mc`에 `FEATURE(\`greet_pause', \`5000')dnl` 추가 및 `sendmail.cf` 컴파일 (`rocky-sendmail:with-rspamd`).
  - `sendmail/access`: 신뢰하는 내부 발송원(`localhost`, `127.0.0.1`, `webmail.mailnet`, `delivery-earnings.mailnet`)은 지연 없이 즉시 통과하도록 `GreetPause:... 0` 예외 추가.
  - 로그 정리: 기존 `27MB` `/var/log/maillog`를 비우고 최근 100줄은 `/var/log/maillog.recent`에 보관.
- **검증**:
  - 내부 통신(`webmail` → `sendmail:25`): `0.049초` 만에 `250 2.0.0 OK` (지연 없음).
  - 외부 봇 시뮬레이션(`127.0.0.1:25`, 배너 대기 없이 `EHLO` 전송): `554 ESMTP not accepting messages` 및 `550 5.0.0 Command rejected`로 즉시 차단 확인.

### [2026-11-25 #12] 오픈소스 스팸 필터(Rspamd + Dovecot Sieve) 및 웹메일 스팸 신고/학습 연동
- **아키텍처**:
  1. **`rspamd` 컨테이너 (`rspamd:3.8`, `rspamd/Dockerfile`)**: Alpine 공식 `rspamd` + `rspamd-client` 기반, non-root(`rspamd`) 실행, `mailnet` 내부 전용(호스트 포트 미노출), `rspamd_data` 볼륨에 베이즈 학습 DB 보관.
     - `worker-proxy.inc`: Milter 모드 (`*:11332`), `actions.conf`: 그레이리스팅 비활성화, `add_header = 6.0`, `reject = 15.0`.
     - `worker-controller.inc`: `*:11334` (`172.16.0.0/12` 내부망 학습 API 허용).
  2. **`sendmail` (`rocky-sendmail:with-rspamd`, `sendmail/Dockerfile`)**: `sendmail.mc`에 `INPUT_MAIL_FILTER(\`rspamd', \`S=inet:11332@rspamd, F=, ...')` 추가(fail-open `F=`).
  3. **`dovecot` (`rocky-dovecot:mailbox-isolated`, `dovecot/Dockerfile`, `dovecot.conf`, `dovecot/sieve/spam-to-junk.sieve`)**: `dovecot-pigeonhole` 설치 및 LMTP `sieve` 활성화. `X-Spam: Yes` 또는 `X-Spam-Flag: YES` 헤더가 붙은 메일을 자동으로 `Junk`(스팸편지함)로 배달.
  4. **`webmail:v9` (`app/app.py`, `inbox.html`, `message.html`, `style.css`)**:
     - `/spam-action` (POST, CSRF 검증): `⚠️ 스팸 신고` 시 메일을 `Junk`로 이동하고 `http://rspamd:11334/learnspam`으로 학습 전송. `Junk` 폴더에서는 `✅ 스팸 해제` 시 `INBOX`로 이동하고 `/learnham` 학습 전송.
- **검증**:
  - `rspamadm configtest` `syntax OK` 확인.
  - GTUBE 표준 스팸 테스트 메일 발송 시 Sendmail Milter → Rspamd가 탐지하여 `554 5.7.1 Gtube pattern`으로 즉시 차단 확인.
  - `webmail` → `http://rspamd:11334/learnspam` / `learnham` 컨트롤러 API 통신 확인.
  - `https://mail.yhlee.cloud/login` HTTP 200 확인.

### [2026-11-25 #11] 모바일 반응형 UI 개편 및 최신순 정렬 버그 수정
- **원인 1 (모바일 화면 깨짐)**:
  - `768px` 이하에서 사이드바가 60px 고정으로 공간을 차지하고, 툴바 버튼들이 줄바꿈 없이 찌그러졌으며, 메일 목록이 1행 flex여서 메일 제목(`.mail-subject`)이 0px로 숨겨지는 문제가 있었다.
- **원인 2 (최신순 정렬 오동작)**:
  - `fetch_message_list()`가 `conn.fetch(b"4,3,2,1", ...)`로 요청해도 IMAP 서버(Dovecot)는 응답을 항상 시퀀스 오름차순(`1, 2, 3, 4`)으로 반환하기 때문에 `desc` 선택 시에도 과거순으로 표시됐다.
- **수정 내역**:
  - `app/app.py` (`fetch_message_list`): `conn.fetch()` 결과를 `seq` 정수 기준으로 `reverse=(sort_order != "asc")` 재정렬하도록 수정.
  - `app/templates/base.html`, `inbox.html`, `message.html`, `compose.html`, `settings.html`, `admin.html`: 모바일 전용 햄버거 메뉴(`☰`)·슬라이드 드로어 백드롭 및 헤더 퀵 메일쓰기(`✏️`) 버튼 추가.
  - `app/static/style.css` (`@media (max-width: 768px)`): 사이드바 슬라이드 드로어 전환(본문 100% 폭), 툴바 `flex-wrap` 및 `white-space: nowrap` 적용, 메일 목록 2줄 카드형 레이아웃(1행: 보낸사람+날짜, 2행: 첨부+메일 제목), 쓰기/읽기/관리자 화면 모바일 최적화.
- **검증**:
  - `webmail:v8` 빌드·배포 후 `https://mail.yhlee.cloud/login` HTTP 200 확인.
  - 모의 IMAP `fetch_message_list()` 테스트에서 `desc` (`4,3,2,1`) / `asc` (`1,2,3,4`) 정렬 동작 확인.

### [2026-11-25 #10] SnappyMail·미사용 Docker 정리 및 `mail.yhlee.cloud` 메인 연결
- **요청**: 불필요한 Docker 컨테이너·이미지 및 SnappyMail을 삭제하고, Flask 웹메일(`webmail`)을 `mail.yhlee.cloud` 메인으로 연결.
- **변경 내역**:
  - **컨테이너/볼륨/이미지 정리**: `snappymail`, 중지된 롤백 컨테이너(`webmail-v5`, `webmail-prev`, `sendmail-prev`), `snappymail_data` 볼륨, 구버전 이미지(`webmail:v2~v6`, `djmaze/snappymail:latest`, 구형 `rocky-sendmail`/`lab-dovecot`/`rocky-dns:9` 등) 삭제.
  - **`caddy/Caddyfile`**: SnappyMail 블록을 제거하고 `mail.yhlee.cloud, yhlee.cloud`를 `webmail:8082`로 프록시하도록 변경 (기존 보안 헤더 및 `Cache-Control: no-store` 유지).
  - **`sendmail/access`**: `Connect:snappymail.mailnet RELAY` 규칙 제거 후 `sendmail` 컨테이너 `/etc/mail/access.db` 재생성(`makemap`).
- **검증**:
  - `caddy reload` 후 `https://mail.yhlee.cloud/login`(443), `https://mail.yhlee.cloud:8082/login`, `https://yhlee.cloud/login`, `https://www.yhlee.cloud/` 모두 HTTP 200 확인.
  - `webmail` → `sendmail:25` SMTP `NOOP` 250 OK 확인.

### [2026-11-25 #9] Docker 스택 보안 점검 및 하드닝 조치
- **점검 결과 (발견된 취약점)**:
  1. **`rocky-dns` Open DNS Resolver 노출**: `0.0.0.0:15353`으로 외부에 열려 있고 `/etc/named.conf`에 `allow-query { any; };`, `recursion yes;`가 설정되어 DNS 증폭(DDoS) 악용 위험이 있었다.
  2. **`dovecot` 구형 이미지 및 호스트 포트/SSH 잔존**: 실행 중인 `dovecot`이 `rocky-dovecot` 구형 이미지였고, `PortBindings`에 SSH(`2223`) 및 평문 `110`/`143`이 남아 있었다. 또한 `rocky-dovecot:mailbox-isolated` 이미지의 `/etc/dovecot/users`가 심볼릭 링크가 아닌 일반 파일로 구워져 있어 볼륨의 `dovecot-users`를 읽지 못하는 문제가 있었다.
  3. **`webmail` 개발 서버 및 과도한 Linux Capabilities**: `python app.py` (Werkzeug 개발 서버)로 실행 중이었고, 기본 Linux capabilities가 모두 허용된 상태였다.
- **조치 내역**:
  - **`webmail:v7` 전환** (`requirements.txt`, `Dockerfile`, `app/app.py`):
    - `gunicorn` (`--workers 1 --threads 8`, 인메모리 세션 호환)으로 전환하고, `init_mail_permissions()`가 WSGI 기동 시 자동 실행되도록 수정.
    - 컨테이너에 `--security-opt no-new-privileges:true --cap-drop ALL --cap-add CHOWN --cap-add DAC_OVERRIDE --cap-add FOWNER` 적용.
  - **`dovecot` 격리 재생성** (`dovecot/Dockerfile`):
    - `dovecot/Dockerfile`에 `RUN ln -sf /var/spool/mail/dovecot-users /etc/dovecot/users`를 추가하여 `rocky-dovecot:mailbox-isolated`를 재빌드.
    - 호스트 포트 게시 없이 `mailnet` 내부 전용으로 재생성하고, `sshd`를 실행하지 않으며 `--security-opt no-new-privileges:true` 적용. `/var/mail/pending-users.json` 권한 `0600` 복구.
  - **`rocky-dns:9-hardened` 전환**:
    - `/etc/named.conf`의 `allow-query`와 `allow-recursion`을 로컬/사설망 대역(`localhost; 127.0.0.1; 10.0.0.0/8; 172.16.0.0/12; 192.168.0.0/16;`)으로 제한.
    - 호스트 포트 바인딩을 `127.0.0.1:15353`으로 축소하고 `--security-opt no-new-privileges:true` 적용.
- **검증**:
  - `https://yhlee.cloud/login`(443), `https://yhlee.cloud:8082/login`, `https://mail.yhlee.cloud/`(443), `https://www.yhlee.cloud/`(443) 모두 HTTP 200, `https://mail.yhlee.cloud/?admin`은 HTTP 403 차단, `http://yhlee.cloud/login`은 308 리다이렉트 확인.
  - `webmail` → `dovecot:143` IMAP `NOOP` OK 및 `sendmail:25` SMTP `NOOP` 250 OK 확인.
  - `doveadm user`로 `yhlee`/`park` 사서함 격리 경로 정상 확인.
- **운영 주의**:
  - `webmail` 재생성으로 인메모리 세션이 초기화되어 사용자는 다시 로그인해야 한다.
  - 중지 상태의 롤백용 컨테이너(`webmail-v5`, `webmail-prev`, `sendmail-prev`)는 유지해 두었으며, 이상이 없으면 추후 `docker rm`으로 정리 가능하다.

### [2026-11-25 #7] Docker 웹 서비스 HTTPS 전환 (Caddy + Let's Encrypt)
- **요청**: Docker로 실행 중인 웹 서비스들을 HTTPS로 전환하고, 다음 작업자를 위한 메모 갱신.
- **구성 변경**:
  - `caddy:2-alpine` 컨테이너를 `mailnet`에 추가하고 호스트 포트 `80`, `443`, `8081`, `8082`를 게시했다. Caddy가 TLS를 종료하고 내부 컨테이너와는 HTTP로 통신한다.
  - `yhlee.cloud` → `webmail:8082`, `mail.yhlee.cloud` → `snappymail:8888`, `www.yhlee.cloud` → `http:80`으로 프록시한다.
  - Let's Encrypt 인증서를 HTTP-01 방식으로 3개 도메인 모두 발급받았다. 인증서와 ACME 계정 키는 `caddy_data` 볼륨에 보관되며 자동 갱신된다.
  - `webmail`을 `webmail:v4`로 교체하고 **호스트 포트 게시를 제거**했다. `SESSION_COOKIE_SECURE=1`을 사용한다.
  - `snappymail`은 `127.0.0.1:8083`, `http`는 호스트 포트 없이 `mailnet`에만 연결했다.
  - `app/app.py`: `ProxyFix(x_for=1, x_proto=1)` 추가, 아이디 저장 쿠키에 `Secure` 추가, 시작 시 사서함 디렉터리 실행(x) 권한 자동 보정(`ensure_mailbox_permissions`) 추가.
  - `.dockerignore`를 추가해 `__pycache__` 등이 이미지에 포함되지 않게 했다.
- **발견 및 수정 (중요)**:
  - `/var/mail/homes`, `/var/mail/mailboxes`가 `drw-rwS---`(2660)로 되어 있어 Dovecot이 디렉터리를 통과하지 못하고 `SELECT`가 `NOPERM`으로 실패했다. 로그인은 되지만 받은편지함에서 곧바로 로그인 화면으로 돌아가는 증상의 원인이었다.
  - `chmod 2770`과 하위 디렉터리 `u+rwX,g+rwX`로 복구했고, 웹메일 시작 시 자동 보정하도록 반영했다.
- **검증**:
  - 호스트에서 `--resolve`로 `https://yhlee.cloud/`(443)과 `https://yhlee.cloud:8082/` 모두 HTTP 200, 공인 인증서 검증 성공.
  - apex/mail/www HTTP 요청이 HTTPS로 308 리다이렉트되는 것을 확인.
  - HTTPS 로그인 → 받은편지함 → 메일 열람 → PDF/JPG 첨부 다운로드·썸네일 → 텍스트 보기 → 로그아웃까지 통과.
  - 외부 네트워크에서 `https://yhlee.cloud:8082/` 접속 성공.
  - 사서함 디렉터리 권한을 일부러 2660으로 되돌린 뒤 웹메일을 재시작해 자동 복구와 IMAP `SELECT` 성공을 확인.
- **남은 운영 작업**:
  - 공유기에 `WAN 443 → <LAN_HOST_IP>:443` 포워딩을 추가해야 `https://yhlee.cloud/`(포트 없는 표준 주소)가 외부에서 동작한다. 현재 외부 HTTPS는 `:8082` 경로만 열려 있다.
  - 443 포워딩 후 `-p 8082:443` 호환 매핑은 제거해도 된다. 기존 북마크 사용자가 있으면 유지한다.
  - SnappyMail을 외부에 공개하려면 `mail.yhlee.cloud`가 443으로 도달 가능해야 한다.
  - apex는 웹메일, `www`는 기존 정적 프로필 페이지다. apex를 프로필로 쓰려면 `caddy/Caddyfile`의 사이트 블록을 맞바꾼다.
- **정리**: 검증용 `attview` 계정과 테스트 메일, 컨테이너 `/tmp` 테스트 스크립트, 로컬 `app/__pycache__`를 삭제했다.

### [2026-11-24 #6] 외부 공개 보안 구성 요청
- 사용자가 외부 접속을 요청했다. 현재 웹메일은 HTTP(`0.0.0.0:8082`)와 `SESSION_COOKIE_SECURE=0`으로 동작하며, Dovecot의 SSH/평문 POP3·IMAP 포트도 외부에 공개되어 있어 안전한 공개 상태가 아니다.
- 다음 작업은 HTTPS 역방향 프록시를 443에 배치하고, 웹메일을 loopback 전용으로 변경하며, 세션 Secure 쿠키를 활성화하고, 불필요한 메일·SSH 포트의 외부 노출을 제거하는 것이다.
- **후속**: #7에서 HTTPS 전환과 위 항목 대부분을 완료했다.

### [2026-11-24 #5] 계정 격리 운영 반영 및 최종 검증
- **적용**: 실행 중인 `webmail` 컨테이너를 `webmail:v3`로 교체했다. 새 컨테이너는 무작위 `SECRET_KEY`, `DOVECOT_AUTH_GID=97`, 기존 `mailnet` 네트워크 및 `mailspool` 볼륨을 사용한다.
- **검증**:
  - 웹메일의 `ensure_users_file_permissions()` 실행 후에도 계정 파일 권한은 `0640`, 소유자는 `root`, 그룹은 Dovecot auth GID(`97`)로 유지됨을 확인했다.
  - Dovecot 조회에서 `yhlee`는 `/var/mail/mailboxes/yhlee`, `park`는 `/var/mail/mailboxes/park`을 사용한다.
  - `yhlee`에는 기존 `Sent`를 포함한 폴더가 있고, `park`에는 `INBOX`만 있어 보낸편지함 공유가 해소됐다.
  - `http://127.0.0.1:8082/login`이 HTTP 200으로 응답한다.
- **남은 운영 작업**: 현재 실행 중인 Dovecot은 수정된 설정을 사용 중이다. Dovecot 컨테이너를 *재생성*할 때는 반드시 `rocky-dovecot:mailbox-isolated` 이미지(프로젝트 `dovecot/`에서 빌드됨)를 사용해야 설정이 유지된다.

### [2026-11-24 #4] 계정별 사서함 격리 복구
- **원인**: Dovecot passwd-file의 home 필드에 `/home/vmail/%u`를 문자 그대로 기록했다. passwd-file은 이 필드의 `%u`를 확장하지 않아 모든 사용자가 `/home/vmail/%u/.imap`을 공유했고, 결과적으로 다른 계정의 `Sent`가 노출됐다.
- **수정**:
  - Dovecot 메일 인덱스 경로를 영속 볼륨의 `/var/mail/mailboxes/%n`으로 분리하고 사용자 홈을 `/var/mail/homes/%n`으로 변경했다.
  - 신규 승인 계정은 `/var/mail/homes/<username>`이라는 실제 경로를 passwd-file에 기록한다.
  - 기존 공용 `.imap`은 `/var/mail/mailbox-migrations/20261124-account-isolation/`에 보존하고, 확인된 기존 소유자 `yhlee`의 새 사서함으로 복사했다. `park` 등 다른 계정은 빈 사서함으로 분리된다.
  - Dovecot 계정 파일은 `root:dovecot`, `0640`으로 유지한다. 웹메일의 권한 보정도 이 정책을 유지하도록 변경했다.
  - 재생성에 대비한 [Dovecot Dockerfile](dovecot/Dockerfile)과 [설정](dovecot/dovecot.conf)을 추가했다. Dovecot 이미지를 재빌드할 때 이 파일을 사용해야 분리 설정이 유지된다.
- **검증**: `doveadm user`로 `yhlee`와 `park`가 서로 다른 home/mail 경로를 사용하는 것을 확인했고, `yhlee`의 폴더에는 `Sent`가, `park`에는 `INBOX`만 존재함을 확인했다.

### [2026-11-24 #3] 보안 강화 및 운영 인수인계
- **수정 완료**:
  - 기본값으로 노출되어 있던 Flask `SECRET_KEY`를 제거했다. 32자 이상의 `SECRET_KEY`가 없으면 앱이 시작하지 않는다.
  - Flask 서명 쿠키에 평문 IMAP 비밀번호를 저장하던 방식을 제거했다. 브라우저에는 불투명 토큰만 남고 비밀번호는 앱 프로세스 메모리에 8시간만 보관된다. 컨테이너 재시작 또는 관리자 비밀번호 재설정 후에는 다시 로그인해야 한다.
  - 모든 POST 요청에 CSRF 토큰 검증을 적용했고, 로그아웃을 POST로 전환했다.
  - 가입/비밀번호 변경/관리자 재설정에 12자 이상 및 문자 종류 3종 이상 정책을 적용했다.
  - 승인 대기 JSON 파일은 원자적 교체와 `0600` 권한으로 저장한다. 기존의 `0666` 전체 쓰기 권한을 제거했다.
  - 임의 IMAP 폴더/메시지 번호 입력, 메일 헤더 줄바꿈, 과도한 업로드를 서버에서 차단했다.
- **운영 시 꼭 확인할 항목**:
  - 배포 시 `SECRET_KEY`를 환경변수 또는 Docker secret으로 주입한다. 값이 누출되었거나 기존 기본 키를 사용했다면 즉시 새 값으로 교체하고 모든 사용자가 다시 로그인하도록 한다.
  - 공개 운영은 TLS 종료 역방향 프록시 뒤에서만 하고 `SESSION_COOKIE_SECURE=1`을 유지한다. README의 `127.0.0.1` 포트 바인딩을 임의로 `0.0.0.0`으로 넓히지 않는다.
  - `dovecot-users` 파일은 `root:dovecot`, `0640`이어야 한다. Dovecot 이미지에서 `dovecot` 그룹의 GID가 달라지면 `DOVECOT_AUTH_GID` 환경변수를 그 값으로 맞춘다.
  - 앱은 단일 프로세스 메모리 세션 저장소를 사용한다. 수평 확장이나 다중 worker로 전환할 경우 Redis 등 공유 세션 저장소로 교체한다.

### [2026-11-24 #2] 관리자 페이지 및 회원가입 승인 시스템 구현
- **관리자 설정**:
  - `yhlee@yhlee.cloud` 및 `root`를 관리자로 지정 (`ADMIN_USERS = ["yhlee", "root"]`).
  - `@admin_required` 데코레이터 및 전역 템플릿용 `inject_admin_context()` 등록.
- **가입 승인제 (Pending Approval Flow)**:
  - `PENDING_USERS_FILE` (`/var/mail/pending-users.json`) 도입으로 승인 전 사용자를 별도 관리.
  - `/signup`: 바로 dovecot 계정으로 등록하지 않고 `add_pending_user()`로 대기 목록에 추가.
  - `/login`: 승인 대기 중인 사용자가 로그인 시도시 `flash("...관리자의 가입 승인을 대기 중입니다.")` 경고 안내.
- **관리자 대시보드 (`/admin`)**:
  - 템플릿: `templates/admin.html`, 스타일: `static/style.css`
  - 라우트:
    - `GET /admin`: 통계 요약, 승인 대기자 목록, 전체 등록 계정 목록 렌더링.
    - `POST /admin/approve/<username>`: 가입 승인 처리 (`dovecot-users` 추가 및 pending 삭제).
    - `POST /admin/reject/<username>`: 가입 신청 거절 (pending 삭제).
    - `POST /admin/delete/<username>`: 계정 삭제 (관리자 본인 계정 삭제 방지).
    - `POST /admin/reset-password`: 특정 사용자의 비밀번호 관리자 권한으로 강제 재설정.
- **네비게이션 연동**:
  - 모든 메일 템플릿(`inbox`, `compose`, `message`, `settings`)의 사이드바에 관리자일 경우 `🛡️ 관리자` 메뉴 및 대기자 수 뱃지 표시.

### [2026-11-24 #1] 첨부파일 및 이미지 수발신 기능 완성
- **수신/표시 이슈 해결**:
  - `safe_filename()` 이중 검증(`part.get_filename()` + `part.get_param("name")`) 및 RFC 2047/5987 한글 파일명 지원.
  - 인라인 이미지(`cid:`) Base64 Data URI 치환 및 첨부목록 동시 노출(`is_inline: True`).
  - 본문 iframe `sandbox` 정책 조정 및 자동 높이 조절 스크립트 추가.
  - 메일 목록 첨부 아이콘(📎) 추가.
- **발신 기능 구현**:
  - `compose.html`: 네이버 스타일 파일 첨부 바, 드래그앤드롭, 용량 실시간 체크.
  - `app.py`: `send_mail` 라우트 MIME 멀티파트 첨부 구성, Sendmail SMTP 발송, IMAP `Sent` 저장.

### [2026-11-25 #8] 메일 송수신 장애 복구 (빈 CC 발송 버그 + SMTP 25 포트)
- **증상**: 웹메일에서 발송하면 `/compose`로 되돌아오고, 외부에서 온 메일이 수신되지 않음.
- **원인 1 (발송)**: Python 3.12의 `email.utils.getaddresses([to, ""])`가 빈 CC를 `('', '')` 항목으로 반환한다. CC를 비우면 `any(not addr ...)` 검사에 걸려 모든 발송이 "받는 사람 또는 참조 이메일 주소가 올바르지 않습니다"로 거부되었다.
  - `send_mail()`에서 빈 주소를 제거하도록 수정하고 `webmail:v5`로 빌드·배포했다.
- **원인 2 (수신)**: 호스트 재부팅 후 `sendmail` 컨테이너의 25 포트 게시가 사라졌다. 기존 `-p 2222:22`가 Windows 예약 포트 범위(2204-2303)에 걸려 Docker가 포트 매핑을 복원하지 못한 것이 원인이다.
  - `sendmail`을 `rocky-sendmail:latest` 이미지로 재생성하고 `-p 25:25`만 게시했다. 22/2222는 게시하지 않는다.
  - 외부 3개 노드에서 25/TCP 접속 성공, 로컬 LMTP 배달 성공을 확인했다.
- **검증**:
  - 앱 발송 라우트: `to=test@yhlee.cloud`, `cc=` 빈 값 → 302 `/inbox`, Dovecot LMTP `saved mail to INBOX`.
  - `https://yhlee.cloud/`(443), `https://yhlee.cloud:8082/`, `https://mail.yhlee.cloud/` 모두 HTTP 200.
- **주의**:
  - `webmail` 재생성으로 메모리 세션이 초기화되어 사용자는 다시 로그인해야 한다.
  - 재부팅 후 `docker ps`에서 `sendmail`의 `0.0.0.0:25->25/tcp`를 반드시 확인한다. 2222/2223 같은 Windows 예약 범위 포트는 다시 게시하지 않는다.
  - 롤백용으로 `webmail-prev`, `sendmail-prev`가 중지 상태로 남아 있다.

---

## ⚠️ 트러블슈팅

### 로그인 직후 받은편지함에서 다시 로그인 화면으로 돌아감 (`NOPERM`)
Dovecot 로그에 `missing +x perm: /var/mail/mailboxes` 또는
`chdir(/var/mail/homes/...) failed: Permission denied`가 보이면 사서함
디렉터리의 실행(x) 권한이 빠진 것이다. 웹메일은 시작할 때
`ensure_mailbox_permissions()`로 자동 보정하지만, 즉시 수동으로 고치려면:
```powershell
docker exec dovecot chmod 2770 /var/mail/homes /var/mail/mailboxes
docker exec dovecot sh -c "chmod -R u+rwX,g+rwX /var/mail/homes /var/mail/mailboxes"
```
소유권(`vmail:mail`)은 바꾸지 않는다. `dovecot-users`는 별도로
`root:dovecot`, `0640`을 유지해야 한다.

### "메일 서버 인증에 일시적인 문제가 있습니다"
Dovecot 컨테이너 재시작 시 `/var/spool/mail/dovecot-users` 권한이 바뀔 수 있습니다.
`webmail` 앱이 시작할 때와 로그인 직전에 `ensure_users_file_permissions()`로
`root:dovecot`, `0640`으로 복원하지만, 수동으로 처리하려면:
```powershell
docker exec dovecot chown root:dovecot /var/spool/mail/dovecot-users
docker exec dovecot chmod 640 /var/spool/mail/dovecot-users
```
