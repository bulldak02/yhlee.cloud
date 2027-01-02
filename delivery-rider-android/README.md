# delivery-rider-android (`배달·주유 자동기록`)

배민커넥트·쿠팡이츠 배달파트너의 일별 배달 수익과 오토바이 주유 결제 알림을 `https://delivery.yhlee.cloud` 대시보드에 자동 기록하는 개인용 Android 컴패니언 앱입니다.

## 주요 기능
1. **배달 화면 자동 수집 (`RiderAccessibilityService`)**
   - `canPerformGestures="false"` 순수 읽기 전용 접근성 서비스(터치/클릭 권한 없음, 화면 캡처 차단 `FLAG_SECURE` 환경에서도 UI 텍스트 트리 읽기 가능).
   - **배민커넥트 (`com.woowahan.bros`)**: `배달내역` 화면의 `운행일` + `배달건` + `배달료 합계`를 자동 추출.
   - **쿠팡이츠 배달파트너 (`com.coupang.mobile.eats.courier`)**: `내 수입` → `일별 배달 수수료` 화면의 `MM/DD 요일 배달 N건 X원` 항목 전체를 자동 추출.
   - `POST /api/webhook/screen-sync`로 스마트 Upsert 전송(오프라인 시 `QueueDbHelper` 2시간 주기 재전송 대기열 적재).
2. **주유·정산 알림 자동 기록 (`RiderNotificationService`)**
   - 주유소 결제 알림을 `/api/webhook/fuel`로 전송(2만 원 이상 자동차 주유는 서버에서 자동 제외).
   - 정산/입금 알림을 `/api/webhook/notify`로 전송.

## 빌드 및 macOS USB 설치 방법

Android `build-tools`(`aapt2`)가 x86_64 바이너리이므로 Apple Silicon Mac에서는 `--platform linux/amd64`로 빌드한다. 기존 서명 키(`release.keystore`, 로컬 `0600` 보관)를 유지해야 데이터 삭제 없이 덮어쓰기 업데이트가 가능하다.

```bash
cd <project-root>/delivery-rider-android
# 로컬 .keystore_pass 파일(권한 0600)을 BuildKit 시크릿으로 주입해 이미지 레이어에 암호가 남지 않도록 빌드
docker build --platform linux/amd64 \
  --secret id=keystore_pass,src=./.keystore_pass \
  -t delivery-rider-android-builder .
cid=$(docker create --platform linux/amd64 delivery-rider-android-builder)
docker cp "${cid}:/project/app/build/outputs/apk/release/app-release.apk" ./out/delivery-rider-notifier.apk
docker rm "$cid"

# macOS 26.x + Samsung USB 3.0 환경에서는 ADB_LIBUSB=1 필수
ADB_LIBUSB=1 ~/.local/bin/adb install -r ./out/delivery-rider-notifier.apk
```

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 민감 정보(비밀번호, 키스토어 암호, 토큰, 실제 개인 정보)는 이 문서에 기록하지 않는다.

### [2027-01-02 #74] `v1.7.57` (`versionCode 76`) 퀵 오버레이에 `📷 단속` 후면카메라 제보 아이콘 및 ON/OFF 토글 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,MainActivity.kt}}`, `README.md`
- **내용**: 퀵 오버레이(자유 배치·묶음 바 모두 지원)에 **`📷 단속`** 후면카메라 제보 버블(짧게 탭: 즉시/30초 GPS 자동 방향 제보 또는 측정 취소, 650ms 길게 누르기: 직전 제보 취소, 개별 위치 저장·초기화 지원)과 퀵 오버레이 설정 내 ON/OFF 체크박스(`show_camera`, 기본 ON)를 추가.

### [2027-01-02 #73] `v1.7.56` (`versionCode 75`) 연도별 조회(`◀ 📆 연도 ▶`) 및 기간 직접 선택(`🗓 기간 선택`) 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/rider/MainActivity.kt}`, `README.md`
- **내용**:
  - 홈 필터 바 하단에 **연도별 조회 바(`◀ | 📆 2027년 | ▶`)**와 **기간 직접 선택(`🗓 기간 선택`)** 버튼을 추가(`PeriodFilter.YEAR`, `PeriodFilter.CUSTOM_RANGE`).
  - `◀`/`▶` 원탭으로 작년·올해 전환, `📆 연도` 탭으로 연도 목록 선택, `🗓 기간 선택`에서 시작일/종료일 `DatePickerDialog` 및 빠른 기간 단축(`올해`·`작년`·`최근 30일`·`최근 90일`·`작년 상반기`·`작년 하반기`) 지원, 당일 포함 구간 실시간 시급(`includeLive`) 연동.

### [2027-01-02 #72] `v1.7.55` (`versionCode 74`) 상단 운행 알림 배너에 오늘 총 금액 실시간 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderRideService.kt,RiderAccessibilityService.kt,RiderFloatingHudService.kt}}`, `README.md`
- **내용**:
  - `RiderRideStateBus`에 오늘 총 수익(`todayTotalWon`, 서버 `/api/webhook/today-summary` 기준값 + 배달 완료 즉시 가산 델타, 날짜 변경 시 자동 초기화·지연 응답 역행 방지) 및 오늘 건수(`todayDeliveries`)를 추가.
  - `RiderRideService` 상단 고정 알림 배너(`buildNotification()`)에 **`총 XX,XXX원 · 상태 · 운행시간 · 주행거리`**(`BigTextStyle` 지원)를 표시하고, 운행 시작·단계 전환·30초 주기·배달 완료·화면/미션 동기화 시 자동 갱신되도록 연동(`RiderFloatingHudService`와 상태 공유).

### [2027-01-01 #71] `v1.7.54` (`versionCode 73`) 조리대기 5분 경과 시 3초 알림 팝업 자동 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,RiderRideStateBus.kt,RiderAccessibilityService.kt,RiderRideService.kt}}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.53`과 동일 패리티로 조리대기 상태가 건당 5분(300초)에 도달하면 **`[조리5분] ⏰ 조리대기 5분 경과`** 팝업(플랫폼·매장명·주문번호 표시)을 3초간 띄웠다가 자동 닫히도록 구현.

### [2027-01-01 #70] `v1.7.53` (`versionCode 72`) 배달 중 추가 수락 콜 제시금액 합산 누락 및 건수 불일치 오경보 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderAccessibilityService.kt}}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.52`와 동일 패리티로 쿠팡 배달중 상단 미니 콜 배너(`X,XXX원 | X.Xkm 주문 N건`) 캐싱·파싱, `수락`·`추가수락`·`즉시배정` 클릭 및 추가 배정 안내 자동 확정(45초 윈도우), 그리고 `RiderRideStateBus`의 완료 건수 vs 제시 건수 일치 검증(`lastCompletedCycleExpectedOrders == lastCompletedCycleOrders`)을 추가해 중간 합류 콜 누락·거짓 금액차이 경보를 해결.

### [2027-01-01 #69] `v1.7.52` (`versionCode 71`) 배민 새 날 어제 캐시 `오늘 수입` 가짜 1건 기록 차단 및 연도 경계 미래 날짜 방지
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.51`과 동일 패리티로 배민 지도 `오늘 수입 0원` 즉시 종료·어제 캐시 금액 차단·첫 비제로 금액 3초 안정화 가드(`>= 1,000원`) 및 `inferYear` 미래 날짜 차단을 적용.

### [2026-12-31 #68] `v1.7.51` (`versionCode 70`) 연속 후속콜 뒤 지도 복귀 시 배달료·사이클 합계 뻥튀기 및 다중 운행 사이클 키 충돌 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.50`과 동일 패리티로 지도 기준선 이후 완료 배너 누적액 차감(`pay - (prevSameDayPay + knownSinceMap)`), 미확정 1건 이하·`1,000~25,000원` 상한 적용, 배민 재시작 기준선 보호, 그리고 `event_key` 운행 세션 시작시각 포함으로 하루 다중 운행 덮어쓰기 방지.

### [2026-12-31 #67] `v1.7.50` (`versionCode 69`) 사이클 완료 시 누적 조리대기 시간 계산·팝업·로그·웹 동기화
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,QueueDbHelper.kt,MainActivity.kt}}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.49`와 동일 패리티로 사이클 구간 누적 조리대기 시간(`cycleCookWaitSec`)을 계산해 완료 팝업(`🍳 조리대기 X분 Y초 · 운행 X분 Y초`)·지연 배달료 업그레이드 팝업·앱 `콜·사이클 분석` 로그 및 웹훅(`/api/webhook/activity-logs` `cook_wait_sec`)에 자동 반영.

### [2026-12-31 #66] `v1.7.49` (`versionCode 68`) 휴식(`PAUSED`) 전환 시 퀵 오버레이·미니 HUD 자동 숨김 및 복귀 시 자동 재표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,RiderRideService.kt,RiderAccessibilityService.kt,RiderFloatingHudService.kt,MainActivity.kt}}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.48`과 동일 패리티로 `휴식` 상태 진입 시 퀵 오버레이(기본 ON) 및 선택 시 미니 HUD까지 즉시 자동 숨김하고, `콜대기`·`조리대기`·`배달중` 수동 전환 또는 쿠팡/배민 버튼 자동 재개 시 원래 위치에 자동 재표시.

### [2026-12-30 #65] `v1.7.48` (`versionCode 67`) 2건 이상 묶음배달 1건 사이클 조기종료 및 제시금액 오경보 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderAccessibilityService.kt}}`, `README.md`
- **내용**:
  - 2건 묶음 콜(`제시 8,142원` 등)을 수락했을 때 `픽업1→배달1→픽업2→배달2` 교차 동선이거나 같은 매장 연속 픽업이 누락되면 1건 배달 완료 시점에 가방 잔여 건수가 0으로 떨어져 **1건 사이클로 조기 완료 + 제시 2건 합계 대비 차액 오경보**가 울리던 버그를 수정.
  - `RiderRideStateBus`에 `cycleExpectedOrders` 및 `AcceptedOfferFee(platform, totalOrders)` 추적을 추가해, 수락·이관·중간 합류된 묶음 콜의 예정 건수(`unfulfilledBundleOrders`)가 남아 있고 배달 앱에 다음 배달이 존재(`hintPhase != WAIT_CALL`)할 때는 사이클을 진행중(`⏳ 1건 완료 (1건 남음)`)으로 유지하고 마지막 건 완료 시 합계 금액과 함께 정확히 종료하도록 개선(주문 취소·대기화면 복귀 시 즉시 해제).
  - 이미 `DELIVERING` 상태(`pickedUpCurrentOrder=true`)에서 같은 매장·연속 2번째 주문을 픽업하거나 4초 쿨다운 내 픽업이 발생한 경우에도 `recordSilentPickupStateLocked`로 가방 건수·픽업 기준점·`batchLastMilestone=PICKUP`을 누락 없이 반영하도록 보강.
  - 쿠팡 `배달 완료` 버튼 클릭 시 무조건 `WAIT_CALL`로 강제해 잔여 묶음 주문을 초기화하던 문제를 `hasRemainingSamePlatformOrder()` 확인으로 수정하고, `extractOfferFeeAndOrders`의 쿠팡·배민 다건 표기(`배달/총/묶음/멀티 N건`, `N건 묶음/동시/수락`, 단독 `2~6건`, `픽업지/배달지 2~6`) 인식을 확장.

