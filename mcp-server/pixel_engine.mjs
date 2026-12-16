/* ========================================
   Pixel engine: Pixel Studio for AI (pixel_* MCP tools)

   A canvas here is the same picture model as the app's Pixel Studio
   (ui/js/pixelstudio.js): layers x frames of RGBA, flattened per frame
   to PNG. `toStudioDoc` writes the layered `pixelDoc` the app reads, so a
   picture an AI draws opens in Pixel Studio with its layers intact.

   Pure Node (zlib only): no canvas, works with the app closed.
   ======================================== */
import fs from 'node:fs';
import zlib from 'node:zlib';
import { encodeRgbaPng } from './png_gen.mjs';

export const MAX_SIZE = 512;
export const MAX_FRAMES = 32;
export const MAX_LAYERS = 16;

/* ───────────── PNG in / out ───────────── */

const PNG_SIG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);

/** PNG (8-bit grey / RGB / RGBA / grey+alpha, palette 1-8 bit, not interlaced) → { w, h, data } */
export function decodePng(buf) {
  if (!Buffer.isBuffer(buf) || buf.length < 33 || !buf.subarray(0, 8).equals(PNG_SIG)) throw new Error('Not a PNG file');
  let pos = 8;
  let w = 0, h = 0, depth = 8, type = 6, interlace = 0, plte = null, trns = null;
  const idat = [];
  while (pos + 8 <= buf.length) {
    const len = buf.readUInt32BE(pos);
    const kind = buf.toString('ascii', pos + 4, pos + 8);
    const data = buf.subarray(pos + 8, pos + 8 + len);
    pos += 12 + len;
    if (kind === 'IHDR') { w = data.readUInt32BE(0); h = data.readUInt32BE(4); depth = data[8]; type = data[9]; interlace = data[12]; }
    else if (kind === 'PLTE') plte = data;
    else if (kind === 'tRNS') trns = data;
    else if (kind === 'IDAT') idat.push(data);
    else if (kind === 'IEND') break;
  }
  if (!w || !h) throw new Error('PNG has no size');
  if (interlace) throw new Error('Interlaced PNG is not supported: save it without interlacing');
  const channels = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[type];
  if (!channels) throw new Error(`PNG colour type ${type} is not supported`);
  if (depth !== 8 && !((type === 3 || type === 0) && [1, 2, 4].includes(depth))) throw new Error(`PNG bit depth ${depth} is not supported`);
  const raw = zlib.inflateSync(Buffer.concat(idat));
  const stride = Math.ceil((w * channels * depth) / 8);
  const bpp = Math.max(1, (channels * depth) >> 3);
  const out = new Uint8ClampedArray(w * h * 4);
  let prev = Buffer.alloc(stride);
  let p = 0;
  const maxV = (1 << depth) - 1;
  for (let y = 0; y < h; y++) {
    const filter = raw[p++];
    const line = Buffer.from(raw.subarray(p, p + stride));
    p += stride;
    for (let i = 0; i < stride; i++) {
      const a = i >= bpp ? line[i - bpp] : 0, b = prev[i], c = i >= bpp ? prev[i - bpp] : 0;
      let v = line[i];
      if (filter === 1) v += a;
      else if (filter === 2) v += b;
      else if (filter === 3) v += (a + b) >> 1;
      else if (filter === 4) {
        const pa = Math.abs(b - c), pb = Math.abs(a - c), pc = Math.abs(a + b - 2 * c);
        v += pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
      }
      line[i] = v & 255;
    }
    for (let x = 0; x < w; x++) {
      const o = (y * w + x) * 4;
      let r, g, bl, al = 255;
      if (depth < 8) {
        const bit = x * depth;
        const v = (line[bit >> 3] >> (8 - depth - (bit & 7))) & maxV;
        if (type === 3) { r = plte[v * 3]; g = plte[v * 3 + 1]; bl = plte[v * 3 + 2]; al = trns && v < trns.length ? trns[v] : 255; }
        else { r = g = bl = Math.round((v * 255) / maxV); if (trns && trns.length >= 2 && trns.readUInt16BE(0) === v) al = 0; }
      } else if (type === 6) { const i = x * 4; r = line[i]; g = line[i + 1]; bl = line[i + 2]; al = line[i + 3]; }
      else if (type === 2) {
        const i = x * 3; r = line[i]; g = line[i + 1]; bl = line[i + 2];
        if (trns && trns.length >= 6 && trns.readUInt16BE(0) === r && trns.readUInt16BE(2) === g && trns.readUInt16BE(4) === bl) al = 0;
      } else if (type === 3) { const v = line[x]; r = plte[v * 3]; g = plte[v * 3 + 1]; bl = plte[v * 3 + 2]; al = trns && v < trns.length ? trns[v] : 255; }
      else if (type === 4) { const i = x * 2; r = g = bl = line[i]; al = line[i + 1]; }
      else { r = g = bl = line[x]; if (trns && trns.length >= 2 && trns.readUInt16BE(0) === r) al = 0; }
      out[o] = r; out[o + 1] = g; out[o + 2] = bl; out[o + 3] = al;
    }
    prev = line;
  }
  return { w, h, data: out };
}
export function dataUrlToRgba(url) {
  const m = /^data:image\/png;base64,(.+)$/i.exec(String(url || '').trim());
  if (!m) throw new Error('Expected a data:image/png;base64 URL');
  return decodePng(Buffer.from(m[1], 'base64'));
}
export function rgbaToDataUrl(data, w, h) {
  return 'data:image/png;base64,' + encodeRgbaPng(Buffer.from(data.buffer, data.byteOffset, data.byteLength), w, h).toString('base64');
}
export function fileToRgba(file) {
  const buf = fs.readFileSync(file);
  if (!buf.subarray(0, 8).equals(PNG_SIG)) throw new Error('Only PNG files can be opened as a pixel canvas');
  return decodePng(buf);
}
/** same string hash as Pixel Studio (pixelDoc.hash) */
export function hashStr(s) {
  let h = 5381;
  const str = String(s || '');
  for (let i = 0; i < str.length; i++) h = ((h << 5) + h + str.charCodeAt(i)) | 0;
  return (h >>> 0).toString(36) + ':' + str.length;
}

/* ───────────── colours ───────────── */

export function parseColor(v, fallback) {
  if (v === null || v === 'transparent' || v === 'none') return [0, 0, 0, 0];
  if (Array.isArray(v) && v.length >= 3) return [v[0] | 0, v[1] | 0, v[2] | 0, v[3] == null ? 255 : v[3] | 0];
  let s = String(v == null ? '' : v).trim().replace(/^#/, '');
  if (/^[0-9a-f]{3,4}$/i.test(s)) s = s.split('').map((c) => c + c).join('');
  if (!/^[0-9a-f]{6}([0-9a-f]{2})?$/i.test(s)) {
    if (fallback !== undefined) return fallback;
    throw new Error(`Not a colour: ${v} (use #RRGGBB or #RRGGBBAA)`);
  }
  const n = parseInt(s.slice(0, 6), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255, s.length === 8 ? parseInt(s.slice(6), 16) : 255];
}
export function toHex(c, withAlpha) {
  const s = '#' + [c[0], c[1], c[2]].map((v) => (v | 0).toString(16).padStart(2, '0')).join('');
  return withAlpha && c[3] < 255 ? s + (c[3] | 0).toString(16).padStart(2, '0') : s;
}
export function rgbToHsl(r, g, b) {
  r /= 255; g /= 255; b /= 255;
  const mx = Math.max(r, g, b), mn = Math.min(r, g, b);
  let h = 0, s = 0;
  const l = (mx + mn) / 2;
  if (mx !== mn) {
    const d = mx - mn;
    s = l > 0.5 ? d / (2 - mx - mn) : d / (mx + mn);
    if (mx === r) h = (g - b) / d + (g < b ? 6 : 0);
    else if (mx === g) h = (b - r) / d + 2;
    else h = (r - g) / d + 4;
    h /= 6;
  }
  return [h, s, l];
}
export function hslToRgb(h, s, l) {
  if (s === 0) { const v = Math.round(l * 255); return [v, v, v]; }
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
  const f = (t) => {
    if (t < 0) t += 1; if (t > 1) t -= 1;
    if (t < 1 / 6) return p + (q - p) * 6 * t;
    if (t < 1 / 2) return q;
    if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
    return p;
  };
  return [Math.round(f(h + 1 / 3) * 255), Math.round(f(h) * 255), Math.round(f(h - 1 / 3) * 255)];
}
export function shadeColor(c, k) {
  const [h, s, l] = rgbToHsl(c[0], c[1], c[2]);
  const rgb = hslToRgb(h, s, Math.max(0, Math.min(1, l + k)));
  return [rgb[0], rgb[1], rgb[2], c[3]];
}
const lum = (c) => {
  const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; };
  return 0.2126 * f(c[0]) + 0.7152 * f(c[1]) + 0.0722 * f(c[2]);
};
/** a hue-shifted ramp: shadows lean to blue, highlights to yellow (Pixel Studio "Make shades") */
export function makeRamp(base, count = 7, hueShift = true) {
  const c = parseColor(base);
  const n = Math.max(3, Math.min(9, Math.round(count) || 7));
  const [h, s, l] = rgbToHsl(c[0], c[1], c[2]);
  const toward = (from, to, k) => { let d = to - from; if (d > 0.5) d -= 1; if (d < -0.5) d += 1; return (from + d * k + 1) % 1; };
  const mid = (n - 1) / 2, out = [];
  for (let i = 0; i < n; i++) {
    const k = (i - mid) * (3 / mid);
    const hh = !hueShift ? h : k < 0 ? toward(h, 0.66, -k * 0.06) : k > 0 ? toward(h, 0.15, k * 0.06) : h;
    const ss = Math.max(0, Math.min(1, s + (k < 0 ? -k * 0.04 : -k * 0.05)));
    const ll = Math.max(0.03, Math.min(0.97, l + k * 0.11));
    out.push(toHex(hslToRgb(hh, ss, ll)));
  }
  return out;
}

