"""
yhlee.cloud 웹메일 — 네이버 메일 스타일
Flask + IMAP(dovecot) + SMTP(sendmail) + Dovecot passwd-file 계정관리
"""

import base64
import hashlib
import html as html_lib
import imaplib
import smtplib
import email
import mimetypes
import os
import re
import secrets
import hmac
import time
import json
import tempfile
import threading
import urllib.parse
import urllib.request
import urllib.error
import fcntl
from datetime import datetime, timedelta, timezone
from email.message import EmailMessage
from email.header import decode_header, make_header
from email.utils import formataddr, parseaddr, formatdate, getaddresses, make_msgid
from functools import wraps

from flask import (
    Flask, render_template, request, redirect,
    url_for, session, flash, jsonify, Response, abort,
)
import nh3
from passlib.hash import sha512_crypt
from werkzeug.middleware.proxy_fix import ProxyFix

# ── 설정 ──────────────────────────────────────────────
IMAP_HOST   = os.environ.get("IMAP_HOST",   "dovecot")
IMAP_PORT   = int(os.environ.get("IMAP_PORT", "143"))
SMTP_HOST   = os.environ.get("SMTP_HOST",   "sendmail")
SMTP_PORT   = int(os.environ.get("SMTP_PORT", "25"))
RSPAMD_CONTROLLER_URL = os.environ.get("RSPAMD_CONTROLLER_URL", "http://rspamd:11334")
RSPAMD_CONTROLLER_PASSWORD = os.environ.get("RSPAMD_CONTROLLER_PASSWORD", "")
DOMAIN      = os.environ.get("MAIL_DOMAIN", "yhlee.cloud")
USERS_FILE  = os.environ.get("USERS_FILE",  "/var/mail/dovecot-users")
PENDING_USERS_FILE = os.environ.get("PENDING_USERS_FILE", "/var/mail/pending-users.json")
USER_PROFILES_FILE = os.environ.get("USER_PROFILES_FILE", "/var/mail/user-profiles.json")
PUSH_TOKENS_FILE = os.environ.get("PUSH_TOKENS_FILE", "/var/mail/push-tokens.json")
READ_RECEIPTS_FILE = os.environ.get("READ_RECEIPTS_FILE", "/var/mail/read-receipts.json")
PUBLIC_WEBMAIL_URL = os.environ.get("PUBLIC_WEBMAIL_URL", f"https://mail.{DOMAIN}").rstrip("/")
KST = timezone(timedelta(hours=9))
MAX_RECEIPTS_PER_USER = 300

# 1x1 transparent GIF (43 bytes) for read-receipt tracking pixel
TRANSPARENT_GIF_BYTES = (
    b"GIF89a\x01\x00\x01\x00\x80\x00\x00\x00\x00\x00\xff\xff\xff!"
    b"\xf9\x04\x01\x00\x00\x00\x00,\x00\x00\x00\x00\x01\x00\x01\x00"
    b"\x00\x02\x02D\x01\x00;"
)
# Dovecot stores user homes under the shared mail volume.  Keeping this path
# in the volume is essential: a webmail-container-local /home is invisible to
# Dovecot and causes accounts to fall back to a shared mailbox.
VMAIL_HOME  = os.environ.get("VMAIL_HOME",  "/var/mail/homes")
MAIL_SPOOL  = os.environ.get("MAIL_SPOOL",  "/var/mail")
# GID 97 is Dovecot's auth group in the companion rocky-dovecot image.
DOVECOT_AUTH_GID = int(os.environ.get("DOVECOT_AUTH_GID", "97"))
SECRET_KEY = os.environ.get("SECRET_KEY")
if not SECRET_KEY or len(SECRET_KEY) < 32:
    raise RuntimeError(
        "SECRET_KEY must be set to a unique value of at least 32 characters. "
        "Generate one with: python -c \"import secrets; print(secrets.token_urlsafe(48))\""
    )

SESSION_COOKIE_SECURE = os.environ.get("SESSION_COOKIE_SECURE", "1") == "1"
AUTH_SESSION_TTL_SECONDS = int(os.environ.get("AUTH_SESSION_TTL_SECONDS", "3600"))
AUTH_SESSION_MAX_LIFETIME = int(os.environ.get("AUTH_SESSION_MAX_LIFETIME", "14400"))
MAX_UPLOAD_BYTES = 27 * 1024 * 1024
MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024
MAX_RECIPIENTS = 50
MIN_PASSWORD_LENGTH = 12

# 로그인/가입 브루트포스 및 대량 신청 방지 (단일 프로세스 메모리 기반)
LOGIN_WINDOW_SECONDS = int(os.environ.get("LOGIN_WINDOW_SECONDS", "600"))
LOGIN_MAX_ATTEMPTS = int(os.environ.get("LOGIN_MAX_ATTEMPTS", "10"))
LOGIN_IP_MAX_ATTEMPTS = int(os.environ.get("LOGIN_IP_MAX_ATTEMPTS", "120"))
SIGNUP_WINDOW_SECONDS = int(os.environ.get("SIGNUP_WINDOW_SECONDS", "3600"))
SIGNUP_MAX_ATTEMPTS = int(os.environ.get("SIGNUP_MAX_ATTEMPTS", "5"))
MAX_PENDING_USERS = int(os.environ.get("MAX_PENDING_USERS", "100"))

# 관리자 계정 목록 (기본: yhlee, root)
ADMIN_USERS_RAW = os.environ.get("ADMIN_USERS", "yhlee,root")
ADMIN_USERS = [u.strip().lower() for u in ADMIN_USERS_RAW.split(",") if u.strip()]
ADMIN_NOTIFY_EMAIL = os.environ.get(
    "ADMIN_NOTIFY_EMAIL",
    f"{ADMIN_USERS[0] if ADMIN_USERS else 'yhlee'}@{DOMAIN}",
).strip()


def kst_now_str():
    return datetime.now(KST).strftime("%Y-%m-%d %H:%M:%S")

# 기본 IMAP 폴더 (자동 생성)
DEFAULT_FOLDERS = ["Sent", "Drafts", "Trash", "Junk"]

# 폴더 한글 매핑
FOLDER_LABELS = {
    "INBOX":  "받은편지함",
    "Sent":   "보낸편지함",
    "Drafts": "임시보관함",
    "Trash":  "휴지통",
    "Junk":   "스팸편지함",
}
FOLDER_ICONS = {
    "INBOX":  "📥",
    "Sent":   "📤",
    "Drafts": "📝",
    "Trash":  "🗑️",
    "Junk":   "⚠️",
}
# IMAP 폴더 → 정렬 순서
FOLDER_ORDER = ["INBOX", "Sent", "Drafts", "Trash", "Junk"]

app = Flask(__name__)
# 운영 배포에서는 Caddy가 TLS를 종료하고 X-Forwarded-* 헤더를 전달한다.
# 앱은 mailnet 내부에서만 접근되므로 프록시 1홉만 신뢰한다.
app.wsgi_app = ProxyFix(app.wsgi_app, x_for=1, x_proto=1, x_host=0)
app.secret_key = SECRET_KEY
app.config["PERMANENT_SESSION_LIFETIME"] = timedelta(seconds=AUTH_SESSION_TTL_SECONDS)
app.config["SESSION_COOKIE_HTTPONLY"] = True
app.config["SESSION_COOKIE_SAMESITE"] = "Lax"
app.config["SESSION_COOKIE_SECURE"] = SESSION_COOKIE_SECURE
# __Host- 접두사는 Secure + Path=/ + Domain 없음 조건을 강제해 쿠키 주입을 막는다.
app.config["SESSION_COOKIE_NAME"] = (
    "__Host-webmail" if SESSION_COOKIE_SECURE else "webmail_session"
)
app.config["MAX_CONTENT_LENGTH"] = MAX_UPLOAD_BYTES

# Flask's standard session is signed but not encrypted.  Keep IMAP credentials
# only in this process's memory and put an opaque, short-lived token in the
# browser cookie instead.
AUTH_SESSIONS = {}
USERNAME_RE = re.compile(r"^[a-z][a-z0-9._-]{2,19}$")

# ── 유틸 ──────────────────────────────────────────────

def is_valid_username(username):
    return bool(USERNAME_RE.fullmatch(username or ""))


def password_policy_error(password):
    """Return a user-facing error for weak passwords, otherwise None."""
    if len(password) < MIN_PASSWORD_LENGTH:
        return f"비밀번호는 {MIN_PASSWORD_LENGTH}자 이상이어야 합니다."
    classes = sum((
        any(c.islower() for c in password),
        any(c.isupper() for c in password),
        any(c.isdigit() for c in password),
        any(not c.isalnum() for c in password),
    ))
    if classes < 3:
        return "비밀번호에는 영문 대문자, 소문자, 숫자, 특수문자 중 3종류 이상을 사용해 주세요."
    return None


# ── 요청 빈도 제한 ────────────────────────────────────
_RATE_LIMIT_LOCK = threading.Lock()
_RATE_LIMIT_EVENTS = {}


def client_ip():
    """Caddy(ProxyFix)가 전달한 실제 클라이언트 IP."""
    return (request.remote_addr or "unknown").strip().lower()


def _prune_events(events, now, window):
    while events and events[0] <= now - window:
        events.pop(0)


def rate_limit_exceeded(keys, window, limit):
    """키 중 하나라도 window 안에 limit회를 넘었으면 True."""
    now = time.time()
    with _RATE_LIMIT_LOCK:
        # 오래된 키가 무한히 쌓이지 않도록 가끔 정리한다.
        if len(_RATE_LIMIT_EVENTS) > 5000:
            for key in list(_RATE_LIMIT_EVENTS):
                _prune_events(_RATE_LIMIT_EVENTS[key], now, window)
                if not _RATE_LIMIT_EVENTS[key]:
                    _RATE_LIMIT_EVENTS.pop(key, None)
        for key in keys:
            events = _RATE_LIMIT_EVENTS.setdefault(key, [])
            _prune_events(events, now, window)
            if len(events) >= limit:
                return True
        return False


def rate_limit_record(keys):
    now = time.time()
    with _RATE_LIMIT_LOCK:
        for key in keys:
            _RATE_LIMIT_EVENTS.setdefault(key, []).append(now)


def rate_limit_reset(keys):
    with _RATE_LIMIT_LOCK:
        for key in keys:
            _RATE_LIMIT_EVENTS.pop(key, None)


def create_auth_session(username, password):
    # Opportunistically remove expired records to keep the in-memory store bounded.
    now = time.time()
    for token, record in list(AUTH_SESSIONS.items()):
        if record["expires_at"] <= now:
            AUTH_SESSIONS.pop(token, None)
    token = secrets.token_urlsafe(32)
    AUTH_SESSIONS[token] = {
        "username": username,
        "password": password,
        "created_at": now,
        "expires_at": now + AUTH_SESSION_TTL_SECONDS,
    }
    return token


def get_session_password():
    token = session.get("auth_token")
    record = AUTH_SESSIONS.get(token)
    now = time.time()
    if not record or record["expires_at"] <= now:
        if token:
            AUTH_SESSIONS.pop(token, None)
        session.clear()
        return None
    if record["username"] != session.get("username"):
        session.clear()
        return None
    # 활성 사용자 슬라이딩 세션 갱신 (1시간 비활동 타임아웃, 최대 세션 수명 4시간)
    if now - record.get("created_at", now) < AUTH_SESSION_MAX_LIFETIME:
        record["expires_at"] = now + AUTH_SESSION_TTL_SECONDS
        session.modified = True
    return record["password"]


def csrf_token():
    token = session.get("csrf_token")
    if not token:
        token = secrets.token_urlsafe(32)
        session["csrf_token"] = token
    return token


app.jinja_env.globals["csrf_token"] = csrf_token


@app.before_request
def protect_state_changing_requests():
    if request.method != "POST":
        return
    # Native Android app JSON push-token API (only when no browser Origin header is sent)
    if request.path in ("/api/push/token/login", "/api/push/token/revoke"):
        if not request.headers.get("Origin"):
            return
    supplied = request.form.get("csrf_token") or request.headers.get("X-CSRF-Token")
    expected = session.get("csrf_token")
    if not expected or not supplied or not hmac.compare_digest(expected, supplied):
        abort(400, description="CSRF validation failed")

def safe_next_url(target):
    """로그인 후 이동할 안전한 로컬 경로만 허용 (오픈 리다이렉트 방지)."""
    if not target:
        return None
    if not target.startswith("/") or target.startswith("//") or "\\" in target:
        return None
    if target.split("?", 1)[0] in ("/login", "/logout"):
        return None
    return target


def login_required(f):
    @wraps(f)
    def decorated(*args, **kwargs):
        if "username" not in session or not get_session_password():
            # GET 요청만 원래 페이지로 복귀 (POST 재전송/405 방지)
            if request.method == "GET":
                next_url = request.full_path if request.query_string else request.path
                return redirect(url_for("login", next=next_url))
            return redirect(url_for("login"))
        return f(*args, **kwargs)
    return decorated


