(() => {
  "use strict";

  const el = (id) => document.getElementById(id);

  let isAuthenticated = false;
  let latestRelease = null;
  let allReleases = [];
  let downloadCardVisible = true;

  function formatBytes(bytes) {
    if (!bytes || bytes <= 0) return "-";
    const mb = bytes / (1024 * 1024);
    return `${mb.toFixed(2)} MB`;
  }

  function formatDate(iso) {
    if (!iso) return "";
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return iso;
    const yyyy = d.getFullYear();
    const mm = String(d.getMonth() + 1).padStart(2, "0");
    const dd = String(d.getDate()).padStart(2, "0");
    return `${yyyy}.${mm}.${dd}`;
  }

  function updateMobileStickyBar() {
    const bar = el("mobile-sticky-cta");
    const title = el("sticky-title");
    const sub = el("sticky-sub");
    const btn = el("sticky-btn");
    if (!bar || !title || !sub || !btn) return;

    const ver = latestRelease && latestRelease.version && latestRelease.version !== "local"
      ? `v${latestRelease.version}`
      : "";
    const size = latestRelease && latestRelease.size_bytes > 0
      ? formatBytes(latestRelease.size_bytes)
      : "";

    title.textContent = ver ? `YhTube ${ver}` : "YhTube";

    if (isAuthenticated) {
      sub.textContent = size ? `서명 APK · ${size}` : "서명 Release APK 준비됨";
      btn.href = "/api/download/latest";
      btn.textContent = "⬇️ APK 받기";
    } else {
      sub.textContent = size ? `SSO 로그인 전용 · ${size}` : "SSO 로그인 후 다운로드";
      btn.href = "/api/auth/sso/login";
      btn.textContent = "🔐 로그인";
    }

    bar.classList.toggle("hidden", downloadCardVisible);
  }

  function initStickyObserver() {
    const card = el("download-card");
    if (!card || typeof IntersectionObserver === "undefined") return;
    const observer = new IntersectionObserver(
      (entries) => {
        const entry = entries[0];
        downloadCardVisible = Boolean(entry && entry.isIntersecting);
        updateMobileStickyBar();
      },
      { threshold: 0.15 }
    );
    observer.observe(card);
  }

  function renderReleaseList() {
    const container = el("release-list");
    if (!container) return;
    container.textContent = "";

    if (!allReleases.length) {
      const p = document.createElement("p");
      p.className = "muted";
      p.textContent = "등록된 릴리즈가 아직 없습니다.";
      container.appendChild(p);
      return;
    }

    allReleases.forEach((rel) => {
      const row = document.createElement("div");
      row.className = "rel-row";

      const main = document.createElement("div");
      main.className = "rel-main";

      const title = document.createElement("strong");
      const verLabel = rel.version === "local" ? "로컬 빌드" : `v${rel.version}`;
      const codePart = rel.version_code > 0 ? ` (code ${rel.version_code})` : "";
      title.textContent = `YhTube ${verLabel}${codePart}`;

      const meta = document.createElement("div");
      meta.className = "rel-meta";
      const parts = [];
      if (rel.extractor) parts.push(`NewPipeExtractor ${rel.extractor}`);
      if (rel.size_bytes > 0) parts.push(formatBytes(rel.size_bytes));
      if (rel.published_at) parts.push(formatDate(rel.published_at));
      meta.textContent = parts.join(" · ");

      main.appendChild(title);
      main.appendChild(meta);
      row.appendChild(main);

      if (isAuthenticated) {
        const a = document.createElement("a");
        a.className = "rel-dl";
        a.href = `/api/download/${encodeURIComponent(rel.tag)}`;
        a.textContent = "⬇️ APK 다운로드";
        row.appendChild(a);
      } else {
        const span = document.createElement("span");
        span.className = "rel-locked";
        span.textContent = "🔒 SSO 로그인 필요";
        row.appendChild(span);
      }

      container.appendChild(row);
    });
  }

  function applyLatestMetadata() {
    if (!latestRelease) return;
    const verText = latestRelease.version === "local"
      ? "로컬 서명 빌드"
      : `v${latestRelease.version}` + (latestRelease.version_code ? ` (code ${latestRelease.version_code})` : "");

    const vNode = el("meta-version");
    const eNode = el("meta-engine");
    const sNode = el("meta-size");
    const shaNode = el("meta-sha256");
    const dlTitle = el("dl-title");
    const dlBtn = el("btn-download-latest");

    if (vNode) vNode.textContent = verText;
    if (eNode) eNode.textContent = latestRelease.extractor ? `NewPipeExtractor ${latestRelease.extractor}` : "NewPipeExtractor";
    if (sNode) sNode.textContent = formatBytes(latestRelease.size_bytes);
    if (shaNode) shaNode.textContent = latestRelease.sha256 || "-";
    if (dlTitle) dlTitle.textContent = `YhTube ${verText}`;
    if (dlBtn) {
      dlBtn.textContent = latestRelease.version === "local"
        ? "⬇️ 서명 APK 다운로드"
        : `⬇️ YhTube v${latestRelease.version} APK 다운로드`;
    }
    updateMobileStickyBar();
  }

  async function loadAuthAndReleases() {
    try {
      const [meRes, relRes] = await Promise.all([
        fetch("/api/me", { credentials: "same-origin" }),
        fetch("/api/release", { credentials: "same-origin" }),
      ]);

      if (meRes.ok) {
        const me = await meRes.json();
        isAuthenticated = Boolean(me.authenticated && me.user);
        if (isAuthenticated) {
          el("auth-locked-box").classList.add("hidden");
          el("auth-ready-box").classList.remove("hidden");
          el("user-identity").textContent = `${me.user.email}`;
        } else {
          el("auth-locked-box").classList.remove("hidden");
          el("auth-ready-box").classList.add("hidden");
        }
      }

      if (relRes.ok) {
        const relData = await relRes.json();
        latestRelease = relData.latest || null;
        allReleases = Array.isArray(relData.releases) ? relData.releases : [];
        applyLatestMetadata();
        renderReleaseList();
      }
      updateMobileStickyBar();
    } catch (_err) {
      const container = el("release-list");
      if (container) {
        container.textContent = "서버 정보를 불러오지 못했습니다. 잠시 후 새로고침해 주세요.";
      }
    }
  }

  function bindEvents() {
    const logoutBtn = el("btn-logout");
    if (logoutBtn) {
      logoutBtn.addEventListener("click", async () => {
        try {
          await fetch("/api/auth/logout", {
            method: "POST",
            credentials: "same-origin",
            headers: { "X-Requested-With": "fetch" },
          });
        } finally {
          window.location.reload();
        }
      });
    }

    const copyBtn = el("btn-copy-sha");
    if (copyBtn) {
      copyBtn.addEventListener("click", async () => {
        const sha = latestRelease && latestRelease.sha256 ? latestRelease.sha256 : "";
        if (!sha) return;
        try {
          await navigator.clipboard.writeText(sha);
          el("copy-toast").textContent = "SHA-256 해시가 클립보드에 복사되었습니다.";
          setTimeout(() => {
            if (el("copy-toast")) el("copy-toast").textContent = "";
          }, 2500);
        } catch (_e) {
          el("copy-toast").textContent = "복사에 실패했습니다.";
        }
      });
    }
  }

  bindEvents();
  initStickyObserver();
  loadAuthAndReleases();
})();