export const PALETTES = {
  studio: ['#000000', '#1a1a1f', '#34353b', '#55565e', '#7e7f88', '#a9aab2', '#d4d5da', '#ffffff',
    '#3b1e22', '#7d2b2b', '#c23b35', '#ec6d55', '#f4ab8a', '#6e4423', '#b8712f', '#eeb44a',
    '#f6e06c', '#a4c64a', '#5a9e3a', '#2e6a32', '#1d4639', '#2a8a86', '#5ccdc4', '#28568f',
    '#3d8cdc', '#9bcdfb', '#34295f', '#6648a8', '#a27ade', '#a9387f', '#ec88bc', '#5e4033'],
  greys: ['#000000', '#0f0f12', '#1c1d21', '#28292e', '#35363c', '#43444a', '#52535a', '#62636a',
    '#73747b', '#85868d', '#9899a0', '#acadb3', '#c0c1c6', '#d5d6da', '#eaebee', '#ffffff',
    '#3c8527', '#4c9e33', '#1d4d13', '#c33636', '#7a1f1f', '#e6b13c', '#3a8ee6', '#a46be0'],
  warm: ['#1b0f0c', '#3a1a12', '#5c2418', '#86311c', '#b2441f', '#d9622a', '#f08a3c', '#f8b25c',
    '#fbd785', '#fff2c4', '#2a1424', '#55203a', '#87304a', '#bb4a58', '#e2756e', '#f6a99a'],
  cool: ['#0b1020', '#131d3b', '#1b2e5c', '#22447f', '#2a5da3', '#3a7cc4', '#58a0dd', '#82c3ef',
    '#b4e1f8', '#e6f7ff', '#0d2622', '#12423a', '#196354', '#2a8a6e', '#4bb08a', '#86d6ab'],
};

/* ───────────── font (same 3x5 glyphs as Pixel Studio) ───────────── */

const FONT = {
  A: '.X.|X.X|XXX|X.X|X.X', B: 'XX.|X.X|XX.|X.X|XX.', C: '.XX|X..|X..|X..|.XX', D: 'XX.|X.X|X.X|X.X|XX.',
  E: 'XXX|X..|XX.|X..|XXX', F: 'XXX|X..|XX.|X..|X..', G: '.XX|X..|X.X|X.X|.XX', H: 'X.X|X.X|XXX|X.X|X.X',
  I: 'XXX|.X.|.X.|.X.|XXX', J: '..X|..X|..X|X.X|.X.', K: 'X.X|X.X|XX.|X.X|X.X', L: 'X..|X..|X..|X..|XXX',
  M: 'X.X|XXX|XXX|X.X|X.X', N: 'XX.|X.X|X.X|X.X|X.X', O: '.X.|X.X|X.X|X.X|.X.', P: 'XX.|X.X|XX.|X..|X..',
  Q: '.X.|X.X|X.X|XX.|.XX', R: 'XX.|X.X|XX.|X.X|X.X', S: '.XX|X..|.X.|..X|XX.', T: 'XXX|.X.|.X.|.X.|.X.',
  U: 'X.X|X.X|X.X|X.X|XXX', V: 'X.X|X.X|X.X|X.X|.X.', W: 'X.X|X.X|XXX|XXX|X.X', X: 'X.X|X.X|.X.|X.X|X.X',
  Y: 'X.X|X.X|.X.|.X.|.X.', Z: 'XXX|..X|.X.|X..|XXX',
  0: 'XXX|X.X|X.X|X.X|XXX', 1: '.X.|XX.|.X.|.X.|XXX', 2: 'XX.|..X|.X.|X..|XXX', 3: 'XX.|..X|.X.|..X|XX.',
  4: 'X.X|X.X|XXX|..X|..X', 5: 'XXX|X..|XX.|..X|XX.', 6: '.XX|X..|XXX|X.X|XXX', 7: 'XXX|..X|.X.|.X.|.X.',
  8: 'XXX|X.X|XXX|X.X|XXX', 9: 'XXX|X.X|XXX|..X|XX.',
  '.': '...|...|...|...|.X.', ',': '...|...|...|.X.|X..', ':': '...|.X.|...|.X.|...', '!': '.X.|.X.|.X.|...|.X.',
  '?': 'XX.|..X|.X.|...|.X.', '-': '...|...|XXX|...|...', '+': '...|.X.|XXX|.X.|...', '/': '..X|..X|.X.|X..|X..',
  '%': 'X.X|..X|.X.|X..|X.X', '(': '.X.|X..|X..|X..|.X.', ')': '.X.|..X|..X|..X|.X.', "'": '.X.|.X.|...|...|...',
  '#': 'X.X|XXX|X.X|XXX|X.X', '*': 'X.X|.X.|XXX|.X.|X.X', '=': '...|XXX|...|XXX|...', '<': '..X|.X.|X..|.X.|..X',
  '>': 'X..|.X.|..X|.X.|X..', _: '...|...|...|...|XXX', '"': 'X.X|X.X|...|...|...',
};
export function textPixels(str, scale = 1, bold = false) {
  scale = Math.max(1, Math.min(4, Math.round(scale) || 1));
  const pts = [];
  let cx = 0;
  for (const ch of String(str || '').toUpperCase()) {
    if (ch === ' ') { cx += 3 * scale; continue; }
    const g = (FONT[ch] || FONT['?']).split('|');
    let c0 = 3, c1 = -1;
    g.forEach((row) => { for (let i = 0; i < 3; i++) if (row[i] === 'X') { c0 = Math.min(c0, i); c1 = Math.max(c1, i); } });
    g.forEach((row, y) => {
      for (let i = c0; i <= c1; i++) {
        if (row[i] !== 'X') continue;
        for (let sy = 0; sy < scale; sy++) for (let sx = 0; sx < scale + (bold ? 1 : 0); sx++) pts.push([cx + (i - c0) * scale + sx, y * scale + sy]);
      }
    });
    cx += (c1 - c0 + 1) * scale + (bold ? 1 : 0) + scale;
  }
  return { pts, w: Math.max(0, cx - scale), h: 5 * scale };
}

/* ───────────── starters (same as Pixel Studio) ───────────── */

