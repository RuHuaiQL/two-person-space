// DuoLedger Windows PWA Dashboard (严格对齐 docs/openapi.yaml v1.0.0)
import {
  createJellyRadio,
  createMagicBento,
  renderCategoryDonutChart,
  renderTrendLineChart,
} from "./effects.js";

const PRESET_ITEMS = [
  { value: "this_month", label: "本月" },
  { value: "last_month", label: "上月" },
  { value: "last_30", label: "近30天" },
  { value: "this_year", label: "今年" },
];

let memberJelly = null;
let presetJelly = null;
let loginBento = null;
let overviewBento = null;
let txBento = null;

const STORAGE_KEYS = {
  apiBase: "duoledger_api_base",
  accessToken: "duoledger_access_token",
  refreshToken: "duoledger_refresh_token",
  user: "duoledger_user",
};

const CHANNEL_LABELS = {
  wechat: "微信",
  alipay: "支付宝",
  abc: "农行",
  ccb: "建行",
  cmb: "招行",
  fjnx: "福建农信",
};

const DIRECTION_LABELS = {
  expense: "支出",
  income: "收入",
  transfer: "转账还款",
};

const MUSIC_APP_LABELS = {
  netease: "网易云音乐",
  kugou: "酷狗音乐",
  kugou_lite: "酷狗概念版",
  bilibili: "Bilibili",
  other: "其他播放器",
};

const state = {
  apiBase: localStorage.getItem(STORAGE_KEYS.apiBase) || window.location.origin,
  accessToken: localStorage.getItem(STORAGE_KEYS.accessToken) || "",
  refreshToken: localStorage.getItem(STORAGE_KEYS.refreshToken) || "",
  user: null,
  members: [],
  categories: [],
  activeTab: "overview",
  selectedUserId: "",
  startDate: "",
  endDate: "",
  txPage: 1,
  txPageSize: 30,
  txTotal: 0,
  txItems: [],
  musicPresence: [],
  musicServerTime: "",
  musicSettings: { share_now_playing: true, share_history: true },
  musicHistoryPage: 1,
  musicHistoryPageSize: 20,
  musicHistoryTotal: 0,
  musicHistoryUserId: "",
};

let musicPollTimer = null;
let lastMusicCardsSignature = "";

const $ = (id) => document.getElementById(id);

function formatYuan(cents, showSign = false) {
  const num = (cents || 0) / 100;
  const absStr = Math.abs(num).toLocaleString("zh-CN", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  });
  if (showSign && num > 0) return `+¥${absStr}`;
  if (num < 0) return `-¥${absStr}`;
  return `¥${absStr}`;
}

function formatDate(d) {
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

function formatDateTime(iso) {
  if (!iso) return "-";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  const hh = String(d.getHours()).padStart(2, "0");
  const mm = String(d.getMinutes()).padStart(2, "0");
  return `${d.getFullYear()}-${m}-${day} ${hh}:${mm}`;
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

let toastTimer = null;
function showToast(msg) {
  const el = $("global-toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.add("hidden"), 2600);
}

function setPresetRange(preset) {
  const now = new Date();
  let start;
  let end = new Date(now.getFullYear(), now.getMonth(), now.getDate());

  if (preset === "this_month") {
    start = new Date(now.getFullYear(), now.getMonth(), 1);
  } else if (preset === "last_month") {
    start = new Date(now.getFullYear(), now.getMonth() - 1, 1);
    end = new Date(now.getFullYear(), now.getMonth(), 0);
  } else if (preset === "last_30") {
    start = new Date(end);
    start.setDate(start.getDate() - 29);
  } else if (preset === "this_year") {
    start = new Date(now.getFullYear(), 0, 1);
  } else {
    return;
  }

  state.startDate = formatDate(start);
  state.endDate = formatDate(end);
  $("filter-start").value = state.startDate;
  $("filter-end").value = state.endDate;

  if (presetJelly) {
    presetJelly.setValue(preset, false);
  }
}

function buildUrl(path, params = {}) {
  const base = state.apiBase.replace(/\/+$/, "");
  const url = new URL(`${base}${path}`);
  Object.entries(params).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== "") {
      url.searchParams.set(k, String(v));
    }
  });
  return url.toString();
}

async function tryRefreshToken() {
  if (!state.refreshToken) return false;
  try {
    const res = await fetch(buildUrl("/api/v1/auth/refresh"), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ refresh_token: state.refreshToken }),
    });
    if (!res.ok) return false;
    const data = await res.json();
    saveSession(data);
    return true;
  } catch {
    return false;
  }
}

async function apiFetch(path, options = {}, retry = true) {
  const headers = { ...(options.headers || {}) };
  if (state.accessToken) {
    headers.Authorization = `Bearer ${state.accessToken}`;
  }
  if (options.body && !headers["Content-Type"]) {
    headers["Content-Type"] = "application/json";
  }

  const res = await fetch(buildUrl(path, options.params), {
    method: options.method || "GET",
    headers,
    body: options.body,
  });

  if (res.status === 401 && retry && state.refreshToken) {
    const refreshed = await tryRefreshToken();
    if (refreshed) {
      return apiFetch(path, options, false);
    }
    clearSession();
    showLogin("登录已过期，请重新登录");
    throw new Error("Unauthorized");
  }

  if (!res.ok) {
    let detail = `请求失败 (${res.status})`;
    try {
      const errJson = await res.json();
      if (errJson.detail) detail = typeof errJson.detail === "string" ? errJson.detail : JSON.stringify(errJson.detail);
    } catch {
      // ignore
    }
    const err = new Error(detail);
    err.status = res.status;
    throw err;
  }

  if (options.rawResponse) return res;
  if (res.status === 204) return null;
  return res.json();
}