### [2026-12-30 #64] `v1.7.47` (`versionCode 66`) `📷 단속제보` 설정 오열림 수정 및 30초 GPS 진행방향 자동계산 등록
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RearCameraNavEngine.kt,RiderRideService.kt,RiderFloatingHudService.kt,MainActivity.kt}}`, `README.md`
- **내용**: `delivery-ledger-android` `v2.1.46`과 동일 패리티로 홈 **`📷 단속제보`**(및 미니 HUD `📷`) 클릭 시 설정 창으로 빠지지 않고 항상 단속제보를 실행하도록 수정. 운행 중 직전 30초 GPS 궤적(정차 시 미초기화)으로 즉시 방향을 산출하거나, 비운행·정차 중 제보 시 현재 위치를 고정한 채 최대 30초간 GPS를 자동 수집해 진행 방향(후면카메라 단속 방향)을 계산한 뒤 로컬 DB 및 웹 서버(`/api/webhook/camera`)에 자동 등록.

### [2026-12-29 #63] `v1.7.46` (`versionCode 65`) 콜·픽업·완료·사이클 전용 분석 로그·웹 동기화 개편 (노이즈·`ok` 제거)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{QueueDbHelper.kt,RiderAccessibilityService.kt,MainActivity.kt},src/main/res/layout/activity_main.xml}`, `README.md`
- **내용**:
  - `QueueDbHelper` DB v3 → v4: `sync_logs`에 분석 6컬럼(`fee_won`, `expected_fee_won`, `cook_wait_sec`, `order_code`, `store_name`, `event_key`)과 `event_key` 제자리 Upsert 추가, 기존 `운행상태`·`배달화면`·`미션화면` 노이즈 행 정리 및 21컬럼 분석용 CSV(`ok` 컬럼 제거) 적용.
  - `RiderAccessibilityService`: `운행상태`의 로컬 DB 저장 및 웹 동기화 중단, `콜수락`·`픽업`·`완료`·`사이클`·`금액차이`를 구조화 필드와 함께 로컬 저장 및 `POST /api/webhook/activity-logs` 자동 동기화(지연 배달료 업그레이드 시 `event_key`로 웹·로컬 동시 제자리 갱신).
  - 앱 UI 필터를 `전체 / 🔄 사이클 / ✅ 완료 / 🍳 픽업`으로 개편하고 `ok` 표기 제거, 합계 금액·원/km·환산 시급 요약 표시.

### [2026-12-29 #62] `v1.7.45` (`versionCode 64`) 사이클 제시 금액 vs 실정산 합계 불일치 감지 · `삐용삐용삐용` 사이렌 경고음
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**: `delivery-ledger-android` `v2.1.44`와 동일 패리티로 배민/쿠팡 콜 제안 금액 자동 추출(묶음·중간 추가 콜 합산·후속 콜 자동 이관), 사이클 완료 시 제시 합계 vs 실정산 합계 불일치 감지(지연 업그레이드 포함), `AudioTrack` 3연속 **`삐용삐용삐용`** 경고음 + 차액 강조 팝업 + `금액차이` 로그(웹 자동 동기화) 및 설정 테스트 버튼 추가.

### [2026-12-29 #61] `v1.7.44` (`versionCode 63`) 앱 화면 캡처 허용 (`FLAG_SECURE` 제거)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/MainActivity.kt}`
- **내용**: `MainActivity.onCreate()`에 걸려 있던 `WindowManager.LayoutParams.FLAG_SECURE`를 제거해 앱 화면 스크린샷·화면 녹화를 자유롭게 할 수 있도록 허용 (`delivery-ledger-android`는 이미 미설정).

### [2026-12-29 #60] `v1.7.43` (`versionCode 62`) 배달 완료 팝업 사이클 박스 확대·거리/시간 색상 강조 및 사이클 합계 금액 표시
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**: `delivery-ledger-android` `v2.1.43`과 동일 패리티로 사이클 2행 확대 박스(제목 `14dp`, **`합계 X,XXX원`** 골드 배지 `15dp`, 거리 하늘색 `17dp` · 시간 주황색 `17dp`, `다음 콜 ▶` 칩)와 다건·지연 업그레이드 포함 사이클 합계 금액 누적(`recordDeliveryFeeForCycle`) 및 완료 활동 로그 합계 금액 기록을 반영.

### [2026-12-29 #59] `v1.7.42` (`versionCode 61`) 활동 로그 · 사이클 웹 자동 동기화, 1,000건 보관·필터·분석용 CSV 내보내기
- **변경 파일**: `app/{build.gradle.kts,src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/rider/{QueueDbHelper.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**:
  - `QueueDbHelper` DB `v2 → v3`: `sync_logs` 구조화 사이클 컬럼 추가 및 보관 한도 40건 → **1,000건** 확장, `buildActivityLogsCsv` 구현.
  - `RiderAccessibilityService`에서 완료 사이클(`사이클`)·운행 상태 전환(`운행상태`)을 `POST /api/webhook/activity-logs`로 웹 서버(`delivery.yhlee.cloud`)에 자동 동기화(오프라인 시 `pending_webhooks` 재전송 대기열 적재).
  - `📋 활동 · 사이클 · 전송 로그` 화면에 사이클 분석 요약, 카테고리 필터(`전체 / 🔄 사이클 / 🛵 운행 / 📱 동기화`), **`📤 CSV 저장`**, **`🌐 웹 분석`** 바로가기 추가.

### [2026-12-29 #58] `v1.7.41` (`versionCode 60`) 단속 DB·CSV 메뉴 중복 정리, 로컬 DB 중복 자동 제거 및 경고 거리 `100m` 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{MainActivity.kt,QueueDbHelper.kt,RearCameraNavEngine.kt}}`
- **내용**: `delivery-ledger-android` `v2.1.41`과 동일 패리티로 `단속 DB · CSV · 음성` 다이얼로그 중복 메뉴(오버레이·HUD·팝업 5종) 제거, `QueueDbHelper.deduplicateRearCameras()` 로컬 DB 중복 지점 자동 정리(반대 방향 쌍 보존), 경고 거리 `100m` 추가(`100 / 200 / 300 / 500m`) 및 `RearCameraNavEngine` 100m 정밀 반경·근접 경고 충돌 방지를 반영.

### [2026-12-29 #57] `v1.7.40` (`versionCode 59`) 콜 시작→픽업(중간 합류)→완료 사이클 추적 및 후속 콜 시작점 앵커링
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**: `delivery-ledger-android` `v2.1.40`과 동일 패리티로 사이클 추적(`RiderRideStateBus`)·배달 완료 팝업 사이클 배너(`DeliveryEventPopup`)·완료 사이클 `activity_logs`(`사이클`) 기록 및 설정 미리보기를 반영. 중간 픽업 합류 시 최초 콜 시작점 유지 + 건수 합산, 앞 건 모두 완료 시 후속 콜 대기 중이면 해당 완료 지점/시각을 다음 사이클 시작점으로 자동 앵커링(배민·쿠팡 동시 운행 교차 합류 포함).

### [2026-12-29 #56] `v1.7.39` (`versionCode 58`) 내비게이션형 후면단속 정밀 감지 엔진(`RearCameraNavEngine`) 전면 도입
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RearCameraNavEngine.kt,RiderRideService.kt}}`
- **내용**: 반대차선·교차로·평행 측도 오알림을 원천 차단하기 위해 내비게이션(TMap·카카오내비) 방식의 5중 검증 엔진 `RearCameraNavEngine`을 신규 구현. GPS 궤적 + 유턴 즉시 스냅 + 정차 후 재출발 12m 변위 검증 + GPS 베어링/물리 변위 교차 검증 + 카메라 도로 축 수직 이격(`camCrossTrack` ≤22~36m)·방위각 일치(≤30°)·주행 CPA·우측통행 편향 + 다중 프레임 단조 접근 확증 적용. GPS 폴링 `1초/5m` 상향 및 원터치 제보 시 검증된 방위각만 기록.

### [2026-12-29 #55] `v1.7.38` (`versionCode 57`) 팝업 계속 표시(유지) 설정 및 즉시 닫기 `확인` 버튼 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,MainActivity.kt}}`
- **내용**: 픽업·배달완료(`DeliveryEventPopup`) 및 후면단속(`CameraAlertPopup`) 팝업에 `FLAG_NOT_TOUCH_MODAL`을 적용하고 우측 **`확인`** 버튼을 추가해, 타이머(2~10초) 동작 중이라도 `확인`을 누르면 즉시 닫히도록 개선(팝업 바깥 영역 터치는 기존처럼 배달앱으로 그대로 통과). `⏱ 팝업 시간·투명도 설정`에 **📌 확인 누를 때까지 팝업 계속 표시** 스위치와 `계속` 프리셋을 추가해 자동 닫힘 없이 유지 가능.

### [2026-12-29 #54] `v1.7.37` (`versionCode 56`) 팝업 B안(좌우 2칸 비교형) 개편 및 주문번호별 픽업→완료 거리·시간 추적
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**: 픽업·배달완료 팝업을 **B안(상단 우측 주문번호 칩 `#2771KD`/`#6DW1` + 중간 좌우 2칸 비교 카드)**으로 개편. 좌측 칸은 기존 구간별 GPS 거리·순수 이동시간(`콜→픽업`·`픽업→픽업`·`픽업→배달`·`배달→배달`)을 유지하고, 우측 칸은 기존 배치 총거리 대신 **주문번호별 독립 추적(`RiderRideStateBus.trackedOrders`)**으로 픽업 시 `접수→픽업`, 배달완료 시 **`픽업→완료` 실배달 거리·소요시간**을 표시(주문번호 미감지 시 기존 총거리 자동 폴백). 다건 완료 배너·지도 수입 증가 업그레이드 경로 및 미리보기에도 주문번호 표시 연동.

