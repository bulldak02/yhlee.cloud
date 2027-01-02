const state = {
  user: null,
  entries: [],
  summary: null,
  dashboardFuelSummary: null,
  dashboardMaintSummary: null,
  dashboardRideSummary: null,
  taxSettings: { enabled: true, income_tax_rate: 3.3, emp_ins_rate: 0.8, ind_ins_rate: 0.8 },
  rideSessions: [],
  rearCameras: [],
  rideInitialized: false,
  activityLogs: [],
  activitySummary: null,
  activityInitialized: false,
  fuelLogs: [],
  fuelSummary: null,
  fuelInitialized: false,
  vehicleType: "motorcycle",
  activeView: "dashboard",
  calYear: new Date().getFullYear(),
  calMonth: new Date().getMonth() + 1,
};

const el = (id) => document.getElementById(id);
const fmtWon = (n) => `${Math.round(n || 0).toLocaleString("ko-KR")}원`;
const fmtCompactWon = (n) => {
  const val = Math.round(n || 0);
  if (Math.abs(val) >= 10000) {
    const man = (val / 10000).toFixed(1).replace(/\.0$/, "");
    return `${man}만`;
  }
  return val.toLocaleString("ko-KR");
};

function toIsoDate(d) {
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

function parseIsoDateLocal(iso) {
  if (!iso || !/^\d{4}-\d{2}-\d{2}$/.test(iso)) return null;
  const [y, m, d] = iso.split("-").map(Number);
  return new Date(y, m - 1, d);
}

function populateYearFilterOptions() {
  const sel = el("filter-year");
  if (!sel) return;
  const nowYear = new Date().getFullYear();
  sel.innerHTML = "";
  const placeholder = document.createElement("option");
  placeholder.value = "";
  placeholder.textContent = "연도별";
  sel.appendChild(placeholder);
  for (let y = nowYear + 1; y >= Math.min(2023, nowYear - 4); y--) {
    const opt = document.createElement("option");
    opt.value = String(y);
    opt.textContent = `${y}년`;
    sel.appendChild(opt);
  }
}

function ensureYearOption(year) {
  const sel = el("filter-year");
  if (!sel) return;
  const yStr = String(year);
  if (!Array.from(sel.options).some((o) => o.value === yStr)) {
    const opt = document.createElement("option");
    opt.value = yStr;
    opt.textContent = `${yStr}년`;
    sel.appendChild(opt);
  }
}

function applyDayFilter(dateObj) {
  const iso = toIsoDate(dateObj);
  el("filter-day").value = iso;
  el("filter-start").value = iso;
  el("filter-end").value = iso;
  el("filter-month").value = "";
  if (el("filter-year")) el("filter-year").value = "";

  const now = new Date();
  const todayIso = toIsoDate(now);
  const yest = new Date(now);
  yest.setDate(yest.getDate() - 1);
  const yesterdayIso = toIsoDate(yest);

  document.querySelectorAll("#dashboard-view .preset-btn").forEach((btn) => {
    const active =
      (iso === todayIso && btn.dataset.preset === "today") ||
      (iso === yesterdayIso && btn.dataset.preset === "yesterday");
    btn.classList.toggle("active", active);
  });
}

function applyMonthFilter(year, month) {
  const lastDay = new Date(year, month, 0).getDate();
  const ym = `${year}-${String(month).padStart(2, "0")}`;
  el("filter-month").value = ym;
  el("filter-day").value = "";
  if (el("filter-year")) el("filter-year").value = "";
  el("filter-start").value = `${ym}-01`;
  el("filter-end").value = `${ym}-${String(lastDay).padStart(2, "0")}`;
  document.querySelectorAll("#dashboard-view .preset-btn").forEach((btn) => {
    const now = new Date();
    const isCurrentMonth = year === now.getFullYear() && month === now.getMonth() + 1;
    btn.classList.toggle("active", isCurrentMonth && btn.dataset.preset === "month");
  });
}

function applyYearFilter(year) {
  const y = Number(year);
  if (!Number.isInteger(y) || y < 2000 || y > 2100) return;
  ensureYearOption(y);
  if (el("filter-year")) el("filter-year").value = String(y);
  el("filter-day").value = "";
  el("filter-month").value = "";
  el("filter-start").value = `${y}-01-01`;
  el("filter-end").value = `${y}-12-31`;
  const now = new Date();
  document.querySelectorAll("#dashboard-view .preset-btn").forEach((btn) => {
    btn.classList.toggle("active", y === now.getFullYear() && btn.dataset.preset === "year");
  });
}

function applyPreset(preset) {
  const now = new Date();

  if (preset === "today") {
    applyDayFilter(now);
    return;
  }
  if (preset === "yesterday") {
    const yest = new Date(now);
    yest.setDate(yest.getDate() - 1);
    applyDayFilter(yest);
    return;
  }
  if (preset === "year") {
    applyYearFilter(now.getFullYear());
    return;
  }

  let start = "";
  let end = toIsoDate(now);
  el("filter-day").value = "";
  if (el("filter-year")) el("filter-year").value = "";

  if (preset === "7d") {
    const d = new Date(now);
    d.setDate(d.getDate() - 6);
    start = toIsoDate(d);
    el("filter-month").value = "";
  } else if (preset === "month") {
    const ym = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
    const lastDay = new Date(now.getFullYear(), now.getMonth() + 1, 0).getDate();
    start = `${ym}-01`;
    end = `${ym}-${String(lastDay).padStart(2, "0")}`;
    el("filter-month").value = ym;
  } else {
    start = "";
    end = "";
    el("filter-month").value = "";
  }

  el("filter-start").value = start;
  el("filter-end").value = end;

  document.querySelectorAll("#dashboard-view .preset-btn").forEach((btn) => {
    btn.classList.toggle("active", btn.dataset.preset === preset);
  });
}

function buildQueryParams() {
  const params = new URLSearchParams();
  const start = el("filter-start").value;
  const end = el("filter-end").value;
  const platform = el("filter-platform").value;
  const search = el("filter-search").value.trim();

  if (start) params.set("start_date", start);
  if (end) params.set("end_date", end);
  if (platform) params.set("platform", platform);
  if (search) params.set("search", search);
  return params.toString();
}

async function fetchDashboard() {
  const qs = buildQueryParams();
  const suffix = qs ? `?${qs}` : "";

  const fuelParams = new URLSearchParams();
  const s = el("filter-start").value;
  const e = el("filter-end").value;
  if (s) fuelParams.set("start_date", s);
  if (e) fuelParams.set("end_date", e);
  const fuelQs = fuelParams.toString();
  const fuelSuffix = fuelQs ? `?${fuelQs}` : "";

  const [sumRes, listRes, fuelRes, maintRes, rideRes, taxRes] = await Promise.all([
    fetch(`/api/summary${suffix}`),
    fetch(`/api/earnings${suffix}`),
    fetch(`/api/fuel${fuelSuffix}`),
    fetch(`/api/maintenance${fuelSuffix}`),
    fetch(`/api/rides${fuelSuffix}`),
    fetch(`/api/tax/settings`),
  ]);

  if (!sumRes.ok || !listRes.ok) {
    showToast("데이터를 불러오지 못했습니다.");
    return;
  }

  state.summary = await sumRes.json();
  const listData = await listRes.json();
  state.entries = listData.items || [];
  if (fuelRes.ok) {
    const fuelData = await fuelRes.json();
    state.dashboardFuelSummary = fuelData.summary || null;
    if (fuelData.vehicle_type) {
      state.vehicleType = fuelData.vehicle_type;
      applyVehicleTypeUi();
    }
  } else {
    state.dashboardFuelSummary = null;
  }
  if (maintRes.ok) {
    const maintData = await maintRes.json();
    state.dashboardMaintSummary = maintData.summary || null;
  } else {
    state.dashboardMaintSummary = null;
  }
  if (rideRes.ok) {
    const rideData = await rideRes.json();
    state.dashboardRideSummary = rideData.summary || null;
  } else {
    state.dashboardRideSummary = null;
  }
  if (taxRes.ok) {
    state.taxSettings = await taxRes.json();
  }

  renderSummary();
  renderTable();
  if (state.activeView === "calendar") {
    fetchCalendarMonth();
  }
}

function switchView(view) {
  state.activeView = view;
  el("dashboard-view").classList.toggle("hidden", view !== "dashboard");
  el("calendar-view").classList.toggle("hidden", view !== "calendar");
  el("fuel-view").classList.toggle("hidden", view !== "fuel");
  el("maintenance-view").classList.toggle("hidden", view !== "maintenance");
  el("ride-view")?.classList.toggle("hidden", view !== "ride");
  el("activity-view")?.classList.toggle("hidden", view !== "activity");
  el("tab-dashboard").classList.toggle("active", view === "dashboard");
  el("tab-calendar").classList.toggle("active", view === "calendar");
  el("tab-fuel").classList.toggle("active", view === "fuel");
  el("tab-maintenance").classList.toggle("active", view === "maintenance");
  el("tab-ride")?.classList.toggle("active", view === "ride");
  el("tab-activity")?.classList.toggle("active", view === "activity");
  if (view === "calendar") {
    fetchCalendarMonth();
  } else if (view === "fuel") {
    if (!state.fuelInitialized) {
      state.fuelInitialized = true;
      setFuelMonthPreset();
    }
    fetchFuelLogs();
  } else if (view === "maintenance") {
    if (!state.maintInitialized) {
      state.maintInitialized = true;
      el("maint-start").value = "";
      el("maint-end").value = "";
    }
    fetchMaintenanceLogs();
  } else if (view === "ride") {
    if (!state.rideInitialized) {
      state.rideInitialized = true;
      el("ride-start").value = "";
      el("ride-end").value = "";
    }
    fetchRideAndCameras();
  } else if (view === "activity") {
    if (!state.activityInitialized) {
      state.activityInitialized = true;
      applyActivityPreset("7d");
    } else {
      fetchActivityLogs();
    }
  }
}

async function fetchCalendarMonth() {
  const y = state.calYear;
  const m = state.calMonth;
  const lastDay = new Date(y, m, 0).getDate();
  const start = `${y}-${String(m).padStart(2, "0")}-01`;
  const end = `${y}-${String(m).padStart(2, "0")}-${String(lastDay).padStart(2, "0")}`;

  el("cal-month-title").textContent = `${y}년 ${m}월`;

  const [res, fuelRes, maintRes] = await Promise.all([
    fetch(`/api/earnings?start_date=${start}&end_date=${end}`),
    fetch(`/api/fuel?start_date=${start}&end_date=${end}`),
    fetch(`/api/maintenance?start_date=${start}&end_date=${end}`),
  ]);
  if (!res.ok) {
    showToast("달력 데이터를 불러오지 못했습니다.");
    return;
  }
  const data = await res.json();
  const fuelData = fuelRes.ok ? await fuelRes.json() : { items: [] };
  const maintData = maintRes.ok ? await maintRes.json() : { logs: [] };
  renderCalendarGrid(y, m, lastDay, data.items || [], fuelData.items || [], maintData.logs || []);
}

function renderCalendarGrid(year, month, lastDay, items, fuelItems = [], maintItems = []) {
  const byDate = {};
  let totalNet = 0;
  let totalCount = 0;
  let totalFuelCost = 0;
  let totalMaintCost = 0;

  for (const e of items) {
    if (!byDate[e.work_date]) {
      byDate[e.work_date] = { net: 0, count: 0, baeminNet: 0, baeminCount: 0, coupangNet: 0, coupangCount: 0, fuelCost: 0, fuelCount: 0, maintCost: 0, maintCount: 0 };
    }
    const d = byDate[e.work_date];
    d.net += e.net_pay;
    d.count += e.delivery_count;
    if (e.platform === "baemin") {
      d.baeminNet += e.net_pay;
      d.baeminCount += e.delivery_count;
    } else {
      d.coupangNet += e.net_pay;
      d.coupangCount += e.delivery_count;
    }
    totalNet += e.net_pay;
    totalCount += e.delivery_count;
  }

  for (const f of fuelItems) {
    if (!byDate[f.fuel_date]) {
      byDate[f.fuel_date] = { net: 0, count: 0, baeminNet: 0, baeminCount: 0, coupangNet: 0, coupangCount: 0, fuelCost: 0, fuelCount: 0, maintCost: 0, maintCount: 0 };
    }
    const d = byDate[f.fuel_date];
    d.fuelCost += f.total_cost || 0;
    d.fuelCount += 1;
    d.net -= f.total_cost || 0;
    totalFuelCost += f.total_cost || 0;
    totalNet -= f.total_cost || 0;
  }

  for (const mt of maintItems) {
    if (!byDate[mt.service_date]) {
      byDate[mt.service_date] = { net: 0, count: 0, baeminNet: 0, baeminCount: 0, coupangNet: 0, coupangCount: 0, fuelCost: 0, fuelCount: 0, maintCost: 0, maintCount: 0 };
    }
    const d = byDate[mt.service_date];
    d.maintCost += mt.cost || 0;
    d.maintCount += 1;
    d.net -= mt.cost || 0;
    totalMaintCost += mt.cost || 0;
    totalNet -= mt.cost || 0;
  }

  const workDays = Object.values(byDate).filter(
    (d) => d.count > 0 || d.baeminNet !== 0 || d.coupangNet !== 0
  ).length;
  el("cal-total-net").textContent = fmtWon(totalNet);
  el("cal-total-fuel").textContent =
    totalMaintCost > 0
      ? `-${fmtWon(totalFuelCost + totalMaintCost)} (주유 ${fmtWon(totalFuelCost)} · 정비 ${fmtWon(totalMaintCost)})`
      : `-${fmtWon(totalFuelCost)}`;
  el("cal-total-count").textContent = `${totalCount.toLocaleString("ko-KR")}건`;
  el("cal-work-days").textContent = `${workDays}일`;
  el("cal-daily-avg").textContent = fmtWon(workDays > 0 ? Math.round(totalNet / workDays) : 0);

  const firstWeekday = new Date(year, month - 1, 1).getDay();
  const todayIso = toIsoDate(new Date());
  const cells = [];

  for (let i = 0; i < firstWeekday; i++) {
    cells.push(`<div class="cal-day empty"></div>`);
  }

  for (let day = 1; day <= lastDay; day++) {
    const dateStr = `${year}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
    const weekday = (firstWeekday + day - 1) % 7;
    const cls = ["cal-day"];
    if (weekday === 0) cls.push("sun");
    if (weekday === 6) cls.push("sat");
    if (dateStr === todayIso) cls.push("today");

    const info = byDate[dateStr];
    if (!info) {
      cells.push(`
        <div class="${cls.join(" ")}" data-date="${dateStr}">
          <div class="cal-day-top"><span class="cal-day-num">${day}</span></div>
        </div>
      `);
      continue;
    }

    const lines = [];
    if (info.baeminNet !== 0 || info.baeminCount > 0) {
      lines.push(`<div class="cal-plat-line"><i class="dot baemin"></i>${info.baeminCount}건 · ${fmtWon(info.baeminNet)}</div>`);
    }
    if (info.coupangNet !== 0 || info.coupangCount > 0) {
      lines.push(`<div class="cal-plat-line"><i class="dot coupang"></i>${info.coupangCount}건 · ${fmtWon(info.coupangNet)}</div>`);
    }
    if (info.fuelCost > 0) {
      lines.push(`<div class="cal-plat-line text-negative"><i class="dot" style="background:#ef4444"></i>주유 ${info.fuelCount}회 · -${fmtWon(info.fuelCost)}</div>`);
    }
    if (info.maintCost > 0) {
      lines.push(`<div class="cal-plat-line text-negative"><i class="dot" style="background:#f59e0b"></i>정비 ${info.maintCount}건 · -${fmtWon(info.maintCost)}</div>`);
    }

    cells.push(`
      <div class="${cls.join(" ")}" data-date="${dateStr}">
        <div class="cal-day-top">
          <span class="cal-day-num">${day}</span>
          <span class="cal-day-count">${info.count}건</span>
        </div>
        <div>
          <div class="cal-day-net">${fmtWon(info.net)}</div>
          <div class="cal-day-net-mobile">${fmtCompactWon(info.net)}</div>
          <div class="cal-day-platforms">${lines.join("")}</div>
        </div>
      </div>
    `);
  }

  el("calendar-grid").innerHTML = cells.join("");
}

window.openAddForDate = (dateStr) => {
  el("modal-title").textContent = `${dateStr} 수익 등록`;
  el("entry-id").value = "";
  el("entry-date").value = dateStr;
  el("entry-platform").value = "baemin";
  el("entry-count").value = 0;
  el("entry-minutes").value = 120;
  el("entry-base").value = 0;
  el("entry-promo").value = 0;
  el("entry-deduction").value = 0;
  el("entry-memo").value = "";
  el("entry-upsert").checked = true;
  el("entry-ocr-preview").classList.add("hidden");
  updateNetPreview();
  openModal("entry-modal");
};

function renderSummary() {
  const s = state.summary;
  if (!s) return;

  const fuelSum = state.dashboardFuelSummary || { total_cost: 0, total_liters: 0, avg_unit_price: 0, fill_count: 0 };
  const maintSum = state.dashboardMaintSummary || { total_cost: 0, service_count: 0 };
  const rideSum = state.dashboardRideSummary || { total_duration_sec: 0, total_distance_km: 0, total_wait_call_sec: 0, total_wait_cook_sec: 0 };
  const taxCfg = state.taxSettings || { enabled: true, income_tax_rate: 3.3, emp_ins_rate: 0.8, ind_ins_rate: 0.8 };
  const totalTaxRate = taxCfg.enabled
    ? Math.max(0, (taxCfg.income_tax_rate || 0) + (taxCfg.emp_ins_rate || 0) + (taxCfg.ind_ins_rate || 0))
    : 0;
  const estTax = s.total_net > 0 ? Math.round((s.total_net * totalTaxRate) / 100) : 0;
  const fuelCost = fuelSum.total_cost || 0;
  const maintCost = maintSum.total_cost || 0;
  const netReal = s.total_net - fuelCost - maintCost - estTax;

  if (el("kpi-net-title")) {
    el("kpi-net-title").textContent = taxCfg.enabled
      ? `총 순수익 (주유·정비·세금 ${totalTaxRate.toFixed(1)}% 차감)`
      : "총 순수익 (주유·정비 차감)";
  }
  el("kpi-total-net").textContent = fmtWon(netReal);
  const startVal = el("filter-start").value;
  const endVal = el("filter-end").value;
  const rangeLabel = startVal || endVal ? `${startVal || "처음"} ~ ${endVal || "현재"}` : "전체 기간";
  const deductParts = [];
  if (fuelCost > 0) deductParts.push(`주유 ${fmtWon(fuelCost)}`);
  if (maintCost > 0) deductParts.push(`정비 ${fmtWon(maintCost)}`);
  if (estTax > 0) deductParts.push(`세금·보험 ${fmtWon(estTax)}`);
  el("kpi-net-sub").textContent =
    deductParts.length > 0
      ? `배달 ${fmtWon(s.total_net)} - ${deductParts.join(" - ")}`
      : `${rangeLabel} 기준`;

  el("dash-fuel-cost").textContent = `-${fmtWon(fuelCost)}`;
  if (el("dash-maint-cost")) el("dash-maint-cost").textContent = `-${fmtWon(maintCost)}`;
  if (el("dash-tax-cost")) el("dash-tax-cost").textContent = taxCfg.enabled ? `-${fmtWon(estTax)}` : "미적용";
  el("dash-fuel-liters").textContent = `주유 ${fuelSum.fill_count || 0}회 · 정비 ${maintSum.service_count || 0}건`;
  if (el("dash-maint-count")) el("dash-maint-count").textContent = `${maintSum.service_count || 0}건`;
  if (el("dash-fuel-count")) el("dash-fuel-count").textContent = `${fuelSum.fill_count || 0}회`;
  if (el("dash-fuel-unit")) el("dash-fuel-unit").textContent = `${Math.round(fuelSum.avg_unit_price || 0).toLocaleString("ko-KR")}원/L`;
  el("kpi-total-deliveries").textContent = `${s.total_deliveries.toLocaleString("ko-KR")}건`;
  el("kpi-deliveries-sub").textContent = `배민 ${s.baemin.delivery_count}건 · 쿠팡 ${s.coupang.delivery_count}건`;
  el("kpi-avg-delivery").textContent = fmtWon(s.avg_per_delivery);

  const rideMins = Math.round((rideSum.total_duration_sec || 0) / 60);
  const totalWorkMins = Math.max(s.total_work_minutes || 0, rideMins);
  const hourly = totalWorkMins > 0 ? Math.round((s.total_net * 60) / totalWorkMins) : 0;
  el("kpi-hourly-rate").textContent = `${fmtWon(hourly)}/h`;

  const workHm = fmtDurationHM(totalWorkMins * 60);
  const distKm = Number(rideSum.total_distance_km || 0);
  const wonPerKm = distKm > 0.1 ? Math.round(s.total_net / distKm) : 0;
  el("kpi-work-hours").textContent =
    distKm > 0.1
      ? `운행 ${workHm} · ${distKm.toFixed(1)}km (${fmtWon(wonPerKm)}/km)`
      : `총 운행 ${workHm}`;

  const totalNetPositive = Math.max(0, s.baemin.total_net) + Math.max(0, s.coupang.total_net);
  const baeminShare = totalNetPositive > 0 ? Math.round((Math.max(0, s.baemin.total_net) / totalNetPositive) * 100) : 0;
  const coupangShare = totalNetPositive > 0 ? 100 - baeminShare : 0;

  el("baemin-share").textContent = `${baeminShare}%`;
  el("baemin-net").textContent = fmtWon(s.baemin.total_net);
  el("baemin-count").textContent = `${s.baemin.delivery_count}건`;
  el("baemin-avg").textContent = fmtWon(s.baemin.avg_per_delivery);
  el("baemin-hourly").textContent = `${fmtWon(s.baemin.hourly_rate)}/h`;
  el("baemin-base").textContent = fmtWon(s.baemin.total_base);
  el("baemin-promo").textContent = `+${fmtWon(s.baemin.total_promo)}`;
  el("baemin-deduction").textContent = `-${fmtWon(s.baemin.total_deduction)}`;

  el("coupang-share").textContent = `${coupangShare}%`;
  el("coupang-net").textContent = fmtWon(s.coupang.total_net);
  el("coupang-count").textContent = `${s.coupang.delivery_count}건`;
  el("coupang-avg").textContent = fmtWon(s.coupang.avg_per_delivery);
  el("coupang-hourly").textContent = `${fmtWon(s.coupang.hourly_rate)}/h`;
  el("coupang-base").textContent = fmtWon(s.coupang.total_base);
  el("coupang-promo").textContent = `+${fmtWon(s.coupang.total_promo)}`;
  el("coupang-deduction").textContent = `-${fmtWon(s.coupang.total_deduction)}`;

  const goal = s.monthly_goal || 0;
  const pct = goal > 0 ? Math.min(100, Math.round((s.current_month_net / goal) * 100)) : 0;
  el("goal-progress-text").textContent = `${fmtWon(s.current_month_net)} / ${fmtWon(goal)} (${pct}%)`;
  el("goal-progress-bar").style.width = `${pct}%`;

  renderDailyChart(s.daily || []);
  renderDonutChart(s.baemin.total_net, s.coupang.total_net, baeminShare, coupangShare);
}

function renderDailyChart(daily) {
  const container = el("daily-chart-container");
  if (!daily.length) {
    container.innerHTML = `<p class="muted">표시할 일별 데이터가 없습니다. 상단 '샘플 데이터' 또는 '+ 수익 등록'을 눌러보세요.</p>`;
    return;
  }

  const recent = daily.slice(-14);
  const maxVal = Math.max(...recent.map((d) => Math.max(0, d.baemin_net) + Math.max(0, d.coupang_net)), 1);
  const width = 660;
  const height = 220;
  const padBottom = 30;
  const padTop = 16;
  const chartH = height - padBottom - padTop;
  const step = width / recent.length;
  const barW = Math.min(30, step * 0.58);

  const bars = recent
    .map((d, i) => {
      const bVal = Math.max(0, d.baemin_net);
      const cVal = Math.max(0, d.coupang_net);
      const bH = (bVal / maxVal) * chartH;
      const cH = (cVal / maxVal) * chartH;
      const x = i * step + (step - barW) / 2;
      const bY = padTop + chartH - bH;
      const cY = bY - cH;
      const safeDate = escapeHtml(d.work_date || "");
      const label = escapeHtml(String(d.work_date || "").slice(5));
      const title = `${safeDate} | 배민 ${fmtWon(d.baemin_net)} · 쿠팡 ${fmtWon(d.coupang_net)} (합계 ${fmtWon(d.total_net)})`;

      return `
        <g>
          <title>${title}</title>
          <rect x="${x}" y="${bY}" width="${barW}" height="${bH}" rx="3" fill="#2ac1bc"></rect>
          <rect x="${x}" y="${cY}" width="${barW}" height="${cH}" rx="3" fill="#3b82f6"></rect>
          <text x="${x + barW / 2}" y="${height - 10}" text-anchor="middle" fill="#94a3b8" font-size="11">${label}</text>
        </g>
      `;
    })
    .join("");

  const gridLines = [0.25, 0.5, 0.75]
    .map((ratio) => {
      const y = (padTop + chartH * (1 - ratio)).toFixed(1);
      return `<line x1="0" y1="${y}" x2="${width}" y2="${y}" stroke="rgba(148,163,184,0.08)" stroke-dasharray="4 4" />`;
    })
    .join("");

  container.innerHTML = `
    <svg viewBox="0 0 ${width} ${height}" width="100%" height="220" role="img" aria-label="일별 수익 차트">
      ${gridLines}
      <line x1="0" y1="${padTop + chartH}" x2="${width}" y2="${padTop + chartH}" stroke="rgba(148,163,184,0.22)" />
      ${bars}
    </svg>
  `;
}

function renderDonutChart(baeminNet, coupangNet, baeminShare, coupangShare) {
  const container = el("donut-chart-container");
  const total = Math.max(0, baeminNet) + Math.max(0, coupangNet);
  if (total <= 0) {
    container.innerHTML = `<p class="muted">수익 데이터가 없습니다.</p>`;
    return;
  }

  const r = 64;
  const c = 2 * Math.PI * r;
  const bLen = (baeminShare / 100) * c;
  const cLen = c - bLen;

  container.innerHTML = `
    <svg width="170" height="170" viewBox="0 0 170 170">
      <circle cx="85" cy="85" r="${r}" fill="none" stroke="#1e293b" stroke-width="22" />
      <circle cx="85" cy="85" r="${r}" fill="none" stroke="#2ac1bc" stroke-width="22"
        stroke-dasharray="${bLen} ${c}" transform="rotate(-90 85 85)" />
      <circle cx="85" cy="85" r="${r}" fill="none" stroke="#3b82f6" stroke-width="22"
        stroke-dasharray="${cLen} ${c}" stroke-dashoffset="-${bLen}" transform="rotate(-90 85 85)" />
      <text x="85" y="81" text-anchor="middle" fill="#f1f5f9" font-size="13" font-weight="700">총 합계</text>
      <text x="85" y="100" text-anchor="middle" fill="#94a3b8" font-size="11">${fmtWon(total)}</text>
    </svg>
    <div class="legend">
      <span><i class="dot baemin"></i>배민 ${baeminShare}%</span>
      <span><i class="dot coupang"></i>쿠팡 ${coupangShare}%</span>
    </div>
  `;
}

function renderTable() {
  const tbody = el("earnings-tbody");
  el("table-count").textContent = `총 ${state.entries.length}건`;

  if (!state.entries.length) {
    tbody.innerHTML = `<tr><td colspan="10" class="empty-cell">조건에 맞는 수익 내역이 없습니다.</td></tr>`;
    return;
  }

  tbody.innerHTML = state.entries
    .map((e) => {
      const badge =
        e.platform === "baemin"
          ? `<span class="platform-pill baemin">배민커넥트</span>`
          : `<span class="platform-pill coupang">쿠팡이츠</span>`;
      const h = Math.floor(e.work_minutes / 60);
      const m = e.work_minutes % 60;
      return `
        <tr>
          <td>${escapeHtml(e.work_date)}</td>
          <td>${badge}</td>
          <td class="num">${e.delivery_count}건</td>
          <td class="num">${fmtWon(e.base_pay)}</td>
          <td class="num text-positive">+${fmtWon(e.promo_pay)}</td>
          <td class="num text-negative">-${fmtWon(e.deduction)}</td>
          <td class="num"><strong>${fmtWon(e.net_pay)}</strong></td>
          <td class="num">${h}시간 ${m}분</td>
          <td>${escapeHtml(e.memo || "-")}</td>
          <td class="actions-col">
            <button type="button" class="btn btn-sm btn-ghost" data-action="edit" data-id="${e.id}">수정</button>
            <button type="button" class="btn btn-sm btn-ghost text-negative" data-action="delete" data-id="${e.id}">삭제</button>
          </td>
        </tr>
      `;
    })
    .join("");
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function updateNetPreview() {
  const base = Number(el("entry-base").value) || 0;
  const promo = Number(el("entry-promo").value) || 0;
  const ded = Number(el("entry-deduction").value) || 0;
  el("entry-net-preview").value = fmtWon(base + promo - ded);
}

function openModal(id) {
  el(id).classList.remove("hidden");
}

function closeModal(id) {
  el(id).classList.add("hidden");
  if (id === "ocr-modal") {
    stopOcrCamera();
  }
}

let ocrStream = null;
let ocrGeminiEnabled = false;
let ocrRotateDeg = 0;

async function loadOcrConfig() {
  try {
    const res = await fetch("/api/ocr/config");
    if (!res.ok) return;
    const data = await res.json();
    ocrGeminiEnabled = Boolean(data.gemini_configured);
    const badge = el("ocr-engine-badge");
    badge.textContent = ocrGeminiEnabled ? "AI 비전 (Gemini) 활성" : "로컬 OCR (Tesseract)";
    badge.classList.toggle("text-positive", ocrGeminiEnabled);
    el("gemini-key-input").disabled = Boolean(data.env_managed);
    el("btn-save-gemini-key").classList.toggle("hidden", Boolean(data.env_managed));
    if (ocrGeminiEnabled && !el("gemini-key-input").value) {
      el("gemini-key-input").placeholder = "Gemini API 키 저장됨 (변경 시 새 키 입력)";
    }
  } catch (_) {}
}

async function startOcrCamera() {
  const video = el("ocr-video");
  const errBox = el("ocr-camera-error");
  errBox.classList.add("hidden");
  video.classList.remove("hidden");

  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    video.classList.add("hidden");
    errBox.textContent = "이 브라우저는 웹캠 API를 지원하지 않습니다. 아래 '사진 파일 업로드'를 이용해 주세요.";
    errBox.classList.remove("hidden");
    return;
  }

  try {
    ocrStream = await navigator.mediaDevices.getUserMedia({
      video: { width: { ideal: 1280 }, height: { ideal: 720 } },
      audio: false,
    });
    video.srcObject = ocrStream;
  } catch (err) {
    try {
      ocrStream = await navigator.mediaDevices.getUserMedia({ video: true, audio: false });
      video.srcObject = ocrStream;
    } catch (err2) {
      video.classList.add("hidden");
      errBox.textContent = `웹캠을 사용할 수 없습니다 (${err2.name || err.name}: ${err2.message || err.message}). 다른 프로그램(OBS/카메라 앱 등)이 C922를 사용 중인지 확인하거나 브라우저 주소창 왼쪽 아이콘에서 카메라 권한을 허용해 주세요.`;
      errBox.classList.remove("hidden");
    }
  }
}

function stopOcrCamera() {
  if (ocrStream) {
    ocrStream.getTracks().forEach((t) => t.stop());
    ocrStream = null;
  }
  el("ocr-video").srcObject = null;
}

function preprocessCanvasForOcr(canvas) {
  const ctx = canvas.getContext("2d");
  const img = ctx.getImageData(0, 0, canvas.width, canvas.height);
  const data = img.data;

  // Calculate average luminance to detect dark-mode phone screens
  let lumSum = 0;
  const pixelCount = data.length / 4;
  for (let i = 0; i < data.length; i += 4) {
    lumSum += 0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2];
  }
  const avgLum = lumSum / Math.max(1, pixelCount);
  const invert = avgLum < 120;

  // Grayscale + contrast stretch (+ invert if dark background)
  const contrast = 1.8;
  for (let i = 0; i < data.length; i += 4) {
    let gray = 0.299 * data[i] + 0.587 * data[i + 1] + 0.114 * data[i + 2];
    if (invert) gray = 255 - gray;
    gray = Math.min(255, Math.max(0, (gray - 128) * contrast + 128));
    data[i] = data[i + 1] = data[i + 2] = gray;
  }
  ctx.putImageData(img, 0, 0);
}

async function submitOcrImage(base64Data, pdfPasswordOverride = null) {
  showToast("파일에서 수익 정보를 인식 중입니다...");
  const pdfPassword =
    pdfPasswordOverride !== null
      ? pdfPasswordOverride
      : (el("ocr-pdf-password")?.value || "").trim();
  let res;
  let data;
  try {
    res = await fetch("/api/ocr/scan", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        image_base64: base64Data,
        pdf_password: pdfPassword || null,
      }),
    });
    const rawBody = await res.text();
    try {
      data = JSON.parse(rawBody);
    } catch (_) {
      showToast(`서버 응답 오류 (${res.status}): ${rawBody.slice(0, 80)}`);
      return;
    }
  } catch (err) {
    showToast(`네트워크 오류: ${err.message}`);
    return;
  }
  if (!res.ok) {
    if (data.password_required) {
      const pw = prompt("PDF에 암호가 걸려 있습니다. 비밀번호(예: 생년월일 6자리)를 입력하세요:");
      if (pw !== null && pw.trim() !== "") {
        if (el("ocr-pdf-password")) el("ocr-pdf-password").value = pw.trim();
        submitOcrImage(base64Data, pw.trim());
        return;
      }
    }
    showToast(data.error || `OCR 인식 실패 (${res.status})`);
    return;
  }

  el("ocr-raw-text").textContent = data.raw_text || "(인식된 텍스트 없음)";
  el("ocr-result-box").classList.remove("hidden");

  const entries = Array.isArray(data.entries) && data.entries.length ? data.entries : [{
    platform: null,
    work_date: toIsoDate(new Date()),
    delivery_count: 0,
    base_pay: 0,
    promo_pay: 0,
    deduction: 0,
    work_minutes: 0,
    memo: "[스캔] 확인 후 저장",
  }];

  closeModal("ocr-modal");

  if (entries.length > 1) {
    openOcrBatchModal(entries, data.raw_text || "", data.engine || "ocr");
    showToast(`${entries.length}건의 일별 내역이 인식되었습니다! 확인 후 일괄 저장하세요.`);
    return;
  }

  const first = entries[0];
  el("modal-title").textContent = "스캔 결과 확인 및 등록";
  el("entry-id").value = "";
  el("entry-date").value = first.work_date || toIsoDate(new Date());
  el("entry-platform").value = first.platform || "baemin";
  el("entry-count").value = first.delivery_count || 0;
  el("entry-minutes").value = first.work_minutes || 0;
  el("entry-base").value = first.base_pay || 0;
  el("entry-promo").value = first.promo_pay || 0;
  el("entry-deduction").value = first.deduction || 0;
  el("entry-memo").value = first.memo || "[스캔] 확인 후 저장";
  el("entry-upsert").checked = true;
  el("entry-ocr-raw").textContent = data.raw_text || "(인식된 텍스트 없음 - 카메라 초점/거리를 조정해 주세요)";
  el("entry-ocr-preview").classList.remove("hidden");
  updateNetPreview();
  openModal("entry-modal");
  showToast(data.raw_text ? "인식 완료! 숫자를 확인한 뒤 저장하세요." : "텍스트가 거의 인식되지 않았습니다. 밝기와 초점을 맞춰 다시 찍어보세요.");
}

function openOcrBatchModal(entries, rawText, engine) {
  const engineLabel =
    engine === "gemini"
      ? "Gemini AI 비전"
      : engine === "pdf-text"
      ? "명세서 PDF 정밀 추출"
      : "Tesseract OCR";
  el("ocr-batch-summary").textContent = `[${engineLabel}] 총 ${entries.length}건이 인식되었습니다. 저장할 날짜를 선택하세요.`;
  el("ocr-batch-raw").textContent = rawText || "(요약 없음)";
  el("ocr-batch-check-all").checked = true;
  const tbody = el("ocr-batch-tbody");
  tbody.innerHTML = entries
    .map((item, idx) => {
      const plat = item.platform || "coupang";
      return `
        <tr data-batch-row="${idx}">
          <td><input type="checkbox" class="batch-check" checked /></td>
          <td><input type="date" class="batch-date batch-input-md" value="${escapeHtml(item.work_date || toIsoDate(new Date()))}" /></td>
          <td>
            <select class="batch-platform">
              <option value="coupang" ${plat === "coupang" ? "selected" : ""}>쿠팡이츠</option>
              <option value="baemin" ${plat === "baemin" ? "selected" : ""}>배민커넥트</option>
            </select>
          </td>
          <td class="num"><input type="number" class="batch-count batch-input-sm" min="0" value="${item.delivery_count || 0}" /></td>
          <td class="num"><input type="number" class="batch-base batch-input-md" value="${item.base_pay || 0}" /></td>
          <td class="num"><input type="number" class="batch-promo batch-input-sm" value="${item.promo_pay || 0}" /></td>
          <td class="num"><input type="number" class="batch-deduction batch-input-sm" min="0" value="${item.deduction || 0}" /></td>
          <td><input type="text" class="batch-memo batch-input-md" value="${escapeHtml(item.memo || "[스캔]")}" /></td>
        </tr>
      `;
    })
    .join("");
  openModal("ocr-batch-modal");
}

window.openEditModal = (id) => {
  const entry = state.entries.find((item) => item.id === id);
  if (!entry) return;
  el("modal-title").textContent = "수익 내역 수정";
  el("entry-id").value = entry.id;
  el("entry-date").value = entry.work_date;
  el("entry-platform").value = entry.platform;
  el("entry-count").value = entry.delivery_count;
  el("entry-minutes").value = entry.work_minutes;
  el("entry-base").value = entry.base_pay;
  el("entry-promo").value = entry.promo_pay;
  el("entry-deduction").value = entry.deduction;
  el("entry-memo").value = entry.memo || "";
  updateNetPreview();
  openModal("entry-modal");
};

window.deleteEntry = async (id) => {
  if (!confirm("이 수익 내역을 삭제하시겠습니까?")) return;
  const res = await fetch(`/api/earnings/${id}`, {
    method: "DELETE",
    headers: { "X-Requested-With": "fetch" },
  });
  if (res.ok) {
    showToast("내역이 삭제되었습니다.");
    fetchDashboard();
  } else {
    showToast("삭제에 실패했습니다.");
  }
};

async function exportPdf(mode) {
  const prevView = state.activeView;
  if (mode === "calendar") {
    await switchViewAndWait("calendar");
  } else {
    await switchViewAndWait("dashboard");
  }

  const nowStr = new Date().toLocaleString("ko-KR");
  const userLabel = state.user ? `아이디: ${state.user.username}` : "";
  if (mode === "calendar") {
    el("print-title").textContent = `배달 수익 월간 달력 (${state.calYear}년 ${state.calMonth}월)`;
    el("print-meta").textContent = `${userLabel} · 출력일시: ${nowStr}`;
    setPrintPageOrientation("landscape");
  } else {
    const start = el("filter-start").value || "전체";
    const end = el("filter-end").value || "현재";
    el("print-title").textContent = "배달 수익 통합 대시보드 리포트";
    el("print-meta").textContent = `${userLabel} · 조회기간: ${start} ~ ${end} · 출력일시: ${nowStr}`;
    setPrintPageOrientation("portrait");
  }

  window.onafterprint = () => {
    setPrintPageOrientation("");
    if (prevView !== state.activeView) {
      switchView(prevView);
    }
    window.onafterprint = null;
  };
  window.print();
}

async function switchViewAndWait(view) {
  if (state.activeView !== view) {
    state.activeView = view;
    el("dashboard-view").classList.toggle("hidden", view !== "dashboard");
    el("calendar-view").classList.toggle("hidden", view !== "calendar");
    el("tab-dashboard").classList.toggle("active", view === "dashboard");
    el("tab-calendar").classList.toggle("active", view === "calendar");
  }
  if (view === "calendar") {
    await fetchCalendarMonth();
  } else {
    await fetchDashboard();
  }
}

function setPrintPageOrientation(orientation) {
  let styleEl = document.getElementById("dynamic-print-page");
  if (!orientation) {
    if (styleEl) styleEl.remove();
    return;
  }
  if (!styleEl) {
    styleEl = document.createElement("style");
    styleEl.id = "dynamic-print-page";
    document.head.appendChild(styleEl);
  }
  styleEl.textContent = `@media print { @page { size: A4 ${orientation}; margin: 10mm; } }`;
}

function showToast(msg) {
  const toast = el("toast");
  toast.textContent = msg;
  toast.classList.remove("hidden");
  clearTimeout(showToast._timer);
  showToast._timer = setTimeout(() => toast.classList.add("hidden"), 2800);
}

function bindEvents() {
  document.querySelectorAll("#dashboard-view .preset-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      applyPreset(btn.dataset.preset);
      fetchDashboard();
    });
  });

  ["filter-start", "filter-end", "filter-platform"].forEach((id) => {
    el(id).addEventListener("change", () => {
      document.querySelectorAll("#dashboard-view .preset-btn").forEach((b) => b.classList.remove("active"));
      if (id === "filter-start" || id === "filter-end") {
        el("filter-month").value = "";
        const s = el("filter-start").value;
        const e = el("filter-end").value;
        el("filter-day").value = s && s === e ? s : "";
        if (el("filter-year")) {
          const m = s && e && s.endsWith("-01-01") && e.endsWith("-12-31") && s.slice(0, 4) === e.slice(0, 4)
            ? s.slice(0, 4)
            : "";
          if (m) ensureYearOption(Number(m));
          el("filter-year").value = m;
        }
      }
      fetchDashboard();
    });
  });

  el("filter-day").addEventListener("change", () => {
    const d = parseIsoDateLocal(el("filter-day").value);
    if (!d) return;
    applyDayFilter(d);
    fetchDashboard();
  });

  el("dash-prev-day").addEventListener("click", () => {
    const base =
      parseIsoDateLocal(el("filter-day").value) ||
      (el("filter-start").value && el("filter-start").value === el("filter-end").value
        ? parseIsoDateLocal(el("filter-start").value)
        : null) ||
      new Date();
    base.setDate(base.getDate() - 1);
    applyDayFilter(base);
    fetchDashboard();
  });

  el("dash-next-day").addEventListener("click", () => {
    const base =
      parseIsoDateLocal(el("filter-day").value) ||
      (el("filter-start").value && el("filter-start").value === el("filter-end").value
        ? parseIsoDateLocal(el("filter-start").value)
        : null) ||
      new Date();
    base.setDate(base.getDate() + 1);
    applyDayFilter(base);
    fetchDashboard();
  });

  el("filter-month").addEventListener("change", () => {
    const val = el("filter-month").value;
    if (!val) return;
    const [y, m] = val.split("-").map(Number);
    if (y && m) {
      applyMonthFilter(y, m);
      fetchDashboard();
    }
  });

  el("dash-prev-month").addEventListener("click", () => {
    const val = el("filter-month").value;
    const now = new Date();
    let [y, m] = val ? val.split("-").map(Number) : [now.getFullYear(), now.getMonth() + 1];
    m -= 1;
    if (m < 1) {
      m = 12;
      y -= 1;
    }
    applyMonthFilter(y, m);
    fetchDashboard();
  });

  el("dash-next-month").addEventListener("click", () => {
    const val = el("filter-month").value;
    const now = new Date();
    let [y, m] = val ? val.split("-").map(Number) : [now.getFullYear(), now.getMonth() + 1];
    m += 1;
    if (m > 12) {
      m = 1;
      y += 1;
    }
    applyMonthFilter(y, m);
    fetchDashboard();
  });

  el("filter-year")?.addEventListener("change", () => {
    const y = Number(el("filter-year").value);
    if (!y) return;
    applyYearFilter(y);
    fetchDashboard();
  });

  el("dash-prev-year")?.addEventListener("click", () => {
    const cur = Number(el("filter-year").value) || new Date().getFullYear();
    applyYearFilter(cur - 1);
    fetchDashboard();
  });

  el("dash-next-year")?.addEventListener("click", () => {
    const cur = Number(el("filter-year").value);
    const nextY = cur ? cur + 1 : new Date().getFullYear();
    applyYearFilter(nextY);
    fetchDashboard();
  });

  el("btn-filter-apply").addEventListener("click", () => fetchDashboard());
  el("filter-search").addEventListener("focus", (ev) => {
    ev.target.removeAttribute("readonly");
  });
  el("filter-search").addEventListener("keydown", (ev) => {
    if (ev.key === "Enter") {
      ev.preventDefault();
      fetchDashboard();
    }
  });
  el("filter-search").addEventListener("input", () => fetchDashboard());

  const toolsMenu = el("tools-menu");
  if (toolsMenu) {
    toolsMenu.addEventListener("click", (ev) => {
      if (ev.target.closest(".dropdown-item")) {
        toolsMenu.removeAttribute("open");
      }
    });
    document.addEventListener("click", (ev) => {
      if (toolsMenu.hasAttribute("open") && !toolsMenu.contains(ev.target)) {
        toolsMenu.removeAttribute("open");
      }
    });
  }

  el("tab-dashboard").addEventListener("click", () => switchView("dashboard"));
  el("tab-calendar").addEventListener("click", () => switchView("calendar"));
  el("tab-fuel").addEventListener("click", () => switchView("fuel"));
  el("tab-maintenance").addEventListener("click", () => switchView("maintenance"));
  el("tab-ride")?.addEventListener("click", () => switchView("ride"));
  el("tab-activity")?.addEventListener("click", () => switchView("activity"));
  bindFuelEvents();
  bindMaintenanceEvents();
  bindActivityEvents();

  el("cal-prev").addEventListener("click", () => {
    state.calMonth -= 1;
    if (state.calMonth < 1) {
      state.calMonth = 12;
      state.calYear -= 1;
    }
    fetchCalendarMonth();
  });

  el("cal-next").addEventListener("click", () => {
    state.calMonth += 1;
    if (state.calMonth > 12) {
      state.calMonth = 1;
      state.calYear += 1;
    }
    fetchCalendarMonth();
  });

  el("cal-today").addEventListener("click", () => {
    const now = new Date();
    state.calYear = now.getFullYear();
    state.calMonth = now.getMonth() + 1;
    fetchCalendarMonth();
  });

  el("btn-add").addEventListener("click", () => {
    el("modal-title").textContent = "수익 등록";
    el("entry-id").value = "";
    el("entry-date").value = toIsoDate(new Date());
    el("entry-platform").value = "baemin";
    el("entry-count").value = 0;
    el("entry-minutes").value = 120;
    el("entry-base").value = 0;
    el("entry-promo").value = 0;
    el("entry-deduction").value = 0;
    el("entry-memo").value = "";
    el("entry-upsert").checked = false;
    el("entry-ocr-preview").classList.add("hidden");
    updateNetPreview();
    openModal("entry-modal");
  });

  el("btn-add-mission").addEventListener("click", () => {
    el("mission-date").value = el("filter-day").value || toIsoDate(new Date());
    el("mission-platform").value = "baemin";
    el("mission-amount").value = "";
    el("mission-title").value = "";
    openModal("mission-modal");
  });

  el("mission-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const work_date = el("mission-date").value;
    const platform = el("mission-platform").value;
    const amount = Number(el("mission-amount").value) || 0;
    const title = el("mission-title").value.trim();
    if (!work_date || amount <= 0) {
      showToast("달성 날짜와 미션보상금을 입력해 주세요.");
      return;
    }
    const res = await fetch("/api/earnings/mission", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify({ work_date, platform, amount, title }),
    });
    const data = await res.json().catch(() => ({}));
    if (res.ok) {
      closeModal("mission-modal");
      showToast(`🏆 미션보상금 +${amount.toLocaleString("ko-KR")}원을 합산했습니다.`);
      fetchDashboard();
      if (state.view === "calendar") fetchCalendarMonth();
    } else {
      showToast(data.error || "미션보상금 저장에 실패했습니다.");
    }
  });

  ["entry-base", "entry-promo", "entry-deduction"].forEach((id) => {
    el(id).addEventListener("input", updateNetPreview);
  });

  el("entry-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const id = el("entry-id").value;
    const payload = {
      work_date: el("entry-date").value,
      platform: el("entry-platform").value,
      delivery_count: Number(el("entry-count").value) || 0,
      base_pay: Number(el("entry-base").value) || 0,
      promo_pay: Number(el("entry-promo").value) || 0,
      deduction: Number(el("entry-deduction").value) || 0,
      work_minutes: Number(el("entry-minutes").value) || 0,
      memo: el("entry-memo").value.trim(),
      on_duplicate: !id && el("entry-upsert").checked ? "upsert" : "insert",
    };

    const res = await fetch(id ? `/api/earnings/${id}` : "/api/earnings", {
      method: id ? "PUT" : "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });

    if (res.ok) {
      closeModal("entry-modal");
      showToast(id ? "수익 내역이 수정되었습니다." : "수익 내역이 등록되었습니다.");
      fetchDashboard();
    } else {
      showToast("저장에 실패했습니다.");
    }
  });

  el("btn-edit-goal").addEventListener("click", async () => {
    const current = state.summary?.monthly_goal ?? 3000000;
    const input = prompt("이번 달 목표 순수익(원)을 입력하세요:", String(current));
    if (input === null) return;
    const val = Number(input.replace(/,/g, "").trim());
    if (Number.isNaN(val) || val < 0) {
      showToast("올바른 숫자를 입력해 주세요.");
      return;
    }
    const res = await fetch("/api/goal", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ monthly_goal: Math.round(val) }),
    });
    if (res.ok) {
      showToast("월간 목표가 업데이트되었습니다.");
      fetchDashboard();
    }
  });

  el("btn-seed").addEventListener("click", async () => {
    const res = await fetch("/api/seed", {
      method: "POST",
      headers: { "X-Requested-With": "fetch" },
    });
    if (res.ok) {
      const data = await res.json();
      showToast(`샘플 데이터 ${data.inserted}건이 추가되었습니다.`);
      fetchDashboard();
    }
  });

  el("btn-export-csv").addEventListener("click", () => {
    const qs = buildQueryParams();
    window.location.href = `/api/export/csv${qs ? `?${qs}` : ""}`;
  });

  el("btn-pdf-dashboard").addEventListener("click", () => exportPdf("dashboard"));
  el("btn-pdf-calendar").addEventListener("click", () => exportPdf("calendar"));

  el("btn-import-csv").addEventListener("click", () => openModal("csv-modal"));

  el("csv-file-input").addEventListener("change", async (ev) => {
    const file = ev.target.files?.[0];
    if (!file) return;
    el("csv-textarea").value = await file.text();
  });

  el("btn-submit-csv").addEventListener("click", async () => {
    const csv_text = el("csv-textarea").value.trim();
    if (!csv_text) {
      showToast("CSV 내용을 입력하거나 파일을 선택해 주세요.");
      return;
    }
    const res = await fetch("/api/import/csv", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ csv_text }),
    });
    const data = await res.json();
    if (res.ok) {
      closeModal("csv-modal");
      showToast(`가져오기 완료: ${data.imported}건 성공, ${data.skipped}건 건너뜀`);
      fetchDashboard();
    } else {
      showToast("CSV 가져오기에 실패했습니다.");
    }
  });

  document.querySelectorAll("[data-close-modal]").forEach((btn) => {
    btn.addEventListener("click", () => closeModal(btn.dataset.closeModal));
  });

  function renderApkCard(info, badgeId, metaId, notesId, linkId) {
    const badge = el(badgeId);
    const meta = el(metaId);
    const notes = el(notesId);
    const link = el(linkId);
    if (!info || !info.available) {
      badge.textContent = "APK 미준비";
      meta.textContent = "";
      notes.textContent = (info && info.notes) || "APK 파일이 준비되지 않았습니다.";
      link.classList.add("hidden");
      return;
    }
    link.classList.remove("hidden");
    const mb = ((info.size_bytes || 0) / (1024 * 1024)).toFixed(2);
    badge.textContent = `v${info.version || "최신"}`;
    meta.textContent = `${mb} MB · 업데이트 ${info.updated_at || "-"}`;
    notes.textContent = info.notes || "";
  }

  async function openAppDownloadModal() {
    el("apk-version-badge").textContent = "버전 확인 중...";
    el("apk-meta-info").textContent = "";
    el("apk-notes-text").textContent = "";
    el("apk-local-version-badge").textContent = "버전 확인 중...";
    el("apk-local-meta-info").textContent = "";
    el("apk-local-notes-text").textContent = "";
    openModal("app-download-modal");
    try {
      const res = await fetch("/api/app/info");
      if (!res.ok) {
        el("apk-version-badge").textContent = "조회 실패";
        el("apk-local-version-badge").textContent = "조회 실패";
        return;
      }
      const info = await res.json();
      renderApkCard(info.web || info, "apk-version-badge", "apk-meta-info", "apk-notes-text", "apk-download-link");
      renderApkCard(info.local, "apk-local-version-badge", "apk-local-meta-info", "apk-local-notes-text", "apk-local-download-link");
    } catch (_) {
      el("apk-version-badge").textContent = "연결 오류";
      el("apk-local-version-badge").textContent = "연결 오류";
    }
  }

  el("btn-app-download").addEventListener("click", openAppDownloadModal);
  el("btn-webhook-open-apk").addEventListener("click", () => {
    closeModal("webhook-modal");
    openAppDownloadModal();
  });

  el("btn-webhook").addEventListener("click", async () => {
    el("webhook-url-input").value = `${window.location.origin}/api/webhook/notify`;
    el("webhook-fuel-url-input").value = `${window.location.origin}/api/webhook/fuel`;
    const res = await fetch("/api/webhook/token");
    if (res.ok) {
      const data = await res.json();
      el("webhook-token-input").value = data.token;
      el("webhook-token-input").type = "password";
      el("btn-toggle-token").textContent = "보기";
      el("webhook-env-note").classList.toggle("hidden", !data.env_managed);
      el("btn-rotate-token").classList.toggle("hidden", data.env_managed);
    }
    openModal("webhook-modal");
  });

  el("btn-toggle-token").addEventListener("click", () => {
    const input = el("webhook-token-input");
    const hidden = input.type === "password";
    input.type = hidden ? "text" : "password";
    el("btn-toggle-token").textContent = hidden ? "숨기기" : "보기";
  });

  el("btn-copy-url").addEventListener("click", async () => {
    await navigator.clipboard.writeText(el("webhook-url-input").value);
    showToast("수익 Webhook URL이 복사되었습니다.");
  });

  el("btn-copy-fuel-url").addEventListener("click", async () => {
    await navigator.clipboard.writeText(el("webhook-fuel-url-input").value);
    showToast("주유 Webhook URL이 복사되었습니다.");
  });

  el("btn-copy-token").addEventListener("click", async () => {
    await navigator.clipboard.writeText(el("webhook-token-input").value);
    showToast("보안 토큰이 복사되었습니다.");
  });

  el("btn-rotate-token").addEventListener("click", async () => {
    if (!confirm("토큰을 재발급하면 기존 스마트폰 설정의 토큰도 변경해야 합니다. 계속할까요?")) return;
    const res = await fetch("/api/webhook/token/rotate", {
      method: "POST",
      headers: { "X-Requested-With": "fetch" },
    });
    if (res.ok) {
      const data = await res.json();
      el("webhook-token-input").value = data.token;
      showToast("새 보안 토큰이 발급되었습니다.");
    } else {
      showToast("토큰 재발급에 실패했습니다.");
    }
  });

  el("btn-test-webhook").addEventListener("click", async () => {
    const token = el("webhook-token-input").value;
    const text = el("webhook-test-text").value.trim();
    const res = await fetch("/api/webhook/notify", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({
        app_name: "테스트 알림",
        title: "수익 알림",
        text,
      }),
    });
    const data = await res.json();
    if (res.ok) {
      if (data.ignored) {
        showToast(data.reason || "미수락/안내 알림으로 판단되어 무시되었습니다.");
      } else if (data.duplicate) {
        showToast("중복 알림으로 무시되었습니다.");
      } else {
        showToast("테스트 알림이 자동 등록되었습니다!");
      }
      fetchDashboard();
    } else {
      showToast(data.error || "테스트 전송 실패");
    }
  });

  el("btn-test-fuel-webhook").addEventListener("click", async () => {
    const token = el("webhook-token-input").value;
    const text = el("fuel-webhook-test-text").value.trim();
    const res = await fetch("/api/webhook/fuel", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({
        app_name: "테스트 결제알림",
        title: "카드 승인",
        text,
      }),
    });
    const data = await res.json();
    if (res.ok) {
      if (data.excluded_as_car) {
        showToast(data.reason || "2만원 이상 자동차 주유로 제외되었습니다.");
      } else if (data.ignored) {
        showToast(data.reason || "주유 결제 알림이 아니므로 무시되었습니다.");
      } else if (data.duplicate) {
        showToast("중복 결제 알림으로 무시되었습니다.");
      } else {
        showToast("주유 결제 알림이 자동 등록되었습니다!");
      }
      if (state.activeView === "fuel") fetchFuelLogs();
    } else {
      showToast(data.error || "주유 테스트 전송 실패");
    }
  });

  el("btn-ocr").addEventListener("click", () => {
    el("ocr-result-box").classList.add("hidden");
    ocrRotateDeg = 0;
    el("ocr-rotate-deg").textContent = "0°";
    el("ocr-video").style.transform = "";
    loadOcrConfig();
    openModal("ocr-modal");
    startOcrCamera();
  });

  el("btn-ocr-rotate").addEventListener("click", () => {
    ocrRotateDeg = (ocrRotateDeg + 90) % 360;
    el("ocr-rotate-deg").textContent = `${ocrRotateDeg}°`;
    el("ocr-video").style.transform = ocrRotateDeg ? `rotate(${ocrRotateDeg}deg)` : "";
  });

  el("ocr-batch-check-all").addEventListener("change", (ev) => {
    const checked = ev.target.checked;
    document.querySelectorAll("#ocr-batch-tbody .batch-check").forEach((cb) => {
      cb.checked = checked;
    });
  });

  el("btn-ocr-batch-save").addEventListener("click", async () => {
    const rows = Array.from(document.querySelectorAll("#ocr-batch-tbody tr"));
    const selected = rows.filter((r) => r.querySelector(".batch-check")?.checked);
    if (!selected.length) {
      showToast("저장할 항목을 선택해 주세요.");
      return;
    }

    const mode = el("ocr-batch-duplicate-mode").value || "upsert";
    const items = selected.map((row) => ({
      work_date: row.querySelector(".batch-date").value,
      platform: row.querySelector(".batch-platform").value,
      delivery_count: Number(row.querySelector(".batch-count").value) || 0,
      base_pay: Number(row.querySelector(".batch-base").value) || 0,
      promo_pay: Number(row.querySelector(".batch-promo").value) || 0,
      deduction: Number(row.querySelector(".batch-deduction").value) || 0,
      work_minutes: 0,
      memo: row.querySelector(".batch-memo").value.trim(),
    }));

    const res = await fetch("/api/earnings/batch", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ items, on_duplicate: mode }),
    });
    const data = await res.json();
    closeModal("ocr-batch-modal");
    showToast(`${data.saved || 0}건의 일별 수익이 일괄 저장되었습니다.`);
    fetchDashboard();
  });

  el("btn-save-gemini-key").addEventListener("click", async () => {
    const key = el("gemini-key-input").value.trim();
    const res = await fetch("/api/ocr/config", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ gemini_api_key: key }),
    });
    if (res.ok) {
      el("gemini-key-input").value = "";
      await loadOcrConfig();
      showToast(key ? "Gemini API 키가 저장되었습니다! 이제 AI 비전으로 인식합니다." : "Gemini API 키가 삭제되었습니다.");
    } else {
      const data = await res.json();
      showToast(data.error || "API 키 저장 실패");
    }
  });

  el("btn-ocr-capture").addEventListener("click", () => {
    const video = el("ocr-video");
    if (!video.videoWidth || !video.videoHeight) {
      showToast("웹캠 화면이 준비되지 않았습니다.");
      return;
    }
    const canvas = el("ocr-canvas");
    const swap = ocrRotateDeg === 90 || ocrRotateDeg === 270;
    canvas.width = swap ? video.videoHeight : video.videoWidth;
    canvas.height = swap ? video.videoWidth : video.videoHeight;
    const ctx = canvas.getContext("2d");
    ctx.save();
    ctx.translate(canvas.width / 2, canvas.height / 2);
    ctx.rotate((ocrRotateDeg * Math.PI) / 180);
    ctx.drawImage(video, -video.videoWidth / 2, -video.videoHeight / 2);
    ctx.restore();
    if (!ocrGeminiEnabled) {
      preprocessCanvasForOcr(canvas);
    }
    const dataUrl = canvas.toDataURL("image/jpeg", 0.92);
    submitOcrImage(dataUrl);
  });

function readFileForOcr(file) {
  return new Promise((resolve, reject) => {
    const isPdf = file.type === "application/pdf" || file.name.toLowerCase().endsWith(".pdf");
    const reader = new FileReader();
    reader.onerror = () => reject(new Error(`${file.name} 읽기 실패`));
    reader.onload = () => {
      const dataUrl = String(reader.result || "");
      if (isPdf) {
        resolve(dataUrl);
        return;
      }
      const img = new Image();
      img.onload = () => {
        const maxDim = 1600;
        const scale = Math.min(1, maxDim / Math.max(img.width, img.height));
        const w = Math.round(img.width * scale);
        const h = Math.round(img.height * scale);
        const canvas = document.createElement("canvas");
        const swap = ocrRotateDeg === 90 || ocrRotateDeg === 270;
        canvas.width = swap ? h : w;
        canvas.height = swap ? w : h;
        const ctx = canvas.getContext("2d");
        ctx.save();
        ctx.translate(canvas.width / 2, canvas.height / 2);
        ctx.rotate((ocrRotateDeg * Math.PI) / 180);
        ctx.drawImage(img, -w / 2, -h / 2, w, h);
        ctx.restore();
        if (!ocrGeminiEnabled) {
          preprocessCanvasForOcr(canvas);
        }
        resolve(canvas.toDataURL("image/jpeg", 0.88));
      };
      img.onerror = () => reject(new Error(`${file.name} 이미지 디코딩 실패`));
      img.src = dataUrl;
    };
    reader.readAsDataURL(file);
  });
}

async function scanSingleDataUrl(base64Data, pdfPasswordOverride = null) {
  const pdfPassword =
    pdfPasswordOverride !== null
      ? pdfPasswordOverride
      : (el("ocr-pdf-password")?.value || "").trim();
  const res = await fetch("/api/ocr/scan", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      image_base64: base64Data,
      pdf_password: pdfPassword || null,
    }),
  });
  const rawBody = await res.text();
  let data;
  try {
    data = JSON.parse(rawBody);
  } catch (_) {
    throw new Error(`서버 응답 오류 (${res.status})`);
  }
  if (!res.ok) {
    if (data.password_required) {
      const pw = prompt("PDF에 암호가 걸려 있습니다. 비밀번호(예: 생년월일 6자리)를 입력하세요:");
      if (pw !== null && pw.trim() !== "") {
        if (el("ocr-pdf-password")) el("ocr-pdf-password").value = pw.trim();
        return scanSingleDataUrl(base64Data, pw.trim());
      }
    }
    throw new Error(data.error || `OCR 실패 (${res.status})`);
  }
  return data;
}

  el("ocr-file-input").addEventListener("change", async (ev) => {
    const files = Array.from(ev.target.files || []);
    if (!files.length) return;
    ev.target.value = "";

    if (files.length === 1) {
      try {
        const dataUrl = await readFileForOcr(files[0]);
        submitOcrImage(dataUrl);
      } catch (err) {
        showToast(err.message);
      }
      return;
    }

    const prog = el("ocr-progress-text");
    prog.classList.remove("hidden");
    let done = 0;
    let failed = 0;
    const mergedMap = new Map();
    const rawLogs = [];

    const updateProg = () => {
      prog.textContent = `다중 스캔 진행 중... ${done} / ${files.length} (실패 ${failed}건)`;
    };
    updateProg();

    const queue = files.slice();
    const workers = Array.from({ length: Math.min(3, queue.length) }, async () => {
      while (queue.length) {
        const file = queue.shift();
        try {
          const dataUrl = await readFileForOcr(file);
          const data = await scanSingleDataUrl(dataUrl);
          for (const item of data.entries || []) {
            if (!item.work_date || (item.base_pay === 0 && item.promo_pay === 0 && item.delivery_count === 0)) {
              continue;
            }
            const key = `${item.work_date}|${item.platform || "coupang"}`;
            const prev = mergedMap.get(key);
            if (!prev || item.base_pay >= prev.base_pay) {
              mergedMap.set(key, item);
            }
          }
          if (data.raw_text) {
            rawLogs.push(`[${file.name}] ${data.raw_text}`);
          }
        } catch (err) {
          failed++;
          rawLogs.push(`[${file.name}] 오류: ${err.message}`);
        } finally {
          done++;
          updateProg();
        }
      }
    });

    await Promise.all(workers);
    prog.classList.add("hidden");

    const entries = Array.from(mergedMap.values()).sort((a, b) =>
      a.work_date.localeCompare(b.work_date)
    );
    if (!entries.length) {
      showToast("선택한 사진들에서 인식된 수익 내역이 없습니다.");
      return;
    }
    closeModal("ocr-modal");
    openOcrBatchModal(entries, rawLogs.join("\n"), ocrGeminiEnabled ? "gemini" : "tesseract");
    showToast(`${files.length}개 파일에서 ${entries.length}건(중복 제거됨)을 추출했습니다!`);
  });
}

populateYearFilterOptions();
applyPreset("month");
bindEvents();
bindAuthEvents();
checkAuthAndInit();

async function checkAuthAndInit() {
  try {
    const res = await fetch("/api/auth/me");
    if (!res.ok) {
      showAuthScreen();
      return;
    }
    const data = await res.json();
    enterApp(data.user);
  } catch (_) {
    showAuthScreen();
  }
}

function showAuthScreen() {
  state.user = null;
  el("app-shell").classList.add("hidden");
  el("auth-screen").classList.remove("hidden");

  const params = new URLSearchParams(window.location.search);
  const ssoErr = params.get("sso_error");
  if (ssoErr) {
    const errBox = el("auth-error");
    errBox.textContent =
      ssoErr === "unapproved"
        ? "승인된 배달 계정이 없는 메일 아이디입니다. 먼저 배달 계정 가입 승인을 받아주세요."
        : "통합 로그인 처리 중 오류가 발생했습니다. 다시 시도해 주세요.";
    errBox.classList.remove("hidden");
    window.history.replaceState({}, "", "/");
  }
}

function enterApp(user) {
  state.user = user;
  el("auth-screen").classList.add("hidden");
  el("app-shell").classList.remove("hidden");
  el("current-user-badge").textContent = user.username;
  el("btn-admin-users").classList.toggle("hidden", user.role !== "admin");
  el("filter-search").value = "";
  fetchDashboard();
}

function bindAuthEvents() {
  el("auth-tab-login").addEventListener("click", () => {
    el("auth-tab-login").classList.add("active");
    el("auth-tab-register").classList.remove("active");
    el("login-form").classList.remove("hidden");
    el("register-form").classList.add("hidden");
    el("auth-error").classList.add("hidden");
  });

  el("auth-tab-register").addEventListener("click", () => {
    el("auth-tab-register").classList.add("active");
    el("auth-tab-login").classList.remove("active");
    el("register-form").classList.remove("hidden");
    el("login-form").classList.add("hidden");
    el("reg-msg").classList.add("hidden");
  });

  el("login-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const errBox = el("auth-error");
    errBox.classList.add("hidden");
    const res = await fetch("/api/auth/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        username: el("login-username").value.trim(),
        password: el("login-password").value,
      }),
    });
    const data = await res.json();
    if (!res.ok) {
      errBox.textContent = data.error || "로그인에 실패했습니다.";
      errBox.classList.remove("hidden");
      return;
    }
    enterApp(data.user);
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
    const msgBox = el("reg-msg");
    msgBox.classList.add("hidden");
    msgBox.classList.remove("error");

    const fullName = el("reg-fullname").value.trim();
    const phone = el("reg-phone").value.trim();
    const privacyAgreed = Boolean(el("reg-privacy-agree")?.checked);
    const pw = el("reg-password").value;
    const pw2 = el("reg-password2").value;

    if (fullName.length < 2 || fullName.length > 30) {
      msgBox.textContent = "이름은 2~30자 이내로 입력해 주세요.";
      msgBox.classList.add("error");
      msgBox.classList.remove("hidden");
      return;
    }
    if (!privacyAgreed) {
      msgBox.textContent = "개인정보 수집 및 이용에 동의해 주셔야 가입 신청이 가능합니다.";
      msgBox.classList.add("error");
      msgBox.classList.remove("hidden");
      return;
    }
    if (pw !== pw2) {
      msgBox.textContent = "비밀번호 확인이 일치하지 않습니다.";
      msgBox.classList.add("error");
      msgBox.classList.remove("hidden");
      return;
    }

    const res = await fetch("/api/auth/register", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        username: el("reg-username").value.trim(),
        full_name: fullName,
        phone,
        email: el("reg-email").value.trim(),
        password: pw,
        privacy_agreed: privacyAgreed,
      }),
    });
    const data = await res.json();
    if (!res.ok) {
      msgBox.textContent = data.error || "가입 신청에 실패했습니다.";
      msgBox.classList.add("error");
      msgBox.classList.remove("hidden");
      return;
    }

    if (data.auto_login && data.user) {
      enterApp(data.user);
      showToast(data.message || "관리자 계정으로 로그인되었습니다.");
      return;
    }

    msgBox.textContent = data.message || "가입 신청이 완료되었습니다.";
    msgBox.classList.remove("hidden");
    el("register-form").reset();
  });

  el("btn-logout").addEventListener("click", async () => {
    await fetch("/api/auth/logout", {
      method: "POST",
      headers: { "X-Requested-With": "fetch" },
    });
    showAuthScreen();
  });

  el("btn-admin-users").addEventListener("click", async () => {
    await loadAdminUsers();
    openModal("admin-modal");
  });

  el("calendar-grid")?.addEventListener("click", (ev) => {
    const dayCell = ev.target.closest(".cal-day[data-date]");
    if (dayCell && dayCell.dataset.date) {
      window.openAddForDate(dayCell.dataset.date);
    }
  });

  el("earnings-tbody")?.addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-action]");
    if (!btn) return;
    const id = parseInt(btn.dataset.id, 10);
    if (!id) return;
    if (btn.dataset.action === "edit") {
      window.openEditModal(id);
    } else if (btn.dataset.action === "delete") {
      window.deleteEntry(id);
    }
  });

  el("admin-users-tbody")?.addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-action='set-status']");
    if (!btn) return;
    const id = parseInt(btn.dataset.id, 10);
    const status = btn.dataset.status;
    if (id && status) {
      window.setUserStatus(id, status);
    }
  });
}

async function loadAdminUsers() {
  const res = await fetch("/api/admin/users");
  if (!res.ok) return;
  const data = await res.json();
  const tbody = el("admin-users-tbody");
  tbody.innerHTML = (data.users || [])
    .map((u) => {
      const statusLabel =
        u.status === "approved"
          ? `<span class="text-positive">승인됨</span>`
          : u.status === "rejected"
          ? `<span class="text-negative">거절됨</span>`
          : `<span>승인 대기</span>`;
      const actions =
        u.role === "admin"
          ? `<span class="muted">관리자</span>`
          : `<button type="button" class="btn btn-sm btn-ghost text-positive" data-action="set-status" data-id="${u.id}" data-status="approved">승인</button>
             <button type="button" class="btn btn-sm btn-ghost text-negative" data-action="set-status" data-id="${u.id}" data-status="rejected">거절</button>`;
      return `
        <tr>
          <td><strong>${escapeHtml(u.username)}</strong></td>
          <td>${escapeHtml(u.full_name || "-")}</td>
          <td>${escapeHtml(u.phone || "-")}</td>
          <td>${escapeHtml(u.email)}</td>
          <td>${escapeHtml(u.role)}</td>
          <td>${statusLabel}</td>
          <td>${escapeHtml(u.created_at)}</td>
          <td class="actions-col">${actions}</td>
        </tr>
      `;
    })
    .join("");
}

window.setUserStatus = async (id, status) => {
  const res = await fetch(`/api/admin/users/${id}/status`, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ status }),
  });
  if (res.ok) {
    showToast("회원 상태가 변경되었습니다.");
    loadAdminUsers();
  } else {
    const data = await res.json();
    showToast(data.error || "변경 실패");
  }
};

// =========================
// 주유 관리 (Fuel Management)
// =========================

function setFuelMonthPreset() {
  const now = new Date();
  const y = now.getFullYear();
  const m = now.getMonth() + 1;
  const lastDay = new Date(y, m, 0).getDate();
  el("fuel-start").value = `${y}-${String(m).padStart(2, "0")}-01`;
  el("fuel-end").value = `${y}-${String(m).padStart(2, "0")}-${String(lastDay).padStart(2, "0")}`;
}

function bindFuelEvents() {
  el("fuel-preset-month").addEventListener("click", () => {
    setFuelMonthPreset();
    fetchFuelLogs();
  });

  el("fuel-preset-all").addEventListener("click", () => {
    el("fuel-start").value = "";
    el("fuel-end").value = "";
    fetchFuelLogs();
  });

  el("btn-fuel-filter").addEventListener("click", () => fetchFuelLogs());

  el("fuel-vehicle-type").addEventListener("change", async () => {
    const selected = el("fuel-vehicle-type").value;
    const res = await fetch("/api/fuel/settings", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ vehicle_type: selected }),
    });
    if (!res.ok) {
      showToast("운행 수단 설정 저장에 실패했습니다.");
      applyVehicleTypeUi();
      return;
    }
    const data = await res.json();
    state.vehicleType = data.vehicle_type || "motorcycle";
    applyVehicleTypeUi();
    showToast(
      state.vehicleType === "car"
        ? "🚗 자동차 모드 적용: 2만원 이상 주유도 자동 기록됩니다."
        : "🛵 오토바이 모드 적용: 2만원 미만 주유만 자동 기록됩니다."
    );
  });

  el("btn-fuel-add").addEventListener("click", () => {
    openFuelModal({
      fuel_date: toIsoDate(new Date()),
      station_name: "",
      fuel_type: "휘발유",
      liters: 0,
      unit_price: 0,
      total_cost: 0,
      odometer: "",
      memo: "",
    });
  });

  el("btn-fuel-webhook-open").addEventListener("click", () => {
    el("btn-webhook").click();
  });

  el("btn-dash-fuel-more").addEventListener("click", () => {
    switchView("fuel");
  });

  if (el("btn-dash-maint-more")) {
    el("btn-dash-maint-more").addEventListener("click", () => {
      switchView("maintenance");
    });
  }

  el("fuel-tbody").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-action]");
    if (!btn) return;
    const id = parseInt(btn.dataset.id, 10);
    if (!id) return;
    if (btn.dataset.action === "edit") {
      window.editFuelLog(id);
    } else if (btn.dataset.action === "delete") {
      if (btn.dataset.armed !== "1") {
        btn.dataset.armed = "1";
        btn.textContent = "확인?";
        showToast("삭제하려면 '확인?' 버튼을 한 번 더 누르세요.");
        setTimeout(() => {
          if (btn.isConnected && btn.dataset.armed === "1") {
            btn.dataset.armed = "";
            btn.textContent = "삭제";
          }
        }, 3500);
        return;
      }
      btn.disabled = true;
      btn.textContent = "삭제 중";
      window.deleteFuelLog(id, true);
    }
  });

  el("fuel-camera-input").addEventListener("change", (ev) => {
    const file = ev.target.files?.[0];
    ev.target.value = "";
    if (file) handleFuelReceiptFile(file);
  });

  el("fuel-file-input").addEventListener("change", (ev) => {
    const file = ev.target.files?.[0];
    ev.target.value = "";
    if (file) handleFuelReceiptFile(file);
  });

  el("fuel-total-cost").addEventListener("input", updateFuelCarWarning);

  el("fuel-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const id = el("fuel-id").value;
    const totalCost = parseInt(el("fuel-total-cost").value, 10) || 0;
    const force = el("fuel-force").checked;
    const odoVal = el("fuel-odometer").value.trim();

    const payload = {
      fuel_date: el("fuel-date").value,
      station_name: el("fuel-station").value.trim(),
      fuel_type: el("fuel-type").value,
      liters: parseFloat(el("fuel-liters").value) || 0,
      unit_price: parseInt(el("fuel-unit-price").value, 10) || 0,
      total_cost: totalCost,
      odometer: odoVal === "" ? 0 : (parseInt(odoVal, 10) || 0),
      memo: el("fuel-memo").value.trim(),
      force,
    };

    const url = id ? `/api/fuel/${id}` : "/api/fuel";
    const method = id ? "PUT" : "POST";
    const res = await fetch(url, {
      method,
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    let data = {};
    try {
      data = await res.json();
    } catch (_) {
      data = { error: `저장 오류 (HTTP ${res.status})` };
    }
    if (!res.ok) {
      if (data.excluded_as_car) {
        updateFuelCarWarning();
      }
      showToast(data.error || "저장 실패");
      return;
    }

    closeModal("fuel-modal");
    showToast(id ? "주유 내역이 수정되었습니다." : "주유 내역이 등록되었습니다.");
    fetchFuelLogs();
    fetchDashboard();
  });
}

function applyVehicleTypeUi() {
  const isCar = state.vehicleType === "car";
  const sel = el("fuel-vehicle-type");
  if (sel) sel.value = isCar ? "car" : "motorcycle";
  const costSub = el("fuel-kpi-cost-sub");
  if (costSub) {
    costSub.textContent = isCar
      ? "선택 기간 합계 (자동차 · 2만원 이상 포함)"
      : "선택 기간 합계 (오토바이 · 2만원 이상 제외)";
  }
  const countSub = el("fuel-kpi-count-sub");
  if (countSub) {
    countSub.textContent = isCar ? "자동차 주유 등록 건수" : "오토바이 주유 등록 건수";
  }
  updateFuelCarWarning();
}

function updateFuelCarWarning() {
  const totalCost = parseInt(el("fuel-total-cost").value, 10) || 0;
  const isEditing = Boolean(el("fuel-id").value);
  const isCar = !isEditing && state.vehicleType !== "car" && totalCost >= 20000;
  el("fuel-car-warning").classList.toggle("hidden", !isCar);
  el("fuel-force-wrap").classList.toggle("hidden", !isCar);
  if (!isCar) {
    el("fuel-force").checked = false;
  }
}

function openFuelModal(data = {}, isEdit = false) {
  el("fuel-modal-title").textContent = isEdit ? "주유 내역 수정" : "주유 내역 등록";
  el("fuel-id").value = isEdit ? data.id : "";
  el("fuel-date").value = data.fuel_date || toIsoDate(new Date());
  el("fuel-station").value = data.station_name || "";
  el("fuel-type").value = data.fuel_type || "휘발유";
  el("fuel-liters").value = data.liters ?? 0;
  el("fuel-unit-price").value = data.unit_price ?? 0;
  el("fuel-total-cost").value = data.total_cost ?? 0;
  el("fuel-odometer").value = data.odometer ?? "";
  el("fuel-memo").value = data.memo || "";
  el("fuel-force").checked = false;
  updateFuelCarWarning();
  openModal("fuel-modal");
}

function readFuelImageAsDataUrl(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error(`${file.name} 읽기 실패`));
    reader.onload = () => {
      const dataUrl = String(reader.result || "");
      const img = new Image();
      img.onload = () => {
        const maxDim = 1600;
        const scale = Math.min(1, maxDim / Math.max(img.width, img.height));
        const w = Math.max(1, Math.round(img.width * scale));
        const h = Math.max(1, Math.round(img.height * scale));
        const canvas = document.createElement("canvas");
        canvas.width = w;
        canvas.height = h;
        const ctx = canvas.getContext("2d");
        ctx.drawImage(img, 0, 0, w, h);
        resolve(canvas.toDataURL("image/jpeg", 0.88));
      };
      img.onerror = () => reject(new Error(`${file.name} 이미지 디코딩 실패`));
      img.src = dataUrl;
    };
    reader.readAsDataURL(file);
  });
}

async function handleFuelReceiptFile(file) {
  const statusBox = el("fuel-scan-status");
  const statusMsg = el("fuel-scan-msg");
  statusBox.classList.remove("hidden");
  statusMsg.textContent = "영수증 이미지를 최적화하고 AI로 분석하는 중입니다...";

  try {
    const dataUrl = await readFuelImageAsDataUrl(file);
    const res = await fetch("/api/fuel/scan", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ image_base64: dataUrl }),
    });
    const scan = await res.json();
    if (!res.ok) {
      statusMsg.textContent = `인식 실패: ${scan.error || "다시 시도해주세요."}`;
      showToast(scan.error || "영수증 인식 실패");
      return;
    }

    if (scan.excluded_as_car) {
      statusMsg.textContent = `🚗 자동 제외됨: ${scan.exclude_reason || "20,000원 이상은 자동차 주유로 간주되어 자동 등록에서 제외됩니다."} (${fmtWon(scan.total_cost)})`;
      showToast("2만원 이상 영수증(자동차 주유)으로 제외되었습니다.");
      openFuelModal({
        fuel_date: scan.fuel_date || toIsoDate(new Date()),
        station_name: scan.station_name || "",
        fuel_type: scan.fuel_type || "휘발유",
        liters: scan.liters || 0,
        unit_price: scan.unit_price || 0,
        total_cost: scan.total_cost || 0,
        memo: `영수증 스캔 (${scan.engine})`,
      });
      return;
    }

    statusBox.classList.add("hidden");
    showToast("영수증 인식 완료! 내용을 확인 후 저장하세요.");
    openFuelModal({
      fuel_date: scan.fuel_date || toIsoDate(new Date()),
      station_name: scan.station_name || "",
      fuel_type: scan.fuel_type || "휘발유",
      liters: scan.liters || 0,
      unit_price: scan.unit_price || 0,
      total_cost: scan.total_cost || 0,
      memo: `영수증 스캔 (${scan.engine})`,
    });
  } catch (err) {
    statusMsg.textContent = `오류: ${err.message}`;
    showToast("영수증 처리 중 오류가 발생했습니다.");
  }
}

async function fetchFuelLogs() {
  const params = new URLSearchParams();
  const s = el("fuel-start").value;
  const e = el("fuel-end").value;
  if (s) params.set("start_date", s);
  if (e) params.set("end_date", e);

  const res = await fetch(`/api/fuel?${params.toString()}`);
  if (res.status === 401) {
    showAuthScreen();
    return;
  }
  if (!res.ok) {
    showToast("주유 이력을 불러오지 못했습니다.");
    return;
  }
  const data = await res.json();
  state.fuelLogs = data.items || [];
  state.fuelSummary = data.summary || {
    total_cost: 0,
    total_liters: 0,
    avg_unit_price: 0,
    fill_count: 0,
  };
  if (data.vehicle_type) {
    state.vehicleType = data.vehicle_type;
    applyVehicleTypeUi();
  }
  renderFuelLogs();
}

function renderFuelLogs() {
  const sum = state.fuelSummary || {};
  el("fuel-kpi-cost").textContent = fmtWon(sum.total_cost || 0);
  el("fuel-kpi-liters").textContent = `${Number(sum.total_liters || 0).toFixed(2)} L`;
  el("fuel-kpi-unit").textContent = `${Math.round(sum.avg_unit_price || 0).toLocaleString("ko-KR")}원/L`;
  el("fuel-kpi-count").textContent = `${sum.fill_count || 0}회`;

  const items = state.fuelLogs || [];
  el("fuel-table-count").textContent = `총 ${items.length}건`;

  const tbody = el("fuel-tbody");
  if (!items.length) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-cell">등록된 주유 내역이 없습니다.</td></tr>`;
    return;
  }

  tbody.innerHTML = items
    .map(
      (item) => `
      <tr>
        <td>${escapeHtml(item.fuel_date)}</td>
        <td>${escapeHtml(item.station_name || "-")}</td>
        <td>${escapeHtml(item.fuel_type || "휘발유")}</td>
        <td class="num">${Number(item.liters || 0).toFixed(2)} L</td>
        <td class="num">${(item.unit_price || 0).toLocaleString("ko-KR")}원</td>
        <td class="num"><strong>${fmtWon(item.total_cost)}</strong></td>
        <td class="num">${item.odometer != null ? `${item.odometer.toLocaleString("ko-KR")} km` : "-"}</td>
        <td>${escapeHtml(item.memo || "")}</td>
        <td class="actions-col">
          <button type="button" class="btn btn-sm btn-ghost" data-action="edit" data-id="${item.id}">수정</button>
          <button type="button" class="btn btn-sm btn-ghost text-negative" data-action="delete" data-id="${item.id}">삭제</button>
        </td>
      </tr>
    `
    )
    .join("");
}

window.editFuelLog = (id) => {
  const item = state.fuelLogs.find((x) => x.id === id);
  if (!item) return;
  openFuelModal(item, true);
};

window.deleteFuelLog = async (id, skipConfirm = false) => {
  if (!skipConfirm && !confirm("이 주유 내역을 삭제할까요?")) return;
  try {
    const res = await fetch(`/api/fuel/${id}`, {
      method: "DELETE",
      headers: { "X-Requested-With": "fetch" },
    });
    if (!res.ok) {
      let errMsg = `삭제 실패 (HTTP ${res.status})`;
      try {
        const data = await res.json();
        if (data.error) errMsg = data.error;
      } catch (_) {}
      showToast(errMsg);
      return;
    }
    showToast("삭제되었습니다.");
    await fetchFuelLogs();
    fetchDashboard();
  } catch (err) {
    showToast(`삭제 오류: ${err.message}`);
  }
};

// =========================
// 정비 관리 (Maintenance Management)
// =========================

const MAINT_INTERVAL_KM = {
  "엔진오일": 1500,
  "브레이크 패드": 5000,
  "타이어": 12000,
  "구동계/벨트/체인": 10000,
  "점화플러그/필터": 6000,
};

function suggestNextMaintenanceKm() {
  if (el("maint-id").value) return;
  const odo = parseInt(el("maint-odometer").value, 10) || 0;
  const cat = el("maint-category").value;
  const delta = MAINT_INTERVAL_KM[cat] || 0;
  if (odo > 0 && delta > 0 && !el("maint-next-km").dataset.userEdited) {
    el("maint-next-km").value = String(odo + delta);
  }
}

function setMaintChipActive(activeId) {
  ["maint-preset-month", "maint-preset-6m", "maint-preset-all"].forEach((id) => {
    el(id).classList.toggle("active", id === activeId);
  });
}

function openMaintenanceModal(item = null) {
  const isEdit = !!(item && item.id);
  el("maint-modal-title").textContent = isEdit ? "🔧 정비 이력 수정" : "🔧 정비 이력 등록";
  el("maint-id").value = isEdit ? String(item.id) : "";
  el("maint-date").value = (item && item.service_date) || toIsoDate(new Date());
  el("maint-category").value = (item && item.category) || "엔진오일";
  el("maint-item-name").value = (item && item.item_name) || "";
  el("maint-odometer").value = item && item.odometer > 0 ? String(item.odometer) : "";
  el("maint-cost").value = item && item.cost != null ? String(item.cost) : "";
  el("maint-shop").value = (item && item.shop_name) || "";
  el("maint-next-km").value = item && item.next_due_km > 0 ? String(item.next_due_km) : "";
  el("maint-next-km").dataset.userEdited = isEdit ? "1" : "";
  el("maint-next-date").value = (item && item.next_due_date) || "";
  el("maint-memo").value = (item && item.memo) || "";
  openModal("maintenance-modal");
}

function bindMaintenanceEvents() {
  state.maintLogs = [];

  el("maint-preset-month").addEventListener("click", () => {
    const now = new Date();
    const y = now.getFullYear();
    const m = now.getMonth() + 1;
    const lastDay = new Date(y, m, 0).getDate();
    el("maint-start").value = `${y}-${String(m).padStart(2, "0")}-01`;
    el("maint-end").value = `${y}-${String(m).padStart(2, "0")}-${String(lastDay).padStart(2, "0")}`;
    setMaintChipActive("maint-preset-month");
    fetchMaintenanceLogs();
  });

  el("maint-preset-6m").addEventListener("click", () => {
    const end = new Date();
    const start = new Date();
    start.setMonth(start.getMonth() - 6);
    el("maint-start").value = toIsoDate(start);
    el("maint-end").value = toIsoDate(end);
    setMaintChipActive("maint-preset-6m");
    fetchMaintenanceLogs();
  });

  el("maint-preset-all").addEventListener("click", () => {
    el("maint-start").value = "";
    el("maint-end").value = "";
    setMaintChipActive("maint-preset-all");
    fetchMaintenanceLogs();
  });

  el("btn-maint-filter").addEventListener("click", () => fetchMaintenanceLogs());
  el("maint-filter-category").addEventListener("change", () => renderMaintenanceTable());
  el("btn-maint-add").addEventListener("click", () => openMaintenanceModal(null));

  el("maint-odometer").addEventListener("input", suggestNextMaintenanceKm);
  el("maint-category").addEventListener("change", suggestNextMaintenanceKm);
  el("maint-next-km").addEventListener("input", () => {
    el("maint-next-km").dataset.userEdited = "1";
  });

  el("maint-form").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const id = el("maint-id").value;
    const payload = {
      service_date: el("maint-date").value,
      category: el("maint-category").value,
      item_name: el("maint-item-name").value.trim(),
      odometer: parseInt(el("maint-odometer").value, 10) || 0,
      cost: parseInt(el("maint-cost").value, 10) || 0,
      shop_name: el("maint-shop").value.trim(),
      next_due_km: parseInt(el("maint-next-km").value, 10) || 0,
      next_due_date: el("maint-next-date").value,
      memo: el("maint-memo").value.trim(),
    };
    const url = id ? `/api/maintenance/${id}` : "/api/maintenance";
    const method = id ? "PUT" : "POST";
    const res = await fetch(url, {
      method,
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify(payload),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      showToast(data.error || `정비 저장 실패 (HTTP ${res.status})`);
      return;
    }
    closeModal("maintenance-modal");
    showToast(id ? "정비 이력을 수정했습니다." : "🔧 정비 이력을 등록했습니다.");
    await fetchMaintenanceLogs();
    fetchDashboard();
  });

  el("maint-tbody").addEventListener("click", (ev) => {
    const btn = ev.target.closest("button[data-action]");
    if (!btn) return;
    const id = parseInt(btn.dataset.id, 10);
    if (!id) return;
    if (btn.dataset.action === "edit") {
      const item = (state.maintLogs || []).find((x) => x.id === id);
      if (item) openMaintenanceModal(item);
    } else if (btn.dataset.action === "delete") {
      if (btn.dataset.armed !== "1") {
        btn.dataset.armed = "1";
        btn.textContent = "확인?";
        showToast("삭제하려면 '확인?' 버튼을 한 번 더 누르세요.");
        setTimeout(() => {
          if (btn.isConnected && btn.dataset.armed === "1") {
            btn.dataset.armed = "";
            btn.textContent = "삭제";
          }
        }, 3500);
        return;
      }
      deleteMaintenanceLog(id);
    }
  });
}