function painter(w, h) {
  const cel = new Uint8ClampedArray(w * h * 4);
  const set = (x, y, c) => {
    if (x < 0 || y < 0 || x >= w || y >= h || !c) return;
    const i = (y * w + x) * 4;
    cel[i] = c[0]; cel[i + 1] = c[1]; cel[i + 2] = c[2]; cel[i + 3] = c[3] == null ? 255 : c[3];
  };
  const rect = (x, y, rw, rh, c) => { for (let j = y; j < y + rh; j++) for (let i = x; i < x + rw; i++) set(i, j, c); };
  return { cel, set, rect, w, h };
}
function fromMask(rows, fill, edge, hi) {
  const h = rows.length, w = rows[0].length;
  const P = painter(w + 2, h + 2);
  const on = (x, y) => y >= 0 && y < h && x >= 0 && x < w && rows[y][x] !== '.';
  for (let y = -1; y <= h; y++) for (let x = -1; x <= w; x++) {
    if (on(x, y)) P.set(x + 1, y + 1, rows[y][x] === 'h' ? hi : fill);
    else if (on(x - 1, y) || on(x + 1, y) || on(x, y - 1) || on(x, y + 1)) P.set(x + 1, y + 1, edge);
  }
  return P;
}
export const STARTERS = {
  bar_fill: { label: 'Status bar fill 80x8 (the HUD cuts it into 16 steps)', make: (b) => {
    const P = painter(80, 8);
    P.rect(1, 0, 78, 8, shadeColor(b, -0.32)); P.rect(0, 1, 80, 6, shadeColor(b, -0.32));
    P.rect(1, 1, 78, 6, b); P.rect(1, 1, 78, 1, shadeColor(b, 0.18)); P.rect(1, 5, 78, 1, shadeColor(b, -0.12)); P.rect(2, 2, 76, 1, shadeColor(b, 0.08));
    return P;
  } },
  bar_track: { label: 'Bar track 84x12 (behind a bar fill)', make: () => {
    const P = painter(84, 12);
    P.rect(1, 0, 82, 12, [14, 14, 18, 255]); P.rect(0, 1, 84, 10, [14, 14, 18, 255]);
    P.rect(1, 1, 82, 10, [70, 71, 78, 255]); P.rect(2, 2, 80, 8, [36, 37, 42, 230]); P.rect(2, 2, 80, 1, [24, 24, 28, 230]);
    return P;
  } },
  heart: { label: 'Heart icon 11x10', make: (b) => fromMask(['.XX...XX.', 'XhhX.XXXX', 'XhXXXXXXX', 'XXXXXXXXX', '.XXXXXXX.', '..XXXXX..', '...XXX...', '....X....'], b, shadeColor(b, -0.38), shadeColor(b, 0.28)) },
  gem: { label: 'Gem icon 11x10', make: (b) => fromMask(['..XXXXX..', '.XhhXXXX.', 'XhhXXXXXX', 'XhXXXXXXX', '.XXXXXXX.', '..XXXXX..', '...XXX...', '....X....'], b, shadeColor(b, -0.38), shadeColor(b, 0.3)) },
  icon_frame: { label: 'Icon frame 22x22', make: (b) => {
    const P = painter(22, 22), out = [12, 12, 16, 255];
    P.rect(2, 0, 18, 22, out); P.rect(0, 2, 22, 18, out); P.rect(1, 1, 20, 20, out);
    P.rect(2, 1, 18, 20, shadeColor(b, -0.05)); P.rect(1, 2, 20, 18, shadeColor(b, -0.05));
    P.rect(2, 1, 18, 1, shadeColor(b, 0.2)); P.rect(1, 2, 1, 18, shadeColor(b, 0.2)); P.rect(3, 3, 16, 16, [28, 29, 34, 220]);
    return P;
  } },
  crosshair: { label: 'Crosshair 15x15', make: () => {
    const P = painter(15, 15), dark = [0, 0, 0, 160], white = [255, 255, 255, 255];
    P.rect(6, 1, 3, 13, dark); P.rect(1, 6, 13, 3, dark);
    P.rect(7, 2, 1, 4, white); P.rect(7, 9, 1, 4, white); P.rect(2, 7, 4, 1, white); P.rect(9, 7, 4, 1, white);
    return P;
  } },
  panel: { label: 'Panel 64x40', make: () => {
    const P = painter(64, 40);
    P.rect(1, 0, 62, 40, [13, 13, 16, 255]); P.rect(0, 1, 64, 38, [13, 13, 16, 255]);
    P.rect(1, 1, 62, 38, [26, 27, 31, 255]); P.rect(1, 1, 61, 37, [92, 93, 100, 255]); P.rect(2, 2, 60, 36, [52, 53, 59, 245]);
    return P;
  } },
  button: { label: 'Button 48x16', make: (b) => {
    const P = painter(48, 16);
    P.rect(1, 0, 46, 16, [12, 12, 15, 255]); P.rect(0, 1, 48, 14, [12, 12, 15, 255]);
    P.rect(1, 1, 46, 14, shadeColor(b, -0.22)); P.rect(1, 1, 46, 11, b); P.rect(1, 1, 46, 1, shadeColor(b, 0.2)); P.rect(1, 2, 1, 10, shadeColor(b, 0.12));
    return P;
  } },
  slot: { label: 'Item slot 18x18', make: () => {
    const P = painter(18, 18);
    P.rect(0, 0, 18, 18, [120, 121, 128, 255]); P.rect(0, 0, 17, 17, [30, 31, 35, 255]); P.rect(1, 1, 16, 16, [62, 63, 70, 255]);
    return P;
  } },
};

/* ───────────── canvases ───────────── */

const canvases = new Map();
let nextId = 1;

const blank = (w, h) => new Uint8ClampedArray(w * h * 4);
const clampSize = (v, d) => Math.max(1, Math.min(MAX_SIZE, Math.round(Number(v)) || d));

export function listCanvases() {
  return [...canvases.values()].map((c) => ({ canvas_id: c.id, name: c.name, w: c.w, h: c.h, layers: c.layers.length, frames: c.frames.length, fps: c.fps }));
}
export function getCanvas(id) {
  const c = canvases.get(String(id));
  if (!c) throw new Error(`Pixel canvas not found: ${id} (pixel_canvas action "list" shows them)`);
  return c;
}
export function deleteCanvas(id) { getCanvas(id); canvases.delete(String(id)); }

function register(c) {
  c.id = 'px' + nextId++;
  canvases.set(c.id, c);
  return c;
}
/** opts: { name, w, h, fps, background, starter, starter_color, rgba: {w,h,data} | frames: [{w,h,data}], doc } */
export function createCanvas(opts = {}) {
  let c;
  if (opts.doc) c = canvasFromDoc(opts.doc);
  else if (opts.frames && opts.frames.length) {
    const f0 = opts.frames[0];
    const w = Math.min(MAX_SIZE, f0.w), h = Math.min(MAX_SIZE, f0.h);
    c = { w, h, fps: 8, layers: [{ name: 'Layer 1', visible: true, opacity: 100, lock: false }], frames: opts.frames.slice(0, MAX_FRAMES).map((im) => [cropTo(im, w, h)]) };
  } else if (opts.starter) {
    const st = STARTERS[opts.starter];
    if (!st) throw new Error(`Unknown starter "${opts.starter}" (${Object.keys(STARTERS).join(', ')})`);
    const P = st.make(parseColor(opts.starter_color || '#5c9e3a'));
    c = { w: P.w, h: P.h, fps: 8, layers: [{ name: 'Layer 1', visible: true, opacity: 100, lock: false }], frames: [[P.cel]] };
  } else {
    const w = clampSize(opts.w, 32), h = clampSize(opts.h, 32);
    c = { w, h, fps: 8, layers: [{ name: 'Layer 1', visible: true, opacity: 100, lock: false }], frames: [[blank(w, h)]] };
  }
  c.name = String(opts.name || opts.starter || 'pixel_art');
  if (opts.fps) c.fps = Math.max(1, Math.min(30, Math.round(opts.fps)));
  c.sel = null;
  if (opts.background) {
    const bg = parseColor(opts.background);
    const L = { name: 'Background', visible: true, opacity: 100, lock: false };
    c.layers.unshift(L);
    c.frames.forEach((fr) => { const cel = blank(c.w, c.h); for (let i = 0; i < cel.length; i += 4) cel.set(bg, i); fr.unshift(cel); });
  }
  return register(c);
}
export function duplicateCanvas(id, name) {
  const s = getCanvas(id);
  return register({ name: name || s.name + '_copy', w: s.w, h: s.h, fps: s.fps, sel: null, layers: s.layers.map((l) => ({ ...l })), frames: s.frames.map((fr) => fr.map((x) => x.slice())) });
}
function cropTo(im, w, h) {
  const out = blank(w, h);
  for (let y = 0; y < Math.min(h, im.h); y++) for (let x = 0; x < Math.min(w, im.w); x++) {
    const si = (y * im.w + x) * 4, di = (y * w + x) * 4;
    out[di] = im.data[si]; out[di + 1] = im.data[si + 1]; out[di + 2] = im.data[si + 2]; out[di + 3] = im.data[si + 3];
  }
  return out;
}
/** Pixel Studio's saved layers (pixelDoc v1) → canvas */
export function canvasFromDoc(doc) {
  if (!doc || doc.v !== 1 || !Array.isArray(doc.layers) || !Array.isArray(doc.frames)) throw new Error('Not a Pixel Studio layer document');
  const w = clampSize(doc.w, 32), h = clampSize(doc.h, 32);
  return {
    w, h, fps: doc.fps || 8,
    layers: doc.layers.map((L) => ({ name: String(L.name || 'Layer'), visible: L.visible !== false, opacity: Math.max(0, Math.min(100, Number(L.opacity) || 100)), lock: !!L.lock })),
    frames: doc.frames.map((fr) => doc.layers.map((_, l) => (fr[l] ? cropTo(dataUrlToRgba(fr[l]), w, h) : blank(w, h)))),
  };
}

