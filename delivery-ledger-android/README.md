# 배달장부 로컬 (`delivery-ledger-android` · `cloud.yhlee.ledger`)

본인 및 지인 배포용 **완전 로컬 SQLite DB + 승인 계정 로그인 접속관리** 안드로이드 앱입니다.
기존 개인용 앱(`delivery-rider-android` · `cloud.yhlee.rider`, 메일 알림 포함)과 별도 패키지로 분리되어 있어 충돌 없이 나란히 설치할 수 있습니다.

## 핵심 설계
- **데이터 100% 폰 내부 저장 (`LocalLedgerDb`)**:
  - 수익(`earnings`), 주유(`fuel_logs`), 수집 로그(`activity_logs`)가 전부 휴대폰 내부 SQLite DB(`delivery_ledger.db`)에만 저장되며 외부 서버로 전송되지 않습니다.
- **승인 계정 접속 관리 (`AuthClient` + `SecureAuthStore`)**:
  - `https://delivery.yhlee.cloud`의 `/api/auth/login` · `/api/auth/register` · `/api/auth/me` · `/api/auth/logout`만 사용해 접속 권한을 관리합니다.
  - 지인이 앱에서 직접 가입 신청을 보내면, 관리자가 `delivery.yhlee.cloud` 웹에서 **가입 승인** 시 접속할 수 있습니다.
  - 세션 쿠키는 `Android Keystore (AES-256-GCM)`에 암호화 보관되며, **오프라인 7일 유예** + **12시간 주기 온라인 세션 재검증**을 지원합니다.
  - 로그아웃 또는 세션 해제 시에도 폰 내부 로컬 DB 데이터는 절대 삭제되지 않습니다.
- **로컬 자동수집**:
  - `LocalAccessibilityService`: 순수 읽기 전용(`canPerformGestures="false"`), 배민커넥트(`배달내역`)·쿠팡이츠(`내 수입`) 일별 건수·금액을 로컬 DB에 스마트 Upsert.
  - `LocalNotificationService`: 주유 결제 알림을 기기 내부에서 직접 파싱해 로컬 DB에 기록(오토바이 2만원 미만 / 자동차 전액 모드 전환, 은행 입출금 알림 제외).
- **로컬 데이터 백업 / 복원 (`BackupManager`)**:
  - **JSON 백업 내보내기 / 복원 (SAF)**: SHA-256 무결성 체크섬 검증 + **병합 복원** / **전체 덮어쓰기** 선택 지원.
  - **엑셀(CSV) 내보내기**: UTF-8 BOM 포함, 수식 주입(`=`,`+`,`-`,`@`) 방지 처리.
  - **자동 롤링 스냅샷**: 데이터 변경 시 앱 내부 `filesDir/auto_backups/`에 최근 7일치 자동 보관 및 원클릭 복원 지원.

## APK 빌드 방법
```bash
cd <project-root>/delivery-ledger-android
DOCKER_BUILDKIT=1 docker build \
  --secret id=keystore_pass,src=.keystore_pass \
  -t delivery-ledger-builder .
```
- 결과물: `out/delivery-ledger-local.apk` (`release.keystore`와 `.keystore_pass`는 `0600` 권한으로 로컬에만 보관하며 Git에 커밋하지 않음)

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 스택 통합 메모는 `../webmail/README.md`를 함께 참고한다. 비밀번호·시크릿·토큰 등 민감 정보는 절대 기록하지 않는다.

### [2027-01-02 #70] `v2.1.56` (`versionCode 70`) 퀵 오버레이에 `📷 단속` 후면카메라 제보 아이콘 및 ON/OFF 토글 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,MainActivity.kt}}`, `README.md`
- **내용**: `delivery-rider-android` `v1.7.57`과 동일 패리티로 퀵 오버레이(자유 배치·묶음 바 모두 지원)에 **`📷 단속`** 후면카메라 제보 아이콘(탭: 제보/측정 취소, 길게: 직전 제보 취소, 위치 저장/초기화) 및 설정 ON/OFF 토글(`show_camera`, 기본 ON)을 추가.

### [2027-01-02 #69] `v2.1.55` (`versionCode 69`) 연도별 조회(`◀ 📆 연도 ▶`) 및 기간 직접 선택(`🗓 기간 선택`) 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/ledger/{MainActivity.kt,LocalLedgerDb.kt}}`, `README.md`
- **내용**: `delivery-rider-android` `v1.7.56`과 동일 패리티로 홈 필터 바에 연도별 조회(`◀ | 📆 2027년 | ▶`)·기간 직접 선택(`🗓 기간 선택`, 시작/종료 달력 + 빠른 기간 프리셋)을 추가하고 연간 조회 시 전체 내역이 표시되도록 `LocalLedgerDb.listEarnings` 기본 상한을 `200→500`으로 확장.

### [2027-01-02 #68] `v2.1.54` (`versionCode 68`) 상단 운행 알림 배너에 오늘 총 금액 실시간 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,RideTrackerService.kt,LocalAccessibilityService.kt,FloatingHudService.kt}}`, `README.md`
- **내용**: `delivery-rider-android` `v1.7.55`와 동일 패리티로 `RideStateBus`에 오늘 총 수익(`todayTotalWon`)·건수(`todayDeliveries`) 상태를 추가하고, `RideTrackerService` 상단 운행 알림 배너에 **`총 XX,XXX원 · 상태 · 운행시간 · 주행거리`**(`BigTextStyle` 지원)를 표시. 운행 시작·단계 전환·15초 주기·배달 완료·로컬 DB 저장 시 `LocalLedgerDb.getSummary(today, today)`로 즉시 갱신.

### [2027-01-01 #67] `v2.1.53` (`versionCode 67`) 조리대기 5분 경과 시 3초 알림 팝업 자동 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,RideStateBus.kt,LocalAccessibilityService.kt,RideTrackerService.kt}}`, `README.md`
- **내용**:
  - `RideStateBus`에 건별 조리대기 카운터(`currentCookOrderElapsedSec`)와 5분(300초) 경과 1회 알림 상태(`cookWaitFiveMinAlerted`, 연속 픽업·상태 전환 시 자동 초기화)를 추가.
  - `RideTrackerService` 1초 타이머에서 조리대기가 5분에 도달하면 `DeliveryEventPopup.showCookWaitAlert()`로 **`[조리5분] ⏰ 조리대기 5분 경과`** 팝업(플랫폼·매장명·주문번호 포함)을 3초 동안 띄웠다가 자동 닫힘(`계속표시` 설정과 무관하게 3초 후 자동 종료, 화면 꺼짐 시 화면을 켠 직후 표시).

### [2027-01-01 #66] `v2.1.52` (`versionCode 66`) 배달 중 추가 수락 콜 제시금액 합산 누락 및 건수 불일치 오경보 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,LocalAccessibilityService.kt}}`, `README.md`
- **원인**: 배달 진행 중 쿠팡 상단 미니 콜 배너(`X,XXX원 | X.Xkm 주문 N건`) 포맷이 `extractOfferFeeAndOrders`의 줄 끝 앵커(`^...원$`) 및 `stopIdx` 조기 중단에 걸려 파싱되지 않고, 단독 `수락`/`추가 수락` 클릭·배달 추가 토스트·중간 합류 대기 시간(20초 만료)에서 추가 콜 제시금액이 누락됨. 또한 사이클 완료 시 `expectedOrders`(2건)와 실제 완료 건수(3건)를 대조하지 않아 2건 제시액 vs 3건 합계를 비교하며 거짓 금액차이 경보가 발생함.
- **내용**:
  - 쿠팡 배달중 상단 미니 배너(`COUPANG_INLINE_OFFER_REGEX`) 실시간 캐싱, `extractOfferFeeAndOrders` 파이프(`|`) 한 줄 제안 파싱, `수락`·`추가수락`·`경로에추가`·`즉시배정` 클릭 및 `"주문이 추가"`/`"배달이 추가"`/`"추가 배정"` 자동 확정(대기 윈도우 45초 확장) 추가.
  - `RideStateBus`에 `lastCompletedCycleExpectedOrders` 일치 검증(`ordersMatched`)을 추가해 미수집 추가 콜이 합류한 사이클에서 건수가 다른 제시액과 비교하는 오경보를 원천 차단.

### [2027-01-01 #65] `v2.1.51` (`versionCode 65`) 배민 새 날 어제 캐시 `오늘 수입` 가짜 1건 기록 차단 및 연도 경계 미래 날짜 방지
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt}`, `README.md`
- **원인**: 새 날(06:00 이후) 배민커넥트 첫 실행 시 지도 하단 `오늘 수입`이 `0원`으로 갱신되기 전 잠깐 노출되는 어제 캐시 금액을 `cacheBaeminMapTodayIncome → syncBaeminFromMapTodayIncome`이 즉시 오늘 `1건`으로 저장하고, `0원` 감지 시 스캔 루프가 즉시 종료되지 않는 허점이 있었음. 또한 `inferYear`가 `today.plusDays(7)`까지 당해연도로 허용해 연초 과거 내역이 미래 날짜로 잡힐 수 있었음.
- **내용**:
  - `오늘 수입`이 `0원`일 때 즉시 스캔 종료 및 당일 0원 확인 플래그(`baeminMapZeroSeenDate`) 기록, 프로모션/등급 문구 경계 강화.
  - 당일 `0원` 확인·배민 완료 이력이 없을 때는 어제 금액과 동일한 캐시 값을 즉시 무시하고, 새 비제로 금액도 3초 이상 유지될 때만(`>= 1,000원`) 반영하도록 차단.
  - `inferYear` 미래 허용 기준을 `today.plusDays(7)`에서 `today`로 조여 미래 날짜 오기입 방지.

### [2026-12-31 #64] `v2.1.50` (`versionCode 64`) 연속 후속콜 뒤 지도 복귀 시 배달료·사이클 합계 뻥튀기 및 다중 운행 사이클 키 충돌 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt}`, `README.md`
- **원인**: 연속 후속콜을 수행하는 동안 대기 지도 화면을 거치지 않아 `lastCoupangTodayMapPay` / `lastBaeminTodayMapPay` 기준값이 오래된 상태로 남고, 마지막 건 완료 후 지도로 복귀할 때 지도 증가분(`pay - prevSameDayPay`)에 이전 완료 배너 건들의 금액이 통째로 합산되어 단일 배달료·사이클 합계가 크게 부풀려짐. 또한 같은 날 오전/오후 2회 이상 운행 시 `event_key`(`cycle|날짜|순번`)가 충돌해 이전 세션 사이클 행이 덮어써짐.
- **내용**:
  - 플랫폼별 지도 기준선 이후 배너 집계 누적액(`coupangKnownFeeSumSinceMap`·`baeminKnownFeeSumSinceMap`)과 미확정 건수(`*UnpricedSinceMap`)를 추적해 `pay - (prevSameDayPay + knownSinceMap)` 순수 차액만 계산하고, 미확정 1건 이하·`1,000~25,000원` 범위일 때만 지도 차액을 단건 배달료로 반영(배민 앱 재시작 직후 구 기준선 보호 포함).
  - `cycle`·`deliver`·`mismatch` `event_key`에 운행 시작시각(`startedAtText`)을 포함해 하루 다중 운행 세션 간 덮어쓰기 차단.

### [2026-12-31 #63] `v2.1.49` (`versionCode 63`) 사이클 완료 시 누적 조리대기 시간 계산·팝업·로그 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,LocalLedgerDb.kt,MainActivity.kt}}`, `README.md`
- **내용**:
  - `RideStateBus`에 `cycleStartWaitCookSec`·`cycleLoggedCookWaitSec` 및 `recordPickupCookWaitForCycle()`을 추가해 사이클 시작~완료 구간의 누적 조리대기 시간(`cycleCookWaitSec`, 묶음·중간 픽업 합류·후속 콜 앵커링·수동 전환 포함)을 정확히 집계.
  - `DeliveryEventPopup` 사이클 카드에 **`🍳 조리대기 X분 Y초 · 운행 X분 Y초`**(대기 0초 시 `🍳 조리대기 0초 (바로 픽업)`, 진행 중 누적 조리대기 포함) 스트립을 추가하고, 지연 배달료 업그레이드 팝업·`logCycleCompleted`·`LocalLedgerDb` `cook_wait_sec`·`로그` 탭 및 CSV 내보내기까지 일관 반영.

