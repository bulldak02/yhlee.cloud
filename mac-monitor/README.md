# mac-monitor (Mac & Docker 실시간 서버 모니터)

Apple Silicon macOS 호스트의 실제 성능(CPU·통합 RAM·메모리 압박·스왑·내장 APFS SSD·외장 M.2 SSD·네트워크 대역폭·상위 프로세스)과 Docker Desktop 엔진/컨테이너 리소스 및 7개 `yhlee.cloud` HTTPS 서비스 헬스를 실시간으로 모니터링하고 관리하는 호스트 네이티브 웹 대시보드입니다.

## 아키텍처 및 보안 설계
- **호스트 네이티브 실행**: Docker 컨테이너 내부에서는 macOS 호스트의 실제 RAM/APFS/네트워크를 읽을 수 없으므로, 외부 패키지 의존성이 없는 순수 Python 3 표준 라이브러리 데몬(`server.py`)을 macOS `launchd`(`~/Library/LaunchAgents/cloud.yhlee.mac-monitor.plist`)로 자동 실행합니다.
- **바인딩 격리**: `127.0.0.1:8089`에만 바인딩되며 외부 포트를 직접 열지 않습니다.
- **Zero-Trust Default-Deny**:
  - 외부 접속(`https://auth.yhlee.cloud/monitor/`)은 Caddy(`handle_path /monitor/*`, `header_up X-Via-Caddy "1"`)를 통해 프록시되며, 모든 요청에서 `__Host-yhlee_sso` 쿠키를 `http://127.0.0.1:8088/api/me`로 검증해 **`role == "admin"` 계정만 허용**합니다(미인증 HTML `302 → 로그인`, 미인증 API `401`, 일반 계정 `403`).
  - 모든 유지보수 `POST` 작업은 `X-Requested-With: fetch` + `Origin`/`Sec-Fetch-Site` 검증 및 엄격한 명령 화이트리스트(`shell=False`, 실제 실행 중/존재 컨테이너 목록 교차 검증)를 적용하며, 데이터 볼륨 삭제는 지원하지 않습니다.
- **엄격한 CSP 준수**: `auth.yhlee.cloud`의 `script-src 'self'; style-src 'self'` 정책에 맞춰 인라인 스크립트·인라인 스타일·`innerHTML`을 전혀 사용하지 않습니다(네이티브 `<progress>` + SVG DOM 렌더링).

## 접속 경로
- **외부/모바일 HTTPS (관리자 SSO 전용)**: `https://auth.yhlee.cloud/monitor/`
- **맥 로컬 직접 접속**: `http://127.0.0.1:8089/`

## 운영 명령어
```bash
# 상태 확인
launchctl print "gui/$(id -u)/cloud.yhlee.mac-monitor"

# 재시작
launchctl kickstart -k "gui/$(id -u)/cloud.yhlee.mac-monitor"

# 로그 확인
tail -f /Users/killsonic/docker/mac-monitor/monitor.log /Users/killsonic/docker/mac-monitor/monitor.err.log
```

---

## 📝 작업 히스토리 및 인수인계 메모 (Next AI Note)

> 전체 스택 통합 메모는 `../webmail/README.md`를 함께 참고한다. 비밀번호·시크릿·토큰 등 민감 정보는 절대 기록하지 않는다.

### [2026-12-13 #1] Mac & Docker 통합 모니터링·유지보수 대시보드 신규 구축
- **생성·변경 파일**: `mac-monitor/{server.py,static/{index.html,styles.css,app.js},README.md}`, `~/Library/LaunchAgents/cloud.yhlee.mac-monitor.plist`, `webmail/caddy/Caddyfile`, `auth-sso/{src/security.rs,static/{index.html,app.js}}`
- **내용**: Apple M1 CPU/Load/Top 프로세스, 통합 RAM·압박·스왑, APFS 내장 SSD(`/System/Volumes/Data`)·외장 M.2 SSD·`Docker.raw` 실할당 용량, `en0` 실시간 RX/TX·지연시간·TCP 상태, 7개 HTTPS 헬스 체크, Docker 컨테이너별 CPU/RAM/IO/PIDs·로그 뷰어·재시작·빌드 캐시/미사용 이미지 정리 기능 구현 및 `https://auth.yhlee.cloud/monitor/`(관리자 SSO 전용) 배포.
