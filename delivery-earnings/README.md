# 배달 수익 통합 대시보드 (배민커넥트 · 쿠팡이츠)

배민커넥트와 쿠팡이츠 배달파트너의 배달 수익을 한눈에 비교·조회·관리할 수 있는 **Rust(Axum + SQLite)** 기반 웹 애플리케이션입니다.

## 주요 기능
- **통합 대시보드**: 선택 기간(오늘 / 최근 7일 / 이번 달 / 전체 / 사용자 지정) 기준 총 순수익, 배달 건수, 평균 건당 단가, 시간당 수익(시급 환산) 확인
- **플랫폼별 비교**: 배민커넥트 vs 쿠팡이츠 순수익, 비중(%), 기본 배달료, 프로모션/미션 수당, 공제액 비교
- **시각화 차트**: 일별 누적 막대 차트 및 플랫폼 비중 도넛 차트 (외부 CDN 의존성 없는 순수 SVG)
- **목표 수익 트래커**: 이번 달 목표 수익 설정 및 달성률 프로그레스 바
- **CSV 가져오기 / 내보내기 & 샘플 데이터**: 일괄 업로드 및 백업, 원클릭 14일 샘플 데이터 생성

## 실행 방법

### 1. Docker Compose로 실행 (권장)
Docker Desktop이 실행 중인 상태에서 프로젝트 폴더에서 실행합니다:
```bash
cd delivery-earnings
docker compose up --build -d
```
실행 후 브라우저에서 `http://localhost:8080` 으로 접속하세요.

### 2. 로컬 Rust(Cargo)로 실행
Rust 툴체인(`rustup` / `cargo`)이 설치되어 있다면 바로 빌드 및 테스트할 수 있습니다:
```bash
cd delivery-earnings
cargo test
cargo run --release
```
실행 후 `http://localhost:8080` 으로 접속하세요.

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 서버 스택(`caddy`, `webmail`, `sendmail`, `dovecot`, `rspamd`, `http`, `rocky-dns`)의 통합 인수인계 기록은 `../webmail/README.md`를 함께 참고한다. 민감 정보(비밀번호, API 키, 토큰)는 이 문서에 절대 기록하지 않는다.

### [2027-01-02 #38] 연도별 조회(`< 2027년 >` · `올해`) 추가 및 모바일 연간 대시보드 목록 상한 확장 (`?v=20270102a`)
- **변경 파일**: `src/handlers.rs`, `static/{index.html,styles.css,app.js}`, `README.md`
- **내용**:
  - 대시보드 필터 바에 **`올해`** 프리셋 버튼과 **연도별 이동 바(`< [연도 선택] >`, `#dash-prev-year`/`#filter-year`/`#dash-next-year`)**를 추가하고, `📊 콜·사이클 분석` 탭에도 `올해` 프리셋을 추가(기존 `시작일`~`종료일` 커스텀 기간 선택과 상호 동기화).
  - `GET /api/webhook/dashboard`의 목록 반환 상한을 연간 조회에 맞게 확장(`earnings 80→400`, `fuel_logs 50→150`, `maintenance_logs 50→100`, `rides 50→150`).
- **검증**: `node --check static/app.js`, `docker compose up -d --build delivery-earnings` (`cargo test --release` 통과), 라이브 HTTPS(`health=200`, `app.js?v=20270102a`, `styles.css?v=20270102a`) 확인.

### [2026-12-31 #37] 사이클 완료 누적 조리대기 시간 저장·표시 (`?v=20261231a`)
- **변경 파일**: `src/db.rs`, `static/{index.html,app.js}`, `README.md`
- **내용**:
  - `insert_activity_log`의 동일 `event_key` 제자리 갱신(`UPDATE`) 시 `cook_wait_sec` 값도 유지·갱신되도록 보완.
  - `📊 콜·사이클 분석` 테이블에서 `사이클` 행에 누적 조리대기(`cook_wait_sec > 0`)가 있을 때 소요시간 하단에 **`🍳 조리 X분 Y초`**와 시작~종료 시각을 함께 표시(21컬럼 CSV `조리대기(초)` 자동 반영).
- **검증**: `node --check static/app.js`, `docker compose up -d --build delivery-earnings` (`cargo test --release` 통과), HTTPS 정적 번들 `?v=20261231a` 확인.

### [2026-12-29 #36] 콜·픽업·완료·사이클 전용 분석 개편 — 노이즈/`ok` 제거 및 금액·효율(원/km·시급) 집계 (`?v=20261229b`)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs}`, `static/{index.html,app.js}`, `README.md`
- **내용**:
  - `activity_logs` 스키마에 분석 전용 6개 컬럼(`fee_won`, `expected_fee_won`, `cook_wait_sec`, `order_code`, `store_name`, `event_key`)과 `(user_id, event_key)` 인덱스를 추가해 지연 배달료 업그레이드 시 중복 행 대신 제자리 갱신(Upsert) 지원.
  - 분석에 불필요한 `운행상태`·`배달화면`·`미션화면` 노이즈 행을 DB 초기화 시 일괄 정리·신규 유입 차단하고, 기존 `사이클` 행은 `합계 X,XXX원` 텍스트에서 `fee_won`을 자동 백필.
  - 탭 UI를 **`📊 콜·사이클 분석`**으로 개편(`콜수락`·`픽업`·`완료`·`사이클`·`금액차이`·`메모` 전용, `ok` 상태 표시 완전 제거): 4종 KPI(완료 사이클·합계/평균 단가·평균 거리/km당 단가·평균 소요/환산 시급) 및 모바일 친화 테이블(`[발생 시각 | 구분·플랫폼 | 거리 | 소요시간 | 가격 | 효율·상세 | 관리]`), 21컬럼 분석용 CSV 내보내기 적용.
- **검증**: `node --check static/app.js`, `docker compose up -d --build delivery-earnings` (`cargo test --release` 통과), 라이브 DB `운행상태` 0건·기존 사이클 `fee_won` 백필 확인, HTTPS 정적 번들 `?v=20261229b` 확인.

### [2026-12-29 #35] 활동 로그 · 사이클 분석 탭 신설, 웹훅 자동 동기화 및 CSV 분석 내보내기 (`?v=20261229a`)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,main.rs}`, `static/{index.html,app.js}`, `README.md`
- **내용**:
  - `activity_logs` SQLite 테이블 신설(`work_date`, `occurred_at`, `category`, `platform`, `status`, `message`, 구조화 사이클 컬럼 `cycle_seq`/`cycle_orders`/`cycle_distance_km`/`cycle_duration_sec`/`start_clock`/`end_clock`/`next_anchored`, `source_hash` SHA-256 중복 방지).
  - `POST /api/webhook/activity-logs`(모바일 앱 자동 동기화), `GET/POST /api/activity-logs`(기간·구분·플랫폼·검색 필터 + 사이클 통계 집계), `DELETE /api/activity-logs/:id`, `GET /api/activity-logs/export/csv`(UTF-8 BOM 분석용 CSV) 엔드포인트 추가.
  - 상단 내비게이션에 **`📋 활동로그`** 탭(`#activity-view`) 신설: 기간 프리셋·카테고리/플랫폼/검색 필터, 사이클 분석 KPI 카드 4종(완료 사이클·평균 거리·평균 소요시간·건당 시간), 메모 기록 및 분석용 CSV 다운로드 지원.