async function fetchMaintenanceLogs() {
  const params = new URLSearchParams();
  const s = el("maint-start").value;
  const e = el("maint-end").value;
  if (s) params.set("start_date", s);
  if (e) params.set("end_date", e);
  const qs = params.toString() ? `?${params.toString()}` : "";
  const res = await fetch(`/api/maintenance${qs}`);
  if (!res.ok) return;
  const data = await res.json();
  state.maintLogs = data.logs || [];
  state.maintSummary = data.summary || {};
  renderMaintenanceTable();
}

function renderMaintenanceTable() {
  const catFilter = el("maint-filter-category").value;
  const rows = (state.maintLogs || []).filter(
    (x) => catFilter === "all" || x.category === catFilter
  );
  const sumCost = rows.reduce((acc, x) => acc + (x.cost || 0), 0);
  const summary = state.maintSummary || {};
  const estOdo = summary.estimated_odometer || summary.latest_odometer || 0;
  const gpsAdd = Number(summary.gps_distance_since_latest_km || 0);

  el("maint-kpi-cost").textContent = fmtWon(sumCost);
  el("maint-kpi-count").textContent = `${rows.length}건`;
  el("maint-kpi-odo").textContent =
    gpsAdd >= 1 && estOdo > 0
      ? `${estOdo.toLocaleString("ko-KR")} km (GPS +${Math.round(gpsAdd)})`
      : `${(summary.latest_odometer || 0).toLocaleString("ko-KR")} km`;
  el("maint-kpi-next").textContent = summary.next_due_label || "미설정";
  el("maint-table-count").textContent = `총 ${rows.length}건`;

  const tbody = el("maint-tbody");
  if (!rows.length) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-cell">등록된 정비 이력이 없습니다. 상단 '🔧 + 정비 등록'으로 기록해 보세요.</td></tr>`;
    return;
  }

  tbody.innerHTML = rows
    .map((item) => {
      const nextParts = [];
      if (item.next_due_km > 0) nextParts.push(`${item.next_due_km.toLocaleString("ko-KR")} km`);
      if (item.next_due_date) nextParts.push(item.next_due_date);
      const nextText = nextParts.length ? nextParts.join(" · ") : "-";
      let dueBadgeHtml = "";
      if (item.next_due_km > 0 && estOdo > 0) {
        const remain = item.next_due_km - estOdo;
        if (remain <= 0) {
          dueBadgeHtml = `<span class="maint-due-warn">⚠️교체초과 ${Math.abs(remain).toLocaleString("ko-KR")}km</span>`;
        } else if (remain <= 300) {
          dueBadgeHtml = `<span class="maint-due-warn">⚠️임박 ${remain.toLocaleString("ko-KR")}km남음</span>`;
        } else {
          dueBadgeHtml = `<span class="maint-due-ok">${remain.toLocaleString("ko-KR")}km남음</span>`;
        }
      }
      return `
        <tr>
          <td>${escapeHtml(item.service_date)}</td>
          <td><span class="maint-cat-badge">${escapeHtml(item.category || "기타")}</span></td>
          <td><strong>${escapeHtml(item.item_name)}</strong>${dueBadgeHtml}</td>
          <td class="num">${item.odometer > 0 ? `${item.odometer.toLocaleString("ko-KR")} km` : "-"}</td>
          <td class="num"><strong>${fmtWon(item.cost)}</strong></td>
          <td>${escapeHtml(item.shop_name || "-")}</td>
          <td>${escapeHtml(nextText)}</td>
          <td>${escapeHtml(item.memo || "")}</td>
          <td class="actions-col">
            <button type="button" class="btn btn-sm btn-ghost" data-action="edit" data-id="${item.id}">수정</button>
            <button type="button" class="btn btn-sm btn-ghost text-negative" data-action="delete" data-id="${item.id}">삭제</button>
          </td>
        </tr>
      `;
    })
    .join("");
}