def admin_required(f):
    @wraps(f)
    def decorated(*args, **kwargs):
        if "username" not in session or not get_session_password():
            if request.method == "GET":
                next_url = request.full_path if request.query_string else request.path
                return redirect(url_for("login", next=next_url))
            return redirect(url_for("login"))
        if session.get("username", "").lower() not in ADMIN_USERS:
            flash("관리자만 접근할 수 있는 페이지입니다.", "error")
            return redirect(url_for("inbox"))
        return f(*args, **kwargs)
    return decorated


def get_imap(username=None, password=None):
    # Dovecot 재시작 후 계정 파일 권한이 되돌아갔을 수 있으므로 매 연결 전에 보정
    ensure_users_file_permissions()
    u = username or session.get("username")
    p = password or get_session_password()
    if not u or not p:
        raise imaplib.IMAP4.error("Authentication session expired")
    conn = imaplib.IMAP4(IMAP_HOST, IMAP_PORT)
    conn.login(u, p)
    return conn


def decode_mime(value):
    """RFC 2047 인코딩 헤더(제목/보낸사람/첨부파일명) 디코딩"""
    if not value:
        return ""
    try:
        return str(make_header(decode_header(value)))
    except Exception:
        return str(value)


def decode_part_text(part):
    """text/* 파트를 charset 선언에 맞춰 디코딩.

    charset이 잘못 선언된 국내 메일을 위해 utf-8/cp949/euc-kr 순서로 재시도한다.
    """
    payload = part.get_payload(decode=True)
    if payload is None:
        raw = part.get_payload()
        return raw if isinstance(raw, str) else ""

    tried = set()
    for charset in (part.get_content_charset(), "utf-8", "cp949", "euc-kr"):
        if not charset or charset.lower() in tried:
            continue
        tried.add(charset.lower())
        try:
            return payload.decode(charset)
        except (LookupError, UnicodeDecodeError):
            continue
    return payload.decode("utf-8", "replace")


def extract_bodies(msg):
    """(html, text) 본문 후보 추출. 첨부로 지정된 text 파트는 제외한다."""
    html_part = text_part = None
    for part in msg.walk():
        if part.is_multipart():
            continue
        if (part.get_content_disposition() or "").lower() == "attachment":
            continue
        if part.get_filename():
            continue

        ctype = part.get_content_type()
        if ctype == "text/html" and html_part is None:
            html_part = part
        elif ctype == "text/plain" and text_part is None:
            text_part = part

        if html_part is not None and text_part is not None:
            break

    html = decode_part_text(html_part) if html_part is not None else ""
    text = decode_part_text(text_part) if text_part is not None else ""
    return html, text


def format_size(size):
    if size < 1024:
        return f"{size} B"
    if size < 1024 * 1024:
        return f"{size / 1024:.1f} KB"
    return f"{size / (1024 * 1024):.1f} MB"


def attachment_icon(content_type, filename=""):
    ext = os.path.splitext(filename)[1].lower()
    if content_type.startswith("image/"):
        return "🖼️"
    if content_type == "application/pdf" or ext == ".pdf":
        return "📕"
    if content_type in (
        "application/zip", "application/x-7z-compressed",
        "application/x-rar-compressed", "application/gzip",
    ) or ext in (".zip", ".7z", ".rar", ".gz", ".tar"):
        return "🗜️"
    if content_type.startswith("audio/"):
        return "🎵"
    if content_type.startswith("video/"):
        return "🎬"
    if ext in (".doc", ".docx", ".hwp", ".hwpx", ".txt", ".rtf"):
        return "📄"
    if ext in (".xls", ".xlsx", ".csv"):
        return "📊"
    if ext in (".ppt", ".pptx"):
        return "📽️"
    return "📎"


def safe_filename(raw_name, content_type, index):
    """다운로드 헤더와 화면에 쓸 안전한 파일명 (경로/개행 제거)"""
    name = decode_mime(raw_name or "").replace("\r", " ").replace("\n", " ").strip()
    name = os.path.basename(name.replace("\\", "/")).strip()
    if not name or name in (".", ".."):
        ext = mimetypes.guess_extension(content_type) or ".bin"
        if ext == ".jpe":
            ext = ".jpg"
        name = f"attachment-{index}{ext}"
    return name[:180]


def content_disposition(filename, inline=False):
    """한글 파일명을 위한 RFC 5987 Content-Disposition 헤더"""
    fallback = re.sub(r"[^A-Za-z0-9._-]+", "_", filename).strip("._") or "attachment"
    quoted = urllib.parse.quote(filename, safe="")
    kind = "inline" if inline else "attachment"
    return f"{kind}; filename=\"{fallback}\"; filename*=UTF-8''{quoted}"


def collect_attachments(msg):
    """첨부파일 메타데이터와 cid: 인라인 이미지 맵을 수집한다.

    part index는 msg.walk() 순서를 그대로 쓴다. 다운로드 라우트에서도 같은
    방식으로 walk() 하므로 index가 일치한다.
    """
    attachments = []
    cid_map = {}

    for index, part in enumerate(msg.walk()):
        if part.is_multipart():
            continue

        ctype = part.get_content_type().lower()
        disposition = (part.get_content_disposition() or "").lower()
        
        # 파일명: get_filename() 우선, get_param("name") 보조
        raw_filename = part.get_filename() or part.get_param("name")
        filename = safe_filename(raw_filename, ctype, index)
        
        cid_raw = (part.get("Content-ID") or "").strip()
        cid = cid_raw.strip("<>")
        content_location = (part.get("Content-Location") or "").strip()
        payload = part.get_payload(decode=True)

        if payload is None:
            continue

        # 본문에 cid:로 연결된 인라인 이미지 → data URI로 변환 (SVG 스크립트 위험 제외)
        if (cid or content_location) and ctype.startswith("image/") and ctype not in ("image/svg+xml", "image/svg"):
            data_uri = (
                f"data:{ctype};base64,"
                f"{base64.b64encode(payload).decode('ascii')}"
            )
            for key in (cid, urllib.parse.unquote(cid), cid_raw, content_location):
                if key:
                    cid_map[key] = data_uri
                    cid_map[urllib.parse.unquote(key)] = data_uri
                    cid_map[key.lower()] = data_uri

        # 본문 순수 텍스트/HTML 파트는 파일명이 없고 attachment 지정이 아니면 제외
        if ctype in ("text/plain", "text/html") and not raw_filename and disposition != "attachment":
            continue

        is_img = ctype.startswith("image/") and ctype not in ("image/svg+xml", "image/svg")

        attachments.append({
            "index": index,
            "filename": filename,
            "content_type": ctype,
            "size": len(payload),
            "size_human": format_size(len(payload)),
            "icon": attachment_icon(ctype, filename),
            "is_image": is_img,
            "is_inline": bool(cid or content_location) and disposition != "attachment",
            "cid": cid,
        })

    return attachments, cid_map


CID_ATTR_RE = re.compile(
    r'(?is)(\b(?:src|background)\s*=\s*)(?:(["\'])\s*cid:([^"\'\s>]+)\2|cid:([^\s>]+))'
)
CID_CSS_RE = re.compile(r'(?is)url\(\s*(["\']?)\s*cid:([^)"\']+)\1\s*\)')
LINK_TAG_RE = re.compile(r'(?is)<a\b([^>]*)>')


def ensure_external_links(html):
    """본문 내 모든 <a> 링크가 iframe 샌드박스에 갇히지 않고 새 창(새 탭)에서 안전하게 열리도록 보정."""
    if not html:
        return ""

    def repl_link(match):
        attrs = match.group(1)
        # target 속성 있으면 _blank로 교체, 없으면 추가
        if re.search(r'(?i)\btarget\s*=', attrs):
            attrs = re.sub(r'(?i)\btarget\s*=\s*["\']?[^"\'\s>]+["\']?', 'target="_blank"', attrs)
        else:
            attrs += ' target="_blank"'
        # rel 속성 없으면 rel="noopener noreferrer" 추가
        if not re.search(r'(?i)\brel\s*=', attrs):
            attrs += ' rel="noopener noreferrer"'
        return f'<a{attrs}>'

    return LINK_TAG_RE.sub(repl_link, html)


def extract_large_attachments(html):
    """본문(HTML)에서 네이버/다음 등의 대용량 첨부파일 다운로드 링크를 추출한다."""
    if not html:
        return []

    large_att = []
    seen_urls = set()

    # 1. 네이버 대용량 첨부 (bigfile.mail.naver.com)
    naver_pattern = re.compile(
        r'(?is)<a\s+[^>]*href=["\'](https?://bigfile\.mail\.naver\.com/download\?[^"\']+)["\'][^>]*>(.*?)</a>'
    )
    for m in naver_pattern.finditer(html):
        url = m.group(1).replace("&amp;", "&")
        if url in seen_urls:
            continue
        seen_urls.add(url)

        full_tag = m.group(0)
        inner_content = m.group(2)

        # title 또는 alt에서 파일명 찾기
        name_match = re.search(r'title=["\']([^"\']+)["\']', full_tag)
        if not name_match:
            name_match = re.search(r'alt=["\']([^"\']+)["\']', full_tag)

        filename = ""
        if name_match:
            filename = name_match.group(1).strip()
        else:
            clean_text = re.sub(r'<[^>]+>', ' ', inner_content).strip()
            if clean_text:
                filename = clean_text.splitlines()[0].strip()

        # 만약 파일명이 단순 "다운로드" 버튼 이미지인 경우
        if not filename or filename in ("다운로드", "내 PC 저장"):
            filename = "대용량 첨부파일"

        # 파일명 끝에 붙은 공백/용량 숫자 제거
        filename = re.sub(r'\s+\d+$', '', filename).strip()

        ctype = mimetypes.guess_type(filename)[0] or "application/octet-stream"
        icon = attachment_icon(ctype, filename)

        large_att.append({
            "url": url,
            "filename": filename,
            "icon": icon,
            "provider": "네이버 대용량 첨부",
            "is_large": True,
        })

    return large_att


EMAIL_SAFE_TAGS = {
    "a", "abbr", "b", "bdi", "bdo", "blockquote", "br", "caption", "center",
    "cite", "code", "col", "colgroup", "dd", "del", "details", "dfn", "div",
    "dl", "dt", "em", "figcaption", "figure", "font", "h1", "h2", "h3", "h4",
    "h5", "h6", "hr", "i", "img", "ins", "kbd", "li", "mark", "ol", "p", "pre",
    "q", "s", "samp", "small", "span", "strike", "strong", "sub", "summary",
    "sup", "table", "tbody", "td", "tfoot", "th", "thead", "time", "tr", "u",
    "ul", "var", "wbr",
}

EMAIL_SAFE_ATTRS = {
    "*": {"class", "dir", "lang", "style", "title", "align", "valign"},
    "a": {"href", "target"},
    "col": {"span", "width"},
    "colgroup": {"span", "width"},
    "font": {"color", "face", "size"},
    "img": {"src", "alt", "width", "height", "border"},
    "table": {"bgcolor", "border", "cellpadding", "cellspacing", "width", "height"},
    "td": {"bgcolor", "colspan", "rowspan", "width", "height", "nowrap"},
    "th": {"bgcolor", "colspan", "rowspan", "width", "height", "nowrap"},
    "tr": {"bgcolor", "height"},
    "div": {"bgcolor"},
    "p": {"bgcolor"},
}

SAFE_DATA_IMG_RE = re.compile(r"^data:image/(?:png|jpeg|jpg|gif|webp|bmp);base64,[A-Za-z0-9+/=\s]+$", re.I)


def _email_attr_filter(tag, attr, value):
    if tag == "a" and attr == "href":
        lower = value.strip().lower()
        if lower.startswith(("http://", "https://", "mailto:")):
            return value
        return None
    if tag == "a" and attr == "target":
        return "_blank"
    if tag == "img" and attr == "src":
        val = value.strip()
        lower = val.lower()
        if lower.startswith(("http://", "https://")) or SAFE_DATA_IMG_RE.match(val):
            return val
        return None
    return value


def prepare_html(html, cid_map):
    """HTML 본문에서 cid: 이미지를 안전한 data URI로 치환하고 화이트리스트 새니타이징을 수행한다."""
    if not html:
        return ""

    if cid_map:
        def lookup(val):
            if not val:
                return None
            val_clean = val.strip().strip("<>")
            for k in (val_clean, urllib.parse.unquote(val_clean), val_clean.lower()):
                if k in cid_map:
                    return cid_map[k]
            return None

        def repl_attr(match):
            raw_val = match.group(3) or match.group(4)
            uri = lookup(raw_val)
            if not uri:
                return match.group(0)
            prefix = match.group(1)
            quote = match.group(2) or '"'
            return f'{prefix}{quote}{uri}{quote}'

        def repl_css(match):
            uri = lookup(match.group(2))
            return f'url("{uri}")' if uri else match.group(0)

        html = CID_ATTR_RE.sub(repl_attr, html)
        html = CID_CSS_RE.sub(repl_css, html)

    # 위험 태그(<script>, <iframe>, <form>, <meta>, <base>, <style>, <object>, on* 핸들러 등) 원천 제거
    html = nh3.clean(
        html,
        tags=EMAIL_SAFE_TAGS,
        attributes=EMAIL_SAFE_ATTRS,
        url_schemes={"http", "https", "mailto", "data"},
        link_rel="noopener noreferrer",
        attribute_filter=_email_attr_filter,
        strip_comments=True,
    )

    # 본문 내 링크들을 새 창에서 안전하게 열리도록 처리 (대용량 첨부파일 링크 등)
    html = ensure_external_links(html)
    return html