### [2026-12-25 #34] 회원가입 시 이름·전화번호·개인정보 수집 이용 동의 필수 수집 및 관리자 표시 (`?v=20261225b`)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,mail.rs}`, `static/{index.html,styles.css,app.js}`, `README.md`
- **내용**:
  - `users` 테이블에 `full_name`, `phone`, `privacy_agreed_at` 컬럼을 자동 마이그레이션(`ALTER TABLE`)하고 `RegisterRequest`/`UserPublic`에 반영.
  - `POST /api/auth/register`에서 이름(2~30자), 한국 전화번호(9~11자리 검증·하이픈 표준화), 개인정보 수집·이용 동의(`privacy_agreed == true`)를 필수 검증하며 동의 시각을 기록.
  - 가입 폼(`#register-form`)에 이름·전화번호 자동 포맷 입력과 「개인정보 보호법」 제15조 기준 스크롤 동의서·필수 체크박스를 추가하고, 승인 요청 메일·이메일 승인 확인 페이지(`/api/auth/approve`)·관리자 회원관리 모달(`#admin-modal`)에 이름·전화번호 표시.
- **검증**: `cargo test --release`·`delivery-earnings:arm64` 배포, `PRAGMA table_info(users)` 컬럼 확인, 이름 누락/전화번호 오류/동의 미체크 `POST /api/auth/register` 모두 `400` 차단 확인.

### [2026-12-25 #33] 로그인 페이지 실사용 미리보기 4종 갤러리·확대 모달·상세 사용 가이드 개편 (`?v=20261225a`)
- **생성/변경 파일**: `static/previews/{dashboard,route-map,camera-hud,automation}.png`(신규), `src/{handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`, `README.md`
- **내용**:
  - 비로그인 첫 화면(`#auth-screen`)을 2컬럼 랜딩 + 하단 상세 가이드로 전면 개편.
  - **4종 실사용 화면 미리보기 탭(`GET /previews/:name`, `include_bytes!`, `Cache-Control: public, max-age=3600`)**: ① 통합 수익·세무 대시보드(`dashboard.png`) ② 국토부 VWorld GPS 경로 지도·MP4 영상(`route-map.png`) ③ 후면단속 2초 팝업·미니 HUD(`camera-hud.png`) ④ 앱 자동 수집·OCR·자동 업데이트(`automation.png`) — 개인 실데이터 없이 익명화된 예시로 구성하고 클릭·ESC 확대 모달(`#preview-lightbox`)과 동기화 캡션 제공.
  - 하단에 **3분 시작 가이드(4단계)**, **Android 앱 2종(웹 연동 vs 완전 로컬) 비교표**, **6대 핵심 기능 상세 카드** 및 상단 로그인 카드 빠른 이동 CTA 추가. (Caddy CSP `script-src 'self'` 준수, 인라인 스크립트 0건)
- **검증**: `node --check static/app.js`, `cargo test --release`·`delivery-earnings:arm64` 배포, `https://delivery.yhlee.cloud/`(`200`) 및 4종 `/previews/*.png`(`200 image/png`), 미존재 경로 `404`, `/api/health`(`200`) 확인.

### [2026-12-24 #32] GitHub Actions 자동 APK 게시 API(`POST /api/webhook/apk/publish`) + 앱 자동 업데이트 메타데이터(`version_code`·`sha256`) 확장
- **변경 파일**: `Cargo.toml`, `src/{main.rs,handlers.rs,ocr.rs}`, `../docker-compose.yml`, `../.github/workflows/android-release.yml`, `../scripts/setup-github-apk-secrets.sh`
- **내용**:
  - **GitHub Actions 자동 게시 엔드포인트 (`POST /api/webhook/apk/publish`)**: `.env`의 64자리 랜덤 `APK_DEPLOY_TOKEN`(GitHub Encrypted Secrets 공유, 상수 시간 비교·분당 10회 레이트리밋)으로 인증하고, APK 크기(500KB~26MB)·ZIP 매직(`PK\x03\x04`)·v2/v3 서명 블록(`APK Sig Block 42`)·`X-Apk-Sha256` 무결성·버전 다운그레이드 차단을 검증한 뒤 `/app/apk`·`/app/apk-local` 마운트에 임시파일→원자적 `rename`으로 교체(`docker-compose.yml`에서 두 APK 마운트를 `:rw`로 전환, 컨테이너 루트 `read_only: true` 및 `cap_drop: ALL` 유지).
  - **앱 백그라운드 업데이터 API 보강**: `read_apk_metadata`에 `version_code`·`sha256` 포함, `serve_apk_file`에 `X-Apk-Sha256` 응답 헤더 추가, `GET /api/webhook/app/info`·`GET /api/webhook/app/download/:target` 추가 및 기존 `/api/app/*`가 세션 쿠키·웹훅 Bearer 토큰 모두 허용하도록 확장.
- **검증**: `cargo test --release`·`delivery-earnings:arm64` 배포(`health=200`, `MOUNT_WRITABLE=OK`), 실HTTPS 게시 테스트(잘못된 토큰 `401`·미서명 페이로드 `400`·실서명 APK `200`), `/api/webhook/app/info`·`/api/app/info`에서 `web 1.7.18 (code 37)`·`local 2.1.18 (code 32)` 64자리 SHA-256 응답 확인.

### [2026-12-24 #31] 후면단속카메라 VWorld 지도 보기 모달(`🗺️ 지도에서 보기`) + 파주 운정 단속 방위각 보강 (`?v=20261224d`)
- **변경 파일**: `src/camera_sync.rs`, `static/{index.html,app.js}`
- **내용**:
  - **후면단속카메라 지도 뷰어**: `운행·단속` 탭에 `🗺️ 지도에서 보기` 버튼 및 `#cam-map-modal`을 추가해 VWorld 실도로 타일 위에서 파주 운정·파주 전체·내 위치 기준 단속카메라 핀과 단속 방향 초록 부채꼴을 확대·이동·클릭 상세 확인·즉시 삭제할 수 있도록 구현.
  - **파주 운정 단속 방위각 기록**: `camera_sync.rs`의 경기북부 보강 지점(한빛지하차도·남북로·다율교차로·와동교차로·적성 등) 및 기존 `earnings.db` 레코드의 `direction`에 도로 진행 방위각(`(183°)`, `(3°)`, `(348°)`, `(168°)`, `(66°)`, `(67°)`)을 기록해 모바일 앱(`v2.1.16` / `v1.7.16`)이 반대 차선 오알림을 차단할 수 있게 연동.
- **검증**: `node --check static/app.js`·`cargo test --release` 통과, `delivery-earnings:arm64` 배포(`health=200`, `app.js?v=20261224d`), `/app/apk-local`(`v2.1.16`)·`/app/apk`(`v1.7.16`) 반영 확인.

