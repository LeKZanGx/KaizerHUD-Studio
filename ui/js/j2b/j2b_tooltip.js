/* ========================================
   KaizerHUD Studio - J2B Custom Item Tooltips
   Java packs (MMOItems / ItemsAdder / Nexo / Oraxen) draw framed tooltip cards with wide font glyphs
   at the start of the item name and every lore line. This tab shows the detected art parts, renders
   the Java tooltip and the exported Bedrock JSON UI side by side, and edits the export settings.
   ======================================== */
(function () {
    'use strict';

    const $ = (s, r) => (r || document).querySelector(s);
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

    const MC_COLORS = {
        '0': '#000000', '1': '#0000AA', '2': '#00AA00', '3': '#00AAAA', '4': '#AA0000', '5': '#AA00AA',
        '6': '#FFAA00', '7': '#AAAAAA', '8': '#555555', '9': '#5555FF', a: '#55FF55', b: '#55FFFF',
        c: '#FF5555', d: '#FF55FF', e: '#FFFF55', f: '#FFFFFF',
    };
    const SLOTS_LARGE = 90; // 54-slot chest + 36 player inventory slots

    let invokeFn = null;
    let toastFn = () => {};
    let saveTimer = null;
    const state = {
        data: null,
        selectedPart: -1,
        selectedSample: 0,
        zoom: 3,
        userZoom: false,
        images: new Map(),
        dark: new Map(),
    };

    function cfg() { return state.data && state.data.config; }

    function setSync(text, kind) {
        const el = $('#tt-sync-status');
        if (!el) return;
        el.textContent = text;
        el.className = `j2b-sync-pill ${kind || 'ok'}`;
    }

    /* ---------- images ---------- */
    function img(url) {
        if (!url) return null;
        let im = state.images.get(url);
        if (!im) {
            im = new Image();
            im.onload = () => draw();
            im.src = url;
            state.images.set(url, im);
        }
        return im.complete && im.naturalWidth ? im : null;
    }

    // Java drop shadow of a glyph: (rgb & 0xFC) >> 2, same alpha
    function darkCopy(url) {
        if (state.dark.has(url)) return state.dark.get(url);
        const im = img(url);
        if (!im) return null;
        const c = document.createElement('canvas');
        c.width = im.naturalWidth;
        c.height = im.naturalHeight;
        const x = c.getContext('2d');
        x.drawImage(im, 0, 0);
        const d = x.getImageData(0, 0, c.width, c.height);
        for (let i = 0; i < d.data.length; i += 4) {
            d.data[i] = (d.data[i] & 0xFC) >> 2;
            d.data[i + 1] = (d.data[i + 1] & 0xFC) >> 2;
            d.data[i + 2] = (d.data[i + 2] & 0xFC) >> 2;
        }
        x.putImageData(d, 0, 0);
        state.dark.set(url, c);
        return c;
    }

    /* ---------- legacy / MiniMessage colour runs ---------- */
    function hexToRgb(h) {
        const v = parseInt(h.replace('#', ''), 16);
        return [(v >> 16) & 255, (v >> 8) & 255, v & 255];
    }
    function rgbToHex(c) { return '#' + c.map(v => Math.round(v).toString(16).padStart(2, '0')).join(''); }

    function parseRuns(text) {
        const out = [];
        let color = '#FFFFFF';
        let bold = false;
        let grad = null;
        const chars = Array.from(text || '');
        for (let i = 0; i < chars.length; i++) {
            const c = chars[i];
            const n = chars[i + 1];
            if ((c === '&' || c === '§') && n) {
                if (n === '#' && /^[0-9a-fA-F]{6}$/.test(chars.slice(i + 2, i + 8).join(''))) {
                    color = '#' + chars.slice(i + 2, i + 8).join(''); grad = null; i += 7; continue;
                }
                const k = n.toLowerCase();
                if (MC_COLORS[k]) { color = MC_COLORS[k]; bold = false; grad = null; i++; continue; }
                if (k === 'l') { bold = true; i++; continue; }
                if (k === 'r') { color = '#FFFFFF'; bold = false; grad = null; i++; continue; }
                if (/[k-o]/.test(k) || /[w-z]/.test(k)) { i++; continue; }
            }
            if (c === '<') {
                const end = chars.indexOf('>', i);
                if (end > i && end - i < 64) {
                    const tag = chars.slice(i + 1, end).join('');
                    const low = tag.toLowerCase();
                    const m = /^#([0-9a-f]{6})$/i.exec(tag);
                    if (m) { color = '#' + m[1]; grad = null; i = end; continue; }
                    if (low.startsWith('gradient')) {
                        const cols = (tag.match(/#[0-9a-f]{6}/gi) || []);
                        if (cols.length >= 2) {
                            const close = chars.join('').toLowerCase().indexOf('</gradient', end);
                            let len = 0;
                            for (let j = end + 1; j < chars.length && (close < 0 || j < close); j++) if (chars[j] !== '&' && chars[j] !== '§') len++;
                            grad = { a: hexToRgb(cols[0]), b: hexToRgb(cols[cols.length - 1]), len: Math.max(1, len), i: 0 };
                        }
                        i = end; continue;
                    }
                    if (low.startsWith('/gradient')) { grad = null; i = end; continue; }
                    if (/^\/?(color|c:|bold|b|italic|i|reset|r|rainbow|shadow)/.test(low)) { i = end; continue; }
                }
            }
            let col = color;
            if (grad) {
                const t = grad.len <= 1 ? 0 : grad.i / (grad.len - 1);
                col = rgbToHex(grad.a.map((v, j) => v + (grad.b[j] - v) * t));
                grad.i++;
            }
            out.push({ ch: c, color: col, bold });
        }
        return out;
    }

    function shadowOf(hex) {
        const [r, g, b] = hexToRgb(hex);
        return rgbToHex([(r & 0xFC) >> 2, (g & 0xFC) >> 2, (b & 0xFC) >> 2]);
    }

    /* ---------- drawing ---------- */
    function textWidth(ctx, runs) {
        const Z = state.zoom;
        ctx.font = `${8 * Z}px Minecraftia`;
        return runs.reduce((w, r) => w + Math.round(ctx.measureText(r.ch).width / Z) + (r.bold ? 1 : 0), 0);
    }

    function drawText(ctx, ox, oy, runs) {
        const Z = state.zoom;
        ctx.font = `${8 * Z}px Minecraftia`;
        ctx.textBaseline = 'top';
        let x = 0;
        for (const r of runs) {
            const w = Math.round(ctx.measureText(r.ch).width / Z) + (r.bold ? 1 : 0);
            // Minecraftia only covers basic latin; anything else falls back to a system font whose ink
            // starts at the em top (Minecraftia's ink starts lower), so fallback chars float ~3px high.
            // In-game both editions draw every char of a line on one shared baseline, so this is preview-only.
            const dy = r.ch.codePointAt(0) >= 0x100 ? 3 : 0;
            ctx.fillStyle = shadowOf(r.color);
            ctx.fillText(r.ch, (ox + x + 1) * Z, (oy + dy) * Z);
            ctx.fillStyle = r.color;
            ctx.fillText(r.ch, (ox + x) * Z, (oy - 1 + dy) * Z);
            x += w;
        }
    }

    function drawNine(ctx, im, x, y, w, h) {
        const Z = state.zoom;
        const s = 2, iw = im.naturalWidth, ih = im.naturalHeight;
        const cols = [[0, s, 0, s], [s, iw - 2 * s, s, w - 2 * s], [iw - s, s, w - s, s]];
        const rows = [[0, s, 0, s], [s, ih - 2 * s, s, h - 2 * s], [ih - s, s, h - s, s]];
        for (const [sx, sw, dx, dw] of cols) {
            for (const [sy, sh, dy, dh] of rows) {
                if (dw > 0 && dh > 0) ctx.drawImage(im, sx, sy, sw, sh, (x + dx) * Z, (y + dy) * Z, dw * Z, dh * Z);
            }
        }
    }

    function partByCp(cp) {
        return state.data && state.data.parts.find(p => p.codepoint === cp);
    }

    function rowTop(k) {
        const c = cfg();
        return k === 0 ? 0 : c.firstLineGap + c.lineHeight * k;
    }

    function currentSample() {
        const list = filteredSamples();
        if (list.length) return list[Math.min(state.selectedSample, list.length - 1)];
        return syntheticSample();
    }

    function syntheticSample() {
        const parts = (state.data ? state.data.parts : []).filter(p => p.enabled);
        if (!parts.length) return null;
        const by = (role) => parts.find(p => p.role === role);
        const tx = cfg().textX != null ? cfg().textX : (state.data.autoTextX || 0);
        const mk = (p, text) => ({ part: p ? p.codepoint : null, glyphX: p ? (p.glyphX != null ? p.glyphX : (p.autoGlyphX || 0)) : null, textX: text ? tx : null, text: text || '' });
        const mid = by('middle') || parts[0];
        return {
            id: 'Example', source: 'synthetic',
            lines: [mk(by('top') || mid, '&fExample Item'), mk(by('section'), ''), mk(mid, '&7First lore line'), mk(mid, '&7Second lore line'), mk(mid, '&c+5% Damage'), mk(by('bottom'), '')],
        };
    }

    function drawJava(ctx, ox, oy, sample) {
        const Z = state.zoom;
        const c = cfg();
        const lines = sample.lines;
        const n = lines.length;
        const h = n === 1 ? 8 : 10 * n + 2;
        let w = 0;
        const runs = lines.map(l => parseRuns(l.text));
        lines.forEach((l, k) => { w = Math.max(w, (l.textX != null ? l.textX : (c.textX || 0)) + (l.text ? textWidth(ctx, runs[k]) : 0)); });
        const bg = img(state.data.backgroundUrl);
        if (bg) drawNine(ctx, bg, ox - 4, oy - 4, w + 8, h + 8);
        lines.forEach((l, k) => {
            const y = oy + (k === 0 ? 0 : 2 + 10 * k);
            const p = l.part != null ? partByCp(l.part) : null;
            if (p && l.glyphX != null) {
                const im = img(p.dataUrl);
                const dk = c.bakeShadow ? darkCopy(p.dataUrl) : null;
                if (dk) ctx.drawImage(dk, (ox + l.glyphX + 1) * Z, (y + p.top + 1) * Z, p.width * Z, p.height * Z);
                if (im) ctx.drawImage(im, (ox + l.glyphX) * Z, (y + p.top) * Z, p.width * Z, p.height * Z);
            }
            if (l.text) drawText(ctx, ox + (l.textX != null ? l.textX : 0), y, runs[k]);
        });
    }

    function bedrockTextX(l) {
        const c = cfg();
        const x0 = c.textX != null ? c.textX : (state.data.autoTextX || 0);
        if (l.textX == null) return x0;
        const sw = Math.max(1, c.spaceWidth);
        return x0 + Math.max(0, Math.round((l.textX - x0) / sw)) * sw;
    }

    function drawBedrock(ctx, ox, oy, sample, guides) {
        const Z = state.zoom;
        const c = cfg();
        const cv = state.data.canvas;
        const lines = sample.lines;
        const rows = Math.min(lines.length, c.rows);
        const x0 = c.textX != null ? c.textX : (state.data.autoTextX || 0);
        const runs = lines.map(l => parseRuns(l.text));
        let mw = 0;
        lines.forEach((l, k) => { if (l.text) mw = Math.max(mw, bedrockTextX(l) - x0 + textWidth(ctx, runs[k])); });
        const bg = img(state.data.backgroundUrl);
        if (c.javaBackground && bg) drawNine(ctx, bg, ox - 4, oy - 4, mw + 8 + Math.max(0, x0), c.lineHeight * lines.length + 8 + c.firstLineGap);
        if (cv) {
            for (let k = 0; k < rows; k++) {
                const p = lines[k].part != null ? partByCp(lines[k].part) : null;
                const im = p && p.enabled && p.canvasUrl ? img(p.canvasUrl) : null;
                const x = ox + cv.left, y = oy + rowTop(k) + cv.top;
                if (im) ctx.drawImage(im, x * Z, y * Z, cv.width * Z, cv.height * Z);
                if (guides) {
                    ctx.strokeStyle = k % 2 ? 'rgba(80,200,255,.45)' : 'rgba(255,200,80,.45)';
                    ctx.strokeRect(x * Z + 0.5, (oy + rowTop(k)) * Z + 0.5, cv.width * Z - 1, c.lineHeight * Z - 1);
                }
            }
        }
        lines.forEach((l, k) => {
            if (!l.text) return;
            const y = oy + c.textY + (k === 0 ? 0 : rowTop(k));
            drawText(ctx, ox + bedrockTextX(l), y, runs[k]);
        });
        if (lines.length > c.rows) {
            ctx.fillStyle = '#ff6b6b';
            ctx.font = `${6 * Z}px sans-serif`;
            ctx.fillText(`${lines.length - c.rows} line(s) over Rows`, ox * Z, (oy + rowTop(lines.length) + 14) * Z);
        }
    }

    function draw() {
        const canvas = $('#tt-canvas');
        if (!canvas) return;
        const ctx = canvas.getContext('2d');
        const sample = state.data && cfg() ? currentSample() : null;
        const view = ($('#tt-view') && $('#tt-view').value) || 'both';
        const nLines = sample ? sample.lines.length : 6;
        const colW = 200;
        const cols = view === 'both' ? 2 : 1;
        const wrap = $('#tt-canvas-wrap');
        if (!state.userZoom && wrap && wrap.clientWidth > 0) {
            state.zoom = Math.max(2, Math.min(6, Math.floor((wrap.clientWidth - 8) / ((cols * colW + 30)))));
        }
        const Z = state.zoom;
        canvas.width = Math.max(300, (cols * colW + 30) * Z);
        canvas.height = Math.max(200, (nLines * 10 + 70) * Z);
        ctx.imageSmoothingEnabled = false;
        ctx.fillStyle = '#2b2d31';
        ctx.fillRect(0, 0, canvas.width, canvas.height);
        if (!sample) {
            ctx.fillStyle = '#9aa0a6';
            ctx.font = '14px sans-serif';
            ctx.fillText('No tooltip parts detected - scan a pack with font-art tooltips', 16, 32);
            return;
        }
        const guides = $('#tt-guides') && $('#tt-guides').checked;
        const titles = [];
        if (view !== 'bedrock') titles.push(['Java', 20]);
        if (view !== 'java') titles.push(['Bedrock', view === 'both' ? 20 + colW : 20]);
        ctx.font = `${Math.max(10, 5 * Z)}px sans-serif`;
        ctx.fillStyle = '#c9ccd1';
        titles.forEach(([t, x]) => ctx.fillText(t, x * Z, 9 * Z));
        const oy = 30;
        if (view !== 'bedrock') drawJava(ctx, 24, oy, sample);
        if (view !== 'java') drawBedrock(ctx, view === 'both' ? 24 + colW : 24, oy, sample, guides);
        if (guides) {
            ctx.strokeStyle = '#ff4d4d';
            for (const x of view === 'both' ? [24, 24 + colW] : [24]) {
                ctx.beginPath();
                ctx.moveTo((x - 3) * Z, oy * Z); ctx.lineTo((x + 3) * Z, oy * Z);
                ctx.moveTo(x * Z, (oy - 3) * Z); ctx.lineTo(x * Z, (oy + 3) * Z);
                ctx.stroke();
            }
        }
        $('#tt-zoom-label').textContent = `${Z * 100}%`;
    }

    /* ---------- lists & form ---------- */
    function filteredSamples() {
        if (!state.data) return [];
        const q = (($('#tt-sample-search') && $('#tt-sample-search').value) || '').trim().toLowerCase();
        return state.data.samples.filter(s => !q || s.id.toLowerCase().includes(q) || s.source.toLowerCase().includes(q));
    }

    function renderParts() {
        const box = $('#tt-parts');
        const parts = state.data ? state.data.parts : [];
        $('#tab-count-tooltip').textContent = parts.filter(p => p.enabled).length;
        if (!parts.length) {
            box.innerHTML = '<div class="j2b-muted" style="padding:8px">No font-art tooltip parts found. Scan a pack (or load item configs) that draws tooltips with wide font glyphs.</div>';
            return;
        }
        box.innerHTML = parts.map((p, i) => `
            <div class="cgui-item tt-part ${i === state.selectedPart ? 'active' : ''} ${p.enabled ? '' : 'is-off'}" data-tpart="${i}">
                <input type="checkbox" data-tpart-on="${i}" ${p.enabled ? 'checked' : ''} title="Include this part" />
                <img src="${p.dataUrl}" alt="" />
                <div class="cgui-item-info">
                    <strong>${esc(p.name)} <span class="tt-role">${esc(p.role)}</span></strong>
                    <span>${esc(p.hex)} · ${p.width}×${p.height} · x ${p.glyphX != null ? p.glyphX : (p.autoGlyphX != null ? p.autoGlyphX : '?')} · top ${p.top}${p.code ? ` · ${p.code}` : ''}</span>
                </div>
            </div>`).join('');
    }

    function renderSamples() {
        const list = filteredSamples();
        $('#tt-sample-count').textContent = state.data ? state.data.samples.length : 0;
        const status = $('#tt-cfg-status');
        if (status) {
            const n = state.data ? state.data.samples.length : 0;
            status.textContent = `${n} sample${n === 1 ? '' : 's'}`;
            status.classList.toggle('has-cfg', n > 0);
        }
        const box = $('#tt-samples');
        if (!list.length) {
            box.innerHTML = '<div class="j2b-muted" style="padding:8px">No item configs with tooltip glyphs found - showing a generated example. Use "+ Item Configs…" to load MMOItems / ItemsAdder items.</div>';
            return;
        }
        box.innerHTML = list.slice(0, 200).map((s, i) => `
            <div class="cgui-cand ${i === state.selectedSample ? 'active' : ''}" data-tsample="${i}">
                <div class="cgui-cand-meta"><span>${esc(s.id)}</span><code>${esc(s.source.split(/[\\/]/).slice(-2).join('/'))} · ${s.lines.length} lines</code></div>
            </div>`).join('');
    }

    function setVal(sel, v) { const el = $(sel); if (el && document.activeElement !== el) el.value = v == null ? '' : v; }
    function setChk(sel, v) { const el = $(sel); if (el) el.checked = !!v; }

    function renderForm() {
        const c = cfg();
        if (!c) return;
        setChk('#tt-enabled', c.enabled);
        setVal('#tt-rows', c.rows);
        setVal('#tt-text-x', c.textX != null ? c.textX : state.data.autoTextX);
        setVal('#tt-text-y', c.textY);
        setVal('#tt-line-height', c.lineHeight);
        setVal('#tt-gap', c.firstLineGap);
        setVal('#tt-line-padding', c.linePadding);
        setVal('#tt-space', c.spaceWidth);
        setVal('#tt-cursor-x', c.cursorOffset[0]);
        setVal('#tt-cursor-y', c.cursorOffset[1]);
        setVal('#tt-touch-x', c.touchOffset[0]);
        setVal('#tt-touch-y', c.touchOffset[1]);
        setChk('#tt-shadow', c.bakeShadow);
        setChk('#tt-bg', c.javaBackground);
        setChk('#tt-touch', c.touch);
        setChk('#tt-debug', c.debug);
        const p = state.data.parts[state.selectedPart];
        $('#tt-part-x').disabled = !p;
        $('#tt-part-role').disabled = !p;
        setVal('#tt-part-x', p ? (p.glyphX != null ? p.glyphX : p.autoGlyphX) : '');
        if (p) $('#tt-part-role').value = p.role || 'section';
        const per = c.rows + 6 + (c.javaBackground ? 2 : 0);
        $('#tt-cost').textContent = c.enabled ? `${per} controls / slot · ${per * SLOTS_LARGE} for a large chest (fixed, not per item)` : 'Disabled';
        const pre = $('#tt-json-preview');
        if (pre) {
            pre.textContent = c.enabled && state.data.uiPreview
                ? `// ui/ui_common.json (tooltip elements)\n${state.data.uiPreview}\n\n// kaizer_tooltips.json (read by KaizerCore BedrockTooltipBridge)\n${state.data.manifestPreview || ''}`
                : '// Enable a tooltip above to preview the generated files';
        }
    }

    function renderAll() {
        renderParts();
        renderSamples();
        renderForm();
        draw();
    }

    function applyData(data) {
        state.data = data;
        if (state.selectedPart >= data.parts.length) state.selectedPart = -1;
        renderAll();
    }

    /* ---------- editing ---------- */
    function upsertPartCfg(p) {
        const c = cfg();
        let pc = c.parts.find(x => x.codepoint === p.codepoint);
        if (!pc) {
            pc = { codepoint: p.codepoint, enabled: p.enabled, glyphX: p.glyphX != null ? p.glyphX : (p.autoGlyphX != null ? p.autoGlyphX : null), role: p.role };
            c.parts.push(pc);
        }
        return pc;
    }

    function scheduleSave() {
        setSync('Saving…', 'busy');
        clearTimeout(saveTimer);
        saveTimer = setTimeout(save, 350);
        draw();
    }

    async function save(configOverride) {
        clearTimeout(saveTimer);
        saveTimer = null;
        if (!invokeFn || !state.data || state.data.empty) return;
        try {
            const res = await invokeFn('j2b_save_tooltips', { config: configOverride || cfg() });
            applyData(res);
            setSync('Auto-synced', 'ok');
        } catch (err) {
            setSync('Save failed', 'err');
            toastFn(`Tooltip save failed: ${err}`, 'error');
        }
    }

    function num(sel, fallback) {
        const v = Number($(sel).value);
        return Number.isFinite(v) ? v : fallback;
    }

    function onFormInput(ev) {
        const c = cfg();
        if (!c) return;
        const id = ev.target.id;
        if (id === 'tt-enabled') c.enabled = ev.target.checked;
        else if (id === 'tt-rows') c.rows = Math.max(1, Math.min(48, Math.round(num('#tt-rows', c.rows))));
        else if (id === 'tt-text-x') c.textX = $('#tt-text-x').value === '' ? null : Math.round(num('#tt-text-x', 0));
        else if (id === 'tt-text-y') c.textY = Math.round(num('#tt-text-y', 0));
        else if (id === 'tt-line-height') c.lineHeight = Math.max(1, Math.round(num('#tt-line-height', 10)));
        else if (id === 'tt-gap') c.firstLineGap = Math.round(num('#tt-gap', 2));
        else if (id === 'tt-line-padding') c.linePadding = num('#tt-line-padding', 0);
        else if (id === 'tt-space') c.spaceWidth = Math.max(1, Math.round(num('#tt-space', 4)));
        else if (id === 'tt-cursor-x') c.cursorOffset[0] = Math.round(num('#tt-cursor-x', 12));
        else if (id === 'tt-cursor-y') c.cursorOffset[1] = Math.round(num('#tt-cursor-y', -12));
        else if (id === 'tt-touch-x') c.touchOffset[0] = Math.round(num('#tt-touch-x', 0));
        else if (id === 'tt-touch-y') c.touchOffset[1] = Math.round(num('#tt-touch-y', 0));
        else if (id === 'tt-shadow') c.bakeShadow = ev.target.checked;
        else if (id === 'tt-bg') c.javaBackground = ev.target.checked;
        else if (id === 'tt-touch') c.touch = ev.target.checked;
        else if (id === 'tt-debug') c.debug = ev.target.checked;
        else if (id === 'tt-part-x' || id === 'tt-part-role') {
            const p = state.data.parts[state.selectedPart];
            if (!p) return;
            const pc = upsertPartCfg(p);
            if (id === 'tt-part-x') { pc.glyphX = $('#tt-part-x').value === '' ? null : Math.round(num('#tt-part-x', 0)); p.glyphX = pc.glyphX; }
            else { pc.role = ev.target.value; p.role = pc.role; }
        } else return;
        scheduleSave();
    }

    /* ---------- lifecycle ---------- */
    async function refresh() {
        if (!invokeFn) return;
        try {
            const data = await invokeFn('j2b_get_tooltips');
            if (data) applyData(data);
        } catch (err) {
            /* ignore before scan */
        }
    }

    function reset() {
        clearTimeout(saveTimer);
        state.data = null;
        state.selectedPart = -1;
        state.selectedSample = 0;
        state.images.clear();
        state.dark.clear();
        if ($('#tt-sample-search')) $('#tt-sample-search').value = '';
        renderParts();
        renderSamples();
        draw();
    }

    function init(opts) {
        invokeFn = opts.invoke;
        toastFn = opts.toast || (() => {});

        const form = $('#tt-form');
        form.addEventListener('input', onFormInput);
        form.addEventListener('change', onFormInput);
        $('#tt-enabled').addEventListener('change', onFormInput);
        $('#tt-view').addEventListener('change', draw);
        $('#tt-guides').addEventListener('change', draw);
        $('#tt-zoom-in').addEventListener('click', () => { state.userZoom = true; state.zoom = Math.min(8, state.zoom + 1); draw(); });
        $('#tt-zoom-out').addEventListener('click', () => { state.userZoom = true; state.zoom = Math.max(1, state.zoom - 1); draw(); });
        if (window.FontFace && document.fonts) new FontFace('Minecraftia', 'url(fonts/Minecraftia-Regular.ttf)').load().then(f => { document.fonts.add(f); draw(); }, () => {});
        window.addEventListener('resize', () => { if (!state.userZoom) draw(); });
        $('#tt-sample-search').addEventListener('input', () => { state.selectedSample = 0; renderSamples(); draw(); });

        $('#tt-parts').addEventListener('click', (e) => {
            const on = e.target.closest('[data-tpart-on]');
            if (on) {
                const p = state.data.parts[Number(on.dataset.tpartOn)];
                if (!p) return;
                p.enabled = on.checked;
                upsertPartCfg(p).enabled = on.checked;
                scheduleSave();
                return;
            }
            const row = e.target.closest('[data-tpart]');
            if (!row) return;
            state.selectedPart = Number(row.dataset.tpart);
            renderParts();
            renderForm();
        });
        $('#tt-samples').addEventListener('click', (e) => {
            const row = e.target.closest('[data-tsample]');
            if (!row) return;
            state.selectedSample = Number(row.dataset.tsample);
            renderSamples();
            draw();
        });
        $('#tt-auto').addEventListener('click', async () => {
            if (!state.data || state.data.empty) return;
            const fresh = Object.assign({}, cfg(), { parts: [], initialized: false, textX: null });
            await save(fresh);
            toastFn(`Detected ${state.data.parts.filter(p => p.enabled).length} tooltip part(s)`, 'ok');
        });
        $('#tt-load-configs').addEventListener('click', async () => {
            if (!invokeFn) return;
            const btn = $('#tt-load-configs');
            try {
                const picked = await invokeFn('j2b_pick_source', { kind: 'folder' });
                if (!picked) return;
                btn.disabled = true;
                const res = await invokeFn('j2b_scan_gui_configs', { paths: [picked] });
                await refresh();
                toastFn(`Scanned ${(res && res.yamlFilesScanned) || 0} YAML file(s) -> ${state.data ? state.data.samples.length : 0} tooltip sample item(s)`, 'ok');
            } catch (err) {
                toastFn(`Config scan failed: ${err}`, 'error');
            } finally {
                btn.disabled = false;
            }
        });
        const tabBtn = document.querySelector('#j2b-tabs button[data-tab="tooltip"]');
        if (tabBtn) tabBtn.addEventListener('click', () => { if (!state.data) refresh(); else draw(); });
        draw();
    }

    window.J2BTooltip = { init, refresh, reset, flushPending: () => (saveTimer ? save() : Promise.resolve()) };
})();
