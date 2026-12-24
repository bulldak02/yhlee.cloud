# 한글 오목 · 장기 · 체스 통합 보드게임 (`omok-web` · `omok.yhlee.cloud`)

`auth.yhlee.cloud` 중앙 메일 SSO와 연동된 **Rust (Axum + WebSocket + SQLite)** 기반 실시간 보드게임 웹 서비스입니다 (`/` 오목 · `/janggi` 한글 장기 · `/chess` 정통 체스).

## 주요 기능
- **메일 계정 통합 SSO (Default-Deny)**: `https://auth.yhlee.cloud/`에서 한 번 로그인하면 비밀번호 재입력 없이 자동 로그인(`__Host-omok_session`, 256-bit CSPRNG, `state` Login CSRF 방어, 내부 `mailnet` 백채널 코드 교환).
- **15×15 오목 규칙 엔진**: 서버 권한 착수·승리 검증, **렌주룰**(흑 3·3 / 4·4 / 장목 금수 판정 및 보드 위 `✕` 표시) 및 **자유룰** 지원.
- **초 · 중 · 고급 3단계 Rust 네이티브 AI**:
  - 초급: 1수 패턴 휴리스틱 + 확률적 선택
  - 중급: 깊이 3 Alpha-Beta 탐색
  - 고급: VCF(연속 4목 필승 수읽기) + Iterative Deepening Alpha-Beta(깊이 4~6) + Zobrist Hashing 치환표
- **실시간 1:1 멀티 대전 (WebSocket)**: 공개방 로비, 6자리 초대 코드/원클릭 초대 링크(`/?room=XXXXXX`), 턴 타이머(30초/60초/무제한), 관전 모드, 재대국(흑/백 자동 교대), 고정 빠른 인사 버튼, 전적·랭킹 보드.
- **실시간 접속자 목록 & 채팅 (WebSocket)**: 현재 접속 중인 사용자 아이디(`username`)·닉네임·활동 상태(`로비` / `오목·장기·체스 AI` / `공개방 코드` 원클릭 입장·관전 / `비공개방` 코드 미노출) 실시간 표시, 멀티 탭 연결 카운트 관리, 전체 채팅(`/ws/lobby`) 및 대국실 전용 채팅(`/ws/room/:code`, `/ws/board/:game/room/:code`) 지원.
- **한글 장기 (`/janggi`)**: 9×10 정통 대한장기 규칙(4대 포진 `마상마상`/`상마상마`/`마상상마`/`상마마상`, 궁성 대각선, 포 다리·포끼리 불가·궁성 대각선 포, 마·상 멱 판정, 상대 궁성 졸/병 대각선 전진, 장군·외통수·빅장·한수 쉼, 초 72점 vs 한 73.5점 덤 1.5), 초/중/고 3단계 Rust AI, 실시간 1:1 멀티 대전·관전·랭킹, 팔각형 장기알 Canvas UI.
- **정통 체스 (`/chess`)**: 8×8 FIDE 정통 규칙(캐슬링·앙파상·폰 승진 모달·체크·체크메이트·스테일메이트·기물 부족·50수 무승부), 초/중/고 3단계 Rust AI(Alpha-Beta + MVV-LVA + PST + Quiescence), 실시간 1:1 멀티 대전·관전·랭킹, Canvas UI.

## 실행 및 배포
```bash
cd /Users/killsonic/docker
docker compose up -d --build auth-sso omok-web
```

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 스택 통합 메모는 `../webmail/README.md`를 함께 참고한다. 비밀번호·시크릿·토큰 등 민감 정보는 절대 기록하지 않는다.

### [2026-12-25 #4] 오목·장기·체스 로그인 화면 실사용 보드 미리보기 및 4단계 사용 가이드 추가 (`?v=20261225a`)
- **생성/변경 파일**: `static/previews/{omok,janggi,chess}.png`(신규), `src/{handlers.rs,main.rs}`, `static/{index.html,janggi.html,chess.html,styles.css}`, `README.md`
- **내용**:
  - `GET /previews/:name` 엔드포인트(`include_bytes!`, `image/png`, `Cache-Control: public, max-age=3600`)로 오목(15×15·렌주 금수·접속자 채팅), 장기(9×10·초한 팔각 기물·합법 착수), 체스(8×8·FIDE 규칙) 실제 화면 미리보기 서빙.
  - 3종 게임의 `#auth-screen`을 2컬럼 레이아웃(실제 대국 미리보기 + 오목/장기/체스 전환 탭 + 종목별 4단계 사용법 + 스티키 SSO 로그인 카드)으로 개편하고 모바일(`<=940px`)에서는 로그인 카드가 최상단에 오도록 반응형 구성. (Caddy 엄격 CSP `style-src 'self'; script-src 'self'` 준수, 저작권 대상 오락실 문구 미노출)
- **검증**: `cargo test --release`·`omok-web:arm64` 배포, `https://omok.yhlee.cloud/`·`/janggi`·`/chess`(`200`) 및 `/previews/{omok,janggi,chess}.png`(`200 image/png`), 미존재 경로 `404` 확인.