### [2026-12-24 #30] 당일 다회 운행 1개 통합 지도·동영상 생성 및 `GET /api/webhook/rides-by-date/:work_date` 추가 (`?v=20261224c`)
- **변경 파일**: `src/{main.rs,handlers.rs}`, `static/{index.html,app.js}`
- **내용**:
  - **웹 대시보드 당일 통합 동선**: 같은 날짜에 2회 이상 나눠 운행한 기록이 있으면 운행 테이블 상단에 `📅 YYYY-MM-DD (N회 통합)` 합산 행(`🎬 통합 지도·동영상`)을 자동 표시하고, 개별 지도 모달 하단에도 `🔗 당일 전체 N회 통합` 원터치 전환 버튼을 추가.
  - **세션 경계 점프선·파란선 차단 (`[lat, lng, 1]`)**: `mergeRideSessionsForDate`가 세션별 꼬리 잘림 복원 후 시간순으로 경로·이벤트를 합산(픽업·전달 번호 1번부터 연속 재부여)하며, 세션 경계 첫 점에 break 플래그(`1`)를 부여해 휴식 구간 사이 직선 점프선과 파란 배달선 번짐 및 타임랩스 거리 팽창을 차단.
  - **웹 연동 앱용 일괄 조회 API**: `GET /api/webhook/rides-by-date/:work_date` (`webhook_get_rides_by_date`, Bearer 토큰 인증)를 추가해 특정 날짜의 전체 운행 경로·이벤트 및 공식 `day_net`·`day_deliveries`를 1회 요청으로 반환.
- **검증**: `node --check static/app.js` 통과, `cargo test --release` 통과, `delivery-earnings:arm64` 배포(`health=200`, live HTML `app.js?v=20261224c`), `/app/apk-local`(`v2.1.14`)·`/app/apk`(`v1.7.14`) 반영 확인.

### [2026-12-24 #29] 모바일 앱 후면단속카메라 좌표 근접 삭제 API 추가 (`POST /api/cameras/delete-near` · `/api/webhook/camera/delete-near`)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,main.rs}`
- **내용**: Android 앱(`v2.1.13` / `v1.7.13`)에서 잘못 제보한 후면단속카메라를 취소하거나 목록에서 삭제할 때 서버 공유 DB에서도 본인 제보 또는 관리자 권한으로 55m 반경 내 일치 지점을 동시 삭제할 수 있도록 세션 쿠키용 `POST /api/cameras/delete-near`와 Bearer 토큰용 `POST /api/webhook/camera/delete-near`를 추가.
- **검증**: `cargo test --release` 통과, `delivery-earnings:arm64` 배포(`health=200`, 미인증 두 삭제 API 모두 `401` 차단), `/app/apk-local`(`v2.1.13`)·`/app/apk`(`v1.7.13`) 반영 확인.

### [2026-12-24 #28] 후면단속카메라 공공데이터포털 주간 자동 등록(`camera_sync.rs`) · 브이월드 좌표 검색 · EUC-KR CSV 자동 감지 (`?v=20261224`)
- **생성·변경 파일**: `src/{camera_sync.rs,models.rs,db.rs,handlers.rs,main.rs}`, `static/{index.html,app.js}`
- **내용**:
  - **공공데이터포털 자동 수집 (`src/camera_sync.rs`)**: API 키 없이 경찰청 `전국무인교통단속카메라표준데이터`(`data.go.kr`, `pk=15028200`, 44,933건) 공식 JSON 엔드포인트에서 주정차 CCTV(`REGLT_SE=4/04`·`LMTT_VE=0`)를 제외하고 전국 후면·양방향(`후면`/`양방향`/`↔`/`이륜차`) 단속카메라 및 경기북부(파주·고양) 공개 후면지점을 50m 중복 제거 후 자동 등록. 서버 기동 시 DB가 비어 있거나 마지막 동기화로부터 7일 경과 시 백그라운드 자동 실행(`spawn_weekly_camera_sync`).
  - **웹 대시보드 원클릭 동기화·지역 전체 추가·브이월드 주소 검색 (`POST /api/cameras/auto-sync`, `GET /api/cameras/geocode`)**: **`🛵 운행·단속`** 탭에 `🔄 공공데이터 자동 동기화`(전국 후면·양방향 또는 선택 지역 과속·신호 전체 최대 600건), 등록 지점 실시간 검색, `+ 지점 등록` 모달 내 브이월드 장소/주소 좌표 자동 입력(`VWORLD_API_KEY` 서버 전용), UTF-8/EUC-KR CSV 자동 판별을 추가(`?v=20261224`, CSP 준수). 등록된 지점은 기존 `/api/cameras`·`/api/webhook/cameras`를 통해 로컬/웹 연동 Android 앱에 자동 동기화됨.
- **검증**: `node --check`, `cargo test --release`(`camera_sync::tests` 포함) 통과, `delivery-earnings:arm64` 배포 후 기동 자동 동기화 실측(`fetched=44933, matched=316, added=298, skipped=18, total=298`), `health=200`, 미인증 `/api/cameras/auto-sync`·`/api/cameras/geocode` `401`, 라이브 HTML `app.js?v=20261224`, `docker builder prune -af`(`1.788 GB` 회수, 내장 SSD 여유 `38 GiB`) 확인.

### [2026-12-23 #27] 웹 동선 지도·PNG·동영상 완료건수 공식 수입 기준 우선 일치 (`?v=20261223b`)
- **변경 파일**: `static/{app.js,index.html}`
- **내용**: `openRideMapModal`, `exportRideMapPng`, `exportRideMapVideo`에서 기존 `Math.max(dayCount, completed_orders, deliverMarkers)` 대신 당일 공식 수집 건수(`dayRow.delivery_count > 0`)를 최우선으로 사용하도록 변경(`?v=20261223b`). 과거 운행에 접근성 추정 유령 완료(예: 34건 vs 공식 32건)가 섞여 있어도 웹 지도·PNG·동영상 전체에서 공식 건수(`32/32건`)로 정확히 일치해 표시됨.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포(`GET /api/health` `200`, 미인증 `/api/rides` `401`, 라이브 HTML `app.js?v=20261223b`), `/app/apk-local`(`v2.1.11`)·`/app/apk`(`v1.7.11`) 반영 확인.

### [2026-12-23 #26] 웹 대시보드 운행·대기 시간 시·분 단위 통일 및 동영상 하단 4열 운행 요약표 아웃트로 추가
- **변경 파일**: `static/{app.js,index.html}`
- **내용**:
  - `fmtDurationHM`을 정각 생략 지원(`1시간`, `2시간 20분`, `22분`)으로 정리하고, 운행 기록 표(`콜대기`/`조리대기`)·상단 KPI(`콜대기 / 조리대기`)·대시보드 시급 카드·동선 지도 모달·PNG 공유 카드·실시간 웹 운행 타이머의 모든 분 단위 표시를 시·분 형식으로 통일(`?v=20261223`).
  - `exportRideMapVideo` 마지막 4초 하단 아웃트로 카드를 `운행시간 · 콜대기 · 조리대기 · 배달중` 4열 요약표 + 3색 단계 비율 바 + `yhlee.cloud` + `주행 Xkm · 완료 N건` 통합 카드로 업그레이드.
- **검증**: `node --check`, `cargo test --release`·`delivery-earnings:arm64` 재배포(`health=200`, 미인증 `/api/rides` `401`, `app.js?v=20261223` 라이브 반영), `/app/apk-local`(`v2.1.10`)·`/app/apk`(`v1.7.10`) 반영 확인.

