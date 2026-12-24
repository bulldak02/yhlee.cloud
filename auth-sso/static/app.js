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

  const SERVICE_PREVIEWS = {
    delivery: {
      img: "/previews/delivery.png",
      alt: "배달 수익 통합 대시보드 실제 화면 미리보기",
      title: "배달 수익 통합 대시보드 (delivery.yhlee.cloud)",
      desc: "배민·쿠팡이츠 수익 자동 수집, 일일 GPS 경로 지도·MP4 영상 생성, 후면 단속카메라 2초 팝업 알림과 세무·연료비 정산을 한 화면에서 관리합니다.",
      href: "https://delivery.yhlee.cloud",
    },
    webmail: {
      img: "/previews/webmail.png",
      alt: "yhlee.cloud 웹메일 받은편지함 및 스마트폰 실시간 푸시 알림 미리보기",
      title: "yhlee.cloud 웹메일 (mail.yhlee.cloud)",
      desc: "안읽은 메일 볼드 구분, 보낸 메일 수신 확인 메뉴, Rspamd 스팸 자동 필터와 안드로이드 전용 앱 실시간 푸시 알림을 제공합니다. (보안상 독립 로그인 유지)",
      href: "https://mail.yhlee.cloud",
    },
    omok: {
      img: "/previews/omok.png",
      alt: "한글 오목 15x15 대국판 및 실시간 접속자 채팅 미리보기",
      title: "한글 오목 (omok.yhlee.cloud)",
      desc: "초·중·고 3단계 네이티브 Rust AI(VCF 수읽기), 렌주 3·3/4·4/장목 금수 자동 판정, 1:1 실시간 WebSocket 멀티 대전 및 접속자 채팅을 지원합니다.",
      href: "https://omok.yhlee.cloud",
    },
    janggi: {
      img: "/previews/janggi.png",
      alt: "한글 장기 9x10 정통 장기판 및 4대 포진 미리보기",
      title: "한글 장기 (omok.yhlee.cloud/janggi)",
      desc: "대한장기 정통 규칙(궁성 대각선·포 다리·마/상 멱·덤 1.5점), 4대 포진 선택, 초/중/고 AI 및 실시간 1:1 멀티 대전을 즐길 수 있습니다.",
      href: "https://omok.yhlee.cloud/janggi",
    },
    chess: {
      img: "/previews/chess.png",
      alt: "정통 체스 8x8 토너먼트 보드 및 FIDE 규칙 미리보기",
      title: "정통 체스 (omok.yhlee.cloud/chess)",
      desc: "캐슬링·앙파상·프로모션 등 FIDE 정통 규칙을 완벽 구현한 3단계 Rust AI 및 실시간 1:1 멀티 대전 체스 보드입니다.",
      href: "https://omok.yhlee.cloud/chess",
    },
  };

  function selectPreview(key) {
    const item = SERVICE_PREVIEWS[key] || SERVICE_PREVIEWS.delivery;
    const img = el("sso-preview-img");
    const title = el("sso-preview-title");
    const desc = el("sso-preview-desc");
    const link = el("sso-preview-link");
    if (img) {
      img.src = item.img;
      img.alt = item.alt;
    }
    if (title) title.textContent = item.title;
    if (desc) desc.textContent = item.desc;
    if (link) link.href = item.href;
    document.querySelectorAll(".sso-tab").forEach((btn) => {
      const on = btn.dataset.service === key;
      btn.classList.toggle("active", on);
      btn.setAttribute("aria-selected", on ? "true" : "false");
    });
  }

  function initShowcaseTabs() {
    const tabs = document.querySelectorAll(".sso-tab");
    if (!tabs.length) return;
    tabs.forEach((btn) => {
      btn.addEventListener("click", () => selectPreview(btn.dataset.service || "delivery"));
    });
    const lower = `${clientLabel} ${nextParam}`.toLowerCase();
    if (lower.includes("janggi") || lower.includes("장기")) {
      selectPreview("janggi");
    } else if (lower.includes("chess") || lower.includes("체스")) {
      selectPreview("chess");
    } else if (lower.includes("omok") || lower.includes("오목")) {
      selectPreview("omok");
    } else if (lower.includes("mail") || lower.includes("메일")) {
      selectPreview("webmail");
    } else {
      selectPreview("delivery");
    }
  }

  function showPortal(user) {
    if (isSafeNext(nextParam)) {
      window.location.replace(nextParam);
      return;
    }
    const wrap = el("sso-wrap");
    if (wrap) wrap.classList.remove("is-login-view");
    const loginView = el("login-view");
    if (loginView) loginView.classList.add("hidden");
    el("login-card").classList.add("hidden");
    el("portal-card").classList.remove("hidden");
    el("welcome-title").textContent = `${user.username}님 환영합니다`;
    el("welcome-email").textContent = `${user.email} · ${user.role === "admin" ? "관리자" : "일반 계정"}`;
    const mon = el("svc-monitor");
    if (mon) mon.classList.toggle("hidden", user.role !== "admin");
  }

  function showLogin() {
    const wrap = el("sso-wrap");
    if (wrap) wrap.classList.add("is-login-view");
    el("portal-card").classList.add("hidden");
    const loginView = el("login-view");
    if (loginView) loginView.classList.remove("hidden");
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

  initShowcaseTabs();
  init();
})();
