(() => {
  "use strict";

  const BOARD_SIZE = 15;
  const EMPTY = 0;
  const BLACK = 1;
  const WHITE = 2;
  const COLS = "ABCDEFGHIJKLMNO";

  const el = (id) => document.getElementById(id);

  const state = {
    user: null,
    tab: "ai", // "ai" | "mp" | "rank"
    showNumbers: false,
    soundOn: true,
    hover: null,
    hint: null,
    aiGame: null,
    aiBusy: false,
    mpRoom: null,
    mpRole: null, // "black" | "white" | "spectator"
    ws: null,
    wsPingTimer: null,
    timerInterval: null,
    turnRemaining: null,
    toastTimer: null,
    emoteTimer: null,
    audioCtx: null,
    lobbyWs: null,
    lobbyPingTimer: null,
    lobbyReconnectTimer: null,
    lobbyReconnectDelay: 2000,
    lobbyConnected: false,
    onlineUsers: [],
    globalMessages: [],
    roomMessages: [],
    chatChannel: "global", // "global" | "room"
    unreadGlobal: 0,
    unreadRoom: 0,
  };

  const canvas = el("goban");
  const ctx = canvas.getContext("2d");

  // ---- Audio (Synthesized Wood Stone Clack & Chime, Zero External Files) ----

  function ensureAudio() {
    if (!state.soundOn) return null;
    if (!state.audioCtx) {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (AC) state.audioCtx = new AC();
    }
    if (state.audioCtx && state.audioCtx.state === "suspended") {
      state.audioCtx.resume().catch(() => {});
    }
    return state.audioCtx;
  }

  function playStoneSound() {
    const ac = ensureAudio();
    if (!ac) return;
    const now = ac.currentTime;
    const osc = ac.createOscillator();
    const gain = ac.createGain();
    osc.type = "triangle";
    osc.frequency.setValueAtTime(620, now);
    osc.frequency.exponentialRampToValueAtTime(160, now + 0.045);
    gain.gain.setValueAtTime(0.24, now);
    gain.gain.exponentialRampToValueAtTime(0.001, now + 0.055);
    osc.connect(gain);
    gain.connect(ac.destination);
    osc.start(now);
    osc.stop(now + 0.06);
  }

  function playWinSound(isVictory) {
    const ac = ensureAudio();
    if (!ac) return;
    const notes = isVictory ? [523.25, 659.25, 783.99, 1046.5] : [392, 349.23, 311.13];
    notes.forEach((freq, i) => {
      const now = ac.currentTime + i * 0.09;
      const osc = ac.createOscillator();
      const gain = ac.createGain();
      osc.type = "sine";
      osc.frequency.setValueAtTime(freq, now);
      gain.gain.setValueAtTime(0.14, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + 0.22);
      osc.connect(gain);
      gain.connect(ac.destination);
      osc.start(now);
      osc.stop(now + 0.24);
    });
  }

  // ---- Toast & Emote ----

  function showToast(msg) {
    const node = el("toast");
    node.textContent = msg;
    node.classList.remove("hidden");
    if (state.toastTimer) clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => node.classList.add("hidden"), 2600);
  }

  function showEmoteBubble(from, text) {
    const node = el("emote-bubble");
    node.textContent = `${from}: ${text}`;
    node.classList.remove("hidden");
    if (state.emoteTimer) clearTimeout(state.emoteTimer);
    state.emoteTimer = setTimeout(() => node.classList.add("hidden"), 3000);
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

  // ---- Active Board Accessor ----

  function activeGame() {
    return state.tab === "mp" ? state.mpRoom : state.aiGame;
  }

  function canPlayerMoveNow() {
    if (state.tab === "ai") {
      return (
        state.aiGame &&
        state.aiGame.status === "playing" &&
        !state.aiBusy &&
        state.aiGame.turn === state.aiGame.player_stone
      );
    }
    if (state.tab === "mp") {
      if (!state.mpRoom || state.mpRoom.status !== "playing") return false;
      const myStone =
        state.mpRole === "black" ? BLACK : state.mpRole === "white" ? WHITE : 0;
      return myStone !== 0 && state.mpRoom.turn === myStone;
    }
    return false;
  }

  function currentMyStone() {
    if (state.tab === "ai" && state.aiGame) return state.aiGame.player_stone;
    if (state.tab === "mp") {
      return state.mpRole === "black" ? BLACK : state.mpRole === "white" ? WHITE : 0;
    }
    return BLACK;
  }

  // ---- High-DPI Canvas Rendering ----

  function boardMetrics() {
    const cssSize = canvas.clientWidth || 600;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const px = Math.round(cssSize * dpr);
    if (canvas.width !== px || canvas.height !== px) {
      canvas.width = px;
      canvas.height = px;
    }
    const pad = px * 0.068;
    const step = (px - pad * 2) / (BOARD_SIZE - 1);
    return { px, pad, step, dpr };
  }

  function drawStone(cx, cy, r, stone, alpha = 1) {
    ctx.save();
    ctx.globalAlpha = alpha;
    ctx.beginPath();
    ctx.arc(cx, cy, r, 0, Math.PI * 2);
    ctx.shadowColor = "rgba(0,0,0,0.42)";
    ctx.shadowBlur = r * 0.35;
    ctx.shadowOffsetX = r * 0.1;
    ctx.shadowOffsetY = r * 0.16;

    const grad = ctx.createRadialGradient(
      cx - r * 0.32,
      cy - r * 0.32,
      r * 0.08,
      cx,
      cy,
      r
    );
    if (stone === BLACK) {
      grad.addColorStop(0, "#52525b");
      grad.addColorStop(0.45, "#18181b");
      grad.addColorStop(1, "#050507");
    } else {
      grad.addColorStop(0, "#ffffff");
      grad.addColorStop(0.7, "#e2e8f0");
      grad.addColorStop(1, "#94a3b8");
    }
    ctx.fillStyle = grad;
    ctx.fill();
    ctx.restore();
  }

  function renderBoard() {
    const { px, pad, step } = boardMetrics();

    // Warm kaya wood background
    const bg = ctx.createLinearGradient(0, 0, px, px);
    bg.addColorStop(0, "#e2b872");
    bg.addColorStop(0.5, "#d4a154");
    bg.addColorStop(1, "#c0893f");
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, px, px);

    // Subtle wood grain lines
    ctx.strokeStyle = "rgba(120, 68, 16, 0.08)";
    ctx.lineWidth = Math.max(1, px * 0.002);
    for (let i = 0; i < 28; i++) {
      const y = (px / 28) * i;
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(px, y + Math.sin(i) * 4);
      ctx.stroke();
    }

    // Grid lines
    ctx.strokeStyle = "#4b2e10";
    ctx.lineWidth = Math.max(1, px * 0.0022);
    for (let i = 0; i < BOARD_SIZE; i++) {
      const p = pad + i * step;
      ctx.beginPath();
      ctx.moveTo(pad, p);
      ctx.lineTo(px - pad, p);
      ctx.stroke();

      ctx.beginPath();
      ctx.moveTo(p, pad);
      ctx.lineTo(p, px - pad);
      ctx.stroke();
    }

    // Coordinates (A-O, 1-15)
    ctx.fillStyle = "rgba(66, 38, 12, 0.78)";
    ctx.font = `700 ${Math.round(step * 0.3)}px system-ui, sans-serif`;
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    for (let i = 0; i < BOARD_SIZE; i++) {
      const p = pad + i * step;
      ctx.fillText(COLS[i], p, pad * 0.42);
      ctx.fillText(String(i + 1), pad * 0.42, p);
    }

    // 5 Star points (화점)
    const stars = [
      [3, 3],
      [11, 3],
      [7, 7],
      [3, 11],
      [11, 11],
    ];
    ctx.fillStyle = "#3b230b";
    for (const [sx, sy] of stars) {
      ctx.beginPath();
      ctx.arc(pad + sx * step, pad + sy * step, step * 0.11, 0, Math.PI * 2);
      ctx.fill();
    }

    const game = activeGame();
    if (!game) return;

    const stoneR = step * 0.44;
    const forbiddenSet = new Set(
      (game.forbidden || []).map(([fx, fy]) => `${fx},${fy}`)
    );

    // Renju forbidden markers (red X)
    if (game.forbidden && game.forbidden.length > 0) {
      ctx.strokeStyle = "#dc2626";
      ctx.lineWidth = Math.max(2, step * 0.08);
      const d = step * 0.18;
      for (const [fx, fy] of game.forbidden) {
        const cx = pad + fx * step;
        const cy = pad + fy * step;
        ctx.beginPath();
        ctx.moveTo(cx - d, cy - d);
        ctx.lineTo(cx + d, cy + d);
        ctx.moveTo(cx + d, cy - d);
        ctx.lineTo(cx - d, cy + d);
        ctx.stroke();
      }
    }

    // Placed stones
    const grid = game.grid || [];
    for (let y = 0; y < BOARD_SIZE; y++) {
      for (let x = 0; x < BOARD_SIZE; x++) {
        const s = grid[y] ? grid[y][x] : EMPTY;
        if (s === BLACK || s === WHITE) {
          drawStone(pad + x * step, pad + y * step, stoneR, s, 1);
        }
      }
    }

    // Move numbers or last-move indicator
    const moves = game.moves || [];
    if (state.showNumbers && moves.length > 0) {
      ctx.font = `700 ${Math.round(step * 0.34)}px system-ui, sans-serif`;
      ctx.textAlign = "center";
      ctx.textBaseline = "middle";
      for (let i = 0; i < moves.length; i++) {
        const m = moves[i];
        const isLast = i === moves.length - 1;
        ctx.fillStyle = isLast
          ? "#ef4444"
          : m.stone === BLACK
          ? "#f8fafc"
          : "#0f172a";
        ctx.fillText(String(m.seq), pad + m.x * step, pad + m.y * step);
      }
    } else if (moves.length > 0) {
      const last = moves[moves.length - 1];
      const cx = pad + last.x * step;
      const cy = pad + last.y * step;
      ctx.strokeStyle = "#ef4444";
      ctx.lineWidth = Math.max(2, step * 0.08);
      ctx.beginPath();
      ctx.arc(cx, cy, stoneR * 0.36, 0, Math.PI * 2);
      ctx.stroke();
    }

    // Winning 5-stone highlight
    if (game.win_line && game.win_line.length >= 5) {
      ctx.strokeStyle = "#10b981";
      ctx.lineWidth = Math.max(3, step * 0.11);
      for (const [wx, wy] of game.win_line) {
        ctx.beginPath();
        ctx.arc(pad + wx * step, pad + wy * step, stoneR * 0.92, 0, Math.PI * 2);
        ctx.stroke();
      }
    }

    // Hint marker
    if (state.hint && state.tab === "ai") {
      const [hx, hy] = state.hint;
      const cx = pad + hx * step;
      const cy = pad + hy * step;
      ctx.strokeStyle = "#0ea5e9";
      ctx.lineWidth = Math.max(2.5, step * 0.09);
      ctx.beginPath();
      ctx.arc(cx, cy, stoneR * 0.65, 0, Math.PI * 2);
      ctx.stroke();
    }

    // Hover preview stone
    if (state.hover && canPlayerMoveNow()) {
      const [hx, hy] = state.hover;
      if (
        grid[hy] &&
        grid[hy][hx] === EMPTY &&
        !forbiddenSet.has(`${hx},${hy}`)
      ) {
        drawStone(
          pad + hx * step,
          pad + hy * step,
          stoneR,
          currentMyStone(),
          0.42
        );
      }
    }
  }

  function eventToBoardCoord(ev) {
    const rect = canvas.getBoundingClientRect();
    const rx = (ev.clientX - rect.left) / rect.width;
    const ry = (ev.clientY - rect.top) / rect.height;
    const padRatio = 0.068;
    const stepRatio = (1 - padRatio * 2) / (BOARD_SIZE - 1);
    const gx = Math.round((rx - padRatio) / stepRatio);
    const gy = Math.round((ry - padRatio) / stepRatio);
    if (gx < 0 || gx >= BOARD_SIZE || gy < 0 || gy >= BOARD_SIZE) return null;
    return [gx, gy];
  }

  // ---- UI Sync ----

  function updateStatusBar() {
    const ind = el("turn-indicator");
    const timerEl = el("timer-pill");
    const cntEl = el("move-counter");
    const game = activeGame();

    if (!game) {
      ind.textContent =
        state.tab === "ai"
          ? "난이도를 선택하고 새 AI 대국을 시작하세요"
          : "방을 만들거나 공개 대기방에 입장하세요";
      timerEl.classList.add("hidden");
      cntEl.textContent = "0수";
      return;
    }

    cntEl.textContent = `${(game.moves || []).length}수`;

    if (state.tab === "ai") {
      timerEl.classList.add("hidden");
      if (game.status === "finished") {
        ind.textContent = `🏁 ${game.win_reason}`;
      } else if (state.aiBusy) {
        ind.textContent = "🤖 AI가 수읽기 중...";
      } else {
        const sLabel = game.turn === BLACK ? "⚫ 흑 차례" : "⚪ 백 차례";
        ind.textContent = `${sLabel} (내 차례)`;
      }
      el("btn-ai-undo").disabled = !game.can_undo || state.aiBusy;
      el("btn-ai-hint").disabled = game.status !== "playing" || state.aiBusy;
    } else if (state.tab === "mp") {
      if (game.status === "waiting") {
        ind.textContent = "⏳ 상대방 입장을 기다리는 중...";
        timerEl.classList.add("hidden");
      } else if (game.status === "finished") {
        const wLabel =
          game.winner === BLACK
            ? "⚫ 흑 승리!"
            : game.winner === WHITE
            ? "⚪ 백 승리!"
            : "무승부";
        ind.textContent = `🏁 ${wLabel} — ${game.win_reason}`;
        timerEl.classList.add("hidden");
      } else {
        const isMyTurn = canPlayerMoveNow();
        const turnName = game.turn === BLACK ? "⚫ 흑" : "⚪ 백";
        ind.textContent = isMyTurn
          ? `${turnName} 차례 (내 차례!)`
          : `${turnName} 차례 (상대방 생각 중...)`;

        if (game.turn_secs > 0 && state.turnRemaining !== null) {
          timerEl.textContent = `⏱ ${state.turnRemaining}초`;
          timerEl.classList.toggle("urgent", state.turnRemaining <= 10);
          timerEl.classList.remove("hidden");
        } else {
          timerEl.classList.add("hidden");
        }
      }
    }
  }

  function updateMyStatsBox() {
    if (!state.user) return;
    const u = state.user;
    el("btn-profile").textContent = `👤 ${u.nickname}`;
    const box = el("my-ai-stats");
    box.replaceChildren();
    const l1 = document.createElement("div");
    l1.textContent = `계정: ${u.email}`;
    const l2 = document.createElement("div");
    l2.textContent = `AI 승리: 초급 ${u.ai_beg_wins} · 중급 ${u.ai_mid_wins} · 고급 ${u.ai_adv_wins}`;
    const l3 = document.createElement("div");
    l3.textContent = `멀티 전적: ${u.mp_wins}승 ${u.mp_losses}패 (연승 ${u.mp_streak})`;
    box.append(l1, l2, l3);
  }

  function switchTab(tab) {
    state.tab = tab;
    state.hint = null;
    for (const b of document.querySelectorAll(".tab-btn")) {
      b.classList.toggle("active", b.dataset.tab === tab);
    }
    const isRank = tab === "rank";
    el("play-layout").classList.toggle("hidden", isRank);
    el("rank-section").classList.toggle("hidden", !isRank);

    el("panel-ai").classList.toggle("hidden", tab !== "ai");
    el("panel-mp-lobby").classList.toggle(
      "hidden",
      tab !== "mp" || Boolean(state.mpRoom)
    );
    el("panel-mp-room").classList.toggle(
      "hidden",
      tab !== "mp" || !state.mpRoom
    );

    if (tab === "mp" && !state.mpRoom) {
      loadPublicRooms();
    } else if (tab === "rank") {
      loadLeaderboard();
    }
    if (!isRank) {
      if (state.chatChannel === "global") {
        state.unreadGlobal = 0;
      } else if (state.chatChannel === "room") {
        state.unreadRoom = 0;
      }
      syncChatTabs();
    }
    if (!state.mpRoom) {
      sendLobbyActivity(tab === "ai" ? "ai" : "lobby");
    }
    updateStatusBar();
    renderBoard();
  }

  // ---- AI Game Flow ----

  async function startAiGame() {
    state.hint = null;
    state.aiBusy = true;
    updateStatusBar();
    const { res, data } = await apiJson("/api/ai/start", {
      method: "POST",
      body: JSON.stringify({
        difficulty: el("ai-diff").value,
        rule: el("ai-rule").value,
        player_stone: parseInt(el("ai-color").value, 10),
      }),
    });
    state.aiBusy = false;
    if (!res.ok) {
      showToast(data.error || "AI 대국 시작에 실패했습니다.");
      return;
    }
    state.aiGame = data.game;
    playStoneSound();
    updateStatusBar();
    renderBoard();
  }

  async function sendAiMove(x, y) {
    if (!state.aiGame || state.aiBusy) return;
    state.hint = null;
    state.aiBusy = true;
    // Optimistically show player stone right away for crisp responsiveness
    const prevGrid = state.aiGame.grid.map((r) => r.slice());
    state.aiGame.grid[y][x] = state.aiGame.player_stone;
    playStoneSound();
    updateStatusBar();
    renderBoard();

    const { res, data } = await apiJson("/api/ai/move", {
      method: "POST",
      body: JSON.stringify({ game_id: state.aiGame.game_id, x, y }),
    });
    state.aiBusy = false;

    if (!res.ok) {
      state.aiGame.grid = prevGrid;
      showToast(data.error || "착수할 수 없습니다.");
      updateStatusBar();
      renderBoard();
      return;
    }

    const wasPlaying = state.aiGame.status === "playing";
    state.aiGame = data.game;
    playStoneSound();
    if (wasPlaying && state.aiGame.status === "finished") {
      const won = state.aiGame.winner === state.aiGame.player_stone;
      playWinSound(won);
      showToast(state.aiGame.win_reason);
      refreshMe();
    }
    updateStatusBar();
    renderBoard();
  }

  async function undoAiMove() {
    if (!state.aiGame || state.aiBusy) return;
    const { res, data } = await apiJson("/api/ai/undo", {
      method: "POST",
      body: JSON.stringify({ game_id: state.aiGame.game_id }),
    });
    if (res.ok && data.game) {
      state.hint = null;
      state.aiGame = data.game;
      updateStatusBar();
      renderBoard();
    } else {
      showToast(data.error || "무르기에 실패했습니다.");
    }
  }

  async function requestAiHint() {
    if (!state.aiGame || state.aiBusy) return;
    el("btn-ai-hint").disabled = true;
    const { res, data } = await apiJson("/api/ai/hint", {
      method: "POST",
      body: JSON.stringify({ game_id: state.aiGame.game_id }),
    });
    el("btn-ai-hint").disabled = false;
    if (res.ok && Array.isArray(data.hint)) {
      state.hint = data.hint;
      showToast(`💡 추천 위치: ${COLS[data.hint[0]]}${data.hint[1] + 1}`);
      renderBoard();
    }
  }

  // ---- Multiplayer Lobby & WebSocket ----

  async function loadPublicRooms() {
    const { res, data } = await apiJson("/api/rooms");
    if (!res.ok) return;
    const wrap = el("room-list");
    wrap.replaceChildren();
    const rooms = data.rooms || [];
    if (rooms.length === 0) {
      const empty = document.createElement("div");
      empty.className = "room-item-sub";
      empty.textContent = "현재 열려 있는 공개방이 없습니다. 위에서 방을 만들어 보세요!";
      wrap.appendChild(empty);
      return;
    }
    for (const r of rooms) {
      const item = document.createElement("div");
      item.className = "room-item";
      const info = document.createElement("div");
      const title = document.createElement("div");
      title.className = "room-item-title";
      title.textContent = r.title;
      const sub = document.createElement("div");
      sub.className = "room-item-sub";
      const ruleTxt = r.rule === "renju" ? "렌주" : "자유";
      const tTxt = r.turn_secs > 0 ? `${r.turn_secs}초` : "무제한";
      const stTxt =
        r.status === "waiting"
          ? "대기 중"
          : r.status === "playing"
          ? "대국 중"
          : "종료";
      sub.textContent = `${r.code} · ${ruleTxt} · ${tTxt} · ${stTxt}`;
      info.append(title, sub);

      const btn = document.createElement("button");
      btn.type = "button";
      btn.className =
        r.status === "waiting" ? "btn btn-primary btn-xs" : "btn btn-ghost btn-xs";
      btn.textContent = r.status === "waiting" ? "입장" : "관전";
      btn.dataset.joinCode = r.code;
      item.append(info, btn);
      wrap.appendChild(item);
    }
  }

  async function createMpRoom() {
    const { res, data } = await apiJson("/api/rooms", {
      method: "POST",
      body: JSON.stringify({
        title: el("mp-title").value.trim() || undefined,
        is_public: el("mp-public").checked,
        rule: el("mp-rule").value,
        turn_secs: parseInt(el("mp-timer").value, 10),
      }),
    });
    if (!res.ok) {
      showToast(data.error || "방 생성에 실패했습니다.");
      return;
    }
    connectRoomWs(data.room.code);
  }

  function closeMpWs() {
    if (state.wsPingTimer) {
      clearInterval(state.wsPingTimer);
      state.wsPingTimer = null;
    }
    if (state.timerInterval) {
      clearInterval(state.timerInterval);
      state.timerInterval = null;
    }
    if (state.ws) {
      try {
        state.ws.close();
      } catch (_) {}
      state.ws = null;
    }
    state.mpRoom = null;
    state.mpRole = null;
    state.turnRemaining = null;
    state.roomMessages = [];
    state.unreadRoom = 0;
    state.chatChannel = "global";
    syncChatTabs();
    renderChatMessages(true);
    renderOnlineUsers();
  }

  function syncMpRoomPanel() {
    const r = state.mpRoom;
    if (!r) return;
    el("room-title-label").textContent = r.title;
    const ruleTxt = r.rule === "renju" ? "렌주룰(금수)" : "자유룰";
    const tTxt = r.turn_secs > 0 ? `턴당 ${r.turn_secs}초` : "시간 무제한";
    el("room-meta-sub").textContent = `${ruleTxt} · ${tTxt}`;
    el("room-code-badge").textContent = r.code;

    el("seat-black-name").textContent = r.black
      ? `${r.black.nickname}${r.black.connected ? "" : " (오프라인)"}`
      : "빈 자리";
    el("seat-white-name").textContent = r.white
      ? `${r.white.nickname}${r.white.connected ? "" : " (오프라인)"}`
      : "상대 입장 대기 중...";

    el("seat-black").classList.toggle(
      "active-turn",
      r.status === "playing" && r.turn === BLACK
    );
    el("seat-white").classList.toggle(
      "active-turn",
      r.status === "playing" && r.turn === WHITE
    );

    const roleLabel =
      state.mpRole === "black"
        ? "내 역할: ⚫ 흑 (선공)"
        : state.mpRole === "white"
        ? "내 역할: ⚪ 백 (후공)"
        : "내 역할: 👁 관전자";
    el("room-extra-info").textContent = `${roleLabel} · 관전자 ${r.spectators}명`;

    const isPlayer = state.mpRole === "black" || state.mpRole === "white";
    el("btn-mp-resign").classList.toggle(
      "hidden",
      !isPlayer || r.status !== "playing"
    );
    const rematchBtn = el("btn-mp-rematch");
    rematchBtn.classList.toggle("hidden", !isPlayer || r.status !== "finished");
    if (isPlayer && r.status === "finished" && state.user) {
      const voted = (r.rematch_votes || []).includes(state.user.username);
      rematchBtn.textContent = voted
        ? `⏳ 상대 수락 대기 (${r.rematch_votes.length}/2)`
        : `🔄 재대국 신청 (${(r.rematch_votes || []).length}/2)`;
      rematchBtn.disabled = voted;
    }
  }

  function connectRoomWs(rawCode) {
    const code = String(rawCode || "")
      .trim()
      .toUpperCase();
    if (!/^[A-Z0-9]{6}$/.test(code)) {
      showToast("6자리 영문/숫자 방 코드를 입력해 주세요.");
      return;
    }
    closeMpWs();
    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const ws = new WebSocket(`${proto}//${window.location.host}/ws/room/${code}`);
    state.ws = ws;

    ws.addEventListener("open", () => {
      state.wsPingTimer = setInterval(() => {
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: "ping" }));
        }
      }, 25000);
      state.timerInterval = setInterval(() => {
        if (
          state.mpRoom &&
          state.mpRoom.status === "playing" &&
          state.turnRemaining !== null &&
          state.turnRemaining > 0
        ) {
          state.turnRemaining -= 1;
          updateStatusBar();
        }
      }, 1000);
    });

    ws.addEventListener("message", (ev) => {
      let msg;
      try {
        msg = JSON.parse(ev.data);
      } catch (_) {
        return;
      }
      if (msg.type === "joined") {
        state.mpRole = msg.role;
        state.mpRoom = msg.room;
        state.roomMessages = Array.isArray(msg.chat_history)
          ? msg.chat_history.slice(-100)
          : [];
        state.unreadRoom = 0;
        state.turnRemaining =
          msg.room.turn_remaining_secs !== undefined
            ? msg.room.turn_remaining_secs
            : null;
        switchTab("mp");
        syncMpRoomPanel();
        syncChatTabs();
        renderChatMessages(true);
        renderOnlineUsers();
        updateStatusBar();
        renderBoard();
        history.replaceState(null, "", `/?room=${msg.room.code}`);
      } else if (msg.type === "state") {
        const prevMoves = state.mpRoom ? (state.mpRoom.moves || []).length : 0;
        const prevStatus = state.mpRoom ? state.mpRoom.status : "";
        state.mpRoom = msg.room;
        // Re-detect role in case rematch swapped Black/White
        if (state.user) {
          if (msg.room.black && msg.room.black.username === state.user.username) {
            state.mpRole = "black";
          } else if (
            msg.room.white &&
            msg.room.white.username === state.user.username
          ) {
            state.mpRole = "white";
          } else {
            state.mpRole = "spectator";
          }
        }
        state.turnRemaining =
          msg.room.turn_remaining_secs !== undefined
            ? msg.room.turn_remaining_secs
            : null;
        if ((msg.room.moves || []).length > prevMoves) {
          playStoneSound();
        }
        if (prevStatus === "playing" && msg.room.status === "finished") {
          const myStone = currentMyStone();
          playWinSound(myStone !== 0 && msg.room.winner === myStone);
          showToast(msg.room.win_reason);
          refreshMe();
        }
        syncMpRoomPanel();
        updateStatusBar();
        renderBoard();
      } else if (msg.type === "emote") {
        showEmoteBubble(msg.from, msg.text);
      } else if (msg.type === "chat" && msg.message) {
        appendRoomChatMessage(msg.message);
      } else if (msg.type === "error") {
        showToast(msg.error || "오류가 발생했습니다.");
      }
    });

    ws.addEventListener("close", () => {
      if (state.ws === ws) {
        state.ws = null;
      }
    });
  }

  // ---- Online Presence & Real-Time Chat ----

  function formatChatTime(unixSecs) {
    if (!unixSecs) return "";
    const d = new Date(unixSecs * 1000);
    const hh = String(d.getHours()).padStart(2, "0");
    const mm = String(d.getMinutes()).padStart(2, "0");
    return `${hh}:${mm}`;
  }

  function updateLobbyStatusUI(statusText, cls) {
    const node = el("lobby-ws-status");
    if (!node) return;
    node.textContent = statusText;
    node.classList.remove("connected", "disconnected");
    if (cls) node.classList.add(cls);
  }

  function updateOnlinePill() {
    const pill = el("btn-online-pill");
    if (!pill) return;
    const count = state.onlineUsers.length;
    const totalUnread = state.unreadGlobal + state.unreadRoom;
    pill.textContent =
      totalUnread > 0
        ? `🟢 ${count}명 접속 · 💬 ${totalUnread}`
        : `🟢 ${count}명 접속`;
    pill.classList.toggle("has-unread", totalUnread > 0);
  }

  function renderOnlineUsers() {
    const list = el("online-users-list");
    const badge = el("online-count-badge");
    if (!list || !badge) return;

    const users = state.onlineUsers || [];
    badge.textContent = `${users.length}명`;
    updateOnlinePill();

    list.replaceChildren();
    if (users.length === 0) {
      const empty = document.createElement("div");
      empty.className = "online-empty";
      empty.textContent = state.lobbyConnected
        ? "현재 접속 중인 사용자가 없습니다."
        : "접속자 목록을 연결하는 중...";
      list.appendChild(empty);
      return;
    }

    const myUsername = state.user ? state.user.username : "";
    const myRoomCode = state.mpRoom ? state.mpRoom.code : "";

    for (const u of users) {
      const isSelf = u.username === myUsername;
      const row = document.createElement("div");
      row.className = isSelf ? "online-user-row is-self" : "online-user-row";

      const main = document.createElement("div");
      main.className = "online-user-main";

      const dot = document.createElement("span");
      dot.className = "online-dot";
      dot.setAttribute("aria-hidden", "true");

      const idSpan = document.createElement("span");
      idSpan.className = "online-user-id";
      idSpan.textContent = u.username;
      main.append(dot, idSpan);

      if (u.nickname && u.nickname !== u.username) {
        const nickSpan = document.createElement("span");
        nickSpan.className = "online-user-nick";
        nickSpan.textContent = `(${u.nickname})`;
        main.appendChild(nickSpan);
      }

      if (isSelf) {
        const selfTag = document.createElement("span");
        selfTag.className = "online-self-tag";
        selfTag.textContent = "나";
        main.appendChild(selfTag);
      }

      row.appendChild(main);

      if (u.status === "room" && u.room_code) {
        const rg = u.room_game || "omok";
        const gLabel = rg === "janggi" ? "장기" : rg === "chess" ? "체스" : "오목";
        if (myRoomCode && myRoomCode === u.room_code && rg === "omok") {
          const st = document.createElement("span");
          st.className = "online-status-badge status-room";
          st.textContent = "⚔️ 같은 방";
          row.appendChild(st);
        } else {
          const joinBtn = document.createElement("button");
          joinBtn.type = "button";
          joinBtn.className = "online-status-btn";
          joinBtn.dataset.joinCode = u.room_code;
          joinBtn.dataset.joinGame = rg;
          joinBtn.title = u.room_title
            ? `[${gLabel}] ${u.room_title} — 클릭하여 입장/관전`
            : "클릭하여 대국실 입장/관전";
          joinBtn.textContent = `⚔️ ${gLabel}·${u.room_code}`;
          row.appendChild(joinBtn);
        }
      } else if (u.status === "room") {
        const st = document.createElement("span");
        st.className = "online-status-badge status-private";
        st.textContent = "🔒 비공개방";
        row.appendChild(st);
      } else if (u.status === "janggi_ai") {
        const st = document.createElement("span");
        st.className = "online-status-badge status-ai";
        st.textContent = "🏯 장기 AI";
        row.appendChild(st);
      } else if (u.status === "chess_ai") {
        const st = document.createElement("span");
        st.className = "online-status-badge status-ai";
        st.textContent = "♔ 체스 AI";
        row.appendChild(st);
      } else if (u.status === "ai") {
        const st = document.createElement("span");
        st.className = "online-status-badge status-ai";
        st.textContent = "⚫ 오목 AI";
        row.appendChild(st);
      } else {
        const st = document.createElement("span");
        st.className = "online-status-badge status-lobby";
        st.textContent = "로비";
        row.appendChild(st);
      }

      list.appendChild(row);
    }
  }

  function syncChatTabs() {
    const globalBtn = el("chat-tab-global");
    const roomBtn = el("chat-tab-room");
    const unreadGlobalEl = el("unread-global");
    const unreadRoomEl = el("unread-room");
    const input = el("chat-input");
    if (!globalBtn || !roomBtn) return;

    const inRoom = Boolean(state.mpRoom);
    roomBtn.classList.toggle("hidden", !inRoom);
    if (!inRoom && state.chatChannel === "room") {
      state.chatChannel = "global";
    }

    const isGlobal = state.chatChannel === "global";
    globalBtn.classList.toggle("active", isGlobal);
    globalBtn.setAttribute("aria-selected", String(isGlobal));
    roomBtn.classList.toggle("active", !isGlobal);
    roomBtn.setAttribute("aria-selected", String(!isGlobal));

    if (unreadGlobalEl) {
      unreadGlobalEl.classList.toggle("hidden", state.unreadGlobal === 0);
    }
    if (unreadRoomEl) {
      unreadRoomEl.classList.toggle("hidden", !inRoom || state.unreadRoom === 0);
    }
    if (input) {
      input.placeholder = isGlobal
        ? "전체 채팅 메시지 입력 후 Enter..."
        : "이 대국실 채팅 입력 후 Enter...";
    }
    updateOnlinePill();
  }

  function renderChatMessages(forceScroll = false) {
    const box = el("chat-messages");
    if (!box) return;

    const wasNearBottom =
      box.scrollHeight - box.scrollTop - box.clientHeight < 52;
    const messages =
      state.chatChannel === "room" ? state.roomMessages : state.globalMessages;
    const myUsername = state.user ? state.user.username : "";

    box.replaceChildren();
    if (!messages || messages.length === 0) {
      const empty = document.createElement("div");
      empty.className = "chat-empty";
      empty.textContent =
        state.chatChannel === "room"
          ? "이 대국실에 아직 대화가 없습니다. 인사를 남겨보세요!"
          : "아직 대화가 없습니다. 접속한 분들과 인사를 나눠보세요!";
      box.appendChild(empty);
      return;
    }

    const frag = document.createDocumentFragment();
    for (const m of messages) {
      const isSelf = m.from_username === myUsername;
      const item = document.createElement("div");
      item.className = isSelf ? "chat-msg chat-msg-self" : "chat-msg";

      const meta = document.createElement("div");
      meta.className = "chat-msg-meta";

      const sender = document.createElement("span");
      sender.className = "chat-msg-sender";
      sender.textContent =
        m.from_nickname && m.from_nickname !== m.from_username
          ? `${m.from_username} (${m.from_nickname})`
          : m.from_username;

      const time = document.createElement("span");
      time.className = "chat-msg-time";
      time.textContent = formatChatTime(m.ts);

      meta.append(sender, time);

      const textEl = document.createElement("div");
      textEl.className = "chat-msg-text";
      textEl.textContent = m.text;

      item.append(meta, textEl);
      frag.appendChild(item);
    }
    box.appendChild(frag);

    if (forceScroll || wasNearBottom) {
      box.scrollTop = box.scrollHeight;
    }
  }

  function appendGlobalChatMessage(msg) {
    if (state.globalMessages.some((m) => m.id === msg.id)) return;
    state.globalMessages.push(msg);
    if (state.globalMessages.length > 100) {
      state.globalMessages = state.globalMessages.slice(-100);
    }
    const isSelf = state.user && msg.from_username === state.user.username;
    if (state.chatChannel === "global" && state.tab !== "rank") {
      renderChatMessages(isSelf);
    } else {
      if (!isSelf) {
        state.unreadGlobal += 1;
      }
      if (state.chatChannel === "global") {
        renderChatMessages(isSelf);
      }
      syncChatTabs();
    }
  }

  function appendRoomChatMessage(msg) {
    if (state.roomMessages.some((m) => m.id === msg.id)) return;
    state.roomMessages.push(msg);
    if (state.roomMessages.length > 100) {
      state.roomMessages = state.roomMessages.slice(-100);
    }
    const isSelf = state.user && msg.from_username === state.user.username;
    if (state.chatChannel === "room" && state.tab !== "rank") {
      renderChatMessages(isSelf);
    } else {
      if (!isSelf) {
        state.unreadRoom += 1;
      }
      if (state.chatChannel === "room") {
        renderChatMessages(isSelf);
      }
      syncChatTabs();
    }
  }

  function sendLobbyActivity(mode) {
    if (state.lobbyWs && state.lobbyWs.readyState === WebSocket.OPEN) {
      state.lobbyWs.send(JSON.stringify({ type: "activity", mode }));
    }
  }

  function closeLobbyWs(intentional = false) {
    if (state.lobbyReconnectTimer) {
      clearTimeout(state.lobbyReconnectTimer);
      state.lobbyReconnectTimer = null;
    }
    if (state.lobbyPingTimer) {
      clearInterval(state.lobbyPingTimer);
      state.lobbyPingTimer = null;
    }
    const ws = state.lobbyWs;
    state.lobbyWs = null;
    state.lobbyConnected = false;
    if (ws) {
      try {
        ws.close();
      } catch (_) {}
    }
    if (intentional) {
      state.onlineUsers = [];
      state.globalMessages = [];
      state.unreadGlobal = 0;
      updateLobbyStatusUI("오프라인", "disconnected");
      renderOnlineUsers();
      renderChatMessages(false);
    }
  }

  function connectLobbyWs() {
    if (!state.user) return;
    closeLobbyWs(false);
    updateLobbyStatusUI("연결 중...", "");

    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const ws = new WebSocket(`${proto}//${window.location.host}/ws/lobby`);
    state.lobbyWs = ws;

    ws.addEventListener("open", () => {
      if (state.lobbyWs !== ws) return;
      state.lobbyConnected = true;
      state.lobbyReconnectDelay = 2000;
      updateLobbyStatusUI("실시간", "connected");
      if (!state.mpRoom) {
        sendLobbyActivity(state.tab === "ai" ? "ai" : "lobby");
      }
      state.lobbyPingTimer = setInterval(() => {
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: "ping" }));
        }
      }, 25000);
    });

    ws.addEventListener("message", (ev) => {
      let msg;
      try {
        msg = JSON.parse(ev.data);
      } catch (_) {
        return;
      }
      if (msg.type === "init") {
        state.onlineUsers = Array.isArray(msg.users) ? msg.users : [];
        state.globalMessages = Array.isArray(msg.messages)
          ? msg.messages.slice(-100)
          : [];
        renderOnlineUsers();
        syncChatTabs();
        renderChatMessages(true);
      } else if (msg.type === "presence") {
        state.onlineUsers = Array.isArray(msg.users) ? msg.users : [];
        renderOnlineUsers();
      } else if (msg.type === "chat" && msg.message) {
        appendGlobalChatMessage(msg.message);
      } else if (msg.type === "error") {
        showToast(msg.error || "채팅 오류가 발생했습니다.");
      }
    });

    ws.addEventListener("close", () => {
      if (state.lobbyPingTimer) {
        clearInterval(state.lobbyPingTimer);
        state.lobbyPingTimer = null;
      }
      if (state.lobbyWs !== ws) return;
      state.lobbyWs = null;
      state.lobbyConnected = false;
      updateLobbyStatusUI("재연결 중...", "disconnected");
      if (state.user) {
        const wait = state.lobbyReconnectDelay;
        state.lobbyReconnectDelay = Math.min(state.lobbyReconnectDelay * 2, 6000);
        state.lobbyReconnectTimer = setTimeout(() => {
          state.lobbyReconnectTimer = null;
          connectLobbyWs();
        }, wait);
      }
    });
  }

  function submitChatMessage(ev) {
    ev.preventDefault();
    const input = el("chat-input");
    if (!input) return;
    const text = input.value.trim();
    if (!text) return;

    if (state.chatChannel === "room") {
      if (!state.ws || state.ws.readyState !== WebSocket.OPEN) {
        showToast("대국실 연결이 끊어져 메시지를 보낼 수 없습니다.");
        return;
      }
      state.ws.send(JSON.stringify({ type: "chat", text }));
    } else {
      if (!state.lobbyWs || state.lobbyWs.readyState !== WebSocket.OPEN) {
        showToast("채팅 서버에 연결 중입니다. 잠시 후 다시 시도해 주세요.");
        return;
      }
      state.lobbyWs.send(JSON.stringify({ type: "chat", text }));
    }
    input.value = "";
  }

  // ---- Leaderboard ----

  async function loadLeaderboard() {
    const { res, data } = await apiJson("/api/leaderboard");
    if (!res.ok) return;
    const tbody = el("rank-tbody");
    tbody.replaceChildren();
    const rows = data.rankings || [];
    if (rows.length === 0) {
      const tr = document.createElement("tr");
      const td = document.createElement("td");
      td.colSpan = 6;
      td.textContent = "아직 등록된 전적이 없습니다.";
      tr.appendChild(td);
      tbody.appendChild(tr);
      return;
    }
    rows.forEach((r, idx) => {
      const tr = document.createElement("tr");
      const c1 = document.createElement("td");
      c1.textContent = idx === 0 ? "🥇 1" : idx === 1 ? "🥈 2" : idx === 2 ? "🥉 3" : String(idx + 1);
      const c2 = document.createElement("td");
      c2.textContent = `${r.nickname} (${r.username})`;
      const c3 = document.createElement("td");
      const total = r.mp_wins + r.mp_losses;
      const rate = total > 0 ? Math.round((r.mp_wins / total) * 100) : 0;
      c3.textContent = `${r.mp_wins}승 ${r.mp_losses}패 (${rate}%)`;
      const c4 = document.createElement("td");
      c4.textContent = r.mp_streak > 0 ? `🔥 ${r.mp_streak}연승` : "-";
      const c5 = document.createElement("td");
      c5.textContent = `${r.ai_adv_wins}승`;
      const c6 = document.createElement("td");
      c6.textContent = r.best_adv_moves ? `${r.best_adv_moves}수` : "-";
      tr.append(c1, c2, c3, c4, c5, c6);
      tbody.appendChild(tr);
    });
  }

  // ---- Auth & Bootstrap ----

  async function refreshMe() {
    const { res, data } = await apiJson("/api/auth/me");
    if (res.ok && data.authenticated && data.user) {
      state.user = data.user;
      updateMyStatsBox();
      return true;
    }
    return false;
  }

  async function init() {
    const params = new URLSearchParams(window.location.search);
    const inviteCode = (params.get("room") || "").trim().toUpperCase();
    const validInvite = /^[A-Z0-9]{6}$/.test(inviteCode) ? inviteCode : "";

    if (validInvite) {
      el("btn-sso-login").href = `/api/auth/sso/start?room=${encodeURIComponent(validInvite)}`;
      const notice = el("invite-notice");
      notice.textContent = `초대받은 대국실(${validInvite})이 있습니다. 로그인하면 바로 입장합니다!`;
      notice.classList.remove("hidden");
    }

    const ok = await refreshMe();
    if (!ok) {
      el("auth-screen").classList.remove("hidden");
      el("app-shell").classList.add("hidden");
      return;
    }

    el("auth-screen").classList.add("hidden");
    el("app-shell").classList.remove("hidden");

    connectLobbyWs();

    if (validInvite) {
      switchTab("mp");
      connectRoomWs(validInvite);
    } else {
      switchTab("ai");
      await startAiGame();
    }
  }

  // ---- Event Wiring ----

  canvas.addEventListener("mousemove", (ev) => {
    const coord = eventToBoardCoord(ev);
    const changed =
      (coord && (!state.hover || state.hover[0] !== coord[0] || state.hover[1] !== coord[1])) ||
      (!coord && state.hover);
    if (changed) {
      state.hover = coord;
      renderBoard();
    }
  });

  canvas.addEventListener("mouseleave", () => {
    if (state.hover) {
      state.hover = null;
      renderBoard();
    }
  });

  canvas.addEventListener("click", (ev) => {
    if (!canPlayerMoveNow()) return;
    const coord = eventToBoardCoord(ev);
    if (!coord) return;
    const [x, y] = coord;
    const game = activeGame();
    if (!game || !game.grid || game.grid[y][x] !== EMPTY) return;

    if (state.tab === "ai") {
      sendAiMove(x, y);
    } else if (state.tab === "mp" && state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify({ type: "move", x, y }));
    }
  });

  window.addEventListener("resize", renderBoard);

  el("tab-ai").addEventListener("click", () => switchTab("ai"));
  el("tab-mp").addEventListener("click", () => switchTab("mp"));
  el("tab-rank").addEventListener("click", () => switchTab("rank"));

  el("btn-numbers").addEventListener("click", () => {
    state.showNumbers = !state.showNumbers;
    el("btn-numbers").textContent = state.showNumbers ? "# 수순 ON" : "# 수순";
    renderBoard();
  });

  el("btn-sound").addEventListener("click", () => {
    state.soundOn = !state.soundOn;
    el("btn-sound").textContent = state.soundOn ? "🔊 소리" : "🔇 음소거";
  });

  el("btn-logout").addEventListener("click", async () => {
    closeMpWs();
    closeLobbyWs(true);
    await apiJson("/api/auth/logout", { method: "POST" });
    state.user = null;
    el("app-shell").classList.add("hidden");
    el("auth-screen").classList.remove("hidden");
  });

  el("btn-online-pill").addEventListener("click", () => {
    if (state.tab === "rank") {
      switchTab(state.mpRoom ? "mp" : "ai");
    }
    if (state.chatChannel === "global") {
      state.unreadGlobal = 0;
    } else {
      state.unreadRoom = 0;
    }
    syncChatTabs();
    const panel = el("panel-social");
    if (panel) {
      panel.scrollIntoView({ behavior: "smooth", block: "nearest" });
    }
    const input = el("chat-input");
    if (input) input.focus();
  });

  el("online-users-list").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-join-code]");
    if (!btn) return;
    const rg = btn.dataset.joinGame || "omok";
    if (rg === "omok") {
      connectRoomWs(btn.dataset.joinCode);
    } else {
      window.location.href = `/${rg}?room=${encodeURIComponent(btn.dataset.joinCode)}`;
    }
  });

  el("chat-tabs").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-channel]");
    if (!btn) return;
    const ch = btn.dataset.channel === "room" && state.mpRoom ? "room" : "global";
    state.chatChannel = ch;
    if (ch === "global") {
      state.unreadGlobal = 0;
    } else {
      state.unreadRoom = 0;
    }
    syncChatTabs();
    renderChatMessages(true);
    const input = el("chat-input");
    if (input) input.focus();
  });

  el("chat-input").addEventListener("keydown", (ev) => {
    // Prevent premature submit while composing Korean IME characters
    if (ev.key === "Enter" && ev.isComposing) {
      ev.preventDefault();
    }
  });

  el("chat-form").addEventListener("submit", submitChatMessage);

  el("btn-profile").addEventListener("click", () => {
    if (!state.user) return;
    el("nick-input").value = state.user.nickname;
    el("nick-modal").classList.remove("hidden");
  });
  el("btn-nick-cancel").addEventListener("click", () =>
    el("nick-modal").classList.add("hidden")
  );
  el("nick-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const { res, data } = await apiJson("/api/profile/nickname", {
      method: "PUT",
      body: JSON.stringify({ nickname: el("nick-input").value.trim() }),
    });
    if (res.ok) {
      state.user.nickname = data.nickname;
      updateMyStatsBox();
      el("nick-modal").classList.add("hidden");
      showToast("닉네임이 변경되었습니다.");
    } else {
      showToast(data.error || "닉네임 변경 실패");
    }
  });

  el("btn-ai-start").addEventListener("click", startAiGame);
  el("btn-ai-undo").addEventListener("click", undoAiMove);
  el("btn-ai-hint").addEventListener("click", requestAiHint);

  el("btn-create-room").addEventListener("click", createMpRoom);
  el("btn-refresh-rooms").addEventListener("click", loadPublicRooms);
  el("btn-join-code").addEventListener("click", () => {
    connectRoomWs(el("join-code-input").value);
  });
  el("room-list").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-join-code]");
    if (btn) connectRoomWs(btn.dataset.joinCode);
  });

  el("btn-copy-invite").addEventListener("click", async () => {
    if (!state.mpRoom) return;
    const url = `${window.location.origin}/?room=${state.mpRoom.code}`;
    try {
      await navigator.clipboard.writeText(url);
      showToast("초대 링크가 복사되었습니다!");
    } catch (_) {
      showToast(`방 코드: ${state.mpRoom.code}`);
    }
  });

  el("emote-grid").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-emote]");
    if (!btn || !state.ws || state.ws.readyState !== WebSocket.OPEN) return;
    state.ws.send(JSON.stringify({ type: "emote", id: btn.dataset.emote }));
  });

  el("btn-mp-resign").addEventListener("click", () => {
    if (state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify({ type: "resign" }));
    }
  });

  el("btn-mp-rematch").addEventListener("click", () => {
    if (state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify({ type: "rematch" }));
    }
  });

  el("btn-mp-leave").addEventListener("click", () => {
    closeMpWs();
    history.replaceState(null, "", "/");
    switchTab("mp");
    loadPublicRooms();
  });

  el("btn-refresh-rank").addEventListener("click", loadLeaderboard);

  init();
})();
