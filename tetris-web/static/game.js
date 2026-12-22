(() => {
  "use strict";

  const BOARD_W = 10;
  const BOARD_H = 22; // rows 0..1 hidden buffer, rows 2..21 visible (20 rows)
  const VISIBLE_START = 2;
  const CELL = 30;
  const LOCK_DELAY_MS = 500;
  const MAX_LOCK_RESETS = 15;
  const MAX_PLACEMENTS = 5000;

  // Colors for pieces 0..6 (I, O, T, S, Z, J, L)
  const COLORS = [
    "#22d3ee", // I - Cyan
    "#facc15", // O - Yellow
    "#c084fc", // T - Purple
    "#4ade80", // S - Green
    "#fb7185", // Z - Red
    "#60a5fa", // J - Blue
    "#fb923c", // L - Orange
  ];

  // Exact SRS piece cell offsets matching Rust src/engine.rs
  const SHAPES = [
    // 0: I
    [
      [[0, 1], [1, 1], [2, 1], [3, 1]],
      [[2, 0], [2, 1], [2, 2], [2, 3]],
      [[0, 2], [1, 2], [2, 2], [3, 2]],
      [[1, 0], [1, 1], [1, 2], [1, 3]],
    ],
    // 1: O
    [
      [[1, 0], [2, 0], [1, 1], [2, 1]],
      [[1, 0], [2, 0], [1, 1], [2, 1]],
      [[1, 0], [2, 0], [1, 1], [2, 1]],
      [[1, 0], [2, 0], [1, 1], [2, 1]],
    ],
    // 2: T
    [
      [[1, 0], [0, 1], [1, 1], [2, 1]],
      [[1, 0], [1, 1], [2, 1], [1, 2]],
      [[0, 1], [1, 1], [2, 1], [1, 2]],
      [[1, 0], [0, 1], [1, 1], [1, 2]],
    ],
    // 3: S
    [
      [[1, 0], [2, 0], [0, 1], [1, 1]],
      [[1, 0], [1, 1], [2, 1], [2, 2]],
      [[1, 1], [2, 1], [0, 2], [1, 2]],
      [[0, 0], [0, 1], [1, 1], [1, 2]],
    ],
    // 4: Z
    [
      [[0, 0], [1, 0], [1, 1], [2, 1]],
      [[2, 0], [1, 1], [2, 1], [1, 2]],
      [[0, 1], [1, 1], [1, 2], [2, 2]],
      [[1, 0], [0, 1], [1, 1], [0, 2]],
    ],
    // 5: J
    [
      [[0, 0], [0, 1], [1, 1], [2, 1]],
      [[1, 0], [2, 0], [1, 1], [1, 2]],
      [[0, 1], [1, 1], [2, 1], [2, 2]],
      [[1, 0], [1, 1], [0, 2], [1, 2]],
    ],
    // 6: L
    [
      [[2, 0], [0, 1], [1, 1], [2, 1]],
      [[1, 0], [1, 1], [1, 2], [2, 2]],
      [[0, 1], [1, 1], [2, 1], [0, 2]],
      [[0, 0], [1, 0], [1, 1], [1, 2]],
    ],
  ];

  // Exact SRS Wall Kick tables matching Rust src/engine.rs (+y is down)
  const KICKS_JLSTZ = {
    "0>1": [[0, 0], [-1, 0], [-1, -1], [0, 2], [-1, 2]],
    "1>0": [[0, 0], [1, 0], [1, 1], [0, -2], [1, -2]],
    "1>2": [[0, 0], [1, 0], [1, 1], [0, -2], [1, -2]],
    "2>1": [[0, 0], [-1, 0], [-1, -1], [0, 2], [-1, 2]],
    "2>3": [[0, 0], [1, 0], [1, -1], [0, 2], [1, 2]],
    "3>2": [[0, 0], [-1, 0], [-1, 1], [0, -2], [-1, -2]],
    "3>0": [[0, 0], [-1, 0], [-1, 1], [0, -2], [-1, -2]],
    "0>3": [[0, 0], [1, 0], [1, -1], [0, 2], [1, 2]],
  };

  const KICKS_I = {
    "0>1": [[0, 0], [-2, 0], [1, 0], [-2, 1], [1, -2]],
    "1>0": [[0, 0], [2, 0], [-1, 0], [2, -1], [-1, 2]],
    "1>2": [[0, 0], [-1, 0], [2, 0], [-1, -2], [2, 1]],
    "2>1": [[0, 0], [1, 0], [-2, 0], [1, 2], [-2, -1]],
    "2>3": [[0, 0], [2, 0], [-1, 0], [2, -1], [-1, 2]],
    "3>2": [[0, 0], [-2, 0], [1, 0], [-2, 1], [1, -2]],
    "3>0": [[0, 0], [1, 0], [-2, 0], [1, 2], [-2, -1]],
    "0>3": [[0, 0], [-1, 0], [2, 0], [-1, -2], [2, 1]],
  };

  // Exact 32-bit Mulberry32 PRNG matching Rust src/engine.rs
  class Mulberry32 {
    constructor(seed) {
      this.state = seed >>> 0;
    }
    nextU32() {
      this.state = (this.state + 0x6d2b79f5) >>> 0;
      let t = this.state;
      t = Math.imul(t ^ (t >>> 15), t | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return (t ^ (t >>> 14)) >>> 0;
    }
  }

  class SevenBag {
    constructor(seed) {
      this.rng = new Mulberry32(seed);
      this.queue = [];
      this.ensureQueue(14);
    }
    refill() {
      const pieces = [0, 1, 2, 3, 4, 5, 6];
      for (let i = 6; i >= 1; i--) {
        const j = this.rng.nextU32() % (i + 1);
        const tmp = pieces[i];
        pieces[i] = pieces[j];
        pieces[j] = tmp;
      }
      for (let i = 0; i < 7; i++) {
        this.queue.push(pieces[i]);
      }
    }
    ensureQueue(n) {
      while (this.queue.length < n) {
        this.refill();
      }
    }
    next() {
      this.ensureQueue(8);
      return this.queue.shift();
    }
    peek(count) {
      this.ensureQueue(count);
      return this.queue.slice(0, count);
    }
  }

  // Synthesized Web Audio SFX (zero external assets)
  class SoundFX {
    constructor() {
      this.enabled = true;
      this.ctx = null;
    }
    ensureCtx() {
      if (!this.enabled) return null;
      if (!this.ctx) {
        const AudioCtx = window.AudioContext || window.webkitAudioContext;
        if (AudioCtx) this.ctx = new AudioCtx();
      }
      if (this.ctx && this.ctx.state === "suspended") {
        this.ctx.resume().catch(() => {});
      }
      return this.ctx;
    }
    beep(freq, duration, type = "triangle", gainVal = 0.08, endFreq = null) {
      const ctx = this.ensureCtx();
      if (!ctx) return;
      const now = ctx.currentTime;
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = type;
      osc.frequency.setValueAtTime(freq, now);
      if (endFreq !== null) {
        osc.frequency.exponentialRampToValueAtTime(endFreq, now + duration);
      }
      gain.gain.setValueAtTime(gainVal, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + duration);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + duration);
    }
    move() { this.beep(260, 0.035, "sine", 0.04); }
    rotate() { this.beep(420, 0.05, "triangle", 0.06, 560); }
    drop() { this.beep(140, 0.07, "square", 0.06, 75); }
    clear(lines) {
      const notes = lines === 4 ? [523, 659, 784, 1046] : [440, 554, 659];
      notes.forEach((n, idx) => {
        setTimeout(() => this.beep(n, 0.11, "triangle", 0.08), idx * 55);
      });
    }
    gameover() {
      [330, 277, 220, 165].forEach((n, idx) => {
        setTimeout(() => this.beep(n, 0.14, "sawtooth", 0.06), idx * 95);
      });
    }
  }

  const el = (id) => document.getElementById(id);
  const boardCanvas = el("board-canvas");
  const boardCtx = boardCanvas.getContext("2d");
  const holdCanvas = el("hold-canvas");
  const holdCtx = holdCanvas.getContext("2d");
  const nextCanvas = el("next-canvas");
  const nextCtx = nextCanvas.getContext("2d");
  const sfx = new SoundFX();

  const game = {
    status: "idle", // idle | playing | paused | gameover
    playerName: "",
    sessionToken: null,
    seed: 1,
    bag: null,
    board: [],
    active: null, // { kind, rot, x, y, usedHold, soft, hard, maxY }
    holdPiece: null,
    score: 0,
    lines: 0,
    level: 1,
    combo: -1,
    b2b: false,
    placements: [],
    bestScore: Number(localStorage.getItem("tetris_best_score") || "0"),
    lastFrame: 0,
    gravityAcc: 0,
    lockTimer: 0,
    lockResets: 0,
    grounded: false,
    calloutTimer: null,
    submitted: false,
  };

  function emptyBoard() {
    return Array.from({ length: BOARD_H }, () => new Uint8Array(BOARD_W));
  }

  function gravityIntervalMs(level) {
    // Classic smooth speed curve (1000ms at Lv1 down to 70ms at Lv15+)
    return Math.max(70, Math.round(1000 * Math.pow(0.84, level - 1)));
  }

  function fits(kind, rot, x, y) {
    const cells = SHAPES[kind][rot & 3];
    for (let i = 0; i < 4; i++) {
      const cx = x + cells[i][0];
      const cy = y + cells[i][1];
      if (cx < 0 || cx >= BOARD_W || cy < 0 || cy >= BOARD_H) return false;
      if (game.board[cy][cx] !== 0) return false;
    }
    return true;
  }

  function spawnPiece(kind, usedHold = false) {
    const piece = {
      kind,
      rot: 0,
      x: 3,
      y: 0,
      usedHold,
      soft: 0,
      hard: 0,
      maxY: 0,
    };
    if (!fits(piece.kind, piece.rot, piece.x, piece.y)) {
      game.active = null;
      triggerGameOver();
      return false;
    }
    game.active = piece;
    game.gravityAcc = 0;
    game.lockTimer = 0;
    game.lockResets = 0;
    game.grounded = !fits(piece.kind, piece.rot, piece.x, piece.y + 1);
    return true;
  }

  function resetLockIfGrounded() {
    const p = game.active;
    if (!p) return;
    const nowGrounded = !fits(p.kind, p.rot, p.x, p.y + 1);
    if (nowGrounded && game.lockResets < MAX_LOCK_RESETS) {
      game.lockTimer = 0;
      game.lockResets++;
    }
    game.grounded = nowGrounded;
  }

  function moveHorizontal(dx) {
    if (game.status !== "playing" || !game.active) return false;
    const p = game.active;
    if (fits(p.kind, p.rot, p.x + dx, p.y)) {
      p.x += dx;
      sfx.move();
      resetLockIfGrounded();
      return true;
    }
    return false;
  }

  function rotate(dir) {
    if (game.status !== "playing" || !game.active) return false;
    const p = game.active;
    const fromRot = p.rot;
    const toRot = (fromRot + (dir > 0 ? 1 : 3)) & 3;
    const key = `${fromRot}>${toRot}`;
    const kicks =
      p.kind === 1
        ? [[0, 0]]
        : p.kind === 0
        ? KICKS_I[key] || [[0, 0]]
        : KICKS_JLSTZ[key] || [[0, 0]];

    for (let i = 0; i < kicks.length; i++) {
      const nx = p.x + kicks[i][0];
      const ny = p.y + kicks[i][1];
      if (fits(p.kind, toRot, nx, ny)) {
        p.x = nx;
        p.y = ny;
        p.rot = toRot;
        sfx.rotate();
        resetLockIfGrounded();
        return true;
      }
    }
    return false;
  }

  function softDropStep() {
    if (game.status !== "playing" || !game.active) return false;
    const p = game.active;
    if (fits(p.kind, p.rot, p.x, p.y + 1)) {
      p.y += 1;
      game.gravityAcc = 0;
      if (p.y > p.maxY && p.soft < 22) {
        p.maxY = p.y;
        p.soft += 1;
        game.score += 1;
        updateStatsUI();
      }
      game.grounded = !fits(p.kind, p.rot, p.x, p.y + 1);
      return true;
    }
    return false;
  }

  function hardDrop() {
    if (game.status !== "playing" || !game.active) return;
    const p = game.active;
    let finalY = p.y;
    while (fits(p.kind, p.rot, p.x, finalY + 1)) {
      finalY++;
    }
    const gained = Math.max(0, finalY - p.maxY);
    p.y = finalY;
    p.maxY = finalY;
    p.hard = Math.min(22, p.hard + gained);
    game.score += gained * 2;
    sfx.drop();
    lockActivePiece();
  }

  function holdAction() {
    if (game.status !== "playing" || !game.active) return;
    const p = game.active;
    if (p.usedHold) return;
    sfx.rotate();
    if (game.holdPiece === null) {
      game.holdPiece = p.kind;
      spawnPiece(game.bag.next(), true);
    } else {
      const swap = game.holdPiece;
      game.holdPiece = p.kind;
      spawnPiece(swap, true);
    }
    drawSideCanvases();
  }

  function showCallout(text) {
    const node = el("callout");
    node.textContent = text;
    node.classList.remove("hidden");
    if (game.calloutTimer) clearTimeout(game.calloutTimer);
    game.calloutTimer = setTimeout(() => {
      node.classList.add("hidden");
    }, 950);
  }

  function lockActivePiece() {
    const p = game.active;
    if (!p) return;

    // Record exact placement for server replay verification
    if (game.placements.length < MAX_PLACEMENTS) {
      game.placements.push({
        hold: p.usedHold,
        rot: p.rot,
        x: p.x,
        y: p.y,
        soft: p.soft,
        hard: p.hard,
      });
    }

    const cells = SHAPES[p.kind][p.rot & 3];
    for (let i = 0; i < 4; i++) {
      const cx = p.x + cells[i][0];
      const cy = p.y + cells[i][1];
      if (cy >= 0 && cy < BOARD_H && cx >= 0 && cx < BOARD_W) {
        game.board[cy][cx] = p.kind + 1;
      }
    }

    // Clear full rows
    let cleared = 0;
    for (let row = BOARD_H - 1; row >= 0; row--) {
      let full = true;
      for (let col = 0; col < BOARD_W; col++) {
        if (game.board[row][col] === 0) {
          full = false;
          break;
        }
      }
      if (full) {
        game.board.splice(row, 1);
        game.board.unshift(new Uint8Array(BOARD_W));
        cleared++;
        row++;
      }
    }

    if (cleared > 0) {
      const baseTable = [0, 100, 300, 500, 800];
      const base = baseTable[cleared] || 0;
      const isDifficult = cleared === 4;
      const wasB2b = game.b2b;
      const linePoints = isDifficult && wasB2b ? Math.floor((base * 3) / 2) : base;
      game.score += linePoints * game.level;
      game.b2b = isDifficult;

      game.combo += 1;
      if (game.combo >= 1) {
        game.score += 50 * game.combo * game.level;
      }

      game.lines += cleared;
      game.level = 1 + Math.floor(game.lines / 10);

      sfx.clear(cleared);
      const names = ["", "SINGLE", "DOUBLE!", "TRIPLE!!", "TETRIS!!!"];
      const label =
        (isDifficult && wasB2b ? "B2B " : "") +
        names[cleared] +
        (game.combo >= 1 ? ` · ${game.combo} COMBO` : "");
      showCallout(label);
    } else {
      game.combo = -1;
    }

    if (game.score > game.bestScore) {
      game.bestScore = game.score;
      localStorage.setItem("tetris_best_score", String(game.bestScore));
    }

    updateStatsUI();

    if (game.placements.length >= MAX_PLACEMENTS) {
      triggerGameOver();
      return;
    }

    if (spawnPiece(game.bag.next(), false)) {
      drawSideCanvases();
    }
  }

  function triggerGameOver() {
    game.status = "gameover";
    game.active = null;
    sfx.gameover();
    el("btn-pause").disabled = true;
    el("btn-pause").textContent = "⏸ 일시정지";

    el("overlay-title").textContent = "GAME OVER";
    el("overlay-desc").textContent = "플레이가 종료되었습니다. 이름을 바꾸거나 바로 다시 도전할 수 있습니다.";

    el("final-player").textContent = game.playerName || "-";
    el("final-score").textContent = game.score.toLocaleString("ko-KR");
    el("final-meta").textContent = `${game.lines}줄 · Lv.${game.level}`;
    el("gameover-summary").classList.remove("hidden");
    el("player-setup").classList.remove("hidden");
    el("player-name-error").textContent = "";
    el("btn-retry-submit").classList.add("hidden");

    const statusEl = el("submit-status");
    statusEl.textContent = "";
    statusEl.className = "submit-status";

    el("btn-overlay-start").textContent = "↻ 다시 하기";
    el("board-overlay").classList.remove("hidden");

    if (game.sessionToken && game.score > 0 && game.placements.length > 0) {
      submitScore();
    } else if (game.score === 0) {
      statusEl.textContent = "0점 기록은 랭킹에 등록되지 않습니다.";
    }
  }

  function validatePlayerNameClient(raw) {
    const collapsed = raw.trim().replace(/\s+/g, " ");
    if (collapsed.length < 2 || collapsed.length > 16) {
      return { ok: false, error: "이름은 2~16자로 입력해 주세요." };
    }
    if (!/^[가-힣ㄱ-ㅎㅏ-ㅣa-zA-Z0-9_\- ]+$/.test(collapsed)) {
      return { ok: false, error: "한글, 영문, 숫자, _, -, 공백만 사용할 수 있습니다." };
    }
    return { ok: true, name: collapsed };
  }

  function openNamePrompt(errorMsg = "") {
    el("overlay-title").textContent = "NEON TETRIS";
    el("overlay-desc").textContent = "플레이어 이름을 입력하고 시작하면 종료 시 자동으로 랭킹에 등록됩니다.";
    el("gameover-summary").classList.add("hidden");
    el("player-setup").classList.remove("hidden");
    el("player-name-error").textContent = errorMsg;
    el("btn-overlay-start").textContent = "▶ 게임 시작";
    el("board-overlay").classList.remove("hidden");
    el("player-name-input").focus();
  }

  async function startNewGame() {
    const nameInput = el("player-name-input");
    const errEl = el("player-name-error");
    const rawName = (nameInput.value || game.playerName || "").trim();
    const checked = validatePlayerNameClient(rawName);
    if (!checked.ok) {
      openNamePrompt(checked.error);
      return;
    }

    const playerName = checked.name;
    nameInput.value = playerName;
    errEl.textContent = "";
    localStorage.setItem("tetris_nickname", playerName);

    const badge = el("session-badge");
    badge.textContent = "🔒 서버 시드 발급 중...";
    badge.className = "security-pill";

    let token = null;
    let seed = ((Math.random() * 0xffffffff) >>> 0) || 1;
    let boundName = playerName;

    try {
      const res = await fetch("/api/game/start", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Requested-With": "fetch",
        },
        body: JSON.stringify({ nickname: playerName }),
      });
      if (res.ok) {
        const data = await res.json();
        token = data.session_token;
        seed = data.seed >>> 0;
        boundName = data.nickname || playerName;
        badge.textContent = "🔒 서버 검증 활성";
        badge.className = "security-pill active";
      } else {
        const errData = await res.json().catch(() => ({}));
        if (res.status === 400 && errData.error) {
          openNamePrompt(errData.error);
          badge.textContent = "🔒 서버 검증 대기";
          return;
        }
        badge.textContent = "⚠ 오프라인 연습 모드";
        badge.className = "security-pill offline";
      }
    } catch (_) {
      badge.textContent = "⚠ 오프라인 연습 모드";
      badge.className = "security-pill offline";
    }

    game.playerName = boundName;
    const playerBadge = el("player-badge");
    playerBadge.textContent = `👤 ${boundName}`;
    playerBadge.classList.remove("hidden");

    game.sessionToken = token;
    game.seed = seed;
    game.bag = new SevenBag(seed);
    game.board = emptyBoard();
    game.holdPiece = null;
    game.score = 0;
    game.lines = 0;
    game.level = 1;
    game.combo = -1;
    game.b2b = false;
    game.placements = [];
    game.submitted = false;
    game.status = "playing";
    game.lastFrame = performance.now();

    el("gameover-summary").classList.add("hidden");
    el("board-overlay").classList.add("hidden");
    el("btn-pause").disabled = false;
    el("btn-pause").textContent = "⏸ 일시정지";

    updateStatsUI();
    spawnPiece(game.bag.next(), false);
    drawSideCanvases();
    drawBoard();
  }

  function togglePause() {
    if (game.status === "playing") {
      game.status = "paused";
      el("btn-pause").textContent = "▶ 계속하기";
      el("overlay-title").textContent = "PAUSED";
      el("overlay-desc").textContent = "일시정지 상태입니다. P 키 또는 버튼을 눌러 이어서 플레이하세요.";
      el("gameover-summary").classList.add("hidden");
      el("player-setup").classList.add("hidden");
      el("btn-overlay-start").textContent = "▶ 계속하기";
      el("board-overlay").classList.remove("hidden");
    } else if (game.status === "paused") {
      game.status = "playing";
      game.lastFrame = performance.now();
      el("btn-pause").textContent = "⏸ 일시정지";
      el("board-overlay").classList.add("hidden");
    }
  }

  function updateStatsUI() {
    el("stat-score").textContent = game.score.toLocaleString("ko-KR");
    el("stat-level").textContent = String(game.level);
    el("stat-lines").textContent = String(game.lines);
    el("stat-best").textContent = game.bestScore.toLocaleString("ko-KR");
  }

  // ---- Canvas Rendering ----

  function drawBlock(ctx, px, py, size, color, alpha = 1) {
    ctx.save();
    ctx.globalAlpha = alpha;
    ctx.fillStyle = color;
    ctx.fillRect(px + 1, py + 1, size - 2, size - 2);

    // Subtle neon bevel highlight
    ctx.fillStyle = "rgba(255, 255, 255, 0.25)";
    ctx.fillRect(px + 2, py + 2, size - 4, 4);
    ctx.fillRect(px + 2, py + 2, 4, size - 4);

    ctx.fillStyle = "rgba(0, 0, 0, 0.28)";
    ctx.fillRect(px + 2, py + size - 6, size - 4, 4);
    ctx.restore();
  }

  function drawBoard() {
    boardCtx.fillStyle = "#050811";
    boardCtx.fillRect(0, 0, boardCanvas.width, boardCanvas.height);

    // Grid lines
    boardCtx.strokeStyle = "rgba(148, 163, 184, 0.08)";
    boardCtx.lineWidth = 1;
    for (let x = 1; x < BOARD_W; x++) {
      boardCtx.beginPath();
      boardCtx.moveTo(x * CELL + 0.5, 0);
      boardCtx.lineTo(x * CELL + 0.5, boardCanvas.height);
      boardCtx.stroke();
    }
    for (let y = 1; y < BOARD_H - VISIBLE_START; y++) {
      boardCtx.beginPath();
      boardCtx.moveTo(0, y * CELL + 0.5);
      boardCtx.lineTo(boardCanvas.width, y * CELL + 0.5);
      boardCtx.stroke();
    }

    // Locked blocks
    for (let r = VISIBLE_START; r < BOARD_H; r++) {
      for (let c = 0; c < BOARD_W; c++) {
        const val = game.board[r][c];
        if (val > 0) {
          drawBlock(boardCtx, c * CELL, (r - VISIBLE_START) * CELL, CELL, COLORS[val - 1], 1);
        }
      }
    }

    // Active piece + ghost
    const p = game.active;
    if (p) {
      let ghostY = p.y;
      while (fits(p.kind, p.rot, p.x, ghostY + 1)) {
        ghostY++;
      }
      const cells = SHAPES[p.kind][p.rot & 3];
      for (let i = 0; i < 4; i++) {
        const gx = p.x + cells[i][0];
        const gy = ghostY + cells[i][1] - VISIBLE_START;
        if (gy >= 0) {
          boardCtx.save();
          boardCtx.strokeStyle = COLORS[p.kind];
          boardCtx.globalAlpha = 0.4;
          boardCtx.lineWidth = 2;
          boardCtx.strokeRect(gx * CELL + 3, gy * CELL + 3, CELL - 6, CELL - 6);
          boardCtx.restore();
        }
      }

      for (let i = 0; i < 4; i++) {
        const cx = p.x + cells[i][0];
        const cy = p.y + cells[i][1] - VISIBLE_START;
        if (cy >= 0) {
          drawBlock(boardCtx, cx * CELL, cy * CELL, CELL, COLORS[p.kind], 1);
        }
      }
    }
  }

  function drawMiniPiece(ctx, kind, boxX, boxY, boxW, boxH, cellSize) {
    const cells = SHAPES[kind][0];
    let minX = 4, maxX = 0, minY = 4, maxY = 0;
    for (let i = 0; i < 4; i++) {
      minX = Math.min(minX, cells[i][0]);
      maxX = Math.max(maxX, cells[i][0]);
      minY = Math.min(minY, cells[i][1]);
      maxY = Math.max(maxY, cells[i][1]);
    }
    const pw = (maxX - minX + 1) * cellSize;
    const ph = (maxY - minY + 1) * cellSize;
    const ox = boxX + Math.floor((boxW - pw) / 2) - minX * cellSize;
    const oy = boxY + Math.floor((boxH - ph) / 2) - minY * cellSize;
    for (let i = 0; i < 4; i++) {
      drawBlock(ctx, ox + cells[i][0] * cellSize, oy + cells[i][1] * cellSize, cellSize, COLORS[kind], 1);
    }
  }

  function drawSideCanvases() {
    holdCtx.fillStyle = "#070b14";
    holdCtx.fillRect(0, 0, holdCanvas.width, holdCanvas.height);
    if (game.holdPiece !== null) {
      drawMiniPiece(holdCtx, game.holdPiece, 0, 0, holdCanvas.width, holdCanvas.height, 22);
    }

    nextCtx.fillStyle = "#070b14";
    nextCtx.fillRect(0, 0, nextCanvas.width, nextCanvas.height);
    if (game.bag) {
      const nextPieces = game.bag.peek(4);
      nextPieces.forEach((kind, idx) => {
        drawMiniPiece(nextCtx, kind, 0, idx * 72, nextCanvas.width, 72, 20);
      });
    }
  }

  // ---- Main Loop ----

  function tick(now) {
    const dt = Math.min(100, now - game.lastFrame);
    game.lastFrame = now;

    if (game.status === "playing" && game.active) {
      const p = game.active;
      const stepMs = gravityIntervalMs(game.level);
      game.gravityAcc += dt;
      while (game.gravityAcc >= stepMs) {
        game.gravityAcc -= stepMs;
        if (fits(p.kind, p.rot, p.x, p.y + 1)) {
          p.y += 1;
          if (p.y > p.maxY) p.maxY = p.y;
          game.grounded = !fits(p.kind, p.rot, p.x, p.y + 1);
          if (!game.grounded) game.lockTimer = 0;
        } else {
          game.grounded = true;
          break;
        }
      }

      if (!fits(p.kind, p.rot, p.x, p.y + 1)) {
        game.grounded = true;
        game.lockTimer += dt;
        if (game.lockTimer >= LOCK_DELAY_MS) {
          lockActivePiece();
        }
      } else {
        game.grounded = false;
        game.lockTimer = 0;
      }

      drawBoard();
    }

    requestAnimationFrame(tick);
  }

  // ---- Leaderboard API (Zero innerHTML — XSS-proof DOM API) ----

  async function loadLeaderboard() {
    const list = el("rank-list");
    try {
      const res = await fetch("/api/scores?limit=20");
      if (!res.ok) throw new Error("fetch failed");
      const data = await res.json();
      const scores = data.scores || [];
      list.replaceChildren();

      if (scores.length === 0) {
        const empty = document.createElement("li");
        empty.className = "rank-empty";
        empty.textContent = "아직 등록된 기록이 없습니다. 첫 1위에 도전하세요!";
        list.appendChild(empty);
        return;
      }

      const medals = ["", "🥇", "🥈", "🥉"];
      for (const item of scores) {
        const li = document.createElement("li");
        li.className = item.rank === 1 ? "rank-row top1" : "rank-row";

        const rankSpan = document.createElement("span");
        rankSpan.className = "rank-num";
        rankSpan.textContent = medals[item.rank] || String(item.rank);

        const nameWrap = document.createElement("div");
        const nameEl = document.createElement("span");
        nameEl.className = "rank-name";
        nameEl.textContent = item.nickname;

        const subEl = document.createElement("span");
        subEl.className = "rank-sub";
        subEl.textContent = `Lv.${item.level} · ${item.lines}줄`;
        nameWrap.append(nameEl, subEl);

        const scoreSpan = document.createElement("span");
        scoreSpan.className = "rank-score";
        scoreSpan.textContent = Number(item.score).toLocaleString("ko-KR");

        li.append(rankSpan, nameWrap, scoreSpan);
        list.appendChild(li);
      }
    } catch (_) {
      list.replaceChildren();
      const empty = document.createElement("li");
      empty.className = "rank-empty";
      empty.textContent = "랭킹을 불러오지 못했습니다.";
      list.appendChild(empty);
    }
  }

  async function submitScore() {
    if (game.submitted || !game.sessionToken) return;
    const statusEl = el("submit-status");
    const retryBtn = el("btn-retry-submit");

    retryBtn.classList.add("hidden");
    retryBtn.disabled = true;
    statusEl.textContent = "🔒 서버 리플레이 검증 및 랭킹 등록 중...";
    statusEl.className = "submit-status";

    try {
      const res = await fetch("/api/scores", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Requested-With": "fetch",
        },
        body: JSON.stringify({
          session_token: game.sessionToken,
          nickname: game.playerName,
          placements: game.placements,
        }),
      });
      const data = await res.json();
      if (!res.ok) {
        statusEl.textContent = data.error || "검증에 실패했습니다.";
        statusEl.className = "submit-status err";
        return;
      }

      game.submitted = true;
      game.sessionToken = null;
      statusEl.textContent = `✅ 검증 완료! ${data.rank}위 (${data.nickname} · ${Number(data.verified_score).toLocaleString("ko-KR")}점)`;
      statusEl.className = "submit-status ok";
      loadLeaderboard();
    } catch (_) {
      statusEl.textContent = "서버 통신 오류가 발생했습니다.";
      statusEl.className = "submit-status err";
      retryBtn.classList.remove("hidden");
      retryBtn.disabled = false;
    }
  }

  // ---- Input Handling ----

  window.addEventListener("keydown", (ev) => {
    if (document.activeElement === el("player-name-input")) {
      if (ev.key === "Enter") {
        ev.preventDefault();
        startNewGame();
      }
      return;
    }

    const code = ev.code;
    if (["ArrowLeft", "ArrowRight", "ArrowDown", "ArrowUp", "Space"].includes(code)) {
      ev.preventDefault();
    }

    if (code === "KeyP" || code === "Escape") {
      if (game.status === "playing" || game.status === "paused") togglePause();
      return;
    }
    if (code === "KeyR") {
      startNewGame();
      return;
    }
    if (game.status !== "playing") return;

    switch (code) {
      case "ArrowLeft":
      case "KeyA":
        moveHorizontal(-1);
        break;
      case "ArrowRight":
      case "KeyD":
        moveHorizontal(1);
        break;
      case "ArrowDown":
      case "KeyS":
        softDropStep();
        break;
      case "ArrowUp":
      case "KeyX":
        rotate(1);
        break;
      case "KeyZ":
        rotate(-1);
        break;
      case "Space":
        if (!ev.repeat) hardDrop();
        break;
      case "KeyC":
      case "ShiftLeft":
      case "ShiftRight":
        if (!ev.repeat) holdAction();
        break;
    }
    drawBoard();
  });

  // Mobile touch buttons (with press-and-hold repeat for left/right/down)
  let touchRepeatTimer = null;
  function stopTouchRepeat() {
    if (touchRepeatTimer) {
      clearInterval(touchRepeatTimer);
      touchRepeatTimer = null;
    }
  }
  function handleTouchAct(act) {
    if (game.status !== "playing") return;
    if (act === "left") moveHorizontal(-1);
    else if (act === "right") moveHorizontal(1);
    else if (act === "down") softDropStep();
    else if (act === "cw") rotate(1);
    else if (act === "ccw") rotate(-1);
    else if (act === "hard") hardDrop();
    else if (act === "hold") holdAction();
    drawBoard();
  }

  el("touch-controls").addEventListener("pointerdown", (ev) => {
    const btn = ev.target.closest("button[data-act]");
    if (!btn) return;
    ev.preventDefault();
    const act = btn.dataset.act;
    handleTouchAct(act);
    if (act === "left" || act === "right" || act === "down") {
      stopTouchRepeat();
      touchRepeatTimer = setInterval(() => handleTouchAct(act), 95);
    }
  });
  window.addEventListener("pointerup", stopTouchRepeat);
  window.addEventListener("pointercancel", stopTouchRepeat);

  // UI buttons
  el("btn-start").addEventListener("click", startNewGame);
  el("btn-overlay-start").addEventListener("click", () => {
    if (game.status === "paused") {
      togglePause();
    } else {
      startNewGame();
    }
  });
  el("btn-pause").addEventListener("click", togglePause);
  el("btn-sound").addEventListener("click", () => {
    sfx.enabled = !sfx.enabled;
    const btn = el("btn-sound");
    btn.textContent = sfx.enabled ? "🔊 효과음" : "🔇 음소거";
    btn.setAttribute("aria-pressed", String(sfx.enabled));
  });
  el("btn-refresh-rank").addEventListener("click", loadLeaderboard);
  el("btn-retry-submit").addEventListener("click", submitScore);
  el("player-name-input").addEventListener("input", () => {
    el("player-name-error").textContent = "";
  });

  // Restore saved player name on load
  const savedNick = localStorage.getItem("tetris_nickname") || "";
  if (savedNick) {
    el("player-name-input").value = savedNick;
  }

  // Initial render
  game.board = emptyBoard();
  updateStatsUI();
  drawBoard();
  drawSideCanvases();
  loadLeaderboard();
  requestAnimationFrame(tick);
})();