function blendInto(out, src, op) {
  for (let i = 0; i < out.length; i += 4) {
    const sa = (src[i + 3] * op) / 255;
    if (sa <= 0) continue;
    const da = out[i + 3] / 255;
    if (da === 0 || sa >= 1) { out[i] = src[i]; out[i + 1] = src[i + 1]; out[i + 2] = src[i + 2]; out[i + 3] = Math.round(sa * 255); continue; }
    const k = da * (1 - sa), oa = sa + k;
    out[i] = (src[i] * sa + out[i] * k) / oa;
    out[i + 1] = (src[i + 1] * sa + out[i + 1] * k) / oa;
    out[i + 2] = (src[i + 2] * sa + out[i + 2] * k) / oa;
    out[i + 3] = Math.round(oa * 255);
  }
}
export function composite(c, f = 0) {
  const out = blank(c.w, c.h);
  c.layers.forEach((L, l) => { if (L.visible && L.opacity > 0) blendInto(out, c.frames[f][l], L.opacity / 100); });
  return out;
}
const isEmpty = (cel) => { for (let i = 3; i < cel.length; i += 4) if (cel[i]) return false; return true; };

/** flattened frames + Pixel Studio's layer document (only when there is more than one layer) */
export function toStudioResult(c) {
  const frames = c.frames.map((_, f) => rgbaToDataUrl(composite(c, f), c.w, c.h));
  const out = { name: c.name, w: c.w, h: c.h, data: frames[0], frames, fps: c.fps, doc: null };
  if (c.layers.length > 1) {
    out.doc = {
      v: 1, w: c.w, h: c.h, fps: c.fps, hash: hashStr(frames[0]),
      layers: c.layers.map((L) => ({ name: L.name, visible: L.visible, opacity: L.opacity, lock: !!L.lock })),
      frames: c.frames.map((fr) => fr.map((cel) => (isEmpty(cel) ? '' : rgbaToDataUrl(cel, c.w, c.h)))),
    };
  }
  return out;
}
/** a bigger copy for looking at (nearest neighbour, on a checkerboard so see-through shows) */
export function previewPng(c, opts = {}) {
  const f = Math.max(0, Math.min(c.frames.length - 1, opts.frame | 0));
  const target = Math.max(32, Math.min(512, Number(opts.size) || 256));
  const k = Math.max(1, Math.min(16, Math.floor(target / Math.max(c.w, c.h))));
  const src = composite(c, f);
  const W = c.w * k, H = c.h * k, out = Buffer.alloc(W * H * 4);
  const cs = Math.max(2, Math.min(8, k * 2));
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const si = (Math.floor(y / k) * c.w + Math.floor(x / k)) * 4, di = (y * W + x) * 4;
    const chk = ((Math.floor(x / cs) + Math.floor(y / cs)) & 1) ? 58 : 46;
    const a = src[si + 3] / 255;
    out[di] = Math.round(src[si] * a + chk * (1 - a));
    out[di + 1] = Math.round(src[si + 1] * a + (chk + 1) * (1 - a));
    out[di + 2] = Math.round(src[si + 2] * a + (chk + 5) * (1 - a));
    out[di + 3] = 255;
  }
  return { png: encodeRgbaPng(out, W, H), scale: k, w: W, h: H };
}
/** the 16 fill steps of a HUD status bar, like the app's sliceBarTexture */
export function sliceBar(c, direction = 'left') {
  const src = composite(c, 0), { w, h } = c, out = [];
  const vertical = direction === 'top' || direction === 'bottom';
  for (let i = 1; i <= 16; i++) {
    const cel = blank(w, h);
    if (vertical) {
      const sh = Math.max(1, Math.round((i / 16) * h)), y0 = direction === 'bottom' ? h - sh : 0;
      for (let y = y0; y < y0 + sh; y++) cel.set(src.subarray(y * w * 4, (y + 1) * w * 4), y * w * 4);
    } else {
      const sw = Math.max(1, Math.round((i / 16) * w));
      const x0 = direction === 'right' ? w - sw : direction === 'center' ? Math.floor((w - sw) / 2) : 0;
      for (let y = 0; y < h; y++) cel.set(src.subarray((y * w + x0) * 4, (y * w + x0 + sw) * 4), (y * w + x0) * 4);
    }
    out.push(rgbaToDataUrl(cel, w, h));
  }
  return out;
}

/* ───────────── drawing ───────────── */

function linePts(x0, y0, x1, y1) {
  const pts = [];
  const dx = Math.abs(x1 - x0), dy = -Math.abs(y1 - y0), sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1;
  let err = dx + dy;
  for (let guard = 0; guard < 4096; guard++) {
    pts.push([x0, y0]);
    if (x0 === x1 && y0 === y1) break;
    const e2 = 2 * err;
    if (e2 >= dy) { err += dy; x0 += sx; }
    if (e2 <= dx) { err += dx; y0 += sy; }
  }
  return pts;
}
const SLOPES = [[1, 0], [3, 1], [2, 1], [1, 1], [1, 2], [1, 3], [0, 1]];
/** a pixel-art line: the nearest clean slope (flat, 1:3, 1:2, 1:1 ...) with every step the same length */
export function cleanLine(x0, y0, x1, y1) {
  const dx = x1 - x0, dy = y1 - y0;
  const ang = Math.atan2(Math.abs(dy), Math.abs(dx));
  let best = SLOPES[0], bd = 9;
  for (const s of SLOPES) { const d = Math.abs(Math.atan2(s[1], s[0]) - ang); if (d < bd) { bd = d; best = s; } }
  const [sx, sy] = best, gx = Math.sign(dx) || 1, gy = Math.sign(dy) || 1;
  if (!sx || !sy) return linePts(x0, y0, sx ? x1 : x0, sy ? y1 : y0);
  const n = Math.max(1, Math.round(Math.max(Math.abs(dx) / sx, Math.abs(dy) / sy)) + 1);
  const pts = [];
  for (let k = 0; k < n; k++) {
    if (sx >= sy) for (let i = 0; i < sx; i++) pts.push([x0 + gx * (k * sx + i), y0 + gy * k]);
    else for (let i = 0; i < sy; i++) pts.push([x0 + gx * k, y0 + gy * (k * sy + i)]);
  }
  return pts;
}
function roundBox(ax, ay, bx, by, r) {
  r = Math.max(0, Math.min(r, Math.floor((bx - ax + 1) / 2), Math.floor((by - ay + 1) / 2)));
  return (x, y) => {
    if (x < ax || x > bx || y < ay || y > by) return false;
    if (!r) return true;
    const cx = x < ax + r ? ax + r : x > bx - r ? bx - r : null;
    const cy = y < ay + r ? ay + r : y > by - r ? by - r : null;
    if (cx === null || cy === null) return true;
    return (x - cx) ** 2 + (y - cy) ** 2 <= r * r + r * 0.6;
  };
}
function region(ax, ay, bx, by, test, filled) {
  const pts = [];
  for (let y = ay; y <= by; y++) for (let x = ax; x <= bx; x++) {
    if (!test(x, y)) continue;
    if (filled || !test(x - 1, y) || !test(x + 1, y) || !test(x, y - 1) || !test(x, y + 1)) pts.push([x, y]);
  }
  return pts;
}
function ellipseTest(ax, ay, bx, by) {
  const rx = (bx - ax + 1) / 2, ry = (by - ay + 1) / 2, cx = ax + rx, cy = ay + ry;
  return (x, y) => x >= ax && x <= bx && y >= ay && y <= by && ((x + 0.5 - cx) / rx) ** 2 + ((y + 0.5 - cy) / ry) ** 2 <= 1.0001;
}
const BAYER4 = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5];

function selHas(s, x, y) {
  if (x < s.x || y < s.y || x >= s.x + s.w || y >= s.y + s.h) return false;
  return !s.mask || s.mask[(y - s.y) * s.w + (x - s.x)] === 1;
}
function maskSel(full, w, h) {
  let x0 = w, y0 = h, x1 = -1, y1 = -1;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if (full[y * w + x]) { x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y); }
  if (x1 < 0) return null;
  const s = { x: x0, y: y0, w: x1 - x0 + 1, h: y1 - y0 + 1, mask: new Uint8Array((x1 - x0 + 1) * (y1 - y0 + 1)) };
  for (let y = y0; y <= y1; y++) for (let x = x0; x <= x1; x++) s.mask[(y - y0) * s.w + (x - x0)] = full[y * w + x];
  return s;
}
function sameColour(cel, w, h, x, y, contiguous) {
  const out = new Uint8Array(w * h);
  const i0 = (y * w + x) * 4, t = [cel[i0], cel[i0 + 1], cel[i0 + 2], cel[i0 + 3]];
  const same = (i) => (t[3] === 0 ? cel[i + 3] === 0 : cel[i] === t[0] && cel[i + 1] === t[1] && cel[i + 2] === t[2] && cel[i + 3] === t[3]);
  if (!contiguous) { for (let k = 0; k < w * h; k++) if (same(k * 4)) out[k] = 1; return out; }
  const seen = new Uint8Array(w * h), stack = [x, y];
  while (stack.length) {
    const yy = stack.pop(), xx = stack.pop();
    if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
    const k = yy * w + xx;
    if (seen[k]) continue;
    seen[k] = 1;
    if (!same(k * 4)) continue;
    out[k] = 1;
    stack.push(xx + 1, yy, xx - 1, yy, xx, yy + 1, xx, yy - 1);
  }
  return out;
}