### [2026-12-21 #3] 한글 장기 (`/janggi`) · 정통 체스 (`/chess`) 통합 구축 및 전 서비스 바로가기 연동
- **생성/변경 파일**: `src/{chess.rs,janggi.rs,board_room.rs,board_handlers.rs}`(신규), `src/{db.rs,lobby.rs,handlers.rs,main.rs}`, `static/{janggi.html,chess.html,board.css,board.js}`(신규), `static/{index.html,omok.js}`, `../docker_http/htdocs/index.html`, `../webmail/app/templates/base.html`, `../auth-sso/static/index.html`, `README.md`
- **내용**:
  - 기존 `omok.yhlee.cloud` 컨테이너(`omok-web`)에 `/janggi`·`/chess`를 통합해 DNS 추가나 추가 컨테이너 없이 즉시 HTTPS + 공유 SSO 세션(`__Host-omok_session`)·통합 접속자/채팅 라운지(`/ws/lobby`, 게임별 상태 및 원클릭 크로스게임 방 입장 지원)를 제공.
  - `src/chess.rs`(캐슬링·앙파상·승진·체크메이트·스테일메이트·기물부족·50수 + 3단계 Rust AI + 단위 테스트 4종) 및 `src/janggi.rs`(4대 포진·궁성 대각선·포 다리/포끼리 불가·마/상 멱·상대 궁성 졸/병 대각선·장군/외통수/빅장/한수 쉼·덤 1.5 점수 + 3단계 Rust AI + 단위 테스트 5종) 구현.
  - `game_stats` SQLite 테이블 추가(장기/체스 개별 전적·랭킹), `/api/auth/sso/start?game=janggi|chess` 복귀 경로 지원, 서버 권한 합법 수 하이라이트 기반 Retina Canvas UI(`board.js`, 엄격 CSP · `innerHTML` 0건), 홈/웹메일/SSO/오목 상단 바에 `장기`·`체스` 링크 추가.
- **검증**: `node --check` 및 정적 CSP/XSS 점검 통과, `cargo test --release`(장기·체스·오목·로비 단위 테스트 전체) 통과, `omok-web`(`MEM 1.9MiB/192MiB`)·`webmail`·`auth-sso` 배포, 외부 HTTPS(`/`·`/janggi`·`/chess`·`/board.css`·`/board.js`·`yhlee.cloud`·`auth.yhlee.cloud`·`mail.yhlee.cloud` 모두 `200 OK`), 미인증 `/api/board/*` `401`·CSRF `403`·WS CSWSH `403`/`401`·SSO `?game=janggi` `303` 확인, `docker builder prune -af` 정리.

### [2026-12-17 #2] 실시간 접속 중인 아이디 목록 & 전체/대국실 실시간 채팅 추가
- **생성/변경 파일**: `src/lobby.rs`(신규), `src/{main.rs,handlers.rs,room.rs}`, `static/{index.html,styles.css,omok.js}`, `README.md`
- **내용**:
  - `LobbyHub`(`/ws/lobby`, `GET /api/lobby`)를 추가해 멀티 탭 안전 접속자 관리(`conn_id` 참조 카운트) 및 실시간 상태 브로드캐스트(`lobby`/`ai`/`room`)를 구현. 비공개 대국실 입장 시에는 초대 코드(`room_code`)를 브로드캐스트에서 제외(`🔒 비공개방` 표기)하여 코드 유출을 차단.
  - 전체 채팅(`/ws/lobby`)과 대국실 전용 채팅(`/ws/room/:code` `chat` 메시지)을 각각 최근 60건 인메모리 링버퍼·최대 200자·제어문자 제거·분당 20회 레이트리밋·CSWSH `verify_same_origin` + Default-Deny `require_user`로 구현.
  - UI 상단바 `🟢 N명 접속` 배지와 우측 사이드바 `접속 중인 아이디` 목록 + `전체`/`대국실` 전환 채팅창을 추가(`?v=20261217`, `textContent` 전용 렌더링, 한글 IME 조합 중 Enter 중복 전송 방지, 자동 재연결).
- **검증**: `node --check`·정적 CSP/XSS 점검 통과, `cargo test --release`(신규 `lobby::tests` 3건 포함) 통과, `omok-web:arm64` 배포(`RAM 3.2MiB/192MiB`), `GET /api/health` `200`, 미인증 `/api/lobby` `401`, `Origin` 누락 `/ws/lobby` `403`, 세션 누락 `/ws/lobby` `401`, `https://omok.yhlee.cloud/` `200` 확인, `docker builder prune -af`(`1.55 GB` 회수, 내장 SSD 여유 `24 GiB`).

### [2026-12-07 #1] 메일 통합 SSO 기반 실시간 한글 오목 (`omok-web`, `omok.yhlee.cloud`) 최초 구축
- **생성 파일**: `Cargo.toml`, `Dockerfile`, `.gitignore`, `src/{main,rules,ai,room,db,security,handlers}.rs`, `static/{index.html,styles.css,omok.js}`, `README.md`
- **연동 수정**: `../docker-compose.yml` (`auth-sso`, `omok-web` 11·12번째 ARM64 컨테이너), `../webmail/caddy/Caddyfile` (`auth.yhlee.cloud`, `omok.yhlee.cloud`), `../docker_http/htdocs/{index.html,style.css}`
- **검증**: Rust 단위 테스트 7/7 통과, E2E 테스트(SSO 백채널 교환·`AppendHeaders` 쿠키·코드 재사용 `401`·초/중/고 AI·힌트/무르기·2클라이언트 WebSocket 5목 승리·재대국 흑백 교대) 전부 통과, `https://omok.yhlee.cloud/` 및 `https://auth.yhlee.cloud/` Let's Encrypt 정식 인증서 `200 OK`·엄격 CSP 확인.
