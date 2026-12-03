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
};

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
    } else {
      await loadTransactionsData();
    }
  } catch (err) {
    showToast(err.message || "加载数据失败");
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
  $("tab-overview").classList.toggle("hidden", tab !== "overview");
  $("tab-transactions").classList.toggle("hidden", tab !== "transactions");
  $("page-title").textContent = tab === "overview" ? "记账总览" : "流水明细";
  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.classList.toggle("active", btn.dataset.tab === tab);
  });
  if (tab === "overview") overviewBento?.replayIntro();
  else txBento?.replayIntro();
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