### [2026-12-31 #62] `v2.1.48` (`versionCode 62`) 휴식(`PAUSED`) 전환 시 퀵 오버레이·미니 HUD 자동 숨김 및 복귀 시 자동 재표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,RideTrackerService.kt,LocalAccessibilityService.kt,FloatingHudService.kt,MainActivity.kt}}`, `README.md`
- **내용**:
  - `QuickOverlayService`에 **`⏸ 휴식 시 퀵 오버레이 자동 숨김`**(기본 ON)과 **`⏸ 휴식 시 미니 HUD도 함께 숨김`**(선택 ON/OFF) 옵션을 추가(`showQuickOverlaySettingsDialog()`에서 실시간 전환 가능).
  - 앱 또는 미니 HUD에서 `휴식`을 누르면 `ACTION_SET_PHASE` 직후 퀵 오버레이(쿠팡·배민·볼륨·추가 앱 버블)가 즉시 숨겨지고, `콜대기`·`조리대기`·`배달중`으로 복귀하거나 쿠팡/배민 버튼 클릭으로 자동 재개(`LocalAccessibilityService`)되면 오버레이가 원래 위치 그대로 자동 복원됨.

### [2026-12-30 #61] `v2.1.47` (`versionCode 61`) 2건 이상 묶음배달 1건 사이클 조기종료 및 제시금액 오경보 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,LocalAccessibilityService.kt}}`, `README.md`
- **내용**: `delivery-rider-android` `v1.7.48`과 동일 패리티로 `RideStateBus`에 `cycleExpectedOrders`·`AcceptedOfferFee(platform, totalOrders)`·`hasRemainingSamePlatformOrder()`·`recordSilentPickupStateLocked()`를 추가해 2건 이상 묶음 콜(`픽업1→배달1→픽업2→배달2` 교차 동선 및 같은 매장 연속 픽업 누락)의 1건 조기 완료·금액 차이 오경보를 해결하고, 쿠팡 `배달 완료` 클릭 시 잔여 묶음 주문 보호 및 다건 제안 건수 파싱을 확장.

### [2026-12-30 #60] `v2.1.46` (`versionCode 60`) `📷 단속제보` 설정 오열림 수정 및 30초 GPS 진행방향 자동계산 등록
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RearCameraNavEngine.kt,RideTrackerService.kt,FloatingHudService.kt,MainActivity.kt}}`, `README.md`
- **내용**:
  - 비운행·GPS 미수신 상태에서 홈 **`📷 단속제보`** 버튼을 누르면 설정 대화상자(`showCameraHubDialog`)가 열리던 문제를 수정해 **언제나 즉시 단속제보를 수행**하도록 분리(길게 누르기=최근 제보 취소/목록 보기, 후면단속 설정은 `⚙️ 설정` 탭 전담).
  - `RearCameraNavEngine`에 정차 시에도 초기화되지 않는 **35초 GPS 원본 이력 버퍼(`history30s`)**와 정차 흔들림(`<5m`)·교차로 회전(`>35°`)을 분리해 단속 지점 도로의 실제 진행 방향(후면카메라 단속 방향)을 원형 벡터 평균으로 계산하는 `estimateTravelHeading()` 추가.
  - `RideTrackerService`: 운행 중 직전 30초 궤적(`≥18m`)이 있으면 즉시 자동 방향으로 등록하고, 비운행·정차 중 제보 시에는 현재 좌표를 앵커로 고정한 뒤 **최대 30초간 GPS를 수집**(`📡 측정 30초` 카운트다운, 6초+35m 직진 또는 코너 직전 18m 확보 시 조기 확정)해 진행 방향을 자동 계산·등록 후 임시 GPS를 자동 종료(미니 HUD `📷` 버튼 포함).

### [2026-12-29 #59] `v2.1.45` (`versionCode 59`) 콜·픽업·완료·사이클 전용 분석 로그 개편 (노이즈·`ok` 제거, 가격·효율 집계)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalLedgerDb.kt,LocalAccessibilityService.kt,BackupManager.kt,MainActivity.kt}}`, `README.md`
- **내용**:
  - `LocalLedgerDb` `DB_VERSION` `5 → 6`: `activity_logs`에 `fee_won`, `expected_fee_won`, `cook_wait_sec`, `order_code`, `store_name`, `event_key` 컬럼 및 `event_key` 제자리 Upsert 추가, 업그레이드 시 `운행상태`·`배달화면`·`미션화면` 노이즈 행 정리 및 기존 `사이클` 금액 자동 백필.
  - `LocalAccessibilityService`: 불필요한 `운행상태` DB 기록 중단(진단 모드 덤프만 유지), `콜수락`·`픽업`(이동거리·이동시간·조리대기)·`완료`(건별 거리·시간·가격, 지연 배달료 수신 시 `event_key` 제자리 갱신)·`사이클`(합계·제시금액 제자리 갱신)만 구조화 기록.
  - `MainActivity` `로그` 탭 및 `BackupManager`: `OK` 표시 제거, 필터(`전체 / 🔄사이클 / ✅완료 / 🍳픽업 / 📞콜`), 요약 카드(사이클 합계·km당 단가·환산 시급·평균 조리대기), 21컬럼 분석용 CSV 내보내기 적용.

### [2026-12-29 #58] `v2.1.44` (`versionCode 58`) 사이클 제시 금액 vs 실정산 합계 불일치 감지 · `삐용삐용삐용` 사이렌 경고음
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}}`
- **내용**:
  - 배민(`총 합계`·`배달료`, `2건 모두 수락` 포함)·쿠팡(`즉시배정` 상단 합계·`수락 후 경로 변경` 중간 추가 콜, `주문 상세` 진입 시 캐시 유지) 콜 제안 금액을 수락 시 자동 기록(`extractOfferFeeAndOrders`).
  - 중간 추가 콜 처리(`deferredOfferFees`): 보유 주문 완료 전 픽업 합류 시 현재 사이클 예상 합계에 자동 합산, 앞 건 모두 완료 후 진행되는 후속 콜은 다음 사이클 예상 합계로 자동 이관(주문 취소 시 오경보 차단).
  - 사이클 완료 시 모든 건의 실제 배달료(지연 업그레이드 포함) 합계와 제시 합계가 다르면 `AudioTrack` PCM 3연속 **`삐용삐용삐용`** 경고음 재생 + 팝업 차액 강조 배너(`🚨 금액 차이 ±X,XXX원 (제시 → 실정산)`) + `금액차이` 활동 로그 기록. 차이가 없으면 기존과 동일하게 일반 팝업 표시.

### [2026-12-29 #57] `v2.1.43` (`versionCode 57`) 배달 완료 팝업 사이클 박스 확대·거리/시간 색상 강조 및 사이클 합계 금액 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}}`
- **내용**:
  - `DeliveryEventPopup`의 사이클 영역을 2행 확대 카드 박스로 개편: 1행 제목(`14dp`) + 우측 **`합계 X,XXX원`** 골드 배지(`15dp`), 2행 **거리(하늘색 `#38BDF8`, `17dp` 굵게) · 시간(주황색 `#FDBA74`, `17dp` 굵게)** + 우측 `다음 콜 ▶` 칩.
  - `RideStateBus`에 `recordDeliveryFeeForCycle` / `getCycleFeeWon` 추가: 다건 사이클 배달료 합산 및 배달료 지연 업그레이드(`DELIVER_UPGRADE` · 쿠팡/배민 지도 수입 차분) 시에도 완료된 직전 사이클 합계 금액에 정확히 합산·갱신.

### [2026-12-29 #56] `v2.1.42` (`versionCode 56`) 활동 로그 · 사이클 분석 확장 (3,000건 보관 · 카테고리 필터 · 분석용 CSV 내보내기)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalLedgerDb.kt,LocalAccessibilityService.kt,BackupManager.kt,MainActivity.kt}}`
- **내용**:
  - `LocalLedgerDb` `DB_VERSION 4 → 5`: `activity_logs`에 구조화 컬럼(`platform`, `cycle_seq`, `cycle_orders`, `cycle_distance_km`, `cycle_duration_sec`, `start_clock`, `end_clock`, `next_anchored`)을 추가하고 보관 한도를 80건 → **3,000건**으로 확장.
  - `로그` 탭에 기간 필터 연동, **🔄 사이클 분석 요약 카드**(완료 사이클·평균 건수·평균 거리·평균 소요시간·건당 평균 시간), 카테고리 필터 칩(`전체 / 🔄 사이클 / 🛵 운행 / 📱 수익·주유`), **`📝 메모 기록`**, **`📤 분석용 CSV 저장`**(UTF-8 BOM), 개별 로그 상세/삭제를 추가.

### [2026-12-29 #55] `v2.1.41` (`versionCode 55`) 단속 DB·CSV 메뉴 중복 정리, 로컬 DB 중복 자동 제거 및 경고 거리 `100m` 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/ledger/{MainActivity.kt,LocalLedgerDb.kt,RearCameraNavEngine.kt}}`
- **내용**:
  - `📷 단속 DB · CSV · 음성` 메뉴(`showCameraHubDialog`)에서 상위 `⚙️ 설정` 화면과 중복되던 5개 버튼(퀵 오버레이·HUD 투명도·팝업 시간·후면/배달 팝업 미리보기)을 제거해 후면단속 DB·CSV·음성 설정만 깔끔하게 표시.
  - `LocalLedgerDb.deduplicateRearCameras()` 추가 및 동기화/지점 목록 진입 시 자동 실행(35m 이내 동일/공백 방향 및 55m 이내 동일 도로명·방향 중복 제거, 반대 방향 단속 쌍 보존).
  - 후면단속 경고 거리 순환에 **`100m`** 추가(`100 / 200 / 300 / 500m`) 및 `RearCameraNavEngine`에서 `100m` 설정 시 속도 가변 반경에 덮어쓰이지 않고 100m 이내에서 정확히 1차 경고(근접 과속 2차 경고는 65m 이내·3초 간격 분리)하도록 개선.

### [2026-12-29 #54] `v2.1.40` (`versionCode 54`) 콜 시작→픽업(중간 합류)→완료 사이클 추적 및 후속 콜 시작점 앵커링
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}}`
- **내용**: 단건·중간 픽업 합류(묶음/배민·쿠팡 동시)·후속 콜을 구분해 사이클별 건수·주행거리·소요시간을 자동 계산하고 배달 완료 팝업 및 활동 로그에 표시.
  - 중간 픽업 합류: 보유 주문이 남아 있는 상태에서 추가 픽업 시 최초 콜 시작점(`cycleStartKm`/`DurationSec`)을 유지한 채 건수에 합산, 보유 주문이 0건이 될 때 N건 사이클로 완료 집계(진행 중에는 `⏳ 사이클 진행중 · X건 완료 (Y건 남음)` 표시).
  - 후속 콜 앵커링: 앞 보유 건이 모두 완료된 시점에 후속 콜이 대기 중이면 앞 사이클을 완료 처리(`🔄 사이클 #N 완료 (K건) · X.Xkm · XX분 · 다음 콜 시작`)함과 동시에 방금 모두 완료한 지점/시각을 다음 사이클 시작점으로 자동 설정.
  - 완료된 사이클마다 로컬 `activity_logs`(`사이클`)에 시각 범위·건수·거리·시간 기록 및 배달료 지연 업그레이드 시 사이클 배너 유지.

### [2026-12-29 #53] `v2.1.39` (`versionCode 53`) 내비게이션형 후면단속 정밀 감지 엔진(`RearCameraNavEngine`) 전면 도입
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RearCameraNavEngine.kt,RideTrackerService.kt,MainActivity.kt}}`
- **내용**: 반대차선·교차로·평행 측도 오알림을 원천 차단하기 위해 내비게이션(TMap·카카오내비) 방식의 5중 검증 엔진 `RearCameraNavEngine`을 신규 구현.
  1) GPS 이동 궤적(Breadcrumb Trail) + 45° 이상 회전/유턴 즉시 스냅(Turn-Snap), 2) 정차(≥4초) 후 재출발 시 12m 실제 변위 확증 전 알림 보류, 3) GPS 베어링 vs 물리 변위 교차 검증(지하차도 180° 스파이크 차단), 4) 카메라 도로 축 수직 이격(`camCrossTrack` ≤22~36m) + 방위각 일치(≤30°) + 주행 CPA(≤24~30m) + 우측통행 편향 이중 투영, 5) 다중 프레임 단조 접근 확증(≥2~3프레임·≥10~22m). GPS 폴링 `1초/5m` 상향 및 수동 등록 시 단속 방향 선택 스피너 추가.

### [2026-12-29 #52] `v2.1.38` (`versionCode 52`) 팝업 계속 표시(유지) 설정 및 즉시 닫기 `확인` 버튼 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,MainActivity.kt}}`
- **내용**: 픽업·배달완료(`DeliveryEventPopup`) 및 후면단속(`CameraAlertPopup`) 팝업에 `FLAG_NOT_TOUCH_MODAL`을 적용하고 우측 **`확인`** 버튼을 추가해, 타이머(2~10초) 동작 중이라도 `확인`을 누르면 즉시 닫히도록 개선(팝업 바깥 영역 터치는 기존처럼 배달앱으로 그대로 통과). `⏱ 팝업 시간·투명도 설정`에 **📌 확인 누를 때까지 팝업 계속 표시** 스위치와 `계속` 프리셋을 추가해 자동 닫힘 없이 유지 가능.

