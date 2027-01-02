# 한글 오락실 웹 런처 (`arcade.yhlee.cloud`)

개인 로그인 전용 프라이빗 한글 오락실 웹 런처입니다. **Rust (Axum + SQLite)** 백엔드와 **자체 호스팅 `EmulatorJS v4.2.3` (WebAssembly)** 코어를 결합해 외부 CDN 의존성 없이 안전하게 구동됩니다.

## 주요 기능
- **개인 전용 로그인 보안 (Default-Deny)**:
  - 최초 가입자 1명이 자동으로 `admin`이 되며, 이후 가입 계정은 `pending` 상태로 관리자 웹 승인 후 이용 가능.
  - 게임 목록, ROM 스트리밍(`/api/roms/:id`), BIOS(`/api/bios/:name`), 스크린샷(`/api/media/:id/:kind`), 플레이어(`/player`), EmulatorJS 코어(`/emulatorjs/*`) 모두 로그인 세션이 없으면 `401` 차단.
  - `Argon2` 비밀번호 해싱(10자 이상 영문+숫자 정책, OS CSPRNG 솔트), `256-bit` OS CSPRNG 세션(`__Host-arcade_session`, `HttpOnly; Secure; SameSite=Strict`), `Sec-Fetch-Site`/`Origin`/`X-Requested-With` CSRF 미들웨어, 계정+IP 분리 Rate-Limit.
  - ROM·미디어·코어 파일은 DB ID 화이트리스트 및 `canonicalize()` 루트 경계 검증으로 Path Traversal 원천 차단.
- **불필요 파일 자동 필터링 및 한글 오락실 런처**:
  - 주요 아케이드 명작 120종+ 내장 한글 사전(제목·장르·제작사·연도·코어 자동 매핑) 및 **한글 초성 검색**(`ㅁㅌㅅㄹㄱ`, `ㅋㅇㅍ`, `ㅂㄱㅂㄱ`).
  - **자동 숨김**: BIOS(`neogeo.zip`, `pgm.zip` 등 — 목록에서 숨기고 게임 실행 시 `EJS_biosUrl`로 자동 연동), 클론 롬(원본 존재 시 자동 숨김), 마작·슬롯·포커·퀴즈 롬 자동 숨김 + 관리자 수동 숨김/한글명 편집 지원.
  - **내장 WASM 코어 6종**: `fbneo`, `mame2003_plus`, `snes9x`, `fceumm`, `mgba`, `genesis_plus_gx`.
  - **내 기기 롬 실행**: 서버 업로드 없이 본인 브라우저 메모리에서만 로컬 ROM 즉시 테스트 가능.

## ROM / 스크린샷 넣는 방법
```text
<project-root>/arcade-web/
├── roms/
│   ├── arcade/    # FBNeo 아케이드 .zip + neogeo.zip / pgm.zip 등 BIOS
│   ├── mame/      # MAME 2003+ .zip
│   ├── snes/      # .sfc / .smc
│   ├── nes/       # .nes
│   ├── gba/       # .gba
│   └── md/        # .md / .gen
└── media/
    ├── snaps/     # <롬파일명>.png 또는 .jpg (게임 카드 썸네일)
    └── titles/    # <롬파일명>.png
```
ROM 파일을 위 폴더에 복사한 뒤 웹 런처 상단의 **🔄 롬 재스캔** 버튼을 누르면 컨테이너 재시작 없이 즉시 반영됩니다.