async function deleteMaintenanceLog(id) {
  const res = await fetch(`/api/maintenance/${id}`, {
    method: "DELETE",
    headers: { "X-Requested-With": "fetch" },
  });
  if (!res.ok) {
    showToast(`삭제 실패 (HTTP ${res.status})`);
    return;
  }
  showToast("정비 이력을 삭제했습니다.");
  await fetchMaintenanceLogs();
  fetchDashboard();
}

// =========================
// 세금·보험 설정 + 운행 타임라인 + 후면단속 공유 DB
// =========================

function updateTaxRatePreview() {
  const inc = parseFloat(el("tax-income-rate").value) || 0;
  const emp = parseFloat(el("tax-emp-rate").value) || 0;
  const ind = parseFloat(el("tax-ind-rate").value) || 0;
  el("tax-total-rate-preview").value = `${(inc + emp + ind).toFixed(1)}%`;
}

function fmtDurationHM(sec) {
  const m = Math.round(Math.max(0, sec || 0) / 60);
  const h = Math.floor(m / 60);
  const rm = m % 60;
  if (h > 0 && rm === 0) return `${h}시간`;
  return h > 0 ? `${h}시간 ${rm}분` : `${rm}분`;
}

async function fetchRideAndCameras() {
  const params = new URLSearchParams();
  if (el("ride-start")?.value) params.set("start_date", el("ride-start").value);
  if (el("ride-end")?.value) params.set("end_date", el("ride-end").value);
  const qs = params.toString() ? `?${params.toString()}` : "";

  const [rideRes, camRes] = await Promise.all([
    fetch(`/api/rides${qs}`),
    fetch(`/api/cameras`),
  ]);

  if (rideRes.ok) {
    const data = await rideRes.json();
    state.rideSessions = data.sessions || [];
    const sum = data.summary || {};
    el("ride-kpi-duration").textContent = fmtDurationHM(sum.total_duration_sec || 0);
    el("ride-kpi-sessions").textContent = `운행 ${sum.session_count || 0}회 · 완료 ${sum.total_orders || 0}건`;
    const dist = Number(sum.total_distance_km || 0);
    el("ride-kpi-distance").textContent = `${dist.toFixed(1)} km`;
    const totalNet = (state.summary && state.summary.total_net) || 0;
    const wpk = dist > 0.1 ? Math.round(totalNet / dist) : 0;
    el("ride-kpi-won-km").textContent = dist > 0.1 ? `km당 약 ${fmtWon(wpk)}` : "주행기록 누적 시 산출";
    el("ride-kpi-wait").textContent = `${fmtDurationHM(sum.total_wait_call_sec || 0)} / ${fmtDurationHM(sum.total_wait_cook_sec || 0)}`;
    renderRideTable();
  }

  if (camRes.ok) {
    const data = await camRes.json();
    state.rearCameras = data.cameras || [];
    el("cam-kpi-count").textContent = `${state.rearCameras.length}개`;
    const statusEl = el("cam-sync-status");
    if (statusEl) {
      statusEl.textContent = data.last_sync_summary
        ? `자동 동기화: ${data.last_sync_summary} · 매주 자동 갱신 및 앱 자동 연동`
        : "매주 1회 경찰청 공공데이터포털에서 후면·양방향 단속카메라를 자동 등록하며, 모바일 앱 운행 시작 시 자동 동기화됩니다.";
    }
    renderCameraTable();
  }
}