function resolveLayer(c, v) {
  if (v == null) return c.layers.length - 1;
  if (typeof v === 'number' || /^\d+$/.test(String(v))) {
    const n = Number(v);
    if (n < 0 || n >= c.layers.length) throw new Error(`Layer ${n} does not exist (0..${c.layers.length - 1}, 0 = bottom)`);
    return n;
  }
  const i = c.layers.findIndex((L) => L.name.toLowerCase() === String(v).toLowerCase());
  if (i < 0) throw new Error(`No layer named "${v}" (${c.layers.map((L) => L.name).join(', ')})`);
  return i;
}
function resolveFrame(c, v) {
  const n = v == null ? 0 : Number(v);
  if (!(n >= 0 && n < c.frames.length)) throw new Error(`Frame ${v} does not exist (0..${c.frames.length - 1})`);
  return n;
}
function transform(c, nw, nh, map) {
  const w = c.w;
  c.frames = c.frames.map((fr) => fr.map((cel) => {
    const out = blank(nw, nh);
    for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
      const s = map(x, y);
      if (!s) continue;
      const si = (s[1] * w + s[0]) * 4, di = (y * nw + x) * 4;
      out[di] = cel[si]; out[di + 1] = cel[si + 1]; out[di + 2] = cel[si + 2]; out[di + 3] = cel[si + 3];
    }
    return out;
  }));
  c.w = nw; c.h = nh; c.sel = null;
}
export function resizeCanvas(c, nw, nh, anchor = 'top_left') {
  nw = clampSize(nw, c.w); nh = clampSize(nh, c.h);
  const A = { top_left: [0, 0], top: [0.5, 0], top_right: [1, 0], left: [0, 0.5], center: [0.5, 0.5], right: [1, 0.5], bottom_left: [0, 1], bottom: [0.5, 1], bottom_right: [1, 1] }[anchor] || [0, 0];
  const { w, h } = c, dx = Math.round((nw - w) * A[0]), dy = Math.round((nh - h) * A[1]);
  transform(c, nw, nh, (x, y) => { const sx = x - dx, sy = y - dy; return sx >= 0 && sy >= 0 && sx < w && sy < h ? [sx, sy] : null; });
}
export function scaleCanvas(c, k) {
  const { w, h } = c, nw = Math.round(w * k), nh = Math.round(h * k);
  if (nw < 1 || nh < 1 || nw > MAX_SIZE || nh > MAX_SIZE) throw new Error(`Scale ${k} would make ${nw}x${nh} (1..${MAX_SIZE})`);
  transform(c, nw, nh, (x, y) => [Math.min(w - 1, Math.floor(x / k)), Math.min(h - 1, Math.floor(y / k))]);
}

/**
 * Runs drawing operations on a canvas. Every op may set: layer, frame, color, color2,
 * pattern ("dither"), size (1..8), round, mirror_x, mirror_y. Returns a log.
 */
export function applyOps(c, ops, defaults = {}) {
  if (!Array.isArray(ops) || !ops.length) throw new Error('ops must be a non-empty array');
  const log = [];
  for (const [n, raw] of ops.entries()) {
    const o = { ...defaults, ...raw };
    try {
      log.push(applyOne(c, o) || o.op);
    } catch (err) {
      throw new Error(`ops[${n}] (${o.op}): ${err.message}`);
    }
  }
  return log;
}

