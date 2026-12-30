# yhlee.cloud Homelab Stack (ARM64 Docker + Android Apps)

Apple Silicon(macOS ARM64) 홈서버 위에서 **Docker Compose(13개 네이티브 ARM64 컨테이너)** + **호스트 네이티브 모니터링 데몬** + **3종의 실사용 Android Kotlin 앱**으로 직접 구축·운영 중인 통합 서비스 소스 저장소입니다.

> **보안 안내**: 이 저장소는 포트폴리오·코드 공개용으로 모든 실제 API 키, `.env`, 비밀번호 해시, Android 서명 키스토어(`release.keystore`), SQLite 운영 DB, 메일 스풀, ROM/PDF/APK 바이너리가 `.gitignore`로 완전히 제외되어 있습니다.

---

## Architecture Overview

```mermaid
flowchart LR
  Internet["HTTPS :443 (TCP/UDP HTTP/3) · SMTP :25"] --> Caddy["Caddy 2 (TLS / Strict CSP)"]
  Internet --> Sendmail["Sendmail + OpenDKIM (:25)"]

  subgraph webnet ["webnet (Reverse Proxy)"]
    Caddy --> Http["Apache httpd (yhlee.cloud)"]
    Caddy --> Webmail["Flask Webmail (mail.yhlee.cloud)"]
    Caddy --> AuthSSO["Rust OAuth2 SSO (auth.yhlee.cloud)"]
    Caddy --> Delivery["Rust Delivery Ledger (delivery.yhlee.cloud)"]
    Caddy --> Omok["Rust Omok/Janggi/Chess (omok.yhlee.cloud)"]
    Caddy --> Tetris["Rust Anti-Cheat Tetris (tetris.yhlee.cloud)"]
    Caddy --> Arcade["Rust Retro Arcade (arcade.yhlee.cloud)"]
    Caddy --> TubeWeb["Flask YhTube Portal (tube.yhlee.cloud)"]
    Caddy --> MacMon["Host mac-monitor (:8089, Admin SSO)"]
  end

  subgraph ssonet ["ssonet (Internal Backchannel)"]
    AuthSSO --- Delivery
    AuthSSO --- Omok
    AuthSSO --- Arcade
    AuthSSO --- TubeWeb
  end

  subgraph mailnet ["mailnet (Mail & Spam Stack)"]
    Webmail --- Dovecot["Dovecot IMAP/LMTP + Sieve"]
    Webmail --- Sendmail
    Sendmail --- Rspamd["Rspamd 3.8 Milter"]
    Sendmail --- Dovecot
    Delivery -. "SMTP Notify" .-> Sendmail
    Arcade -. "SMTP Notify" .-> Sendmail
  end

  AndroidWeb["Android Web-Synced App (cloud.yhlee.rider)"] -->|HTTPS Webhook + SSE Mail Push| Caddy
  AndroidLocal["Android Local-Only App (cloud.yhlee.ledger)"] -->|Auth + Map Proxy| Caddy
```

---

## Services & Projects

