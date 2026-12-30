(() => {
  "use strict";

  const el = (id) => document.getElementById(id);

  const state = {
    user: null,
    games: [],
    selectedGenre: "전체",
    favOnly: false,
    showHidden: false,
    pendingLaunch: null,
    activeBlobUrl: null,
    searchTimer: null,
    toastTimer: null,
  };

  function showToast(msg) {
    const node = el("toast");
    node.textContent = msg;
    node.classList.remove("hidden");
    if (state.toastTimer) clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => node.classList.add("hidden"), 2600);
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

  // ---- Auth ----

  function setAuthMsg(text, kind = "") {
    const node = el("auth-msg");
    node.textContent = text;
    node.className = kind ? `auth-msg ${kind}` : "auth-msg";
  }

  function switchAuthTab(mode) {
    const isLogin = mode === "login";
    el("tab-login").classList.toggle("active", isLogin);
    el("tab-register").classList.toggle("active", !isLogin);
    el("login-form").classList.toggle("hidden", !isLogin);
    el("register-form").classList.toggle("hidden", isLogin);
    setAuthMsg("");
  }

  function showAuthScreen(hasUsers = true) {
    state.user = null;
    el("app-shell").classList.add("hidden");
    el("auth-screen").classList.remove("hidden");
    el("bootstrap-notice").classList.toggle("hidden", hasUsers);
    switchAuthTab(hasUsers ? "login" : "register");

    const params = new URLSearchParams(window.location.search);
    const ssoErr = params.get("sso_error");
    if (ssoErr) {
      const msgMap = {
        expired: "통합 로그인 세션이 만료되었습니다. 상단 '통합 로그인 (SSO)' 버튼을 다시 눌러 주세요.",
        rejected: "관리자에 의해 사용이 중지된 계정입니다.",
        unapproved: "승인되지 않은 계정입니다. 관리자에게 문의해 주세요.",
      };
      setAuthMsg(
        msgMap[ssoErr] || "통합 로그인 처리 중 오류가 발생했습니다. 다시 시도해 주세요.",
        "err"
      );
      window.history.replaceState({}, "", "/");
    }
  }

  function updatePendingBadge(count) {
    const btn = el("btn-admin-users");
    if (!btn) return;
    if (count > 0) {
      btn.textContent = `👥 계정 관리 (대기 ${count})`;
      btn.classList.add("btn-pending-alert");
    } else {
      btn.textContent = "👥 계정 관리";
      btn.classList.remove("btn-pending-alert");
    }
  }

  async function enterApp(user, pendingUsers = 0) {
    state.user = user;
    el("auth-screen").classList.add("hidden");
    el("app-shell").classList.remove("hidden");
    el("user-pill").textContent =
      user.role === "admin" ? `👑 ${user.username}` : `👤 ${user.username}`;

    const isAdmin = user.role === "admin";
    el("btn-rescan").classList.toggle("hidden", !isAdmin);
    el("btn-toggle-hidden").classList.toggle("hidden", !isAdmin);
    el("btn-admin-users").classList.toggle("hidden", !isAdmin);
    if (isAdmin) updatePendingBadge(pendingUsers);

    await Promise.all([loadStats(), loadGames()]);
  }

  async function checkSession() {
    const { res, data } = await apiJson("/api/auth/me");
    if (res.ok && data.authenticated && data.user) {
      await enterApp(data.user, Number(data.pending_users || 0));
    } else {
      showAuthScreen(Boolean(data.has_users));
    }
  }

  // ---- Library & Rendering (Zero innerHTML — XSS-proof DOM API) ----

  async function loadStats() {
    const { res, data } = await apiJson("/api/games/stats");
    if (!res.ok) return;
    el("stat-visible").textContent = `게임 ${data.visible_games || 0}개`;
    el("stat-hidden").textContent = `자동 숨김 ${data.hidden_games || 0}개`;
    el("stat-bios").textContent = `BIOS ${data.bios_files || 0}개`;

    const bar = el("genre-bar");
    bar.replaceChildren();
    const allItems = [["전체", data.visible_games || 0], ...(data.genres || [])];
    for (const [genre, count] of allItems) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className =
        state.selectedGenre === genre ? "genre-pill active" : "genre-pill";
      btn.dataset.genre = genre;
      btn.textContent = `${genre} (${count})`;
      bar.appendChild(btn);
    }
  }

  async function loadGames() {
    const params = new URLSearchParams();
    const q = el("search-input").value.trim();
    const core = el("core-select").value;
    const sort = el("sort-select").value;
    if (q) params.set("q", q);
    if (state.selectedGenre && state.selectedGenre !== "전체") {
      params.set("genre", state.selectedGenre);
    }
    if (core && core !== "all") params.set("core", core);
    if (state.favOnly) params.set("fav", "true");
    if (state.showHidden) params.set("hidden", "true");
    if (sort === "recent") params.set("sort", "recent");

    const { res, data } = await apiJson(`/api/games?${params.toString()}`);
    if (res.status === 401) {
      showAuthScreen(true);
      return;
    }
    if (!res.ok) {
      showToast("게임 목록을 불러오지 못했습니다.");
      return;
    }
    state.games = data.games || [];
    renderGames();
  }

  function coreLabel(core) {
    const map = {
      fbneo: "FBNeo",
      mame2003_plus: "MAME2003+",
      dos: "PC DOS",
      snes: "SNES",
      nes: "NES",
      gba: "GBA",
      segaMD: "MD",
    };
    return map[core] || core;
  }

  function renderGames() {
    const grid = el("game-grid");
    const guide = el("empty-guide");
    grid.replaceChildren();

    if (state.games.length === 0) {
      const hasFilter =
        el("search-input").value.trim() ||
        state.selectedGenre !== "전체" ||
        el("core-select").value !== "all" ||
        state.favOnly;
      el("empty-title").textContent = hasFilter
        ? "검색 조건에 맞는 게임이 없습니다"
        : "등록된 오락실 게임이 아직 없습니다";
      guide.classList.remove("hidden");
      return;
    }

    guide.classList.add("hidden");
    const isAdmin = state.user && state.user.role === "admin";
    const frag = document.createDocumentFragment();

    for (const g of state.games) {
      const card = document.createElement("article");
      card.className = g.is_hidden ? "game-card is-hidden" : "game-card";

      const thumb = document.createElement("div");
      thumb.className = "game-thumb";

      if (g.has_snap) {
        const img = document.createElement("img");
        img.src = `/api/media/${g.id}/snap`;
        img.alt = g.title_ko;
        img.loading = "lazy";
        thumb.appendChild(img);
      } else {
        const fb = document.createElement("div");
        fb.className = "thumb-fallback";
        const ico = document.createElement("span");
        ico.textContent = "🕹️";
        const code = document.createElement("div");
        code.textContent = g.stem;
        fb.append(ico, code);
        thumb.appendChild(fb);
      }

      const coreBadge = document.createElement("span");
      coreBadge.className = "badge-core";
      coreBadge.textContent = coreLabel(g.core);
      thumb.appendChild(coreBadge);

      const favBtn = document.createElement("button");
      favBtn.type = "button";
      favBtn.className = g.is_favorite ? "btn-fav active" : "btn-fav";
      favBtn.textContent = g.is_favorite ? "★" : "☆";
      favBtn.title = "즐겨찾기";
      favBtn.dataset.action = "fav";
      favBtn.dataset.id = String(g.id);
      thumb.appendChild(favBtn);

      const info = document.createElement("div");
      info.className = "game-info";

      const title = document.createElement("div");
      title.className = "game-title";
      title.textContent = g.title_ko;

      const sub = document.createElement("div");
      sub.className = "game-sub";
      const metaParts = [g.stem];
      if (g.manufacturer) metaParts.push(g.manufacturer);
      if (g.year > 0) metaParts.push(String(g.year));
      sub.textContent = metaParts.join(" · ");

      const tags = document.createElement("div");
      tags.className = "game-tags";

      const genreTag = document.createElement("span");
      genreTag.className = "g-tag";
      genreTag.textContent = g.genre;
      tags.appendChild(genreTag);

      if (g.play_count > 0) {
        const playTag = document.createElement("span");
        playTag.className = "g-tag";
        playTag.textContent = `${g.play_count}회 플레이`;
        tags.appendChild(playTag);
      }
      if (g.is_hidden) {
        const hidTag = document.createElement("span");
        hidTag.className = "g-tag g-tag-hidden";
        hidTag.textContent = g.hidden_reason || "숨김";
        tags.appendChild(hidTag);
      }

      const actions = document.createElement("div");
      actions.className = "game-actions";

      const playBtn = document.createElement("button");
      playBtn.type = "button";
      playBtn.className = "btn btn-primary btn-sm btn-play";
      playBtn.textContent = "▶ 플레이";
      playBtn.dataset.action = "play";
      playBtn.dataset.id = String(g.id);
      actions.appendChild(playBtn);

      if (isAdmin) {
        const editBtn = document.createElement("button");
        editBtn.type = "button";
        editBtn.className = "btn btn-ghost btn-sm";
        editBtn.textContent = "✏️";
        editBtn.title = "게임 정보 편집 / 숨김 설정";
        editBtn.dataset.action = "edit";
        editBtn.dataset.id = String(g.id);
        actions.appendChild(editBtn);
      }

      info.append(title, sub, tags, actions);
      card.append(thumb, info);
      frag.appendChild(card);
    }
    grid.appendChild(frag);
  }

  // ---- Isolated EmulatorJS Player Modal ----

  function renderSpeedButton(ratio) {
    state.speedRatio = ratio;
    const btn = el("btn-fast-forward");
    if (!btn) return;
    btn.textContent = `⏩ ${ratio}x`;
    btn.classList.toggle("btn-accent", ratio > 1);
    btn.classList.toggle("btn-ghost", ratio === 1);
  }

  function renderDosPadButton(isDos, visible) {
    const btn = el("btn-dos-pad");
    if (!btn) return;
    btn.classList.toggle("hidden", !isDos);
    btn.classList.toggle("btn-accent", Boolean(isDos && visible));
    btn.classList.toggle("btn-ghost", !(isDos && visible));
  }

  function openPlayer(launchConfig) {
    state.pendingLaunch = launchConfig;
    renderSpeedButton(1);
    el("player-title").textContent = launchConfig.gameName;
    el("player-sub").textContent = coreLabel(launchConfig.core);
    const isDos = launchConfig.core === "dos";
    const isTouch =
      (window.matchMedia && window.matchMedia("(pointer: coarse)").matches) ||
      navigator.maxTouchPoints > 0;
    renderDosPadButton(isDos, isTouch);
    const keyHint = el("player-key-hint");
    if (keyHint) {
      keyHint.textContent = isDos
        ? "DOS 모드: PLAY.BAT · 이동: 방향키 · 결정: Enter/Space · 메뉴: ESC · 모바일은 하단 DOS 터치 키보드 패드 사용"
        : "코인: Shift / 5 / V · 시작: Enter / 1 · 이동: 방향키 · 버튼: Z·X·A·S · 전체화면: F9 · 배속: F8";
    }
    const footHint = el("player-footer-hint");
    if (footHint) {
      footHint.textContent = isDos
        ? "💻 PC DOS: 방향키·Enter/Space·ESC(메뉴) · 모바일은 하단 DOS 터치 키보드 패드(▲▼◀▶ · Enter · Space · ESC · 확장키)로 바로 조작 · 전체화면 F9 · 배속 F8(⏩)"
        : "🎮 조작: 화면 클릭 후 Shift / 5 / V(코인) · Enter / 1(시작) · 방향키(이동) · Z / X / A / S(버튼) · F9(전체화면) · F8(배속)";
    }
    el("player-modal").classList.remove("hidden");

    const frame = el("player-frame");
    frame.src = `/player?t=${Date.now()}`;
  }

  function closePlayer() {
    el("player-modal").classList.add("hidden");
    const frame = el("player-frame");
    frame.src = "about:blank";
    state.pendingLaunch = null;
    renderSpeedButton(1);
    if (state.activeBlobUrl) {
      URL.revokeObjectURL(state.activeBlobUrl);
      state.activeBlobUrl = null;
    }
  }

  window.addEventListener("message", (ev) => {
    if (ev.origin !== window.location.origin) return;
    const frame = el("player-frame");
    if (ev.data && ev.data.type === "ARCADE_PLAYER_READY" && state.pendingLaunch) {
      if (frame.contentWindow) {
        frame.contentWindow.postMessage(
          Object.assign({ type: "ARCADE_LAUNCH" }, state.pendingLaunch),
          window.location.origin
        );
      }
    } else if (ev.data && ev.data.type === "ARCADE_GAME_STARTED") {
      try {
        frame.focus();
        if (frame.contentWindow) frame.contentWindow.focus();
      } catch (_) {}
    } else if (ev.data && ev.data.type === "ARCADE_SPEED_STATE") {
      renderSpeedButton(Number(ev.data.ratio) || 1);
    } else if (ev.data && ev.data.type === "ARCADE_DOS_PAD_STATE") {
      renderDosPadButton(
        Boolean(state.pendingLaunch && state.pendingLaunch.core === "dos"),
        Boolean(ev.data.visible)
      );
    } else if (ev.data && ev.data.type === "ARCADE_TOGGLE_FULLSCREEN") {
      togglePlayerFullscreen();
    }
  });

  // If player modal is open and user presses a game key while focus is still on parent window, move focus to iframe
  window.addEventListener("keydown", (ev) => {
    const modal = el("player-modal");
    if (!modal || modal.classList.contains("hidden")) return;
    if ((ev.code === "F9" || (ev.altKey && ev.code === "Enter")) && !ev.repeat) {
      ev.preventDefault();
      togglePlayerFullscreen();
      return;
    }
    if (ev.key === "Escape") return;
    const frame = el("player-frame");
    if (frame && document.activeElement !== frame) {
      try {
        frame.focus();
        if (frame.contentWindow) frame.contentWindow.focus();
      } catch (_) {}
    }
  });

  // ---- Admin Modals ----

  function openEditModal(game) {
    el("edit-game-id").value = String(game.id);
    el("edit-title-ko").value = game.title_ko;
    el("edit-genre").value = game.genre;
    el("edit-core").value = game.core;
    el("edit-hidden").checked = Boolean(game.is_hidden);
    el("edit-modal").classList.remove("hidden");
  }

  async function loadAdminUsers() {
    const { res, data } = await apiJson("/api/admin/users");
    if (!res.ok) return;
    const users = data.users || [];
    const pendingCnt = users.filter((u) => u.status === "pending").length;
    updatePendingBadge(pendingCnt);
    const wrap = el("users-list");
    wrap.replaceChildren();

    for (const u of users) {
      const row = document.createElement("div");
      row.className = "user-row";

      const left = document.createElement("div");
      const name = document.createElement("strong");
      const profileSuffix = u.full_name ? ` · ${u.full_name}` : "";
      name.textContent = `${u.username}${profileSuffix} (${u.role === "admin" ? "관리자" : "일반"})`;
      const status = document.createElement("div");
      status.className = "game-sub";
      const stLabel =
        u.status === "approved"
          ? "승인됨"
          : u.status === "rejected"
          ? "거절/중지"
          : "승인 대기";
      const phonePart = u.phone ? ` · 📞 ${u.phone}` : "";
      status.textContent = `${stLabel}${phonePart} · ${u.created_at}`;
      left.append(name, status);

      const right = document.createElement("div");
      right.className = "user-row-actions";
      if (u.role !== "admin") {
        const approveBtn = document.createElement("button");
        approveBtn.type = "button";
        approveBtn.className = "btn btn-primary btn-sm";
        approveBtn.textContent = "승인";
        approveBtn.dataset.uid = String(u.id);
        approveBtn.dataset.status = "approved";

        const rejectBtn = document.createElement("button");
        rejectBtn.type = "button";
        rejectBtn.className = "btn btn-danger btn-sm";
        rejectBtn.textContent = "중지";
        rejectBtn.dataset.uid = String(u.id);
        rejectBtn.dataset.status = "rejected";
        right.append(approveBtn, rejectBtn);
      }

      row.append(left, right);
      wrap.appendChild(row);
    }
  }

  // ---- Event Wiring ----

  el("tab-login").addEventListener("click", () => switchAuthTab("login"));
  el("tab-register").addEventListener("click", () => switchAuthTab("register"));

  el("login-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    setAuthMsg("로그인 중...");
    const { res, data } = await apiJson("/api/auth/login", {
      method: "POST",
      body: JSON.stringify({
        username: el("login-username").value.trim(),
        password: el("login-password").value,
      }),
    });
    if (!res.ok) {
      setAuthMsg(data.error || "로그인에 실패했습니다.", "err");
      return;
    }
    el("login-password").value = "";
    await enterApp(data.user, Number(data.pending_users || 0));
  });

  function formatKrPhoneInput(raw) {
    const d = String(raw || "").replace(/\D/g, "").slice(0, 11);
    if (d.startsWith("02")) {
      if (d.length <= 2) return d;
      if (d.length <= 5) return `${d.slice(0, 2)}-${d.slice(2)}`;
      if (d.length <= 9) return `${d.slice(0, 2)}-${d.slice(2, 5)}-${d.slice(5)}`;
      return `${d.slice(0, 2)}-${d.slice(2, 6)}-${d.slice(6, 10)}`;
    }
    if (d.length <= 3) return d;
    if (d.length <= 6) return `${d.slice(0, 3)}-${d.slice(3)}`;
    if (d.length <= 10) return `${d.slice(0, 3)}-${d.slice(3, 6)}-${d.slice(6)}`;
    return `${d.slice(0, 3)}-${d.slice(3, 7)}-${d.slice(7, 11)}`;
  }

  el("reg-phone")?.addEventListener("input", (ev) => {
    const formatted = formatKrPhoneInput(ev.target.value);
    if (ev.target.value !== formatted) ev.target.value = formatted;
  });

  el("register-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const fullName = el("reg-fullname").value.trim();
    const phone = el("reg-phone").value.trim();
    const privacyAgreed = Boolean(el("reg-privacy-agree")?.checked);
    const pw = el("reg-password").value;
    const pw2 = el("reg-password2").value;
    if (fullName.length < 2 || fullName.length > 30) {
      setAuthMsg("이름은 2~30자 이내로 입력해 주세요.", "err");
      return;
    }
    if (!privacyAgreed) {
      setAuthMsg("개인정보 수집 및 이용에 동의해 주셔야 가입 신청이 가능합니다.", "err");
      return;
    }
    if (pw !== pw2) {
      setAuthMsg("비밀번호 확인이 일치하지 않습니다.", "err");
      return;
    }
    setAuthMsg("계정 생성 중...");
    const { res, data } = await apiJson("/api/auth/register", {
      method: "POST",
      body: JSON.stringify({
        username: el("reg-username").value.trim(),
        full_name: fullName,
        phone,
        password: pw,
        privacy_agreed: privacyAgreed,
      }),
    });
    if (!res.ok) {
      setAuthMsg(data.error || "가입 신청에 실패했습니다.", "err");
      return;
    }
    el("register-form").reset();
    if (data.auto_login && data.user) {
      showToast(data.message || "관리자 계정으로 로그인되었습니다.");
      await enterApp(data.user);
    } else {
      setAuthMsg(data.message || "가입 신청이 접수되었습니다.", "ok");
    }
  });

  el("btn-logout").addEventListener("click", async () => {
    await apiJson("/api/auth/logout", { method: "POST" });
    closePlayer();
    showAuthScreen(true);
  });

  el("search-input").addEventListener("input", () => {
    if (state.searchTimer) clearTimeout(state.searchTimer);
    state.searchTimer = setTimeout(loadGames, 180);
  });
  el("core-select").addEventListener("change", loadGames);
  el("sort-select").addEventListener("change", loadGames);

  el("btn-fav-only").addEventListener("click", () => {
    state.favOnly = !state.favOnly;
    const btn = el("btn-fav-only");
    btn.classList.toggle("active", state.favOnly);
    btn.setAttribute("aria-pressed", String(state.favOnly));
    loadGames();
  });

  el("genre-bar").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-genre]");
    if (!btn) return;
    state.selectedGenre = btn.dataset.genre;
    for (const b of el("genre-bar").querySelectorAll(".genre-pill")) {
      b.classList.toggle("active", b.dataset.genre === state.selectedGenre);
    }
    loadGames();
  });

  el("game-grid").addEventListener("click", async (ev) => {
    const btn = ev.target.closest("button[data-action]");
    if (!btn) return;
    const id = parseInt(btn.dataset.id, 10);
    const game = state.games.find((x) => x.id === id);
    if (!game) return;

    if (btn.dataset.action === "fav") {
      const { res, data } = await apiJson(`/api/games/${id}/favorite`, {
        method: "POST",
      });
      if (res.ok) {
        game.is_favorite = Boolean(data.is_favorite);
        renderGames();
        loadStats();
      }
    } else if (btn.dataset.action === "play") {
      apiJson(`/api/games/${id}/played`, { method: "POST" }).catch(() => {});
      const romFile = encodeURIComponent(
        game.rom_filename || `${game.stem}.zip`
      );
      const biosUrls = String(game.bios_name || "")
        .split(",")
        .map((s) => s.trim())
        .filter(Boolean)
        .map((b) => `/api/bios/${encodeURIComponent(b)}.zip`);
      openPlayer({
        romUrl: `/api/roms/${game.id}/${romFile}`,
        core: game.core,
        gameName: game.title_ko,
        biosUrl: biosUrls[0] || "",
        biosUrls,
      });
    } else if (btn.dataset.action === "edit") {
      openEditModal(game);
    }
  });

  // Player controls
  el("btn-dos-pad").addEventListener("click", () => {
    const frame = el("player-frame");
    if (frame && frame.contentWindow) {
      frame.contentWindow.postMessage(
        { type: "ARCADE_TOGGLE_DOS_PAD" },
        window.location.origin
      );
    }
  });
  el("btn-fast-forward").addEventListener("click", () => {
    const cur = state.speedRatio || 1;
    const next = cur === 1 ? 3 : cur === 3 ? 6 : 1;
    renderSpeedButton(next);
    const frame = el("player-frame");
    if (frame && frame.contentWindow) {
      frame.contentWindow.postMessage(
        { type: "ARCADE_SET_SPEED", ratio: next },
        window.location.origin
      );
      try {
        frame.focus();
        frame.contentWindow.focus();
      } catch (_) {}
    }
  });
  function togglePlayerFullscreen() {
    const wrap = el("player-frame-wrap");
    if (!wrap) return;
    if (document.fullscreenElement) {
      if (document.exitFullscreen) document.exitFullscreen().catch(() => {});
    } else if (wrap.requestFullscreen) {
      wrap.requestFullscreen().catch(() => {});
    }
  }

  document.addEventListener("fullscreenchange", () => {
    const isFs = Boolean(document.fullscreenElement);
    const btn = el("btn-fullscreen");
    if (btn) btn.textContent = isFs ? "⛶ 창모드 (F9)" : "⛶ 전체화면 (F9)";
    if (navigator.keyboard) {
      if (isFs && typeof navigator.keyboard.lock === "function") {
        // Reserve single-press ESC for the game (e.g. DOS RPG menus); hold ESC ~1.5s or press F9/Alt+Enter to exit fullscreen
        navigator.keyboard.lock(["Escape"]).catch(() => {});
      } else if (!isFs && typeof navigator.keyboard.unlock === "function") {
        try {
          navigator.keyboard.unlock();
        } catch (_) {}
      }
    }
    const frame = el("player-frame");
    if (frame) {
      try {
        frame.focus();
        if (frame.contentWindow) frame.contentWindow.focus();
      } catch (_) {}
    }
  });

  el("btn-close-player").addEventListener("click", closePlayer);
  el("btn-fullscreen").addEventListener("click", togglePlayerFullscreen);

  // Local ROM quick-play
  el("btn-local-rom").addEventListener("click", () => {
    el("local-file").value = "";
    el("local-modal").classList.remove("hidden");
  });
  el("btn-close-local").addEventListener("click", () =>
    el("local-modal").classList.add("hidden")
  );
  el("btn-launch-local").addEventListener("click", () => {
    const file = el("local-file").files && el("local-file").files[0];
    if (!file) {
      showToast("ROM 파일을 먼저 선택해 주세요.");
      return;
    }
    if (state.activeBlobUrl) URL.revokeObjectURL(state.activeBlobUrl);
    state.activeBlobUrl = URL.createObjectURL(file);
    const core = el("local-core").value;
    el("local-modal").classList.add("hidden");
    openPlayer({
      romUrl: state.activeBlobUrl,
      core,
      gameName: file.name,
      biosUrl: "",
    });
  });

  // Admin actions
  el("btn-rescan").addEventListener("click", async () => {
    showToast("ROM 폴더를 스캔하는 중...");
    const { res, data } = await apiJson("/api/admin/scan", { method: "POST" });
    if (res.ok) {
      showToast(
        `스캔 완료: 게임 ${data.visible}개 · 자동 숨김 ${data.hidden}개 · BIOS ${data.bios}개`
      );
      await Promise.all([loadStats(), loadGames()]);
    } else {
      showToast(data.error || "재스캔에 실패했습니다.");
    }
  });

  el("btn-toggle-hidden").addEventListener("click", () => {
    state.showHidden = !state.showHidden;
    const btn = el("btn-toggle-hidden");
    btn.classList.toggle("active", state.showHidden);
    btn.textContent = state.showHidden ? "👁 숨긴 롬 포함 중" : "👁 숨긴 롬 보기";
    loadGames();
  });

  el("btn-close-edit").addEventListener("click", () =>
    el("edit-modal").classList.add("hidden")
  );
  el("edit-game-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const id = parseInt(el("edit-game-id").value, 10);
    const { res, data } = await apiJson(`/api/admin/games/${id}`, {
      method: "PUT",
      body: JSON.stringify({
        title_ko: el("edit-title-ko").value.trim(),
        genre: el("edit-genre").value.trim(),
        core: el("edit-core").value,
        is_hidden: el("edit-hidden").checked,
      }),
    });
    if (res.ok) {
      el("edit-modal").classList.add("hidden");
      showToast("게임 정보가 저장되었습니다.");
      await Promise.all([loadStats(), loadGames()]);
    } else {
      showToast(data.error || "저장에 실패했습니다.");
    }
  });

  el("btn-admin-users").addEventListener("click", async () => {
    await loadAdminUsers();
    el("users-modal").classList.remove("hidden");
  });
  el("btn-close-users").addEventListener("click", () =>
    el("users-modal").classList.add("hidden")
  );
  el("users-list").addEventListener("click", async (ev) => {
    const btn = ev.target.closest("button[data-uid]");
    if (!btn) return;
    const uid = parseInt(btn.dataset.uid, 10);
    const status = btn.dataset.status;
    const { res, data } = await apiJson(`/api/admin/users/${uid}/status`, {
      method: "PUT",
      body: JSON.stringify({ status }),
    });
    if (res.ok) {
      showToast("계정 상태가 변경되었습니다.");
      await loadAdminUsers();
    } else {
      showToast(data.error || "변경에 실패했습니다.");
    }
  });

  checkSession();
})();