function applyOne(c, o) {
  const op = String(o.op || '').toLowerCase();
  const { w, h } = c;
  // whole-canvas operations
  if (op === 'flip' && !c.sel) {
    const ax = o.axis === 'y' || o.axis === 'vertical' ? 'y' : 'x';
    transform(c, w, h, (x, y) => (ax === 'x' ? [w - 1 - x, y] : [x, h - 1 - y]));
    return `flip ${ax}`;
  }
  if (op === 'rotate') {
    const cw = o.dir !== 'ccw' && o.direction !== 'ccw';
    transform(c, h, w, cw ? (x, y) => [y, h - 1 - x] : (x, y) => [w - 1 - y, x]);
    return `rotate ${cw ? 'cw' : 'ccw'}`;
  }
  if (op === 'offset') {
    const dx = o.dx == null ? Math.floor(w / 2) : Math.round(o.dx), dy = o.dy == null ? Math.floor(h / 2) : Math.round(o.dy);
    transform(c, w, h, (x, y) => [(((x - dx) % w) + w) % w, (((y - dy) % h) + h) % h]);
    return `offset ${dx},${dy} (wrapped)`;
  }
  if (op === 'select') return select(c, o);

  const l = resolveLayer(c, o.layer), f = resolveFrame(c, o.frame);
  const L = c.layers[l], cel = c.frames[f][l];
  const lock = !!L.lock;
  const col = o.color != null ? parseColor(o.color) : [255, 255, 255, 255];
  const alt = o.color2 != null ? parseColor(o.color2) : null;
  const dith = o.pattern === 'dither' && alt;
  const size = Math.max(1, Math.min(8, Math.round(o.size) || 1));
  const inside = (x, y) => x >= 0 && y >= 0 && x < w && y < h && (!c.sel || selHas(c.sel, x, y));
  const put = (x, y, cc) => {
    if (!inside(x, y)) return;
    const i = (y * w + x) * 4;
    if (lock) { if (!cel[i + 3]) return; cel[i] = cc[0]; cel[i + 1] = cc[1]; cel[i + 2] = cc[2]; return; }
    cel[i] = cc[0]; cel[i + 1] = cc[1]; cel[i + 2] = cc[2]; cel[i + 3] = cc[3];
  };
  const colourAt = (x, y, base = col) => (dith && ((x + y) & 1) ? alt : base);
  const brush = (pts, sz = size) => {
    const out = [], seen = new Set(), off = Math.floor((sz - 1) / 2), cc = (sz - 1) / 2, rr = (sz / 2) ** 2 * 0.8;
    const add = (x, y) => { if (x < 0 || y < 0 || x >= w || y >= h) return; const k = y * w + x; if (!seen.has(k)) { seen.add(k); out.push([x, y]); } };
    for (const [px, py] of pts) {
      for (let j = 0; j < sz; j++) for (let i = 0; i < sz; i++) {
        if (o.round && sz >= 3 && (i - cc) ** 2 + (j - cc) ** 2 > rr) continue;
        const x = px - off + i, y = py - off + j;
        add(x, y);
        if (o.mirror_x) add(w - 1 - x, y);
        if (o.mirror_y) add(x, h - 1 - y);
        if (o.mirror_x && o.mirror_y) add(w - 1 - x, h - 1 - y);
      }
    }
    return out;
  };
  const plot = (pts) => { for (const [x, y] of pts) put(x, y, colourAt(x, y)); return pts.length; };
  const pt = (v, name) => {
    if (!Array.isArray(v) || v.length < 2) throw new Error(`${name} must be [x, y]`);
    return [Math.round(v[0]), Math.round(v[1])];
  };
  const box = () => {
    const x = Math.round(o.x || 0), y = Math.round(o.y || 0);
    const bw = Math.max(1, Math.round(o.w || 1)), bh = Math.max(1, Math.round(o.h || 1));
    return [x, y, x + bw - 1, y + bh - 1];
  };

  switch (op) {
    case 'pixels':
    case 'pixel': {
      const pts = (o.points || (o.x != null ? [[o.x, o.y]] : [])).map((p) => pt(p, 'points[]'));
      return `pixels ${plot(brush(pts))}`;
    }
    case 'pencil':
    case 'path': {
      const path = (o.points || []).map((p) => pt(p, 'points[]'));
      if (!path.length) throw new Error('points: [[x, y], ...] is required');
      let line = [];
      for (let i = 0; i < path.length; i++) {
        const seg = i ? linePts(path[i - 1][0], path[i - 1][1], path[i][0], path[i][1]).slice(1) : [path[0]];
        line = line.concat(seg);
      }
      // pixel-perfect (default for 1 px): drop the middle pixel of every L-shaped corner
      if (size === 1 && o.pixel_perfect !== false) {
        const pp = [];
        for (const p of line) {
          pp.push(p);
          const n = pp.length;
          if (n >= 3) {
            const a = pp[n - 3], b = pp[n - 2], e = pp[n - 1];
            if (Math.abs(a[0] - e[0]) === 1 && Math.abs(a[1] - e[1]) === 1 && ((b[0] === a[0] && b[1] === e[1]) || (b[1] === a[1] && b[0] === e[0]))) pp.splice(n - 2, 1);
          }
        }
        line = pp;
      }
      return `pencil ${plot(brush(line))} px`;
    }
    case 'line': {
      const [x0, y0] = pt(o.from, 'from'), [x1, y1] = pt(o.to, 'to');
      const pts = o.clean ? cleanLine(x0, y0, x1, y1) : linePts(x0, y0, x1, y1);
      return `line ${plot(brush(pts))} px${o.clean ? ' (clean steps)' : ''}`;
    }
    case 'rect': {
      const [ax, ay, bx, by] = box();
      const pts = region(ax, ay, bx, by, roundBox(ax, ay, bx, by, Math.round(o.radius || 0)), !!o.filled);
      return `rect ${plot(o.filled ? brush(pts, 1) : brush(pts))} px`;
    }
    case 'ellipse':
    case 'circle': {
      let ax, ay, bx, by;
      if (o.cx != null) { const r = Math.max(0, Math.round(o.r || 1)); ax = Math.round(o.cx) - r; ay = Math.round(o.cy) - r; bx = Math.round(o.cx) + r; by = Math.round(o.cy) + r; }
      else [ax, ay, bx, by] = box();
      const pts = region(ax, ay, bx, by, ellipseTest(ax, ay, bx, by), !!o.filled);
      return `ellipse ${plot(o.filled ? brush(pts, 1) : brush(pts))} px`;
    }
    case 'fill': {
      const [x, y] = pt([o.x, o.y], 'x, y');
      if (x < 0 || y < 0 || x >= w || y >= h) throw new Error('fill point is outside the picture');
      const seeds = [[x, y]];
      if (o.mirror_x) seeds.push([w - 1 - x, y]);
      if (o.mirror_y) seeds.push([x, h - 1 - y]);
      let n = 0;
      for (const [sx, sy] of seeds) {
        const area = sameColour(cel, w, h, sx, sy, o.contiguous !== false);
        for (let k = 0; k < area.length; k++) if (area[k]) { const px = k % w, py = (k / w) | 0; put(px, py, colourAt(px, py)); n++; }
      }
      return `fill ${n} px`;
    }
    case 'gradient': {
      const [x0, y0] = pt(o.from, 'from'), [x1, y1] = pt(o.to, 'to');
      const a = col, b = alt || [0, 0, 0, 255];
      const vx = x1 - x0, vy = y1 - y0, len2 = vx * vx + vy * vy;
      const mode = ['steps', 'dither', 'smooth'].includes(o.mode) ? o.mode : 'steps';
      const N = Math.max(2, Math.min(12, Math.round(o.steps) || 4));
      let n = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        if (!inside(x, y)) continue;
        const i = (y * w + x) * 4;
        if (lock && !cel[i + 3]) continue;
        if (o.only_drawn && !cel[i + 3]) continue;
        let t = len2 ? ((x - x0) * vx + (y - y0) * vy) / len2 : 0;
        t = Math.max(0, Math.min(1, t));
        let cc;
        if (mode === 'dither') cc = t > (BAYER4[(y & 3) * 4 + (x & 3)] + 0.5) / 16 ? b : a;
        else {
          if (mode === 'steps') t = Math.min(N - 1, Math.floor(t * N)) / (N - 1);
          cc = [0, 1, 2, 3].map((k) => Math.round(a[k] + (b[k] - a[k]) * t));
        }
        put(x, y, cc); n++;
      }
      return `gradient ${mode}${mode === 'steps' ? ' ' + N : ''} on ${n} px`;
    }
    case 'text': {
      const t = textPixels(o.text, o.scale || 1, !!o.bold);
      const x0 = Math.round(o.x || 0), y0 = Math.round(o.y || 0);
      const pts = t.pts.map(([px, py]) => [px + x0, py + y0]);
      if (o.outline) {
        const set = new Set(pts.map(([px, py]) => px + ',' + py)), ring = new Set();
        for (const [px, py] of pts) for (let j = -1; j <= 1; j++) for (let i = -1; i <= 1; i++) { const k = (px + i) + ',' + (py + j); if (!set.has(k)) ring.add(k); }
        const oc = alt || [16, 16, 20, 255];
        for (const k of ring) { const [px, py] = k.split(',').map(Number); put(px, py, oc); }
      }
      for (const [px, py] of pts) put(px, py, col);
      return `text "${o.text}" ${t.w}x${t.h}${o.outline ? ' + outline' : ''}`;
    }
    case 'grid':
    case 'stamp': {
      const rows = Array.isArray(o.rows) ? o.rows : Array.isArray(o.grid) ? o.grid : null;
      if (!rows || !rows.length) throw new Error('rows: ["..ab..", ...] is required');
      const pal = {};
      for (const [k, v] of Object.entries(o.palette || {})) pal[k] = v == null ? null : parseColor(v);
      const k = Math.max(1, Math.min(16, Math.round(o.scale) || 1));
      const x0 = Math.round(o.x || 0), y0 = Math.round(o.y || 0);
      let n = 0;
      rows.forEach((row, ry) => {
        [...String(row)].forEach((ch, rx) => {
          if (ch === '.' || ch === ' ') { if (!(ch in pal)) return; }
          if (!(ch in pal)) throw new Error(`palette has no colour for "${ch}"`);
          const cc = pal[ch];
          for (let j = 0; j < k; j++) for (let i = 0; i < k; i++) {
            const gx = x0 + rx * k + i, gy = y0 + ry * k + j;
            const targets = [[gx, gy]];
            if (o.mirror_x) targets.push([w - 1 - gx, gy]);
            if (o.mirror_y) targets.push([gx, h - 1 - gy]);
            for (const [tx, ty] of targets) {
              if (cc === null) { if (inside(tx, ty)) { const ii = (ty * w + tx) * 4; cel[ii] = cel[ii + 1] = cel[ii + 2] = cel[ii + 3] = 0; } }
              else { put(tx, ty, cc); n++; }
            }
          }
        });
      });
      return `grid ${rows.length} rows, ${n} px`;
    }
    case 'erase':
    case 'clear': {
      let n = 0;
      const wipe = (x, y) => { if (!inside(x, y)) return; const i = (y * w + x) * 4; cel[i] = cel[i + 1] = cel[i + 2] = cel[i + 3] = 0; n++; };
      if (o.points) brush(o.points.map((p) => pt(p, 'points[]'))).forEach(([x, y]) => wipe(x, y));
      else if (o.w != null) { const [ax, ay, bx, by] = box(); for (let y = ay; y <= by; y++) for (let x = ax; x <= bx; x++) wipe(x, y); }
      else for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) wipe(x, y);
      return `erase ${n} px`;
    }
    case 'shade': {
      const k = o.amount == null ? 0.08 : Math.max(-0.5, Math.min(0.5, Number(o.amount)));
      let pts;
      if (o.points) pts = brush(o.points.map((p) => pt(p, 'points[]')));
      else if (o.w != null) { const [ax, ay, bx, by] = box(); pts = region(ax, ay, bx, by, () => true, true); }
      else pts = region(0, 0, w - 1, h - 1, () => true, true);
      let n = 0;
      for (const [x, y] of pts) {
        if (!inside(x, y)) continue;
        const i = (y * w + x) * 4;
        if (!cel[i + 3]) continue;
        const s = shadeColor([cel[i], cel[i + 1], cel[i + 2], cel[i + 3]], k);
        cel[i] = s[0]; cel[i + 1] = s[1]; cel[i + 2] = s[2]; n++;
      }
      return `shade ${k > 0 ? 'lighter' : 'darker'} ${n} px`;
    }
    case 'outline': {
      const before = cel.slice();
      const solid = (x, y) => x >= 0 && y >= 0 && x < w && y < h && before[(y * w + x) * 4 + 3] > 0;
      const oc = o.color != null ? col : alt || [16, 16, 20, 255];
      let n = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        if (solid(x, y) || !inside(x, y)) continue;
        const nb = [[x - 1, y], [x + 1, y], [x, y - 1], [x, y + 1]].concat(o.corners ? [[x - 1, y - 1], [x + 1, y - 1], [x - 1, y + 1], [x + 1, y + 1]] : []).find(([a, b]) => solid(a, b));
        if (!nb) continue;
        let cc = oc;
        if (o.selective) { const j = (nb[1] * w + nb[0]) * 4; cc = shadeColor([before[j], before[j + 1], before[j + 2], 255], -0.32); }
        const i = (y * w + x) * 4;
        cel[i] = cc[0]; cel[i + 1] = cc[1]; cel[i + 2] = cc[2]; cel[i + 3] = cc[3] || 255; n++;
      }
      return `outline${o.selective ? ' (selective)' : ''} ${n} px`;
    }
    case 'bevel': {
      const before = cel.slice();
      const solid = (x, y) => x >= 0 && y >= 0 && x < w && y < h && before[(y * w + x) * 4 + 3] > 0;
      const up = o.light == null ? 0.14 : Number(o.light), down = o.dark == null ? -0.16 : -Math.abs(Number(o.dark));
      let n = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        if (!solid(x, y) || !inside(x, y)) continue;
        const top = !solid(x, y - 1) || !solid(x - 1, y), bottom = !solid(x, y + 1) || !solid(x + 1, y);
        if (top === bottom) continue;
        const i = (y * w + x) * 4;
        const s = shadeColor([before[i], before[i + 1], before[i + 2], before[i + 3]], top ? up : down);
        cel[i] = s[0]; cel[i + 1] = s[1]; cel[i + 2] = s[2]; n++;
      }
      return `bevel ${n} px`;
    }
    case 'shadow': {
      const before = cel.slice();
      const dx = Math.round(o.dx == null ? 1 : o.dx), dy = Math.round(o.dy == null ? 1 : o.dy);
      const solid = (x, y) => x >= 0 && y >= 0 && x < w && y < h && before[(y * w + x) * 4 + 3] > 0;
      const sc = o.color != null ? col : alt || [0, 0, 0, 150];
      let n = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        if (solid(x, y) || !inside(x, y) || !solid(x - dx, y - dy)) continue;
        const i = (y * w + x) * 4;
        cel[i] = sc[0]; cel[i + 1] = sc[1]; cel[i + 2] = sc[2]; cel[i + 3] = sc[3]; n++;
      }
      return `shadow ${n} px`;
    }
    case 'replace': {
      const from = parseColor(o.from), to = o.to != null ? parseColor(o.to) : col;
      let n = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        if (!inside(x, y)) continue;
        const i = (y * w + x) * 4;
        const hit = from[3] === 0 ? cel[i + 3] === 0 : cel[i] === from[0] && cel[i + 1] === from[1] && cel[i + 2] === from[2] && (o.ignore_alpha || cel[i + 3] === from[3]);
        if (hit) { cel[i] = to[0]; cel[i + 1] = to[1]; cel[i + 2] = to[2]; if (!o.ignore_alpha) cel[i + 3] = to[3]; n++; }
      }
      return `replace ${n} px`;
    }
    case 'symmetric': {
      const before = cel.slice(), s = c.sel || { x: 0, y: 0, w, h };
      const axis = o.axis === 'y' ? 'y' : 'x';
      for (let y = s.y; y < s.y + s.h; y++) for (let x = s.x; x < s.x + s.w; x++) {
        const rx = x - s.x, ry = y - s.y;
        let sx = x, sy = y;
        if (axis === 'x') { if (rx < Math.ceil(s.w / 2)) continue; sx = s.x + (s.w - 1 - rx); } else { if (ry < Math.ceil(s.h / 2)) continue; sy = s.y + (s.h - 1 - ry); }
        const si = (sy * w + sx) * 4, di = (y * w + x) * 4;
        cel[di] = before[si]; cel[di + 1] = before[si + 1]; cel[di + 2] = before[si + 2]; cel[di + 3] = before[si + 3];
      }
      return `symmetric ${axis === 'x' ? 'left → right' : 'top → bottom'}`;
    }
    case 'flip': { // with a selection: inside it, this layer
      const s = c.sel, before = cel.slice(), ax = o.axis === 'y' || o.axis === 'vertical' ? 'y' : 'x';
      for (let y = 0; y < s.h; y++) for (let x = 0; x < s.w; x++) if (selHas(s, s.x + x, s.y + y)) { const i = ((s.y + y) * w + s.x + x) * 4; cel[i] = cel[i + 1] = cel[i + 2] = cel[i + 3] = 0; }
      for (let y = 0; y < s.h; y++) for (let x = 0; x < s.w; x++) {
        const sx = ax === 'x' ? s.w - 1 - x : x, sy = ax === 'y' ? s.h - 1 - y : y;
        if (!selHas(s, s.x + sx, s.y + sy)) continue;
        const si = ((s.y + sy) * w + s.x + sx) * 4, di = ((s.y + y) * w + s.x + x) * 4;
        cel[di] = before[si]; cel[di + 1] = before[si + 1]; cel[di + 2] = before[si + 2]; cel[di + 3] = before[si + 3];
      }
      return `flip ${ax} (selection)`;
    }
    case 'adjust': {
      const dh = (Number(o.hue) || 0) / 360, ds = (Number(o.saturation ?? o.sat) || 0) / 100, dl = (Number(o.brightness ?? o.light) || 0) / 100, dc = 1 + (Number(o.contrast) || 0) / 100;
      let n = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const i = (y * w + x) * 4;
        if (!cel[i + 3] || !inside(x, y)) continue;
        let [hh, ss, ll] = rgbToHsl(cel[i], cel[i + 1], cel[i + 2]);
        hh = (hh + dh + 1) % 1; ss = Math.max(0, Math.min(1, ss + ds)); ll = Math.max(0, Math.min(1, (ll - 0.5) * dc + 0.5 + dl));
        const r = hslToRgb(hh, ss, ll);
        cel[i] = r[0]; cel[i + 1] = r[1]; cel[i + 2] = r[2]; n++;
      }
      return `adjust ${n} px`;
    }
    case 'paste': {
      const src = getCanvas(o.canvas_id), img = composite(src, Math.min(src.frames.length - 1, o.source_frame | 0));
      const x0 = Math.round(o.x || 0), y0 = Math.round(o.y || 0);
      let n = 0;
      for (let y = 0; y < src.h; y++) for (let x = 0; x < src.w; x++) {
        const si = (y * src.w + x) * 4;
        if (!img[si + 3]) continue;
        put(x0 + x, y0 + y, [img[si], img[si + 1], img[si + 2], img[si + 3]]); n++;
      }
      return `paste ${src.name} ${n} px`;
    }
    default:
      throw new Error(`Unknown op "${o.op}". Ops: pixels, pencil, line, rect, ellipse, fill, gradient, text, grid, erase, shade, outline, bevel, shadow, replace, symmetric, flip, rotate, offset, adjust, paste, select`);
  }
}