### [2026-12-29 #51] `v2.1.37` (`versionCode 51`) 팝업 B안(좌우 2칸 비교형) 개편 및 주문번호별 픽업→완료 거리·시간 추적
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}}`
- **내용**: 픽업·배달완료 팝업을 **B안(상단 우측 주문번호 칩 `#2771KD`/`#6DW1` + 중간 좌우 2칸 비교 카드)**으로 개편. 좌측 칸은 기존 구간별 GPS 거리·순수 이동시간(`콜→픽업`·`픽업→픽업`·`픽업→배달`·`배달→배달`)을 유지하고, 우측 칸은 기존 배치 총거리 대신 **주문번호별 독립 추적(`RideStateBus.trackedOrders`)**으로 픽업 시 `접수→픽업`, 배달완료 시 **`픽업→완료` 실배달 거리·소요시간**을 표시(주문번호 미감지 시 기존 총거리 자동 폴백). 다건 완료 배너·지도 수입 증가 업그레이드 경로 및 미리보기에도 주문번호 표시 연동.

### [2026-12-27 #50] `v2.1.36` (`versionCode 50`) 퀵 오버레이 다른 앱 자유 추가·검색 선택 목록 지원 (최대 8개)
- **변경 파일**: `app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,MainActivity.kt}}`
- **내용**: `AndroidManifest.xml` `<queries>`에 `MAIN/LAUNCHER` 인텐트 쿼리를 추가해 설치된 모든 앱(티맵·카카오내비·네이버지도·계산기·전화 등)을 검색·선택(최대 8개, 추천 앱 상단 정렬, 실제 앱 아이콘 표시)하여 퀵 오버레이에 자유 추가/삭제 가능. 자유 배치(개별 드래그 위치 저장)와 묶음 바(7개 이상 시 자동 2열 컴팩트 그리드) 양쪽 모두 지원.

### [2026-12-27 #49] `v2.1.35` (`versionCode 49`) 전용 `⚙️ 설정` 화면 신설 및 테두리 카드 정리
- **변경 파일**: `app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/ledger/MainActivity.kt}`
- **내용**: 기존에 길게 누르기·대시보드 여기저기 흩어져 있던 설정을 한곳에 모아 상단 우측 `⚙️ 설정` 버튼으로 진입하는 전용 `settingsSection` 화면 신설. 6개 테두리 카드(🎛 퀵 오버레이 / ⏱ 알림 팝업·🪟 HUD / 📷 후면단속 / 📱 자동수집 / 💰 세금·목표·백업 / 🔄 앱 업데이트·계정)와 내부 구분선으로 모든 설정에 원탭 접근 및 뒤로가기 복귀 지원.

### [2026-12-27 #48] `v2.1.34` (`versionCode 48`) 퀵 오버레이 쿠팡·배민 아이콘 전체화면 확대 긴급 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/QuickOverlayService.kt}`
- **내용**: `FrameLayout` 내부 `ImageView`/`ringOverlay`의 `MATCH_PARENT`가 `WindowManager.LayoutParams(WRAP_CONTENT)`와 결합해 쿠팡·배민 버튼이 화면 전체 크기로 팽창하던 버그를 수정. 내부 자식 뷰 모두 명시적 `sizePx × sizePx` 픽셀 레이아웃 + 자유 배치 창에 `exactWindowSize = true` 적용으로 정확한 정원(`40~68dp`) 크기로 고정.

### [2026-12-27 #47] `v2.1.33` (`versionCode 47`) 쿠팡이츠·배민커넥트 원탭 전환 + 볼륨 조절(+/-) 퀵 오버레이 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/ledger/{QuickOverlayService.kt,MainActivity.kt,RideTrackerService.kt,LocalAccessibilityService.kt}}`
- **내용**: 별도 오버레이 앱 없이 우리 앱 안에서 쿠팡이츠 배달파트너·배민커넥트(실제 앱 아이콘 로드, Android 11+ `<queries>` 선언) 원탭 전환 및 `AudioManager` 볼륨 조절(`+`/`−`) 플로팅 버튼을 띄우는 `QuickOverlayService` 구현. **자유 배치(개별 드래그)**와 **묶음 바(일괄 드래그)** 양쪽 레이아웃, **운행 중 자동 / 항상 표시(상시)** 전환, 버튼별 ON/OFF, 볼륨 스트림(미디어/벨소리/알림음), 크기(`40~68dp`)·불투명도(`25~100%`) 실시간 슬라이더, 위치 잠금 및 위치 초기화 옵션을 `🎛 퀵 오버레이` 설정 창에 제공(기본 꺼짐으로 두 앱 동시 설치 시 중복 방지).

### [2026-12-27 #46] `v2.1.32` (`versionCode 46`) 픽업·배달완료 팝업 기본 5초 연장 및 시간·투명도 슬라이더 설정 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}}`
- **내용**: 픽업·배달완료 팝업 기본 노출 시간을 `5초`로 늘리고, `후면단속 · HUD · 팝업 설정` 메뉴에 **⏱ 팝업 시간·투명도 설정** 다이얼로그를 추가. 표시 시간(`2~10초`, 프리셋 `3/5/7/10초`)과 팝업 불투명도(`30~100%`, 기본 `95%`, 프리셋 `40/60/80/100%`, 실시간 반영 및 다이얼로그 내 즉시 미리보기)를 슬라이더로 자유롭게 조절 가능하며, 불투명도 설정은 후면단속 경고 팝업에도 함께 적용.

### [2026-12-27 #45] `v2.1.31` (`versionCode 45`) 구간별 이동시간·총 소요시간 표시 및 4단 팝업 레이아웃 확장
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}}`
- **내용**: `RideStateBus.tickOneSecond()`에서 배치 전체 소요시간(`batchElapsedSec`)과 구간 순수 이동시간(`batchLegMoveSec`, 조리대기 중 실제 주행 시 `>=6km/h` 보정 포함)을 초 단위로 추적해 픽업·배달완료 팝업에 구간 거리와 이동시간을 함께 표시(`📍 콜→픽업 1.2km · 이동 4분 10초`, `📍 픽업→배달 2.5km · 이동 6분 20초`). 누적/총 거리·총 소요시간은 별도 요약 행(`⏱ 누적 ...` / `🏁 N건 총 ...`)으로 분리하고, 팝업 카드 폭(`최대 440dp`)·최소 높이(`112dp/94dp/76dp`)·배지(`52dp`)·노출시간(`4.2초`)을 넉넉하게 확장.

### [2026-12-27 #44] `v2.1.30` (`versionCode 44`) 픽업·배달완료 구간별 GPS 주행거리 표시(콜→픽업 · 픽업→픽업 · 픽업→배달 · 배달→배달)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}}`
- **내용**: 단건·다건(묶음/연속 배차) 전 구간에서 이전 마일스톤(콜 수락 / 직전 픽업지 / 직전 배달지) 기준 GPS 구간 거리를 계산해 픽업 완료 팝업(`📍 콜→픽업 X.Xkm`, 다건 연속 픽업 `📍 픽업→픽업 X.Xkm (누적 Y.Ykm)`, 배달 후 추가 픽업 `📍 배달→픽업 X.Xkm (누적 Y.Ykm)`)과 배달 완료 팝업(단건 `📍 픽업→배달 X.Xkm (총 Y.Ykm)`, 다건 중간 `📍 픽업→배달 X.Xkm (누적 Y.Ykm)`, 다건 최종 `📍 배달→배달 X.Xkm · N건 총 Y.Ykm`)에 표시. `DELIVER_UPGRADE`/지도 수입 보강 팝업 및 수동 전환에서도 구간 거리를 유지하고, 팝업 미리보기에서 3단계(콜→픽업 · 픽업→픽업 · 픽업→배달) 시퀀스를 확인할 수 있도록 갱신.

### [2026-12-27 #43] `v2.1.29` (`versionCode 43`) 픽업·배달완료·단속카메라 팝업 박스 확장 및 글자 잘림 해소
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt}}`
- **내용**: 기존 `WRAP_CONTENT` + `maxWidth=275dp` + `maxLines=1` + 시스템 `sp` 배율 조합에서 3줄 완료 팝업 박스가 좁아 글자가 잘리거나 안 보이던 문제를 수정. 화면 폭 기준 넉넉한 카드 너비(`screenW - 20dp`, `300~420dp`) + 텍스트 컬럼 `weight=1f` + `MATCH_PARENT`/`maxLines=2` + `COMPLEX_UNIT_DIP` 폰트 크기·여백 확장으로 큰 글꼴 설정에서도 제목·주행거리·상호명이 잘림 없이 선명하게 보이도록 개선.

### [2026-12-27 #42] `v2.1.28` (`versionCode 42`) 배달 수락~최종 완료 주행거리 자동 계산 및 완료 팝업 표시 (단건·다건 묶음 지원)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,DeliveryEventPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}}`
- **내용**:
  - **배차 수락~최종 완료 GPS 주행거리 추적**: `RideStateBus`에 배치 시작 누적거리(`batchStartDistanceKm`)·배치 완료 건수(`batchCompletedOrders`)를 추가해 `주문 수락`/`배차수락` 클릭(`markCallAccepted`) 또는 `콜대기 → 배달중/조리대기` 진입 시점부터 누적 GPS 거리를 기록.
  - **2건 이상 동시/묶음배달 최종 종료 시 합산 표시**: 중간 건 완료(`다음 배달 시작하기`/`배달 이어서 하기`, `DELIVERING` 유지)에서는 거리를 리셋하지 않고 이어서 누적하며, **마지막 건 종료(`WAIT_CALL` 복귀)** 팝업에만 `📍 2건 주행 X.Xkm · 오늘 N건 완료` (단건은 `📍 주행 X.Xkm · 오늘 N건 완료`) 강조 줄로 표시(배너/지도 금액 업그레이드 팝업에서도 유지).
  - 수락 실패 후 12초 이상 콜대기 유지 시 `clearStaleUnstartedBatch`로 미시작 배치를 정리하고, 미리보기 버튼에도 2건 주행거리 예시(`3.8km`)를 반영.

### [2026-12-26 #41] `v2.1.27` (`versionCode 41`) 앱 복귀 직후 기본 대기 지도 순간 노출로 인한 가짜 배달완료 원천 차단 & 상호명 `'원'` 오필터 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt}`
- **원인 및 수정**:
  - **복귀 직후 기본 대기 지도 가짜 완료 원천 차단**: 쿠팡 복귀 시 `지도/NAVER/오프라인` 스켈레톤 직후 ~1초간 잠깐 기본 대기 지도(`온라인 상태입니다`/`대기 주문 탭`)가 떴다가 활성 주문으로 복구되는 순간에도 `isWaitingScreen`이 즉시 `배달 완료(0원)`를 띄우던 문제를 수정. ① `오프라인` 스켈레톤 직후 4.5초 가드 및 연속 8초 유지 디바운스 적용 ② `isWaitingScreen` 폴백에서는 **최근 2분 이내 실제 촬영·전달 제출 화면(`배달 완료 사진`/`밀어서 배달 완료`/`촬영`/`직접 전달했나요`) 또는 지도 수입(`￦`/`오늘 수입`) 증가 근거가 있을 때만** 완료 카운트·팝업 발동(근거 없이 대기 화면만 보이면 절대 가짜 완료 미발동).
  - **상호명 파서 수정**: `extractStoreName`이 `cand.contains("원")`으로 금액을 거르면서 이름에 `'원'`이 들어간 매장명까지 건너뛰어 `"주문 번호"`가 매장명으로 들어가던 버그를 `WON_REGEX`(숫자+원) 및 UI 라벨 제외로 수정.