function saveSession(tokenResponse) {
  state.accessToken = tokenResponse.access_token;
  state.refreshToken = tokenResponse.refresh_token;
  state.user = tokenResponse.user;
  localStorage.setItem(STORAGE_KEYS.apiBase, state.apiBase);
  localStorage.setItem(STORAGE_KEYS.accessToken, state.accessToken);
  localStorage.setItem(STORAGE_KEYS.refreshToken, state.refreshToken);
  localStorage.setItem(STORAGE_KEYS.user, JSON.stringify(state.user));
}

function clearSession() {
  stopMusicPolling();
  state.accessToken = "";
  state.refreshToken = "";
  state.user = null;
  localStorage.removeItem(STORAGE_KEYS.accessToken);
  localStorage.removeItem(STORAGE_KEYS.refreshToken);
  localStorage.removeItem(STORAGE_KEYS.user);
}

function showLogin(errorMsg = "") {
  $("app-view").classList.add("hidden");
  $("login-view").classList.remove("hidden");
  $("login-api-base").value = state.apiBase;
  const errEl = $("login-error");
  if (errorMsg) {
    errEl.textContent = errorMsg;
    errEl.classList.remove("hidden");
  } else {
    errEl.classList.add("hidden");
  }
  if (!loginBento) {
    loginBento = createMagicBento($("login-view"), {
      enableTilt: false,
      spotlightRadius: 340,
      intro: true,
    });
  } else {
    loginBento.replayIntro();
  }
}

function showApp() {
  $("login-view").classList.add("hidden");
  $("app-view").classList.remove("hidden");
  if (!overviewBento) {
    overviewBento = createMagicBento($("tab-overview"), {
      enableTilt: true,
      tiltMax: 2.6,
      spotlightRadius: 340,
      intro: true,
    });
  }
  if (!txBento) {
    txBento = createMagicBento($("tab-transactions"), {
      enableTilt: false,
      spotlightRadius: 340,
      intro: true,
    });
  }
}

async function checkHealth() {
  const dot = $("health-dot");
  const text = $("health-text");
  try {
    const res = await fetch(buildUrl("/api/v1/health"));
    if (res.ok) {
      const data = await res.json();
      dot.className = "status-dot ok";
      text.textContent = `后端已连接 v${data.version || "1.0"}`;
      return;
    }
  } catch {
    // ignore
  }
  dot.className = "status-dot err";
  text.textContent = "后端连接异常";
}

function renderMemberTabs() {
  const items = [
    { value: "", label: "全部成员" },
    ...state.members.map((m) => ({ value: m.id, label: m.display_name || m.username })),
  ];
  if (!memberJelly) {
    memberJelly = createJellyRadio($("member-tabs"), {
      swell: 0.12,
      barge: 5,
      shrink: 0.04,
      jelly: 1.0,
      bounce: 0.25,
      stagger: 22,
      stiffness: 580,
      onChange: (uid) => {
        state.selectedUserId = uid || "";
        state.txPage = 1;
        refreshAll();
      },
    });
  }
  memberJelly.render(items, state.selectedUserId);
}

function populateDirectionCategories(selectEl, direction, selectedId = "") {
  const matched = state.categories.filter((c) => !direction || c.direction === direction);
  selectEl.innerHTML =
    `<option value="">未标注</option>` +
    matched.map((c) => `<option value="${escapeHtml(c.id)}">${escapeHtml(c.name)}</option>`).join("");
  if (selectedId && matched.some((c) => c.id === selectedId)) {
    selectEl.value = selectedId;
  } else if (selectEl.id === "add-category" && matched.length > 0 && !selectedId) {
    selectEl.value = matched[0].id;
  } else {
    selectEl.value = "";
  }
}

function renderCategorySelects() {
  const filterSel = $("tx-category");
  const currentFilter = filterSel.value;
  filterSel.innerHTML =
    `<option value="">全部分类</option>` +
    state.categories
      .map((c) => `<option value="${escapeHtml(c.id)}">${escapeHtml(c.name)} (${DIRECTION_LABELS[c.direction] || c.direction})</option>`)
      .join("");
  filterSel.value = currentFilter;

  populateDirectionCategories($("add-category"), $("add-direction").value || "expense");
  populateDirectionCategories($("edit-category"), $("edit-direction").value || "expense");
}

function renderSummary(summary) {
  $("kpi-expense").textContent = formatYuan(summary.total_expense_cents);
  $("kpi-income").textContent = formatYuan(summary.total_income_cents);
  $("kpi-net").textContent = formatYuan(summary.net_cents, true);
  $("kpi-count").textContent = `共 ${summary.transaction_count} 笔有效记录`;
  $("kpi-range-text").textContent = `${state.startDate} 至 ${state.endDate}`;

  // 双人支出占比条
  const bar = $("member-split-bar");
  const legend = $("member-split-legend");
  const members = summary.by_member || [];
  const totalExp = members.reduce((acc, m) => acc + (m.expense_cents || 0), 0);

  if (members.length === 0 || totalExp === 0) {
    bar.innerHTML = `<div style="width:100%;background:#E2E8F0"></div>`;
    legend.innerHTML = `<div class="muted">暂无支出分布数据</div>`;
  } else {
    const colors = ["var(--member-a)", "var(--member-b)", "#6366F1", "#F59E0B"];
    bar.innerHTML = members
      .map((m, idx) => {
        const pct = ((m.expense_cents || 0) / totalExp) * 100;
        return `<div style="width:${pct.toFixed(1)}%;background:${colors[idx % colors.length]}" title="${escapeHtml(m.display_name)}: ${formatYuan(m.expense_cents)}"></div>`;
      })
      .join("");

    legend.innerHTML = members
      .map((m, idx) => {
        const pct = Math.round(((m.expense_cents || 0) / totalExp) * 100);
        return `
          <div class="legend-row">
            <span><span class="legend-dot" style="background:${colors[idx % colors.length]}"></span>${escapeHtml(m.display_name)}</span>
            <strong>${formatYuan(m.expense_cents)} (${pct}%)</strong>
          </div>`;
      })
      .join("");
  }

  // 分类占比饼状图（圆角分段环形图）
  const catWrap = $("category-chart-wrap");
  const catColorMap = new Map(state.categories.map((c) => [c.id, c.color]));
  renderCategoryDonutChart(catWrap, summary.by_category || [], catColorMap, formatYuan);
}