### [2026-12-22 #25] 동선 동영상·지도 8건 끊김 근본 해결 (장거리 경로 한도 확장 · 기존 끊긴 기록 자동 복원 · `yhlee.cloud` 아웃트로)
- **변경 파일**: `src/{main.rs,db.rs}`, `static/{app.js,index.html}`
- **내용**:
  - **백엔드 장거리 경로 저장 한도 확장 & 중복 운행 방지**: `webhook_routes` 본문 한도를 `64KB → 512KB`로, `db.rs` `create_ride_session`의 `track_json` 한도를 `32KB → 256KB`·`events_json`을 `16KB → 64KB`로 상향(장거리 2,400점 경로 수용), 동일 운행 중복 업로드 시 기존 행을 반환하도록 중복 방지 추가.
  - **웹 지도·동영상 꼬리 자동 복원 및 `yhlee.cloud` 아웃트로 (`app.js`, `?v=20261222`)**: 구버전 600점 상한으로 뒤쪽 경로가 잘려 마지막 점에 몰려 저장된 운행(예: 12/22 38건·159.5km)도 `reconstructTruncatedTailWeb()`으로 픽업/전달 마커 좌표를 시간순 보간 연결해 지도·PNG·동영상 모두 1~38건 전체 재생. 누적 거리(`cumDist`) 등속 재생, 동적 길이(`14~24초` + 1초 줌아웃 + 3초 아웃트로), 타일 예열 확장(마커 포함 최대 260장·`followZoom 14~16`), 우하단 `yhlee.cloud` 상시 워터마크 + 마지막 3초 **`yhlee.cloud`** 페이드인 엔딩 카드 추가(PNG 푸터도 `yhlee.cloud` 통일).
- **검증**: `node --check`, 실제 `earnings.db` 3건(`id=11/7/3`) 복원·단조증가 검증 통과, `cargo test --release`·`delivery-earnings:arm64` 재배포(`health=200`, 미인증 `/api/rides`·`/api/app/info` `401`, `app.js?v=20261222` 라이브 확인), `/app/apk-local`(`v2.1.9`)·`/app/apk`(`v1.7.9`) 반영 확인.

### [2026-12-16 #24] 주유 알림 파밍 확장 (`에스지에너지` · 우리카드 마스킹 `주식회사 에스*` · `에스오일` · `총누적` 금액 제외)
- **변경 파일**: `src/webhook.rs`, `Dockerfile`
- **내용**:
  - `is_fuel_message` 및 `extract_station_name`에 `에스지에너지`, `에스오일`, 우리카드 마스킹 가맹점(`주식회사 에스*`, `주식회사에스*`, `(주)에스*`, `(주) 에스*`)을 추가하고, 마스킹 알림과 페이 앱 원명 알림(`주식회사 에스지에너지`)이 모두 동일 가맹점명 `에스지에너지`로 정규화되어 교차 앱 중복 제거가 자동 동작하도록 통합.
  - `extract_won_amount`가 카드 승인 문자의 `총누적`/`누적금액`/`누적` 금액을 결제액으로 오인하지 않도록 앞단만 파싱하도록 보강하고, `test_parse_fuel_woori_masked_s_corp` 단위 테스트 및 `Dockerfile` `cargo test --release` 검증 단계를 추가.
- **검증**: `cargo test --release` 전체 통과, `delivery-earnings:arm64` 재배포(`GET /api/health` `200`, 미인증 `POST /api/webhook/fuel` `401`), `/app/apk-local`(`v2.1.8`)·`/app/apk`(`v1.7.8`) 반영 및 `docker builder prune -af`(`4.49 GB` 회수, 내장 SSD 여유 `22 GiB`) 확인.

### [2026-12-13 #23] 웹 동선 지도 PNG·타임랩스 영상 **Full HD(1080p · 10 Mbps)** 초고화질 업그레이드 및 운행 안내 문구 보정
- **변경 파일**: `static/{index.html,app.js}`
- **내용**:
  - `exportRideMapPng` 출력을 **Full HD(`1080×1466`)**로 상향하고 `ctx.imageSmoothingQuality = "high"`를 적용해 브이월드 한글 도로명·지명과 요약 카드 텍스트 선명도를 개선.
  - `exportRideMapVideo` 출력을 **Full HD(`1080×1920`, 30fps, `10 Mbps`)**로 상향하고 `scaleFactor = 1.25`(고배율 줌 타일 사용) 및 사전 타일 예열 한도를 180장으로 확대해 이동 구간에서도 타일·글자 깨짐을 해소(`?v=20261213f`, CSP 준수).
  - 운행 기록 빈 테이블 안내 문구를 실제 구조에 맞게 `"로컬 앱에서"` → `"웹 연동 앱에서"`로 수정.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·기동, `https://delivery.yhlee.cloud/` HTTP `200` 및 라이브 HTML 내 `20261213f` 반영 확인.

### [2026-12-13 #22] 웹 동선 지도 모달 **`🎬 동영상 저장`** 타임랩스 녹화 기능 추가
- **변경 파일**: `static/{index.html,app.js}`
- **내용**: `#ride-map-modal` 하단에 **`🎬 동영상 저장`** (`#btn-map-export-video`) 버튼을 추가하고, 외부 CDN 없이 순수 HTML5 `<canvas>` (`720×1280`, 30fps) + `captureStream` + `MediaRecorder`(`video/mp4` 우선, 미지원 브라우저 `video/webm`)로 브이월드 타일 사전 예열 → 인트로 전체 요약 → 부드러운 카메라 추적(빨간 라이더 점 + 파란 배달 구간 + 상단 실시간 건수/수익/거리/시간 카운터 + 🟨/⬛ 배지·말풍선) → 전체 피날레 타임랩스 동영상을 브라우저에서 바로 생성·다운로드하도록 구현(`?v=20261213e`, CSP 준수).
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·기동, `https://delivery.yhlee.cloud/` HTTP `200`, 라이브 HTML·JS 내 `20261213e`·`btn-map-export-video`·`exportRideMapVideo` 반영 확인.

### [2026-12-13 #21] 웹 대시보드 **`🛵 운행·단속` (`tab-ride`)** 탭 클릭 이벤트 누락 수정
- **변경 파일**: `static/{app.js,index.html}`
- **내용**: `bindEvents()` 내 `tab-dashboard`/`tab-calendar`/`tab-fuel`/`tab-maintenance` 옆에 빠져 있던 `el("tab-ride")?.addEventListener("click", () => switchView("ride"))`를 추가하고 정적 자산 버전을 `?v=20261213d`로 갱신. 전체 `<button id="...">` 바인딩 전수 감사로 추가 누락 없음 확인.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·기동, `https://delivery.yhlee.cloud/` HTTP `200`, 라이브 `/app.js?v=20261213d` 내 `tab-ride` 클릭 핸들러 반영 및 빌드 캐시 정리 확인.

### [2026-12-13 #20] 국토교통부 브이월드(VWorld) 베이스맵 실서비스 전환 및 OSM 자동 폴백 보강
- **변경 파일**: `../docker-compose.yml`, `.gitignore`, `.env`(로컬 `0600`, Git 제외), `src/handlers.rs`, `static/{index.html,app.js}`
- **내용**:
  - `VWORLD_API_KEY`를 서버 전용 비밀 파일(`./delivery-earnings/.env`, `0600`)에 분리 주입해 `delivery-earnings` 컨테이너 `env_file`로 로드(키 값은 외부·클라이언트·문서에 일체 미노출).
  - `proxy_map_tile`에 브이월드 요청 시 `Referer: https://delivery.yhlee.cloud/` 헤더와 일시 장애 시 OpenStreetMap 자동 폴백 루프를 추가하고, 프론트엔드 요청에 `?v=vw` 캐시 버스터(`index.html` `?v=20261213c`)를 반영.