function select(c, o) {
  const { w, h } = c;
  const mode = String(o.mode || 'rect');
  if (mode === 'none') { c.sel = null; return 'select none'; }
  if (mode === 'all') { c.sel = { x: 0, y: 0, w, h }; return 'select all'; }
  const l = resolveLayer(c, o.layer), f = resolveFrame(c, o.frame), cel = c.frames[f][l];
  const full = new Uint8Array(w * h);
  if (mode === 'rect') {
    const x = Math.round(o.x || 0), y = Math.round(o.y || 0), bw = Math.round(o.w || 1), bh = Math.round(o.h || 1);
    for (let yy = Math.max(0, y); yy < Math.min(h, y + bh); yy++) for (let xx = Math.max(0, x); xx < Math.min(w, x + bw); xx++) full[yy * w + xx] = 1;
  } else if (mode === 'color') {
    const area = sameColour(cel, w, h, Math.round(o.x || 0), Math.round(o.y || 0), o.contiguous !== false);
    full.set(area);
  } else if (mode === 'drawn') {
    for (let k = 0; k < w * h; k++) full[k] = cel[k * 4 + 3] ? 1 : 0;
  } else if (mode === 'invert') {
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) full[y * w + x] = c.sel && selHas(c.sel, x, y) ? 0 : 1;
  } else throw new Error('select mode: rect | color | drawn | all | none | invert');
  if (o.add && c.sel && mode !== 'invert') for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if (selHas(c.sel, x, y)) full[y * w + x] = 1;
  c.sel = maskSel(full, w, h);
  return `select ${mode}: ${c.sel ? c.sel.mask.reduce((a, b) => a + b, 0) : 0} px`;
}

/* ───────────── layers and frames ───────────── */

