'use strict';
const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];
const bridge = sim; // native launcher: same API, real data

// Generic OBD-II PIDs that a 2006 EDC16 (BLB) can answer. Boost = MAP(010B) − baro(0133).
const PIDS = {
  coolant: { label: 'Coolant', code: '0105', unit: '°C', min: 0, max: 130, dp: 0, color: 'var(--accent)', warn: v => v >= 105, crit: v => v >= 112 },
  battery: { label: 'Battery', code: 'ATRV', unit: 'V', min: 11, max: 15, dp: 1, color: '#34d399', warn: v => v < 12.2 || v > 14.8, crit: v => v < 11.8 },
  boost:   { label: 'Boost', code: '0B−33', unit: 'bar', min: 0, max: 1.6, dp: 2, color: '#38bdf8', warn: v => v > 1.35, crit: v => v > 1.5 },
  iat:     { label: 'Intake air', code: '010F', unit: '°C', min: -20, max: 80, dp: 0, color: '#22d3ee', warn: v => v > 55 },
  rpm:     { label: 'Engine speed', code: '010C', unit: 'rpm', min: 0, max: 5000, dp: 0, color: '#f59e0b', warn: v => v > 4300 },
  load:    { label: 'Engine load', code: '0104', unit: '%', min: 0, max: 100, dp: 0, color: '#a78bfa' },
  maf:     { label: 'MAF', code: '0110', unit: 'g/s', min: 0, max: 200, dp: 1, color: '#818cf8' },
  speed:   { label: 'Speed', code: '010D', unit: 'km/h', min: 0, max: 240, dp: 0, color: '#e5e7eb' },
  pedal:   { label: 'Accelerator', code: '0149', unit: '%', min: 0, max: 100, dp: 0, color: '#c084fc' },
  runtime: { label: 'Run time', code: '011F', unit: '', min: 0, max: 3600, dp: 0, color: '#9ca3af',
             fmt: v => `${Math.floor(v / 60)}:${String(Math.floor(v % 60)).padStart(2, '0')}` },
};
const DTC_TEXT = {
  P0101: 'MAF sensor – out of range', P0102: 'MAF sensor – low signal', P0105: 'MAP sensor – circuit',
  P0234: 'Turbo overboost', P0299: 'Turbo underboost', P0335: 'Crankshaft sensor – circuit',
  P0380: 'Glow plugs – circuit A', P0401: 'EGR – insufficient flow', P0403: 'EGR valve – circuit',
  P0670: 'Glow plugs – module/circuit',
};
const ACCENTS = [['#ef4444', 'Audi red'], ['#38bdf8', 'Ice blue'], ['#f59e0b', 'Amber'], ['#10b981', 'Emerald']];

const DEFAULTS = {
  home: ['coolant', 'battery', 'boost', 'iat'], obd: ['coolant', 'battery', 'boost', 'iat', 'rpm', 'load'],
  accent: '#ef4444', light: false, day: 100, night: 30, nightStart: '18:00', nightEnd: '07:00', auto: true, fav: [],
};
const prefs = { ...DEFAULTS, ...JSON.parse(localStorage.getItem('autoos') || '{}') };
const save = () => localStorage.setItem('autoos', JSON.stringify(prefs));

const state = { view: 'home', last: {}, supported: null, dtc: [], cp: {}, mode: 'day', sheet: null, wifi: null, bt: null };

// ---------- scaling: true size in a browser, fill the screen on the head unit ----------
function fit() {
  const s = Math.min(1, (innerWidth - 24) / 800, (innerHeight - 24) / 480);
  $('#frame').style.transform = s < 1 ? `scale(${s})` : '';
}
addEventListener('resize', fit); fit();

// ---------- views ----------
function show(view) {
  state.view = view;
  $$('.view').forEach(v => v.classList.toggle('active', v.id === `view-${view}`));
  $$('.dock-btn[data-view]').forEach(b => b.classList.toggle('active', b.dataset.view === view));
  subscribe();
  if (view === 'apps') renderApps();
  if (view === 'conn') bridge.wifiScan();
  updateMapRect();
}
function subscribe() { bridge.obdSubscribe([...new Set(state.view === 'obd' ? prefs.obd : prefs.home)]); }

