/* ========================================
   Pixel Studio: draw pixel art inside the app (HUD, GUI Studio, Dialogue Studio)

   KzPixelStudio.open({
       title, saveLabel, name,
       w, h,                 new canvas size (when nothing is loaded)
       image | frames, fps,  pictures to edit (data URLs)
       doc,                  saved layers from an earlier edit (see save())
       starter,              id from STARTERS for a new picture
       onSave(result)        { name, w, h, data, frames[], fps, doc, extra[] }
                             extra: the other pictures drawn in the same window (tabs)
   })

   One window at a time. Layers and frames are kept as RGBA arrays;
   every frame is flattened to one PNG when it is saved.
   ======================================== */
(function () {
    'use strict';

    const MAX_SIZE = 512;
    const MAX_FRAMES = 32;
    const MAX_LAYERS = 16;
    const UNDO_MAX = 60;
    const PAL_KEY = 'kzPixel.palette';
    const PREF_KEY = 'kzPixel.prefs';

    const TOOLS = [
        ['pencil', 'Pencil', 'B'],
        ['eraser', 'Eraser', 'E'],
        ['fill', 'Fill', 'G'],
        ['gradient', 'Gradient', 'J'],
        ['shade', 'Shade (lighten / darken)', 'D'],
        ['line', 'Line', 'L'],
        ['rect', 'Rectangle', 'U'],
        ['ellipse', 'Ellipse', 'O'],
        ['text', 'Pixel text', 'T'],
        ['picker', 'Colour picker', 'I'],
        ['select', 'Select box', 'M'],
        ['wand', 'Magic wand (select by colour)', 'W'],
        ['move', 'Move', 'V'],
    ];
    /* tools that paint with the brush size */
    const BRUSHED = ['pencil', 'eraser', 'shade', 'line', 'rect', 'ellipse'];

    /* built-in 3x5 pixel font (our own), one string per row */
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
        '>': 'X..|.X.|..X|.X.|X..', '_': '...|...|...|...|XXX', '"': 'X.X|X.X|...|...|...',
    };
    /** pixels of a line of text: [[x, y], ...] and its size; glyphs are trimmed so "." and "!" stay narrow */
    function textPixels(str, scale, bold) {
        const pts = [];
        let cx = 0;
        for (const chRaw of String(str || '').toUpperCase()) {
            if (chRaw === ' ') { cx += 3 * scale; continue; }
            const g = (FONT[chRaw] || FONT['?']).split('|');
            let c0 = 3, c1 = -1;
            g.forEach(row => { for (let i = 0; i < 3; i++) if (row[i] === 'X') { c0 = Math.min(c0, i); c1 = Math.max(c1, i); } });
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
    const BAYER4 = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5];

    /* 16x16 pixel icons: "x,y,w,h;..." */
    const ICONS = {
        pencil: '11,1,3,3;9,3,3,3;7,5,3,3;5,7,3,3;3,9,3,3;2,12,2,2;1,14,1,1',
        eraser: '9,2,4,4;7,4,4,4;5,6,4,4;3,8,4,4;2,10,3,3;2,13,12,1',
        fill: '6,2,2,1;4,3,6,1;3,4,8,1;2,5,10,5;3,10,8,1;4,11,6,1;12,7,2,5;13,12,1,2',
        shade: '2,2,12,1;2,13,12,1;2,2,1,12;13,2,1,12;3,3,5,10;8,3,1,1;10,3,1,1;12,3,1,1;9,5,1,1;11,5,1,1;8,7,1,1;10,7,1,1;12,7,1,1;9,9,1,1;11,9,1,1;8,11,1,1;10,11,1,1;12,11,1,1',
        line: '12,2,2,2;10,4,2,2;8,6,2,2;6,8,2,2;4,10,2,2;2,12,2,2',
        rect: '2,3,12,2;2,11,12,2;2,3,2,10;12,3,2,10',
        ellipse: '5,2,6,2;3,4,2,2;11,4,2,2;2,6,2,4;12,6,2,4;3,10,2,2;11,10,2,2;5,12,6,2',
        picker: '11,1,3,2;10,3,5,2;8,5,4,3;6,7,3,3;4,9,3,3;2,11,3,3;1,14,2,1',
        select: '2,2,3,1;7,2,2,1;11,2,3,1;2,13,3,1;7,13,2,1;11,13,3,1;2,3,1,2;2,7,1,2;2,11,1,2;13,3,1,2;13,7,1,2;13,11,1,2',
        move: '7,2,2,12;2,7,12,2;6,3,4,1;5,4,6,1;6,12,4,1;5,11,6,1;3,6,1,4;4,5,1,6;12,6,1,4;11,5,1,6',
        undo: '4,3,2,1;3,4,3,1;2,5,10,2;3,7,3,1;4,8,2,1;11,7,2,5;4,12,9,2',
        eye: '5,4,6,1;3,5,2,1;11,5,2,1;1,6,2,1;13,6,2,1;1,7,1,2;14,7,1,2;1,9,2,1;13,9,2,1;3,10,2,1;11,10,2,1;5,11,6,1;7,6,2,4;6,7,4,2',
        plus: '7,3,2,10;3,7,10,2',
        dup: '5,5,9,9;2,2,9,2;2,2,2,9',
        trash: '3,3,10,2;6,1,4,2;4,6,8,1;4,6,1,8;11,6,1,8;4,13,8,1;6,8,1,4;9,8,1,4',
        up: '7,4,2,10;6,5,4,1;5,6,6,1;4,7,8,1',
        down: '7,2,2,10;4,8,8,1;5,9,6,1;6,10,4,1',
        merge: '7,2,2,6;4,7,8,2;5,9,6,1;6,10,4,1;2,13,12,2',
        play: '4,2,2,12;6,3,2,10;8,4,2,8;10,5,2,6;12,7,1,2',
        stop: '4,4,8,8',
        swap: '3,3,7,2;8,1,1,6;9,2,1,4;6,11,7,2;7,9,1,6;6,10,1,4',
        prev: '10,3,2,10;8,5,2,6;6,7,2,2',
        next: '4,3,2,10;6,5,2,6;8,7,2,2',
        onion: '2,4,8,8;6,2,8,8',
        gradient: '2,2,12,1;2,13,12,1;2,2,1,12;13,2,1,12;3,3,3,10;6,4,1,1;7,3,1,1;6,6,1,1;7,7,1,1;6,8,1,1;7,11,1,1;6,12,1,1;9,5,1,1;10,9,1,1;9,12,1,1;11,3,1,1',
        text: '2,2,12,2;7,4,2,9;5,13,6,1;2,4,1,1;13,4,1,1',
        wand: '1,13,2,2;3,11,2,2;5,9,2,2;7,7,2,2;11,1,1,3;11,6,1,3;8,4,3,1;13,4,3,1',
        keys: '1,4,14,1;1,12,14,1;1,4,1,9;14,4,1,9;3,6,2,1;6,6,2,1;9,6,2,1;12,6,1,1;3,8,1,1;5,8,2,1;8,8,2,1;11,8,2,1;4,10,8,1',
        lock: '5,2,6,1;4,3,1,4;11,3,1,4;3,7,10,7',
    };
    function icon(name, cls) {
        const rects = (ICONS[name] || '').split(';').filter(Boolean).map(r => {
            const [x, y, w, h] = r.split(',');
            return `<rect x="${x}" y="${y}" width="${w}" height="${h}"/>`;
        }).join('');
        return `<svg class="kps-ico${cls ? ' ' + cls : ''}" viewBox="0 0 16 16" fill="currentColor" shape-rendering="crispEdges" aria-hidden="true">${rects}</svg>`;
    }

    /* Palettes. "Studio 32" is our own pick: 8 greys + warm, green, cool and purple ramps */
    const PALETTES = {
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
    const PAL_NAMES = { studio: 'Studio 32', greys: 'Greys + accents', warm: 'Warm', cool: 'Cool', custom: 'My colours', used: 'In this picture' };

    /* ───────────── colour helpers ───────────── */

    function hexToRgba(hex, a) {
        let h = String(hex || '').replace('#', '').trim();
        if (h.length === 3) h = h.split('').map(c => c + c).join('');
        const n = parseInt(h.slice(0, 6), 16);
        if (!/^[0-9a-f]{6}/i.test(h) || isNaN(n)) return null;
        const al = h.length >= 8 ? parseInt(h.slice(6, 8), 16) : (a == null ? 255 : a);
        return [(n >> 16) & 255, (n >> 8) & 255, n & 255, al];
    }
    function rgbaToHex(c, withAlpha) {
        const s = '#' + [c[0], c[1], c[2]].map(v => (v | 0).toString(16).padStart(2, '0')).join('');
        return withAlpha && c[3] < 255 ? s + (c[3] | 0).toString(16).padStart(2, '0') : s;
    }
    function css(c) { return `rgba(${c[0]},${c[1]},${c[2]},${(c[3] / 255).toFixed(3)})`; }
    function rgbToHsl(r, g, b) {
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
    function hslToRgb(h, s, l) {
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
    /** lighter (k > 0) or darker (k < 0) copy of a colour, same alpha */
    function shadeColor(c, k) {
        const [h, s, l] = rgbToHsl(c[0], c[1], c[2]);
        const rgb = hslToRgb(h, s, Math.max(0, Math.min(1, l + k)));
        return [rgb[0], rgb[1], rgb[2], c[3]];
    }
    function hashStr(s) {
        let h = 5381;
        const str = String(s || '');
        for (let i = 0; i < str.length; i++) h = ((h << 5) + h + str.charCodeAt(i)) | 0;
        return (h >>> 0).toString(36) + ':' + str.length;
    }

    /* ───────────── picture helpers ───────────── */

    function blankCel(w, h) { return new Uint8ClampedArray(w * h * 4); }
    function loadImg(url) {
        return new Promise((res, rej) => {
            const img = new Image();
            img.onload = () => res(img);
            img.onerror = () => rej(new Error('Not a picture'));
            img.src = url;
        });
    }
    function imgToCel(img, w, h, dx, dy) {
        const c = document.createElement('canvas');
        c.width = w; c.height = h;
        const x = c.getContext('2d');
        x.imageSmoothingEnabled = false;
        x.drawImage(img, dx || 0, dy || 0);
        return new Uint8ClampedArray(x.getImageData(0, 0, w, h).data);
    }
    function celToCanvas(cel, w, h) {
        const c = document.createElement('canvas');
        c.width = w; c.height = h;
        c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(cel), w, h), 0, 0);
        return c;
    }
    function celToUrl(cel, w, h) { return celToCanvas(cel, w, h).toDataURL('image/png'); }
    function isEmpty(cel) { for (let i = 3; i < cel.length; i += 4) if (cel[i]) return false; return true; }

    /** straight-alpha "source over" of `src` (with layer opacity) onto `out` */
    function blendInto(out, src, op) {
        for (let i = 0; i < out.length; i += 4) {
            const sa = src[i + 3] * op / 255;
            if (sa <= 0) continue;
            const da = out[i + 3] / 255;
            if (da === 0 || sa >= 1) {
                out[i] = src[i]; out[i + 1] = src[i + 1]; out[i + 2] = src[i + 2]; out[i + 3] = Math.round(sa * 255);
                continue;
            }
            const k = da * (1 - sa), oa = sa + k;
            out[i] = (src[i] * sa + out[i] * k) / oa;
            out[i + 1] = (src[i + 1] * sa + out[i + 1] * k) / oa;
            out[i + 2] = (src[i + 2] * sa + out[i + 2] * k) / oa;
            out[i + 3] = Math.round(oa * 255);
        }
    }

    /* ───────────── starters: pictures drawn here, pixel by pixel ───────────── */

    function painter(w, h) {
        const cel = blankCel(w, h);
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
    const STARTERS = {
        blank16: { label: 'Blank 16 × 16', group: 'Blank', make: () => painter(16, 16) },
        blank32: { label: 'Blank 32 × 32', group: 'Blank', make: () => painter(32, 32) },
        blank64: { label: 'Blank 64 × 64', group: 'Blank', make: () => painter(64, 64) },
        bar_fill: {
            label: 'Status bar fill  80 × 8', group: 'HUD parts', hint: 'The full bar. The HUD cuts it into 16 steps.',
            make: (base) => {
                const P = painter(80, 8);
                const edge = shadeColor(base, -0.32), hi = shadeColor(base, 0.18), lo = shadeColor(base, -0.12);
                P.rect(1, 0, 78, 8, edge); P.rect(0, 1, 80, 6, edge);
                P.rect(1, 1, 78, 6, base);
                P.rect(1, 1, 78, 1, hi);
                P.rect(1, 5, 78, 1, lo);
                P.rect(2, 2, 76, 1, shadeColor(base, 0.08));
                return P;
            },
        },
        bar_track: {
            label: 'Bar track (behind the fill)  84 × 12', group: 'HUD parts', hint: 'Put it behind the bar fill as an Image.',
            make: () => {
                const P = painter(84, 12);
                const out = [14, 14, 18, 255], body = [36, 37, 42, 230], inner = [24, 24, 28, 230], hi = [70, 71, 78, 255];
                P.rect(1, 0, 82, 12, out); P.rect(0, 1, 84, 10, out);
                P.rect(1, 1, 82, 10, hi);
                P.rect(2, 2, 80, 8, body);
                P.rect(2, 2, 80, 1, inner);
                return P;
            },
        },
        heart: {
            label: 'Heart icon  11 × 10', group: 'HUD parts',
            make: (base) => fromMask([
                '.XX...XX.',
                'XhhX.XXXX',
                'XhXXXXXXX',
                'XXXXXXXXX',
                '.XXXXXXX.',
                '..XXXXX..',
                '...XXX...',
                '....X....',
            ], base, shadeColor(base, -0.38), shadeColor(base, 0.28)),
        },
        gem: {
            label: 'Gem icon  11 × 11', group: 'HUD parts',
            make: (base) => fromMask([
                '..XXXXX..',
                '.XhhXXXX.',
                'XhhXXXXXX',
                'XhXXXXXXX',
                '.XXXXXXX.',
                '..XXXXX..',
                '...XXX...',
                '....X....',
                '.........',
            ].slice(0, 8), base, shadeColor(base, -0.38), shadeColor(base, 0.3)),
        },
        icon_frame: {
            label: 'Icon frame  22 × 22', group: 'HUD parts',
            make: (base) => {
                const P = painter(22, 22);
                const out = [12, 12, 16, 255], ring = shadeColor(base, -0.05), ringHi = shadeColor(base, 0.2), body = [28, 29, 34, 220];
                P.rect(2, 0, 18, 22, out); P.rect(0, 2, 22, 18, out); P.rect(1, 1, 20, 20, out);
                P.rect(2, 1, 18, 20, ring); P.rect(1, 2, 20, 18, ring);
                P.rect(2, 1, 18, 1, ringHi); P.rect(1, 2, 1, 18, ringHi);
                P.rect(3, 3, 16, 16, body);
                return P;
            },
        },
        crosshair: {
            label: 'Crosshair  15 × 15', group: 'HUD parts',
            make: () => {
                const P = painter(15, 15);
                const dark = [0, 0, 0, 160], white = [255, 255, 255, 255];
                P.rect(6, 1, 3, 13, dark); P.rect(1, 6, 13, 3, dark);
                P.rect(7, 2, 1, 4, white); P.rect(7, 9, 1, 4, white);
                P.rect(2, 7, 4, 1, white); P.rect(9, 7, 4, 1, white);
                return P;
            },
        },
        panel: {
            label: 'Panel  64 × 40', group: 'Panels & buttons',
            make: () => {
                const P = painter(64, 40);
                const out = [13, 13, 16, 255], hi = [92, 93, 100, 255], lo = [26, 27, 31, 255], body = [52, 53, 59, 245];
                P.rect(1, 0, 62, 40, out); P.rect(0, 1, 64, 38, out);
                P.rect(1, 1, 62, 38, lo);
                P.rect(1, 1, 61, 37, hi);
                P.rect(2, 2, 60, 36, body);
                return P;
            },
        },
        button: {
            label: 'Button  48 × 16', group: 'Panels & buttons',
            make: (base) => {
                const P = painter(48, 16);
                const out = [12, 12, 15, 255];
                P.rect(1, 0, 46, 16, out); P.rect(0, 1, 48, 14, out);
                P.rect(1, 1, 46, 14, shadeColor(base, -0.22));
                P.rect(1, 1, 46, 11, base);
                P.rect(1, 1, 46, 1, shadeColor(base, 0.2));
                P.rect(1, 2, 1, 10, shadeColor(base, 0.12));
                return P;
            },
        },
        slot: {
            label: 'Item slot  18 × 18', group: 'Panels & buttons',
            make: () => {
                const P = painter(18, 18);
                P.rect(0, 0, 18, 18, [120, 121, 128, 255]);
                P.rect(0, 0, 17, 17, [30, 31, 35, 255]);
                P.rect(1, 1, 16, 16, [62, 63, 70, 255]);
                return P;
            },
        },
    };

    /* ───────────── state ───────────── */

    let S = null;   // the open window
    let R = null;   // its elements
    const MAX_PAGES = 12;

    function prefs() {
        try { return JSON.parse(localStorage.getItem(PREF_KEY) || '{}') || {}; } catch (_) { return {}; }
    }
    function savePrefs() {
        if (!S) return;
        try {
            localStorage.setItem(PREF_KEY, JSON.stringify({
                tool: S.tool, size: S.size, grid: S.grid, tile: S.tile, pal: S.pal,
                primary: S.primary, secondary: S.secondary, fillShape: S.fillShape, contiguous: S.contiguous,
                pattern: S.pattern, pixelPerfect: S.pixelPerfect, round: S.round, radius: S.radius,
                gradMode: S.gradMode, gradSteps: S.gradSteps, textScale: S.textScale, textBold: S.textBold,
                textOutline: S.textOutline, text: S.text, recent: S.recent, tiled: S.tiled,
            }));
        } catch (_) { /* storage full or blocked */ }
    }
    function customPalette() {
        try { const a = JSON.parse(localStorage.getItem(PAL_KEY) || '[]'); return Array.isArray(a) ? a.slice(0, 64) : []; } catch (_) { return []; }
    }
    function setCustomPalette(list) {
        try { localStorage.setItem(PAL_KEY, JSON.stringify(list.slice(-64))); } catch (_) { /* storage blocked */ }
    }

    function cel(f, l) { return S.doc.frames[f == null ? S.frame : f][l == null ? S.layer : l]; }
    function cloneDoc(d) {
        return { w: d.w, h: d.h, fps: d.fps, layers: d.layers.map(o => Object.assign({}, o)), frames: d.frames.map(fr => fr.map(c => c.slice())) };
    }
    function newDocOf(w, h, fps) {
        return { w, h, fps: fps || 8, layers: [{ name: 'Layer 1', visible: true, opacity: 100 }], frames: [[blankCel(w, h)]] };
    }
    const lockedLayer = () => !!S.doc.layers[S.layer].lock;

    /* ───────────── pages: several pictures in one window ───────────── */

    function stashPage() {
        const p = S.pages[S.page];
        Object.assign(p, { doc: S.doc, undo: S.undo, redo: S.redo, layer: S.layer, frame: S.frame, sel: S.sel, name: R ? R.name.value : p.name, zoom: S.zoom, panX: S.panX, panY: S.panY });
    }
    function loadPage(i) {
        const p = S.pages[i];
        S.page = i;
        S.doc = p.doc; S.undo = p.undo || []; S.redo = p.redo || [];
        S.layer = p.layer || 0; S.frame = p.frame || 0; S.sel = p.sel || null;
        R.name.value = p.name || 'pixel_art';
        R.name.dataset.auto = p.auto ? '1' : '0';
        stopPlay();
        afterDocChange();
        if (p.zoom) { S.zoom = p.zoom; S.panX = p.panX; S.panY = p.panY; refreshOpts(); paint(); } else fit();
        renderPages();
    }
    function switchPage(i) {
        if (i === S.page || i < 0 || i >= S.pages.length || S.drag) return;
        stashPage();
        loadPage(i);
    }
    function freePageName(base) {
        const used = new Set(S.pages.map(p => (p === S.pages[S.page] ? R.name.value : p.name)));
        let n = 2;
        while (used.has(`${base}_${n}`)) n++;
        return `${base}_${n}`;
    }
    function addPage(doc, name) {
        if (S.pages.length >= MAX_PAGES) return toast(`Up to ${MAX_PAGES} pictures in one window`);
        stashPage();
        S.pages.push({ doc, undo: [], redo: [], name: name || freePageName('pixel'), auto: !name });
        S.dirty = true;
        loadPage(S.pages.length - 1);
    }
    function closePage(i) {
        const p = S.pages[i];
        if (!p || S.pages.length < 2 || p.target) return;
        const doClose = () => {
            stashPage();
            S.pages.splice(i, 1);
            const next = Math.min(i <= S.page ? Math.max(0, S.page - (i < S.page ? 1 : 0)) : S.page, S.pages.length - 1);
            S.page = -1;
            loadPage(Math.min(next, S.pages.length - 1));
        };
        const used = i === S.page ? S.undo.length : (p.undo || []).length;
        if (used) confirmDialog('Close this picture?', `"${i === S.page ? R.name.value : p.name}" will not be saved.`, 'Close picture', doClose);
        else doClose();
    }
    function renderPages() {
        if (!R) return;
        R.pages.innerHTML = S.pages.map((p, i) => {
            const name = i === S.page ? R.name.value : p.name;
            return `<div class="kps-page${i === S.page ? ' active' : ''}" data-page="${i}" role="tab" aria-selected="${i === S.page}" title="${esc(name)}">
                <canvas data-pthumb="${i}" width="20" height="20"></canvas><span>${esc(p.label || name)}</span>${p.target && !p.label ? '<em>editing</em>' : ''}
                ${S.pages.length > 1 && !p.target ? `<button type="button" class="kps-page-x" data-page-x="${i}" aria-label="Close ${esc(name)}" title="Close">×</button>` : ''}</div>`;
        }).join('') + `<button type="button" class="kps-page-add" data-menu="pages" title="Another picture in this window (Ctrl+N)" aria-label="New picture tab">${icon('plus')}<span>Picture</span></button>`;
        R.root.classList.toggle('kps-many', S.pages.length > 1);
        pageThumbs();
    }
    function pageThumbs() {
        if (!R) return;
        R.pages.querySelectorAll('[data-pthumb]').forEach(cv => {
            const i = +cv.dataset.pthumb;
            const d = i === S.page ? S.doc : S.pages[i].doc;
            if (d) drawThumb(cv, compositeDoc(d, 0), d.w, d.h);
        });
    }

    /* ───────────── undo ───────────── */

    function pushUndo(entry) {
        S.undo.push(entry);
        if (S.undo.length > UNDO_MAX) S.undo.shift();
        S.redo = [];
        S.dirty = true;
        refreshTop();
    }
    function celUndo(f, l, before) {
        const after = cel(f, l);
        let same = before.length === after.length;
        if (same) for (let i = 0; i < before.length; i++) if (before[i] !== after[i]) { same = false; break; }
        if (!same) pushUndo({ t: 'cel', f, l, before, after: after.slice() });
        thumbs();
        if (S.pal === 'used') renderPalette();
    }
    /** a change to the whole picture (layers, frames, size): one undo step */
    function docOp(fn) {
        const before = cloneDoc(S.doc);
        const r = fn();
        if (r === false) return;
        pushUndo({ t: 'doc', before, after: cloneDoc(S.doc), layer: S.layer, frame: S.frame });
        afterDocChange();
    }
    function applyHistory(from, to) {
        const e = from.pop();
        if (!e) return;
        to.push(e);
        const back = from === S.undo;
        if (e.t === 'cel') {
            S.frame = Math.min(e.f, S.doc.frames.length - 1); S.layer = Math.min(e.l, S.doc.layers.length - 1);
            cel(e.f, e.l).set(back ? e.before : e.after);
        } else {
            S.doc = cloneDoc(back ? e.before : e.after);
        }
        S.dirty = true;
        afterDocChange();
    }
    const undo = () => { S.preview = null; applyHistory(S.undo, S.redo); };
    const redo = () => { S.preview = null; applyHistory(S.redo, S.undo); };

    function afterDocChange() {
        S.layer = Math.max(0, Math.min(S.layer, S.doc.layers.length - 1));
        S.frame = Math.max(0, Math.min(S.frame, S.doc.frames.length - 1));
        if (S.sel) S.sel = clipSel(S.sel);
        ensureCompCanvas();
        renderSide();
        renderTimeline();
        refreshTop();
        if (S.pal === 'used') renderPalette();
        paint(true);
    }

    /* ───────────── selection (a box, or any shape from the magic wand) ───────────── */

    function clipRect(r) {
        const x0 = Math.max(0, r.x), y0 = Math.max(0, r.y);
        const x1 = Math.min(S.doc.w, r.x + r.w), y1 = Math.min(S.doc.h, r.y + r.h);
        return x1 > x0 && y1 > y0 ? { x: x0, y: y0, w: x1 - x0, h: y1 - y0 } : null;
    }
    function selHas(s, x, y) {
        if (x < s.x || y < s.y || x >= s.x + s.w || y >= s.y + s.h) return false;
        return !s.mask || s.mask[(y - s.y) * s.w + (x - s.x)] === 1;
    }
    /** keeps the part of a selection that is on the picture (mask included) */
    function clipSel(s) {
        if (!s) return null;
        const r = clipRect(s);
        if (!r || !s.mask) return r;
        const mask = new Uint8Array(r.w * r.h);
        let any = false;
        for (let y = 0; y < r.h; y++) for (let x = 0; x < r.w; x++) {
            if (selHas(s, r.x + x, r.y + y)) { mask[y * r.w + x] = 1; any = true; }
        }
        return any ? Object.assign(r, { mask }) : null;
    }
    function maskSel(full) {
        // full: Uint8Array(w*h) of the picture -> selection with a mask around it
        const { w, h } = S.doc;
        let x0 = w, y0 = h, x1 = -1, y1 = -1;
        for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if (full[y * w + x]) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
        if (x1 < 0) return null;
        const s = { x: x0, y: y0, w: x1 - x0 + 1, h: y1 - y0 + 1, mask: new Uint8Array((x1 - x0 + 1) * (y1 - y0 + 1)) };
        for (let y = y0; y <= y1; y++) for (let x = x0; x <= x1; x++) s.mask[(y - y0) * s.w + (x - x0)] = full[y * w + x];
        return s;
    }
    function inside(x, y) {
        if (x < 0 || y < 0 || x >= S.doc.w || y >= S.doc.h) return false;
        return !S.sel || selHas(S.sel, x, y);
    }
    function selectAll() { S.sel = { x: 0, y: 0, w: S.doc.w, h: S.doc.h }; paint(); }
    function deselect() { S.sel = null; paint(); }

    /* ───────────── geometry ───────────── */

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
    /** inside test of a box with round corners (r = corner radius) */
    function roundBox(ax, ay, bx, by, r) {
        r = Math.max(0, Math.min(r, Math.floor((bx - ax + 1) / 2), Math.floor((by - ay + 1) / 2)));
        return (x, y) => {
            if (x < ax || x > bx || y < ay || y > by) return false;
            if (!r) return true;
            const cx = x < ax + r ? ax + r : x > bx - r ? bx - r : null;
            const cy = y < ay + r ? ay + r : y > by - r ? by - r : null;
            if (cx === null || cy === null) return true;
            const dx = x - cx, dy = y - cy;
            return dx * dx + dy * dy <= r * r + r * 0.6;
        };
    }
    function regionPts(ax, ay, bx, by, test, filled) {
        const pts = [];
        for (let y = ay; y <= by; y++) for (let x = ax; x <= bx; x++) {
            if (!test(x, y)) continue;
            if (filled || !test(x - 1, y) || !test(x + 1, y) || !test(x, y - 1) || !test(x, y + 1)) pts.push([x, y]);
        }
        return pts;
    }
    function rectPts(x0, y0, x1, y1, filled, radius) {
        const ax = Math.min(x0, x1), bx = Math.max(x0, x1), ay = Math.min(y0, y1), by = Math.max(y0, y1);
        return regionPts(ax, ay, bx, by, roundBox(ax, ay, bx, by, radius || 0), filled);
    }
    function ellipsePts(x0, y0, x1, y1, filled) {
        const ax = Math.min(x0, x1), bx = Math.max(x0, x1), ay = Math.min(y0, y1), by = Math.max(y0, y1);
        const rx = (bx - ax + 1) / 2, ry = (by - ay + 1) / 2, cx = ax + rx, cy = ay + ry;
        const inE = (x, y) => {
            if (x < ax || x > bx || y < ay || y > by) return false;
            const u = (x + 0.5 - cx) / rx, v = (y + 0.5 - cy) / ry;
            return u * u + v * v <= 1.0001;
        };
        const pts = regionPts(ax, ay, bx, by, inE, filled);
        if (!pts.length) pts.push([ax, ay]);
        return pts;
    }
    /* Shift: lines keep clean pixel-art steps (flat, 1:3, 1:2, 1:1, 2:1, 3:1, straight up), boxes become squares */
    const SLOPES = [[1, 0], [3, 1], [2, 1], [1, 1], [1, 2], [1, 3], [0, 1]];
    function constrain(x0, y0, x1, y1, kind) {
        const dx = x1 - x0, dy = y1 - y0;
        if (kind === 'line') {
            const ang = Math.atan2(Math.abs(dy), Math.abs(dx));
            let best = SLOPES[0], bd = 9;
            for (const s of SLOPES) { const d = Math.abs(Math.atan2(s[1], s[0]) - ang); if (d < bd) { bd = d; best = s; } }
            const [sx, sy] = best;
            const steps = Math.max(1, Math.round(Math.max(sx ? Math.abs(dx) / sx : 0, sy ? Math.abs(dy) / sy : 0))) + 1;
            // n whole steps of the pattern; -1 so the end pixel finishes a step
            const ex = sx ? steps * sx - 1 : 0, ey = sy ? steps * sy - 1 : 0;
            return [x0 + Math.sign(dx || 1) * Math.max(0, ex), y0 + Math.sign(dy || 1) * Math.max(0, ey), best, steps];
        }
        const m = Math.max(Math.abs(dx), Math.abs(dy));
        return [x0 + (Math.sign(dx) || 1) * m, y0 + (Math.sign(dy) || 1) * m];
    }
    /** a line of equal steps: `slope` [sx, sy] from SLOPES, n steps (every run the same length) */
    function cleanLinePts(x0, y0, x1, y1, slope, n) {
        const [sx, sy] = slope, gx = Math.sign(x1 - x0) || 1, gy = Math.sign(y1 - y0) || 1;
        if (!sx || !sy) return linePts(x0, y0, x1, y1);
        const pts = [];
        for (let k = 0; k < n; k++) {
            if (sx >= sy) for (let i = 0; i < sx; i++) pts.push([x0 + gx * (k * sx + i), y0 + gy * k]);
            else for (let i = 0; i < sy; i++) pts.push([x0 + gx * k, y0 + gy * (k * sy + i)]);
        }
        return pts;
    }
    /** brush size, round tip and mirror: every pixel one dab touches */
    function brush(pts, size) {
        const out = [];
        const seen = new Set();
        const n = size || S.size, o = Math.floor((n - 1) / 2), c = (n - 1) / 2, rr = (n / 2) * (n / 2) * 0.8;
        const add = (x, y) => {
            if (x < 0 || y < 0 || x >= S.doc.w || y >= S.doc.h) return;
            const k = y * S.doc.w + x;
            if (seen.has(k)) return;
            seen.add(k);
            out.push([x, y]);
        };
        for (const [px, py] of pts) {
            for (let j = 0; j < n; j++) for (let i = 0; i < n; i++) {
                if (S.round && n >= 3 && (i - c) * (i - c) + (j - c) * (j - c) > rr) continue;
                const x = px - o + i, y = py - o + j;
                add(x, y);
                if (S.mirrorX) add(S.doc.w - 1 - x, y);
                if (S.mirrorY) add(x, S.doc.h - 1 - y);
                if (S.mirrorX && S.mirrorY) add(S.doc.w - 1 - x, S.doc.h - 1 - y);
            }
        }
        return out;
    }
    /** one pixel; a locked layer keeps its see-through pixels and their alpha */
    function put(c, i, col) {
        if (S.lockNow) {
            if (!c[i + 3]) return;
            c[i] = col[0]; c[i + 1] = col[1]; c[i + 2] = col[2];
            return;
        }
        c[i] = col[0]; c[i + 1] = col[1]; c[i + 2] = col[2]; c[i + 3] = col[3];
    }
    /** `alt` set and the dither pattern on: a checkerboard of col and alt */
    function plot(c, pts, col, alt) {
        const w = S.doc.w, dith = alt && S.pattern === 'dither';
        for (const [x, y] of pts) {
            if (!inside(x, y)) continue;
            put(c, (y * w + x) * 4, dith && ((x + y) & 1) ? alt : col);
        }
    }
    /** pixels of the same colour as (x, y): touching only, or all of them */
    function sameColour(c, x, y, contiguous) {
        const { w, h } = S.doc;
        const out = new Uint8Array(w * h);
        const i0 = (y * w + x) * 4;
        const t = [c[i0], c[i0 + 1], c[i0 + 2], c[i0 + 3]];
        const same = (i) => (t[3] === 0 ? c[i + 3] === 0 : c[i] === t[0] && c[i + 1] === t[1] && c[i + 2] === t[2] && c[i + 3] === t[3]);
        if (!contiguous) {
            for (let k = 0; k < w * h; k++) if (same(k * 4)) out[k] = 1;
            return out;
        }
        const seen = new Uint8Array(w * h);
        const stack = [x, y];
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
    function floodFill(c, x, y, col, contiguous, alt) {
        const { w } = S.doc;
        const area = sameColour(c, x, y, contiguous);
        const dith = alt && S.pattern === 'dither';
        for (let k = 0; k < area.length; k++) {
            if (!area[k]) continue;
            const px = k % w, py = (k / w) | 0;
            if (inside(px, py)) put(c, k * 4, dith && ((px + py) & 1) ? alt : col);
        }
    }
    function mirrorPoints(x, y) {
        const pts = [[x, y]];
        if (S.mirrorX) pts.push([S.doc.w - 1 - x, y]);
        if (S.mirrorY) pts.push([x, S.doc.h - 1 - y]);
        if (S.mirrorX && S.mirrorY) pts.push([S.doc.w - 1 - x, S.doc.h - 1 - y]);
        return pts;
    }

    /* ───────────── drawing on the screen ───────────── */

    function ensureCompCanvas() {
        const { w, h } = S.doc;
        if (!S.comp || S.comp.width !== w || S.comp.height !== h) {
            S.comp = document.createElement('canvas'); S.comp.width = w; S.comp.height = h;
            S.onion = document.createElement('canvas'); S.onion.width = w; S.onion.height = h;
            S.compBuf = new Uint8ClampedArray(w * h * 4);
        }
    }
    function compositeDoc(d, f, out) {
        out = out || new Uint8ClampedArray(d.w * d.h * 4);
        out.fill(0);
        d.layers.forEach((L, l) => { if (L.visible && L.opacity > 0) blendInto(out, d.frames[f][l], L.opacity / 100); });
        return out;
    }
    function composite(f, out) { return compositeDoc(S.doc, f, out); }
    let rafId = 0, pixelsDirty = false;
    function paint(pixels) {
        if (pixels) pixelsDirty = true;
        if (rafId) return;
        rafId = requestAnimationFrame(() => { rafId = 0; drawView(); });
    }
    function selPath() {
        const s = S.sel;
        if (S.selPathFor === s) return S.selPathCache;
        const p = new Path2D();
        if (!s.mask) p.rect(s.x, s.y, s.w, s.h);
        else {
            for (let y = 0; y < s.h; y++) for (let x = 0; x < s.w; x++) {
                if (!s.mask[y * s.w + x]) continue;
                const X = s.x + x, Y = s.y + y;
                if (!selHas(s, X, Y - 1)) { p.moveTo(X, Y); p.lineTo(X + 1, Y); }
                if (!selHas(s, X, Y + 1)) { p.moveTo(X, Y + 1); p.lineTo(X + 1, Y + 1); }
                if (!selHas(s, X - 1, Y)) { p.moveTo(X, Y); p.lineTo(X, Y + 1); }
                if (!selHas(s, X + 1, Y)) { p.moveTo(X + 1, Y); p.lineTo(X + 1, Y + 1); }
            }
        }
        S.selPathFor = s; S.selPathCache = p;
        return p;
    }
    function drawView() {
        if (!S) return;
        const { w, h } = S.doc;
        if (pixelsDirty) {
            pixelsDirty = false;
            composite(S.frame, S.compBuf);
            S.comp.getContext('2d').putImageData(new ImageData(S.compBuf, w, h), 0, 0);
            if (S.onionOn && S.frame > 0) S.onion.getContext('2d').putImageData(new ImageData(composite(S.frame - 1), w, h), 0, 0);
            drawPreview();
        }
        const cv = R.canvas, dpr = window.devicePixelRatio || 1;
        const vw = R.view.clientWidth, vh = R.view.clientHeight;
        if (cv.width !== Math.round(vw * dpr) || cv.height !== Math.round(vh * dpr)) {
            cv.width = Math.round(vw * dpr); cv.height = Math.round(vh * dpr);
            cv.style.width = vw + 'px'; cv.style.height = vh + 'px';
        }
        const x = cv.getContext('2d');
        x.setTransform(dpr, 0, 0, dpr, 0, 0);
        x.imageSmoothingEnabled = false;
        x.clearRect(0, 0, vw, vh);
        const z = S.zoom, ox = S.panX, oy = S.panY, W = w * z, H = h * z;
        // tiled view: the picture repeated around itself (seamless tiles)
        if (S.tiledView) {
            x.globalAlpha = 0.55;
            for (let j = -1; j <= 1; j++) for (let i = -1; i <= 1; i++) if (i || j) x.drawImage(S.comp, ox + i * W, oy + j * H, W, H);
            x.globalAlpha = 1;
        }
        x.save();
        x.beginPath(); x.rect(ox, oy, W, H); x.clip();
        x.fillStyle = '#3a3b40'; x.fillRect(ox, oy, W, H);
        x.fillStyle = '#2e2f33';
        const cs = 8;
        for (let yy = 0; yy < H; yy += cs) for (let xx = ((yy / cs) & 1) * cs; xx < W; xx += cs * 2) x.fillRect(ox + xx, oy + yy, cs, cs);
        x.restore();
        if (S.onionOn && S.frame > 0) { x.globalAlpha = 0.28; x.drawImage(S.onion, ox, oy, W, H); x.globalAlpha = 1; }
        x.drawImage(S.comp, ox, oy, W, H);
        // shape or text being placed
        const pv = S.preview;
        if (pv) {
            const dith = pv.alt && S.pattern === 'dither';
            if (pv.under) { x.fillStyle = css(pv.under); for (const [px, py] of pv.underPts) if (inside(px, py)) x.fillRect(ox + px * z, oy + py * z, z, z); }
            for (const [px, py] of pv.pts) {
                if (!inside(px, py)) continue;
                const c = dith && ((px + py) & 1) ? pv.alt : pv.col;
                x.fillStyle = c[3] ? css(c) : 'rgba(255,255,255,0.35)';
                x.fillRect(ox + px * z, oy + py * z, z, z);
            }
        }
        const hair = 1 / dpr;
        if (S.grid && z >= 6) {
            x.beginPath();
            for (let i = 1; i < w; i++) { const p = Math.round((ox + i * z) * dpr) / dpr + hair / 2; x.moveTo(p, oy); x.lineTo(p, oy + H); }
            for (let j = 1; j < h; j++) { const p = Math.round((oy + j * z) * dpr) / dpr + hair / 2; x.moveTo(ox, p); x.lineTo(ox + W, p); }
            x.strokeStyle = 'rgba(255,255,255,0.07)'; x.lineWidth = hair; x.stroke();
        }
        if (S.tile > 0 && S.tile < Math.max(w, h)) {
            x.beginPath();
            for (let i = S.tile; i < w; i += S.tile) { const p = Math.round((ox + i * z) * dpr) / dpr + hair / 2; x.moveTo(p, oy); x.lineTo(p, oy + H); }
            for (let j = S.tile; j < h; j += S.tile) { const p = Math.round((oy + j * z) * dpr) / dpr + hair / 2; x.moveTo(ox, p); x.lineTo(ox + W, p); }
            x.strokeStyle = 'rgba(90,170,255,0.45)'; x.lineWidth = hair; x.stroke();
        }
        if (S.mirrorX || S.mirrorY) {
            x.save(); x.setLineDash([4, 4]); x.strokeStyle = 'rgba(255,200,80,0.85)'; x.lineWidth = 1;
            x.beginPath();
            if (S.mirrorX) { x.moveTo(ox + W / 2, oy - 8); x.lineTo(ox + W / 2, oy + H + 8); }
            if (S.mirrorY) { x.moveTo(ox - 8, oy + H / 2); x.lineTo(ox + W + 8, oy + H / 2); }
            x.stroke(); x.restore();
        }
        x.strokeStyle = 'rgba(0,0,0,0.9)'; x.lineWidth = 1;
        x.strokeRect(ox - 0.5, oy - 0.5, W + 1, H + 1);
        if (S.sel) {
            const p = selPath();
            x.save();
            x.translate(ox, oy); x.scale(z, z);
            x.lineWidth = 1 / z;
            x.strokeStyle = '#000'; x.stroke(p);
            x.setLineDash([4 / z, 4 / z]); x.lineDashOffset = (S.ants || 0) / z; x.strokeStyle = '#fff'; x.stroke(p);
            x.restore();
        }
        // brush outline under the mouse
        if (S.hover && !S.drag && BRUSHED.includes(S.tool)) {
            const o = Math.floor((S.size - 1) / 2);
            const bx = ox + (S.hover[0] - o) * z, by = oy + (S.hover[1] - o) * z, bs = S.size * z;
            x.lineWidth = 1;
            x.strokeStyle = 'rgba(0,0,0,0.8)'; x.strokeRect(bx - 0.5, by - 0.5, bs + 1, bs + 1);
            x.strokeStyle = 'rgba(255,255,255,0.9)'; x.strokeRect(bx + 0.5, by + 0.5, bs - 1, bs - 1);
        }
    }
    function drawPreview() {
        const pv = R.preview, one = R.preview1;
        if (!pv) return;
        const { w, h } = S.doc;
        const tiles = S.tiled ? 3 : 1;
        const box = (pv.parentElement.clientWidth || 220) - 14;
        const k = Math.max(1, Math.min(4, Math.floor(box / (w * tiles)), Math.floor(130 / (h * tiles))));
        if (pv.width !== w * k * tiles || pv.height !== h * k * tiles) { pv.width = w * k * tiles; pv.height = h * k * tiles; }
        const x = pv.getContext('2d');
        x.imageSmoothingEnabled = false;
        x.clearRect(0, 0, pv.width, pv.height);
        for (let j = 0; j < tiles; j++) for (let i = 0; i < tiles; i++) x.drawImage(S.comp, i * w * k, j * h * k, w * k, h * k);
        // 1x: how it really looks (readability check)
        if (one.width !== w || one.height !== h) { one.width = w; one.height = h; one.style.width = w + 'px'; one.style.height = h + 'px'; }
        one.getContext('2d').clearRect(0, 0, w, h);
        one.getContext('2d').drawImage(S.comp, 0, 0);
        // colours used (a small palette reads best)
        const seen = new Set(), b = S.compBuf;
        for (let i = 0; i < b.length && seen.size < 999; i += 4) if (b[i + 3]) seen.add((b[i] << 16) | (b[i + 1] << 8) | b[i + 2]);
        R.previewInfo.textContent = `${w} × ${h} px · ×${k}${S.tiled ? ' tiled' : ''} · ${seen.size} colour${seen.size === 1 ? '' : 's'}`;
        // only this tab's picture changed
        const tab = R.pages.querySelector(`[data-pthumb="${S.page}"]`);
        if (tab && S.frame === 0) drawThumb(tab, S.compBuf, w, h);
    }

    /* ───────────── view: zoom and pan ───────────── */

    function fit() {
        const vw = R.view.clientWidth, vh = R.view.clientHeight;
        S.zoom = Math.max(1, Math.min(64, Math.floor(Math.min((vw - 48) / S.doc.w, (vh - 48) / S.doc.h))));
        S.panX = Math.round((vw - S.doc.w * S.zoom) / 2);
        S.panY = Math.round((vh - S.doc.h * S.zoom) / 2);
        refreshOpts(); paint();
    }
    function zoomAt(nz, mx, my) {
        nz = Math.max(1, Math.min(64, Math.round(nz)));
        if (nz === S.zoom) return;
        const vw = R.view.clientWidth, vh = R.view.clientHeight;
        if (mx == null) { mx = vw / 2; my = vh / 2; }
        const px = (mx - S.panX) / S.zoom, py = (my - S.panY) / S.zoom;
        S.zoom = nz;
        S.panX = Math.round(mx - px * nz);
        S.panY = Math.round(my - py * nz);
        refreshOpts(); paint();
    }
    const ZOOMS = [1, 2, 3, 4, 6, 8, 10, 12, 16, 20, 24, 32, 40, 48, 64];
    function zoomStep(dir, mx, my) {
        const i = ZOOMS.findIndex(z => z >= S.zoom);
        const cur = i < 0 ? ZOOMS.length - 1 : i;
        const next = dir > 0 ? ZOOMS[Math.min(ZOOMS.length - 1, ZOOMS[cur] > S.zoom ? cur : cur + 1)] : ZOOMS[Math.max(0, cur - 1)];
        zoomAt(next, mx, my);
    }
    function toPixel(ev) {
        const r = R.canvas.getBoundingClientRect();
        const mx = ev.clientX - r.left, my = ev.clientY - r.top;
        return { mx, my, x: Math.floor((mx - S.panX) / S.zoom), y: Math.floor((my - S.panY) / S.zoom) };
    }

    /* ───────────── pointer ───────────── */

    const rightBtn = (ev) => ev.button === 2 || (ev.buttons & 2) === 2;
    function pushRecent(col) {
        if (!col || !col[3]) return;
        const hx = rgbaToHex(col);
        S.recent = [hx].concat((S.recent || []).filter(x => x !== hx)).slice(0, 12);
        renderRecent();
    }
    function pickAt(x, y, toSecondary) {
        if (x < 0 || y < 0 || x >= S.doc.w || y >= S.doc.h) return;
        const i = (y * S.doc.w + x) * 4;
        const b = S.compBuf;
        const c = [b[i], b[i + 1], b[i + 2], b[i + 3]];
        if (toSecondary) S.secondary = c; else S.primary = c;
        renderColors();
    }

    function onDown(ev) {
        if (!S) return;
        if (S.playing) stopPlay();
        R.canvas.focus();
        const p = toPixel(ev);
        if (ev.button === 1 || S.spaceDown) {
            S.drag = { kind: 'pan', sx: ev.clientX, sy: ev.clientY, px: S.panX, py: S.panY };
            R.canvas.setPointerCapture(ev.pointerId);
            R.view.classList.add('panning');
            return;
        }
        if (ev.button !== 0 && ev.button !== 2) return;
        ev.preventDefault();
        R.canvas.setPointerCapture(ev.pointerId);
        const L = S.doc.layers[S.layer];
        const tool = ev.altKey && ['pencil', 'fill', 'line', 'rect', 'ellipse', 'gradient', 'text'].includes(S.tool) ? 'picker' : S.tool;
        const drawsOnLayer = !['picker', 'select', 'wand'].includes(tool);
        if (drawsOnLayer && !L.visible) { toast('This layer is hidden. Show it to draw on it.'); return; }
        S.lockNow = lockedLayer();
        const right = ev.button === 2;
        const col = right ? S.secondary : S.primary, alt = right ? S.primary : S.secondary;
        if (tool === 'picker') { pickAt(p.x, p.y, right); S.drag = { kind: 'picker', right }; return; }
        if (tool === 'select') { S.preview = null; S.drag = { kind: 'select', x0: p.x, y0: p.y, moved: false }; return; }
        if (tool === 'wand') { wandAt(p.x, p.y, ev.shiftKey); return; }
        if (tool === 'move') { startMove(p); return; }
        S.preview = null;
        const before = cel().slice();
        if (tool === 'fill') {
            if (p.x < 0 || p.y < 0 || p.x >= S.doc.w || p.y >= S.doc.h) return;
            const contiguous = S.contiguous && !ev.shiftKey;
            for (const [mx, my] of mirrorPoints(p.x, p.y)) floodFill(cel(), mx, my, col, contiguous, alt);
            celUndo(S.frame, S.layer, before);
            pushRecent(col);
            paint(true);
            return;
        }
        if (tool === 'text') {
            const t = textPreview(p.x, p.y, col);
            if (!t.pts.length) { toast('Type the text in the bar above first'); return; }
            if (t.underPts.length) plot(cel(), t.underPts, t.under);
            plot(cel(), t.pts, col);
            celUndo(S.frame, S.layer, before);
            pushRecent(col);
            paint(true);
            return;
        }
        if (tool === 'gradient') {
            S.drag = { kind: 'gradient', x0: p.x, y0: p.y, col, alt, before };
            return;
        }
        if (tool === 'pencil' || tool === 'eraser' || tool === 'shade') {
            S.drag = { kind: 'stroke', tool, col: tool === 'eraser' ? [0, 0, 0, 0] : col, alt: tool === 'pencil' ? alt : null, last: [p.x, p.y], before, shaded: new Set(), darker: right, pp: [] };
            if (ev.shiftKey && S.lastDab) strokeTo(S.lastDab[0], S.lastDab[1], p.x, p.y);
            else strokeTo(p.x, p.y, p.x, p.y);
            return;
        }
        // line / rect / ellipse
        S.drag = { kind: 'shape', tool, col, alt, x0: p.x, y0: p.y, before };
        updateShape(p.x, p.y, ev.shiftKey);
    }
    function strokeTo(x0, y0, x1, y1) {
        const d = S.drag;
        const c = cel();
        if (d.tool === 'shade') {
            const w = S.doc.w;
            const k = (S.shadeMode === 'darken') !== d.darker ? -0.07 : 0.07;
            for (const [x, y] of brush(linePts(x0, y0, x1, y1))) {
                if (!inside(x, y)) continue;
                const key = y * w + x;
                if (d.shaded.has(key)) continue;
                d.shaded.add(key);
                const i = key * 4;
                if (!c[i + 3]) continue;
                const n = shadeColor([c[i], c[i + 1], c[i + 2], c[i + 3]], k);
                c[i] = n[0]; c[i + 1] = n[1]; c[i + 2] = n[2];
            }
        } else if (S.pixelPerfect && S.size === 1 && d.tool !== 'eraser') {
            // pixel-perfect: no doubled corners in 1 px lines
            const w = S.doc.w;
            for (const pt of linePts(x0, y0, x1, y1)) {
                const last = d.pp[d.pp.length - 1];
                if (last && last[0] === pt[0] && last[1] === pt[1]) continue;
                d.pp.push(pt);
                plot(c, brush([pt]), d.col, d.alt);
                const n = d.pp.length;
                if (n >= 3) {
                    const a = d.pp[n - 3], b = d.pp[n - 2], e = d.pp[n - 1];
                    if (Math.abs(a[0] - e[0]) === 1 && Math.abs(a[1] - e[1]) === 1 && ((b[0] === a[0] && b[1] === e[1]) || (b[1] === a[1] && b[0] === e[0]))) {
                        for (const [bx, by] of brush([b])) {
                            const i = (by * w + bx) * 4;
                            c[i] = d.before[i]; c[i + 1] = d.before[i + 1]; c[i + 2] = d.before[i + 2]; c[i + 3] = d.before[i + 3];
                        }
                        d.pp.splice(n - 2, 1);
                    }
                }
            }
        } else plot(c, brush(linePts(x0, y0, x1, y1)), d.col, d.alt);
        S.lastDab = [x1, y1];
        paint(true);
    }
    function shapePts(d, ex, ey) {
        if (d.tool === 'line') return brush(d.snap ? cleanLinePts(d.x0, d.y0, ex, ey, d.snap[0], d.snap[1]) : linePts(d.x0, d.y0, ex, ey));
        if (S.fillShape) {
            const raw = d.tool === 'rect' ? rectPts(d.x0, d.y0, ex, ey, true, S.radius) : ellipsePts(d.x0, d.y0, ex, ey, true);
            return brush(raw, 1);
        }
        return brush(d.tool === 'rect' ? rectPts(d.x0, d.y0, ex, ey, false, S.radius) : ellipsePts(d.x0, d.y0, ex, ey, false));
    }
    function updateShape(x, y, shift) {
        const d = S.drag;
        let [ex, ey] = [x, y];
        d.snap = null;
        if (shift) {
            const c = constrain(d.x0, d.y0, x, y, d.tool);
            [ex, ey] = c;
            if (c[2]) d.snap = [c[2], c[3]];
        }
        d.ex = ex; d.ey = ey;
        S.preview = { pts: shapePts(d, ex, ey), col: d.col, alt: d.alt };
        const dx = Math.abs(ex - d.x0), dy = Math.abs(ey - d.y0);
        setStatus(`${dx + 1} × ${dy + 1}` + (d.tool === 'line' && dx && dy ? `   step ${dx >= dy ? Math.round(dx / dy * 10) / 10 + ':1' : '1:' + Math.round(dy / dx * 10) / 10}` : ''));
        paint();
    }
    /* gradient from (x0, y0) to (x1, y1), first colour to second: in steps, dithered or smooth */
    function applyGradient(d, x1, y1) {
        const c = cel();
        c.set(d.before);
        const { w, h } = S.doc;
        const vx = x1 - d.x0, vy = y1 - d.y0, len2 = vx * vx + vy * vy;
        const a = d.col, b = d.alt;
        const N = Math.max(2, S.gradSteps);
        for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
            if (!inside(x, y)) continue;
            const i = (y * w + x) * 4;
            if (S.lockNow && !c[i + 3]) continue;
            let t = len2 ? ((x - d.x0) * vx + (y - d.y0) * vy) / len2 : 0;
            t = Math.max(0, Math.min(1, t));
            let col;
            if (S.gradMode === 'dither') {
                col = t > (BAYER4[(y & 3) * 4 + (x & 3)] + 0.5) / 16 ? b : a;
            } else {
                if (S.gradMode === 'steps') t = Math.min(N - 1, Math.floor(t * N)) / (N - 1);
                col = [0, 1, 2, 3].map(k => Math.round(a[k] + (b[k] - a[k]) * t));
            }
            put(c, i, col);
        }
        setStatus(`Gradient ${S.gradMode === 'steps' ? N + ' steps' : S.gradMode}`);
        paint(true);
    }
    function textPreview(x, y, col) {
        const t = textPixels(S.text, S.textScale, S.textBold);
        const pts = t.pts.map(([px, py]) => [px + x, py + y]);
        let underPts = [];
        if (S.textOutline && pts.length) {
            const set = new Set(pts.map(([px, py]) => px + ',' + py));
            const o = new Set();
            for (const [px, py] of pts) for (let j = -1; j <= 1; j++) for (let i = -1; i <= 1; i++) {
                const k = (px + i) + ',' + (py + j);
                if (!set.has(k)) o.add(k);
            }
            underPts = [...o].map(k => k.split(',').map(Number));
        }
        const under = col === S.secondary ? S.primary : S.secondary;
        return { pts, col, underPts, under: S.textOutline ? under : null, w: t.w, h: t.h };
    }
    function wandAt(x, y, add) {
        if (x < 0 || y < 0 || x >= S.doc.w || y >= S.doc.h) return;
        const full = sameColour(cel(), x, y, S.contiguous);
        if (add && S.sel) {
            const { w, h } = S.doc;
            for (let yy = 0; yy < h; yy++) for (let xx = 0; xx < w; xx++) if (selHas(S.sel, xx, yy)) full[yy * w + xx] = 1;
        }
        S.sel = maskSel(full);
        if (S.sel) setStatus(`Selected ${S.sel.mask.reduce((n, v) => n + v, 0)} px`);
        paint();
    }
    function onMove(ev) {
        if (!S) return;
        const p = toPixel(ev);
        const inPic = p.x >= 0 && p.y >= 0 && p.x < S.doc.w && p.y < S.doc.h;
        S.hover = inPic ? [p.x, p.y] : null;
        const d = S.drag;
        if (!d) {
            if (S.tool === 'text' && inPic) S.preview = textPreview(p.x, p.y, S.primary);
            else if (S.tool === 'text') S.preview = null;
            if (inPic) {
                const i = (p.y * S.doc.w + p.x) * 4, b = S.compBuf;
                setStatus(`${p.x}, ${p.y}` + (b && b[i + 3] ? `   ${rgbaToHex([b[i], b[i + 1], b[i + 2], b[i + 3]], true)}` : '   (empty)'));
            } else setStatus('');
            paint();
            return;
        }
        if (d.kind === 'pan') { S.panX = d.px + (ev.clientX - d.sx); S.panY = d.py + (ev.clientY - d.sy); paint(); return; }
        if (d.kind === 'picker') { pickAt(p.x, p.y, d.right); return; }
        if (d.kind === 'stroke') {
            if (p.x !== d.last[0] || p.y !== d.last[1]) { strokeTo(d.last[0], d.last[1], p.x, p.y); d.last = [p.x, p.y]; }
            return;
        }
        if (d.kind === 'shape') { updateShape(p.x, p.y, ev.shiftKey); return; }
        if (d.kind === 'gradient') {
            let [ex, ey] = [p.x, p.y];
            if (ev.shiftKey) [ex, ey] = Math.abs(ex - d.x0) > Math.abs(ey - d.y0) ? [ex, d.y0] : [d.x0, ey];
            d.moved = true; d.ex = ex; d.ey = ey;
            applyGradient(d, ex, ey);
            return;
        }
        if (d.kind === 'select') {
            d.moved = d.moved || p.x !== d.x0 || p.y !== d.y0;
            const ax = Math.min(d.x0, p.x), ay = Math.min(d.y0, p.y);
            S.sel = clipRect({ x: ax, y: ay, w: Math.abs(p.x - d.x0) + 1, h: Math.abs(p.y - d.y0) + 1 });
            if (S.sel) setStatus(`Selection ${S.sel.w} × ${S.sel.h}`);
            paint(); return;
        }
        if (d.kind === 'move') dragMove(p.x - d.sx, p.y - d.sy);
    }
    function onUp(ev) {
        if (!S) return;
        const d = S.drag;
        S.drag = null;
        R.view.classList.remove('panning');
        if (!d) return;
        if (d.kind === 'stroke') { celUndo(S.frame, S.layer, d.before); if (d.tool !== 'eraser' && d.tool !== 'shade') pushRecent(d.col); }
        else if (d.kind === 'shape') {
            if (S.preview) plot(cel(), S.preview.pts, d.col, d.alt);
            S.preview = null;
            celUndo(S.frame, S.layer, d.before);
            pushRecent(d.col);
            paint(true);
        } else if (d.kind === 'gradient') {
            if (!d.moved) { cel().set(d.before); paint(true); toast('Drag across the picture: from the first colour to the second'); return; }
            celUndo(S.frame, S.layer, d.before);
            pushRecent(d.col); pushRecent(d.alt);
        } else if (d.kind === 'select') {
            if (!d.moved) S.sel = null;
            paint();
        } else if (d.kind === 'move') {
            if (S.sel) S.sel = clipSel(S.sel);
            celUndo(S.frame, S.layer, d.before);
            paint(true);
        }
        try { R.canvas.releasePointerCapture(ev.pointerId); } catch (_) { /* not captured */ }
    }

    /* move: lift the selection (or the whole layer), drag it, put it down */
    function startMove(p) {
        const { w } = S.doc;
        const region = S.sel || { x: 0, y: 0, w: S.doc.w, h: S.doc.h };
        const c = cel();
        const before = c.slice();
        const float = new Uint8ClampedArray(region.w * region.h * 4);
        for (let y = 0; y < region.h; y++) for (let x = 0; x < region.w; x++) {
            if (S.sel && !selHas(S.sel, region.x + x, region.y + y)) continue;
            const si = ((region.y + y) * w + region.x + x) * 4, di = (y * region.w + x) * 4;
            float[di] = c[si]; float[di + 1] = c[si + 1]; float[di + 2] = c[si + 2]; float[di + 3] = c[si + 3];
            c[si] = c[si + 1] = c[si + 2] = c[si + 3] = 0;
        }
        S.drag = { kind: 'move', sx: p.x, sy: p.y, region, float, base: c.slice(), before, sel: S.sel };
    }
    function dragMove(dx, dy) {
        const d = S.drag;
        const { w, h } = S.doc;
        const c = cel();
        c.set(d.base);
        const r = d.region;
        for (let y = 0; y < r.h; y++) for (let x = 0; x < r.w; x++) {
            const tx = r.x + x + dx, ty = r.y + y + dy;
            if (tx < 0 || ty < 0 || tx >= w || ty >= h) continue;
            const si = (y * r.w + x) * 4;
            if (!d.float[si + 3]) continue;
            const di = (ty * w + tx) * 4;
            c[di] = d.float[si]; c[di + 1] = d.float[si + 1]; c[di + 2] = d.float[si + 2]; c[di + 3] = d.float[si + 3];
        }
        if (d.sel) S.sel = Object.assign({}, d.sel, { x: d.sel.x + dx, y: d.sel.y + dy });
        setStatus(`Move ${dx >= 0 ? '+' : ''}${dx}, ${dy >= 0 ? '+' : ''}${dy}`);
        paint(true);
    }
    /* arrow keys with the Move tool: nudge 1 px (Shift: 8 px) */
    function nudge(dx, dy) {
        startMove({ x: 0, y: 0 });
        dragMove(dx, dy);
        const d = S.drag;
        S.drag = null;
        if (S.sel) S.sel = clipSel(S.sel);
        celUndo(S.frame, S.layer, d.before);
    }

    /* ───────────── picture-wide operations ───────────── */

    function transformDoc(nw, nh, map) {
        // map(x, y) -> [sx, sy] in the old picture, or null
        const { w } = S.doc;
        S.doc.frames = S.doc.frames.map(fr => fr.map(c => {
            const out = blankCel(nw, nh);
            for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
                const s = map(x, y);
                if (!s) continue;
                const si = (s[1] * w + s[0]) * 4, di = (y * nw + x) * 4;
                out[di] = c[si]; out[di + 1] = c[si + 1]; out[di + 2] = c[si + 2]; out[di + 3] = c[si + 3];
            }
            return out;
        }));
        S.doc.w = nw; S.doc.h = nh;
    }
    function resizeCanvas(nw, nh, ax, ay) {
        const { w, h } = S.doc;
        const dx = Math.round((nw - w) * ax), dy = Math.round((nh - h) * ay);
        docOp(() => {
            transformDoc(nw, nh, (x, y) => { const sx = x - dx, sy = y - dy; return sx >= 0 && sy >= 0 && sx < w && sy < h ? [sx, sy] : null; });
            S.sel = null;
        });
        fit();
    }
    function scaleDoc(k) {
        const { w, h } = S.doc;
        const nw = Math.round(w * k), nh = Math.round(h * k);
        if (nw < 1 || nh < 1) return toast('Too small to halve');
        if (nw > MAX_SIZE || nh > MAX_SIZE) return toast(`Pictures can be up to ${MAX_SIZE} × ${MAX_SIZE}`);
        docOp(() => { transformDoc(nw, nh, (x, y) => [Math.min(w - 1, Math.floor(x / k)), Math.min(h - 1, Math.floor(y / k))]); S.sel = null; });
        fit();
    }
    /** flip / rotate: the selection on this layer (any shape), or the whole picture */
    function flipRotate(kind) {
        const s = S.sel;
        if (s) {
            const c = cel(), before = c.slice(), w = S.doc.w;
            const rot = kind === 'rotR' || kind === 'rotL';
            const nw = rot ? s.h : s.w, nh = rot ? s.w : s.h;
            const buf = new Uint8ClampedArray(nw * nh * 4), mask = new Uint8Array(nw * nh);
            for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
                let sx = x, sy = y;
                if (kind === 'flipH') sx = s.w - 1 - x;
                else if (kind === 'flipV') sy = s.h - 1 - y;
                else if (kind === 'rotR') { sx = y; sy = s.h - 1 - x; }
                else if (kind === 'rotL') { sx = s.w - 1 - y; sy = x; }
                if (!selHas(s, s.x + sx, s.y + sy)) continue;
                const si = ((s.y + sy) * w + s.x + sx) * 4, di = (y * nw + x) * 4;
                buf[di] = before[si]; buf[di + 1] = before[si + 1]; buf[di + 2] = before[si + 2]; buf[di + 3] = before[si + 3];
                mask[y * nw + x] = 1;
            }
            for (let y = 0; y < s.h; y++) for (let x = 0; x < s.w; x++) if (selHas(s, s.x + x, s.y + y)) { const i = ((s.y + y) * w + s.x + x) * 4; c[i] = c[i + 1] = c[i + 2] = c[i + 3] = 0; }
            for (let y = 0; y < nh; y++) for (let x = 0; x < nw; x++) {
                const tx = s.x + x, ty = s.y + y;
                if (!mask[y * nw + x] || tx >= w || ty >= S.doc.h) continue;
                const si = (y * nw + x) * 4, di = (ty * w + tx) * 4;
                c[di] = buf[si]; c[di + 1] = buf[si + 1]; c[di + 2] = buf[si + 2]; c[di + 3] = buf[si + 3];
            }
            S.sel = clipSel({ x: s.x, y: s.y, w: nw, h: nh, mask });
            celUndo(S.frame, S.layer, before);
            paint(true);
            return;
        }
        const { w, h } = S.doc;
        docOp(() => {
            if (kind === 'flipH') transformDoc(w, h, (x, y) => [w - 1 - x, y]);
            else if (kind === 'flipV') transformDoc(w, h, (x, y) => [x, h - 1 - y]);
            else if (kind === 'rotR') transformDoc(h, w, (x, y) => [y, h - 1 - x]);
            else if (kind === 'rotL') transformDoc(h, w, (x, y) => [w - 1 - y, x]);
        });
        if (kind === 'rotR' || kind === 'rotL') fit();
    }
    /** change this layer (inside the selection): fn(c, before, w, h) */
    function layerOp(fn) {
        S.lockNow = lockedLayer();
        const c = cel(), before = c.slice();
        fn(c, before, S.doc.w, S.doc.h);
        celUndo(S.frame, S.layer, before);
        paint(true);
    }
    const opaqueIn = (before, w, h) => (x, y) => x >= 0 && y >= 0 && x < w && y < h && before[(y * w + x) * 4 + 3] > 0;
    /** 1 px outline around everything drawn: flat second colour, or a darker shade of each edge (selective outline) */
    function outline(selective) {
        layerOp((c, before, w, h) => {
            const solid = opaqueIn(before, w, h);
            for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
                if (solid(x, y) || !inside(x, y)) continue;
                const n = [[x - 1, y], [x + 1, y], [x, y - 1], [x, y + 1]].find(([a, b]) => solid(a, b));
                if (!n) continue;
                const i = (y * w + x) * 4;
                let col = S.secondary;
                if (selective) { const j = (n[1] * w + n[0]) * 4; col = shadeColor([before[j], before[j + 1], before[j + 2], 255], -0.32); }
                c[i] = col[0]; c[i + 1] = col[1]; c[i + 2] = col[2]; c[i + 3] = col[3] || 255;
            }
        });
    }
    /** light from the top left: lighter top / left edges, darker bottom / right edges */
    function bevel() {
        layerOp((c, before, w, h) => {
            const solid = opaqueIn(before, w, h);
            for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
                if (!solid(x, y) || !inside(x, y)) continue;
                const top = !solid(x, y - 1) || !solid(x - 1, y), bottom = !solid(x, y + 1) || !solid(x + 1, y);
                if (top === bottom) continue;
                const i = (y * w + x) * 4;
                const n = shadeColor([before[i], before[i + 1], before[i + 2], before[i + 3]], top ? 0.14 : -0.16);
                c[i] = n[0]; c[i + 1] = n[1]; c[i + 2] = n[2];
            }
        });
    }
    function dropShadow() {
        layerOp((c, before, w, h) => {
            const solid = opaqueIn(before, w, h), col = S.secondary;
            for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
                if (solid(x, y) || !inside(x, y) || !solid(x - 1, y - 1)) continue;
                const i = (y * w + x) * 4;
                c[i] = col[0]; c[i + 1] = col[1]; c[i + 2] = col[2]; c[i + 3] = col[3] || 255;
            }
        });
    }
    function replaceColour() {
        const a = S.secondary, b = S.primary;
        let n = 0;
        layerOp((c, before, w, h) => {
            for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
                const i = (y * w + x) * 4;
                if (!inside(x, y)) continue;
                const hit = a[3] === 0 ? c[i + 3] === 0 : c[i] === a[0] && c[i + 1] === a[1] && c[i + 2] === a[2] && c[i + 3] === a[3];
                if (hit) { c[i] = b[0]; c[i + 1] = b[1]; c[i + 2] = b[2]; c[i + 3] = b[3]; n++; }
            }
        });
        toast(n ? `Replaced ${n} px` : `No pixels of ${rgbaToHex(a).toUpperCase()} here (the second colour)`);
    }
    /** copy one half onto the other, mirrored: left → right or top → bottom */
    function symmetric(axis) {
        layerOp((c, before, w, h) => {
            const s = S.sel || { x: 0, y: 0, w, h };
            for (let y = s.y; y < s.y + s.h; y++) for (let x = s.x; x < s.x + s.w; x++) {
                const rx = x - s.x, ry = y - s.y;
                let sx = x, sy = y;
                if (axis === 'x') { if (rx < Math.ceil(s.w / 2)) continue; sx = s.x + (s.w - 1 - rx); }
                else { if (ry < Math.ceil(s.h / 2)) continue; sy = s.y + (s.h - 1 - ry); }
                const si = (sy * w + sx) * 4, di = (y * w + x) * 4;
                c[di] = before[si]; c[di + 1] = before[si + 1]; c[di + 2] = before[si + 2]; c[di + 3] = before[si + 3];
            }
        });
    }
    /** shift everything by half the size, wrapping round: the seams of a tile end up in the middle */
    function offsetHalf() {
        const { w, h } = S.doc, dx = Math.floor(w / 2), dy = Math.floor(h / 2);
        docOp(() => transformDoc(w, h, (x, y) => [(x - dx + w) % w, (y - dy + h) % h]));
    }
    function clearArea() {
        layerOp((c, before, w, h) => {
            for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if (inside(x, y)) { const i = (y * w + x) * 4; c[i] = c[i + 1] = c[i + 2] = c[i + 3] = 0; }
        });
    }
    function copySel() {
        const r = S.sel || { x: 0, y: 0, w: S.doc.w, h: S.doc.h };
        const c = cel(), w = S.doc.w;
        const data = new Uint8ClampedArray(r.w * r.h * 4);
        for (let y = 0; y < r.h; y++) for (let x = 0; x < r.w; x++) {
            if (S.sel && !selHas(S.sel, r.x + x, r.y + y)) continue;
            const si = ((r.y + y) * w + r.x + x) * 4, di = (y * r.w + x) * 4;
            data[di] = c[si]; data[di + 1] = c[si + 1]; data[di + 2] = c[si + 2]; data[di + 3] = c[si + 3];
        }
        S.clip = { w: r.w, h: r.h, data, x: r.x, y: r.y };
        // the clipboard is shared by every picture in the window
        Clip = S.clip;
        toast(`Copied ${r.w} × ${r.h}`);
    }
    let Clip = null;
    /** paste onto a new layer, selected, with the Move tool ready */
    function pasteCel(clip, name) {
        if (S.doc.layers.length >= MAX_LAYERS) return toast(`Up to ${MAX_LAYERS} layers`);
        docOp(() => {
            const { w, h } = S.doc;
            const px = Math.max(0, Math.min(w - 1, clip.x || 0)), py = Math.max(0, Math.min(h - 1, clip.y || 0));
            const at = S.layer + 1;
            S.doc.layers.splice(at, 0, { name: name || 'Pasted', visible: true, opacity: 100 });
            S.doc.frames.forEach((fr, f) => {
                const c = blankCel(w, h);
                if (f === S.frame) {
                    for (let y = 0; y < clip.h; y++) for (let x = 0; x < clip.w; x++) {
                        const tx = px + x, ty = py + y;
                        if (tx >= w || ty >= h) continue;
                        const si = (y * clip.w + x) * 4, di = (ty * w + tx) * 4;
                        c[di] = clip.data[si]; c[di + 1] = clip.data[si + 1]; c[di + 2] = clip.data[si + 2]; c[di + 3] = clip.data[si + 3];
                    }
                }
                fr.splice(at, 0, c);
            });
            S.layer = at;
            S.sel = clipRect({ x: px, y: py, w: clip.w, h: clip.h });
        });
        setTool('move');
    }
    /** a hue-shifted ramp of the first colour: shadows lean to blue, highlights to yellow */
    function makeShades() {
        const [h, s, l] = rgbToHsl(S.primary[0], S.primary[1], S.primary[2]);
        const toward = (from, to, k) => { let d = to - from; if (d > 0.5) d -= 1; if (d < -0.5) d += 1; return (from + d * k + 1) % 1; };
        const ramp = [];
        for (let k = -3; k <= 3; k++) {
            const hh = k < 0 ? toward(h, 0.66, -k * 0.06) : k > 0 ? toward(h, 0.15, k * 0.06) : h;
            const ss = Math.max(0, Math.min(1, s + (k < 0 ? -k * 0.04 : -k * 0.05)));
            const ll = Math.max(0.03, Math.min(0.97, l + k * 0.11));
            ramp.push(rgbaToHex(hslToRgb(hh, ss, ll).concat(255)));
        }
        const list = customPalette().filter(x => !ramp.includes(x)).concat(ramp);
        setCustomPalette(list);
        S.pal = 'custom';
        renderPalette();
        toast('7 shades of the first colour added to My colours');
    }

    /* ───────────── layers and frames ───────────── */

    function addLayer() {
        if (S.doc.layers.length >= MAX_LAYERS) return toast(`Up to ${MAX_LAYERS} layers`);
        docOp(() => {
            const at = S.layer + 1;
            let n = S.doc.layers.length + 1;
            while (S.doc.layers.some(L => L.name === 'Layer ' + n)) n++;
            S.doc.layers.splice(at, 0, { name: 'Layer ' + n, visible: true, opacity: 100 });
            S.doc.frames.forEach(fr => fr.splice(at, 0, blankCel(S.doc.w, S.doc.h)));
            S.layer = at;
        });
    }
    function dupLayer() {
        if (S.doc.layers.length >= MAX_LAYERS) return toast(`Up to ${MAX_LAYERS} layers`);
        docOp(() => {
            const L = S.doc.layers[S.layer], at = S.layer + 1;
            S.doc.layers.splice(at, 0, Object.assign({}, L, { name: L.name + ' copy' }));
            S.doc.frames.forEach(fr => fr.splice(at, 0, fr[S.layer].slice()));
            S.layer = at;
        });
    }
    function delLayer() {
        if (S.doc.layers.length <= 1) return clearArea();
        docOp(() => {
            S.doc.layers.splice(S.layer, 1);
            S.doc.frames.forEach(fr => fr.splice(S.layer, 1));
            S.layer = Math.max(0, S.layer - 1);
        });
    }
    function moveLayer(dir) {
        const to = S.layer + dir;
        if (to < 0 || to >= S.doc.layers.length) return;
        docOp(() => {
            const swap = (a) => { const t = a[S.layer]; a[S.layer] = a[to]; a[to] = t; };
            swap(S.doc.layers);
            S.doc.frames.forEach(swap);
            S.layer = to;
        });
    }
    function mergeDown() {
        if (S.layer === 0) return toast('Nothing below this layer');
        docOp(() => {
            const L = S.doc.layers[S.layer];
            const below = S.doc.layers[S.layer - 1];
            S.doc.frames.forEach(fr => {
                const out = fr[S.layer - 1].slice();
                // the lower layer's opacity is baked in so the merge looks the same
                if (below.opacity < 100) for (let i = 3; i < out.length; i += 4) out[i] = Math.round(out[i] * below.opacity / 100);
                if (L.visible) blendInto(out, fr[S.layer], L.opacity / 100);
                fr[S.layer - 1] = out;
                fr.splice(S.layer, 1);
            });
            below.opacity = 100;
            S.doc.layers.splice(S.layer, 1);
            S.layer--;
        });
    }
    function addFrame(copy) {
        if (S.doc.frames.length >= MAX_FRAMES) return toast(`Up to ${MAX_FRAMES} frames`);
        docOp(() => {
            const fr = copy ? S.doc.frames[S.frame].map(c => c.slice()) : S.doc.layers.map(() => blankCel(S.doc.w, S.doc.h));
            S.doc.frames.splice(S.frame + 1, 0, fr);
            S.frame++;
        });
    }
    function delFrame() {
        if (S.doc.frames.length <= 1) return toast('A picture needs one frame');
        docOp(() => { S.doc.frames.splice(S.frame, 1); S.frame = Math.max(0, S.frame - 1); });
    }
    function moveFrame(dir) {
        const to = S.frame + dir;
        if (to < 0 || to >= S.doc.frames.length) return;
        docOp(() => { const a = S.doc.frames, t = a[S.frame]; a[S.frame] = a[to]; a[to] = t; S.frame = to; });
    }
    function goFrame(f) {
        S.frame = (f + S.doc.frames.length) % S.doc.frames.length;
        renderTimeline(); paint(true);
    }
    function togglePlay() {
        if (S.playing) return stopPlay();
        if (S.doc.frames.length < 2) return toast('Add a second frame to play an animation');
        S.playing = setInterval(() => goFrame(S.frame + 1), 1000 / Math.max(1, Math.min(30, S.doc.fps || 8)));
        renderTimeline();
    }
    function stopPlay() {
        if (S && S.playing) { clearInterval(S.playing); S.playing = null; renderTimeline(); }
    }

    /* ───────────── load and save ───────────── */

    async function docFromImages(urls) {
        const imgs = [];
        for (const u of urls.slice(0, MAX_FRAMES)) imgs.push(await loadImg(u));
        const w = Math.min(MAX_SIZE, imgs[0].naturalWidth), h = Math.min(MAX_SIZE, imgs[0].naturalHeight);
        return { w, h, fps: 8, layers: [{ name: 'Layer 1', visible: true, opacity: 100 }], frames: imgs.map(im => [imgToCel(im, w, h)]) };
    }
    async function docFromSaved(saved) {
        const d = { w: saved.w, h: saved.h, fps: saved.fps || 8, layers: saved.layers.map(L => ({ name: String(L.name || 'Layer'), visible: L.visible !== false, opacity: Math.max(0, Math.min(100, +L.opacity || 100)), lock: !!L.lock })), frames: [] };
        for (const fr of saved.frames) {
            const row = [];
            for (let l = 0; l < d.layers.length; l++) {
                const u = fr[l];
                row.push(u ? imgToCel(await loadImg(u), d.w, d.h) : blankCel(d.w, d.h));
            }
            d.frames.push(row);
        }
        return d;
    }
    function docFromStarter(id) {
        const st = STARTERS[id] || STARTERS.blank32;
        const P = st.make(S ? S.primary : [92, 158, 58, 255]);
        return { w: P.w, h: P.h, fps: 8, layers: [{ name: 'Layer 1', visible: true, opacity: 100 }], frames: [[P.cel]] };
    }
    function pageResult(d, name) {
        const frames = d.frames.map((_, f) => celToUrl(compositeDoc(d, f), d.w, d.h));
        const out = { name: String(name || '').trim() || 'pixel_art', w: d.w, h: d.h, data: frames[0], frames, fps: d.fps, doc: null };
        // layers are kept only when there is more than one (a single layer is the picture itself)
        if (d.layers.length > 1) {
            out.doc = {
                v: 1, w: d.w, h: d.h, fps: d.fps, hash: hashStr(frames[0]),
                layers: d.layers.map(L => ({ name: L.name, visible: L.visible, opacity: L.opacity, lock: !!L.lock })),
                frames: d.frames.map(fr => fr.map(c => (isEmpty(c) ? '' : celToUrl(c, d.w, d.h)))),
            };
        }
        return out;
    }
    /** the first picture is the result; the other pictures of the window come in `extra` */
    function result() {
        stashPage();
        // edited: the picture was drawn on in this window (an untouched tab can be skipped)
        const all = S.pages.map(p => Object.assign(pageResult(p.doc, p.name), { edited: (p.undo || []).length > 0 }, p.id != null ? { id: p.id } : {}));
        const first = all[0];
        first.extra = all.slice(1);
        return first;
    }

    /* ───────────── UI ───────────── */

    function toast(msg) {
        if (!R) return;
        R.toast.textContent = msg;
        R.toast.classList.add('show');
        clearTimeout(R.toastT);
        R.toastT = setTimeout(() => R && R.toast.classList.remove('show'), 2400);
    }
    function setStatus(t) { if (R) R.pos.textContent = t; }
    function esc(s) { return String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]); }

    function buildDom(opts) {
        const root = document.createElement('div');
        root.className = 'kps';
        root.setAttribute('role', 'dialog');
        root.setAttribute('aria-modal', 'true');
        root.setAttribute('aria-label', 'Pixel Studio');
        root.innerHTML = `
          <div class="kps-top">
            <div class="kps-brand">Pixel Studio</div>
            <label class="kps-namebox"><span>Name</span><input class="kps-name" spellcheck="false" maxlength="48" aria-label="Picture name"></label>
            <span class="kps-dims" title="Picture size in pixels"></span>
            <nav class="kps-menus">
              <button type="button" data-menu="file">File</button>
              <button type="button" data-menu="edit">Edit</button>
              <button type="button" data-menu="image">Image</button>
              <button type="button" data-menu="starters">Starters</button>
            </nav>
            <div class="kps-grow"></div>
            <button type="button" class="kps-ib" data-a="keys" title="Keyboard shortcuts (?)" aria-label="Keyboard shortcuts">${icon('keys')}</button>
            <button type="button" class="kps-ib" data-a="undo" title="Undo (Ctrl+Z)" aria-label="Undo">${icon('undo')}</button>
            <button type="button" class="kps-ib flip" data-a="redo" title="Redo (Ctrl+Y)" aria-label="Redo">${icon('undo')}</button>
            <span class="kps-sep"></span>
            <button type="button" class="kps-btn" data-a="cancel">Cancel</button>
            <button type="button" class="kps-btn primary" data-a="save" title="Ctrl+S">${esc(opts.saveLabel || 'Save')}</button>
          </div>
          <div class="kps-opts"></div>
          <div class="kps-pages" role="tablist" aria-label="Pictures"></div>
          <div class="kps-main">
            <div class="kps-tools" role="toolbar" aria-label="Tools">
              ${TOOLS.map(([id, label, key]) => `<button type="button" class="kps-tool" data-tool="${id}" title="${label} (${key})" aria-label="${label}">${icon(id)}</button>`).join('')}
              <div class="kps-tools-gap"></div>
              <div class="kps-swatches" title="Left click draws with the first colour, right click with the second">
                <button type="button" class="kps-sw kps-sw2" data-a="pick2" aria-label="Second colour"></button>
                <button type="button" class="kps-sw kps-sw1" data-a="pick1" aria-label="First colour"></button>
                <button type="button" class="kps-swap" data-a="swap" title="Swap colours (X)" aria-label="Swap colours">${icon('swap')}</button>
              </div>
            </div>
            <div class="kps-view" tabindex="-1"><canvas class="kps-canvas" tabindex="0" aria-label="Drawing canvas"></canvas><div class="kps-toast" role="status"></div></div>
            <aside class="kps-side">
              <section class="kps-panel">
                <header>Colour</header>
                <div class="kps-color-row">
                  <input type="color" class="kps-cpick" aria-label="First colour">
                  <input class="kps-hex" spellcheck="false" maxlength="9" aria-label="Hex colour">
                </div>
                <label class="kps-range"><span>Alpha</span><input type="range" class="kps-alpha" min="0" max="255" step="1"><output class="kps-alpha-v"></output></label>
                <div class="kps-recent-wrap"><span>Recent</span><div class="kps-recent"></div></div>
                <div class="kps-palhead">
                  <select class="kps-palsel" aria-label="Palette"></select>
                  <button type="button" class="kps-ib sm" data-a="shades" title="Make 7 shades of the first colour (hue-shifted ramp)" aria-label="Make shades">${icon('gradient')}</button>
                  <button type="button" class="kps-ib sm" data-a="pal-add" title="Keep the first colour in My colours" aria-label="Add colour">${icon('plus')}</button>
                </div>
                <div class="kps-pal" role="listbox" aria-label="Palette colours"></div>
              </section>
              <section class="kps-panel">
                <header>Preview <span class="kps-hbtns"><button type="button" class="kps-chip xs" data-a="tiled" title="Show the picture as tiles, to check that it repeats without seams">Tiles</button></span></header>
                <div class="kps-prevrow"><div class="kps-prevbox"><canvas class="kps-prev"></canvas></div><div class="kps-prev1box" title="Real size (1×)"><canvas class="kps-prev1"></canvas><span>1×</span></div></div>
                <div class="kps-previnfo"></div>
              </section>
              <section class="kps-panel kps-layers-panel">
                <header>Layers
                  <span class="kps-hbtns">
                    <button type="button" class="kps-ib sm" data-a="layer-add" title="New layer (Shift+N)" aria-label="New layer">${icon('plus')}</button>
                    <button type="button" class="kps-ib sm" data-a="layer-dup" title="Duplicate layer" aria-label="Duplicate layer">${icon('dup')}</button>
                    <button type="button" class="kps-ib sm" data-a="layer-up" title="Move up" aria-label="Move layer up">${icon('up')}</button>
                    <button type="button" class="kps-ib sm" data-a="layer-down" title="Move down" aria-label="Move layer down">${icon('down')}</button>
                    <button type="button" class="kps-ib sm" data-a="layer-merge" title="Merge down" aria-label="Merge down">${icon('merge')}</button>
                    <button type="button" class="kps-ib sm" data-a="layer-del" title="Delete layer" aria-label="Delete layer">${icon('trash')}</button>
                  </span>
                </header>
                <ul class="kps-layers"></ul>
                <label class="kps-range"><span>Opacity</span><input type="range" class="kps-lop" min="0" max="100" step="5"><output class="kps-lop-v"></output></label>
              </section>
            </aside>
          </div>
          <div class="kps-timeline">
            <div class="kps-tl-btns">
              <button type="button" class="kps-ib" data-a="play" title="Play / stop (Enter)" aria-label="Play">${icon('play')}</button>
              <button type="button" class="kps-ib" data-a="frame-prev" title="Previous frame (,)" aria-label="Previous frame">${icon('prev')}</button>
              <button type="button" class="kps-ib" data-a="frame-next" title="Next frame (.)" aria-label="Next frame">${icon('next')}</button>
              <label class="kps-fps" title="Frames per second">FPS <input type="number" class="kps-fpsin" min="1" max="30" step="1"></label>
              <button type="button" class="kps-ib kps-tog" data-a="onion" title="Onion skin: see the frame before" aria-label="Onion skin">${icon('onion')}</button>
            </div>
            <div class="kps-frames" role="listbox" aria-label="Frames"></div>
            <div class="kps-tl-btns">
              <button type="button" class="kps-btn sm" data-a="frame-add" title="New empty frame">+ Frame</button>
              <button type="button" class="kps-btn sm" data-a="frame-dup" title="Copy this frame (Shift+F)">Copy</button>
              <button type="button" class="kps-ib" data-a="frame-left" title="Move frame left" aria-label="Move frame left">${icon('prev')}</button>
              <button type="button" class="kps-ib" data-a="frame-right" title="Move frame right" aria-label="Move frame right">${icon('next')}</button>
              <button type="button" class="kps-ib" data-a="frame-del" title="Delete frame" aria-label="Delete frame">${icon('trash')}</button>
            </div>
          </div>
          <div class="kps-status"><span class="kps-pos"></span><span class="kps-hint"></span><span class="kps-zoomv"></span></div>
          <input type="color" class="kps-hidden-color" tabindex="-1" aria-hidden="true">`;
        const q = (s) => root.querySelector(s);
        return {
            root, q,
            name: q('.kps-name'), dims: q('.kps-dims'), opts: q('.kps-opts'), pages: q('.kps-pages'), view: q('.kps-view'), canvas: q('.kps-canvas'),
            toast: q('.kps-toast'), cpick: q('.kps-cpick'), hex: q('.kps-hex'), alpha: q('.kps-alpha'), alphaV: q('.kps-alpha-v'),
            recent: q('.kps-recent'), palsel: q('.kps-palsel'), pal: q('.kps-pal'), preview: q('.kps-prev'), preview1: q('.kps-prev1'), previewInfo: q('.kps-previnfo'),
            layers: q('.kps-layers'), lop: q('.kps-lop'), lopV: q('.kps-lop-v'), frames: q('.kps-frames'), fps: q('.kps-fpsin'),
            pos: q('.kps-pos'), hint: q('.kps-hint'), zoomv: q('.kps-zoomv'), sw1: q('.kps-sw1'), sw2: q('.kps-sw2'),
            hiddenColor: q('.kps-hidden-color'),
        };
    }

    const HINTS = {
        pencil: 'Left: first colour · Right: second · Shift+click: straight line from the last dot · Alt: pick a colour · [ ] size',
        eraser: 'Drag to clear pixels · [ ] brush size',
        fill: 'Fills the area of the same colour · Shift: every pixel of that colour · works with Mirror',
        gradient: 'Drag from where the first colour starts to where the second ends · Lock see-through pixels on the layer to shade only what is drawn',
        shade: 'Drag over pixels to make them lighter · Right drag: darker',
        line: 'Drag to draw · Shift: clean pixel steps (1:1, 1:2, 1:3, flat)',
        rect: 'Drag to draw · Shift: square',
        ellipse: 'Drag to draw · Shift: circle',
        text: 'Type above, then click where the text starts · Right click: second colour',
        picker: 'Left: first colour · Right: second colour · Alt with any brush does the same',
        select: 'Drag to select · Ctrl+A all · Ctrl+D none · Delete clears · Ctrl+C / Ctrl+V copy and paste (new layer)',
        wand: 'Click a colour to select it · Shift+click adds · "Only touching pixels" off: that colour everywhere',
        move: 'Drag the selection, or the whole layer · Arrow keys move 1 px (Shift: 8)',
    };

    function setTool(t) {
        if (!TOOLS.some(x => x[0] === t)) return;
        S.tool = t;
        if (t !== 'text' && S.preview && !S.drag) S.preview = null;
        R.root.querySelectorAll('.kps-tool').forEach(b => b.classList.toggle('active', b.dataset.tool === t));
        R.view.dataset.tool = t;
        refreshOpts();
        R.hint.textContent = HINTS[t] || '';
        savePrefs();
        paint();
        if (t === 'text') { const inp = R.opts.querySelector('.kps-textin'); if (inp && !S.text) inp.focus(); }
    }

    function refreshOpts() {
        if (!R) return;
        const t = S.tool;
        const tog = (a, on, label, title) => `<button type="button" class="kps-chip${on ? ' on' : ''}" data-a="${a}" aria-pressed="${on}" title="${title || label}">${label}</button>`;
        const seg = (key, cur, items) => `<span class="kps-seg">${items.map(([v, l, tip]) => `<button type="button" class="${cur === v ? 'on' : ''}" data-set="${key}" data-val="${v}"${tip ? ` title="${tip}"` : ''}>${l}</button>`).join('')}</span>`;
        let h = '';
        if (BRUSHED.includes(t)) {
            h += `<label class="kps-opt">Size <input type="range" class="kps-size" min="1" max="8" value="${S.size}" aria-label="Brush size"><output>${S.size}</output></label>`;
            h += tog('round', S.round, 'Round tip', 'Round brush from size 3');
        }
        if (['pencil', 'eraser', 'shade', 'line', 'rect', 'ellipse', 'fill'].includes(t)) {
            h += '<span class="kps-optsep"></span>';
            h += tog('mirrorX', S.mirrorX, 'Mirror ↔', 'Draw on both halves, left and right (Shift+M)');
            h += tog('mirrorY', S.mirrorY, 'Mirror ↕', 'Draw on both halves, top and bottom');
        }
        if (t === 'pencil') {
            h += '<span class="kps-optsep"></span>';
            h += tog('pixelPerfect', S.pixelPerfect, 'Pixel-perfect', 'Removes doubled corners from 1 px lines');
        }
        if (['pencil', 'line', 'rect', 'ellipse', 'fill'].includes(t)) h += tog('dither', S.pattern === 'dither', 'Dither', 'Checkerboard of the first and second colour');
        if (t === 'rect' || t === 'ellipse') h += tog('fillShape', S.fillShape, 'Filled', 'Fill the shape');
        if (t === 'rect') h += `<label class="kps-opt">Corners <input type="number" class="kps-radius" min="0" max="16" value="${S.radius}" aria-label="Corner radius"></label>`;
        if (t === 'fill' || t === 'wand') h += tog('contiguous', S.contiguous, 'Only touching pixels', 'Off: every pixel of that colour in the layer');
        if (t === 'shade') h += seg('shadeMode', S.shadeMode, [['lighten', 'Lighten'], ['darken', 'Darken']]);
        if (t === 'gradient') {
            h += seg('gradMode', S.gradMode, [['steps', 'Steps', 'Bands of colour (crisp pixel art)'], ['dither', 'Dither', 'Ordered dither between the two colours'], ['smooth', 'Smooth']]);
            if (S.gradMode === 'steps') h += `<label class="kps-opt">Bands <input type="number" class="kps-steps" min="2" max="12" value="${S.gradSteps}" aria-label="Bands"></label>`;
        }
        if (t === 'text') {
            h += `<label class="kps-opt">Text <input class="kps-textin" value="${esc(S.text)}" maxlength="60" spellcheck="false" placeholder="HP 20/20" aria-label="Text to draw"></label>`;
            h += `<label class="kps-opt">Scale <select class="kps-tscale" aria-label="Text scale">${[1, 2, 3].map(n => `<option value="${n}"${S.textScale === n ? ' selected' : ''}>${n}×</option>`).join('')}</select></label>`;
            h += tog('textBold', S.textBold, 'Bold') + tog('textOutline', S.textOutline, 'Outline', 'An outline in the other colour, easy to read on any background');
        }
        if (t === 'select' || t === 'move' || t === 'wand') {
            h += `<button type="button" class="kps-chip" data-a="sel-all">Select all</button><button type="button" class="kps-chip" data-a="sel-none">Deselect</button>`;
            h += `<button type="button" class="kps-chip" data-a="flipH">Flip ↔</button><button type="button" class="kps-chip" data-a="flipV">Flip ↕</button><button type="button" class="kps-chip" data-a="rotR">Rotate 90°</button>`;
        }
        h += '<div class="kps-grow"></div>';
        h += tog('grid', S.grid, 'Pixel grid', 'Lines between pixels (from 6× zoom) · #');
        h += `<label class="kps-opt">Tiles <select class="kps-tile" aria-label="Tile grid">${[0, 4, 8, 9, 16, 32].map(n => `<option value="${n}"${S.tile === n ? ' selected' : ''}>${n ? n + ' px' : 'Off'}</option>`).join('')}</select></label>`;
        h += tog('tiledView', S.tiledView, 'Wrap view', 'Repeat the picture around itself on the canvas');
        h += `<span class="kps-zoom"><button type="button" class="kps-ib sm" data-a="zoom-out" title="Zoom out (-)" aria-label="Zoom out">−</button><button type="button" class="kps-zoomlabel" data-a="fit" title="Fit to window (0)">${S.zoom * 100}%</button><button type="button" class="kps-ib sm" data-a="zoom-in" title="Zoom in (+)" aria-label="Zoom in">+</button></span>`;
        R.opts.innerHTML = h;
        R.zoomv.textContent = `Zoom ${S.zoom}×`;
    }

    function refreshTop() {
        if (!R) return;
        R.dims.textContent = `${S.doc.w} × ${S.doc.h}`;
        R.q('[data-a="undo"]').disabled = !S.undo.length;
        R.q('[data-a="redo"]').disabled = !S.redo.length;
    }

    function renderColors() {
        R.sw1.style.setProperty('--c', css(S.primary));
        R.sw2.style.setProperty('--c', css(S.secondary));
        R.cpick.value = rgbaToHex(S.primary);
        if (document.activeElement !== R.hex) R.hex.value = rgbaToHex(S.primary, true).toUpperCase();
        R.alpha.value = S.primary[3];
        R.alphaV.textContent = Math.round(S.primary[3] / 2.55) + '%';
        const cur = rgbaToHex(S.primary);
        R.root.querySelectorAll('.kps-pc').forEach(b => b.classList.toggle('on', b.dataset.hex === cur));
        savePrefs();
    }
    function renderRecent() {
        if (!R) return;
        const list = S.recent || [];
        R.recent.innerHTML = list.length ? list.map(hx => `<button type="button" class="kps-pc" data-hex="${esc(hx)}" style="--c:${esc(hx)}" title="${esc(hx.toUpperCase())}"></button>`).join('') : '<span class="kps-empty">Colours you draw with show here</span>';
    }
    function usedColours() {
        const seen = new Map();
        for (const fr of S.doc.frames) for (const c of fr) {
            for (let i = 0; i < c.length && seen.size < 96; i += 4) if (c[i + 3]) { const hx = rgbaToHex([c[i], c[i + 1], c[i + 2]]); seen.set(hx, (seen.get(hx) || 0) + 1); }
        }
        return [...seen.entries()].sort((a, b) => b[1] - a[1]).map(e => e[0]).slice(0, 64);
    }
    function renderPalette() {
        const id = S.pal;
        R.palsel.innerHTML = Object.keys(PAL_NAMES).map(k => `<option value="${k}"${k === id ? ' selected' : ''}>${PAL_NAMES[k]}</option>`).join('');
        const list = id === 'custom' ? customPalette() : id === 'used' ? usedColours() : (PALETTES[id] || PALETTES.studio);
        R.pal.innerHTML = list.length
            ? list.map(hx => `<button type="button" class="kps-pc" role="option" data-hex="${esc(hx)}" style="--c:${esc(hx)}" title="${esc(hx.toUpperCase())}${id === 'custom' ? ' · Alt+click removes' : ''}"></button>`).join('')
            : `<div class="kps-empty">${id === 'custom' ? 'Press + to keep the first colour here, or make shades.' : 'Nothing drawn yet.'}</div>`;
        renderRecent();
        renderColors();
    }
    function renderSide() {
        R.layers.innerHTML = S.doc.layers.map((L, l) => ({ L, l })).reverse().map(({ L, l }) => `
            <li class="kps-layer${l === S.layer ? ' active' : ''}${L.visible ? '' : ' hidden'}" data-layer="${l}" role="option" aria-selected="${l === S.layer}">
              <button type="button" class="kps-eye" data-eye="${l}" title="${L.visible ? 'Hide' : 'Show'}" aria-label="${L.visible ? 'Hide' : 'Show'} ${esc(L.name)}">${icon('eye')}</button>
              <canvas class="kps-lthumb" data-lthumb="${l}" width="24" height="24"></canvas>
              <span class="kps-lname" title="Double-click to rename">${esc(L.name)}</span>
              ${L.opacity < 100 ? `<span class="kps-lop-tag">${L.opacity}%</span>` : ''}
              <button type="button" class="kps-eye kps-lock${L.lock ? ' on' : ''}" data-lock="${l}" title="${L.lock ? 'Unlock' : 'Lock'} see-through pixels: paint only on what is already drawn" aria-label="Lock see-through pixels" aria-pressed="${!!L.lock}">${icon('lock')}</button>
            </li>`).join('');
        const L = S.doc.layers[S.layer];
        R.lop.value = L.opacity;
        R.lopV.textContent = L.opacity + '%';
        thumbs();
    }
    function drawThumb(cv, data, w, h) {
        const x = cv.getContext('2d');
        x.imageSmoothingEnabled = false;
        x.clearRect(0, 0, cv.width, cv.height);
        const k = Math.min(cv.width / w, cv.height / h);
        const dw = Math.max(1, Math.round(w * k)), dh = Math.max(1, Math.round(h * k));
        x.drawImage(celToCanvas(data, w, h), Math.floor((cv.width - dw) / 2), Math.floor((cv.height - dh) / 2), dw, dh);
    }
    function thumbs() {
        if (!R) return;
        const { w, h } = S.doc;
        R.layers.querySelectorAll('[data-lthumb]').forEach(cv => drawThumb(cv, cel(S.frame, +cv.dataset.lthumb), w, h));
        R.frames.querySelectorAll('[data-fthumb]').forEach(cv => drawThumb(cv, composite(+cv.dataset.fthumb), w, h));
    }
    function renderTimeline() {
        R.frames.innerHTML = S.doc.frames.map((_, f) => `<button type="button" class="kps-frame${f === S.frame ? ' active' : ''}" data-frame="${f}" role="option" aria-selected="${f === S.frame}" title="Frame ${f + 1}"><canvas data-fthumb="${f}" width="40" height="40"></canvas><span>${f + 1}</span></button>`).join('');
        R.fps.value = S.doc.fps;
        const play = R.q('[data-a="play"]');
        play.innerHTML = icon(S.playing ? 'stop' : 'play');
        play.classList.toggle('on', !!S.playing);
        R.q('[data-a="onion"]').classList.toggle('on', !!S.onionOn);
        R.root.classList.toggle('kps-one-frame', S.doc.frames.length < 2);
        thumbs();
    }

    /* small menus */
    function openMenu(btn, items) {
        closeMenu();
        const m = document.createElement('div');
        m.className = 'kps-menu';
        m.setAttribute('role', 'menu');
        m.innerHTML = items.map(it => it === '-' ? '<div class="kps-menu-sep"></div>'
            : it.head ? `<div class="kps-menu-head">${esc(it.head)}</div>`
                : `<button type="button" role="menuitem" data-mi="${esc(it.id)}"${it.disabled ? ' disabled' : ''}><span>${esc(it.label)}</span>${it.key ? `<kbd>${esc(it.key)}</kbd>` : ''}</button>`).join('');
        R.root.appendChild(m);
        const r = btn.getBoundingClientRect(), rr = R.root.getBoundingClientRect();
        m.style.left = Math.min(r.left - rr.left, rr.width - m.offsetWidth - 8) + 'px';
        m.style.top = (r.bottom - rr.top + 2) + 'px';
        m.style.maxHeight = (rr.height - (r.bottom - rr.top) - 12) + 'px';
        btn.classList.add('open');
        S.menu = { el: m, btn, items };
        m.addEventListener('click', (e) => {
            const b = e.target.closest('[data-mi]');
            if (!b) return;
            const it = items.find(x => x.id === b.dataset.mi);
            closeMenu();
            if (it && it.run) it.run();
        });
        const first = m.querySelector('button');
        if (first) first.focus();
    }
    function closeMenu() {
        if (S && S.menu) { S.menu.el.remove(); S.menu.btn.classList.remove('open'); S.menu = null; }
    }
    function starterItems(run) {
        const out = [];
        let group = '';
        for (const [id, st] of Object.entries(STARTERS)) {
            if (st.group !== group) { group = st.group; out.push({ head: group }); }
            out.push({ id: 'st-' + id, label: st.label, run: () => run(id) });
        }
        return out;
    }
    function menuItems(which) {
        if (which === 'file') return [
            { id: 'new', label: 'New picture in this tab…', run: newDialog },
            { id: 'newtab', label: 'Another picture (new tab)', key: 'Ctrl+N', run: () => addPage(newDocOf(S.doc.w, S.doc.h, S.doc.fps)) },
            { id: 'import', label: 'Import PNG…', run: importPng },
            '-',
            { id: 'export', label: 'Export this frame as PNG', run: () => exportPng(false) },
            { id: 'strip', label: 'Export all frames as a strip', run: () => exportPng(true), disabled: S.doc.frames.length < 2 },
        ];
        if (which === 'edit') return [
            { id: 'undo', label: 'Undo', key: 'Ctrl+Z', run: undo, disabled: !S.undo.length },
            { id: 'redo', label: 'Redo', key: 'Ctrl+Y', run: redo, disabled: !S.redo.length },
            '-',
            { id: 'copy', label: 'Copy', key: 'Ctrl+C', run: copySel },
            { id: 'cut', label: 'Cut', key: 'Ctrl+X', run: () => { copySel(); clearArea(); } },
            { id: 'paste', label: 'Paste as a new layer', key: 'Ctrl+V', run: () => (Clip ? pasteCel(Clip) : toast('Copy something first')), disabled: !Clip },
            '-',
            { id: 'all', label: 'Select all', key: 'Ctrl+A', run: selectAll },
            { id: 'none', label: 'Deselect', key: 'Ctrl+D', run: deselect },
            { id: 'invert', label: 'Invert selection', key: 'Ctrl+I', run: invertSel },
            { id: 'opaque', label: 'Select what is drawn on this layer', run: selectOpaque },
        ];
        if (which === 'image') return [
            { id: 'canvas', label: 'Canvas size…', run: canvasDialog },
            { id: 'x2', label: 'Scale ×2', run: () => scaleDoc(2) },
            { id: 'half', label: 'Scale ½', run: () => scaleDoc(0.5) },
            '-',
            { id: 'flipH', label: 'Flip left ↔ right', key: 'Shift+H', run: () => flipRotate('flipH') },
            { id: 'flipV', label: 'Flip top ↕ bottom', key: 'Shift+V', run: () => flipRotate('flipV') },
            { id: 'rotR', label: 'Rotate 90° right', key: 'Shift+R', run: () => flipRotate('rotR') },
            { id: 'rotL', label: 'Rotate 90° left', run: () => flipRotate('rotL') },
            { id: 'symX', label: 'Make symmetric: left half → right', run: () => symmetric('x') },
            { id: 'symY', label: 'Make symmetric: top half → bottom', run: () => symmetric('y') },
            { id: 'wrap', label: 'Offset by half (check tile seams)', run: offsetHalf },
            '-',
            { id: 'adjust', label: 'Adjust colours…', key: 'Ctrl+U', run: adjustDialog },
            { id: 'replace', label: 'Replace second colour with first', run: replaceColour },
            { id: 'outline', label: 'Outline (second colour)', run: () => outline(false) },
            { id: 'selout', label: 'Outline: darker shade of each edge', run: () => outline(true) },
            { id: 'bevel', label: 'Bevel (light from top left)', run: bevel },
            { id: 'shadow', label: 'Drop shadow (second colour)', run: dropShadow },
            { id: 'clear', label: S.sel ? 'Clear selection' : 'Clear layer', key: 'Del', run: clearArea },
        ];
        if (which === 'pages') return [
            { id: 'pg-blank', label: `Blank ${S.doc.w} × ${S.doc.h}`, run: () => addPage(newDocOf(S.doc.w, S.doc.h, S.doc.fps)) },
            { id: 'pg-copy', label: 'Copy of this picture', run: () => { stashPage(); addPage(cloneDoc(S.doc), freePageName(String(R.name.value || 'pixel').replace(/_\d+$/, ''))); } },
            '-',
        ].concat(starterItems((id) => addPage(docFromStarter(id), freePageName(/^blank/.test(id) ? 'pixel' : id))));
        return starterItems(useStarter);
    }
    function invertSel() {
        const { w, h } = S.doc, full = new Uint8Array(w * h);
        for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) full[y * w + x] = S.sel && selHas(S.sel, x, y) ? 0 : 1;
        S.sel = maskSel(full);
        paint();
    }
    function selectOpaque() {
        const { w, h } = S.doc, c = cel(), full = new Uint8Array(w * h);
        for (let k = 0; k < w * h; k++) full[k] = c[k * 4 + 3] ? 1 : 0;
        S.sel = maskSel(full);
        if (!S.sel) toast('Nothing drawn on this layer');
        paint();
    }

    /* a small form inside the window (no browser dialogs: the desktop app has none) */
    function formDialog(title, bodyHtml, okLabel, onOk, onCancel) {
        const back = document.createElement('div');
        back.className = 'kps-dlg-back';
        back.innerHTML = `<form class="kps-dlg" role="dialog" aria-label="${esc(title)}"><header>${esc(title)}</header><div class="kps-dlg-body">${bodyHtml}</div><footer>${okLabel ? '<button type="button" class="kps-btn" data-x>Cancel</button>' : ''}<button type="submit" class="kps-btn primary">${esc(okLabel || 'Close')}</button></footer></form>`;
        R.root.appendChild(back);
        const form = back.querySelector('form');
        const close = () => { back.remove(); S.dialog = null; R.canvas.focus(); };
        const cancel = () => { close(); if (onCancel) onCancel(); };
        S.dialog = { close: cancel };
        const x = back.querySelector('[data-x]');
        if (x) x.onclick = cancel;
        back.addEventListener('pointerdown', (e) => { if (e.target === back) cancel(); });
        form.onsubmit = (e) => { e.preventDefault(); if (!onOk || onOk(form) !== false) close(); };
        const first = form.querySelector('input:not([type=range]),select,button[type=submit]');
        if (first) { first.focus(); if (first.select) first.select(); }
        return form;
    }
    function confirmDialog(title, text, okLabel, onOk) {
        formDialog(title, `<p>${esc(text)}</p>`, okLabel, () => { onOk(); });
    }
    function sizeFields(w, h) {
        return `<div class="kps-dlg-row"><label>Width <input name="w" type="number" min="1" max="${MAX_SIZE}" value="${w}" required></label>
                <span class="kps-x">×</span><label>Height <input name="h" type="number" min="1" max="${MAX_SIZE}" value="${h}" required></label></div>`;
    }
    function readSize(form) {
        const w = Math.round(+form.w.value), h = Math.round(+form.h.value);
        if (!(w >= 1 && h >= 1 && w <= MAX_SIZE && h <= MAX_SIZE)) { toast(`Size must be 1 to ${MAX_SIZE}`); return null; }
        return { w, h };
    }
    function canvasDialog() {
        const anchors = ['0,0', '0.5,0', '1,0', '0,0.5', '0.5,0.5', '1,0.5', '0,1', '0.5,1', '1,1'];
        formDialog('Canvas size', `${sizeFields(S.doc.w, S.doc.h)}
            <div class="kps-dlg-sub">Keep the picture at</div>
            <div class="kps-anchor">${anchors.map((a, i) => `<label><input type="radio" name="anchor" value="${a}"${i === 0 ? ' checked' : ''}><span></span></label>`).join('')}</div>
            <p class="kps-dlg-note">Pixels outside the new size are cut off. Use Image → Scale to make the drawing bigger.</p>`, 'Resize', (f) => {
            const s = readSize(f);
            if (!s) return false;
            const [ax, ay] = String(f.anchor.value).split(',').map(Number);
            resizeCanvas(s.w, s.h, ax, ay);
        });
    }
    function newDialog() {
        const presets = [[16, 16], [32, 32], [64, 64], [128, 128], [80, 8], [182, 22]];
        const form = formDialog('New picture', `${sizeFields(32, 32)}
            <div class="kps-dlg-sub">Common sizes</div>
            <div class="kps-presets">${presets.map(([w, h]) => `<button type="button" class="kps-chip" data-ps="${w},${h}">${w} × ${h}</button>`).join('')}</div>
            <p class="kps-dlg-note">Replaces the picture in this tab (Undo brings it back). File → Another picture opens a new tab instead.</p>`, 'Create', (f) => {
            const s = readSize(f);
            if (!s) return false;
            replaceDoc(newDocOf(s.w, s.h, S.doc.fps));
        });
        form.querySelectorAll('[data-ps]').forEach(b => b.addEventListener('click', () => { const [w, h] = b.dataset.ps.split(','); form.w.value = w; form.h.value = h; }));
    }
    /** hue / saturation / brightness / contrast of this layer (or the selection), shown live */
    function adjustDialog() {
        S.lockNow = false;
        const c = cel(), before = c.slice();
        const { w, h } = S.doc;
        const apply = (f) => {
            const dh = (+f.hue.value) / 360, ds = (+f.sat.value) / 100, dl = (+f.light.value) / 100, dc = 1 + (+f.contrast.value) / 100;
            c.set(before);
            for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
                const i = (y * w + x) * 4;
                if (!before[i + 3] || !inside(x, y)) continue;
                let [hh, ss, ll] = rgbToHsl(before[i], before[i + 1], before[i + 2]);
                hh = (hh + dh + 1) % 1;
                ss = Math.max(0, Math.min(1, ss + ds));
                ll = Math.max(0, Math.min(1, (ll - 0.5) * dc + 0.5 + dl));
                const n = hslToRgb(hh, ss, ll);
                c[i] = n[0]; c[i + 1] = n[1]; c[i + 2] = n[2];
            }
            f.querySelectorAll('output').forEach(o => { o.textContent = f[o.dataset.for].value; });
            paint(true);
        };
        const row = (name, label, min, max) => `<label class="kps-range wide"><span>${label}</span><input type="range" name="${name}" min="${min}" max="${max}" value="0"><output data-for="${name}">0</output></label>`;
        const form = formDialog('Adjust colours', `${row('hue', 'Hue', -180, 180)}${row('sat', 'Saturation', -100, 100)}${row('light', 'Brightness', -100, 100)}${row('contrast', 'Contrast', -100, 100)}
            <p class="kps-dlg-note">Changes ${S.sel ? 'the selection' : 'this layer'}. Quick way to recolour a starter.</p>`, 'Apply', () => {
            celUndo(S.frame, S.layer, before);
        }, () => { c.set(before); paint(true); });
        form.addEventListener('input', () => apply(form));
    }
    function keysDialog() {
        const rows = [
            ['Tools', TOOLS.map(([, l, k]) => `<kbd>${k}</kbd> ${esc(l)}`).join('<br>')],
            ['Drawing', '<kbd>Left</kbd> first colour · <kbd>Right</kbd> second<br><kbd>X</kbd> swap colours<br><kbd>Alt</kbd> pick a colour while drawing<br><kbd>[</kbd> <kbd>]</kbd> brush size<br><kbd>Shift</kbd> straight / clean lines, squares, circles<br><kbd>Shift+M</kbd> mirror left ↔ right'],
            ['Selection', '<kbd>Ctrl+A</kbd> all · <kbd>Ctrl+D</kbd> none · <kbd>Ctrl+I</kbd> invert<br><kbd>Ctrl+C</kbd> <kbd>Ctrl+X</kbd> <kbd>Ctrl+V</kbd> copy, cut, paste<br><kbd>Del</kbd> clear · <kbd>Arrows</kbd> nudge (Move tool)<br><kbd>Shift+H</kbd> <kbd>Shift+V</kbd> flip · <kbd>Shift+R</kbd> rotate'],
            ['View and pictures', '<kbd>Space</kbd>+drag or middle drag: pan<br><kbd>Wheel</kbd> <kbd>+</kbd> <kbd>-</kbd> zoom · <kbd>0</kbd> fit · <kbd>#</kbd> grid<br><kbd>Ctrl+N</kbd> another picture · <kbd>Ctrl+PgUp/PgDn</kbd> switch<br><kbd>,</kbd> <kbd>.</kbd> frames · <kbd>Enter</kbd> play · <kbd>Shift+F</kbd> copy frame<br><kbd>Shift+N</kbd> new layer · <kbd>Ctrl+U</kbd> adjust colours<br><kbd>Ctrl+Z</kbd> <kbd>Ctrl+Y</kbd> undo, redo · <kbd>Ctrl+S</kbd> save'],
        ];
        const form = formDialog('Keyboard shortcuts', `<div class="kps-keys">${rows.map(([t, b]) => `<section><h4>${t}</h4><p>${b}</p></section>`).join('')}</div>`, null, null);
        form.classList.add('wide');
    }
    function replaceDoc(d) {
        docOp(() => { S.doc = d; S.layer = 0; S.frame = 0; S.sel = null; });
        fit();
    }
    function useStarter(id) {
        const st = STARTERS[id];
        replaceDoc(docFromStarter(id));
        if (/^blank/.test(id)) toast('New blank picture'); else toast((st.hint || st.label) + '  (colour: your first colour)');
        if (!R.name.value.trim() || R.name.dataset.auto === '1') { R.name.value = /^blank/.test(id) ? 'pixel_art' : id; R.name.dataset.auto = '1'; renderPages(); }
    }
    function importPng() {
        const input = document.createElement('input');
        input.type = 'file';
        input.multiple = true;
        input.accept = 'image/png,image/gif,image/webp,image/jpeg';
        input.onchange = async () => {
            const files = Array.from(input.files || []);
            for (const [i, f] of files.entries()) {
                try {
                    const url = await new Promise((res, rej) => { const fr = new FileReader(); fr.onload = () => res(fr.result); fr.onerror = rej; fr.readAsDataURL(f); });
                    const name = f.name.replace(/\.[^.]+$/, '');
                    // several files: each one in its own tab
                    if (i > 0) { const img = await loadImg(url); if (img.naturalWidth <= MAX_SIZE && img.naturalHeight <= MAX_SIZE) addPage(newDocOf(img.naturalWidth, img.naturalHeight, 8), name); else continue; }
                    await importUrl(url, name);
                } catch (e) { toast('Could not open ' + f.name); }
            }
        };
        input.click();
    }
    async function importUrl(url, name) {
        const img = await loadImg(url);
        const iw = img.naturalWidth, ih = img.naturalHeight;
        const pristine = S.doc.layers.length === 1 && S.doc.frames.length === 1 && isEmpty(S.doc.frames[0][0]);
        if (pristine) {
            if (iw > MAX_SIZE || ih > MAX_SIZE) return toast(`Pictures can be up to ${MAX_SIZE} × ${MAX_SIZE}`);
            replaceDoc({ w: iw, h: ih, fps: S.doc.fps, layers: [{ name: name || 'Layer 1', visible: true, opacity: 100 }], frames: [[imgToCel(img, iw, ih)]] });
            if (!R.name.value.trim() || R.name.dataset.auto === '1') { R.name.value = name || 'pixel_art'; renderPages(); }
            return;
        }
        const w = Math.min(iw, S.doc.w), h = Math.min(ih, S.doc.h);
        pasteCel({ w, h, data: imgToCel(img, w, h), x: 0, y: 0 }, name || 'Imported');
        if (iw > S.doc.w || ih > S.doc.h) toast('The picture was bigger than the canvas and was cut. Image → Canvas size makes room.');
    }
    function exportPng(strip) {
        const { w, h } = S.doc;
        let url;
        if (strip) {
            const c = document.createElement('canvas');
            c.width = w * S.doc.frames.length; c.height = h;
            const x = c.getContext('2d');
            S.doc.frames.forEach((_, f) => x.drawImage(celToCanvas(composite(f), w, h), f * w, 0));
            url = c.toDataURL('image/png');
        } else url = celToUrl(composite(S.frame), w, h);
        const a = document.createElement('a');
        a.href = url;
        a.download = (R.name.value.trim() || 'pixel_art').replace(/[^a-zA-Z0-9_.-]+/g, '_') + (strip ? '_strip' : '') + '.png';
        document.body.appendChild(a); a.click(); a.remove();
    }

    /* ───────────── events ───────────── */

    function swapColours() { const t = S.primary; S.primary = S.secondary; S.secondary = t; renderColors(); }
    function onClick(e) {
        const t = e.target.closest('button,[data-layer],[data-frame],[data-page]');
        if (!t || !R.root.contains(t)) return;
        if (t.dataset.menu) {
            if (S.menu && S.menu.btn === t) return closeMenu();
            return openMenu(t, menuItems(t.dataset.menu));
        }
        if (t.dataset.pageX != null) { e.stopPropagation(); return closePage(+t.dataset.pageX); }
        if (t.dataset.page != null) return switchPage(+t.dataset.page);
        if (t.dataset.tool) return setTool(t.dataset.tool);
        if (t.dataset.set) { S[t.dataset.set] = t.dataset.val; refreshOpts(); savePrefs(); return; }
        if (t.dataset.eye != null) {
            const l = +t.dataset.eye;
            docOp(() => { S.doc.layers[l].visible = !S.doc.layers[l].visible; });
            return;
        }
        if (t.dataset.lock != null) {
            const l = +t.dataset.lock;
            docOp(() => { S.doc.layers[l].lock = !S.doc.layers[l].lock; });
            toast(S.doc.layers[l].lock ? 'Locked: brushes now paint only on pixels already drawn' : 'Unlocked');
            return;
        }
        if (t.dataset.layer != null && !t.dataset.a) { S.layer = +t.dataset.layer; renderSide(); return; }
        if (t.dataset.frame != null) { stopPlay(); goFrame(+t.dataset.frame); return; }
        if (t.classList.contains('kps-pc')) {
            const c = hexToRgba(t.dataset.hex);
            if (e.altKey && S.pal === 'custom' && t.closest('.kps-pal')) {
                setCustomPalette(customPalette().filter(x => x !== t.dataset.hex));
                return renderPalette();
            }
            if (c) { S.primary = c; renderColors(); }
            return;
        }
        const a = t.dataset.a;
        if (!a) return;
        const flip = (k) => () => { S[k] = !S[k]; refreshOpts(); savePrefs(); paint(); };
        const acts = {
            undo, redo, keys: keysDialog,
            cancel: () => close(false),
            save: () => close(true),
            swap: swapColours,
            pick1: () => R.cpick.click(),
            pick2: () => { R.hiddenColor.value = rgbaToHex(S.secondary); R.hiddenColor.click(); },
            'pal-add': () => {
                const hx = rgbaToHex(S.primary);
                setCustomPalette(customPalette().filter(x => x !== hx).concat([hx]));
                S.pal = 'custom'; renderPalette();
            },
            shades: makeShades,
            tiled: () => { S.tiled = !S.tiled; t.classList.toggle('on', S.tiled); savePrefs(); paint(true); },
            'layer-add': addLayer, 'layer-dup': dupLayer, 'layer-del': delLayer,
            'layer-up': () => moveLayer(1), 'layer-down': () => moveLayer(-1), 'layer-merge': mergeDown,
            'frame-add': () => addFrame(false), 'frame-dup': () => addFrame(true), 'frame-del': delFrame,
            'frame-left': () => moveFrame(-1), 'frame-right': () => moveFrame(1),
            'frame-prev': () => { stopPlay(); goFrame(S.frame - 1); }, 'frame-next': () => { stopPlay(); goFrame(S.frame + 1); },
            play: togglePlay,
            onion: () => { S.onionOn = !S.onionOn; renderTimeline(); paint(true); },
            mirrorX: flip('mirrorX'), mirrorY: flip('mirrorY'), fillShape: flip('fillShape'), contiguous: flip('contiguous'),
            grid: flip('grid'), round: flip('round'), pixelPerfect: flip('pixelPerfect'), textBold: flip('textBold'), textOutline: flip('textOutline'),
            tiledView: flip('tiledView'),
            dither: () => { S.pattern = S.pattern === 'dither' ? 'solid' : 'dither'; refreshOpts(); savePrefs(); },
            'sel-all': selectAll, 'sel-none': deselect,
            flipH: () => flipRotate('flipH'), flipV: () => flipRotate('flipV'), rotR: () => flipRotate('rotR'),
            'zoom-in': () => zoomStep(1), 'zoom-out': () => zoomStep(-1), fit,
        };
        if (acts[a]) acts[a]();
    }

    function onKey(e) {
        if (!S) return;
        // the app behind must not see any key while the window is open
        e.stopImmediatePropagation();
        if (e.type === 'keyup') { if (e.code === 'Space') { S.spaceDown = false; R.view.classList.remove('can-pan'); } return; }
        const typing = /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName) && !['range', 'color', 'radio', 'checkbox'].includes(e.target.type);
        if (e.key === 'Escape') {
            e.preventDefault();
            if (S.dialog) return S.dialog.close();
            if (S.menu) return closeMenu();
            if (typing) { e.target.blur(); R.canvas.focus(); return; }
            if (S.sel) return deselect();
            return;
        }
        if (S.dialog) return;
        if (typing) { if (e.key === 'Enter' && e.target.classList.contains('kps-textin')) { e.preventDefault(); R.canvas.focus(); } return; }
        const k = e.key.toLowerCase(), ctrl = e.ctrlKey || e.metaKey;
        if (e.code === 'Space') { e.preventDefault(); S.spaceDown = true; R.view.classList.add('can-pan'); return; }
        if (ctrl) {
            const map = {
                z: () => (e.shiftKey ? redo() : undo()), y: redo, s: () => close(true),
                a: selectAll, d: deselect, i: invertSel, c: copySel, x: () => { copySel(); clearArea(); },
                v: () => { if (Clip) pasteCel(Clip); }, u: adjustDialog,
                n: () => addPage(newDocOf(S.doc.w, S.doc.h, S.doc.fps)),
                pageup: () => switchPage(S.page - 1), pagedown: () => switchPage(S.page + 1),
            };
            if (map[k]) { e.preventDefault(); map[k](); }
            return;
        }
        if (S.menu) return;
        if (e.shiftKey) {
            const sh = { h: () => flipRotate('flipH'), v: () => flipRotate('flipV'), r: () => flipRotate('rotR'), m: () => { S.mirrorX = !S.mirrorX; refreshOpts(); paint(); }, n: addLayer, f: () => addFrame(true), '?': keysDialog };
            if (sh[k]) { e.preventDefault(); return sh[k](); }
        }
        const tool = TOOLS.find(x => x[2].toLowerCase() === k);
        if (tool && !e.altKey && !e.shiftKey) { e.preventDefault(); return setTool(tool[0]); }
        if (S.tool === 'move' && /^Arrow/.test(e.key)) {
            e.preventDefault();
            const n = e.shiftKey ? 8 : 1;
            const d = { ArrowLeft: [-n, 0], ArrowRight: [n, 0], ArrowUp: [0, -n], ArrowDown: [0, n] }[e.key];
            return nudge(d[0], d[1]);
        }
        const keys = {
            x: swapColours,
            '[': () => { S.size = Math.max(1, S.size - 1); refreshOpts(); paint(); savePrefs(); },
            ']': () => { S.size = Math.min(8, S.size + 1); refreshOpts(); paint(); savePrefs(); },
            '+': () => zoomStep(1), '=': () => zoomStep(1), '-': () => zoomStep(-1), '0': fit,
            ',': () => { stopPlay(); goFrame(S.frame - 1); }, '.': () => { stopPlay(); goFrame(S.frame + 1); },
            '#': () => { S.grid = !S.grid; refreshOpts(); paint(); },
            '?': keysDialog,
            delete: clearArea, backspace: clearArea,
            enter: togglePlay,
        };
        if (keys[k]) { e.preventDefault(); keys[k](); }
    }

    function onPaste(e) {
        if (!S || S.dialog) return;
        if (/^(INPUT|TEXTAREA)$/.test((e.target || {}).tagName || '')) return;
        const items = Array.from((e.clipboardData && e.clipboardData.items) || []);
        const it = items.find(i => /^image\//.test(i.type));
        if (!it) return;
        e.preventDefault();
        e.stopImmediatePropagation();
        const fr = new FileReader();
        fr.onload = () => importUrl(fr.result, 'Pasted').catch(() => toast('Could not paste that picture'));
        fr.readAsDataURL(it.getAsFile());
    }

    function bind() {
        const root = R.root;
        root.addEventListener('click', onClick);
        root.addEventListener('dblclick', (e) => {
            const nm = e.target.closest('.kps-lname');
            if (!nm) return;
            const l = +nm.closest('[data-layer]').dataset.layer;
            const inp = document.createElement('input');
            inp.className = 'kps-lrename';
            inp.value = S.doc.layers[l].name;
            inp.maxLength = 32;
            nm.replaceWith(inp);
            inp.focus(); inp.select();
            let done = false;
            const finish = (ok) => {
                if (done) return; done = true;
                const v = inp.value.trim();
                if (ok && v && v !== S.doc.layers[l].name) docOp(() => { S.doc.layers[l].name = v; });
                else renderSide();
            };
            inp.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') finish(true); if (ev.key === 'Escape') { ev.stopPropagation(); finish(false); } });
            inp.addEventListener('blur', () => finish(true));
        });
        root.addEventListener('pointerdown', (e) => { if (S.menu && !e.target.closest('.kps-menu') && !e.target.closest('[data-menu]')) closeMenu(); });
        root.addEventListener('contextmenu', (e) => { if (e.target.closest('.kps-view,.kps-pal,.kps-recent')) e.preventDefault(); });
        root.addEventListener('contextmenu', (e) => {
            const b = e.target.closest('.kps-pc');
            if (!b) return;
            const c = hexToRgba(b.dataset.hex);
            if (c) { S.secondary = c; renderColors(); }
        });
        const cv = R.canvas;
        cv.addEventListener('pointerdown', onDown);
        cv.addEventListener('pointermove', onMove);
        cv.addEventListener('pointerup', onUp);
        cv.addEventListener('pointercancel', onUp);
        cv.addEventListener('pointerleave', () => { S.hover = null; if (!S.drag) { setStatus(''); if (S.tool === 'text') S.preview = null; } paint(); });
        R.view.addEventListener('wheel', (e) => {
            e.preventDefault();
            const r = R.canvas.getBoundingClientRect();
            if (e.shiftKey && !e.ctrlKey) { S.panX -= e.deltaY; paint(); return; }
            zoomStep(e.deltaY < 0 ? 1 : -1, e.clientX - r.left, e.clientY - r.top);
        }, { passive: false });
        R.cpick.addEventListener('input', () => { const c = hexToRgba(R.cpick.value, S.primary[3] || 255); if (c) { S.primary = c; renderColors(); } });
        R.hiddenColor.addEventListener('input', () => { const c = hexToRgba(R.hiddenColor.value, S.secondary[3] || 255); if (c) { S.secondary = c; renderColors(); } });
        R.hex.addEventListener('change', () => { const c = hexToRgba(R.hex.value); if (c) S.primary = c; renderColors(); });
        R.alpha.addEventListener('input', () => { S.primary = [S.primary[0], S.primary[1], S.primary[2], +R.alpha.value]; renderColors(); });
        R.palsel.addEventListener('change', () => { S.pal = R.palsel.value; renderPalette(); savePrefs(); });
        R.fps.addEventListener('change', () => {
            const v = Math.max(1, Math.min(30, Math.round(+R.fps.value) || 8));
            S.doc.fps = v; R.fps.value = v; S.dirty = true;
            if (S.playing) { stopPlay(); togglePlay(); }
        });
        let lopBefore = null;
        R.lop.addEventListener('pointerdown', () => { lopBefore = cloneDoc(S.doc); });
        R.lop.addEventListener('input', () => { S.doc.layers[S.layer].opacity = +R.lop.value; R.lopV.textContent = R.lop.value + '%'; paint(true); });
        R.lop.addEventListener('change', () => {
            const before = lopBefore || cloneDoc(S.doc);
            lopBefore = null;
            pushUndo({ t: 'doc', before, after: cloneDoc(S.doc) });
            renderSide();
        });
        R.opts.addEventListener('input', (e) => {
            const el = e.target;
            if (el.classList.contains('kps-size')) { S.size = +el.value; el.nextElementSibling.textContent = S.size; }
            else if (el.classList.contains('kps-textin')) { S.text = el.value; }
            else if (el.classList.contains('kps-radius')) { S.radius = Math.max(0, Math.min(16, Math.round(+el.value) || 0)); }
            else if (el.classList.contains('kps-steps')) { S.gradSteps = Math.max(2, Math.min(12, Math.round(+el.value) || 4)); }
            savePrefs();
        });
        R.opts.addEventListener('change', (e) => {
            const el = e.target;
            if (el.classList.contains('kps-tile')) { S.tile = +el.value; paint(); }
            if (el.classList.contains('kps-tscale')) { S.textScale = +el.value; }
            savePrefs();
        });
        R.name.addEventListener('input', () => {
            R.name.dataset.auto = '0';
            S.pages[S.page].auto = false;
            const tab = R.pages.querySelector(`[data-page="${S.page}"] span`);
            if (tab) tab.textContent = R.name.value;
        });
        window.addEventListener('keydown', onKey, true);
        window.addEventListener('keyup', onKey, true);
        window.addEventListener('paste', onPaste, true);
        S.onResize = () => paint();
        window.addEventListener('resize', S.onResize);
        S.ro = new ResizeObserver(() => paint());
        S.ro.observe(R.view);
        S.antsT = setInterval(() => { if (S && S.sel) { S.ants = ((S.ants || 0) + 1) % 8; paint(); } }, 120);
    }

    function teardown() {
        window.removeEventListener('keydown', onKey, true);
        window.removeEventListener('keyup', onKey, true);
        window.removeEventListener('paste', onPaste, true);
        window.removeEventListener('resize', S.onResize);
        if (S.ro) S.ro.disconnect();
        clearInterval(S.antsT);
        stopPlay();
        savePrefs();
        R.root.remove();
        document.documentElement.classList.remove('kps-open');
        if (S.prevFocus && S.prevFocus.focus) try { S.prevFocus.focus(); } catch (_) { /* gone */ }
        S = null; R = null;
    }

    /** empty frames in animations: { page index: [frame indexes] } (pictures with only empty frames are left alone) */
    function emptyFrames() {
        stashPage();
        const out = {};
        S.pages.forEach((p, i) => {
            if (p.doc.frames.length < 2) return;
            const empty = p.doc.frames.map((_, f) => f).filter(f => isEmpty(compositeDoc(p.doc, f)));
            if (empty.length && empty.length < p.doc.frames.length) out[i] = empty;
        });
        return out;
    }
    function dropEmptyFrames(map) {
        for (const [i, list] of Object.entries(map)) {
            const p = S.pages[+i];
            p.doc.frames = p.doc.frames.filter((_, f) => !list.includes(f));
            p.frame = 0;
        }
        loadPage(S.page);
    }
    function close(save, checked) {
        if (!S || S.drag) return;
        if (save && !checked) {
            const empty = emptyFrames();
            const n = Object.values(empty).reduce((a, l) => a + l.length, 0);
            if (n) {
                const where = Object.entries(empty).map(([i, l]) => `${S.pages[+i].name}: frame ${l.map(f => f + 1).join(', ')}`).join(' · ');
                const form = formDialog('Empty frames', `<p>${n} frame${n > 1 ? 's are' : ' is'} empty (${esc(where)}). In game an empty frame makes the picture blink out.</p>
                    <p class="kps-dlg-note">Keep them only if the blink is on purpose.</p>`, 'Remove empty frames and save', () => {
                    dropEmptyFrames(empty);
                    setTimeout(() => close(true, true), 0);
                });
                const keep = document.createElement('button');
                keep.type = 'button'; keep.className = 'kps-btn'; keep.textContent = 'Keep them';
                keep.onclick = () => { S.dialog.close(); close(true, true); };
                form.querySelector('footer').insertBefore(keep, form.querySelector('footer [type=submit]'));
                return;
            }
        }
        if (save) {
            const out = result();
            const cb = S.onSave;
            teardown();
            try { if (cb) cb(out); } catch (err) { console.error('Pixel Studio: save failed', err); }
            return;
        }
        if (S.dirty) {
            confirmDialog('Close without saving?', S.pages.length > 1 ? `Your ${S.pages.length} pictures have changes that are not saved.` : 'Your drawing has changes that are not saved.', 'Close', () => { const cb = S.onCancel; teardown(); if (cb) cb(); });
            return;
        }
        const cb = S.onCancel;
        teardown();
        if (cb) cb();
    }

    /* ───────────── open ───────────── */

    async function open(opts) {
        opts = opts || {};
        if (S) { toast('Pixel Studio is already open'); return false; }
        const p = prefs();
        S = {
            doc: null, layer: 0, frame: 0, tool: TOOLS.some(t => t[0] === p.tool) ? p.tool : 'pencil', size: p.size || 1,
            mirrorX: false, mirrorY: false, fillShape: !!p.fillShape, contiguous: p.contiguous !== false, shadeMode: 'lighten',
            pattern: p.pattern === 'dither' ? 'dither' : 'solid', pixelPerfect: p.pixelPerfect !== false, round: !!p.round, radius: +p.radius || 0,
            gradMode: ['steps', 'dither', 'smooth'].includes(p.gradMode) ? p.gradMode : 'steps', gradSteps: +p.gradSteps || 4,
            text: typeof p.text === 'string' ? p.text : '', textScale: +p.textScale || 1, textBold: !!p.textBold, textOutline: !!p.textOutline,
            primary: Array.isArray(p.primary) ? p.primary : [92, 158, 58, 255], secondary: Array.isArray(p.secondary) ? p.secondary : [20, 20, 24, 255],
            recent: Array.isArray(p.recent) ? p.recent.slice(0, 12) : [], tiled: !!p.tiled, tiledView: false,
            zoom: 8, panX: 0, panY: 0, grid: p.grid !== false, tile: +p.tile || 0, pal: p.pal || 'studio',
            undo: [], redo: [], dirty: false, sel: null, onionOn: false, playing: null,
            pages: [], page: 0,
            onSave: opts.onSave, onCancel: opts.onCancel, prevFocus: document.activeElement,
        };
        // one picture (opts itself) or several (opts.pages: same fields each, plus an id that comes back in the result)
        const specs = Array.isArray(opts.pages) && opts.pages.length ? opts.pages.slice(0, MAX_PAGES) : [opts];
        try {
            for (const o of specs) {
                let doc;
                if (o.doc && o.doc.v === 1 && o.doc.layers && o.doc.frames && (!o.doc.hash || !o.image || o.doc.hash === hashStr(o.image))) {
                    doc = await docFromSaved(o.doc);
                } else if (o.frames && o.frames.length) {
                    doc = await docFromImages(o.frames);
                } else if (o.image) {
                    doc = await docFromImages([o.image]).catch(() => null);
                }
                if (!doc && o.starter) doc = docFromStarter(o.starter);
                if (!doc) {
                    const w = Math.max(1, Math.min(MAX_SIZE, o.w | 0 || 32)), h = Math.max(1, Math.min(MAX_SIZE, o.h | 0 || 32));
                    doc = newDocOf(w, h, 8);
                }
                if (o.fps) doc.fps = Math.max(1, Math.min(30, Math.round(o.fps)));
                const editing = o.target != null ? !!o.target : !!(o.image || (o.frames && o.frames.length));
                S.pages.push({ doc, undo: [], redo: [], name: o.name || 'pixel_art', auto: !o.name, target: editing, id: o.id, label: o.label });
            }
        } catch (err) {
            S = null;
            throw err;
        }
        // open each picture on its first frame that has something drawn
        for (const pg of S.pages) {
            const k = pg.doc.frames.findIndex((_, f) => !isEmpty(compositeDoc(pg.doc, f)));
            pg.frame = k > 0 ? k : 0;
        }
        S.doc = S.pages[0].doc; S.undo = S.pages[0].undo; S.redo = S.pages[0].redo; S.frame = S.pages[0].frame;
        R = buildDom(opts);
        R.name.value = S.pages[0].name;
        R.name.dataset.auto = S.pages[0].auto ? '1' : '0';
        if (opts.title) R.q('.kps-brand').textContent = opts.title;
        if (S.tiled) R.q('[data-a="tiled"]').classList.add('on');
        document.body.appendChild(R.root);
        document.documentElement.classList.add('kps-open');
        ensureCompCanvas();
        bind();
        setTool(S.tool);
        renderPalette();
        renderSide();
        renderTimeline();
        renderPages();
        refreshTop();
        requestAnimationFrame(() => { if (S) { fit(); paint(true); R.canvas.focus(); } });
        return true;
    }

    /** a small menu next to a button outside the window (HUD tool strip): items {label, hint, run} */
    function menuAt(anchor, items) {
        document.querySelectorAll('.kps-float-menu').forEach(m => m.remove());
        const m = document.createElement('div');
        m.className = 'kps-menu kps-float-menu';
        m.setAttribute('role', 'menu');
        m.innerHTML = items.map((it, i) => `<button type="button" role="menuitem" data-i="${i}"><span>${esc(it.label)}</span>${it.hint ? `<small>${esc(it.hint)}</small>` : ''}</button>`).join('');
        document.body.appendChild(m);
        const r = anchor.getBoundingClientRect(), mw = m.offsetWidth, mh = m.offsetHeight;
        let left = r.right + 6, top = r.top;
        if (left + mw > window.innerWidth - 8) { left = Math.max(8, r.left); top = r.bottom + 4; }
        m.style.left = left + 'px';
        m.style.top = Math.max(8, Math.min(top, window.innerHeight - mh - 8)) + 'px';
        const done = () => {
            m.remove();
            document.removeEventListener('pointerdown', outside, true);
            window.removeEventListener('keydown', key, true);
        };
        const outside = (e) => { if (!m.contains(e.target)) done(); };
        const key = (e) => {
            if (e.key === 'Escape') { e.preventDefault(); e.stopImmediatePropagation(); done(); anchor.focus(); }
            else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
                e.preventDefault(); e.stopImmediatePropagation();
                const bs = [...m.querySelectorAll('button')], i = bs.indexOf(document.activeElement);
                bs[(i + (e.key === 'ArrowDown' ? 1 : -1) + bs.length) % bs.length].focus();
            }
        };
        m.addEventListener('click', (e) => {
            const b = e.target.closest('[data-i]');
            if (!b) return;
            done();
            const it = items[+b.dataset.i];
            if (it && it.run) it.run();
        });
        setTimeout(() => document.addEventListener('pointerdown', outside, true), 0);
        window.addEventListener('keydown', key, true);
        m.querySelector('button').focus();
    }

    /** the pictures open right now, flattened like a save (for the MCP live bridge: pixel_studio "read") */
    function snapshot() {
        if (!S) return [];
        stashPage();
        return S.pages.map(p => Object.assign(pageResult(p.doc, p.name), p.id != null ? { id: p.id } : {}));
    }

    window.KzPixelStudio = {
        open,
        menuAt,
        snapshot,
        isOpen: () => !!S,
        starters: () => Object.entries(STARTERS).map(([id, s]) => ({ id, label: s.label, group: s.group })),
        hash: hashStr,
        /* for tests */
        _internals: { linePts, cleanLinePts, rectPts, ellipsePts, constrain, textPixels, hexToRgba, rgbaToHex, shadeColor, blendInto, STARTERS },
    };
})();