### [2026-12-26 #40] `v2.1.26` (`versionCode 40`) 쿠팡 앱 복귀 순간 `오프라인` 스켈레톤 가짜 배달완료·취소 알림 오인식·다건 픽업 중복 원천 차단
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideStateBus.kt,LocalAccessibilityService.kt,DeliveryEventPopup.kt}}`
- **원인 및 수정**:
  - **앱 전환 복귀 시 반복 가짜 배달완료 차단**: 다른 앱을 보고 쿠팡으로 돌아올 때 ~0.5초간 표시되는 빈 지도/오프라인 스켈레톤(`지도 / NAVER / 오프라인`)이 `isWaitingScreen`으로 오판되어 매 복귀마다 가짜 `배달 완료 (0원)` 팝업·완료 건수 부풀림·조리대기 타이머 초기화가 발생하던 문제를 수정. `오프라인` 단독 조건을 제거하고 스켈레톤·네트워크 일시 오류 팝업을 선제 무시(실제 오프라인 화면은 `배달을 시작해보세요`/`대기 주문 탭`으로 정상 감지).
  - **주문 취소 안내 오인식 차단**: `"현재 주문이 취소되었습니다 / 보상금 지급, 배달 완료율 영향 없음"` 알림창이 `배달완료` 포함 문구 때문에 `DELIVER_COMPLETE`로 오인되어 가짜 `픽업 완료(0초)` 및 `pickedUp=true` 오염을 일으키던 문제를 차단(`isCancelNotice` 선제 처리 및 `classifyCtaText`에서 `완료율`·`보상금`·`영향`·`취소`·`인증사진` 제외).
  - **픽업 완료 주문 중복 방지 및 다건 다음 픽업 상태 초기화**: `pickedUpOrderKeys`로 이미 픽업한 주문의 `0초` 재팝업을 막고, 다건 배달 완료 후 다음 신규 픽업 매장으로 이동할 때 `RideStateBus.markHeadingToStore`로 픽업 플래그를 초기화.
  - **진단/팝업 구분 개선**: 팝업·덤프에 `[로컬]` 태그를 추가하고 `더 넓은 지역에서 찾는 중`·`신규배차를 켜고 배달을 시작하세요` 반복 덤프를 60초 1회로 억제.

### [2026-12-26 #39] `v2.1.25` (`versionCode 39`) 쿠팡 신규주문 OFF 토스트(`남은 배달 완료 후 운행을 종료합니다.`) 픽업 오인식 차단
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt}`
- **원인 및 수정**: 쿠팡 매장 이동 중 신규 주문을 끄면 하단에 뜨는 스낵바 문구 `"남은 배달 완료 후 운행을 종료합니다."`가 `classifyCtaText`에서 `배달완료` 포함으로 `DELIVER_COMPLETE` CTA로 오인되어 가짜 `픽업 완료 (0초)` 팝업이 뜨던 문제를 수정. `classifyCtaText`에서 서술형 안내 토스트(`남은배달`, `운행`, `종료`, `합니다`, `습니다`, `그만`)를 원천 제외하고, 쿠팡 `픽업` 화면(`고객님께 배달중` 미포함)에서는 `DELIVER_COMPLETE` 진입을 이중 차단.

### [2026-12-25 #38] `v2.1.24` (`versionCode 38`) 후면카메라 알림 사각지대 해소 & 바로 픽업 팝업 보강
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{RideTrackerService.kt,LocalAccessibilityService.kt,LocalLedgerDb.kt}}`
- **원인 및 수정**:
  - **후면카메라 알림 미발동 해소**: ① 신호대기 30초 초과 시 주행 방위각(`heading`)이 소멸하던 제한을 **180초(3분)**로 연장하고 8m/8km/h부터 빠르게 복구 ② 교차로 회전 직후 90m 이내 사각지대를 없애기 위해 1차 예고 구간을 **`30~effectiveRadiusM`**으로 확장(120초 쿨다운 유지) ③ 지하차도·커브 구간 GPS 오차 대응(`accuracy <= 75m`, `relAngle <= 48°`, `camBearing <= 65°`, `speed >= 6km/h`) 및 `[POPUP] CAM` 진단 로그 추가 ④ 반대 방향 카메라가 좌표 근접으로 누락되지 않도록 공유 동기화 중복 기준을 동일 방향·22m로 정교화.
  - **바로 픽업 팝업 보강**: 매장에 도착해 조리대기(`WAIT_COOK`)를 거치지 않고 곧장 픽업 완료(`DELIVERING` 미픽업 → `고객님께 배달중`/`전달지로 이동해주세요`)한 경우에도 `"픽업 완료 · 바로 픽업"` 3초 팝업이 정상 표시되도록 `allowPickupPopup` 허용.

### [2026-12-25 #37] `v2.1.23` (`versionCode 37`) 픽업·배달완료·단속카메라 팝업 미표시 근본 수정 (`TYPE_ACCESSIBILITY_OVERLAY`)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,LocalAccessibilityService.kt,MainActivity.kt}}`
- **원인 및 수정**:
  - **Android 12+ 오버레이 숨김 및 비시각적 컨텍스트 해결**: 기존 `applicationContext` + `TYPE_APPLICATION_OVERLAY` 조합이 배달앱의 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS` 보호 화면이나 비시각적 컨텍스트에서 묵묵히 숨겨지거나 실패해도 `shown=true`를 먼저 반환하던 문제를 해결. `AccessibilityService` 연결 시 **`TYPE_ACCESSIBILITY_OVERLAY`**를 최우선 사용하고 미연결 시 Android 11+ `createWindowContext` 기반 `TYPE_APPLICATION_OVERLAY`로 폴백하며, 추가·제거 시 동일 `WindowManager` 인스턴스를 사용.
  - **`alpha=0f` 투명 고착 제거**: 루트 오버레이 뷰의 `alpha=0f` 사전 애니메이션을 제거하고 즉시 `alpha=1f` + 네이티브 `Animation_Toast`(3.5초)로 표시, 메인 스레드 동기 실행으로 실제 `wm.addView` 성공 여부와 상세 결과(`ok:a11y` / `ok:overlay` / `fail:...`)를 `[POPUP]` 덤프 및 미리보기에 정확히 기록.
  - **배민 마이페이지 반복 덤프 억제**: 배너 슬라이드(1/4~4/4)로 동일 일자 파싱 덤프가 3.5초마다 쌓이던 문제를 60초당 1회로 억제.

### [2026-12-25 #36] `v2.1.22` (`versionCode 36`) 배민 수익 파밍·비운행 화면 보호·2단계 전달완료·2콜 개별 조리대기 전면 보강
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{LocalAccessibilityService.kt,LocalLedgerDb.kt}}`
- **원인 및 수정**:
  - **배민 `배달내역` 오인식 차단**: 과거 완료 주문 행마다 클릭 가능한 `전달완료` 배지가 CTA로 잡혀 비운행 보호(`ctas.isEmpty()`)가 뚫리던 문제를 `isStrictNonRideScreen`으로 `ctas` 유무와 무관하게 최우선 차단(버튼 클릭 감지 포함).
  - **배민 `마이페이지` 날짜·누락 수정**: 배민 운행일 06:00 경계(`baeminBusinessDate`), 마이페이지 탭 클릭 550ms 레이스 가드, 직전 `배달내역` 명시 날짜·지도 `오늘 수입` 교차검증 및 기본 `오늘` 탭 안전 처리로 누락·날짜 꼬임 제거.
  - **배민 실시간 수익 자동 보강**: `배달완료/배달료` 결과 배너와 지도 `오늘 수입` 증가분에서 당일 배민 수익을 실시간 자동 저장하고, 추후 `배달내역`/`마이페이지` 공식 합계로 안전하게 업그레이드(`LocalLedgerDb.upsertScreenSync` 임시 메모 자동 승격).
  - **배민 2단계 `전달 완료` 및 시트 접힘·2콜 조리대기 개선**: 배민 지도 1차 `전달 완료` 클릭에서는 확인 팝업 대기로 유지하고 2차 확인/결과 배너(`배달 이어서 하기` 포함)에서 금액과 함께 확정(1.8초 폴백), 시트 접힘 주문 전환 감지, 2콜 개별 주문 조리대기(`cookWaitEnteredAtMs`) 정확 계산, 배민 콜대기 반복 문구 60초 1회 덤프 억제.

### [2026-12-25 #35] `v2.1.21` (`versionCode 35`) 쿠팡·배민 다건 픽업/배달완료 팝업 오발동 및 미표시 근본 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,RideStateBus.kt,LocalAccessibilityService.kt}}`
- **원인 및 수정**:
  - **1차 배달 완료 시 픽업 완료 오표시 차단**: `RideStateBus`에서 `orderCompleted=true` 또는 사진 촬영/전달 확인 화면에서는 절대 `pickedUpNow`가 발동하지 않도록 엄격화(`prevPhase == WAIT_COOK` 또는 명시적 픽업 클릭만 허용)하고, `DeliveryEventPopup`에서도 배달 완료 팝업 표시 중(2.8초) 픽업 팝업 덮어쓰기를 차단.
  - **픽업 완료 팝업 누락 해결**: 쿠팡 매장 대기 시 하단 시트가 접혀 있어도(`픽업`+메뉴 목록) `WAIT_COOK`에 진입하도록 보강, 2콜 연속 픽업 시 `orderCode` 변경으로 이전 주문 조리대기 팝업 즉시 발동, 쿠팡 가게명(`픽업`/`주문 내역`) 추출 추가, 운행 중 스캔 주기를 `380ms`(창 전환 `180ms`)로 단축.
  - **2차 배달 완료 팝업 누락 해결**: 쿠팡 완료 배너 판별 확장(`배달 완료 ... 원` 등), 대기화면 복귀 폴백에도 주문코드 기반 `completionKey` 부여해 25초 이내 연속 완료 차단 해제, 쿠팡 지도 수입(`￦`) 증가분 차액 보강 추가. 진단 로그 회전 대기화면 중복 기록(60초 1회) 억제 및 버퍼 48KB 확장·`[POPUP]` 로그 추가.

### [2026-12-25 #34] `v2.1.20` (`versionCode 34`) 픽업완료(조리대기시간)·배달완료(배달료) 3초 플로팅 팝업 + 미리보기
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RideStateBus.kt,LocalAccessibilityService.kt,RideTrackerService.kt,MainActivity.kt}}`
- **내용**:
  - **3초 터치 투과 이벤트 팝업 (`DeliveryEventPopup.kt`)**: 배민·쿠팡 앱 위 상단 중앙에 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`로 **3초간** 슬라이드 표시 후 부드럽게 사라짐(후면카메라 경고 팝업 표시 중이면 아래로 자동 배치해 겹침 방지, 운행 종료 시 즉시 정리).
  - **픽업 완료 시 조리대기시간 표시**: `WAIT_COOK → DELIVERING` 전환(버튼 클릭·하단 CTA·다건 다음 매장 이동·수동 전환) 시 측정된 조리대기시간(`M분 S초` / `S초` / `바로 픽업`)과 가게명을 황금색 배지 팝업으로 표시.
  - **배달 완료 시 배달료(가격)·배달완료 표시**: 쿠팡(`OOO 배달 완료 X,XXX원`·세부 수수료 합산)·배민(`배달완료 / 배달료 / X,XXX원`) 완료 배너에서 배달료를 추출해 에메랄드 배지 팝업으로 표시하며, 배민 버튼 클릭이 먼저 잡힌 경우 1~2초 뒤 뜨는 완료 배너(또는 지도 `오늘 수입` 증가분)로 가격을 즉시 업그레이드(중복 건수 카운트 없음).
  - **미리보기 버튼**: `📷 후면단속 · HUD 설정`에 `🍳 픽업·배달완료 3초 팝업 미리보기` 추가.
- **배포**: GitHub `main` 푸시 → `.github/workflows/android-release.yml` 자동 서명 빌드 → `delivery.yhlee.cloud` 자동 게시 및 백그라운드 자동 업데이터 연동.