let toastT;
function toast(msg) {
  $('#toast-msg').textContent = msg;
  $('#toast').classList.add('show');
  clearTimeout(toastT); toastT = setTimeout(() => $('#toast').classList.remove('show'), 2200);
}
bridge.on('toast', toast);

// ---------- OBD tiles ----------
const fmt = (p, n) => (p.fmt ? p.fmt(n) : n.toFixed(p.dp));
function tileHTML(id, slot) {
  const p = PIDS[id];
  return `<button class="card tile pressable" data-slot="${slot}" data-pid="${id}" style="--c:${p.color}">
    <div class="tile-head"><span class="tile-label">${p.label}</span><span class="tile-code">${p.code}</span></div>
    <div class="tile-value"><span class="v">--</span><span class="u">${p.unit}</span></div>
    <div class="bar"><i></i></div></button>`;
}
function renderTiles() {
  $('#home-tiles').innerHTML = prefs.home.map((id, i) => tileHTML(id, `home:${i}`)).join('');
  $('#obd-tiles').innerHTML = prefs.obd.map((id, i) => tileHTML(id, `obd:${i}`)).join('');
  for (const id of Object.keys(PIDS)) {
    if (state.supported && !state.supported.includes(id)) $$(`.tile[data-pid="${id}"]`).forEach(t => t.classList.add('na'));
    if (id in state.last) paint(id, state.last[id], false);
  }
}
function tween(el, to, p, animate) {
  const from = Number(el.dataset.n);
  el.dataset.n = to;
  cancelAnimationFrame(el._raf);
  if (!animate || !Number.isFinite(from)) { el.textContent = fmt(p, to); return; }
  const t0 = performance.now();
  const step = now => {
    const k = Math.min(1, (now - t0) / 450), e = 1 - (1 - k) ** 3;
    el.textContent = fmt(p, from + (to - from) * e);
    if (k < 1) el._raf = requestAnimationFrame(step);
  };
  el._raf = requestAnimationFrame(step);
}
function paint(id, v, animate = true) {
  const p = PIDS[id];
  const pct = Math.max(0, Math.min(100, ((v - p.min) / (p.max - p.min)) * 100));
  const level = p.crit?.(v) ? 'crit' : p.warn?.(v) ? 'warn' : '';
  for (const t of $$(`.tile[data-pid="${id}"]`)) {
    tween($('.v', t), v, p, animate);
    $('.bar i', t).style.width = `${pct}%`;
    t.classList.toggle('warn', level === 'warn');
    t.classList.toggle('crit', level === 'crit');
  }
}
bridge.on('obd', vals => { for (const [id, v] of Object.entries(vals)) { if (v == null) continue; state.last[id] = v; paint(id, v); } });
bridge.on('supported', ids => { state.supported = ids; renderTiles(); });
bridge.on('obdStatus', s => {
  const ok = s.state === 'connected';
  $('#elm-dot').className = `dot ${ok ? '' : s.state === 'connecting' ? 'busy' : 'off'}`;
  $('#elm-text').textContent = ok ? `ELM327 · ${s.protocol}` : s.state === 'connecting' ? 'ELM327 · connecting…' : 'ELM327 · no connection';
  updateDtcUi(ok);
});

function openPicker(slot) {
  const [where, i] = slot.split(':');
  const cur = prefs[where][i];
  const opts = Object.entries(PIDS).map(([id, p]) => {
    const ok = !state.supported || state.supported.includes(id);
    return `<button class="opt pressable ${id === cur ? 'sel' : ''}" data-pick="${id}" ${ok ? '' : 'disabled'}>
      <b>${p.label}</b><span>${ok ? `${p.code}${p.unit ? ' · ' + p.unit : ''}` : 'not supported'}</span></button>`;
  }).join('');
  openSheet(where === 'home' ? 'Value for Home' : 'Value for OBD tile', `<div class="opts">${opts}</div>`, { slot });
}
function pick(id) {
  const [where, i] = state.sheet.slot.split(':');
  prefs[where][i] = id; save();
  closeSheet(); renderTiles(); subscribe();
  toast(`Showing: ${PIDS[id].label}`);
}

