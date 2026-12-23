// Studio Dashcam — Voge Pocket
// Tutta l'elaborazione avviene nel browser: i video non lasciano mai il dispositivo.
import {
  Input, BlobSource, MP4, QTFF, MPEG_TS, MATROSKA, WEBM,
  CanvasSink, AudioBufferSink,
  Output, Mp4OutputFormat, BufferTarget, CanvasSource, AudioBufferSource,
  QUALITY_HIGH, QUALITY_MEDIUM,
  getFirstEncodableVideoCodec, getFirstEncodableAudioCodec,
} from 'mediabunny';

const FORMATS = [MP4, QTFF, MPEG_TS, MATROSKA, WEBM];
// Dentro l'app Android Voge DVR Studio la pagina è servita da https://dvr-studio.invalid
const NATIVE = !!window.VogeNative || window.__VOGE_NATIVE_TEST__ === true;
const FROM_DVR = NATIVE && new URLSearchParams(location.search).has('filmato');
const IS_ANDROID = /Android/i.test(navigator.userAgent);
const NATIVE_MAX = 419430400; // oltre 400 MB il telefono rischia di esaurire la memoria
const $ = (id) => document.getElementById(id);
const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const FPS_STEP = 1 / 30;

// ---------- preferenze ----------
const PREF_KEY = 'vogePocketStudioPrefs';
function loadPrefs() { try { return JSON.parse(localStorage.getItem(PREF_KEY)) || {}; } catch { return {}; } }
function savePrefs() {
  try {
    localStorage.setItem(PREF_KEY, JSON.stringify({ layout: S.layout, offset: S.offset, mirror: S.mirror, stamp: S.stamp, exp: S.exp }));
  } catch { /* storage non disponibile */ }
}
const prefs = loadPrefs();

// ---------- stato ----------
const S = {
  files: new Map(),      // key -> info
  segments: [], trips: [], filter: 'all',
  swaps: new Set(),      // id segmento con anteriore/posteriore scambiati a mano
  trip: null, segIdx: 0,
  layout: prefs.layout || 'pip', swap: false,
  offset: Number(prefs.offset) || 0, mirror: !!prefs.mirror, stamp: !!prefs.stamp,
  speed: 1, muted: true, inT: null, outT: null,
  boxes: [], drawMode: false, blurOpen: false,
  zoom: { front: { s: 1, l: 0, t: 0 }, rear: { s: 1, l: 0, t: 0 } },
  scrubbing: false, wantPlay: false, loadingSeg: false,
  exp: Object.assign({ view: null, quality: '720', speed: 1, audio: true, stamp: true, boxes: true }, prefs.exp || {}),
  exporting: false, cancelExport: false,
};