function renderTrendChart(trend) {
  const wrap = $("trend-chart-wrap");
  $("trend-subtitle").textContent = trend.granularity === "month" ? "按月统计" : "按日统计";
  renderTrendLineChart(wrap, trend, formatYuan);
}

function renderChannels(channels) {
  if (!channels || channels.length === 0) return `<span class="muted small">手动</span>`;
  return channels
    .map((ch) => `<span class="pill pill-channel">${escapeHtml(CHANNEL_LABELS[ch] || ch)}</span>`)
    .join("");
}

function renderAmountCell(tx) {
  if (tx.direction === "income") {
    return `<span class="amt-income">+${formatYuan(tx.amount_cents)}</span>`;
  }
  if (tx.direction === "transfer") {
    return `<span class="amt-transfer">${formatYuan(tx.amount_cents)}</span>`;
  }
  return `<span class="amt-expense">-${formatYuan(tx.amount_cents)}</span>`;
}

function renderRecentTransactions(items) {
  const tbody = $("recent-tx-body");
  if (!items || items.length === 0) {
    tbody.innerHTML = `<tr><td colspan="6" class="empty-cell">当前时间段暂无消费记录，Android 端同步后会自动展示在这里。</td></tr>`;
    return;
  }
  tbody.innerHTML = items
    .slice(0, 10)
    .map(
      (tx) => `
      <tr class="${tx.is_ignored ? "ignored-row" : ""}">
        <td class="muted">${formatDateTime(tx.occurred_at)}</td>
        <td><span class="pill">${escapeHtml(tx.user_display_name)}</span></td>
        <td>
          <div><strong>${escapeHtml(tx.merchant || "未命名商户")}</strong></div>
          ${tx.note ? `<div class="muted small">${escapeHtml(tx.note)}</div>` : ""}
        </td>
        <td>${escapeHtml(tx.category_name || "未标注")}</td>
        <td>
          <div>${renderChannels(tx.source_channels)}</div>
          ${tx.account_name ? `<div class="muted small">${escapeHtml(tx.account_name)}</div>` : ""}
        </td>
        <td class="num">${renderAmountCell(tx)}</td>
      </tr>`
    )
    .join("");
}

function renderFullTransactions(data) {
  state.txItems = data.items || [];
  state.txTotal = data.total || 0;
  const tbody = $("full-tx-body");

  if (state.txItems.length === 0) {
    tbody.innerHTML = `<tr><td colspan="8" class="empty-cell">没有符合条件的流水记录</td></tr>`;
  } else {
    tbody.innerHTML = state.txItems
      .map(
        (tx) => `
        <tr class="${tx.is_ignored ? "ignored-row" : ""}">
          <td class="muted">${formatDateTime(tx.occurred_at)}</td>
          <td><span class="pill">${escapeHtml(tx.user_display_name)}</span></td>
          <td>
            <div><strong>${escapeHtml(tx.merchant || "未命名商户")}</strong></div>
            ${tx.note ? `<div class="muted small">${escapeHtml(tx.note)}</div>` : ""}
          </td>
          <td>${escapeHtml(tx.category_name || "未标注")}</td>
          <td>
            <div>${renderChannels(tx.source_channels)}</div>
            ${tx.account_name ? `<div class="muted small">${escapeHtml(tx.account_name)}</div>` : ""}
          </td>
          <td><span class="pill">${escapeHtml(DIRECTION_LABELS[tx.direction] || tx.direction)}</span></td>
          <td class="num">${renderAmountCell(tx)}</td>
          <td class="num">
            <button class="btn btn-outline btn-sm edit-tx-btn" data-id="${escapeHtml(tx.id)}" type="button">调整</button>
          </td>
        </tr>`
      )
      .join("");

    tbody.querySelectorAll(".edit-tx-btn").forEach((btn) => {
      btn.addEventListener("click", () => {
        const tx = state.txItems.find((x) => x.id === btn.dataset.id);
        if (tx) openEditModal(tx);
      });
    });
  }

  const totalPages = Math.max(1, Math.ceil(state.txTotal / state.txPageSize));
  $("tx-total-info").textContent = `共 ${state.txTotal} 条流水`;
  $("page-indicator").textContent = `${state.txPage} / ${totalPages}`;
  $("page-prev").disabled = state.txPage <= 1;
  $("page-next").disabled = state.txPage >= totalPages;
}