function renderRideTable() {
  const rows = state.rideSessions || [];
  el("ride-table-count").textContent = `총 ${rows.length}건`;
  const tbody = el("ride-tbody");
  if (!rows.length) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-cell">등록된 운행 기록이 없습니다. 웹 연동 앱에서 '운행 시작/종료' 또는 상단 '+ 운행 기록'으로 추가하세요.</td></tr>`;
    return;
  }
  const byDate = new Map();
  for (const r of rows) {
    if (!byDate.has(r.work_date)) byDate.set(r.work_date, []);
    byDate.get(r.work_date).push(r);
  }
  const htmlParts = [];
  for (const [date, group] of byDate.entries()) {
    if (group.length >= 2) {
      const sorted = [...group].sort((a, b) => (a.started_at || "99:99").localeCompare(b.started_at || "99:99") || (a.id - b.id));
      const firstStart = sorted.find((x) => x.started_at)?.started_at || "";
      const lastEnd = [...sorted].reverse().find((x) => x.ended_at)?.ended_at || "";
      const sumDur = sorted.reduce((acc, x) => acc + Number(x.duration_sec || 0), 0);
      const sumCall = sorted.reduce((acc, x) => acc + Number(x.wait_call_sec || 0), 0);
      const sumCook = sorted.reduce((acc, x) => acc + Number(x.wait_cook_sec || 0), 0);
      const sumDist = sorted.reduce((acc, x) => acc + Number(x.distance_km || 0), 0);
      const sumOrders = sorted.reduce((acc, x) => acc + Number(x.completed_orders || 0), 0);
      htmlParts.push(`
        <tr style="background:rgba(124,58,237,0.14);">
          <td><strong>📅 ${escapeHtml(date)}</strong> <span class="badge" style="background:#7c3aed;color:#fff;margin-left:4px;">${group.length}회 통합</span></td>
          <td>${escapeHtml(firstStart ? `${firstStart} ~ ${lastEnd}` : "-")}</td>
          <td class="num"><strong>${fmtDurationHM(sumDur)}</strong></td>
          <td class="num">${fmtDurationHM(sumCall)}</td>
          <td class="num">${fmtDurationHM(sumCook)}</td>
          <td class="num"><strong>${sumDist.toFixed(1)} km</strong></td>
          <td class="num"><strong>${sumOrders}건</strong></td>
          <td>당일 전체 운행 통합</td>
          <td class="actions-col">
            <button type="button" class="btn btn-sm btn-primary" data-ride-merge-date="${escapeHtml(date)}">🎬 통합 지도·동영상</button>
          </td>
        </tr>
      `);
    }
    for (const r of group) {
      htmlParts.push(`
        <tr>
          <td>${escapeHtml(r.work_date)}</td>
          <td>${escapeHtml(r.started_at ? `${r.started_at} ~ ${r.ended_at || ""}` : "-")}</td>
          <td class="num"><strong>${fmtDurationHM(r.duration_sec)}</strong></td>
          <td class="num">${fmtDurationHM(r.wait_call_sec || 0)}</td>
          <td class="num">${fmtDurationHM(r.wait_cook_sec || 0)}</td>
          <td class="num">${Number(r.distance_km || 0).toFixed(1)} km</td>
          <td class="num">${r.completed_orders || 0}건</td>
          <td>${escapeHtml(r.memo || "")}</td>
          <td class="actions-col">
            <button type="button" class="btn btn-sm btn-ghost" data-ride-map="${r.id}">🗺️ 경로</button>
            <button type="button" class="btn btn-sm btn-ghost text-negative" data-ride-del="${r.id}">삭제</button>
          </td>
        </tr>
      `);
    }
  }
  tbody.innerHTML = htmlParts.join("");
}

function renderCameraTable() {
  const allRows = state.rearCameras || [];
  const q = (el("cam-search-input")?.value || "").trim().toLowerCase();
  const rows = q
    ? allRows.filter((c) => {
        const hay = `${c.road_name || ""} ${c.direction || ""} ${c.memo || ""} ${c.reporter_name || ""}`.toLowerCase();
        return hay.includes(q);
      })
    : allRows;
  const tbody = el("cam-tbody");
  if (!rows.length) {
    tbody.innerHTML = q
      ? `<tr><td colspan="7" class="empty-cell">'${escapeHtml(q)}' 검색 결과가 없습니다.</td></tr>`
      : `<tr><td colspan="7" class="empty-cell">등록된 후면단속 지점이 없습니다. '🔄 공공데이터 자동 동기화' 또는 '+ 지점 등록'을 눌러 추가해 보세요.</td></tr>`;
    return;
  }
  tbody.innerHTML = rows
    .slice(0, 250)
    .map((c) => `
      <tr>
        <td><strong>${escapeHtml(c.road_name || "후면단속 지점")}</strong></td>
        <td>${escapeHtml(c.direction || "-")}</td>
        <td class="num">${c.speed_limit || 50} km/h</td>
        <td>${Number(c.lat).toFixed(5)}, ${Number(c.lng).toFixed(5)}</td>
        <td>${escapeHtml(c.reporter_name || "-")}</td>
        <td>${escapeHtml(c.memo || "")}</td>
        <td class="actions-col">
          <button type="button" class="btn btn-sm btn-ghost text-negative" data-cam-del="${c.id}">삭제</button>
        </td>
      </tr>
    `)
    .join("");
}

function parseKoreanCameraCsv(csvText) {
  const lines = csvText.split(/\r?\n/).filter((l) => l.trim().length > 0);
  if (lines.length < 2) return [];
  const header = lines[0].split(",").map((h) => h.replace(/^"|"$/g, "").trim());
  const latIdx = header.findIndex((h) => h.includes("위도") || h.toLowerCase() === "lat");
  const lngIdx = header.findIndex((h) => h.includes("경도") || h.toLowerCase() === "lng" || h.toLowerCase() === "lon");
  const roadIdx = header.findIndex((h) => h.includes("설치장소") || h.includes("도로명") || h.includes("위치") || h.toLowerCase() === "road_name");
  const dirIdx = header.findIndex((h) => h.includes("방향") || h.toLowerCase() === "direction");
  const spdIdx = header.findIndex((h) => h.includes("제한속도") || h.toLowerCase() === "speed_limit");
  const typeIdx = header.findIndex((h) => h.includes("단속구분") || h.includes("유형") || h.includes("메모") || h.includes("비고"));
  if (latIdx < 0 || lngIdx < 0) return [];

  const items = [];
  for (let i = 1; i < lines.length && items.length < 1000; i++) {
    const cols = lines[i].split(",").map((c) => c.replace(/^"|"$/g, "").trim());
    const lat = parseFloat(cols[latIdx]);
    const lng = parseFloat(cols[lngIdx]);
    if (!Number.isFinite(lat) || !Number.isFinite(lng) || lat < 32.5 || lat > 39.2 || lng < 124.0 || lng > 132.5) {
      continue;
    }
    const rawLine = lines[i];
    const isRearOnlyHint = lines.length > 500;
    if (
      isRearOnlyHint &&
      !rawLine.includes("후면") &&
      !rawLine.includes("이륜") &&
      !rawLine.includes("양방향") &&
      !rawLine.includes("↔")
    ) {
      continue;
    }
    items.push({
      lat,
      lng,
      road_name: (roadIdx >= 0 ? cols[roadIdx] : "") || "무인단속카메라",
      direction: dirIdx >= 0 ? cols[dirIdx] : "",
      speed_limit: spdIdx >= 0 ? parseInt(cols[spdIdx], 10) || 50 : 50,
      memo: typeIdx >= 0 ? cols[typeIdx] : "공공데이터 CSV",
    });
  }
  return items;
}