### [2026-12-27 #53] `v1.7.36` (`versionCode 55`) 퀵 오버레이 다른 앱 자유 추가·검색 선택 목록 지원 (최대 8개)
- **변경 파일**: `app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,MainActivity.kt}}`
- **내용**: `AndroidManifest.xml` `<queries>`에 `MAIN/LAUNCHER` 인텐트 쿼리를 추가해 설치된 모든 앱(티맵·카카오내비·네이버지도·계산기·전화 등)을 검색·선택(최대 8개, 추천 앱 상단 정렬, 실제 앱 아이콘 표시)하여 퀵 오버레이에 자유 추가/삭제 가능. 자유 배치(개별 드래그 위치 저장)와 묶음 바(7개 이상 시 자동 2열 컴팩트 그리드) 양쪽 모두 지원.

### [2026-12-27 #52] `v1.7.35` (`versionCode 54`) 설정 화면 카드 테두리·구분선 정비 및 퀵 오버레이/팝업 최상단 분리
- **변경 파일**: `app/{build.gradle.kts,src/main/res/drawable/{bg_settings_card.xml,bg_settings_card_highlight.xml},src/main/res/layout/activity_main.xml,src/main/java/cloud/yhlee/rider/MainActivity.kt}`
- **내용**: 평면 단색 블록이던 `page_settings_hub` 전체 카드에 둥근 테두리(`bg_settings_card` / `bg_settings_card_highlight`)와 내부 구분선을 적용하고, 최상단에 **🎛 퀵 오버레이 · 팝업 · 미니 HUD** 전용 카드를 배치. 또한 경계선이 없던 `showCameraHubDialog()`의 `AlertDialog.setItems` 목록을 섹션 헤더 + 테두리·색상이 구분된 둥근 버튼 카드 목록으로 전면 개편.

### [2026-12-27 #51] `v1.7.34` (`versionCode 53`) 퀵 오버레이 쿠팡·배민 아이콘 전체화면 확대 긴급 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderQuickOverlayService.kt}`
- **내용**: `FrameLayout` 내부 `ImageView`/`ringOverlay`의 `MATCH_PARENT`가 `WindowManager.LayoutParams(WRAP_CONTENT)`와 결합해 쿠팡·배민 버튼이 화면 전체 크기로 팽창하던 버그를 수정. 내부 자식 뷰 모두 명시적 `sizePx × sizePx` 픽셀 레이아웃 + 자유 배치 창에 `exactWindowSize = true` 적용으로 정확한 정원(`40~68dp`) 크기로 고정.

### [2026-12-27 #50] `v1.7.33` (`versionCode 52`) 쿠팡이츠·배민커넥트 원탭 전환 + 볼륨 조절(+/-) 퀵 오버레이 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/java/cloud/yhlee/rider/{RiderQuickOverlayService.kt,MainActivity.kt,RiderRideService.kt,RiderAccessibilityService.kt}}`
- **내용**: 별도 오버레이 앱 없이 우리 앱 안에서 쿠팡이츠 배달파트너·배민커넥트(실제 앱 아이콘 로드, Android 11+ `<queries>` 선언) 원탭 전환 및 `AudioManager` 볼륨 조절(`+`/`−`) 플로팅 버튼을 띄우는 `RiderQuickOverlayService` 구현. **자유 배치(개별 드래그)**와 **묶음 바(일괄 드래그)** 양쪽 레이아웃, **운행 중 자동 / 항상 표시(상시)** 전환, 버튼별 ON/OFF, 볼륨 스트림(미디어/벨소리/알림음), 크기(`40~68dp`)·불투명도(`25~100%`) 실시간 슬라이더, 위치 잠금 및 위치 초기화 옵션을 `🎛 퀵 오버레이` 설정 창에 제공(기본 꺼짐으로 두 앱 동시 설치 시 중복 방지).

### [2026-12-27 #49] `v1.7.32` (`versionCode 51`) 픽업·배달완료 팝업 기본 5초 연장 및 시간·투명도 슬라이더 설정 추가
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}}`
- **내용**: 픽업·배달완료 팝업 기본 노출 시간을 `5초`로 늘리고, `후면단속 · HUD · 팝업 설정` 메뉴에 **⏱ 팝업 시간·투명도 설정** 다이얼로그를 추가. 표시 시간(`2~10초`, 프리셋 `3/5/7/10초`)과 팝업 불투명도(`30~100%`, 기본 `95%`, 프리셋 `40/60/80/100%`, 실시간 반영 및 다이얼로그 내 즉시 미리보기)를 슬라이더로 자유롭게 조절 가능하며, 불투명도 설정은 후면단속 경고 팝업에도 함께 적용.

### [2026-12-27 #48] `v1.7.31` (`versionCode 50`) 구간별 이동시간·총 소요시간 표시 및 4단 팝업 레이아웃 확장
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}}`
- **내용**: `RiderRideStateBus.tickOneSecond()`에서 배치 전체 소요시간(`batchElapsedSec`)과 구간 순수 이동시간(`batchLegMoveSec`, 조리대기 중 실제 주행 시 `>=6km/h` 보정 포함)을 초 단위로 추적해 픽업·배달완료 팝업에 구간 거리와 이동시간을 함께 표시(`📍 콜→픽업 1.2km · 이동 4분 10초`, `📍 픽업→배달 2.5km · 이동 6분 20초`). 누적/총 거리·총 소요시간은 별도 요약 행(`⏱ 누적 ...` / `🏁 N건 총 ...`)으로 분리하고, 팝업 카드 폭(`최대 440dp`)·최소 높이(`112dp/94dp/76dp`)·배지(`52dp`)·노출시간(`4.2초`)을 넉넉하게 확장.

### [2026-12-27 #47] `v1.7.30` (`versionCode 49`) 픽업·배달완료 구간별 GPS 주행거리 표시(콜→픽업 · 픽업→픽업 · 픽업→배달 · 배달→배달)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}}`
- **내용**: 단건·다건(묶음/연속 배차) 전 구간에서 이전 마일스톤(콜 수락 / 직전 픽업지 / 직전 배달지) 기준 GPS 구간 거리를 계산해 픽업 완료 팝업(`📍 콜→픽업 X.Xkm`, 다건 연속 픽업 `📍 픽업→픽업 X.Xkm (누적 Y.Ykm)`, 배달 후 추가 픽업 `📍 배달→픽업 X.Xkm (누적 Y.Ykm)`)과 배달 완료 팝업(단건 `📍 픽업→배달 X.Xkm (총 Y.Ykm)`, 다건 중간 `📍 픽업→배달 X.Xkm (누적 Y.Ykm)`, 다건 최종 `📍 배달→배달 X.Xkm · N건 총 Y.Ykm`)에 표시. `DELIVER_UPGRADE`/지도 수입 보강 팝업 및 수동 전환에서도 구간 거리를 유지하고, 팝업 미리보기에서 3단계(콜→픽업 · 픽업→픽업 · 픽업→배달) 시퀀스를 확인할 수 있도록 갱신.

### [2026-12-27 #46] `v1.7.29` (`versionCode 48`) 픽업·배달완료·단속카메라 팝업 박스 확장 및 글자 잘림 해소
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt}}`
- **내용**: 로컬 `v2.1.29`와 동일하게 `DeliveryEventPopup`·`CameraAlertPopup` 창 너비를 화면 폭(`screenW - 20dp`, `300~420dp`) 기준으로 확장하고, 텍스트 영역 `weight=1f`·`maxLines=2`·`COMPLEX_UNIT_DIP` 크기·최소 높이/여백을 보강해 3줄 완료 팝업과 주행거리 문구가 잘리지 않도록 개선.

### [2026-12-27 #45] `v1.7.28` (`versionCode 47`) 배달 수락~최종 완료 주행거리 자동 계산 및 완료 팝업 표시 (단건·다건 묶음 지원)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,DeliveryEventPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**: 로컬 `v2.1.28`과 동일하게 콜 수락(`주문 수락`/`배차수락`) 또는 배차 진입 시점부터 최종 배달 완료(`WAIT_CALL` 복귀)까지의 실제 GPS 주행거리를 계산해 마지막 완료 팝업에 `📍 주행 X.Xkm`(2건 이상 묶음은 중간 완료 건은 누적 유지 후 마지막 건 종료 시 `📍 N건 주행 X.Xkm`) 강조 줄로 표시하고, 미리보기 및 `[POPUP]` 덤프(`dist=...km`)에도 반영.

### [2026-12-26 #44] `v1.7.27` (`versionCode 46`) 앱 복귀 직후 기본 대기 지도 순간 노출로 인한 가짜 배달완료 원천 차단 & 상호명 `'원'` 오필터 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt}`
- **내용**: 로컬 `v2.1.27`과 동일하게 쿠팡 복귀 스켈레톤 직후 4.5초 가드 + 연속 8초 대기 디바운스 + 실제 촬영/전달 제출 또는 지도 수입(`￦`/`오늘 수입`) 증가 근거가 있을 때만 대기 복귀 완료 팝업을 띄우도록 변경해 복귀 가짜 `배달 완료(0원)`를 원천 차단하고, `extractStoreName`에서 이름에 `'원'`이 포함된 상호명이 건너뛰어져 `"주문 번호"`로 표시되던 버그를 수정.

### [2026-12-26 #43] `v1.7.26` (`versionCode 45`) 쿠팡 앱 복귀 순간 `오프라인` 스켈레톤 가짜 배달완료·취소 알림 오인식·다건 픽업 중복 원천 차단
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideStateBus.kt,RiderAccessibilityService.kt,DeliveryEventPopup.kt}}`
- **내용**: 로컬 `v2.1.26`과 동일하게 쿠팡 복귀 순간 `지도/NAVER/오프라인` 스켈레톤으로 인한 반복 가짜 배달완료·조리대기 초기화를 원천 제거하고, 주문 취소 안내(`현재 주문이 취소되었습니다`/`보상금 지급, 배달 완료율 영향 없음`) 오인식 차단, 픽업 완료 주문코드 중복 방지(`pickedUpOrderKeys`), 다건 후속 픽업 이동 시 `markHeadingToStore`, 팝업/덤프 `[웹]` 태그 및 대기화면 반복 덤프 억제를 적용.

### [2026-12-26 #42] `v1.7.25` (`versionCode 44`) 쿠팡 신규주문 OFF 토스트(`남은 배달 완료 후 운행을 종료합니다.`) 픽업 오인식 차단
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt}`
- **내용**: 로컬 `v2.1.25`와 동일하게 `classifyCtaText`에서 스낵바/안내 문구(`남은배달`, `운행`, `종료`, `합니다`, `습니다`, `그만`)를 제외하고 쿠팡 `픽업` 화면에서의 `DELIVER_COMPLETE` 오발동을 이중 차단.

