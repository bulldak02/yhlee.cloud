(() => {
  "use strict";

  const GAME = document.body.dataset.game === "chess" ? "chess" : "janggi";
  const IS_JANGGI = GAME === "janggi";
  const COLS_N = IS_JANGGI ? 9 : 8;
  const ROWS_N = IS_JANGGI ? 10 : 8;
  const FILES = "abcdefgh";

  const JANGGI_CHAR = {
    1: {
      king: "楚",
      chariot: "車",
      cannon: "包",
      horse: "馬",
      elephant: "象",
      guard: "士",
      soldier: "卒",
    },
    2: {
      king: "漢",
      chariot: "車",
      cannon: "包",
      horse: "馬",
      elephant: "象",
      guard: "士",
      soldier: "兵",
    },
  };

  const CHESS_GLYPH = {
    1: { king: "♔", queen: "♕", rook: "♖", bishop: "♗", knight: "♘", pawn: "♙" },
    2: { king: "♚", queen: "♛", rook: "♜", bishop: "♝", knight: "♞", pawn: "♟" },
  };

  const el = (id) => document.getElementById(id);

  const state = {
    user: null,
    stats: null,
    tab: "ai", // "ai" | "mp" | "rank"
    flipped: false,
    soundOn: true,
    selected: null, // [x, y]
    hint: null, // { fx, fy, tx, ty, is_pass }
    pendingPromo: null, // { fx, fy, tx, ty }
    aiGame: null,
    aiBusy: false,
    mpRoom: null,
    mpRole: null, // "side1" | "side2" | "spectator"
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
    chatChannel: "global",
    unreadGlobal: 0,
    unreadRoom: 0,
  };

  const canvas = el("board-canvas");
  const ctx = canvas.getContext("2d");

  // ---- Synthesized WebAudio Sound Effects (Zero External Assets) ----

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

  function playMoveSound(isCheck = false) {
    const ac = ensureAudio();
    if (!ac) return;
    const now = ac.currentTime;
    const osc = ac.createOscillator();
    const gain = ac.createGain();
    osc.type = "triangle";
    osc.frequency.setValueAtTime(isCheck ? 740 : 480, now);
    osc.frequency.exponentialRampToValueAtTime(isCheck ? 280 : 125, now + 0.065);
    gain.gain.setValueAtTime(0.24, now);
    gain.gain.exponentialRampToValueAtTime(0.001, now + 0.08);
    osc.connect(gain);
    gain.connect(ac.destination);
    osc.start(now);
    osc.stop(now + 0.085);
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

  function showToast(msg) {
    const node = el("toast");
    node.textContent = msg;
    node.classList.remove("hidden");
    if (state.toastTimer) clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => node.classList.add("hidden"), 2800);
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

  // ---- Active Game Helpers ----

  function activeGame() {
    return state.tab === "mp" ? state.mpRoom : state.aiGame;
  }

  function currentMySide() {
    if (state.tab === "ai" && state.aiGame) return state.aiGame.player_side;
    if (state.tab === "mp") {
      return state.mpRole === "side1" ? 1 : state.mpRole === "side2" ? 2 : 0;
    }
    return 1;
  }

  function canPlayerMoveNow() {
    if (state.tab === "ai") {
      return (
        state.aiGame &&
        state.aiGame.status === "playing" &&
        !state.aiBusy &&
        state.aiGame.turn === state.aiGame.player_side
      );
    }
    if (state.tab === "mp") {
      if (!state.mpRoom || state.mpRoom.status !== "playing") return false;
      const mySide = currentMySide();
      return mySide !== 0 && state.mpRoom.turn === mySide;
    }
    return false;
  }

  function sideLabel(side) {
    if (IS_JANGGI) return side === 1 ? "🟢 초(楚)" : "🔴 한(漢)";
    return side === 1 ? "⚪ 백(White)" : "⚫ 흑(Black)";
  }

  function legalMovesFrom(x, y) {
    const game = activeGame();
    if (!game || !Array.isArray(game.legal_moves)) return [];
    return game.legal_moves.filter((m) => m.fx === x && m.fy === y);
  }

  // ---- High-DPI Board Canvas Rendering ----

  function canvasMetrics() {
    const cssW = canvas.clientWidth || (IS_JANGGI ? 540 : 600);
    const cssH = canvas.clientHeight || (IS_JANGGI ? 600 : 600);
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = Math.round(cssW * dpr);
    const h = Math.round(cssH * dpr);
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
    }
    return { w, h, dpr };
  }

  function toViewCoord(gx, gy) {
    return state.flipped
      ? [COLS_N - 1 - gx, ROWS_N - 1 - gy]
      : [gx, gy];
  }

  function fromViewCoord(vx, vy) {
    return state.flipped
      ? [COLS_N - 1 - vx, ROWS_N - 1 - vy]
      : [vx, vy];
  }

  function drawOctagon(cx, cy, r) {
    const k = r * 0.41421356; // tan(pi/8)
    ctx.beginPath();
    ctx.moveTo(cx - k, cy - r);
    ctx.lineTo(cx + k, cy - r);
    ctx.lineTo(cx + r, cy - k);
    ctx.lineTo(cx + r, cy + k);
    ctx.lineTo(cx + k, cy + r);
    ctx.lineTo(cx - k, cy + r);
    ctx.lineTo(cx - r, cy + k);
    ctx.lineTo(cx - r, cy - k);
    ctx.closePath();
  }

  function drawJanggiBoard(game) {
    const { w, h } = canvasMetrics();
    const padX = w * 0.085;
    const padY = h * 0.072;
    const stepX = (w - padX * 2) / (COLS_N - 1);
    const stepY = (h - padY * 2) / (ROWS_N - 1);

    // Warm Korean kaya/birch wood surface
    const bg = ctx.createLinearGradient(0, 0, w, h);
    bg.addColorStop(0, "#e5be7e");
    bg.addColorStop(0.5, "#d8a85e");
    bg.addColorStop(1, "#c48f44");
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, w, h);

    // Subtle wood grain
    ctx.strokeStyle = "rgba(110, 62, 16, 0.08)";
    ctx.lineWidth = Math.max(1, w * 0.002);
    for (let i = 0; i < 32; i++) {
      const y = (h / 32) * i;
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(w, y + Math.sin(i * 0.8) * 3);
      ctx.stroke();
    }

    const pt = (gx, gy) => {
      const [vx, vy] = toViewCoord(gx, gy);
      return [padX + vx * stepX, padY + vy * stepY];
    };

    // Double outer border
    ctx.strokeStyle = "#45280d";
    ctx.lineWidth = Math.max(2.5, w * 0.005);
    ctx.strokeRect(padX, padY, (COLS_N - 1) * stepX, (ROWS_N - 1) * stepY);

    // Grid lines
    ctx.lineWidth = Math.max(1.2, w * 0.0024);
    for (let x = 0; x < COLS_N; x++) {
      const [px, y0] = [padX + x * stepX, padY];
      ctx.beginPath();
      ctx.moveTo(px, y0);
      ctx.lineTo(px, padY + (ROWS_N - 1) * stepY);
      ctx.stroke();
    }
    for (let y = 0; y < ROWS_N; y++) {
      const py = padY + y * stepY;
      ctx.beginPath();
      ctx.moveTo(padX, py);
      ctx.lineTo(padX + (COLS_N - 1) * stepX, py);
      ctx.stroke();
    }

    // Palace diagonals (Han top 3..5, 0..2 and Cho bottom 3..5, 7..9)
    const palaceDiags = [
      [3, 0, 5, 2],
      [5, 0, 3, 2],
      [3, 7, 5, 9],
      [5, 7, 3, 9],
    ];
    for (const [x1, y1, x2, y2] of palaceDiags) {
      const [p1x, p1y] = pt(x1, y1);
      const [p2x, p2y] = pt(x2, y2);
      ctx.beginPath();
      ctx.moveTo(p1x, p1y);
      ctx.lineTo(p2x, p2y);
      ctx.stroke();
    }

    // Subtle marker dots on cannon & soldier positions
    const marks = [
      [1, 2], [7, 2], [0, 3], [2, 3], [4, 3], [6, 3], [8, 3],
      [1, 7], [7, 7], [0, 6], [2, 6], [4, 6], [6, 6], [8, 6],
    ];
    ctx.fillStyle = "rgba(69, 40, 13, 0.55)";
    for (const [mx, my] of marks) {
      const [px, py] = pt(mx, my);
      ctx.beginPath();
      ctx.arc(px, py, Math.max(2.5, stepX * 0.065), 0, Math.PI * 2);
      ctx.fill();
    }

    if (!game) return;

    // Last move highlight
    const moves = game.moves || [];
    if (moves.length > 0) {
      const last = moves[moves.length - 1];
      if (!last.is_pass) {
        const [fx, fy] = pt(last.fx, last.fy);
        const [tx, ty] = pt(last.tx, last.ty);
        ctx.save();
        ctx.strokeStyle = "rgba(245, 158, 11, 0.85)";
        ctx.lineWidth = Math.max(2.5, stepX * 0.06);
        ctx.setLineDash([6, 4]);
        ctx.beginPath();
        ctx.arc(fx, fy, stepX * 0.34, 0, Math.PI * 2);
        ctx.stroke();
        ctx.setLineDash([]);
        ctx.fillStyle = "rgba(245, 158, 11, 0.28)";
        ctx.beginPath();
        ctx.arc(tx, ty, stepX * 0.48, 0, Math.PI * 2);
        ctx.fill();
        ctx.restore();
      }
    }

    // AI Hint highlight
    if (state.hint && !state.hint.is_pass) {
      const [fx, fy] = pt(state.hint.fx, state.hint.fy);
      const [tx, ty] = pt(state.hint.tx, state.hint.ty);
      ctx.save();
      ctx.strokeStyle = "#0ea5e9";
      ctx.lineWidth = Math.max(3, stepX * 0.075);
      ctx.beginPath();
      ctx.moveTo(fx, fy);
      ctx.lineTo(tx, ty);
      ctx.stroke();
      ctx.beginPath();
      ctx.arc(tx, ty, stepX * 0.3, 0, Math.PI * 2);
      ctx.stroke();
      ctx.restore();
    }

    // Legal targets for selected piece
    const targets = state.selected
      ? legalMovesFrom(state.selected[0], state.selected[1])
      : [];
    const targetMap = new Map(targets.map((m) => [`${m.tx},${m.ty}`, m]));

    // Draw pieces
    const grid = game.grid || [];
    for (let y = 0; y < ROWS_N; y++) {
      for (let x = 0; x < COLS_N; x++) {
        const cell = grid[y] ? grid[y][x] : null;
        if (!cell) continue;
        const [cx, cy] = pt(x, y);
        const baseR = Math.min(stepX, stepY);
        const r =
          cell.kind === "king"
            ? baseR * 0.47
            : cell.kind === "guard" || cell.kind === "soldier"
            ? baseR * 0.36
            : baseR * 0.42;

        // Red alert glow if King is in check
        if (cell.kind === "king" && game.in_check_side === cell.side) {
          ctx.save();
          ctx.fillStyle = "rgba(239, 68, 68, 0.42)";
          ctx.beginPath();
          ctx.arc(cx, cy, r * 1.24, 0, Math.PI * 2);
          ctx.fill();
          ctx.restore();
        }

        // Selected glow
        if (state.selected && state.selected[0] === x && state.selected[1] === y) {
          ctx.save();
          ctx.fillStyle = "rgba(56, 189, 248, 0.45)";
          drawOctagon(cx, cy, r * 1.18);
          ctx.fill();
          ctx.restore();
        }

        // Traditional octagonal wood tile
        ctx.save();
        ctx.shadowColor = "rgba(0, 0, 0, 0.45)";
        ctx.shadowBlur = r * 0.25;
        ctx.shadowOffsetX = r * 0.08;
        ctx.shadowOffsetY = r * 0.14;
        const tileGrad = ctx.createRadialGradient(
          cx - r * 0.25,
          cy - r * 0.25,
          r * 0.1,
          cx,
          cy,
          r * 1.1
        );
        tileGrad.addColorStop(0, "#fff8e7");
        tileGrad.addColorStop(0.75, "#f3dfb5");
        tileGrad.addColorStop(1, "#cfa669");
        ctx.fillStyle = tileGrad;
        drawOctagon(cx, cy, r);
        ctx.fill();
        ctx.restore();

        // Crisp octagon bevel stroke
        ctx.save();
        ctx.strokeStyle = cell.side === 1 ? "#065f46" : "#991b1b";
        ctx.lineWidth = Math.max(1.5, r * 0.08);
        drawOctagon(cx, cy, r * 0.9);
        ctx.stroke();

        // Hanja calligraphy
        const glyph = (JANGGI_CHAR[cell.side] && JANGGI_CHAR[cell.side][cell.kind]) || "?";
        ctx.fillStyle = cell.side === 1 ? "#047857" : "#b91c1c";
        ctx.font = `900 ${Math.round(r * 1.08)}px "AppleMyungjo", "Batang", "Noto Serif KR", Georgia, serif`;
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";
        ctx.fillText(glyph, cx, cy + r * 0.05);
        ctx.restore();

        // Capture ring overlay if this enemy piece is a legal target
        if (targetMap.has(`${x},${y}`)) {
          ctx.save();
          ctx.strokeStyle = "#ef4444";
          ctx.lineWidth = Math.max(3, r * 0.14);
          drawOctagon(cx, cy, r * 1.06);
          ctx.stroke();
          ctx.restore();
        }
      }
    }

    // Legal quiet move dots
    for (const m of targets) {
      const targetOccupied = grid[m.ty] && grid[m.ty][m.tx];
      if (targetOccupied) continue;
      const [px, py] = pt(m.tx, m.ty);
      ctx.save();
      ctx.fillStyle = "rgba(16, 185, 129, 0.85)";
      ctx.beginPath();
      ctx.arc(px, py, stepX * 0.17, 0, Math.PI * 2);
      ctx.fill();
      ctx.strokeStyle = "#ecfdf5";
      ctx.lineWidth = 2;
      ctx.stroke();
      ctx.restore();
    }
  }

  function drawChessBoard(game) {
    const { w, h } = canvasMetrics();
    const size = Math.min(w, h);
    const sq = size / 8;

    const moves = game && game.moves ? game.moves : [];
    const last = moves.length > 0 ? moves[moves.length - 1] : null;
    const targets = state.selected
      ? legalMovesFrom(state.selected[0], state.selected[1])
      : [];
    const targetSet = new Set(targets.map((m) => `${m.tx},${m.ty}`));

    for (let vy = 0; vy < 8; vy++) {
      for (let vx = 0; vx < 8; vx++) {
        const [gx, gy] = fromViewCoord(vx, vy);
        const isLight = (gx + gy) % 2 === 0;
        ctx.fillStyle = isLight ? "#eed9b7" : "#b38050";
        ctx.fillRect(vx * sq, vy * sq, sq, sq);

        // Last move highlight
        if (last && ((last.fx === gx && last.fy === gy) || (last.tx === gx && last.ty === gy))) {
          ctx.fillStyle = "rgba(245, 158, 11, 0.38)";
          ctx.fillRect(vx * sq, vy * sq, sq, sq);
        }

        // Selected square highlight
        if (state.selected && state.selected[0] === gx && state.selected[1] === gy) {
          ctx.fillStyle = "rgba(56, 189, 248, 0.45)";
          ctx.fillRect(vx * sq, vy * sq, sq, sq);
        }

        // Hint squares
        if (state.hint && ((state.hint.fx === gx && state.hint.fy === gy) || (state.hint.tx === gx && state.hint.ty === gy))) {
          ctx.fillStyle = "rgba(14, 165, 233, 0.35)";
          ctx.fillRect(vx * sq, vy * sq, sq, sq);
        }

        // Edge algebraic coordinates
        ctx.font = `700 ${Math.round(sq * 0.18)}px system-ui, sans-serif`;
        ctx.fillStyle = isLight ? "#8a5a30" : "#f5e6cc";
        if (vx === 0) {
          ctx.textAlign = "left";
          ctx.textBaseline = "top";
          ctx.fillText(String(8 - gy), vx * sq + sq * 0.06, vy * sq + sq * 0.05);
        }
        if (vy === 7) {
          ctx.textAlign = "right";
          ctx.textBaseline = "bottom";
          ctx.fillText(FILES[gx], (vx + 1) * sq - sq * 0.06, (vy + 1) * sq - sq * 0.04);
        }
      }
    }

    if (!game) return;

    const grid = game.grid || [];
    for (let y = 0; y < 8; y++) {
      for (let x = 0; x < 8; x++) {
        const [vx, vy] = toViewCoord(x, y);
        const cx = vx * sq + sq * 0.5;
        const cy = vy * sq + sq * 0.5;
        const cell = grid[y] ? grid[y][x] : null;
        const isTarget = targetSet.has(`${x},${y}`);

        if (cell) {
          // Red radial glow on king in check
          if (cell.kind === "king" && game.in_check_side === cell.side) {
            const grad = ctx.createRadialGradient(cx, cy, sq * 0.1, cx, cy, sq * 0.52);
            grad.addColorStop(0, "rgba(239, 68, 68, 0.85)");
            grad.addColorStop(1, "rgba(239, 68, 68, 0)");
            ctx.fillStyle = grad;
            ctx.fillRect(vx * sq, vy * sq, sq, sq);
          }

          if (isTarget) {
            ctx.save();
            ctx.strokeStyle = "rgba(239, 68, 68, 0.9)";
            ctx.lineWidth = Math.max(3, sq * 0.08);
            ctx.beginPath();
            ctx.arc(cx, cy, sq * 0.42, 0, Math.PI * 2);
            ctx.stroke();
            ctx.restore();
          }

          const glyph = (CHESS_GLYPH[cell.side] && CHESS_GLYPH[cell.side][cell.kind]) || "?";
          ctx.save();
          ctx.font = `700 ${Math.round(sq * 0.74)}px "Apple Symbols", "Segoe UI Symbol", "Noto Sans Symbols 2", serif`;
          ctx.textAlign = "center";
          ctx.textBaseline = "middle";
          ctx.shadowColor = "rgba(0, 0, 0, 0.35)";
          ctx.shadowBlur = sq * 0.08;
          ctx.shadowOffsetY = sq * 0.04;
          if (cell.side === 1) {
            ctx.fillStyle = "#ffffff";
            ctx.strokeStyle = "#1e293b";
            ctx.lineWidth = Math.max(1.8, sq * 0.032);
            ctx.strokeText(glyph, cx, cy + sq * 0.03);
            ctx.fillText(glyph, cx, cy + sq * 0.03);
          } else {
            ctx.fillStyle = "#111827";
            ctx.strokeStyle = "rgba(255, 255, 255, 0.45)";
            ctx.lineWidth = Math.max(1.1, sq * 0.02);
            ctx.strokeText(glyph, cx, cy + sq * 0.03);
            ctx.fillText(glyph, cx, cy + sq * 0.03);
          }
          ctx.restore();
        } else if (isTarget) {
          ctx.save();
          ctx.fillStyle = "rgba(16, 185, 129, 0.78)";
          ctx.beginPath();
          ctx.arc(cx, cy, sq * 0.16, 0, Math.PI * 2);
          ctx.fill();
          ctx.restore();
        }
      }
    }
  }

  function renderBoard() {
    const game = activeGame();
    if (IS_JANGGI) {
      drawJanggiBoard(game);
    } else {
      drawChessBoard(game);
    }
  }

  function eventToBoardCoord(ev) {
    const rect = canvas.getBoundingClientRect();
    const rx = (ev.clientX - rect.left) / rect.width;
    const ry = (ev.clientY - rect.top) / rect.height;

    if (IS_JANGGI) {
      const padX = 0.085;
      const padY = 0.072;
      const stepX = (1 - padX * 2) / (COLS_N - 1);
      const stepY = (1 - padY * 2) / (ROWS_N - 1);
      const vx = Math.round((rx - padX) / stepX);
      const vy = Math.round((ry - padY) / stepY);
      if (vx < 0 || vx >= COLS_N || vy < 0 || vy >= ROWS_N) return null;
      return fromViewCoord(vx, vy);
    }
    const vx = Math.floor(rx * 8);
    const vy = Math.floor(ry * 8);
    if (vx < 0 || vx >= 8 || vy < 0 || vy >= 8) return null;
    return fromViewCoord(vx, vy);
  }

  // ---- UI Sync ----

  function formatCapturedText(list, capturedSide) {
    if (!Array.isArray(list) || list.length === 0) return "";
    if (IS_JANGGI) {
      return list
        .map((k) => (JANGGI_CHAR[capturedSide] && JANGGI_CHAR[capturedSide][k]) || "")
        .join("");
    }
    return list
      .map((k) => (CHESS_GLYPH[capturedSide] && CHESS_GLYPH[capturedSide][k]) || "")
      .join("");
  }

  function updateStatusBar() {
    const ind = el("turn-indicator");
    const timerEl = el("timer-pill");
    const cntEl = el("move-counter");
    const logEl = el("move-log-bar");
    const game = activeGame();

    if (!game) {
      ind.textContent =
        state.tab === "ai"
          ? "난이도를 선택하고 새 AI 대국을 시작하세요"
          : "방을 만들거나 공개 대기방에 입장하세요";
      timerEl.classList.add("hidden");
      cntEl.textContent = "0수";
      if (logEl) logEl.textContent = "기보가 여기에 표시됩니다.";
      return;
    }

    const moves = game.moves || [];
    cntEl.textContent = `${moves.length}수`;

    // Scores & captured pieces
    if (IS_JANGGI) {
      el("score-side1").textContent = `${Number(game.score_side1 || 0).toFixed(1)}점`;
      el("score-side2").textContent = `${Number(game.score_side2 || 0).toFixed(1)}점`;
      el("captured-side1").textContent = formatCapturedText(game.captured_by_side1, 2);
      el("captured-side2").textContent = formatCapturedText(game.captured_by_side2, 1);
      const fi = el("formation-info");
      if (fi && game.formation_side1 && game.formation_side2) {
        fi.textContent = `초:${game.formation_side1} · 한:${game.formation_side2}`;
      }
    } else {
      const diff = Math.round((game.score_side1 || 0) - (game.score_side2 || 0));
      el("score-side1").textContent = diff > 0 ? `+${diff}` : "";
      el("score-side2").textContent = diff < 0 ? `+${-diff}` : "";
      el("captured-side1").textContent = formatCapturedText(game.captured_by_side1, 2);
      el("captured-side2").textContent = formatCapturedText(game.captured_by_side2, 1);
    }

    // Recent move log
    if (logEl) {
      if (moves.length === 0) {
        logEl.textContent = "기보가 여기에 표시됩니다.";
      } else {
        const recent = moves.slice(-14).map((m) => `${m.seq}. ${m.label}`);
        logEl.textContent = recent.join("  ·  ");
        logEl.scrollTop = logEl.scrollHeight;
      }
    }

    const checkSuffix =
      game.status === "playing" && game.in_check_side
        ? IS_JANGGI
          ? " ⚠️ 장군!"
          : " ⚠️ 체크!"
        : "";
    const bikjangSuffix =
      IS_JANGGI && game.status === "playing" && game.kings_facing
        ? " (빅장 상태)"
        : "";

    if (state.tab === "ai") {
      timerEl.classList.add("hidden");
      if (game.status === "finished") {
        ind.textContent = `🏁 ${game.win_reason}`;
      } else if (state.aiBusy) {
        ind.textContent = "🤖 AI가 수읽기 중...";
      } else {
        ind.textContent = `${sideLabel(game.turn)} 차례 (내 차례)${checkSuffix}${bikjangSuffix}`;
      }
      el("btn-ai-undo").disabled = !game.can_undo || state.aiBusy;
      el("btn-ai-hint").disabled = game.status !== "playing" || state.aiBusy;
      const passBtn = el("btn-ai-pass");
      if (passBtn) {
        passBtn.disabled = !game.can_pass || state.aiBusy;
      }
    } else if (state.tab === "mp") {
      if (game.status === "waiting") {
        ind.textContent = "⏳ 상대방 입장을 기다리는 중...";
        timerEl.classList.add("hidden");
      } else if (game.status === "finished") {
        ind.textContent = `🏁 ${game.win_reason}`;
        timerEl.classList.add("hidden");
      } else {
        const isMyTurn = canPlayerMoveNow();
        ind.textContent = isMyTurn
          ? `${sideLabel(game.turn)} 차례 (내 차례!)${checkSuffix}${bikjangSuffix}`
          : `${sideLabel(game.turn)} 차례 (상대방 생각 중...)${checkSuffix}${bikjangSuffix}`;

        if (game.turn_secs > 0 && state.turnRemaining !== null) {
          timerEl.textContent = `⏱ ${state.turnRemaining}초`;
          timerEl.classList.toggle("urgent", state.turnRemaining <= 10);
          timerEl.classList.remove("hidden");
        } else {
          timerEl.classList.add("hidden");
        }
      }
      const mpPass = el("btn-mp-pass");
      if (mpPass) {
        mpPass.disabled = !canPlayerMoveNow() || !game.can_pass;
      }
    }
  }

  function updateMyStatsBox() {
    if (!state.user) return;
    const u = state.user;
    const s = state.stats || {
      mp_wins: 0,
      mp_losses: 0,
      mp_draws: 0,
      mp_streak: 0,
      ai_beg_wins: 0,
      ai_mid_wins: 0,
      ai_adv_wins: 0,
    };
    el("btn-profile").textContent = `👤 ${u.nickname}`;
    const box = el("my-stats-box");
    box.replaceChildren();
    const l1 = document.createElement("div");
    l1.textContent = `계정: ${u.email}`;
    const l2 = document.createElement("div");
    l2.textContent = `AI 승리: 초급 ${s.ai_beg_wins} · 중급 ${s.ai_mid_wins} · 고급 ${s.ai_adv_wins}`;
    const l3 = document.createElement("div");
    l3.textContent = `멀티 전적: ${s.mp_wins}승 ${s.mp_losses}패 ${s.mp_draws}무 (연승 ${s.mp_streak})`;
    box.append(l1, l2, l3);
  }

  function switchTab(tab) {
    state.tab = tab;
    state.selected = null;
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
      if (state.chatChannel === "global") state.unreadGlobal = 0;
      else if (state.chatChannel === "room") state.unreadRoom = 0;
      syncChatTabs();
    }
    if (!state.mpRoom) {
      sendLobbyActivity(tab === "ai" ? `${GAME}_ai` : "lobby");
    }
    updateStatusBar();
    renderBoard();
  }

  // ---- AI Flow ----

  async function startAiGame() {
    state.selected = null;
    state.hint = null;
    state.aiBusy = true;
    updateStatusBar();

    const body = {
      difficulty: el("ai-diff").value,
      player_side: parseInt(el("ai-side").value, 10),
    };
    if (IS_JANGGI) {
      body.cho_formation = el("ai-cho-form").value;
      body.han_formation = el("ai-han-form").value;
    }

    const { res, data } = await apiJson(`/api/board/${GAME}/ai/start`, {
      method: "POST",
      body: JSON.stringify(body),
    });
    state.aiBusy = false;
    if (!res.ok) {
      showToast(data.error || "AI 대국 시작에 실패했습니다.");
      updateStatusBar();
      return;
    }
    state.aiGame = data.game;
    state.flipped = state.aiGame.player_side === 2;
    playMoveSound(false);
    updateStatusBar();
    renderBoard();
  }

  async function sendAiMove(fx, fy, tx, ty, promo = null, isPass = false) {
    if (!state.aiGame || state.aiBusy) return;
    state.selected = null;
    state.hint = null;
    state.aiBusy = true;
    updateStatusBar();
    renderBoard();

    const { res, data } = await apiJson(`/api/board/${GAME}/ai/move`, {
      method: "POST",
      body: JSON.stringify({
        game_id: state.aiGame.game_id,
        fx,
        fy,
        tx,
        ty,
        promo,
        is_pass: isPass,
      }),
    });
    state.aiBusy = false;
    if (!res.ok) {
      showToast(data.error || "이동할 수 없습니다.");
      updateStatusBar();
      renderBoard();
      return;
    }

    const wasPlaying = state.aiGame.status === "playing";
    state.aiGame = data.game;
    playMoveSound(Boolean(state.aiGame.in_check_side));
    if (wasPlaying && state.aiGame.status === "finished") {
      const won = state.aiGame.winner === state.aiGame.player_side;
      playWinSound(won);
      showToast(state.aiGame.win_reason);
      refreshMe();
    }
    updateStatusBar();
    renderBoard();
  }

  async function undoAiMove() {
    if (!state.aiGame || state.aiBusy) return;
    const { res, data } = await apiJson(`/api/board/${GAME}/ai/undo`, {
      method: "POST",
      body: JSON.stringify({ game_id: state.aiGame.game_id }),
    });
    if (res.ok && data.game) {
      state.selected = null;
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
    const { res, data } = await apiJson(`/api/board/${GAME}/ai/hint`, {
      method: "POST",
      body: JSON.stringify({ game_id: state.aiGame.game_id }),
    });
    el("btn-ai-hint").disabled = false;
    if (res.ok && data.hint) {
      state.hint = data.hint;
      if (data.hint.is_pass) {
        showToast("💡 추천: 한수 쉼");
      } else {
        const fromStr = IS_JANGGI
          ? `${data.hint.fx + 1}${data.hint.fy + 1}`
          : `${FILES[data.hint.fx]}${8 - data.hint.fy}`;
        const toStr = IS_JANGGI
          ? `${data.hint.tx + 1}${data.hint.ty + 1}`
          : `${FILES[data.hint.tx]}${8 - data.hint.ty}`;
        showToast(`💡 추천 수: ${fromStr} → ${toStr}`);
      }
      renderBoard();
    }
  }

  // ---- Multiplayer Lobby & WebSocket ----

  async function loadPublicRooms() {
    const { res, data } = await apiJson(`/api/board/${GAME}/rooms`);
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
      const tTxt = r.turn_secs > 0 ? `${r.turn_secs}초` : "무제한";
      const stTxt =
        r.status === "waiting" ? "대기 중" : r.status === "playing" ? "대국 중" : "종료";
      sub.textContent = `${r.code} · ${tTxt} · ${stTxt}`;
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
    const body = {
      title: el("mp-title").value.trim() || undefined,
      is_public: el("mp-public").checked,
      turn_secs: parseInt(el("mp-timer").value, 10),
    };
    if (IS_JANGGI) {
      body.cho_formation = el("mp-cho-form").value;
      body.han_formation = el("mp-han-form").value;
    }
    const { res, data } = await apiJson(`/api/board/${GAME}/rooms`, {
      method: "POST",
      body: JSON.stringify(body),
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
    state.selected = null;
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
    const tTxt = r.turn_secs > 0 ? `턴당 ${r.turn_secs}초` : "시간 무제한";
    el("room-meta-sub").textContent = IS_JANGGI
      ? `${tTxt} · 초:${r.formation_side1 || ""} 한:${r.formation_side2 || ""}`
      : `FIDE 정통 룰 · ${tTxt}`;
    el("room-code-badge").textContent = r.code;

    el("seat-side1-name").textContent = r.side1
      ? `${r.side1.nickname}${r.side1.connected ? "" : " (오프라인)"}`
      : "빈 자리";
    el("seat-side2-name").textContent = r.side2
      ? `${r.side2.nickname}${r.side2.connected ? "" : " (오프라인)"}`
      : "상대 입장 대기 중...";

    el("seat-side1").classList.toggle("active-turn", r.status === "playing" && r.turn === 1);
    el("seat-side2").classList.toggle("active-turn", r.status === "playing" && r.turn === 2);

    const roleLabel =
      state.mpRole === "side1"
        ? `내 역할: ${sideLabel(1)}`
        : state.mpRole === "side2"
        ? `내 역할: ${sideLabel(2)}`
        : "내 역할: 👁 관전자";
    el("room-extra-info").textContent = `${roleLabel} · 관전자 ${r.spectators}명`;

    const isPlayer = state.mpRole === "side1" || state.mpRole === "side2";
    el("btn-mp-resign").classList.toggle("hidden", !isPlayer || r.status !== "playing");
    const mpPass = el("btn-mp-pass");
    if (mpPass) {
      mpPass.classList.toggle("hidden", !isPlayer || r.status !== "playing");
    }
    const rematchBtn = el("btn-mp-rematch");
    rematchBtn.classList.toggle("hidden", !isPlayer || r.status !== "finished");
    if (isPlayer && r.status === "finished" && state.user) {
      const voted = (r.rematch_votes || []).includes(state.user.username);
      rematchBtn.textContent = voted
        ? `⏳ 대기 (${r.rematch_votes.length}/2)`
        : `🔄 재대국 (${(r.rematch_votes || []).length}/2)`;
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
    const ws = new WebSocket(`${proto}//${window.location.host}/ws/board/${GAME}/room/${code}`);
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
        state.flipped = state.mpRole === "side2";
        state.selected = null;
        state.roomMessages = Array.isArray(msg.chat_history)
          ? msg.chat_history.slice(-100)
          : [];
        state.unreadRoom = 0;
        state.turnRemaining =
          msg.room.turn_remaining_secs !== undefined ? msg.room.turn_remaining_secs : null;
        switchTab("mp");
        syncMpRoomPanel();
        syncChatTabs();
        renderChatMessages(true);
        renderOnlineUsers();
        updateStatusBar();
        renderBoard();
        history.replaceState(null, "", `/${GAME}?room=${msg.room.code}`);
      } else if (msg.type === "state") {
        const prevMoves = state.mpRoom ? (state.mpRoom.moves || []).length : 0;
        const prevStatus = state.mpRoom ? state.mpRoom.status : "";
        state.mpRoom = msg.room;
        state.selected = null;
        if (state.user) {
          if (msg.room.side1 && msg.room.side1.username === state.user.username) {
            state.mpRole = "side1";
            state.flipped = false;
          } else if (msg.room.side2 && msg.room.side2.username === state.user.username) {
            state.mpRole = "side2";
            state.flipped = true;
          } else {
            state.mpRole = "spectator";
          }
        }
        state.turnRemaining =
          msg.room.turn_remaining_secs !== undefined ? msg.room.turn_remaining_secs : null;
        if ((msg.room.moves || []).length > prevMoves) {
          playMoveSound(Boolean(msg.room.in_check_side));
        }
        if (prevStatus === "playing" && msg.room.status === "finished") {
          const mySide = currentMySide();
          playWinSound(mySide !== 0 && msg.room.winner === mySide);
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
      if (state.ws === ws) state.ws = null;
    });
  }

  // ---- Shared Presence & Real-Time Chat (/ws/lobby) ----

  function formatChatTime(unixSecs) {
    if (!unixSecs) return "";
    const d = new Date(unixSecs * 1000);
    return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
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
      totalUnread > 0 ? `🟢 ${count}명 접속 · 💬 ${totalUnread}` : `🟢 ${count}명 접속`;
    pill.classList.toggle("has-unread", totalUnread > 0);
  }

  function gameKoreanTag(g) {
    if (g === "janggi") return "장기";
    if (g === "chess") return "체스";
    return "오목";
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
        if (myRoomCode && myRoomCode === u.room_code && rg === GAME) {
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
            ? `[${gameKoreanTag(rg)}] ${u.room_title} — 클릭하여 입장/관전`
            : "클릭하여 대국실 입장/관전";
          joinBtn.textContent = `⚔️ ${gameKoreanTag(rg)}·${u.room_code}`;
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

    if (unreadGlobalEl) unreadGlobalEl.classList.toggle("hidden", state.unreadGlobal === 0);
    if (unreadRoomEl) unreadRoomEl.classList.toggle("hidden", !inRoom || state.unreadRoom === 0);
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
    const wasNearBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 52;
    const messages = state.chatChannel === "room" ? state.roomMessages : state.globalMessages;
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
    if (forceScroll || wasNearBottom) box.scrollTop = box.scrollHeight;
  }

  function appendGlobalChatMessage(msg) {
    if (state.globalMessages.some((m) => m.id === msg.id)) return;
    state.globalMessages.push(msg);
    if (state.globalMessages.length > 100) state.globalMessages = state.globalMessages.slice(-100);
    const isSelf = state.user && msg.from_username === state.user.username;
    if (state.chatChannel === "global" && state.tab !== "rank") {
      renderChatMessages(isSelf);
    } else {
      if (!isSelf) state.unreadGlobal += 1;
      if (state.chatChannel === "global") renderChatMessages(isSelf);
      syncChatTabs();
    }
  }

  function appendRoomChatMessage(msg) {
    if (state.roomMessages.some((m) => m.id === msg.id)) return;
    state.roomMessages.push(msg);
    if (state.roomMessages.length > 100) state.roomMessages = state.roomMessages.slice(-100);
    const isSelf = state.user && msg.from_username === state.user.username;
    if (state.chatChannel === "room" && state.tab !== "rank") {
      renderChatMessages(isSelf);
    } else {
      if (!isSelf) state.unreadRoom += 1;
      if (state.chatChannel === "room") renderChatMessages(isSelf);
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
        sendLobbyActivity(state.tab === "ai" ? `${GAME}_ai` : "lobby");
      }
      state.lobbyPingTimer = setInterval(() => {
        if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: "ping" }));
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
        state.globalMessages = Array.isArray(msg.messages) ? msg.messages.slice(-100) : [];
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
    const { res, data } = await apiJson(`/api/board/${GAME}/leaderboard`);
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
      const total = r.mp_wins + r.mp_losses + r.mp_draws;
      const rate = total > 0 ? Math.round((r.mp_wins / total) * 100) : 0;
      c3.textContent = `${r.mp_wins}승 ${r.mp_losses}패 ${r.mp_draws}무 (${rate}%)`;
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

  // ---- Move Execution (Click-to-Select -> Click-to-Move + Promotion) ----

  function dispatchMove(fx, fy, tx, ty, promo = null) {
    if (state.tab === "ai") {
      sendAiMove(fx, fy, tx, ty, promo, false);
    } else if (state.tab === "mp" && state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify({ type: "move", fx, fy, tx, ty, promo }));
    }
  }

  canvas.addEventListener("click", (ev) => {
    if (!canPlayerMoveNow()) return;
    const coord = eventToBoardCoord(ev);
    if (!coord) return;
    const [gx, gy] = coord;
    const game = activeGame();
    if (!game || !game.grid) return;

    const mySide = currentMySide();
    const clickedPiece = game.grid[gy] ? game.grid[gy][gx] : null;

    if (state.selected) {
      const [sx, sy] = state.selected;
      if (sx === gx && sy === gy) {
        state.selected = null;
        renderBoard();
        return;
      }
      const match = legalMovesFrom(sx, sy).find((m) => m.tx === gx && m.ty === gy);
      if (match) {
        if (!IS_JANGGI && match.promo) {
          state.pendingPromo = { fx: sx, fy: sy, tx: gx, ty: gy };
          const modal = el("promo-modal");
          if (modal) modal.classList.remove("hidden");
        } else {
          dispatchMove(sx, sy, gx, gy, null);
        }
        return;
      }
    }

    if (clickedPiece && clickedPiece.side === mySide) {
      state.selected = [gx, gy];
      renderBoard();
    } else {
      state.selected = null;
      renderBoard();
    }
  });

  // ---- Auth & Bootstrap ----

  async function refreshMe() {
    const { res, data } = await apiJson(`/api/board/${GAME}/me`);
    if (res.ok && data.authenticated && data.user) {
      state.user = data.user;
      state.stats = data.stats || null;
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
      el("btn-sso-login").href = `/api/auth/sso/start?game=${GAME}&room=${encodeURIComponent(validInvite)}`;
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

  window.addEventListener("resize", renderBoard);

  el("tab-ai").addEventListener("click", () => switchTab("ai"));
  el("tab-mp").addEventListener("click", () => switchTab("mp"));
  el("tab-rank").addEventListener("click", () => switchTab("rank"));

  el("btn-flip").addEventListener("click", () => {
    state.flipped = !state.flipped;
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
    if (state.tab === "rank") switchTab(state.mpRoom ? "mp" : "ai");
    if (state.chatChannel === "global") state.unreadGlobal = 0;
    else state.unreadRoom = 0;
    syncChatTabs();
    const panel = el("panel-social");
    if (panel) panel.scrollIntoView({ behavior: "smooth", block: "nearest" });
    const input = el("chat-input");
    if (input) input.focus();
  });

  el("online-users-list").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-join-code]");
    if (!btn) return;
    const code = btn.dataset.joinCode;
    const rg = btn.dataset.joinGame || "omok";
    if (rg === GAME) {
      connectRoomWs(code);
    } else if (rg === "omok") {
      window.location.href = `/?room=${encodeURIComponent(code)}`;
    } else {
      window.location.href = `/${rg}?room=${encodeURIComponent(code)}`;
    }
  });

  el("chat-tabs").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-channel]");
    if (!btn) return;
    const ch = btn.dataset.channel === "room" && state.mpRoom ? "room" : "global";
    state.chatChannel = ch;
    if (ch === "global") state.unreadGlobal = 0;
    else state.unreadRoom = 0;
    syncChatTabs();
    renderChatMessages(true);
    const input = el("chat-input");
    if (input) input.focus();
  });

  el("chat-input").addEventListener("keydown", (ev) => {
    if (ev.key === "Enter" && ev.isComposing) ev.preventDefault();
  });
  el("chat-form").addEventListener("submit", submitChatMessage);

  el("btn-profile").addEventListener("click", () => {
    if (!state.user) return;
    el("nick-input").value = state.user.nickname;
    el("nick-modal").classList.remove("hidden");
  });
  el("btn-nick-cancel").addEventListener("click", () => el("nick-modal").classList.add("hidden"));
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

  const promoGrid = el("promo-grid");
  if (promoGrid) {
    promoGrid.addEventListener("click", (ev) => {
      const btn = ev.target.closest("button[data-promo]");
      if (!btn || !state.pendingPromo) return;
      const { fx, fy, tx, ty } = state.pendingPromo;
      state.pendingPromo = null;
      el("promo-modal").classList.add("hidden");
      dispatchMove(fx, fy, tx, ty, btn.dataset.promo);
    });
  }

  el("btn-ai-start").addEventListener("click", startAiGame);
  el("btn-ai-undo").addEventListener("click", undoAiMove);
  el("btn-ai-hint").addEventListener("click", requestAiHint);
  const aiPassBtn = el("btn-ai-pass");
  if (aiPassBtn) {
    aiPassBtn.addEventListener("click", () => sendAiMove(0, 0, 0, 0, null, true));
  }

  el("btn-create-room").addEventListener("click", createMpRoom);
  el("btn-refresh-rooms").addEventListener("click", loadPublicRooms);
  el("btn-join-code").addEventListener("click", () => connectRoomWs(el("join-code-input").value));
  el("room-list").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-join-code]");
    if (btn) connectRoomWs(btn.dataset.joinCode);
  });

  el("btn-copy-invite").addEventListener("click", async () => {
    if (!state.mpRoom) return;
    const url = `${window.location.origin}/${GAME}?room=${state.mpRoom.code}`;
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

  const mpPassBtn = el("btn-mp-pass");
  if (mpPassBtn) {
    mpPassBtn.addEventListener("click", () => {
      if (state.ws && state.ws.readyState === WebSocket.OPEN) {
        state.ws.send(JSON.stringify({ type: "pass" }));
      }
    });
  }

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
    history.replaceState(null, "", `/${GAME}`);
    switchTab("mp");
    loadPublicRooms();
  });

  el("btn-refresh-rank").addEventListener("click", loadLeaderboard);

  init();
})();