function toLocalDateTimeInputValue(d = new Date()) {
  const pad = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function localInputToIsoWithOffset(localStr) {
  const d = localStr ? new Date(localStr) : new Date();
  const tzMin = -d.getTimezoneOffset();
  const sign = tzMin >= 0 ? "+" : "-";
  const absMin = Math.abs(tzMin);
  const pad = (n) => String(n).padStart(2, "0");
  const hh = pad(Math.floor(absMin / 60));
  const mm = pad(absMin % 60);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}:00${sign}${hh}:${mm}`;
}

function openAddModal() {
  $("add-direction").value = "expense";
  $("add-amount").value = "";
  $("add-merchant").value = "";
  $("add-account").value = "现金";
  $("add-note").value = "";
  $("add-occurred-at").value = toLocalDateTimeInputValue(new Date());
  populateDirectionCategories($("add-category"), "expense");
  $("add-modal").classList.remove("hidden");
  setTimeout(() => $("add-amount").focus(), 40);
}

function closeAddModal() {
  $("add-modal").classList.add("hidden");
}

function openEditModal(tx) {
  $("edit-id").value = tx.id;
  $("edit-merchant").value = tx.merchant || "";
  const dir = tx.direction || "expense";
  $("edit-direction").value = dir;
  populateDirectionCategories($("edit-category"), dir, tx.category_id || "");
  $("edit-note").value = tx.note || "";
  $("edit-ignored").checked = Boolean(tx.is_ignored);
  $("edit-modal").classList.remove("hidden");
}

function closeEditModal() {
  $("edit-modal").classList.add("hidden");
}

async function deleteTransactionById(id) {
  try {
    await apiFetch(`/api/v1/ledger/transactions/${id}`, { method: "DELETE" });
    return true;
  } catch (err) {
    if (err.status === 405) {
      await apiFetch(`/api/v1/ledger/transactions/${id}`, {
        method: "PATCH",
        body: JSON.stringify({ is_ignored: true }),
      });
      return false;
    }
    throw err;
  }
}

async function loadOverviewData() {
  const days = Math.max(
    1,
    Math.round((new Date(state.endDate) - new Date(state.startDate)) / 86400000) + 1
  );
  const granularity = days > 45 ? "month" : "day";

  const [summary, trend, recent] = await Promise.all([
    apiFetch("/api/v1/ledger/stats/summary", {
      params: {
        start_date: state.startDate,
        end_date: state.endDate,
        user_id: state.selectedUserId,
      },
    }),
    apiFetch("/api/v1/ledger/stats/trend", {
      params: {
        granularity,
        start_date: state.startDate,
        end_date: state.endDate,
        user_id: state.selectedUserId,
      },
    }),
    apiFetch("/api/v1/ledger/transactions", {
      params: {
        start_date: state.startDate,
        end_date: state.endDate,
        user_id: state.selectedUserId,
        page: 1,
        page_size: 10,
      },
    }),
  ]);

  renderSummary(summary);
  renderTrendChart(trend);
  renderRecentTransactions(recent.items);
}

async function loadTransactionsData() {
  const data = await apiFetch("/api/v1/ledger/transactions", {
    params: {
      start_date: state.startDate,
      end_date: state.endDate,
      user_id: state.selectedUserId,
      category_id: $("tx-category").value,
      direction: $("tx-direction").value,
      keyword: $("tx-keyword").value.trim(),
      include_ignored: $("tx-include-ignored").checked,
      page: state.txPage,
      page_size: state.txPageSize,
    },
  });
  renderFullTransactions(data);
}

async function refreshAll() {
  try {
    if (state.activeTab === "overview") {
      await loadOverviewData();
    } else if (state.activeTab === "transactions") {
      await loadTransactionsData();
    } else if (state.activeTab === "music") {
      await loadMusicData();
    }
  } catch (err) {
    showToast(err.message || "加载数据失败");
  }
}

function formatDurationMs(ms) {
  if (ms === null || ms === undefined || ms < 0) return "";
  const totalSec = Math.floor(ms / 1000);
  const h = Math.floor(totalSec / 3600);
  const m = Math.floor((totalSec % 3600) / 60);
  const s = totalSec % 60;
  if (h > 0) return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  return `${m}:${String(s).padStart(2, "0")}`;
}

function musicAppLabel(sourceApp) {
  if (!sourceApp) return "";
  return MUSIC_APP_LABELS[sourceApp] || sourceApp;
}

function musicStatusInfo(item) {
  if (!item.visible || item.status === "hidden") return { text: "已隐藏", cls: "" };
  if (item.status === "playing" && item.is_stale) return { text: "可能已停播", cls: "stale" };
  if (item.status === "playing") return { text: "正在播放", cls: "playing" };
  if (item.status === "paused") return { text: "已暂停", cls: "paused" };
  return { text: "最近听过", cls: "" };
}

/*
 * 磨砂浮光黑胶唱片卡片渲染与交互
 * Adapted from:
 * - From Uiverse.io by Tsiangana - https://uiverse.io/Tsiangana/modern-monkey-77
 *   MIT License, Copyright (c) Tsiangana (Tsiangana Zau)
 * - From Uiverse.io by TheAbieza - https://uiverse.io/TheAbieza/nasty-vampirebat-71
 *   MIT License, Copyright (c) TheAbieza
 */
function buildVinylCardHtml(item) {
  const badge = musicStatusInfo(item);
  const roleLabel = item.is_self ? `${item.display_name}（我）` : `${item.display_name}（对方）`;
  const isPlayingLive = Boolean(item.visible && item.status === "playing" && !item.is_stale);
  const isHidden = Boolean(!item.visible || item.status === "hidden");
  const hasTrack = Boolean(!isHidden && item.track_title);

  let trackTitleText = "暂无播放记录";
  let artistText = item.is_self ? "打开网易云 / 酷狗 / B 站放首歌试试" : "等待对方播放音乐";
  let metaText = "";

  if (isHidden) {
    trackTitleText = "已隐藏听歌状态";
    artistText = "对方关闭了「正在听」公开开关";
  } else if (hasTrack) {
    trackTitleText = item.track_title;
    artistText = [item.artist, item.album].filter(Boolean).join(" · ") || "未知歌手";
    metaText = [
      musicAppLabel(item.source_app),
      item.device_name,
      item.updated_at ? `更新于 ${formatDateTime(item.updated_at)}` : "",
    ]
      .filter(Boolean)
      .join(" · ");
  }

  const rightActionBtn = item.is_self
    ? `
      <button class="dl-vinyl-btn ${item.share_now_playing ? "is-active" : ""}" data-action="toggle-privacy" type="button">
        <svg viewBox="0 0 16 16" width="13" height="13" fill="currentColor" aria-hidden="true">
          ${
            item.share_now_playing
              ? '<path d="M16 8s-3-5.5-8-5.5S0 8 0 8s3 5.5 8 5.5S16 8 16 8zM1.173 8a13.133 13.133 0 0 1 1.66-2.043C4.12 4.668 5.88 3.5 8 3.5c2.12 0 3.879 1.168 5.168 2.457A13.133 13.133 0 0 1 14.828 8c-.058.087-.122.183-.195.288-.335.48-.83 1.12-1.465 1.755C11.879 11.332 10.119 12.5 8 12.5c-2.12 0-3.879-1.168-5.168-2.457A13.134 13.134 0 0 1 1.172 8z"/><path d="M8 5.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z"/>'
              : '<path d="M13.359 11.238C15.06 9.72 16 8 16 8s-3-5.5-8-5.5a7.028 7.028 0 0 0-2.79.588l.77.771A5.944 5.944 0 0 1 8 3.5c2.12 0 3.879 1.168 5.168 2.457A13.134 13.134 0 0 1 14.828 8c-.058.087-.122.183-.195.288-.335.48-.83 1.12-1.465 1.755-.165.165-.337.328-.517.486l.708.709z"/><path d="M11.297 9.176a3.5 3.5 0 0 0-4.474-4.474l.823.823a2.5 2.5 0 0 1 2.829 2.829l.822.822zm-2.943 1.299.822.822a3.5 3.5 0 0 1-4.474-4.474l.823.823a2.5 2.5 0 0 0 2.829 2.829z"/><path d="M3.35 5.47c-.18.16-.353.322-.518.487A13.134 13.134 0 0 0 1.172 8l.195.288c.335.48.83 1.12 1.465 1.755C4.121 11.332 5.881 12.5 8 12.5c.716 0 1.39-.133 2.02-.36l.77.772A7.029 7.029 0 0 1 8 13.5C3 13.5 0 8 0 8s.939-1.721 2.641-3.238l.708.709zm10.296 8.884-12-12 .708-.708 12 12-.708.708z"/>'
          }
        </svg>
        <span>${item.share_now_playing ? "公开中" : "已隐藏"}</span>
      </button>
    `
    : `
      <button class="dl-vinyl-btn" data-action="refresh" type="button">
        <svg viewBox="0 0 16 16" width="13" height="13" fill="currentColor" aria-hidden="true">
          <path fill-rule="evenodd" d="M8 3a5 5 0 1 0 4.546 2.914.5.5 0 0 1 .908-.417A6 6 0 1 1 8 2v1z"/>
          <path d="M8 4.466V.534a.25.25 0 0 1 .41-.192l2.36 1.966c.12.1.12.284 0 .384L8.41 4.658A.25.25 0 0 1 8 4.466z"/>
        </svg>
        <span>立即刷新</span>
      </button>
    `;

  return `
    <article class="dl-vinyl-card ${item.is_self ? "is-self" : "is-partner"} ${isPlayingLive ? "is-playing" : ""} ${isHidden ? "is-hidden" : ""}" data-user-id="${escapeHtml(item.user_id)}">
      <div class="dl-vinyl-orb dl-vinyl-orb-purple"></div>
      <div class="dl-vinyl-orb dl-vinyl-orb-mint"></div>
      <div class="dl-vinyl-glass">
        <span class="dl-vinyl-pill">
          <span class="dl-vinyl-pill-dot ${badge.cls}"></span>
          <span>${escapeHtml(roleLabel)} · ${badge.text}</span>
        </span>

        <div class="dl-turntable" aria-hidden="true">
          <div class="dl-turntable-plate">
            <div class="dl-turntable-disc">
              <div class="dl-turntable-groove">
                <div class="dl-turntable-label">
                  <div class="dl-turntable-center"></div>
                </div>
              </div>
            </div>
          </div>
          <div class="dl-turntable-arm">
            <div class="dl-turntable-arm-rect"></div>
            <div class="dl-turntable-arm-circ"></div>
          </div>
        </div>

        <div class="dl-vinyl-info">
          <div class="dl-vinyl-track" title="${escapeHtml(trackTitleText)}">${escapeHtml(trackTitleText)}</div>
          <div class="dl-vinyl-artist" title="${escapeHtml(artistText)}">${escapeHtml(artistText)}</div>
          ${metaText ? `<div class="dl-vinyl-meta">${escapeHtml(metaText)}</div>` : ""}
        </div>

        <div class="dl-vinyl-actions">
          <button class="dl-vinyl-btn" data-action="history" data-user-id="${escapeHtml(item.user_id)}" type="button">
            <svg viewBox="0 0 16 16" width="13" height="13" fill="currentColor" aria-hidden="true">
              <path d="M12 13c0 1.105-1.12 2-2.5 2S7 14.105 7 13s1.12-2 2.5-2 2.5.895 2.5 2z"/>
              <path d="M12 3v10h-1V3h1z" fill-rule="evenodd"/>
              <path d="M11 2.82a1 1 0 0 1 .804-.98l3-.6A1 1 0 0 1 16 2.22V4l-5 1V2.82z"/>
              <path d="M0 11.5a.5.5 0 0 1 .5-.5H4a.5.5 0 0 1 0 1H.5a.5.5 0 0 1-.5-.5zm0-4A.5.5 0 0 1 .5 7H8a.5.5 0 0 1 0 1H.5a.5.5 0 0 1-.5-.5zm0-4A.5.5 0 0 1 .5 3H8a.5.5 0 0 1 0 1H.5a.5.5 0 0 1-.5-.5z" fill-rule="evenodd"/>
            </svg>
            <span>${item.is_self ? "我的历史" : "TA的历史"}</span>
          </button>
          ${rightActionBtn}
        </div>
      </div>
    </article>
  `;
}

function renderMusicPresence() {
  const grid = $("music-presence-grid");
  if (!grid) return;

  const sorted = [...state.musicPresence].sort((a, b) => Number(a.is_self) - Number(b.is_self));
  if (!sorted.length) {
    lastMusicCardsSignature = "";
    grid.innerHTML = `<div class="dl-vinyl-card"><div class="dl-vinyl-glass"><div class="muted">暂无成员状态</div></div></div>`;
    return;
  }

  // 仅在状态/歌名/隐私/更新时间变化时重建 DOM，防止 4 秒轮询打断黑胶旋转与浮光动画
  const signature = JSON.stringify(
    sorted.map((i) => [
      i.user_id,
      i.display_name,
      i.visible,
      i.share_now_playing,
      i.status,
      i.is_stale,
      i.track_title,
      i.artist,
      i.album,
      i.source_app,
      i.device_name,
      i.updated_at,
    ])
  );

  if (signature !== lastMusicCardsSignature) {
    lastMusicCardsSignature = signature;
    grid.innerHTML = sorted.map(buildVinylCardHtml).join("");
  }
}

function renderMusicHistoryMemberSelect() {
  const sel = $("music-history-member");
  if (!sel) return;
  const current = state.musicHistoryUserId;
  sel.innerHTML = `<option value="">全部公开成员</option>`;
  state.members.forEach((m) => {
    const opt = document.createElement("option");
    opt.value = m.id;
    const isSelf = state.user && m.id === state.user.id;
    opt.textContent = isSelf ? `${m.display_name || m.username}（我）` : (m.display_name || m.username);
    sel.appendChild(opt);
  });
  sel.value = current;
}

function renderMusicHistory(data) {
  state.musicHistoryTotal = data.total || 0;
  const tip = $("music-history-privacy-tip");
  const tbody = $("music-history-body");

  if (data.hidden_by_privacy) {
    tip.classList.remove("hidden");
    tbody.innerHTML = "";
  } else {
    tip.classList.add("hidden");
    if (!data.items || !data.items.length) {
      tbody.innerHTML = `<tr><td colspan="5" class="muted" style="text-align:center;padding:24px;">暂无听歌历史记录</td></tr>`;
    } else {
      tbody.innerHTML = data.items
        .map(
          (item) => `
          <tr>
            <td>${escapeHtml(formatDateTime(item.started_at))}</td>
            <td>${escapeHtml(item.user_display_name || "-")}</td>
            <td><strong>${escapeHtml(item.track_title)}</strong></td>
            <td>${escapeHtml(item.artist || "-")}</td>
            <td>${escapeHtml(musicAppLabel(item.source_app) || "-")}</td>
          </tr>
        `
        )
        .join("");
    }
  }

  const totalPages = Math.max(1, Math.ceil(state.musicHistoryTotal / state.musicHistoryPageSize));
  $("music-history-total").textContent = `共 ${state.musicHistoryTotal} 条`;
  $("music-page-indicator").textContent = `${state.musicHistoryPage} / ${totalPages}`;
  $("music-page-prev").disabled = state.musicHistoryPage <= 1;
  $("music-page-next").disabled = state.musicHistoryPage >= totalPages;
}

async function loadMusicData({ silent = false } = {}) {
  try {
    const [nowData, settingsData, historyData] = await Promise.all([
      apiFetch("/api/v1/music/now-playing"),
      apiFetch("/api/v1/music/settings"),
      apiFetch("/api/v1/music/history", {
        params: {
          user_id: state.musicHistoryUserId,
          page: state.musicHistoryPage,
          page_size: state.musicHistoryPageSize,
        },
      }),
    ]);

    state.musicPresence = nowData.items || [];
    state.musicServerTime = nowData.server_time || "";
    state.musicSettings = settingsData || state.musicSettings;

    $("music-share-now-playing").checked = Boolean(state.musicSettings.share_now_playing);
    $("music-share-history").checked = Boolean(state.musicSettings.share_history);
    $("music-sync-meta").textContent = `最近同步 ${formatDateTime(new Date().toISOString())} · 每 4 秒自动刷新`;

    renderMusicPresence();
    renderMusicHistory(historyData);
  } catch (err) {
    if (!silent) showToast(err.message || "加载听歌状态失败");
  }
}

function startMusicPolling() {
  stopMusicPolling();
  if (state.activeTab !== "music" || !state.accessToken || document.hidden) return;
  musicPollTimer = setInterval(() => {
    if (state.activeTab === "music" && state.accessToken && !document.hidden) {
      loadMusicData({ silent: true });
    }
  }, 4000);
}

function stopMusicPolling() {
  if (musicPollTimer) {
    clearInterval(musicPollTimer);
    musicPollTimer = null;
  }
}

async function exportCsv() {
  try {
    const res = await apiFetch("/api/v1/ledger/export.csv", {
      params: {
        start_date: state.startDate,
        end_date: state.endDate,
        user_id: state.selectedUserId,
      },
      rawResponse: true,
    });
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `duoledger_${state.startDate}_${state.endDate}.csv`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
    showToast("CSV 账单已开始下载");
  } catch (err) {
    showToast(err.message || "导出失败");
  }
}

function switchTab(tab) {
  state.activeTab = tab;
  const isMusic = tab === "music";

  $("tab-overview").classList.toggle("hidden", tab !== "overview");
  $("tab-transactions").classList.toggle("hidden", tab !== "transactions");
  $("tab-music").classList.toggle("hidden", !isMusic);

  const titles = {
    overview: "记账总览",
    transactions: "流水明细",
    music: "正在听",
  };
  $("page-title").textContent = titles[tab] || "记账总览";

  // 切换到音乐模块时隐藏记账专属的顶部筛选与操作按钮
  $("member-tabs").classList.toggle("hidden", isMusic);
  $("preset-group").classList.toggle("hidden", isMusic);
  document.querySelector(".date-range")?.classList.toggle("hidden", isMusic);
  $("add-tx-btn").classList.toggle("hidden", isMusic);
  $("export-btn").classList.toggle("hidden", isMusic);

  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.classList.toggle("active", btn.dataset.tab === tab);
  });

  if (tab === "overview") {
    stopMusicPolling();
    overviewBento?.replayIntro();
  } else if (tab === "transactions") {
    stopMusicPolling();
    txBento?.replayIntro();
  } else if (isMusic) {
    startMusicPolling();
  }
  refreshAll();
}

async function bootApp() {
  showApp();
  checkHealth();
  try {
    const [me, categories] = await Promise.all([
      apiFetch("/api/v1/auth/me"),
      apiFetch("/api/v1/ledger/categories"),
    ]);
    state.user = me.user;
    state.members = me.space_members || [];
    state.categories = categories || [];

    $("current-user-name").textContent = state.user.display_name || state.user.username;
    $("current-user-id").textContent = `@${state.user.username}`;

    renderMemberTabs();
    renderMusicHistoryMemberSelect();
    renderCategorySelects();
    setPresetRange("this_month");
    await refreshAll();
  } catch (err) {
    if (err.message !== "Unauthorized") {
      showToast(err.message || "初始化失败");
    }
  }
}

function bindEvents() {
  $("login-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const btn = $("login-submit");
    const errEl = $("login-error");
    errEl.classList.add("hidden");
    const customBase = $("login-api-base").value.trim();
    if (customBase) state.apiBase = customBase.replace(/\/+$/, "");

    btn.disabled = true;
    btn.textContent = "登录中…";
    try {
      const res = await fetch(buildUrl("/api/v1/auth/login"), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          username: $("login-username").value.trim(),
          password: $("login-password").value,
          device_name: "Windows PWA Dashboard",
        }),
      });
      if (!res.ok) {
        throw new Error(res.status === 401 ? "用户名或密码错误" : `登录失败 (${res.status})`);
      }
      const data = await res.json();
      saveSession(data);
      await bootApp();
    } catch (err) {
      errEl.textContent = err.message || "无法连接服务器，请检查网络或地址";
      errEl.classList.remove("hidden");
    } finally {
      btn.disabled = false;
      btn.textContent = "登录看板";
    }
  });

  $("logout-btn").addEventListener("click", () => {
    clearSession();
    showLogin();
  });

  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.addEventListener("click", () => switchTab(btn.dataset.tab));
  });

  $("ledger-module-toggle")?.addEventListener("click", () => {
    const mod = $("nav-module-ledger");
    const collapsed = mod.classList.toggle("collapsed");
    $("ledger-module-toggle").setAttribute("aria-expanded", String(!collapsed));
  });

  $("music-share-now-playing")?.addEventListener("change", async (e) => {
    const checked = e.target.checked;
    try {
      state.musicSettings = await apiFetch("/api/v1/music/settings", {
        method: "PATCH",
        body: JSON.stringify({ share_now_playing: checked }),
      });
      showToast(checked ? "已开启「正在听」状态公开" : "已关闭「正在听」状态公开");
      loadMusicData({ silent: true });
    } catch (err) {
      e.target.checked = !checked;
      showToast(err.message || "保存隐私设置失败");
    }
  });

  $("music-presence-grid")?.addEventListener("click", async (e) => {
    const btn = e.target.closest(".dl-vinyl-btn");
    if (!btn || btn.disabled) return;
    const action = btn.dataset.action;

    if (action === "history") {
      const uid = btn.dataset.userId || "";
      state.musicHistoryUserId = uid;
      state.musicHistoryPage = 1;
      const sel = $("music-history-member");
      if (sel) sel.value = uid;
      await loadMusicData();
      $("music-history-body")?.closest(".panel")?.scrollIntoView({ behavior: "smooth", block: "start" });
    } else if (action === "refresh") {
      await loadMusicData();
      showToast("已刷新最新听歌状态");
    } else if (action === "toggle-privacy") {
      const next = !state.musicSettings.share_now_playing;
      try {
        state.musicSettings = await apiFetch("/api/v1/music/settings", {
          method: "PATCH",
          body: JSON.stringify({ share_now_playing: next }),
        });
        $("music-share-now-playing").checked = Boolean(state.musicSettings.share_now_playing);
        showToast(next ? "已开启「正在听」状态公开" : "已关闭「正在听」状态公开");
        await loadMusicData({ silent: true });
      } catch (err) {
        showToast(err.message || "切换公开状态失败");
      }
    }
  });

  $("music-share-history")?.addEventListener("change", async (e) => {
    const checked = e.target.checked;
    try {
      state.musicSettings = await apiFetch("/api/v1/music/settings", {
        method: "PATCH",
        body: JSON.stringify({ share_history: checked }),
      });
      showToast(checked ? "已开启听歌历史公开" : "已关闭听歌历史公开");
      loadMusicData({ silent: true });
    } catch (err) {
      e.target.checked = !checked;
      showToast(err.message || "保存隐私设置失败");
    }
  });

  $("music-history-member")?.addEventListener("change", (e) => {
    state.musicHistoryUserId = e.target.value;
    state.musicHistoryPage = 1;
    loadMusicData();
  });

  $("music-page-prev")?.addEventListener("click", () => {
    if (state.musicHistoryPage > 1) {
      state.musicHistoryPage -= 1;
      loadMusicData();
    }
  });

  $("music-page-next")?.addEventListener("click", () => {
    const totalPages = Math.max(1, Math.ceil(state.musicHistoryTotal / state.musicHistoryPageSize));
    if (state.musicHistoryPage < totalPages) {
      state.musicHistoryPage += 1;
      loadMusicData();
    }
  });

  document.addEventListener("visibilitychange", () => {
    if (state.activeTab !== "music" || !state.accessToken) return;
    if (document.hidden) {
      stopMusicPolling();
    } else {
      loadMusicData({ silent: true });
      startMusicPolling();
    }
  });

  $("goto-all-tx").addEventListener("click", () => switchTab("transactions"));

  presetJelly = createJellyRadio($("preset-group"), {
    swell: 0.11,
    barge: 4,
    shrink: 0.04,
    jelly: 1.0,
    bounce: 0.25,
    stagger: 20,
    stiffness: 580,
    onChange: (preset) => {
      setPresetRange(preset);
      state.txPage = 1;
      refreshAll();
    },
  });
  presetJelly.render(PRESET_ITEMS, "this_month");

  $("filter-start").addEventListener("change", () => {
    state.startDate = $("filter-start").value;
    presetJelly?.setValue(null, false);
    state.txPage = 1;
    refreshAll();
  });

  $("filter-end").addEventListener("change", () => {
    state.endDate = $("filter-end").value;
    presetJelly?.setValue(null, false);
    state.txPage = 1;
    refreshAll();
  });

  $("add-tx-btn").addEventListener("click", openAddModal);
  $("add-close").addEventListener("click", closeAddModal);
  $("add-cancel").addEventListener("click", closeAddModal);
  $("add-direction").addEventListener("change", () => {
    populateDirectionCategories($("add-category"), $("add-direction").value);
  });
  $("add-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const yuan = Number.parseFloat($("add-amount").value);
    const amountCents = Math.round(yuan * 100);
    if (!Number.isFinite(amountCents) || amountCents <= 0) {
      showToast("请输入大于 0 的金额");
      return;
    }
    const submitBtn = $("add-submit");
    submitBtn.disabled = true;
    submitBtn.textContent = "保存中…";
    try {
      const direction = $("add-direction").value;
      const catVal = $("add-category").value;
      const merchant = $("add-merchant").value.trim() || (direction === "income" ? "手动收入" : "手动消费");
      await apiFetch("/api/v1/ledger/transactions", {
        method: "POST",
        body: JSON.stringify({
          amount_cents: amountCents,
          direction,
          category_id: catVal || null,
          merchant,
          account_name: $("add-account").value.trim() || "现金",
          note: $("add-note").value.trim() || null,
          occurred_at: localInputToIsoWithOffset($("add-occurred-at").value),
        }),
      });
      closeAddModal();
      showToast("已成功记入账本");
      refreshAll();
    } catch (err) {
      showToast(err.message || "新增账单失败");
    } finally {
      submitBtn.disabled = false;
      submitBtn.textContent = "保存入账";
    }
  });

  $("refresh-btn").addEventListener("click", refreshAll);
  $("export-btn").addEventListener("click", exportCsv);

  $("tx-search-btn").addEventListener("click", () => {
    state.txPage = 1;
    loadTransactionsData();
  });
  $("tx-keyword").addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      state.txPage = 1;
      loadTransactionsData();
    }
  });

  $("page-prev").addEventListener("click", () => {
    if (state.txPage > 1) {
      state.txPage -= 1;
      loadTransactionsData();
    }
  });
  $("page-next").addEventListener("click", () => {
    const totalPages = Math.max(1, Math.ceil(state.txTotal / state.txPageSize));
    if (state.txPage < totalPages) {
      state.txPage += 1;
      loadTransactionsData();
    }
  });

  $("edit-close").addEventListener("click", closeEditModal);
  $("edit-cancel").addEventListener("click", closeEditModal);
  $("edit-direction").addEventListener("change", () => {
    populateDirectionCategories($("edit-category"), $("edit-direction").value);
  });
  $("edit-delete").addEventListener("click", async () => {
    const id = $("edit-id").value;
    if (!id) return;
    if (!window.confirm("确认删除这笔账单？删除后将不再计入账本与统计。")) return;
    try {
      await deleteTransactionById(id);
      closeEditModal();
      showToast("账单已删除");
      refreshAll();
    } catch (err) {
      showToast(err.message || "删除失败");
    }
  });
  $("edit-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const id = $("edit-id").value;
    const catVal = $("edit-category").value;
    try {
      await apiFetch(`/api/v1/ledger/transactions/${id}`, {
        method: "PATCH",
        body: JSON.stringify({
          merchant: $("edit-merchant").value.trim() || null,
          direction: $("edit-direction").value,
          category_id: catVal || null,
          note: $("edit-note").value.trim() || null,
          is_ignored: $("edit-ignored").checked,
        }),
      });
      closeEditModal();
      showToast("已保存修改");
      refreshAll();
    } catch (err) {
      showToast(err.message || "保存失败");
    }
  });
}

// 注册 Service Worker 以支持 Windows Edge/Chrome 一键安装为桌面软件（PWA）
if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => {
    navigator.serviceWorker.register("/sw.js").catch(() => {});
  });
}

bindEvents();
if (state.accessToken) {
  bootApp();
} else {
  showLogin();
}
