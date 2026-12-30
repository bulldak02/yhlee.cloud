import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from flask import Flask, Response, jsonify, make_response, redirect, request, send_file

app = Flask(__name__, static_folder="static", static_url_path="/static")

PORT = int(os.environ.get("PORT", "8090"))
DATABASE_PATH = os.environ.get("DATABASE_PATH", "/app/data/tube_portal.db")
LOCAL_APK_DIR = Path(os.environ.get("LOCAL_APK_DIR", "/app/apk"))
APK_CACHE_DIR = Path(os.environ.get("APK_CACHE_DIR", "/tmp/apk-cache"))

SSO_AUTHORIZE_URL = os.environ.get("SSO_AUTHORIZE_URL", "https://auth.yhlee.cloud/sso/authorize")
SSO_EXCHANGE_URL = os.environ.get("SSO_EXCHANGE_URL", "http://auth-sso:8088/internal/sso/exchange")
SSO_REDIRECT_URI = os.environ.get("SSO_REDIRECT_URI", "https://tube.yhlee.cloud/api/auth/sso/callback")
SSO_CLIENT_ID = os.environ.get("SSO_CLIENT_ID", "tube")
SSO_INTERNAL_SECRET = os.environ.get("SSO_INTERNAL_SECRET", "").strip()
PUBLIC_ORIGIN = os.environ.get("PUBLIC_ORIGIN", "https://tube.yhlee.cloud").rstrip("/")

GITHUB_RELEASES_API = os.environ.get(
    "GITHUB_RELEASES_API",
    "https://api.github.com/repos/bulldak02/yhlee.cloud/releases?per_page=25",
)
RELEASE_TAG_PREFIX = "yhtube-v"
RELEASE_CACHE_TTL_SECS = 300
SESSION_TTL_SECS = 7 * 24 * 3600
SSO_STATE_TTL_SECS = 300
SESSION_COOKIE = "__Host-tube_session"
SSO_STATE_COOKIE = "__Host-tube_sso_state"
LEGACY_SESSION_COOKIE = "tube_session"
ALLOWED_DOWNLOAD_PREFIX = "https://github.com/bulldak02/yhlee.cloud/releases/download/"
MANUAL_REFRESH_COOLDOWN_SECS = 15
SESSION_COOKIE_SECURE = os.environ.get("SESSION_COOKIE_SECURE", "1") == "1"

_release_lock = threading.Lock()
_release_cache = {"fetched_at": 0.0, "releases": []}
_download_lock = threading.Lock()
_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def get_db() -> sqlite3.Connection:
    Path(DATABASE_PATH).parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(DATABASE_PATH, timeout=10.0)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("PRAGMA synchronous=NORMAL;")
    return conn


def init_db() -> None:
    with get_db() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS sessions (
                token_hash TEXT PRIMARY KEY,
                username TEXT NOT NULL,
                email TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'user',
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            )
            """
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_sessions_exp ON sessions(expires_at)")
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS download_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL,
                tag_name TEXT NOT NULL,
                version TEXT NOT NULL,
                downloaded_at INTEGER NOT NULL
            )
            """
        )
        conn.commit()


init_db()


def is_https_request() -> bool:
    proto = request.headers.get("X-Forwarded-Proto", "").lower()
    return proto == "https" or request.is_secure


def set_cookie_secure(resp: Response, name: str, value: str, max_age: int) -> None:
    use_secure = SESSION_COOKIE_SECURE or is_https_request()
    resp.set_cookie(
        name,
        value,
        max_age=max_age,
        httponly=True,
        secure=use_secure,
        samesite="Lax",
        path="/",
    )


def verify_same_origin() -> bool:
    if request.headers.get("X-Requested-With", "").strip().lower() != "fetch":
        return False
    sec_fetch = request.headers.get("Sec-Fetch-Site", "").lower()
    if sec_fetch and sec_fetch not in ("same-origin", "none"):
        return False
    origin = request.headers.get("Origin", "").rstrip("/")
    if origin:
        if origin != PUBLIC_ORIGIN:
            return False
        return True
    return sec_fetch == "same-origin"


def create_session(user: dict) -> str:
    raw_token = secrets.token_hex(32)
    token_hash = sha256_hex(raw_token.encode("utf-8"))
    now = int(time.time())
    expires_at = now + SESSION_TTL_SECS
    with get_db() as conn:
        conn.execute("DELETE FROM sessions WHERE expires_at < ?", (now,))
        conn.execute(
            "INSERT INTO sessions (token_hash, username, email, role, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
            (
                token_hash,
                str(user.get("username", "")),
                str(user.get("email", "")),
                str(user.get("role", "user")),
                now,
                expires_at,
            ),
        )
        conn.commit()
    return raw_token


