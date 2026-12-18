/* ========================================
   GUI Studio — UI Presets
   Ready-made pieces in the style of the new Bedrock UI (flat faces, 1 px dark outline,
   a darker "lip" under raised buttons that sinks when pressed):
     • Every picture is drawn here in code at the element's exact size (1 GUI px = 1 picture px),
       in any colour and state (normal / hover / pressed / disabled, on / off). Nothing is copied
       from the game or from other tools.
     • Imported 9-slice textures: a folder of PNGs with Bedrock-style .json files
       ({ "nineslice_size": n | [l, t, r, b], "base_size": [w, h] }) is kept on this computer
       (localStorage) and stretched to any size the same way the game does.
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};

    /* ───────────── colour ───────────── */

    const hexRgb = (h) => { const v = parseInt(String(h || '#000000').replace('#', '').padEnd(6, '0').slice(0, 6), 16); return [(v >> 16) & 255, (v >> 8) & 255, v & 255]; };
    const rgbHex = (r, g, b) => '#' + [r, g, b].map(x => Math.max(0, Math.min(255, Math.round(x))).toString(16).padStart(2, '0')).join('');
    const mix = (a, b, t) => { const A = hexRgb(a), B = hexRgb(b); return rgbHex(A[0] + (B[0] - A[0]) * t, A[1] + (B[1] - A[1]) * t, A[2] + (B[2] - A[2]) * t); };
    const lum = (h) => { const [r, g, b] = hexRgb(h); return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255; };
    const OUT = '#1e1e1f', WHITE = '#ffffff', BLACK = '#000000';

    const COLORS = [
        ['green', 'Green', '#3c8527'], ['stone', 'Stone', '#48494a'], ['light', 'Light', '#d0d1d4'],
        ['white', 'White', '#f4f4f5'], ['dark', 'Dark', '#262627'], ['red', 'Red', '#c33636'],
        ['orange', 'Orange', '#e5822a'], ['gold', 'Gold', '#e8b52c'], ['lime', 'Lime', '#7cc43a'],
        ['turquoise', 'Turquoise', '#1d9e9e'], ['blue', 'Blue', '#2e6be6'], ['navy', 'Navy', '#283c7a'],
        ['purple', 'Purple', '#8648d8'], ['pink', 'Pink', '#e0559f'], ['brown', 'Brown', '#7a5232']
    ];
    const colorOf = (o) => {
        if (o.color === 'custom') return o.custom || '#3c8527';
        const c = COLORS.find(x => x[0] === o.color);
        return c ? c[2] : '#3c8527';
    };

    /** Shades for one piece in one state */
    function pal(hex, st) {
        const dis = st === 'disabled';
        const base = dis ? mix(mix(hex, '#808080', 0.75), '#3a3b3c', 0.35) : hex;
        const light = lum(base) > 0.72;
        const face = st === 'hover' ? (light ? mix(base, BLACK, 0.07) : mix(base, WHITE, 0.16)) : base;
        return {
            face,
            lip: mix(base, BLACK, light ? 0.3 : 0.45),
            hi: dis ? face : mix(face, WHITE, light ? 0.55 : 0.28),
            lo: mix(face, BLACK, 0.12),
            out: dis ? '#2b2b2c' : OUT,
            ink: dis ? '#9a9b9d' : lum(face) > 0.6 ? OUT : WHITE,
            dis
        };
    }

    /* ───────────── pixel helpers ───────────── */

    const Buf = (w, h) => new GS.Templates.Buf(w, h);
    function frame(B, x, y, w, h, c, a) {
        B.rect(x, y, w, 1, c, a); B.rect(x, y + h - 1, w, 1, c, a);
        B.rect(x, y + 1, 1, h - 2, c, a); B.rect(x + w - 1, y + 1, 1, h - 2, c, a);
    }
    /** clear the 4 corner pixels (1 px rounded look) */
    function nick(B, x, y, w, h) {
        [[x, y], [x + w - 1, y], [x, y + h - 1], [x + w - 1, y + h - 1]].forEach(([i, j]) => {
            if (i < 0 || j < 0 || i >= B.w || j >= B.h) return;
            const k = (j * B.w + i) * 4; B.d[k] = B.d[k + 1] = B.d[k + 2] = B.d[k + 3] = 0;
        });
    }

    /** 7×7 (or smaller) glyphs, '#' = ink */
    const GLYPHS = {
        up: ['...#...', '..###..', '.#####.', '#######', '..###..', '..###..', '..###..'],
        down: ['..###..', '..###..', '..###..', '#######', '.#####.', '..###..', '...#...'],
        left: ['...#...', '..##...', '.######', '#######', '.######', '..##...', '...#...'],
        right: ['...#...', '...##..', '######.', '#######', '######.', '...##..', '...#...'],
        close: ['##...##', '###.###', '.#####.', '..###..', '.#####.', '###.###', '##...##'],
        back: ['..#....', '.##....', '#######', '.##...#', '..#...#', '......#', '..#####'],
        check: ['......#', '.....##', '#...##.', '##.##..', '.###...', '..#....', '.......'],
        plus: ['..###..', '..###..', '#######', '#######', '#######', '..###..', '..###..'],
        minus: ['.......', '.......', '#######', '#######', '#######', '.......', '.......'],
        menu: ['#######', '#######', '.......', '#######', '.......', '#######', '#######'],
        chevron: ['#.....#', '##...##', '.##.##.', '..###..', '...#...'],
        info: ['..###..', '..###..', '.......', '.####..', '..###..', '..###..', '.#####.'],
        warn: ['...#...', '..###..', '..#.#..', '.##.##.', '.#####.', '##.#.##', '#######'],
        star: ['...#...', '..###..', '#######', '.#####.', '..###..', '.##.##.', '.#...#.'],
        heart: ['.##.##.', '#######', '#######', '#######', '.#####.', '..###..', '...#...'],
        gear: ['..#.#..', '.#####.', '###.###', '##...##', '###.###', '.#####.', '..#.#..'],
        search: ['.###...', '#...#..', '#...#..', '#...#..', '.####..', '....##.', '.....##'],
        home: ['...#...', '..###..', '.#####.', '#######', '.##.##.', '.##.##.', '.##.##.']
    };
    const GLYPH_LABELS = { up: 'Arrow up', down: 'Arrow down', left: 'Arrow left', right: 'Arrow right', close: 'Close', back: 'Back', check: 'Check', plus: 'Plus', minus: 'Minus', menu: 'Menu', chevron: 'Chevron', info: 'Info', warn: 'Warning', star: 'Star', heart: 'Heart', gear: 'Settings', search: 'Search', home: 'Home' };

    /** draw a glyph, `s` picture px per glyph px, centred in the box */
    function glyph(B, name, bx, by, bw, bh, s, col, shadow) {
        const g = GLYPHS[name] || GLYPHS.check;
        const gw = g[0].length * s, gh = g.length * s;
        const ox = bx + Math.floor((bw - gw) / 2), oy = by + Math.floor((bh - gh) / 2);
        const put = (dx, dy, c, a) => g.forEach((row, j) => [...row].forEach((ch, i) => { if (ch === '#') B.rect(ox + i * s + dx, oy + j * s + dy, s, s, c, a); }));
        if (shadow) put(Math.max(1, s >> 1), Math.max(1, s >> 1), BLACK, 0.35);
        put(0, 0, col);
    }
    const glyphScale = (box) => Math.max(1, Math.floor(box / 9));

    /* ───────────── pieces ───────────── */

    /** raised button with a lip that sinks when pressed */
    function raised(B, x, y, w, h, p, st, o) {
        const L = Math.max(1, Math.min(o.depth > 0 ? o.depth | 0 : (h >= 18 ? 3 : 2), Math.floor(h / 4)));
        const sink = st === 'pressed' ? L - 1 : 0;
        const top = y + sink, H = h - sink, lip = st === 'pressed' ? 1 : L;
        frame(B, x, top, w, H, p.out);
        B.rect(x + 1, top + H - 1 - lip, w - 2, lip, p.lip);
        const fh = H - 2 - lip;
        B.rect(x + 1, top + 1, w - 2, fh, p.face);
        if (!p.dis && fh >= 3) B.rect(x + 1, top + 1, w - 2, 1, p.hi);
        if (fh >= 5) B.rect(x + 1, top + fh, w - 2, 1, p.lo);
        if (o.round) nick(B, x, top, w, H);
        return { x: x + 1, y: top + 1, w: w - 2, h: fh };
    }

    const KINDS = {
        // buttons
        button: {
            cat: 'buttons', label: 'Button', w: 80, h: 20, states: true, color: 'green',
            draw(B, o, st) { raised(B, 0, 0, B.w, B.h, pal(colorOf(o), st), st, o); }
        },
        button_secondary: {
            cat: 'buttons', label: 'Outlined button', w: 80, h: 20, states: true, color: 'green',
            draw(B, o, st) {
                const c = colorOf(o), p = pal(mix(c, OUT, 0.78), st);
                const r = raised(B, 0, 0, B.w, B.h, p, st, o);
                const edge = st === 'disabled' ? '#5c5d5f' : st === 'hover' ? mix(c, WHITE, 0.25) : c;
                frame(B, r.x, r.y, r.w, r.h + 1, edge);
            }
        },
        button_icon: {
            cat: 'buttons', label: 'Icon button', w: 20, h: 20, states: true, color: 'stone', glyph: true,
            draw(B, o, st) {
                const p = pal(colorOf(o), st);
                const r = raised(B, 0, 0, B.w, B.h, p, st, o);
                glyph(B, o.glyph || 'close', r.x, r.y, r.w, r.h, glyphScale(Math.min(r.w, r.h + 2)), p.ink, false);
            }
        },
        button_close: {
            cat: 'buttons', label: 'Close (X)', w: 16, h: 16, states: true, color: 'red',
            draw(B, o, st) {
                const p = pal(colorOf(o), st);
                const r = raised(B, 0, 0, B.w, B.h, p, st, o);
                glyph(B, 'close', r.x, r.y, r.w, r.h, glyphScale(Math.min(r.w, r.h) + 3), p.ink, false);
            }
        },
        tab: {
            cat: 'buttons', label: 'Tab', w: 48, h: 16, onoff: true, states: true, color: 'stone',
            draw(B, o, st) {
                const p = pal(o.on ? colorOf(o) : mix(colorOf(o), OUT, 0.45), st);
                const w = B.w, h = B.h, top = o.on ? 0 : 2;
                B.rect(1, top + 1, w - 2, h - top - 1, p.face);
                B.rect(0, top, w, 1, p.out); B.rect(0, top + 1, 1, h - top - 1, p.out); B.rect(w - 1, top + 1, 1, h - top - 1, p.out);
                if (!p.dis) B.rect(1, top + 1, w - 2, 1, p.hi);
                if (!o.on) B.rect(0, h - 1, w, 1, p.out);
                nick(B, 0, top, w, h - top + 1);
            }
        },
        // panels
        panel: {
            cat: 'panels', label: 'Panel', w: 160, h: 100, alpha: true, color: 'stone',
            draw(B, o, st) {
                const p = pal(tone(colorOf(o), o), st), a = alphaOf(o);
                frame(B, 0, 0, B.w, B.h, p.out);
                B.rect(1, 1, B.w - 2, B.h - 2, p.face, a);
                B.rect(1, 1, B.w - 2, 1, p.hi, a); B.rect(1, 2, 1, B.h - 3, mix(p.face, WHITE, 0.12), a);
                B.rect(1, B.h - 2, B.w - 2, 1, p.lo, a); B.rect(B.w - 2, 2, 1, B.h - 4, p.lo, a);
                if (o.round) nick(B, 0, 0, B.w, B.h);
            }
        },
        panel_flat: {
            cat: 'panels', label: 'Flat panel', w: 160, h: 100, alpha: true, color: 'dark',
            draw(B, o, st) {
                const p = pal(tone(colorOf(o), o), st), a = alphaOf(o);
                B.rect(0, 0, B.w, B.h, p.face, a);
                frame(B, 0, 0, B.w, B.h, mix(p.face, BLACK, 0.45));
                if (o.round) nick(B, 0, 0, B.w, B.h);
            }
        },
        panel_inset: {
            cat: 'panels', label: 'Inset (well)', w: 120, h: 60, alpha: true, color: 'dark',
            draw(B, o, st) {
                const p = pal(tone(colorOf(o), o), st), a = alphaOf(o);
                const f = mix(p.face, BLACK, 0.18);
                frame(B, 0, 0, B.w, B.h, p.out);
                B.rect(1, 1, B.w - 2, B.h - 2, f, a);
                B.rect(1, 1, B.w - 2, 2, mix(f, BLACK, 0.35), a); B.rect(1, 3, 1, B.h - 4, mix(f, BLACK, 0.25), a);
                B.rect(1, B.h - 2, B.w - 2, 1, mix(f, WHITE, 0.1), a);
            }
        },
        title_bar: {
            cat: 'panels', label: 'Title bar', w: 160, h: 16, color: 'green', alpha: true,
            draw(B, o, st) {
                const p = pal(tone(colorOf(o), o), st), a = alphaOf(o);
                frame(B, 0, 0, B.w, B.h, p.out);
                B.rect(1, 1, B.w - 2, B.h - 2, p.face, a);
                B.rect(1, 1, B.w - 2, 1, p.hi, a); B.rect(1, B.h - 2, B.w - 2, 1, p.lip, a);
            }
        },
        dialog: {
            cat: 'panels', label: 'Dialog (title + body)', w: 176, h: 120, alpha: true, color: 'green', title: true,
            draw(B, o, st) {
                const t = Math.max(8, Math.min(B.h - 6, o.title | 0 || 16));
                const head = pal(tone(colorOf(o), o), st), body = pal(o.body === 'light' ? '#d0d1d4' : '#313233', st), a = alphaOf(o);
                frame(B, 0, 0, B.w, B.h, OUT);
                B.rect(1, 1, B.w - 2, t - 1, head.face, a);
                B.rect(1, 1, B.w - 2, 1, head.hi, a); B.rect(1, t - 1, B.w - 2, 1, head.lip, a);
                B.rect(0, t, B.w, 1, OUT);
                B.rect(1, t + 1, B.w - 2, B.h - t - 2, body.face, a);
                B.rect(1, t + 1, B.w - 2, 1, body.hi, a); B.rect(1, B.h - 2, B.w - 2, 1, body.lo, a);
            }
        },
        card: {
            cat: 'panels', label: 'Card', w: 96, h: 56, alpha: true, color: 'stone',
            draw(B, o, st) {
                // neutral body with a coloured strip on top
                const c = colorOf(o), body = pal(o.body === 'light' ? '#d0d1d4' : '#313233', st), a = alphaOf(o);
                const strip = Math.max(2, Math.min(4, Math.floor(B.h / 12)));
                B.rect(1, 1, B.w - 2, B.h - 2, body.face, a);
                frame(B, 0, 0, B.w, B.h, OUT);
                B.rect(1, 1, B.w - 2, strip, tone(c, o));
                B.rect(1, 1 + strip, B.w - 2, 1, mix(tone(c, o), BLACK, 0.4));
                B.rect(1, B.h - 2, B.w - 2, 1, body.lo, a);
                nick(B, 0, 0, B.w, B.h);
            }
        },
        tooltip: {
            cat: 'panels', label: 'Tooltip box', w: 96, h: 32, alpha: true, color: 'purple',
            draw(B, o) {
                const a = o.alpha == null ? 0.94 : alphaOf(o);
                B.rect(1, 1, B.w - 2, B.h - 2, '#141016', a);
                frame(B, 0, 0, B.w, B.h, '#141016', a);
                frame(B, 1, 1, B.w - 2, B.h - 2, colorOf(o));
                nick(B, 0, 0, B.w, B.h);
            }
        },
        divider: {
            cat: 'panels', label: 'Divider', w: 120, h: 2, color: 'stone',
            draw(B, o) { const c = colorOf(o); B.rect(0, 0, B.w, Math.max(1, B.h >> 1), mix(c, BLACK, 0.4)); B.rect(0, Math.max(1, B.h >> 1), B.w, B.h - Math.max(1, B.h >> 1), mix(c, WHITE, 0.25)); }
        },
        // controls
        checkbox: {
            cat: 'controls', label: 'Checkbox', w: 14, h: 14, onoff: true, states: true, color: 'green',
            draw(B, o, st) {
                const p = pal(o.on ? colorOf(o) : '#313233', st);
                frame(B, 0, 0, B.w, B.h, p.out);
                B.rect(1, 1, B.w - 2, B.h - 2, p.face);
                if (o.on) { if (!p.dis) B.rect(1, 1, B.w - 2, 1, p.hi); glyph(B, 'check', 1, 1, B.w - 2, B.h - 2, glyphScale(Math.min(B.w, B.h) + 1), p.ink, false); }
                else frame(B, 1, 1, B.w - 2, B.h - 2, st === 'hover' ? '#b1b2b5' : st === 'disabled' ? '#4a4b4d' : '#8b8c8e');
            }
        },
        radio: {
            cat: 'controls', label: 'Radio', w: 14, h: 14, onoff: true, states: true, color: 'green',
            draw(B, o, st) {
                const p = pal(o.on ? colorOf(o) : '#313233', st);
                const w = B.w, h = B.h, rx = w / 2, ry = h / 2;
                const ins = (i, j, sx, sy) => ((i + 0.5 - rx) / sx) ** 2 + ((j + 0.5 - ry) / sy) ** 2 <= 1;
                for (let j = 0; j < h; j++) for (let i = 0; i < w; i++) {
                    if (!ins(i, j, rx, ry)) continue;
                    const edge = !ins(i, j, rx - 1, ry - 1);
                    B.px(i, j, edge ? p.out : p.face);
                }
                if (o.on) { const d = Math.max(1, Math.round(Math.min(w, h) / 5)); for (let j = 0; j < h; j++) for (let i = 0; i < w; i++) if (ins(i, j, d + 0.5, d + 0.5)) B.px(i, j, p.ink); }
                else for (let j = 0; j < h; j++) for (let i = 0; i < w; i++) if (ins(i, j, rx - 1, ry - 1) && !ins(i, j, rx - 2, ry - 2)) B.px(i, j, st === 'hover' ? '#b1b2b5' : '#8b8c8e');
            }
        },
        toggle: {
            cat: 'controls', label: 'Switch', w: 28, h: 16, onoff: true, states: true, color: 'green',
            draw(B, o, st) {
                const w = B.w, h = B.h;
                const track = pal(o.on ? colorOf(o) : '#5c5d5f', st);
                frame(B, 0, 0, w, h, track.out);
                B.rect(1, 1, w - 2, h - 2, mix(track.face, BLACK, 0.1));
                B.rect(1, 1, w - 2, 1, mix(track.face, BLACK, 0.35));
                if (o.on) glyph(B, 'check', 2, 1, Math.floor(w / 2) - 2, h - 2, 1, track.ink, false);
                const k = h; // square knob, full height
                const kx = o.on ? w - k : 0;
                const knob = pal(st === 'disabled' ? '#8b8c8e' : '#f4f4f5', st === 'hover' ? 'hover' : st);
                raised(B, kx, 0, k, h, Object.assign({}, knob, { lip: '#a4a5a8' }), 'normal', { depth: 2 });
            }
        },
        slider: {
            cat: 'controls', label: 'Slider', w: 100, h: 12, states: true, color: 'green', value: true,
            draw(B, o, st) {
                const w = B.w, h = B.h, v = Math.max(0, Math.min(100, o.value == null ? 50 : +o.value)) / 100;
                const ty = Math.floor(h / 2) - 2, th = 4, kw = Math.max(6, Math.round(h * 0.6));
                const kx = Math.round(v * (w - kw));
                frame(B, 0, ty, w, th, OUT);
                B.rect(1, ty + 1, w - 2, th - 2, '#313233');
                B.rect(1, ty + 1, Math.max(0, kx), th - 2, pal(colorOf(o), st).face);
                const knob = pal(st === 'disabled' ? '#8b8c8e' : '#f4f4f5', st);
                raised(B, kx, 0, kw, h, Object.assign({}, knob, { lip: '#a4a5a8' }), 'normal', { depth: 2 });
            }
        },
        progress: {
            cat: 'controls', label: 'Progress bar', w: 100, h: 8, color: 'green', value: true,
            draw(B, o, st) {
                const w = B.w, h = B.h, v = Math.max(0, Math.min(100, o.value == null ? 60 : +o.value)) / 100;
                frame(B, 0, 0, w, h, OUT);
                B.rect(1, 1, w - 2, h - 2, '#313233');
                B.rect(1, 1, w - 2, 1, '#252526');
                const fw = Math.round(v * (w - 2)), p = pal(colorOf(o), st);
                if (fw > 0) { B.rect(1, 1, fw, h - 2, p.face); B.rect(1, 1, fw, 1, p.hi); if (h > 4) B.rect(1, h - 2, fw, 1, p.lip); }
            }
        },
        dropdown: {
            cat: 'controls', label: 'Dropdown', w: 100, h: 20, states: true, color: 'light',
            draw(B, o, st) {
                const p = pal(colorOf(o), st);
                const r = raised(B, 0, 0, B.w, B.h, p, st, o);
                const s = glyphScale(r.h + 4);
                glyph(B, 'chevron', r.x + r.w - 7 * s - 4, r.y, 7 * s, r.h, s, p.ink, false);
            }
        },
        text_field: {
            cat: 'controls', label: 'Text field', w: 120, h: 18, states: true, color: 'green',
            draw(B, o, st) {
                const focus = st === 'hover' || st === 'pressed';
                frame(B, 0, 0, B.w, B.h, focus ? colorOf(o) : st === 'disabled' ? '#2b2b2c' : OUT);
                B.rect(1, 1, B.w - 2, B.h - 2, st === 'disabled' ? '#3a3b3c' : '#1b1b1c');
                B.rect(1, 1, B.w - 2, 1, '#111112');
                if (focus) frame(B, 1, 1, B.w - 2, B.h - 2, mix(colorOf(o), BLACK, 0.45));
            }
        },
        scroll_handle: {
            cat: 'controls', label: 'Scroll handle', w: 8, h: 32, states: true, color: 'light',
            draw(B, o, st) { raised(B, 0, 0, B.w, B.h, pal(colorOf(o), st), st, Object.assign({}, o, { depth: 2 })); }
        },
        scroll_track: {
            cat: 'controls', label: 'Scroll track', w: 8, h: 96, color: 'dark',
            draw(B, o) { const f = mix(colorOf(o), BLACK, 0.2); frame(B, 0, 0, B.w, B.h, OUT); B.rect(1, 1, B.w - 2, B.h - 2, f); B.rect(1, 1, 1, B.h - 2, mix(f, BLACK, 0.3)); }
        },
        slot: {
            cat: 'controls', label: 'Item slot', w: 18, h: 18, states: true, color: 'stone',
            draw(B, o, st) {
                const f = st === 'hover' ? mix(colorOf(o), WHITE, 0.2) : st === 'pressed' ? mix(colorOf(o), colorOf(o) === '#48494a' ? '#3c8527' : WHITE, 0.3) : colorOf(o);
                frame(B, 0, 0, B.w, B.h, OUT);
                B.rect(1, 1, B.w - 2, B.h - 2, f);
                B.rect(1, 1, B.w - 2, 1, mix(f, BLACK, 0.35)); B.rect(1, 2, 1, B.h - 3, mix(f, BLACK, 0.25));
                B.rect(2, B.h - 2, B.w - 3, 1, mix(f, WHITE, 0.15)); B.rect(B.w - 2, 2, 1, B.h - 4, mix(f, WHITE, 0.1));
            }
        },
        // icons
        icon: {
            cat: 'icons', label: 'Icon', w: 15, h: 15, color: 'white', glyph: true,
            draw(B, o, st) {
                const p = pal(colorOf(o), st);
                const s = Math.max(1, Math.floor(Math.min(B.w - (o.shadow ? 1 : 0), B.h - (o.shadow ? 1 : 0)) / 7));
                glyph(B, o.glyph || 'check', 0, 0, B.w - (o.shadow ? 1 : 0), B.h - (o.shadow ? 1 : 0), s, p.face, !!o.shadow);
            }
        }
    };
    const CATS = [['buttons', 'Buttons'], ['panels', 'Panels'], ['controls', 'Controls'], ['icons', 'Icons'], ['imported', 'Imported']];
    const STATES = [['normal', 'Normal'], ['hover', 'Hover'], ['pressed', 'Pressed'], ['disabled', 'Disabled']];
    const SIZES = {
        button: [['48x16', 'S'], ['80x20', 'M'], ['120x24', 'L'], ['160x20', 'Wide'], ['200x28', 'XL']],
        panel: [['96x64', 'S'], ['160x100', 'M'], ['220x140', 'L'], ['176x166', 'Chest'], ['256x180', 'XL']],
        control: [['10x10', 'S'], ['14x14', 'M'], ['18x18', 'L'], ['24x24', 'XL']],
        bar: [['60x8', 'S'], ['100x10', 'M'], ['160x12', 'L']],
        icon: [['8x8', '1×'], ['15x15', '2×'], ['22x22', '3×'], ['29x29', '4×']]
    };
    function sizesFor(kind) {
        if (kind === 'icon') return SIZES.icon;
        if (['checkbox', 'radio', 'slot', 'button_icon', 'button_close'].includes(kind)) return SIZES.control;
        if (['slider', 'progress'].includes(kind)) return SIZES.bar;
        if ((KINDS[kind] || {}).cat === 'panels') return SIZES.panel;
        return SIZES.button;
    }
    const tone = (hex, o) => o.tone === 'dark' ? mix(hex, OUT, 0.62) : o.tone === 'soft' ? mix(hex, WHITE, 0.55) : hex;
    const alphaOf = (o) => Math.max(0, Math.min(1, (o.alpha == null ? 100 : +o.alpha) / 100));

    /* ───────────── imported 9-slice textures ───────────── */

    const STORE = 'kz_gs_ninepacks';
    let packs = null;          // [{ id, name, source, items: [{ name, data, w, h, slice: [l,t,r,b]|null }] }]
    const pixels = new Map();  // `${pack}/${name}` → ImageData

    function loadPacks() {
        if (packs) return packs;
        try { packs = JSON.parse(localStorage.getItem(STORE) || '[]'); } catch (e) { packs = []; }
        if (!Array.isArray(packs)) packs = [];
        return packs;
    }
    function savePacks() {
        try { localStorage.setItem(STORE, JSON.stringify(packs || [])); return true; }
        catch (e) { GS.toast && GS.toast('Not enough room to keep these textures (browser storage is full).', 'error'); return false; }
    }
    const imgOf = (src) => new Promise((res, rej) => { const i = new Image(); i.onload = () => res(i); i.onerror = () => rej(new Error('Could not read a picture')); i.src = src; });
    async function decode(item) {
        const im = await imgOf(item.data);
        const c = document.createElement('canvas'); c.width = im.width; c.height = im.height;
        const g = c.getContext('2d'); g.drawImage(im, 0, 0);
        return g.getImageData(0, 0, im.width, im.height);
    }
    /** decodes every imported picture once, so drawing stays synchronous */
    async function ready() {
        const list = loadPacks();
        for (const p of list) for (const it of p.items) {
            const k = `${p.id}/${it.name}`;
            if (!pixels.has(k)) { try { pixels.set(k, await decode(it)); } catch (e) { /* skip broken */ } }
        }
    }
    const findItem = (pack, name) => { const p = loadPacks().find(x => x.id === pack); return p && { pack: p, item: p.items.find(i => i.name === name) }; };

    /** Bedrock nineslice_size → [left, top, right, bottom] in picture px */
    function sliceOf(json, w) {
        if (!json || json.nineslice_size == null) return null;
        let n = json.nineslice_size;
        n = Array.isArray(n) ? n.map(Number) : [n, n, n, n].map(Number);
        if (n.length === 2) n = [n[0], n[1], n[0], n[1]];
        if (n.length !== 4 || n.some(v => !isFinite(v) || v < 0)) return null;
        const base = Array.isArray(json.base_size) && json.base_size[0] > 0 ? +json.base_size[0] : w;
        const k = w / base;
        return n.map(v => Math.round(v * k));
    }

    /** stretch with the 9-slice rule: corners stay, edges and middle stretch (nearest pixel) */
    function nineslice(B, src, slice) {
        const W = src.width, H = src.height, w = B.w, h = B.h;
        let [l, t, r, b] = slice || [0, 0, 0, 0];
        if (l + r >= w || l + r >= W) { l = r = 0; }
        if (t + b >= h || t + b >= H) { t = b = 0; }
        const map = (x, n, N, a, z) => {
            if (x < a) return x;
            if (x >= n - z) return N - (n - x);
            const mid = N - a - z, out = n - a - z;
            return a + Math.min(mid - 1, Math.floor((x - a) * mid / Math.max(1, out)));
        };
        for (let y = 0; y < h; y++) {
            const sy = slice ? map(y, h, H, t, b) : Math.min(H - 1, Math.floor(y * H / h));
            for (let x = 0; x < w; x++) {
                const sx = slice ? map(x, w, W, l, r) : Math.min(W - 1, Math.floor(x * W / w));
                const i = (sy * W + sx) * 4, a = src.data[i + 3];
                if (a) B.px(x, y, [src.data[i], src.data[i + 1], src.data[i + 2]], a / 255);
            }
        }
    }

    /**
     * Import a folder (or several files): each PNG becomes a preset; a .json with the same name
     * gives its 9-slice borders. Sub-folders become separate packs.
     */
    function importFiles(files, sourceLabel) {
        return (async () => {
            const list = Array.from(files || []);
            const groups = new Map();
            const dirOf = (f) => { const p = (f.webkitRelativePath || f.name).split('/'); return p.length > 1 ? p[p.length - 2] : 'imported'; };
            for (const f of list) {
                const dir = dirOf(f);
                if (!groups.has(dir)) groups.set(dir, { png: [], json: new Map() });
                if (/\.png$/i.test(f.name)) groups.get(dir).png.push(f);
                else if (/\.json$/i.test(f.name)) groups.get(dir).json.set(f.name.replace(/\.json$/i, '').toLowerCase(), f);
            }
            const readText = (f) => f.text ? f.text() : new Response(f).text();
            const readUrl = (f) => new Promise((res, rej) => { const fr = new FileReader(); fr.onload = () => res(fr.result); fr.onerror = () => rej(fr.error); fr.readAsDataURL(f); });
            const top = list[0] && list[0].webkitRelativePath ? list[0].webkitRelativePath.split('/')[0] : '';
            let added = 0, skipped = 0;
            loadPacks();
            for (const [dir, g] of groups) {
                if (!g.png.length) continue;
                const items = [];
                for (const f of g.png.sort((a, b) => a.name.localeCompare(b.name))) {
                    if (f.size > 256 * 1024) { skipped++; continue; }
                    const data = await readUrl(f);
                    let im;
                    try { im = await imgOf(data); } catch (e) { skipped++; continue; }
                    if (im.width > 512 || im.height > 512) { skipped++; continue; }
                    const name = f.name.replace(/\.png$/i, '');
                    let slice = null;
                    const jf = g.json.get(name.toLowerCase());
                    if (jf) { try { slice = sliceOf(JSON.parse(await readText(jf)), im.width); } catch (e) { slice = null; } }
                    items.push({ name, data, w: im.width, h: im.height, slice });
                }
                if (!items.length) continue;
                const id = (sourceLabel || top || 'pack').toLowerCase().replace(/[^a-z0-9_-]+/g, '_') + '__' + dir.toLowerCase().replace(/[^a-z0-9_-]+/g, '_');
                packs = packs.filter(p => p.id !== id);
                packs.push({ id, name: dir, source: sourceLabel || top || '', items, added: new Date().toISOString().slice(0, 10) });
                items.forEach(it => pixels.delete(`${id}/${it.name}`));
                added += items.length;
            }
            if (!savePacks()) return { added: 0, skipped };
            await ready();
            return { added, skipped };
        })();
    }
    function removePack(id) { loadPacks(); packs = packs.filter(p => p.id !== id); savePacks(); }

    /* ───────────── render ───────────── */

    /** o: { kind, color, custom, state, on, w, h, tone, alpha, round, depth, glyph, title, body, value, pack, item } */
    function renderBuf(o) {
        const w = Math.max(1, Math.min(960, o.w | 0 || 16)), h = Math.max(1, Math.min(960, o.h | 0 || 16));
        const B = Buf(w, h);
        if (o.kind === 'imported') {
            const f = findItem(o.pack, o.item);
            const src = f && f.item && pixels.get(`${f.pack.id}/${f.item.name}`);
            if (src) nineslice(B, src, f.item.slice);
            return B;
        }
        const K = KINDS[o.kind] || KINDS.button;
        const st = K.states ? (o.state || 'normal') : 'normal';
        K.draw(B, Object.assign({ color: K.color }, o), st);
        return B;
    }
    function render(o) {
        const B = renderBuf(o);
        return { data: B.png(), w: B.w, h: B.h, gw: B.w, gh: B.h, res: 1 };
    }
    /** false for an imported texture that is not on this computer, or not read yet */
    function canDraw(o) {
        if (o.kind !== 'imported') return !!KINDS[o.kind];
        const f = findItem(o.pack, o.item);
        return !!(f && f.item && pixels.has(`${f.pack.id}/${f.item.name}`));
    }
    /** readable text colour on a button of this look */
    const inkOf = (o) => (o.kind !== 'imported' && o.kind !== 'button_secondary' && lum(colorOf(o)) > 0.6 ? OUT : WHITE);
    /** label for file names and lists */
    function labelOf(o) {
        if (o.kind === 'imported') return `${o.item || 'texture'}`;
        const K = KINDS[o.kind] || KINDS.button;
        const col = o.color === 'custom' ? 'custom' : o.color || K.color;
        const parts = [col, o.kind];
        if (K.glyph) parts.push(o.glyph || (o.kind === 'icon' ? 'check' : 'close'));
        if (K.onoff) parts.push(o.on ? 'on' : 'off');
        if (K.states && o.state && o.state !== 'normal') parts.push(o.state);
        return parts.join('_');
    }

    GS.Presets = {
        KINDS, CATS, COLORS, STATES, GLYPHS, GLYPH_LABELS, sizesFor, colorOf,
        render, renderBuf, canDraw, inkOf, labelOf,
        packs: loadPacks, ready, importFiles, removePack, findItem
    };
})();