export function layerAction(c, a) {
  const act = String(a.action || '');
  const pick = () => resolveLayer(c, a.layer);
  switch (act) {
    case 'add': {
      if (c.layers.length >= MAX_LAYERS) throw new Error(`Up to ${MAX_LAYERS} layers`);
      const at = a.above != null ? resolveLayer(c, a.above) + 1 : c.layers.length;
      c.layers.splice(at, 0, { name: String(a.name || `Layer ${c.layers.length + 1}`), visible: true, opacity: 100, lock: false });
      c.frames.forEach((fr) => fr.splice(at, 0, blank(c.w, c.h)));
      return { layer: at };
    }
    case 'duplicate': {
      if (c.layers.length >= MAX_LAYERS) throw new Error(`Up to ${MAX_LAYERS} layers`);
      const l = pick();
      c.layers.splice(l + 1, 0, { ...c.layers[l], name: a.name || c.layers[l].name + ' copy' });
      c.frames.forEach((fr) => fr.splice(l + 1, 0, fr[l].slice()));
      return { layer: l + 1 };
    }
    case 'delete': {
      if (c.layers.length <= 1) throw new Error('A picture needs one layer');
      const l = pick();
      c.layers.splice(l, 1); c.frames.forEach((fr) => fr.splice(l, 1));
      return { deleted: l };
    }
    case 'rename': { const l = pick(); c.layers[l].name = String(a.name || c.layers[l].name); return { layer: l }; }
    case 'visible': { const l = pick(); c.layers[l].visible = a.value !== false; return { layer: l, visible: c.layers[l].visible }; }
    case 'opacity': { const l = pick(); c.layers[l].opacity = Math.max(0, Math.min(100, Math.round(a.value))); return { layer: l, opacity: c.layers[l].opacity }; }
    case 'lock': { const l = pick(); c.layers[l].lock = a.value !== false; return { layer: l, lock: c.layers[l].lock }; }
    case 'move': {
      const l = pick(), to = Math.max(0, Math.min(c.layers.length - 1, Math.round(a.to)));
      const mv = (arr) => arr.splice(to, 0, arr.splice(l, 1)[0]);
      mv(c.layers); c.frames.forEach(mv);
      return { layer: to };
    }
    case 'merge_down': {
      const l = pick();
      if (l === 0) throw new Error('Nothing below this layer');
      const L = c.layers[l], below = c.layers[l - 1];
      c.frames.forEach((fr) => {
        const out = fr[l - 1].slice();
        if (below.opacity < 100) for (let i = 3; i < out.length; i += 4) out[i] = Math.round((out[i] * below.opacity) / 100);
        if (L.visible) blendInto(out, fr[l], L.opacity / 100);
        fr[l - 1] = out; fr.splice(l, 1);
      });
      below.opacity = 100;
      c.layers.splice(l, 1);
      return { layer: l - 1 };
    }
    case 'flatten': {
      c.frames = c.frames.map((_, f) => [composite(c, f)]);
      c.layers = [{ name: 'Layer 1', visible: true, opacity: 100, lock: false }];
      return { layers: 1 };
    }
    case 'frame_add':
    case 'frame_copy': {
      if (c.frames.length >= MAX_FRAMES) throw new Error(`Up to ${MAX_FRAMES} frames`);
      const f = resolveFrame(c, a.frame == null ? c.frames.length - 1 : a.frame);
      c.frames.splice(f + 1, 0, act === 'frame_copy' ? c.frames[f].map((x) => x.slice()) : c.layers.map(() => blank(c.w, c.h)));
      return { frame: f + 1, frames: c.frames.length };
    }
    case 'frame_delete': {
      if (c.frames.length <= 1) throw new Error('A picture needs one frame');
      const f = resolveFrame(c, a.frame);
      c.frames.splice(f, 1);
      return { frames: c.frames.length };
    }
    case 'frame_move': {
      const f = resolveFrame(c, a.frame), to = Math.max(0, Math.min(c.frames.length - 1, Math.round(a.to)));
      c.frames.splice(to, 0, c.frames.splice(f, 1)[0]);
      return { frame: to };
    }
    case 'fps': c.fps = Math.max(1, Math.min(30, Math.round(a.value) || 8)); return { fps: c.fps };
    default:
      throw new Error('action: add | duplicate | delete | rename | visible | opacity | lock | move | merge_down | flatten | frame_add | frame_copy | frame_delete | frame_move | fps');
  }
}

/* ───────────── review: pixel-art principles ───────────── */

export function reviewCanvas(c, purpose = 'icon') {
  const f0 = composite(c, 0), { w, h } = c;
  const at = (x, y) => (x < 0 || y < 0 || x >= w || y >= h ? null : (y * w + x) * 4);
  const key = (i) => (f0[i + 3] ? (f0[i] << 16) | (f0[i + 1] << 8) | f0[i + 2] : -1);
  const colours = new Map();
  let semi = 0, opaque = 0, orphans = 0, corners = 0;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const i = at(x, y), k = key(i);
    if (k < 0) continue;
    opaque++;
    colours.set(k, (colours.get(k) || 0) + 1);
    if (f0[i + 3] < 255) semi++;
    // neighbours of the same colour
    const same = (dx, dy) => { const j = at(x + dx, y + dy); return j != null && key(j) === k; };
    const n8 = [[-1, -1], [0, -1], [1, -1], [-1, 0], [1, 0], [-1, 1], [0, 1], [1, 1]].filter(([dx, dy]) => same(dx, dy));
    const any8 = [[-1, -1], [0, -1], [1, -1], [-1, 0], [1, 0], [-1, 1], [0, 1], [1, 1]].filter(([dx, dy]) => { const j = at(x + dx, y + dy); return j != null && f0[j + 3]; });
    // a lone pixel of its colour inside a solid area: noise
    if (!n8.length && any8.length >= 7) orphans++;
    // an L corner in a 1 px line (pixel-perfect would drop it)
    if (n8.length === 2) {
      const [[ax, ay], [bx, by]] = n8;
      if ((ax === 0) !== (bx === 0) && (ay === 0) !== (by === 0) && Math.abs(ax) + Math.abs(ay) === 1 && Math.abs(bx) + Math.abs(by) === 1) corners++;
    }
  }
  const list = [...colours.entries()].sort((a, b) => b[1] - a[1]);
  // colours so close they read as one (muddy)
  let close = 0;
  const top = list.slice(0, 32).map(([k]) => [(k >> 16) & 255, (k >> 8) & 255, k & 255]);
  for (let i = 0; i < top.length; i++) for (let j = i + 1; j < top.length; j++) {
    const d = Math.abs(top[i][0] - top[j][0]) + Math.abs(top[i][1] - top[j][1]) + Math.abs(top[i][2] - top[j][2]);
    if (d > 0 && d < 18) close++;
  }
  // edge contrast: how the outer pixels stand out against light and dark game backgrounds
  let edgeDark = 0, edges = 0;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const i = at(x, y);
    if (!f0[i + 3]) continue;
    const isEdge = [[1, 0], [-1, 0], [0, 1], [0, -1]].some(([dx, dy]) => { const j = at(x + dx, y + dy); return j == null || !f0[j + 3]; });
    if (!isEdge) continue;
    edges++;
    if (lum([f0[i], f0[i + 1], f0[i + 2]]) < 0.08) edgeDark++;
  }
  const findings = [];
  const limit = purpose === 'bar' ? 8 : Math.max(w, h) <= 16 ? 8 : Math.max(w, h) <= 32 ? 16 : 32;
  if (!opaque) findings.push({ level: 'error', what: 'empty', text: 'Nothing is drawn yet.' });
  if (colours.size > limit) findings.push({ level: 'warn', what: 'colours', text: `${colours.size} colours for a ${w}x${h} ${purpose}: pixel art reads cleaner with about ${limit} or fewer. Merge near shades (op "replace").` });
  if (close) findings.push({ level: 'info', what: 'near_shades', text: `${close} pairs of colours are almost the same: they look like noise at 1x. Use a ramp (pixel_palette action "ramp").` });
  if (semi) findings.push({ level: 'warn', what: 'semi_transparent', text: `${semi} half see-through pixels: Bedrock and Java scale pixel art without smoothing, so soft edges look dirty. Keep alpha 0 or 255 unless it is glass or a glow.` });
  if (orphans) findings.push({ level: 'info', what: 'orphans', text: `${orphans} lone pixels inside filled areas (noise). Remove them or make them part of a shape.` });
  if (corners > 2) findings.push({ level: 'info', what: 'doubled_corners', text: `${corners} L-shaped corners in 1 px lines (jaggies). Draw lines with op "pencil" (pixel-perfect) or "line" with clean: true.` });
  if (purpose !== 'bar' && edges && edgeDark / edges < 0.35 && Math.max(w, h) <= 48) findings.push({ level: 'info', what: 'outline', text: 'Few dark pixels on the outer edge: small HUD icons stay readable on bright sky or snow with a dark or selective outline (op "outline", selective: true).' });
  if (purpose === 'icon' && (w % 2 === 0) !== (h % 2 === 0)) findings.push({ level: 'info', what: 'size', text: `Odd x even size (${w}x${h}): symmetric icons centre better when both sides are odd (9, 11) or both even (16).` });
  const score = Math.max(0, 100 - findings.reduce((s, f) => s + (f.level === 'error' ? 60 : f.level === 'warn' ? 15 : 5), 0));
  return {
    score, w, h, colours: colours.size, opaquePixels: opaque, semiTransparent: semi,
    topColours: list.slice(0, 12).map(([k, n]) => ({ hex: toHex([(k >> 16) & 255, (k >> 8) & 255, k & 255]), pixels: n })),
    findings,
  };
}