### [2026-12-25 #33] `v2.1.19` (`versionCode 33`) 배민·쿠팡 앱 위 2초 후면단속 경고 팝업 오버레이 + 미리보기
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/ledger/{CameraAlertPopup.kt,RideTrackerService.kt,MainActivity.kt}}`
- **내용**:
  - **2초 플로팅 후면단속 경고 팝업 (`CameraAlertPopup.kt`, `RideTrackerService.kt`)**: 운행 중 전방 후면단속카메라 1차 접근 예고 및 2차 과속 감속 경고 시, 미니 HUD가 꺼져 있어도 `SYSTEM_ALERT_WINDOW` 권한으로 배민·쿠팡·내비 앱 상단 중앙에 한국 제한속도 원형 표지판 + 전방 거리 + 도로명·현재속도 팝업을 **2.2초간** 슬라이드 표시 후 부드럽게 자동 제거. `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`로 배달 콜 수락·지도 터치를 전혀 방해하지 않으며 화면 꺼짐 시 생략·서비스 종료 시 즉시 정리.
  - **미리보기 버튼 (`MainActivity.kt`)**: 후면단속 설정 허브에 `👀 후면카메라 2초 경고 팝업 미리보기` 추가(권한 미허용 시 오버레이 설정 안내).
- **배포**: GitHub `main` 푸시 → `.github/workflows/android-release.yml` 자동 서명 빌드 → `delivery.yhlee.cloud` 자동 게시 및 폰 백그라운드 업데이터 연동.

### [2026-12-24 #32] `v2.1.18` (`versionCode 32`) GitHub Actions 연동 백그라운드 자동 업데이터 + 원탭 설치 배너·알림
- **변경 파일**: `app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{xml/file_paths.xml,layout/activity_main.xml},java/cloud/yhlee/ledger/{AppUpdater.kt,AppUpdateWorker.kt,AuthClient.kt,SecureAuthStore.kt,MainActivity.kt}}}`, `out/{delivery-ledger-local.apk,version.json}`
- **내용**:
  - **백그라운드 감지·사전 다운로드 (`AppUpdater.kt`, `AppUpdateWorker.kt`)**: `WorkManager` 4시간 주기(`NetworkType.CONNECTED`) 및 앱 복귀 시(30분 스로틀) `delivery.yhlee.cloud/api/app/info`의 `local` 메타데이터를 확인하고, 새 `version_code`가 있으면 백그라운드에서 서명 APK를 자동 다운로드 → ZIP 헤더·SHA-256 무결성 검증 후 알림(`📦 배달장부 로컬 vX.Y.Z 준비됨`) 및 홈 상단 초록 배너를 표시.
  - **원탭 시스템 설치 (`FileProvider` + `REQUEST_INSTALL_PACKAGES`)**: 알림 또는 홈 배너 **`⚡ 지금 바로 업데이트`**(또는 설정 내 `🔄 앱 업데이트 확인`) 탭 한 번으로 Android 시스템 업데이터를 실행하며, 최초 1회 출처 허용 후 복귀 시 자동 이어서 설치. 로그인 시 업데이트 조회 전용 토큰(`update_token`)을 암호화 저장해 24시간 세션 쿠키 만료 후에도 7일 오프라인 유예 기간 내 백그라운드 업데이트 확인이 끊기지 않도록 보강(개인 장부 데이터 외부 전송 0% 유지).
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 서명 빌드(`v2.1.18`, `2,245,376 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`)·SHA-256 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `37 GiB`) 확인.

### [2026-12-24 #31] `v2.1.17` (`versionCode 31`) 배민 마이페이지 자동수집 오차단 버그 수정 + 오늘/어제 탭 판별 보강
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt`
- **내용**:
  - **마이페이지 `정산내역` 메뉴 버튼 오차단 수정**: 기존 `parseBaeminMyPage`가 `isSettlementScreen`을 그대로 호출하면서 마이페이지 하단 메뉴 버튼 `"정산내역"`에 매번 차단되던 버그를 해결. 화면 상단 타이틀(`lines.take(5)`)이 `"정산내역"`이거나 실제 정산 상세 항목(`원천징수`·`고용보험`·`실지급액`·`입금계좌` 등)이 있는 경우만 제외(`isStrictSettlementDetailScreen`).
  - **백그라운드 React Native 지도 스택 오차단 수정**: `마이페이지` 뒤에 남아 있는 `[desc] 지도`/`[desc] NAVER` 때문에 차단되던 문제를 `isForegroundMapScreen`(상단 `0..5`줄 내 지도 존재 시에만 지도 화면으로 판정)으로 수정.
  - **오늘/어제 탭 안전 판별 강화**: 지도 `오늘 수입` 캐시를 `SharedPreferences`에 영구 저장(앱 업데이트·재시작 시 유지)하고, `TYPE_VIEW_CLICKED`로 `오늘`/`어제`/`마이페이지`/`배달내역` 클릭을 추적해 즉시 재스캔 + 지도→마이페이지 직후(20초 이내) 기본 `오늘` 탭 인식 보강.
- **검증**: 실기기 덤프 7종 단위 검증 통과, `--platform=linux/amd64` 기존 `release.keystore` 서명 빌드(`v2.1.17`, `2,082,701 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `36 GiB`) 확인.

### [2026-12-24 #30] `v2.1.16` (`versionCode 30`) 후면단속카메라 내비게이션형 전방 예측 경고 + 제보 시 주행 방위각 자동 기록
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/RideTrackerService.kt`
- **내용**:
  - **단순 원형 반경 → 내비게이션 전방 예측 엔진 전면 교체 (`checkRearCameras`)**: ① 평활화된 주행 방위각(`smoothedHeadingDeg`) 기준 전방 코리더(`aheadM ≥ 15m`, 각도 `≤ 38°`, 측면 도로폭 `≤ 50~70m`)만 통과시켜 옆 아파트 단지·골목·지나친 카메라 차단 ② 단속 방향 방위각(`(NNN°)`)이 있으면 진행 방향과 `≤ 55°` 일치 시에만 알림(반대 차선 무음) ③ 실제 접근(거리 감소)·주행 속도 `≥ 10km/h`·통과 후 60초 잠금으로 정차/신호대기/이탈 중 반복 알림 차단 ④ 이동 중 GPS 갱신 `2s/8m` + 속도 비례 동적 예고거리(`200~400m`) + 1차 부드러운 예고음·안내(120초 쿨다운) + 2차는 제한속도 근접/초과 시(`speed >= limit - 3`)에만 감속 경고.
  - **제보 시 주행 방위각 자동 기록 (`reportCurrentCamera`)**: 운행 중 원터치 제보 시 현재 진행 방향(`북동향 (65°)`)을 `direction`에 자동 저장.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.16`, `2,082,137 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-24 #29] `v2.1.15` (`versionCode 29`) 운행 종료 저장 스레드 조기 취소 버그 수정 + 15초 자동 임시저장·중단 자동복구
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideStateBus,RideTrackerService,MainActivity}.kt`
- **내용**:
  - **운행 종료 저장 유실 버그 수정 (`RideTrackerService.kt`)**: `stopSessionAndSave()`가 백그라운드 SQLite 저장을 넣자마자 즉시 `stopSelf()` → `onDestroy()` → `bgExecutor.shutdownNow()`를 호출해 저장 작업이 강제 취소되던 경합 버그 수정. SQLite 저장·스냅샷 백업 완료 뒤에만 `stopSelf()`를 호출하고 `onDestroy()`는 graceful `bgExecutor.shutdown()`을 사용하도록 변경.
  - **15초 자동 임시저장 및 앱 업데이트·강제종료 자동복구 (`RideStateBus.kt`, `RideTrackerService.kt`, `MainActivity.kt`)**: 운행 시작 날짜(`startedWorkDate`) 보존 및 `exportCurrentForCheckpoint()` 추가. 운행 중 15초마다·단계 변경마다 `filesDir/active_ride_draft.json`에 원자적 저장(임시파일→rename)하고, 앱 업데이트나 OS 강제종료로 종료 버튼을 못 누른 미저장 운행이 있으면 다음 실행(`MainActivity.onCreate`) 또는 다음 운행 시작 시 자동으로 DB 복구 저장(`recoverInterruptedDraftIfAny`).
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.15`, `2,080,373 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `37 GiB`) 확인.

### [2026-12-24 #28] `v2.1.14` (`versionCode 28`) 배민 마이페이지 자동수집·배달내역 재스캔 + 당일 다회 운행 1개 통합 지도·동영상 생성
- **변경 파일**: `app/build.gradle.kts`, `gradle.properties`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{LocalAccessibilityService,RouteVideoExporter,RideTimelineView,MainActivity}.kt`
- **내용**:
  - **배민 수익 누락 해결 (`LocalAccessibilityService.kt`)**: ① 배민 실시간 지도 화면의 `오늘 수입` 금액 캐싱(`cacheBaeminMapTodayIncome`) ② `마이페이지` 요약(`완료건수 · 수입`)을 날짜 모호성 없이 안전하게 파싱(`parseBaeminMyPage`: 단독 `오늘` / `node.isSelected` 탭 마스크 / 당일 지도 `오늘 수입` 일치 검증) ③ `배달내역`/`마이페이지`/`내 수입`이 금액 로딩 전 프레임으로 잡혔을 때 `650ms` 1회 자동 재스캔(`rescanCurrentWindowForEarnings`) + `700ms` 빠른 재시도 창(4초)으로 누락 원천 차단 ④ 배민 과거 배달 상세 영수증(`상세 확인`/`구간배달료`/`배달료기준거리`) 화면에서 `배달중` 오인 방지(`isReceiptDetail`).
  - **당일 다회 운행 1개 통합 지도·동영상 (`RouteVideoExporter.kt`, `RideTimelineView.kt`, `MainActivity.kt`)**: ① `mergeDailySessions`로 같은 날 여러 운행을 시간순 통합(픽업·전달 번호 1번부터 연속 재부여, 세션 경계 `[lat, lng, 1]` break 플래그로 휴식 구간 점프선·파란선 번짐 차단, 총 운행시간·대기시간·주행거리 합산) ② `운행` 탭 상단 `🎬 오늘 운행 전체 통합 지도 · 동영상` 버튼, 날짜별 `🎬 YYYY-MM-DD 전체 통합` 카드, 개별 동선 다이얼로그 내 `🔗 전체 N회 하나로 통합 보기` 원터치 전환 추가.
  - **빌드 안정화 (`gradle.properties`)**: ARM Mac `linux/amd64` 에뮬레이션 AAPT2 워커 데드락 방지를 위해 `org.gradle.workers.max=2` 추가.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.14`, `2,078,809 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af` 확인.

### [2026-12-24 #27] `v2.1.13` (`versionCode 27`) 미니 HUD 투명도 실시간 조절 + 잘못 제보한 후면단속 지점 취소·목록 삭제·동기화 정리
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{SecureAuthStore,FloatingHudService,LocalLedgerDb,CameraSyncClient,RideTrackerService,MainActivity}.kt`
- **내용**:
  - **미니 HUD 투명도 조절**: `SecureAuthStore`(`getHudAlphaPct`/`setHudAlphaPct`, `25~100%`, 기본 `90%`), HUD 상단 바 `◐` 원터치 순환(`90→70→50→30→100%`) + `ACTION_UPDATE_ALPHA` 실시간 반영, 앱 내 `🪟 미니HUD` 길게 누르기 및 `후면단속 · HUD 설정`의 `SeekBar(25~100%)`·프리셋(`30/50/75/100%`) 추가.
  - **잘못 제보 취소·삭제 및 서버 동기화 정합성**: HUD `📷` 길게 누르기(`ACTION_UNDO_LAST_CAMERA`) 또는 앱 `↩️ 방금 제보 취소`·`📋 등록 지점 보기 · 삭제`로 폰과 공유 서버(`POST /api/cameras/delete-near`)에서 동시 삭제. `LocalLedgerDb.replaceSharedCameras` 트랜잭션 교체 및 운행 시작 시 `reloadCamerasAsync(syncServer = true)` 자동 동기화로 웹에서 삭제된 지점도 폰에서 자동 정리.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.13`, `2,072,349 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.518 GB` 회수, 내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-24 #26] `v2.1.12` (`versionCode 26`) 배민 대기화면 `배달중` 고정 버그 수정 · 콜 수락 후 운행 시작 즉시 감지 · 수동 전환 자동 복귀 보강
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService,RideTrackerService}.kt`
- **원인 및 수정**:
  - **배민 대기 지도 화면 `NON_RIDE_SCREEN_MARKERS` 오탐 제거 (`LocalAccessibilityService.kt`)**: 배민커넥트 실시간 대기 지도(`지도`+`NAVER`) 하단 시트에 `프로모션`·`배달미션`·`마이페이지` 문구가 함께 표시되면서 비운행 화면 필터가 조기 반환되어 `배달중 → 콜대기` 복귀를 원천 차단하던 버그를 수정(`!isLiveMapScreen && ctas.isEmpty()`일 때만 비운행 화면으로 제외, `looksLikeMissionScreen`도 실시간 지도 제외로 불필요한 60초 자동 덤프 제거).
  - **대기 문구 보강**: 배민 `신규배차를 켜고`, 쿠팡 `대기 주문은 온라인 상태에서만` 및 지도 화면 단독 `오프라인`을 `WAITING_SCREEN_MARKERS`에 추가.
  - **콜 수락 후 운행 시작 즉시 감지 (`RideStateBus.kt`, `RideTrackerService.kt`, `LocalAccessibilityService.kt`)**: `startSession()`의 `lastPhaseSwitchMs`를 `0L`로 초기화해 시작 직후 2초 블라인드 제거, `requestImmediatePhaseScan()`을 운행 시작 시(`0ms` + `800ms`) 호출해 HUD로 바로 켜도 현재 활성 주문을 즉시 감지, 운행 시작 15초 내 `WAIT_CALL`에서는 스캔 주기를 `200~500ms`로 가속.
  - **수동 `배달중` 전환 후 완료 자동 복귀 보강 (`RideStateBus.kt`, `LocalAccessibilityService.kt`)**: 수동 전환 시 잔여 `activeOrderPlatform` 초기화, 25초 수동 보호 중이라도 실제 화면이 동일 단계를 확인하면 보호 즉시 해제·플랫폼 바인딩, 명시적 배달 완료 팝업(`bypassClickHold = true`)은 수동 보호 중에도 즉시 완료+콜대기 전환.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.12`, `2,067,489 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`2.728 GB` 회수, 내장 SSD 여유 `37 GiB`) 확인.

