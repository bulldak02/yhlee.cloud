# docker_http — yhlee.cloud 정적 포트폴리오 웹/PDF 서버

> 전체 스택(`caddy`, `webmail`, `sendmail`, `dovecot`, `rspamd`, `http`)의 상세 운영·인수인계 기록은
> `C:\Users\PC\Documents\docker\webmail\README.md`를 참고한다.

## 디렉터리 구조

- `htdocs/` — Apache `DocumentRoot` (컨테이너에 `:ro` 읽기 전용 마운트)
  - `index.html`, `style.css` — Zero-JS, Zero inline-style 정적 포트폴리오 페이지
  - `img/` — 프로필 및 링크 아이콘 이미지
  - `files/` — 서버 직접 다운로드용 프로젝트 PDF 5종 (`E:\프로젝트\1~5\*.docx` 원본을 Word COM `IncludeDocProps=False`로 변환)
- `conf/httpd.conf` — 하드닝된 Apache 설정 (컨테이너 `/usr/local/apache2/conf/httpd.conf:ro` 마운트)
- `backup/` — 웹루트 밖 백업 폴더 (`index.html.bak`, `index.html.20261204.bak`, `httpd.conf.orig`) — **외부 비공개**

## 업로드된 프로젝트 PDF 매핑

| URL 경로 | 다운로드 파일명 (RFC 5987) | 원본 Word 파일 |
| --- | --- | --- |
| `/files/01-system-pentest-report.pdf` | `시스템모의해킹_이영희.pdf` | `E:\프로젝트\1\시스템모의해킹_이영희.docx` |
| `/files/02-azure-infra-m365-defender.pdf` | `2팀_Azure_클라우드_인프라_및_M365_Defender_보안_구축.pdf` | `E:\프로젝트\2\2팀_Azure_클라우드_인프라_및_M365_Defender_보안_구축.docx` |
| `/files/03-hybrid-cloud-security.pdf` | `2팀_하이브리드_클라우드_보안구축.pdf` | `E:\프로젝트\3\2팀_하이브리드_클라우드_보안구축.docx` |
| `/files/04-azure-data-app-security.pdf` | `2팀_Azure_클라우드_데이터_및_App보안.pdf` | `E:\프로젝트\4\2팀_Azure_클라우드_데이터_및_App보안.docx` |
| `/files/05-azure-behavior-detection-response.pdf` | `2팀_Azure_클라우드_행위기반_보안탐지_및_대응.pdf` | `E:\프로젝트\5\2팀_Azure_클라우드_행위기반_보안탐지_및_대응.docx` |

## 보안 수칙 (Next AI 필독)

1. `htdocs/` 안에 `.bak`, `.docx`, `.zip`, `.env`, `.md` 등 비공개/백업 파일을 절대 두지 않는다.
2. `index.html`에 인라인 `<style>`, `style="..."`, `<script>`를 넣지 않는다 (Caddy CSP가 `style-src 'self'; script-src 'none'`으로 차단).
3. 새 PDF 추가 시 `C:\Users\PC\Documents\docker\webmail\caddy\Caddyfile`의 `yhlee.cloud, www.yhlee.cloud` 블록에 RFC 5987 `Content-Disposition: attachment` 헤더를 함께 추가하고 `docker exec caddy caddy reload --config /etc/caddy/Caddyfile`를 실행한다.
4. `http` 컨테이너 재생성 시 반드시 `C:\Users\PC\Documents\docker\webmail\README.md`의 하드닝 실행 명령(`--read-only`, `--cap-drop ALL`, `conf\httpd.conf:ro` 마운트)을 유지한다.