function bindRiderProEvents() {
  el("btn-dash-tax-cfg")?.addEventListener("click", () => {
    const cfg = state.taxSettings || { enabled: true, income_tax_rate: 3.3, emp_ins_rate: 0.8, ind_ins_rate: 0.8 };
    el("tax-enabled").checked = !!cfg.enabled;
    el("tax-income-rate").value = String(cfg.income_tax_rate ?? 3.3);
    el("tax-emp-rate").value = String(cfg.emp_ins_rate ?? 0.8);
    el("tax-ind-rate").value = String(cfg.ind_ins_rate ?? 0.8);
    updateTaxRatePreview();
    openModal("tax-modal");
  });

  ["tax-income-rate", "tax-emp-rate", "tax-ind-rate"].forEach((id) => {
    el(id)?.addEventListener("input", updateTaxRatePreview);
  });

  el("tax-form")?.addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const payload = {
      enabled: el("tax-enabled").checked,
      income_tax_rate: parseFloat(el("tax-income-rate").value) || 0,
      emp_ins_rate: parseFloat(el("tax-emp-rate").value) || 0,
      ind_ins_rate: parseFloat(el("tax-ind-rate").value) || 0,
    };
    const res = await fetch("/api/tax/settings", {
      method: "PUT",
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify(payload),
    });
    if (!res.ok) {
      showToast("세금 설정 저장에 실패했습니다.");
      return;
    }
    state.taxSettings = await res.json();
    closeModal("tax-modal");
    renderSummary();
    showToast("세금·보험 자동 차감 설정이 반영되었습니다.");
  });

  el("btn-ride-filter")?.addEventListener("click", fetchRideAndCameras);
  el("btn-ride-add")?.addEventListener("click", () => {
    el("ride-date").value = toIsoDate(new Date());
    el("ride-duration-min").value = "240";
    el("ride-distance-km").value = "0";
    el("ride-orders").value = "0";
    el("ride-wait-call").value = "0";
    el("ride-wait-cook").value = "0";
    el("ride-memo").value = "";
    openModal("ride-modal");
  });

  el("ride-form")?.addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const payload = {
      work_date: el("ride-date").value,
      duration_sec: (parseInt(el("ride-duration-min").value, 10) || 0) * 60,
      wait_call_sec: (parseInt(el("ride-wait-call").value, 10) || 0) * 60,
      wait_cook_sec: (parseInt(el("ride-wait-cook").value, 10) || 0) * 60,
      distance_km: parseFloat(el("ride-distance-km").value) || 0,
      completed_orders: parseInt(el("ride-orders").value, 10) || 0,
      memo: el("ride-memo").value.trim(),
    };
    const res = await fetch("/api/rides", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify(payload),
    });
    if (!res.ok) {
      showToast("운행 기록 저장 실패");
      return;
    }
    closeModal("ride-modal");
    showToast("운행 기록이 저장되었습니다.");
    await fetchRideAndCameras();
    fetchDashboard();
  });

  el("ride-tbody")?.addEventListener("click", async (ev) => {
    const mergeBtn = ev.target.closest("button[data-ride-merge-date]");
    if (mergeBtn) {
      const targetDate = mergeBtn.dataset.rideMergeDate;
      const sameDay = (state.rideSessions || []).filter((x) => x.work_date === targetDate);
      if (sameDay.length >= 2) {
        openRideMapModal(mergeRideSessionsForDate(sameDay));
      } else if (sameDay.length === 1) {
        openRideMapModal(sameDay[0]);
      }
      return;
    }
    const mapBtn = ev.target.closest("button[data-ride-map]");
    if (mapBtn) {
      const id = parseInt(mapBtn.dataset.rideMap, 10);
      const session = (state.rideSessions || []).find((x) => x.id === id);
      if (session) openRideMapModal(session);
      return;
    }
    const btn = ev.target.closest("button[data-ride-del]");
    if (!btn) return;
    const id = parseInt(btn.dataset.rideDel, 10);
    const res = await fetch(`/api/rides/${id}`, {
      method: "DELETE",
      headers: { "X-Requested-With": "fetch" },
    });
    if (res.ok) {
      showToast("운행 기록을 삭제했습니다.");
      await fetchRideAndCameras();
      fetchDashboard();
    }
  });

  el("btn-cam-map")?.addEventListener("click", () => openCameraMapModal());

  el("btn-cam-add")?.addEventListener("click", () => {
    el("cam-lat").value = "";
    el("cam-lng").value = "";
    el("cam-road").value = "";
    el("cam-dir").value = "";
    el("cam-speed").value = "50";
    el("cam-memo").value = "";
    openModal("cam-modal");
  });

  el("btn-cam-geo")?.addEventListener("click", () => {
    if (!navigator.geolocation) {
      showToast("이 브라우저는 위치 정보를 지원하지 않습니다.");
      return;
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        el("cam-lat").value = pos.coords.latitude.toFixed(6);
        el("cam-lng").value = pos.coords.longitude.toFixed(6);
        el("cam-road").value = "";
        el("cam-dir").value = "";
        el("cam-speed").value = "50";
        el("cam-memo").value = "현재 위치 제보";
        openModal("cam-modal");
      },
      () => showToast("위치 권한을 허용해 주세요.")
    );
  });

  el("cam-form")?.addEventListener("submit", async (ev) => {
    ev.preventDefault();
    const payload = {
      lat: parseFloat(el("cam-lat").value),
      lng: parseFloat(el("cam-lng").value),
      road_name: el("cam-road").value.trim(),
      direction: el("cam-dir").value.trim(),
      speed_limit: parseInt(el("cam-speed").value, 10) || 50,
      memo: el("cam-memo").value.trim(),
    };
    const res = await fetch("/api/cameras", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify(payload),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      showToast(data.error || "지점 등록 실패");
      return;
    }
    closeModal("cam-modal");
    showToast(data.duplicate ? "이미 50m 이내에 등록된 지점입니다." : "후면단속 지점이 등록되었습니다.");
    fetchRideAndCameras();
  });

  el("cam-search-input")?.addEventListener("input", () => {
    renderCameraTable();
  });

  el("btn-cam-auto-sync")?.addEventListener("click", async () => {
    const btn = el("btn-cam-auto-sync");
    const mode = el("cam-sync-mode")?.value || "rear_nationwide";
    const region = (el("cam-sync-region")?.value || "").trim();
    if (mode === "region_all" && region.length < 2) {
      showToast("지역 전체 동기화 시 지역명(예: 파주시, 고양시)을 입력하세요.");
      el("cam-sync-region")?.focus();
      return;
    }
    const orig = btn.textContent;
    btn.disabled = true;
    btn.textContent = "⏳ 공공데이터 동기화 중...";
    try {
      const res = await fetch("/api/cameras/auto-sync", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
        body: JSON.stringify({ mode, region }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        showToast(data.error || "공공데이터 자동 동기화 실패");
        return;
      }
      const st = data.stats || {};
      showToast(`공공데이터 동기화 완료! 신규 +${st.added || 0}건 (중복 ${st.skipped || 0}건 · 총 ${st.total_in_db || 0}건)`);
      fetchRideAndCameras();
    } catch (_) {
      showToast("공공데이터 서버와 통신 중 오류가 발생했습니다.");
    } finally {
      btn.disabled = false;
      btn.textContent = orig;
    }
  });

  el("btn-cam-geocode")?.addEventListener("click", async () => {
    const q = (el("cam-geocode-input")?.value || "").trim();
    const box = el("cam-geocode-results");
    if (q.length < 2) {
      showToast("장소명이나 도로명을 2글자 이상 입력하세요.");
      return;
    }
    const btn = el("btn-cam-geocode");
    btn.disabled = true;
    btn.textContent = "검색 중...";
    if (box) box.textContent = "";
    try {
      const res = await fetch(`/api/cameras/geocode?q=${encodeURIComponent(q)}`);
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        showToast(data.error || "좌표 검색 실패");
        return;
      }
      const items = data.items || [];
      if (!items.length) {
        showToast("검색된 장소가 없습니다. 시/군명과 함께 입력해 보세요.");
        return;
      }
      if (box) {
        items.forEach((it) => {
          const itemBtn = document.createElement("button");
          itemBtn.type = "button";
          itemBtn.className = "btn btn-ghost btn-sm";
          itemBtn.style.textAlign = "left";
          itemBtn.style.justifyContent = "flex-start";
          itemBtn.textContent = `📍 ${it.title}${it.address ? ` (${it.address})` : ""}`;
          itemBtn.addEventListener("click", () => {
            el("cam-lat").value = Number(it.lat).toFixed(6);
            el("cam-lng").value = Number(it.lng).toFixed(6);
            if (!el("cam-road").value.trim()) {
              el("cam-road").value = it.title;
            }
            box.textContent = "";
            showToast(`좌표가 입력되었습니다 (${Number(it.lat).toFixed(5)}, ${Number(it.lng).toFixed(5)})`);
          });
          box.appendChild(itemBtn);
        });
      }
    } finally {
      btn.disabled = false;
      btn.textContent = "검색";
    }
  });

  el("cam-csv-input")?.addEventListener("change", async (ev) => {
    const file = ev.target.files?.[0];
    ev.target.value = "";
    if (!file) return;
    const buf = await file.arrayBuffer();
    let text = "";
    try {
      text = new TextDecoder("utf-8", { fatal: true }).decode(buf);
    } catch (_) {
      text = new TextDecoder("euc-kr").decode(buf);
    }
    const items = parseKoreanCameraCsv(text);
    if (!items.length) {
      showToast("위도·경도 컬럼이 포함된 CSV가 아니거나 가져올 후면단속 항목이 없습니다.");
      return;
    }
    const res = await fetch("/api/cameras/import", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify({ items }),
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      showToast(data.error || "CSV 가져오기 실패");
      return;
    }
    showToast(`후면단속 지점 ${data.added || 0}건 등록 (중복/제외 ${data.skipped || 0}건)`);
    fetchRideAndCameras();
  });

  el("cam-tbody")?.addEventListener("click", async (ev) => {
    const btn = ev.target.closest("button[data-cam-del]");
    if (!btn) return;
    const id = parseInt(btn.dataset.camDel, 10);
    const res = await fetch(`/api/cameras/${id}`, {
      method: "DELETE",
      headers: { "X-Requested-With": "fetch" },
    });
    if (res.ok) {
      showToast("단속 지점을 삭제했습니다.");
      fetchRideAndCameras();
    } else {
      showToast("본인이 제보한 지점 또는 관리자만 삭제할 수 있습니다.");
    }
  });
}

bindRiderProEvents();

// =========================
// GPS 경로 SVG 타임라인 모달 & 웹 실시간 운행 스톱워치
// =========================

const MAP_TILE_CACHE = new Map();
let mapViewState = {
  session: null,
  pts: [],
  markers: [],
  zoom: 14,
  centerLat: 37.716,
  centerLng: 126.753,
  selectedMarkerIdx: -1,
  dragging: false,
  dragStartX: 0,
  dragStartY: 0,
  dragStartLat: 0,
  dragStartLng: 0,
  dragMoved: false,
  boundControls: false,
  dayNet: 0,
  dayCount: 0,
  attribution: "© OpenStreetMap 기여자",
};

function latLngToWorldPx(lat, lng, zoom) {
  const scale = 256 * Math.pow(2, zoom);
  const x = ((lng + 180) / 360) * scale;
  const sinLat = Math.sin((lat * Math.PI) / 180);
  const clamped = Math.max(-0.9999, Math.min(0.9999, sinLat));
  const y = (0.5 - Math.log((1 + clamped) / (1 - clamped)) / (4 * Math.PI)) * scale;
  return [x, y];
}

function worldPxToLatLng(wx, wy, zoom) {
  const scale = 256 * Math.pow(2, zoom);
  const lng = (wx / scale) * 360 - 180;
  const n = Math.PI - (2 * Math.PI * wy) / scale;
  const lat = (180 / Math.PI) * Math.atan(0.5 * (Math.exp(n) - Math.exp(-n)));
  return [lat, lng];
}

function fmtCookDuration(sec) {
  const s = Math.max(0, Math.round(Number(sec || 0)));
  if (s <= 0) return "";
  const m = Math.floor(s / 60);
  const r = s % 60;
  return m > 0 ? `조리 ${m}분 ${r}초` : `조리 ${r}초`;
}

function parseRideMarkers(evs, pts) {
  const out = [];
  let pSeq = 0;
  let dSeq = 0;
  for (const m of evs || []) {
    if (typeof m?.lat !== "number" || typeof m?.lng !== "number") continue;
    const t = String(m.t || "");
    const rawLabel = String(m.l || "");
    let plat = String(m.plat || "");
    if (!plat) {
      if (rawLabel.includes("쿠팡")) plat = "쿠팡";
      else if (rawLabel.includes("배민")) plat = "배민";
    }
    let seq = Number(m.seq || 0);
    if (t === "pickup") {
      pSeq += 1;
      if (!seq) seq = pSeq;
    } else if (t === "deliver") {
      dSeq += 1;
      if (!seq) seq = dSeq;
    }
    let trackIdx = typeof m.idx === "number" ? m.idx : -1;
    if (trackIdx < 0 && pts.length > 0) {
      let best = 0;
      let bestD = Infinity;
      for (let i = 0; i < pts.length; i++) {
        const dLat = pts[i][0] - m.lat;
        const dLng = pts[i][1] - m.lng;
        const d2 = dLat * dLat + dLng * dLng;
        if (d2 < bestD) { bestD = d2; best = i; }
      }
      trackIdx = best;
    }
    out.push({
      t,
      lat: m.lat,
      lng: m.lng,
      label: rawLabel,
      plat,
      seq,
      cook: Number(m.cook || 0),
      tm: String(m.tm || ""),
      idx: trackIdx,
    });
  }
  return out;
}

function fitRideMapBounds() {
  const canvas = el("ride-map-canvas");
  const W = canvas.clientWidth || 680;
  const H = canvas.clientHeight || 410;
  const allCoords = [];
  for (const p of mapViewState.pts) allCoords.push([p[0], p[1]]);
  for (const m of mapViewState.markers) allCoords.push([m.lat, m.lng]);
  if (allCoords.length === 0) {
    mapViewState.centerLat = 37.716;
    mapViewState.centerLng = 126.753;
    mapViewState.zoom = 13;
    return;
  }
  let minLat = Infinity, maxLat = -Infinity, minLng = Infinity, maxLng = -Infinity;
  for (const [lat, lng] of allCoords) {
    if (lat < minLat) minLat = lat;
    if (lat > maxLat) maxLat = lat;
    if (lng < minLng) minLng = lng;
    if (lng > maxLng) maxLng = lng;
  }
  mapViewState.centerLat = (minLat + maxLat) / 2;
  mapViewState.centerLng = (minLng + maxLng) / 2;
  let bestZ = 16;
  for (let z = 17; z >= 10; z--) {
    const [x1, y1] = latLngToWorldPx(maxLat, minLng, z);
    const [x2, y2] = latLngToWorldPx(minLat, maxLng, z);
    if (Math.abs(x2 - x1) <= W * 0.78 && Math.abs(y2 - y1) <= H * 0.76) {
      bestZ = z;
      break;
    }
    bestZ = z;
  }
  mapViewState.zoom = Math.max(11, Math.min(17, bestZ));
}

function requestMapTile(z, x, y) {
  const key = `${z}/${x}/${y}`;
  const cached = MAP_TILE_CACHE.get(key);
  if (cached) return cached;
  const entry = { img: null, loading: true, failed: false };
  MAP_TILE_CACHE.set(key, entry);
  fetch(`/api/map-tiles/${z}/${x}/${y}.png?v=vw`, { credentials: "same-origin" })
    .then((resp) => {
      if (!resp.ok) throw new Error("tile fail");
      const attr = resp.headers.get("X-Map-Attribution");
      if (attr === "vworld") {
        mapViewState.attribution = "출처: 국토교통부 브이월드";
        const aEl = el("ride-map-attrib");
        if (aEl) aEl.textContent = mapViewState.attribution;
      }
      return resp.blob();
    })
    .then((blob) => {
      const url = URL.createObjectURL(blob);
      const img = new Image();
      img.onload = () => {
        entry.img = img;
        entry.loading = false;
        URL.revokeObjectURL(url);
        renderRideMapCanvas();
      };
      img.onerror = () => {
        entry.loading = false;
        entry.failed = true;
        URL.revokeObjectURL(url);
      };
      img.src = url;
    })
    .catch(() => {
      entry.loading = false;
      entry.failed = true;
    });
  return entry;
}

function drawRoundedRect(ctx, x, y, w, h, r) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + w - r, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + r);
  ctx.lineTo(x + w, y + h - r);
  ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
  ctx.lineTo(x + r, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - r);
  ctx.lineTo(x, y + r);
  ctx.quadraticCurveTo(x, y, x + r, y);
  ctx.closePath();
}

function renderRideMapCanvas(targetCtx, targetW, targetH) {
  const canvas = el("ride-map-canvas");
  if (!canvas) return;
  const dpr = window.devicePixelRatio || 1;
  const W = targetW || canvas.clientWidth || 680;
  const H = targetH || canvas.clientHeight || 410;
  let ctx = targetCtx;
  if (!ctx) {
    if (canvas.width !== Math.round(W * dpr) || canvas.height !== Math.round(H * dpr)) {
      canvas.width = Math.round(W * dpr);
      canvas.height = Math.round(H * dpr);
    }
    ctx = canvas.getContext("2d");
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  }

  ctx.fillStyle = "#e2e8f0";
  ctx.fillRect(0, 0, W, H);

  const z = mapViewState.zoom;
  const [cx, cy] = latLngToWorldPx(mapViewState.centerLat, mapViewState.centerLng, z);
  const topLeftX = cx - W / 2;
  const topLeftY = cy - H / 2;

  const minTileX = Math.floor(topLeftX / 256);
  const maxTileX = Math.floor((topLeftX + W) / 256);
  const minTileY = Math.floor(topLeftY / 256);
  const maxTileY = Math.floor((topLeftY + H) / 256);
  const maxCoord = Math.pow(2, z);

  for (let tx = minTileX; tx <= maxTileX; tx++) {
    for (let ty = minTileY; ty <= maxTileY; ty++) {
      if (tx < 0 || ty < 0 || tx >= maxCoord || ty >= maxCoord) continue;
      const drawX = Math.floor(tx * 256 - topLeftX);
      const drawY = Math.floor(ty * 256 - topLeftY);
      const tile = requestMapTile(z, tx, ty);
      if (tile.img) {
        ctx.drawImage(tile.img, drawX, drawY, 256, 256);
      } else {
        ctx.fillStyle = "#eef2f6";
        ctx.fillRect(drawX, drawY, 256, 256);
        ctx.strokeStyle = "#dbe2ea";
        ctx.strokeRect(drawX, drawY, 256, 256);
      }
    }
  }

  // 부드러운 반투명 레이어로 동선·번호 배지 가독성 극대화
  ctx.fillStyle = "rgba(255, 255, 255, 0.14)";
  ctx.fillRect(0, 0, W, H);

  const toScreen = (lat, lng) => {
    const [wx, wy] = latLngToWorldPx(lat, lng, z);
    return [wx - topLeftX, wy - topLeftY];
  };

  const pts = mapViewState.pts;
  const markers = mapViewState.markers;

  if (pts.length >= 2) {
    // 외곽선(흰 테두리) + 차콜 주행선
    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    ctx.beginPath();
    pts.forEach((p, i) => {
      const [sx, sy] = toScreen(p[0], p[1]);
      if (i === 0 || p[2] === 1) ctx.moveTo(sx, sy);
      else ctx.lineTo(sx, sy);
    });
    ctx.strokeStyle = "rgba(255,255,255,0.85)";
    ctx.lineWidth = 6.5;
    ctx.stroke();

    ctx.strokeStyle = "#334155";
    ctx.lineWidth = 3.6;
    ctx.stroke();

    // 선택된 마커 구간 파란색 하이라이트
    const sel = markers[mapViewState.selectedMarkerIdx];
    if (sel && sel.idx >= 0) {
      let fromIdx = sel.idx;
      let toIdx = sel.idx;
      if (sel.t === "pickup") {
        const nextDeliv = markers.find((m) => m.t === "deliver" && m.seq === sel.seq);
        if (nextDeliv && nextDeliv.idx > fromIdx) toIdx = nextDeliv.idx;
      } else if (sel.t === "deliver") {
        const prevPick = markers.find((m) => m.t === "pickup" && m.seq === sel.seq);
        if (prevPick && prevPick.idx >= 0 && prevPick.idx < toIdx) fromIdx = prevPick.idx;
      }
      if (toIdx > fromIdx) {
        ctx.beginPath();
        for (let i = fromIdx; i <= toIdx && i < pts.length; i++) {
          const [sx, sy] = toScreen(pts[i][0], pts[i][1]);
          if (i === fromIdx || pts[i][2] === 1) ctx.moveTo(sx, sy);
          else ctx.lineTo(sx, sy);
        }
        ctx.strokeStyle = "#2563eb";
        ctx.lineWidth = 5;
        ctx.stroke();
      }
    }

    // 출발(초록) / 도착(빨강) 점
    const [s0x, s0y] = toScreen(pts[0][0], pts[0][1]);
    const [e0x, e0y] = toScreen(pts[pts.length - 1][0], pts[pts.length - 1][1]);
    for (const [px, py, col] of [[s0x, s0y, "#10b981"], [e0x, e0y, "#ef4444"]]) {
      ctx.beginPath();
      ctx.arc(px, py, 6, 0, Math.PI * 2);
      ctx.fillStyle = col;
      ctx.fill();
      ctx.lineWidth = 2;
      ctx.strokeStyle = "#ffffff";
      ctx.stroke();
    }
  } else if (markers.length === 0) {
    drawRoundedRect(ctx, W / 2 - 190, H / 2 - 22, 380, 44, 10);
    ctx.fillStyle = "rgba(15, 23, 42, 0.85)";
    ctx.fill();
    ctx.fillStyle = "#e2e8f0";
    ctx.font = "600 13px sans-serif";
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    ctx.fillText("GPS 경로 포인트가 없는 기록입니다 (앱 실외 운행 시 자동 기록)", W / 2, H / 2);
  }

  // 번호 마커 그리기 (🟨 픽업 번호 / ⬛ 전달 번호 / 🔴 단속)
  mapViewState.markerHitBoxes = [];
  markers.forEach((m, idx) => {
    const [mx, my] = toScreen(m.lat, m.lng);
    const isSel = idx === mapViewState.selectedMarkerIdx;
    const size = isSel ? 26 : 22;
    const x = mx - size / 2;
    const y = my - size / 2;
    mapViewState.markerHitBoxes.push({ idx, x, y, w: size, h: size, mx, my });

    ctx.save();
    ctx.shadowColor = "rgba(15, 23, 42, 0.35)";
    ctx.shadowBlur = 4;
    ctx.shadowOffsetY = 2;
    if (m.t === "pickup") {
      drawRoundedRect(ctx, x, y, size, size, 6);
      ctx.fillStyle = "#facc15";
      ctx.fill();
      ctx.lineWidth = isSel ? 2.5 : 1.5;
      ctx.strokeStyle = isSel ? "#2563eb" : "#854d0e";
      ctx.stroke();
      ctx.shadowColor = "transparent";
      ctx.fillStyle = "#0f172a";
      ctx.font = "800 12px sans-serif";
      ctx.textAlign = "center";
      ctx.textBaseline = "middle";
      ctx.fillText(String(m.seq || "P"), mx, my + 0.5);
    } else if (m.t === "deliver") {
      drawRoundedRect(ctx, x, y, size, size, 6);
      ctx.fillStyle = "#0f172a";
      ctx.fill();
      ctx.lineWidth = isSel ? 2.5 : 1.5;
      ctx.strokeStyle = isSel ? "#38bdf8" : "#facc15";
      ctx.stroke();
      ctx.shadowColor = "transparent";
      ctx.fillStyle = "#facc15";
      ctx.font = "800 12px sans-serif";
      ctx.textAlign = "center";
      ctx.textBaseline = "middle";
      ctx.fillText(String(m.seq || "D"), mx, my + 0.5);
    } else {
      ctx.beginPath();
      ctx.arc(mx, my, 10, 0, Math.PI * 2);
      ctx.fillStyle = "#dc2626";
      ctx.fill();
      ctx.lineWidth = 1.8;
      ctx.strokeStyle = "#ffffff";
      ctx.stroke();
      ctx.shadowColor = "transparent";
      ctx.fillStyle = "#ffffff";
      ctx.font = "700 10px sans-serif";
      ctx.textAlign = "center";
      ctx.textBaseline = "middle";
      ctx.fillText("📷", mx, my + 0.5);
    }
    ctx.restore();
  });

  // 선택된 마커 말풍선 콜아웃 (스크린샷 스타일: [쿠팡] [픽업] 조리 19초)
  if (mapViewState.selectedMarkerIdx >= 0 && mapViewState.selectedMarkerIdx < markers.length) {
    const m = markers[mapViewState.selectedMarkerIdx];
    const [mx, my] = toScreen(m.lat, m.lng);
    const platText = m.plat || "배달";
    const typeText = m.t === "pickup" ? "픽업" : m.t === "deliver" ? "전달" : "단속";
    const extraText = m.t === "pickup"
      ? (fmtCookDuration(m.cook) || m.tm || `#${m.seq}`)
      : (m.tm || m.label || `#${m.seq}`);

    ctx.font = "700 12px sans-serif";
    const platW = ctx.measureText(platText).width + 14;
    const typeW = ctx.measureText(typeText).width + 14;
    const extraW = extraText ? ctx.measureText(extraText).width + 14 : 0;
    const totalW = platW + typeW + extraW + 14;
    const pillH = 28;
    const px = Math.max(8, Math.min(W - totalW - 8, mx - totalW / 2));
    const py = Math.max(8, my - 46);

    ctx.save();
    ctx.shadowColor = "rgba(15, 23, 42, 0.45)";
    ctx.shadowBlur = 8;
    ctx.shadowOffsetY = 3;
    drawRoundedRect(ctx, px, py, totalW, pillH, 8);
    ctx.fillStyle = "rgba(15, 23, 42, 0.94)";
    ctx.fill();
    ctx.shadowColor = "transparent";

    // 플랫폼 배지
    drawRoundedRect(ctx, px + 4, py + 4, platW, pillH - 8, 5);
    ctx.fillStyle = platText === "쿠팡" ? "#0284c7" : platText === "배민" ? "#14b8a6" : "#475569";
    ctx.fill();
    ctx.fillStyle = "#ffffff";
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    ctx.fillText(platText, px + 4 + platW / 2, py + pillH / 2 + 0.5);

    // 픽업/전달 배지
    drawRoundedRect(ctx, px + 6 + platW, py + 4, typeW, pillH - 8, 5);
    ctx.fillStyle = m.t === "pickup" ? "#facc15" : m.t === "deliver" ? "#334155" : "#dc2626";
    ctx.fill();
    ctx.fillStyle = m.t === "pickup" ? "#0f172a" : "#facc15";
    ctx.fillText(typeText, px + 6 + platW + typeW / 2, py + pillH / 2 + 0.5);

    // 상세 텍스트 (조리시간 / 시각)
    if (extraText) {
      ctx.fillStyle = "#f8fafc";
      ctx.textAlign = "left";
      ctx.fillText(extraText, px + 12 + platW + typeW, py + pillH / 2 + 0.5);
    }
    ctx.restore();
  }
}

function bindRideMapEventsOnce() {
  if (mapViewState.boundControls) return;
  mapViewState.boundControls = true;
  const canvas = el("ride-map-canvas");
  if (!canvas) return;

  el("btn-map-zoom-in")?.addEventListener("click", () => {
    mapViewState.zoom = Math.min(18, mapViewState.zoom + 1);
    renderRideMapCanvas();
  });
  el("btn-map-zoom-out")?.addEventListener("click", () => {
    mapViewState.zoom = Math.max(10, mapViewState.zoom - 1);
    renderRideMapCanvas();
  });
  el("btn-map-fit")?.addEventListener("click", () => {
    fitRideMapBounds();
    renderRideMapCanvas();
  });
  el("btn-map-export-png")?.addEventListener("click", exportRideMapPng);
  el("btn-map-export-video")?.addEventListener("click", exportRideMapVideo);
  el("btn-map-merge-day")?.addEventListener("click", () => {
    const cur = mapViewState.session;
    if (!cur) return;
    const sameDay = (state.rideSessions || []).filter((x) => x.work_date === cur.work_date);
    if (sameDay.length >= 2) {
      openRideMapModal(mergeRideSessionsForDate(sameDay));
    }
  });

  const startDrag = (clientX, clientY) => {
    mapViewState.dragging = true;
    mapViewState.dragMoved = false;
    mapViewState.dragStartX = clientX;
    mapViewState.dragStartY = clientY;
    mapViewState.dragStartLat = mapViewState.centerLat;
    mapViewState.dragStartLng = mapViewState.centerLng;
  };
  const moveDrag = (clientX, clientY) => {
    if (!mapViewState.dragging) return;
    const dx = clientX - mapViewState.dragStartX;
    const dy = clientY - mapViewState.dragStartY;
    if (Math.abs(dx) > 4 || Math.abs(dy) > 4) mapViewState.dragMoved = true;
    const [wx, wy] = latLngToWorldPx(mapViewState.dragStartLat, mapViewState.dragStartLng, mapViewState.zoom);
    const [nLat, nLng] = worldPxToLatLng(wx - dx, wy - dy, mapViewState.zoom);
    mapViewState.centerLat = Math.max(32.5, Math.min(39.0, nLat));
    mapViewState.centerLng = Math.max(124.0, Math.min(132.0, nLng));
    renderRideMapCanvas();
  };
  const endDrag = (clientX, clientY) => {
    if (!mapViewState.dragging) return;
    mapViewState.dragging = false;
    if (!mapViewState.dragMoved) {
      const rect = canvas.getBoundingClientRect();
      const x = clientX - rect.left;
      const y = clientY - rect.top;
      let hit = -1;
      for (let i = (mapViewState.markerHitBoxes || []).length - 1; i >= 0; i--) {
        const b = mapViewState.markerHitBoxes[i];
        if (x >= b.x - 6 && x <= b.x + b.w + 6 && y >= b.y - 6 && y <= b.y + b.h + 6) {
          hit = b.idx;
          break;
        }
      }
      mapViewState.selectedMarkerIdx = hit;
      renderRideMapCanvas();
    }
  };

  canvas.addEventListener("pointerdown", (e) => {
    canvas.setPointerCapture(e.pointerId);
    startDrag(e.clientX, e.clientY);
  });
  canvas.addEventListener("pointermove", (e) => moveDrag(e.clientX, e.clientY));
  canvas.addEventListener("pointerup", (e) => endDrag(e.clientX, e.clientY));
  canvas.addEventListener("wheel", (e) => {
    e.preventDefault();
    const delta = e.deltaY < 0 ? 1 : -1;
    const nextZ = Math.max(10, Math.min(18, mapViewState.zoom + delta));
    if (nextZ !== mapViewState.zoom) {
      mapViewState.zoom = nextZ;
      renderRideMapCanvas();
    }
  }, { passive: false });
}