### [2026-12-25 #41] `v1.7.24` (`versionCode 43`) 후면카메라 알림 사각지대 해소 & 바로 픽업 팝업 보강
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{RiderRideService.kt,RiderAccessibilityService.kt,QueueDbHelper.kt}}`
- **내용**: 로컬 `v2.1.24`와 동일하게 후면카메라 방위각 유지 30초→180초, 1차 예고 30m~확장, 지하차도/커브 허용 각도·정확도 완화, `[POPUP] CAM` 진단 로그 추가, 공유 카메라 양방향 중복 보호 및 바로 픽업(`WAIT_COOK` 미경유 즉시 픽업) 팝업 발동을 적용.

### [2026-12-25 #40] `v1.7.23` (`versionCode 42`) 픽업·배달완료·단속카메라 팝업 미표시 근본 수정 (`TYPE_ACCESSIBILITY_OVERLAY`)
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RiderAccessibilityService.kt,MainActivity.kt}}`
- **내용**: 로컬 `v2.1.23`과 동일하게 `AccessibilityService` 기반 `TYPE_ACCESSIBILITY_OVERLAY` 최우선 렌더링(Android 12+ 배달앱 오버레이 숨김 우회), `createWindowContext` 폴백, `alpha=1f` + `Animation_Toast` 즉시 표시(3.5초), 실제 `wm.addView` 결과(`lastShowDetail`) 로깅 및 마이페이지 동일 파싱 덤프 60초 1회 억제를 적용.

### [2026-12-25 #39] `v1.7.22` (`versionCode 41`) 배민 수익 파밍·비운행 화면 보호·2단계 전달완료·2콜 개별 조리대기 전면 보강
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt}`
- **내용**: 로컬 `v2.1.22`와 동일하게 ① 배민 `배달내역` 과거 `전달완료` 배지로 인한 `배달중`/유령완료 오작동 차단(`isStrictNonRideScreen`) ② 배민 06:00 운행일 경계·`마이페이지` 탭 550ms 레이스 가드 및 기본 `오늘` 탭 정상 파밍 ③ 배민 `배달완료/배달료` 배너 및 지도 `오늘 수입` 실시간 서버 동기화 보강 ④ 배민 2단계 `전달 완료` 확인창·시트 접힘 주문 전환·2콜 개별 조리대기시간 계산 및 배민 대기화면 덤프 60초 1회 억제를 적용.

### [2026-12-25 #38] `v1.7.21` (`versionCode 40`) 쿠팡·배민 다건 픽업/배달완료 팝업 오발동 및 미표시 근본 수정
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,RiderRideStateBus.kt,RiderAccessibilityService.kt}}`
- **내용**: 로컬 `v2.1.21`과 동일하게 다건 배달 완료 시 `픽업 완료` 오발동 차단, 쿠팡 접힌 매장 픽업 시트·연속 2콜 픽업 감지·`380ms` 빠른 스캔, 2차 연속 배달 완료 `completionKey`·쿠팡 지도 `￦` 차액 보강 및 진단 로그 회전 대기화면 중복 억제(`48KB`·`[POPUP]` 기록)를 적용.

### [2026-12-25 #37] `v1.7.20` (`versionCode 39`) 픽업완료(조리대기시간)·배달완료(배달료) 3초 플로팅 팝업 + 미리보기
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{DeliveryEventPopup.kt,CameraAlertPopup.kt,RiderRideStateBus.kt,RiderAccessibilityService.kt,RiderRideService.kt,MainActivity.kt}}`
- **내용**: 로컬 `v2.1.20`과 동일하게 운행 중 픽업 완료 시 **조리대기시간 3초 팝업**, 배달 완료 시 **배달료(가격)·완료 건수 3초 팝업**(`DeliveryEventPopup.kt`)을 배민·쿠팡 앱 위에 터치 방해 없이 띄웠다 사라지게 구현하고 `📷 후면단속 · HUD 설정`에 `🍳 픽업·배달완료 3초 팝업 미리보기` 메뉴를 추가.
- **배포**: GitHub `main` 푸시 → `.github/workflows/android-release.yml` 자동 서명 빌드 → `delivery.yhlee.cloud` 자동 게시 및 백그라운드 자동 업데이터 연동.

### [2026-12-25 #36] `v1.7.19` (`versionCode 38`) 배민·쿠팡 앱 위 2초 후면단속 경고 팝업 오버레이 + 미리보기
- **변경 파일**: `app/{build.gradle.kts,src/main/java/cloud/yhlee/rider/{CameraAlertPopup.kt,RiderRideService.kt,MainActivity.kt}}`
- **내용**: 로컬 `v2.1.19`과 동일하게 운행 중 후면단속 1차 접근 예고·2차 과속 감속 경고 시 배민·쿠팡·내비 앱 상단 중앙에 터치 투과(`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`) 제한속도 표지판형 경고 팝업을 **2.2초간** 띄웠다가 자동으로 사라지게 구현(`CameraAlertPopup.kt`)하고, `📷 후면단속 · HUD 설정`에 `👀 후면카메라 2초 경고 팝업 미리보기` 추가.
- **배포**: GitHub `main` 푸시 → `.github/workflows/android-release.yml` 자동 서명 빌드 → `delivery.yhlee.cloud` 자동 게시 및 폰 백그라운드 업데이터 연동.

### [2026-12-24 #35] `v1.7.18` (`versionCode 37`) GitHub Actions 연동 백그라운드 자동 업데이터 + 원탭 설치 배너·알림
- **변경 파일**: `app/{build.gradle.kts,src/main/{AndroidManifest.xml,res/{xml/file_paths.xml,layout/activity_main.xml},java/cloud/yhlee/rider/{AppUpdater.kt,AppUpdateWorker.kt,BootReceiver.kt,MainActivity.kt}}}`, `out/{delivery-rider-notifier.apk,version.json}`
- **내용**:
  - **백그라운드 감지·사전 다운로드 (`AppUpdater.kt`, `AppUpdateWorker.kt`, `BootReceiver.kt`)**: `WorkManager` 4시간 주기(재부팅 후 자동 재등록) 및 앱 복귀 시(30분 스로틀) `GET /api/webhook/app/info`의 `web` 버전을 확인하고, 새 `version_code` 감지 시 백그라운드에서 서명 APK 자동 다운로드 + ZIP 헤더·SHA-256 무결성 검증 완료 후 알림(`📦 배달장부 웹 연동 vX.Y.Z 준비됨`)과 홈 상단 원탭 업데이트 배너 표시.
  - **설정 허브 수동 확인 + 원탭 설치 (`FileProvider` + `REQUEST_INSTALL_PACKAGES`)**: `⚙️ 설정` 허브에 현재 버전·자동 확인 상태 카드 및 `지금 업데이트 확인 · 다운로드` 버튼 추가, 최초 1회 출처 허용 후 복귀 시 자동 설치 창 실행.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 서명 빌드(`v1.7.18`, `2,244,388 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`)·SHA-256 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `37 GiB`) 확인.

### [2026-12-24 #34] `v1.7.17` (`versionCode 36`) 배민 마이페이지 자동수집 오차단 버그 수정 + 서버 동기화 직후 홈 자동 새로고침
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderAccessibilityService,RiderNotificationService,RetryWorker,MainActivity}.kt`
- **내용**:
  - **배민 마이페이지 오차단 버그 수정 (`RiderAccessibilityService.kt`)**: 로컬 `v2.1.17`과 동일하게 마이페이지 하단 `"정산내역"` 메뉴 버튼과 React Native 백그라운드 지도 스택에 의한 오차단 제거(`isStrictSettlementDetailScreen`, `isForegroundMapScreen`), 지도 `오늘 수입` `SharedPreferences` 영구 캐시, `오늘`/`어제`/`마이페이지`/`배달내역` 클릭 추적 및 즉시 재스캔 추가.
  - **서버 동기화 직후 홈 대시보드 즉시 자동 갱신 (`RiderAccessibilityService`, `RiderNotificationService`, `RetryWorker`, `MainActivity`)**: 웹훅 전송 성공 시 `RiderAccessibilityService.notifyServerSynced()`로 타임스탬프를 갱신하고, `MainActivity`의 `onResume()`·`rideTicker`(1초 주기)가 새 동기화를 감지하는 즉시 `fetchDashboardAsync(force = true)`를 실행해 앱 복귀 직후 네트워크 응답 지연으로 구 데이터가 남던 현상 해결.
