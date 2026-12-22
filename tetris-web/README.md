# NEON TETRIS (`tetris.yhlee.cloud`)

보안과 안티치트에 초점을 맞춰 **Rust (Axum + SQLite)** 백엔드와 **순수 HTML5 Canvas / Vanilla JS** 프론트엔드로 구현한 웹 테트리스 아케이드입니다.

## 주요 기능
- **표준 가이드라인 테트리스**: 결정론적 7-Bag, SRS 회전 + Wall Kick, 고스트 피스, Hold(`C`/`Shift`), Next 4개 미리보기, Lock Delay, Single/Double/Triple/Tetris + Back-to-Back + 콤보 + Soft/Hard Drop 점수
- **조작 및 편의성**: PC 키보드(방향키/`WASD`, `Space`, `Z`/`X`, `C`/`Shift`, `P`, `R`) + 모바일 터치 컨트롤 패드 + Web Audio API 자체 합성 레트로 효과음(외부 파일 없음)
- **공유 리더보드**: 서버 리플레이 검증을 통과한 TOP 20 랭킹 표시 및 로컬 최고 기록 저장

## 보안 및 안티치트 구조
1. **서버 권위적 리플레이 검증 (`src/engine.rs`)**:
   - `POST /api/game/start`: OS CSPRNG(`getrandom`)로 256-bit 일회용 `session_token` + 32-bit `seed` 발급.
   - `POST /api/scores`: 일회용 세션을 소비하고, 서버가 동일한 Mulberry32 7-Bag 시드와 제출된 배치 배열을 **직접 재시뮬레이션**(충돌·착지·SRS BFS 도달 가능성·드롭 거리·속도 상한 검증)해 최종 점수를 서버에서 산출.
2. **웹 보안**:
   - Caddy 엄격한 CSP: `default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; object-src 'none'` (인라인 JS/CSS 0%)
   - 리더보드 DOM API(`createElement` + `textContent`) 전용 렌더링으로 XSS 원천 차단, 닉네임 화이트리스트 검증(한글/영문/숫자/`_`/`-`/공백, 2~16자, 제어문자 거부)
   - `Sec-Fetch-Site` + `Origin`/`Referer` + `X-Requested-With`/JSON CSRF 미들웨어, 자동 정리형 `RateLimiter`, 요청 본문 `128KB` 제한, 100% SQL 파라미터 바인딩
3. **컨테이너 하드닝 (`../docker-compose.yml`)**:
   - `linux/arm64` 네이티브, `read_only: true`, `cap_drop: ALL`, `no-new-privileges:true`, non-root `appuser`, `mem_limit: 128m`, `pids_limit: 64`, 호스트 `127.0.0.1:8085` 바인딩(외부는 Caddy 443만 경유)

## 실행 및 배포
```bash
cd /Users/killsonic/docker
docker compose up -d --build tetris-web
```
- 로컬 테스트: `http://127.0.0.1:8085/`
- 외부 HTTPS: `https://tetris.yhlee.cloud/` (도메인 DNS에 `tetris` A 레코드 → 공인 IP 추가 시 Caddy가 Let's Encrypt 인증서 자동 발급)

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 스택 통합 메모는 `../webmail/README.md`를 함께 참고한다. 민감 정보(비밀번호, API 키, 토큰)는 이 문서에 기록하지 않는다.

### [2026-12-06 #2] 게임 시작 전 플레이어 이름 필수 입력 및 서버 세션 바인딩
- **변경 파일**: `src/{security.rs,handlers.rs}`, `static/{index.html,styles.css,game.js}`
- **내용**:
  - `POST /api/game/start`에서 `nickname`(2~16자 화이트리스트 검증)을 필수로 받아 `GameSession`에 고정 바인딩하도록 변경(`POST /api/scores`는 종료 시 닉네임 변조를 무시하고 세션 바인딩 이름을 사용).
  - 시작 화면에 플레이어 이름 입력창(`#player-name-input`, `localStorage` 자동 복원·수정 가능)과 상단 현재 플레이어 표시(`#player-badge`)를 추가하고, 게임 오버 시 서버 리플레이 검증·랭킹 등록이 자동으로 실행되도록 개선(Strict CSP 준수, 인라인 JS/CSS 0%).
- **검증**: Rust 단위 테스트 통과 및 재배포 후 `https://tetris.yhlee.cloud/api/game/start` 빈 값·XSS(`400`) 차단, 한글 닉네임(`200`) 세션 바인딩, 라이브 HTML 반영 확인.

### [2026-12-06 #1] 보안 중심 웹 테트리스 (`tetris-web`) 최초 구축 및 배포
- **생성 파일**: `Cargo.toml`, `Dockerfile`, `src/{main,security,engine,db,handlers}.rs`, `static/{index.html,styles.css,game.js}`, `README.md`
- **연동 수정**: `../docker-compose.yml` (`tetris-web` 서비스 추가), `../webmail/caddy/Caddyfile` (`tetris.yhlee.cloud` 블록 추가)
- **핵심 주의사항**:
  - `src/engine.rs`와 `static/game.js`의 `Mulberry32`, `SevenBag`, `SHAPES`, `KICKS_I`/`KICKS_JLSTZ`, 점수 공식은 1:1 동일하게 유지해야 서버 리플레이 검증이 일치한다.
  - 외부 `https://tetris.yhlee.cloud/` 접속을 위해서는 도메인 DNS에 `tetris` A 레코드(`220.121.214.76`) 등록이 필요하다(등록 후 Caddy가 자동 TLS 발급).
- **검증**: Rust 단위 테스트 6/6 통과, `tetris-web:arm64` 하드닝(`ro=true`, `capDrop=[ALL]`, `no-new-privileges`, `128m`, `pids=64`, `appuser`) 확인, CSRF(`403`)·XSS 닉네임(`400`)·위조 배치(`422`)·세션 재사용(`401`) 차단 확인.