function exportRideMapPng() {
  const s = mapViewState.session;
  if (!s) return;
  const W = 1080;
  const headerH = 190;
  const mapH = 1220;
  const footerH = 56;
  const out = document.createElement("canvas");
  out.width = W;
  out.height = headerH + mapH + footerH;
  const ctx = out.getContext("2d");
  ctx.imageSmoothingEnabled = true;
  ctx.imageSmoothingQuality = "high";

  // 상단 다크 헤더 (Full HD 공유 카드)
  ctx.fillStyle = "#0b1120";
  ctx.fillRect(0, 0, W, headerH);
  drawRoundedRect(ctx, 44, 24, W - 88, 56, 14);
  ctx.fillStyle = "#131c31";
  ctx.fill();
  ctx.fillStyle = "#f8fafc";
  ctx.font = "700 22px sans-serif";
  ctx.textAlign = "center";
  ctx.textBaseline = "middle";
  const mergeBadge = s.merged_count > 1 ? ` (${s.merged_count}회 통합)` : "";
  ctx.fillText(
    `배달장부  ·  ${s.work_date}${mergeBadge}  ·  ${s.started_at || ""} ~ ${s.ended_at || ""}  ·  ${fmtDurationHM(s.duration_sec)}`,
    W / 2,
    52
  );

  ctx.font = "800 38px sans-serif";
  const countStr = `${mapViewState.dayCount > 0 ? mapViewState.dayCount : (s.completed_orders || 0)}건`;
  const payStr = mapViewState.dayNet > 0 ? `${Number(mapViewState.dayNet).toLocaleString("ko-KR")}원` : "";
  if (payStr) {
    const lStr = `${countStr}  ·  `;
    const lw = ctx.measureText(lStr).width;
    const rw = ctx.measureText(payStr).width;
    const sx = (W - lw - rw) / 2;
    ctx.textAlign = "left";
    ctx.fillStyle = "#f8fafc";
    ctx.fillText(lStr, sx, 120);
    ctx.fillStyle = "#facc15";
    ctx.fillText(payStr, sx + lw, 120);
  } else {
    ctx.fillStyle = "#f8fafc";
    ctx.fillText(countStr, W / 2, 120);
  }

  ctx.font = "600 20px sans-serif";
  ctx.textAlign = "center";
  ctx.fillStyle = "#94a3b8";
  ctx.fillText(
    `${Number(s.distance_km || 0).toFixed(1)}km · 콜대기 ${fmtDurationHM(s.wait_call_sec || 0)} · 조리대기 ${fmtDurationHM(s.wait_cook_sec || 0)} · 배달 ${fmtDurationHM(s.delivering_sec || 0)}`,
    W / 2,
    162
  );

  // 지도 영역 고화질 렌더링
  ctx.save();
  ctx.translate(0, headerH);
  renderRideMapCanvas(ctx, W, mapH);
  ctx.restore();

  // 하단 출처 바
  ctx.fillStyle = "#0b1120";
  ctx.fillRect(0, headerH + mapH, W, footerH);
  ctx.fillStyle = "#94a3b8";
  ctx.font = "600 17px sans-serif";
  ctx.textAlign = "left";
  ctx.fillText(mapViewState.attribution, 26, headerH + mapH + 30);
  ctx.textAlign = "right";
  ctx.fillText("yhlee.cloud", W - 26, headerH + mapH + 30);

  const a = document.createElement("a");
  a.download = `delivery-route-${s.work_date}.png`;
  a.href = out.toDataURL("image/png");
  a.click();
  showToast("고화질(1080p) PNG 이미지를 저장했습니다.");
}

function haversineKmWeb(lat1, lng1, lat2, lng2) {
  const R = 6371;
  const dLat = ((lat2 - lat1) * Math.PI) / 180;
  const dLng = ((lng2 - lng1) * Math.PI) / 180;
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos((lat1 * Math.PI) / 180) * Math.cos((lat2 * Math.PI) / 180) * Math.sin(dLng / 2) ** 2;
  return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
}

function appendInterpolatedLegWeb(outPts, fromLat, fromLng, toLat, toLng) {
  const dKm = haversineKmWeb(fromLat, fromLng, toLat, toLng);
  if (dKm <= 0.012) return;
  const steps = Math.max(1, Math.min(25, Math.ceil(dKm / 0.08)));
  for (let s = 1; s <= steps; s++) {
    const r = s / steps;
    outPts.push([fromLat + (toLat - fromLat) * r, fromLng + (toLng - fromLng) * r]);
  }
}

// 구버전 600점 GPS 상한으로 뒤쪽 경로가 잘려 마지막 점에 몰려 저장된 운행도
// 실제 픽업/전달 마커 좌표를 시간순으로 보간 연결해 전 구간이 끊김 없이 재생되도록 복원한다.
function reconstructTruncatedTailWeb(rawPts, rawMarkers) {
  if (!rawMarkers || !rawMarkers.length) return { pts: rawPts, markers: rawMarkers };
  if (!rawPts || rawPts.length < 2) {
    const routeMks = rawMarkers.filter((m) => m.t === "pickup" || m.t === "deliver");
    if (routeMks.length < 2) return { pts: rawPts || [], markers: rawMarkers };
    const outPts = [[routeMks[0].lat, routeMks[0].lng]];
    let curLat = routeMks[0].lat;
    let curLng = routeMks[0].lng;
    const outMks = rawMarkers.map((m) => {
      if (m.t === "pickup" || m.t === "deliver") {
        appendInterpolatedLegWeb(outPts, curLat, curLng, m.lat, m.lng);
        curLat = m.lat;
        curLng = m.lng;
        return { ...m, idx: outPts.length - 1 };
      }
      return { ...m, idx: outPts.length - 1 };
    });
    return { pts: outPts, markers: outMks };
  }

  const lastRawIdx = rawPts.length - 1;
  const anchor = rawPts[lastRawIdx];
  let tailCount = 0;
  let maxTailDist = 0;
  for (const m of rawMarkers) {
    if ((m.t === "pickup" || m.t === "deliver") && m.idx >= lastRawIdx) {
      tailCount++;
      const d = haversineKmWeb(anchor[0], anchor[1], m.lat, m.lng);
      if (d > maxTailDist) maxTailDist = d;
    }
  }
  if (tailCount < 2 && maxTailDist <= 0.08) {
    return { pts: rawPts, markers: rawMarkers };
  }

  const outPts = rawPts.slice();
  let curLat = anchor[0];
  let curLng = anchor[1];
  const outMks = rawMarkers.map((m) => {
    if ((m.t === "pickup" || m.t === "deliver") && m.idx >= lastRawIdx) {
      appendInterpolatedLegWeb(outPts, curLat, curLng, m.lat, m.lng);
      curLat = m.lat;
      curLng = m.lng;
      return { ...m, idx: outPts.length - 1 };
    }
    return m;
  });
  return { pts: outPts, markers: outMks };
}

function progressForDistanceFractionWeb(cumDist, pathKm, t) {
  if (cumDist.length < 2) return 0;
  if (t <= 0) return 0;
  if (t >= 1) return cumDist.length - 1;
  const target = t * pathKm;
  let lo = 0;
  let hi = cumDist.length - 1;
  while (lo < hi - 1) {
    const mid = (lo + hi) >> 1;
    if (cumDist[mid] <= target) lo = mid;
    else hi = mid;
  }
  const seg = cumDist[hi] - cumDist[lo];
  const frac = seg > 1e-9 ? Math.max(0, Math.min(1, (target - cumDist[lo]) / seg)) : 0;
  return lo + frac;
}

async function preloadWebMapTile(z, x, y) {
  const key = `${z}/${x}/${y}`;
  const cached = MAP_TILE_CACHE.get(key);
  if (cached && cached.img) return cached.img;
  try {
    const resp = await fetch(`/api/map-tiles/${z}/${x}/${y}.png?v=vw`, { credentials: "same-origin" });
    if (!resp.ok) return null;
    const attr = resp.headers.get("X-Map-Attribution");
    if (attr === "vworld") {
      mapViewState.attribution = "출처: 국토교통부 브이월드";
      const aEl = el("ride-map-attrib");
      if (aEl) aEl.textContent = mapViewState.attribution;
    }
    const blob = await resp.blob();
    const url = URL.createObjectURL(blob);
    return await new Promise((resolve) => {
      const img = new Image();
      img.onload = () => {
        URL.revokeObjectURL(url);
        MAP_TILE_CACHE.set(key, { img, loading: false, failed: false });
        resolve(img);
      };
      img.onerror = () => {
        URL.revokeObjectURL(url);
        resolve(null);
      };
      img.src = url;
    });
  } catch (_) {
    return null;
  }
}

async function exportRideMapVideo() {
  const s = mapViewState.session;
  const pts = mapViewState.pts || [];
  const markers = mapViewState.markers || [];
  if (!s || pts.length < 2) {
    showToast("GPS 이동 경로가 2개 이상 기록된 운행에서만 동영상을 만들 수 있습니다.");
    return;
  }
  if (typeof MediaRecorder === "undefined") {
    showToast("현재 브라우저가 동영상 녹화를 지원하지 않습니다. 최신 Chrome/Safari 또는 앱에서 이용해 주세요.");
    return;
  }
  const btn = el("btn-map-export-video");
  if (!btn || btn.disabled) return;
  const origLabel = btn.textContent;
  btn.disabled = true;

  const mimeCandidates = [
    "video/mp4;codecs=avc1.42E01E",
    "video/mp4",
    "video/webm;codecs=vp9",
    "video/webm;codecs=vp8",
    "video/webm",
  ];
  const chosenMime = mimeCandidates.find((m) => MediaRecorder.isTypeSupported(m)) || "";
  const ext = chosenMime.startsWith("video/mp4") ? "mp4" : "webm";

  try {
    const W = 1080;
    const H = 1920;
    const uiS = W / 720;
    const scaleFactor = 1.25;
    const tileSize = Math.round(256 * scaleFactor);

    let minLat = Infinity, maxLat = -Infinity, minLng = Infinity, maxLng = -Infinity;
    for (const p of pts) {
      if (p[0] < minLat) minLat = p[0];
      if (p[0] > maxLat) maxLat = p[0];
      if (p[1] < minLng) minLng = p[1];
      if (p[1] > maxLng) maxLng = p[1];
    }
    for (const m of markers) {
      if (m.lat < minLat) minLat = m.lat;
      if (m.lat > maxLat) maxLat = m.lat;
      if (m.lng < minLng) minLng = m.lng;
      if (m.lng > maxLng) maxLng = m.lng;
    }
    const ovLat = (minLat + maxLat) / 2;
    const ovLng = (minLng + maxLng) / 2;
    let ovZoom = 16;
    for (let z = 17; z >= 11; z--) {
      const [x1, y1] = latLngToWorldPx(maxLat, minLng, z);
      const [x2, y2] = latLngToWorldPx(minLat, maxLng, z);
      if (Math.abs(x2 - x1) * scaleFactor <= W * 0.78 && Math.abs(y2 - y1) * scaleFactor <= (H - 420) * 0.72) {
        ovZoom = z;
        break;
      }
      ovZoom = z;
    }
    const followZoom = Math.max(14, Math.min(16, ovZoom + 1));

    // 타일 목록 예열 (경로 + 픽업/전달 마커 좌표 전체 커버)
    const needed = new Map();
    const addViewTiles = (cLat, cLng, z) => {
      const [cx, cy] = latLngToWorldPx(cLat, cLng, z);
      const tlX = cx * scaleFactor - W / 2;
      const tlY = cy * scaleFactor - H / 2;
      const maxC = Math.pow(2, z);
      for (let tx = Math.floor(tlX / tileSize) - 1; tx <= Math.floor((tlX + W) / tileSize) + 1; tx++) {
        for (let ty = Math.floor(tlY / tileSize) - 1; ty <= Math.floor((tlY + H) / tileSize) + 1; ty++) {
          if (tx >= 0 && ty >= 0 && tx < maxC && ty < maxC) needed.set(`${z}/${tx}/${ty}`, [z, tx, ty]);
        }
      }
    };
    addViewTiles(ovLat, ovLng, ovZoom);
    const step = Math.max(1, Math.floor(pts.length / 36));
    for (let i = 0; i < pts.length; i += step) addViewTiles(pts[i][0], pts[i][1], followZoom);
    for (const m of markers) {
      if (m.t === "pickup" || m.t === "deliver") addViewTiles(m.lat, m.lng, followZoom);
    }
    addViewTiles(pts[pts.length - 1][0], pts[pts.length - 1][1], followZoom);

    const tileCoords = Array.from(needed.values()).slice(0, 260);
    for (let i = 0; i < tileCoords.length; i += 4) {
      btn.textContent = `🗺️ 고화질 타일 (${Math.min(tileCoords.length, i + 4)}/${tileCoords.length})`;
      await Promise.all(tileCoords.slice(i, i + 4).map(([z, tx, ty]) => preloadWebMapTile(z, tx, ty)));
    }

    // 거리·파란 배달 구간 사전 계산 (세션 경계 점프는 직선 이동선·거리 팽창 차단)
    const cumDist = [0];
    for (let i = 1; i < pts.length; i++) {
      const segKm = pts[i][2] === 1
        ? 0.05
        : haversineKmWeb(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1]);
      cumDist.push(cumDist[i - 1] + segKm);
    }
    const pathKm = Math.max(0.001, cumDist[cumDist.length - 1]);
    const dispTotalKm = Number(s.distance_km || 0) > 0.05 ? Number(s.distance_km) : pathKm;
    const officialDayCount = Number(mapViewState.dayCount || 0);
    const totalOrders = officialDayCount > 0
      ? officialDayCount
      : Math.max(Number(s.completed_orders || 0), markers.filter((m) => m.t === "deliver").length);
    const totalPay = Number(mapViewState.dayNet || 0);

    const isBlue = new Array(pts.length).fill(false);
    const sortedEv = markers.filter((m) => m.t === "pickup" || m.t === "deliver").sort((a, b) => a.idx - b.idx);
    if (!sortedEv.length) {
      for (let i = 1; i < pts.length; i++) isBlue[i] = pts[i][2] !== 1;
    } else {
      let carry = 0, ptr = 0;
      for (let i = 0; i < pts.length; i++) {
        if (i > 0 && pts[i][2] === 1) carry = 0;
        while (ptr < sortedEv.length && sortedEv[ptr].idx <= i) {
          if (sortedEv[ptr].t === "pickup") carry++;
          else carry = Math.max(0, carry - 1);
          ptr++;
        }
        if (i > 0 && pts[i][2] !== 1 && carry > 0) isBlue[i] = true;
      }
    }

    const canvas = document.createElement("canvas");
    canvas.width = W;
    canvas.height = H;
    const ctx = canvas.getContext("2d");
    ctx.imageSmoothingEnabled = true;
    ctx.imageSmoothingQuality = "high";

    const drawFrame = (camLat, camLng, zoom, progF, curOrd, curPay, curKm, curSec, showDot, outroAlpha = 0) => {
      ctx.fillStyle = "#e2e8f0";
      ctx.fillRect(0, 0, W, H);
      const [cx, cy] = latLngToWorldPx(camLat, camLng, zoom);
      const tlX = cx * scaleFactor - W / 2;
      const tlY = cy * scaleFactor - H / 2;
      const maxC = Math.pow(2, zoom);
      for (let tx = Math.floor(tlX / tileSize); tx <= Math.floor((tlX + W) / tileSize); tx++) {
        for (let ty = Math.floor(tlY / tileSize); ty <= Math.floor((tlY + H) / tileSize); ty++) {
          if (tx < 0 || ty < 0 || tx >= maxC || ty >= maxC) continue;
          const dx = Math.floor(tx * tileSize - tlX);
          const dy = Math.floor(ty * tileSize - tlY);
          const ent = MAP_TILE_CACHE.get(`${zoom}/${tx}/${ty}`);
          if (ent && ent.img) ctx.drawImage(ent.img, dx, dy, tileSize + 1, tileSize + 1);
          else {
            ctx.fillStyle = "#eef2f6";
            ctx.fillRect(dx, dy, tileSize, tileSize);
          }
        }
      }
      ctx.fillStyle = "rgba(255,255,255,0.08)";
      ctx.fillRect(0, 0, W, H);

      const toScr = (lat, lng) => {
        const [wx, wy] = latLngToWorldPx(lat, lng, zoom);
        return [wx * scaleFactor - tlX, wy * scaleFactor - tlY];
      };

      const maxIdx = Math.min(pts.length - 1, Math.max(0, Math.floor(progF)));
      const nextIdx = Math.min(pts.length - 1, maxIdx + 1);
      const frac = Math.max(0, Math.min(1, progF - maxIdx));
      const headLat = pts[maxIdx][0] + (pts[nextIdx][0] - pts[maxIdx][0]) * frac;
      const headLng = pts[maxIdx][1] + (pts[nextIdx][1] - pts[maxIdx][1]) * frac;
      const [hx, hy] = toScr(headLat, headLng);

      if (maxIdx >= 1 || frac > 0.01) {
        ctx.lineCap = "round";
        ctx.lineJoin = "round";
        ctx.beginPath();
        const [s0x, s0y] = toScr(pts[0][0], pts[0][1]);
        ctx.moveTo(s0x, s0y);
        for (let i = 1; i <= maxIdx; i++) {
          const [px, py] = toScr(pts[i][0], pts[i][1]);
          if (pts[i][2] === 1) ctx.moveTo(px, py);
          else ctx.lineTo(px, py);
        }
        if (nextIdx > maxIdx && pts[nextIdx][2] !== 1) {
          ctx.lineTo(hx, hy);
        }
        ctx.strokeStyle = "rgba(255,255,255,0.9)";
        ctx.lineWidth = 11 * uiS;
        ctx.stroke();
        ctx.strokeStyle = "#475569";
        ctx.lineWidth = 6.5 * uiS;
        ctx.stroke();

        ctx.beginPath();
        let inBlue = false;
        for (let i = 1; i <= maxIdx; i++) {
          if (isBlue[i] && pts[i][2] !== 1) {
            const [ax, ay] = toScr(pts[i - 1][0], pts[i - 1][1]);
            const [bx, by] = toScr(pts[i][0], pts[i][1]);
            if (!inBlue) ctx.moveTo(ax, ay);
            ctx.lineTo(bx, by);
            inBlue = true;
          } else inBlue = false;
        }
        if (nextIdx > maxIdx && isBlue[nextIdx] && pts[nextIdx][2] !== 1) {
          const [ax, ay] = toScr(pts[maxIdx][0], pts[maxIdx][1]);
          if (!inBlue) ctx.moveTo(ax, ay);
          ctx.lineTo(hx, hy);
        }
        ctx.strokeStyle = "#2563eb";
        ctx.lineWidth = 7.5 * uiS;
        ctx.stroke();
      }

      const passed = markers.filter((m) => m.idx <= maxIdx);
      for (const m of passed) {
        const [mx, my] = toScr(m.lat, m.lng);
        if (mx < -40 * uiS || mx > W + 40 * uiS || my < -40 * uiS || my > H + 40 * uiS) continue;
        if (m.t === "pickup" || m.t === "deliver") {
          const half = 18 * uiS;
          drawRoundedRect(ctx, mx - half, my - half, half * 2, half * 2, 8 * uiS);
          ctx.fillStyle = m.t === "pickup" ? "#facc15" : "#0f172a";
          ctx.fill();
          ctx.lineWidth = 2.5 * uiS;
          ctx.strokeStyle = m.t === "pickup" ? "#854d0e" : "#facc15";
          ctx.stroke();
          ctx.fillStyle = m.t === "pickup" ? "#0f172a" : "#facc15";
          ctx.font = `800 ${Math.round(19 * uiS)}px sans-serif`;
          ctx.textAlign = "center";
          ctx.textBaseline = "middle";
          ctx.fillText(String(m.seq || (m.t === "pickup" ? "P" : "D")), mx, my + 1);
        }
      }

      const recent = passed.slice(-2);
      const boxes = [];
      for (const m of recent) {
        const [mx, my] = toScr(m.lat, m.lng);
        if (mx < 10 || mx > W - 10 || my < 230 * uiS || my > H - 80 * uiS) continue;
        const plat = m.plat || "배달";
        const kind = m.t === "pickup" ? "픽업" : m.t === "deliver" ? "전달" : "단속";
        const extra = m.t === "pickup" ? (fmtCookDuration(m.cook) || m.tm || "") : (m.tm || "");
        ctx.font = `700 ${Math.round(18 * uiS)}px sans-serif`;
        const pW = ctx.measureText(plat).width + 20 * uiS;
        const kW = ctx.measureText(kind).width + 20 * uiS;
        const eW = extra ? ctx.measureText(extra).width + 20 * uiS : 0;
        const totW = pW + kW + eW + 22 * uiS;
        const pH = 42 * uiS;
        const px = Math.max(14 * uiS, Math.min(W - totW - 14 * uiS, mx - totW / 2));
        let py = Math.max(228 * uiS, Math.min(H - 130 * uiS, my - 70 * uiS));
        for (const prev of boxes) {
          if (px < prev.x + prev.w && px + totW > prev.x && py < prev.y + prev.h && py + pH > prev.y) {
            py = Math.max(228 * uiS, prev.y - pH - 8 * uiS);
          }
        }
        boxes.push({ x: px, y: py, w: totW, h: pH });
        drawRoundedRect(ctx, px, py, totW, pH, 10 * uiS);
        ctx.fillStyle = "rgba(15,23,42,0.95)";
        ctx.fill();
        drawRoundedRect(ctx, px + 6 * uiS, py + 6 * uiS, pW, pH - 12 * uiS, 6 * uiS);
        ctx.fillStyle = plat === "쿠팡" ? "#0284c7" : plat === "배민" ? "#14b8a6" : "#475569";
        ctx.fill();
        ctx.fillStyle = "#ffffff";
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";
        ctx.fillText(plat, px + 6 * uiS + pW / 2, py + pH / 2 + 1);
        drawRoundedRect(ctx, px + 11 * uiS + pW, py + 6 * uiS, kW, pH - 12 * uiS, 6 * uiS);
        ctx.fillStyle = m.t === "pickup" ? "#facc15" : "#334155";
        ctx.fill();
        ctx.fillStyle = m.t === "pickup" ? "#0f172a" : "#facc15";
        ctx.fillText(kind, px + 11 * uiS + pW + kW / 2, py + pH / 2 + 1);
        if (extra) {
          ctx.fillStyle = "#ffffff";
          ctx.textAlign = "left";
          ctx.fillText(extra, px + 20 * uiS + pW + kW, py + pH / 2 + 1);
        }
      }

      if (showDot) {
        ctx.beginPath();
        ctx.arc(hx, hy, 18 * uiS, 0, Math.PI * 2);
        ctx.fillStyle = "rgba(239,68,68,0.35)";
        ctx.fill();
        ctx.beginPath();
        ctx.arc(hx, hy, 11 * uiS, 0, Math.PI * 2);
        ctx.fillStyle = "#ef4444";
        ctx.fill();
        ctx.lineWidth = 3.5 * uiS;
        ctx.strokeStyle = "#ffffff";
        ctx.stroke();
      }

      drawRoundedRect(ctx, 26 * uiS, 34 * uiS, W - 52 * uiS, 58 * uiS, 16 * uiS);
      ctx.fillStyle = "rgba(15,23,42,0.93)";
      ctx.fill();
      ctx.fillStyle = "#f8fafc";
      ctx.font = `700 ${Math.round(20 * uiS)}px sans-serif`;
      ctx.textAlign = "center";
      ctx.textBaseline = "middle";
      const mergeTag = s.merged_count > 1 ? ` (${s.merged_count}회 통합)` : "";
      ctx.fillText(`배달장부  ·  ${s.work_date}${mergeTag}  ·  ${s.started_at || ""}~${s.ended_at || ""}  ·  ${fmtDurationHM(s.duration_sec)}`, W / 2, 63 * uiS);

      drawRoundedRect(ctx, 120 * uiS, 106 * uiS, W - 240 * uiS, 102 * uiS, 18 * uiS);
      ctx.fillStyle = "rgba(11,17,32,0.94)";
      ctx.fill();
      ctx.font = `800 ${Math.round(34 * uiS)}px sans-serif`;
      const cntTxt = `${curOrd}/${totalOrders}건`;
      if (totalPay > 0) {
        const lStr = `${cntTxt}  ·  `;
        const rStr = `${Math.round(curPay).toLocaleString("ko-KR")}원`;
        const lw = ctx.measureText(lStr).width;
        const rw = ctx.measureText(rStr).width;
        const sx = (W - lw - rw) / 2;
        ctx.textAlign = "left";
        ctx.fillStyle = "#f8fafc";
        ctx.fillText(lStr, sx, 146 * uiS);
        ctx.fillStyle = "#facc15";
        ctx.fillText(rStr, sx + lw, 146 * uiS);
      } else {
        ctx.textAlign = "center";
        ctx.fillStyle = "#f8fafc";
        ctx.fillText(cntTxt, W / 2, 146 * uiS);
      }
      ctx.font = `600 ${Math.round(20 * uiS)}px sans-serif`;
      ctx.textAlign = "center";
      ctx.fillStyle = "#cbd5e1";
      ctx.fillText(`${curKm.toFixed(1)}km  ·  ${fmtDurationHM(curSec)}`, W / 2, 184 * uiS);

      ctx.font = `600 ${Math.round(17 * uiS)}px sans-serif`;
      const attr = mapViewState.attribution || "출처: 국토교통부 브이월드";
      const aw = ctx.measureText(attr).width + 26 * uiS;
      drawRoundedRect(ctx, 20 * uiS, H - 60 * uiS, aw, 38 * uiS, 10 * uiS);
      ctx.fillStyle = "rgba(15,23,42,0.84)";
      ctx.fill();
      ctx.fillStyle = "#e2e8f0";
      ctx.textAlign = "left";
      ctx.fillText(attr, 33 * uiS, H - 41 * uiS);

      // 우하단 상시 브랜드 워터마크 (yhlee.cloud)
      const brand = "yhlee.cloud";
      ctx.font = `700 ${Math.round(17 * uiS)}px sans-serif`;
      const bw = ctx.measureText(brand).width + 28 * uiS;
      drawRoundedRect(ctx, W - 20 * uiS - bw, H - 60 * uiS, bw, 38 * uiS, 10 * uiS);
      ctx.fillStyle = "rgba(15,23,42,0.86)";
      ctx.fill();
      ctx.fillStyle = "#facc15";
      ctx.textAlign = "center";
      ctx.fillText(brand, W - 20 * uiS - bw / 2, H - 41 * uiS);

      // 엔딩 아웃트로 운행 요약표(시·분) + yhlee.cloud 시그니처 카드 (마지막 4초 페이드인)
      if (outroAlpha > 0.01) {
        ctx.save();
        ctx.globalAlpha = Math.max(0, Math.min(1, outroAlpha));
        const slideY = (1 - outroAlpha) * 26 * uiS;
        const cardW = W - 48 * uiS;
        const cardH = 204 * uiS;
        const cardX = 24 * uiS;
        const cardY = H - 280 * uiS + slideY;
        drawRoundedRect(ctx, cardX, cardY, cardW, cardH, 20 * uiS);
        ctx.fillStyle = "rgba(11,17,32,0.94)";
        ctx.fill();
        ctx.lineWidth = 2.2 * uiS;
        ctx.strokeStyle = "rgba(250,204,21,0.72)";
        ctx.stroke();

        // 상단 4열 요약표 헤더 (운행시간 · 콜대기 · 조리대기 · 배달중)
        const innerPad = 14 * uiS;
        const tableW = cardW - innerPad * 2;
        const colW = tableW / 4;
        drawRoundedRect(ctx, cardX + innerPad, cardY + 12 * uiS, tableW, 34 * uiS, 9 * uiS);
        ctx.fillStyle = "rgba(30,41,59,0.78)";
        ctx.fill();

        const cols = [
          { label: "운행시간", val: fmtDurationHM(s.duration_sec || 0), color: "#f8fafc" },
          { label: "콜대기", val: fmtDurationHM(s.wait_call_sec || 0), color: "#38bdf8" },
          { label: "조리대기", val: fmtDurationHM(s.wait_cook_sec || 0), color: "#f59e0b" },
          { label: "배달중", val: fmtDurationHM(s.delivering_sec || 0), color: "#34d399" },
        ];
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";
        cols.forEach((col, i) => {
          const colCx = cardX + innerPad + colW * (i + 0.5);
          ctx.fillStyle = "#94a3b8";
          ctx.font = `700 ${Math.round(15.5 * uiS)}px sans-serif`;
          ctx.fillText(col.label, colCx, cardY + 29 * uiS);
          ctx.fillStyle = col.color;
          ctx.font = `800 ${Math.round(21 * uiS)}px sans-serif`;
          ctx.fillText(col.val, colCx, cardY + 72 * uiS);
        });

        // 3색 단계 비율 바 (콜대기 / 조리대기 / 배달중)
        const barX = cardX + 20 * uiS;
        const barY = cardY + 97 * uiS;
        const barW = cardW - 40 * uiS;
        const barH = 7 * uiS;
        const cS = Math.max(0, Number(s.wait_call_sec || 0));
        const kS = Math.max(0, Number(s.wait_cook_sec || 0));
        const dS = Math.max(0, Number(s.delivering_sec || 0));
        const totS = Math.max(1, cS + kS + dS);
        const wCall = (cS / totS) * barW;
        const wCook = (kS / totS) * barW;
        ctx.save();
        drawRoundedRect(ctx, barX, barY, barW, barH, 4 * uiS);
        ctx.clip();
        ctx.fillStyle = "#38bdf8";
        ctx.fillRect(barX, barY, wCall, barH);
        ctx.fillStyle = "#f59e0b";
        ctx.fillRect(barX + wCall, barY, wCook, barH);
        ctx.fillStyle = "#34d399";
        ctx.fillRect(barX + wCall + wCook, barY, barW - wCall - wCook, barH);
        ctx.restore();

        // 하단 yhlee.cloud 브랜드 & 주행·완료 요약
        ctx.fillStyle = "#facc15";
        ctx.font = `800 ${Math.round(31 * uiS)}px sans-serif`;
        ctx.fillText("yhlee.cloud", W / 2, cardY + 138 * uiS);
        ctx.fillStyle = "#cbd5e1";
        ctx.font = `700 ${Math.round(16 * uiS)}px sans-serif`;
        ctx.fillText(`주행 ${dispTotalKm.toFixed(1)}km  ·  완료 ${totalOrders}건  ·  오늘도 안전운행 수고하셨습니다`, W / 2, cardY + 178 * uiS);
        ctx.restore();
      }
    };

    const stream = canvas.captureStream(30);
    const recorder = chosenMime
      ? new MediaRecorder(stream, { mimeType: chosenMime, videoBitsPerSecond: 10_000_000 })
      : new MediaRecorder(stream);
    const chunks = [];
    recorder.ondataavailable = (ev) => {
      if (ev.data && ev.data.size > 0) chunks.push(ev.data);
    };
    const stoppedPromise = new Promise((resolve) => {
      recorder.onstop = resolve;
    });

    recorder.start(200);

    const introMs = 1000;
    const rideMs = Math.min(24000, Math.max(14000, (12 + Math.floor(totalOrders / 4)) * 1000));
    const zoomOutMs = 1000;
    const outroMs = 4000;
    const totalMs = introMs + rideMs + zoomOutMs + outroMs;
    const startTime = performance.now();
    let smLat = pts[0][0];
    let smLng = pts[0][1];
    const delivTotal = markers.filter((m) => m.t === "deliver").length;

    await new Promise((resolve) => {
      const tick = (now) => {
        const elap = now - startTime;
        const pct = Math.min(99, Math.max(1, Math.round((elap / totalMs) * 100)));
        btn.textContent = `🎬 동영상 제작 중... ${pct}%`;
        if (elap < introMs) {
          drawFrame(ovLat, ovLng, ovZoom, pts.length - 1, totalOrders, totalPay, dispTotalKm, s.duration_sec, false, 0);
        } else if (elap < introMs + rideMs) {
          const t = Math.min(1, (elap - introMs) / rideMs);
          const progF = progressForDistanceFractionWeb(cumDist, pathKm, t);
          const idx0 = Math.min(pts.length - 1, Math.floor(progF));
          const idx1 = Math.min(pts.length - 1, idx0 + 1);
          const frac = Math.max(0, Math.min(1, progF - idx0));
          const curLat = pts[idx0][0] + (pts[idx1][0] - pts[idx0][0]) * frac;
          const curLng = pts[idx0][1] + (pts[idx1][1] - pts[idx0][1]) * frac;
          smLat += (curLat - smLat) * 0.16;
          smLng += (curLng - smLng) * 0.16;
          const passedDeliv = markers.filter((m) => m.t === "deliver" && m.idx <= idx0).length;
          const curOrd = delivTotal > 0 ? Math.min(totalOrders, Math.floor((passedDeliv / delivTotal) * totalOrders)) : Math.floor(t * totalOrders);
          const curPay = totalOrders > 0 && totalPay > 0 ? (totalPay * curOrd) / totalOrders : 0;
          const curKm = dispTotalKm * ((cumDist[idx0] + (cumDist[idx1] - cumDist[idx0]) * frac) / pathKm);
          drawFrame(smLat, smLng, followZoom, progF, curOrd, curPay, curKm, Math.round((s.duration_sec || 0) * t), true, 0);
        } else if (elap < introMs + rideMs + zoomOutMs) {
          const t = (elap - introMs - rideMs) / zoomOutMs;
          const ease = 1 - (1 - t) * (1 - t);
          const cLat = smLat + (ovLat - smLat) * ease;
          const cLng = smLng + (ovLng - smLng) * ease;
          const z = t < 0.5 ? followZoom : ovZoom;
          drawFrame(cLat, cLng, z, pts.length - 1, totalOrders, totalPay, dispTotalKm, s.duration_sec, false, 0);
        } else {
          const outElap = elap - (introMs + rideMs + zoomOutMs);
          const rawA = Math.max(0, Math.min(1, outElap / 550));
          const outroAlpha = 1 - Math.pow(1 - rawA, 3);
          drawFrame(ovLat, ovLng, ovZoom, pts.length - 1, totalOrders, totalPay, dispTotalKm, s.duration_sec, false, outroAlpha);
        }
        if (elap < totalMs) {
          requestAnimationFrame(tick);
        } else {
          resolve();
        }
      };
      requestAnimationFrame(tick);
    });

    recorder.stop();
    await stoppedPromise;
    stream.getTracks().forEach((tr) => tr.stop());

    const blob = new Blob(chunks, { type: chosenMime || "video/webm" });
    const dlUrl = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.download = `delivery-route-${s.work_date}.${ext}`;
    a.href = dlUrl;
    a.click();
    setTimeout(() => URL.revokeObjectURL(dlUrl), 10000);
    showToast(`동선 타임랩스 동영상(.${ext.toUpperCase()})을 저장했습니다!`);
  } catch (err) {
    showToast(`동영상 생성 중 오류가 발생했습니다: ${err.message || err}`);
  } finally {
    btn.disabled = false;
    btn.textContent = origLabel;
  }
}