- **검증**: `node --check`, `delivery-earnings:arm64` 재배포, 미인증 `/api/map-tiles/*` HTTP `401` 유지, Bearer 인증 E2E 실측 HTTP/2 `200` · `content-type: image/png` · `x-map-attribution: vworld` · `256×256 PNG (23,789 bytes)` 및 `data/tile_cache/vworld/14/13960/6336.png` 영구 캐시 생성 확인.

### [2026-12-13 #19] 무료 한국 도로 지도 타일 프록시·캐시 및 픽업/배달 동선 인터랙티브 캔버스 지도(`📸 이미지 저장` 포함) 구축
- **변경 파일**: `src/{db.rs,handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`
- **내용**:
  - **무료 한국 도로 지도 타일 프록시 & 디스크 캐시 (`GET /api/map-tiles/:z/:x/:y`)**: 세션 쿠키 또는 Bearer 인증(Default-Deny) + 대한민국 위경도 바운딩박스(`z=6..18`) 검증 후 무료 OpenStreetMap 한국어 도로 지도 타일을 가져와 `/app/data/tile_cache/{provider}/{z}/{x}/{y}.png`에 영구 캐싱해 서빙(외부 이미지 도메인 노출 없이 동일 출처 CSP 유지). 선택 환경변수 `VWORLD_API_KEY`가 설정되면 국토교통부 브이월드 베이스맵으로 자동 전환.
  - **운행 상세 Bearer API (`GET /api/webhook/ride/:id`)**: 웹 연동 APK(`v1.7.0`)에서 운행 카드 탭 시 전체 `track_json`·`events_json` 및 해당 일자 수익 요약을 즉시 조회하도록 신설.
  - **인터랙티브 캔버스 동선 지도 모달 (`#ride-map-modal`, `?v=20261213b`)**: 상단 다크 요약 배너(날짜·시간·건수·순수익·주행거리), HiDPI 실제 도로 지도 캔버스, 드래그 이동·확대/축소/전체 맞춤, 번호형 픽업(`🟨`)·전달(`⬛`)·후면단속(`🔴`) 배지, 마커 클릭 시 말풍선 콜아웃(`[쿠팡/배민] [픽업/전달] 조리 N초`) + 해당 주문 구간 파란색 하이라이트, **`📸 이미지 저장`** PNG 내보내기 구현.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·기동, `GET /` HTTP `200`, 미인증 `/api/map-tiles/14/13960/6336.png` 및 `/api/webhook/ride/1` HTTP `401` 차단, 라이브 HTML 내 `ride-map-canvas`·`btn-map-export-png`·`20261213b` 반영 확인.

### [2026-12-13 #18] 웹 연동 APK(`v1.6.0`) 실시간 인앱 대시보드용 Bearer 웹훅 API 4종 추가
- **변경 파일**: `src/{handlers.rs,main.rs}`
- **내용**:
  - `GET /api/webhook/dashboard` (`start_date`/`end_date` 지원): Bearer 토큰 인증만으로 기간별 요약(`DashboardSummary`), 주유·정비·운행 집계, 세금 설정, 일별 합계 및 수익/주유/정비/운행 내역(경로 JSON 생략으로 경량화)을 1회 요청으로 반환.
  - 앱에서 바로 수동 등록할 수 있도록 `POST /api/webhook/earning`, `POST /api/webhook/fuel-entry`, `POST /api/webhook/maintenance` 3종 Bearer API 신설(전부 64KB 한도·레이트 리밋·날짜/금액 검증 적용).
- **검증**: `delivery-earnings:arm64` 재빌드·재기동, `GET /api/health` HTTP `200`, 미인증 신규 4개 엔드포인트 전부 HTTP `401` 차단 확인.

### [2026-12-13 #17] 웹 대시보드 · 웹 연동 APK(`v1.5.0`) 기능 통합 확장 (GPS 경로 SVG 타임라인 · 웹 실시간 스톱워치 · 정비 잔여 km 자동 연동 · 운행/단속/오늘요약 웹훅 4종)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`
- **내용**:
  - **운행 경로·단계 이력 저장 및 Bearer 웹훅 4종 신설**: `ride_sessions`에 `track_json`·`events_json` 컬럼을 비파괴 마이그레이션으로 추가하고, 웹 연동 APK(`delivery-rider-android v1.5.0`)용 Bearer 인증 API 4종(`POST /api/webhook/ride`, `GET /api/webhook/cameras`, `POST /api/webhook/camera`, `GET /api/webhook/today-summary`, 본문 한도 64KB)을 신설.
  - **웹 실시간 운행 스톱워치 & GPS 경로 SVG 모달**: **`🛵 운행·단속`** 탭에 웹 자체 실시간 운행 스톱워치(`▶ 운행 시작 / ■ 종료·저장`, `🔵 콜대기 / 🟠 조리대기 / 🟢 배달중 / ⏸ 휴식`, `+ 완료 1건`, `localStorage` 새로고침 복원)와 운행 이력별 **`🗺️ 경로`** SVG GPS 경로·단계 타임라인 모달(`#ride-map-modal`)을 추가(외부 지도 CDN 없음, CSP 준수).
  - **정비 관리 GPS 주행거리 자동 연동**: `MaintenanceSummary`에 최근 정비일 이후 GPS 주행거리 합산(`gps_distance_since_latest_km`)과 추정 현재 적산거리(`estimated_odometer`)를 계산해 **`🔧 정비 관리`** KPI와 이력 표에 `⚠️ 교체초과` · `⚠️ 임박 (남은 N km)` · `(남은 N km)` 배지를 자동 표시.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포, `https://delivery.yhlee.cloud/` HTTP `200`, 비로그인 신규 웹훅 4종 전부 `401` 차단 및 `btn-web-ride-toggle`·`ride-map-modal`·`?v=20261213a` 라이브 반영 확인.

### [2026-12-12 #16] 드림라이더 스타일 Pro 5대 기능 웹 백엔드·대시보드 통합 (세금·운행시급·후면단속 공유 DB)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,main.rs}`, `static/{index.html,app.js}`
- **내용**:
  - **세금·보험 자동 차감 (`GET/PUT /api/tax/settings`)**: 계정별 원천징수(`3.3%`)·고용보험(`0.8%`)·산재보험(`0.8%`) ON/OFF 및 비율 설정 저장, 히어로 순수익 KPI(`주유·정비·세금 차감`) 및 상단 지출 카드에 즉시 반영.
  - **운행 기록·시급·주행거리 (`GET/POST /api/rides`, `DELETE /api/rides/:id`)**: `ride_sessions` 테이블 신설 및 대시보드 `시간당 수익(시급)` 카드 자동 연동(`원/h` + 주행거리 `km` + `원/km`).
  - **후면단속카메라 공유 DB (`GET/POST /api/cameras`, `POST /api/cameras/import`, `DELETE /api/cameras/:id`)**: 승인 사용자 간 50m 중복 방지 공유 DB, **`🛵 운행·단속`** 탭 신설, 브라우저 현재 위치 제보 및 공공데이터포털 무인교통단속카메라 CSV 일괄 파싱/등록 지원.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포, `https://delivery.yhlee.cloud/` HTTP `200`, 비로그인 `/api/tax/settings`·`/api/rides`·`/api/cameras` 전부 `401` 차단 및 UI 마커 라이브 확인.