- **검증**: 실기기 덤프 7종 단위 검증 통과, `--platform=linux/amd64` 기존 `release.keystore` 서명 빌드(`v1.7.17`, `2,232,036 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `36 GiB`) 확인.

### [2026-12-24 #33] `v1.7.16` (`versionCode 35`) 후면단속카메라 내비게이션형 전방 예측 경고 + 제보 시 주행 방위각 자동 기록
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/RiderRideService.kt`
- **내용**: 로컬 `v2.1.16`과 동일하게 `RiderRideService.checkRearCameras`를 내비게이션형 전방 예측 엔진(전방 코리더 `≤ 38°`/측면 `≤ 50~70m` + 단속 방위각 `≤ 55°` 일치 + 실제 접근·속도 `≥ 10km/h` + 통과 후 60초 잠금 + 이동 GPS `2s/8m` + 1차 예고·2차 과속 시만 감속 경고)으로 전면 교체하고, `reportCurrentCamera()` 원터치 제보 시 현재 진행 방위각을 자동 저장하도록 개선.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.16`, `2,230,884 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-24 #32] `v1.7.15` (`versionCode 34`) 운행 종료 서버 전송 스레드 조기 취소 버그 수정 + 15초 자동 임시저장·중단 자동복구
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRideService,MainActivity}.kt`
- **내용**:
  - **운행 종료 서버 전송 유실 버그 수정 (`RiderRideService.kt`)**: `stopSessionAndUpload()`가 `/api/webhook/ride` 전송을 `bgExecutor`에 넣자마자 즉시 `stopSelf()` → `onDestroy()` → `bgExecutor.shutdownNow()`를 호출해 전송·재전송 대기열 적재가 중도 취소되던 버그 수정. 서버 응답 또는 `QueueDbHelper` 대기열 저장이 끝난 뒤에만 `stopSelf()`를 호출하고 `onDestroy()`는 graceful `bgExecutor.shutdown()`으로 변경.
  - **15초 자동 임시저장 및 앱 업데이트·강제종료 자동복구 (`RiderRideStateBus.kt`, `RiderRideService.kt`, `MainActivity.kt`)**: 운행 중 15초마다·단계 변경마다 `filesDir/active_rider_draft.json`에 원자적 저장하고, 앱 업데이트나 OS 강제종료로 미저장된 운행이 남아 있으면 다음 실행(`MainActivity.onCreate`) 또는 다음 운행 시작 시 서버로 자동 복구 전송(실패 시 재전송 대기열 적재).
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.15`, `2,228,956 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(내장 SSD 여유 `37 GiB`) 확인.

### [2026-12-24 #31] `v1.7.14` (`versionCode 33`) 배민 마이페이지 자동수집·배달내역 재스캔 + 당일 다회 운행 1개 통합 지도·동영상 생성
- **변경 파일**: `app/build.gradle.kts`, `gradle.properties`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderAccessibilityService,ApiClient,RiderRouteVideoExporter,RiderRouteMapView,MainActivity}.kt`
- **내용**:
  - **배민 수익 누락 해결 (`RiderAccessibilityService.kt`)**: 로컬 `v2.1.14`와 동일하게 배민 지도 `오늘 수입` 캐싱 + `마이페이지` 안전 파싱(3중 날짜 검증) + `배달내역` 로딩 지연 시 `650ms` 1회 자동 재스캔(`700ms` 빠른 간격) + 과거 영수증 상세 `isReceiptDetail` 오인 차단 적용.
  - **당일 다회 운행 1개 통합 지도·동영상 (`ApiClient.kt`, `RiderRouteVideoExporter.kt`, `RiderRouteMapView.kt`, `MainActivity.kt`)**: `GET /api/webhook/rides-by-date/:work_date`(`fetchRidesByDate`, 개별 조회 폴백 포함) + `mergeDailyDetails`(세션 경계 `[lat, lng, 1]` break 플래그·연속 마커 번호·시간/거리 합산) 추가. `운행` 탭 상단 `🎬 오늘 운행 전체 통합` 버튼, 날짜별 통합 카드, 개별 지도 다이얼로그 내 `🔗 전체 N회 통합` 전환 버튼 제공.
  - **빌드 안정화 (`gradle.properties`)**: `org.gradle.workers.max=2` 추가.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.14`, `2,226,600 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af` 확인.

### [2026-12-24 #30] `v1.7.13` (`versionCode 32`) 미니 HUD 투명도 실시간 조절 + 잘못 제보한 후면단속 지점 취소·목록 삭제·동기화 정리
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{SecureStore,RiderFloatingHudService,QueueDbHelper,ApiClient,RiderRideService,MainActivity}.kt`
- **내용**: 로컬 `v2.1.13`과 동일하게 ① HUD 상단 `◐` 원터치 투명도 순환(`90→70→50→30→100%`) 및 앱 내 `🪟 미니HUD` 길게 누르기/`후면단속 · HUD 설정` 실시간 `SeekBar(25~100%)` 조절 ② HUD `📷` 길게 누르기(`ACTION_UNDO_LAST_CAMERA`)·`↩️ 방금 제보 취소`·`📋 등록 지점 보기 · 삭제`로 폰과 서버(`POST /api/webhook/camera/delete-near`) 동시 삭제 ③ `QueueDbHelper.replaceSharedCameras` 트랜잭션 교체로 웹에서 삭제된 지점의 폰 캐시 자동 정리 적용.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.13`, `2,219,168 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.518 GB` 회수, 내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-24 #29] `v1.7.12` (`versionCode 31`) 배민 대기화면 `배달중` 고정 버그 수정 · 콜 수락 후 운행 시작 즉시 감지 · 수동 전환 자동 복귀 보강
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService,RiderRideService}.kt`
- **내용**: 로컬 `v2.1.12`와 동일하게 ① 배민 실시간 대기 지도(`지도`+`NAVER`)의 하단 시트 `프로모션`/`배달미션`/`마이페이지`가 `NON_RIDE_SCREEN_MARKERS`에 걸려 `배달중 → 콜대기` 복귀를 막던 버그 수정(`!isLiveMapScreen && ctas.isEmpty()`, `looksLikeMissionScreen` 실시간 지도 제외) ② `신규배차를 켜고`·`대기 주문은 온라인 상태에서만`·지도 단독 `오프라인` 대기 감지 추가 ③ `startSession()` `lastPhaseSwitchMs = 0L` + `requestImmediatePhaseScan()`(`0ms`/`800ms`) + 시작 15초 내 빠른 스캔(`200~500ms`)으로 콜 수락 후 운행 시작 시 즉시 활성 주문 감지 ④ 수동 전환 시 `activeOrderPlatform` 초기화, 동일 단계 확인 시 25초 보호 즉시 해제, 명시적 완료 팝업 `bypassClickHold = true` 적용.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.12`, `2,214,848 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`2.728 GB` 회수, 내장 SSD 여유 `37 GiB`) 확인.

### [2026-12-23 #28] `v1.7.11` (`versionCode 30`) 공식 완료건수 우선 일치 · 유령 중복 카운트 차단 · 배터리 절전 최적화 (GPS·HUD·접근성·메일 SSE)
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/rider/{RiderRideStateBus,RiderRouteVideoExporter,MainActivity,RiderRideService,RiderFloatingHudService,RiderAccessibilityService,MailPushClient,MailPushService}.kt}`
- **내용**:
  - 로컬 `v2.1.11`과 동일하게 ① 동영상·PNG·동선 지도 모달에서 당일 공식 건수(`detail.dayDeliveries > 0`) 우선 적용 ② `RiderRideStateBus` 배달 완료 후 25초 `WAIT_CALL → DELIVERING` 유령 역전환 차단 ③ `RiderRideService` `GPS_PROVIDER`(`4s / 12m`) 단독 사용(`NETWORK_PROVIDER` 폴백 전용화)으로 `Google Play 서비스` 백그라운드 부하 제거 및 알림바 `15초` 주기화 ④ `RiderFloatingHudService` 화면 꺼짐(`ACTION_SCREEN_OFF`) 시 갱신·HTTP 폴링 완전 정지 및 화면 켜짐 시 적응형 주기(운행 `1s`/HTTP `45s`, 대기 `5s`/HTTP `120s`) ⑤ `RiderAccessibilityService` 화면 꺼짐 즉시 반환 + IPC 전 스로틀(`0ms`/`500ms`/`1.1s`/`3.5s`) + `notificationTimeout="500"` 적용.
  - **메일 실시간 SSE 절전 (`MailPushClient.kt`, `MailPushService.kt`)**: 서버 `webmail` `/api/push/stream` `240s` 사이클 / `45s` keepalive 전환에 맞춰 `readTimeout`을 `90s`, 정상 재연결 대기를 `2s`로 조정해 모바일 LTE 라디오 깨어남 빈도를 약 1/3~1/4로 축소(새 메일 즉시 푸시 유지).
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.11`, `2,213,696 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.561 GB` 회수, 내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-23 #27] `v1.7.10` (`versionCode 29`) 동영상 하단 운행 요약표 아웃트로 및 전 화면 시·분 단위 통일
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{MainActivity,RiderRouteVideoExporter}.kt`
- **내용**: 로컬 `v2.1.10`과 동일하게 동영상 마지막 4초 하단 아웃트로 카드에 `운행시간 · 콜대기 · 조리대기 · 배달중` 4열 요약표(시·분 변환) + 3색 비율 바 + `yhlee.cloud` + `주행거리 · 완료건수`를 통합 표시하고, 운행 목록·실시간 타이머·동선 지도 모달·PNG 공유 카드의 모든 시간 표기를 `formatDurHM` 시·분 단위로 통일.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.10`, `2,213,168 bytes`), `unzip -tq`·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.516 GB` 회수, 내장 SSD 여유 `35 GiB`) 확인.

### [2026-12-22 #26] `v1.7.9` (`versionCode 28`) 동선 동영상·지도 8건 끊김(600점 GPS 상한) 근본 해결 · 기존 기록 자동 복원 · `yhlee.cloud` 엔딩 아웃트로 추가
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRideService,RiderRouteVideoExporter,RiderRouteMapView}.kt`
- **내용**: 로컬 `v2.1.9`와 동일하게 ① `trackPoints < 600` 컷오프 제거(`10,000점` 자동 데시메이션 + 저장 시 마커 정점 보존 `2,400점` 균등 리샘플링, 마커 상한 `800개`) ② 이미 잘려 저장된 과거 운행(38건 등) 자동 꼬리 복원(`reconstructTruncatedTail`) ③ 누적 거리(`cumDist`) 등속 재생·동적 길이(`14~24초`)·타일 예열 확장(마커 포함 최대 280장·`RGB_565`·`followZoom 14~16`)·`MediaCodec` `drain()` 안정화 ④ 영상 우하단 상시 `yhlee.cloud` 배지 + 마지막 3초 **`yhlee.cloud`** 아웃트로 시그니처 카드(PNG 푸터도 `yhlee.cloud` 통일) 및 `finishAndExport()` 중복 전송 차단 적용.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.9`, `2,212,304 bytes`), `unzip -tq`·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(키스토어 미복사), `docker builder prune -af`(`4.516 GB` 회수, 내장 SSD 여유 `36 GiB`) 확인.

### [2026-12-16 #25] `v1.7.8` (`versionCode 27`) 주유 알림 파밍 확장 (`에스지에너지` · 우리카드 마스킹 `주식회사 에스*` · 멀티라인 알림 지원)
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/RiderNotificationService.kt`
- **내용**: `classifyNotification` 주유 키워드에 `에스지에너지`, `에스오일`, 우리카드 마스킹 표기(`주식회사 에스*`, `주식회사에스*`, `(주)에스*`, `(주) 에스*`)를 추가하고 InboxStyle 멀티라인 알림(`Notification.EXTRA_TEXT_LINES`) 수집을 지원(서버 `delivery-earnings`에서 `에스지에너지`로 통합·중복 제거).
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.8`, `2,209,020 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`4.49 GB` 회수, 내장 SSD 여유 `22 GiB`) 확인.