// ---------- DTC ----------
function updateDtcUi(connected = true) {
  const n = state.dtc.length;
  const home = $('#home-dtc'), pill = $('#obd-dtc');
  home.classList.toggle('has', n > 0);
  home.innerHTML = n
    ? `<span class="dot warn"></span><span class="grow">${n === 1 ? '1 fault' : `${n} faults`} · ${state.dtc[0]}</span><span class="small">View ›</span>`
    : `<span class="dot"></span><span class="grow">No faults</span><span class="small muted">OBD ›</span>`;
  pill.className = `pill-btn pressable ${n ? 'has' : 'ok'}`;
  pill.textContent = n ? `▲ ${n} ${n === 1 ? 'fault' : 'faults'}` : '● No faults';
  $('#dock-obd-dot').className = `dot dock-badge ${!connected ? 'off' : n ? 'warn' : ''}`;
  $('#dock-dot').className = `dot ${n ? 'warn' : ''}`;
  if (state.sheet?.kind === 'dtc') renderDtcList();
}
function renderDtcList() {
  $('#dtc-list').innerHTML = state.dtc.length
    ? state.dtc.map(c => `<div class="dtc-item"><b>${c}</b><span style="font-weight:700">${DTC_TEXT[c] || 'Unknown · check with VCDS'}</span></div>`).join('')
    : '<div class="dtc-item" style="background:rgba(52,211,153,.1);border-color:rgba(52,211,153,.35)"><b style="color:var(--ok)">✓</b><span style="font-weight:700">No stored faults</span></div>';
  $('#dtc-clear').disabled = !state.dtc.length;
}
function openDtc() {
  openSheet('Engine faults', `<div id="dtc-list"><div class="muted">Reading…</div></div>
    <div class="row" style="align-items:center;margin-top:6px">
      <button id="dtc-clear" class="btn btn-danger pressable" data-action="dtc-clear">Clear faults</button>
      <span class="muted small" style="font-weight:600">Clearing also resets the readiness monitors.</span>
    </div>`, { kind: 'dtc' });
  renderDtcList();
  bridge.readDtc();
}
let clearArmed = 0;
function clearDtc() {
  const b = $('#dtc-clear');
  if (Date.now() - clearArmed > 3000) { clearArmed = Date.now(); b.textContent = 'Press again to confirm'; return; }
  clearArmed = 0; b.textContent = 'Clearing…'; bridge.clearDtc();
}
bridge.on('dtc', codes => { state.dtc = codes; updateDtcUi(); const b = $('#dtc-clear'); if (b) b.textContent = 'Clear faults'; });

// ---------- sheet ----------
let sheetReturnFocus = null;
function openSheet(title, html, ctx) {
  state.sheet = ctx;
  sheetReturnFocus = document.activeElement;
  $('#sheet-title').textContent = title;
  $('#sheet-body').innerHTML = html;
  $('#sheet').classList.add('show'); $('#backdrop').classList.add('show');
  updateMapRect();
  ($('.opt.sel', $('#sheet')) || $('#sheet-body .pressable:not(:disabled)') || $('#sheet .pressable'))?.focus({ preventScroll: true });
}
function closeSheet() {
  state.sheet = null;
  $('#sheet').classList.remove('show'); $('#backdrop').classList.remove('show');
  updateMapRect();
  sheetReturnFocus?.focus?.({ preventScroll: true });
}