// ---------- utilità di formato ----------
const pad = (n) => String(n).padStart(2, '0');
function fmtDur(s) {
  s = Math.max(0, Math.round(s || 0));
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = s % 60;
  return h ? `${h}:${pad(m)}:${pad(x)}` : `${m}:${pad(x)}`;
}
function fmtDurPrecise(s) {
  s = Math.max(0, s || 0);
  const m = Math.floor(s / 60), x = s - m * 60;
  return `${m}:${x.toFixed(1).padStart(4, '0')}`;
}
const fmtClock = (ms) => { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`; };
const fmtHM = (ms) => { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}`; };
const fmtDate = (ms) => { const d = new Date(ms); return `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}`; };
const fmtFileStamp = (ms) => { const d = new Date(ms); return `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}_${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}`; };
const dayFmt = new Intl.DateTimeFormat('it-IT', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' });
const fmtMB = (b) => (b / 1048576).toFixed(b > 104857600 ? 0 : 1).replace('.', ',') + ' MB';
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

let toastTimer = 0;
function toast(msg, ms = 2600) {
  const t = $('toast'); t.textContent = msg; t.hidden = false;
  clearTimeout(toastTimer); toastTimer = setTimeout(() => { t.hidden = true; }, ms);
}

// ---------- riconoscimento dal nome del file ----------
const FRONT_WORDS = new Set(['f', 'front', 'frt', 'fr', 'a', 'anteriore', 'ant', 'ch1', 'cam1', 'c1', 'fronte']);
const REAR_WORDS = new Set(['r', 'rear', 'back', 'bk', 'b', 'posteriore', 'post', 'retro', 'ch2', 'cam2', 'c2', 'rr']);
const EVENT_RE = /^(event|events|evento|eventi|emr|emergency|emerg|emergenza|lock|locked|protect|protected|urgent|sos|evt|impact|crash|ro)$/i;
const PARK_RE = /^(park|parking|parcheggio|pk)$/i;

function validDT(Y, M, D, h, mi, s) {
  return Y >= 2000 && Y <= 2099 && M >= 1 && M <= 12 && D >= 1 && D <= 31 && h < 24 && mi < 60 && s < 60;
}

function parseName(file) {
  const path = file.webkitRelativePath || file.name;
  const base = file.name.replace(/\.[^.]+$/, '');
  const dirs = path.split('/').slice(0, -1).map((d) => d.toLowerCase());
  let start = null, rest = base;
  let m = base.match(/(20\d{2})[-_.]?(\d{2})[-_.]?(\d{2})[-_. T]?(\d{2})[-_.:]?(\d{2})[-_.:]?(\d{2})/);
  if (m) {
    const [Y, M, D, h, mi, s] = m.slice(1).map(Number);
    if (validDT(Y, M, D, h, mi, s)) { start = new Date(Y, M - 1, D, h, mi, s).getTime(); rest = base.slice(0, m.index) + ' ' + base.slice(m.index + m[0].length); }
  }
  if (start == null) {
    m = base.match(/(^|\D)(\d{2})(\d{2})(\d{2})[-_](\d{2})(\d{2})(\d{2})(?=\D|$)/);
    if (m) {
      const [y, M, D, h, mi, s] = m.slice(2).map(Number);
      if (validDT(2000 + y, M, D, h, mi, s)) {
        start = new Date(2000 + y, M - 1, D, h, mi, s).getTime();
        const at = m.index + m[1].length, len = m[0].length - m[1].length;
        rest = base.slice(0, at) + ' ' + base.slice(at + len);
      }
    }
  }
  const tokens = rest.toLowerCase().split(/[^a-z0-9]+/).filter(Boolean);
  let cam = '?', event = false, parking = false;
  const camFrom = (tok) => {
    if (FRONT_WORDS.has(tok)) return 'front';
    if (REAR_WORDS.has(tok)) return 'rear';
    const suf = tok.match(/^\d+([a-z])$/) || tok.match(/^[a-z]*\d+([a-z])$/);
    if (suf) { if (suf[1] === 'f' || suf[1] === 'a') return 'front'; if (suf[1] === 'r' || suf[1] === 'b') return 'rear'; }
    return null;
  };
  for (let i = tokens.length - 1; i >= 0 && cam === '?'; i--) { const c = camFrom(tokens[i]); if (c) cam = c; }
  for (const d of dirs.slice().reverse()) {
    const parts = d.split(/[^a-z0-9]+/).filter(Boolean);
    for (const p of parts) {
      if (cam === '?') { if (FRONT_WORDS.has(p) && p.length > 1) cam = 'front'; else if (REAR_WORDS.has(p) && p.length > 1) cam = 'rear'; }
      if (EVENT_RE.test(p)) event = true;
      if (PARK_RE.test(p)) parking = true;
    }
  }
  for (const t of tokens) { if (EVENT_RE.test(t) && t !== 'ro') event = true; if (PARK_RE.test(t)) parking = true; }
  if (/^(emr|evt|lok|sos)/i.test(base)) event = true;
  // "radice" del nome senza la lettera della telecamera: ...F.MP4 e ...R.MP4 diventano uguali
  let stem = '';
  if (cam !== '?') {
    stem = base.toLowerCase()
      .replace(/([-_ .]?)(front|rear|back|anteriore|posteriore)$/, '')
      .replace(/(\d)[fraba]$/, '$1')
      .replace(/[-_ .][frab]$/, '');
  }
  return { file, name: file.name, path, start, approx: start == null, cam, event, parking, stem };
}

// ---------- importazione ----------
let idSeq = 0;
function isVideoFile(f) { return /\.(mp4|mov|m4v|ts|mkv|webm)$/i.test(f.name) || (f.type || '').startsWith('video/'); }

async function addFiles(list) {
  const arr = [...list].filter(isVideoFile);
  if (!arr.length) { toast('Nessun video trovato tra i file scelti'); return; }
  $('empty').hidden = true; $('studio').hidden = false;
  const fresh = [];
  for (const f of arr) {
    const key = `${f.webkitRelativePath || f.name}|${f.size}|${f.lastModified}`;
    if (S.files.has(key)) continue;
    const info = parseName(f); info.key = key; info.id = ++idSeq; S.files.set(key, info); fresh.push(info);
  }
  if (!fresh.length) { toast('Questi video sono già nello studio'); return; }
  for (let i = 0; i < fresh.length; i++) { setLoading(`Analizzo i video… ${i + 1}/${fresh.length}`); await readMeta(fresh[i]); }
  setLoading('');
  const bad = fresh.filter((f) => f.bad);
  if (bad.length) toast(`${bad.length} file non leggibili sono stati esclusi`);
  rebuild();
  queueThumbs();
}

function setLoading(txt) { const l = $('loading'); l.hidden = !txt; l.querySelector('span').textContent = txt; }

async function readMeta(info) {
  const input = new Input({ source: new BlobSource(info.file), formats: FORMATS });
  try {
    const vt = await input.getPrimaryVideoTrack();
    if (!vt) { info.bad = 'Nessuna traccia video'; return; }
    info.codec = await vt.getCodec();
    info.w = await vt.getDisplayWidth(); info.h = await vt.getDisplayHeight();
    info.codecStr = (await vt.getCodecParameterString().catch(() => null)) || '';
    info.first = await vt.getFirstTimestamp().catch(() => 0) || 0;
    let d = null;
    try { d = await input.getDurationFromMetadata(); } catch { d = null; }
    if (!d || !isFinite(d)) d = await input.computeDuration();
    info.dur = Math.max(0.1, d - (d > info.first ? info.first : 0)); // alcuni formati (es. .TS) non partono da zero
    const at = await input.getPrimaryAudioTrack();
    info.hasAudio = !!at;
    if (at) { info.aRate = await at.getSampleRate(); info.aCh = await at.getNumberOfChannels(); info.aDecode = await at.canDecode().catch(() => false); }
    info.canDecode = await vt.canDecode().catch(() => false);
    info.canPlay = guessPlayable(info);
  } catch (e) {
    console.warn('Metadati non leggibili', info.name, e); info.bad = 'File non leggibile';
  } finally {
    input.dispose();
    if (!info.bad && info.start == null) { info.start = info.file.lastModified - (info.dur || 0) * 1000; info.approx = true; }
  }
}

function guessPlayable(info) {
  if (/\.(ts|mkv)$/i.test(info.name)) return false;
  try {
    const mime = `video/mp4; codecs="${info.codecStr || 'avc1.42E01E'}"`;
    if (window.MediaSource && MediaSource.isTypeSupported) return MediaSource.isTypeSupported(mime);
    return document.createElement('video').canPlayType(mime) !== '';
  } catch { return true; }
}

const codecLabel = (c) => ({ avc: 'H.264', hevc: 'H.265/HEVC', vp9: 'VP9', av1: 'AV1', vp8: 'VP8' }[c] || (c || '?').toUpperCase());

// ---------- abbinamento anteriore/posteriore e viaggi ----------
function rebuild() {
  const items = [...S.files.values()].filter((f) => !f.bad && f.dur > 0).sort((a, b) => a.start - b.start || a.name.localeCompare(b.name) || a.id - b.id);
  const used = new Set(); const segs = [];
  const makeSeg = (front, rear) => {
    const id = 's' + Math.min(...[front, rear].filter(Boolean).map((x) => x.id));
    if (S.swaps.has(id)) [front, rear] = [rear, front];
    const both = [front, rear].filter(Boolean);
    const ref = both.find((x) => !x.approx) || both[0];
    segs.push({ id, start: both.some((x) => !x.approx) ? Math.min(...both.filter((x) => !x.approx).map((x) => x.start)) : ref.start, front, rear, event: both.some((x) => x.event), parking: both.some((x) => x.parking), approx: both.every((x) => x.approx), dur: Math.max(front?.dur || 0, rear?.dur || 0) });
  };
  // 1) stesso nome a parte la lettera della telecamera (es. ...F.MP4 / ...R.MP4)
  const byStem = new Map();
  for (const it of items) if (it.stem) { const k = it.stem + '|' + it.event; if (!byStem.has(k)) byStem.set(k, []); byStem.get(k).push(it); }
  for (const list of byStem.values()) {
    const f = list.filter((x) => x.cam === 'front'), r = list.filter((x) => x.cam === 'rear');
    if (f.length === 1 && r.length === 1) { used.add(f[0]); used.add(r[0]); makeSeg(f[0], r[0]); }
  }
  // 2) per orario
  for (const it of items) {
    if (used.has(it)) continue; used.add(it);
    let best = null, bd = Infinity;
    for (const o of items) {
      if (used.has(o) || o.event !== it.event) continue;
      const d = Math.abs(o.start - it.start); if (d > 2500) continue;
      if (it.cam !== '?' && o.cam !== '?' && it.cam === o.cam) continue;
      if (d < bd) { bd = d; best = o; }
    }
    if (best) used.add(best);
    let front = null, rear = null;
    if (best) {
      const a = it, b = best;
      if (a.cam === 'front' || b.cam === 'rear') { front = a; rear = b; }
      else if (a.cam === 'rear' || b.cam === 'front') { front = b; rear = a; }
      else if (a.w * a.h >= b.w * b.h) { front = a; rear = b; } else { front = b; rear = a; }
    } else if (it.cam === 'rear') rear = it; else front = it;
    makeSeg(front, rear);
  }
  segs.sort((a, b) => a.start - b.start);
  S.segments = segs;
  // viaggi: clip consecutive (pausa max 90 s), stesso giorno; gli eventi restano separati
  const trips = []; let cur = null;
  for (const s of segs) {
    const day = new Date(s.start).toDateString();
    if (s.event) { trips.push({ segs: [s], day, event: true }); continue; } // gli eventi non interrompono il viaggio
    if (cur && cur.day === day && s.start - cur.lastEnd <= 90000) { cur.segs.push(s); cur.lastEnd = Math.max(cur.lastEnd, s.start + s.dur * 1000); }
    else { cur = { segs: [s], day, lastEnd: s.start + s.dur * 1000, event: false }; trips.push(cur); }
  }
  for (const t of trips) {
    let acc = 0; for (const s of t.segs) { s.t0 = acc; acc += s.dur; }
    t.dur = acc; t.start = t.segs[0].start; t.end = t.segs[t.segs.length - 1].start + t.segs[t.segs.length - 1].dur * 1000;
    t.id = 't' + t.segs[0].id; t.hasRear = t.segs.some((s) => s.rear); t.hasFront = t.segs.some((s) => s.front);
    t.parking = t.segs.some((s) => s.parking); t.approx = t.segs.some((s) => s.approx);
    t.noplay = t.segs.some((s) => (s.front && s.front.canPlay === false) || (!s.front && s.rear && s.rear.canPlay === false));
  }
  trips.sort((a, b) => b.start - a.start);
  // se il viaggio aperto esiste ancora lo manteniamo
  if (S.trip) {
    const same = trips.find((t) => t.id === S.trip.id);
    if (same && same.segs.length === S.trip.segs.length) { S.trip = same; } else if (!same) closePlayer();
  }
  S.trips = trips;
  renderLibrary();
}

// ---------- libreria ----------
const thumbCache = new Map();
function renderLibrary() {
  const lib = $('library');
  const list = S.trips.filter((t) => S.filter === 'all' || t.event);
  if (!list.length) {
    lib.innerHTML = `<div class="empty-lib">${S.filter === 'event' ? 'Nessun evento trovato. Gli eventi sono le clip salvate dalla dashcam dopo un urto o una frenata brusca (di solito nella cartella “Event”).' : 'Nessun video valido. Prova ad aggiungere altri file.'}</div>`;
    return;
  }
  let html = '', lastDay = '';
  for (const t of list) {
    const dk = new Date(t.start).toDateString();
    if (dk !== lastDay) { lastDay = dk; html += `<div class="day">${esc(dayFmt.format(new Date(t.start)))}</div>`; }
    const n = t.segs.length;
    const cams = t.hasFront && t.hasRear ? 'Anteriore + posteriore' : t.hasRear ? 'Solo posteriore' : 'Solo anteriore';
    const thumbKey = (t.segs[0].front || t.segs[0].rear).key;
    const th = thumbCache.get(thumbKey);
    html += `<div class="trip${S.trip && S.trip.id === t.id ? ' active' : ''}" data-trip="${t.id}">
      <button class="trip-main" data-act="open"><div class="thumb" data-thumb="${esc(thumbKey)}" style="${th ? `background-image:url(${th})` : ''}">${th ? '' : (t.event ? '⚠️' : '🎬')}<span class="dur">${fmtDur(t.dur)}</span></div>
      <div class="tinfo"><b>${t.approx ? '≈ ' : ''}${fmtHM(t.start)} – ${fmtHM(t.end)}</b><small>${n} clip · ${cams}</small><div class="badges">${t.event ? '<span class="badge ev">Evento</span>' : ''}${t.parking ? '<span class="badge pk">Parcheggio</span>' : ''}${t.noplay ? '<span class="badge wr">Anteprima limitata</span>' : ''}${t.approx ? '<span class="badge wr">Ora stimata</span>' : ''}</div></div><span class="go">▶</span></button>
      <button class="trip-more" data-act="more">Dettagli clip ▾</button></div>`;
  }
  lib.innerHTML = html;
}

function renderClips(tripEl, t) {
  let box = tripEl.querySelector('.clips');
  if (box) { box.remove(); tripEl.querySelector('.trip-more').textContent = 'Dettagli clip ▾'; return; }
  box = document.createElement('div'); box.className = 'clips';
  box.innerHTML = t.segs.map((s, i) => {
    const names = [s.front && `ANT: ${s.front.name}`, s.rear && `POST: ${s.rear.name}`].filter(Boolean).join(' · ');
    const tech = (s.front || s.rear);
    return `<div class="clip"><span class="ct">${fmtClock(s.start)}</span><span class="cn" title="${esc(names)}">${esc(names)}<br>${fmtDur(s.dur)} · ${tech.w}×${tech.h} · ${codecLabel(tech.codec)}</span>${s.front && s.rear ? `<button data-act="swap" data-seg="${s.id}" title="Scambia anteriore e posteriore">⇄</button>` : ''}<button data-act="play" data-i="${i}">▶</button></div>`;
  }).join('');
  tripEl.appendChild(box);
  tripEl.querySelector('.trip-more').textContent = 'Nascondi clip ▴';
}

$('library').addEventListener('click', (e) => {
  const btn = e.target.closest('button'); if (!btn) return;
  const tripEl = btn.closest('.trip'); const t = S.trips.find((x) => x.id === tripEl?.dataset.trip); if (!t) return;
  const act = btn.dataset.act;
  if (act === 'open') openTrip(t, 0, 0, true);
  else if (act === 'more') renderClips(tripEl, t);
  else if (act === 'play') openTrip(t, Number(btn.dataset.i), 0, true);
  else if (act === 'swap') {
    const id = btn.dataset.seg; if (S.swaps.has(id)) S.swaps.delete(id); else S.swaps.add(id);
    const wasOpen = S.trip && S.trip.id === t.id;
    rebuild();
    if (wasOpen) { const nt = S.trips.find((x) => x.id === t.id); if (nt) openTrip(nt, S.segIdx, 0, false); }
    toast('Anteriore e posteriore scambiati');
  }
});

// miniature (una alla volta, per non appesantire il telefono)
let thumbRunning = false, thumbAgain = false;
async function queueThumbs() {
  if (thumbRunning) { thumbAgain = true; return; }
  thumbRunning = true;
  try {
    do { thumbAgain = false; for (const t of S.trips.slice()) {
      const info = t.segs[0].front || t.segs[0].rear;
      if (thumbCache.has(info.key) || !info.canDecode) continue;
      try {
        const input = new Input({ source: new BlobSource(info.file), formats: FORMATS });
        const vt = await input.getPrimaryVideoTrack();
        const sink = new CanvasSink(vt, { width: 224, height: 126, fit: 'cover' });
        const wc = await sink.getCanvas(info.first + Math.min(1.5, info.dur / 2));
        if (wc) {
          const c = wc.canvas;
          let url;
          if (c.toDataURL) url = c.toDataURL('image/jpeg', 0.7);
          else { const b = await c.convertToBlob({ type: 'image/jpeg', quality: 0.7 }); url = URL.createObjectURL(b); }
          thumbCache.set(info.key, url);
          document.querySelectorAll(`[data-thumb="${CSS.escape(info.key)}"]`).forEach((el) => {
            el.style.backgroundImage = `url(${url})`; [...el.childNodes].forEach((n) => { if (n.nodeType === 3) n.remove(); });
          });
        }
        input.dispose();
      } catch (e) { console.warn('Miniatura non creata', e); }
    } } while (thumbAgain);
  } finally { thumbRunning = false; }
}

// ---------- lettore ----------
const vF = $('vFront'), vR = $('vRear');
const viewF = $('viewFront'), viewR = $('viewRear'), stage = $('stage');
const VIEWS = { front: viewF, rear: viewR }, VIDS = { front: vF, rear: vR };
const urls = new Map();
const urlFor = (info) => { if (!urls.has(info.key)) urls.set(info.key, URL.createObjectURL(info.file)); return urls.get(info.key); };
const curSeg = () => S.trip.segs[S.segIdx];
const master = () => (curSeg().front ? vF : vR);
const masterCam = () => (curSeg().front ? 'front' : 'rear');

function setView(cam, info) {
  const v = VIDS[cam], view = VIEWS[cam];
  view.classList.toggle('nofile', !info);
  view.classList.toggle('noplay', !!info && info.canPlay === false);
  if (info) view.querySelector('.m-noplay .fmt').textContent = codecLabel(info.codec);
  if (!info) { if (v.getAttribute('src')) { v.removeAttribute('src'); v.dataset.key = ''; v.load(); } return; }
  view.style.setProperty('--ar', `${info.w || 16} / ${info.h || 9}`);
  if (v.dataset.key !== info.key) { v.dataset.key = info.key; v.src = urlFor(info); }
}

function waitMeta(v) {
  return new Promise((res) => {
    if (!v.getAttribute('src') || v.readyState >= 1) return res();
    const done = () => { v.removeEventListener('loadedmetadata', done); v.removeEventListener('error', done); res(); };
    v.addEventListener('loadedmetadata', done); v.addEventListener('error', done);
    setTimeout(done, 8000);
  });
}

async function loadSeg(i, localT, autoplay) {
  S.loadingSeg = true; $('busy').hidden = false;
  S.segIdx = i; const s = curSeg();
  setView('front', s.front); setView('rear', s.rear);
  applyLayout();
  await Promise.all([waitMeta(vF), waitMeta(vR)]);
  seekLocal(localT || 0);
  S.loadingSeg = false; $('busy').hidden = true;
  updateInfo();
  if (autoplay) play();
}

async function openTrip(t, segIdx = 0, localT = 0, scroll = true) {
  const sameTrip = S.trip && S.trip.id === t.id;
  pause();
  S.trip = t;
  if (!sameTrip) { S.inT = null; S.outT = null; S.boxes = []; resetZoom(); }
  $('playerCard').hidden = false; $('studio').classList.add('has-player');
  document.querySelectorAll('.trip.active').forEach((el) => el.classList.remove('active'));
  document.querySelector(`.trip[data-trip="${t.id}"]`)?.classList.add('active');
  $('tripTitle').textContent = `${t.event ? '⚠️ Evento' : 'Viaggio'} · ${dayFmt.format(new Date(t.start))}`;
  renderMarks();
  await loadSeg(segIdx, localT, false);
  if (scroll && window.innerWidth < 900) $('playerCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
  updateTimeUI(true);
  startLoop();
}

function closePlayer() {
  pause(); S.trip = null;
  $('playerCard').hidden = true; $('studio').classList.remove('has-player');
  document.querySelectorAll('.trip.active').forEach((el) => el.classList.remove('active'));
  for (const v of [vF, vR]) { v.removeAttribute('src'); v.dataset.key = ''; v.load(); }
  stopLoop();
}

function globalT() {
  if (!S.trip) return 0;
  return curSeg().t0 + (master().currentTime || 0);
}

function seekLocal(t) {
  const s = curSeg();
  const m = master();
  t = clamp(t, 0, Math.max(0, (s.front ? s.front.dur : s.rear.dur) - 0.04));
  try { m.currentTime = t; } catch { /* non ancora pronto */ }
  if (s.front && s.rear) { try { vR.currentTime = clamp(t + S.offset, 0, Math.max(0, s.rear.dur - 0.04)); } catch { /* */ } }
  drawOverlaysSoon();
}

async function seekGlobal(g, keepPlaying) {
  if (!S.trip) return;
  const t = S.trip; g = clamp(g, 0, t.dur);
  let i = t.segs.findIndex((s) => g >= s.t0 && g < s.t0 + s.dur);
  if (i < 0) i = t.segs.length - 1;
  const playing = keepPlaying ?? !master().paused;
  if (i !== S.segIdx) { if (playing) pause(true); await loadSeg(i, g - t.segs[i].t0, playing); }
  else seekLocal(g - t.segs[i].t0);
  updateTimeUI(true);
}

function play() {
  if (!S.trip || S.loadingSeg) { S.wantPlay = true; return; }
  const s = curSeg(); const m = master();
  if (m.ended || m.currentTime >= m.duration - 0.05) {
    if (S.segIdx >= S.trip.segs.length - 1) seekLocal(0);
  }
  for (const v of [vF, vR]) v.playbackRate = S.speed;
  vF.muted = S.muted || !s.front?.hasAudio;
  vR.muted = !!s.front || S.muted || !s.rear?.hasAudio;
  m.play().catch((e) => { console.warn(e); toast('Tocca di nuovo ▶ per avviare'); });
  if (s.front && s.rear && vR.duration > 0) vR.play().catch(() => {});
  S.wantPlay = true; updatePlayBtn();
}
function pause(internal) {
  vF.pause(); vR.pause(); if (!internal) S.wantPlay = false;
  // da fermi anteriore e posteriore mostrano lo stesso istante
  if (S.trip && !S.loadingSeg) { const s = curSeg(); if (s.front && s.rear && vR.readyState >= 1) { try { vR.currentTime = clamp(vF.currentTime + S.offset, 0, Math.max(0, s.rear.dur - 0.04)); } catch { /* */ } } }
  updatePlayBtn();
}
function updatePlayBtn() { const p = S.trip && !master().paused; $('bPlay').textContent = p ? '❚❚' : '▶'; $('bPlay').setAttribute('aria-label', p ? 'Pausa' : 'Riproduci'); }

for (const v of [vF, vR]) {
  v.addEventListener('ended', async () => {
    if (!S.trip || v !== master()) return;
    if (S.segIdx < S.trip.segs.length - 1) await loadSeg(S.segIdx + 1, 0, true);
    else { pause(); updateTimeUI(true); }
  });
  v.addEventListener('play', updatePlayBtn); v.addEventListener('pause', updatePlayBtn);
  v.addEventListener('seeked', drawOverlaysSoon);
  v.addEventListener('error', () => { const cam = v === vF ? 'front' : 'rear'; if (v.getAttribute('src')) VIEWS[cam].classList.add('noplay'); });
}

// ciclo di sincronizzazione e aggiornamento interfaccia
let raf = 0;
function startLoop() { if (!raf) raf = requestAnimationFrame(loop); }
function stopLoop() { cancelAnimationFrame(raf); raf = 0; }
function loop() {
  raf = requestAnimationFrame(loop);
  if (!S.trip || S.loadingSeg) return;
  const s = curSeg();
  if (s.front && s.rear && !vF.paused && vR.readyState >= 1) {
    const target = vF.currentTime + S.offset;
    if (target >= 0 && target < vR.duration - 0.05) {
      const d = vR.currentTime - target; // >0: il posteriore è avanti
      if (Math.abs(d) > 0.3) { vR.currentTime = target; vR.playbackRate = vF.playbackRate; }
      else if (Math.abs(d) > 0.04) vR.playbackRate = vF.playbackRate * (d > 0 ? 0.92 : 1.08); // piccola correzione senza scatti
      else if (vR.playbackRate !== vF.playbackRate) vR.playbackRate = vF.playbackRate;
      if (vR.paused) vR.play().catch(() => {});
    } else if (!vR.paused) vR.pause();
  }
  updateTimeUI();
  if (!master().paused || overlayDirty) drawOverlays();
}

let lastTimeKey = '';
function updateTimeUI(force) {
  if (!S.trip) return;
  const t = S.trip, g = globalT(), s = curSeg();
  const key = `${Math.round(g * 10)}|${S.inT}|${S.outT}`;
  if (!force && key === lastTimeKey) return; lastTimeKey = key;
  if (!S.scrubbing) $('scrub').value = String(Math.round((g / (t.dur || 1)) * 10000));
  $('tlProg').style.width = `${(g / (t.dur || 1)) * 100}%`;
  $('tCur').textContent = fmtDur(g); $('tDur').textContent = fmtDur(t.dur);
  const clock = s.start + (g - s.t0) * 1000;
  $('clockLabel').textContent = `${s.approx ? '≈ ' : ''}${fmtDate(clock)} · ${fmtClock(clock)} · clip ${S.segIdx + 1}/${t.segs.length}`;
  if (S.stamp) { $('stamp').hidden = false; $('stamp').textContent = `${fmtDate(clock)} ${fmtClock(clock)} · SR450X`; } else $('stamp').hidden = true;
  const sel = $('tlSel');
  if (S.inT != null || S.outT != null) {
    const a = S.inT ?? 0, b = S.outT ?? t.dur;
    sel.style.display = 'block'; sel.style.left = `${(a / t.dur) * 100}%`; sel.style.width = `${Math.max(0.5, ((b - a) / t.dur) * 100)}%`;
    $('tSel').textContent = `✂ ${fmtDur(a)} → ${fmtDur(b)} (${fmtDur(b - a)})`;
  } else { sel.style.display = 'none'; $('tSel').textContent = ''; }
  $('bIn').classList.toggle('on', S.inT != null); $('bOut').classList.toggle('on', S.outT != null);
}

function renderMarks() {
  const t = S.trip; const box = $('tlMarks'); let h = '';
  for (const s of t.segs.slice(1)) h += `<div class="tl-tick" style="left:${(s.t0 / t.dur) * 100}%"></div>`;
  for (const b of S.boxes) h += `<div class="tl-box" style="left:${(b.t0 / t.dur) * 100}%;width:${Math.max(0.6, ((b.t1 - b.t0) / t.dur) * 100)}%"></div>`;
  box.innerHTML = h;
}

function updateInfo() {
  const s = curSeg(); const parts = [];
  if (s.front) parts.push(`ANT ${s.front.w}×${s.front.h} ${codecLabel(s.front.codec)}${s.front.hasAudio ? ' · audio' : ''}`);
  if (s.rear) parts.push(`POST ${s.rear.w}×${s.rear.h} ${codecLabel(s.rear.codec)}`);
  $('clipInfo').textContent = parts.join('  ·  ') + (s.approx ? '  ·  ora stimata dalla data del file' : '');
}

// ---------- viste ----------
function isStacked() { return stage.parentElement.clientWidth < 560; }
function applyLayout() {
  if (!S.trip) return;
  const s = curSeg(); const L = S.layout;
  stage.classList.remove('l-front', 'l-rear', 'l-pip', 'l-dual', 'stacked');
  let eff = L;
  if (L === 'rear' && !s.rear && s.front) eff = 'front';
  if (L === 'front' && !s.front && s.rear) eff = 'rear';
  stage.classList.add('l-' + eff);
  if (eff === 'dual' && isStacked()) stage.classList.add('stacked');
  const mainCam = S.swap ? 'rear' : 'front', otherCam = S.swap ? 'front' : 'rear';
  for (const cam of ['front', 'rear']) VIEWS[cam].classList.remove('pip', 'first', 'second');
  if (eff === 'pip') {
    if (!s[mainCam] && s[otherCam]) { VIEWS[otherCam].classList.add('first'); VIEWS[mainCam].classList.add('pip'); }
    else { VIEWS[mainCam].classList.add('first'); VIEWS[otherCam].classList.add('pip'); }
    // la vista principale va per prima nel DOM per l'ordine dei livelli
    const first = stage.querySelector('.view.first'); if (stage.firstElementChild !== first) stage.insertBefore(first, stage.firstElementChild);
  } else {
    VIEWS[mainCam].classList.add('first'); VIEWS[otherCam].classList.add('second');
  }
  viewR.querySelector('.zl').classList.toggle('mirror', S.mirror);
  document.querySelectorAll('#layoutSeg button').forEach((b) => b.classList.toggle('on', b.dataset.l === S.layout));
  $('bSwap').classList.toggle('on', S.swap);
  for (const cam of ['front', 'rear']) applyZoom(cam);
  overlayDirty = true;
}

// ---------- zoom ----------
function resetZoom() { for (const cam of ['front', 'rear']) { S.zoom[cam] = { s: 1, l: 0, t: 0 }; applyZoom(cam); } }
function applyZoom(cam) {
  const z = S.zoom[cam]; const view = VIEWS[cam];
  z.s = clamp(z.s, 1, 8); const maxO = 1 - 1 / z.s; z.l = clamp(z.l, 0, maxO); z.t = clamp(z.t, 0, maxO);
  view.querySelector('.zl').style.transform = z.s > 1.001 ? `scale(${z.s}) translate(${-z.l * 100}%, ${-z.t * 100}%)` : '';
  const zb = view.querySelector('.zbadge'); zb.hidden = z.s <= 1.001; zb.textContent = `${z.s.toFixed(1).replace('.', ',')}×`;
  stage.classList.toggle('zoomed', S.zoom.front.s > 1.001 || S.zoom.rear.s > 1.001);
  overlayDirty = true;
}
function zoomAt(cam, factor, px = 0.5, py = 0.5) { // px,py: punto sullo schermo nella vista (0..1)
  const z = S.zoom[cam]; const cx = z.l + px / z.s, cy = z.t + py / z.s;
  z.s = clamp(z.s * factor, 1, 8); z.l = cx - px / z.s; z.t = cy - py / z.s; applyZoom(cam);
}
function mainViewCam() {
  if (stage.classList.contains('l-rear')) return 'rear';
  if (stage.classList.contains('l-front')) return 'front';
  return stage.querySelector('.view.first')?.dataset.cam || 'front';
}
function viewPoint(view, e) { const r = view.getBoundingClientRect(); return { x: clamp((e.clientX - r.left) / r.width, 0, 1), y: clamp((e.clientY - r.top) / r.height, 0, 1), r }; }
function contentPoint(cam, p) { const z = S.zoom[cam]; return { x: z.l + p.x / z.s, y: z.t + p.y / z.s }; }

// gesti: pizzico, trascinamento, doppio tocco, disegno riquadri
const pointers = new Map(); let gesture = null; let lastTap = { t: 0, x: 0, y: 0 };
for (const cam of ['front', 'rear']) {
  const view = VIEWS[cam];
  view.addEventListener('pointerdown', (e) => {
    if (!S.trip || view.classList.contains('nofile')) return;
    if (S.layout === 'pip' && view.classList.contains('pip') && !S.drawMode) { // tocco sul riquadro piccolo = scambia
      e.preventDefault(); S.swap = !S.swap; applyLayout(); return;
    }
    view.setPointerCapture?.(e.pointerId);
    pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    const p = viewPoint(view, e);
    if (S.drawMode) {
      const c = contentPoint(cam, p);
      gesture = { type: 'draw', cam, x0: c.x, y0: c.y, el: document.createElement('div') };
      gesture.el.className = 'drawrect'; view.querySelector('.zl').appendChild(gesture.el);
      updateDrawRect(c); return;
    }
    if (pointers.size === 2) {
      const [a, b] = [...pointers.values()];
      const mid = viewPoint(view, { clientX: (a.x + b.x) / 2, clientY: (a.y + b.y) / 2 });
      gesture = { type: 'pinch', cam, d0: Math.hypot(a.x - b.x, a.y - b.y) || 1, s0: S.zoom[cam].s, c: contentPoint(cam, mid) };
    } else if (pointers.size === 1) {
      const now = performance.now();
      if (now - lastTap.t < 320 && Math.hypot(e.clientX - lastTap.x, e.clientY - lastTap.y) < 30) {
        if (S.zoom[cam].s > 1.001) { S.zoom[cam] = { s: 1, l: 0, t: 0 }; applyZoom(cam); } else zoomAt(cam, 2.5, p.x, p.y);
        lastTap.t = 0; gesture = null; return;
      }
      lastTap = { t: now, x: e.clientX, y: e.clientY };
      gesture = S.zoom[cam].s > 1.001 ? { type: 'pan', cam, x: e.clientX, y: e.clientY, l0: S.zoom[cam].l, t0: S.zoom[cam].t, r: p.r } : null;
    }
  });
  view.addEventListener('pointermove', (e) => {
    if (!pointers.has(e.pointerId)) return;
    pointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (!gesture || gesture.cam !== cam) return;
    if (gesture.type === 'draw') { updateDrawRect(contentPoint(cam, viewPoint(view, e))); return; }
    if (gesture.type === 'pinch' && pointers.size >= 2) {
      const [a, b] = [...pointers.values()];
      const d = Math.hypot(a.x - b.x, a.y - b.y);
      const mid = viewPoint(view, { clientX: (a.x + b.x) / 2, clientY: (a.y + b.y) / 2 });
      const z = S.zoom[cam]; z.s = clamp(gesture.s0 * d / gesture.d0, 1, 8);
      z.l = gesture.c.x - mid.x / z.s; z.t = gesture.c.y - mid.y / z.s; applyZoom(cam);
    } else if (gesture.type === 'pan') {
      const z = S.zoom[cam];
      z.l = gesture.l0 - (e.clientX - gesture.x) / gesture.r.width / z.s;
      z.t = gesture.t0 - (e.clientY - gesture.y) / gesture.r.height / z.s; applyZoom(cam);
    }
  });
  const end = (e) => {
    pointers.delete(e.pointerId);
    if (gesture && gesture.type === 'draw' && gesture.cam === cam) finishDraw();
    else if (pointers.size < 2 && gesture?.type === 'pinch') gesture = null;
    else if (pointers.size === 0) gesture = null;
  };
  view.addEventListener('pointerup', end); view.addEventListener('pointercancel', end);
  view.addEventListener('wheel', (e) => {
    if (!S.trip || !(e.ctrlKey || S.zoom[cam].s > 1.001 || e.altKey)) return;
    e.preventDefault(); const p = viewPoint(view, e); zoomAt(cam, e.deltaY < 0 ? 1.15 : 1 / 1.15, p.x, p.y);
  }, { passive: false });
}

// ---------- oscuramento (mosaico) ----------
let overlayDirty = true, overlayRaf = 0;
function drawOverlaysSoon() { overlayDirty = true; if (!overlayRaf) overlayRaf = requestAnimationFrame(() => { overlayRaf = 0; drawOverlays(); }); }
const tiny = document.createElement('canvas');
function mosaic(ctx, src, sx, sy, sw, sh, dx, dy, dw, dh, blocks) {
  if (sw < 1 || sh < 1 || dw < 1 || dh < 1) return;
  const bw = Math.max(2, Math.round(blocks)), bh = Math.max(2, Math.round(blocks * dh / dw));
  tiny.width = bw; tiny.height = bh;
  const tc = tiny.getContext('2d');
  tc.imageSmoothingEnabled = true; tc.drawImage(src, sx, sy, sw, sh, 0, 0, bw, bh);
  ctx.save(); ctx.imageSmoothingEnabled = false; ctx.drawImage(tiny, 0, 0, bw, bh, dx, dy, dw, dh); ctx.restore();
}
const blocksFor = (wFrac) => clamp(Math.round(wFrac * 60), 3, 40); // blocchi lungo la larghezza del riquadro
const activeBoxes = (cam, g) => S.boxes.filter((b) => b.cam === cam && g >= b.t0 - 0.02 && g <= b.t1 + 0.02);

function drawOverlays() {
  overlayDirty = false;
  if (!S.trip) return;
  const g = globalT();
  for (const cam of ['front', 'rear']) {
    const view = VIEWS[cam], v = VIDS[cam], cv = view.querySelector('canvas.ov');
    const boxes = activeBoxes(cam, g);
    // contorni visibili mentre il pannello è aperto
    view.querySelectorAll('.boxoutline').forEach((el) => el.remove());
    if (S.blurOpen) {
      for (const b of S.boxes.filter((x) => x.cam === cam)) {
        const el = document.createElement('div'); el.className = 'boxoutline';
        Object.assign(el.style, { left: b.x * 100 + '%', top: b.y * 100 + '%', width: b.w * 100 + '%', height: b.h * 100 + '%', opacity: boxes.includes(b) ? 1 : 0.35 });
        el.innerHTML = `<span>${b.n}</span>`; view.querySelector('.zl').appendChild(el);
      }
    }
    if (!boxes.length || view.offsetParent === null || v.readyState < 2) { if (cv.width) { cv.width = 0; cv.height = 0; } continue; }
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    const W = Math.round(view.clientWidth * dpr), H = Math.round(view.clientHeight * dpr);
    if (cv.width !== W || cv.height !== H) { cv.width = W; cv.height = H; }
    const ctx = cv.getContext('2d'); ctx.clearRect(0, 0, W, H);
    const vw = v.videoWidth, vh = v.videoHeight; if (!vw) continue;
    const mir = cam === 'rear' && S.mirror;
    for (const b of boxes) {
      // b è in coordinate dell'immagine mostrata: se il posteriore è specchiato, si legge la zona opposta e si specchia il mosaico
      if (mir) {
        ctx.save(); ctx.translate(b.x * W + b.w * W, b.y * H); ctx.scale(-1, 1);
        mosaic(ctx, v, (1 - b.x - b.w) * vw, b.y * vh, b.w * vw, b.h * vh, 0, 0, b.w * W, b.h * H, blocksFor(b.w));
        ctx.restore();
      } else {
        mosaic(ctx, v, b.x * vw, b.y * vh, b.w * vw, b.h * vh, b.x * W, b.y * H, b.w * W, b.h * H, blocksFor(b.w));
      }
    }
  }
}

function updateDrawRect(c) {
  const g = gesture; const x = Math.min(g.x0, c.x), y = Math.min(g.y0, c.y), w = Math.abs(c.x - g.x0), h = Math.abs(c.y - g.y0);
  Object.assign(g.el.style, { left: x * 100 + '%', top: y * 100 + '%', width: w * 100 + '%', height: h * 100 + '%' });
  g.rect = { x, y, w, h };
}
let boxSeq = 0;
function finishDraw() {
  const g = gesture; gesture = null; g.el.remove();
  setDrawMode(false);
  if (!g.rect || g.rect.w < 0.015 || g.rect.h < 0.015) { toast('Riquadro troppo piccolo: trascina per disegnarlo'); openBlurSheet(); return; }
  const now = globalT();
  const box = { id: ++boxSeq, n: 0, cam: g.cam, ...g.rect, t0: now, t1: Math.min(S.trip.dur, now + 5) };
  S.boxes.push(box); renumberBoxes(); renderMarks(); drawOverlaysSoon();
  openBlurSheet();
  toast('Riquadro aggiunto per 5 secondi: regola inizio e fine qui sotto');
}
function renumberBoxes() { S.boxes.forEach((b, i) => { b.n = i + 1; }); }
function setDrawMode(on) {
  S.drawMode = on; stage.classList.toggle('drawing', on); $('drawHint').hidden = !on;
  $('bBlur').classList.toggle('on', on || S.boxes.length > 0);
  if (on) pause();
}

function openBlurSheet() {
  S.blurOpen = true; renderBoxList(); $('sheetBlur').hidden = false; drawOverlaysSoon();
}
function renderBoxList() {
  const list = $('boxList');
  if (!S.boxes.length) { list.innerHTML = '<p class="small">Nessun riquadro. Metti in pausa nel punto giusto e disegna sopra la targa o il volto.</p>'; return; }
  list.innerHTML = S.boxes.map((b) => `<div class="boxitem" data-b="${b.id}"><div class="bt"><span>#${b.n} · ${b.cam === 'front' ? 'Anteriore' : 'Posteriore'}</span><span>${fmtDurPrecise(b.t0)} → ${fmtDurPrecise(b.t1)}</span></div>
    <div class="bb"><button data-a="from">⟦ Inizia ora</button><button data-a="to">Finisci ora ⟧</button><button data-a="all">Tutto il viaggio</button><button data-a="go">▶ Vai</button><button data-a="del">🗑 Elimina</button></div></div>`).join('');
  $('bBlur').classList.toggle('on', S.boxes.length > 0);
}
$('boxList').addEventListener('click', (e) => {
  const btn = e.target.closest('button'); if (!btn) return;
  const b = S.boxes.find((x) => x.id === Number(btn.closest('.boxitem').dataset.b)); if (!b) return;
  const g = globalT();
  switch (btn.dataset.a) {
    case 'from': b.t0 = Math.min(g, b.t1 - 0.1); break;
    case 'to': b.t1 = Math.max(g, b.t0 + 0.1); break;
    case 'all': b.t0 = 0; b.t1 = S.trip.dur; break;
    case 'go': closeSheets(); seekGlobal(b.t0, false); return;
    case 'del': S.boxes = S.boxes.filter((x) => x !== b); renumberBoxes(); break;
  }
  renderBoxList(); renderMarks(); drawOverlaysSoon();
});
$('bDraw').addEventListener('click', () => {
  if (!S.trip) return;
  closeSheets(); setDrawMode(true);
  if (window.innerWidth < 900) stage.scrollIntoView({ behavior: 'smooth', block: 'center' });
});

// ---------- composizione (foto ed esportazione) ----------
// Restituisce dimensioni e rettangoli per la vista scelta. aspect = larghezza/altezza di ogni telecamera.
function composeRects(view, aF, aR, hasF, hasR, swap) {
  if (view === 'front' && !hasF) view = 'rear';
  if (view === 'rear' && !hasR) view = 'front';
  if ((view === 'pip' || view.startsWith('dual')) && !(hasF && hasR)) view = hasF ? 'front' : 'rear';
  const A = { front: aF, rear: aR };
  const H0 = 1080;
  if (view === 'front' || view === 'rear') { const W = H0 * A[view]; return { W, H: H0, rects: [{ cam: view, x: 0, y: 0, w: W, h: H0 }] }; }
  const main = swap ? 'rear' : 'front', other = swap ? 'front' : 'rear';
  if (view === 'pip') {
    const W = H0 * A[main]; const pw = W * 0.34, ph = pw / A[other], mg = W * 0.02;
    return { W, H: H0, rects: [{ cam: main, x: 0, y: 0, w: W, h: H0 }, { cam: other, x: W - pw - mg, y: H0 - ph - H0 * 0.03, w: pw, h: ph, border: true }] };
  }
  if (view === 'dual-h') { const w1 = H0 * A[main], w2 = H0 * A[other]; return { W: w1 + w2, H: H0, rects: [{ cam: main, x: 0, y: 0, w: w1, h: H0 }, { cam: other, x: w1, y: 0, w: w2, h: H0 }] }; }
  // dual-v
  const W = H0 * 16 / 9; const h1 = W / A[main], h2 = W / A[other];
  return { W, H: h1 + h2, rects: [{ cam: main, x: 0, y: 0, w: W, h: h1 }, { cam: other, x: 0, y: h1, w: W, h: h2 }] };
}
function scaleLayout(lay, maxLong, maxShort) {
  const long = Math.max(lay.W, lay.H), short = Math.min(lay.W, lay.H);
  const k = Math.min(maxLong / long, maxShort / short, 1);
  const even = (v) => Math.max(2, Math.round(v / 2) * 2);
  const W = even(lay.W * k), H = even(lay.H * k);
  const kx = W / lay.W, ky = H / lay.H;
  return { W, H, rects: lay.rects.map((r) => ({ ...r, x: Math.round(r.x * kx), y: Math.round(r.y * ky), w: Math.round(r.w * kx), h: Math.round(r.h * ky) })) };
}
function currentViewKey() {
  if (S.layout === 'dual') return isStacked() ? 'dual-v' : 'dual-h';
  return S.layout;
}

// disegna una telecamera nel suo rettangolo, con zoom (solo foto), specchio e oscuramenti
function drawCam(ctx, src, sw0, sh0, r, cam, g, zoom, applyBoxes) {
  const z = zoom || { s: 1, l: 0, t: 0 };
  const mir = cam === 'rear' && S.mirror;
  const cropL = z.l, cropT = z.t, cropW = 1 / z.s, cropH = 1 / z.s;
  ctx.save(); ctx.beginPath(); ctx.rect(r.x, r.y, r.w, r.h); ctx.clip();
  if (mir) { ctx.translate(r.x + r.w, r.y); ctx.scale(-1, 1); ctx.drawImage(src, (1 - cropL - cropW) * sw0, cropT * sh0, cropW * sw0, cropH * sh0, 0, 0, r.w, r.h); }
  else ctx.drawImage(src, cropL * sw0, cropT * sh0, cropW * sw0, cropH * sh0, r.x, r.y, r.w, r.h);
  ctx.restore();
  if (applyBoxes) {
    for (const b of activeBoxes(cam, g)) {
      // da coordinate immagine a coordinate del rettangolo (tenendo conto del ritaglio dello zoom)
      const x0 = (b.x - cropL) / cropW, y0 = (b.y - cropT) / cropH, x1 = (b.x + b.w - cropL) / cropW, y1 = (b.y + b.h - cropT) / cropH;
      const cx0 = clamp(x0, 0, 1), cy0 = clamp(y0, 0, 1), cx1 = clamp(x1, 0, 1), cy1 = clamp(y1, 0, 1);
      if (cx1 <= cx0 || cy1 <= cy0) continue;
      const dx = r.x + cx0 * r.w, dy = r.y + cy0 * r.h, dw = (cx1 - cx0) * r.w, dh = (cy1 - cy0) * r.h;
      mosaic(ctx, ctx.canvas, dx, dy, dw, dh, dx, dy, dw, dh, blocksFor(b.w));
    }
  }
  if (r.border) { ctx.save(); ctx.strokeStyle = 'rgba(255,255,255,.8)'; ctx.lineWidth = Math.max(2, r.w * 0.008); ctx.strokeRect(r.x + 1, r.y + 1, r.w - 2, r.h - 2); ctx.restore(); }
}
function drawMissing(ctx, r, cam) {
  ctx.save(); ctx.fillStyle = '#071017'; ctx.fillRect(r.x, r.y, r.w, r.h);
  ctx.fillStyle = '#8aa5ac'; ctx.font = `600 ${Math.round(r.h * 0.06)}px system-ui,sans-serif`; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
  ctx.fillText(cam === 'front' ? 'Anteriore non disponibile' : 'Posteriore non disponibile', r.x + r.w / 2, r.y + r.h / 2); ctx.restore();
}
function drawStamp(ctx, W, H, clockMs, approx) {
  const fs = Math.round(Math.max(14, Math.min(W, H) * 0.034));
  const txt = `${approx ? '≈ ' : ''}${fmtDate(clockMs)} ${fmtClock(clockMs)} · VOGE SR450X`;
  ctx.save(); ctx.font = `700 ${fs}px ui-monospace,Menlo,Consolas,monospace`; ctx.textBaseline = 'alphabetic';
  const tw = ctx.measureText(txt).width; const pd = fs * 0.45;
  ctx.fillStyle = 'rgba(0,0,0,.62)'; ctx.fillRect(fs * 0.6, H - fs * 0.6 - fs - pd, tw + pd * 2, fs + pd * 1.4);
  ctx.fillStyle = '#fff'; ctx.fillText(txt, fs * 0.6 + pd, H - fs * 0.6 - pd * 0.6); ctx.restore();
}

// ---------- foto ----------
async function snapshot() {
  if (!S.trip) return;
  pause();
  const s = curSeg(); const g = globalT();
  const aF = s.front ? (vF.videoWidth / vF.videoHeight || s.front.w / s.front.h) : 16 / 9;
  const aR = s.rear ? (vR.videoWidth / vR.videoHeight || s.rear.w / s.rear.h) : 16 / 9;
  let view = currentViewKey();
  if (view === 'front' && !s.front) view = 'rear';
  const lay0 = composeRects(view, aF, aR, !!s.front, !!s.rear, S.swap);
  const nativeH = Math.max(s.front?.h || 0, s.rear?.h || 0) || 1080;
  const lay = scaleLayout(lay0, 3840, Math.max(720, nativeH));
  const c = document.createElement('canvas'); c.width = lay.W; c.height = lay.H;
  const ctx = c.getContext('2d'); ctx.fillStyle = '#000'; ctx.fillRect(0, 0, lay.W, lay.H);
  for (const r of lay.rects) {
    const v = VIDS[r.cam];
    if (!s[r.cam] || v.readyState < 2) { drawMissing(ctx, r, r.cam); continue; }
    drawCam(ctx, v, v.videoWidth, v.videoHeight, r, r.cam, g, S.zoom[r.cam], true);
  }
  const clock = s.start + (g - s.t0) * 1000;
  if (S.stamp) drawStamp(ctx, lay.W, lay.H, clock, s.approx);
  const blob = await new Promise((res) => c.toBlob(res, 'image/jpeg', 0.92));
  if (!blob) { toast('Foto non riuscita'); return; }
  showResult({ kind: 'image', blob, name: `SR450X_${fmtFileStamp(clock)}.jpg`, info: `${lay.W}×${lay.H} · ${fmtMB(blob.size)}` });
}

// ---------- esportazione ----------
function exportRange() {
  const t = S.trip; const a = S.inT ?? 0; const b = S.outT ?? t.dur;
  return [clamp(Math.min(a, b), 0, t.dur), clamp(Math.max(a, b), 0, t.dur)];
}
function setSeg(id, val) { document.querySelectorAll(`#${id} button`).forEach((b) => b.classList.toggle('on', b.dataset.v === String(val))); }
function openExport() {
  if (!S.trip) return;
  pause();
  const t = S.trip;
  S.exp.view = currentViewKey();
  // viste non disponibili
  document.querySelectorAll('#eLayout button').forEach((b) => {
    const v = b.dataset.v; const ok = v === 'front' ? t.hasFront : v === 'rear' ? t.hasRear : (t.hasFront && t.hasRear);
    b.disabled = !ok; b.style.opacity = ok ? '' : '.35';
  });
  if (!(t.hasFront && t.hasRear) && S.exp.view !== 'front' && S.exp.view !== 'rear') S.exp.view = t.hasFront ? 'front' : 'rear';
  $('expForm').hidden = false; $('expRun').hidden = true;
  refreshExportForm();
  $('sheetExport').hidden = false;
}
function refreshExportForm() {
  const t = S.trip; const [a, b] = exportRange(); const len = (b - a) / S.exp.speed;
  setSeg('eLayout', S.exp.view); setSeg('eQuality', S.exp.quality); setSeg('eSpeed', S.exp.speed);
  const hasAudio = t.segs.some((s) => s.front?.hasAudio || (!s.front && s.rear?.hasAudio));
  const audioOk = hasAudio && S.exp.speed === 1;
  $('eAudio').classList.toggle('on', audioOk && S.exp.audio); $('eAudio').disabled = !audioOk;
  $('eAudio').textContent = !hasAudio ? '🔇 Nessun audio' : S.exp.speed !== 1 ? '🔇 Audio solo a 1×' : (S.exp.audio ? '🔊 Audio sì' : '🔇 Audio no');
  $('eStamp').classList.toggle('on', S.exp.stamp); $('eStamp').textContent = S.exp.stamp ? '🕒 Data e ora sì' : '🕒 Data e ora no';
  $('eBoxes').classList.toggle('on', S.exp.boxes && S.boxes.length > 0); $('eBoxes').disabled = !S.boxes.length;
  $('eBoxes').textContent = S.boxes.length ? `▦ Oscuramenti: ${S.exp.boxes ? S.boxes.length : 'no'}` : '▦ Nessun oscuramento';
  $('eRange').textContent = (S.inT == null && S.outT == null) ? `Tutto (${fmtDur(b - a)})` : `${fmtDur(a)} → ${fmtDur(b)}`;
  $('eLen').textContent = fmtDur(len);
  let warn = '';
  if (!('VideoEncoder' in window) || !('VideoDecoder' in window)) warn = '<div class="warnbox">Questo browser non supporta la creazione di video. Aggiorna Chrome (Android) o iOS 16.4 o successivo. Puoi comunque condividere i file originali qui sotto.</div>';
  else {
    const srcMin = (b - a) / 60;
    if (srcMin > 6) warn = `<div class="warnbox">Stai esportando ${fmtDur(b - a)} di video: sul telefono può richiedere parecchi minuti. Per WhatsApp conviene usare <b>Inizio qui</b> e <b>Fine qui</b> per tenere solo il momento che ti interessa.</div>`;
    const undecodable = t.segs.some((s) => [s.front, s.rear].some((x) => x && !x.canDecode));
    if (undecodable) warn += '<div class="warnbox">Alcune clip usano un formato che questo telefono non riesce a decodificare: verranno mostrate come “non disponibile”.</div>';
  }
  $('eWarn').innerHTML = warn;
  $('eGo').disabled = !('VideoEncoder' in window) || b - a < 0.3;
}
function bindSeg(id, key, conv) {
  $(id).addEventListener('click', (e) => { const b = e.target.closest('button'); if (!b || b.disabled) return; S.exp[key] = conv(b.dataset.v); savePrefs(); refreshExportForm(); });
}
bindSeg('eLayout', 'view', String); bindSeg('eQuality', 'quality', String); bindSeg('eSpeed', 'speed', Number);
$('eAudio').addEventListener('click', () => { S.exp.audio = !S.exp.audio; savePrefs(); refreshExportForm(); });
$('eStamp').addEventListener('click', () => { S.exp.stamp = !S.exp.stamp; savePrefs(); refreshExportForm(); });
$('eBoxes').addEventListener('click', () => { S.exp.boxes = !S.exp.boxes; savePrefs(); refreshExportForm(); });
$('eGo').addEventListener('click', () => runExport().catch((e) => { console.error(e); exportFailed(e); }));
$('eCancel').addEventListener('click', () => { S.cancelExport = true; $('eStatus').textContent = 'Annullamento…'; });
$('eOrig').addEventListener('click', shareOriginals);

function exportFailed(e) {
  S.exporting = false; releaseWake();
  $('expRun').hidden = true; $('expForm').hidden = false;
  if (e && e.message === 'annullato') { toast('Esportazione annullata'); return; }
  $('eWarn').innerHTML = `<div class="warnbox">Esportazione non riuscita: ${esc(e?.message || e)}. Prova con la qualità Leggera o una parte più corta.</div>`;
}

let wakeLock = null;
async function holdWake() { try { wakeLock = await navigator.wakeLock?.request('screen'); } catch { wakeLock = null; } }
function releaseWake() { try { wakeLock?.release(); } catch { /* */ } wakeLock = null; }

function silence(sec, sr, ch) { const n = Math.max(1, Math.round(sec * sr)); return new AudioBuffer({ length: n, numberOfChannels: ch, sampleRate: sr }); }
async function resampleTo(buf, sr) {
  if (buf.sampleRate === sr) return buf;
  const oac = new OfflineAudioContext(buf.numberOfChannels, Math.max(1, Math.round(buf.duration * sr)), sr);
  const src = oac.createBufferSource(); src.buffer = buf; src.connect(oac.destination); src.start();
  return oac.startRendering();
}
// audio di una clip, esattamente lungo `outLen` secondi (i buchi diventano silenzio)
async function segmentAudio(info, ls, outLen, P, inputs) {
  if (!info?.hasAudio || !info.aDecode) return silence(outLen, P.sr, P.ch);
  const input = new Input({ source: new BlobSource(info.file), formats: FORMATS }); inputs.push(input);
  const at = await input.getPrimaryAudioTrack();
  const fa = (await at.getFirstTimestamp().catch(() => 0)) || 0;
  const srcSr = info.aRate || P.sr; const n = Math.max(1, Math.round(outLen * srcSr));
  const chans = Array.from({ length: P.ch }, () => new Float32Array(n));
  const sink = new AudioBufferSink(at);
  for await (const wb of sink.buffers(fa + ls, fa + ls + outLen + 0.05)) {
    if (S.cancelExport) break;
    const buf = wb.buffer; if (buf.sampleRate !== srcSr) continue;
    const off = Math.round((wb.timestamp - (fa + ls)) * srcSr);
    const from = Math.max(0, -off), to = Math.min(buf.length, n - off);
    if (to <= from) { if (off >= n) break; continue; }
    for (let c = 0; c < P.ch; c++) chans[c].set(buf.getChannelData(Math.min(c, buf.numberOfChannels - 1)).subarray(from, to), off + from);
  }
  let ab = new AudioBuffer({ length: n, numberOfChannels: P.ch, sampleRate: srcSr });
  chans.forEach((d, c) => ab.copyToChannel(d, c));
  ab = await resampleTo(ab, P.sr);
  const want = Math.max(1, Math.round(outLen * P.sr));
  if (ab.length !== want) { // allinea al campione la durata del video
    const fixed = new AudioBuffer({ length: want, numberOfChannels: P.ch, sampleRate: P.sr });
    for (let c = 0; c < P.ch; c++) fixed.copyToChannel(ab.getChannelData(c).subarray(0, Math.min(want, ab.length)), c);
    ab = fixed;
  }
  return ab;
}

async function runExport() {
  if (S.exporting) return;
  const t = S.trip; const [a, b] = exportRange();
  const opt = { ...S.exp };
  S.exporting = true; S.cancelExport = false;
  $('expForm').hidden = true; $('expRun').hidden = false;
  $('eBar').style.width = '0%'; $('eStatus').textContent = 'Preparazione…'; $('eEta').textContent = '';
  await holdWake();

  // dimensioni di uscita (basate sulle proporzioni delle telecamere)
  const any = (cam) => t.segs.find((s) => s[cam]);
  const fI = any('front')?.front, rI = any('rear')?.rear;
  const aF = fI ? fI.w / fI.h : 16 / 9, aR = rI ? rI.w / rI.h : 16 / 9;
  const lay0 = composeRects(opt.view, aF, aR, !!fI, !!rI, S.swap);
  let maxLong = opt.quality === '1080' ? 2560 : 1920, maxShort = opt.quality === '1080' ? 1080 : 720;
  let lay = scaleLayout(lay0, maxLong, maxShort), vCodec = null;
  // se il telefono non codifica questa misura, si riduce finché è possibile
  for (let tries = 0; tries < 5 && !vCodec; tries++) {
    vCodec = await getFirstEncodableVideoCodec(['avc', 'vp9', 'av1', 'hevc'], { width: lay.W, height: lay.H });
    if (!vCodec) { maxLong *= 0.75; maxShort *= 0.75; lay = scaleLayout(lay0, maxLong, maxShort); }
  }
  if (!vCodec) throw new Error('nessun codificatore video disponibile su questo dispositivo');
  const fps = 30; const speed = opt.speed; const step = speed / fps;
  const wantAudio = opt.audio && speed === 1;
  // parametri audio presi dalla prima clip con audio
  let aParams = null;
  if (wantAudio) {
    const ai = t.segs.map((s) => s.front || s.rear).find((x) => x?.hasAudio && x.aDecode);
    if (ai) {
      const ch = Math.min(2, ai.aCh || 2);
      for (const sr of [...new Set([ai.aRate || 48000, 48000, 44100])]) {
        const ac = await getFirstEncodableAudioCodec(['aac', 'opus'], { numberOfChannels: ch, sampleRate: sr });
        if (ac) { aParams = { codec: ac, ch, sr }; break; }
      }
    }
  }

  const canvas = document.createElement('canvas'); canvas.width = lay.W; canvas.height = lay.H;
  const ctx = canvas.getContext('2d', { alpha: false });
  const output = new Output({ format: new Mp4OutputFormat({ fastStart: 'in-memory' }), target: new BufferTarget() });
  const vSrc = new CanvasSource(canvas, { codec: vCodec, quality: opt.quality === '1080' ? QUALITY_HIGH : QUALITY_MEDIUM, keyFrameInterval: 2 });
  output.addVideoTrack(vSrc, { frameRate: fps });
  let aSrc = null;
  if (aParams) { aSrc = new AudioBufferSource({ codec: aParams.codec, quality: QUALITY_MEDIUM }); output.addAudioTrack(aSrc); }
  await output.start();

  // segmenti coinvolti
  const parts = [];
  for (const s of t.segs) {
    const ls = Math.max(0, a - s.t0), le = Math.min(s.dur, b - s.t0);
    if (le - ls > 0.02) parts.push({ s, ls, le });
  }
  const totalFrames = parts.reduce((n, p) => n + Math.ceil((p.le - p.ls) / step - 1e-6), 0) || 1;
  let done = 0, outT = 0; const t0 = performance.now();
  const useBoxes = opt.boxes && S.boxes.length > 0;
  const inputs = [];
  const progress = () => {
    const f = done / totalFrames; $('eBar').style.width = `${(f * 100).toFixed(1)}%`;
    const el = (performance.now() - t0) / 1000;
    $('eStatus').textContent = `Creazione del video… ${Math.round(f * 100)}%`;
    if (f > 0.03) $('eEta').textContent = `Tempo rimanente stimato: ${fmtDur(el / f - el)} · ${lay.W}×${lay.H} · ${codecLabel(vCodec)}`;
  };

  try {
    for (const p of parts) {
      const { s, ls, le } = p;
      const open = async (info, w, h) => {
        if (!info || !info.canDecode) return null;
        const input = new Input({ source: new BlobSource(info.file, { maxCacheSize: 16 * 1048576 }), formats: FORMATS }); inputs.push(input);
        const vt = await input.getPrimaryVideoTrack();
        const sink = new CanvasSink(vt, { width: Math.max(2, Math.round(w)), height: Math.max(2, Math.round(h)), fit: 'fill', poolSize: 3 });
        return { input, vt, sink, first: info.first || 0, dur: info.dur };
      };
      const rectOf = (cam) => lay.rects.find((r) => r.cam === cam);
      const rF = rectOf('front'), rR = rectOf('rear');
      const [oF, oR] = await Promise.all([rF ? open(s.front, rF.w, rF.h) : null, rR ? open(s.rear, rR.w, rR.h) : null]);
      const ts = []; for (let k = 0; ; k++) { const x = ls + k * step; if (x >= le - 1e-6) break; ts.push(x); }
      const gF = oF ? oF.sink.canvasesAtTimestamps(ts.map((x) => oF.first + clamp(x, 0, oF.dur - 0.001))) : null;
      const off = (s.front && s.rear) ? S.offset : 0;
      const gR = oR ? oR.sink.canvasesAtTimestamps(ts.map((x) => oR.first + clamp(x + off, 0, oR.dur - 0.001))) : null;

      // audio della clip (in parallelo al video), lungo esattamente quanto i fotogrammi prodotti
      const audioJob = (async () => {
        if (!aSrc) return;
        const buf = await segmentAudio(s.front || s.rear, ls, ts.length / fps, aParams, inputs);
        if (!S.cancelExport) await aSrc.add(buf);
      })();

      let lastF = null, lastR = null;
      for (let k = 0; k < ts.length; k++) {
        if (S.cancelExport) break;
        const [nf, nr] = await Promise.all([gF ? gF.next() : null, gR ? gR.next() : null]);
        if (nf && !nf.done && nf.value) lastF = nf.value.canvas;
        if (nr && !nr.done && nr.value) lastR = nr.value.canvas;
        const g = s.t0 + ts[k];
        ctx.fillStyle = '#000'; ctx.fillRect(0, 0, lay.W, lay.H);
        for (const r of lay.rects) {
          const src = r.cam === 'front' ? lastF : lastR;
          if (!src) { drawMissing(ctx, r, r.cam); continue; }
          drawCam(ctx, src, src.width, src.height, r, r.cam, g, null, useBoxes);
        }
        if (opt.stamp) drawStamp(ctx, lay.W, lay.H, s.start + ts[k] * 1000, s.approx);
        await vSrc.add(outT, 1 / fps);
        outT += 1 / fps; done++;
        if (done % 6 === 0) progress();
      }
      await gF?.return?.(); await gR?.return?.();
      await audioJob;
      if (S.cancelExport) break;
    }
    if (S.cancelExport) { await output.cancel(); throw new Error('annullato'); }
    $('eStatus').textContent = 'Salvataggio del file…'; $('eBar').style.width = '100%';
    await output.finalize();
  } finally {
    for (const i of inputs) { try { i.dispose(); } catch { /* */ } }
  }
  const blob = new Blob([output.target.buffer], { type: 'video/mp4' });
  S.exporting = false; releaseWake();
  closeSheets();
  const firstSeg = parts[0].s; const clock = firstSeg.start + parts[0].ls * 1000;
  const label = { front: 'anteriore', rear: 'posteriore', pip: 'pip', 'dual-h': 'doppio', 'dual-v': 'doppio' }[opt.view];
  showResult({ kind: 'video', blob, name: `SR450X_${fmtFileStamp(clock)}_${label}.mp4`, info: `${lay.W}×${lay.H} · ${fmtDur(outT)} · ${fmtMB(blob.size)}${aSrc ? ' · con audio' : ''}` });
}

async function shareOriginals() {
  const t = S.trip; const [a, b] = exportRange();
  const files = [];
  for (const s of t.segs) { if (s.t0 + s.dur > a && s.t0 < b) { if (s.front) files.push(s.front.file); if (s.rear) files.push(s.rear.file); } }
  if (!files.length) return;
  const size = files.reduce((n, f) => n + f.size, 0);
  if (navigator.canShare && navigator.canShare({ files })) {
    try { await navigator.share({ files, title: 'Video dashcam SR450X' }); return; } catch (e) { if (e.name === 'AbortError') return; }
  }
  if (files.length > 6 && !confirm(`Verranno scaricati ${files.length} file (${fmtMB(size)}). Continuare?`)) return;
  for (const f of files) { downloadBlob(f, f.name); await new Promise((r) => setTimeout(r, 350)); }
}

// ---------- salvataggio tramite l'app Voge Pocket ----------
function blobToB64(b) {
  return new Promise((res, rej) => { const r = new FileReader(); r.onload = () => res(String(r.result).split(',')[1] || ''); r.onerror = () => rej(r.error); r.readAsDataURL(b); });
}
const nativeName = (name) => (name.startsWith('VOGE_') ? name : 'VOGE_' + name).replace(/[^A-Za-z0-9_.-]/g, '_');
async function nativeSave(blob, name, onProgress) {
  if (blob.size > NATIVE_MAX) throw new Error(`il file pesa ${fmtMB(blob.size)}: accorcia la parte o usa la qualità Leggera`);
  const N = window.VogeNative, mime = blob.type.split(';')[0] || 'application/octet-stream';
  const id = N.fileBegin(nativeName(name), mime, 'Studio');
  if (!id || String(id).startsWith('ERR')) throw new Error(String(id || 'salvataggio non disponibile').replace(/^ERR:?/, ''));
  try {
    const CH = 768 * 1024;
    for (let off = 0; off < blob.size; off += CH) {
      if (N.fileAppend(id, await blobToB64(blob.slice(off, off + CH))) !== 'ok') throw new Error('scrittura non riuscita');
      if (onProgress) onProgress(Math.min(1, (off + CH) / blob.size));
    }
  } catch (e) { try { N.fileAbort(id); } catch { /* */ } throw e; }
  let r = N.fileFinish(id); try { r = JSON.parse(r); } catch { r = null; }
  if (!r || r.ok === false) throw new Error((r && r.error) || 'salvataggio non riuscito');
  return r;
}

// ---------- risultato ----------
let resultUrl = null, resultData = null;
function showResult(r) {
  resultData = r;
  if (resultUrl) URL.revokeObjectURL(resultUrl);
  resultUrl = URL.createObjectURL(r.blob);
  $('rTitle').textContent = r.kind === 'image' ? '📷 Foto pronta' : '🎬 Video pronto';
  $('rMedia').innerHTML = r.kind === 'image' ? `<img class="result-media" alt="Foto dalla dashcam" src="${resultUrl}">` : `<video class="result-media" controls playsinline src="${resultUrl}"></video>`;
  $('rInfo').textContent = `${r.name} · ${r.info || ''}`;
  if (NATIVE) { $('rShare').hidden = false; $('rSave').hidden = false; }
  else {
    const file = new File([r.blob], r.name, { type: r.blob.type });
    $('rShare').hidden = !(navigator.canShare && navigator.canShare({ files: [file] }));
  }
  setResultBusy(false);
  $('sheetResult').hidden = false;
}
function setResultBusy(b) { $('rShare').disabled = b; $('rSave').disabled = b; }
async function nativeSaveResult() {
  if (resultData.saved) return true;
  setResultBusy(true);
  const info = $('rInfo').textContent;
  try {
    const r = await nativeSave(resultData.blob, resultData.name, (f) => { $('rInfo').textContent = `Salvataggio sul telefono… ${Math.round(f * 100)}%`; });
    resultData.saved = true; resultData.uri = r.uri; $('rInfo').textContent = info; return true;
  } catch (e) {
    $('rInfo').textContent = info; toast('Salvataggio non riuscito: ' + (e.message || e), 5000); return false;
  } finally { setResultBusy(false); }
}
function downloadBlob(blob, name) {
  const u = URL.createObjectURL(blob); const a = document.createElement('a'); a.href = u; a.download = name; document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(u), 60000);
}
$('rShare').addEventListener('click', async () => {
  if (!resultData) return;
  if (NATIVE) {
    if (!(await nativeSaveResult())) return;
    try { window.VogeNative.shareUri(resultData.uri, resultData.kind === 'image' ? 'image/jpeg' : (resultData.blob.type.split(';')[0] || 'video/mp4')); } catch { toast('Condivisione non disponibile'); }
    return;
  }
  const file = new File([resultData.blob], resultData.name, { type: resultData.blob.type });
  try { await navigator.share({ files: [file], title: resultData.name }); } catch (e) { if (e.name !== 'AbortError') { toast('Condivisione non riuscita: uso il salvataggio'); downloadBlob(resultData.blob, resultData.name); } }
});
$('rSave').addEventListener('click', async () => {
  if (!resultData) return;
  if (NATIVE) {
    if (resultData.saved) { toast('Già salvato in Download/Voge Pocket/Studio'); return; }
    if (await nativeSaveResult()) toast('Salvato in Download/Voge Pocket/Studio');
    return;
  }
  downloadBlob(resultData.blob, resultData.name); toast('Salvato nella cartella Download');
});

function closeSheets() {
  if (S.exporting) return; // durante l'esportazione il pannello resta aperto
  document.querySelectorAll('.sheet').forEach((s) => { s.hidden = true; });
  if (S.blurOpen) { S.blurOpen = false; drawOverlaysSoon(); }
  const v = $('rMedia').querySelector('video'); if (v) v.pause();
}
document.querySelectorAll('.sheet').forEach((sh) => sh.addEventListener('click', (e) => { if (e.target === sh || e.target.closest('[data-close]')) closeSheets(); }));

// ---------- comandi ----------
$('pickFiles').addEventListener('change', (e) => { addFiles(e.target.files); e.target.value = ''; });
$('pickDir').addEventListener('change', (e) => { addFiles(e.target.files); e.target.value = ''; });
$('pickMore').addEventListener('change', (e) => { addFiles(e.target.files); e.target.value = ''; });
if (NATIVE || !('webkitdirectory' in document.createElement('input')) || /iPhone|iPad|iPod/.test(navigator.userAgent)) $('pickDirLbl').hidden = true;
(function setupMode() {
  const pickLbl = $('pickFilesLbl');
  if (NATIVE) {
    document.querySelector('.back').setAttribute('href', '../index.html#dashcam');
    $('heroEyebrow').textContent = 'Voge Pocket · Studio';
    $('heroText').textContent = FROM_DVR
      ? 'I filmati scaricati dalla dashcam sono pronti: aprili per vedere anteriore e posteriore insieme, tagliare, oscurare targhe e salvare il video da condividere.'
      : 'Apri i filmati della dashcam salvati sul telefono per vedere anteriore e posteriore insieme, tagliare, oscurare targhe e salvare il video da condividere.';
    $('pickFilesTxt').textContent = FROM_DVR ? '📥 Apri i filmati scaricati' : '📂 Scegli i video dal telefono';
    pickLbl.classList.add('primary');
    $('howto').hidden = true; $('nativeHint').hidden = false;
    $('origBox').hidden = true; $('origNative').hidden = false;
    return;
  }
  if (IS_ANDROID) {
    const fallback = encodeURIComponent(location.origin + '/app-dashcam.html');
    const href = `intent://dvr-studio/dashcam#Intent;scheme=vogepocket;package=it.vogepocket.dashcam;S.browser_fallback_url=${fallback};end`;
    for (const id of ['dvrLink', 'dvrLink2']) { $(id).href = href; $(id).hidden = false; }
    $('dvrNote').hidden = false;
  } else pickLbl.classList.add('primary');
})();

$('filterSeg').addEventListener('click', (e) => { const b = e.target.closest('button'); if (!b) return; S.filter = b.dataset.f; document.querySelectorAll('#filterSeg button').forEach((x) => x.classList.toggle('on', x === b)); renderLibrary(); });
$('closePlayer').addEventListener('click', closePlayer);
$('bPlay').addEventListener('click', () => { if (!S.trip) return; if (master().paused) play(); else pause(); });
$('bBack10').addEventListener('click', () => seekGlobal(globalT() - 10));
$('bFwd10').addEventListener('click', () => seekGlobal(globalT() + 10));
$('bPrevF').addEventListener('click', () => { pause(); seekGlobal(globalT() - FPS_STEP, false); });
$('bNextF').addEventListener('click', () => { pause(); seekGlobal(globalT() + FPS_STEP, false); });
$('speed').addEventListener('change', (e) => { S.speed = Number(e.target.value); vF.playbackRate = S.speed; vR.playbackRate = S.speed; });
$('bMute').addEventListener('click', () => {
  S.muted = !S.muted; $('bMute').textContent = S.muted ? '🔇' : '🔊'; $('bMute').classList.toggle('on', !S.muted);
  if (S.trip) { const s = curSeg(); vF.muted = S.muted || !s.front?.hasAudio; vR.muted = !!s.front || S.muted; }
});
$('layoutSeg').addEventListener('click', (e) => { const b = e.target.closest('button'); if (!b) return; S.layout = b.dataset.l; savePrefs(); applyLayout(); });
$('bSwap').addEventListener('click', () => { S.swap = !S.swap; applyLayout(); });
$('bIn').addEventListener('click', () => { if (!S.trip) return; S.inT = globalT(); if (S.outT != null && S.outT <= S.inT + 0.2) S.outT = null; updateTimeUI(true); toast(`Inizio a ${fmtDur(S.inT)}`); });
$('bOut').addEventListener('click', () => { if (!S.trip) return; S.outT = globalT(); if (S.inT != null && S.inT >= S.outT - 0.2) S.inT = null; updateTimeUI(true); toast(`Fine a ${fmtDur(S.outT)}`); });
$('tSel').addEventListener('click', () => { S.inT = null; S.outT = null; updateTimeUI(true); toast('Selezione annullata: si esporta tutto il viaggio'); });
$('bSnap').addEventListener('click', () => snapshot().catch((e) => { console.error(e); toast('Foto non riuscita'); }));
$('bExport').addEventListener('click', openExport);
$('bBlur').addEventListener('click', () => { if (!S.trip) return; if (S.drawMode) { setDrawMode(false); return; } pause(); openBlurSheet(); });
$('bStamp').addEventListener('click', () => { S.stamp = !S.stamp; $('bStamp').classList.toggle('on', S.stamp); savePrefs(); updateTimeUI(true); });
$('bZoomIn').addEventListener('click', () => { if (S.trip) zoomAt(mainViewCam(), 1.5); });
$('bZoomOut').addEventListener('click', () => { if (S.trip) zoomAt(mainViewCam(), 1 / 1.5); });
$('offset').addEventListener('input', (e) => { S.offset = Number(e.target.value); $('offsetOut').textContent = `${S.offset.toFixed(1).replace('.', ',')} s`; savePrefs(); if (S.trip && master().paused) seekLocal(master().currentTime); });
$('mirrorRear').addEventListener('change', (e) => { S.mirror = e.target.checked; savePrefs(); applyLayout(); });

const scrub = $('scrub');
scrub.addEventListener('pointerdown', () => { S.scrubbing = true; });
scrub.addEventListener('input', () => {
  if (!S.trip) return; S.scrubbing = true;
  const g = (Number(scrub.value) / 10000) * S.trip.dur;
  $('tCur').textContent = fmtDur(g); $('tlProg').style.width = `${(g / S.trip.dur) * 100}%`;
  clearTimeout(scrub._t); scrub._t = setTimeout(() => seekGlobal(g), 40);
});
const endScrub = () => { if (!S.scrubbing) return; S.scrubbing = false; };
scrub.addEventListener('pointerup', endScrub); scrub.addEventListener('change', endScrub); scrub.addEventListener('pointercancel', endScrub);

document.addEventListener('keydown', (e) => {
  if (!S.trip || e.target.closest?.('input,select,textarea') || !$('sheetExport').hidden || !$('sheetResult').hidden) return;
  if (e.key === ' ') { e.preventDefault(); $('bPlay').click(); }
  else if (e.key === 'ArrowLeft') { e.preventDefault(); seekGlobal(globalT() - 5); }
  else if (e.key === 'ArrowRight') { e.preventDefault(); seekGlobal(globalT() + 5); }
  else if (e.key === ',') $('bPrevF').click();
  else if (e.key === '.') $('bNextF').click();
  else if (e.key === 'Escape') { if (S.drawMode) setDrawMode(false); else closeSheets(); }
});
document.addEventListener('visibilitychange', () => { if (document.hidden && !S.exporting) pause(); });
window.addEventListener('resize', () => { if (S.trip) applyLayout(); });
window.addEventListener('beforeunload', (e) => { if (S.exporting) { e.preventDefault(); e.returnValue = ''; } });

// trascina e rilascia (computer)
document.addEventListener('dragover', (e) => { e.preventDefault(); });
document.addEventListener('drop', (e) => { e.preventDefault(); if (e.dataTransfer?.files?.length) addFiles(e.dataTransfer.files); });

// stato iniziale dei controlli
$('offset').value = String(S.offset); $('offsetOut').textContent = `${S.offset.toFixed(1).replace('.', ',')} s`;
$('mirrorRear').checked = S.mirror; $('bStamp').classList.toggle('on', S.stamp);

// per le prove automatiche
window.__studio = { S, addFiles, openTrip, seekGlobal, globalT, snapshot, runExport, composeRects };

// tasto Indietro di Android: chiude prima pannelli e lettore, poi torna alla Dashcam
window.VogeApp = { back() {
  const open = [...document.querySelectorAll('.sheet')].some((x) => !x.hidden);
  if (open && !S.exporting) { closeSheets(); return 'handled'; }
  if (S.exporting) return 'handled';
  if (S.trip) { closePlayer(); return 'handled'; }
  location.replace('../index.html#dashcam'); return 'handled';
} };