### [2026-12-16 #24] `v1.7.7` (`versionCode 26`) 배민 2건 이상 묶음배달 고유 주문키 2줄 결합 및 다건 완료 팝업 감지 수정
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt`
- **내용**: 로컬 `v2.1.7`과 동일하게 배민 `주문정보` 2줄 결합 고유 주문키(`T2IV0000-6DW1` vs `T2IV0000-6C3B`, 폴백 `store:가게명`, 덤프 헤더 `ord=` 출력)를 적용해 1차 매장 픽업 후 2차 매장 이동 시 `조리대기 → 배달중`이 즉시 전환되도록 수정하고, 배민 다건 완료 팝업(`배달완료` + `배달료` + `배달 이어서 하기`) 감지 및 주문별 중복 없는 완료(+1)·전달 마커 기록을 추가.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.7`, `2,208,884 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리 확인.

### [2026-12-15 #23] `v1.7.6` (`versionCode 25`) 배민커넥트 콜 수락·QR 픽업·배달중·타 앱 간섭 5대 버그 정밀 수정
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService}.kt`
- **내용**: 로컬 `v2.1.6`과 동일하게 ① 배민 하단 고정 안내문(`배차 수락시점부터...`) 오탐 제거 및 `OFFER_BUTTON_EXACT_LINES` 단독 줄 정확 매칭(`배달리스트` 대기 탭·배달 중 신규 배차 팝업 안전 차단) ② 배민 `ai-mode-delivery-status-cta-button` 최우선 수집(`isPrimaryContainer=true`) 및 동일 주문 잔상 역전환 방지 ③ QR/바코드 픽업 감지 및 스캔 직후 `전달 사진 촬영`/`전달지로 이동해주세요` 0.5초 즉시 `배달중` 전환 ④ `RiderRideStateBus.activeOrderPlatform` 기반 배민·쿠팡 타 앱 대기화면 간섭 차단을 반영.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.6`, `2,208,364 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`2.73 GB` 회수, 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-15 #22] `v1.7.5` (`versionCode 24`) 배민커넥트 조리대기 자동감지 수정 (깊은 React Native 뷰 탐색 확장 · 콜 제안 팝업 오탐 차단)
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt`
- **내용**: 로컬 `v2.1.5`와 동일하게 React Native 중첩 깊이 `25 → 64`(노드 상한 `2500`, 클릭 탐색 `4 → 10`, 덤프 깊이 `d=/n=` 진단 표시) 확장, 조리 중 비활성 `PICKUP_COMPLETE`·`COOK_WAIT_STATUS_MARKERS` 감지 추가, 수락 전 콜 제안 팝업(`2건 모두 수락`/`모두 거절`) 배달중 오탐 차단 및 배민 대기 문구 `"가까운 배차를 찾고"` 보강.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.5`, `2,206,788 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`2.73 GB` 회수, 내장 SSD 여유 `24 GiB`) 확인.

### [2026-12-13 #21] `v1.7.4` (`versionCode 23`) 지도·PNG(`1080×1560`)·타임랩스 MP4(**Full HD `1080×1920 @ 10 Mbps`**) 초고화질 업그레이드 및 글자 깨짐 해결
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRouteMapView,RiderRouteVideoExporter,MainActivity}.kt`
- **내용**: 로컬 `v2.1.4`와 동일하게 타일 바이리니어 보간(`FILTER_BITMAP_FLAG | DITHER_FLAG`) + 텍스트 `SUBPIXEL_TEXT_FLAG` + 선명한 `1.0~1.25×` 타일 배율을 적용하고, 이미지 저장을 백그라운드 브이월드 타일 선로딩 기반 **Full HD `1080×1560` 무손실 PNG**로, 영상 저장을 **Full HD `1080×1920 @ 10 Mbps` 30fps H.264 MP4**(180장 타일 선로딩, `720×1280 @ 6 Mbps` 안전 폴백 포함)로 업그레이드.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.4`, `2,206,292 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영(외장 SSD 키스토어 제거), 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `13Gi`) 확인.

### [2026-12-13 #20] `v1.7.3` (`versionCode 22`) 앱 내 브이월드 동선 지도 **`📸 이미지 저장(PNG)`** 및 하드웨어 **`🎬 타임랩스 동영상 저장(MP4)`** 탑재
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRouteMapView,RiderRouteVideoExporter,MainActivity}.kt`
- **내용**: 로컬 `v2.1.3`과 동일하게 운행 동선 지도 다이얼로그에 **`📸 이미지 (PNG)`** (`Pictures/배달장부/`) 및 내장 `MediaCodec(H.264)` + `MediaMuxer` 기반 **`🎬 동영상 (MP4)`** (`720×1280` 30fps, `Movies/배달장부/`, 브이월드 타일 사전 예열·부드러운 카메라 추적·실시간 건수/수익/거리 카운터·말풍선 팝업·줌아웃 피날레) 기능을 탑재.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.3`, `2,202,168 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #19] `v1.7.2` (`versionCode 21`) 2콜·3콜 묶음배달 조리대기·배달완료 자동감지 3대 버그 수정
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService}.kt`
- **내용**: 로컬 `v2.1.2`와 동일하게 ① 1차 매장 픽업 후 2차 매장(`매장 도착` CTA 또는 시트 접힘 `픽업 + 주문 번호`) 이동 시 주문코드 변경 감지로 즉시 `조리대기 → 배달중` 전환 및 1차 픽업 마커 기록 ② `"실제 배달을 완료하신 후 사진 촬영을 진행해 주세요."` 팝업의 `콜대기` 오전환 차단 + 영수증 화면(`상세 수입 내역`·`완료 시간`) 제외 ③ 다건 묶음배달 `다음 배달 시작하기` 팝업 시 `배달중` 유지 및 `completionKey` 기반 주문별 중복 없는 완료 카운트·전달 마커 기록 적용.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.2`, `2,185,816 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #18] `v1.7.1` (`versionCode 20`) 국토교통부 브이월드 지도 홈서버 프록시 연동 및 기기 캐시·OSM 폴백
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRouteMapView,MainActivity}.kt`
- **내용**: APK에 지도 API 키를 포함하지 않고 기존 Bearer 토큰 인증으로 홈서버 `/api/map-tiles/{z}/{x}/{y}.png?v=vw`에서 **국토교통부 브이월드** 타일을 수신·캐싱(`cacheDir/vworld_tiles` + `출처: 국토교통부 브이월드` 배지)하며, 오프라인·실패 시 OpenStreetMap으로 자동 폴백.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.1`, `2,184,652 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(`4.1GB` 회수, 내장 SSD 여유 `13GiB`) 확인.

### [2026-12-13 #17] `v1.7.0` (`versionCode 19`) 무료 실제 한국 도로 지도(OpenStreetMap) 위 픽업·배달 동선 뷰어 및 운행 상세 조회 연동
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderRideStateBus,RiderRouteMapView,ApiClient,MainActivity}.kt`
- **내용**:
  - **네이티브 실제 도로 지도 뷰 (`RiderRouteMapView.kt`)**: 로컬 `v2.1.0`과 동일한 무료 OpenStreetMap 한국어 도로 타일(`LruCache 64장` + `cacheDir/osm_tiles` 디스크 캐시), HiDPI `scaleFactor` 보정 자동 맞춤·드래그 이동·확대/축소/전체 맞춤, 번호형 픽업(`🟨`)·전달(`⬛`)·후면단속(`🔴`) 배지, 마커 탭 말풍선 콜아웃 및 선택 구간 파란색 하이라이트 구현.
  - **운행 상세 서버 연동 (`ApiClient.fetchRideDetail`, `MainActivity`)**: `RiderRideStateBus` 이벤트 메타(`plat`/`seq`/`cook`/`tm`/`idx`)를 서버로 전송하고, **`🛵운행`** 탭의 각 운행 카드를 탭하면 `GET /api/webhook/ride/:id`로 상세 경로를 조회해 상단 다크 요약 배너 + 실제 도로 지도 다이얼로그를 표시.
