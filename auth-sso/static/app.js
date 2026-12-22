(() => {
  "use strict";

  const el = (id) => document.getElementById(id);
  const params = new URLSearchParams(window.location.search);
  const nextParam = params.get("next") || "";
  const clientLabel = params.get("client") || "";

  function setStatus(text, kind = "") {
    const node = el("status-msg");
    node.textContent = text;
    node.className = kind ? `status-msg ${kind}` : "status-msg";
  }

  function isSafeNext(url) {
    return typeof url === "string" && (url === "/monitor" || url === "/monitor/" || url.startsWith("/sso/authorize?"));
  }

  function showPortal(user) {
    if (isSafeNext(nextParam)) {
      window.location.replace(nextParam);
      return;
    }
    el("login-card").classList.add("hidden");
    el("portal-card").classList.remove("hidden");
    el("welcome-title").textContent = `${user.username}님 환영합니다`;
    el("welcome-email").textContent = `${user.email} · ${user.role === "admin" ? "관리자" : "일반 계정"}`;
    const mon = el("svc-monitor");
    if (mon) mon.classList.toggle("hidden", user.role !== "admin");
  }

  function showLogin() {
    el("portal-card").classList.add("hidden");
    el("login-card").classList.remove("hidden");
    if (clientLabel && isSafeNext(nextParam)) {
      const b = el("client-banner");
      b.textContent = `연결 요청 서비스: ${clientLabel}`;
      b.classList.remove("hidden");
    }
  }

  async function apiJson(url, options = {}) {
    const headers = Object.assign(
      { "X-Requested-With": "fetch" },
      options.headers || {}
    );
    if (options.body && !headers["Content-Type"]) {
      headers["Content-Type"] = "application/json";
    }
    const res = await fetch(url, Object.assign({}, options, { headers }));
    let data = {};
    try {
      data = await res.json();
    } catch (_) {}
    return { res, data };
  }

  async function init() {
    const { res, data } = await apiJson("/api/me");
    if (res.ok && data.authenticated && data.user) {
      showPortal(data.user);
    } else {
      showLogin();
    }
  }

  el("login-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const btn = el("btn-submit");
    btn.disabled = true;
    setStatus("메일 계정 인증 중...");

    const { res, data } = await apiJson("/api/login", {
      method: "POST",
      body: JSON.stringify({
        username: el("username").value.trim(),
        password: el("password").value,
        next: isSafeNext(nextParam) ? nextParam : "/",
      }),
    });

    btn.disabled = false;
    if (!res.ok) {
      setStatus(data.error || "로그인에 실패했습니다.", "err");
      return;
    }

    el("password").value = "";
    setStatus("인증 성공! 이동 중...", "ok");
    if (data.next && isSafeNext(data.next)) {
      window.location.replace(data.next);
    } else if (data.user) {
      showPortal(data.user);
    }
  });

  el("btn-logout").addEventListener("click", async () => {
    await apiJson("/api/logout", { method: "POST" });
    showLogin();
    setStatus("로그아웃되었습니다.", "ok");
  });

  init();
})();