def get_current_user() -> dict | None:
    raw_token = request.cookies.get(SESSION_COOKIE, "").strip()
    if len(raw_token) != 64:
        return None
    token_hash = sha256_hex(raw_token.encode("utf-8"))
    now = int(time.time())
    with get_db() as conn:
        row = conn.execute(
            "SELECT username, email, role, expires_at FROM sessions WHERE token_hash = ?",
            (token_hash,),
        ).fetchone()
        if not row:
            return None
        if row["expires_at"] <= now:
            conn.execute("DELETE FROM sessions WHERE token_hash = ?", (token_hash,))
            conn.commit()
            return None
        return {
            "username": row["username"],
            "email": row["email"],
            "role": row["role"],
        }


def delete_current_session() -> None:
    raw_token = request.cookies.get(SESSION_COOKIE, "").strip()
    if len(raw_token) != 64:
        return
    token_hash = sha256_hex(raw_token.encode("utf-8"))
    with get_db() as conn:
        conn.execute("DELETE FROM sessions WHERE token_hash = ?", (token_hash,))
        conn.commit()


def record_download(username: str, tag_name: str, version: str) -> None:
    with get_db() as conn:
        conn.execute(
            "INSERT INTO download_logs (username, tag_name, version, downloaded_at) VALUES (?, ?, ?, ?)",
            (username, tag_name, version, int(time.time())),
        )
        conn.commit()


def get_total_downloads() -> int:
    with get_db() as conn:
        row = conn.execute("SELECT COUNT(*) AS cnt FROM download_logs").fetchone()
        return int(row["cnt"]) if row else 0


def parse_semver(ver: str) -> tuple[int, ...]:
    nums = re.findall(r"\d+", ver)
    return tuple(int(n) for n in nums) if nums else (0,)


def fetch_github_releases() -> list[dict]:
    req = urllib.request.Request(
        GITHUB_RELEASES_API,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "YhTube-Portal/1.0",
        },
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        data = json.loads(resp.read().decode("utf-8"))

    releases = []
    for item in data:
        if item.get("draft") or item.get("prerelease"):
            continue
        tag = str(item.get("tag_name", ""))
        if not tag.startswith(RELEASE_TAG_PREFIX):
            continue
        apk_asset = None
        for asset in item.get("assets") or []:
            name = str(asset.get("name", ""))
            if name.lower().endswith(".apk"):
                apk_asset = asset
                break
        if not apk_asset:
            continue

        body = str(item.get("body", "") or "")
        version = tag[len(RELEASE_TAG_PREFIX):].strip()
        code_m = re.search(r"\(code\s+(\d+)\)", body)
        vcode = int(code_m.group(1)) if code_m else 0
        sha_m = re.search(r"SHA-256:\s*`?([0-9a-fA-F]{64})`?", body)
        sha = sha_m.group(1).lower() if sha_m else ""
        ext_m = re.search(r"NewPipeExtractor\s*`?([vV0-9.a-zA-Z_-]+)`?", body)
        extractor = ext_m.group(1) if ext_m else ""

        releases.append(
            {
                "tag": tag,
                "version": version,
                "version_code": vcode,
                "extractor": extractor,
                "sha256": sha,
                "size_bytes": int(apk_asset.get("size", 0)),
                "file_name": str(apk_asset.get("name", f"yhtube-v{version}.apk")),
                "published_at": str(item.get("published_at", "")),
                "source": "github",
                "_download_url": str(apk_asset.get("browser_download_url", "")),
            }
        )

    releases.sort(key=lambda r: (r["version_code"], parse_semver(r["version"])), reverse=True)
    return releases


def build_local_fallback_release() -> dict | None:
    local_apk = LOCAL_APK_DIR / "yhtube-release.apk"
    if not local_apk.is_file():
        return None
    stat = local_apk.stat()
    return {
        "tag": "yhtube-local",
        "version": "local",
        "version_code": 0,
        "extractor": "NewPipeExtractor",
        "sha256": sha256_file(local_apk),
        "size_bytes": stat.st_size,
        "file_name": "yhtube-release.apk",
        "published_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(stat.st_mtime)),
        "source": "local",
        "_local_path": str(local_apk),
    }


def get_releases(force: bool = False) -> list[dict]:
    now = time.time()
    with _release_lock:
        if not force and _release_cache["releases"] and (now - _release_cache["fetched_at"] < RELEASE_CACHE_TTL_SECS):
            return list(_release_cache["releases"])

    fetched = []
    try:
        fetched = fetch_github_releases()
    except Exception:
        fetched = []

    if not fetched:
        local_rel = build_local_fallback_release()
        if local_rel:
            fetched = [local_rel]

    with _release_lock:
        if fetched:
            _release_cache["releases"] = fetched
            _release_cache["fetched_at"] = now
            return list(fetched)
        return list(_release_cache["releases"])