- **검증**: `--platform=linux/amd64` 기존 `release.keystore` 동일 키 서명 빌드(`v1.7.0`, `2,182,784 bytes`), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(`3.1GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #16] `v1.6.0` (`versionCode 18`) 메인 화면을 `배달장부 로컬` 스타일 실시간 수익 대시보드로 전면 개편 & 통합 `⚙️ 설정` 허브 분리
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/{res/layout/activity_main.xml,java/cloud/yhlee/rider/{ApiClient,MainActivity}.kt}`
- **내용**:
  - **메인 화면 수익 중심 전면 개편 (`page_home`)**: 기존 5개 설정 카드를 모두 치우고 `배달장부 로컬`과 동일한 실시간 수익 대시보드(`오늘`·`어제`·`7일`·`이번 달`·`전체` + `◀ 전날 / 📅 날짜 선택 / 다음날 ▶` 하루 탐색, 실순이익/배달건수/건당평균/주유·정비/실시간 시급/주행 `원/km`/예상 세금 KPI, 배민·쿠팡 듀얼 비중 바, 월 목표 트래커, 5종 하단 탭 `수익`·`📅달력`·`주유`·`🔧정비`·`🛵운행`, 상단 `+ 수익`·`+ 주유·정비` 서버 직접 등록)로 개편.
  - **통합 `⚙️ 설정` 허브 분리 (`page_settings_hub`)**: 우측 상단 `⚙️ 설정` 버튼 안에 계정·주유 모드, 접근성 화면 수집, yhlee.cloud 메일 알림, 후면단속 DB/TTS, 전송·덤프 로그를 한곳에 모으고 하위 화면 뒤로가기가 설정 허브로 복귀하도록 계층 정리.
- **검증**: XML↔Kotlin 127개 `R.id` 100% 일치 검증, 기존 `release.keystore` 동일 키 서명 빌드(`v1.6.0`, `2,169,260 bytes`, `748` 엔트리), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(`3.0GB` 회수, 내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #15] `v1.5.4` (`versionCode 17`) 콜 수락→매장 이동 즉시 `콜대기` 종료 + 배달 오토바이 상단 알림바·앱 아이콘 적용
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/{AndroidManifest.xml,res/{drawable/{ic_stat_scooter,ic_launcher_bg,ic_launcher_fg}.xml,mipmap-anydpi-v26/{ic_launcher,ic_launcher_round}.xml},java/cloud/yhlee/rider/{RiderRideStateBus,RiderAccessibilityService,RiderRideService}.kt}`
- **내용**:
  - 로컬 `v2.0.5`와 동일하게 콜 수락·매장 이동 시작 시 즉시 `콜대기`를 종료(`배달중/픽업이동`, `pickedUp=false`로 픽업 전 취소 시 오카운트 차단)하고 쿠팡 배달 완료 팝업(`기본 수수료`)·배민 `새로운 대기배달` 감지를 보강.
  - 상단 상태바 포그라운드 알림 아이콘(`ic_stat_scooter.xml`)과 홈 화면·최근 앱 적응형 아이콘(`ic_launcher`, 다크 원형 배경 + 스카이블루 배달통 오토바이)을 추가해 로컬 버전(에메랄드)과 시각적으로 구분.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.5.4`, `2,131,216 bytes`, `748` 엔트리), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #14] `v1.5.3` (`versionCode 16`) 쿠팡이츠 `밀어서 픽업 완료` 직후 접힌 화면 `고객님께 배달중` 즉시 전환 지원
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt`
- **내용**: 로컬 `v2.0.4`와 동일하게 쿠팡이츠 `밀어서 픽업 완료` 직후 접힌 시트에 표시되는 `고객님께 배달중` 헤더를 감지해 `조리대기 → 배달중`으로 즉시 전환하고, `가까운 주문을 찾는 중` 대기화면 및 쿠팡 활성 주문 마커(`배달목록`·`배달 방법`·`주문 번호`·`주문금액`)를 보강.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.5.3`, `2,127,535 bytes`, `743` 엔트리), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #13] `v1.5.2` (`versionCode 15`) 배민·쿠팡 실제 덤프 기반 치명 버그 4종 완전 해결
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/rider/RiderAccessibilityService.kt}`
- **내용**:
  - 로컬 `v2.0.3`와 동일하게 ① `rootInActiveWindow.packageName` 검증 + `flagRetrieveInteractiveWindows` 보조 창 수집으로 플로팅 아이콘 홈화면 오인식 차단 ② 밑줄(`_`) 내부 태그 제외(`cleanLines`)로 배민 `배차대기중_상단_마이페이지_버튼` 감지 중단 버그 수정(쿠팡 `[desc]` 한글 텍스트 유지) ③ `button-base`/`TakePhotoGuideConfirm` 영문 컨테이너 내부 자식·부모 한글 텍스트 우선 추출 + `[CLICK]` 진단 로그 ④ `node.isVisibleToUser` CTA 필터 및 배민/쿠팡 실제 대기화면(`배차를 받아보세요`/`온라인 상태입니다`) 문구 반영 완료.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.5.2`, `2,127,287 bytes`, `743` 엔트리), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #12] `v1.5.1` (`versionCode 14`) `매장 도착 → 조리대기 / 픽업 완료 → 배달중 / 전달 완료 → 콜대기` 하단 CTA 기반 정확 감지 전면 개선
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/{res/xml/accessibility_service_config.xml,java/cloud/yhlee/rider/{RiderAccessibilityService,RiderRideStateBus,RiderFloatingHudService}.kt}`
- **내용**:
  - 로컬 `v2.0.2`와 동일하게 정적 주소 문구(`전달지`·`문 앞에`·`주문번호`·`운행 중`) 오탐을 완전히 제거하고, **실제 버튼 클릭(`event.source` 자식 노드 포함)** 과 **화면 최하단 활성 CTA 버튼(`isEnabled` 상속 확인 + Y좌표 하단 우선 + 슬라이드 버튼 포함, `450ms` 빠른 감지)** 기반으로 `매장 도착 → 조리대기`, `픽업 완료 → 배달중`, `전달/배달 완료 → 콜대기(+1건)` 전환을 정확히 구현.
  - 버튼 클릭 직후 10초 역전환 방지(`lastButtonClickFromPhase`), 묶음배달 완료 간격 25초, 접근성 `notificationTimeout="300"`, 플로팅 HUD 1초 실시간 갱신(서버 오늘 요약은 20초 주기 유지) 적용.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.5.1`, `2,125,759 bytes`, `743` 엔트리), ZIP·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, 빌드 캐시 정리(내장 SSD 여유 `14GiB`) 확인.

### [2026-12-13 #11] 웹 연동 APK Pro 전면 업그레이드 — 실시간 GPS 운행·미니 HUD·후면단속 TTS·버튼 클릭 자동감지 (`v1.5.0`, `versionCode 13`)
- **변경 파일**: `app/build.gradle.kts`, `app/src/main/{AndroidManifest.xml,res/{xml/accessibility_service_config.xml,layout/activity_main.xml},java/cloud/yhlee/rider/{SecureStore,QueueDbHelper,ApiClient,RiderAccessibilityService,MainActivity}.kt}`, 신규 클래스 `RiderRideStateBus.kt`, `RiderRideService.kt`, `RiderFloatingHudService.kt`, `out/{delivery-rider-notifier.apk,version.json}`
- **내용**:
  - `배달장부 로컬 v2.0.1`의 핵심 라이더 기능을 웹 연동 버전(`cloud.yhlee.rider`)에 1:1 통합하면서 웹 서버(`delivery.yhlee.cloud`) 실시간 연동까지 추가.
  - **실시간 GPS 운행 추적(`RiderRideService`)**: 위치 포그라운드 서비스로 총 운행·콜대기·조리대기·배달중·휴식 시간, 완료 건수, GPS 주행거리(`km`), 12초/25m 경로 샘플링(`track_json`) 및 단계 전환 이력(`events_json`)을 기록하고 종료 시 `POST /api/webhook/ride`로 자동 업로드(오프라인 시 `QueueDbHelper` 재전송 대기열 적재).
  - **배민·쿠팡 전체 화면 + 버튼 클릭 자동감지(`RiderAccessibilityService`)**: `typeViewClicked` 추가, 화면 전체 텍스트 스캔, 이력 화면(`배달내역`/`정산내역`/`마이페이지`/`미션`) 오탐 제외, `픽업 완료`/`전달 완료` 클릭 즉시 `배달중`/`콜대기` 전환.
  - **드래그 가능 미니 플로팅 HUD(`RiderFloatingHudService`)**: 다른 앱 위에서 `GET /api/webhook/today-summary` 기반 오늘 실제 순수익·실시간 시급·현재 단계 스톱워치·주행거리·1탭 단계 전환(`콜대기`/`조리`/`배달`/`휴식`)·`📷 단속 제보` 제공.
  - **후면단속카메라 TTS 안전알림 & 서버 동기화**: `QueueDbHelper` DB `v2` 비파괴 업그레이드로 `rear_cameras` 테이블 추가, 300m/120m 한국어 TTS 음성 경고, 1탭 현위치 제보(`POST /api/webhook/camera`), 서버 공유 DB 불러오기(`GET /api/webhook/cameras`), 공공데이터 CSV 가져오기 지원.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.5.0`, `versionCode 13`, `2,122,979 bytes`), ZIP 무결성(`743` 엔트리)·v2/v3 서명 블록(`APK Sig Block 42`) 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영, Docker 빌드 캐시 정리 확인.
- **운영 참고**: `accessibility_service_config.xml`에 `typeViewClicked`가 추가되었으므로, 기존 설치 기기에서 `v1.5.0` 덮어쓰기 업데이트 후 **접근성 권한을 1회 껐다가 다시 켜면** 버튼 클릭 즉시 감지가 바로 활성화된다.

### [2026-12-11 #10] 배민 `정산내역` 화면 미션 오인식 원천 차단 (`v1.4.2`, `versionCode 12`)
- **변경 파일**: `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, `app/src/main/java/cloud/yhlee/rider/{RiderAccessibilityService,RiderNotificationService}.kt`
- **내용**:
  - `looksLikeMissionScreen()`에서 `"정산내역"`·`"프로모션 정산"` 제거 및 `isSettlementScreen()` 명시 블랙리스트 신설, 카드·알림 거부어에 정산/공제/원천징수/계좌/입금 추가.
  - 미션보상금 100원 단위 검증(`amount % 100 == 0`) 및 `extractDateFromWindow()` 미래 지급예정일(`> today`) 배제 적용.
- **검증**: 기존 `release.keystore` 동일 키 서명 빌드(`v1.4.2`, `2,093,307 bytes`), ZIP 무결성(`743` 엔트리)·v2/v3 서명 블록 통과, `delivery-earnings` `/app/apk` 및 `<external-ssd>/delivery-rider-apk/` 동시 반영 확인.

### [2026-12-08 #9] 버튼 가독성 개선 — 기능별 고대비 컬러 및 순백색 굵은 글씨 적용 (`v1.3.3`, `versionCode 9`)
- **변경 파일**: `app/src/main/res/layout/activity_main.xml`, `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`
- **내용**: Material3 다크 테마에서 어두운 배경(`#334155`) 버튼에 어두운 기본 글자색이 겹쳐 안 보이던 문제를 수정. 모든 16개 버튼에 기능별 선명한 색상(설정 `#2563EB`, 웹메일 `#0D9488`, 권한 `#059669`, 웹 대시보드 `#D97706`, 전송 로그 `#4F46E5`, 덤프 로그 `#0284C7`, 뒤로 `#475569`, 해제/로그아웃 `#DC2626`)과 `#FFFFFF` 굵은 텍스트를 명시 적용.
- **검증**: `out/delivery-rider-notifier.apk` (`2.0MB`, `versionCode=9`, `1.3.3`) 릴리즈 서명 빌드 및 `apksigner` v2 검증 완료.

### [2026-12-08 #8] 배민 배달내역 재수집 막힘 버그 수정 및 은행 앱 수익 알림 제외 (`v1.3.2`, `versionCode 8`)
- **변경 파일**: `RiderAccessibilityService.kt`, `RiderNotificationService.kt`, `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`
- **내용**:
  - `RiderAccessibilityService.kt`: 기존 `lastSyncedMap` 영구 메모리 캐시 때문에 웹에서 잘못 들어간 행을 삭제 후 `배달내역`을 다시 열어도 재전송되지 않던 버그를 **30초 쿨다운(`SyncRecord`)**으로 수정. 또한 `parseBaeminDaily()`가 행 단위(`운행일 → 값`)뿐 아니라 열 단위 배치·부분 포함 텍스트에서도 안정적으로 파싱되도록 보강.
  - `RiderNotificationService.kt`: 수익 웹훅(`/api/webhook/notify`)은 배민커넥트·쿠팡이츠 패키지에서만 전송하도록 제한해 NH콕뱅크 등 은행 앱 입출금 알림 중복 전송 원천 차단(주유 결제 `/api/webhook/fuel`은 유지).
