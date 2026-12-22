(() => {
  "use strict";

  const SVG_NS = "http://www.w3.org/2000/svg";
  const el = (id) => document.getElementById(id);

  const state = {
    paused: false,
    timerId: null,
    latest: null,
    searchQuery: "",
    activeLogContainer: "",
    pendingConfirm: null,
  };

  function fmtBytes(bytes) {
    const n = Number(bytes) || 0;
    if (n >= 1024 ** 4) return `${(n / 1024 ** 4).toFixed(2)} TB`;
    if (n >= 1024 ** 3) return `${(n / 1024 ** 3).toFixed(1)} GB`;
    if (n >= 1024 ** 2) return `${(n / 1024 ** 2).toFixed(1)} MB`;
    if (n >= 1024) return `${(n / 1024).toFixed(1)} KB`;
    return `${Math.round(n)} B`;
  }

  function fmtSpeed(bps) {
    const n = Number(bps) || 0;
    if (n >= 1024 ** 2) return `${(n / 1024 ** 2).toFixed(2)} MB/s`;
    if (n >= 1024) return `${(n / 1024).toFixed(1)} KB/s`;
    return `${Math.round(n)} B/s`;
  }

  function fmtUptime(sec) {
    const s = Math.max(0, Math.floor(Number(sec) || 0));
    const d = Math.floor(s / 86400);
    const h = Math.floor((s % 86400) / 3600);
    const m = Math.floor((s % 3600) / 60);
    if (d > 0) return `${d}일 ${h}시간 ${m}분`;
    if (h > 0) return `${h}시간 ${m}분`;
    return `${m}분`;
  }

  let toastTimer = null;
  function showToast(msg) {
    const node = el("toast");
    node.textContent = msg;
    node.classList.remove("hidden");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => node.classList.add("hidden"), 3200);
  }

  function setBadge(node, text, kind) {
    node.textContent = text;
    node.className = `badge badge-${kind}`;
  }

  function setMeter(node, pct, colorClass) {
    node.value = Math.max(0, Math.min(100, Number(pct) || 0));
    node.className = `meter ${colorClass}`;
  }

  function createEl(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function svgEl(tag, attrs) {
    const node = document.createElementNS(SVG_NS, tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      node.setAttribute(k, String(v));
    }
    return node;
  }

  function renderDualChart(container, history, seriesA, seriesB, fixedMax, unitLabel) {
    container.textContent = "";
    const W = 560;
    const H = 175;
    const padL = 42;
    const padR = 10;
    const padT = 14;
    const padB = 22;
    const plotW = W - padL - padR;
    const plotH = H - padT - padB;

    const svg = svgEl("svg", { viewBox: `0 0 ${W} ${H}`, class: "svg-chart", preserveAspectRatio: "none" });
    const pts = history.length ? history : [{ t: "-", [seriesA.key]: 0, [seriesB.key]: 0 }];

    let maxVal = fixedMax || 10;
    if (!fixedMax) {
      let peak = 10;
      for (const p of pts) {
        peak = Math.max(peak, Number(p[seriesA.key]) || 0, Number(p[seriesB.key]) || 0);
      }
      maxVal = Math.ceil((peak * 1.2) / 10) * 10;
    }

    // Horizontal grid lines
    for (let i = 0; i <= 4; i++) {
      const ratio = i / 4;
      const y = padT + plotH * ratio;
      svg.appendChild(svgEl("line", { x1: padL, y1: y, x2: W - padR, y2: y, class: "chart-grid-line" }));
      const labelVal = Math.round(maxVal * (1 - ratio));
      const txt = svgEl("text", { x: padL - 6, y: y + 3, "text-anchor": "end", class: "chart-axis-text" });
      txt.textContent = `${labelVal}${unitLabel}`;
      svg.appendChild(txt);
    }

    const buildCoords = (key) =>
      pts.map((p, idx) => {
        const x = padL + (pts.length > 1 ? (idx / (pts.length - 1)) * plotW : plotW);
        const val = Math.max(0, Math.min(maxVal, Number(p[key]) || 0));
        const y = padT + plotH - (val / maxVal) * plotH;
        return [x.toFixed(1), y.toFixed(1)];
      });

    const coordsA = buildCoords(seriesA.key);
    const coordsB = buildCoords(seriesB.key);

    if (coordsA.length >= 2) {
      const lineD = coordsA.map((c, i) => `${i === 0 ? "M" : "L"}${c[0]},${c[1]}`).join(" ");
      const areaD = `${lineD} L${coordsA[coordsA.length - 1][0]},${(padT + plotH).toFixed(1)} L${coordsA[0][0]},${(padT + plotH).toFixed(1)} Z`;
      svg.appendChild(svgEl("path", { d: areaD, class: seriesA.areaClass }));
      svg.appendChild(svgEl("path", { d: lineD, class: seriesA.lineClass }));
    }
    if (coordsB.length >= 2) {
      const lineD = coordsB.map((c, i) => `${i === 0 ? "M" : "L"}${c[0]},${c[1]}`).join(" ");
      svg.appendChild(svgEl("path", { d: lineD, class: seriesB.lineClass }));
    }

    // X-axis start/mid/end time labels
    const xIndices = pts.length > 2 ? [0, Math.floor(pts.length / 2), pts.length - 1] : [pts.length - 1];
    for (const idx of xIndices) {
      const x = padL + (pts.length > 1 ? (idx / (pts.length - 1)) * plotW : plotW / 2);
      const t = svgEl("text", { x: x.toFixed(1), y: H - 6, "text-anchor": idx === 0 ? "start" : idx === pts.length - 1 ? "end" : "middle", class: "chart-axis-text" });
      t.textContent = pts[idx].t || "";
      svg.appendChild(t);
    }

    container.appendChild(svg);
  }

  function renderMetrics(data) {
    state.latest = data;
    const host = data.host || {};
    const fast = data.fast || {};
    const cpu = fast.cpu || {};
    const mem = fast.memory || {};
    const net = fast.network || {};
    const disks = data.disks || [];
    const docker = data.docker || {};
    const health = data.health || {};
    const viewer = data.viewer || {};

    el("host-title").textContent = `${host.hostname || "Mac"} · 서버 모니터`;
    const coreText = host.p_cores && host.e_cores
      ? `${host.cpu_cores}코어 (P${host.p_cores}+E${host.e_cores})`
      : `${host.cpu_cores || 0}코어`;
    el("host-meta").textContent = `${host.cpu_brand || "Apple Silicon"} · ${coreText} · ${fmtBytes(host.ram_total_bytes)} · ${host.os_version || "macOS"} · 가동 ${fmtUptime(fast.uptime_sec)}`;
    el("viewer-pill").textContent = viewer.mode === "localhost" ? "로컬 Mac 관리자" : `SSO 관리자 (${viewer.username || "admin"})`;

    // 1. CPU KPI
    const cpuPct = Number(cpu.total_pct || 0);
    el("kpi-cpu-val").textContent = `${cpuPct.toFixed(1)}%`;
    setMeter(el("bar-cpu"), cpuPct, cpuPct >= 85 ? "meter-rose" : cpuPct >= 65 ? "meter-amber" : "meter-cyan");
    setBadge(el("kpi-cpu-badge"), cpuPct >= 85 ? "높음" : cpuPct >= 65 ? "주의" : "정상", cpuPct >= 85 ? "crit" : cpuPct >= 65 ? "warn" : "ok");
    el("kpi-cpu-sub").textContent = `User ${cpu.user_pct || 0}% · Sys ${cpu.sys_pct || 0}% · Load ${cpu.load_1 || 0} / ${cpu.load_5 || 0} / ${cpu.load_15 || 0}`;

    // 2. RAM KPI
    const ramPct = Number(mem.used_pct || 0);
    el("kpi-ram-val").textContent = `${ramPct.toFixed(1)}%`;
    const pLevel = mem.pressure_level || "normal";
    setMeter(el("bar-ram"), ramPct, pLevel === "critical" ? "meter-rose" : pLevel === "warn" ? "meter-amber" : "meter-emerald");
    setBadge(
      el("kpi-ram-badge"),
      pLevel === "critical" ? "압박 위험" : pLevel === "warn" ? "압박 주의" : `여유 ${mem.pressure_free_pct ?? 0}%`,
      pLevel === "critical" ? "crit" : pLevel === "warn" ? "warn" : "ok"
    );
    el("kpi-ram-sub").textContent = `${fmtBytes(mem.used_bytes)} / ${fmtBytes(mem.total_bytes)} · 스왑 ${mem.swap_used_mb || 0} MB`;

    // 3. Disk KPI (Internal SSD)
    const primaryDisk = disks[0];
    const extDisk = disks[1];
    if (primaryDisk) {
      el("kpi-disk-val").textContent = `${fmtBytes(primaryDisk.avail_bytes)} 여유`;
      setMeter(
        el("bar-disk"),
        primaryDisk.used_pct,
        primaryDisk.level === "critical" ? "meter-rose" : primaryDisk.level === "warn" ? "meter-amber" : "meter-emerald"
      );
      setBadge(
        el("kpi-disk-badge"),
        primaryDisk.level === "critical" ? "용량 부족" : primaryDisk.level === "warn" ? `사용 ${primaryDisk.used_pct}%` : `사용 ${primaryDisk.used_pct}%`,
        primaryDisk.level === "critical" ? "crit" : primaryDisk.level === "warn" ? "warn" : "ok"
      );
      const extText = extDisk ? ` · 외장 ${fmtBytes(extDisk.avail_bytes)} 여유` : "";
      el("kpi-disk-sub").textContent = `내장 ${fmtBytes(primaryDisk.used_bytes)} / ${fmtBytes(primaryDisk.total_bytes)}${extText}`;
    }

    // 4. Net & Docker KPI
    el("kpi-net-val").textContent = `↓${fmtSpeed(net.rx_bps)} / ↑${fmtSpeed(net.tx_bps)}`;
    const runCnt = docker.running_count || 0;
    const totCnt = docker.total_count || 0;
    setBadge(
      el("kpi-docker-badge"),
      docker.available ? `Docker ${runCnt}/${totCnt}` : "Docker 꺼짐",
      docker.available && runCnt === totCnt && totCnt > 0 ? "ok" : "warn"
    );
    const dockerRamPct = mem.total_bytes ? Math.min(100, ((docker.total_mem_bytes || 0) / mem.total_bytes) * 100) : 0;
    setMeter(el("bar-docker-ram"), dockerRamPct, "meter-violet");
    const lat = health.latency || {};
    const gwMs = lat.gateway_ms != null ? `공유기 ${lat.gateway_ms}ms` : "";
    const cfMs = lat.cloudflare_ms != null ? `외부 ${lat.cloudflare_ms}ms` : "";
    el("kpi-net-sub").textContent = [net.lan_ip || net.interface, gwMs, cfMs, `컨테이너 RAM ${fmtBytes(docker.total_mem_bytes)}`].filter(Boolean).join(" · ");

    // Live SVG charts
    const hist = data.history || [];
    renderDualChart(
      el("chart-cpu-ram"),
      hist,
      { key: "cpu", lineClass: "line-cpu", areaClass: "area-cpu" },
      { key: "ram", lineClass: "line-ram" },
      100,
      "%"
    );
    renderDualChart(
      el("chart-network"),
      hist,
      { key: "rx_kbps", lineClass: "line-rx", areaClass: "area-rx" },
      { key: "tx_kbps", lineClass: "line-tx" },
      0,
      "K"
    );

    // Memory details
    setBadge(
      el("mem-pressure-pill"),
      `메모리 여유 ${mem.pressure_free_pct ?? 0}%`,
      pLevel === "critical" ? "crit" : pLevel === "warn" ? "warn" : "ok"
    );
    const memBox = el("mem-detail-grid");
    memBox.textContent = "";
    const memPairs = [
      ["앱 메모리", fmtBytes(mem.app_bytes)],
      ["와이어드 (커널)", fmtBytes(mem.wired_bytes)],
      ["압축 메모리", fmtBytes(mem.compressed_bytes)],
      ["캐시 (파일)", fmtBytes(mem.cached_bytes)],
      ["실제 가용", fmtBytes(mem.available_bytes)],
      ["스왑 사용 / 전체", `${mem.swap_used_mb || 0} / ${mem.swap_total_mb || 0} MB`],
    ];
    for (const [k, v] of memPairs) {
      const item = createEl("div", "kv-item");
      item.appendChild(createEl("span", "kv-k", k));
      item.appendChild(createEl("strong", "kv-v", v));
      memBox.appendChild(item);
    }

    // Disks list
    el("docker-raw-pill").textContent = docker.docker_raw_bytes
      ? `Docker.raw ${fmtBytes(docker.docker_raw_bytes)}`
      : "Docker.raw -";
    const diskBox = el("disk-list");
    diskBox.textContent = "";
    for (const d of disks) {
      const card = createEl("div", "disk-item");
      const top = createEl("div", "disk-top");
      top.appendChild(createEl("span", "disk-name", d.label));
      const b = createEl("span", `badge badge-${d.level === "critical" ? "crit" : d.level === "warn" ? "warn" : "ok"}`, `${d.used_pct}%`);
      top.appendChild(b);
      card.appendChild(top);

      const pr = document.createElement("progress");
      pr.max = 100;
      pr.value = d.used_pct;
      pr.className = `meter ${d.level === "critical" ? "meter-rose" : d.level === "warn" ? "meter-amber" : "meter-emerald"}`;
      card.appendChild(pr);

      const meta = createEl("div", "disk-meta");
      meta.appendChild(createEl("span", "", `사용 ${fmtBytes(d.used_bytes)} / ${fmtBytes(d.total_bytes)}`));
      meta.appendChild(createEl("span", "", `여유 ${fmtBytes(d.avail_bytes)}`));
      card.appendChild(meta);
      diskBox.appendChild(card);
    }
    if (cpu.disk_io_summary) {
      diskBox.appendChild(createEl("div", "muted", `누적 디스크 I/O: ${cpu.disk_io_summary}`));
    }

    // Network details
    el("net-iface-pill").textContent = `${net.interface || "en0"} · ${net.lan_ip || "-"}`;
    const netBox = el("net-detail-grid");
    netBox.textContent = "";
    const netPairs = [
      ["실시간 수신 (RX)", fmtSpeed(net.rx_bps)],
      ["실시간 송신 (TX)", fmtSpeed(net.tx_bps)],
      ["누적 수신", fmtBytes(net.total_rx_bytes)],
      ["누적 송신", fmtBytes(net.total_tx_bytes)],
      ["공유기 Ping", lat.gateway_ms != null ? `${lat.gateway_ms} ms` : "-"],
      ["인터넷 Ping (1.1.1.1)", lat.cloudflare_ms != null ? `${lat.cloudflare_ms} ms` : "-"],
    ];
    for (const [k, v] of netPairs) {
      const item = createEl("div", "kv-item");
      item.appendChild(createEl("span", "kv-k", k));
      item.appendChild(createEl("strong", "kv-v", v));
      netBox.appendChild(item);
    }

    const tcpBox = el("tcp-state-row");
    tcpBox.textContent = "";
    const tcp = net.tcp_states || {};
    for (const [k, v] of Object.entries(tcp)) {
      tcpBox.appendChild(createEl("span", "tcp-chip", `${k}: ${v}`));
    }
    tcpBox.appendChild(createEl("span", "tcp-chip", `오류: ${net.ierrs || 0}/${net.oerrs || 0}`));

    // 7 HTTPS services health
    const svcs = health.services || [];
    const okCount = svcs.filter((s) => s.ok).length;
    el("svc-health-summary").textContent = svcs.length ? `${okCount}/${svcs.length} 정상 응답` : "점검 중...";
    const svcGrid = el("svc-health-grid");
    svcGrid.textContent = "";
    for (const s of svcs) {
      const tile = createEl("div", "svc-pill");
      const top = createEl("div", "svc-pill-top");
      top.appendChild(createEl("span", "", s.label));
      top.appendChild(createEl("span", `badge badge-${s.ok ? "ok" : "crit"}`, s.ok ? `${s.status}` : "ERR"));
      tile.appendChild(top);
      tile.appendChild(createEl("div", "svc-pill-sub", `${s.ms} ms · ${s.host}`));
      svcGrid.appendChild(tile);
    }

    // Docker DF
    const dfGrid = el("docker-df-grid");
    dfGrid.textContent = "";
    const dfTypeMap = {
      Images: "이미지 (Images)",
      Containers: "컨테이너 레이어",
      "Local Volumes": "로컬 볼륨 (데이터)",
      "Build Cache": "빌드 캐시",
    };
    for (const d of docker.disk || []) {
      const card = createEl("div", "df-card");
      card.appendChild(createEl("div", "df-type", dfTypeMap[d.type] || d.type));
      card.appendChild(createEl("div", "df-size", d.size || "0B"));
      card.appendChild(createEl("div", "df-sub", `전체 ${d.total_count} (활성 ${d.active}) · 정리 가능 ${d.reclaimable}`));
      dfGrid.appendChild(card);
    }

    // Docker containers table
    el("docker-total-sub").textContent = docker.available
      ? `실행 중 ${runCnt}개 / 전체 ${totCnt}개 · 합계 CPU ${(docker.total_cpu_pct || 0).toFixed(1)}% · 합계 RAM ${fmtBytes(docker.total_mem_bytes)}`
      : "Docker Desktop이 응답하지 않습니다.";
    renderDockerTable(docker.containers || []);

    // Top processes
    el("proc-summary").textContent = `프로세스 ${cpu.processes_total || 0}개 (실행 ${cpu.processes_running || 0}) · 스레드 ${cpu.threads_total || 0}개`;
    const pBody = el("proc-tbody");
    pBody.textContent = "";
    for (const p of fast.top_processes || []) {
      const tr = document.createElement("tr");
      tr.appendChild(createEl("td", "", p.pid));
      tr.appendChild(createEl("td", "c-name", p.name));
      tr.appendChild(createEl("td", "num", `${p.cpu_pct.toFixed(1)}%`));
      tr.appendChild(createEl("td", "num", `${p.mem_pct.toFixed(1)}%`));
      tr.appendChild(createEl("td", "num", `${p.rss_mb.toFixed(1)} MB`));
      pBody.appendChild(tr);
    }

    el("last-updated-text").textContent = `마지막 갱신: ${data.timestamp || "-"}`;
  }

  function renderDockerTable(containers) {
    const tbody = el("docker-tbody");
    tbody.textContent = "";
    const q = state.searchQuery.trim().toLowerCase();
    const filtered = q
      ? containers.filter((c) => c.name.toLowerCase().includes(q) || c.image.toLowerCase().includes(q))
      : containers;

    if (!filtered.length) {
      const tr = document.createElement("tr");
      const td = createEl("td", "empty-cell", "표시할 컨테이너가 없습니다.");
      td.colSpan = 8;
      tr.appendChild(td);
      tbody.appendChild(tr);
      return;
    }

    for (const c of filtered) {
      const tr = document.createElement("tr");

      const tdName = document.createElement("td");
      tdName.appendChild(createEl("span", "c-name", c.name));
      tdName.appendChild(createEl("span", "c-img", c.image));
      tr.appendChild(tdName);

      const tdStatus = document.createElement("td");
      tdStatus.appendChild(createEl("span", `badge badge-${c.running ? "ok" : "crit"}`, c.status || c.state));
      tr.appendChild(tdStatus);

      tr.appendChild(createEl("td", "num", `${Number(c.cpu_pct || 0).toFixed(2)}%`));

      const tdMem = createEl("td", "mem-cell");
      tdMem.appendChild(createEl("div", "mem-cell-text", `${c.mem_usage} (${Number(c.mem_pct || 0).toFixed(1)}%)`));
      const pr = document.createElement("progress");
      pr.max = 100;
      pr.value = Math.min(100, Number(c.mem_pct || 0));
      pr.className = `meter ${c.mem_pct >= 85 ? "meter-rose" : c.mem_pct >= 65 ? "meter-amber" : "meter-cyan"}`;
      tdMem.appendChild(pr);
      tr.appendChild(tdMem);

      tr.appendChild(createEl("td", "num", c.net_io || "-"));
      tr.appendChild(createEl("td", "num", c.block_io || "-"));
      tr.appendChild(createEl("td", "num", c.pids || 0));

      const tdAct = createEl("td", "actions-col");
      const wrap = createEl("div", "action-btns");
      const btnLog = createEl("button", "btn btn-ghost btn-xs", "로그");
      btnLog.type = "button";
      btnLog.dataset.action = "logs";
      btnLog.dataset.container = c.name;

      const btnRestart = createEl("button", "btn btn-warn btn-xs", "재시작");
      btnRestart.type = "button";
      btnRestart.dataset.action = "restart";
      btnRestart.dataset.container = c.name;

      wrap.appendChild(btnLog);
      wrap.appendChild(btnRestart);
      tdAct.appendChild(wrap);
      tr.appendChild(tdAct);

      tbody.appendChild(tr);
    }
  }

  async function fetchMetrics() {
    try {
      const res = await fetch("api/metrics", {
        headers: { "X-Requested-With": "fetch" },
      });
      if (res.status === 401) {
        window.location.href = "https://auth.yhlee.cloud/?next=/monitor/";
        return;
      }
      if (!res.ok) {
        showToast(`지표 조회 실패 (HTTP ${res.status})`);
        return;
      }
      const data = await res.json();
      renderMetrics(data);
    } catch (_) {
      showToast("서버 연결이 잠시 끊겼습니다.");
    }
  }

  async function postAction(path, bodyObj) {
    const res = await fetch(path, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Requested-With": "fetch",
      },
      body: JSON.stringify(bodyObj || {}),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.error || data.message || `요청 실패 (HTTP ${res.status})`);
    }
    return data;
  }

  function openModal(id) {
    el(id).classList.remove("hidden");
  }

  function closeModal(id) {
    el(id).classList.add("hidden");
  }

  function askConfirm(title, message, onConfirm) {
    el("confirm-title").textContent = title;
    el("confirm-message").textContent = message;
    state.pendingConfirm = onConfirm;
    openModal("confirm-modal");
  }

  async function openLogsModal(containerName) {
    state.activeLogContainer = containerName;
    el("logs-modal-title").textContent = `컨테이너 로그 · ${containerName}`;
    el("logs-content").textContent = "로그를 불러오는 중...";
    openModal("logs-modal");
    await reloadActiveLogs();
  }

  async function reloadActiveLogs() {
    if (!state.activeLogContainer) return;
    const tail = el("logs-tail-select").value || "150";
    try {
      const qs = new URLSearchParams({ container: state.activeLogContainer, tail });
      const res = await fetch(`api/docker/logs?${qs.toString()}`, {
        headers: { "X-Requested-With": "fetch" },
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        el("logs-content").textContent = data.error || `로그 조회 실패 (HTTP ${res.status})`;
        return;
      }
      const pre = el("logs-content");
      pre.textContent = data.logs || "(로그 없음)";
      pre.scrollTop = pre.scrollHeight;
    } catch (err) {
      el("logs-content").textContent = `오류: ${err.message}`;
    }
  }

  function startPolling() {
    clearInterval(state.timerId);
    state.timerId = setInterval(() => {
      if (!state.paused) fetchMetrics();
    }, 2500);
  }

  function bindEvents() {
    el("btn-pause").addEventListener("click", () => {
      state.paused = !state.paused;
      el("btn-pause").textContent = state.paused ? "재개" : "일시정지";
      const pill = el("live-pill");
      pill.className = state.paused ? "pill pill-paused" : "pill pill-live";
      el("live-status-text").textContent = state.paused ? "일시정지됨" : "LIVE · 2초 갱신";
      if (!state.paused) fetchMetrics();
    });

    el("btn-refresh").addEventListener("click", async () => {
      try {
        await postAction("api/refresh", {});
        await fetchMetrics();
        showToast("최신 시스템 지표를 갱신했습니다.");
      } catch (err) {
        showToast(err.message);
      }
    });

    el("container-search").addEventListener("input", (ev) => {
      state.searchQuery = ev.target.value || "";
      if (state.latest && state.latest.docker) {
        renderDockerTable(state.latest.docker.containers || []);
      }
    });

    el("docker-tbody").addEventListener("click", (ev) => {
      const btn = ev.target.closest("button[data-action]");
      if (!btn) return;
      const action = btn.dataset.action;
      const name = btn.dataset.container;
      if (!name) return;
      if (action === "logs") {
        openLogsModal(name);
      } else if (action === "restart") {
        const extra = name === "caddy" || name === "auth-sso"
          ? "\n주의: 핵심 프록시/인증 컨테이너이므로 재시작 중 몇 초간 접속이 끊길 수 있습니다."
          : "";
        askConfirm(
          `컨테이너 재시작 (${name})`,
          `'${name}' 컨테이너를 지금 재시작할까요?${extra}`,
          async () => {
            showToast(`${name} 재시작 요청 중...`);
            const res = await postAction("api/docker/restart", { container: name });
            showToast(res.message || `${name} 재시작 완료`);
            setTimeout(fetchMetrics, 1200);
          }
        );
      }
    });

    el("btn-prune-builder").addEventListener("click", () => {
      askConfirm(
        "Docker 빌드 캐시 정리",
        "Docker BuildKit 미사용 빌드 캐시를 전부 정리(docker builder prune -af)하여 내장 SSD 여유 공간을 확보할까요?\n실행 중인 컨테이너와 데이터 볼륨에는 영향이 없습니다.",
        async () => {
          showToast("빌드 캐시 정리 중...");
          const res = await postAction("api/docker/prune-builder", {});
          showToast(res.message || "빌드 캐시 정리 완료");
          setTimeout(fetchMetrics, 1200);
        }
      );
    });

    el("btn-prune-images").addEventListener("click", () => {
      askConfirm(
        "미사용 Docker 이미지 정리",
        "어느 컨테이너에서도 쓰지 않는 Dangling 이미지(docker image prune -f)만 정리할까요?\n실행 중인 서비스와 데이터 볼륨은 그대로 유지됩니다.",
        async () => {
          showToast("미사용 이미지 정리 중...");
          const res = await postAction("api/docker/prune-images", {});
          showToast(res.message || "미사용 이미지 정리 완료");
          setTimeout(fetchMetrics, 1200);
        }
      );
    });

    el("btn-logs-reload").addEventListener("click", reloadActiveLogs);
    el("logs-tail-select").addEventListener("change", reloadActiveLogs);

    el("btn-confirm-exec").addEventListener("click", async () => {
      const fn = state.pendingConfirm;
      state.pendingConfirm = null;
      closeModal("confirm-modal");
      if (!fn) return;
      try {
        await fn();
      } catch (err) {
        showToast(err.message || "작업 실행 중 오류가 발생했습니다.");
      }
    });

    document.addEventListener("click", (ev) => {
      const closer = ev.target.closest("[data-close-modal]");
      if (closer) closeModal(closer.dataset.closeModal);
    });

    document.addEventListener("keydown", (ev) => {
      if (ev.key === "Escape") {
        closeModal("logs-modal");
        closeModal("confirm-modal");
      }
    });
  }

  bindEvents();
  fetchMetrics();
  startPolling();
})();