def sanitize_release_public(rel: dict) -> dict:
    return {
        "tag": rel["tag"],
        "version": rel["version"],
        "version_code": rel["version_code"],
        "extractor": rel["extractor"],
        "sha256": rel["sha256"],
        "size_bytes": rel["size_bytes"],
        "file_name": rel["file_name"],
        "published_at": rel["published_at"],
        "source": rel["source"],
    }


def ensure_cached_apk(rel: dict) -> Path:
    if rel.get("_local_path"):
        p = Path(rel["_local_path"])
        if p.is_file():
            return p
        raise FileNotFoundError("Local APK missing")

    safe_tag = re.sub(r"[^a-zA-Z0-9._-]", "_", rel["tag"])
    APK_CACHE_DIR.mkdir(parents=True, exist_ok=True)
    cached_path = APK_CACHE_DIR / f"{safe_tag}.apk"

    with _download_lock:
        expected_sha = str(rel.get("sha256", "")).strip().lower()
        if not _SHA256_RE.match(expected_sha):
            raise ValueError("Missing or invalid expected SHA-256")

        if cached_path.is_file() and cached_path.stat().st_size > 100_000:
            if hmac.compare_digest(sha256_file(cached_path), expected_sha):
                return cached_path
            cached_path.unlink(missing_ok=True)

        # Keep cache small inside tmpfs (at most 2 APKs)
        existing = sorted(APK_CACHE_DIR.glob("*.apk"), key=lambda x: x.stat().st_mtime)
        while len(existing) >= 2:
            old = existing.pop(0)
            old.unlink(missing_ok=True)

        url = str(rel.get("_download_url", "")).strip()
        if not url.startswith(ALLOWED_DOWNLOAD_PREFIX):
            raise ValueError("Untrusted download origin")

        tmp_path = APK_CACHE_DIR / f"{safe_tag}.{os.getpid()}.{secrets.token_hex(4)}.part"
        req = urllib.request.Request(url, headers={"User-Agent": "YhTube-Portal/1.0"})
        h = hashlib.sha256()
        first_bytes = bytearray()
        has_sig_block = False
        sig_tail = b""
        try:
            with urllib.request.urlopen(req, timeout=60) as resp, tmp_path.open("wb") as out:
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    if len(first_bytes) < 4:
                        first_bytes.extend(chunk[: 4 - len(first_bytes)])
                    if not has_sig_block:
                        window = sig_tail + chunk
                        if b"APK Sig Block 42" in window:
                            has_sig_block = True
                        sig_tail = window[-32:]
                    out.write(chunk)
                    h.update(chunk)

            if bytes(first_bytes) != b"PK\x03\x04" or not has_sig_block:
                raise ValueError("Invalid signed APK payload")

            actual_sha = h.hexdigest()
            if not hmac.compare_digest(actual_sha, expected_sha):
                raise ValueError("SHA-256 verification failed")

            tmp_path.replace(cached_path)
            return cached_path
        except Exception:
            tmp_path.unlink(missing_ok=True)
            raise


# ---- Routes ----

@app.route("/health")
def health():
    return jsonify({"status": "ok"})


@app.route("/")
def index():
    resp = make_response(send_file(Path(app.static_folder) / "index.html"))
    resp.headers["Cache-Control"] = "no-store, must-revalidate"
    return resp


@app.route("/styles.css")
def serve_css():
    resp = make_response(send_file(Path(app.static_folder) / "styles.css", mimetype="text/css"))
    resp.headers["Cache-Control"] = "no-store, must-revalidate"
    return resp


@app.route("/app.js")
def serve_js():
    resp = make_response(send_file(Path(app.static_folder) / "app.js", mimetype="application/javascript"))
    resp.headers["Cache-Control"] = "no-store, must-revalidate"
    return resp


ALLOWED_GUIDE_IMAGES = {
    "play-protect-quick.png",
    "play-protect-step1.png",
    "play-protect-step2.png",
    "play-protect-step3.png",
    "play-protect-galaxy.png",
}


@app.route("/img/<name>")
def serve_guide_image(name: str):
    if name not in ALLOWED_GUIDE_IMAGES:
        return jsonify({"error": "Not found"}), 404
    resp = make_response(send_file(Path(app.static_folder) / "img" / name, mimetype="image/png"))
    resp.headers["Cache-Control"] = "public, max-age=3600"
    return resp


@app.route("/api/me")
def api_me():
    user = get_current_user()
    if user:
        return jsonify({"authenticated": True, "user": user})
    return jsonify({"authenticated": False})