### [2026-12-11 #15] `POST /api/webhook/mission` 정산내역 오탐 방어(100원 단위·정산 키워드 차단) 및 기존 오탐 DB 정리
- **변경 파일**: `src/handlers.rs`
- **내용**:
  - 배민커넥트 `정산내역` 화면의 주간 세후 지급액(`24,061원`, `122,543원`, `6,609원` 등)이 미션보상금으로 오인식되어 기록되던 문제를 차단하기 위해 `webhook_mission`에서 100원 단위 미충족(`amount % 100 != 0`)·`1,000~500,000원` 범위 외·제목 내 `정산`/`원천징수`/`실지급` 키워드를 서버 게이트에서 즉시 스킵하도록 강화(구버전 APK 요청도 방어).
  - `earnings.db` 백업 후 `정산내역` 오탐 `mission_claims` 14건 및 오염 행 정리(실제 미션 `35,000원`·`7,500원` 2건 및 기본 배달료 정상 보존).
- **검증**: `delivery-earnings:arm64` 재배포(`HTTP 200`), `earnings.db` 정리 결과 및 `/app/apk` (`v1.4.2`) · `/app/apk-local` (`v1.3.2`) 마운트 반영 확인.

### [2026-12-11 #14] 총 순수익(실수령) 및 달력 집계에 정비비(`maintenance_logs`) 자동 차감 반영
- **변경 파일**: `static/{index.html,app.js}`
- **내용**:
  - 히어로 KPI **`총 순수익 (주유·정비 차감)`** 계산식을 `배달 수익 - 주유비 - 정비비`로 확장하고, 보조 문구에 `배달 X원 - 주유 Y원 - 정비 Z원`을 동시 표시.
  - 상단 지출 벤토 카드를 **`⛽ 선택 기간 주유·정비 현황 (자동 차감)`**으로 개편해 주유비·정비비·정비 건수 및 `정비 →` 바로가기 버튼 제공.
  - 월간 달력(`fetchCalendarMonth` / `renderCalendarGrid`)에서 일별·월별 순수익 계산에 정비비를 함께 차감하고, 정비 발생일에 `정비 N건 · -X원` 배지 표시. 정비 등록·수정·삭제 시 대시보드 KPI 자동 갱신.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포, `https://delivery.yhlee.cloud/` HTTP `200` 및 `총 순수익 (주유·정비 차감)`·`dash-maint-cost`·`btn-dash-maint-more` 라이브 확인.

### [2026-12-11 #13] `🔧 정비 관리` 탭 및 CRUD API 추가 (날짜·주행거리km·분류·항목·비용·정비소·다음 교체 예정)
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`
- **내용**:
  - `maintenance_logs` 테이블(`service_date`, `odometer`, `category`, `item_name`, `cost`, `shop_name`, `next_due_km`, `next_due_date`, `memo`) 및 인증 필수 API(`GET/POST /api/maintenance`, `PUT/DELETE /api/maintenance/:id`) 신설.
  - 상단 **`🔧 정비 관리`** 탭에 기간/분류 필터, 4종 KPI(총 정비 지출 · 정비 횟수 · 최근 누적 km · 다음 교체 예정), 정비 이력 표, 등록/수정 모달(주행거리+분류 선택 시 다음 교체 km 자동 추천: 엔진오일 +1,500km, 브레이크 +5,000km, 구동계 +10,000km, 타이어 +12,000km 등) 추가.
- **검증**: `node --check`, `delivery-earnings:arm64` 재배포, `https://delivery.yhlee.cloud/` HTTP `200`, 비로그인 `GET/POST /api/maintenance` `401` 차단 및 UI 마커 라이브 확인.

### [2026-12-10 #12] 미션보상금(`promo_pay`) 자동 파밍 웹훅·중복 방지 DB·웹 빠른 `🏆 + 미션` 등록 추가
- **변경 파일**: `src/{models.rs,db.rs,handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`, `../delivery-rider-android/{Dockerfile,app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderNotificationService,RiderAccessibilityService}.kt},out/{delivery-rider-notifier.apk,version.json}}`
- **내용**:
  - `db.rs`: `mission_claims` 테이블(`UNIQUE(user_id, claim_key)`) 및 원자적 `add_mission_bonus()` 추가. 미션보상금(`promo_pay`)이 먼저 적립된 날도 당일 기본 배달료(`base_pay`) 화면 자동수집이 계속 갱신되도록 `upsert_screen_sync_item` 보호 조건을 정교화(정산 명세서/공제액만 잠금).
  - `handlers.rs`/`main.rs`: Bearer Webhook 인증 기반 `POST /api/webhook/mission`(1~31건 배치·중복 차단) 및 웹 세션 인증 기반 `POST /api/earnings/mission` 추가.
  - 웹 UI: 상단바 **`🏆 + 미션`** 버튼 및 `#mission-modal` 빠른 등록 모달 추가(인라인 JS/CSS 0%, CSP 준수).
  - 웹 연동 앱(`delivery-rider-android` `v1.4.0`, `versionCode 10`): 배민·쿠팡 미션 달성 알림 및 배달미션/프로모션 화면 읽기 전용 파서 + 미인식 미션 화면 자동 진단 덤프 + 오프라인 재전송 대기열 연동.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포, `https://delivery.yhlee.cloud/` HTTP `200`·비로그인 `/api/webhook/mission`·`/api/earnings/mission` `401` 차단 확인, `delivery-rider-notifier.apk` (`v1.4.0`, `2,092,687 bytes`) ZIP·v2/v3 서명 블록 검증 및 `/app/apk` 반영 확인.

### [2026-12-09 #11] 앱 다운로드 모달에 Play 프로텍트 차단·제한된 설정 해제 4단계 상세 설치 가이드 추가
- **변경 파일**: `static/{index.html,styles.css}`
- **내용**: 최초 APK 설치 시 실제로 마주치는 **「기기 보호를 위해 앱 차단됨」(Play 프로텍트 임시 해제 → 설치 → 재활성화)**과 **「앱의 액세스가 거부됨」(접근성 1회 탭 후 앱 정보 우측 상단 ⋮ → 제한된 설정 허용)** 해결 절차를 카드형 4단계 가이드와 덮어쓰기 업데이트 안내로 상세 반영.
- **검증**: `delivery-earnings:arm64` 재배포 후 `https://delivery.yhlee.cloud/` 및 `styles.css?v=20261209d` HTTP `200`, 4단계 안내 문구 라이브 반영 확인.