- **검증**: BuildKit `.keystore_pass` 시크릿으로 `out/delivery-rider-notifier.apk` (`2.0MB`, `versionCode=8`, `1.3.2`) 빌드·`apksigner` v2 서명 검증 및 `delivery-earnings` `/app/apk/` 반영 확인.

### [2026-12-07 #7] 메인 화면 컴팩트 허브 개편 및 설정·로그 전용 페이지 분리 (`v1.3.1`, `versionCode 7`)
- **변경 파일**: `app/src/main/res/layout/activity_main.xml`, `app/src/main/java/cloud/yhlee/rider/MainActivity.kt`, `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`
- **내용**:
  - 기존 단일 스크롤 구조를 컴팩트 홈 허브(`page_home`) + 5개 전용 하위 화면(`page_mail_settings`, `page_a11y_settings`, `page_delivery_settings`, `page_sync_logs`, `page_dump_logs`)으로 재구성해 메인 화면 스크롤을 제거.
  - 홈 화면 상단 배치 순서: **① 📬 yhlee.cloud 메일 알림** → **② 📱 배달 화면 자동 수집(접근성)** → **③ 🚚 배달·주유 자동기록** → **④ 📋 로그 관리(전송 로그 / 화면 덤프 로그 버튼)**.
  - 각 설정·로그 화면 상단에 `← 홈으로` 버튼과 시스템 뒤로가기(`OnBackPressedCallback`) 복귀를 적용.
- **검증**: BuildKit `.keystore_pass` 시크릿으로 `out/delivery-rider-notifier.apk` (`2.0MB`, `versionCode=7`, `1.3.1`) 빌드·`apksigner` v2 서명 검증 및 `delivery-earnings` `/app/apk/` 반영 확인.

### [2026-12-07 #6] yhlee.cloud 새 메일 알림 기능 추가 (`v1.3.0`, `versionCode 6`)
- **변경 파일**: `AndroidManifest.xml`, `SecureStore.kt`, `MainActivity.kt`, `res/layout/activity_main.xml`, `app/build.gradle.kts`, `out/{delivery-rider-notifier.apk,version.json}`, 신규 클래스 `MailNotifier.kt`, `MailPushClient.kt`, `MailPushService.kt`, `MailCheckWorker.kt`, `BootReceiver.kt`
- **내용**:
  - Firebase/FCM 없이 `https://mail.yhlee.cloud/api/push/*`와 연동하는 **yhlee.cloud 메일 알림** 카드를 앱 메인 화면에 추가(배달 로그인 여부와 무관하게 독립 동작, 배달 로그아웃 시에도 메일 알림 연결 유지).
  - 메일 비밀번호는 기기에 저장하지 않고 HTTPS 1회 인증으로 발급받은 256-bit 전용 알림 토큰만 Android Keystore(`EncryptedSharedPreferences`)에 보관.
  - 알림 수신 방식 3종 선택 가능:
    - **실시간 (1~3초 · 기본값)**: Android 14 `dataSync` 포그라운드 서비스(`MailPushService`)로 SSE 스트림(`/api/push/stream`) 유지, 55초 사이클 자동 무중단 재연결, 401 폐기 시 자동 정리.
    - **초절전 (15분 주기)**: `WorkManager`(`MailCheckWorker`)로 상단바 아이콘 없이 15분마다 경량 폴링(`/api/push/poll`).
    - **끄기**: 서비스·워커 즉시 중지.
  - 재부팅 시 `BootReceiver`(`BOOT_COMPLETED`)가 선택한 모드를 자동 복원하며, 새 메일 알림 탭 시 `https://mail.yhlee.cloud/inbox`로 바로 이동.
- **검증**: BuildKit `.keystore_pass` 시크릿으로 `out/delivery-rider-notifier.apk` (`2.0MB`, `versionCode=6`, `1.3.0`) 릴리즈 서명 빌드, `apksigner verify` v2 통과 및 `aapt2` 권한·버전 확인, `delivery-earnings` `/app/apk/` 마운트 반영 확인(USB 미연결 상태이므로 `https://delivery.yhlee.cloud` 로그인 후 `📱 앱 다운로드`에서 바로 설치 가능).

### [2026-12-06 #5] 키스토어 비밀번호 하드코딩 제거 및 BuildKit 시크릿 분리
- **변경 파일**: `Dockerfile`, `app/build.gradle.kts`, `.gitignore`, `.dockerignore`
- **내용**:
  - `Dockerfile` 및 `app/build.gradle.kts`에서 하드코딩된 키스토어 기본 비밀번호를 제거하고 `KEYSTORE_PASS` 환경변수 또는 로컬 `.keystore_pass`(권한 `0600`, `.gitignore`/`.dockerignore` 제외) 전용으로 전환.
  - Docker 빌드 시 `--mount=type=secret,id=keystore_pass`를 사용해 비밀번호가 이미지 레이어/히스토리에 남지 않도록 강화.

### [2026-12-06 #4] 배달웹(`delivery.yhlee.cloud`) 로그인 전용 APK 배포 연동
- **변경 파일**: `out/version.json`, `../docker-compose.yml`, `../delivery-earnings/src/{handlers.rs,main.rs}`, `../delivery-earnings/static/{index.html,app.js}`
- **운영 메모**:
  - `out/` 폴더가 `delivery-earnings` 컨테이너의 `/app/apk:ro`에 마운트되어 있다(`chmod 755 out`, `chmod 644 out/*` 유지 필요).
  - 향후 새 버전을 빌드할 때는 `out/delivery-rider-notifier.apk` 덮어쓰기와 함께 `out/version.json`의 `version`·`version_code`·`notes`만 갱신하면, 웹 서버 재시작 없이 `https://delivery.yhlee.cloud` 로그인 사용자에게 즉시 새 버전이 배포된다.

### [2026-12-06 #3] 주유 파밍 운행 수단 선택(`오토바이` / `자동차`) 추가 (`v1.2.2`, `versionCode 5`)
- **변경 파일**: `SecureStore.kt`, `RiderNotificationService.kt`, `MainActivity.kt`, `res/layout/activity_main.xml`, `app/build.gradle.kts`
- **내용**:
  - 앱 대시보드에 `주유 파밍 운행 수단` 라디오 선택(`오토바이 (2만원 미만)` / `자동차 (2만원 이상 포함)`) 추가, `SecureStore`에 저장.
  - `자동차` 선택 시 `/api/webhook/fuel` 전송 페이로드에 `"force": true`를 포함해 20,000원 이상 주유 결제 알림도 자동 기록되도록 지원(서버 계정 설정과 이중 호환).
- **검증**: `out/delivery-rider-notifier.apk` (`v1.2.2`, `2.0MB`) 릴리즈 서명 빌드 완료(USB 미연결 상태로 폰 설치는 추후 연결 시 진행; 서버 웹 대시보드에서 자동차 모드 선택만으로도 기존 `v1.2.1` 앱에서 2만원 이상 주유 파밍 즉시 동작).

### [2026-12-06 #2] 초절전 최적화 (`v1.2.1`, `versionCode 4`)
- **변경 파일**: `res/xml/accessibility_service_config.xml`, `RiderAccessibilityService.kt`, `MainActivity.kt`, `res/layout/activity_main.xml`, `app/build.gradle.kts`
- **내용**:
  - `accessibility_service_config.xml`: `android:packageNames="com.woowahan.bros,com.coupang.mobile.eats.courier"`를 OS 단에 명시해 다른 앱 사용 중·화면 꺼짐 시 Binder IPC 깨어남 0% 달성. `flagReportViewIds` 제거, `notificationTimeout="1500"`.
  - `RiderAccessibilityService.kt`: 이벤트 스로틀링 `2500ms`, 지도 운행 등 미파싱 화면에서는 디스크 덤프 쓰기 생략(진단 모드 체크박스 기본 OFF).
  - `MainActivity.kt` / `activity_main.xml`: `진단용 전체 덤프 저장` 체크박스 추가(기본 해제).
- **검증**: `delivery-rider-notifier.apk` (`v1.2.1`) 빌드 후 `ADB_LIBUSB=1 ~/.local/bin/adb install -r`로 Galaxy S24 Ultra(`SM_S928N`) 덮어쓰기 설치 및 앱 실행 확인.

### [2026-12-06 #1] 순수 읽기 전용 `RiderAccessibilityService` 추가 및 `v1.2.0` 배포
- **변경 파일**:
  - `app/src/main/java/cloud/yhlee/rider/RiderAccessibilityService.kt` (신규)
  - `app/src/main/res/xml/accessibility_service_config.xml`, `app/src/main/res/values/strings.xml` (신규)
  - `app/src/main/AndroidManifest.xml`, `MainActivity.kt`, `res/layout/activity_main.xml`, `app/build.gradle.kts` (`versionCode 3`, `versionName 1.2.0`)
- **핵심 메모**:
  - 실제 단말기(Galaxy S24 Ultra, `SM_S928N`)에서 확인된 배달 앱 패키지명은 `com.woowahan.bros`(배민커넥트), `com.coupang.mobile.eats.courier`(쿠팡이츠 배달파트너) 2개이며, 다른 패키지는 무시한다.
  - 배민 `마이페이지`는 `오늘`/`어제` 탭이 텍스트 트리에 공존해 날짜 모호성이 있으므로 의도적으로 무시하고, `운행일`이 명시되는 `배달내역` 화면만 파싱한다.
  - `adb` 설치 시 Play Protect 차단 및 Android 13+ "제한된 설정" 잠금을 피할 수 있다. macOS 26.3.1에서 `adb 37.0.3` 기본 USB 백엔드는 삼성 기기에서 `usb_read failed: transaction aborted`가 발생하므로 `ADB_LIBUSB=1`을 사용한다(`~/.local/bin/adb` 설치됨).
  - 앱 UI 변경으로 파싱이 깨지면 앱 하단 **덤프 복사** 기능으로 새 텍스트 구조를 확인해 정규식을 수정한다.
