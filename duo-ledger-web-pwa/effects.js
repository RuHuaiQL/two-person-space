// DuoLedger Motion & Chart Engine (Zero-dependency ES Module)
// Integrates:
// 1. MagicBento (cursor border glow, inner spotlight, click shockwave, staggered intro)
// 2. JellyRadio (spring wide-before-tall squash/stretch & neighbor shove physics)
// 3. Linear Trend Line Chart (with non-overlapping date ticks + interactive scrub crosshair)
// 4. Rounded-Corner Pad-Angle Donut Pie Chart (with center emphasis + legend sync)

const REDUCED_MOTION_QUERY = "(prefers-reduced-motion: reduce)";

function prefersReducedMotion() {
  return typeof window !== "undefined" && window.matchMedia(REDUCED_MOTION_QUERY).matches;
}

function clamp(v, min, max) {
  return Math.min(max, Math.max(min, v));
}

function escapeHtml(str) {
  return String(str ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

// ============================================================================
// 1. MagicBento Engine (ported from React Bits MagicBento for Light Theme)
// ============================================================================
export function createMagicBento(root, options = {}) {
  if (!root) return { sync() {}, destroy() {}, replayIntro() {} };

  const cfg = {
    cardSelector: options.cardSelector || ".bento-card",
    glowRgb: options.glowRgb || "30, 64, 175", // PrimaryBlue RGB
    spotlightRadius: options.spotlightRadius || 320,
    enableBorderGlow: options.enableBorderGlow !== false,
    enableSpotlight: options.enableSpotlight !== false,
    enableTilt: Boolean(options.enableTilt),
    tiltMax: options.tiltMax ?? 3.2,
    clickEffect: options.clickEffect !== false,
    intro: options.intro !== false,
    staggerMs: options.staggerMs ?? 65,
  };

  root.classList.add("mb-scope");
  root.style.setProperty("--mb-glow-rgb", cfg.glowRgb);
  root.style.setProperty("--mb-spot-size", `${cfg.spotlightRadius}px`);
  root.style.setProperty("--mb-border-size", `${Math.round(cfg.spotlightRadius * 0.78)}px`);

  const reduced = prefersReducedMotion();
  const motion = !reduced;
  if (motion) root.dataset.mbMotion = "";
  else delete root.dataset.mbMotion;

  const pointer = { x: -1e5, y: -1e5, inside: false, downCard: null };
  const light = { x: -1e5, y: -1e5, near: 0, ready: false };
  const wave = { x: 0, y: 0, t: -1, duration: 1.0, reach: 760 };
  const stateMap = new WeakMap();
  let cards = [];
  let rects = [];
  let bounds = null;
  let dirty = true;
  let raf = 0;
  let last = 0;
  let introPlayed = false;

  const getState = (card) => {
    let s = stateMap.get(card);
    if (!s) {
      s = {
        hot: 0,
        rx: 0,
        ry: 0,
        vrx: 0,
        vry: 0,
        press: 1,
        vpress: 0,
        written: {},
      };
      stateMap.set(card, s);
    }
    return s;
  };

  const writeVar = (card, st, name, val) => {
    if (st.written[name] === val) return;
    st.written[name] = val;
    card.style.setProperty(name, val);
  };

  const ensureLayers = (card) => {
    card.classList.add("mb-card");
    if (cfg.enableSpotlight && !card.querySelector(":scope > .mb-light")) {
      const el = document.createElement("span");
      el.className = "mb-light";
      el.setAttribute("aria-hidden", "true");
      card.prepend(el);
    }
    if (!card.querySelector(":scope > .mb-rim")) {
      const rim = document.createElement("span");
      rim.className = "mb-rim";
      rim.setAttribute("aria-hidden", "true");
      card.append(rim);
    }
    if (cfg.enableBorderGlow && !card.querySelector(":scope > .mb-border")) {
      const border = document.createElement("span");
      border.className = "mb-border";
      border.setAttribute("aria-hidden", "true");
      card.append(border);
    }
  };

  const collectCards = () => {
    cards = Array.from(root.querySelectorAll(cfg.cardSelector));
    cards.forEach(ensureLayers);
  };

  const measure = () => {
    dirty = false;
    bounds = root.getBoundingClientRect();
    rects = cards.map((c) => c.getBoundingClientRect());
  };

  const startWave = (x, y, duration = 0.95) => {
    if (!motion || !bounds) return;
    wave.x = x;
    wave.y = y;
    wave.t = 0;
    wave.duration = duration;
    wave.reach =
      Math.max(
        Math.hypot(x - bounds.left, y - bounds.top),
        Math.hypot(x - bounds.right, y - bounds.top),
        Math.hypot(x - bounds.left, y - bounds.bottom),
        Math.hypot(x - bounds.right, y - bounds.bottom)
      ) + 140;
  };

  const wake = () => {
    if (raf || !motion) return;
    last = performance.now();
    raf = requestAnimationFrame(frame);
  };

  const frame = (now) => {
    raf = 0;
    const dt = Math.min(0.05, Math.max(0.001, (now - last) / 1000));
    last = now;
    if (dirty) measure();
    if (!bounds || bounds.width === 0 || bounds.height === 0) return;

    let busy = false;
    const margin = cfg.spotlightRadius * 0.5;
    const near =
      pointer.inside &&
      pointer.x > bounds.left - margin &&
      pointer.x < bounds.right + margin &&
      pointer.y > bounds.top - margin &&
      pointer.y < bounds.bottom + margin
        ? 1
        : 0;

    if (!light.ready && near) {
      light.x = pointer.x;
      light.y = pointer.y;
      light.ready = true;
    }

    const follow = 1 - Math.exp(-dt / 0.055);
    light.x += (pointer.x - light.x) * follow;
    light.y += (pointer.y - light.y) * follow;

    const fade = 1 - Math.exp(-dt / (near > light.near ? 0.12 : 0.36));
    light.near += (near - light.near) * fade;
    if (Math.abs(near - light.near) < 0.002) light.near = near;
    else busy = true;
    if (Math.abs(pointer.x - light.x) + Math.abs(pointer.y - light.y) > 0.35) busy = true;

    let waveRadius = 0;
    let waveAlpha = 0;
    if (wave.t >= 0) {
      wave.t += dt;
      const progress = Math.min(1, wave.t / wave.duration);
      waveRadius = wave.reach * (1 - Math.pow(1 - progress, 2.2));
      waveAlpha = Math.pow(1 - progress, 1.35);
      if (progress >= 1) {
        wave.t = -1;
        waveAlpha = 0;
      } else {
        busy = true;
      }
    }

    const steps = Math.max(1, Math.ceil(dt / (1 / 240)));
    const h = dt / steps;

    cards.forEach((card, idx) => {
      const rect = rects[idx];
      if (!rect || rect.width === 0) return;
      const st = getState(card);
      const lx = light.x - rect.left;
      const ly = light.y - rect.top;
      const px = pointer.x - rect.left;
      const py = pointer.y - rect.top;
      const inside = pointer.inside && px >= 0 && py >= 0 && px <= rect.width && py <= rect.height;

      const hotTarget = inside && cfg.enableSpotlight ? 1 : 0;
      st.hot += (hotTarget - st.hot) * (1 - Math.exp(-dt / (hotTarget > st.hot ? 0.14 : 0.32)));
      if (Math.abs(hotTarget - st.hot) < 0.002) st.hot = hotTarget;
      else busy = true;

      const allowTilt = cfg.enableTilt && card.dataset.mbTilt !== "off";
      const u = clamp(px / Math.max(1, rect.width), 0, 1) - 0.5;
      const v = clamp(py / Math.max(1, rect.height), 0, 1) - 0.5;
      const targetRx = inside && allowTilt ? -v * 2 * cfg.tiltMax : 0;
      const targetRy = inside && allowTilt ? u * 2 * cfg.tiltMax : 0;
      const targetPress = pointer.downCard === card && cfg.clickEffect && card.dataset.mbPress !== "off" ? 0.988 : 1;

      for (let s = 0; s < steps; s++) {
        st.vrx += (170 * (targetRx - st.rx) - 20 * st.vrx) * h;
        st.rx += st.vrx * h;
        st.vry += (170 * (targetRy - st.ry) - 20 * st.vry) * h;
        st.ry += st.vry * h;
        st.vpress += (420 * (targetPress - st.press) - 28 * st.vpress) * h;
        st.press += st.vpress * h;
      }

      if (Math.abs(targetRx - st.rx) < 0.002 && Math.abs(st.vrx) < 0.01) {
        st.rx = targetRx;
        st.vrx = 0;
      } else busy = true;

      if (Math.abs(targetRy - st.ry) < 0.002 && Math.abs(st.vry) < 0.01) {
        st.ry = targetRy;
        st.vry = 0;
      } else busy = true;

      if (Math.abs(targetPress - st.press) < 0.0002 && Math.abs(st.vpress) < 0.001) {
        st.press = targetPress;
        st.vpress = 0;
      } else busy = true;

      writeVar(card, st, "--mb-x", `${lx.toFixed(1)}px`);
      writeVar(card, st, "--mb-y", `${ly.toFixed(1)}px`);
      writeVar(card, st, "--mb-near", (cfg.enableBorderGlow ? light.near : 0).toFixed(3));
      writeVar(card, st, "--mb-hot", st.hot.toFixed(3));
      writeVar(card, st, "--mb-rx", `${st.rx.toFixed(3)}deg`);
      writeVar(card, st, "--mb-ry", `${st.ry.toFixed(3)}deg`);
      writeVar(card, st, "--mb-press", st.press.toFixed(4));
      writeVar(card, st, "--mb-wx", `${(wave.x - rect.left).toFixed(1)}px`);
      writeVar(card, st, "--mb-wy", `${(wave.y - rect.top).toFixed(1)}px`);
      writeVar(card, st, "--mb-wr", `${waveRadius.toFixed(1)}px`);
      writeVar(card, st, "--mb-wa", waveAlpha.toFixed(3));
    });

    if (busy) raf = requestAnimationFrame(frame);
  };

  const isInteractiveControl = (target) => {
    if (!(target instanceof Element)) return false;
    return Boolean(target.closest("input, select, textarea, a, button, label"));
  };

  const onPointerMove = (e) => {
    pointer.x = e.clientX;
    pointer.y = e.clientY;
    pointer.inside = true;
    wake();
  };

  const onPointerOut = (e) => {
    if (e.relatedTarget) return;
    pointer.inside = false;
    pointer.downCard = null;
    wake();
  };

  const onPointerDown = (e) => {
    pointer.x = e.clientX;
    pointer.y = e.clientY;
    pointer.inside = true;
    const card = e.target instanceof Element ? e.target.closest(cfg.cardSelector) : null;
    if (card && root.contains(card) && !isInteractiveControl(e.target)) {
      pointer.downCard = card;
    }
    wake();
  };

  const onPointerRelease = () => {
    if (!pointer.downCard) return;
    pointer.downCard = null;
    wake();
  };

  const onClick = (e) => {
    if (!cfg.clickEffect || !motion) return;
    const card = e.target instanceof Element ? e.target.closest(cfg.cardSelector) : null;
    if (!card || !root.contains(card) || isInteractiveControl(e.target)) return;
    if (dirty) measure();
    startWave(e.clientX, e.clientY, 0.95);
    wake();
  };

  const onDirty = () => {
    dirty = true;
    wake();
  };

  const replayIntro = () => {
    collectCards();
    if (!cfg.intro || !motion) {
      cards.forEach((c) => {
        c.dataset.mbState = "in";
      });
      return;
    }
    root.dataset.mbIntro = "";
    cards.forEach((card, i) => {
      card.style.setProperty("--mb-delay", `${i * cfg.staggerMs}ms`);
      delete card.dataset.mbState;
    });
    // Force layout flush then transition in
    void root.offsetWidth;
    requestAnimationFrame(() => {
      cards.forEach((card) => {
        card.dataset.mbState = "in";
      });
      measure();
      setTimeout(() => {
        if (bounds && bounds.width > 0) {
          startWave(bounds.left + 20, bounds.top + 20, 1.35);
          wake();
        }
      }, 180);
    });
    introPlayed = true;
  };

  const sync = () => {
    collectCards();
    dirty = true;
    if (!introPlayed) {
      replayIntro();
    } else {
      cards.forEach((c) => {
        c.dataset.mbState = "in";
      });
      wake();
    }
  };

  window.addEventListener("pointermove", onPointerMove, { passive: true });
  window.addEventListener("pointerdown", onPointerDown, { passive: true });
  window.addEventListener("pointerup", onPointerRelease, { passive: true });
  window.addEventListener("pointercancel", onPointerRelease, { passive: true });
  window.addEventListener("scroll", onDirty, { passive: true, capture: true });
  window.addEventListener("resize", onDirty, { passive: true });
  document.addEventListener("pointerout", onPointerOut);
  root.addEventListener("click", onClick);

  const ro = new ResizeObserver(onDirty);
  ro.observe(root);

  sync();

  return {
    sync,
    replayIntro,
    destroy() {
      cancelAnimationFrame(raf);
      ro.disconnect();
      window.removeEventListener("pointermove", onPointerMove);
      window.removeEventListener("pointerdown", onPointerDown);
      window.removeEventListener("pointerup", onPointerRelease);
      window.removeEventListener("pointercancel", onPointerRelease);
      window.removeEventListener("scroll", onDirty, { capture: true });
      window.removeEventListener("resize", onDirty);
      document.removeEventListener("pointerout", onPointerOut);
      root.removeEventListener("click", onClick);
    },
  };
}

// ============================================================================
// 2. JellyRadio Controller (ported from React Bits JellyRadio spring physics)
// ============================================================================
export function createJellyRadio(container, options = {}) {
  if (!container) return { setValue() {}, rebuild() {}, destroy() {} };

  const cfg = {
    swell: options.swell ?? 0.13,
    barge: options.barge ?? 4.5,
    shrink: options.shrink ?? 0.04,
    jelly: options.jelly ?? 1.0,
    bounce: options.bounce ?? 0.25,
    stagger: options.stagger ?? 22,
    stiffness: options.stiffness ?? 580,
    onChange: options.onChange || (() => {}),
  };

  let items = [];
  let chips = [];
  let widths = [];
  let springs = [];
  let selectedIndex = 0;
  let raf = 0;
  let last = 0;
  const reduced = prefersReducedMotion();

  const makeSpringState = (val = 0) => ({
    val,
    vel: 0,
    target: val,
    k: cfg.stiffness,
    m: 0.9,
    bounce: cfg.bounce,
    delay: 0,
  });

  const stepSpring = (sp, dt) => {
    if (sp.delay > 0) {
      sp.delay = Math.max(0, sp.delay - dt);
      return true;
    }
    const c = 2 * Math.sqrt(sp.k * sp.m) * (1 - sp.bounce);
    const subSteps = Math.max(1, Math.ceil(dt / (1 / 240)));
    const h = dt / subSteps;
    for (let s = 0; s < subSteps; s++) {
      const acc = (sp.k * (sp.target - sp.val) - c * sp.vel) / sp.m;
      sp.vel += acc * h;
      sp.val += sp.vel * h;
    }
    if (Math.abs(sp.target - sp.val) < 0.0008 && Math.abs(sp.vel) < 0.003) {
      sp.val = sp.target;
      sp.vel = 0;
      return false;
    }
    return true;
  };

  const applyTransform = (i) => {
    const el = chips[i];
    const sp = springs[i];
    if (!el || !sp) return;
    el.style.transform = `translate3d(${sp.x.val.toFixed(2)}px, 0, 0) scale(${sp.sx.val.toFixed(4)}, ${sp.sy.val.toFixed(4)})`;
  };

  const frame = (now) => {
    raf = 0;
    const dt = Math.min(0.04, Math.max(0.001, (now - last) / 1000));
    last = now;
    let active = false;
    for (let i = 0; i < springs.length; i++) {
      const sp = springs[i];
      const bx = stepSpring(sp.x, dt);
      const bsx = stepSpring(sp.sx, dt);
      const bsy = stepSpring(sp.sy, dt);
      applyTransform(i);
      if (bx || bsx || bsy) active = true;
    }
    if (active) raf = requestAnimationFrame(frame);
  };

  const wake = () => {
    if (raf) return;
    last = performance.now();
    raf = requestAnimationFrame(frame);
  };

  const measure = () => {
    widths = chips.map((el) => el.offsetWidth || 0);
    const maxW = Math.max(0, ...widths);
    const chipH = chips[0]?.offsetHeight || 34;
    container.style.setProperty("--jr-pad-x", `${Math.ceil((maxW * cfg.swell * 1.15) / 2 + cfg.barge) + 2}px`);
    container.style.setProperty("--jr-pad-y", `${Math.ceil((chipH * cfg.swell) / 2) + 2}px`);
  };

  const applyTargets = (sel, instant = false) => {
    const push = ((widths[sel] || 0) * cfg.swell) / 2 + cfg.barge;
    for (let i = 0; i < chips.length; i++) {
      const sp = springs[i];
      const on = i === sel;
      const far = Math.abs(i - sel);
      const dir = Math.sign(i - sel);
      const tx = dir * push;
      const ts = on ? 1 + cfg.swell : 1 - cfg.shrink;

      chips[i].dataset.on = on ? "true" : "false";
      chips[i].setAttribute("aria-checked", on ? "true" : "false");
      chips[i].tabIndex = on ? 0 : -1;

      if (instant || reduced) {
        sp.x.val = sp.x.target = tx;
        sp.x.vel = 0;
        sp.x.delay = 0;
        sp.sx.val = sp.sx.target = ts;
        sp.sx.vel = 0;
        sp.sx.delay = 0;
        sp.sy.val = sp.sy.target = ts;
        sp.sy.vel = 0;
        sp.sy.delay = 0;
        applyTransform(i);
        continue;
      }

      const k = cfg.stiffness * (1 - 0.12 * Math.min(far, 3));
      const delay = (far * cfg.stagger) / 1000;
      const j = cfg.jelly;

      sp.x.target = tx;
      sp.x.k = k;
      sp.x.m = 0.9;
      sp.x.bounce = cfg.bounce;
      sp.x.delay = delay;

      sp.sx.target = ts;
      sp.sx.k = k * (1 + 0.24 * j);
      sp.sx.m = 0.9 - 0.1 * j;
      sp.sx.bounce = Math.min(0.75, cfg.bounce + 0.28 * j);
      sp.sx.delay = delay;

      sp.sy.target = ts;
      sp.sy.k = k * (1 - 0.14 * j);
      sp.sy.m = 0.9 + 0.05 * j;
      sp.sy.bounce = cfg.bounce;
      sp.sy.delay = delay + 0.045 * j;
    }

    if (!instant && !reduced) wake();
  };

  const commit = (idx, instant = false, emit = true) => {
    if (idx < 0 || idx >= items.length) return;
    if (idx === selectedIndex) return;
    selectedIndex = idx;
    applyTargets(idx, instant);
    if (emit) cfg.onChange(items[idx].value, idx);
  };

  const onKeyDown = (e, idx) => {
    let next = null;
    if (e.key === "ArrowRight" || e.key === "ArrowDown") next = (idx + 1) % items.length;
    else if (e.key === "ArrowLeft" || e.key === "ArrowUp") next = (idx - 1 + items.length) % items.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = items.length - 1;
    if (next === null) return;
    e.preventDefault();
    commit(next, false, true);
    chips[next]?.focus();
  };

  const render = (nextItems, activeValue) => {
    items = nextItems;
    container.classList.add("jelly-radio");
    container.setAttribute("role", "radiogroup");
    container.innerHTML = items
      .map(
        (it, i) => `
        <button
          type="button"
          role="radio"
          class="jelly-radio__chip"
          data-value="${escapeHtml(it.value)}"
          data-idx="${i}"
          data-on="false"
        >
          <span class="jelly-radio__skin">
            <span class="jelly-radio__label">${escapeHtml(it.label)}</span>
          </span>
        </button>`
      )
      .join("");

    chips = Array.from(container.querySelectorAll(".jelly-radio__chip"));
    springs = chips.map(() => ({
      x: makeSpringState(0),
      sx: makeSpringState(1),
      sy: makeSpringState(1),
    }));

    chips.forEach((btn, i) => {
      btn.addEventListener("click", (e) => commit(i, e.detail === 0, true));
      btn.addEventListener("keydown", (e) => onKeyDown(e, i));
    });

    const found = items.findIndex((it) => it.value === activeValue);
    selectedIndex = found >= 0 ? found : 0;
    measure();
    applyTargets(selectedIndex, true);
  };

  const setValue = (val, instant = false) => {
    const idx = items.findIndex((it) => it.value === val);
    if (idx < 0) {
      // Unselect all (e.g. custom date range chosen)
      selectedIndex = -1;
      chips.forEach((c, i) => {
        c.dataset.on = "false";
        c.setAttribute("aria-checked", "false");
        const sp = springs[i];
        sp.x.target = 0;
        sp.sx.target = 1;
        sp.sy.target = 1;
        if (instant || reduced) {
          sp.x.val = 0;
          sp.sx.val = 1;
          sp.sy.val = 1;
          applyTransform(i);
        }
      });
      if (!instant && !reduced) wake();
      return;
    }
    if (idx === selectedIndex) return;
    selectedIndex = idx;
    applyTargets(idx, instant);
  };

  const ro = new ResizeObserver(() => {
    if (chips.length === 0) return;
    measure();
    if (selectedIndex >= 0) applyTargets(selectedIndex, true);
  });
  ro.observe(container);

  return {
    render,
    setValue,
    destroy() {
      cancelAnimationFrame(raf);
      ro.disconnect();
    },
  };
}

// ============================================================================
// 3. Linear Line Chart (Shadcn/Recharts style + MagicBento Scrub + Overlap Fix)
// ============================================================================
function computeNonOverlappingTickIndices(n, plotW, minGapPx = 70) {
  if (n <= 0) return [];
  if (n === 1) return [0];
  const maxByWidth = Math.max(2, Math.floor(plotW / minGapPx) + 1);
  if (n <= maxByWidth) {
    return Array.from({ length: n }, (_, i) => i);
  }

  let targetCount = Math.min(maxByWidth, 8);
  const stepPx = plotW / (n - 1);
  while (targetCount > 2 && Math.floor((n - 1) / (targetCount - 1)) * stepPx < minGapPx) {
    targetCount -= 1;
  }

  const raw = [];
  for (let k = 0; k < targetCount; k++) {
    const idx = Math.round((k * (n - 1)) / (targetCount - 1));
    if (raw.length === 0 || raw[raw.length - 1] !== idx) {
      raw.push(idx);
    }
  }

  // Guarantee minimum pixel spacing between every pair, especially before the final tick
  const xAt = (idx) => idx * stepPx;
  const result = [raw[0]];
  for (let k = 1; k < raw.length - 1; k++) {
    const idx = raw[k];
    const distPrev = xAt(idx) - xAt(result[result.length - 1]);
    const distLast = xAt(n - 1) - xAt(idx);
    if (distPrev >= minGapPx && distLast >= minGapPx) {
      result.push(idx);
    }
  }
  result.push(n - 1);
  return result;
}

export function renderTrendLineChart(wrap, trend, formatYuan) {
  const points = trend?.points || [];
  if (points.length === 0) {
    wrap.innerHTML = `<div class="empty-cell">当前时间段暂无趋势数据</div>`;
    return;
  }

  const W = 680;
  const H = 248;
  const padL = 56;
  const padR = 18;
  const padT = 18;
  const padB = 34;
  const plotW = W - padL - padR;
  const plotH = H - padT - padB;

  const maxRaw = Math.max(
    100,
    ...points.map((p) => Math.max(p.expense_cents || 0, p.income_cents || 0))
  );
  // Nice rounded upper bound
  const niceMax = Math.ceil(maxRaw / 100 / 4) * 4 * 100 || 400;

  const xOf = (i) =>
    points.length === 1 ? padL + plotW / 2 : padL + (i / (points.length - 1)) * plotW;
  const yOf = (cents) => padT + plotH - ((cents || 0) / niceMax) * plotH;

  // Horizontal-only CartesianGrid (matching 折线图.md)
  const ticks = 4;
  let gridSvg = "";
  for (let i = 0; i <= ticks; i++) {
    const y = padT + (plotH * i) / ticks;
    const val = Math.round(((ticks - i) / ticks) * niceMax);
    gridSvg += `<line x1="${padL}" y1="${y.toFixed(1)}" x2="${W - padR}" y2="${y.toFixed(1)}" class="lc-grid-line" />`;
    gridSvg += `<text x="${padL - 10}" y="${(y + 4).toFixed(1)}" text-anchor="end" class="lc-axis-text">¥${(val / 100).toFixed(0)}</text>`;
  }

  // Linear paths (matching 折线图.md type="linear")
  const expCoords = points.map((p, i) => [xOf(i), yOf(p.expense_cents || 0)]);
  const incCoords = points.map((p, i) => [xOf(i), yOf(p.income_cents || 0)]);

  const toLineD = (coords) =>
    coords.map(([x, y], i) => `${i === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`).join(" ");

  const expLineD = toLineD(expCoords);
  const incLineD = toLineD(incCoords);
  const baseY = (padT + plotH).toFixed(1);
  const expAreaD =
    points.length === 1
      ? ""
      : `${expLineD} L${expCoords[expCoords.length - 1][0].toFixed(1)},${baseY} L${expCoords[0][0].toFixed(1)},${baseY} Z`;

  const hasIncome = points.some((p) => (p.income_cents || 0) > 0);
  const incAreaD =
    !hasIncome || points.length === 1
      ? ""
      : `${incLineD} L${incCoords[incCoords.length - 1][0].toFixed(1)},${baseY} L${incCoords[0][0].toFixed(1)},${baseY} Z`;

  // Non-overlapping X-axis date ticks (fixes last-2-days overlap bug permanently)
  const tickIndices = computeNonOverlappingTickIndices(points.length, plotW, 74);
  let xLabelsSvg = "";
  tickIndices.forEach((idx, pos) => {
    const p = points[idx];
    const x = xOf(idx);
    const shortLabel = p.period.length >= 10 ? p.period.slice(5) : p.period;
    let anchor = "middle";
    if (points.length > 1 && pos === 0) anchor = "start";
    else if (points.length > 1 && pos === tickIndices.length - 1) anchor = "end";
    xLabelsSvg += `<text x="${x.toFixed(1)}" y="${H - 10}" text-anchor="${anchor}" class="lc-axis-text">${escapeHtml(shortLabel)}</text>`;
  });

  // Single-point fallback dot
  const singlePointSvg =
    points.length === 1
      ? `<circle cx="${expCoords[0][0].toFixed(1)}" cy="${expCoords[0][1].toFixed(1)}" r="4.5" fill="var(--expense)" />` +
        (hasIncome
          ? `<circle cx="${incCoords[0][0].toFixed(1)}" cy="${incCoords[0][1].toFixed(1)}" r="4.5" fill="var(--income)" />`
          : "")
      : "";

  // Footer insight (peak expense period + avg)
  const totalExp = points.reduce((acc, p) => acc + (p.expense_cents || 0), 0);
  const avgExp = Math.round(totalExp / points.length);
  const peak = points.reduce((best, p) => ((p.expense_cents || 0) > (best.expense_cents || 0) ? p : best), points[0]);
  const peakLabel = peak.period.length >= 10 ? peak.period.slice(5) : peak.period;
  const unitLabel = trend.granularity === "month" ? "月均支出" : "日均支出";

  const animClass = prefersReducedMotion() ? "" : "lc-animate";

  wrap.innerHTML = `
    <div class="lc-stage ${animClass}">
      <svg class="lc-svg" viewBox="0 0 ${W} ${H}" width="100%" role="img" aria-label="收支趋势折线图">
        <defs>
          <linearGradient id="lc-exp-grad" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="#DC2626" stop-opacity="0.16" />
            <stop offset="100%" stop-color="#DC2626" stop-opacity="0.0" />
          </linearGradient>
          <linearGradient id="lc-inc-grad" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="#16A34A" stop-opacity="0.14" />
            <stop offset="100%" stop-color="#16A34A" stop-opacity="0.0" />
          </linearGradient>
        </defs>
        ${gridSvg}
        ${expAreaD ? `<path class="lc-area" d="${expAreaD}" fill="url(#lc-exp-grad)" />` : ""}
        ${incAreaD ? `<path class="lc-area" d="${incAreaD}" fill="url(#lc-inc-grad)" />` : ""}
        ${
          points.length > 1
            ? `<path class="lc-line lc-line--expense" d="${expLineD}" pathLength="1" />`
            : ""
        }
        ${
          hasIncome && points.length > 1
            ? `<path class="lc-line lc-line--income" d="${incLineD}" pathLength="1" />`
            : ""
        }
        ${singlePointSvg}
        <g class="lc-scrub-group" style="opacity:0">
          <line class="lc-scrub-line" x1="0" y1="${padT}" x2="0" y2="${padT + plotH}" />
          <circle class="lc-scrub-dot lc-scrub-dot--exp" cx="0" cy="0" r="4.5" />
          <circle class="lc-scrub-dot lc-scrub-dot--inc" cx="0" cy="0" r="4" />
        </g>
        ${xLabelsSvg}
      </svg>
      <div class="lc-tooltip hidden" role="status" aria-live="polite"></div>
    </div>
    <div class="lc-footer">
      <div class="lc-legend">
        <span><span class="legend-dot" style="background:var(--expense)"></span>支出折线</span>
        <span><span class="legend-dot" style="background:var(--income)"></span>收入折线</span>
      </div>
      <div class="lc-insight muted small">
        ${unitLabel} <strong>${formatYuan(avgExp)}</strong>
        ${peak.expense_cents > 0 ? ` · 峰值 ${escapeHtml(peakLabel)} (<strong>${formatYuan(peak.expense_cents)}</strong>)` : ""}
      </div>
    </div>
  `;

  // Interactive scrub & tooltip
  const stage = wrap.querySelector(".lc-stage");
  const svg = wrap.querySelector(".lc-svg");
  const scrubGroup = wrap.querySelector(".lc-scrub-group");
  const scrubLine = wrap.querySelector(".lc-scrub-line");
  const dotExp = wrap.querySelector(".lc-scrub-dot--exp");
  const dotInc = wrap.querySelector(".lc-scrub-dot--inc");
  const tooltip = wrap.querySelector(".lc-tooltip");

  const updateScrub = (clientX) => {
    const rect = svg.getBoundingClientRect();
    if (rect.width <= 0) return;
    const svgX = ((clientX - rect.left) / rect.width) * W;
    const clampedX = clamp(svgX, padL, W - padR);
    const ratio = points.length === 1 ? 0 : (clampedX - padL) / plotW;
    const idx = clamp(Math.round(ratio * (points.length - 1)), 0, points.length - 1);
    const p = points[idx];
    const px = expCoords[idx][0];
    const ey = expCoords[idx][1];
    const iy = incCoords[idx][1];

    scrubGroup.style.opacity = "1";
    scrubLine.setAttribute("x1", px.toFixed(1));
    scrubLine.setAttribute("x2", px.toFixed(1));
    dotExp.setAttribute("cx", px.toFixed(1));
    dotExp.setAttribute("cy", ey.toFixed(1));
    if (hasIncome) {
      dotInc.style.display = "";
      dotInc.setAttribute("cx", px.toFixed(1));
      dotInc.setAttribute("cy", iy.toFixed(1));
    } else {
      dotInc.style.display = "none";
    }

    const net = (p.income_cents || 0) - (p.expense_cents || 0);
    tooltip.innerHTML = `
      <div class="lc-tt-date">${escapeHtml(p.period)}</div>
      <div class="lc-tt-row"><span><i style="background:var(--expense)"></i>支出</span><strong>${formatYuan(p.expense_cents)}</strong></div>
      <div class="lc-tt-row"><span><i style="background:var(--income)"></i>收入</span><strong>${formatYuan(p.income_cents)}</strong></div>
      <div class="lc-tt-row lc-tt-net"><span>净额</span><strong>${formatYuan(net, true)}</strong></div>
    `;
    tooltip.classList.remove("hidden");

    const pxNorm = (px / W) * rect.width;
    const ttW = tooltip.offsetWidth || 152;
    const left = pxNorm + 14 + ttW > rect.width ? Math.max(6, pxNorm - ttW - 14) : pxNorm + 14;
    const top = clamp((Math.min(ey, iy) / H) * rect.height - 16, 6, Math.max(6, rect.height - 96));
    tooltip.style.transform = `translate3d(${left.toFixed(1)}px, ${top.toFixed(1)}px, 0)`;
  };

  const hideScrub = () => {
    scrubGroup.style.opacity = "0";
    tooltip.classList.add("hidden");
  };

  stage.addEventListener("pointermove", (e) => updateScrub(e.clientX));
  stage.addEventListener("pointerdown", (e) => updateScrub(e.clientX));
  stage.addEventListener("pointerleave", hideScrub);
}

// ============================================================================
// 4. Rounded-Corner Pad-Angle Donut Chart (inspired by ECharts pie-padAngle)
// ============================================================================
const DONUT_PALETTE = [
  "#2563EB",
  "#0D9488",
  "#F59E0B",
  "#EC4899",
  "#6366F1",
  "#10B981",
  "#EF4444",
  "#8B5CF6",
  "#14B8A6",
  "#F97316",
];

function polar(cx, cy, r, angleRad) {
  return [cx + r * Math.cos(angleRad), cy + r * Math.sin(angleRad)];
}

function buildRoundedDonutPath(cx, cy, rInner, rOuter, startAngle, endAngle, cornerRadius) {
  const span = endAngle - startAngle;
  if (span <= 0.002) return "";

  // Full 360° ring
  if (span >= Math.PI * 2 - 0.002) {
    return [
      `M ${cx} ${cy - rOuter}`,
      `A ${rOuter} ${rOuter} 0 1 1 ${cx} ${cy + rOuter}`,
      `A ${rOuter} ${rOuter} 0 1 1 ${cx} ${cy - rOuter}`,
      `M ${cx} ${cy - rInner}`,
      `A ${rInner} ${rInner} 0 1 0 ${cx} ${cy + rInner}`,
      `A ${rInner} ${rInner} 0 1 0 ${cx} ${cy - rInner}`,
      "Z",
    ].join(" ");
  }

  const thickness = rOuter - rInner;
  const maxCrBase = Math.min(cornerRadius, thickness * 0.46);
  const sinLimit = Math.sin(Math.min(Math.PI / 2 - 0.01, span * 0.42));

  const crOut = Math.max(0, Math.min(maxCrBase, (rOuter * sinLimit) / (1 + sinLimit)));
  const crIn = Math.max(0, Math.min(maxCrBase, (rInner * sinLimit) / Math.max(0.05, 1 - sinLimit)));

  const aOut = crOut > 0.2 ? Math.asin(clamp(crOut / (rOuter - crOut), 0, 0.98)) : 0;
  const aIn = crIn > 0.2 ? Math.asin(clamp(crIn / (rInner + crIn), 0, 0.98)) : 0;

  const rRadOut = crOut > 0.2 ? Math.sqrt(Math.max(0, (rOuter - crOut) ** 2 - crOut ** 2)) : rOuter;
  const rRadIn = crIn > 0.2 ? Math.sqrt(Math.max(0, (rInner + crIn) ** 2 - crIn ** 2)) : rInner;

  const [p0x, p0y] = polar(cx, cy, rRadOut, startAngle);
  const [p1x, p1y] = polar(cx, cy, rOuter, startAngle + aOut);
  const [p2x, p2y] = polar(cx, cy, rOuter, endAngle - aOut);
  const [p3x, p3y] = polar(cx, cy, rRadOut, endAngle);
  const [p4x, p4y] = polar(cx, cy, rRadIn, endAngle);
  const [p5x, p5y] = polar(cx, cy, rInner, endAngle - aIn);
  const [p6x, p6y] = polar(cx, cy, rInner, startAngle + aIn);
  const [p7x, p7y] = polar(cx, cy, rRadIn, startAngle);

  const outerArcSpan = Math.max(0, endAngle - aOut - (startAngle + aOut));
  const innerArcSpan = Math.max(0, endAngle - aIn - (startAngle + aIn));
  const largeOuter = outerArcSpan > Math.PI ? 1 : 0;
  const largeInner = innerArcSpan > Math.PI ? 1 : 0;

  const fmt = (n) => n.toFixed(2);
  const cmds = [`M ${fmt(p0x)} ${fmt(p0y)}`];
  if (crOut > 0.2) cmds.push(`A ${fmt(crOut)} ${fmt(crOut)} 0 0 1 ${fmt(p1x)} ${fmt(p1y)}`);
  cmds.push(`A ${fmt(rOuter)} ${fmt(rOuter)} 0 ${largeOuter} 1 ${fmt(p2x)} ${fmt(p2y)}`);
  if (crOut > 0.2) cmds.push(`A ${fmt(crOut)} ${fmt(crOut)} 0 0 1 ${fmt(p3x)} ${fmt(p3y)}`);
  cmds.push(`L ${fmt(p4x)} ${fmt(p4y)}`);
  if (crIn > 0.2) cmds.push(`A ${fmt(crIn)} ${fmt(crIn)} 0 0 1 ${fmt(p5x)} ${fmt(p5y)}`);
  cmds.push(`A ${fmt(rInner)} ${fmt(rInner)} 0 ${largeInner} 0 ${fmt(p6x)} ${fmt(p6y)}`);
  if (crIn > 0.2) cmds.push(`A ${fmt(crIn)} ${fmt(crIn)} 0 0 1 ${fmt(p7x)} ${fmt(p7y)}`);
  cmds.push("Z");
  return cmds.join(" ");
}

export function renderCategoryDonutChart(wrap, categories, catColorMap, formatYuan) {
  const sorted = (categories || [])
    .filter((c) => (c.expense_cents || 0) > 0)
    .slice()
    .sort((a, b) => b.expense_cents - a.expense_cents);

  if (sorted.length === 0) {
    wrap.innerHTML = `<div class="empty-cell">当前时间段暂无分类支出</div>`;
    return;
  }

  const totalCents = sorted.reduce((acc, c) => acc + (c.expense_cents || 0), 0);
  const totalCount = sorted.reduce((acc, c) => acc + (c.count || 0), 0);

  const size = 216;
  const cx = size / 2;
  const cy = size / 2;
  const rOuter = 94;
  const rInner = 56;
  const padDeg = sorted.length === 1 ? 0 : Math.min(4.8, 36 / sorted.length);
  const padRad = (padDeg * Math.PI) / 180;
  const totalPad = padRad * sorted.length;
  const availAngle = Math.max(0.2, Math.PI * 2 - totalPad);

  // Ensure even tiny slices are visible (at least 0.035 rad)
  const rawAngles = sorted.map((c) => (c.expense_cents / totalCents) * availAngle);
  const minSlice = sorted.length > 1 ? 0.045 : availAngle;
  const adjusted = rawAngles.map((a) => Math.max(minSlice, a));
  const sumAdj = adjusted.reduce((acc, a) => acc + a, 0);
  const scale = availAngle / sumAdj;

  let cursor = -Math.PI / 2;
  const slices = sorted.map((c, idx) => {
    const sweep = adjusted[idx] * scale;
    const start = cursor + padRad / 2;
    const end = start + sweep;
    const mid = (start + end) / 2;
    cursor += sweep + padRad;
    const color = catColorMap.get(c.category_id) || DONUT_PALETTE[idx % DONUT_PALETTE.length];
    const pct = totalCents > 0 ? (c.expense_cents / totalCents) * 100 : 0;
    const d = buildRoundedDonutPath(cx, cy, rInner, rOuter, start, end, 9);
    return {
      idx,
      name: c.category_name || "未标注",
      cents: c.expense_cents || 0,
      count: c.count || 0,
      pct,
      color,
      d,
      dx: Math.cos(mid) * 5.5,
      dy: Math.sin(mid) * 5.5,
    };
  });

  const animClass = prefersReducedMotion() ? "" : "donut-animate";

  wrap.innerHTML = `
    <div class="donut-layout ${animClass}">
      <div class="donut-stage">
        <svg class="donut-svg" viewBox="0 0 ${size} ${size}" role="img" aria-label="支出分类占比饼状图">
          ${slices
            .map(
              (s) => `
            <path
              class="donut-slice"
              data-idx="${s.idx}"
              d="${s.d}"
              fill="${escapeHtml(s.color)}"
              fill-rule="evenodd"
              style="--dx:${s.dx.toFixed(2)}px;--dy:${s.dy.toFixed(2)}px;--i:${s.idx};--slice-color:${escapeHtml(s.color)}"
            />`
            )
            .join("")}
        </svg>
        <div class="donut-center">
          <div class="donut-center-label">总支出</div>
          <div class="donut-center-value">${formatYuan(totalCents)}</div>
          <div class="donut-center-sub">共 ${totalCount} 笔</div>
        </div>
      </div>

      <div class="donut-legend">
        ${slices
          .map(
            (s) => `
          <button type="button" class="donut-legend-item" data-idx="${s.idx}">
            <span class="donut-legend-left">
              <span class="donut-swatch" style="background:${escapeHtml(s.color)}"></span>
              <span class="donut-name">${escapeHtml(s.name)}</span>
              <span class="muted small">${s.count}笔</span>
            </span>
            <span class="donut-legend-right">
              <strong>${formatYuan(s.cents)}</strong>
              <span class="donut-pct">${s.pct.toFixed(1)}%</span>
            </span>
          </button>`
          )
          .join("")}
      </div>
    </div>
  `;

  const layout = wrap.querySelector(".donut-layout");
  const sliceEls = Array.from(wrap.querySelectorAll(".donut-slice"));
  const legendEls = Array.from(wrap.querySelectorAll(".donut-legend-item"));
  const centerLabel = wrap.querySelector(".donut-center-label");
  const centerValue = wrap.querySelector(".donut-center-value");
  const centerSub = wrap.querySelector(".donut-center-sub");
  let lockedIdx = -1;

  const setActive = (idx) => {
    if (idx < 0 || idx >= slices.length) {
      layout.classList.remove("has-active");
      sliceEls.forEach((el) => el.classList.remove("active"));
      legendEls.forEach((el) => el.classList.remove("active"));
      centerLabel.textContent = "总支出";
      centerValue.textContent = formatYuan(totalCents);
      centerValue.style.color = "";
      centerSub.textContent = `共 ${totalCount} 笔`;
      return;
    }

    const s = slices[idx];
    layout.classList.add("has-active");
    sliceEls.forEach((el, i) => el.classList.toggle("active", i === idx));
    legendEls.forEach((el, i) => el.classList.toggle("active", i === idx));
    centerLabel.textContent = s.name;
    centerValue.textContent = `${s.pct.toFixed(1)}%`;
    centerValue.style.color = s.color;
    centerSub.textContent = `${formatYuan(s.cents)} · ${s.count}笔`;
  };

  sliceEls.forEach((el) => {
    const idx = Number(el.dataset.idx);
    el.addEventListener("pointerenter", () => {
      if (lockedIdx === -1) setActive(idx);
    });
    el.addEventListener("pointerleave", () => {
      if (lockedIdx === -1) setActive(-1);
    });
    el.addEventListener("click", (e) => {
      e.stopPropagation();
      lockedIdx = lockedIdx === idx ? -1 : idx;
      setActive(lockedIdx);
    });
  });

  legendEls.forEach((el) => {
    const idx = Number(el.dataset.idx);
    el.addEventListener("pointerenter", () => {
      if (lockedIdx === -1) setActive(idx);
    });
    el.addEventListener("pointerleave", () => {
      if (lockedIdx === -1) setActive(-1);
    });
    el.addEventListener("click", (e) => {
      e.stopPropagation();
      lockedIdx = lockedIdx === idx ? -1 : idx;
      setActive(lockedIdx);
    });
  });

  wrap.addEventListener("click", () => {
    if (lockedIdx !== -1) {
      lockedIdx = -1;
      setActive(-1);
    }
  });
}