function mergeRideSessionsForDate(sessions) {
  const sorted = [...sessions].sort((a, b) => {
    const sa = a.started_at || "99:99";
    const sb = b.started_at || "99:99";
    return sa.localeCompare(sb) || (Number(a.id || 0) - Number(b.id || 0));
  });
  const first = sorted[0];
  const mergedPts = [];
  const mergedEvs = [];
  let pSeq = 0;
  let dSeq = 0;

  for (const s of sorted) {
    let rawPts = [];
    let rawEvs = [];
    try { rawPts = JSON.parse(s.track_json || "[]"); } catch (_) {}
    try { rawEvs = JSON.parse(s.events_json || "[]"); } catch (_) {}
    rawPts = Array.isArray(rawPts)
      ? rawPts.filter((p) => Array.isArray(p) && p.length >= 2 && typeof p[0] === "number" && typeof p[1] === "number")
      : [];
    const parsedMks = parseRideMarkers(rawEvs, rawPts);
    const fixed = reconstructTruncatedTailWeb(rawPts, parsedMks);
    const sPts = fixed.pts;
    const sMks = fixed.markers;

    const ptOffset = mergedPts.length;
    for (let i = 0; i < sPts.length; i++) {
      const brk = (i === 0 && ptOffset > 0) || sPts[i][2] === 1 ? 1 : 0;
      mergedPts.push(brk ? [sPts[i][0], sPts[i][1], 1] : [sPts[i][0], sPts[i][1]]);
    }
    for (const m of sMks) {
      let seq = m.seq || 0;
      if (m.t === "pickup") { pSeq++; seq = pSeq; }
      else if (m.t === "deliver") { dSeq++; seq = dSeq; }
      const shiftedIdx = sPts.length > 0
        ? ptOffset + Math.max(0, Math.min(sPts.length - 1, m.idx || 0))
        : Math.max(0, mergedPts.length - 1);
      mergedEvs.push({
        t: m.t,
        lat: m.lat,
        lng: m.lng,
        l: m.label || "",
        plat: m.plat || "",
        seq,
        cook: m.cook || 0,
        tm: m.tm || "",
        idx: shiftedIdx,
      });
    }
  }

  const firstStart = sorted.find((x) => x.started_at)?.started_at || "";
  const lastEnd = [...sorted].reverse().find((x) => x.ended_at)?.ended_at || "";
  return {
    id: -1,
    work_date: first.work_date,
    started_at: firstStart,
    ended_at: lastEnd,
    duration_sec: sorted.reduce((acc, x) => acc + Number(x.duration_sec || 0), 0),
    wait_call_sec: sorted.reduce((acc, x) => acc + Number(x.wait_call_sec || 0), 0),
    wait_cook_sec: sorted.reduce((acc, x) => acc + Number(x.wait_cook_sec || 0), 0),
    delivering_sec: sorted.reduce((acc, x) => acc + Number(x.delivering_sec || 0), 0),
    distance_km: Math.round(sorted.reduce((acc, x) => acc + Number(x.distance_km || 0), 0) * 100) / 100,
    completed_orders: sorted.reduce((acc, x) => acc + Number(x.completed_orders || 0), 0),
    track_json: JSON.stringify(mergedPts),
    events_json: JSON.stringify(mergedEvs),
    memo: `당일 ${sorted.length}회 운행 통합`,
    merged_count: sorted.length,
  };
}

function openRideMapModal(session) {
  bindRideMapEventsOnce();
  let pts = [];
  let evs = [];
  try { pts = JSON.parse(session.track_json || "[]"); } catch (_) {}
  try { evs = JSON.parse(session.events_json || "[]"); } catch (_) {}
  pts = Array.isArray(pts) ? pts.filter((p) => Array.isArray(p) && p.length >= 2 && typeof p[0] === "number" && typeof p[1] === "number") : [];
  const parsedMarkers = parseRideMarkers(evs, pts);
  const fixed = session.merged_count > 1 ? { pts, markers: parsedMarkers } : reconstructTruncatedTailWeb(pts, parsedMarkers);
  pts = fixed.pts;
  const markers = fixed.markers;

  // 해당 날짜 실제 공식 수입·건수 조회 (공식 수입 건수가 있으면 운행 추정치보다 우선 표시)
  let dayNet = 0;
  let dayCount = 0;
  const dailyArr = state.summary?.daily || [];
  const dayRow = dailyArr.find((d) => d.work_date === session.work_date);
  if (dayRow) {
    dayNet = Number(dayRow.total_net || 0);
    if (Number(dayRow.delivery_count || 0) > 0) dayCount = Number(dayRow.delivery_count);
  }
  const dispCount = dayCount > 0 ? dayCount : (session.completed_orders || 0);

  mapViewState.session = session;
  mapViewState.pts = pts;
  mapViewState.markers = markers;
  mapViewState.selectedMarkerIdx = markers.length > 0 ? 0 : -1;
  mapViewState.dayNet = dayNet;
  mapViewState.dayCount = dayCount;

  const mergeTag = session.merged_count > 1 ? ` (${session.merged_count}회 통합)` : "";
  el("ride-map-title").textContent = `🗺️ ${session.work_date}${mergeTag} 운행 동선 지도`;
  el("ride-map-hero-top").textContent =
    `${session.work_date}${mergeTag}  ·  ${session.started_at || "--:--"} ~ ${session.ended_at || "--:--"}  ·  ${fmtDurationHM(session.duration_sec)}`;

  const mergeBtn = el("btn-map-merge-day");
  if (mergeBtn) {
    const sameDayCount = (state.rideSessions || []).filter((x) => x.work_date === session.work_date).length;
    if (!(session.merged_count > 1) && sameDayCount >= 2) {
      mergeBtn.textContent = `🔗 ${session.work_date} 전체 ${sameDayCount}회 통합`;
      mergeBtn.classList.remove("hidden");
    } else {
      mergeBtn.classList.add("hidden");
    }
  }

  const heroMain = el("ride-map-hero-main");
  heroMain.textContent = "";
  const spCnt = document.createElement("span");
  spCnt.textContent = `${dispCount}건`;
  heroMain.appendChild(spCnt);
  if (dayNet > 0) {
    const spSep = document.createElement("span");
    spSep.textContent = "  ·  ";
    const spPay = document.createElement("span");
    spPay.className = "gold";
    spPay.textContent = `${Number(dayNet).toLocaleString("ko-KR")}원`;
    heroMain.appendChild(spSep);
    heroMain.appendChild(spPay);
  }

  el("ride-map-meta").textContent =
    `${Number(session.distance_km || 0).toFixed(1)}km · 콜대기 ${fmtDurationHM(session.wait_call_sec || 0)} · 조리대기 ${fmtDurationHM(session.wait_cook_sec || 0)} · 배달 ${fmtDurationHM(session.delivering_sec || 0)}`;

  const bar = el("ride-map-phase-bar");
  bar.textContent = "";
  const callS = session.wait_call_sec || 0;
  const cookS = session.wait_cook_sec || 0;
  const delivS = session.delivering_sec || 0;
  const tot = Math.max(1, callS + cookS + delivS);
  const segs = [
    ["ride-map-phase-seg-call", (callS / tot) * 100],
    ["ride-map-phase-seg-cook", (cookS / tot) * 100],
    ["ride-map-phase-seg-deliv", (delivS / tot) * 100],
  ];
  for (const [cls, pct] of segs) {
    if (pct <= 0) continue;
    const d = document.createElement("div");
    d.className = cls;
    d.style.flexGrow = String(Math.max(1, Math.round(pct)));
    bar.appendChild(d);
  }

  openModal("ride-map-modal");
  requestAnimationFrame(() => {
    fitRideMapBounds();
    renderRideMapCanvas();
  });
}

function parseCameraBearingDeg(cam) {
  const dir = String(cam?.direction || "");
  const road = String(cam?.road_name || "");
  if (dir.includes("↔") || dir.includes("양방향") || road.includes("↔") || road.includes("양방향")) {
    return -1;
  }
  const m = dir.match(/\((\d{1,3})\s*°\)/);
  if (m) {
    const deg = parseInt(m[1], 10);
    if (deg >= 0 && deg <= 360) return deg % 360;
  }
  return -1;
}

const camMapState = {
  centerLat: 37.723,
  centerLng: 126.745,
  zoom: 13,
  selectedId: null,
  hitBoxes: [],
  bound: false,
  dragging: false,
  dragMoved: false,
  dragStartX: 0,
  dragStartY: 0,
  dragStartLat: 37.723,
  dragStartLng: 126.745,
};

function requestCamMapTile(z, x, y) {
  const key = `${z}/${x}/${y}`;
  const cached = MAP_TILE_CACHE.get(key);
  if (cached) return cached;
  const entry = { img: null, loading: true, failed: false };
  MAP_TILE_CACHE.set(key, entry);
  fetch(`/api/map-tiles/${z}/${x}/${y}.png?v=vw`, { credentials: "same-origin" })
    .then((resp) => {
      if (!resp.ok) throw new Error("tile");
      const attr = resp.headers.get("X-Map-Attribution");
      const aEl = el("cam-map-attrib");
      if (aEl && attr === "vworld") aEl.textContent = "출처: 국토교통부 브이월드";
      return resp.blob();
    })
    .then((blob) => {
      const url = URL.createObjectURL(blob);
      const img = new Image();
      img.onload = () => {
        URL.revokeObjectURL(url);
        entry.img = img;
        entry.loading = false;
        renderCameraMapCanvas();
      };
      img.onerror = () => {
        URL.revokeObjectURL(url);
        entry.loading = false;
        entry.failed = true;
      };
      img.src = url;
    })
    .catch(() => {
      entry.loading = false;
      entry.failed = true;
    });
  return entry;
}

function updateCamMapSelectedBar() {
  const txtEl = el("cam-map-selected-text");
  const delBtn = el("btn-cam-map-delete");
  if (!txtEl || !delBtn) return;
  const cam = (state.rearCameras || []).find((c) => c.id === camMapState.selectedId);
  if (!cam) {
    txtEl.textContent = "초록 부채꼴: 단속 방향(전방 접근 구간) · 빨간 핀을 탭해 상세 확인";
    delBtn.classList.add("hidden");
    return;
  }
  const deg = parseCameraBearingDeg(cam);
  const dirNote = cam.direction ? ` · ${cam.direction}` : (deg >= 0 ? ` · ${deg}°` : " · 양방향/전방감지");
  txtEl.textContent = `📷 ${cam.road_name || "후면단속 지점"}${dirNote} · 제한 ${cam.speed_limit || 50}km/h (${Number(cam.lat).toFixed(5)}, ${Number(cam.lng).toFixed(5)})`;
  delBtn.classList.remove("hidden");
}

function renderCameraMapCanvas() {
  const canvas = el("cam-map-canvas");
  if (!canvas) return;
  const dpr = Math.min(2, window.devicePixelRatio || 1);
  const W = canvas.clientWidth || 720;
  const H = canvas.clientHeight || 420;
  if (canvas.width !== Math.round(W * dpr) || canvas.height !== Math.round(H * dpr)) {
    canvas.width = Math.round(W * dpr);
    canvas.height = Math.round(H * dpr);
  }
  const ctx = canvas.getContext("2d");
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.fillStyle = "#e2e8f0";
  ctx.fillRect(0, 0, W, H);

  const z = camMapState.zoom;
  const [cx, cy] = latLngToWorldPx(camMapState.centerLat, camMapState.centerLng, z);
  const tlX = cx - W / 2;
  const tlY = cy - H / 2;
  const maxC = Math.pow(2, z);

  for (let tx = Math.floor(tlX / 256); tx <= Math.floor((tlX + W) / 256); tx++) {
    for (let ty = Math.floor(tlY / 256); ty <= Math.floor((tlY + H) / 256); ty++) {
      if (tx < 0 || ty < 0 || tx >= maxC || ty >= maxC) continue;
      const dx = Math.floor(tx * 256 - tlX);
      const dy = Math.floor(ty * 256 - tlY);
      const t = requestCamMapTile(z, tx, ty);
      if (t.img) ctx.drawImage(t.img, dx, dy, 256, 256);
      else {
        ctx.fillStyle = "#eef2f6";
        ctx.fillRect(dx, dy, 256, 256);
      }
    }
  }

  const toScr = (lat, lng) => {
    const [wx, wy] = latLngToWorldPx(lat, lng, z);
    return [wx - tlX, wy - tlY];
  };
  const mPerPx = (156543.03392 * Math.cos((camMapState.centerLat * Math.PI) / 180)) / Math.pow(2, z);
  const rCone = Math.min(90, Math.max(24, 300 / mPerPx));

  const cams = state.rearCameras || [];
  let visibleCount = 0;
  camMapState.hitBoxes = [];

  for (const c of cams) {
    const [mx, my] = toScr(Number(c.lat), Number(c.lng));
    if (mx < -40 || mx > W + 40 || my < -40 || my > H + 40) continue;
    visibleCount++;
    const deg = parseCameraBearingDeg(c);
    if (deg >= 0 && z >= 12) {
      const upDeg = (deg + 180) % 360;
      const aCenter = ((upDeg - 90) * Math.PI) / 180;
      const spread = (28 * Math.PI) / 180;
      ctx.beginPath();
      ctx.moveTo(mx, my);
      ctx.arc(mx, my, rCone, aCenter - spread, aCenter + spread);
      ctx.closePath();
      ctx.fillStyle = "rgba(16, 185, 129, 0.28)";
      ctx.fill();
      ctx.strokeStyle = "rgba(5, 150, 105, 0.85)";
      ctx.lineWidth = 1.5;
      ctx.stroke();
    }
  }

  for (const c of cams) {
    const [mx, my] = toScr(Number(c.lat), Number(c.lng));
    if (mx < -30 || mx > W + 30 || my < -30 || my > H + 30) continue;
    const isSel = c.id === camMapState.selectedId;
    const rad = isSel ? 13 : 10;
    camMapState.hitBoxes.push({ id: c.id, x: mx - rad - 4, y: my - rad - 4, w: (rad + 4) * 2, h: (rad + 4) * 2 });
    ctx.beginPath();
    ctx.arc(mx, my, rad, 0, Math.PI * 2);
    ctx.fillStyle = isSel ? "#2563eb" : "#dc2626";
    ctx.fill();
    ctx.lineWidth = isSel ? 3 : 2;
    ctx.strokeStyle = "#ffffff";
    ctx.stroke();
    ctx.fillStyle = "#ffffff";
    ctx.font = "800 9.5px sans-serif";
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    ctx.fillText(String(c.speed_limit || 50), mx, my + 0.5);
  }

  const sumEl = el("cam-map-summary");
  if (sumEl) sumEl.textContent = `화면 내 ${visibleCount}개 / 전체 ${cams.length}개 표시 중 (줌 ${z})`;
  updateCamMapSelectedBar();
}

function bindCameraMapEventsOnce() {
  if (camMapState.bound) return;
  camMapState.bound = true;
  const canvas = el("cam-map-canvas");
  if (!canvas) return;

  el("btn-cam-map-zoom-in")?.addEventListener("click", () => {
    camMapState.zoom = Math.min(18, camMapState.zoom + 1);
    renderCameraMapCanvas();
  });
  el("btn-cam-map-zoom-out")?.addEventListener("click", () => {
    camMapState.zoom = Math.max(9, camMapState.zoom - 1);
    renderCameraMapCanvas();
  });
  el("btn-cam-map-unjeong")?.addEventListener("click", () => {
    camMapState.centerLat = 37.723;
    camMapState.centerLng = 126.745;
    camMapState.zoom = 13;
    renderCameraMapCanvas();
  });
  el("btn-cam-map-paju")?.addEventListener("click", () => {
    camMapState.centerLat = 37.78;
    camMapState.centerLng = 126.78;
    camMapState.zoom = 11;
    renderCameraMapCanvas();
  });
  el("btn-cam-map-mygeo")?.addEventListener("click", () => {
    if (!navigator.geolocation) {
      showToast("위치 정보를 지원하지 않는 브라우저입니다.");
      return;
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        camMapState.centerLat = pos.coords.latitude;
        camMapState.centerLng = pos.coords.longitude;
        camMapState.zoom = 14;
        renderCameraMapCanvas();
      },
      () => showToast("현재 위치를 가져올 수 없습니다.")
    );
  });
  el("btn-cam-map-delete")?.addEventListener("click", async () => {
    if (!camMapState.selectedId) return;
    if (!confirm("선택한 단속 지점을 삭제할까요?")) return;
    const res = await fetch(`/api/cameras/${camMapState.selectedId}`, {
      method: "DELETE",
      headers: { "X-Requested-With": "fetch" },
    });
    if (res.ok) {
      camMapState.selectedId = null;
      showToast("단속 지점을 삭제했습니다.");
      await fetchRideAndCameras();
      renderCameraMapCanvas();
    } else {
      showToast("삭제 권한이 없거나 삭제에 실패했습니다.");
    }
  });

  canvas.addEventListener("pointerdown", (e) => {
    canvas.setPointerCapture(e.pointerId);
    camMapState.dragging = true;
    camMapState.dragMoved = false;
    camMapState.dragStartX = e.clientX;
    camMapState.dragStartY = e.clientY;
    camMapState.dragStartLat = camMapState.centerLat;
    camMapState.dragStartLng = camMapState.centerLng;
  });
  canvas.addEventListener("pointermove", (e) => {
    if (!camMapState.dragging) return;
    const dx = e.clientX - camMapState.dragStartX;
    const dy = e.clientY - camMapState.dragStartY;
    if (Math.abs(dx) > 4 || Math.abs(dy) > 4) camMapState.dragMoved = true;
    const [wx, wy] = latLngToWorldPx(camMapState.dragStartLat, camMapState.dragStartLng, camMapState.zoom);
    const [nLat, nLng] = worldPxToLatLng(wx - dx, wy - dy, camMapState.zoom);
    camMapState.centerLat = Math.max(32.5, Math.min(39.0, nLat));
    camMapState.centerLng = Math.max(124.0, Math.min(132.0, nLng));
    renderCameraMapCanvas();
  });
  canvas.addEventListener("pointerup", (e) => {
    if (!camMapState.dragging) return;
    camMapState.dragging = false;
    if (!camMapState.dragMoved) {
      const rect = canvas.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;
      let hitId = null;
      for (let i = camMapState.hitBoxes.length - 1; i >= 0; i--) {
        const b = camMapState.hitBoxes[i];
        if (x >= b.x && x <= b.x + b.w && y >= b.y && y <= b.y + b.h) {
          hitId = b.id;
          break;
        }
      }
      camMapState.selectedId = hitId;
      renderCameraMapCanvas();
    }
  });
  canvas.addEventListener("wheel", (e) => {
    e.preventDefault();
    const delta = e.deltaY < 0 ? 1 : -1;
    const nextZ = Math.max(9, Math.min(18, camMapState.zoom + delta));
    if (nextZ !== camMapState.zoom) {
      camMapState.zoom = nextZ;
      renderCameraMapCanvas();
    }
  }, { passive: false });
}