// ---------- CarPlay ----------
function openCarPlay() {
  $('#launch-sub').textContent = `DiPlay · iPhone (${state.cp.mode || 'Wi-Fi'})`;
  $('#launch').classList.add('show');
  updateMapRect();
  bridge.openCarPlay();
  setTimeout(() => { $('#launch').classList.remove('show'); updateMapRect(); }, 1300);
}
bridge.on('carplay', cp => {
  state.cp = cp;
  const dot = cp.busy ? 'busy' : cp.connected ? '' : 'off';
  $('#cp-dot').className = `dot ${dot}`;
  $('#dock-cp-dot').className = `dot dock-badge ${dot}`;
  $('#cp-status').textContent = cp.busy ? 'Connecting…' : cp.connected ? (cp.mode === 'USB' ? 'Connected by cable' : 'Connected wirelessly') : 'Waiting for iPhone';
  $('#cp-mode').textContent = cp.mode || 'Wi-Fi';
  $('#map-slot').classList.toggle('live', !!cp.mapActive);
  updateMapRect();
});
// Tell native where DiPlay's SurfaceView goes; it sits above the UI, so hide it under overlays.
function updateMapRect() {
  const visible = state.view === 'home' && state.cp.mapActive && !state.sheet && !$('#launch').classList.contains('show');
  if (!visible) return bridge.setMapRect(0, 0, 0, 0);
  const r = $('#map-slot').getBoundingClientRect();
  bridge.setMapRect(r.left, r.top, r.width, r.height);
}

// ---------- apps ----------
function renderApps() {
  const apps = bridge.apps().sort((a, b) => prefs.fav.includes(b.pkg) - prefs.fav.includes(a.pkg));
  $('#apps').innerHTML = apps.map(a => `<button class="card app pressable" data-pkg="${a.pkg}">
    <div class="app-ic" style="background:linear-gradient(135deg, ${a.color}, color-mix(in srgb, ${a.color} 55%, #000))">${a.label[0]}</div>
    <div>${prefs.fav.includes(a.pkg) ? '★ ' : ''}${a.label}</div></button>`).join('');
}
function toggleFav(pkg) {
  prefs.fav = prefs.fav.includes(pkg) ? prefs.fav.filter(p => p !== pkg) : [...prefs.fav, pkg];
  save(); renderApps(); $(`.app[data-pkg="${pkg}"]`)?.focus({ preventScroll: true });
}

// ---------- connections ----------
const bars = l => `<svg viewBox="0 0 24 24" fill="currentColor">${[0, 1, 2, 3].map(i =>
  `<rect x="${3 + i * 5}" y="${17 - i * 4}" width="3.5" height="${4 + i * 4}" rx="1" opacity="${i < l ? 1 : .25}"/>`).join('')}</svg>`;
const BT_IC = {
  obd: '<svg fill="none" stroke="currentColor" stroke-width="2.2" viewBox="0 0 24 24"><path stroke-linecap="round" d="M12 14l4-4M5.6 18.4A9 9 0 1118.4 18.4"/></svg>',
  phone: '<svg fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><rect x="7" y="2.5" width="10" height="19" rx="2.5"/></svg>',
  audio: '<svg fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><rect x="6" y="2.5" width="12" height="19" rx="3"/><circle cx="12" cy="14" r="3"/></svg>',
};
bridge.on('wifi', w => {
  state.wifi = w;
  $('#wifi-list').innerHTML = w.networks.map(n => `<button class="item pressable ${n.ssid === w.current ? 'on' : ''}" data-ssid="${n.ssid}">
    ${bars(n.level)}<div class="grow"><div class="item-t">${n.ssid}</div>
    <div class="item-s">${n.ssid === w.current ? 'Connected' : n.hotspot ? 'Phone hotspot' : n.secure ? 'Secured' : 'Open'}</div></div>
    ${n.secure ? '<span class="muted">🔒</span>' : ''}</button>`).join('');
});
bridge.on('bt', b => {
  state.bt = b;
  const st = { connected: 'Connected', paired: 'Paired', pairing: 'Pairing…' };
  const row = (d, sec) => `<button class="item pressable ${d.state === 'connected' ? 'on' : ''}" data-bt="${d.addr}" data-sec="${sec}">
    ${BT_IC[d.type] || BT_IC.audio}<div class="grow"><div class="item-t">${d.name}</div>
    <div class="item-s">${st[d.state] || 'Tap to pair'}</div></div>${d.state === 'pairing' ? '<span class="spin"></span>' : ''}</button>`;
  $('#bt-list').innerHTML = `<div class="list-sec">Paired</div>${b.paired.map(d => row(d, 'paired')).join('')}
    <div class="list-sec">Available ${b.scanning ? '· searching…' : ''}</div>
    ${b.found.length ? b.found.map(d => row(d, 'found')).join('') : `<div class="item-s" style="padding:4px">${b.scanning ? '' : 'Press “Search”'}</div>`}`;
});
bridge.on('net', n => {
  $('#net-text').textContent = n.state === 'on' ? `Connected · ${n.via}` : 'No connection · turn on Personal Hotspot on the iPhone';
  $('#net-btn').textContent = n.state === 'on' ? 'Connected' : 'Connect to iPhone';
});