### [2026-12-09 #10] Android 앱 다운로드 모달에 **웹 연동 버전** vs **완전 로컬 버전** 구분 다운로드 추가
- **변경 파일**: `../docker-compose.yml`, `src/{handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`, `../delivery-ledger-android/out/version.json`
- **내용**:
  - `docker-compose.yml`에 `./delivery-ledger-android/out:/app/apk-local:ro` 읽기 전용 마운트 추가.
  - `GET /api/app/info`가 `web`(웹 연동 `delivery-rider-notifier.apk`)과 `local`(완전 로컬 DB `delivery-ledger-local.apk`) 메타데이터를 함께 반환하도록 확장하고, 로그인 인증 필수인 `GET /api/app/download/local` 엔드포인트 신설.
  - `#app-download-modal`을 2카드 비교 레이아웃(**☁️ 웹 연동 버전** vs **📱 완전 로컬 버전**)으로 개편해 버전·용량·업데이트 일시·주요 특징을 명확히 구분 제공(인라인 스타일 정리, CSP 준수).
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포, `/app/apk`·`/app/apk-local` 마운트 확인, 비로그인 `/api/app/info`·`/api/app/download`·`/api/app/download/local` 전부 `401` 차단 및 라이브 HTML 2종 카드 반영 확인.

### [2026-12-09 #9] `auth.yhlee.cloud` 중앙 SSO 연동 (A안 유지 · 승인 계정 전용 Default-Deny)
- **변경 파일**: `src/{auth.rs,handlers.rs,main.rs}`, `static/{index.html,styles.css,app.js}`, `../docker-compose.yml`
- **내용**:
  - `GET /api/auth/sso/login` 및 `GET /api/auth/sso/callback` 추가: `__Host-de_sso_state`(`HttpOnly; Secure; SameSite=Lax; Max-Age=600`) 쿠키로 Login CSRF `state`를 상수시간 검증하고, 내부 `mailnet` 백채널(`http://auth-sso:8088/internal/sso/exchange` + `X-SSO-Secret`)로 1회용 코드를 교환.
  - **Default-Deny 정책 유지**: SSO 인증이 통과하더라도 `earnings.db`의 기존 승인 계정(`approved`)만 로그인을 허용하며, 미등록·미승인 메일 계정은 자동 생성하지 않고 `/?sso_error=unapproved`로 차단.
  - 로그인 화면에 `🔐 yhlee.cloud 통합 로그인 (SSO)` 버튼 및 `?sso_error=` 오류 안내 추가(기존 로컬 비밀번호 로그인·Android 앱 OkHttp 로그인과 완전 공존).
- **검증**: `delivery-earnings:arm64` 재빌드·배포, `/api/auth/sso/login` `303` + `__Host-de_sso_state` 쿠키 확인, state 누락/위조 `403`·코드 위조 `401`·미인증 보호 API `401` 차단 확인.

### [2026-12-08 #8] 은행 앱 입출금 알림 수익 중복 등록 차단 (주유 결제 알림은 유지)
- **변경 파일**: `src/webhook.rs`, `../delivery-rider-android/app/src/main/java/cloud/yhlee/rider/RiderNotificationService.kt`
- **내용**:
  - `src/webhook.rs`: `/api/webhook/notify` 파서에 `detect_bank_app_reason()`을 추가해 NH콕뱅크·농협·카카오뱅크·토스·KB·신한·우리·하나·기업·새마을·신협·우체국 등 은행 앱 입출금 알림을 `WebhookParseOutcome::Ignore`로 즉시 제외(화면 자동수집과 중복 방지). `/api/webhook/fuel`(주유 결제)은 별도 파서이므로 정상 유지.
  - `RiderNotificationService.kt`: 향후 APK 빌드에서도 수익 웹훅(`/api/webhook/notify`)은 배달 앱 패키지(`com.woowahan.bros`, `com.coupang.mobile.eats.courier`) 알림만 전송하도록 제한(주유 결제는 기존과 동일하게 모든 카드/은행/SMS 알림 허용).
- **검증**: `cargo test webhook::tests` 통과(`test_ignore_bank_app_deposits` 포함), `delivery-earnings:arm64` 재빌드·배포 및 `/api/health` HTTP `200` 확인.

### [2026-12-08 #7] Figma MCP 기반 배달 수익 대시보드 v2 전면 UI 리뉴얼
- **변경 파일**: `static/index.html`, `static/styles.css`, `static/app.js`
- **내용**:
  - Figma MCP(`배달 수익 통합 대시보드 v2 리뉴얼` 파일)에 `Delivery v2 Tokens` 변수 22종·재사용 컴포넌트 3종(`KPI Card`, `Platform Metric Cell`, `Action Pill`) 및 데스크톱 대시보드/로그인 시안 2종을 제작·시각 검수한 뒤 실제 웹서비스에 1:1 반영.
  - **2단 글래스 헤더**: 15개 이상 버튼이 한 줄에 겹치던 상단바를 `Row 1(브랜드 엠블럼 · 세그먼트 탭 · + 수익 등록 CTA · 유저 뱃지)`과 `Row 2(yhlee.cloud 5종 포털 링크 · 스캔/자동화/앱 다운로드 · CSS <details> 내보내기·도구 드롭다운)`으로 정리.
  - **벤토 레이아웃**: 월 목표 달성률(60%) + 선택 기간 주유 현황(40%)을 2열 벤토 그리드로 통합하고, 4종 KPI 카드(총 순수익 히어로 하이라이트·상태 뱃지·tabular-nums), 배민 민트/쿠팡 블루 악센트 비교 카드, 점선 그리드 일별 차트, 오로라 글래스 로그인 화면으로 전면 고도화.
  - **CSP 보안 정리**: `#filter-search`의 잔여 인라인 `onfocus` 속성을 제거해 `app.js` 이벤트 리스너로 이전(인라인 JS 핸들러 0건 유지), 모든 기존 DOM ID·모달·PDF 인쇄(`@media print`)·모바일 반응형 완전 호환.
- **검증**: `node --check`, `delivery-earnings:arm64` 재빌드·배포, `https://delivery.yhlee.cloud/`·`styles.css?v=20261208`·`app.js?v=20261208`·`/api/health` 전부 `200`, 신규 UI 마커 및 인라인 JS 핸들러 `0건` 확인.

### [2026-12-06 #6] 보안 점검 취약점 1~7번 일괄 패치 (SMTP 주입·CSPRNG·XSS·API키 보호·Rate-Limit·CSRF·CSP)
- **변경 파일**: `Cargo.toml`, `src/{auth.rs,webhook.rs,mail.rs,ocr.rs,db.rs,handlers.rs,main.rs}`, `static/app.js`
- **내용**:
  - **SMTP 명령 주입/오픈 릴레이 차단**: `auth::is_valid_email()`로 개행(`\r`/`\n`)·제어문자·HTML 특수문자·비정상 도메인 차단, `mail.rs` 헤더 제어문자 제거 및 본문 RFC 5321 dot-stuffing 적용.
  - **OS CSPRNG 전환**: `getrandom = "0.2"` 도입해 세션·웹훅·가입승인 토큰(256-bit)과 Argon2 비밀번호 솔트를 OS 암호학적 난수로 생성.
  - **승인 페이지 XSS/GET 변조 차단**: `GET /api/auth/approve`를 읽기 전용 확인 페이지로 전환하고 실제 승인은 `POST /api/auth/approve`로 처리, 모든 사용자 출력 HTML 이스케이프 적용.
  - **Gemini API 키 및 내부 오류 보호**: `ocr.rs`(배달 OCR·주유 영수증 OCR)에서 URL 쿼리(`?key=`)를 제거하고 `x-goog-api-key` 헤더로 전송, 네트워크/DB/SMTP 오류 메시지에서 내부 URL·상세 정보 제거.
  - **Rate-Limit 고도화**: `RateLimiter` 만료 버킷 정리 추가(메모리 누수 방지), 로그인은 계정 단위(10회/분, 성공 시 초기화) + 완화된 IP 가드(60회/분) 분리, 웹훅은 토큰 인증 후 사용자별(60회/분) 및 미인증 오토큰(30회/분) 분리 적용.
  - **CSRF 미들웨어 및 CSP 호환**: `main.rs`에 `Sec-Fetch-Site`·`Origin`/`Referer`·`X-Requested-With`/JSON 검증 미들웨어 추가(Android OkHttp JSON 로그인/로그아웃 및 Bearer 웹훅 호환 유지), `app.js`의 잔여 인라인 `onclick` 전부 제거(`data-*` 이벤트 위임 전환) 및 `X-Requested-With: fetch` 헤더 추가.