### [2026-12-23 #25] `v2.1.11` (`versionCode 25`) 공식 완료건수 우선 일치 · 유령 중복 카운트 차단 · 배터리 절전 최적화
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/ledger/{RideStateBus,RouteVideoExporter,MainActivity,RideTrackerService,FloatingHudService,LocalAccessibilityService}.kt}`
- **원인 및 수정**:
  - **동영상·지도 공식 완료건수 우선 일치 (`RouteVideoExporter.kt`, `MainActivity.kt`)**: 당일 공식 수집 건수(`dayDeliveries > 0`)가 있을 때 기존 `maxOf(...)` 대신 공식 건수를 우선 표시해, 과거 운행 기록의 유령 완료 추정치(예: 34건 vs 공식 32건)가 영상/PNG/지도에 덮어씌워지지 않도록 수정.
  - **배달 완료 직후 유령 중복 카운트 차단 (`RideStateBus.kt`)**: 배달 완료 후 닫히는 화면 잔상으로 `WAIT_CALL → DELIVERING` 역전환(조리 0초 유령 픽업 및 +1 중복 완료)이 발생하던 문제를 `lastOrderIncrementMs` 25초 가드(`!fromButtonClick && !orderCompleted`)로 차단.
  - **배터리 절전 최적화**:
    - `RideTrackerService.kt`: `GPS_PROVIDER` 등록 가능 시 `NETWORK_PROVIDER` 동시 요청을 제거(GPS 불가 시만 `12s/25m` 폴백)해 `Google Play 서비스` NLP/Wi-Fi·셀 스캔 배터리 소모를 대폭 절감. GPS 주기 `4s / 12m`, 알림바 갱신 `15초` 주기 적용.
    - `FloatingHudService.kt`: `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON` 리시버(`PowerManager.isInteractive`)로 화면 꺼짐 시 HUD 갱신을 완전 정지, 화면 켜짐 시 운행 중 `1s`(DB 15s) / 대기 중 `5s`(DB 30s) 적응형 주기 적용.
    - `LocalAccessibilityService.kt` + `accessibility_service_config.xml`: 화면 꺼짐 시 즉시 반환, `rootInActiveWindow` IPC 호출 전 스로틀 체크(클릭 `0ms` · 창 전환 `500ms` · 콘텐츠 변경 `1.1s` · 수익 스캔 `3.5s`), `notificationTimeout="500"`으로 완화.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.11`, `2,066,593 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.561 GB` 회수, 내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-23 #24] `v2.1.10` (`versionCode 24`) 동영상 하단 운행 요약표 아웃트로 및 전 화면 시·분 단위 통일
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{MainActivity,RouteVideoExporter}.kt`
- **내용**:
  - **동영상 하단 4열 운행 요약표 아웃트로 (`RouteVideoExporter.kt`)**: 마지막 4초 아웃트로 카드에 `운행시간 · 콜대기 · 조리대기 · 배달중` 4열 요약표(색상 구분 + 시·분 변환) + 3색 단계 비율 바 + `yhlee.cloud` + `주행 Xkm · 완료 N건` 문구를 통합 표시.
  - **앱 전 화면 시·분 단위 통일 (`MainActivity.kt`, `RouteVideoExporter.kt`)**: 운행 목록 헤더·운행 카드·실시간 타이머 누적·동선 지도 모달·PNG 공유 카드의 `콜대기`/`조리대기`/`배달중`/`운행시간`을 모두 반올림 시·분 형식(`formatDurHM`, 예: `140분` → `2시간 20분`, `60분` → `1시간`, `22분` → `22분`)으로 통일.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.10`, `2,065,917 bytes`), `unzip -tq`·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.516 GB` 회수, 내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-22 #23] `v2.1.9` (`versionCode 23`) 동선 동영상·지도 8건 끊김(600점 GPS 상한) 근본 해결 · 기존 기록 자동 복원 · `yhlee.cloud` 엔딩 아웃트로 추가
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideStateBus,RideTrackerService,RouteVideoExporter,RideTimelineView}.kt`
- **원인 및 수정**:
  - **8건 끊김 근본 해결 (`RideStateBus.kt`)**: 기존 `trackPoints.size < 600` 상한(35m/점 = 21km ≈ 8건) 때문에 장거리 운행에서 9건 이후 GPS 경로가 잘리고 마커가 전부 마지막 점(`599`)에 몰리던 문제를 해결. 메모리 상한을 `10,000점`(자동 1/2 데시메이션 + 마커 `trackIdx` 재매핑)·마커 상한 `800개`로 확장하고, 저장 시 최대 `2,400점` 균등 리샘플링(픽업/전달 마커 정점 100% 보존)을 적용.
  - **기존 끊긴 기록 자동 꼬리 복원 (`RouteVideoExporter.kt`, `RideTimelineView.kt`)**: 구버전에서 이미 600점으로 잘려 저장된 과거 운행 기록도 마지막 점에 몰린 픽업/전달 마커 좌표를 시간순으로 ~80m 간격 보간 연결(`reconstructTruncatedTail`)해 지도·PNG·MP4 모두 끝 건수(예: 38건)까지 끊김 없이 재생.
  - **부드러운 거리 비례 재생·메모리/인코더 안정화 (`RouteVideoExporter.kt`)**: 인덱스 기반 대신 누적 거리(`cumDist`) 이진 탐색으로 전 구간 등속 재생, 주문 수 연동 재생 시간(`14~24초`), 타일 예열 확장(마커 좌표 포함 최대 280장·`RGB_565` 디코딩·스마트 `followZoom 14~16`), `MediaCodec` `drain()` 타임아웃/EOS 루프 가드 적용.
  - **`yhlee.cloud` 엔딩 아웃트로 & 중복 저장 차단**: 영상 우하단 상시 `yhlee.cloud` 배지 + 마지막 3초 줌아웃 아웃트로 페이드인 **`yhlee.cloud`** 시그니처 카드 추가, `finishAndExport()` `isRunning` 가드(`RideTrackerService.kt`)로 종료 연타 시 중복 저장 방지.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.9`, `2,064,989 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.516 GB` 회수, 내장 SSD 여유 `36 GiB`) 확인.

### [2026-12-16 #22] `v2.1.8` (`versionCode 22`) 주유 알림 파밍 확장 (`에스지에너지` · 우리카드 마스킹 `주식회사 에스*` · 멀티라인 알림 지원)
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/LocalNotificationService.kt`
- **내용**:
  - `FUEL_KEYWORDS` 및 `extractStationName`에 `에스지에너지`, `에스오일`, 우리카드 마스킹 표기(`주식회사 에스*`, `주식회사에스*`, `(주)에스*`, `(주) 에스*`)를 추가하고 모두 `에스지에너지`로 통일해 카드사·페이 앱 동시 알림의 중복 저장을 자동 차단.
  - `extractWonAmount`에서 `총누적`/`누적`/`잔액` 이후 금액을 제외하고, InboxStyle 멀티라인 알림(`Notification.EXTRA_TEXT_LINES`)도 수집하도록 보강.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.8`, `2,061,389 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`4.49 GB` 회수, 내장 SSD 여유 `22 GiB`) 확인.

### [2026-12-16 #21] `v2.1.7` (`versionCode 21`) 배민 2건 이상 묶음배달 고유 주문키 2줄 결합 및 다건 완료 팝업 감지 수정
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt`
- **원인 및 수정**:
  - 배민 2건 묶음배달 실측 덤프에서 `주문정보` 첫 줄(`T2IV0000`)이 두 매장(`열정국밥 파주문발점`·`써브웨이 파주교하점`)에서 완전히 동일하고 둘째 줄 4자리(`6DW1` vs `6C3B`)만 다른 것을 확인. `extractOrderCode()`가 첫 줄만 추출해 1차 픽업 후 2차 매장(`가게 도착`) 이동 시 동일 주문으로 오판(`sameOrder=true`)되어 `조리대기`에 머물던 문제를 `주문정보` 2줄 결합 키(`T2IV0000-6DW1` vs `T2IV0000-6C3B`, 폴백 `store:가게명`)로 해결하고 진단 덤프 헤더에 `ord=` 출력 추가.
  - 배민 React Native CTA가 `TYPE_VIEW_CLICKED` 없이 화면 전환되는 환경에서 다건 완료 팝업(`배달완료` + `배달료` + `배달 이어서 하기`)이 완료 건수(+1)와 전달 마커를 누락하지 않도록 `isBaeminCompletePopup` 및 `"배달 이어서"` 감지(`completionKey = "$label|$lastSeenOrderCode"`, 클릭·팝업 중복 방지 포함)를 추가.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.7`, `2,060,921 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리 확인.

### [2026-12-15 #20] `v2.1.6` (`versionCode 20`) 배민커넥트 콜 수락·QR 픽업·배달중·타 앱 간섭 5대 버그 정밀 수정
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService}.kt`
- **원인 및 수정**:
  - **고정 위치안내문 `"배차 수락시점부터"` 오탐 제거**: 배민 진행 중 화면 하단 고정 문구(`배달 안내를 위해 고객에게 배차 수락시점부터...`)가 부분일치 `OFFER_POPUP_MARKERS`에 걸려 매 스캔마다 조기 반환되던 치명 버그를 해결. 수락 전 콜 팝업·`배달리스트` 대기 탭(`배차수락`/`배정받은 배달이 없습니다.`)·배달 중 신규 배차 팝업(`거절`+`배차수락`, `모두 거절`+`N건 모두 수락`)을 단독 줄 정확 일치(`OFFER_BUTTON_EXACT_LINES`)로 정교화.
  - **배민 메인 CTA(`ai-mode-delivery-status-cta-button`) 최우선 수집**: React Native에서 `isVisibleToUser=false`/비활성/상단 위치로 누락되던 `가게 도착`·`픽업 완료`·`전달 사진 촬영`을 `isPrimaryContainer=true`로 무조건 최우선 수집(동일 주문 `가게 도착` 직후 잔상 역전환 방지도 추가).
  - **QR/바코드 픽업(마트·편의점) 대응 & 즉시 배달중 전환**: `isQrPickupActionText` 및 QR 스캔 상태 문구(`QR코드를 스캔`/`바코드 스캔`)를 조리대기로 유지하고, QR 스캔 완료 직후 `전달 사진 촬영`/`전달지로 이동해주세요`가 뜨면 클릭 10초 잠금을 우회(`bypassClickHold`)해 0.5초 내 즉시 `조리대기 → 배달중`으로 전환.
  - **배민·쿠팡 동시 사용 시 타 앱 대기화면 간섭 차단**: `RideStateBus.activeOrderPlatform`을 도입해 한 앱에서 진행 중일 때 대기 상태인 다른 앱 화면을 잠시 확인해도 `콜대기` 리셋이나 완료 오카운트가 발생하지 않도록 격리.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.6`, `2,060,357 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`2.73 GB` 회수, 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-15 #19] `v2.1.5` (`versionCode 19`) 배민커넥트 조리대기 자동감지 수정 (깊은 React Native 뷰 탐색 확장 · 콜 제안 팝업 오탐 차단)
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt`
- **원인 및 수정**:
  - 배민커넥트 실제 덤프(`com.woowahan.bros`)에서 `[desc] Bottom Sheet` 안의 `주문정보`·`가게명`까지만 수집되고 하단 액션 버튼(`매장 도착`/`픽업 완료`/`조리중`)이 React Native 중첩 깊이 25단계를 넘어 잘리던 문제를 수정: `collectVisibleTextAndCtas` 탐색 깊이 `25 → 64`(노드 상한 `2500`, 텍스트 라인 상한 `240`, 덤프 출력 `100줄`, 클릭 탐색 깊이 `4 → 10`)로 확장하고 덤프 헤더에 `d=최대깊이/n=방문노드` 진단 정보 추가.
  - 조리 중 비활성화된 `PICKUP_COMPLETE` 버튼 및 `COOK_WAIT_STATUS_MARKERS`(`조리중`, `조리대기`, `픽업 대기`, `음식 준비중`, `매장 도착 완료`, `조리 완료 예정` 등) 감지 추가.
  - 수락 전 신규 콜 제안 팝업(`2건 모두 수락`/`모두 거절`/`즉시배정` 등)의 `픽업지`/`전달지` 문구 때문에 `콜대기 → 배달중`으로 미리 전환되던 버그를 `OFFER_POPUP_MARKERS` 조기 반환으로 차단하고, 배민 대기 순환 문구 `"가까운 배차를 찾고"`를 `WAITING_SCREEN_MARKERS`에 추가.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.5`, `2,058,805 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`2.73 GB` 회수, 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-13 #18] `v2.1.4` (`versionCode 18`) 지도·PNG(`1080×1560`)·타임랩스 MP4(**Full HD `1080×1920 @ 10 Mbps`**) 초고화질 업그레이드 및 글자 깨짐 해결
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideTimelineView,RouteVideoExporter,MainActivity}.kt`
- **내용**:
  - **타일·글자 깨짐 근본 원인 수정**: `canvas.drawBitmap`에 바이리니어 필터(`Paint.FILTER_BITMAP_FLAG | ANTI_ALIAS_FLAG | DITHER_FLAG`)와 텍스트 `Paint.SUBPIXEL_TEXT_FLAG`를 전면 적용하고, 실시간 지도 `tileScale()` 최대 확대를 `2.0×` → `1.0~1.25×`로 낮춰 한 단계 높은 선명한 브이월드 줌 타일을 사용하도록 개선.
  - **Full HD PNG 공유 카드 (`RouteVideoExporter.exportImageToGallery`)**: 화면 캡처 대신 백그라운드 스레드에서 브이월드 타일을 동기 예열해 **`1080×1560` 무손실 PNG**로 새로 렌더링 후 `MediaStore`(`Pictures/배달장부/`)에 저장.
  - **Full HD 10 Mbps 타임랩스 MP4 (`RouteVideoExporter.exportToGallery`)**: **`1080×1920 @ 10 Mbps` (30fps H.264)**, `TILE_SCALE = 1.25`, 사전 타일 예열 최대 180장으로 업그레이드(기기 하드웨어 인코더 미지원 시 `720×1280 @ 6 Mbps` 안전 폴백).
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.4`, `2,058,249 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `13Gi`) 확인.