def parse_sender(raw):
    """보낸사람 표시용: 이름 있으면 이름, 없으면 이메일"""
    name, addr = parseaddr(decode_mime(raw))
    return name if name else addr


def ensure_users_file_permissions():
    """Dovecot auth 그룹에만 passwd-file 읽기 권한을 유지한다."""
    try:
        if os.path.exists(USERS_FILE):
            if os.geteuid() == 0:
                os.chown(USERS_FILE, 1000, DOVECOT_AUTH_GID)
            else:
                try:
                    os.chown(USERS_FILE, -1, DOVECOT_AUTH_GID)
                except OSError:
                    pass
            os.chmod(USERS_FILE, 0o640)
    except OSError as e:
        app.logger.warning("계정 파일 권한 보정 실패: %s", e)


def ensure_mailbox_permissions():
    """Dovecot 사서함 디렉터리의 실행(x) 권한을 보정한다.

    디렉터리에 x 권한이 없으면 Dovecot이 메일함을 열지 못해
    SELECT/EXAMINE 이 NOPERM 으로 실패한다. 소유권은 건드리지 않고
    소유자/그룹 실행 비트만 추가한다.
    """
    for base in (VMAIL_HOME, os.path.join(MAIL_SPOOL, "mailboxes")):
        if not os.path.isdir(base):
            continue
        for dirpath, _dirnames, _filenames in os.walk(base):
            try:
                mode = os.stat(dirpath).st_mode & 0o7777
                fixed = mode | 0o110
                if fixed != mode:
                    os.chmod(dirpath, fixed)
            except OSError as e:
                app.logger.warning(
                    "사서함 디렉터리 권한 보정 실패 %s: %s", dirpath, e
                )


def ensure_default_folders(conn):
    """기본 폴더가 없으면 생성"""
    _, data = conn.list()
    existing = set()
    if data:
        for item in data:
            if isinstance(item, bytes):
                # b'(\\HasNoChildren) "/" "Sent"'
                match = re.search(rb'"([^"]+)"$', item)
                if match:
                    existing.add(match.group(1).decode())
    for folder in DEFAULT_FOLDERS:
        if folder not in existing:
            try:
                conn.create(folder)
                conn.subscribe(folder)
            except Exception:
                pass


def get_folder_counts(conn):
    """각 폴더의 메일 수 반환"""
    counts = {}
    for folder in FOLDER_ORDER:
        try:
            status, data = conn.status(
                f'"{folder}"' if folder != "INBOX" else "INBOX",
                "(MESSAGES UNSEEN)"
            )
            if status == "OK" and data:
                m = re.search(rb"MESSAGES\s+(\d+)", data[0])
                u = re.search(rb"UNSEEN\s+(\d+)", data[0])
                counts[folder] = {
                    "total": int(m.group(1)) if m else 0,
                    "unseen": int(u.group(1)) if u else 0,
                }
        except Exception:
            counts[folder] = {"total": 0, "unseen": 0}
    return counts