| 디렉터리 | 기술 스택 | 주요 기능 |
|---|---|---|
| [`delivery-earnings/`](./delivery-earnings) | Rust (Axum + SQLite) + Vanilla JS | 배민·쿠팡 수익/미션/주유/정비 통합 대시보드, PDF·영수증 OCR, VWorld/OSM 지도 타일 프록시, 1080p 동선 PNG/타임랩스 동영상 내보내기, Bearer Webhook API |
| [`delivery-ledger-android/`](./delivery-ledger-android) | Kotlin (Android SDK 34) | 100% 폰 내부 SQLite 로컬 배달 장부, 읽기 전용 접근성 자동수집, 주유 알림 파밍, 실시간 GPS 운행/후면단속 TTS 경고, 플로팅 HUD, 하드웨어 H.264 1080p 동선 MP4 내보내기 |
| [`delivery-rider-android/`](./delivery-rider-android) | Kotlin (Android SDK 34) | `delivery.yhlee.cloud` 실시간 동기화 컴패니언 앱, 오프라인 재전송 대기열, 실시간 SSE 새 메일 푸시 알림, GPS 운행·후면단속 공유 DB·동선 MP4 내보내기 |
| [`tube-player-android/`](./tube-player-android) | Kotlin + Jetpack Compose + Media3 (Android SDK 35) | 개인용 광고 없는 네이티브 YouTube 클라이언트(`YhTube`), `NewPipeExtractor` 스트림 추출, 백그라운드 재생(`MediaSessionService`), Android PiP & 드래그 플로팅 팝업 창, SponsorBlock 자동 스킵, 로컬 SQLite 구독·재생목록·시청기록, 제스처·수면 타이머 |
| [`tube-web/`](./tube-web) | Python (Flask + Gunicorn + SQLite) | SSO 통합 로그인(`auth.yhlee.cloud`) 전용 `YhTube` APK 배포·사용 가이드 포털(`tube.yhlee.cloud`), GitHub Releases 자동 동기화 + SHA-256 무결성 검증, 미인증 다운로드 원천 차단(`401`) |
| [`webmail/`](./webmail) | Python (Flask + Gunicorn) + Sendmail + Dovecot + Rspamd + Caddy | 자체 메일 서버(DKIM/SPF/DMARC/GreetPause/Sieve), 관리자 승인제 웹메일, 안읽음/읽음 구분, 수신 확인, 모바일 실시간 SSE 푸시 API |
| [`auth-sso/`](./auth-sso) | Rust (Axum + SQLite) | 메일 계정(`dovecot-users` 읽기 전용) 기반 자체 중앙 OAuth2 SSO IdP (내부 `ssonet` 백채널 코드 교환) |
| [`omok-web/`](./omok-web) | Rust (Axum + WebSocket + SQLite) | SSO 연동 실시간 한글 오목(렌주 금수)·한글 장기(4대 포진)·FIDE 체스 3단계 Rust AI + 1:1 멀티 대전 + 로비 접속자/채팅 |
| [`tetris-web/`](./tetris-web) | Rust (Axum + HTML5 Canvas) | 256-bit 세션 바인딩 + Mulberry32 7-Bag 시드 + 서버 SRS 리플레이 검증 안티치트 웹 테트리스 |
| [`arcade-web/`](./arcade-web) | Rust (Axum + EmulatorJS WASM) | 승인 계정 전용 프라이빗 오락실 런처 (FBNeo/MAME/SNES/NES/GBA/DOSBox-Pure 자체 호스팅, 64KB 청크 스트리밍, 경로별 CSP 분리) |
| [`mac-monitor/`](./mac-monitor) | Python 3 Stdlib (`launchd`) | Apple Silicon macOS CPU/RAM/APFS/외장 SSD/네트워크 + Docker 컨테이너 리소스·로그 실시간 관리자 대시보드 (Zero-Trust SSO Admin 전용) |
| [`docker_http/`](./docker_http) | Apache `httpd:2.4` (Hardened) | Zero-JS / Zero inline style 정적 포트폴리오 웹 |
| [`dns/`](./dns) | BIND 9 (Rocky Linux 9) | 내부 전용 권한 DNS (`127.0.0.1:15353`, Open Resolver 차단) |
| [`docker-compose.yml`](./docker-compose.yml) | Docker Compose | 13개 ARM64 네이티브 서비스 통합 오케스트레이션 |

---

## Security Hardening Highlights

- **Container Isolation**: 전 서비스 `no-new-privileges:true`, `cap_drop: ALL`(최소 Capability만 선택 부여), `mem_limit`/`pids_limit`, 다수 서비스 `read_only: true` + `tmpfs`, 네트워크 4분리(`webnet` · `ssonet(internal)` · `mailnet` · `dnsnet`).
- **Web & Auth Defense**: Caddy 자동 HTTPS(HTTP/3 포함), HSTS, 경로별 엄격한 CSP(`script-src 'self'`), CSRF 미들웨어(`Origin`/`Sec-Fetch-Site`/`X-Requested-With`), OS CSPRNG 256-bit 세션 토큰, Argon2id 패스워드 해싱, Default-Deny 승인제.
- **Mail Security**: OpenDKIM 서명, Rspamd Milter + Dovecot Sieve 스팸 격리, Sendmail `GreetPause` 및 내부 릴레이 화이트리스트(오픈 릴레이 차단), 계정별 사서함 격리.
- **Android Build Security**: 키스토어 암호를 Dockerfile/Gradle에 하드코딩하지 않고 Docker BuildKit `--secret`으로만 주입(이미지 레이어·Git 이력 무노출).

---

## Local Setup (Template)

1. 각 `.env.example` 파일을 `.env`로 복사하고 강력한 랜덤 비밀값(`openssl rand -hex 32`)을 설정합니다:
   - `cp auth-sso/.env.example auth-sso/.env`
   - `cp delivery-earnings/.env.example delivery-earnings/.env`
   - `cp webmail/.env.example webmail/.env`
2. Rspamd 컨트롤러 해시 설정 파일을 생성합니다:
   - `cp webmail/rspamd/local.d/worker-controller.inc.example webmail/rspamd/local.d/worker-controller.inc`
   - `rspamadm pw` 출력 해시로 `password`/`enable_password`를 교체합니다.
3. 외부 영속 볼륨(`mailspool`, `dkimkeys`, `caddy_data`, `caddy_config`, `rspamd_data`, `lmtpsock`)을 생성한 뒤 기동합니다:
   ```bash
   docker compose up -d --build
   ```
4. Android APK 릴리즈 빌드(Apple Silicon Mac 기준 `--platform linux/amd64`, 로컬 `.keystore_pass` `chmod 600` 준비):
   ```bash
   cd delivery-ledger-android   # 또는 delivery-rider-android
   DOCKER_BUILDKIT=1 docker build --platform linux/amd64 \
     --secret id=keystore_pass,src=./.keystore_pass \
     --target export --output type=local,dest=./tmp-out .
   ```