### [2026-12-13 #17] `v2.1.3` (`versionCode 17`) 앱 내 브이월드 동선 지도 **`📸 이미지 저장(PNG)`** 및 하드웨어 **`🎬 타임랩스 동영상 저장(MP4)`** 탑재
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideTimelineView,RouteVideoExporter,MainActivity}.kt`
- **내용**:
  - **고화질 PNG 공유 카드 저장 (`RideTimelineView.renderShareCardBitmap` + `MediaStore`)**: 상단 다크 요약 배너 + 현재 브이월드/OSM 지도(동선·번호 마커·말풍선) + 3색 단계 바 + 하단 출처 바를 PNG로 합성해 Android 10+ 무권한 `MediaStore`(`Pictures/배달장부/`)에 바로 저장.
  - **네이티브 H.264 MP4 타임랩스 동영상 (`RouteVideoExporter.kt`)**: 외부 라이브러리 없이 Android 내장 `MediaCodec(video/avc, COLOR_FormatSurface)` + `MediaMuxer`로 `720×1280` 30fps 세로 동선 타임랩스(사전 타일 예열 → 1초 전체 요약 → 14초 부드러운 카메라 추적·파란 배달 구간·실시간 건수/수익/거리 카운터·픽업/전달 말풍선 → 1초 줌아웃 → 3초 피날레, `KEY_MAX_B_FRAMES=0` + 고정 PTS 증분으로 100% 프레임 정확도 보장)를 생성해 갤러리 `Movies/배달장부/`에 저장.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.3`, `2,054,721 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #16] `v2.1.2` (`versionCode 16`) 2콜·3콜 묶음배달 조리대기·배달완료 자동감지 3대 버그 수정
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService}.kt`
- **내용**:
  - **2차 매장 이동 시 `조리대기` 즉시 종료**: 1차 매장 픽업 후 다음 매장(`매장 도착` CTA 또는 접힌 시트의 `픽업 + 주문 번호`)으로 넘어갈 때 주문코드(`ORDER_CODE_REGEX`) 변경을 추적해 즉시 1차 픽업 마커(조리시간 포함)를 기록하고 `배달중`으로 전환(다음 매장 이동 시간이 `조리대기`에 누적되던 버그 제거).
  - **사진 촬영 직전 안내 팝업 오인식 차단**: `"실제 배달을 완료하신 후 사진 촬영을 진행해 주세요."` 팝업이 `"배달을 완료"` 부분일치로 `콜대기` 오판되던 문제를 사진/도착확인 제외 조건 및 완료 배너 엄격화로 해결(`상세 수입 내역`·`완료 시간` 영수증 화면도 비운행 화면으로 차단).
  - **다건 묶음배달 완료 팝업 정밀 처리**: 완료 팝업에 `다음 배달 시작하기`가 있으면 `배달중`을 유지한 채 `+1건`·전달 마커만 기록하고, 팝업별 고유 키(`completionKey`) 중복 제거로 카운트다운 재스캔 중복과 동일 아파트 연속 배달 누락을 동시에 방지.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.2`, `2,038,353 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #15] `v2.1.1` (`versionCode 15`) 국토교통부 브이월드 지도 홈서버 프록시 연동 및 기기 캐시·OSM 폴백
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideTimelineView,MainActivity}.kt`
- **내용**: APK에 외부 지도 API 키를 전혀 포함하지 않고, 로그인된 세션 쿠키로 홈서버 `/api/map-tiles/{z}/{x}/{y}.png?v=vw`를 조회해 **국토교통부 브이월드** 한국 도로 지도를 렌더링(`cacheDir/vworld_tiles` 영구 캐시 + `출처: 국토교통부 브이월드` 배지 자동 전환). 미인증·오프라인·프록시 장애 시에는 기존 OpenStreetMap 타일로 자동 폴백.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.1`, `2,037,461 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(`4.1GB` 회수, 내장 SSD 여유 `13GiB`) 확인.

### [2026-12-13 #14] `v2.1.0` (`versionCode 14`) 무료 실제 한국 도로 지도(OpenStreetMap) 위 픽업·배달 동선 시각화 및 확장 마커 도입
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/{RideStateBus,RideTimelineView,MainActivity}.kt`
- **내용**:
  - **네이티브 실제 도로 지도 뷰 (`RideTimelineView.kt`)**: 외부 유료 SDK/API 키 없이 무료 OpenStreetMap 한국어 도로 타일을 직접 가져와 메모리(`LruCache 64장`) + 앱 디스크(`cacheDir/osm_tiles`)에 2단 캐싱하고, HiDPI `scaleFactor` 보정 자동 맞춤(`autoFitIfNeeded`)·드래그 이동·`＋ 확대 / － 축소 / 🎯 전체` 툴바를 지원.
  - **확장 이벤트 마커 (`RideStateBus.kt`)**: `events_json`에 플랫폼(`plat`), 주문 순번(`seq`), 조리대기 초(`cook`), 시각(`tm`), GPS 인덱스(`idx`)를 함께 기록해 지도 위 번호형 픽업(`🟨`)·전달(`⬛`)·후면단속(`🔴`) 배지, 마커 탭 말풍선(`[쿠팡/배민] [픽업/전달] 조리 N초`), 선택 주문 구간 파란색 하이라이트와 상단 다크 요약 배너(`MainActivity.showRideTimelineDialog`)를 표시.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v2.1.0`, `2,035,985 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #13] `v2.0.5` (`versionCode 13`) 콜 수락→매장 이동 즉시 `콜대기` 종료 + 배달 오토바이 상단 알림바·앱 아이콘 적용
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/{AndroidManifest.xml,res/{drawable/{ic_stat_scooter,ic_launcher_bg,ic_launcher_fg}.xml,mipmap-anydpi-v26/{ic_launcher,ic_launcher_round}.xml},java/cloud/yhlee/ledger/{RideStateBus,LocalAccessibilityService,RideTrackerService}.kt}`
- **내용**:
  - **콜 수락·매장 이동 즉시 `콜대기` 종료**: `WAIT_CALL` 상태에서 `ARRIVE_STORE`(`매장 도착`) 또는 활성 주문(`배달목록`·`픽업`·`주문 번호`·`주문정보` 등) 감지 시 즉시 `DELIVERING(픽업이동, pickedUp=false)`으로 전환해 `콜대기` 누적을 종료하고, 픽업 전 배정 취소로 대기 복귀 시에는 `hasPickedUpCurrentOrder()` 검증으로 완료 건수 오카운트를 차단.
  - **쿠팡 배달 완료 팝업 즉시 감지**: `... 배달 완료 X원` + `기본 수수료` 완료 요약 팝업 및 배민 `새로운 대기배달` 대기 문구를 반영해 완료 직후 즉시 `콜대기`(+1건)로 복귀.
  - **배달 오토바이 아이콘 2종 적용**: 상단 상태바 포그라운드 알림 아이콘을 커스텀 벡터(`ic_stat_scooter.xml`)로 교체하고, 홈 화면·최근 앱용 적응형 아이콘(`ic_launcher`, 다크 원형 배경 + 에메랄드 배달통 오토바이)을 추가.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v2.0.5`, `2,027,529 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #12] `v2.0.4` (`versionCode 12`) 쿠팡이츠 `밀어서 픽업 완료` 직후 접힌 화면 `고객님께 배달중` 즉시 전환 지원
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt`
- **내용**: 쿠팡이츠에서 `매장 도착 → 조리대기(밀어서 픽업 완료)` 전환은 정상 동작했으나 `밀어서 픽업 완료` 직후 하단 시트가 접히면서 `밀어서 배달 완료` 버튼 대신 `[desc] 고객님께 배달중` 헤더만 표시되어 `조리대기`에 머물던 케이스를 해결. `DELIVERING_STATUS_MARKERS`(`고객님께 배달중`·`고객에게 배달중`·`전달지로 이동`·`배달지로 이동`) 감지 및 쿠팡 대기 문구(`가까운 주문을 찾는 중`), 주문 활성 마커(`배달목록`·`배달 방법`·`주문 번호`·`주문금액`) 보강.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v2.0.4`, `2,023,840 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #11] `v2.0.3` (`versionCode 11`) 배민·쿠팡 실제 덤프 기반 치명 버그 4종 완전 해결
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/ledger/{LocalAccessibilityService,MainActivity}.kt}`
- **내용**:
  - **플로팅 아이콘 홈화면 오인식 차단**: 배민·쿠팡 원형 플로팅 아이콘이 홈 화면/타 앱 위에서 이벤트를 낼 때 `rootInActiveWindow.packageName` 검증이 없어 삼성 런처를 스캔·덤프하던 버그를 `rootPkg` 엄격 검증으로 원천 차단하고, `flagRetrieveInteractiveWindows`로 동일 배달 앱의 보조 창(BottomSheet/팝업)만 함께 수집.
  - **배민 `배차대기중_상단_마이페이지_버튼` 감지 중단 버그 수정**: 배민 배달 화면 상단 아이콘의 내부 `contentDescription`에 `"마이페이지"`가 포함되어 `NON_RIDE_SCREEN_MARKERS`에서 감지가 즉시 종료되던 문제를 밑줄(`_`) 내부 태그 필터(`cleanLines`)로 해결(쿠팡 `[desc]` 한글 텍스트는 정상 유지).
  - **배민 `button-base`/`TakePhotoGuideConfirm` 클릭 한글 추출**: 클릭 컨테이너의 영문 `contentDescription`에 조기 반환하지 않고 항상 자식·부모 노드의 한글 텍스트(`매장 도착`·`픽업 완료`·`전달 완료`)를 우선 추출하도록 `extractClickedText()` 전면 수정 및 `[CLICK]` 진단 로그 추가.
  - **숨김 토스트 오탐 차단 & 실제 대기화면 반영**: 배민 빈 대기 화면에도 숨겨져 상주하는 `픽업 완료 되었습니다` 등을 `node.isVisibleToUser`·정확 주문 마커(`ACTIVE_ORDER_EXACT_LINES`)로 차단하고, 배민 대기(`배차를 받아보세요`·`바쁨 지역으로 이동`)·쿠팡 대기(`온라인 상태입니다`·`대기 주문 탭`) 문구 반영 및 덤프 창 `복사` 버튼 추가.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v2.0.3`, `2,023,704 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #10] `v2.0.2` (`versionCode 10`) `매장 도착 → 조리대기 / 픽업 완료 → 배달중 / 전달 완료 → 콜대기` 하단 CTA 기반 정확 감지 전면 개선
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-ledger-local.apk,version.json}`, `app/src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/ledger/{LocalAccessibilityService,RideStateBus,FloatingHudService}.kt}`
- **내용**:
  - 기존 `v2.0.1`에서 주문 카드에 공존하는 `전달지`·`문 앞에`·`고객 요청사항` 때문에 `매장 도착` 후 4초 만에 `배달중`으로 강제 전환되거나, `수락` 시 조리대기가 조기 시작되거나, 상단 `운행 중` 문구로 `콜대기` 오탐이 나던 문제를 근본 해결.
  - 정적 주소 문구 매칭을 제거하고, **실제 버튼 클릭(`event.source` 자식 노드 재귀 추출 포함)** 과 **화면 최하단 활성 CTA 버튼(`isEnabled` 상속 확인 + Y좌표 하단 우선 + 슬라이드 버튼 포함, `450ms` 빠른 감지)** 으로만 전환(`매장 도착` 표시 중엔 조리대기 미시작 → `매장 도착` 클릭/하단 `픽업 완료` 노출 시 `조리대기` → `픽업 완료` 클릭/하단 `전달·배달 완료` 노출 시 `배달중` → `전달·배달 완료` 클릭/순수 대기 화면 복귀 시 `콜대기` + 완료 1건).
  - 버튼 클릭 직후 10초 역전환 방지(`lastButtonClickFromPhase`), 묶음배달 완료 중복 간격 25초 조정, 접근성 `notificationTimeout="300"`, 플로팅 HUD 1초 실시간 갱신(DB 조회 5초 캐시) 적용.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v2.0.2`, `2,022,576 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #9] `v2.0.1` (`versionCode 9`) 콜대기·조리대기·배달중 자동감지 버그 전면 수정 및 휴식 모드·단계별 스톱워치 추가