def fetch_message_list(conn, folder="INBOX", page=1, per_page=30, sort_order="desc"):
    """폴더의 메일 목록 조회 (페이지네이션 및 최신순/과거순 정렬)"""
    conn.select(folder, readonly=True)
    _, data = conn.search(None, "ALL")
    uids_raw = data[0].split() if data[0] else []
    if sort_order == "asc":
        uids = list(uids_raw)  # 과거순 (최신 메일이 아래)
    else:
        uids = list(reversed(uids_raw))  # 최신순 (최신 메일이 위, 기본값)

    total = len(uids)
    start = (page - 1) * per_page
    end = start + per_page
    page_uids = uids[start:end]

    messages = []
    if page_uids:
        uid_str = b",".join(page_uids)
        _, msg_data = conn.fetch(uid_str, "(FLAGS BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE CONTENT-TYPE)])")
        i = 0
        while i < len(msg_data):
            item = msg_data[i]
            if isinstance(item, tuple):
                seq_info = item[0]
                header_bytes = item[1]
                # 메시지 번호 추출
                seq_match = re.match(rb"(\d+)", seq_info)
                seq_num = seq_match.group(1).decode() if seq_match else "0"
                # FLAGS 추출 (일부 IMAP 응답은 본문 뒤 트레일러 bytes에 FLAGS를 붙인다)
                flag_blob = seq_info
                if i + 1 < len(msg_data) and isinstance(msg_data[i + 1], bytes):
                    flag_blob = flag_blob + b" " + msg_data[i + 1]
                flags_match = re.search(rb"FLAGS \(([^)]*)\)", flag_blob, re.IGNORECASE)
                flags = flags_match.group(1).decode("utf-8", "ignore") if flags_match else ""
                seen = "\\seen" in flags.lower()
                flagged = "\\flagged" in flags.lower()
                # 헤더 파싱
                hdrs = email.message_from_bytes(header_bytes)
                ctype_hdr = hdrs.get("Content-Type", "").lower()
                has_attachment = "multipart/mixed" in ctype_hdr or "attachment" in ctype_hdr
                messages.append({
                    "seq": seq_num,
                    "from": parse_sender(hdrs.get("From", "")),
                    "from_full": decode_mime(hdrs.get("From", "")),
                    "subject": decode_mime(hdrs.get("Subject", "(제목 없음)")) or "(제목 없음)",
                    "date": hdrs.get("Date", ""),
                    "seen": seen,
                    "flagged": flagged,
                    "has_attachment": has_attachment,
                })
            i += 1

        # IMAP FETCH 응답은 요청 순서와 무관하게 시퀀스 오름차순으로 돌아오므로
        # 선택한 정렬(desc=최신순, asc=과거순)에 맞춰 다시 정렬한다.
        messages.sort(
            key=lambda m: int(m["seq"]) if m["seq"].isdigit() else 0,
            reverse=(sort_order != "asc"),
        )

    total_pages = max(1, (total + per_page - 1) // per_page)
    return messages, total, page, total_pages


def fetch_single_message(conn, folder, seq):
    """단일 메일 전체 내용 조회 (열람 시 명시적으로 \\Seen 플래그 반영)"""
    conn.select(folder)
    _, data = conn.fetch(seq.encode(), "(FLAGS BODY[])")
    if not data or data[0] is None:
        return None
    raw = None
    for item in data:
        if isinstance(item, tuple):
            raw = item[1]
            break
    if raw is None:
        return None
    try:
        conn.store(seq.encode(), "+FLAGS", "\\Seen")
    except Exception:
        pass
    msg = email.message_from_bytes(raw)
    html_body, text_body = extract_bodies(msg)
    attachments, cid_map = collect_attachments(msg)
    large_attachments = extract_large_attachments(html_body)
    html_body = prepare_html(html_body, cid_map)

    # HTML을 우선 표시하고, 없으면 text/plain으로 대체 (format 파라미터로 전환 가능)
    if html_body.strip():
        body, body_type = html_body, "html"
    elif text_body.strip():
        body, body_type = text_body, "text"
    else:
        body, body_type = "(본문 없음)", "text"

    return {
        "subject": decode_mime(msg.get("Subject", "(제목 없음)")) or "(제목 없음)",
        "from": decode_mime(msg.get("From", "")),
        "to": decode_mime(msg.get("To", "")),
        "cc": decode_mime(msg.get("Cc", "")),
        "date": msg.get("Date", ""),
        "message_id": (msg.get("Message-ID") or "").strip(),
        "body": body,
        "body_type": body_type,
        "html_body": html_body,
        "text_body": text_body,
        "attachments": attachments,
        "large_attachments": large_attachments,
        "seq": seq,
    }


# ── 계정 관리 ──────────────────────────────────────────

def read_pending_users():
    """가입 승인 대기 목록 읽기"""
    if not os.path.exists(PENDING_USERS_FILE):
        return {}
    try:
        # Upgrade files written by older releases that used world-writable mode.
        os.chmod(PENDING_USERS_FILE, 0o600)
        with open(PENDING_USERS_FILE, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception as e:
        app.logger.warning("가입 대기 목록 읽기 오류: %s", e)
        return {}


def save_pending_users(pending_users):
    """가입 승인 대기 목록을 원자적으로, 소유자 전용으로 저장한다."""
    temporary_path = None
    try:
        directory = os.path.dirname(PENDING_USERS_FILE) or "."
        fd, temporary_path = tempfile.mkstemp(
            prefix=".pending-users-", suffix=".json", dir=directory, text=True
        )
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                os.chmod(temporary_path, 0o600)
                fcntl.flock(f, fcntl.LOCK_EX)
                json.dump(pending_users, f, ensure_ascii=False, indent=2)
                f.flush()
                os.fsync(f.fileno())
                fcntl.flock(f, fcntl.LOCK_UN)
            os.replace(temporary_path, PENDING_USERS_FILE)
            os.chmod(PENDING_USERS_FILE, 0o600)
        finally:
            if temporary_path and os.path.exists(temporary_path):
                os.unlink(temporary_path)
    except Exception as e:
        app.logger.error("가입 대기 목록 저장 오류: %s", e)
        raise


def read_user_profiles():
    """승인 완료된 사용자의 프로필(이름·전화번호·개인정보 동의 일시) 읽기"""
    if not os.path.exists(USER_PROFILES_FILE):
        return {}
    try:
        os.chmod(USER_PROFILES_FILE, 0o600)
        with open(USER_PROFILES_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
            return data if isinstance(data, dict) else {}
    except Exception as e:
        app.logger.warning("사용자 프로필 읽기 오류: %s", e)
        return {}


def save_user_profiles(profiles):
    """승인된 사용자 프로필을 원자적으로, 소유자 전용(0600)으로 저장한다."""
    temporary_path = None
    try:
        directory = os.path.dirname(USER_PROFILES_FILE) or "."
        fd, temporary_path = tempfile.mkstemp(
            prefix=".user-profiles-", suffix=".json", dir=directory, text=True
        )
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                os.chmod(temporary_path, 0o600)
                fcntl.flock(f, fcntl.LOCK_EX)
                json.dump(profiles, f, ensure_ascii=False, indent=2)
                f.flush()
                os.fsync(f.fileno())
                fcntl.flock(f, fcntl.LOCK_UN)
            os.replace(temporary_path, USER_PROFILES_FILE)
            os.chmod(USER_PROFILES_FILE, 0o600)
        finally:
            if temporary_path and os.path.exists(temporary_path):
                os.unlink(temporary_path)
    except Exception as e:
        app.logger.error("사용자 프로필 저장 오류: %s", e)
        raise


def validate_full_name(raw_name):
    """회원 이름 검증 (2~30자, 제어문자/태그 차단)"""
    name = re.sub(r"\s+", " ", (raw_name or "").strip())
    if len(name) < 2 or len(name) > 30:
        return None, "이름은 2~30자 이내로 입력해 주세요."
    if any(ord(c) < 32 or c in "<>\r\n" for c in name):
        return None, "이름에 사용할 수 없는 문자가 포함되어 있습니다."
    return name, None


def validate_and_normalize_phone(raw_phone):
    """한국 전화번호 검증 및 표준 하이픈 포맷(예: 010-1234-5678) 정규화"""
    cleaned = re.sub(r"[\s\-().]+", "", (raw_phone or "").strip())
    if not cleaned.isdigit() or not cleaned.startswith("0"):
        return None, "올바른 전화번호를 입력해 주세요. (예: 010-1234-5678)"
    if cleaned.startswith("02"):
        if len(cleaned) == 9:
            return f"{cleaned[:2]}-{cleaned[2:5]}-{cleaned[5:]}", None
        if len(cleaned) == 10:
            return f"{cleaned[:2]}-{cleaned[2:6]}-{cleaned[6:]}", None
        return None, "올바른 서울 지역번호(02) 전화번호를 입력해 주세요."
    if len(cleaned) == 10:
        return f"{cleaned[:3]}-{cleaned[3:6]}-{cleaned[6:]}", None
    if len(cleaned) == 11:
        return f"{cleaned[:3]}-{cleaned[3:7]}-{cleaned[7:]}", None
    return None, "전화번호는 9~11자리 숫자로 입력해 주세요. (예: 010-1234-5678)"


def add_pending_user(username, password, full_name="", phone="", privacy_agreed_at=""):
    """가입 신청 (대기 상태로 추가)"""
    hashed = sha512_crypt.hash(password)
    users = read_pending_users()
    now_str = kst_now_str()
    users[username] = {
        "username": username,
        "email": f"{username}@{DOMAIN}",
        "full_name": full_name,
        "phone": phone,
        "privacy_agreed": True,
        "privacy_agreed_at": privacy_agreed_at or now_str,
        "password_hash": hashed,
        "created_at": now_str,
        "status": "pending",
    }
    save_pending_users(users)


def send_signup_notification_email(
    applicant_username,
    source="webmail",
    requester_ip="",
    full_name="",
    phone="",
    privacy_agreed_at="",
):
    """신규 가입 신청 접수 시 관리자 메일함(yhlee@yhlee.cloud)으로 즉시 알림 메일을 발송한다.

    내부 SMTP(sendmail:25)로 전달된 메일은 Dovecot 사서함에 도착하며,
    핸드폰 메일 앱의 실시간 푸시(/api/push/stream)를 자동으로 트리거한다.
    """
    if not ADMIN_NOTIFY_EMAIL or "@" not in ADMIN_NOTIFY_EMAIL:
        return False

    is_sso = (source or "").strip().lower() == "sso"
    service_tag = "SSO/웹메일" if is_sso else "웹메일"
    service_desc = (
        "yhlee.cloud 통합 로그인(SSO) → 계정 가입 신청"
        if is_sso
        else "yhlee.cloud 웹메일(mail.yhlee.cloud) 회원가입"
    )
    safe_user = re.sub(r"[\r\n]", "", applicant_username or "")
    safe_name = re.sub(r"[\r\n]", "", full_name or "미입력")
    safe_phone = re.sub(r"[\r\n]", "", phone or "미입력")
    safe_agreed = re.sub(r"[\r\n]", "", privacy_agreed_at or "")
    safe_ip = re.sub(r"[\r\n]", "", requester_ip or "알 수 없음")
    now_str = kst_now_str()
    admin_url = f"{PUBLIC_WEBMAIL_URL}/admin"

    notify = EmailMessage()
    notify["From"] = formataddr(("yhlee.cloud 가입알림", f"noreply@{DOMAIN}"))
    notify["To"] = ADMIN_NOTIFY_EMAIL
    notify["Subject"] = f"[{service_tag} 가입신청] '{safe_user}' ({safe_name}) 승인 대기"
    notify["Date"] = formatdate(localtime=True)
    notify["Message-ID"] = make_msgid(domain=DOMAIN)
    notify.set_content(
        f"새로운 회원가입 승인 요청이 도착했습니다.\n\n"
        f"- 신청 경로: {service_desc}\n"
        f"- 신청 아이디: {safe_user}\n"
        f"- 신청 이메일: {safe_user}@{DOMAIN}\n"
        f"- 신청자 이름: {safe_name}\n"
        f"- 전화번호: {safe_phone}\n"
        f"- 개인정보 동의: 동의함 ({safe_agreed or now_str} KST)\n"
        f"- 신청 시각: {now_str} (KST)\n"
        f"- 신청 IP: {safe_ip}\n\n"
        f"관리자 페이지에서 승인 또는 거절해 주세요:\n"
        f"{admin_url}\n"
    )

    try:
        with smtplib.SMTP(SMTP_HOST, SMTP_PORT, timeout=5) as smtp:
            smtp.send_message(notify)
        app.logger.info(
            "signup_notify_sent target=%s applicant=%s source=%s",
            ADMIN_NOTIFY_EMAIL, safe_user, service_tag,
        )
        return True
    except Exception as e:
        app.logger.warning("가입 알림 메일 발송 실패 (%s): %s", safe_user, e)
        return False


# ── 수신 확인 (발신 메일 열람 추적) ─────────────────────
_RECEIPTS_LOCK = threading.Lock()
_RECEIPT_TOKEN_RE = re.compile(r"^[0-9a-f]{32}$")


def _read_receipts_store():
    try:
        with open(READ_RECEIPTS_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
            if isinstance(data, dict) and isinstance(data.get("receipts"), list):
                return data
    except (FileNotFoundError, json.JSONDecodeError, OSError):
        pass
    return {"receipts": []}


def _write_receipts_store(data):
    parent = os.path.dirname(READ_RECEIPTS_FILE) or "/var/mail"
    fd, tmp_path = tempfile.mkstemp(prefix=".read_receipts_", dir=parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp_path, 0o600)
        os.replace(tmp_path, READ_RECEIPTS_FILE)
    except Exception:
        try:
            os.unlink(tmp_path)
        except OSError:
            pass
        raise


def build_receipt_draft(sender, sender_email, message_id, subject, recipients):
    """발송 직전 수신 확인 레코드(수신자별 고유 128-bit 토큰 포함)를 생성한다."""
    seen_addrs = set()
    rcpt_items = []
    domain_suffix = f"@{DOMAIN.lower()}"
    for name, addr in recipients:
        clean_addr = (addr or "").strip()
        lower_addr = clean_addr.lower()
        if not lower_addr or lower_addr in seen_addrs:
            continue
        seen_addrs.add(lower_addr)
        rcpt_items.append({
            "email": clean_addr,
            "name": (name or "").strip()[:80],
            "token": secrets.token_hex(16),
            "is_internal": lower_addr.endswith(domain_suffix),
            "read_at": None,
            "read_ts": None,
            "last_read_at": None,
            "read_count": 0,
            "read_via": None,
        })
    return {
        "id": secrets.token_hex(12),
        "sender": sender.lower(),
        "sender_email": sender_email,
        "message_id": (message_id or "").strip(),
        "subject": (subject or "(제목 없음)")[:255],
        "sent_at": kst_now_str(),
        "sent_ts": int(time.time()),
        "recipients": rcpt_items,
    }


def save_new_receipt(receipt):
    """수신 확인 레코드를 저장하고 사용자당 최근 MAX_RECEIPTS_PER_USER건만 유지한다."""
    sender = receipt["sender"]
    with _RECEIPTS_LOCK:
        store = _read_receipts_store()
        items = store.get("receipts", [])
        items.insert(0, receipt)
        kept = []
        sender_seen = 0
        for item in items:
            if item.get("sender") == sender:
                sender_seen += 1
                if sender_seen > MAX_RECEIPTS_PER_USER:
                    continue
            kept.append(item)
        store["receipts"] = kept
        _write_receipts_store(store)


def record_receipt_open_by_token(token, viewer_username=None):
    """외부/내부 추적 픽셀(/t/<token>.gif) 요청 시 수신 확인 상태를 기록한다."""
    if not token or not _RECEIPT_TOKEN_RE.fullmatch(token):
        return False
    viewer = (viewer_username or "").strip().lower()
    now_str = kst_now_str()
    now_ts = int(time.time())
    with _RECEIPTS_LOCK:
        store = _read_receipts_store()
        updated = False
        for receipt in store.get("receipts", []):
            for rcpt in receipt.get("recipients", []):
                if hmac.compare_digest(rcpt.get("token", ""), token):
                    # 발신자 본인이 보낸편지함 등에서 열어본 경우는 제외
                    if viewer and viewer == receipt.get("sender", "").lower():
                        return False
                    if not rcpt.get("read_at"):
                        rcpt["read_at"] = now_str
                        rcpt["read_ts"] = now_ts
                    rcpt["last_read_at"] = now_str
                    rcpt["read_count"] = int(rcpt.get("read_count") or 0) + 1
                    if rcpt.get("read_via") != "internal":
                        rcpt["read_via"] = "pixel"
                    updated = True
                    break
            if updated:
                break
        if updated:
            _write_receipts_store(store)
        return updated


def record_internal_receipt_read(message_id, reader_email, reader_username):
    """같은 @yhlee.cloud 수신자가 웹메일에서 메일을 열람하면 이미지 차단과 무관하게 즉시 읽음 기록."""
    mid = (message_id or "").strip()
    target_email = (reader_email or "").strip().lower()
    reader = (reader_username or "").strip().lower()
    if not mid or not target_email:
        return False
    now_str = kst_now_str()
    now_ts = int(time.time())
    with _RECEIPTS_LOCK:
        store = _read_receipts_store()
        updated = False
        for receipt in store.get("receipts", []):
            if receipt.get("message_id") != mid:
                continue
            if reader and receipt.get("sender", "").lower() == reader:
                continue
            for rcpt in receipt.get("recipients", []):
                if rcpt.get("email", "").lower() == target_email:
                    if not rcpt.get("read_at"):
                        rcpt["read_at"] = now_str
                        rcpt["read_ts"] = now_ts
                    rcpt["last_read_at"] = now_str
                    rcpt["read_count"] = int(rcpt.get("read_count") or 0) + 1
                    rcpt["read_via"] = "internal"
                    updated = True
        if updated:
            _write_receipts_store(store)
        return updated


def get_receipt_for_message(sender, message_id):
    """보낸편지함 상세 보기에서 해당 메일의 수신 확인 상태를 조회한다."""
    mid = (message_id or "").strip()
    if not mid or not sender:
        return None
    sender_low = sender.lower()
    with _RECEIPTS_LOCK:
        store = _read_receipts_store()
        for receipt in store.get("receipts", []):
            if receipt.get("sender") == sender_low and receipt.get("message_id") == mid:
                return receipt
    return None


def list_user_receipts(sender):
    """로그인 사용자의 발송 수신 확인 목록 및 요약 통계를 반환한다."""
    sender_low = (sender or "").lower()
    with _RECEIPTS_LOCK:
        store = _read_receipts_store()
        mine = [r for r in store.get("receipts", []) if r.get("sender") == sender_low]

    enriched = []
    total_read_msgs = 0
    total_unread_msgs = 0
    for r in mine:
        rcpts = r.get("recipients") or []
        read_cnt = sum(1 for x in rcpts if x.get("read_at"))
        total_cnt = len(rcpts)
        any_read = read_cnt > 0
        all_read = total_cnt > 0 and read_cnt == total_cnt
        if any_read:
            total_read_msgs += 1
        else:
            total_unread_msgs += 1
        copy_r = dict(r)
        copy_r["read_rcpt_count"] = read_cnt
        copy_r["total_rcpt_count"] = total_cnt
        copy_r["any_read"] = any_read
        copy_r["all_read"] = all_read
        enriched.append(copy_r)

    stats = {
        "total": len(enriched),
        "read": total_read_msgs,
        "unread": total_unread_msgs,
    }
    return enriched, stats


def delete_user_receipts(sender, receipt_ids):
    """본인 소유의 수신 확인 기록만 삭제한다."""
    sender_low = (sender or "").lower()
    target_ids = {rid for rid in receipt_ids if rid}
    if not target_ids:
        return 0
    with _RECEIPTS_LOCK:
        store = _read_receipts_store()
        items = store.get("receipts", [])
        kept = []
        removed = 0
        for item in items:
            if item.get("sender") == sender_low and item.get("id") in target_ids:
                removed += 1
                continue
            kept.append(item)
        if removed:
            store["receipts"] = kept
            _write_receipts_store(store)
        return removed


def _build_outbound_email(
    from_addr, to_addr, cc_addr, subject, body, msg_id, date_hdr,
    attachments_data, pixel_url=None,
):
    """발송용 MIME 메시지 생성. pixel_url 지정 시 text/html 파트에 1x1 수신확인 픽셀을 포함한다."""
    msg = EmailMessage()
    msg["From"] = from_addr
    msg["To"] = to_addr
    if cc_addr:
        msg["Cc"] = cc_addr
    msg["Subject"] = subject
    msg["Date"] = date_hdr
    msg["Message-ID"] = msg_id

    plain_text = body or "(내용 없음)"
    msg.set_content(plain_text)

    if pixel_url:
        escaped_body = html_lib.escape(plain_text).replace("\r\n", "\n").replace("\n", "<br>\n")
        html_doc = (
            "<!DOCTYPE html><html><body style=\"margin:0;padding:0;"
            "font-family:-apple-system,BlinkMacSystemFont,'Malgun Gothic',sans-serif;"
            "font-size:14px;line-height:1.65;color:#222;\">"
            f"<div>{escaped_body}</div>"
            f"<img src=\"{html_lib.escape(pixel_url, quote=True)}\" width=\"1\" height=\"1\" "
            "alt=\"\" style=\"display:block;width:1px;height:1px;border:0;opacity:0;\">"
            "</body></html>"
        )
        msg.add_alternative(html_doc, subtype="html")

    for orig_filename, maintype, subtype, file_bytes in attachments_data:
        msg.add_attachment(
            file_bytes,
            maintype=maintype,
            subtype=subtype,
            filename=orig_filename,
        )
    return msg


def approve_user(username):
    """가입 승인: dovecot-users에 실제 계정 추가 후 pending에서 제거"""
    if not is_valid_username(username):
        return False, "유효하지 않은 사용자 아이디입니다."
    users = read_pending_users()
    if username not in users:
        return False, "승인 대기 중인 사용자를 찾을 수 없습니다."

    user_info = users[username]
    hashed = user_info.get("password_hash")

    # 이미 존재하는지 확인
    current_users = read_users()
    if username in current_users:
        users.pop(username, None)
        save_pending_users(users)
        return False, "이미 등록된 사용자입니다."

    # passwd-file에 추가
    # passwd-file does not expand %u in its home field.  Write the concrete,
    # per-user path so Dovecot can never resolve every account to one mailbox.
    line = f"{username}:{{SHA512-CRYPT}}{hashed}:1000:12::{VMAIL_HOME}/{username}\n"
    with open(USERS_FILE, "a") as f:
        try:
            fcntl.flock(f, fcntl.LOCK_EX)
            f.write(line)
        finally:
            fcntl.flock(f, fcntl.LOCK_UN)

    ensure_users_file_permissions()

    # 홈 디렉토리 생성
    home_dir = os.path.join(VMAIL_HOME, username)
    os.makedirs(home_dir, mode=0o700, exist_ok=True)
    if os.geteuid() == 0:
        os.chown(home_dir, 1000, 12)

    # 메일 스풀 파일 생성
    spool_file = os.path.join(MAIL_SPOOL, username)
    if not os.path.exists(spool_file):
        with open(spool_file, "w") as f:
            pass
        os.chmod(spool_file, 0o660)
        if os.geteuid() == 0:
            os.chown(spool_file, 1000, 12)

    # 승인 완료된 사용자의 이름·전화번호·동의 일시를 프로필 저장소에 보존
    try:
        profiles = read_user_profiles()
        profiles[username] = {
            "full_name": user_info.get("full_name", ""),
            "phone": user_info.get("phone", ""),
            "privacy_agreed_at": user_info.get("privacy_agreed_at", ""),
            "approved_at": kst_now_str(),
        }
        save_user_profiles(profiles)
    except Exception as e:
        app.logger.warning("승인 사용자 프로필 보존 오류 (%s): %s", username, e)

    # pending에서 제거
    del users[username]
    save_pending_users(users)
    return True, f"'{username}' 계정이 승인되어 등록되었습니다."


def reject_user(username):
    """가입 거절: pending에서 제거"""
    if not is_valid_username(username):
        return False, "유효하지 않은 사용자 아이디입니다."
    users = read_pending_users()
    if username in users:
        del users[username]
        save_pending_users(users)
        return True, f"'{username}' 가입 신청을 거절하였습니다."
    return False, "승인 대기 중인 사용자를 찾을 수 없습니다."


def delete_user(username):
    """계정 삭제 (관리자용)"""
    if not is_valid_username(username):
        return False, "유효하지 않은 사용자 아이디입니다."
    if username in ADMIN_USERS:
        return False, "관리자 계정은 삭제할 수 없습니다."

    found = False
    try:
        with open(USERS_FILE, "r+") as f:
            fcntl.flock(f, fcntl.LOCK_EX)
            lines = f.readlines()

            new_lines = []
            for line in lines:
                stripped = line.strip()
                if stripped and not stripped.startswith("#"):
                    parts = stripped.split(":")
                    if parts[0] == username:
                        found = True
                        continue
                new_lines.append(line if line.endswith("\n") else line + "\n")

            if found:
                f.seek(0)
                f.writelines(new_lines)
                f.truncate()
                f.flush()
                os.fsync(f.fileno())
            fcntl.flock(f, fcntl.LOCK_UN)
    except FileNotFoundError:
        return False, "계정 파일을 찾을 수 없습니다."

    if not found:
        return False, "존재하지 않는 계정입니다."

    ensure_users_file_permissions()
    _revoke_user_push_tokens(username)
    try:
        profiles = read_user_profiles()
        if username in profiles:
            profiles.pop(username, None)
            save_user_profiles(profiles)
    except Exception as e:
        app.logger.warning("삭제 사용자 프로필 파기 오류 (%s): %s", username, e)
    for tok, rec in list(AUTH_SESSIONS.items()):
        if rec.get("username") == username:
            AUTH_SESSIONS.pop(tok, None)
    return True, f"'{username}' 계정이 정상적으로 삭제되었습니다."


@app.context_processor
def inject_admin_context():
    username = session.get("username", "").lower()
    is_admin = username in ADMIN_USERS
    pending_count = len(read_pending_users()) if is_admin else 0
    return {
        "is_admin": is_admin,
        "admin_users": ADMIN_USERS,
        "pending_count": pending_count,
    }


def read_users():
    """dovecot passwd-file 읽기"""
    users = {}
    try:
        with open(USERS_FILE, "r") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#"):
                    continue
                parts = line.split(":")
                if len(parts) >= 2:
                    users[parts[0]] = {
                        "line": line,
                        "hash": parts[1],
                    }
    except FileNotFoundError:
        pass
    return users


def update_password(username, new_password):
    """비밀번호 변경"""
    if not is_valid_username(username):
        return False
    hashed = sha512_crypt.hash(new_password)
    new_entry = f"{username}:{{SHA512-CRYPT}}{hashed}:1000:12::{VMAIL_HOME}/{username}"

    found = False
    try:
        with open(USERS_FILE, "r+") as f:
            fcntl.flock(f, fcntl.LOCK_EX)
            lines = f.readlines()

            new_lines = []
            for line in lines:
                stripped = line.strip()
                if stripped and not stripped.startswith("#"):
                    parts = stripped.split(":")
                    if parts[0] == username:
                        new_lines.append(new_entry + "\n")
                        found = True
                        continue
                new_lines.append(line if line.endswith("\n") else line + "\n")

            if found:
                f.seek(0)
                f.writelines(new_lines)
                f.truncate()
                f.flush()
                os.fsync(f.fileno())
            fcntl.flock(f, fcntl.LOCK_UN)
    except FileNotFoundError:
        return False

    if found:
        ensure_users_file_permissions()
        _revoke_user_push_tokens(username)
    return found


# ── 라우트: 인증 ─────────────────────────────────────

@app.route("/login", methods=["GET", "POST"])
def login():
    next_url = request.values.get("next", "")

    if "username" in session:
        return redirect(safe_next_url(next_url) or url_for("inbox"))

    saved_username = request.cookies.get("saved_username", "")
    prefill_username = request.args.get("username", "").strip().lower()
    # 회원가입 직후 넘어온 아이디가 저장된 아이디보다 우선한다
    username_value = prefill_username or saved_username
    remember_checked = bool(saved_username)

    if request.method == "POST":
        username = request.form.get("username", "").strip().lower()
        password = request.form.get("password", "")
        remember = request.form.get("remember") == "1"
        # "user@yhlee.cloud" 처럼 전체 주소를 붙여넣어도 아이디만 사용
        if "@" in username:
            local, _, domain = username.partition("@")
            if domain == DOMAIN.lower():
                username = local
        username_value = username
        remember_checked = remember

        ip_key = f"login-ip:{client_ip()}"
        user_key = f"login-user:{username}"
        if rate_limit_exceeded(
            [ip_key], LOGIN_WINDOW_SECONDS, LOGIN_IP_MAX_ATTEMPTS
        ) or (
            is_valid_username(username)
            and rate_limit_exceeded(
                [user_key], LOGIN_WINDOW_SECONDS, LOGIN_MAX_ATTEMPTS
            )
        ):
            app.logger.warning(
                "login_rate_limited user=%s ip=%s", username, client_ip()
            )
            flash("로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.", "error")
            return render_template(
                "login.html", domain=DOMAIN,
                username_value=username_value, remember_checked=remember_checked,
                next_url=next_url,
            ), 429

        if not is_valid_username(username) or not password:
            rate_limit_record([ip_key])
            flash("아이디와 비밀번호를 입력해 주세요.", "error")
            return render_template(
                "login.html", domain=DOMAIN,
                username_value=username_value, remember_checked=remember_checked,
                next_url=next_url,
            )

        try:
            conn = get_imap(username, password)
            ensure_default_folders(conn)
            conn.logout()
        except imaplib.IMAP4.error as e:
            detail = str(e)
            pending = read_pending_users()
            if username in pending:
                flash(f"'{username}' 계정은 관리자의 가입 승인을 대기 중입니다. 승인 완료 후 로그인해 주세요.", "warning")
            elif "UNAVAILABLE" in detail or "Temporary" in detail:
                app.logger.error("IMAP 인증 서버 오류 (%s): %s", username, detail)
                flash("메일 서버 인증에 일시적인 문제가 있습니다. 잠시 후 다시 시도해 주세요.", "error")
            else:
                rate_limit_record([ip_key, user_key])
                app.logger.warning(
                    "login_failed user=%s ip=%s", username, client_ip()
                )
                flash("아이디 또는 비밀번호가 올바르지 않습니다.", "error")
            return render_template(
                "login.html", domain=DOMAIN,
                username_value=username_value, remember_checked=remember_checked,
                next_url=next_url,
            )
        except Exception:
            app.logger.exception("로그인 처리 오류")
            flash("서버 연결 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.", "error")
            return render_template(
                "login.html", domain=DOMAIN,
                username_value=username_value, remember_checked=remember_checked,
                next_url=next_url,
            )

        rate_limit_reset([user_key])
        session.clear()
        session.permanent = True
        session["username"] = username
        session["auth_token"] = create_auth_session(username, password)
        session["email"] = f"{username}@{DOMAIN}"
        csrf_token()

        response = redirect(safe_next_url(next_url) or url_for("inbox"))
        if remember:
            response.set_cookie(
                "saved_username", username,
                max_age=60 * 60 * 24 * 30,
                httponly=True, samesite="Lax", secure=True, path="/",
            )
        else:
            response.delete_cookie("saved_username", path="/")
        return response

    return render_template(
        "login.html", domain=DOMAIN,
        username_value=username_value, remember_checked=remember_checked,
        next_url=next_url,
    )


@app.route("/logout", methods=["POST"])
def logout():
    AUTH_SESSIONS.pop(session.get("auth_token"), None)
    session.clear()
    return redirect(url_for("login"))


@app.route("/signup", methods=["GET", "POST"])
def signup():
    signup_source = request.values.get("from", "").strip().lower()
    if signup_source not in ("sso", "webmail"):
        signup_source = "webmail"

    if request.method == "POST":
        username = request.form.get("username", "").strip().lower()
        raw_full_name = request.form.get("full_name", "")
        raw_phone = request.form.get("phone", "")
        privacy_agree = request.form.get("privacy_agree", "")
        password = request.form.get("password", "")
        password2 = request.form.get("password2", "")

        form_ctx = {
            "domain": DOMAIN,
            "signup_source": signup_source,
            "username_value": username,
            "full_name_value": raw_full_name.strip(),
            "phone_value": raw_phone.strip(),
        }

        signup_key = f"signup-ip:{client_ip()}"
        if rate_limit_exceeded(
            [signup_key], SIGNUP_WINDOW_SECONDS, SIGNUP_MAX_ATTEMPTS
        ):
            app.logger.warning("signup_rate_limited ip=%s", client_ip())
            flash("가입 신청이 너무 많습니다. 잠시 후 다시 시도해 주세요.", "error")
            return render_template("signup.html", **form_ctx), 429
        rate_limit_record([signup_key])

        if not is_valid_username(username):
            flash("아이디는 영문 소문자로 시작, 3~20자 (영문, 숫자, ./-/_ 가능)", "error")
            return render_template("signup.html", **form_ctx)

        full_name, name_err = validate_full_name(raw_full_name)
        if name_err:
            flash(name_err, "error")
            return render_template("signup.html", **form_ctx)

        phone, phone_err = validate_and_normalize_phone(raw_phone)
        if phone_err:
            flash(phone_err, "error")
            return render_template("signup.html", **form_ctx)
        form_ctx["phone_value"] = phone

        if privacy_agree != "1":
            flash("개인정보 수집 및 이용에 동의해 주셔야 회원가입을 진행할 수 있습니다.", "error")
            return render_template("signup.html", **form_ctx)

        policy_error = password_policy_error(password)
        if policy_error:
            flash(policy_error, "error")
            return render_template("signup.html", **form_ctx)
        if password != password2:
            flash("비밀번호가 일치하지 않습니다.", "error")
            return render_template("signup.html", **form_ctx)

        users = read_users()
        if username in users:
            flash("이미 사용 중인 아이디입니다.", "error")
            return render_template("signup.html", **form_ctx)

        pending = read_pending_users()
        if len(pending) >= MAX_PENDING_USERS:
            flash("가입 신청이 너무 많습니다. 관리자에게 문의해 주세요.", "error")
            return render_template("signup.html", **form_ctx)
        if username in pending:
            flash(f"'{username}' 계정은 이미 가입 신청되어 관리자 승인을 기다리는 중입니다.", "warning")
            return redirect(url_for("login", username=username))

        try:
            agreed_at = kst_now_str()
            add_pending_user(
                username,
                password,
                full_name=full_name,
                phone=phone,
                privacy_agreed_at=agreed_at,
            )
            send_signup_notification_email(
                username,
                source=signup_source,
                requester_ip=client_ip(),
                full_name=full_name,
                phone=phone,
                privacy_agreed_at=agreed_at,
            )
            flash(f"{username}@{DOMAIN} 가입 신청이 완료되었습니다! 관리자 승인 후 로그인할 수 있습니다.", "success")
            return redirect(url_for("login", username=username))
        except Exception:
            app.logger.exception("계정 신청 실패")
            flash("계정 신청에 실패했습니다. 잠시 후 다시 시도해 주세요.", "error")
            return render_template("signup.html", **form_ctx)

    return render_template(
        "signup.html",
        domain=DOMAIN,
        signup_source=signup_source,
        username_value="",
        full_name_value="",
        phone_value="",
    )


# ── 라우트: 메일 ─────────────────────────────────────

@app.route("/")
@login_required
def index():
    return redirect(url_for("inbox"))


@app.route("/inbox")
@app.route("/folder/<folder_name>")
@login_required
def inbox(folder_name="INBOX"):
    if folder_name not in FOLDER_ORDER:
        abort(404)
    page = request.args.get("page", 1, type=int)
    if page < 1 or page > 10000:
        abort(404)
    sort_order = request.args.get("sort", "desc").strip().lower()
    if sort_order not in ("asc", "desc"):
        sort_order = "desc"

    try:
        conn = get_imap()
        ensure_default_folders(conn)
        counts = get_folder_counts(conn)
        messages, total, cur_page, total_pages = fetch_message_list(
            conn, folder_name, page, sort_order=sort_order
        )
        conn.logout()
    except imaplib.IMAP4.error:
        session.clear()
        flash("세션이 만료되었습니다. 다시 로그인해 주세요.", "error")
        return redirect(url_for("login"))
    except Exception:
        app.logger.exception("메일 조회 오류")
        flash("메일을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.", "error")
        messages, total, cur_page, total_pages = [], 0, 1, 1
        counts = {}

    return render_template(
        "inbox.html",
        messages=messages,
        total=total,
        page=cur_page,
        total_pages=total_pages,
        current_folder=folder_name,
        sort_order=sort_order,
        folder_labels=FOLDER_LABELS,
        folder_icons=FOLDER_ICONS,
        folder_order=FOLDER_ORDER,
        folder_counts=counts,
        username=session["username"],
        email=session["email"],
        domain=DOMAIN,
    )


@app.route("/message/<folder>/<seq>")
@login_required
def message(folder, seq):
    if folder not in FOLDER_ORDER or not seq.isdigit():
        abort(404)
    try:
        conn = get_imap()
        # 메일 열람(\\Seen 처리) 후 폴더 카운트를 조회해야 안읽은 메일 수가 즉시 줄어든다.
        msg = fetch_single_message(conn, folder, seq)
        counts = get_folder_counts(conn)
        conn.logout()
    except imaplib.IMAP4.error:
        session.clear()
        flash("세션이 만료되었습니다. 다시 로그인해 주세요.", "error")
        return redirect(url_for("login"))
    except Exception:
        app.logger.exception("메일 본문 조회 오류")
        flash("메일을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.", "error")
        return redirect(url_for("inbox", folder_name=folder))

    if msg is None:
        flash("메시지를 찾을 수 없습니다.", "error")
        return redirect(url_for("inbox", folder_name=folder))

    # 내부 @yhlee.cloud 수신자가 메일을 열람하면 즉시 수신 확인 기록
    sent_receipt = None
    msg_id = msg.get("message_id", "")
    if msg_id:
        if folder == "Sent":
            sent_receipt = get_receipt_for_message(session["username"], msg_id)
        elif folder != "Drafts":
            try:
                record_internal_receipt_read(msg_id, session["email"], session["username"])
            except Exception as e:
                app.logger.warning("내부 수신 확인 기록 오류: %s", e)

    # ?format=text / ?format=html 로 본문 보기 방식 전환
    view_format = request.args.get("format", "")
    if view_format == "text" and msg.get("text_body"):
        msg["body"] = msg["text_body"]
        msg["body_type"] = "text"
    elif view_format == "html" and msg.get("html_body"):
        msg["body"] = msg["html_body"]
        msg["body_type"] = "html"

    return render_template(
        "message.html",
        msg=msg,
        sent_receipt=sent_receipt,
        current_folder=folder,
        folder_labels=FOLDER_LABELS,
        folder_icons=FOLDER_ICONS,
        folder_order=FOLDER_ORDER,
        folder_counts=counts,
        username=session["username"],
        email=session["email"],
        domain=DOMAIN,
    )


@app.route("/attachment/<folder>/<seq>/<int:part_index>")
@login_required
def download_attachment(folder, seq, part_index):
    """IMAP 메시지의 특정 MIME 파트를 다운로드/미리보기로 반환한다."""
    if folder not in FOLDER_ORDER or not seq.isdigit():
        abort(404)
    inline = request.args.get("inline") == "1"
    conn = None
    try:
        conn = get_imap()
        conn.select(folder, readonly=True)
        _, data = conn.fetch(seq.encode(), "(BODY.PEEK[])")
        raw = None
        for item in data or []:
            if isinstance(item, tuple):
                raw = item[1]
                break
    except imaplib.IMAP4.error:
        session.clear()
        flash("세션이 만료되었습니다. 다시 로그인해 주세요.", "error")
        return redirect(url_for("login", next=request.full_path))
    except Exception:
        app.logger.exception("첨부파일 조회 오류")
        abort(404)
    finally:
        if conn is not None:
            try:
                conn.logout()
            except Exception:
                pass

    if raw is None:
        abort(404)

    msg = email.message_from_bytes(raw)
    parts = list(msg.walk())
    if not (0 <= part_index < len(parts)):
        abort(404)
    part = parts[part_index]
    if part.is_multipart():
        abort(404)

    payload = part.get_payload(decode=True)
    if payload is None:
        abort(404)

    ctype = part.get_content_type().lower()
    raw_filename = part.get_filename() or part.get_param("name")
    filename = safe_filename(raw_filename, ctype, part_index)

    # 인라인 미리보기를 허용하는 MIME 타입 (이미지 및 PDF)
    allowed_inline = (
        "image/jpeg", "image/png", "image/gif", "image/webp", "image/bmp",
        "application/pdf",
    )
    if inline and ctype not in allowed_inline:
        inline = False

    response = Response(payload, content_type=ctype)
    response.headers["Content-Disposition"] = content_disposition(
        filename, inline=inline
    )
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["Content-Security-Policy"] = "default-src 'none'; sandbox"
    response.headers["Cache-Control"] = "private, max-age=300"
    return response


@app.route("/compose")
@login_required
def compose():
    reply_to = request.args.get("reply_to", "")
    reply_subject = request.args.get("reply_subject", "")
    reply_body = request.args.get("reply_body", "")
    try:
        conn = get_imap()
        counts = get_folder_counts(conn)
        conn.logout()
    except Exception:
        counts = {}
    return render_template(
        "compose.html",
        reply_to=reply_to,
        reply_subject=reply_subject,
        reply_body=reply_body,
        current_folder="compose",
        folder_labels=FOLDER_LABELS,
        folder_icons=FOLDER_ICONS,
        folder_order=FOLDER_ORDER,
        folder_counts=counts,
        username=session["username"],
        email=session["email"],
        domain=DOMAIN,
    )


@app.route("/send", methods=["POST"])
@login_required
def send_mail():
    to_addr   = request.form.get("to", "").strip()
    cc_addr   = request.form.get("cc", "").strip()
    subject   = request.form.get("subject", "").strip()
    body      = request.form.get("body", "").strip()
    from_addr = session["email"]

    # email.utils.getaddresses() turns an empty CC string into a ('', '') entry
    # on Python 3.12+.  Drop empty entries so a blank CC does not make every
    # message look like it has an invalid recipient.
    recipients = [
        (name, addr)
        for name, addr in getaddresses([to_addr] + ([cc_addr] if cc_addr else []))
        if addr
    ]
    if not to_addr or not recipients:
        flash("받는 사람을 입력해 주세요.", "error")
        return redirect(url_for("compose"))
    if len(recipients) > MAX_RECIPIENTS or any(not addr or "@" not in addr for _, addr in recipients):
        flash("받는 사람 또는 참조 이메일 주소가 올바르지 않습니다.", "error")
        return redirect(url_for("compose"))
    if any("\r" in value or "\n" in value for value in (to_addr, cc_addr, subject)):
        flash("메일 헤더에 사용할 수 없는 문자가 포함되어 있습니다.", "error")
        return redirect(url_for("compose"))
    if len(subject) > 255:
        flash("제목은 255자 이하여야 합니다.", "error")
        return redirect(url_for("compose"))

    track_receipt = request.form.get("track_receipt") == "1"
    date_hdr = formatdate(localtime=True)
    msg_id = make_msgid(domain=DOMAIN)

    # 첨부파일 메모리 로드 (25MB 한도 검증 후 발송 및 보낸편지함 저장에 재사용)
    files = request.files.getlist("attachments")
    attachments_data = []
    total_size = 0
    MAX_TOTAL_SIZE = MAX_ATTACHMENT_BYTES

    for file_storage in files:
        if not file_storage or not file_storage.filename:
            continue

        orig_filename = os.path.basename(file_storage.filename.replace("\\", "/")).strip()
        if not orig_filename:
            continue

        file_bytes = file_storage.read(MAX_TOTAL_SIZE - total_size + 1)
        if not file_bytes:
            continue

        file_size = len(file_bytes)
        total_size += file_size
        if total_size > MAX_TOTAL_SIZE:
            flash("첨부파일 전체 용량은 25MB를 초과할 수 없습니다.", "error")
            return redirect(url_for("compose"))

        ctype, _ = mimetypes.guess_type(orig_filename)
        if not ctype:
            ctype = file_storage.content_type or "application/octet-stream"

        if "/" in ctype:
            maintype, subtype = ctype.split("/", 1)
        else:
            maintype, subtype = "application", "octet-stream"

        attachments_data.append((orig_filename, maintype, subtype, file_bytes))

    attached_count = len(attachments_data)
    sent_copy_msg = _build_outbound_email(
        from_addr, to_addr, cc_addr, subject, body, msg_id, date_hdr,
        attachments_data, pixel_url=None,
    )

    try:
        # SMTP 전송 (수신 확인 사용 시 수신자별 고유 1x1 픽셀을 삽입해 개별 확인 지원)
        receipt_draft = None
        if track_receipt:
            receipt_draft = build_receipt_draft(
                session["username"], from_addr, msg_id, subject, recipients
            )
            with smtplib.SMTP(SMTP_HOST, SMTP_PORT) as smtp:
                for rcpt in receipt_draft["recipients"]:
                    pixel_url = f"{PUBLIC_WEBMAIL_URL}/t/{rcpt['token']}.gif"
                    per_msg = _build_outbound_email(
                        from_addr, to_addr, cc_addr, subject, body, msg_id, date_hdr,
                        attachments_data, pixel_url=pixel_url,
                    )
                    smtp.send_message(per_msg, from_addr=from_addr, to_addrs=[rcpt["email"]])
            try:
                save_new_receipt(receipt_draft)
            except Exception as e:
                app.logger.warning("수신 확인 기록 저장 실패: %s", e)
        else:
            with smtplib.SMTP(SMTP_HOST, SMTP_PORT) as smtp:
                smtp.send_message(sent_copy_msg)

        # 보낸편지함에 픽셀 없는 깨끗한 사본 저장 (발신자 본인 오탐 방지)
        try:
            conn = get_imap()
            ensure_default_folders(conn)
            conn.append("Sent", "\\Seen", None, sent_copy_msg.as_bytes())
            conn.logout()
        except Exception as e:
            app.logger.warning("보낸편지함 저장 실패: %s", e)

        flash(f"메일이 전송되었습니다.{f' (첨부파일 {attached_count}개)' if attached_count else ''}", "success")
    except Exception:
        app.logger.exception("메일 전송 실패")
        flash("메일 전송에 실패했습니다. 잠시 후 다시 시도해 주세요.", "error")
        return redirect(url_for("compose"))

    return redirect(url_for("inbox"))


@app.route("/mark-read", methods=["POST"])
@login_required
def mark_read():
    """선택한 메일을 읽음(\\Seen) 또는 안읽음(-\\Seen) 상태로 변경한다."""
    folder = request.form.get("folder", "INBOX")
    action = request.form.get("action", "read")
    seqs = request.form.getlist("seq")

    if folder not in FOLDER_ORDER or action not in ("read", "unread") or any(not s.isdigit() for s in seqs):
        abort(400)

    if not seqs:
        flash("상태를 변경할 메일을 선택해 주세요.", "error")
        return redirect(url_for("inbox", folder_name=folder))

    flag_op = "+FLAGS" if action == "read" else "-FLAGS"
    try:
        conn = get_imap()
        conn.select(folder)
        for s in seqs:
            conn.store(s.encode(), flag_op, "\\Seen")
        conn.logout()
        label = "읽음" if action == "read" else "안 읽음"
        flash(f"{len(seqs)}개 메일을 '{label}' 상태로 변경했습니다.", "success")
    except Exception:
        app.logger.exception("읽음 상태 변경 실패")
        flash("메일 읽음 상태 변경에 실패했습니다.", "error")

    return redirect(url_for("inbox", folder_name=folder))


@app.route("/t/<token>.gif")
def tracking_pixel(token):
    """수신 확인 1x1 투명 픽셀 엔드포인트 (토큰 존재 여부와 무관하게 동일 GIF 응답)."""
    try:
        record_receipt_open_by_token(token, viewer_username=session.get("username"))
    except Exception as e:
        app.logger.warning("수신 확인 픽셀 처리 오류: %s", e)
    resp = Response(TRANSPARENT_GIF_BYTES, mimetype="image/gif")
    resp.headers["Cache-Control"] = "no-store, no-cache, must-revalidate, max-age=0"
    resp.headers["Pragma"] = "no-cache"
    resp.headers["Expires"] = "0"
    resp.headers["X-Content-Type-Options"] = "nosniff"
    return resp


@app.route("/receipts")
@login_required
def read_receipts():
    """수신 확인 메뉴 — 내가 보낸 메일의 상대방 열람 여부를 확인한다."""
    status_filter = request.args.get("status", "all").strip().lower()
    if status_filter not in ("all", "unread", "read"):
        status_filter = "all"

    try:
        conn = get_imap()
        counts = get_folder_counts(conn)
        conn.logout()
    except Exception:
        counts = {}

    all_items, stats = list_user_receipts(session["username"])
    if status_filter == "read":
        items = [r for r in all_items if r["any_read"]]
    elif status_filter == "unread":
        items = [r for r in all_items if not r["any_read"]]
    else:
        items = all_items

    return render_template(
        "receipts.html",
        receipts=items,
        stats=stats,
        status_filter=status_filter,
        current_folder="receipts",
        folder_labels=FOLDER_LABELS,
        folder_icons=FOLDER_ICONS,
        folder_order=FOLDER_ORDER,
        folder_counts=counts,
        username=session["username"],
        email=session["email"],
        domain=DOMAIN,
    )


@app.route("/receipts/delete", methods=["POST"])
@login_required
def delete_read_receipts():
    ids = request.form.getlist("receipt_id")
    removed = delete_user_receipts(session["username"], ids)
    if removed:
        flash(f"수신 확인 기록 {removed}건을 삭제했습니다.", "success")
    else:
        flash("삭제할 수신 확인 기록을 선택해 주세요.", "error")
    return redirect(url_for("read_receipts"))


@app.route("/delete", methods=["POST"])
@login_required
def delete_mail():
    folder = request.form.get("folder", "INBOX")
    seqs   = request.form.getlist("seq")

    if folder not in FOLDER_ORDER or any(not seq.isdigit() for seq in seqs):
        abort(400)

    if not seqs:
        flash("삭제할 메일을 선택해 주세요.", "error")
        return redirect(url_for("inbox", folder_name=folder))

    try:
        conn = get_imap()
        ensure_default_folders(conn)
        conn.select(folder)

        if folder == "Trash":
            # 휴지통에서 삭제 → 완전 삭제
            for s in seqs:
                conn.store(s.encode(), "+FLAGS", "\\Deleted")
            conn.expunge()
        else:
            # 다른 폴더 → 휴지통으로 이동
            for s in seqs:
                conn.copy(s.encode(), "Trash")
                conn.store(s.encode(), "+FLAGS", "\\Deleted")
            conn.expunge()

        conn.logout()
        flash(f"{len(seqs)}개 메일이 삭제되었습니다.", "success")
    except Exception:
        app.logger.exception("메일 삭제 실패")
        flash("메일 삭제에 실패했습니다. 잠시 후 다시 시도해 주세요.", "error")

    return redirect(url_for("inbox", folder_name=folder))


def learn_rspamd(raw_bytes, is_spam=True):
    """Rspamd 컨트롤러 API로 스팸/정상 메일을 학습시킨다."""
    endpoint = "learnspam" if is_spam else "learnham"
    url = f"{RSPAMD_CONTROLLER_URL.rstrip('/')}/{endpoint}"
    headers = {"Content-Type": "message/rfc822"}
    if RSPAMD_CONTROLLER_PASSWORD:
        headers["Password"] = RSPAMD_CONTROLLER_PASSWORD
    req = urllib.request.Request(
        url,
        data=raw_bytes,
        method="POST",
        headers=headers,
    )
    try:
        with urllib.request.urlopen(req, timeout=3) as resp:
            return resp.status == 200
    except Exception as e:
        app.logger.warning("Rspamd 학습(%s) 실패: %s", endpoint, e)
        return False


@app.route("/spam-action", methods=["POST"])
@login_required
def spam_action():
    folder = request.form.get("folder", "INBOX")
    action = request.form.get("action", "report")
    seqs = request.form.getlist("seq")

    if folder not in FOLDER_ORDER or action not in ("report", "not_spam") or any(not seq.isdigit() for seq in seqs):
        abort(400)

    if not seqs:
        flash("대상 메일을 선택해 주세요.", "error")
        return redirect(url_for("inbox", folder_name=folder))

    is_spam = action == "report"
    target_folder = "Junk" if is_spam else "INBOX"

    try:
        conn = get_imap()
        ensure_default_folders(conn)
        conn.select(folder)

        learned = 0
        for s in seqs:
            _, data = conn.fetch(s.encode(), "(BODY.PEEK[])")
            raw = None
            for item in data or []:
                if isinstance(item, tuple):
                    raw = item[1]
                    break
            if raw and learn_rspamd(raw, is_spam=is_spam):
                learned += 1

            if folder != target_folder:
                conn.copy(s.encode(), target_folder)
                conn.store(s.encode(), "+FLAGS", "\\Deleted")

        if folder != target_folder:
            conn.expunge()
        conn.logout()

        if is_spam:
            flash(f"{len(seqs)}개 메일을 스팸편지함으로 이동하고 필터에 학습했습니다.", "success")
        else:
            flash(f"{len(seqs)}개 메일을 받은편지함으로 이동하고 정상 메일로 학습했습니다.", "success")
    except Exception:
        app.logger.exception("스팸 처리 실패")
        flash("스팸 처리에 실패했습니다. 잠시 후 다시 시도해 주세요.", "error")

    return redirect(url_for("inbox", folder_name=folder))


# ── 라우트: 설정 ─────────────────────────────────────

@app.route("/settings")
@login_required
def settings():
    try:
        conn = get_imap()
        counts = get_folder_counts(conn)
        conn.logout()
    except Exception:
        counts = {}
    return render_template(
        "settings.html",
        current_folder="settings",
        folder_labels=FOLDER_LABELS,
        folder_icons=FOLDER_ICONS,
        folder_order=FOLDER_ORDER,
        folder_counts=counts,
        username=session["username"],
        email=session["email"],
        domain=DOMAIN,
    )


@app.route("/settings/password", methods=["POST"])
@login_required
def change_password():
    current  = request.form.get("current",  "")
    new_pw   = request.form.get("new",      "")
    new_pw2  = request.form.get("new2",     "")

    if not current or not new_pw:
        flash("현재 비밀번호와 새 비밀번호를 입력해 주세요.", "error")
        return redirect(url_for("settings"))

    pw_key = f"pwchange-user:{session['username']}"
    if rate_limit_exceeded([pw_key], LOGIN_WINDOW_SECONDS, 5):
        flash("비밀번호 입력 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.", "error")
        return redirect(url_for("settings"))

    # 현재 비밀번호 검증
    try:
        conn = get_imap(session["username"], current)
        conn.logout()
    except Exception:
        rate_limit_record([pw_key])
        flash("현재 비밀번호가 올바르지 않습니다.", "error")
        return redirect(url_for("settings"))

    policy_error = password_policy_error(new_pw)
    if policy_error:
        flash(policy_error, "error")
        return redirect(url_for("settings"))
    if new_pw != new_pw2:
        flash("새 비밀번호가 일치하지 않습니다.", "error")
        return redirect(url_for("settings"))

    if update_password(session["username"], new_pw):
        rate_limit_reset([pw_key])
        token = session.get("auth_token")
        # 현재 세션을 제외한 동일 계정의 다른 모든 브라우저 세션을 즉시 폐기
        for other_tok, rec in list(AUTH_SESSIONS.items()):
            if rec.get("username") == session["username"] and other_tok != token:
                AUTH_SESSIONS.pop(other_tok, None)
        if token in AUTH_SESSIONS:
            AUTH_SESSIONS[token]["password"] = new_pw
        flash("비밀번호가 변경되었습니다. 다른 기기 세션과 알림 토큰도 만료되었습니다.", "success")
    else:
        flash("비밀번호 변경에 실패했습니다.", "error")

    return redirect(url_for("settings"))


# ── 라우트: 관리자 ───────────────────────────────────

@app.route("/admin")
@admin_required
def admin_dashboard():
    try:
        conn = get_imap()
        counts = get_folder_counts(conn)
        conn.logout()
    except Exception:
        counts = {}

    pending_dict = read_pending_users()
    pending_list = list(pending_dict.values())
    pending_list.sort(key=lambda x: x.get("created_at", ""), reverse=True)

    users_dict = read_users()
    profiles = read_user_profiles()
    user_list = []
    for u in sorted(users_dict.keys()):
        prof = profiles.get(u) or {}
        user_list.append({
            "username": u,
            "email": f"{u}@{DOMAIN}",
            "full_name": prof.get("full_name", ""),
            "phone": prof.get("phone", ""),
            "privacy_agreed_at": prof.get("privacy_agreed_at", ""),
            "is_admin": u.lower() in ADMIN_USERS,
        })

    return render_template(
        "admin.html",
        pending_users=pending_list,
        users=user_list,
        current_folder="admin",
        folder_labels=FOLDER_LABELS,
        folder_icons=FOLDER_ICONS,
        folder_order=FOLDER_ORDER,
        folder_counts=counts,
        username=session["username"],
        email=session["email"],
        domain=DOMAIN,
    )


@app.route("/admin/approve/<username>", methods=["POST"])
@admin_required
def admin_approve(username):
    success, msg = approve_user(username)
    app.logger.info(
        "admin_action=approve target=%s actor=%s ip=%s ok=%s",
        username, session.get("username"), client_ip(), success,
    )
    if success:
        flash(msg, "success")
    else:
        flash(msg, "error")
    return redirect(url_for("admin_dashboard"))


@app.route("/admin/reject/<username>", methods=["POST"])
@admin_required
def admin_reject(username):
    success, msg = reject_user(username)
    app.logger.info(
        "admin_action=reject target=%s actor=%s ip=%s ok=%s",
        username, session.get("username"), client_ip(), success,
    )
    if success:
        flash(msg, "info")
    else:
        flash(msg, "error")
    return redirect(url_for("admin_dashboard"))


@app.route("/admin/delete/<username>", methods=["POST"])
@admin_required
def admin_delete(username):
    if username.lower() == session["username"].lower():
        flash("현재 로그인 중인 본인 관리자 계정은 삭제할 수 없습니다.", "error")
        return redirect(url_for("admin_dashboard"))

    success, msg = delete_user(username)
    app.logger.info(
        "admin_action=delete target=%s actor=%s ip=%s ok=%s",
        username, session.get("username"), client_ip(), success,
    )
    if success:
        flash(msg, "success")
    else:
        flash(msg, "error")
    return redirect(url_for("admin_dashboard"))


@app.route("/admin/reset-password", methods=["POST"])
@admin_required
def admin_reset_password():
    target_user = request.form.get("target_user", "").strip().lower()
    new_pw = request.form.get("new_password", "")

    if not is_valid_username(target_user) or not new_pw:
        flash("사용자 아이디와 새 비밀번호를 모두 입력해 주세요.", "error")
        return redirect(url_for("admin_dashboard"))

    policy_error = password_policy_error(new_pw)
    if policy_error:
        flash(policy_error, "error")
        return redirect(url_for("admin_dashboard"))

    if update_password(target_user, new_pw):
        # Existing browser sessions must re-authenticate after an administrator
        # resets the account password.
        for token, record in list(AUTH_SESSIONS.items()):
            if record["username"] == target_user:
                AUTH_SESSIONS.pop(token, None)
        app.logger.info(
            "admin_action=reset_password target=%s actor=%s ip=%s ok=True",
            target_user, session.get("username"), client_ip(),
        )
        flash(f"'{target_user}' 계정의 비밀번호가 성공적으로 변경되었습니다.", "success")
    else:
        flash(f"'{target_user}' 계정의 비밀번호 변경에 실패했습니다. (존재하지 않는 계정)", "error")

    return redirect(url_for("admin_dashboard"))


@app.route("/api/users")
@admin_required
def api_users():
    users = read_users()
    return jsonify({
        "users": [
            {
                "username": u,
                "email": f"{u}@{DOMAIN}",
                "is_admin": u.lower() in ADMIN_USERS,
            }
            for u in sorted(users.keys())
        ]
    })


# ── 모바일 실시간/절전 메일 알림 API (256-bit 읽기전용 토큰) ───────────

_PUSH_TOKENS_LOCK = threading.Lock()


def _hash_push_token(raw_token):
    return hashlib.sha256(raw_token.encode("utf-8")).hexdigest()


def _read_push_tokens():
    try:
        with open(PUSH_TOKENS_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
            return data if isinstance(data, dict) else {}
    except (FileNotFoundError, json.JSONDecodeError, OSError):
        return {}


def _write_push_tokens(data):
    parent = os.path.dirname(PUSH_TOKENS_FILE) or "/var/mail"
    fd, tmp_path = tempfile.mkstemp(prefix=".push_tokens_", dir=parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        os.chmod(tmp_path, 0o600)
        os.replace(tmp_path, PUSH_TOKENS_FILE)
    except Exception:
        try:
            os.unlink(tmp_path)
        except OSError:
            pass
        raise


def _issue_push_token(username):
    raw_token = secrets.token_hex(32)
    h = _hash_push_token(raw_token)
    with _PUSH_TOKENS_LOCK:
        tokens = _read_push_tokens()
        # Cap to 5 active devices per user (drop oldest)
        user_items = sorted(
            [(k, v) for k, v in tokens.items() if v.get("username") == username],
            key=lambda kv: kv[1].get("created_at", 0),
        )
        while len(user_items) >= 5:
            old_k, _ = user_items.pop(0)
            tokens.pop(old_k, None)
        tokens[h] = {
            "username": username,
            "created_at": int(time.time()),
        }
        _write_push_tokens(tokens)
    return raw_token


def _revoke_user_push_tokens(username):
    """계정 삭제/비밀번호 변경 시 해당 사용자의 모든 푸시 토큰을 즉시 폐기한다."""
    if not username:
        return
    with _PUSH_TOKENS_LOCK:
        tokens = _read_push_tokens()
        kept = {k: v for k, v in tokens.items() if v.get("username") != username}
        if len(kept) != len(tokens):
            _write_push_tokens(kept)


def _resolve_push_bearer():
    auth = request.headers.get("Authorization", "")
    if not auth.startswith("Bearer "):
        return None
    raw = auth[7:].strip()
    if len(raw) != 64:
        return None
    h = _hash_push_token(raw)
    with _PUSH_TOKENS_LOCK:
        tokens = _read_push_tokens()
        entry = tokens.get(h)
    if not entry:
        return None
    uname = entry.get("username", "")
    if not is_valid_username(uname):
        return None
    if uname not in read_users():
        return None
    return uname


def _safe_mbox_path(username):
    if not is_valid_username(username):
        return None
    base = os.path.realpath(MAIL_SPOOL)
    candidate = os.path.realpath(os.path.join(base, username))
    if not candidate.startswith(base + os.sep):
        return None
    return candidate


def _decode_mime_header(raw_val):
    if not raw_val:
        return ""
    try:
        return str(make_header(decode_header(raw_val))).strip()
    except Exception:
        return str(raw_val).strip()


def _parse_cursor(cursor_str):
    if not cursor_str or ":" not in cursor_str:
        return None, None
    p1, p2 = cursor_str.split(":", 1)
    try:
        return int(p1), int(p2)
    except ValueError:
        return None, None


def _scan_new_mbox_messages(username, cursor_str):
    """
    `/var/mail/<username>` mbox 파일에서 cursor 이후 새로 추가된 메일의
    헤더(보낸 사람, 제목, 시각)만 경량 파싱한다. 본문·첨부는 전송하지 않는다.
    """
    path = _safe_mbox_path(username)
    if not path or not os.path.isfile(path):
        return "0:0", []

    try:
        st = os.stat(path)
    except OSError:
        return "0:0", []

    cur_ino, cur_size = st.st_ino, st.st_size
    new_cursor = f"{cur_ino}:{cur_size}"
    prev_ino, prev_offset = _parse_cursor(cursor_str)

    # First sync, inode rotation, or mbox compaction/deletion -> reset baseline safely
    if prev_ino is None or prev_ino != cur_ino or prev_offset < 0 or prev_offset > cur_size:
        return new_cursor, []

    if cur_size == prev_offset:
        return new_cursor, []

    # Read only newly appended bytes (cap at 4MB safety bound)
    read_len = min(cur_size - prev_offset, 4 * 1024 * 1024)
    start_pos = cur_size - read_len
    try:
        with open(path, "rb") as f:
            f.seek(start_pos)
            chunk = f.read(read_len)
    except OSError:
        return new_cursor, []

    # Split mbox messages on line-start "From " envelope separator
    raw_msgs = re.split(rb"(?:^|\n)From [^\n]*\n", chunk)
    results = []
    for raw in raw_msgs:
        raw = raw.lstrip(b"\r\n")
        if not raw:
            continue
        # Parse headers only (up to first blank line)
        sep = raw.find(b"\n\n")
        if sep == -1:
            sep = raw.find(b"\r\n\r\n")
        header_bytes = raw[:sep] if sep != -1 else raw[:8192]
        if not header_bytes.strip():
            continue
        try:
            msg = email.message_from_bytes(header_bytes)
        except Exception:
            continue

        subj = _decode_mime_header(msg.get("Subject", ""))
        from_raw = _decode_mime_header(msg.get("From", ""))
        if "DON'T DELETE THIS MESSAGE -- FOLDER INTERNAL DATA" in subj:
            continue
        # Skip messages flagged as spam by Rspamd
        if (msg.get("X-Spam", "").strip().lower() == "yes"
                or msg.get("X-Spam-Flag", "").strip().lower() == "yes"):
            continue

        sender_name, sender_addr = parseaddr(from_raw)
        sender_display = _decode_mime_header(sender_name) or sender_addr or from_raw or "발신자 미상"
        msg_id = (msg.get("Message-ID") or "").strip() or hashlib.sha1(header_bytes[:256]).hexdigest()[:16]
        results.append({
            "id": msg_id[:120],
            "from": sender_display[:80],
            "subject": (subj or "(제목 없음)")[:120],
            "date": (msg.get("Date") or "")[:64],
        })

    return new_cursor, results[-10:]


@app.route("/api/push/token/login", methods=["POST"])
def api_push_token_login():
    payload = request.get_json(silent=True) or {}
    raw_user = str(payload.get("username", "")).strip().lower()
    if raw_user.endswith(f"@{DOMAIN}"):
        raw_user = raw_user[: -(len(DOMAIN) + 1)]
    password = str(payload.get("password", ""))

    ip = client_ip()
    if rate_limit_exceeded([f"push_login_ip:{ip}"], LOGIN_WINDOW_SECONDS, LOGIN_IP_MAX_ATTEMPTS) or (
        raw_user and rate_limit_exceeded([f"push_login_u:{raw_user}"], LOGIN_WINDOW_SECONDS, LOGIN_MAX_ATTEMPTS)
    ):
        return jsonify({"error": "로그인 시도가 너무 많습니다. 잠시 후 다시 시도하세요."}), 429

    if not is_valid_username(raw_user) or not password or len(password) > 256:
        rate_limit_record([f"push_login_ip:{ip}"])
        return jsonify({"error": "메일 아이디 또는 비밀번호가 올바르지 않습니다."}), 401

    users = read_users()
    entry = users.get(raw_user)
    if not entry:
        rate_limit_record([f"push_login_ip:{ip}", f"push_login_u:{raw_user}"])
        return jsonify({"error": "메일 아이디 또는 비밀번호가 올바르지 않습니다."}), 401

    stored_hash = entry["hash"]
    if stored_hash.startswith("{SHA512-CRYPT}"):
        stored_hash = stored_hash[len("{SHA512-CRYPT}"):]
    ok = False
    try:
        ok = sha512_crypt.verify(password, stored_hash)
    except Exception:
        ok = False

    if not ok:
        rate_limit_record([f"push_login_ip:{ip}", f"push_login_u:{raw_user}"])
        return jsonify({"error": "메일 아이디 또는 비밀번호가 올바르지 않습니다."}), 401

    rate_limit_reset([f"push_login_u:{raw_user}"])
    token = _issue_push_token(raw_user)
    cursor, _ = _scan_new_mbox_messages(raw_user, None)
    return jsonify({
        "username": raw_user,
        "email": f"{raw_user}@{DOMAIN}",
        "push_token": token,
        "cursor": cursor,
    })


@app.route("/api/push/token/revoke", methods=["POST"])
def api_push_token_revoke():
    auth = request.headers.get("Authorization", "")
    if auth.startswith("Bearer "):
        raw = auth[7:].strip()
        if len(raw) == 64:
            h = _hash_push_token(raw)
            with _PUSH_TOKENS_LOCK:
                tokens = _read_push_tokens()
                if h in tokens:
                    tokens.pop(h, None)
                    _write_push_tokens(tokens)
    return jsonify({"revoked": True})


@app.route("/api/push/poll", methods=["GET"])
def api_push_poll():
    username = _resolve_push_bearer()
    if not username:
        return jsonify({"error": "유효하지 않은 알림 토큰입니다."}), 401
    cursor_in = request.args.get("cursor", "")
    new_cursor, messages = _scan_new_mbox_messages(username, cursor_in)
    return jsonify({
        "username": username,
        "cursor": new_cursor,
        "messages": messages,
    })


_SSE_LOCK = threading.Lock()
_SSE_GLOBAL_ACTIVE = 0
_SSE_USER_ACTIVE = {}
MAX_SSE_GLOBAL = 8
MAX_SSE_PER_USER = 2


@app.route("/api/push/stream", methods=["GET"])
def api_push_stream():
    global _SSE_GLOBAL_ACTIVE
    username = _resolve_push_bearer()
    if not username:
        return jsonify({"error": "유효하지 않은 알림 토큰입니다."}), 401
    cursor_in = request.args.get("cursor", "")

    with _SSE_LOCK:
        user_cnt = _SSE_USER_ACTIVE.get(username, 0)
        if _SSE_GLOBAL_ACTIVE >= MAX_SSE_GLOBAL or user_cnt >= MAX_SSE_PER_USER:
            return jsonify({"error": "동시 실시간 알림 연결 한도를 초과했습니다."}), 429
        _SSE_GLOBAL_ACTIVE += 1
        _SSE_USER_ACTIVE[username] = user_cnt + 1

    def generate():
        global _SSE_GLOBAL_ACTIVE
        try:
            cursor, initial_msgs = _scan_new_mbox_messages(username, cursor_in)
            yield f"event: ready\ndata: {json.dumps({'cursor': cursor, 'username': username}, ensure_ascii=False)}\n\n"
            if initial_msgs:
                yield f"event: mail\ndata: {json.dumps({'cursor': cursor, 'messages': initial_msgs}, ensure_ascii=False)}\n\n"

            started = time.monotonic()
            last_ping = started
            # Run 240s cycle with 45s keepalive to minimize mobile LTE radio wakeups while keeping 1-3s alerts
            while time.monotonic() - started < 240.0:
                time.sleep(3.0)
                new_cursor, msgs = _scan_new_mbox_messages(username, cursor)
                if msgs:
                    cursor = new_cursor
                    yield f"event: mail\ndata: {json.dumps({'cursor': cursor, 'messages': msgs}, ensure_ascii=False)}\n\n"
                elif new_cursor != cursor:
                    cursor = new_cursor
                    yield f"event: cursor\ndata: {json.dumps({'cursor': cursor}, ensure_ascii=False)}\n\n"
                elif time.monotonic() - last_ping >= 45.0:
                    last_ping = time.monotonic()
                    yield ": keepalive\n\n"

            yield f"event: reconnect\ndata: {json.dumps({'cursor': cursor}, ensure_ascii=False)}\n\n"
        finally:
            with _SSE_LOCK:
                _SSE_GLOBAL_ACTIVE = max(0, _SSE_GLOBAL_ACTIVE - 1)
                cur = _SSE_USER_ACTIVE.get(username, 1) - 1
                if cur <= 0:
                    _SSE_USER_ACTIVE.pop(username, None)
                else:
                    _SSE_USER_ACTIVE[username] = cur

    return Response(
        generate(),
        mimetype="text/event-stream",
        headers={
            "Cache-Control": "no-cache, no-store",
            "X-Accel-Buffering": "no",
        },
    )


# ── 메인 ──────────────────────────────────────────────

def init_mail_permissions():
    """앱 기동 시(WSGI/직접 실행 모두) 계정 파일과 사서함 권한을 보정한다."""
    ensure_users_file_permissions()
    ensure_mailbox_permissions()


init_mail_permissions()

if __name__ == "__main__":
    app.run(host="0.0.0.0", port=8082, debug=False)