## 실행 및 배포
```bash
cd <project-root>
docker compose up -d --build arcade-web
```
- 맥 로컬 접속: `http://127.0.0.1:8086/`
- 외부 HTTPS 접속: `https://arcade.yhlee.cloud/` (도메인 DNS에 `arcade` A 레코드 → 공인 IP 추가 시 Caddy가 Let's Encrypt 인증서 자동 발급)

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 스택 통합 메모는 `../webmail/README.md`를 함께 참고한다. 민감 정보(비밀번호, API 키, 토큰)는 이 문서에 기록하지 않는다.

### [2027-01-02 #23] 초시공영웅전설 2 & 외전 북방밀사(2-CD) 패키징·등록 및 EmulatorJS 멀티디스크 부팅 버그 수정 (`player.js?v=9`)
- **변경 파일**: `Dockerfile`, `src/{catalog.rs,handlers.rs}`, `static/{player.html,player.js}`, `README.md`
- **내용**:
  - 외장 M.2 SSD의 `dos/super2_dos/`·`dos/super2sp_dos/` 원본 폴더를 스캔 오염 방지용으로 `raw_backup/{super2_dos,super2sp_dos}`로 이동 보관하고, `DOSBox-Pure`용 클린 ZIP 2종을 생성:
    - `dos/super2_dos.zip` (`301.98 MB`, 118개 파일): `CD/SUPER2.cue` 대소문자 보정(`Track01.bin` + `Track02..15.ogg`, O(1) 시크를 위해 CD 이미지·OGG `ZIP_STORED`), SciTech 모드 분석 프롬프트 생략용 `/l` 플래그(`0_PLAY.BAT`·`PLAY.BAT` → `SUPER2.EXE /l`, 시작 메뉴 최상단 고정).
    - `dos/super2sp_dos.zip` (`455.02 MB`, 95개 파일, 2-CD): `CD/SUPERSP_1.cue`·`SUPERSP_2.cue` 대소문자 보정(`SUPERSP_1/2.bin` + OGG 33트랙 `ZIP_STORED`, `game.conf` 제외), `0_PLAY.BAT`·`PLAY.BAT` → `SUPERSP.EXE /l`.
  - **EmulatorJS v4.2.3 멀티디스크 크래시 패치 (`Dockerfile`, `handlers.rs`, `player.js`, `player.html`)**: 2-CD 게임(`getDiskCount() > 1`) 실행 시 `setupDisksMenu()`가 `setupSettingsMenu()`보다 먼저 호출되어 `this.allSettings`가 `undefined`인 상태에서 `menuOptionChanged("disk", ...)`가 `TypeError`로 `Failed to start game`을 일으키던 업스트림 버그를 수정(`setupSettingsMenu()` 선행 호출 + `this.allSettings` 가드). `EJS_paths`·`loader.js?v=20270102`·`player.js?v=9` 캐시 무효화 및 `serve_emulatorjs` `.js/.css` `private, no-cache` 적용.
  - `catalog.rs`에 `super2_dos`(`초시공영웅전설 2: 복수마신 (PC DOS 중문판)`, `RPG`, `UserJoy`, `1997`)·`super2sp_dos`(`초시공영웅전설 2 외전: 북방밀사 (PC DOS 중문판)`, `RPG`, `UserJoy`, `1998`) 메타데이터 및 단위 테스트 추가, `media/snaps/{super2_dos,super2sp_dos}.png` 크롭 타이틀 썸네일 저장.
- **검증**: `zipfile.testzip()`, `node --check`, `cargo test --release` 및 `arcade-web:arm64` 배포(`924 visible, 194 auto-hidden, 56 BIOS`, `health=200`, 비로그인 `401`, 패치 2건 컨테이너 내 `grep` 확인), 실제 `dosbox_pure` WASM(Chrome 헤드리스)으로 두 게임 모두 `C:\0_PLAY.BAT` 실행 → SciTech 프롬프트 없이 SVGA 타이틀·메뉴 진입(`super2_dos` `disks=1`, `super2sp_dos` `disks=2` 디스크 스위처 인식) 실구동 확인, `docker builder prune -af`(`13.21 GB` 회수).

### [2027-01-02 #22] 영웅전설 2 (PC DOS 한글판) 패키징·등록 및 실구동 검증 (`dos/loh2_kr.zip`)
- **변경 파일**: `src/catalog.rs`, `README.md`
- **내용**:
  - 외장 M.2 SSD의 `dos/loh2_kr/` 원본 폴더(`ED2/` + `CD/ED2.bin`·`ED2.cue` + `.jsdos/`)를 스캔 오염 방지용으로 `raw_backup/loh2_kr`로 안전 보관하고, `DOSBox-Pure`용 클린 아카이브 `dos/loh2_kr.zip`(1,044개 파일, `245.96 MB`, `CD/ED2.bin`은 O(1) 랜덤 시크를 위해 `ZIP_STORED` 저장·나머지 Deflate·`PLAY.BAT` 포함·AppleDouble `._*` 제거)을 생성.
  - `catalog.rs`에 `loh2_kr` → `영웅전설 2 (PC DOS 한글판)`(`RPG`, `Falcom / 만트라`, `1995`, `dos`) 메타데이터 및 단위 테스트 추가, `media/snaps/loh2_kr.png` 인게임 썸네일 저장.
- **검증**: `unzip -tq loh2_kr.zip`, `cargo test --release` 및 `arcade-web:arm64` 배포(`922 visible, 194 auto-hidden, 56 BIOS`, `health=200`, 비로그인 `401`), 실제 `dosbox_pure` WASM(Chrome 헤드리스)으로 `ED2.cue` `D:` 자동 마운트 → `C:\ED2\ED2.COM` 실행 → 타이틀(`서장 평화로운 날 / 처음부터 시작하기`) → 본편 인게임(엘아스타 침실·알현실) 진입 100% 실구동 확인.

### [2026-12-30 #21] PC DOS (`DOSBox-Pure`) 모바일 전용 실 키보드 터치 컨트롤러 탑재 (`player.js?v=8` · `app.js?v=12` · `styles.css?v=20261230a`)
- **변경 파일**: `static/{player.html,player.js,styles.css,index.html,app.js}`, `README.md`
- **원인 및 수정**:
  - 모바일에서 `DOSBox-Pure` 실행 시 EmulatorJS 기본 가상 게임패드(RetroPad)가 DOS 게임포트 조이스틱 신호만 전송해, PC 키보드(`↑↓←→`·`Enter`·`Space`·`ESC`)만 입력받는 《영웅전설 4》 등 DOS 게임 메뉴·본편에서 조작이 먹히지 않던 문제를 해결.
  - PC DOS 모드(`core === "dos"`)에서 기본 RetroPad 가상 패드(`virtual-gamepad: "disabled"` + `arcade_dos_mobile_v1` 1회 마이그레이션)를 숨기고, Emscripten `JSEvents` 대상 요소(`#emu-root`)로 실제 PC 키보드 이벤트(`ArrowUp/Down/Left/Right`, `Enter`, `Space`, `Escape`, 확장키 `1~4`/`Y`/`N`/`Tab`/`Backspace`/`F2`/`F4` + `우클릭` + `⏩ 1x/3x/6x` 배속)를 최소 75ms 홀드 보장으로 직결 전송하는 **전용 DOS 터치 컨트롤러(`#dos-touch-pad`)**를 추가.
  - `#dos-touch-pad`를 `#emu-root` 내부(`z-index: 50`)에 마운트해 EmulatorJS 자체 전체화면에서도 유지되면서 ☰ 메뉴(`z-index: 9999`)와는 겹치지 않도록 처리하고, 상단 플레이어 바에 **`⌨️ DOS 패드`** 토글 버튼을 추가.
- **검증**: `node --check`, 모바일 뷰포트(`390x844`, 터치 에뮬레이션) 실 `dosbox_pure` WASM + `loh4_kr.zip` 헤드리스 검증(`PLAY.BAT` 선택 → 《영웅전설 4》 타이틀 메뉴 이동·선택·본편 이동 확인), `cargo test --release` 및 `arcade-web:arm64` 배포·HTTPS 검증 완료.

### [2026-12-25 #20] 오락실 가입 신청 시 이름·전화번호·개인정보 수집 이용 동의 필수 수집 (`?v=20261225b` · `app.js?v=11`)
- **변경 파일**: `src/{db.rs,handlers.rs,mail.rs}`, `static/{index.html,styles.css,app.js}`, `README.md`
- **내용**:
  - 기존 프라이빗 로그인 화면 형태는 유지하면서 오락실 가입 폼(`#register-form`)과 `POST /api/auth/register`(`RegisterPayload`)에 이름(2~30자)·전화번호(9~11자리 검증·하이픈 표준화)·개인정보 수집·이용 동의서 및 필수 체크박스를 추가.
  - `arcade.db` `users` 테이블에 `full_name`, `phone`, `privacy_agreed_at` 컬럼을 자동 추가하고, 가입 신청 알림 메일(`mail.rs`)과 관리자 계정 관리 모달(`#users-modal`)에 이름·전화번호를 표시. (엄격 CSP `style-src 'self'; script-src 'self'` 유지)
- **검증**: `node --check`, `cargo test --release`·`arcade-web:arm64` 배포, `PRAGMA table_info(users)` 확인, 이름 누락/잘못된 전화번호/동의 미체크 `400` 차단 확인.

### [2026-12-22 #19] `mailnet` 네트워크 연결 및 OpenDKIM `trusted.hosts` 복구 (가입 신청 알림 메일 미발송 해결)
- **변경 파일**: `../docker-compose.yml`, `../webmail/sendmail/trusted.hosts`
- **원인 및 수정**: `webnet`/`ssonet` 분리 이후 `arcade-web`에 `mailnet`이 빠져 `POST /api/auth/register` 시 `SMTP 연결 실패 (sendmail:25): failed to lookup address information: Name or service not known` 오류가 발생하던 문제를 해결. `arcade-web`에 `mailnet`을 재연결하고 `trusted.hosts`에 `arcade-web.mailnet`을 추가(외부 `RELAY` 미부여 유지).
- **검증**: `arcade-web`·`sendmail` 반영 후 `arcade-web` 네임스페이스에서 `sendmail`·`auth-sso` 해석, `GreetPause` 우회(`47.3 ms`), 외부 릴레이 `550` 차단, 누락된 `tts` 가입 알림 재발송(`2226.1 ms`, `DKIM-Signature` 서명, `rspamd -0.10/15.00`, `INBOX` 수신), `health=200`·비로그인 `401` 확인.

### [2026-12-21 #18] 전체화면 `ESC` 게임 메뉴 전달(`Keyboard Lock` + `F9`/`Alt+Enter`) 및 DOS 포인터 잠금·우클릭 팝업 해제
- **변경 파일**: `static/{index.html,app.js,player.html,player.js}`
- **내용**:
  - PC DOS 모드(`core === "dos"`)에서 `EJS_defaultOptions = { dosbox_pure_mouse_input: "direct", lockMouse: "disabled" }`, `EJS_Buttons = { rightClick: false }` 및 기존 `localStorage` 1회 마이그레이션(`arcade_dos_esc_v1`)을 적용해 클릭 시 브라우저 포인터 잠금과 EmulatorJS 우클릭 팝업이 `ESC`·게임 조작을 방해하지 않도록 개선.
  - 전체화면 전환을 **`F9` / `Alt+Enter`** 단축키(iframe·부모 창 양방향 `ARCADE_TOGGLE_FULLSCREEN` 연동)로 분리하고, 전체화면 진입 시 `navigator.keyboard.lock(["Escape"])`를 자동 호출해 Chrome/Edge 전체화면에서도 `ESC` 1회 입력이 게임 메뉴로 바로 전달되도록 개선(`app.js?v=10`, `player.js?v=7`).
- **검증**: `node --check`, `cargo test --release` 통과, 실제 `dosbox_pure` WASM 헤드리스 검증(`lockMouse=disabled` 상태에서 `ESC` 1회 즉시 메뉴 열림 확인), `arcade-web:arm64` 배포(`921 visible`, `https://arcade.yhlee.cloud/` `200`, `app.js?v=10`, `전체화면 (F9)`, `health=200`, 비로그인 `401`), `docker builder prune -af` 정리 확인.

### [2026-12-21 #17] 오락실 플레이어 `⏩ 배속 (1x/3x/6x · F8)` 빨리감기 버튼 추가 및 DOS 캔버스 포커스 개선
- **변경 파일**: `static/{index.html,app.js,player.html,player.js}`
- **내용**:
  - 오프닝·이벤트 스킵 키가 없는 DOS 고전 RPG(《영웅전설 4》 등) 및 전체 레트로 게임 편의성을 위해 플레이어 상단 바에 **`⏩ 1x/3x/6x` 배속 토글 버튼**(`#btn-fast-forward`)과 플레이어 내부 전역 **`F8`** 단축키를 추가(same-origin `postMessage` `ARCADE_SET_SPEED`/`ARCADE_SPEED_STATE`로 `EmulatorJS` `ff-ratio`/`fastForward` 연동).
  - PC DOS 모드(`core === "dos"`)에서 `pointerdown`이 `<canvas>` 포커스·포인터락을 뺏지 않도록 예외 처리하고 `focusGameRoot()`가 DOS 모드에서 `<canvas>`에 우선 포커스하도록 보강(`app.js?v=9`, `player.js?v=6`).
- **검증**: `node --check`, `cargo test --release` 통과, `arcade-web:arm64` 배포(`921 visible`), `https://arcade.yhlee.cloud/` `200` (`btn-fast-forward`, `app.js?v=9`), `/api/health` `200`, 비로그인 `/api/games` `401` 유지, `docker builder prune -af` 정리 확인.

### [2026-12-21 #16] 영웅전설 4: 주홍물방울 (PC DOS 한글판) 패키징·등록 및 대용량 ROM 청크 스트리밍 업그레이드
- **변경 파일**: `Cargo.toml`, `src/{catalog.rs,handlers.rs}`, `static/{app.js,index.html}`, `../webmail/caddy/Caddyfile`
- **내용**:
  - **IBM PC MS-DOS 한글판 확인 및 클린 패키징 (`dos/loh4_kr.zip`, `420 MB`)**: 외장 M.2 SSD에 복사된 `loh4_kr/`(만트라 IBM PC MS-DOS판 `ED4` + Windows 전용 `ed4_expansion` + 불필요한 `np2kai_bios.zip` + 중복 `EFFECT/EFFECT.zip` 393MB) 원본 폴더를 스캔 오염 방지용으로 `mame/roms/` 밖(`<external-ssd>/mac/mame-server/raw_backup/loh4_kr`)으로 안전 보관하고, 순수 DOS 실행용 `mame/roms/dos/loh4_kr.zip`(257개 파일, AppleDouble `._*`·중첩 ZIP 제거)을 생성.
  - **BGM 경로(`GAME.INI`)·`DRIVER.EXE` MSCDEX 보정·`SBPRO.COM` 교체 & 무압축 `.RAW` 저장**:
    - `DRIVER.EXE`가 `INT 2Fh/AX=1500h`(MSCDEX CD-ROM) 0대 반환 시 `"Music System Installation Failed"`로 종료하던 체크(`Seg2:0x282`, 파일 오프셋 `0x7682`)를 드라이브 `'C'`부터 탐색하도록 패치(`b8 63 00` + `NOP`×11)하고, `ED4/GAME.INI` 끝 드라이브 문자를 `'D'→'C'`로 보정(`0x0220 / IRQ 7 / DMA 1`).
    - DOSBox-Pure WASM 실구동에서 `SB16.COM`(16-bit HDMA)이 첫 BGM 재생 시 타이틀 페이드인 직후 정지하는 현상을 확인해, 만트라 `SETUP.EXE` 방식과 동일하게 **`SOUNDRV.COM`을 내장 `SBPRO.COM`(Sound Blaster Pro 8-bit DMA 1)으로 교체**해 BGM·효과음·화면 진입을 모두 안정화.
    - 54개 `.RAW` PCM 트랙(크기 테이블 54/54 바이트 일치 검증)을 `-n .RAW:.raw` 무압축 저장해 DOSBox-Pure WASM 재생 시 압축 해제 지연 제거. ZIP 루트에 `PLAY.BAT`(`CD \ED4` → `CALL SOUND.BAT`) 배치 및 `GAME.BAT`/`SOUND.BAT`/`NOSOUND.BAT` 정리.
  - **대용량 ROM/BIOS 청크 스트리밍 & Caddy `Content-Length` 보존**: `handlers.rs`의 `stream_rom_by_id`·`stream_bios`를 `tokio::fs::read` 전체 적재 방식에서 `tokio::fs::File` + `tokio_util::io::ReaderStream`(64KB 청크) + `Body::from_stream` + 명시적 `Content-Length` 헤더로 전환해 420MB ROM 전송 중에도 `512m` 컨테이너 메모리 폭증 방지(`HEAD` 요청 0바이트 읽기). `Caddyfile`의 `arcade.yhlee.cloud` 블록에서 `/api/roms/*`·`/api/bios/*`를 `encode` 대상에서 제외해 `Content-Length` 유지 → EmulatorJS 다운로드 진행률(%) 및 브라우저 IndexedDB 재실행 즉시 캐싱 정상화.
  - **한글 메타데이터 추가**: `catalog.rs`에 `loh4_kr` → `영웅전설 4: 주홍물방울 (PC DOS 한글판)`(`RPG`, `Falcom / 만트라`, `1996`, `dos`) 등록 및 DOS 조작 안내 문구 갱신(`app.js?v=8`).
- **검증**: `unzip -tq loh4_kr.zip`(`440,750,905 bytes`), `node --check`, `caddy validate/reload`, `cargo test --release` 통과, **실제 `dosbox_pure-thread-wasm.data` WASM 코어(Chrome 헤드리스)로 `PLAY.BAT` 실행 → 타이틀 메뉴(`로드하여 계속한다 / 처음부터 시작한다`) → 본편 인게임 화면(`어빈 / 마일 / 뮤즈 / 마티`) 진입 100% 실구동 확인**, `arcade-web:arm64` 배포(`921 visible, 194 auto-hidden, 56 BIOS`, `health=200`, 비로그인 `401`, 메모리 `6.85 MiB / 512 MiB`), `docker builder prune -af`(`1.93 GB` 정리, 내장 SSD 여유 `39 GiB` / 외장 M.2 여유 `212 GiB`) 확인.

### [2026-12-21 #15] 신규 가입 신청 시 관리자 메일(핸드폰 메일 앱 푸시) 알림 발송 추가
- **변경 파일**: `src/mail.rs`(신규), `src/{main.rs,handlers.rs}`
- **내용**: 오락실 전용 가입 신청(`POST /api/auth/register`)이 승인 대기(`pending`) 상태로 접수되면 내부 `sendmail:25`를 통해 관리자 메일함(`ADMIN_NOTIFY_EMAIL`, 기본 `yhlee@yhlee.cloud`)으로 RFC 2047 UTF-8 한글 제목·KST 시각·신청 아이디·IP·승인 링크가 담긴 알림 메일을 발송(도착 즉시 웹메일 `/api/push/stream` 모바일 푸시 연동).
- **검증**: `cargo test --release`(신규 `mail::tests` Base64/RFC2047/dot-stuff/KST 포맷 테스트 포함) 통과, `arcade-web:arm64` 배포 후 `920 visible, 194 auto-hidden, 56 BIOS` 및 `/api/health` `200` 확인.

### [2026-12-16 #14] 1,000+ 대량 롬셋 대응 — `LIMIT 500` 해제 · QSound BIOS 자동 연동 · 실행 불가 롬 자동 숨김
- **변경 파일**: `src/{catalog.rs,db.rs}`, `static/{app.js,index.html}`
- **내용**:
  - **목록 표시 상한 확장 & 렌더링 최적화 (`db.rs`, `app.js`, `index.html`)**: `list_games` 쿼리 상한을 `LIMIT 500 → LIMIT 5000`으로 확장하고, `renderGames()`를 `DocumentFragment` 일괄 삽입으로 최적화해 900개 이상 게임 카드가 끊김 없이 전체 표시되도록 개선(`?v=7`).
  - **캡콤 CPS1/CPS2 QSound 자동 연결 (`catalog.rs`)**: `inspect_arcade_zip()`이 ZIP 끝부분(최대 64KB, 압축 해제 없음)만 고속 검사해 무결성(`PK\x03\x04` + EOCD `PK\x05\x06`)과 CPS2 `.key`/QSound 시그니처를 판별하고, Sega FD1094를 제외한 CPS2 및 CPS1 QSound 게임 21종(`19xx`, `avsp`, `batcir`, `ddsom`, `ddtod`, `dino`, `gigawing`, `mvsc`, `mmatrix`, `progear`, `punisher` 등)에 `qsound_hle,qsound`를 자동 연동.
  - **실행 불가 롬 자동 숨김 (`catalog.rs`)**: 손상/미완료 ZIP(`kof98umh`), FBNeo 미지원 MAME 전용·3D·CHD 롬(133종), 부모 롬 누락 분할 클론(30종), 필수 BIOS 누락 게임(12종), CPS3 CD-ROM CHD 스텁(`jojo`/`redearth`)을 사유와 함께 자동 숨김(추후 원본/BIOS 추가 시 15초 감시기가 자동 복원).
- **검증**: `node --check`, `cargo test --release` 통과, `arcade-web:arm64` 배포 후 `namcoc71.zip`+`namcoc74.zip`을 합친 `roms/arcade/system22.zip`(FBNeo `c71.bin`/`c74.bin` 100% CRC 일치) 생성 및 `namcoc69`/`namcoc70`/`kof98umh`(221MB) 반영으로 **`920 visible, 194 auto-hidden, 56 BIOS` (누락 BIOS 0건)**, QSound 21종 연동·`health=200`·비로그인 `/api/games` `401` 확인, `docker builder prune -af`(`1.90 GB` 회수, 맥 내장 SSD 여유 `24 GiB`).

### [2026-12-14 #13] `arcade.yhlee.cloud` 가입·로그인·중앙 SSO 얽힘 전면 정리 (SSO 자동 연동 · `SameSite=Lax` · UI 분리 · 대기자 알림 배지)
- **변경 파일**: `src/{db.rs,security.rs,handlers.rs}`, `static/{index.html,styles.css,app.js}`, `../auth-sso/static/index.html`
- **원인 및 수정**:
  - **승인된 메일 SSO 계정 튕김 해소 (`db.rs`, `handlers.rs`)**: `mail.yhlee.cloud/admin`에서 이미 관리자가 승인한 `yhlee.cloud` 메일 계정(`dovecot-users`)이 `arcade.yhlee.cloud` SSO 로그인 시 `arcade.db` 미존재로 `unapproved` 차단되던 문제를 `omok-web`과 동일하게 **`upsert_sso_user()` 자동 승인·연동**으로 전환(단, 관리자가 명시적으로 `rejected` 처리한 계정은 계속 차단). SSO 전용 계정은 `password_hash = "!sso-only!"`로 잠가 로컬 비밀번호 로그인 시도 시 상단 SSO 버튼을 안내.
  - **세션 쿠키·입력·만료 처리 개선 (`security.rs`, `handlers.rs`)**: `__Host-arcade_session`을 `SameSite=Strict` → **`SameSite=Lax`**로 통일(`auth-sso`·`delivery-earnings`·`omok-web`과 일치, SSO 리다이렉트·외부 링크 접속 시 세션 풀림 방지, 기존 `csrf_middleware` 유지). 비밀번호 정책을 8~128자(영문+숫자)로 완화하고 `@yhlee.cloud` 접미사 입력 자동 제거 및 SSO 만료 시 원시 JSON 대신 `/?sso_error=expired` 리다이렉트 처리.
  - **UI 혼선 제거 및 관리자 승인 알림 (`index.html`, `styles.css`, `app.js`)**: 상단에 **`🔐 yhlee.cloud 통합 로그인 (SSO)`** 카드를 독립 배치하고 하단에 **`오락실 전용 로그인` / `오락실 가입 신청`**(메일 계정 없는 지인용)을 명확히 분리(`?v=6`, `styles.css?v=20261214`). 관리자 로그인 시 상단 버튼에 **`👥 계정 관리 (대기 N)`** 배지 자동 표시.
- **검증**: `node --check`, `cargo test --release` 통과, `arcade-web:arm64`·`auth-sso:arm64` 배포(`107 visible`), `https://arcade.yhlee.cloud/`·`https://auth.yhlee.cloud/` `200`, SSO 리다이렉트 `303`·만료 콜백 `/?sso_error=expired` `303`·비로그인 `/api/games`/`/player` `401` 유지, 빌드 캐시 `2.30 GB` 정리(맥 내장 SSD 여유 `25 GiB`) 확인.

### [2026-12-14 #12] PC DOS (`DOSBox-Pure`) 자체 호스팅 WASM 코어 탑재 및 대항해시대 2 한글판(`dos/uw2_kr.zip`) 연동
- **변경 파일**: `Dockerfile`, `../webmail/caddy/Caddyfile`, `src/{catalog.rs,db.rs}`, `static/{index.html,player.html,app.js,player.js}`
- **내용**:
  - `Dockerfile`에 `dosbox_pure` 코어(`dosbox_pure-thread-wasm.data`, `dosbox_pure-thread-legacy-wasm.data`, `reports/dosbox_pure.json`)를 자체 추출 내장(외부 CDN 0% 유지)하고, `EmulatorJS v4.2.3`의 `emulator.min.js`에서 `"dos"` 코어도 `.zip`을 강제 압축 해제하지 않고 원본 `.zip` 그대로 DOSBox-Pure 가상 FS에 전달하도록 패치(`["arcade","mame"]` → `["arcade","mame","dos"]`).
  - `../webmail/caddy/Caddyfile`의 `arcade.yhlee.cloud` 블록에 `Cross-Origin-Embedder-Policy: require-corp`를 추가해 `SharedArrayBuffer`/`pthreads`(DOSBox-Pure 필수) 활성화(`COOP: same-origin`, `CORP: same-origin`, 엄격 CSP 유지).
  - `catalog.rs`에 `dos/`(하위 `fbneo_m2/dos/` 포함)·`.dosz` 자동 `dos` 코어 매핑(FBNeo/클론 오판 제외)과 `uw2_kr`(`대항해시대 2 (PC DOS 한글판)`), `unchartd`(`대항해시대 (NES 미국판)`), `newhoriz`(`대항해시대 (SNES 미국판)`) 한글 메타데이터 추가.
  - `player.js`에서 `core === "dos"`일 때만 `EJS_threads = true`를 켜고 아케이드 코인/스타트 키 가로채기(`1`/`5`/`V`)를 비활성화해 DOS 전체 키보드·마우스 직결 입력을 보장. `app.js`·`index.html`에 `PC DOS` 기종 필터/편집 옵션과 DOS 전용 조작 안내 바 추가(`?v=5`).
- **검증**: `node --check`, `caddy validate/reload`, `cargo test --release` 통과, `arcade-web:arm64` 배포(`107 visible, 3 auto-hidden, 47 BIOS`), `dos:uw2_kr`·`nes:unchartd`·`snes:newhoriz` DB 등록 확인, `COOP`/`COEP`/`CORP` 헤더 및 비로그인 `dosbox_pure` 코어 `401` 차단 확인, 빌드 캐시 `1.91 GB` 정리(맥 내장 SSD 여유 `26 GiB`).

### [2026-12-14 #11] FBNeo 9,010종 전체 BIOS/부모롬 자동 해석(`fbneo_index.tsv`) 및 15초 백그라운드 자동 재스캔 탑재
- **생성·변경 파일**: `src/{fbneo_index.tsv,catalog.rs,db.rs,main.rs}`
- **원인 및 수정**:
  - 신규 추가한 `doubledr.zip`(더블 드래곤 네오지오 격투)이 한글 사전에 미등록 상태라 `bios_name`이 비어 `/neogeo.zip`이 주입되지 않고 RetroArch Main Menu로 떨어지던 문제를 근본 해결.
  - 공식 `tools/fbneo_arcade.dat`에서 추출한 `src/fbneo_index.tsv` (`9,010`종, `646 KB`)를 바이너리에 내장해 `resolve_fbneo_bios_chain()`이 `romof` 체인(최대 4단계)을 따라 **모든 FBNeo 게임의 필수 BIOS(`neogeo`, `pgm`, `skns`, `konamigx` 등)와 분할 클론 부모 롬을 자동 연동**하고, 사전에 없는 신규 게임도 공식 게임명·제작사·연도·정확한 클론 숨김(`cloneof`)을 자동 적용. (`doubledr` 한글명 추가, `db.rs` `custom_edited` 상태에서도 누락 BIOS 자동 보완)
  - `main.rs`에 15초 주기 폴더 지문(`compute_roms_fingerprint`) 감시 백그라운드 태스크를 추가해 외장 M.2 SSD `mame/roms/`에 롬을 추가·삭제하면 `🔄 롬 재스캔` 버튼 없이도 15초 내 자동 등록/정리되도록 개선.
- **검증**: `cargo test --release`(`test_fbneo_auto_bios_chain` 포함) 통과, `arcade-web:arm64` 배포(`104 visible, 3 auto-hidden, 47 BIOS`), `fbneo:doubledr` → `bios_name=neogeo` · `더블 드래곤 (네오지오 격투)` · `Technos Japan` · `1995` 확인, 비로그인 `401` 유지, 빌드 캐시 `1.89 GB` 정리(맥 내장 SSD 여유 `25 GiB`).

### [2026-12-14 #10] 외장 M.2 SSD 113종 검증 롬셋 읽기 전용 마운트, 103종 한글 사전 완성 및 다중 BIOS/디바이스/부모롬 자동 주입
- **변경 파일**: `../docker-compose.yml`, `src/{catalog.rs,db.rs}`, `static/{index.html,player.html,app.js,player.js}`
- **내용**:
  - **외장 M.2 SSD 단일 원본 공유 (`:ro`)**: `../docker-compose.yml`에 `"${ARCADE_EXTERNAL_ROMS_DIR}:/app/roms/fbneo_m2:ro"`(외장 M.2 SSD 롬 경로는 루트 `.env`로 분리)를 추가하고 `mem_limit`을 `256m → 512m`으로 상향(80MB+ 대용량 Neo Geo 롬 동시 스트리밍 안정화). 내장 SSD `roms/mame/`·`roms/arcade/`에 중복 보관되던 약 `1.16 GB`의 동일 롬을 정리해 단일 원본으로 통일(`wboy.zip`, `hsf2.zip`, `celeste_classic.gba`, 기존 BIOS 유지).
  - **다중 BIOS·디바이스·부모롬 Emscripten FS 자동 주입**: `catalog.rs` `is_known_bios()`에 `ym2413`, `votrsc01a`, `m68705p5`, `namco62`, `tms320c32`를 추가하고, `bios_name` 쉼표 구분 다중 지정(예: `polepos`=`namco51,namco52,namco53,namco54`, `xevious`=`namco50,namco51,namco54`, `gradius2a`=`vulcan`)을 `app.js`→`player.js`(`Promise.all` 후 `mod.FS.writeFile`)로 병렬 주입. `db.rs` `get_bios_rel_path()`는 BIOS 우선(`ORDER BY is_bios DESC`)으로 분할 클론의 부모 롬(`vulcan.zip`)도 해석 가능하게 확장(기존 경로 경계·알파벳 화이트리스트 유지).
  - **한글 사전 61종 추가 및 코어·자동숨김 보정**: `mk`, `mk2`, `nbajam`을 `fbneo`로 정정하고 `mk3`, `ssf2`, `hsf2`, `svcplus`, `darius/2`, `gradius/2a/3`, `vulcan`, `guwange`, `polepos/2`, `starwars`, `tempest` 등 누락 61종 한글 메타데이터 완비(전체 103종 한글명 100%). WASM 미지원 3D 게임(`mk4`)과 불완전 16자+ HEX 임시 파일 2종 자동 숨김 처리.
- **검증**: `node --check`, `cargo test` 포함 `arcade-web:arm64` 재빌드·배포(`103 visible, 3 auto-hidden, 47 BIOS`), 103종 전체 한글 제목·12종 보조 BIOS/디바이스/부모롬 DB 해석 누락 0건, 비로그인 `/api/games`·`/player`·`/api/bios/neogeo.zip` `401` 차단, 전체 7개 HTTPS 도메인 정상 및 `docker builder prune -af`(`1.14 GB` 회수) 확인.

### [2026-12-09 #9] `auth.yhlee.cloud` 중앙 SSO 연동 (A안 유지 · 승인 계정 전용 Default-Deny)
- **변경 파일**: `Cargo.toml`, `src/{security.rs,handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`, `../docker-compose.yml`
- **내용**:
  - `GET /api/auth/sso/login` 및 `GET /api/auth/sso/callback` 추가: `__Host-arcade_sso_state`(`HttpOnly; Secure; SameSite=Lax; Max-Age=600`) 쿠키로 Login CSRF `state`를 상수시간 검증하고, 내부 `mailnet` 백채널(`http://auth-sso:8088/internal/sso/exchange` + `X-SSO-Secret`)로 1회용 코드를 교환.
  - **Default-Deny 정책 유지**: `arcade.db`의 기존 승인 계정(`approved`)만 로그인을 허용하며 미승인·미등록 메일 계정은 자동 생성하지 않고 `/?sso_error=unapproved`로 차단. 세션 쿠키(`__Host-arcade_session`, `SameSite=Strict`) 유지.
  - 로그인 화면에 `🔐 yhlee.cloud 통합 로그인 (SSO)` 버튼 및 `?sso_error=` 오류 안내 추가.
- **검증**: `arcade-web:arm64` 재빌드·배포, `/api/auth/sso/login` `303` + `__Host-arcade_sso_state` 쿠키 확인, state 누락/위조 `403`·코드 위조 `401`·미인증 `/api/games`·`/player` `401` 차단 확인.

### [2026-12-07 #8] 공식 FBNeo Arcade DAT 기반 롬 자동 검증·파일명 복구 도구 추가 (`tools/verify_roms.py`)
- **생성 파일**: `tools/fbneo_arcade.dat` (Libretro/FBNeo 공식 공개 ClrMame Pro XML DAT, 9,010종), `tools/verify_roms.py`
- **내용**:
  - `roms/arcade/`·`roms/mame/` 내 모든 `.zip` 파일의 내부 CRC32를 공식 FBNeo DAT 및 로컬 BIOS(`neogeo`, `pgm`, `skns`, `konamigx`, `decocass` 등)와 자동 대조해 정상 호환(`[OK FBNeo]`), 이름 오기 복구(`[RENAME->OK]`), 클론/불일치(`[SPLIT CLONE]`/`[PARTIAL/MISMATCH]`)를 즉시 판별하는 스크립트 추가(`python3 tools/verify_roms.py [--fix]`).
  - CRC 대조로 오기되어 있던 `mame/kof97.zip`이 실제 **원더보이(`Wonder Boy (set 1, 315-5177)`)**임을 확인해 `roms/arcade/wboy.zip`으로 복구 및 `arcade-web` 재스캔 완료(`mslug3.zip`, `wboy.zip` 모두 `[OK FBNeo]` 확인).

### [2026-12-07 #7] 아케이드 BIOS(`neogeo.zip` 등) Emscripten FS `Uint8Array` 직접 주입 방식 적용 및 BIOS 인식 목록 확장
- **변경 파일**: `static/player.js`, `src/catalog.rs`
- **원인 및 수정**:
  - `EmulatorJS v4.2.3` 내부 버그 2건(`EJS_biosUrl`에 `File` 전달 시 `t.split is not a function` 예외, `EJS_externalFiles`는 raw `ArrayBuffer`를 `FS.writeFile`에 넘겨 0바이트 파일 생성)을 실구동 테스트에서 확인.
  - 아케이드 코어(`fbneo`, `mame2003_plus`)일 때 `window.EJS_Runtime` 초기화 직후 `mod.FS.writeFile("/" + biosName, new Uint8Array(buf))`로 `/neogeo.zip` 등 BIOS 아카이브를 손실 없이 원본 크기 그대로 가상 FS 루트에 기록하도록 변경.
  - `catalog.rs`의 `is_known_bios()`에 MAME 계열 보조 BIOS 11종(`aleck64`, `alg_bios`, `ar_bios`, `bctvidbs`, `cd32`, `cvs`, `galgbios`, `kviper`, `mac2bios`, `maxaflex`, `psarc95`) 추가.
- **검증**: 로컬 Chrome CDP 실구동 테스트로 `neogeo.zip`(2,288,313B) + `mslug3.zip` FBNeo 오류 0건 정상 부팅(`GAME_STARTED`) 확인, `arcade-web:arm64` 재빌드·기동(`26 visible, 1 BIOS`) 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #6] 아케이드 BIOS `.zip` 무압축 전달(`EJS_dontExtractBIOS` + `File`) 및 `mame/` 폴더 코어 우선순위 수정
- **변경 파일**: `static/player.js`, `src/catalog.rs`
- **원인 및 수정**:
  - **FBNeo / MAME BIOS 전달 버그**: 기존 `EJS_biosUrl = "/api/bios/neogeo.zip"` 방식은 EmulatorJS가 `neogeo.zip`을 풀어버려 FBNeo/MAME가 `/neogeo.zip` 아카이브를 인식하지 못하거나, BIOS가 아직 없을 때 404 `Network Error`를 유발했음. `player.js`에서 BIOS 존재 여부를 먼저 `fetch`로 확인하고 아케이드 코어(`fbneo`, `mame2003_plus`)일 때는 `EJS_dontExtractBIOS = true` + `new File([buf], biosName)`로 `/neogeo.zip`을 무압축 원본 그대로 가상 FS 루트에 기록하도록 수정.
  - **`roms/mame/` 폴더 코어 우선 적용**: `catalog.rs`에서 사용자가 명시적으로 `roms/mame/`에 넣은 롬(`mslug3.zip` 등)은 사전 기본값(`fbneo`)으로 덮어쓰지 않고 `mame2003_plus` 코어를 유지하도록 수정.
- **검증**: `node --check` 통과, `arcade-web:arm64` 재빌드·기동, `mame/mslug3.zip` → `mame2003_plus` 매핑 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #5] EmulatorJS 기본 코인/스타트 키 바인딩 및 iframe 자동 포커스 수정
- **변경 파일**: `static/{player.js,app.js,index.html}`
- **원인 및 수정**:
  - `EmulatorJS v4.2.3` 기본 키맵에서 `INSERT COIN / SELECT`가 `Shift`가 아니라 `v`(keyCode 86)로 묶여 있어 `Shift`로 코인이 안 들어가던 문제와, 모달 오픈 시 포커스가 부모 버튼에 남아 iframe 내부 `#emu-root`로 키 입력이 전달되지 않던 문제를 해결.
  - `player.js`에 `EJS_defaultControls`(`Shift`=코인, `Enter`=시작, `F2/F4/F3`=상태저장/불러오기/슬롯) + 기존 `localStorage`의 `v(86)` 자동 마이그레이션 + 클래식 MAME 단축키(`5`/`V`=코인, `1`=시작) 보조 핸들러 + `#emu-root` 자동 포커스 추가.
  - `app.js`에서 `ARCADE_GAME_STARTED` 수신 시 및 모달 활성 중 키 입력 시 `#player-frame`으로 포커스 자동 전환.
- **검증**: `node --check` 통과, `arcade-web:arm64` 재빌드·기동, 라이브 HTML(`app.js?v=3`, `Shift / 5 / V`)·`app.js`(`ARCADE_GAME_STARTED`) 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #4] RetroArch Main Menu 폴백 방지(미새로고침 탭 자동 파일명 보정), MAME 2003+ 롬 파일명 정합화 및 조작 안내 바 추가
- **변경 파일**: `src/handlers.rs`, `static/{player.js,index.html,styles.css}`, `roms/mame/{circus,robotbwl,targ}.zip`
- **내용**:
  - **미새로고침 구버전 탭 호환**: `stream_rom_by_id` 응답에 `x-rom-filename` 헤더를 포함하고, `player.js`가 `/api/roms/:id` 형태로 호출되더라도 `HEAD` 요청으로 실제 파일명(`/api/roms/:id/:filename`)을 자동 해석해 부팅하도록 보강(기존 탭을 새로고침하지 않고 실행해도 MAME/FBNeo가 RetroArch Main Menu로 떨어지지 않음).
  - **MAME 2003+ 롬 내부 파일명 정합화**: `mamedev.org` 공식 무료 롬 중 MAME 2003+와 CRC32는 100% 동일하나 내부 파일명만 달랐던 3종(`circus.zip`, `robotbwl.zip`, `targ.zip`)의 내부 파일명을 MAME 2003+ 드라이버 정의와 일치하도록 재패키징.
  - **플레이어 하단 조작 안내 바 상시 노출**: 좁은 창에서도 조작법(`방향키`, `Z/X/A/S`, `Shift` 코인, `Enter` 시작)이 보이도록 `.player-footer` 추가 및 `EJS_onGameStart` 시 자동 포커스 적용.
- **검증**: 로컬 Chrome CDP 실구동 테스트로 `gridlee.zip`(MAME 2003+) 및 `celeste_classic.gba`(mGBA) 실제 게임 부팅(`GAME_STARTED`) 확인, `arcade-web:arm64` 재빌드·기동 및 5개 HTTPS 도메인 `200` 확인.

### [2026-12-07 #3] EmulatorJS `Decompress Game Core` 멈춤 및 아케이드 ROM 파일명 인식 버그 수정
- **변경 파일**: `../webmail/caddy/Caddyfile`, `src/{db,main,handlers}.rs`, `static/{app,player}.js`, `Dockerfile`
- **원인 및 수정**:
  - **CSP `'unsafe-eval'` 누락(코어 압축 해제 멈춤)**: `EmulatorJS v4.2.3`의 `compression/extract7z.js`·`extractzip.js`가 `blob:` Web Worker 초기화 시 `Module.cwrap` 내부에서 `eval()`을 호출하는데, 기존 CSP에 `'wasm-unsafe-eval'`만 있어 Worker가 `EvalError`로 조용히 중단되며 `Decompress Game Core`에 무한 대기하는 문제였음.
    - 보안 범위를 최소화해 `Caddyfile`에서 메인 런처(`/`, `/api/*` 등)는 `script-src 'self'`·`worker-src 'none'`으로 오히려 더 엄격하게 유지하고, 독립 플레이어 iframe 경로(`/player`)에만 `script-src 'self' 'unsafe-eval' 'wasm-unsafe-eval' blob:`을 한정 허용.
  - **아케이드/콘솔 ROM 파일명 전달 누락**: EmulatorJS `getBaseFileName()`이 `EJS_gameUrl`의 마지막 세그먼트를 가상 FS 파일명으로 사용(`MAME2003+`/`FBNeo`는 `sidetrac.zip` 등 정확한 파일명으로 드라이버 매칭). `GameItem.rom_filename` 및 `/api/roms/:id/:filename` 라우트(DB ID 조회 + `safe_resolve_under` 유지, 파일명은 경로 경계에 미사용), `/api/bios/:name` `.zip` 접미사 지원, `EJS_pathtodata` 절대 origin 경로(`window.location.origin + "/emulatorjs/"`) 적용.
  - **코어 캐시 리포트 내장**: `Dockerfile`에서 6개 코어의 `cores/reports/*.json`을 함께 복사해 IndexedDB 코어 캐싱 활성화.
- **검증**: `caddy validate/reload` 및 `arcade-web:arm64` 재빌드·테스트 통과, `/` 엄격 CSP vs `/player` 플레이어 전용 CSP 분리 확인, `/api/roms/1/celeste_classic.gba`·`/api/bios/neogeo.zip`·`/emulatorjs/cores/reports/mame2003_plus.json`·`/player` 비로그인 `401` 차단 유지, 5개 HTTPS 도메인 모두 `200` 확인.

### [2026-12-07 #2] 합법적 공식 무료 MAME ROM 14종 + 오픈소스 GBA 홈브류 1종 세팅 및 한글 사전 추가
- **변경 파일**: `src/catalog.rs`, `roms/mame/*.zip` (14종), `roms/gba/celeste_classic.gba`
- **내용**:
  - `mamedev.org/roms` 공식 무료 배포 아케이드 14종(`gridlee`, `robby`, `targ`, `spectar`, `circus`, `carpolo`, `sidetrac`, `crash`, `supertnk`, `starfire`, `fireone`, `ripcord`, `robotbwl`, `teetert`) 및 GitHub 오픈소스 GBA 홈브류 `Celeste Classic GBA` 배치.
  - `catalog.rs`에 15종 한글 게임명·장르·제작사·연도 매핑 추가 및 재빌드 완료(`Arcade ROM scan complete: 15 visible, 0 auto-hidden, 0 BIOS`).

### [2026-12-06 #1] 개인 로그인 전용 한글 오락실 웹 런처 (`arcade-web`) 최초 구축
- **생성 파일**: `Cargo.toml`, `Dockerfile`, `src/{main,security,catalog,db,handlers}.rs`, `static/{index.html,styles.css,app.js,player.html,player.js}`, `README.md`
- **연동 수정**: `../docker-compose.yml` (`arcade-web` 10번째 ARM64 컨테이너 추가), `../webmail/caddy/Caddyfile` (`arcade.yhlee.cloud` 블록 추가)
- **보안·운영 메모**:
  - `EmulatorJS v4.2.3` 공식 릴리즈에서 6개 핵심 코어만 추출해 `/app/emulatorjs`에 자체 내장(외부 CDN 0%).
  - 게임 플레이는 독립 same-origin iframe(`/player`, 로그인 필수)에서 실행해 종료 시 WASM/WebGL/Audio 메모리를 완전 해제.
  - 컨테이너 하드닝: `read_only: true`, `cap_drop: [ALL]`, `no-new-privileges:true`, non-root `appuser`, `mem_limit: 256m`, `pids_limit: 96`, `roms`/`media` `:ro` 마운트.
  - 개인 전용이므로 공개 포털(`yhlee.cloud`)에는 링크를 노출하지 않았음(필요 시 사용자 요청에 따라 추가).
- **검증**: Rust 단위 테스트 통과, `arcade-web:arm64` 하드닝 확인, 비로그인 요청 9개 보호 경로 모두 `401` 차단, CSRF `403` 차단, 인라인 JS/innerHTML 0건, 기존 4개 HTTPS 도메인 `200` 유지 확인.