- **변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/{res/{xml/accessibility_service_config.xml,layout/activity_main.xml},java/cloud/yhlee/ledger/{LocalAccessibilityService,RideStateBus,FloatingHudService,MainActivity}.kt}`
- **내용**:
  - `accessibility_service_config.xml`: `typeViewClicked` 추가 및 응답 간격 `800ms`로 단축(읽기 전용 `canPerformGestures="false"` 유지).
  - `LocalAccessibilityService`: 앞 25줄만 읽던 버그를 전체 화면 스캔으로 수정하고, 배민·쿠팡 실제 버튼 클릭(`수락`→조리대기, `픽업 완료`→배달중, `전달/배달 완료`→콜대기+완료 1건) 즉시 감지 및 화면 맥락(픽업지/매장 vs 전달지/고객 요청사항) 기반 판별·이력화면(`배달내역`·`정산내역`·`마이페이지`·`미션`) 제외 적용.
  - `RideStateBus` / `MainActivity` / `FloatingHudService`: `PAUSED(휴식)` 일시정지 모드(대기/운행시간 미적산), 현재 단계 경과 스톱워치(`00:00`), 수동/자동감지 출처 표시, 활성 버튼 하이라이트(`●`) 및 자동 전환 로그(`운행상태`) 추가.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v2.0.1`, `2,019,256 bytes`, `734` 엔트리), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영 및 빌드 캐시 정리(내장 SSD 여유 `15GiB`) 확인.

### [2026-12-12 #8] `v2.0.0` (`versionCode 8`) 드림라이더 스타일 Pro 5대 기능 통합 (운행타이머·세금·미니HUD·후면단속 TTS·GPS 타임라인)
- **생성·변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/{AndroidManifest.xml,res/layout/activity_main.xml,java/cloud/yhlee/ledger/{SecureAuthStore,LocalLedgerDb,LocalAccessibilityService,RideStateBus,CameraSyncClient,RideTrackerService,FloatingHudService,RideTimelineView,MainActivity}.kt}`
- **내용**:
  - **DB v4 (`LocalLedgerDb`)**: `ride_sessions`·`rear_cameras` 테이블 비파괴 마이그레이션, 기간별 운행시간·시급·`원/km`·대기시간 집계 및 최근 정비 누적 km 기준 GPS 주행거리 합산(`추정 현재 km` 및 정비 교체 잔여 km/임박 경고 자동 연동).
  - **실시간 운행 추적 & 후면단속 TTS (`RideTrackerService` + `RideStateBus` + `LocalAccessibilityService`)**: 운행 시작~종료 동안만 동작하는 위치 Foreground Service로 1초 단위 운행·콜대기·조리대기·배달중 타이머(배민·쿠팡 화면 상태 자동 감지 + 수동 전환), GPS 주행거리·경로 폴리라인·픽업/전달 마커 기록, 후면단속카메라 전방 300m/120m 접근 시 비프음+한국어 TTS 음성 경고 및 원터치 현재 위치 제보.
  - **미니 플로팅 오버레이 HUD (`FloatingHudService`)**: `SYSTEM_ALERT_WINDOW` 기반 드래그·접기/펼치기 지원 반투명 미니 HUD(오늘 수익·실시간 시급·주행거리·후면단속 경고·원터치 상태/제보).
  - **세금·보험 자동 차감 & 주행 타임라인 (`MainActivity` + `RideTimelineView` + `CameraSyncClient`)**: 원천징수(`3.3%`)·고용/산재보험 ON/OFF 설정 및 실수령액 반영, 외부 지도 SDK 없이 GPS 경로·마커·대기 비율을 시각화하는 `RideTimelineView`, `delivery.yhlee.cloud/api/cameras` 지인 공유 동기화 및 공공데이터 CSV(UTF-8/EUC-KR 자동 감지) 가져오기 지원.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v2.0.0`, `2,015,728 bytes`, `734` 엔트리), ZIP 무결성·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 반영 및 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-11 #7] `v1.3.2` (`versionCode 7`) 배민 `정산내역` 화면 미션 오인식 원천 차단
- **변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/java/cloud/yhlee/ledger/{LocalAccessibilityService,LocalNotificationService}.kt`
- **내용**:
  - `looksLikeMissionScreen()`에서 `"정산내역"`·`"프로모션 정산"`을 제거하고 `isSettlementScreen()` 명시 차단 목록(`정산내역`·`정산 상세`·`원천징수`·`고용보험`·`산재보험`·`공제합계`·`실지급액`·`지급계좌` 등)을 추가해 배민 정산 화면이 미션 파서에 절대 진입하지 않도록 수정.
  - 미션보상금 금액을 `100원 단위(amount % 100 == 0)`로 검증(화면·알림 양쪽)해 세후 정산 지급액 오탐을 이중 차단, 카드 내 정산 키워드 제외 및 `extractDateFromWindow()`에서 미래 지급예정일(`> today`) 배제.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.3.2`, `1,978,332 bytes`), ZIP 무결성·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영 확인.

### [2026-12-11 #6] `v1.3.1` (`versionCode 6`) 총 순수익·달력 계산에 정비비(`maintenance_logs`) 자동 차감 반영
- **변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/{res/layout/activity_main.xml,java/cloud/yhlee/ledger/{LocalLedgerDb,MainActivity}.kt}`
- **내용**:
  - `LocalLedgerDb`: `LedgerSummary`에 `totalMaintenance`·`maintenanceCount`·`totalExpense` 추가 및 `netAfterFuel = totalNet - totalFuel - totalMaintenance` 계산, `DailyStat`에 `maintenanceAmount` 및 `netReal = totalNet - fuelAmount - maintenanceAmount` 추가.
  - `MainActivity` / `activity_main.xml`: 히어로 순수익 카드(`주유·정비 차감`)에 주유+정비 차감 실수령액 및 `배달 X원 (주유 -Y · 정비 -Z)` 표시, 3열 KPI를 `주유·정비 지출` 합산으로 변경, 월간 달력 일별/월별 실순수익 차감·음수 축약 표기(`-X.X만`)·`🔧` 배지 표시.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.3.1`, `1,977,992 bytes`), ZIP 무결성(`734` 엔트리)·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 반영 및 빌드 캐시 정리 확인.

### [2026-12-11 #5] `v1.3.0` (`versionCode 5`) `🔧 정비` 관리 탭 추가 및 백업/복원(JSON v2 · CSV) 통합
- **변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/{res/layout/activity_main.xml,java/cloud/yhlee/ledger/{LocalLedgerDb,BackupManager,MainActivity}.kt}`
- **내용**:
  - `LocalLedgerDb` (`DB_VERSION = 3`): `maintenance_logs` 테이블 및 등록/수정/삭제/조회/복원 트랜잭션 추가(기존 `v1`/`v2` DB 자동 마이그레이션).
  - `BackupManager` (`version = 2`, 기존 `v1` 백업 하위 호환): SHA-256 무결성 JSON 백업·복원 및 엑셀(CSV) 내보내기에 정비 이력 포함.
  - `MainActivity`: `🔧정비` 탭 및 `+ 주유·정비` 선택 버튼, 분류별 다음 교체 km 자동 추천 모달, 정비 카드 수정/삭제 구현.
- **검증**: `v1.3.0` (`1,976,848 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 반영 확인.

### [2026-12-10 #4] `v1.2.1` (`versionCode 4`) 미션보상금 이중 적립 버그 수정 및 `오늘미션`·`MM.DD` 인식 보강
- **변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/java/cloud/yhlee/ledger/LocalAccessibilityService.kt`
- **내용**:
  - 기존 키워드 줄 순회 파서를 **금액(`원`) 줄 기준·카드 경계 분리 파서(`parseMissionsByAmountAnchors`)**로 전면 교체해 같은 미션 카드의 금액이 절대 2번 중복 카운트되지 않도록 수정.
  - 안내문(`조회할 수 있습니다` 등) 제목 오탐 제외, 중복 키를 제목 의존에서 `mission|platform|date|amount|#ordinal` 고정 키로 개선.
  - 날짜 없는 `오늘미션`/`오늘 미션` 카드 → 오늘 날짜 자동 매핑, `MM.DD` 점 표기 날짜 및 단어형 달성(`달성`/`성공`/`지급`) 인식 추가.
- **검증**: `v1.2.1` (`1,969,588 bytes`) ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 반영 확인.

### [2026-12-10 #3] `v1.2.0` (`versionCode 3`) 배민·쿠팡 미션보상금(`promo_pay`) 자동 파밍 및 중복 방지 DB 추가
- **변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/java/cloud/yhlee/ledger/{LocalLedgerDb,LocalNotificationService,LocalAccessibilityService,MainActivity}.kt`
- **내용**:
  - `LocalLedgerDb` (`DB_VERSION = 2`): `mission_claims` 중복 방지 테이블(`claim_key UNIQUE`) 및 원자적 `addMissionBonus()` 추가. 미션보상금(`promo_pay`)이 먼저 적립되어도 당일 기본 배달료(`base_pay`) 화면 자동수집이 계속 갱신되도록 `upsertScreenSync` 보호 조건 정교화(정산 명세서/공제액만 잠금).
  - `LocalNotificationService`: 배민(`com.woowahan.bros`)·쿠팡(`com.coupang.mobile.eats.courier`) 미션 달성·프로모션 지급 푸시 알림 파밍 추가(광고/미달성 키워드 엄격 제외).
  - `LocalAccessibilityService`: 배민 `배달미션`/`정산내역` 및 쿠팡 `프로모션`/`미션` 화면 달성 보상금 파서 추가 + 미인식 미션 화면 자동 진단 덤프(60초 스로틀) 캡처.
  - `MainActivity`: `+ 수익` 버튼에 `🏆 미션보상금만 빠르게 추가` 선택지 추가.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`1,969,216 bytes`, ZIP/v2·v3 서명 블록 통과), `delivery-earnings` `/app/apk-local` 및 `<external-ssd>/delivery-ledger-apk/` 동시 반영 확인.

### [2026-12-09 #2] `v1.1.0` (`versionCode 2`) UI·대시보드 고도화 (버튼형 설정·달력 보기·하루 탐색·목표/차트)
- **생성·변경 파일**: `app/build.gradle.kts`, `out/version.json`, `app/src/main/{res/layout/activity_main.xml,java/cloud/yhlee/ledger/{SecureAuthStore,LocalLedgerDb,DailyBarChartView,MainActivity}.kt}`
- **내용**:
  - **버튼형 설정·백업 모달**: `로컬 자동수집 설정` 및 `로컬 데이터 백업 / 복원`의 텍스트 목록을 고대비 컬러 `MaterialButton` 기반 커스텀 다크 다이얼로그로 전면 교체.
  - **하루씩 확인 & `어제` 프리셋**: `오늘`·`어제`·`7일`·`이번 달`·`전체` 프리셋과 `[◀ 전날 | 📅 날짜 선택(DatePicker) | 다음날 ▶]` 바 추가.
  - **웹 대시보드급 `📅 달력` 보기 & 시각화**: 7열 월간 달력(일자별 순수익·건수·주유 표시, 날짜 탭 시 해당 하루 상세 이동), 월 목표 수익 달성률 바(탭하여 목표 변경), 배민/쿠팡 듀얼 비중 바, 일별 누적 막대 차트(`DailyBarChartView`) 추가.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`1,961,464 bytes`, ZIP/v2·v3 서명 블록 통과), `<external-ssd>/delivery-ledger-apk/` 및 `delivery-earnings` `/app/apk-local` 즉시 반영 확인.

### [2026-12-09 #1] 지인 배포용 완전 로컬 DB + 승인 계정 로그인 APK (`cloud.yhlee.ledger` `v1.0.0`) 최초 구축
- **생성 파일**: `Dockerfile`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `app/{build.gradle.kts,proguard-rules.pro,src/main/{AndroidManifest.xml,res/{layout/activity_main.xml,values/strings.xml,xml/accessibility_service_config.xml},java/cloud/yhlee/ledger/{SecureAuthStore,AuthClient,LocalLedgerDb,BackupManager,LocalAccessibilityService,LocalNotificationService,MainActivity}.kt}}`
- **내용**: 기존 개인용 앱(`cloud.yhlee.rider`)과 분리된 지인 배포용 완전 로컬 배달 장부 APK 구현(승인 계정 로그인·가입신청·7일 오프라인 유예, 로컬 SQLite 대시보드·수익/주유 CRUD, 배민/쿠팡 화면·주유 알림 로컬 자동수집, SHA-256 검증 JSON/CSV 백업·복원 및 7일 자동 스냅샷).