// ---------- brightness (night by clock) ----------
const mins = s => { const [h, m] = s.split(':').map(Number); return h * 60 + m; };
function isNight() {
  const d = new Date(), now = d.getHours() * 60 + d.getMinutes(), a = mins(prefs.nightStart), b = mins(prefs.nightEnd);
  return a < b ? now >= a && now < b : now >= a || now < b;
}
function applyBrightness() {
  if (prefs.auto) state.mode = isNight() ? 'night' : 'day';
  const pct = state.mode === 'night' ? prefs.night : prefs.day;
  const dim = ((100 - pct) / 100) * 0.78; // never fully black: stays readable
  $('#dim').style.opacity = dim.toFixed(3);
  bridge.setDim(dim);
  $('#dock-mode').textContent = state.mode === 'night' ? 'NIGHT' : 'DAY';
  $('#bright-pill').textContent = `${state.mode === 'night' ? 'Night' : 'Day'} · ${pct}%`;
}
function applyAccent() {
  const h = prefs.accent, rgb = [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16)).join(',');
  const s = document.documentElement.style;
  s.setProperty('--accent', h); s.setProperty('--accent-glow', `rgba(${rgb},.38)`); s.setProperty('--accent-soft', `rgba(${rgb},.15)`);
  $$('.swatch').forEach(b => b.classList.toggle('sel', b.dataset.accent === h));
}
function initSettings() {
  $('#swatches').innerHTML = ACCENTS.map(([h, n]) => `<button class="swatch pressable" data-accent="${h}" style="background:${h}" aria-label="${n}"></button>`).join('');
  const bind = (sel, key, label) => {
    const el = $(sel); el.value = prefs[key];
    const upd = () => { prefs[key] = Number(el.value); if (label) $(label).textContent = `${el.value}%`; save(); applyBrightness(); };
    el.addEventListener('input', upd); upd();
  };
  bind('#day-slider', 'day', '#day-val');
  bind('#night-slider', 'night', '#night-val');
  for (const [sel, key] of [['#night-start', 'nightStart'], ['#night-end', 'nightEnd']]) {
    $(sel).value = prefs[key];
    $(sel).addEventListener('change', e => { prefs[key] = e.target.value; save(); applyBrightness(); });
  }
  $('#auto-toggle').classList.toggle('on', prefs.auto);
  $('#theme-toggle').classList.toggle('on', prefs.light);
  document.documentElement.classList.toggle('light', prefs.light);
  $('#theme-label').textContent = prefs.light ? 'On' : 'Off';
  applyAccent();
}