function openCameraMapModal() {
  bindCameraMapEventsOnce();
  camMapState.centerLat = 37.723;
  camMapState.centerLng = 126.745;
  camMapState.zoom = 13;
  camMapState.selectedId = null;
  openModal("cam-map-modal");
  requestAnimationFrame(() => renderCameraMapCanvas());
}

const WEB_RIDE_KEY = "yhlee_web_ride_timer_v1";
let webRide = { running: false, phase: "call", startedAt: "", startIso: "", lastTickMs: 0, durationSec: 0, phaseSec: 0, callSec: 0, cookSec: 0, delivSec: 0, orders: 0 };

function loadWebRideState() {
  try {
    const raw = localStorage.getItem(WEB_RIDE_KEY);
    if (raw) Object.assign(webRide, JSON.parse(raw));
  } catch (_) {}
}

function saveWebRideState() {
  try { localStorage.setItem(WEB_RIDE_KEY, JSON.stringify(webRide)); } catch (_) {}
}

function renderWebRideUi() {
  const btn = el("btn-web-ride-toggle");
  const row = el("web-ride-phase-row");
  const st = el("web-ride-status");
  if (!btn || !row || !st) return;

  if (!webRide.running) {
    btn.textContent = "▶ 운행 시작";
    btn.classList.remove("text-negative");
    row.classList.add("hidden");
    st.textContent = "대기 중 · 시작 버튼을 누르거나 웹 연동 APK(v1.5.0)에서 운행하면 자동 기록됩니다.";
    return;
  }

  btn.textContent = "■ 운행 종료·저장";
  row.classList.remove("hidden");
  const labels = { call: "🔵 콜대기", cook: "🟠 조리대기", deliver: "🟢 배달중", paused: "⏸ 휴식" };
  const pad2 = (n) => String(Math.floor(n)).padStart(2, "0");
  const totClock = `${pad2(webRide.durationSec / 3600)}:${pad2((webRide.durationSec % 3600) / 60)}:${pad2(webRide.durationSec % 60)}`;
  const pClock = `${pad2(webRide.phaseSec / 60)}:${pad2(webRide.phaseSec % 60)}`;
  st.textContent = `현재 [${labels[webRide.phase] || "대기"} ${pClock}] · 총 ${totClock} · 콜 ${fmtDurationHM(webRide.callSec)} / 조리 ${fmtDurationHM(webRide.cookSec)} / 배달 ${fmtDurationHM(webRide.delivSec)} · 완료 ${webRide.orders}건`;

  row.querySelectorAll("button[data-web-phase]").forEach((b) => {
    const p = b.dataset.webPhase;
    b.className = "btn btn-sm phase-btn";
    if (p === webRide.phase) b.classList.add(`active-${p}`);
  });
}

function initWebRideTimer() {
  loadWebRideState();
  renderWebRideUi();

  setInterval(() => {
    if (!webRide.running) return;
    const now = Date.now();
    const diff = webRide.lastTickMs ? Math.max(1, Math.min(30, Math.round((now - webRide.lastTickMs) / 1000))) : 1;
    webRide.lastTickMs = now;
    webRide.phaseSec += diff;
    if (webRide.phase !== "paused") {
      webRide.durationSec += diff;
      if (webRide.phase === "call") webRide.callSec += diff;
      else if (webRide.phase === "cook") webRide.cookSec += diff;
      else if (webRide.phase === "deliver") webRide.delivSec += diff;
    }
    saveWebRideState();
    renderWebRideUi();
  }, 1000);

  el("btn-web-ride-toggle")?.addEventListener("click", async () => {
    if (!webRide.running) {
      const d = new Date();
      webRide = {
        running: true,
        phase: "call",
        startedAt: `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`,
        startIso: toIsoDate(d),
        lastTickMs: Date.now(),
        durationSec: 0,
        phaseSec: 0,
        callSec: 0,
        cookSec: 0,
        delivSec: 0,
        orders: 0,
      };
      saveWebRideState();
      renderWebRideUi();
      showToast("웹 운행 타이머를 시작했습니다.");
      return;
    }

    const d = new Date();
    const endedAt = `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
    const snap = { ...webRide };
    webRide.running = false;
    saveWebRideState();
    renderWebRideUi();

    if (snap.durationSec >= 30) {
      const res = await fetch("/api/rides", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
        body: JSON.stringify({
          work_date: snap.startIso || toIsoDate(d),
          started_at: snap.startedAt,
          ended_at: endedAt,
          duration_sec: snap.durationSec,
          wait_call_sec: snap.callSec,
          wait_cook_sec: snap.cookSec,
          delivering_sec: snap.delivSec,
          distance_km: 0,
          completed_orders: snap.orders,
          memo: "웹 운행 스톱워치 기록",
        }),
      });
      if (res.ok) {
        showToast("운행 기록이 서버에 저장되었습니다.");
        await fetchRideAndCameras();
        fetchDashboard();
      }
    } else {
      showToast("30초 미만 운행은 저장하지 않고 종료했습니다.");
    }
  });

  el("web-ride-phase-row")?.addEventListener("click", (ev) => {
    const b = ev.target.closest("button[data-web-phase]");
    if (!b || !webRide.running) return;
    const next = b.dataset.webPhase;
    if (next !== webRide.phase) {
      webRide.phase = next;
      webRide.phaseSec = 0;
      webRide.lastTickMs = Date.now();
      saveWebRideState();
      renderWebRideUi();
    }
  });

  el("btn-web-order-plus")?.addEventListener("click", () => {
    if (!webRide.running) return;
    webRide.orders += 1;
    saveWebRideState();
    renderWebRideUi();
  });
}

initWebRideTimer();

// ── 로그인 화면 인터랙티브 미리보기 갤러리 & 라이트박스 ──
function initAuthShowcase() {
  const tabs = document.querySelectorAll(".showcase-tab[data-preview-tab]");
  const img = el("showcase-img");
  const titleEl = el("showcase-caption-title");
  const descEl = el("showcase-caption-desc");
  const bulletsEl = el("showcase-caption-bullets");
  if (!tabs.length || !img) return;

  const PREVIEWS = {
    dashboard: {
      src: "/previews/dashboard.png?v=20261225a",
      alt: "배달 수익 통합 대시보드 실제 화면 예시",
      title: "📊 통합 수익 대시보드 · 월간 달력 · 세금/정비 자동 공제",
      desc: "배민커넥트와 쿠팡이츠 일별 수익·미션 보상금을 자동 합산하고, 주유비·소모품 정비비·소득세(3.3%)·고용/산재보험을 뺀 실제 순수익과 실효 시급을 한눈에 보여줍니다.",
      bullets: [
        "일·주·월·임의 기간 필터 및 월간 달력 히트맵 제공",
        "배민 vs 쿠팡 비율 막대와 월 목표 달성률 실시간 표시",
        "주유비·정비비·세금·보험 자동 차감 후 최종 실수령액 계산",
      ],
    },
    route: {
      src: "/previews/route-map.png?v=20261225a",
      alt: "VWorld 실도로 GPS 운행 동선 지도 및 MP4 동영상 생성 예시",
      title: "🗺️ VWorld 실도로 GPS 동선 지도 · 당일 통합 MP4 동영상",
      desc: "매장 도착(조리대기) → 픽업 완료 → 전달 완료를 자동 감지해 번호 핀과 조리 시간을 지도에 표시합니다. 하루에 여러 번 나눠 운행해도 1개의 지도·1080p MP4 동영상으로 통합 저장됩니다.",
      bullets: [
        "오전/오후 다회 운행 자동 통합(휴식 구간 점프선 자동 제거)",
        "운행시간·콜대기·조리대기·배달중 시간 시/분 단위 비율 요약",
        "웹 대시보드·안드로이드 앱 모두 고화질 PNG & MP4 원클릭 저장",
      ],
    },
    overlay: {
      src: "/previews/overlay-popup.png?v=20261227a",
      alt: "구간별 주행거리 이동시간 팝업 및 쿠팡 배민 볼륨 내 앱 8개 퀵 오버레이 예시",
      title: "🎛 구간별 거리·이동시간 팝업 · 쿠팡/배민/볼륨+내 앱 8개 퀵 오버레이",
      desc: "픽업·배달 완료마다 구간별 GPS 거리와 순수 이동시간(다건 누적·총합 포함)을 4단 팝업으로 보여주고, 쿠팡·배민·볼륨(+/−) 및 설치 앱 최대 8개를 원탭 전환할 수 있는 퀵 오버레이를 기본 내장했습니다.",
      bullets: [
        "콜→픽업 · 픽업→픽업 · 픽업→배달 · 배달→배달 구간 km·순수 이동시간 자동 계산",
        "표시 시간(2~10초·기본 5초) · 불투명도(30~100%) 실시간 슬라이더 & 즉시 미리보기",
        "자유 배치(개별 드래그) / 묶음 바(7개+ 자동 2열) · 내 앱 8개 검색 추가 · 🔒 위치 잠금",
      ],
    },
    camera: {
      src: "/previews/camera-hud.png?v=20261225a",
      alt: "내비게이션형 후면 단속카메라 지도 및 배민 쿠팡 위 2초 경고 팝업 예시",
      title: "📷 내비게이션형 후면 단속카메라 + 배민·쿠팡 위 2초 경고 팝업 & 미니 HUD",
      desc: "전방 차로(±38°·폭 50m)와 카메라 단속 방위가 일치할 때만 안내해 반대 차선·옆 아파트 오경보를 원천 차단합니다. 접근 시 배민·쿠팡 앱 위에 터치가 통과되는 2초 경고 팝업이 표시되며, 팝업 불투명도 설정을 공용 적용합니다.",
      bullets: [
        "1차 접근 예고(200~400m) · 2차 과속 근접 감속 경고(25~115m)",
        "미니 HUD가 꺼져 있어도 2초 경고 팝업 독립 작동 (콜 수락 방해 0%)",
        "웹 대시보드 '지도에서 보기' & 운행 중 원터치 제보 실시간 공유",
      ],
    },
    auto: {
      src: "/previews/automation.png?v=20261225a",
      alt: "배민 쿠팡 자동수집, 주유 정비 관리, AI OCR 및 원탭 자동 업데이트 예시",
      title: "⚡ 읽기 전용 자동수집 · 주유/정비 · 정산서 AI OCR · 전용 설정 & 원탭 업데이트",
      desc: "배민·쿠팡 화면 읽기 전용 자동수집과 카드 주유 알림 자동 파밍, 주간 정산서 PDF AI OCR 스캔, 직관적인 경계선 카드형 전용 ⚙️ 설정 화면과 백그라운드 원탭 자동 업데이트까지 한 번에 지원합니다.",
      bullets: [
        "canPerformGestures=false 읽기 전용 접근성 (터치·매크로 원천 불가)",
        "오토바이(2만원 미만) / 자동차(전액) 주유 모드 전환 · 정비 교체 알림",
        "웹 연동 앱 & 100% 폰 내부 저장 로컬 앱(지인 배포용) 모두 동일 편의기능 제공",
      ],
    },
  };

  let activeKey = "dashboard";
  function renderPreview(key) {
    const item = PREVIEWS[key];
    if (!item) return;
    activeKey = key;
    tabs.forEach((b) => {
      const on = b.dataset.previewTab === key;
      b.classList.toggle("active", on);
      b.setAttribute("aria-selected", on ? "true" : "false");
    });
    img.src = item.src;
    img.alt = item.alt;
    if (titleEl) titleEl.textContent = item.title;
    if (descEl) descEl.textContent = item.desc;
    if (bulletsEl) {
      bulletsEl.innerHTML = item.bullets.map((b) => `<li>${escapeHtml(b)}</li>`).join("");
    }
  }

  tabs.forEach((btn) => {
    btn.addEventListener("click", () => renderPreview(btn.dataset.previewTab));
  });

  // 클릭 시 전체화면 확대 라이트박스
  const lb = el("preview-lightbox");
  const lbImg = el("preview-lightbox-img");
  const lbCap = el("preview-lightbox-caption");
  const openLb = () => {
    const item = PREVIEWS[activeKey];
    if (!lb || !lbImg || !item) return;
    lbImg.src = item.src;
    lbImg.alt = item.alt;
    if (lbCap) lbCap.textContent = item.title;
    lb.classList.remove("hidden");
  };
  const closeLb = () => lb?.classList.add("hidden");

  el("showcase-zoom-trigger")?.addEventListener("click", openLb);
  el("btn-close-lightbox")?.addEventListener("click", closeLb);
  el("preview-lightbox-backdrop")?.addEventListener("click", closeLb);
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && lb && !lb.classList.contains("hidden")) closeLb();
  });

  el("btn-scroll-to-login")?.addEventListener("click", () => {
    const box = el("auth-login-box");
    if (box) {
      box.scrollIntoView({ behavior: "smooth", block: "center" });
      setTimeout(() => el("login-username")?.focus(), 420);
    }
  });
}

// =========================
// 활동 로그 · 사이클 분석 탭
// =========================

function fmtDurationHMS(sec) {
  const s = Math.max(0, Math.round(sec || 0));
  if (s <= 0) return "0초";
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const rem = s % 60;
  if (h > 0 && m > 0) return `${h}시간 ${m}분`;
  if (h > 0) return `${h}시간`;
  if (m > 0 && rem > 0) return `${m}분 ${rem}초`;
  if (m > 0) return `${m}분`;
  return `${rem}초`;
}

function buildActivityQueryString() {
  const params = new URLSearchParams();
  const s = el("act-start")?.value?.trim();
  const e = el("act-end")?.value?.trim();
  const cat = el("act-category")?.value?.trim();
  const plat = el("act-platform")?.value?.trim();
  const q = el("act-search")?.value?.trim();
  if (s) params.set("start_date", s);
  if (e) params.set("end_date", e);
  if (cat) params.set("category", cat);
  if (plat) params.set("platform", plat);
  if (q) params.set("search", q);
  return params.toString();
}

function applyActivityPreset(preset) {
  const now = new Date();
  const todayIso = toIsoDate(now);
  let start = "";
  let end = "";
  if (preset === "today") {
    start = todayIso;
    end = todayIso;
  } else if (preset === "yesterday") {
    const y = new Date(now);
    y.setDate(y.getDate() - 1);
    start = toIsoDate(y);
    end = start;
  } else if (preset === "7d") {
    const d7 = new Date(now);
    d7.setDate(d7.getDate() - 6);
    start = toIsoDate(d7);
    end = todayIso;
  } else if (preset === "month") {
    start = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-01`;
    end = todayIso;
  } else if (preset === "year") {
    start = `${now.getFullYear()}-01-01`;
    end = `${now.getFullYear()}-12-31`;
  }
  if (el("act-start")) el("act-start").value = start;
  if (el("act-end")) el("act-end").value = end;
  document.querySelectorAll(".act-preset-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.actPreset === preset);
  });
  fetchActivityLogs();
}

async function fetchActivityLogs() {
  const qs = buildActivityQueryString();
  const url = qs ? `/api/activity-logs?${qs}` : "/api/activity-logs";
  try {
    const res = await fetch(url);
    if (!res.ok) return;
    const data = await res.json();
    state.activityLogs = data.items || [];
    state.activitySummary = data.summary || {};
    renderActivityLogs();
  } catch (err) {
    console.error("fetchActivityLogs error", err);
  }
}

function renderActivityLogs() {
  const items = state.activityLogs || [];
  const sum = state.activitySummary || {};

  const cycCount = Number(sum.cycle_count || 0);
  const cycOrders = Number(sum.cycle_total_orders || 0);
  const avgOrders = Number(sum.avg_orders_per_cycle || 0);
  const cycFee = Number(sum.cycle_total_fee_won || 0);
  const avgCycFee = Number(sum.avg_cycle_fee_won || 0);
  const avgOrderFee = Number(sum.avg_fee_per_order || 0);
  const avgKm = Number(sum.avg_cycle_km || 0);
  const totKm = Number(sum.cycle_total_km || 0);
  const wonPerKm = Number(sum.won_per_km || 0);
  const avgSec = Number(sum.avg_cycle_sec || 0);
  const perOrderSec = Number(sum.avg_sec_per_order || 0);
  const hourlyWage = Number(sum.hourly_wage || 0);
  const avgCookSec = Number(sum.avg_cook_wait_sec || 0);

  if (el("act-kpi-cycles")) el("act-kpi-cycles").textContent = `${cycCount}회`;
  if (el("act-kpi-cycles-sub")) {
    const cookHint = avgCookSec > 0 ? ` · 평균조리 ${fmtDurationHMS(avgCookSec)}` : "";
    el("act-kpi-cycles-sub").textContent = `총 ${cycOrders}건 · 평균 ${avgOrders.toFixed(1)}건/사이클${cookHint}`;
  }
  if (el("act-kpi-fee")) el("act-kpi-fee").textContent = fmtWon(cycFee);
  if (el("act-kpi-fee-sub")) {
    el("act-kpi-fee-sub").textContent = cycCount > 0
      ? `사이클 평균 ${fmtWon(avgCycFee)} · 건당 ${fmtWon(avgOrderFee)}`
      : "사이클 금액 누적 시 산출";
  }
  if (el("act-kpi-avg-km")) el("act-kpi-avg-km").textContent = `${avgKm.toFixed(1)} km`;
  if (el("act-kpi-total-km")) {
    el("act-kpi-total-km").textContent = wonPerKm > 0
      ? `누적 ${totKm.toFixed(1)} km · km당 ${fmtWon(wonPerKm)}`
      : `누적 총 ${totKm.toFixed(1)} km`;
  }
  if (el("act-kpi-avg-dur")) el("act-kpi-avg-dur").textContent = avgSec > 0 ? fmtDurationHMS(avgSec) : "0분";
  if (el("act-kpi-per-order")) {
    const parts = [];
    if (perOrderSec > 0) parts.push(`건당 ${fmtDurationHMS(perOrderSec)}`);
    if (hourlyWage > 0) parts.push(`시급 ${fmtWon(hourlyWage)}`);
    el("act-kpi-per-order").textContent = parts.length ? parts.join(" · ") : "사이클 데이터 누적 시 산출";
  }
  if (el("act-table-count")) el("act-table-count").textContent = `총 ${items.length}건`;

  const tbody = el("act-tbody");
  if (!tbody) return;
  if (!items.length) {
    tbody.innerHTML = `<tr><td colspan="7" class="empty-cell">조회된 콜·픽업·완료·사이클 기록이 없습니다. 앱에서 운행하면 시각·거리·소요시간·가격이 자동 집계됩니다.</td></tr>`;
    return;
  }

  const catMeta = (cat) => {
    switch (cat) {
      case "사이클": return { bg: "#0284c7", label: "🔄 사이클" };
      case "완료": return { bg: "#16a34a", label: "✅ 완료" };
      case "픽업": return { bg: "#ea580c", label: "🍳 픽업" };
      case "콜수락": return { bg: "#2563eb", label: "📞 콜수락" };
      case "금액차이": return { bg: "#dc2626", label: "🚨 차액" };
      case "메모": return { bg: "#7c3aed", label: "📝 메모" };
      default: return { bg: "#475569", label: cat || "기록" };
    }
  };

  const fmtShortWhen = (raw) => {
    const s = String(raw || "").trim();
    // "2026-12-29 21:06:11" -> "12-29 21:06"
    if (s.length >= 16 && s[4] === "-" && s[7] === "-") return s.slice(5, 16);
    return s;
  };

  tbody.innerHTML = items.map((item) => {
    const meta = catMeta(item.category);
    const dist = Number(item.cycle_distance_km || 0);
    const dur = Number(item.cycle_duration_sec || 0);
    const fee = Number(item.fee_won || 0);
    const expFee = Number(item.expected_fee_won || 0);
    const cookSec = Number(item.cook_wait_sec || 0);

    const distCell = dist > 0.01
      ? `<strong style="color:#38bdf8;">${dist.toFixed(1)} km</strong>`
      : `<span class="muted">-</span>`;

    let durCell = dur > 0
      ? `<strong style="color:#fdba74;">${fmtDurationHMS(dur)}</strong>`
      : `<span class="muted">-</span>`;
    if (item.category === "픽업" && cookSec > 0) {
      durCell += `<div style="font-size:11px;color:#fbbf24;margin-top:2px;">조리 ${fmtDurationHMS(cookSec)}</div>`;
    } else if (item.category === "사이클") {
      if (cookSec > 0) {
        durCell += `<div style="font-size:11px;color:#fbbf24;margin-top:2px;">🍳 조리 ${fmtDurationHMS(cookSec)}</div>`;
      }
      if (item.start_clock && item.end_clock) {
        durCell += `<div class="muted" style="font-size:11px;margin-top:2px;">${escapeHtml(item.start_clock)}~${escapeHtml(item.end_clock)}</div>`;
      }
    } else if (item.start_clock && item.end_clock) {
      durCell += `<div class="muted" style="font-size:11px;margin-top:2px;">${escapeHtml(item.start_clock)}~${escapeHtml(item.end_clock)}</div>`;
    }

    let feeCell = `<span class="muted">-</span>`;
    if (fee > 0) {
      feeCell = `<strong style="color:#fde047;">${fmtWon(fee)}</strong>`;
      if (expFee > 0 && expFee !== fee) {
        const diff = fee - expFee;
        const diffColor = diff < 0 ? "#f87171" : "#34d399";
        const sign = diff > 0 ? "+" : "";
        feeCell += `<div style="font-size:11px;font-weight:700;color:${diffColor};margin-top:2px;">제시 대비 ${sign}${fmtWon(diff)}</div>`;
      }
    } else if (expFee > 0) {
      feeCell = `<strong style="color:#93c5fd;">제시 ${fmtWon(expFee)}</strong>`;
    }

    const detailBadges = [];
    if (item.category === "사이클") {
      detailBadges.push(`<strong>#${item.cycle_seq || "-"} (${item.cycle_orders || 0}건)</strong>`);
      if (item.next_anchored) {
        detailBadges.push(`<span class="badge" style="background:#0891b2;color:#fff;">후속콜</span>`);
      }
    } else if (item.category === "콜수락" && item.cycle_orders > 0) {
      detailBadges.push(`<strong>${item.cycle_orders}건 배차</strong>`);
    }
    if (item.store_name) {
      detailBadges.push(`<strong>${escapeHtml(item.store_name)}</strong>`);
    }
    if (item.order_code) {
      detailBadges.push(`<span class="muted">#${escapeHtml(item.order_code)}</span>`);
    }

    const effParts = [];
    if (fee > 0 && dist >= 0.1) {
      effParts.push(`${fmtWon(Math.round(fee / dist))}/km`);
    }
    if (fee > 0 && dur >= 60) {
      effParts.push(`시급 ${fmtWon(Math.round((fee * 3600) / dur))}`);
    }
    const effHtml = effParts.length
      ? `<div style="font-size:11px;color:#34d399;font-weight:600;margin-top:2px;">${effParts.join(" · ")}</div>`
      : "";

    const msgText = (item.message || "").trim();
    const showMsg = msgText && (item.category === "메모" || item.category === "금액차이" || (!item.store_name && !detailBadges.length));
    const msgHtml = showMsg
      ? `<div class="muted" style="font-size:12px;margin-top:2px;">${escapeHtml(msgText)}</div>`
      : "";

    const platBadge = item.platform
      ? `<div style="font-size:11px;color:#94a3b8;margin-top:3px;">${escapeHtml(item.platform)}</div>`
      : "";

    return `
      <tr>
        <td style="white-space:nowrap;" title="${escapeHtml(item.occurred_at || item.work_date || "")}">${escapeHtml(fmtShortWhen(item.occurred_at || item.work_date || ""))}</td>
        <td style="white-space:nowrap;"><span class="badge" style="background:${meta.bg};color:#fff;">${escapeHtml(meta.label)}</span>${platBadge}</td>
        <td class="num" style="white-space:nowrap;">${distCell}</td>
        <td class="num" style="white-space:nowrap;">${durCell}</td>
        <td class="num" style="white-space:nowrap;">${feeCell}</td>
        <td>${detailBadges.join(" · ")}${effHtml}${msgHtml}</td>
        <td class="actions-col">
          <button type="button" class="btn btn-sm btn-ghost act-del-btn" data-act-id="${item.id}">삭제</button>
        </td>
      </tr>
    `;
  }).join("");
}

function bindActivityEvents() {
  document.querySelectorAll(".act-preset-btn").forEach((btn) => {
    btn.addEventListener("click", () => applyActivityPreset(btn.dataset.actPreset));
  });
  el("btn-act-filter")?.addEventListener("click", () => {
    document.querySelectorAll(".act-preset-btn").forEach((b) => b.classList.remove("active"));
    fetchActivityLogs();
  });
  el("act-category")?.addEventListener("change", fetchActivityLogs);
  el("act-platform")?.addEventListener("change", fetchActivityLogs);
  el("act-search")?.addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      e.preventDefault();
      fetchActivityLogs();
    }
  });
  el("btn-act-export-csv")?.addEventListener("click", () => {
    const qs = buildActivityQueryString();
    const url = qs ? `/api/activity-logs/export/csv?${qs}` : "/api/activity-logs/export/csv";
    window.location.href = url;
  });
  el("btn-act-add-memo")?.addEventListener("click", async () => {
    const text = prompt("분석용 메모 로그를 입력하세요 (예: 점심 피크 다율동 대기 효율 좋음)");
    if (!text || !text.trim()) return;
    const res = await fetch("/api/activity-logs", {
      method: "POST",
      headers: { "Content-Type": "application/json", "X-Requested-With": "fetch" },
      body: JSON.stringify({ category: "메모", status: "ok", message: text.trim() }),
    });
    if (res.ok) {
      showToast("메모 로그를 저장했습니다.");
      fetchActivityLogs();
    } else {
      showToast("메모 저장에 실패했습니다.");
    }
  });
  el("act-tbody")?.addEventListener("click", async (ev) => {
    const btn = ev.target.closest(".act-del-btn");
    if (!btn) return;
    const id = btn.dataset.actId;
    if (!id || !confirm("이 활동 로그를 삭제할까요?")) return;
    const res = await fetch(`/api/activity-logs/${id}`, {
      method: "DELETE",
      headers: { "X-Requested-With": "fetch" },
    });
    if (res.ok) {
      showToast("활동 로그를 삭제했습니다.");
      fetchActivityLogs();
    }
  });
}

initAuthShowcase();
