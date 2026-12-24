# yhlee.cloud 중앙 통합 로그인 서버 (`auth-sso` · `auth.yhlee.cloud`)

`yhlee.cloud` 메일 계정(`/var/mail/dovecot-users`, 읽기 전용 마운트)을 단일 진실 원천(SSOT)으로 사용하는 **전용 Rust (Axum + SQLite) OAuth2 Authorization Code SSO IdP**입니다.

## 아키텍처 및 보안 설계
- **계정 단일화**: 기존 웹메일(`dovecot-users`, `{SHA512-CRYPT}$6$...`) 계정을 그대로 검증하며, `mailspool:/var/mail:ro` 읽기 전용 마운트 + `GID 97` 보조 그룹으로 메일 스풀 쓰기 권한 0%.
- **표준 OAuth2 Authorization Code Flow**:
  - `GET /sso/authorize?client=<id>&redirect_uri=<uri>&state=<state>`: 하드코딩된 클라이언트·리다이렉트 화이트리스트만 허용(Open Redirect 원천 차단). 이미 SSO 로그인 상태면 비밀번호 재입력 없이 즉시 60초·1회용 256-bit `code` 발급.
  - `POST /internal/sso/exchange`: 내부 Docker 네트워크(`mailnet`) 전용 백채널. Caddy 외부 `404` 차단 + `X-Forwarded-For` 거부 + 256-bit `SSO_INTERNAL_SECRET` 상수시간 검증.
- **세션 및 하드닝**: 256-bit OS CSPRNG 영구 SQLite 세션(`__Host-yhlee_sso`, `HttpOnly; Secure; SameSite=Lax`), 계정+IP 분리 Rate-Limit, CSRF 미들웨어, 엄격 CSP(`script-src 'self'`, 인라인 JS/CSS 0%), 컨테이너 `read_only`, `cap_drop: ALL`, `no-new-privileges`, `mem_limit: 96m`.

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 스택 통합 메모는 `../webmail/README.md`를 함께 참고한다. 비밀번호·시크릿·토큰 등 민감 정보는 절대 기록하지 않는다.

### [2026-12-25 #5] 통합 로그인(SSO) 페이지 연동 서비스 미리보기 5종 탭 & 이용 가이드 추가 (오락실 비공개 유지, `?v=20261225a`)
- **생성/변경 파일**: `static/previews/{delivery,webmail,omok,janggi,chess}.png`(신규), `src/{handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`, `README.md`
- **내용**:
  - Caddy 엄격 CSP(`img-src 'self'`, `style-src 'self'`, `script-src 'self'`)를 그대로 유지하기 위해 자체 `/previews/:name` 엔드포인트(`include_bytes!`)로 5개 공개 서비스(배달·웹메일·오목·장기·체스) 실제 화면 미리보기를 서빙.
  - 비로그인 상태(`#login-view`)에서는 2컬럼 미리보기 탭 + 3단계 SSO 이용 가이드를 노출하고 로그인 완료 후(`#portal-card`)에는 기존 중앙 포털 레이아웃으로 자동 전환. URL `client`/`next` 파라미터에 맞춰 해당 서비스 탭을 자동 선택하며, 저작권 보호 대상인 오락실(`arcade-web`)은 로그인 전 쇼케이스에 노출하지 않음.
- **검증**: `node --check static/app.js`, `cargo test --release`·`auth-sso:arm64` 배포, `https://auth.yhlee.cloud/`(`200`) 및 5종 `/previews/*.png`(`200 image/png`), 미존재 경로 `404` 확인.

### [2026-12-14 #4] 포털 `한글 오락실 런처` 안내 문구 최신화 (`SSO 자동 로그인 · 100+ 아케이드 · PC DOS`)
- **변경 파일**: `static/index.html`
- **내용**: `arcade-web`의 SSO 자동 연동 전환에 맞춰 포털 바로가기 설명을 `SSO 자동 로그인 · 100+ 아케이드 · PC DOS`로 갱신.
- **검증**: `auth-sso:arm64` 재빌드·기동, `https://auth.yhlee.cloud/` HTTP `200` 확인.

### [2026-12-13 #3] 관리자 전용 맥·도커 서버 모니터(`/monitor/`) 리다이렉트 허용 및 포털 바로가기 추가
- **변경 파일**: `src/security.rs`, `static/{index.html,app.js}`, `../webmail/caddy/Caddyfile`
- **내용**: `sanitize_next_path()` 및 프론트 `isSafeNext()`에 `/monitor`·`/monitor/` 경로를 화이트리스트 추가(Open Redirect 차단 유지)하고, 로그인 포털에 `role === "admin"`에게만 표시되는 **`🖥️ 맥·도커 서버 모니터`** 카드를 추가.
- **검증**: `auth-sso:arm64` 재빌드·배포, `https://auth.yhlee.cloud/` HTTP `200` 및 `/monitor/` 미인증 `302 → /?next=/monitor/`·API `401` 차단 확인.

### [2026-12-09 #2] SSO A안 확정 (`delivery`·`arcade`·`omok` 연동 / `mail` 보안 분리 유지) 및 포털 런처 업데이트
- **변경 파일**: `static/index.html`
- **내용**: 로그인 후 포털 런처에 `delivery`(`/api/auth/sso/login`), `omok`(`/api/auth/sso/start`), `arcade`(`/api/auth/sso/login`) 원클릭 SSO 바로가기를 배치하고, `mail.yhlee.cloud`는 Dovecot Master User를 열지 않는 보안 분리(독립 로그인) 정책을 명시.
- **검증**: `auth-sso:arm64` 재빌드·기동, Open Redirect(`400`)·`client=mail`(`400`)·외부 `/internal/sso/exchange`(`404`)·`X-Forwarded-For`(`403`)·시크릿 누락/오류(`401`) 차단 확인.

### [2026-12-07 #1] 중앙 메일 계정 SSO IdP (`auth-sso`, `auth.yhlee.cloud`) 최초 구축
- **생성 파일**: `Cargo.toml`, `Dockerfile`, `.gitignore`, `src/{main,security,db,handlers}.rs`, `static/{index.html,styles.css,app.js}`, `README.md`
- **내용**: `dovecot-users` `{SHA512-CRYPT}` 읽기 전용 인증 기반 전용 SSO IdP 구축(`omok`, 향후 `arcade`·`delivery` 클라이언트 화이트리스트 내장).
