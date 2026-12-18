/* ========================================
   GUI Studio — Inline stateful controls (Slider, Stepper, Segmented, Dropdown, Switch, Checkbox).
   Single source of truth for value lists, click zones, dropdown popup geometry, and 2D canvas drawing.
   Used by both the live editor canvas (1x/2x) and the Real mouse exporter (4x atlas tiles).
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const KINDS = ['slider', 'stepper', 'segmented', 'dropdown', 'switch', 'checkbox', 'picture'];
    const KIND_LABELS = {
        slider: 'Slider',
        stepper: 'Stepper',
        segmented: 'Segmented',
        dropdown: 'Dropdown',
        switch: 'Switch',
        checkbox: 'Checkbox',
        picture: 'Item picture'
    };
    const MAX_STATES = 65;

    function defaultsFor(kind) {
        const k = KINDS.includes(kind) ? kind : 'slider';
        const base = {
            controlKind: k,
            skin: 'pixel',
            // a setting is kept on the player; an amount starts over each time
            remember: k !== 'stepper' && k !== 'picture',
            applyOnJoin: false,
            onActions: [],
            offActions: [],
            varName: 'setting',
            defaultValue: '',
            min: 0,
            max: 100,
            step: 10,
            unit: '',
            showArrows: true,
            showValue: true,
            choices: ['Low', 'Med', 'High'],
            onLabel: 'On',
            offLabel: 'Off',
            accentColor: '#3c8527',
            bgColor: '#2b2c31',
            textColor: '#ffffff',
            borderColor: '#4a4b52',
            actions: [],
            tooltip: ''
        };
        if (k === 'slider') {
            return Object.assign(base, { w: 136, h: 18, varName: 'density', defaultValue: '70', min: 0, max: 100, step: 10, unit: '%', showArrows: true, showValue: true });
        }
        if (k === 'stepper') {
            return Object.assign(base, { w: 78, h: 18, varName: 'amount', defaultValue: '1', min: 1, max: 64, step: 1, unit: '' });
        }
        if (k === 'segmented') {
            return Object.assign(base, { w: 114, h: 18, varName: 'quality', defaultValue: 'High', choices: ['Low', 'Med', 'High'] });
        }
        if (k === 'dropdown') {
            return Object.assign(base, { w: 96, h: 18, varName: 'range', defaultValue: '32 Blocks', choices: ['16 Blocks', '32 Blocks', '64 Blocks', '128 Blocks'] });
        }
        if (k === 'switch') {
            return Object.assign(base, { w: 56, h: 18, varName: 'enabled', defaultValue: 'on', onLabel: 'On', offLabel: 'Off' });
        }
        if (k === 'picture') {
            return Object.assign(base, { w: 48, h: 48, varName: 'item', defaultValue: 'minecraft:diamond', choices: ['minecraft:diamond', 'minecraft:emerald'] });
        }
        return Object.assign(base, { w: 96, h: 18, varName: 'checked', defaultValue: 'on', onLabel: 'Enable', offLabel: 'Enable' });
    }

    function fmtNum(v) {
        const r = Math.round(v * 1000) / 1000;
        return Number.isInteger(r) ? String(r) : String(r);
    }

    function isBoolOn(v) {
        const s = String(v == null ? '' : v).trim().toLowerCase();
        return s === 'on' || s === 'true' || s === '1' || s === 'yes';
    }

    /** A choice line: "Words" or "Words=value" (what players read, and what {variable} becomes). */
    function choiceOf(line) {
        const s = String(line == null ? '' : line).trim();
        const eq = s.indexOf('=');
        if (eq > 0 && eq < s.length - 1) return { label: s.slice(0, eq).trim(), value: s.slice(eq + 1).trim() };
        return { label: s, value: s };
    }
    function choicesOf(e) {
        const raw = Array.isArray(e.choices) ? e.choices : String(e.choices || '').split(/\r?\n/);
        return raw.map(choiceOf);
    }
    /** What a value is called on screen */
    function labelOf(e, value) {
        if (!e || (e.controlKind !== 'segmented' && e.controlKind !== 'dropdown')) return value;
        const c = choicesOf(e).find(x => x.value === value);
        return c ? c.label : value;
    }

    /** Ordered discrete state values for a control element (always non-empty, capped at MAX_STATES). */
    function valuesOf(e) {
        if (!e) return ['on', 'off'];
        const k = e.controlKind || 'slider';
        if (k === 'switch' || k === 'checkbox') return ['off', 'on'];
        if (k === 'segmented' || k === 'dropdown' || k === 'picture') {
            const clean = [];
            const seen = new Set();
            choicesOf(e).forEach(c => {
                const s = c.value;
                if (!s || seen.has(s)) return;
                seen.add(s);
                clean.push(s);
            });
            return clean.length ? clean.slice(0, MAX_STATES) : ['Option 1', 'Option 2'];
        }
        // slider / stepper
        const lo = Number.isFinite(Number(e.min)) ? Number(e.min) : 0;
        const hi = Number.isFinite(Number(e.max)) ? Number(e.max) : 100;
        const a = Math.min(lo, hi);
        const b = Math.max(lo, hi);
        let st = Number(e.step);
        if (!Number.isFinite(st) || st <= 0) st = 1;
        const span = b - a;
        if (span <= 0) return [fmtNum(a)];
        let count = Math.floor(span / st + 1e-6) + 1;
        if (count > MAX_STATES) {
            st = span / (MAX_STATES - 1);
            count = MAX_STATES;
        }
        const out = [];
        for (let i = 0; i < count; i++) {
            const v = i === count - 1 ? b : a + i * st;
            const s = fmtNum(v);
            if (!out.length || out[out.length - 1] !== s) out.push(s);
        }
        return out.length ? out : [fmtNum(a)];
    }

    /** Resolves an element's current/default value to one of its valid discrete states. */
    function resolveValue(e, raw) {
        const vals = valuesOf(e);
        const k = e && e.controlKind || 'slider';
        const v = raw != null && String(raw).trim() !== '' ? String(raw).trim() : String(e && e.defaultValue || '').trim();
        if (k === 'switch' || k === 'checkbox') {
            return isBoolOn(v || 'on') ? 'on' : 'off';
        }
        const exact = vals.find(x => x === v) || vals.find(x => x.toLowerCase() === v.toLowerCase());
        if (exact !== undefined) return exact;
        if (k === 'slider' || k === 'stepper') {
            const n = Number(v);
            if (Number.isFinite(n)) {
                let best = vals[0], bestD = Infinity;
                vals.forEach(x => {
                    const d = Math.abs(Number(x) - n);
                    if (d < bestD) { bestD = d; best = x; }
                });
                return best;
            }
        }
        return vals[0];
    }

    /** Internal horizontal layout metrics for slider (in element-local px). */
    function sliderMetrics(e, w) {
        const arrows = e.showArrows !== false && w >= 60;
        const showVal = e.showValue !== false && w >= 72;
        const arrowW = arrows ? 14 : 0;
        const gap = 3;
        const valW = showVal ? Math.min(34, Math.max(22, Math.round(w * 0.24))) : 0;
        const leftX = 0;
        const trackX = arrows ? arrowW + gap : 2;
        const rightBtnW = arrows ? arrowW : 0;
        const rightBtnX = w - valW - (showVal ? gap : 0) - rightBtnW;
        const trackRight = arrows ? rightBtnX - gap : (w - valW - (showVal ? gap : 0) - 2);
        const trackW = Math.max(12, trackRight - trackX);
        const valX = w - valW;
        return { arrows, showVal, arrowW, leftX, trackX, trackW, rightBtnX, rightBtnW, valX, valW };
    }

    /** Clickable zones in menu pixel coordinates: [{ x, y, w, h, op, val }] */
    function zonesOf(e) {
        const x = Math.round(Number(e.x) || 0);
        const y = Math.round(Number(e.y) || 0);
        const w = Math.max(1, Math.round(Number(e.w) || 1));
        const h = Math.max(1, Math.round(Number(e.h) || 1));
        const k = e.controlKind || 'slider';
        const vals = valuesOf(e);

        if (k === 'picture') return [{ x, y, w, h, op: 'none', val: '' }];
        if (k === 'switch' || k === 'checkbox') {
            return [{ x, y, w, h, op: 'toggle', val: '' }];
        }
        if (k === 'dropdown') {
            return [{ x, y, w, h, op: 'dropdown', val: '' }];
        }
        if (k === 'segmented') {
            const n = vals.length;
            const out = [];
            for (let i = 0; i < n; i++) {
                const x0 = x + Math.round((w * i) / n);
                const x1 = x + Math.round((w * (i + 1)) / n);
                if (x1 > x0) out.push({ x: x0, y, w: x1 - x0, h, op: 'set', val: vals[i] });
            }
            return out;
        }
        if (k === 'stepper') {
            const bw = Math.min(20, Math.max(12, Math.floor(w / 3)));
            return [
                { x, y, w: bw, h, op: 'prev', val: '' },
                { x: x + w - bw, y, w: bw, h, op: 'next', val: '' }
            ];
        }
        // slider
        const m = sliderMetrics(e, w);
        const out = [];
        if (m.arrows) {
            out.push({ x: x + m.leftX, y, w: m.arrowW, h, op: 'prev', val: '' });
        }
        const n = vals.length;
        for (let i = 0; i < n; i++) {
            const x0 = x + m.trackX + Math.round((m.trackW * i) / n);
            const x1 = x + m.trackX + Math.round((m.trackW * (i + 1)) / n);
            if (x1 > x0) out.push({ x: x0, y, w: x1 - x0, h, op: 'set', val: vals[i] });
        }
        if (m.arrows) {
            out.push({ x: x + m.rightBtnX, y, w: m.rightBtnW, h, op: 'next', val: '' });
        }
        return out;
    }

    /** Dropdown expanded popup geometry (aligned to 9px rows for Real mouse click accuracy). */
    function popupLayoutOf(e, menu) {
        const vals = valuesOf(e);
        const ROW = (GS.Mouse && GS.Mouse.ROW) || 9;
        const itemH = ROW * 2; // 18 px per option row
        const menuW = Math.max(36, Math.round((menu && menu.width) || 388));
        const menuH = Math.max(18, Math.round((menu && menu.height) || 243));
        const popW = Math.min(menuW, Math.max(Math.round(Number(e.w) || 96), 72));
        const popH = Math.min(menuH, vals.length * itemH);
        const ex = Math.round(Number(e.x) || 0);
        const ey = Math.round(Number(e.y) || 0);
        const eh = Math.max(1, Math.round(Number(e.h) || 18));
        let py = Math.round((ey + eh) / ROW) * ROW;
        if (py + popH > menuH) {
            py = Math.max(0, Math.floor((ey - popH) / ROW) * ROW);
        }
        const px = Math.max(0, Math.min(menuW - popW, ex));
        const items = vals.map((val, i) => ({
            value: val,
            y: py + i * itemH,
            h: itemH
        }));
        return { x: px, y: py, w: popW, h: popH, itemH, items };
    }

    /* ───────────── 2D Canvas Drawing Helpers ───────────── */

    function hexRgb(hex, fallback) {
        const m = /^#?([0-9a-f]{6})$/i.exec(String(hex || '').trim());
        const s = m ? m[1] : (fallback || '58a6ff');
        return [parseInt(s.slice(0, 2), 16), parseInt(s.slice(2, 4), 16), parseInt(s.slice(4, 6), 16)];
    }

    function rgba(hex, a, fallback) {
        const [r, g, b] = hexRgb(hex, fallback);
        return `rgba(${r},${g},${b},${a})`;
    }

    function mixHex(hex, target, t) {
        const [r1, g1, b1] = hexRgb(hex, '58a6ff');
        const [r2, g2, b2] = hexRgb(target, 'ffffff');
        const r = Math.round(r1 + (r2 - r1) * t);
        const g = Math.round(g1 + (g2 - g1) * t);
        const b = Math.round(b1 + (b2 - b1) * t);
        return `rgb(${r},${g},${b})`;
    }

    function rrect(ctx, x, y, w, h, r) {
        const rad = Math.max(0, Math.min(r, w / 2, h / 2));
        ctx.beginPath();
        ctx.moveTo(x + rad, y);
        ctx.arcTo(x + w, y, x + w, y + h, rad);
        ctx.arcTo(x + w, y + h, x, y + h, rad);
        ctx.arcTo(x, y + h, x, y, rad);
        ctx.arcTo(x, y, x + w, y, rad);
        ctx.closePath();
    }

    function drawLabel(ctx, text, x, y, maxW, sizePx, color, align) {
        const s = String(text == null ? '' : text);
        if (!s) return;
        const hasThai = /[\u0E00-\u0E7F]/.test(s);
        ctx.save();
        ctx.font = hasThai
            ? `600 ${Math.round(sizePx * 1.1)}px "Leelawadee UI", "Tahoma", sans-serif`
            : `700 ${Math.round(sizePx)}px "Minecraftia", "Consolas", monospace`;
        ctx.textAlign = align || 'center';
        ctx.textBaseline = 'middle';
        let out = s;
        if (maxW > 6 && ctx.measureText(out).width > maxW) {
            while (out.length > 1 && ctx.measureText(out + '..').width > maxW) out = out.slice(0, -1);
            out += '..';
        }
        const dy = hasThai ? 0.5 : sizePx * 0.74;   // Minecraftia sits 0.74em above a "middle" baseline
        ctx.fillStyle = 'rgba(0,0,0,0.45)';
        ctx.fillText(out, x + 0.6, y + dy + 0.8);
        ctx.fillStyle = color;
        ctx.fillText(out, x, y + dy);
        ctx.restore();
    }

    function drawChevron(ctx, cx, cy, dir, size, color) {
        ctx.save();
        ctx.strokeStyle = color;
        ctx.lineWidth = Math.max(1.2, size * 0.28);
        ctx.lineCap = 'round';
        ctx.lineJoin = 'round';
        ctx.beginPath();
        if (dir === 'left') {
            ctx.moveTo(cx + size * 0.35, cy - size * 0.55);
            ctx.lineTo(cx - size * 0.35, cy);
            ctx.lineTo(cx + size * 0.35, cy + size * 0.55);
        } else if (dir === 'right') {
            ctx.moveTo(cx - size * 0.35, cy - size * 0.55);
            ctx.lineTo(cx + size * 0.35, cy);
            ctx.lineTo(cx - size * 0.35, cy + size * 0.55);
        } else {
            ctx.moveTo(cx - size * 0.55, cy - size * 0.25);
            ctx.lineTo(cx, cy + size * 0.35);
            ctx.lineTo(cx + size * 0.55, cy - size * 0.25);
        }
        ctx.stroke();
        ctx.restore();
    }

    function drawCheck(ctx, cx, cy, size, color) {
        ctx.save();
        ctx.strokeStyle = color;
        ctx.lineWidth = Math.max(1.5, size * 0.22);
        ctx.lineCap = 'round';
        ctx.lineJoin = 'round';
        ctx.beginPath();
        ctx.moveTo(cx - size * 0.42, cy + size * 0.02);
        ctx.lineTo(cx - size * 0.1, cy + size * 0.36);
        ctx.lineTo(cx + size * 0.44, cy - size * 0.34);
        ctx.stroke();
        ctx.restore();
    }

    function drawMiniBtn(ctx, x, y, w, h, bg, border, dir, arrowColor) {
        rrect(ctx, x + 0.5, y + 0.5, w - 1, h - 1, 3);
        ctx.fillStyle = bg;
        ctx.fill();
        ctx.strokeStyle = border;
        ctx.lineWidth = 1;
        ctx.stroke();
        drawChevron(ctx, x + w / 2, y + h / 2, dir, Math.min(w, h) * 0.38, arrowColor);
    }


    /* ───────────── Pixel look (square, 1 px outlines — like the game's own new screens) ───────────── */

    const OUT = '#161618';
    const PX_GLYPHS = {
        left: ['...#', '..##', '.###', '####', '.###', '..##', '...#'],
        right: ['#...', '##..', '###.', '####', '###.', '##..', '#...'],
        down: ['#######', '.#####.', '..###..', '...#...'],
        check: ['......##', '.....##.', '##..##..', '.####...', '..##....'],
        minus: ['#####'],
        plus: ['..#..', '..#..', '#####', '..#..', '..#..']
    };

    /** mix two #rrggbb colours (hex in, hex out) */
    function mixPx(a, b, t) {
        const A = hexRgb(a, '58a6ff'), B = hexRgb(b, 'ffffff');
        return '#' + A.map((v, i) => Math.round(v + (B[i] - v) * t).toString(16).padStart(2, '0')).join('');
    }

    function rectPx(ctx, x, y, w, h, c) {
        if (w <= 0 || h <= 0) return;
        ctx.fillStyle = c;
        ctx.fillRect(Math.round(x), Math.round(y), Math.round(w), Math.round(h));
    }

    /** a raised block: outline, light top edge, darker lip under it */
    function raisedPx(ctx, x, y, w, h, base) {
        const lip = h >= 12 ? 2 : 1;
        rectPx(ctx, x, y, w, h, OUT);
        rectPx(ctx, x + 1, y + 1, w - 2, h - 2, base);
        rectPx(ctx, x + 1, y + 1, w - 2, 1, mixPx(base, '#ffffff', 0.32));
        rectPx(ctx, x + 1, y + h - 1 - lip, w - 2, lip, mixPx(base, '#000000', 0.42));
    }

    /** a sunken block */
    function wellPx(ctx, x, y, w, h, base) {
        rectPx(ctx, x, y, w, h, OUT);
        rectPx(ctx, x + 1, y + 1, w - 2, h - 2, base);
        rectPx(ctx, x + 1, y + 1, w - 2, 1, mixPx(base, '#000000', 0.4));
        rectPx(ctx, x + 1, y + h - 2, w - 2, 1, mixPx(base, '#ffffff', 0.1));
    }

    function glyphPx(ctx, name, cx, cy, color) {
        const g = PX_GLYPHS[name];
        const x0 = Math.round(cx - g[0].length / 2), y0 = Math.round(cy - g.length / 2);
        g.forEach((row, j) => { for (let i = 0; i < row.length; i++) if (row[i] === '#') rectPx(ctx, x0 + i, y0 + j, 1, 1, color); });
    }

    function labelPx(ctx, text, x, cy, maxW, color, align) {
        let out = String(text == null ? '' : text);
        if (!out) return;
        const thai = /[\u0E00-\u0E7F]/.test(out);
        ctx.save();
        ctx.font = thai ? '600 8.5px "Leelawadee UI", Tahoma, "Noto Sans Thai", sans-serif' : '8px "Minecraftia", monospace';
        ctx.textAlign = align || 'center';
        ctx.textBaseline = 'middle';
        if (maxW > 8) while (out.length > 1 && ctx.measureText(out).width > maxW) out = out.slice(0, -1);
        const y = cy + (thai ? 0 : 5.92);   // Minecraftia sits 0.74em above a "middle" baseline
        ctx.fillStyle = mixPx(color, '#000000', 0.75);
        ctx.fillText(out, x + 1, y + 1);
        ctx.fillStyle = color;
        ctx.fillText(out, x, y);
        ctx.restore();
    }

    function drawPixel(ctx, e, cur, w, h) {
        const k = e.controlKind || 'slider';
        const vals = valuesOf(e);
        const accent = e.accentColor || '#3c8527';
        const bg = e.bgColor || '#2b2c31';
        const text = e.textColor || '#ffffff';
        const dim = mixPx(text, bg, 0.45);
        const knob = '#d8dade';
        const face = mixPx(bg, '#ffffff', 0.16);
        const mid = Math.round(h / 2);
        const idx = Math.max(0, vals.indexOf(cur));

        if (k === 'switch') {
            const on = cur === 'on';
            const tw = Math.min(w, 28), th = Math.min(h, 14), tx = w - tw, ty = Math.floor((h - th) / 2);
            const lbl = on ? e.onLabel : e.offLabel;
            if (tx >= 14) labelPx(ctx, lbl, tx - 5, h / 2, tx - 6, on ? text : dim, 'right');
            rectPx(ctx, tx, ty, tw, th, OUT);
            rectPx(ctx, tx + 1, ty + 2, tw - 2, th - 3, on ? accent : mixPx(bg, '#ffffff', 0.12));
            rectPx(ctx, tx + 1, ty + 1, tw - 2, 1, on ? mixPx(accent, '#000000', 0.35) : mixPx(bg, '#000000', 0.35));
            const kw = Math.ceil(tw / 2), kx = on ? tx + tw - kw : tx;
            if (on) rectPx(ctx, tx + Math.floor((tw - kw) / 2), ty + Math.floor(th / 2) - 2, 1, 5, '#ffffff');
            else {
                const ox = tx + kw + Math.floor((tw - kw) / 2) - 2, oy = ty + Math.floor(th / 2) - 2;
                rectPx(ctx, ox + 1, oy, 3, 1, '#c9cbd0'); rectPx(ctx, ox + 1, oy + 4, 3, 1, '#c9cbd0');
                rectPx(ctx, ox, oy + 1, 1, 3, '#c9cbd0'); rectPx(ctx, ox + 4, oy + 1, 1, 3, '#c9cbd0');
            }
            raisedPx(ctx, kx, ty, kw, th, on ? knob : mixPx(knob, '#000000', 0.12));
            return;
        }
        if (k === 'checkbox') {
            const on = cur === 'on', b = Math.min(h, 14), y = Math.floor((h - b) / 2);
            if (on) { raisedPx(ctx, 0, y, b, b, accent); glyphPx(ctx, 'check', b / 2, y + b / 2 - 0.5, '#ffffff'); }
            else wellPx(ctx, 0, y, b, b, bg);
            const lbl = on ? (e.onLabel || e.name) : (e.offLabel || e.onLabel || e.name);
            if (w > b + 10) labelPx(ctx, lbl, b + 5, h / 2, w - b - 6, on ? text : dim, 'left');
            return;
        }
        if (k === 'segmented') {
            rectPx(ctx, 0, 0, w, h, OUT);
            const n = vals.length;
            vals.forEach((v, i) => {
                const x0 = Math.round((w * i) / n), x1 = Math.round((w * (i + 1)) / n) + (i < n - 1 ? 1 : 0);
                if (v === cur) return;
                raisedPx(ctx, x0, 0, x1 - x0, h, face);
                labelPx(ctx, labelOf(e, v), (x0 + x1) / 2, mid - 1, x1 - x0 - 4, dim, 'center');
            });
            const a0 = Math.round((w * idx) / n), a1 = Math.round((w * (idx + 1)) / n) + (idx < n - 1 ? 1 : 0);
            raisedPx(ctx, a0, 0, a1 - a0, h, accent);
            labelPx(ctx, labelOf(e, cur), (a0 + a1) / 2, mid - 1, a1 - a0 - 4, '#ffffff', 'center');
            return;
        }
        if (k === 'stepper') {
            const bw = Math.min(20, Math.max(12, Math.floor(w / 3)));
            wellPx(ctx, bw - 1, 0, w - bw * 2 + 2, h, bg);
            raisedPx(ctx, 0, 0, bw, h, face);
            raisedPx(ctx, w - bw, 0, bw, h, face);
            glyphPx(ctx, 'minus', bw / 2, mid - 1, idx > 0 ? text : dim);
            glyphPx(ctx, 'plus', w - bw / 2, mid - 1, idx < vals.length - 1 ? text : dim);
            labelPx(ctx, cur + String(e.unit || ''), w / 2, h / 2, w - bw * 2 - 2, text, 'center');
            return;
        }
        if (k === 'dropdown') {
            wellPx(ctx, 0, 0, w, h, bg);
            raisedPx(ctx, w - 16, 0, 16, h, face);
            glyphPx(ctx, 'down', w - 8, mid - 1, text);
            labelPx(ctx, labelOf(e, cur), 5, h / 2, w - 24, text, 'left');
            return;
        }
        // slider
        const m = sliderMetrics(e, w);
        const pct = vals.length > 1 ? idx / (vals.length - 1) : 1;
        if (m.arrows) {
            raisedPx(ctx, m.leftX, 1, m.arrowW, h - 2, face);
            raisedPx(ctx, m.rightBtnX, 1, m.rightBtnW, h - 2, face);
            glyphPx(ctx, 'left', m.leftX + m.arrowW / 2, mid - 1, idx > 0 ? text : dim);
            glyphPx(ctx, 'right', m.rightBtnX + m.rightBtnW / 2, mid - 1, idx < vals.length - 1 ? text : dim);
        }
        const gh = 8, gy = Math.round((h - gh) / 2), kw = 7;
        wellPx(ctx, m.trackX, gy, m.trackW, gh, bg);
        const kx = m.trackX + Math.round((m.trackW - kw) * pct);
        rectPx(ctx, m.trackX + 1, gy + 1, kx - m.trackX, gh - 2, accent);
        rectPx(ctx, m.trackX + 1, gy + 1, kx - m.trackX, 1, mixPx(accent, '#ffffff', 0.3));
        raisedPx(ctx, kx, Math.max(0, mid - 7), kw, Math.min(h, 14), knob);
        if (m.showVal) labelPx(ctx, cur + String(e.unit || ''), m.valX + m.valW - 1, h / 2, m.valW, text, 'right');
    }

    /* ───────────── Item picture (shows the item its variable names) ───────────── */

    const itemImgs = new Map();   // item id -> { img, ready, failed }
    const itemUrl = (id) => {
        if (!id) return null;
        if (GS.CustomAssets && GS.CustomAssets.isCustomId && GS.CustomAssets.isCustomId(id)) return GS.CustomAssets.iconUrl(id);
        return GS.Items && GS.Items.url ? GS.Items.url(id) : null;
    };
    function itemImage(id, onReady) {
        const url = itemUrl(id);
        if (!url || typeof Image === 'undefined') return null;
        let rec = itemImgs.get(id);
        if (!rec || rec.url !== url) {
            const img = new Image();
            rec = { url, img, ready: false, done: null };
            rec.done = new Promise((res) => { img.onload = () => { rec.ready = true; res(); }; img.onerror = () => res(); });
            img.src = url;
            itemImgs.set(id, rec);
        }
        if (!rec.ready && onReady) rec.done.then(() => { if (rec.ready) onReady(); });
        return rec;
    }
    /** Loads every picture a control needs, so it can be drawn at once (export). */
    async function preload(e) {
        if (!e || e.controlKind !== 'picture') return;
        for (const v of valuesOf(e)) { const rec = itemImage(v); if (rec) await rec.done; }
    }
    let redrawDue = false;
    function drawItemPicture(ctx, id, w, h) {
        const rec = itemImage(id, () => {
            if (redrawDue || !GS.Editor || !GS.Editor.renderCanvas) return;
            redrawDue = true;
            setTimeout(() => { redrawDue = false; if (GS.Editor.project) GS.Editor.renderCanvas(); }, 60);
        });
        if (!rec || !rec.ready) return;
        ctx.save();
        ctx.imageSmoothingEnabled = false;
        ctx.drawImage(rec.img, 0, 0, w, h);
        ctx.restore();
    }

    /** Draws any inline control at (0, 0, w, h) in local GUI px (caller may scale ctx for 4x export). */
    function drawControl(ctx, e, value, w, h) {
        const k = e.controlKind || 'slider';
        const vals = valuesOf(e);
        const cur = resolveValue(e, value);
        if (k === 'picture') { drawItemPicture(ctx, cur, w, h); return; }
        if (e.skin === 'pixel') { drawPixel(ctx, e, cur, w, h); return; }
        const accent = e.accentColor || '#58a6ff';
        const bg = e.bgColor || '#1b2434';
        const text = e.textColor || '#eef4ff';
        const border = e.borderColor || '#3b4f73';
        const unit = String(e.unit || '');
        const fontSize = Math.max(6.5, Math.min(8.5, h * 0.46));

        ctx.save();

        if (k === 'switch') {
            const on = cur === 'on';
            const hasWords = !!(String(e.onLabel || '').trim() || String(e.offLabel || '').trim());
            const pillW = hasWords && w >= 46 ? Math.min(30, Math.max(22, Math.round(h * 1.65))) : w;
            const pillH = Math.min(h - 2, 14);
            const py = (h - pillH) / 2;
            const px = hasWords && w >= 46 ? w - pillW - 1 : 0;

            if (hasWords && w >= 46) {
                const lbl = on ? (e.onLabel || 'On') : (e.offLabel || 'Off');
                drawLabel(ctx, lbl, (px - 2) / 2, h / 2, px - 3, fontSize, on ? text : rgba(text, 0.65, 'eef4ff'), 'center');
            }
            rrect(ctx, px + 0.5, py + 0.5, pillW - 1, pillH - 1, pillH / 2);
            ctx.fillStyle = on ? accent : mixHex(bg, '#0a0e16', 0.35);
            ctx.fill();
            ctx.strokeStyle = on ? mixHex(accent, '#ffffff', 0.25) : border;
            ctx.lineWidth = 1;
            ctx.stroke();

            const knobR = Math.max(3, pillH / 2 - 2.2);
            const kx = on ? px + pillW - knobR - 2.5 : px + knobR + 2.5;
            ctx.beginPath();
            ctx.arc(kx, py + pillH / 2, knobR, 0, Math.PI * 2);
            ctx.fillStyle = '#ffffff';
            ctx.fill();
            ctx.restore();
            return;
        }

        if (k === 'checkbox') {
            const on = cur === 'on';
            const box = Math.min(h - 2, 14);
            const by = (h - box) / 2;
            rrect(ctx, 1, by, box, box, 3);
            ctx.fillStyle = on ? accent : mixHex(bg, '#0a0e16', 0.35);
            ctx.fill();
            ctx.strokeStyle = on ? mixHex(accent, '#ffffff', 0.25) : border;
            ctx.lineWidth = 1;
            ctx.stroke();
            if (on) drawCheck(ctx, 1 + box / 2, by + box / 2, box * 0.68, '#ffffff');
            const lbl = on ? (e.onLabel || e.name || 'Enabled') : (e.offLabel || e.onLabel || e.name || 'Disabled');
            if (w > box + 8) {
                drawLabel(ctx, lbl, box + 6, h / 2, w - box - 8, fontSize, on ? text : rgba(text, 0.72, 'eef4ff'), 'left');
            }
            ctx.restore();
            return;
        }

        if (k === 'segmented') {
            rrect(ctx, 0.5, 0.5, w - 1, h - 1, 4);
            ctx.fillStyle = mixHex(bg, '#090d14', 0.3);
            ctx.fill();
            ctx.strokeStyle = border;
            ctx.lineWidth = 1;
            ctx.stroke();

            const n = vals.length;
            const segW = (w - 4) / n;
            vals.forEach((v, i) => {
                const sx = 2 + i * segW;
                const active = v === cur;
                if (active) {
                    rrect(ctx, sx, 2, segW, h - 4, 3);
                    ctx.fillStyle = accent;
                    ctx.fill();
                    // subtle top bevel
                    ctx.fillStyle = 'rgba(255,255,255,0.18)';
                    ctx.fillRect(sx + 1, 2, Math.max(1, segW - 2), 1.5);
                } else if (i > 0 && vals[i - 1] !== cur) {
                    ctx.fillStyle = rgba(border, 0.45, '3b4f73');
                    ctx.fillRect(sx, 4, 1, h - 8);
                }
                drawLabel(ctx, labelOf(e, v), sx + segW / 2, h / 2, segW - 4, fontSize, active ? '#ffffff' : rgba(text, 0.72, 'eef4ff'), 'center');
            });
            ctx.restore();
            return;
        }

        if (k === 'stepper') {
            const bw = Math.min(20, Math.max(12, Math.floor(w / 3)));
            rrect(ctx, 0.5, 0.5, w - 1, h - 1, 4);
            ctx.fillStyle = bg;
            ctx.fill();
            ctx.strokeStyle = border;
            ctx.lineWidth = 1;
            ctx.stroke();

            const idx = vals.indexOf(cur);
            drawMiniBtn(ctx, 1, 1, bw - 1, h - 2, mixHex(bg, '#ffffff', 0.06), rgba(border, 0.75, '3b4f73'), 'left', idx > 0 ? text : rgba(text, 0.32, 'eef4ff'));
            drawMiniBtn(ctx, w - bw, 1, bw - 1, h - 2, mixHex(bg, '#ffffff', 0.06), rgba(border, 0.75, '3b4f73'), 'right', idx < vals.length - 1 ? text : rgba(text, 0.32, 'eef4ff'));
            drawLabel(ctx, cur + unit, w / 2, h / 2, Math.max(8, w - bw * 2 - 4), fontSize, text, 'center');
            ctx.restore();
            return;
        }

        if (k === 'dropdown') {
            rrect(ctx, 0.5, 0.5, w - 1, h - 1, 4);
            ctx.fillStyle = bg;
            ctx.fill();
            ctx.strokeStyle = border;
            ctx.lineWidth = 1;
            ctx.stroke();
            // subtle top rim
            ctx.fillStyle = 'rgba(255,255,255,0.06)';
            ctx.fillRect(2, 1, Math.max(1, w - 4), 1);

            const chevZone = 14;
            drawLabel(ctx, labelOf(e, cur), 6, h / 2, Math.max(10, w - chevZone - 8), fontSize, text, 'left');
            drawChevron(ctx, w - chevZone / 2 - 1, h / 2, 'down', Math.min(8, h * 0.38), mixHex(accent, '#ffffff', 0.25));
            ctx.restore();
            return;
        }

        // slider
        const m = sliderMetrics(e, w);
        const idx = Math.max(0, vals.indexOf(cur));
        const pct = vals.length > 1 ? idx / (vals.length - 1) : 1;

        if (m.arrows) {
            drawMiniBtn(ctx, m.leftX, 1, m.arrowW, h - 2, bg, border, 'left', idx > 0 ? text : rgba(text, 0.32, 'eef4ff'));
            drawMiniBtn(ctx, m.rightBtnX, 1, m.rightBtnW, h - 2, bg, border, 'right', idx < vals.length - 1 ? text : rgba(text, 0.32, 'eef4ff'));
        }

        // recessed groove
        const grooveH = Math.max(4, Math.min(6, Math.round(h * 0.32)));
        const gy = (h - grooveH) / 2;
        rrect(ctx, m.trackX, gy, m.trackW, grooveH, grooveH / 2);
        ctx.fillStyle = mixHex(bg, '#06090f', 0.45);
        ctx.fill();
        ctx.strokeStyle = rgba(border, 0.85, '3b4f73');
        ctx.lineWidth = 0.8;
        ctx.stroke();

        // filled portion
        const knobW = 6;
        const knobH = Math.min(h - 4, 12);
        const usable = Math.max(1, m.trackW - knobW);
        const knobX = m.trackX + usable * pct;
        const fillW = Math.max(grooveH, knobX - m.trackX + knobW / 2);
        rrect(ctx, m.trackX, gy, Math.min(m.trackW, fillW), grooveH, grooveH / 2);
        ctx.fillStyle = accent;
        ctx.fill();

        // tick marks (subtle)
        if (vals.length > 2 && vals.length <= 15) {
            ctx.fillStyle = 'rgba(255,255,255,0.22)';
            for (let i = 1; i < vals.length - 1; i++) {
                const tx = m.trackX + (m.trackW * i) / (vals.length - 1);
                ctx.fillRect(tx - 0.4, gy + grooveH + 1.2, 0.8, 1.8);
            }
        }

        // knob
        rrect(ctx, knobX, (h - knobH) / 2, knobW, knobH, 2.5);
        ctx.fillStyle = '#ffffff';
        ctx.fill();
        ctx.strokeStyle = mixHex(accent, '#0b101a', 0.35);
        ctx.lineWidth = 1;
        ctx.stroke();

        if (m.showVal) {
            drawLabel(ctx, cur + unit, m.valX + m.valW - 1, h / 2, m.valW, fontSize, text, 'right');
        }
        ctx.restore();
    }

    /** Draws the full expanded dropdown popup box (normal state for all items). */
    function drawDropdownPopupBg(ctx, e, layout) {
        const w = layout.w, h = layout.h, ih = layout.itemH;
        if (e.skin === 'pixel') {
            const base = e.bgColor || '#2b2c31';
            ctx.save();
            rectPx(ctx, 0, 0, w, h, OUT);
            rectPx(ctx, 1, 1, w - 2, h - 2, mixPx(base, '#000000', 0.2));
            layout.items.forEach((it, i) => {
                if (i > 0) rectPx(ctx, 1, i * ih, w - 2, 1, mixPx(base, '#ffffff', 0.12));
                labelPx(ctx, labelOf(e, it.value), 5, i * ih + ih / 2, w - 10, e.textColor || '#ffffff', 'left');
            });
            ctx.restore();
            return;
        }
        const bg = mixHex(e.bgColor || '#1b2434', '#080c14', 0.25);
        const border = e.accentColor || '#58a6ff';
        const text = e.textColor || '#eef4ff';
        const fontSize = Math.max(6.5, Math.min(8.5, ih * 0.46));

        ctx.save();
        rrect(ctx, 0.5, 0.5, w - 1, h - 1, 4);
        ctx.fillStyle = bg;
        ctx.fill();
        ctx.strokeStyle = border;
        ctx.lineWidth = 1;
        ctx.stroke();

        layout.items.forEach((it, i) => {
            const ry = i * ih;
            if (i > 0) {
                ctx.fillStyle = rgba(e.borderColor || '#3b4f73', 0.4, '3b4f73');
                ctx.fillRect(4, ry, w - 8, 0.8);
            }
            drawLabel(ctx, labelOf(e, it.value), 7, ry + ih / 2, w - 18, fontSize, rgba(text, 0.88, 'eef4ff'), 'left');
        });
        ctx.restore();
    }

    /** Draws a single highlighted (selected) dropdown row at (0, 0, w, h). */
    function drawDropdownPopupSel(ctx, e, value, w, h) {
        if (e.skin === 'pixel') {
            ctx.save();
            raisedPx(ctx, 0, 0, w, h, e.accentColor || '#3c8527');
            labelPx(ctx, labelOf(e, value), 5, h / 2, w - 10, '#ffffff', 'left');
            ctx.restore();
            return;
        }
        const accent = e.accentColor || '#58a6ff';
        const fontSize = Math.max(6.5, Math.min(8.5, h * 0.46));
        ctx.save();
        rrect(ctx, 2, 1.5, w - 4, h - 3, 3);
        ctx.fillStyle = accent;
        ctx.fill();
        drawLabel(ctx, labelOf(e, value), 7, h / 2, w - 22, fontSize, '#ffffff', 'left');
        drawCheck(ctx, w - 10, h / 2, Math.min(8, h * 0.44), '#ffffff');
        ctx.restore();
    }

    GS.Controls = {
        KINDS, KIND_LABELS, MAX_STATES,
        defaultsFor, valuesOf, resolveValue, labelOf, choicesOf, preload,
        zonesOf, popupLayoutOf,
        drawControl, drawDropdownPopupBg, drawDropdownPopupSel
    };
})();