@app.route("/api/release")
def api_release():
    want_refresh = request.args.get("refresh") == "1"
    force = False
    if want_refresh:
        user = get_current_user()
        if user and user.get("role") == "admin":
            with _release_lock:
                elapsed = time.time() - _release_cache["fetched_at"]
            if elapsed >= MANUAL_REFRESH_COOLDOWN_SECS:
                force = True
    releases = get_releases(force=force)
    latest = sanitize_release_public(releases[0]) if releases else None
    history = [sanitize_release_public(r) for r in releases[:10]]
    return jsonify(
        {
            "latest": latest,
            "releases": history,
            "total_downloads": get_total_downloads(),
        }
    )


@app.route("/api/auth/sso/login")
def sso_login():
    state_token = secrets.token_hex(32)
    qs = urllib.parse.urlencode(
        {
            "client": SSO_CLIENT_ID,
            "redirect_uri": SSO_REDIRECT_URI,
            "state": state_token,
        }
    )
    resp = make_response(redirect(f"{SSO_AUTHORIZE_URL}?{qs}", code=302))
    set_cookie_secure(resp, SSO_STATE_COOKIE, state_token, SSO_STATE_TTL_SECS)
    return resp


@app.route("/api/auth/sso/callback")
def sso_callback():
    code = request.args.get("code", "").strip()
    state = request.args.get("state", "").strip()
    expected_state = request.cookies.get(SSO_STATE_COOKIE, "").strip()

    if not code or not state or not expected_state or not hmac.compare_digest(expected_state, state):
        return jsonify({"error": "SSO 상태 검증에 실패했습니다. 다시 로그인해 주세요."}), 403

    if not SSO_INTERNAL_SECRET:
        return jsonify({"error": "SSO 내부 시크릿이 구성되지 않았습니다."}), 500

    payload = json.dumps(
        {
            "code": code,
            "client": SSO_CLIENT_ID,
            "redirect_uri": SSO_REDIRECT_URI,
        }
    ).encode("utf-8")

    exchange_req = urllib.request.Request(
        SSO_EXCHANGE_URL,
        data=payload,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "X-SSO-Secret": SSO_INTERNAL_SECRET,
        },
    )

    try:
        with urllib.request.urlopen(exchange_req, timeout=8) as resp:
            body = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError:
        return jsonify({"error": "SSO 인가 코드가 만료되었거나 유효하지 않습니다."}), 401
    except Exception:
        return jsonify({"error": "중앙 SSO 서버와 통신할 수 없습니다."}), 502

    user = body.get("user")
    if not isinstance(user, dict) or not user.get("username"):
        return jsonify({"error": "SSO 사용자 정보를 확인할 수 없습니다."}), 401

    session_token = create_session(user)
    resp = make_response(redirect("/", code=302))
    set_cookie_secure(resp, SESSION_COOKIE, session_token, SESSION_TTL_SECS)
    set_cookie_secure(resp, SSO_STATE_COOKIE, "", 0)
    return resp


@app.route("/api/auth/logout", methods=["POST"])
def api_logout():
    if not verify_same_origin():
        return jsonify({"error": "Invalid origin"}), 403
    delete_current_session()
    resp = make_response(jsonify({"logged_out": True}))
    set_cookie_secure(resp, SESSION_COOKIE, "", 0)
    set_cookie_secure(resp, LEGACY_SESSION_COOKIE, "", 0)
    return resp


@app.route("/api/download/latest")
@app.route("/api/download/<tag>")
def api_download(tag: str | None = None):
    user = get_current_user()
    if not user:
        accept = request.headers.get("Accept", "")
        if "text/html" in accept:
            return redirect("/api/auth/sso/login", code=302)
        return jsonify({"error": "yhlee.cloud 통합 로그인(SSO)이 필요합니다."}), 401

    releases = get_releases(force=False)
    if not releases:
        return jsonify({"error": "다운로드 가능한 APK 릴리즈가 아직 없습니다."}), 404

    if tag:
        target = next((r for r in releases if r["tag"] == tag), None)
        if not target:
            return jsonify({"error": "요청한 버전의 릴리즈를 찾을 수 없습니다."}), 404
    else:
        target = releases[0]

    try:
        apk_path = ensure_cached_apk(target)
    except Exception:
        # Fallback to local mounted signed APK if GitHub fetch fails
        local_rel = build_local_fallback_release()
        if not local_rel:
            return jsonify({"error": "APK 파일을 준비하지 못했습니다. 잠시 후 다시 시도해 주세요."}), 502
        target = local_rel
        apk_path = Path(local_rel["_local_path"])

    record_download(user["username"], target["tag"], target["version"])
    filename = re.sub(r"[^a-zA-Z0-9._-]", "_", target["file_name"])
    resp = make_response(
        send_file(
            apk_path,
            mimetype="application/vnd.android.package-archive",
            as_attachment=True,
            download_name=filename,
        )
    )
    resp.headers["Cache-Control"] = "no-store"
    resp.headers["X-Content-Type-Options"] = "nosniff"
    return resp


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=PORT)
