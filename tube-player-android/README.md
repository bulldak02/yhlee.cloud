# YhTube (`tube-player-android`)

개인용 Android 네이티브 YouTube 클라이언트(`cloud.yhlee.tube`)입니다.
**NewPipeExtractor + AndroidX Media3 (ExoPlayer) + Jetpack Compose(Material 3)** 조합으로 광고 없는 네이티브 재생, 백그라운드 재생, Android PiP 및 커스텀 플로팅 팝업 창을 제공합니다.

---

## 주요 기능

- **광고 없는 네이티브 스트림 재생**: `NewPipeExtractor`로 영상/오디오 스트림을 직접 추출해 `Media3 ExoPlayer`에서 `MergingMediaSource`로 고화질(최대 4K/60fps) + 고음질 재생 및 라이브 HLS 지원.
- **백그라운드 재생**: `MediaSessionService`(Foreground Service, `mediaPlayback`)로 화면이 꺼지거나 다른 앱으로 이동해도 오디오 유지, 알림창·잠금화면·블루투스 이어폰 컨트롤 연동, 데이터 절약용 **오디오 전용 모드** 지원.
- **팝업 재생 (2가지 방식)**:
  - **Android PiP(Picture-in-Picture)**: 홈 버튼/제스처 이동 시 자동 전환(Android 12+), PiP 내 10초 뒤로·재생/일시정지·다음 영상 리모트 액션.
  - **커스텀 플로팅 팝업 창**(`SYSTEM_ALERT_WINDOW`): 다른 앱 위에서 자유 드래그 이동, 3단계 크기 조절, -10s/+10s/다음 영상/앱 복귀/닫기 컨트롤.
- **재생 편의 기능**:
  - 화질(360p~2160p + 오디오 전용), 배속(0.5x~2.5x), 자막(CC), 반복 모드, 재생 대기열.
  - 화면 제스처: 좌측 상하 드래그(밝기), 우측 상하 드래그(볼륨), 좌/우 더블탭(±10초), 화면 잠금.
  - 수면 타이머: 15/30/45/60/90분 또는 "현재 영상 끝나면 정지".
- **SponsorBlock 연동**: SHA-256 해시 접두사 기반 프라이버시 조회로 유료광고/스폰서·자체홍보·구독유도·인트로·아웃트로 자동 스킵, 시크바 구간 색상 표시, 스킵 시 "되돌리기" 토스트 제공.
- **로그인 없는 로컬 보관함(SQLite WAL)**:
  - 로컬 구독 채널 & 구독 피드 통합 보기, 시청 기록(마지막 위치 이어보기), 즐겨찾기, 로컬 재생목록 생성/관리, JSON 백업/복원.
- **외부 YouTube 링크 공유/열기**:
  - YouTube 앱·브라우저·메신저에서 "공유 → YhTube" 또는 `youtube.com` / `youtu.be` 링크 열기 지원(영상·재생목록·채널).

---

## GitHub 유지보수 & 자동 빌드

YouTube 내부 구조 변경으로 영상 로딩이 막힐 때는 `app/build.gradle.kts`의 `newPipeExtractorVersion` 태그와 `versionCode`/`versionName`만 갱신해 푸시하면 됩니다.

1. [NewPipeExtractor Releases](https://github.com/TeamNewPipe/NewPipeExtractor/releases)에서 최신 태그 확인
2. `tube-player-android/app/build.gradle.kts` 수정:
   ```kotlin
   val newPipeExtractorVersion = "v0.27.x"
   // defaultConfig 안의 versionCode / versionName 증가
   ```
3. `main` 브랜치에 푸시하면 `.github/workflows/tube-player-android.yml`이 자동 실행되어 APK를 빌드하고 **GitHub Actions Artifact**로 업로드합니다.

### 서명된 Release APK 자동 빌드 설정 (선택)

GitHub Repository Settings → Secrets and variables → Actions에 아래 항목을 등록하면 Debug 대신 **동일 키로 서명된 Release APK**가 자동 빌드됩니다(기존 설치 앱 위에 데이터 유지 업데이트 가능):

- **Secrets**:
  - `TUBE_KEYSTORE_B64`: `base64 < tube-player-android/release.keystore | tr -d '\n'`
  - `TUBE_KEYSTORE_PASS`: 로컬 `.keystore_pass` 값
- **Variables (옵트인)**:
  - `PUBLISH_TUBE_GITHUB_RELEASE = true` 설정 시 서명된 APK를 GitHub Releases에도 함께 업로드(미설정 시 Actions Artifact만 업로드).

---

## 로컬 Docker 빌드

로컬에서 키스토어 비밀번호 파일(`.keystore_pass`, `chmod 600`, Git 미추적)을 준비한 뒤 Docker BuildKit으로 빌드합니다:

```bash
cd tube-player-android
openssl rand -hex 16 > .keystore_pass && chmod 600 .keystore_pass   # 최초 1회
DOCKER_BUILDKIT=1 docker build --platform linux/amd64 \
  --secret id=keystore_pass,src=./.keystore_pass \
  --target export --output type=local,dest=./out .
```

- 빌드 결과물: `tube-player-android/out/yhtube-release.apk` (Git 제외 대상 · `tube-web` 컨테이너에 읽기 전용 마운트)
- 최초 1회 새 키스토어를 생성할 때만 `--target export-keystore`로 빌드한 뒤 `out/release.keystore`를 `tube-player-android/release.keystore`로 이동(`mv` + `chmod 600`)해 보관합니다(`out/` 폴더 안에는 서명 키스토어를 남기지 않음).
- USB 연결 설치: `adb install -r tube-player-android/out/yhtube-release.apk`