// ---------- clock ----------
function tick() {
  const d = new Date();
  $('#clock').textContent = `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
  applyBrightness();
}
setInterval(tick, 15000);

// ---------- input: one click handler for touch, mouse and D-pad OK ----------
const ACTIONS = {
  carplay: openCarPlay,
  reconnect: () => bridge.reconnectCarPlay(),
  dtc: openDtc,
  'dtc-clear': clearDtc,
  'sheet-close': closeSheet,
  'wifi-scan': () => { bridge.wifiScan(); toast('Looking for Wi-Fi networks…'); },
  'bt-scan': () => bridge.btScan(),
  tether: () => bridge.phoneInternet(),
  auto: () => { prefs.auto = !prefs.auto; save(); $('#auto-toggle').classList.toggle('on', prefs.auto); applyBrightness(); toast(prefs.auto ? 'Brightness by the clock' : 'Manual brightness'); },
  theme: () => { prefs.light = !prefs.light; save(); initSettings(); },
};
document.addEventListener('click', e => {
  const el = e.target.closest('button, .backdrop');
  if (!el || el.disabled) return;
  if (el._longFired) { el._longFired = false; return; }
  const d = el.dataset;
  if (d.view) show(d.view);
  else if (d.action) ACTIONS[d.action]();
  else if (d.slot) openPicker(d.slot);
  else if (d.pick) pick(d.pick);
  else if (d.pkg) bridge.launch(d.pkg);
  else if (d.ssid) bridge.wifiConnect(d.ssid);
  else if (d.bt && d.sec === 'found') bridge.btPair(d.bt);
  else if (d.accent) { prefs.accent = d.accent; save(); applyAccent(); toast(`Accent: ${ACCENTS.find(a => a[0] === d.accent)[1]}`); }
});
// Long press (touch/mouse) on an app toggles favourite.
let pressT;
document.addEventListener('pointerdown', e => {
  const app = e.target.closest('.app'); if (!app) return;
  pressT = setTimeout(() => { app._longFired = true; toggleFav(app.dataset.pkg); }, 600);
});
['pointerup', 'pointercancel', 'pointerleave'].forEach(t => document.addEventListener(t, () => clearTimeout(pressT)));

// D-pad / RNS-E knob / remote: arrows move focus to the nearest control in that direction.
const DIRS = { ArrowUp: [0, -1], ArrowDown: [0, 1], ArrowLeft: [-1, 0], ArrowRight: [1, 0] };
function focusables() {
  const scope = state.sheet ? $('#sheet') : document;
  return $$('button:not(:disabled), input', scope).filter(el =>
    !el.closest('.view:not(.active)') && (state.sheet || !el.closest('#sheet')) && el.getClientRects().length);
}
function nearest(from, [dx, dy]) {
  const c = from.getBoundingClientRect(), cx = c.left + c.width / 2, cy = c.top + c.height / 2;
  let best = null, bestScore = Infinity;
  const inDock = el => !!el.closest('.dock');
  for (const el of focusables()) {
    if (el === from) continue;
    if (dy && inDock(el) !== inDock(from)) continue; // up/down never jumps between dock and content
    const r = el.getBoundingClientRect(), x = r.left + r.width / 2 - cx, y = r.top + r.height / 2 - cy;
    const along = x * dx + y * dy;
    if (along <= 4) continue;
    const score = along + Math.abs(x * dy + y * dx) * 2.5;
    if (score < bestScore) { bestScore = score; best = el; }
  }
  return best;
}
addEventListener('pointerdown', () => document.documentElement.classList.remove('kbd'), true);
document.addEventListener('keydown', e => {
  document.documentElement.classList.add('kbd');
  if (e.key === 'Escape' || e.key === 'Backspace' || e.key === 'BrowserBack') {
    if (state.sheet) closeSheet(); else show('home');
    e.preventDefault(); return;
  }
  const dir = DIRS[e.key]; if (!dir) return;
  const cur = document.activeElement;
  if (cur?.type === 'range' && dir[0]) return; // left/right adjusts the slider
  const all = focusables();
  const next = all.includes(cur) ? nearest(cur, dir) : (state.sheet ? all[0] : $('.dock-btn.active'));
  if (next) { next.focus({ preventScroll: false }); e.preventDefault(); }
});

// ---------- boot ----------
initSettings();
renderTiles();
updateDtcUi(false);
tick();
show('home');