- **검증**: ARM64 재빌드·배포 후 `/api/health`(200), CRLF·HTML 이메일 가입 차단(400), 교차 출처·서브도메인·헤더 누락 CSRF 차단(403), 정상 브라우저/Android OkHttp/Bearer 웹훅 호환(401), 라이브 `/app.js` 인라인 `onclick` 0건 확인.

### [2026-12-06 #5] 배달웹 로그인 전용 Android APK 다운로드 기능 추가
- **변경 파일**: `../docker-compose.yml`, `src/{handlers.rs,main.rs}`, `static/{index.html,app.js}`, `../delivery-rider-android/out/version.json`
- **내용**:
  - `docker-compose.yml`에서 `./delivery-rider-android/out:/app/apk:ro` 읽기 전용 마운트 추가(새 APK 빌드 후 `out/delivery-rider-notifier.apk`·`out/version.json`만 갱신하면 컨테이너 재시작 없이 즉시 최신 버전 서빙).
  - 로그인 세션 인증(`require_user`)이 필수인 `GET /api/app/info`(버전·용량·수정일·변경점) 및 `GET /api/app/download`(`application/vnd.android.package-archive`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`) 추가.
  - 웹 상단바 및 자동화 설정 모달에 `📱 앱 다운로드` 버튼과 버전·Play Protect/제한된 설정 설치 안내 모달(`#app-download-modal`) 추가.
- **검증**: 컨테이너 내부 `/app/apk` 권한 확인, 비로그인 요청 `/api/app/info`·`/api/app/download` 모두 `401` 차단 확인, `https://delivery.yhlee.cloud/` UI 요소 확인.

### [2026-12-06 #4] 주유 파밍 운행 수단 선택(`🛵 오토바이` / `🚗 자동차`) 지원
- **변경 파일**: `src/{db.rs,models.rs,handlers.rs,main.rs}`, `static/{index.html,app.js}`
- **내용**:
  - `users` 테이블에 `vehicle_type TEXT NOT NULL DEFAULT 'motorcycle'` 컬럼 추가(`motorcycle` | `car`) 및 `GET/PUT /api/fuel/settings` API 신설.
  - 계정이 `car` 모드일 때 `POST /api/webhook/fuel`(결제 알림 웹훅), `POST /api/fuel`(수동 등록), `POST /api/fuel/scan`(영수증 OCR) 모두 20,000원 이상 주유를 자동 제외하지 않고 전액 기록하도록 처리(`motorcycle` 모드는 기존 20,000원 미만 정책 유지).
  - 웹 대시보드 **주유 관리** 탭에 운행 수단 선택 드롭다운(`#fuel-vehicle-type`) 추가 및 KPI 안내 문구·수동등록 경고 자동 연동.
- **검증**: `docker compose up -d --build delivery-earnings` 재배포 후 `https://delivery.yhlee.cloud/` DOM(`fuel-vehicle-type`) 및 `GET /api/fuel/settings` 인증 응답(`401`) 확인.

### [2026-12-06 #3] 대시보드 `오늘`·`어제` 및 하루씩(`< 전날` / `다음날 >`) 이동 UI 추가
- **변경 파일**: `static/index.html`, `static/app.js`, `static/styles.css`
- **내용**:
  - 기존 월별 이동(`< [월 선택] >`) 옆에 `어제` 프리셋과 일별 이동 컨트롤(`< 전날`, `input[type=date]#filter-day`, `다음날 >`)을 추가해 하루 단위로 즉시 조회·이동 가능하도록 개선(인라인 JS 미사용, Caddy CSP `script-src 'self'` 준수).
  - `applyDayFilter()`로 `오늘`/`어제`/하루 선택 시 `filter-start`·`filter-end`·`filter-day`가 동기화되고 `filter-month`가 자동 해제되도록 처리.
- **검증**: `docker compose up -d --build delivery-earnings` 재배포 후 `https://delivery.yhlee.cloud/` 및 `/app.js`에서 신규 DOM 요소 및 `applyDayFilter` 반영 확인.

### [2026-12-06 #2] 배달 앱 화면 자동 수집용 `POST /api/webhook/screen-sync` API 추가
- **변경 파일**: `src/models.rs`, `src/db.rs`, `src/handlers.rs`, `src/main.rs`
- **내용**:
  - Android 앱(`../delivery-rider-android`, `v1.2.0`)의 순수 읽기 전용 `AccessibilityService`가 배민커넥트(`배달내역`)·쿠팡이츠(`내 수입`)에서 파싱한 일별 배달 건수·금액 배열을 수신하는 `POST /api/webhook/screen-sync` 추가(Bearer Webhook 토큰 인증, 요청당 최대 31건, 바디 16KB 제한).
  - `Database::upsert_screen_sync_item()`: `(user_id, work_date, platform)` 기준으로 기존 행이 없으면 `INSERT`, 당일 건수·금액이 늘어나면 `UPDATE`, 기존 행에 `명세서` 메모 또는 `promo_pay > 0`·`deduction > 0`이 있으면 정산 확정 데이터로 간주해 덮어쓰지 않고 스킵.
- **검증**: `<project-root>`에서 `docker compose up -d --build delivery-earnings` 재배포 후 `https://delivery.yhlee.cloud/api/health` (`200`) 및 `/api/webhook/screen-sync` 인증 거부(`401`) 확인.

### [2026-12-06 #1] macOS Apple Silicon(ARM64) 네이티브 이관 및 GLIBC 불일치 수정
- **변경 파일**: `Dockerfile`, `../docker-compose.yml`
- **내용**:
  - 빌더 이미지(`rust:1-slim`, Debian Trixie / GLIBC 2.41)와 런타임 이미지(`debian:bookworm-slim`, GLIBC 2.36) 불일치로 `GLIBC_2.39 not found` 오류가 발생하던 문제를 `FROM debian:trixie-slim`으로 수정.
  - 루트 `../docker-compose.yml`에서 `delivery-earnings:arm64`로 통합 빌드·실행(보안 하드닝 플래그 유지, `127.0.0.1:8080` 바인딩, 외부 HTTPS는 Caddy `delivery.yhlee.cloud` 프록시).
