/* ========================================
   GUI Studio — export
   Turns a GUI project into three sets of files:
     • Java resource pack   (font glyphs the KaizerCore plugin shows as TextDisplay holograms)
     • Bedrock resource pack (server_form.json that redraws our server forms)
     • plugins/KaizerCore/gui/ (menus/<id>.yml + studio.yml read by the plugin; never its config.yml)
   Rust (gui_export) only zips them; every rule about the content lives here.
   Format notes: docs/GUI_STUDIO.md
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const M = () => GS.Model;

    const FIRST_GLYPH = 0xE000;

    /**
     * Where the Java resource pack goes. Same folders as the HUD's Java export (docs/JAVA_HUD_EXPORT.md):
     * the files are merged by the pack plugin, so players get them with the server's normal pack.
     */
    const PACK_HOSTS = {
        itemsadder: { label: 'ItemsAdder', dir: (ns) => `plugins/ItemsAdder/contents/${ns}_gui/resourcepack/`, mcmeta: false,
            apply: 'Run /iazip — ItemsAdder rebuilds its pack with the menu pictures and sends it to players.' },
        nexo: { label: 'Nexo', dir: (ns) => `plugins/Nexo/pack/external_packs/${ns}_gui/`, mcmeta: true,
            apply: 'Reload Nexo (or restart) so it rebuilds its pack with the menu pictures.' },
        oraxen: { label: 'Oraxen', dir: () => 'plugins/Oraxen/pack/', mcmeta: false,
            apply: 'Reload Oraxen (or restart) so it rebuilds its pack with the menu pictures.' },
        craftengine: {
            label: 'CraftEngine',
            dir: (ns) => `plugins/CraftEngine/resources/${ns}_gui/resourcepack/`,
            mcmeta: false,
            extraFiles: (ns, ver) => [{
                path: `plugins/CraftEngine/resources/${ns}_gui/pack.yml`,
                text: `author: KaizerHUD Studio\nversion: 1.0.${ver || 1}\ndescription: KaizerCore cursor GUI menus (${ns})\nnamespace: ${ns}_gui\nenable: true\n`
            }],
            apply: 'Run /ce reload all — CraftEngine rebuilds its pack with the menu pictures and sends it to players.'
        },
        zip: { label: 'Separate .zip', dir: null, mcmeta: true,
            apply: 'Send the zip as the server resource pack: upload it and set resource-pack.url in plugins/KaizerCore/config.yml (or server.properties).' }
    };
    const JAVA_PACK_FORMAT = 34;       // 1.21
    const JAVA_PACK_MAX = 1000;        // any newer client
    const LINE_ASCENT = 7;             // vanilla baseline: glyph top sits (7 - ascent) px below the line top

    /**
     * Player Head / Player Model on Java: KaizerUI builds the skin as text, one coloured 1 px
     * glyph per skin pixel (the way BetterHud / MythicHUD draw heads for the HUD). Font
     * <ns>:kz_skin — row r of the picture = U+E000 + r (ascent 1 - r, so every row sits in the
     * same line), plus spaces to step back. KaizerUI (Skins.java) uses the same code points.
     */
    const SKIN_ROWS = 32;
    const SKIN_FONT = 'kz_skin';
    const SKIN_SPACES = { '\uE100': -1, '\uE101': -8, '\uE102': -16, '\uE103': 1 };
    /**
     * Map element on Java: font <ns>:kz_map (KaizerCore MapText.java uses the same code points). A 64 x 64 picture:
     * row r of a run of w pixels (w = 1, 2, 4, 8) = U+E000 + i * 64 + r (i = 0..3), ascent 1 - r; spaces
     * U+E100.. (-1, -8, -16, +1, +8, -32); the player arrow, 16 ways (a = north, clockwise), 7 rows tall with its
     * top on row t (0..57, it follows the player when the map is moved) = U+E200 + t * 16 + d.
     */
    const MAP_FONT = 'kz_map';
    const MAP_ROWS = 64;
    const MAP_RUNS = [1, 2, 4, 8];
    const MAP_SPACES = { '\uE100': -1, '\uE101': -8, '\uE102': -16, '\uE103': 1, '\uE104': 8, '\uE105': -32 };
    const MAP_ARROW_H = 7;
    const STEVE_TEX = 'textures/entity/steve';   // the game's own Steve skin (Bedrock, 64 × 64)

    /* ───────────── small helpers ───────────── */

    const q = (s) => JSON.stringify(String(s == null ? '' : s));  // JSON string = valid YAML double-quoted scalar
    const glyphEsc = (cp) => '"\\u' + cp.toString(16).toUpperCase().padStart(4, '0') + '"';

    function hexToRgb(hex) {
        const m = /^#?([0-9a-f]{6})$/i.exec(String(hex || '').trim());
        const v = m ? parseInt(m[1], 16) : 0xffffff;
        return [((v >> 16) & 255) / 255, ((v >> 8) & 255) / 255, (v & 255) / 255].map(x => Math.round(x * 1000) / 1000);
    }

    function nearestBedrockColor(hex) {
        const m = /^#?([0-9a-f]{6})$/i.exec(String(hex || '').trim());
        if (!m) return 'f';
        const v = parseInt(m[1], 16);
        const r = (v >> 16) & 255, g = (v >> 8) & 255, b = v & 255;
        const codes = ['0','1','2','3','4','5','6','7','8','9','a','b','c','d','e','f'];
        const pal = [
            [0,0,0],[0,0,170],[0,170,0],[0,170,170],[170,0,0],[170,0,170],[255,170,0],[170,170,170],
            [85,85,85],[85,85,255],[85,255,85],[85,255,255],[255,85,85],[255,85,255],[255,255,85],[255,255,255]
        ];
        let best = 'f', bestD = Infinity;
        for (let i = 0; i < pal.length; i++) {
            const dr = r - pal[i][0], dg = g - pal[i][1], db = b - pal[i][2];
            const d = dr * dr + dg * dg + db * db;
            if (d < bestD) { bestD = d; best = codes[i]; }
        }
        return best;
    }

    /** Formats Bedrock JSON compactly: keeps small primitive arrays and flat objects on one line. */
    function formatBedrockJson(val, indent) {
        const sp = ' '.repeat(indent || 0);
        const childSp = ' '.repeat((indent || 0) + 2);
        const isPrim = (v) => v === null || v === undefined || typeof v !== 'object';
        if (isPrim(val)) return JSON.stringify(val === undefined ? null : val);
        if (Array.isArray(val)) {
            if (!val.length) return '[]';
            if (val.every(isPrim)) {
                const one = '[' + val.map(v => JSON.stringify(v === undefined ? null : v)).join(', ') + ']';
                if (one.length <= 110) return one;
            }
            return '[\n' + val.map(v => childSp + formatBedrockJson(v, (indent || 0) + 2)).join(',\n') + '\n' + sp + ']';
        }
        const entries = Object.entries(val).filter(([, v]) => v !== undefined);
        if (!entries.length) return '{}';
        if (entries.length <= 4 && entries.every(([, v]) => isPrim(v))) {
            const one = '{ ' + entries.map(([k, v]) => JSON.stringify(k) + ': ' + JSON.stringify(v)).join(', ') + ' }';
            if (one.length <= 110) return one;
        }
        return '{\n' + entries.map(([k, v]) => childSp + JSON.stringify(k) + ': ' + formatBedrockJson(v, (indent || 0) + 2)).join(',\n') + '\n' + sp + '}';
    }

    function uuid4() {
        if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
        return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
            const r = Math.random() * 16 | 0;
            return (c === 'x' ? r : (r & 3 | 8)).toString(16);
        });
    }

    function loadImage(src) {
        return new Promise((resolve, reject) => {
            const img = new Image();
            img.onload = () => resolve(img);
            img.onerror = () => reject(new Error('A picture in the project could not be read'));
            img.src = src;
        });
    }

    /** PNG data URL of the picture drawn at w×h (pixel-sharp when enlarging) */
    /** A picture for Bedrock: w x h scaled up (whole times, up to 4x, at most 2048 px a side), sharp pixels unless smooth */
    async function sharpPng(src, w, h, smooth) {
        const img = await loadImage(src);
        const f = Math.max(1, Math.min(4, Math.floor(2048 / Math.max(1, w, h))));
        const c = document.createElement('canvas');
        c.width = w * f; c.height = h * f;
        const g = c.getContext('2d');
        g.imageSmoothingEnabled = !!smooth || (w * f) < img.naturalWidth || (h * f) < img.naturalHeight;
        g.imageSmoothingQuality = 'high';
        g.drawImage(img, 0, 0, w * f, h * f);
        return c.toDataURL('image/png').split(',')[1];
    }

    async function renderPng(src, w, h, tile, glyph) {
        const img = await loadImage(src);
        const c = document.createElement('canvas');
        c.width = w; c.height = h;
        const g = c.getContext('2d');
        g.imageSmoothingEnabled = w < img.naturalWidth || h < img.naturalHeight;
        g.imageSmoothingQuality = 'high';
        g.drawImage(img, 0, 0, w, h);
        let out = c;
        if (tile) {
            out = document.createElement('canvas');
            out.width = tile.w; out.height = tile.h;
            out.getContext('2d').drawImage(c, tile.x, tile.y, tile.w, tile.h, 0, 0, tile.w, tile.h);
        }
        if (glyph) pinWidth(out);
        return out.toDataURL('image/png');
    }

    /**
     * Java measures a bitmap glyph only up to its last column that is not fully transparent,
     * and a TextDisplay centres the text on that width — a picture with empty space on its
     * right would sit off-centre. A pixel at alpha 1/255 in the last column keeps the full
     * width (and is never drawn: the text shader drops anything under 10% alpha).
     */
    function pinWidth(cv) {
        const g = cv.getContext('2d');
        const W = cv.width, H = cv.height;
        const col = g.getImageData(W - 1, 0, 1, H).data;
        for (let i = 3; i < col.length; i += 4) if (col[i]) return;
        const px = g.createImageData(1, 1);
        px.data[3] = 1;
        g.putImageData(px, W - 1, 0);
    }

    /** Frames stacked top to bottom, each w×h (Bedrock flip_book texture) */
    async function stripPng(srcs, w, h) {
        const c = document.createElement('canvas');
        c.width = w; c.height = h * srcs.length;
        const g = c.getContext('2d');
        g.imageSmoothingEnabled = false;
        for (let i = 0; i < srcs.length; i++) g.drawImage(await loadImage(srcs[i]), 0, i * h, w, h);
        return c.toDataURL('image/png');
    }

    /** Built-in arrow cursor (8×12) used when the project has no cursor picture */
    /** 1 × 1 white PNG (base64, no data: prefix) */
    function whitePixelPng() {
        return 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP4////fwAJ+wP99djxmgAAAABJRU5ErkJggg==';
    }

    function defaultCursorPng() {
        const rows = [
            'B.......',
            'BB......',
            'BWB.....',
            'BWWB....',
            'BWWWB...',
            'BWWWWB..',
            'BWWWWWB.',
            'BWWWWWWB',
            'BWWWBBBB',
            'BWBWB...',
            'BB.BWB..',
            '....BB..'
        ];
        const c = document.createElement('canvas');
        c.width = 8; c.height = 12;
        const g = c.getContext('2d');
        rows.forEach((r, y) => [...r].forEach((ch, x) => {
            if (ch === '.') return;
            g.fillStyle = ch === 'B' ? '#000000' : '#ffffff';
            g.fillRect(x, y, 1, 1);
        }));
        return c.toDataURL('image/png');
    }

    /* ───────────── Java: glyphs ───────────── */

    /**
     * One glyph per (picture, size). Pictures are redrawn at exactly the element size so the
     * glyph is w×h text pixels; the plugin scales the TextDisplay so 1 text pixel = 1 GUI pixel.
     */
    /** Largest glyph the Java client can show: its font atlas (FontTexture) is 256×256 */
    const MAX_TILE = 256;

    /** Splits w×h into a grid of tiles no bigger than max (equal sizes, last ones take the rest) */
    function tileGrid(w, h, max) {
        max = max || MAX_TILE;
        // tiles overlap their right / lower neighbour by 1 px: edges that only touch leave a
        // hairline gap in game (float rounding), so each tile is 1 px wider into the next one
        const cols = Math.ceil(w / (max - 1)), rows = Math.ceil(h / (max - 1));
        const tw = Math.ceil(w / cols), th = Math.ceil(h / rows);
        const out = [];
        for (let r = 0; r < rows; r++) for (let c = 0; c < cols; c++) {
            const x = c * tw, y = r * th;
            const ow = c < cols - 1 ? 1 : 0, oh = r < rows - 1 ? 1 : 0;
            out.push({ x, y, w: Math.min(tw + ow, w - x), h: Math.min(th + oh, h - y) });
        }
        return out;
    }

    class GlyphTable {
        constructor(ns) { this.ns = ns; this.byKey = new Map(); this.usedFiles = new Set(['cursor', 'kz_px']); this.next = FIRST_GLYPH; }
        /** One glyph for a w×h picture (GUI px), or for one tile of it; `detail` = texture px per GUI px */
        get(imageId, w, h, tile, detail) {
            const d = detail || 1;
            const tk = tile ? `@${tile.x},${tile.y}` : '';
            const key = `${imageId}|${w}x${h}${tk}|${d}`;
            let g = this.byKey.get(key);
            if (!g) {
                if (this.next > 0xF8FF) throw new Error('Too many different picture sizes (more than 6400)');
                const gw = tile ? tile.w : w, gh = tile ? tile.h : h;
                const suffix = (tile ? `_${tile.x}_${tile.y}` : '') + (d > 1 ? `_x${d}` : '');
                const base = String(imageId || 'img').toLowerCase().replace(/[^a-z0-9_]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 36) || 'img';
                let file = imageId === '__cursor' ? 'cursor' : `${base}_${w}x${h}${suffix}`;
                if (imageId !== '__cursor') {
                    if (this.usedFiles.has(file)) {
                        let n = 2;
                        while (this.usedFiles.has(`${file}_${n}`)) n++;
                        file = `${file}_${n}`;
                    }
                    this.usedFiles.add(file);
                }
                g = {
                    key, imageId, w: gw, h: gh, fullW: w, fullH: h, tile: tile || null, detail: d, cp: this.next++, ascent: Math.min(LINE_ASCENT, gh),
                    file
                };
                this.byKey.set(key, g);
            }
            return g;
        }
        /** Glyphs that draw the picture at w×h: one, or several tiles when it is bigger than 256 */
        tiles(imageId, w, h, detail) {
            const d = detail || 1;
            // the 256 limit is in texture pixels: a 4× picture gets tiles of at most 64 GUI px
            const max = Math.max(2, Math.floor(MAX_TILE / d));
            if (w <= max && h <= max) return [Object.assign({ x: 0, y: 0 }, this.get(imageId, w, h, null, d))];
            return tileGrid(w, h, max).map(t => Object.assign({ x: t.x, y: t.y }, this.get(imageId, w, h, t, d)));
        }
        all() { return [...this.byKey.values()]; }
    }

    function packMcmeta(desc) {
        return JSON.stringify({
            pack: {
                pack_format: JAVA_PACK_FORMAT,
                supported_formats: { min_inclusive: JAVA_PACK_FORMAT, max_inclusive: JAVA_PACK_MAX },
                min_format: JAVA_PACK_FORMAT,
                max_format: JAVA_PACK_MAX,
                description: desc
            }
        }, null, 2) + '\n';
    }

    /* ───────────── Bedrock: server_form.json ───────────── */

    /** Text the plugin puts in front of the form title so our pack knows which menu it is */
    function bedrockMarker(ns, menuId) { return `kz:${ns}:${menuId}|`; }

    /**
     * Text the plugin puts in front of every form button: "kzs03|Shop". A control placed
     * by hand cannot pick one entry of the form's button list (collection_index is ignored
     * outside a factory — every control read button 0), so the pack builds the buttons with
     * the game's own factory and each generated item shows only the element whose marker
     * its text carries.
     */
    function slotMarker(slot) { return 'kzs' + String(slot).padStart(2, '0') + '|'; }

    const COLLECTION_TEXT = { binding_type: 'collection', binding_collection_name: 'form_buttons', binding_name: '#form_button_text', binding_condition: 'once' };
    const COLLECTION_LEN_VIS = { binding_name: '#form_button_length', binding_name_override: '#collection_length', binding_condition: 'always_when_visible' };
    const showIfSlot = (slot) => ({ binding_type: 'view', source_property_name: `(not ((#form_button_text - '${slotMarker(slot)}') = #form_button_text))`, target_property_name: '#visible', binding_condition: 'once' });
    const textOfSlot = (slot) => ({ binding_type: 'view', source_property_name: `(#form_button_text - '${slotMarker(slot)}')`, target_property_name: '#kz_text', binding_condition: 'once' });

    function sameAnimVal(a, b) {
        if (typeof a === 'number' && typeof b === 'number') return Math.abs(a - b) < 1e-6;
        if (Array.isArray(a) && Array.isArray(b) && a.length === b.length) {
            return a.every((v, i) => Math.abs(Number(v) - Number(b[i])) < 1e-6);
        }
        return false;
    }

    function ctrlEntry(key, def) {
        if (def && def._inherit) {
            const clean = Object.assign({}, def);
            const inh = clean._inherit;
            delete clean._inherit;
            return { [`${key}@${inh}`]: clean };
        }
        return { [key]: def };
    }

    function rouletteGridBoxes(el, count, slotW, gap) {
        const rows = count >= 6 ? 2 : 1;
        const colsTop = Math.ceil(count / rows);
        const availW = Math.max(24, el.w - 16);
        const availH = Math.max(24, el.h - 14);
        const maxCardW = Math.floor((availW - (colsTop - 1) * gap) / colsTop);
        const maxCardH = Math.floor((availH - (rows - 1) * gap) / rows);
        const size = Math.max(12, Math.min(slotW, maxCardW, maxCardH));
        const totalH = rows * size + (rows - 1) * gap;
        const startY = (el.h - totalH) * 0.5;
        const boxes = [];
        for (let idx = 0; idx < count; idx++) {
            const row = idx < colsTop ? 0 : 1;
            const rowCols = row === 0 ? colsTop : (count - colsTop);
            const col = row === 0 ? idx : (idx - colsTop);
            const rowW = rowCols * size + (rowCols - 1) * gap;
            const startX = (el.w - rowW) * 0.5;
            boxes.push({
                x: Math.round(startX + col * (size + gap)),
                y: Math.round(startY + row * (size + gap)),
                size
            });
        }
        return boxes;
    }

    function makeAnimChain(targetObj, targetNs, prefix, prop, segs) {
        if (!segs || !segs.length) return null;
        const clean = [];
        for (const s of segs) {
            if (!s || s.dur <= 0.005) continue;
            const prev = clean[clean.length - 1];
            if (prev && sameAnimVal(prev.from, prev.to) && sameAnimVal(s.from, s.to) && sameAnimVal(prev.from, s.from)) {
                prev.dur += s.dur;
            } else {
                clean.push({ from: s.from, to: s.to, dur: s.dur, ease: s.ease });
            }
        }
        if (!clean.length) return null;
        const name = (i) => `${prefix}_${prop}_${i}`;
        clean.forEach((s, i) => {
            const def = {
                anim_type: prop,
                easing: s.ease || 'linear',
                from: s.from,
                to: s.to,
                duration: Math.max(0.01, r3(s.dur))
            };
            if (i < clean.length - 1) def.next = `@${targetNs}.${name(i + 1)}`;
            targetObj[name(i)] = def;
        });
        return `@${targetNs}.${name(0)}`;
    }

    function rouletteStaticCard(rw, opts, commonNs) {
        const o = opts || {};
        const bgKey = commonNs ? `bg@${commonNs}.solid` : 'bg';
        const barKey = commonNs ? `bar@${commonNs}.solid` : 'bar';
        const solidBase = commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background', size: ['100%', '100%'], keep_ratio: false };
        const controls = [
            {
                [bgKey]: Object.assign({}, solidBase, {
                    color: o.mystery ? [0.12, 0.16, 0.25] : [0.1, 0.12, 0.18],
                    alpha: o.alpha != null ? o.alpha : 0.92, layer: 1
                })
            },
            {
                [barKey]: {
                    ...(commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background', keep_ratio: false }),
                    anchor_from: 'top_left', anchor_to: 'top_left',
                    size: ['100%', 2],
                    color: hexToRgb(o.accent || (rw && rw.color) || '#3b82f6'),
                    alpha: o.alpha != null ? Math.min(1, o.alpha + 0.08) : 1.0, layer: 2
                }
            }
        ];
        if (o.mystery) {
            controls.push({
                q: {
                    type: 'label', text: '?', localize: false,
                    color: [0.96, 0.77, 0.33], shadow: true, font_scale_factor: 1.25,
                    layer: 3
                }
            });
        } else if (o.winnerSlotControl) {
            controls.push({ winner_icon: o.winnerSlotControl });
        } else if (rw) {
            const tex = GS.Items ? GS.Items.bedrockTexture({ item: rw.item }) : null;
            if (tex) controls.push({ icon: { type: 'image', texture: tex, size: ['68%', '68%'], layer: 3, bilinear: false } });
        }
        return controls;
    }

    /* ───────────── Map element (KaizerCore) ─────────────
       The plugin puts the map in the element's form slot when the page opens: "KZMg" + X + Y + D + 2 letters per
       cell, 33 x 33 cells (the same string as the HUD minimap: KaizerCore HudMap.data; D = the way the player
       faces, a..p clockwise from north, for the arrow). The form shows the
       first 32 x 32 cells; each picture picks textures/kaizercore_map/c<2 letters>. Same palette as
       src-tauri/src/minimap.rs. */
    const MAP_BASE = [
        0x000000, 0x7FB238, 0xF7E9A3, 0xC7C7C7, 0xFF0000, 0xA0A0FF, 0xA7A7A7, 0x007C00, 0xFFFFFF, 0xA4A8B8,
        0x976D4D, 0x707070, 0x4040FF, 0x8F7748, 0xFFFCF5, 0xD87F33, 0xB24CD8, 0x6699D8, 0xE5E533, 0x7FCC19,
        0xF27FA5, 0x4C4C4C, 0x999999, 0x4C7F99, 0x7F3FB2, 0x334CB2, 0x664C33, 0x667F33, 0x993333, 0x191919,
        0xFAEE4D, 0x5CDBD5, 0x4A80FF, 0x00D93A, 0x815631, 0x700200, 0xD1B1A1, 0x9F5224, 0x95576C, 0x706C8A,
        0xBA8524, 0x677535, 0xA04D4E, 0x392923, 0x876B62, 0x575C5C, 0x7A4958, 0x4C3E5C, 0x4C3223, 0x4C522A,
        0x8E3C2E, 0x251610, 0xBD3031, 0x943F61, 0x5C191D, 0x167E86, 0x3A8E8C, 0x562C3E, 0x14B485, 0x646464,
        0xD8AF93, 0x7FA796
    ];
    const MAP_SHADE = [180, 220, 255, 135];
    const MAP_TEX = 'textures/kaizercore_map';
    const MAP_CELLS = 32, MAP_DATA_CELLS = 33, MAP_HEAD = 7;
    const mapCode = (idx) => (idx >> 2) === 0 ? 'aa' : String.fromCharCode(97 + Math.floor(idx / 26), 97 + idx % 26);

    /** the map pictures for the Bedrock pack (4 x 4 colour squares, shapes): [{ path, base64 }] */
    function mapTextures() {
        const out = [];
        const png = (w, h, draw) => {
            const c = document.createElement('canvas');
            c.width = w; c.height = h;
            draw(c.getContext('2d'), w, h);
            return c.toDataURL('image/png').split(',')[1];
        };
        const solid = (css) => png(4, 4, (g) => { g.fillStyle = css; g.fillRect(0, 0, 4, 4); });
        out.push({ path: `${MAP_TEX}/caa.png`, base64: png(4, 4, () => {}) });
        out.push({ path: `${MAP_TEX}/czz.png`, base64: solid('rgb(255,48,48)') });
        // big map pins: home (orange) with a dark edge; "arrow_z" = no player arrow (another world)
        out.push({ path: `${MAP_TEX}/czh.png`, base64: solid('rgb(255,150,30)') });
        out.push({ path: `${MAP_TEX}/czk.png`, base64: solid('rgb(28,28,28)') });
        out.push({ path: `${MAP_TEX}/arrow_z.png`, base64: png(4, 4, () => {}) });
        for (let i = 4; i < MAP_BASE.length * 4; i++) {
            const c = MAP_BASE[i >> 2], m = MAP_SHADE[i & 3];
            const ch = (sh) => Math.floor(((c >> sh) & 255) * m / 255);
            out.push({ path: `${MAP_TEX}/c${mapCode(i)}.png`, base64: solid(`rgb(${ch(16)},${ch(8)},${ch(0)})`) });
        }
        // the player arrow, 16 ways (as KaizerCore / minimap.rs)
        for (let d = 0; d < 16; d++) {
            out.push({ path: `${MAP_TEX}/arrow_${String.fromCharCode(97 + d)}.png`, base64: png(32, 32, (g) => {
                g.translate(16, 16); g.rotate(d * Math.PI / 8); g.translate(-16, -16);
                g.beginPath(); g.moveTo(16, 3); g.lineTo(26, 28); g.lineTo(16, 22); g.lineTo(6, 28); g.closePath();
                g.fillStyle = '#ffffff'; g.fill();
                g.lineWidth = 2; g.lineJoin = 'round'; g.strokeStyle = '#1e1e1e'; g.stroke();
            }) });
        }
        out.push({ path: `${MAP_TEX}/round_bg.png`, base64: png(128, 128, (g) => { g.fillStyle = '#fff'; g.beginPath(); g.arc(64, 64, 64, 0, Math.PI * 2); g.fill(); }) });
        out.push({ path: `${MAP_TEX}/ring.png`, base64: png(128, 128, (g) => { g.strokeStyle = '#fff'; g.lineWidth = 5; g.beginPath(); g.arc(64, 64, 61.5, 0, Math.PI * 2); g.stroke(); }) });
        // menu map ring: inner edge 0.86 of the outer one (covers the circle's stepped edge)
        out.push({ path: `${MAP_TEX}/ring_form.png`, base64: png(128, 128, (g) => { g.fillStyle = '#fff'; g.beginPath(); g.arc(64, 64, 64, 0, Math.PI * 2); g.arc(64, 64, 64 * 0.86, 0, Math.PI * 2, true); g.fill('evenodd'); }) });
        out.push({ path: `${MAP_TEX}/square_frame.png`, base64: png(128, 128, (g) => { g.strokeStyle = '#fff'; g.lineWidth = 5; g.strokeRect(2.5, 2.5, 123, 123); }) });
        return out;
    }

    /** Big map sizes: view cells -> data cells (rows of data + 1). 24 keeps the data as short as the area map
     *  (~2.2 KB, works in game); 32 / 40 are bigger and heavier (test them on phones). */
    function bigMapSize(view) {
        // 24 x 24 always: Bedrock builds every page of the pack whenever a form opens, and bigger maps (4225 / 6561
        // cells) left the form blank or frozen in game. Wider = more blocks per cell (Distance), not more cells.
        return { view: 24, n: 32 };
    }

    /**
     * Big map ("world" mode): the plugin sends n x n cells (rows of n + 1) around the player, or the world's spawn
     * when the page shows another world, homes painted in as pins. The form shows a view x view window of it;
     * two bars of 5 radio toggles (under and right of the map) move that window on the player's screen only — no
     * form reopens. The data is read like the area map (one panel reads the button text); each row panel cuts its
     * own row, and each cell cuts its two letters from that short row (cheap every frame).
     */
    function bedrockWorldMap(el, slot, pos, commonNs, ns, menuId) {
        const { view, n } = bigMapSize(M().int(el.mapViewCells, 24));
        const data = n + 1, step = (n - view) / 4;
        const barW = 7, gap = 2;
        const boxW = Math.max(40, M().num(el.w, 160) - barW - gap), boxH = Math.max(40, M().num(el.h, 160) - barW - gap);
        const kx = r3(boxW / view), ky = r3(boxH / view);
        const slug = M().slug(el.id, 'm');
        const fromData = (expr, target) => ({ binding_type: 'view', binding_condition: 'always_when_visible', source_control_name: 'kzb', resolve_ancestor_scope: true, source_property_name: expr, target_property_name: target });
        const rows = [];
        for (let r = 0; r < data; r++) {
            const rs = MAP_HEAD + 2 * r * data, re = rs + 2 * data;
            const cells = [];
            for (let c = 0; c < data; c++) {
                const s0 = 2 * c, e0 = s0 + 2;
                const sub = s0 === 0 ? `('%.2s' * #r)` : `(('%.${e0}s' * #r) - ('%.${s0}s' * #r))`;
                cells.push({ [`c${c}@${commonNs}.map_cell`]: {
                    size: [r3(kx + 1), r3(ky + 1)], offset: [r3(c * kx), 0],
                    bindings: [{ binding_type: 'view', binding_condition: 'always_when_visible', source_control_name: `r${r}`, resolve_ancestor_scope: true, source_property_name: `('${MAP_TEX}/c' + ${sub})`, target_property_name: '#texture' }]
                } });
            }
            rows.push({ [`r${r}`]: {
                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left', offset: [0, r3(r * ky)], size: [r3(data * kx), r3(ky + 1)],
                bindings: [fromData(`(('%.${re}s' * #s) - ('%.${rs}s' * #s))`, '#r')],
                controls: cells
            } });
        }
        // the player arrow in the middle of the data (letter 7: the way they face, "z" = not in this world)
        const aw = Math.max(9, 3 * kx), ah = Math.max(9, 3 * ky);
        rows.push({ player: {
            type: 'image', texture: `${MAP_TEX}/arrow_z`, size: [r3(aw), r3(ah)], layer: 3, anchor_from: 'top_left', anchor_to: 'top_left',
            offset: [r3((n / 2 + 0.5) * kx - aw / 2), r3((n / 2 + 0.5) * ky - ah / 2)],
            bindings: [fromData(`('${MAP_TEX}/arrow_' + (('%.7s' * #s) - ('%.6s' * #s)))`, '#texture')]
        } });
        const tg = (axis, j) => `m${axis}${j}_${slug}`;
        // one spacer per position, shown while its toggle is on: the window starts at j steps
        const spacers = (axis) => [0, 1, 2, 3, 4].map(j => ({ [`s${axis}${j}`]: {
            type: 'panel', size: axis === 'x' ? [r3((4 - j) * step * kx), 1] : [1, r3((4 - j) * step * ky)], visible: j === 2,
            // the bars are beside the map, not above it: "clip" (their sibling) copies their states, the spacers read
            // them from it (resolve_ancestor_scope only finds ancestors)
            bindings: [{ binding_type: 'view', binding_condition: 'always_when_visible', source_control_name: 'clip', resolve_ancestor_scope: true, source_property_name: `#m${axis}${j}`, target_property_name: '#visible' }]
        } }));
        const grid = { grid: { type: 'panel', size: [r3(data * kx), r3(data * ky)], controls: rows } };
        const sy = { sy: { type: 'stack_panel', orientation: 'vertical', size: [r3(data * kx), r3((data + 4 * step) * ky)], controls: spacers('y').concat([grid]) } };
        const sx = { sx: {
            type: 'stack_panel', orientation: 'horizontal', anchor_from: 'top_left', anchor_to: 'top_left',
            offset: [r3(-4 * step * kx), r3(-4 * step * ky)], size: [r3((data + 4 * step) * kx), r3((data + 4 * step) * ky)],
            controls: spacers('x').concat([sy])
        } };
        const rgb = (hex) => hexToRgb(hex || '#000000');
        const bgA = M().clamp(M().num(el.mapBgAlpha, 0.45), 0, 1);
        const inner = [
            { bg: { type: 'image', texture: 'textures/ui/white_background', keep_ratio: false, color: rgb(el.mapBgColor), alpha: bgA > 0 ? bgA : 1, size: [boxW, boxH], anchor_from: 'top_left', anchor_to: 'top_left', layer: 0 } },
            { clip: {
                type: 'panel', size: [boxW, boxH], anchor_from: 'top_left', anchor_to: 'top_left', clips_children: true, layer: 1, controls: [sx],
                bindings: ['x', 'y'].flatMap(axis => [0, 1, 2, 3, 4].map(j => ({ binding_type: 'view', binding_condition: 'always_when_visible', source_control_name: tg(axis, j), source_property_name: '#toggle_state', target_property_name: `#m${axis}${j}` })))
            } }
        ];
        if (el.mapBorder !== false) inner.push({ frame: { type: 'image', texture: `${MAP_TEX}/square_frame`, keep_ratio: false, color: rgb(el.mapBorderColor || '#d9d9d9'), size: [boxW + 4, boxH + 4], anchor_from: 'top_left', anchor_to: 'top_left', offset: [-2, -2], layer: 3 } });
        // the two bars of position toggles
        const face = (col, alpha) => ({ type: 'image', texture: 'textures/ui/white_background', keep_ratio: false, color: col, alpha, size: ['100%', '100%'] });
        const bar = (axis) => [0, 1, 2, 3, 4].map(j => {
            const len = (axis === 'x' ? boxW : boxH) / 5;
            return { [`${tg(axis, j)}@${commonNs}.pan_tab_base`]: {
                anchor_from: 'top_left', anchor_to: 'top_left', layer: 4,
                offset: axis === 'x' ? [r3(j * len + 1), boxH + gap] : [boxW + gap, r3(j * len + 1)],
                size: axis === 'x' ? [r3(len - 2), barW] : [barW, r3(len - 2)],
                toggle_name: `${ns}_m${axis}_${menuId}_${slug}`,
                toggle_group_forced_index: j,
                toggle_group_default_selected: 2,
                toggle_default_state: j === 2,
                controls: [
                    { checked: face(rgb(el.mapBorderColor || '#d9d9d9'), 1) },
                    { unchecked: face([0.15, 0.18, 0.24], 0.9) },
                    { checked_hover: face(rgb(el.mapBorderColor || '#d9d9d9'), 1) },
                    { unchecked_hover: face([0.28, 0.34, 0.44], 0.95) }
                ]
            } };
        });
        // kzb: reads the button text once per frame (as the area map's kzgm, which works in game)
        return { type: 'panel', ...pos, controls: [{ kzb: {
            type: 'panel', size: ['100%', '100%'], anchor_from: 'top_left', anchor_to: 'top_left',
            bindings: [COLLECTION_TEXT, { binding_type: 'view', binding_condition: 'always_when_visible', source_property_name: `(#form_button_text - '${slotMarker(slot)}')`, target_property_name: '#s' }],
            controls: inner.concat(bar('x'), bar('y'))
        } }] };
    }

    /** Bedrock form control for a Map element in slot `slot` */
    function bedrockMap(el, slot, pos) {
        const circle = el.mapShape === 'circle';
        const cw = 100 / MAP_CELLS;
        const pct = (v) => `${v.toFixed(4)}%`;
        const cells = [];
        for (let r = 0; r < MAP_CELLS; r++) {
            for (let c = 0; c < MAP_CELLS; c++) {
                // circle: only cells whose corners (+1 px overlap, up to half a cell) stay within 16.4 cells; the
                // ring (outer edge 16.5 cells, inner 0.86 of that) covers the stepped edge (worked out: the filled
                // area never stops before 0.874 x 16.5)
                if (circle) {
                    const h = MAP_CELLS / 2, far = (x, y) => (x - h) * (x - h) + (y - h) * (y - h) > 16.4 * 16.4;
                    if (far(c, r) || far(c + 1.5, r) || far(c, r + 1.5) || far(c + 1.5, r + 1.5)) continue;
                }
                const i = r * MAP_DATA_CELLS + c, s = MAP_HEAD + 2 * i, e = s + 2;
                cells.push({ [`c${i}`]: {
                    type: 'image', texture: `${MAP_TEX}/caa`, keep_ratio: false,
                    size: [`${cw.toFixed(4)}%+1px`, `${cw.toFixed(4)}%+1px`], offset: [pct(c * cw), pct(r * cw)],
                    anchor_from: 'top_left', anchor_to: 'top_left',
                    bindings: [{ binding_type: 'view', binding_condition: 'always_when_visible', source_control_name: 'kzgm', resolve_ancestor_scope: true,
                        source_property_name: `('${MAP_TEX}/c' + (('%.${e}s' * #s) - ('%.${s}s' * #s)))`, target_property_name: '#texture' }]
                } });
            }
        }
        const rgb = (hex) => hexToRgb(hex || '#000000');
        const controls = [];
        const bgA = M().clamp(M().num(el.mapBgAlpha, 0.45), 0, 1);
        if (bgA > 0) controls.push({ bg: { type: 'image', texture: circle ? `${MAP_TEX}/round_bg` : 'textures/ui/white_background', keep_ratio: false, color: rgb(el.mapBgColor), alpha: bgA, size: ['100%', '100%'], layer: 0 } });
        controls.push({ kzgm: {
            type: 'panel', size: ['100%', '100%'], layer: 1,
            bindings: [COLLECTION_TEXT, { binding_type: 'view', binding_condition: 'always_when_visible', source_property_name: `(#form_button_text - '${slotMarker(slot)}')`, target_property_name: '#s' }],
            controls: cells
        } });
        if (el.mapCenter !== 'point') {
            // the player: an arrow turned the way they faced when the page opened (letter 7 of the data)
            // inside kzgm (the cells' array, which kzgm already holds), so it finds kzgm's #s like the cells
            cells.push({ player: {
                type: 'image', texture: `${MAP_TEX}/arrow_a`, size: [`${(3 * cw).toFixed(4)}%`, `${(3 * cw).toFixed(4)}%`], layer: 2,
                bindings: [{ binding_type: 'view', binding_condition: 'always_when_visible', source_control_name: 'kzgm', resolve_ancestor_scope: true, source_property_name: `('${MAP_TEX}/arrow_' + (('%.7s' * #s) - ('%.6s' * #s)))`, target_property_name: '#texture' }]
            } });
        }
        if (circle) {
            // always a ring on a circle (it makes the round edge); "no frame" = the ring in the background colour
            const ringCol = el.mapBorder !== false ? rgb(el.mapBorderColor || '#d9d9d9') : rgb(el.mapBgColor);
            controls.push({ frame: { type: 'image', texture: `${MAP_TEX}/ring_form`, keep_ratio: false, color: ringCol, size: ['103.125%', '103.125%'], layer: 3 } });
        } else if (el.mapBorder !== false) {
            controls.push({ frame: { type: 'image', texture: `${MAP_TEX}/square_frame`, keep_ratio: false, color: rgb(el.mapBorderColor || '#d9d9d9'), size: ['100%+4px', '100%+4px'], layer: 3 } });
        }
        return { type: 'panel', ...pos, controls };
    }

    function bedrockElement(el, slot, layer, texOf, stripOf, commonNs) {
        const pos = { anchor_from: 'top_left', anchor_to: 'top_left', offset: [el.x, el.y], size: [el.w, el.h], layer };
        // animated picture: every frame stacked in one texture, played with a flip_book anim
        const strip = stripOf ? stripOf(el) : null;
        const pic = (tex) => strip ? { texture: strip.texture, uv_size: strip.uvSize, uv: strip.uv } : { texture: tex };
        const solidTag = (k) => commonNs ? `${k}@${commonNs}.solid` : k;
        const solidBase = commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background', size: ['100%', '100%'], keep_ratio: false };
        if (el.type === 'image') {
            return { type: 'image', ...pic(texOf(el.image)), keep_ratio: false, ...pos };
        }
        if (M().isPlayer(el)) return bedrockPlayer(el, pos);
        if (el.type === 'map') return el.mapMode === 'world' ? bedrockWorldMap(el, slot, pos, commonNs, bedrockElement.ns || 'kz', bedrockElement.menuId || 'm') : bedrockMap(el, slot, pos);
        if (el.type === 'roulette') {
            const rewards = Array.isArray(el.rewards) && el.rewards.length ? el.rewards : [{ name: 'Prize', item: 'minecraft:diamond', color: '#3b82f6' }];
            const style = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(el.spinStyle) ? el.spinStyle : 'csgo';
            const slotW = Math.max(12, M().int(el.slotSize, 44));
            const gap = Math.max(0, M().int(el.slotGap, 6));
            const step = slotW + gap;
            const reels = M().clamp(M().int(el.reels, 3), 1, 5);
            const cardCount = M().clamp(M().int(el.cardCount, 5), 3, 9);
            const needleCol = hexToRgb(el.pointerColor || '#ff4d4f');
            const cards = [];
            let showVertNeedle = false;
            let showHorizNeedle = false;

            if (style === 'flash' || style === 'flip') {
                const boxes = rouletteGridBoxes(el, cardCount, slotW, gap);
                boxes.forEach((b, idx) => {
                    const rw = rewards[idx % rewards.length];
                    cards.push({
                        ['rc_' + idx]: {
                            type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [b.x, b.y], size: [b.size, b.size], layer: 1,
                            controls: rouletteStaticCard(rw, { mystery: style === 'flip', accent: style === 'flip' ? (el.borderColor || '#e5a43a') : rw.color }, commonNs)
                        }
                    });
                });
            } else if (style === 'slot_v') {
                showHorizNeedle = true;
                const availW = Math.max(20, el.w - 12 - (reels - 1) * gap);
                const cardW = Math.max(12, Math.min(slotW, Math.floor(availW / reels)));
                const cardH = Math.max(12, Math.min(slotW, Math.floor((el.h - 8) * 0.52)));
                const stepV = cardH + gap;
                const totalW = reels * cardW + (reels - 1) * gap;
                const startX = Math.round((el.w - totalW) * 0.5);
                for (let r = 0; r < reels; r++) {
                    const lx = Math.round(startX + r * (cardW + gap));
                    if (r > 0) {
                        cards.push({
                            [solidTag('sep_' + r)]: {
                                ...(commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background', keep_ratio: false }),
                                anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [Math.round(lx - gap * 0.5), 4], size: [1, Math.max(4, el.h - 8)],
                                color: [1, 1, 1], alpha: 0.14, layer: 2
                            }
                        });
                    }
                    for (let row = 0; row < 4; row++) {
                        const rw = rewards[(row + r) % rewards.length];
                        const cy = Math.round((el.h - cardH) * 0.5 + (row - 1) * stepV);
                        cards.push({
                            [`rc_${r}_${row}`]: {
                                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [lx, cy], size: [cardW, cardH], layer: 1,
                                controls: rouletteStaticCard(rw, null, commonNs)
                            }
                        });
                    }
                }
            } else {
                showVertNeedle = true;
                const cardH = Math.max(10, Math.min(el.h - 6, slotW));
                const cy = Math.round((el.h - cardH) * 0.5);
                for (let idx = 0; idx < 8; idx++) {
                    const rw = rewards[idx % rewards.length];
                    const cx = Math.round((el.w - slotW) * 0.5 + (idx - 2) * step);
                    cards.push({
                        ['rc_' + idx]: {
                            type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [cx, cy], size: [slotW, cardH], layer: 1,
                            controls: rouletteStaticCard(rw, null, commonNs)
                        }
                    });
                }
            }
            const rc = [
                { [solidTag('bg')]: Object.assign({}, solidBase, { color: hexToRgb(el.bgColor || '#0d111a'), alpha: 0.92, layer: 0 }) },
                ...cards
            ];
            if (showVertNeedle) {
                rc.push({ [solidTag('needle')]: { ...(commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background', keep_ratio: false }), anchor_from: 'top_middle', anchor_to: 'top_middle', size: [2, '100%'], color: needleCol, layer: 6 } });
            }
            if (showHorizNeedle) {
                rc.push({ [solidTag('needle')]: { ...(commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background', keep_ratio: false }), anchor_from: 'left_middle', anchor_to: 'left_middle', size: ['100%', 2], color: needleCol, layer: 6 } });
            }
            return { type: 'panel', ...pos, clips_children: true, controls: rc };
        }
        if (el.type === 'item') {
            if (slot != null) {
                return {
                    type: 'panel', ...pos,
                    bindings: [COLLECTION_TEXT, showIfSlot(slot)],
                    controls: [{
                        icon: {
                            type: 'image',
                            size: ['100%', '100%'],
                            layer: 1,
                            bilinear: false,
                            bindings: [
                                { binding_type: 'collection', binding_collection_name: 'form_buttons', binding_name: '#form_button_texture', binding_name_override: '#texture', binding_condition: 'once' },
                                { binding_type: 'collection', binding_collection_name: 'form_buttons', binding_name: '#form_button_texture_file_system', binding_name_override: '#texture_file_system', binding_condition: 'once' },
                                { binding_type: 'collection', binding_collection_name: 'form_buttons', binding_name: '#form_button_texture', binding_condition: 'once' },
                                { binding_type: 'view', source_property_name: "(not (#form_button_texture = ''))", target_property_name: '#visible', binding_condition: 'once' }
                            ]
                        }
                    }]
                };
            }
            // static item texture from pack or vanilla mapping
            const tex = GS.Items ? GS.Items.bedrockTexture(el) : null;
            return tex ? { type: 'image', texture: tex, ...pos } : { type: 'panel', ...pos };
        }
        if (el.type === 'custom_model') {
            const tex = String(el.bedrockTexture || '').trim() || (GS.Items && GS.Items.customBedrockPath ? GS.Items.customBedrockPath(el.modelId) : null);
            return tex ? { type: 'image', texture: tex, ...pos } : { type: 'panel', ...pos };
        }
        if (el.type === 'input') {
            const bgHex = hexToRgb(el.bgColor || '#161b26');
            const brHex = hexToRgb(el.borderColor || '#52a0f0');
            const face = (bgTint, brAlpha) => ({
                type: 'panel', size: ['100%', '100%'],
                controls: [
                    { [solidTag('bg')]: Object.assign({}, solidBase, { color: bgTint, alpha: 0.88 }) },
                    { [solidTag('border_t')]: { ...(commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background' }), anchor_from: 'top_left', anchor_to: 'top_left', size: ['100%', 1], color: brHex, alpha: brAlpha } },
                    { [solidTag('border_b')]: { ...(commonNs ? {} : { type: 'image', texture: 'textures/ui/white_background' }), anchor_from: 'bottom_left', anchor_to: 'bottom_left', size: ['100%', 1], color: brHex, alpha: brAlpha } }
                ]
            });
            const btnBase = commonNs
                ? { _inherit: `${commonNs}.form_btn_base` }
                : {
                    type: 'button', default_control: 'default', hover_control: 'hover', pressed_control: 'pressed',
                    sound_name: 'random.click', sound_volume: 1.0,
                    button_mappings: [
                        { from_button_id: 'button.menu_select', to_button_id: 'button.form_button_click', mapping_type: 'pressed' },
                        { from_button_id: 'button.menu_ok', to_button_id: 'button.form_button_click', mapping_type: 'focused' }
                    ]
                };
            return {
                ...btnBase, ...pos,
                bindings: [{ binding_type: 'collection_details', binding_collection_name: 'form_buttons' }, COLLECTION_TEXT, showIfSlot(slot)],
                controls: [
                    { default: face(bgHex, 0.9) },
                    { hover: face(bgHex.map(c => Math.min(1, c + 0.12)), 1.0) },
                    { pressed: face(bgHex.map(c => Math.max(0, c - 0.08)), 1.0) },
                    {
                        label: {
                            type: 'label', layer: 2,
                            text: '#kz_text',
                            localize: false,
                            bindings: [COLLECTION_TEXT, textOfSlot(slot)],
                            color: hexToRgb(el.textColor || '#ffffff'),
                            shadow: el.shadow !== false,
                            font_scale_factor: Math.max(0.25, M().num(el.scale, 1)),
                            text_alignment: el.align === 'left' ? 'left' : el.align === 'right' ? 'right' : 'center'
                        }
                    }
                ]
            };
        }
        if (el.type === 'text') {
            if (slot != null) {
                return {
                    type: 'label', ...pos,
                    text: '#kz_text',
                    localize: false,
                    bindings: [COLLECTION_TEXT, textOfSlot(slot), showIfSlot(slot)],
                    color: hexToRgb(el.color),
                    shadow: !!el.shadow,
                    font_scale_factor: Math.max(0.25, M().num(el.scale, 1)),
                    text_alignment: el.align === 'left' ? 'left' : el.align === 'right' ? 'right' : 'center'
                };
            }
            return {
                type: 'label', ...pos,
                text: toBedrockStaticText(el.text || '', el.color),
                localize: false,
                color: hexToRgb(el.color),
                shadow: !!el.shadow,
                font_scale_factor: Math.max(0.25, M().num(el.scale, 1)),
                text_alignment: el.align === 'left' ? 'left' : el.align === 'right' ? 'right' : 'center'
            };
        }
        // button
        const img = el.image ? texOf(el.image) : null;
        const hov = el.hoverImage ? texOf(el.hoverImage) : img;
        const btnBase = commonNs
            ? { _inherit: `${commonNs}.form_btn_base` }
            : {
                type: 'button', default_control: 'default', hover_control: 'hover', pressed_control: 'pressed',
                sound_name: 'random.click', sound_volume: 1.0,
                button_mappings: [
                    { from_button_id: 'button.menu_select', to_button_id: 'button.form_button_click', mapping_type: 'pressed' },
                    { from_button_id: 'button.menu_ok', to_button_id: 'button.form_button_click', mapping_type: 'focused' }
                ]
            };
        if (isToggleBtn(el)) {
            const offImg = el.offImage ? texOf(el.offImage) : img;
            const offHov = el.offHoverImage ? texOf(el.offHoverImage) : (el.offImage ? offImg : hov);
            const sp = 'kzs' + String(slot).padStart(2, '0');
            const onMark = sp + ':1|';
            const offMark = sp + ':0|';
            const visOn = { binding_type: 'view', source_property_name: `(not ((#form_button_text - '${onMark}') = #form_button_text))`, target_property_name: '#visible', binding_condition: 'once' };
            const visOff = { binding_type: 'view', source_property_name: `(not ((#form_button_text - '${offMark}') = #form_button_text))`, target_property_name: '#visible', binding_condition: 'once' };
            const toggleFace = (name, onTex, offTex, tintOn, tintOff) => ({
                [name]: {
                    type: 'panel', size: ['100%', '100%'],
                    controls: [
                        onTex
                            ? { on_pic: { type: 'image', texture: onTex, size: ['100%', '100%'], keep_ratio: false, ...(tintOn ? { color: tintOn } : {}), bindings: [COLLECTION_TEXT, visOn] } }
                            : { [solidTag(name + '_on')]: Object.assign({}, solidBase, { alpha: tintOn ? 0.18 : 0.0, bindings: [COLLECTION_TEXT, visOn] }) },
                        offTex
                            ? { off_pic: { type: 'image', texture: offTex, size: ['100%', '100%'], keep_ratio: false, ...(tintOff ? { color: tintOff } : {}), bindings: [COLLECTION_TEXT, visOff] } }
                            : { [solidTag(name + '_off')]: Object.assign({}, solidBase, { alpha: tintOff ? 0.18 : 0.0, bindings: [COLLECTION_TEXT, visOff] }) }
                    ]
                }
            });
            return {
                ...btnBase, ...pos,
                bindings: [
                    { binding_type: 'collection_details', binding_collection_name: 'form_buttons' },
                    COLLECTION_TEXT,
                    { binding_type: 'view', source_property_name: `(not ((#form_button_text - '${sp}:') = #form_button_text))`, target_property_name: '#visible', binding_condition: 'once' }
                ],
                controls: [
                    toggleFace('default', img, offImg, null, null),
                    toggleFace('hover', hov, offHov, el.hoverImage ? null : [0.82, 0.82, 0.82], el.offHoverImage ? null : [0.82, 0.82, 0.82]),
                    toggleFace('pressed', hov, offHov, [0.7, 0.7, 0.7], [0.7, 0.7, 0.7]),
                    {
                        label: {
                            type: 'label', layer: 2,
                            text: '#kz_text',
                            localize: false,
                            bindings: [
                                COLLECTION_TEXT,
                                { binding_type: 'view', source_property_name: `((#form_button_text - '${onMark}') - '${offMark}')`, target_property_name: '#kz_text', binding_condition: 'once' }
                            ],
                            color: hexToRgb(el.labelColor),
                            shadow: el.labelShadow !== false,
                            font_scale_factor: Math.max(0.25, M().num(el.labelScale, 1)),
                            text_alignment: 'center'
                        }
                    }
                ]
            };
        }
        const faceCtrl = (name, tex, tint) => tex
            ? { [name]: { type: 'image', ...(tex === img ? pic(tex) : { texture: tex }), size: ['100%', '100%'], keep_ratio: false, ...(tint ? { color: tint } : {}) } }
            : { [solidTag(name)]: Object.assign({}, solidBase, { alpha: tint ? 0.18 : 0.0 }) };
        return {
            ...btnBase, ...pos,
            bindings: [{ binding_type: 'collection_details', binding_collection_name: 'form_buttons' }, COLLECTION_TEXT, showIfSlot(slot)],
            controls: [
                faceCtrl('default', img, null),
                faceCtrl('hover', hov, el.hoverImage ? null : [0.82, 0.82, 0.82]),
                faceCtrl('pressed', hov, [0.7, 0.7, 0.7]),
                {
                    label: {
                        type: 'label', layer: 2,
                        text: '#kz_text',
                        localize: false,
                        bindings: [COLLECTION_TEXT, textOfSlot(slot)],
                        color: hexToRgb(el.labelColor),
                        shadow: el.labelShadow !== false,
                        font_scale_factor: Math.max(0.25, M().num(el.labelScale, 1)),
                        text_alignment: 'center'
                    }
                }
            ]
        };
    }

    /**
     * Player Head / Player Model on Bedrock, done like the HUD's Player Head: the game's
     * paper_doll_renderer (the player looking at the form) in a panel — a head clips a bigger
     * doll so only the head shows. The doll can only be that player, so a head / model of
     * someone else shows the game's own Steve skin (cut out of textures/entity/steve).
     */
    function bedrockPlayer(el, pos) {
        const head = el.type === 'player_head';
        if (M().showsViewer(el)) {
            if (!head) {
                const useLive = el.bedrockRenderer === 'live'
                    || (el.bedrockRenderer !== 'doll' && el.outfit !== 'none' && !['drag', 'mouse'].includes(el.turn));
                if (useLive) {
                    const k = Math.min(el.w / 52, el.h / 70);
                    const r1 = (v) => Math.round(v * 10) / 10;
                    const sz = el.dollSize || [r1(30 * k), r1(30 * k)];
                    const off = el.dollOffset || [0, r1(-14 * k)];
                    return {
                        type: 'panel', ...pos, clips_children: false,
                        controls: [{
                            live_player: {
                                type: 'custom',
                                renderer: 'live_player_renderer',
                                size: sz,
                                offset: off,
                                anchor_from: 'center',
                                anchor_to: 'center',
                                layer: 2,
                                property_bag: { '#look_at_cursor': el.turn !== 'spin' }
                            }
                        }]
                    };
                }
            }
            const box = M().dollBox(el);
            const doll = { type: 'custom', renderer: 'paper_doll_renderer', size: box.size, offset: box.offset, layer: 1 };
            if (!head) {
                // whole player like the pause screen: turned by Angle, and with Turn set the player
                // can hold and drag it round (input_panel gesture → rotation "gesture_x", as in pause_screen.json)
                doll.starting_rotation = Math.round(Number(el.angle) || 0);
                doll.camera_tilt_degrees = -10;
                if (['drag', 'mouse', 'cursor'].includes(el.turn)) {
                    const nm = 'kz_doll_' + String(el.id || 'model').replace(/[^A-Za-z0-9_]/g, '_');
                    doll.rotation = 'gesture_x';
                    doll.bindings = ['#gesture_delta_source', '#gesture_mouse_delta_x'].map(b => ({
                        binding_type: 'view', source_control_name: nm, source_property_name: b, target_property_name: b
                    }));
                    return {
                        type: 'panel', ...pos,
                        controls: [{
                            [nm]: {
                                type: 'input_panel', size: ['100%', '100%'], layer: 1,
                                gesture_tracking_button: 'button.turn_doll',
                                button_mappings: [{ from_button_id: 'button.menu_select', to_button_id: 'button.turn_doll', mapping_type: 'pressed', button_up_right_of_first_refusal: true }],
                                controls: [{ doll }]
                            }
                        }]
                    };
                }
            }
            return { type: 'panel', ...pos, clips_children: head, controls: [{ doll }] };
        }
        // Steve: [x, y, w, h] on a 16 × 32 grid (front view) ← [u, v] on the 64 × 64 skin
        const parts = head
            ? [['face', 0, 0, 8, 8, 8, 8], ['hat', 0, 0, 8, 8, 40, 8]]
            : [['face', 4, 0, 8, 8, 8, 8], ['hat', 4, 0, 8, 8, 40, 8], ['body', 4, 8, 8, 12, 20, 20],
               ['arm_r', 0, 8, 4, 12, 44, 20], ['arm_l', 12, 8, 4, 12, 36, 52], ['leg_r', 4, 20, 4, 12, 4, 20], ['leg_l', 8, 20, 4, 12, 20, 52]];
        const gw = head ? 8 : 16, gh = head ? 8 : 32;
        const k = Math.min(el.w / gw, el.h / gh);
        const ox = (el.w - gw * k) / 2, oy = (el.h - gh * k) / 2;
        const r2 = (v) => Math.round(v * 100) / 100;
        return {
            type: 'panel', ...pos,
            controls: parts.map(([n, x, y, w, h, u, v], i) => ({
                [n]: {
                    type: 'image', texture: STEVE_TEX, uv: [u, v], uv_size: [w, h],
                    anchor_from: 'top_left', anchor_to: 'top_left',
                    offset: [r2(ox + x * k), r2(oy + y * k)], size: [r2(w * k), r2(h * k)], layer: 1 + (n === 'hat' ? 1 : 0)
                }
            }))
        };
    }

    function isToggleBtn(e) {
        return !!e && e.type === 'button' && !!(String(e.toggleVar || '').trim() || String(e.togglePapi || '').trim());
    }

    function hasVisibility(e) {
        return !!e && Array.isArray(e.visibility) && e.visibility.some(c => c && String(c.papi || '').trim() && c.op !== 'always');
    }

    function showIfToggleSlot(slot) {
        const sp = 'kzs' + String(slot).padStart(2, '0') + ':';
        return { binding_type: 'view', source_property_name: `(not ((#form_button_text - '${sp}') = #form_button_text))`, target_property_name: '#visible', binding_condition: 'once' };
    }

    function isDynamicBedrockItem(e) {
        return !!e && e.type === 'item' && !String(e.bedrockTexture || '').trim() && GS.Items && GS.Items.isDynamic(e.item);
    }

    function isDynamicBedrockText(e) {
        return !!e && e.type === 'text' && /%|{[^}]+}/.test(String(e.text || ''));
    }

    function toBedrockStaticText(s, hexColor) {
        const out = String(s == null ? '' : s).replace(/&([0-9a-fk-orA-FK-OR])/g, '§$1');
        if (!out || out[0] === '§') return out;
        const first = out.trimStart()[0];
        if (first === '#' || first === '$') return '§' + nearestBedrockColor(hexColor) + out;
        return out;
    }

    /** Which elements become form buttons (slots) on Bedrock: buttons, dynamic texts, inputs, dynamic items, visibility-gated */
    function bedrockSlots(menu) {
        const els = menu.elements.filter(e => !e.hidden);
        const slots = new Map();
        let n = 0;
        els.filter(e => e.type === 'button').forEach(e => slots.set(e.id, n++));
        els.filter(e => isDynamicBedrockText(e)).forEach(e => slots.set(e.id, n++));
        els.filter(e => e.type === 'input').forEach(e => slots.set(e.id, n++));
        els.filter(e => isDynamicBedrockItem(e)).forEach(e => slots.set(e.id, n++));
        els.filter(e => e.type === 'map').forEach(e => slots.set(e.id, n++));
        els.filter(e => !slots.has(e.id) && hasVisibility(e)).forEach(e => slots.set(e.id, n++));
        return slots;
    }

    /* ───────────── Bedrock: motion (JSON UI anims) ─────────────
       Bedrock UI can animate offset, size and alpha (no rotation). A clip becomes one chain of
       anims per property; a loop's last anim points back at its first. Turning-only effects are
       left out. Everything is in the server_form namespace, so names are global: prefix them. */

    const BEDROCK_EASE = { linear: 'linear', in: 'in_quad', out: 'out_quad', inout: 'in_out_quad', back: 'out_back', bounce: 'out_bounce', elastic: 'out_elastic', steps: 'linear', hold: 'linear' };
    const r3 = (v) => Math.round(v * 1000) / 1000;

    /** Key times of the given tracks of a clip (sorted, unique) */
    function keyTimes(c, names) {
        const ts = new Set([0, c.length]);
        names.forEach(n => (c.tracks[n] || []).forEach(k => ts.add(r3(k[0]))));
        return [...ts].filter(t => t >= 0 && t <= c.length + 1e-9).sort((a, b) => a - b);
    }
    function easeAt(c, names, t) {
        for (const n of names) {
            const k = (c.tracks[n] || []).find(k => Math.abs(k[0] - t) < 1e-6);
            if (k) return k[2] || 'linear';
        }
        return 'linear';
    }
    const touches = (c, names) => !!c && names.some(n => c.tracks[n] && c.tracks[n].length);

    /**
     * Anims for one control: { props: { offset, size, alpha }, defs: { name: anim } }.
     * box = {x, y, w, h} — the control's own offset / size at rest.
     * steps = [{ clip, start }] played one after another (intro, then loop).
     */
    function bedrockMotion(prefix, box, steps, targetNs) {
        const Mo = GS.Motion;
        const tNs = targetNs || 'server_form';
        const defs = {}, props = {};
        const POS = ['x', 'y', 'scale', 'sx', 'sy'];
        const geo = (st) => {
            const kx = st.scale * st.sx / 10000, ky = st.scale * st.sy / 10000;
            const w = box.w * kx, h = box.h * ky;
            return { offset: [r3(box.x + st.x - (w - box.w) / 2), r3(box.y + st.y - (h - box.h) / 2)], size: [r3(w), r3(h)] };
        };
        const chains = {
            offset: { names: POS, value: (st) => geo(st).offset, scaled: false },
            size: { names: ['scale', 'sx', 'sy'], value: (st) => geo(st).size, scaled: true },
            alpha: { names: ['alpha'], value: (st) => r3(Math.max(0, Math.min(1, st.alpha / 100))) }
        };
        for (const [prop, ch] of Object.entries(chains)) {
            const used = steps.filter(s => touches(s.clip, ch.names));
            if (!used.length) continue;
            const segs = [];
            let now = 0, loopStart = -1;
            for (const s of steps) {
                if (!touches(s.clip, ch.names)) continue;
                const c = s.clip;
                const start = s.start + (c.loop ? 0 : (c.delay || 0));
                if (start - now > 0.01) {
                    // hold the value this clip starts with until it begins
                    const v = ch.value(Mo.sample(Object.assign({}, c, { delay: 0 }), 0));
                    segs.push({ from: v, to: v, duration: r3(start - now), easing: 'linear' });
                }
                if (c.loop) loopStart = segs.length;
                const times = keyTimes(c, ch.names);
                for (let i = 0; i < times.length - 1; i++) {
                    const a = times[i], b = times[i + 1];
                    if (b - a < 0.005) continue;
                    const cc = Object.assign({}, c, { delay: 0, loop: false });
                    const e = easeAt(c, ch.names, a);
                    const va = ch.value(Mo.sample(cc, a));
                    const vb = e === 'hold' ? va : ch.value(Mo.sample(cc, b));
                    segs.push({ from: va, to: vb, duration: r3(b - a), easing: BEDROCK_EASE[e] || 'linear' });
                }
                now = start + c.length;
                if (c.loop) break;          // nothing comes after a loop
            }
            if (!segs.length) continue;
            const name = (i) => `${prefix}_${prop}_${i}`;
            segs.forEach((g, i) => {
                const a = { anim_type: prop, easing: g.easing, from: g.from, to: g.to, duration: Math.max(0.01, g.duration) };
                if (i < segs.length - 1) a.next = `@${tNs}.${name(i + 1)}`;
                else if (loopStart >= 0) a.next = `@${tNs}.${name(loopStart)}`;
                defs[name(i)] = a;
            });
            props[prop] = `@${tNs}.${name(0)}`;
        }
        return { props, defs };
    }

    /* Bedrock gets its own size: a page bigger than this is shrunk for the form (Java is not
       touched). 480 × 270 UI units fit phones and PCs alike. */
    const BEDROCK_MAX_W = 480, BEDROCK_MAX_H = 270;
    function bedrockScale(menu) { return Math.min(1, BEDROCK_MAX_W / menu.width, BEDROCK_MAX_H / menu.height); }

    /** A copy of the page with every position, size and text size × k (for the Bedrock form) */
    function scaledMenu(menu, k) {
        const m = JSON.parse(JSON.stringify(menu));
        const r = (v) => Math.round(v * k);
        m.width = Math.max(16, r(menu.width)); m.height = Math.max(16, r(menu.height));
        m.elements.forEach(e => {
            const x2 = r(e.x + e.w), y2 = r(e.y + e.h);
            e.x = r(e.x); e.y = r(e.y);
            e.w = Math.max(1, x2 - e.x); e.h = Math.max(1, y2 - e.y);
            if (e.labelScale != null) e.labelScale = M().num(e.labelScale, 1) * k;
            if (e.scale != null) e.scale = M().num(e.scale, 1) * k;
            if (e.slotSize != null) e.slotSize = Math.max(12, r(e.slotSize));
            if (e.slotGap != null) e.slotGap = r(e.slotGap);
            if (e.contentW != null) e.contentW = Math.max(e.w, r(e.contentW));
            if (e.contentH != null) e.contentH = Math.max(e.h, r(e.contentH));
            if (e.stepPx != null) e.stepPx = Math.max(4, r(e.stepPx));
            ['dollSize', 'dollOffset'].forEach(f => { if (Array.isArray(e[f])) e[f] = e[f].map(v => Math.round(v * k * 10) / 10); });
        });
        return m;
    }
    /** Motion clips with their moves (px) × k */
    function scaledClips(clips, k) {
        if (k === 1) return clips;
        const sc = (c) => {
            if (!c || !c.tracks) return c;
            const t = Object.assign({}, c.tracks);
            ['x', 'y'].forEach(n => { if (t[n]) t[n] = t[n].map(([a, v, e]) => [a, Math.round(v * k * 100) / 100, e]); });
            return Object.assign({}, c, { tracks: t });
        };
        const out = { open: sc(clips.open), elements: {} };
        Object.entries(clips.elements).forEach(([id, r]) => { out.elements[id] = { intro: sc(r.intro), loop: sc(r.loop), hover: r.hover, press: sc(r.press) }; });
        return out;
    }

    function buildCommonDoc(commonNs, flipBooks) {
        const gCol = [1.0, 0.82, 0.29];
        const doc = {
            namespace: commonNs,
            solid: { type: 'image', texture: 'textures/ui/white_background', size: ['100%', '100%'], keep_ratio: false },
            form_btn_base: {
                type: 'button',
                default_control: 'default', hover_control: 'hover', pressed_control: 'pressed',
                sound_name: 'random.click', sound_volume: 1.0,
                button_mappings: [
                    { from_button_id: 'button.menu_select', to_button_id: 'button.form_button_click', mapping_type: 'pressed' },
                    { from_button_id: 'button.menu_ok', to_button_id: 'button.form_button_click', mapping_type: 'focused' }
                ]
            },
            // a big map cell (Map element, world mode): every one of its thousands of cells uses this
            map_cell: { type: 'image', texture: 'textures/kaizercore_map/caa', keep_ratio: false, anchor_from: 'top_left', anchor_to: 'top_left' },
            pan_tab_base: {
                type: 'toggle',
                radio_toggle_group: true,
                checked_control: 'checked', unchecked_control: 'unchecked',
                checked_hover_control: 'checked_hover', unchecked_hover_control: 'unchecked_hover',
                checked_locked_control: 'checked', checked_locked_hover_control: 'checked',
                unchecked_locked_control: 'unchecked', unchecked_locked_hover_control: 'unchecked',
                sound_name: 'random.click', sound_volume: 1.0,
                button_mappings: [
                    { from_button_id: 'button.menu_select', to_button_id: 'button.menu_select', mapping_type: 'pressed' },
                    { from_button_id: 'button.menu_ok', to_button_id: 'button.menu_select', mapping_type: 'focused' }
                ]
            },
            card_glow: {
                type: 'panel', size: ['100%', '100%'], propagate_alpha: true,
                controls: [
                    { [`gt@${commonNs}.solid`]: { anchor_from: 'top_left', anchor_to: 'top_left', size: ['100%', 2], color: gCol } },
                    { [`gb@${commonNs}.solid`]: { anchor_from: 'bottom_left', anchor_to: 'bottom_left', size: ['100%', 2], color: gCol } },
                    { [`gl@${commonNs}.solid`]: { anchor_from: 'top_left', anchor_to: 'top_left', size: [2, '100%'], color: gCol } },
                    { [`gr@${commonNs}.solid`]: { anchor_from: 'top_right', anchor_to: 'top_right', size: [2, '100%'], color: gCol } }
                ]
            },
            box_border: {
                type: 'panel', size: ['100%', '100%'], '$b_col|default': [0.9, 0.64, 0.23],
                controls: [
                    { [`b_t@${commonNs}.solid`]: { anchor_from: 'top_left', anchor_to: 'top_left', size: ['100%', 1], color: '$b_col', alpha: 0.85 } },
                    { [`b_b@${commonNs}.solid`]: { anchor_from: 'bottom_left', anchor_to: 'bottom_left', size: ['100%', 1], color: '$b_col', alpha: 0.85 } },
                    { [`b_l@${commonNs}.solid`]: { anchor_from: 'top_left', anchor_to: 'top_left', size: [1, '100%'], color: '$b_col', alpha: 0.85 } },
                    { [`b_r@${commonNs}.solid`]: { anchor_from: 'top_right', anchor_to: 'top_right', size: [1, '100%'], color: '$b_col', alpha: 0.85 } }
                ]
            }
        };
        if (flipBooks && Object.keys(flipBooks).length) Object.assign(doc, flipBooks);
        return doc;
    }

    /** JSON without indentation, a line break between the items of every list (outside strings only) */
    function compactLines(doc) {
        const flat = JSON.stringify(doc);
        let out = '', inStr = false, esc = false;
        for (let i = 0; i < flat.length; i++) {
            const ch = flat[i];
            out += ch;
            if (inStr) {
                if (esc) esc = false;
                else if (ch === '\\') esc = true;
                else if (ch === '"') inStr = false;
            } else if (ch === '"') inStr = true;
            else if (ch === ',' && (flat[i - 1] === '}' || flat[i - 1] === ']') && (flat[i + 1] === '{' || flat[i + 1] === '[')) out += '\n';
        }
        return out;
    }

    /* ───────────── shared Bedrock form router (GUI Studio + Dialogue Studio) ─────────────
       Every KaizerHUD Studio pack that changes ui/server_form.json writes these SAME elements, value for
       value (Rust twin: shared_form_router() in src-tauri/src/dialogue.rs). Bedrock layers packs element by
       element, so whichever pack is on top the router is the same and sends each form to its own branch:
         kz_gui_forms, kz_gui_forms_1 … kz_gui_forms_15 — 16 GUI slots. Every GUI set (namespace) uses its own
                      slot (title "kz:<ns>:<menu>|"): real in that set's pack, a stub everywhere else, so several
                      GUI packs installed side by side all keep their look.
         kz_dlg_forms — Dialogue Studio choice forms (title "kzdlg|"): real in the DLG pack, a stub in the others
       A stub sets only type + size (the same values as the real branch), so a stub on top never hides the
       real branch's controls. Forms with neither marker keep the game's own long_form.
       Before this router, GUI and DLG each replaced main_screen_content, so only the top pack's forms worked. */
    const KZ_FORM_BRANCH_STUB = Object.freeze({ type: 'panel', size: ['100%', '100%'] });
    const GUI_FORM_SLOTS = 16;
    /** The router branch of a GUI slot (slot 0 keeps the name packs had before slots) */
    function guiFormBranch(slot) { return slot ? `kz_gui_forms_${slot}` : 'kz_gui_forms'; }
    function guiFormBranches() { return Array.from({ length: GUI_FORM_SLOTS }, (_, i) => guiFormBranch(i)); }
    /** The GUI slot of a project: its saved choice, else one picked from the namespace */
    function formSlotOf(p) {
        const s = p && p.settings ? p.settings.bedrockFormSlot : null;
        if (Number.isInteger(s) && s >= 0 && s < GUI_FORM_SLOTS) return s;
        const ns = String((p && p.namespace) || 'kaizerui');
        let h = 0;
        for (let i = 0; i < ns.length; i++) h = (h * 31 + ns.charCodeAt(i)) >>> 0;
        return h % GUI_FORM_SLOTS;
    }
    function sharedFormRouter() {
        return {
            main_screen_content: {
                type: 'panel', size: ['100%', '100%'],
                controls: [{
                    server_form_factory: {
                        type: 'factory',
                        control_ids: { long_form: '@server_form.kz_form_router', custom_form: '@server_form.custom_form' }
                    }
                }]
            },
            kz_form_router: {
                type: 'panel', size: ['100%', '100%'],
                controls: [
                    {
                        kz_form_vanilla: {
                            type: 'panel', size: ['100%', '100%'], visible: false,
                            bindings: [
                                { binding_name: '#title_text', binding_condition: 'once' },
                                {
                                    binding_type: 'view',
                                    source_property_name: "(((#title_text - 'kz:') = #title_text) and ((#title_text - 'kzdlg|') = #title_text))",
                                    target_property_name: '#visible', binding_condition: 'once'
                                }
                            ],
                            controls: [{ 'long_form@server_form.long_form': {} }]
                        }
                    },
                    ...guiFormBranches().map(b => ({ [`${b}@server_form.${b}`]: {} })),
                    { 'kz_dlg_forms@server_form.kz_dlg_forms': {} }
                ]
            }
        };
    }

    function bedrockUiFiles(p, texOf, stripOf, flipBooks) {
        const ns = p.namespace;
        const commonNs = `kz_${ns}_common`;
        const root = { namespace: 'server_form' };
        const uiDefs = [`ui/${ns}/common.json`];
        const files = [];
        // the GUI branch of the shared router: one panel per menu, each shown only for its own title marker
        // (forms that are not ours are handled by the router's kz_form_vanilla)
        const wrapperControls = [];

        p.menus.forEach(menu0 => {
            // pages bigger than the Bedrock size are drawn smaller on Bedrock only
            const kB = bedrockScale(menu0);
            const menu = kB < 1 ? scaledMenu(menu0, kB) : menu0;
            const slots = bedrockSlots(menu);
            const marker = bedrockMarker(ns, menu.id);
            const mNs = `kz_${ns}_m_${menu.id}`;
            const mDoc = { namespace: mNs };
            const shown = menu.elements.filter(e => !e.hidden && !(e.type === 'image' && !p.images[e.image]) && !(e.type === 'item' && !String(e.item || '').trim()) && !(e.type === 'custom_model' && !String(e.modelId || '').trim()));
            // pictures: placed straight in the menu panel
            const controls = [];
            const slotControls = [];
            const rouletteControlMap = new Map();
            const scrollAreas = new Map();
            shown.filter(e => e.type === 'scroll_area').forEach(a => scrollAreas.set(a.id, { area: a, controls: [], slotControls: [] }));
            const clips = scaledClips(GS.Motion.resolve(menu0), kB);
            shown.forEach((e, i) => {
                if (e.type === 'scroll_area') return; // emitted below with its children inside
                const scEntry = e.scrollGroup ? scrollAreas.get(e.scrollGroup) : null;
                const relEl = scEntry ? Object.assign({}, e, { x: e.x - scEntry.area.x, y: e.y - scEntry.area.y }) : e;
                const key = `${e.type}_${M().slug(e.id, 'el')}`;
                bedrockElement.ns = ns; bedrockElement.menuId = menu.id;   // for the big map's toggle group names
                let def = bedrockElement(relEl, slots.get(e.id), i + 1, texOf, stripOf, commonNs);
                const needsVisBind = slots.has(e.id) && e.type !== 'button' && e.type !== 'input' && !(e.type === 'text' && isDynamicBedrockText(e)) && !(e.type === 'item' && isDynamicBedrockItem(e));
                const visBind = isToggleBtn(e) ? showIfToggleSlot(slots.get(e.id)) : showIfSlot(slots.get(e.id));
                const cl = clips.elements[e.id] || {};
                const steps = [];
                if (cl.intro) steps.push({ clip: cl.intro, start: 0 });
                if (cl.loop) steps.push({ clip: cl.loop, start: cl.loop.delay || 0 });
                const mo = steps.length ? bedrockMotion(`mo_${M().slug(e.id, 'el')}`, { x: relEl.x, y: relEl.y, w: relEl.w, h: relEl.h }, steps, mNs) : null;
                let c;
                if (mo && Object.keys(mo.props).length) {
                    Object.assign(mDoc, mo.defs);
                    // the anims move / fade a panel around the element; the element fills it
                    const inner = Object.assign({}, def, { offset: [0, 0], size: ['100%', '100%'], layer: 1 });
                    const wrap = {
                        type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                        offset: mo.props.offset || [relEl.x, relEl.y], size: mo.props.size || [relEl.w, relEl.h], layer: i + 1,
                        controls: [ctrlEntry(key, inner)]
                    };
                    if (mo.props.alpha) { wrap.propagate_alpha = true; wrap.alpha = mo.props.alpha; }
                    if (slots.has(e.id)) wrap.bindings = [COLLECTION_TEXT, visBind];
                    c = { [`mo_${key}`]: wrap };
                } else {
                    if (needsVisBind) {
                        if (!def.bindings) def = Object.assign({}, def, { bindings: [COLLECTION_TEXT, visBind] });
                        else {
                            def = {
                                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: def.offset || [relEl.x, relEl.y], size: def.size || [relEl.w, relEl.h], layer: def.layer || (i + 1),
                                bindings: [COLLECTION_TEXT, visBind],
                                controls: [ctrlEntry('inner', Object.assign({}, def, { offset: [0, 0], size: ['100%', '100%'], layer: 1 }))]
                            };
                        }
                    }
                    c = ctrlEntry(key, def);
                }
                if (e.type === 'roulette') rouletteControlMap.set(e.id, { c, layer: i + 1, scEntry, relEl });
                if (scEntry) {
                    const meta = { c, relX: relEl.x, w: relEl.w };
                    (slots.has(e.id) ? scEntry.slotControls : scEntry.controls).push(meta);
                } else {
                    (slots.has(e.id) ? slotControls : controls).push(c);
                }
            });
            const shiftScrollCtrl = (entryObj, dx) => {
                const clone = JSON.parse(JSON.stringify(entryObj));
                if (!dx) return clone;
                const k = Object.keys(clone)[0];
                const node = clone[k];
                if (node && Array.isArray(node.offset)) {
                    node.offset = [Math.round(node.offset[0] - dx), node.offset[1]];
                    return clone;
                }
                const cleanK = k.split('@')[0];
                return {
                    [`sh_${cleanK}`]: {
                        type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                        offset: [-dx, 0], size: ['100%', '100%'], controls: [clone]
                    }
                };
            };
            // Emit scrollable / 2D map viewports; when contentW > w, add 0ms client-side horizontal sector toggles
            for (const [aid, entry] of scrollAreas.entries()) {
                const a = entry.area;
                const aslug = M().slug(aid, 's');
                const contentW = Math.max(a.w, M().int(a.contentW, a.w));
                const contentH = Math.max(a.h, M().int(a.contentH, a.h));
                const aLayer = shown.indexOf(a) + 1;
                const isWide = contentW > a.w + 4 && (a.scrollMode === 'pan2d' || a.scrollMode === 'horizontal' || a.scrollMode === 'both');

                if (!isWide) {
                    const slotDefName = `scslot_${aslug}`;
                    const contentDefName = `sc_${aslug}`;
                    mDoc[slotDefName] = {
                        type: 'panel', size: [0, 0], anchor_from: 'top_left', anchor_to: 'top_left',
                        controls: entry.slotControls.map(it => it.c)
                    };
                    const scKids = entry.controls.map(it => it.c);
                    scKids.push({
                        slots: {
                            type: 'stack_panel', orientation: 'vertical',
                            size: ['100%', '100%'], anchor_from: 'top_left', anchor_to: 'top_left',
                            factory: { name: 'buttons', control_name: `${mNs}.${slotDefName}` },
                            collection_name: 'form_buttons',
                            bindings: [COLLECTION_LEN_VIS]
                        }
                    });
                    mDoc[contentDefName] = {
                        type: 'panel',
                        size: [contentW, contentH],
                        anchor_from: 'top_left', anchor_to: 'top_left',
                        controls: scKids
                    };
                    controls.push({
                        [`scroll_${aslug}`]: {
                            type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [a.x, a.y], size: [a.w, a.h], layer: aLayer, clips_children: true,
                            controls: [
                                { [`bg@${commonNs}.solid`]: { color: hexToRgb(a.bgColor || '#0e131f'), alpha: 0.85, layer: 0 } },
                                {
                                    [`sv@common.scrolling_panel`]: {
                                        size: ['100%', '100%'], layer: 1,
                                        '$scrolling_pane_size': ['100%', '100%'],
                                        '$scroll_size': a.showScrollbar !== false ? [4, '100%'] : [0, 0],
                                        '$show_background': false,
                                        '$scrolling_content': `${mNs}.${contentDefName}`
                                    }
                                }
                            ]
                        }
                    });
                } else {
                    const sectorCount = Math.min(4, Math.max(2, Math.ceil(contentW / Math.max(1, a.w))));
                    const maxShiftX = Math.max(0, contentW - a.w);
                    const barH = 16;
                    const viewH = Math.max(20, a.h - barH);
                    const scrollControls = [
                        { [`bg@${commonNs}.solid`]: { color: hexToRgb(a.bgColor || '#0e131f'), alpha: 0.85, layer: 0 } }
                    ];
                    const tabGap = 2;
                    const totalTabsW = Math.max(20, a.w - 4);
                    const tabW = Math.max(16, Math.floor((totalTabsW - (sectorCount - 1) * tabGap) / sectorCount));
                    const tabFace = (bgCol, alpha, txtCol, txt) => ({
                        type: 'panel', size: ['100%', '100%'],
                        controls: [
                            { [`tbg@${commonNs}.solid`]: { color: bgCol, alpha, layer: 0 } },
                            { tlbl: { type: 'label', text: txt, localize: false, color: txtCol, shadow: true, font_scale_factor: 0.85, text_alignment: 'center', layer: 1 } }
                        ]
                    });

                    for (let k = 0; k < sectorCount; k++) {
                        const dx = Math.round(maxShiftX * k / (sectorCount - 1));
                        const minX = dx - 8, maxX = dx + a.w + 8;
                        const sSlotDef = `scslot_${aslug}_s${k}`;
                        const sContentDef = `sc_${aslug}_s${k}`;
                        const visSlots = entry.slotControls.filter(it => (it.relX + it.w) >= minX && it.relX <= maxX).map(it => shiftScrollCtrl(it.c, dx));
                        const visCtrls = entry.controls.filter(it => (it.relX + it.w) >= minX && it.relX <= maxX).map(it => shiftScrollCtrl(it.c, dx));

                        mDoc[sSlotDef] = {
                            type: 'panel', size: [0, 0], anchor_from: 'top_left', anchor_to: 'top_left',
                            controls: visSlots
                        };
                        visCtrls.push({
                            slots: {
                                type: 'stack_panel', orientation: 'vertical',
                                size: ['100%', '100%'], anchor_from: 'top_left', anchor_to: 'top_left',
                                factory: { name: 'buttons', control_name: `${mNs}.${sSlotDef}` },
                                collection_name: 'form_buttons',
                                bindings: [COLLECTION_LEN_VIS]
                            }
                        });
                        mDoc[sContentDef] = {
                            type: 'panel',
                            size: [a.w, Math.max(viewH, contentH)],
                            anchor_from: 'top_left', anchor_to: 'top_left',
                            controls: visCtrls
                        };

                        const tabName = `pan_tab_${k}`;
                        const tabText = k === 0 ? `< 1/${sectorCount}` : (k === sectorCount - 1 ? `${k + 1}/${sectorCount} >` : `${k + 1}/${sectorCount}`);
                        const tabX = Math.round(2 + k * (tabW + tabGap));
                        const viewCtrl = {
                            type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [0, 0], size: ['100%', viewH], layer: 1, clips_children: true,
                            bindings: [{ binding_type: 'view', source_control_name: tabName, source_property_name: '#toggle_state', target_property_name: '#visible' }],
                            controls: [{
                                [`sv_${k}@common.scrolling_panel`]: {
                                    size: ['100%', '100%'], layer: 1,
                                    '$scrolling_pane_size': ['100%', '100%'],
                                    '$scroll_size': a.showScrollbar !== false ? [4, '100%'] : [0, 0],
                                    '$show_background': false,
                                    '$scrolling_content': `${mNs}.${sContentDef}`
                                }
                            }]
                        };
                        if (k > 0) viewCtrl.visible = false;
                        scrollControls.push({ [`pan_view_${k}`]: viewCtrl });
                        scrollControls.push({
                            [`${tabName}@${commonNs}.pan_tab_base`]: {
                                anchor_from: 'bottom_left', anchor_to: 'bottom_left',
                                offset: [tabX, -1], size: [tabW, barH - 2], layer: 6,
                                toggle_name: `${ns}_pt_${menu.id}_${aslug}`,
                                toggle_group_forced_index: k,
                                toggle_group_default_selected: 0,
                                toggle_default_state: k === 0,
                                controls: [
                                    { checked: tabFace([0.22, 0.48, 0.78], 0.96, [1, 1, 1], tabText) },
                                    { unchecked: tabFace([0.12, 0.16, 0.24], 0.90, [0.72, 0.80, 0.90], tabText) },
                                    { checked_hover: tabFace([0.28, 0.56, 0.88], 1.0, [1, 1, 1], tabText) },
                                    { unchecked_hover: tabFace([0.18, 0.25, 0.36], 0.95, [0.95, 0.98, 1], tabText) }
                                ]
                            }
                        });
                    }

                    controls.push({
                        [`scroll_${aslug}`]: {
                            type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [a.x, a.y], size: [a.w, a.h], layer: aLayer, clips_children: true,
                            controls: scrollControls
                        }
                    });
                }
            }
            mDoc.slot = {
                type: 'panel', size: [0, 0], anchor_from: 'top_left', anchor_to: 'top_left',
                controls: slotControls
            };
            controls.push({
                slots: {
                    type: 'stack_panel', orientation: 'vertical',
                    size: ['100%', '100%'], anchor_from: 'top_left', anchor_to: 'top_left',
                    factory: { name: 'buttons', control_name: `${mNs}.slot` },
                    collection_name: 'form_buttons',
                    bindings: [COLLECTION_LEN_VIS]
                }
            });

            // In-place Bedrock Animated Spin overlays on the same menu page (supports csgo, tease, slot_v, flash, flip)
            const winSlotIdx = slots.size;
            for (const el of shown.filter(x => x.type === 'roulette')) {
                const rslug = M().slug(el.id, 'r');
                const rewards = Array.isArray(el.rewards) && el.rewards.length ? el.rewards : [{ name: 'Prize', item: 'minecraft:diamond', color: '#3b82f6' }];
                const style = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(el.spinStyle) ? el.spinStyle : 'csgo';
                const slotW = Math.max(12, M().int(el.slotSize, 44));
                const gap = Math.max(0, M().int(el.slotGap, 6));
                const step = slotW + gap;
                const reels = M().clamp(M().int(el.reels, 3), 1, 5);
                const cardCount = M().clamp(M().int(el.cardCount, 5), 3, 9);
                const dur = M().clamp(M().num(el.durationSec, 4.2), 1, 60);
                const animPrefix = `sp_${rslug}`;

                const makeWinSlotFactory = (iconW, iconH) => {
                    const winSlotDef = `winicon_${rslug}`;
                    mDoc[winSlotDef] = {
                        type: 'panel', size: [0, 0], anchor_from: 'top_left', anchor_to: 'top_left',
                        controls: [{
                            icon: {
                                type: 'image', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [-Math.round(iconW * 0.5), -Math.round(iconH * 0.5)],
                                size: [iconW, iconH], layer: 1, bilinear: false,
                                bindings: [
                                    COLLECTION_TEXT,
                                    showIfSlot(winSlotIdx),
                                    { binding_type: 'collection', binding_collection_name: 'form_buttons', binding_name: '#form_button_texture', binding_name_override: '#texture', binding_condition: 'once' },
                                    { binding_type: 'collection', binding_collection_name: 'form_buttons', binding_name: '#form_button_texture_file_system', binding_name_override: '#texture_file_system', binding_condition: 'once' }
                                ]
                            }
                        }]
                    };
                    return {
                        type: 'stack_panel', orientation: 'vertical', size: [0, 0],
                        anchor_from: 'center', anchor_to: 'center', layer: 4,
                        factory: { name: 'buttons', control_name: `${mNs}.${winSlotDef}` },
                        collection_name: 'form_buttons',
                        bindings: [COLLECTION_LEN_VIS]
                    };
                };

                const brCol = hexToRgb(el.borderColor || '#e5a43a');
                const spinMarker = `kz:${ns}:spin:${menu.id}:${el.id}|`;
                const spinMissMarker = `kz:${ns}:spin:${menu.id}:${el.id}|MISS`;
                const showIfWinSpin = [
                    { binding_name: '#title_text', binding_condition: 'once' },
                    { binding_type: 'view', source_property_name: `((#title_text - '${spinMissMarker}') = #title_text)`, target_property_name: '#visible', binding_condition: 'once' }
                ];
                const showIfMissSpin = [
                    { binding_name: '#title_text', binding_condition: 'once' },
                    { binding_type: 'view', source_property_name: `(not ((#title_text - '${spinMissMarker}') = #title_text))`, target_property_name: '#visible', binding_condition: 'once' }
                ];
                const rareBait = rewards.reduce((a, b) => ((Number(b.weight) || 10) < (Number(a.weight) || 10) ? b : a), rewards[0]);
                const mismatchRw = rewards.find(x => String(x.item || '') !== String(rareBait.item || '')) || { name: 'MISS', item: 'minecraft:barrier', color: '#ef4444' };
                const vpControls = [
                    { [`bg@${commonNs}.solid`]: { color: hexToRgb(el.bgColor || '#0d111a'), alpha: 0.96, layer: 0 } },
                    { [`border@${commonNs}.box_border`]: { layer: 8, '$b_col': brCol } }
                ];

                if (style === 'slot_v') {
                    const availW = Math.max(20, el.w - 12 - (reels - 1) * gap);
                    const cardW = Math.max(12, Math.min(slotW, Math.floor(availW / reels)));
                    const cardH = Math.max(12, Math.min(slotW, Math.floor((el.h - 8) * 0.52)));
                    const stepV = cardH + gap;
                    const totalW = reels * cardW + (reels - 1) * gap;
                    const startColX = Math.round((el.w - totalW) * 0.5);
                    const WIN_IDX = Math.max(12, Math.min(40, Math.round(dur * 2.86))), CARD_COUNT = WIN_IDX + 4;
                    const startY = Math.round((el.h - cardH) * 0.5 - 2 * stepV);
                    const endY = Math.round((el.h - cardH) * 0.5 - WIN_IDX * stepV);
                    const iconSz = Math.max(8, Math.round(Math.min(cardW, cardH) * 0.68));
                    const winnerSlotFactory = makeWinSlotFactory(iconSz, iconSz);

                    for (let r = 0; r < reels; r++) {
                        const lx = Math.round(startColX + r * (cardW + gap));
                        if (r > 0) {
                            vpControls.push({
                                [`sep_${r}@${commonNs}.solid`]: {
                                    anchor_from: 'top_left', anchor_to: 'top_left',
                                    offset: [Math.round(lx - gap * 0.5), 4], size: [1, Math.max(4, el.h - 8)],
                                    color: [1, 1, 1], alpha: 0.14, layer: 3
                                }
                            });
                        }
                        const reelDur = r3(dur * (reels === 1 ? 1 : (0.38 + 0.62 * Math.pow(r / (reels - 1), 1.35))));
                        const animName = `${animPrefix}_reel_${r}`;
                        mDoc[animName] = {
                            anim_type: 'offset',
                            easing: 'out_cubic',
                            from: [0, startY],
                            to: [0, endY],
                            duration: Math.max(0.2, reelDur)
                        };
                        const rCards = [];
                        for (let idx = 0; idx < CARD_COUNT; idx++) {
                            const rw = rewards[(idx + r * 2) % rewards.length];
                            const cy = idx * stepV;
                            if (idx === WIN_IDX) {
                                const missRw = (reels >= 2 && r < reels - 1) ? rareBait : mismatchRw;
                                const missAccent = (reels >= 2 && r < reels - 1) ? (rareBait.color || '#f59e0b') : '#ef4444';
                                rCards.push({
                                    ['sc_' + idx]: {
                                        type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                        offset: [0, cy], size: [cardW, cardH], layer: 2,
                                        controls: [
                                            {
                                                win_cell: {
                                                    type: 'panel', size: ['100%', '100%'], bindings: showIfWinSpin,
                                                    controls: rouletteStaticCard(rw, { accent: '#ffd24c', winnerSlotControl: winnerSlotFactory }, commonNs)
                                                }
                                            },
                                            {
                                                miss_cell: {
                                                    type: 'panel', size: ['100%', '100%'], visible: false, bindings: showIfMissSpin,
                                                    controls: rouletteStaticCard(missRw, { accent: missAccent }, commonNs)
                                                }
                                            }
                                        ]
                                    }
                                });
                            } else {
                                rCards.push({
                                    ['sc_' + idx]: {
                                        type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                        offset: [0, cy], size: [cardW, cardH], layer: 1,
                                        controls: rouletteStaticCard(idx === WIN_IDX - 1 ? rareBait : rw, null, commonNs)
                                    }
                                });
                            }
                        }
                        vpControls.push({
                            ['reel_col_' + r]: {
                                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [lx, 0], size: [cardW, el.h], clips_children: true, layer: 1,
                                controls: [{
                                    track: {
                                        type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                        offset: `@${mNs}.${animName}`, size: [cardW, CARD_COUNT * stepV], layer: 1,
                                        controls: rCards
                                    }
                                }]
                            }
                        });
                    }
                    vpControls.push({ [`needle@${commonNs}.solid`]: { anchor_from: 'left_middle', anchor_to: 'left_middle', size: ['100%', 2], color: hexToRgb(el.pointerColor || '#ff4d4f'), layer: 7 } });
                } else if (style === 'flash') {
                    const boxes = rouletteGridBoxes(el, cardCount, slotW, gap);
                    const winSlot = Math.floor(cardCount / 2);
                    const iconSz = Math.max(8, Math.round((boxes[0] ? boxes[0].size : slotW) * 0.68));
                    const winnerSlotFactory = makeWinSlotFactory(iconSz, iconSz);
                    const HOPS = 14;
                    const hopTimes = [];
                    for (let k = 0; k <= HOPS; k++) {
                        hopTimes.push(r3(dur * (1 - Math.pow(1 - k / HOPS, 1 / 2.2))));
                    }
                    const hopStart = ((winSlot - HOPS) % cardCount + cardCount) % cardCount;
                    const activeAt = hopTimes.map((_, k) => k === HOPS ? winSlot : (hopStart + k) % cardCount);

                    boxes.forEach((b, idx) => {
                        const stages = 4;
                        const iconControls = [];
                        for (let st = 0; st < stages; st++) {
                            const segT0 = r3(dur * st / stages);
                            const segT1 = r3(dur * (st + 1) / stages);
                            const activeLast = st === stages - 1;
                            const isWinnerFinal = idx === winSlot && activeLast;
                            const aSegs = [];
                            if (segT0 > 0.01) aSegs.push({ from: 0, to: 0, dur: segT0 });
                            aSegs.push({ from: 1, to: 1, dur: Math.max(0.05, (activeLast ? dur : segT1) - segT0) });
                            if (!activeLast) aSegs.push({ from: 1, to: 0, dur: 0.02 });
                            const iconAlpha = makeAnimChain(mDoc, mNs, `${animPrefix}_fi_${idx}_${st}`, 'alpha', aSegs);
                            const rw = rewards[(idx * 3 + st * 2) % rewards.length];
                            if (isWinnerFinal) {
                                iconControls.push({
                                    ['ic_' + st]: {
                                        type: 'panel', size: ['100%', '100%'], propagate_alpha: true,
                                        alpha: iconAlpha, layer: 3 + st,
                                        controls: [{ winner_icon: winnerSlotFactory }]
                                    }
                                });
                            } else {
                                const tex = GS.Items ? GS.Items.bedrockTexture({ item: rw.item }) : null;
                                if (tex) {
                                    iconControls.push({
                                        ['ic_' + st]: {
                                            type: 'image', texture: tex, size: ['68%', '68%'], bilinear: false,
                                            alpha: iconAlpha, layer: 3 + st
                                        }
                                    });
                                }
                            }
                        }

                        const glowSegs = [];
                        let curT = 0;
                        for (let k = 0; k < hopTimes.length; k++) {
                            const tNext = k + 1 < hopTimes.length ? hopTimes[k + 1] : dur + 0.05;
                            const stepDur = Math.max(0.02, r3(tNext - curT));
                            const on = activeAt[k] === idx ? 0.95 : 0.0;
                            glowSegs.push({ from: on, to: on, dur: stepDur });
                            curT = tNext;
                        }
                        const glowAlpha = makeAnimChain(mDoc, mNs, `${animPrefix}_fg_${idx}`, 'alpha', glowSegs);
                        const rwBase = rewards[idx % rewards.length];
                        vpControls.push({
                            ['fl_' + idx]: {
                                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [b.x, b.y], size: [b.size, b.size], layer: 2,
                                controls: [
                                    { [`bg@${commonNs}.solid`]: { color: [0.1, 0.12, 0.18], alpha: 0.9, layer: 1 } },
                                    { [`bar@${commonNs}.solid`]: { anchor_from: 'top_left', anchor_to: 'top_left', size: ['100%', 2], color: hexToRgb(idx === winSlot ? '#ffd24c' : (rwBase.color || '#3b82f6')), layer: 2 } },
                                    ...iconControls,
                                    { [`glow@${commonNs}.card_glow`]: { alpha: glowAlpha, layer: 6 } }
                                ]
                            }
                        });
                    });
                } else if (style === 'flip') {
                    const boxes = rouletteGridBoxes(el, cardCount, slotW, gap);
                    const winSlot = Math.floor(cardCount / 2);
                    const iconSz = Math.max(8, Math.round((boxes[winSlot] ? boxes[winSlot].size : slotW) * 0.72));
                    const winnerSlotFactory = makeWinSlotFactory(iconSz, iconSz);
                    // the reveal keeps a fixed length (2.5 s at most); a longer spin shuffles longer
                    const reveal = Math.min(dur * 0.5, 2.5);
                    const tPhase1 = r3(dur - reveal * 0.96);
                    const tPhase2 = r3(dur - reveal * 0.44);
                    const tOtherMid = r3((tPhase1 + tPhase2) * 0.5);
                    const tWinMid = r3((tPhase2 + dur) * 0.5);
                    const HOPS = 10;
                    const hopTimes = [];
                    for (let k = 0; k <= HOPS; k++) hopTimes.push(r3(tPhase1 * (1 - Math.pow(1 - k / HOPS, 1 / 2.2))));
                    const hopStart = ((winSlot - HOPS) % cardCount + cardCount) % cardCount;
                    const activeAt = hopTimes.map((_, k) => k === HOPS ? winSlot : (hopStart + k) % cardCount);

                    boxes.forEach((b, idx) => {
                        const isWin = idx === winSlot;
                        const rw = rewards[idx % rewards.length];
                        const sz = b.size;
                        const winSz = Math.round(sz * 1.12);
                        const flipStart = isWin ? tPhase2 : tPhase1;
                        const flipMid = isWin ? tWinMid : tOtherMid;
                        const flipEnd = isWin ? dur : tPhase2;
                        const halfFlip = Math.max(0.05, r3(flipMid - flipStart));

                        const backSize = makeAnimChain(mDoc, mNs, `${animPrefix}_fbs_${idx}`, 'size', [
                            { from: [sz, sz], to: [sz, sz], dur: flipStart },
                            { from: [sz, sz], to: [2, sz], dur: halfFlip, ease: 'in_quad' }
                        ]);
                        const backAlpha = makeAnimChain(mDoc, mNs, `${animPrefix}_fba_${idx}`, 'alpha', [
                            { from: 1, to: 1, dur: flipMid },
                            { from: 1, to: 0, dur: 0.02 }
                        ]);
                        const frontSize = makeAnimChain(mDoc, mNs, `${animPrefix}_ffs_${idx}`, 'size', [
                            { from: [2, sz], to: [2, sz], dur: flipMid },
                            { from: [2, sz], to: isWin ? [winSz, winSz] : [sz, sz], dur: Math.max(0.05, r3(flipEnd - flipMid)), ease: 'out_back' }
                        ]);
                        const targetAlpha = isWin ? 1.0 : 0.45;
                        const frontAlpha = makeAnimChain(mDoc, mNs, `${animPrefix}_ffa_${idx}`, 'alpha', [
                            { from: 0, to: 0, dur: flipMid },
                            { from: targetAlpha, to: targetAlpha, dur: 0.04 }
                        ]);

                        const glowSegs = [];
                        let curT = 0;
                        for (let k = 0; k < hopTimes.length; k++) {
                            const tNext = k + 1 < hopTimes.length ? hopTimes[k + 1] : tPhase1;
                            const stepDur = Math.max(0.02, r3(tNext - curT));
                            const on = activeAt[k] === idx ? 0.95 : 0.0;
                            glowSegs.push({ from: on, to: on, dur: stepDur });
                            curT = tNext;
                        }
                        glowSegs.push({ from: 0, to: 0, dur: Math.max(0.05, r3(dur - tPhase1)) });
                        const glowAlpha = makeAnimChain(mDoc, mNs, `${animPrefix}_fbg_${idx}`, 'alpha', glowSegs);

                        const cellControls = [
                            {
                                back: {
                                    type: 'panel', anchor_from: 'center', anchor_to: 'center',
                                    size: backSize, propagate_alpha: true, alpha: backAlpha, clips_children: true, layer: 2,
                                    controls: [
                                        ...rouletteStaticCard(rw, { mystery: true, accent: el.borderColor || '#e5a43a' }, commonNs),
                                        { [`glow@${commonNs}.card_glow`]: { alpha: glowAlpha, layer: 5 } }
                                    ]
                                }
                            },
                            {
                                front: {
                                    type: 'panel', anchor_from: 'center', anchor_to: 'center',
                                    size: frontSize, propagate_alpha: true, alpha: frontAlpha, clips_children: true, layer: isWin ? 4 : 3,
                                    controls: rouletteStaticCard(rw, {
                                        accent: isWin ? '#ffd24c' : (rw.color || '#3b82f6'),
                                        winnerSlotControl: isWin ? winnerSlotFactory : null
                                    }, commonNs)
                                }
                            }
                        ];

                        vpControls.push({
                            ['fp_' + idx]: {
                                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [b.x, b.y], size: [sz, sz], layer: isWin ? 5 : 2,
                                controls: cellControls
                            }
                        });
                    });
                } else {
                    const cardH = Math.max(10, Math.min(el.h - 6, slotW));
                    const cardY = Math.round((el.h - cardH) * 0.5);
                    const WIN_IDX = Math.max(15, Math.min(60, Math.round(dur * 3.6))), CARD_COUNT = WIN_IDX + 5;
                    const startX = Math.round((el.w - slotW) * 0.5 - 2 * step);
                    const endX = Math.round((el.w - slotW) * 0.5 - WIN_IDX * step);
                    const iconSz = Math.max(8, Math.round(Math.min(slotW, cardH) * 0.68));
                    const winnerSlotFactory = makeWinSlotFactory(iconSz, iconSz);
                    const animName = `${animPrefix}_strip`;
                    mDoc[animName] = {
                        anim_type: 'offset',
                        easing: style === 'tease' ? 'out_back' : 'out_cubic',
                        from: [startX, 0],
                        to: [endX, 0],
                        duration: dur
                    };

                    const cards = [];
                    for (let idx = 0; idx < CARD_COUNT; idx++) {
                        const rw = rewards[idx % rewards.length];
                        const cx = idx * step;
                        cards.push({
                            ['sc_' + idx]: {
                                type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                                offset: [cx, cardY], size: [slotW, cardH], layer: idx === WIN_IDX ? 3 : 1,
                                controls: rouletteStaticCard(rw, {
                                    accent: idx === WIN_IDX ? '#ffd24c' : rw.color,
                                    winnerSlotControl: idx === WIN_IDX ? winnerSlotFactory : null
                                }, commonNs)
                            }
                        });
                    }
                    vpControls.push(
                        { track: { type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left', offset: `@${mNs}.${animName}`, size: [CARD_COUNT * step, el.h], layer: 1, controls: cards } },
                        { [`needle@${commonNs}.solid`]: { anchor_from: 'top_middle', anchor_to: 'top_middle', size: [2, '100%'], color: hexToRgb(el.pointerColor || '#ff4d4f'), layer: 6 } }
                    );
                }

                // Delayed winner badge: stays hidden during spin, fades in smoothly once the spin lands
                const claimAlpha = makeAnimChain(mDoc, mNs, `${animPrefix}_claim_a`, 'alpha', [
                    { from: 0, to: 0, dur: Math.max(0.2, dur) },
                    { from: 0, to: 1, dur: 0.25, ease: 'out_quad' }
                ]);
                const claimW = Math.min(Math.max(100, el.w), 140);
                const claimX = Math.max(2, Math.min(menu.width - claimW - 2, Math.round(el.x + (el.w - claimW) * 0.5)));
                const claimY = el.y + el.h + 24 <= menu.height
                    ? Math.round(el.y + el.h + 4)
                    : Math.max(2, el.y - 22);
                const claimBtnName = `spinclaim_${rslug}`;
                const claimFace = (name, winCol, missCol, alpha) => ({
                    [name]: {
                        type: 'panel', size: ['100%', '100%'],
                        controls: [
                            { [`w@${commonNs}.solid`]: { color: winCol, alpha, bindings: showIfWinSpin } },
                            { [`m@${commonNs}.solid`]: { color: missCol, alpha, visible: false, bindings: showIfMissSpin } }
                        ]
                    }
                });
                mDoc[claimBtnName] = {
                    type: 'panel', size: [0, 0], anchor_from: 'top_left', anchor_to: 'top_left',
                    controls: [{
                        [`claim_btn@${commonNs}.form_btn_base`]: {
                            anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [claimX, claimY], size: [claimW, 20], layer: 18,
                            propagate_alpha: true, alpha: claimAlpha,
                            bindings: [{ binding_type: 'collection_details', binding_collection_name: 'form_buttons' }, COLLECTION_TEXT, showIfSlot(winSlotIdx)],
                            controls: [
                                claimFace('default', [0.16, 0.44, 0.28], [0.52, 0.14, 0.16], 0.94),
                                claimFace('hover', [0.22, 0.56, 0.36], [0.66, 0.20, 0.22], 0.98),
                                claimFace('pressed', [0.12, 0.34, 0.22], [0.40, 0.10, 0.12], 0.98),
                                { label: { type: 'label', layer: 2, text: '#kz_text', localize: false, bindings: [COLLECTION_TEXT, textOfSlot(winSlotIdx)], color: [1, 1, 1], shadow: true, text_alignment: 'center' } }
                            ]
                        }
                    }]
                };

                const idleEntry = rouletteControlMap.get(el.id);
                if (idleEntry && idleEntry.c) {
                    const ik = Object.keys(idleEntry.c)[0];
                    if (ik && idleEntry.c[ik]) {
                        idleEntry.c[ik].bindings = [
                            { binding_name: '#title_text', binding_condition: 'once' },
                            { binding_type: 'view', source_property_name: `((#title_text - '${spinMarker}') = #title_text)`, target_property_name: '#visible', binding_condition: 'once' }
                        ];
                    }
                }
                const spinVisBindings = [
                    { binding_name: '#title_text', binding_condition: 'once' },
                    { binding_type: 'view', source_property_name: `(not ((#title_text - '${spinMarker}') = #title_text))`, target_property_name: '#visible', binding_condition: 'once' }
                ];
                controls.push(
                    {
                        [`spin_vp_${rslug}`]: {
                            type: 'panel', anchor_from: 'top_left', anchor_to: 'top_left',
                            offset: [el.x, el.y], size: [el.w, el.h], clips_children: true,
                            visible: false,
                            layer: (idleEntry ? idleEntry.layer : 4) + 1,
                            bindings: spinVisBindings,
                            controls: vpControls
                        }
                    },
                    {
                        [`claim_slots_${rslug}`]: {
                            type: 'stack_panel', orientation: 'vertical', size: ['100%', '100%'],
                            anchor_from: 'top_left', anchor_to: 'top_left', visible: false, layer: 20,
                            bindings: spinVisBindings.concat([COLLECTION_LEN_VIS]),
                            factory: { name: 'buttons', control_name: `${mNs}.${claimBtnName}` },
                            collection_name: 'form_buttons'
                        }
                    }
                );
            }
            const menuPanel = {
                type: 'panel',
                size: [menu.width, menu.height],
                anchor_from: 'center', anchor_to: 'center',
                controls
            };
            // opening: slide / rise / drop / bounce move the panel, the rest fades it in
            let openAlpha = null;
            if (clips.open) {
                const oc = clips.open;
                const moving = touches(oc, ['x', 'y']);
                const fadeOnly = { length: oc.length, delay: 0, loop: false, pivot: oc.pivot, tracks: { alpha: oc.tracks.alpha || [[0, 0, 'inout'], [Math.min(0.3, oc.length || 0.3), 100, 'linear']] } };
                const c2 = { length: oc.length, delay: 0, loop: false, pivot: oc.pivot, tracks: Object.assign({}, moving ? { x: oc.tracks.x, y: oc.tracks.y } : {}, fadeOnly.tracks) };
                Object.keys(c2.tracks).forEach(k => { if (!c2.tracks[k]) delete c2.tracks[k]; });
                const mo = bedrockMotion('open', { x: 0, y: 0, w: menu.width, h: menu.height }, [{ clip: c2, start: 0 }], mNs);
                Object.assign(mDoc, mo.defs);
                if (mo.props.offset) menuPanel.offset = mo.props.offset;
                if (mo.props.alpha) { menuPanel.propagate_alpha = true; menuPanel.alpha = mo.props.alpha; }
                if (menu.fullscreen && menu.bedrockBackdrop) {
                    // the backdrop fades in with the menu
                    const ba = M().clamp(M().num(menu.backdropAlpha, 0.6), 0, 1);
                    const bm = bedrockMotion('open_bd', { x: 0, y: 0, w: 1, h: 1 }, [{ clip: { length: c2.length, delay: 0, loop: false, tracks: { alpha: c2.tracks.alpha.map(k => [k[0], k[1] * ba, k[2]]) } }, start: 0 }], mNs);
                    Object.assign(mDoc, bm.defs);
                    openAlpha = bm.props.alpha || null;
                }
            }
            mDoc.menu = menuPanel;
            const hasRoulettes = shown.some(x => x.type === 'roulette');
            const spinPrefix = `kz:${ns}:spin:${menu.id}:`;
            const showMenuExpr = hasRoulettes
                ? `((not ((#title_text - '${marker}') = #title_text)) or (not ((#title_text - '${spinPrefix}') = #title_text)))`
                : `(not ((#title_text - '${marker}') = #title_text))`;
            mDoc.screen = {
                type: 'panel', size: ['100%', '100%'], visible: false,
                bindings: [
                    { binding_name: '#title_text', binding_condition: 'once' },
                    { binding_type: 'view', source_property_name: showMenuExpr, target_property_name: '#visible', binding_condition: 'once' }
                ],
                controls: [
                    ...(menu.fullscreen && menu.bedrockBackdrop ? [{
                        [`backdrop@${commonNs}.solid`]: {
                            size: ['400%', '400%'], layer: 0,
                            anchor_from: 'center', anchor_to: 'center',
                            color: hexToRgb(menu.backdrop || '#000000'), alpha: openAlpha || M().clamp(M().num(menu.backdropAlpha, 0.6), 0, 1)
                        }
                    }] : []),
                    { [`menu@${mNs}.menu`]: { layer: 1 } }
                ]
            };

            const menuPath = `ui/${ns}/menus/${menu.id}.json`;
            uiDefs.push(menuPath);
            // a page with a map holds ~1000 cells: no indentation (a third of the size), but still one item per line
            // (the whole page on one 500 KB line left it blank in game)
            const hasMap = menu.elements.some(el => !el.hidden && el.type === 'map');
            files.push({ path: menuPath, text: (hasMap ? compactLines(mDoc) : formatBedrockJson(mDoc)) + '\n' });
            wrapperControls.push({ [`${ns}_show_${menu.id}@${mNs}.screen`]: {} });
        });

        const commonDoc = buildCommonDoc(commonNs, flipBooks || {});
        files.unshift({ path: `ui/${ns}/common.json`, text: formatBedrockJson(commonDoc) + '\n' });

        // shared router (same in the Dialogue Studio pack) + our real slot + stubs for the other slots and DLG
        Object.assign(root, sharedFormRouter());
        const mySlot = guiFormBranch(formSlotOf(p));
        guiFormBranches().forEach(b => { root[b] = Object.assign({}, KZ_FORM_BRANCH_STUB); });
        root[mySlot] = { type: 'panel', size: ['100%', '100%'], controls: wrapperControls };
        root.kz_dlg_forms = Object.assign({}, KZ_FORM_BRANCH_STUB);
        return {
            defsJson: JSON.stringify({ ui_defs: uiDefs }, null, 2) + '\n',
            serverFormJson: JSON.stringify(root, null, 2) + '\n',
            files
        };
    }

    function serverFormJson(p, texOf, stripOf) {
        return bedrockUiFiles(p, texOf, stripOf, {}).serverFormJson;
    }

    /* ───────────── Bedrock: server_form.json validator & control-budget guard ───────────── */

    const VALID_UI_TYPES = new Set([
        'panel', 'image', 'label', 'button', 'stack_panel', 'grid', 'collection_panel',
        'scroll_view', 'factory', 'custom', 'input_panel', 'screen', 'toggle', 'slider',
        'edit_box', 'dropdown', 'selection_wheel', 'scrollbar_track', 'scrollbar_box',
        'render_controller', 'screen_panel'
    ]);
    const VALID_UI_ANCHORS = new Set([
        'top_left', 'top_middle', 'top_right',
        'left_middle', 'center', 'right_middle',
        'bottom_left', 'bottom_middle', 'bottom_right'
    ]);
    const VALID_BINDING_TYPES = new Set(['global', 'view', 'collection', 'collection_details', 'none', 'view_only']);
    const VALID_BINDING_CONDS = new Set(['always', 'always_when_visible', 'visible', 'once', 'none', 'visibility_changed']);
    const BEDROCK_MENU_CTRL_WARN = 1500;
    const BEDROCK_MENU_CTRL_HEAVY = 3000;
    const BEDROCK_PACK_CTRL_WARN = 6000;
    const BEDROCK_FILE_BYTES_WARN = 400 * 1024;
    const BEDROCK_LINE_BYTES_LIMIT = 300 * 1024;

    function parensBalanced(expr) {
        let depth = 0, inQuote = false;
        for (let i = 0; i < expr.length; i++) {
            const ch = expr[i];
            if (ch === "'" && expr[i - 1] !== '\\') { inQuote = !inQuote; continue; }
            if (inQuote) continue;
            if (ch === '(') depth++;
            else if (ch === ')') { depth--; if (depth < 0) return false; }
        }
        return !inQuote && depth === 0;
    }

    /**
     * Validates generated Bedrock JSON UI (`ui/_ui_defs.json`, `ui/server_form.json`, common + menu files)
     * against Bedrock server_form rules and safe control-count budgets.
     */
    function validateBedrockUi(uiOut, opts) {
        const issues = [];
        const add = (level, msg, menu) => issues.push(menu ? { level, msg, menu } : { level, msg });
        const ns = (opts && opts.ns) || '';
        const packPaths = opts && opts.packPaths instanceof Set ? opts.packPaths : null;
        const perMenu = [];
        let totalControls = 0;
        let totalBindings = 0;
        let totalBytes = 0;
        let maxLineBytes = 0;

        const parseDoc = (path, text) => {
            const bytes = typeof text === 'string' ? text.length : 0;
            totalBytes += bytes;
            if (typeof text === 'string') {
                const lines = text.split('\n');
                for (let i = 0; i < lines.length; i++) {
                    if (lines[i].length > maxLineBytes) maxLineBytes = lines[i].length;
                }
                if (maxLineBytes > BEDROCK_LINE_BYTES_LIMIT) {
                    add('error', `Bedrock UI ${path} has a single line > ${Math.round(BEDROCK_LINE_BYTES_LIMIT / 1024)} KB (Bedrock may render blank).`);
                }
            }
            try {
                const obj = JSON.parse(text);
                if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
                    add('error', `Bedrock UI ${path} must be a JSON object.`);
                    return null;
                }
                return obj;
            } catch (e) {
                add('error', `Bedrock UI ${path} is invalid JSON: ${e.message}`);
                return null;
            }
        };

        const defsDoc = parseDoc('ui/_ui_defs.json', uiOut && uiOut.defsJson);
        const sfDoc = parseDoc('ui/server_form.json', uiOut && uiOut.serverFormJson);
        const parsedFiles = [];
        const filePathSet = new Set();
        for (const f of (uiOut && uiOut.files) || []) {
            filePathSet.add(f.path);
            const doc = parseDoc(f.path, f.text);
            if (doc) parsedFiles.push({ path: f.path, text: f.text, doc });
        }

        // 1. _ui_defs.json integrity
        if (defsDoc) {
            if (!Array.isArray(defsDoc.ui_defs)) {
                add('error', 'ui/_ui_defs.json is missing a "ui_defs" array.');
            } else {
                const seenDefs = new Set();
                for (const d of defsDoc.ui_defs) {
                    if (seenDefs.has(d)) add('warn', `ui/_ui_defs.json lists "${d}" more than once.`);
                    seenDefs.add(d);
                    if (!filePathSet.has(d)) add('error', `ui/_ui_defs.json references missing file "${d}".`);
                }
            }
        }

        // 2. Collect all namespaces and defined symbol names (controls + animations)
        const nsSymbols = new Map();
        const registerDoc = (path, doc) => {
            if (!doc) return;
            if (typeof doc.namespace !== 'string' || !doc.namespace.trim()) {
                add('error', `Bedrock UI ${path} is missing a valid "namespace".`);
                return;
            }
            let syms = nsSymbols.get(doc.namespace);
            if (!syms) { syms = new Set(); nsSymbols.set(doc.namespace, syms); }
            for (const k of Object.keys(doc)) {
                if (k === 'namespace') continue;
                syms.add(k.split('@')[0]);
            }
        };
        registerDoc('ui/server_form.json', sfDoc);
        for (const pf of parsedFiles) registerDoc(pf.path, pf.doc);

        // 3. server_form.json routing contract
        if (sfDoc) {
            if (sfDoc.namespace !== 'server_form') {
                add('error', `ui/server_form.json namespace must be "server_form" (found "${sfDoc.namespace || ''}").`);
            }
            const msc = sfDoc.main_screen_content;
            const factoryCtrl = msc && Array.isArray(msc.controls)
                ? msc.controls.map(c => c && c.server_form_factory).find(Boolean)
                : null;
            if (!factoryCtrl || factoryCtrl.type !== 'factory' || !factoryCtrl.control_ids) {
                add('error', 'ui/server_form.json is missing main_screen_content.server_form_factory.');
            } else {
                const lf = String(factoryCtrl.control_ids.long_form || '');
                const cf = String(factoryCtrl.control_ids.custom_form || '');
                if (!lf.startsWith('@server_form.')) {
                    add('error', `server_form_factory.control_ids.long_form must target @server_form.<control> (found "${lf}").`);
                } else {
                    const lfName = lf.slice('@server_form.'.length);
                    const sfSyms = nsSymbols.get('server_form');
                    if (!sfSyms || !sfSyms.has(lfName)) {
                        add('error', `server_form_factory long_form points to undefined control "${lf}".`);
                    } else if (sfDoc[lfName]) {
                        const kids = Array.isArray(sfDoc[lfName].controls) ? sfDoc[lfName].controls : [];
                        const hasVanillaFallback = kids.some(k => {
                            const key = Object.keys(k || {})[0];
                            const val = key && k[key];
                            return val && Array.isArray(val.controls) && val.controls.some(c => Object.keys(c || {})[0] === 'long_form@server_form.long_form');
                        });
                        if (!hasVanillaFallback) {
                            add('warn', `server_form "${lfName}" has no vanilla @server_form.long_form fallback for non-KaizerCore forms.`);
                        }
                    }
                }
                if (cf !== '@server_form.custom_form') {
                    add('error', `server_form_factory.control_ids.custom_form should preserve "@server_form.custom_form" (found "${cf}").`);
                }
            }
            // the shared router must stay identical to the one the Dialogue Studio pack writes,
            // otherwise GUI + DLG packs on the same server break each other's forms again
            const shared = sharedFormRouter();
            if (JSON.stringify(sfDoc.main_screen_content) !== JSON.stringify(shared.main_screen_content)
                || JSON.stringify(sfDoc.kz_form_router) !== JSON.stringify(shared.kz_form_router)) {
                add('error', 'ui/server_form.json: main_screen_content / kz_form_router differ from the shared KaizerHUD form router (GUI + Dialogue Studio packs would conflict).');
            }
            const missing = guiFormBranches().concat('kz_dlg_forms').filter(b => !sfDoc[b]);
            if (missing.length) {
                add('error', `ui/server_form.json must define every router branch (missing: ${missing.join(', ')}).`);
            }
        }

        // 4. Walk every control tree to validate schema, refs, bindings, textures, and count budget
        const checkRef = (ref, ctxPath, menuId) => {
            if (typeof ref !== 'string') return;
            const clean = ref.startsWith('@') ? ref.slice(1) : ref;
            const dot = clean.indexOf('.');
            if (dot <= 0) return;
            const refNs = clean.slice(0, dot);
            const refName = clean.slice(dot + 1);
            if (!nsSymbols.has(refNs)) return; // vanilla namespace (e.g. common.*)
            // Vanilla server_form built-ins extended by our pack
            if (refNs === 'server_form' && (refName === 'long_form' || refName === 'custom_form')) return;
            if (!nsSymbols.get(refNs).has(refName)) {
                add('error', `Bedrock UI ${ctxPath} references undefined control/animation "@${refNs}.${refName}".`, menuId);
            }
        };

        const walkNode = (node, keyName, ctxPath, menuId, stats) => {
            if (!node || typeof node !== 'object' || Array.isArray(node)) return;
            if (node.anim_type) return; // animation resource node
            stats.controls++;
            totalControls++;
            const atIdx = keyName.indexOf('@');
            if (atIdx >= 0) checkRef(keyName.slice(atIdx + 1), ctxPath, menuId);
            if (node.type !== undefined && !VALID_UI_TYPES.has(node.type)) {
                add('error', `Bedrock UI ${ctxPath} has invalid control type "${node.type}" on "${keyName}".`, menuId);
            }
            if (node.anchor_from !== undefined && !VALID_UI_ANCHORS.has(node.anchor_from)) {
                add('error', `Bedrock UI ${ctxPath} has invalid anchor_from "${node.anchor_from}" on "${keyName}".`, menuId);
            }
            if (node.anchor_to !== undefined && !VALID_UI_ANCHORS.has(node.anchor_to)) {
                add('error', `Bedrock UI ${ctxPath} has invalid anchor_to "${node.anchor_to}" on "${keyName}".`, menuId);
            }
            if (node.layer !== undefined && (typeof node.layer !== 'number' || !Number.isFinite(node.layer))) {
                add('error', `Bedrock UI ${ctxPath} has non-numeric layer on "${keyName}".`, menuId);
            }
            if (node.factory && node.factory.control_name) {
                checkRef(node.factory.control_name, ctxPath, menuId);
            }
            for (const animProp of ['offset', 'size', 'alpha', 'uv']) {
                if (typeof node[animProp] === 'string' && node[animProp].startsWith('@')) {
                    checkRef(node[animProp], ctxPath, menuId);
                }
            }
            if (Array.isArray(node.bindings)) {
                for (const b of node.bindings) {
                    if (!b || typeof b !== 'object') continue;
                    stats.bindings++;
                    totalBindings++;
                    if (b.binding_type !== undefined && !VALID_BINDING_TYPES.has(b.binding_type)) {
                        add('error', `Bedrock UI ${ctxPath} has invalid binding_type "${b.binding_type}" on "${keyName}".`, menuId);
                    }
                    if (b.binding_condition !== undefined && !VALID_BINDING_CONDS.has(b.binding_condition)) {
                        add('error', `Bedrock UI ${ctxPath} has invalid binding_condition "${b.binding_condition}" on "${keyName}".`, menuId);
                    }
                    if (typeof b.source_property_name === 'string' && !parensBalanced(b.source_property_name)) {
                        add('error', `Bedrock UI ${ctxPath} has unbalanced parentheses in binding "${b.source_property_name.slice(0, 80)}" on "${keyName}".`, menuId);
                    }
                }
            }
            if (packPaths && typeof node.texture === 'string' && node.texture.startsWith('textures/')) {
                const isCustom = (ns && node.texture.startsWith(`textures/${ns}_gui/`)) || node.texture.startsWith('textures/kaizercore_map/');
                if (isCustom && !packPaths.has(`${node.texture}.png`) && !packPaths.has(node.texture)) {
                    add('warn', `Bedrock UI ${ctxPath} references missing texture "${node.texture}.png".`, menuId);
                }
            }
            if (Array.isArray(node.controls)) {
                for (const child of node.controls) {
                    if (!child || typeof child !== 'object') continue;
                    for (const ck of Object.keys(child)) {
                        walkNode(child[ck], ck, ctxPath, menuId, stats);
                    }
                }
            }
        };

        const walkDoc = (path, doc, bytes, menuId) => {
            if (!doc) return;
            const stats = { controls: 0, bindings: 0 };
            for (const k of Object.keys(doc)) {
                if (k === 'namespace') continue;
                walkNode(doc[k], k, path, menuId, stats);
            }
            if (menuId) {
                perMenu.push({ id: menuId, controls: stats.controls, bindings: stats.bindings, bytes });
                if (stats.controls > BEDROCK_MENU_CTRL_HEAVY) {
                    add('warn', `Menu "${menuId}" generates ${stats.controls.toLocaleString()} Bedrock controls (heavy — may open slowly or freeze on mobile; consider fewer repeats or smaller map grid).`, menuId);
                } else if (stats.controls > BEDROCK_MENU_CTRL_WARN) {
                    add('warn', `Menu "${menuId}" generates ${stats.controls.toLocaleString()} Bedrock controls (high — test on mobile Bedrock).`, menuId);
                }
                if (bytes > BEDROCK_FILE_BYTES_WARN) {
                    add('warn', `Menu "${menuId}" Bedrock UI file is ${Math.round(bytes / 1024)} KB (large JSON UI file).`, menuId);
                }
            }
        };

        walkDoc('ui/server_form.json', sfDoc, (uiOut && uiOut.serverFormJson || '').length, null);
        for (const pf of parsedFiles) {
            const m = pf.path.match(/\/menus\/([^/]+)\.json$/);
            walkDoc(pf.path, pf.doc, (pf.text || '').length, m ? m[1] : null);
        }

        if (totalControls > BEDROCK_PACK_CTRL_WARN) {
            add('warn', `Total Bedrock pack has ${totalControls.toLocaleString()} controls across ${perMenu.length} menus (above ${BEDROCK_PACK_CTRL_WARN.toLocaleString()} safe budget — consider splitting or simplifying heavy pages).`);
        }

        return {
            valid: !issues.some(i => i.level === 'error'),
            issues,
            errors: issues.filter(i => i.level === 'error'),
            warnings: issues.filter(i => i.level !== 'error'),
            totalControls,
            totalBindings,
            totalBytes,
            maxLineBytes,
            perMenu
        };
    }

    /** Fast dry-run Bedrock server_form validation without rendering PNGs (for Export modal, MCP, and CI). */
    function inspectBedrockUi(project0) {
        const p = exportView(M().normalize(JSON.parse(JSON.stringify(project0))));
        const ns = p.namespace;
        const commonNs = `kz_${ns}_common`;
        const texDir = `${ns}_gui`;
        const texOf = (imageId) => `textures/${texDir}/${imageId}`;
        const flipBooks = {};
        const stripOf = (el) => {
            const ids = [el.image].concat(el.frames || []).filter(id => id && p.images[id]);
            if (!el.image || !p.images[el.image] || ids.length < 2) return null;
            const first = p.images[el.image];
            const key = M().slug(`${el.id}_frames`, 'frames');
            const anim = `fb_${key}`;
            flipBooks[anim] = { anim_type: 'flip_book', initial_uv: [0, 0], frame_count: ids.length, frame_step: first.h, fps: M().clamp(M().num(el.fps, 8), 1, 30), looping: true, easing: 'linear' };
            return { texture: `textures/${texDir}/${key}`, uvSize: [first.w, first.h], uv: `@${commonNs}.${anim}` };
        };
        const uiOut = bedrockUiFiles(p, texOf, stripOf, flipBooks);
        return validateBedrockUi(uiOut, { ns });
    }

    /* ───────────── plugin YAML ───────────── */

    /** JSON (valid YAML flow) with private-use glyphs written as \uXXXX */
    function flow(v) {
        return JSON.stringify(v).replace(/[\ue000-\uf8ff]/g, ch => '\\u' + ch.codePointAt(0).toString(16).toUpperCase().padStart(4, '0'));
    }

    function menuYaml(p, menu, tilesOf) {
        const slots = bedrockSlots(menu);
        const clips = GS.Motion.resolve(menu);
        const L = [];
        L.push(`# Menu "${menu.id}" — generated by KaizerHUD Studio (GUI Studio). Export again to change it.`);
        L.push(`id: ${q(menu.id)}`);
        L.push(`title: ${q(menu.title)}`);
        L.push(`command: ${q(menu.command || '')}`);
        L.push(`width: ${menu.width}`);
        L.push(`height: ${menu.height}`);
        L.push(`refresh-ticks: ${Math.max(0, M().int(menu.refreshTicks, 20))}`);
        L.push(`open-sound: ${q(menu.openSound || '')}`);
        L.push(`bedrock-title: ${q(bedrockMarker(p.namespace, menu.id) + (menu.title || ''))}`);
        L.push(`bedrock-slots: ${slots.size}`);
        L.push(`fullscreen: ${!!menu.fullscreen}`);
        L.push(`backdrop: ${q(menu.backdrop || '#000000')}`);
        L.push(`backdrop-alpha: ${M().clamp(M().num(menu.backdropAlpha, 0.6), 0, 1)}`);
        if (menu.prevPage) L.push(`prev-page: ${q(menu.prevPage)}`);
        if (menu.nextPage) L.push(`next-page: ${q(menu.nextPage)}`);
        if (clips.open) L.push(`motion: ${flow({ open: clips.open })}`);
        L.push('elements:');
        const visible = menu.elements.filter(e => !e.hidden && !(e.type === 'image' && !p.images[e.image]) && !(e.type === 'item' && !String(e.item || '').trim()) && !(e.type === 'custom_model' && !String(e.modelId || '').trim()) && !(e.type === 'input' && !String(e.varName || '').trim()));
        if (!visible.length) L[L.length - 1] = 'elements: []';
        visible.forEach(e => {
            L.push(`  - id: ${q(e.id)}`);
            L.push(`    type: ${e.type}`);
            L.push(`    name: ${q(e.name || '')}`);
            L.push(`    x: ${M().int(e.x, 0)}`);
            L.push(`    y: ${M().int(e.y, 0)}`);
            L.push(`    w: ${M().int(e.w, 1)}`);
            L.push(`    h: ${M().int(e.h, 1)}`);
            if (e.scrollGroup) L.push(`    scroll-group: ${q(e.scrollGroup)}`);
            const pictureYaml = (imageId, key, tilesKey) => {
                const ts = tilesOf(imageId, M().int(e.w, 1), M().int(e.h, 1), e.detail || 1);
                if (ts.length === 1) {
                    L.push(`    ${key}: ${glyphEsc(ts[0].cp)}`);
                    L.push(`    ${key}-ascent: ${ts[0].ascent}`);
                } else {
                    // bigger than 256 px: drawn as several glyphs side by side
                    const tk = tilesKey || (key === 'glyph' ? 'tiles' : 'hover-tiles');
                    L.push(`    ${tk}:`);
                    ts.forEach(t => L.push(`      - { x: ${t.x}, y: ${t.y}, w: ${t.w}, h: ${t.h}, glyph: ${glyphEsc(t.cp)}, ascent: ${t.ascent} }`));
                }
            };
            if (e.type === 'image' || e.type === 'button') {
                if (e.image && p.images[e.image]) pictureYaml(e.image, 'glyph');
                const frames = [e.image].concat(e.frames || []).filter(id => id && p.images[id]);
                if (e.image && p.images[e.image] && frames.length > 1) {
                    // animated picture: every frame as its own glyph(s), same layout as `tiles`
                    const fr = frames.map(id => tilesOf(id, M().int(e.w, 1), M().int(e.h, 1), e.detail || 1).map(t => ({ x: t.x, y: t.y, w: t.w, h: t.h, glyph: String.fromCodePoint(t.cp), ascent: t.ascent })));
                    L.push(`    fps: ${M().clamp(M().num(e.fps, 8), 1, 20)}`);
                    L.push(`    frames: ${flow(fr)}`);
                }
            }
            const cl = clips.elements[e.id];
            if (cl && (cl.intro || cl.loop || cl.hover || cl.press)) {
                const mo = {};
                ['intro', 'loop', 'hover', 'press'].forEach(k => { if (cl[k]) mo[k] = cl[k]; });
                L.push(`    motion: ${flow(mo)}`);
            }
            if (e.type === 'button') {
                if (e.hoverImage && p.images[e.hoverImage]) pictureYaml(e.hoverImage, 'hover-glyph', 'hover-tiles');
                L.push(`    label: ${q(e.label || '')}`);
                L.push(`    label-color: ${q(e.labelColor || '#ffffff')}`);
                L.push(`    label-scale: ${M().num(e.labelScale, 1)}`);
                L.push(`    label-shadow: ${e.labelShadow !== false}`);
                L.push(`    close-on-click: ${!!e.closeOnClick}`);
                L.push(`    hover-sound: ${q(e.hoverSound || '')}`);
                L.push(`    bedrock-slot: ${slots.get(e.id)}`);
                const acts = (e.actions || []).map(a => String(a).trim()).filter(Boolean);
                if (acts.length) { L.push('    actions:'); acts.forEach(a => L.push(`      - ${q(a)}`)); }
                else L.push('    actions: []');
                if (isToggleBtn(e)) {
                    if (e.toggleVar) L.push(`    toggle-var: ${q(e.toggleVar)}`);
                    if (e.togglePapi) L.push(`    toggle-papi: ${q(e.togglePapi)}`);
                    if (e.toggleOnValue) L.push(`    toggle-on-value: ${q(e.toggleOnValue)}`);
                    L.push(`    toggle-default: ${e.toggleDefault !== false}`);
                    if (e.offImage && p.images[e.offImage]) pictureYaml(e.offImage, 'off-glyph', 'off-tiles');
                    if (e.offHoverImage && p.images[e.offHoverImage]) pictureYaml(e.offHoverImage, 'off-hover-glyph', 'off-hover-tiles');
                    const onActs = (e.onActions || []).map(a => String(a).trim()).filter(Boolean);
                    if (onActs.length) { L.push('    on-actions:'); onActs.forEach(a => L.push(`      - ${q(a)}`)); }
                    else L.push('    on-actions: []');
                    const offActs = (e.offActions || []).map(a => String(a).trim()).filter(Boolean);
                    if (offActs.length) { L.push('    off-actions:'); offActs.forEach(a => L.push(`      - ${q(a)}`)); }
                    else L.push('    off-actions: []');
                }
            }
            if (M().isPlayer(e)) {
                L.push(`    player: ${q(e.player == null ? '%player_name%' : e.player)}`);
                L.push(`    hat: ${e.hat !== false}`);
            }
            if (e.type === 'player_model') {
                L.push(`    java-3d: ${e.java3d !== false}`);
                L.push(`    outfit: ${q(e.outfit || 'own')}`);
                L.push(`    pose: ${q(e.pose || 'standing')}`);
                L.push(`    turn: ${q(e.turn || 'none')}`);
                L.push(`    angle: ${M().num(e.angle, 0)}`);
                L.push(`    spin-speed: ${M().num(e.spinSpeed, 45)}`);
            }
            if (e.type === 'item') {
                L.push(`    item: ${q(e.item || '')}`);
                L.push(`    glint: ${!!e.glint}`);
                L.push(`    look: ${q(e.look === '3d' ? '3d' : 'flat')}`);
                L.push(`    spin: ${!!e.spin}`);
                if (slots.has(e.id)) {
                    L.push(`    bedrock-slot: ${slots.get(e.id)}`);
                    // the picture packed into the Bedrock pack (item pictures from the game files / plugin packs,
                    // or the Bedrock texture override): the plugin cannot know these paths by itself
                    const tex = GS.Items ? GS.Items.bedrockTexture(e) : null;
                    if (tex && (String(e.bedrockTexture || '').trim() || tex.startsWith('textures/kaizerui/'))) L.push(`    bedrock-texture: ${q(tex)}`);
                }
            }
            if (e.type === 'roulette') {
                L.push(`    slot-size: ${M().int(e.slotSize, 44)}`);
                L.push(`    slot-gap: ${M().int(e.slotGap, 6)}`);
                L.push(`    duration: ${M().num(e.durationSec, 4.2)}`);
                L.push(`    spin-style: ${q(e.spinStyle || 'csgo')}`);
                L.push(`    reels: ${M().clamp(M().int(e.reels, 3), 1, 5)}`);
                L.push(`    card-count: ${M().clamp(M().int(e.cardCount, 5), 3, 9)}`);
                const defWc = (e.spinStyle === 'slot_v' && M().int(e.reels, 3) >= 2) ? 65 : 100;
                L.push(`    win-chance: ${M().clamp(M().num(e.winChance != null ? e.winChance : defWc, defWc), 1, 100)}`);
                L.push(`    bg-color: ${q(e.bgColor || '#0d111a')}`);
                L.push(`    border-color: ${q(e.borderColor || '#e5a43a')}`);
                L.push(`    pointer-color: ${q(e.pointerColor || '#ff4d4f')}`);
                L.push(`    tick-sound: ${q(e.tickSound || '')}`);
                L.push(`    win-sound: ${q(e.winSound || '')}`);
                L.push(`    lose-sound: ${q(e.loseSound || 'minecraft:entity.villager.no;1.0;0.82')}`);
                L.push(`    lose-message: ${q(e.loseMessage != null ? e.loseMessage : '&c&lMISS! &7No match this time — try again!')}`);
                L.push(`    rewards: ${flow(Array.isArray(e.rewards) ? e.rewards : [])}`);
            }
            if (e.type === 'scroll_area') {
                L.push(`    scroll-mode: ${q(e.scrollMode || 'pan2d')}`);
                L.push(`    content-w: ${Math.max(e.w, M().int(e.contentW, e.w))}`);
                L.push(`    content-h: ${Math.max(e.h, M().int(e.contentH, e.h))}`);
                L.push(`    step-px: ${M().clamp(M().int(e.stepPx, 28), 4, 200)}`);
                L.push(`    bg-color: ${q(e.bgColor || '#0e131f')}`);
                L.push(`    border-color: ${q(e.borderColor || '#3a8ee6')}`);
                L.push(`    show-scrollbar: ${e.showScrollbar !== false}`);
            }
            if (e.type === 'custom_model') {
                L.push(`    model-id: ${q(e.modelId || '')}`);
                L.push(`    animation: ${q(e.animation || 'idle')}`);
                L.push(`    scale-3d: ${M().num(e.scale3d, 1)}`);
                L.push(`    angle: ${M().num(e.angle, 20)}`);
                L.push(`    spin: ${!!e.spin}`);
                L.push(`    spin-speed: ${M().num(e.spinSpeed, 45)}`);
                L.push(`    hitbox-w: ${M().num(e.hitboxW, 1)}`);
                L.push(`    hitbox-h: ${M().num(e.hitboxH, 2)}`);
            }
            if (e.type === 'input') {
                L.push(`    var-name: ${q(e.varName || 'qty')}`);
                L.push(`    input-type: ${q(e.inputType || 'number')}`);
                L.push(`    default-value: ${q(e.defaultValue == null ? '1' : e.defaultValue)}`);
                L.push(`    min: ${M().num(e.min, 1)}`);
                L.push(`    max: ${M().num(e.max, 64)}`);
                L.push(`    step: ${M().num(e.step, 1)}`);
                L.push(`    prefix: ${q(e.prefix == null ? '' : e.prefix)}`);
                L.push(`    suffix: ${q(e.suffix == null ? '' : e.suffix)}`);
                L.push(`    prompt-title: ${q(e.promptTitle || 'Enter value')}`);
                L.push(`    placeholder: ${q(e.placeholder || 'Type value...')}`);
                L.push(`    text-color: ${q(e.textColor || '#ffffff')}`);
                L.push(`    bg-color: ${q(e.bgColor || '#161b26')}`);
                L.push(`    border-color: ${q(e.borderColor || '#52a0f0')}`);
                L.push(`    scale: ${M().num(e.scale, 1)}`);
                L.push(`    shadow: ${e.shadow !== false}`);
                L.push(`    align: ${q(e.align || 'center')}`);
                L.push(`    bedrock-slot: ${slots.get(e.id)}`);
                const acts = (e.actions || []).map(a => String(a).trim()).filter(Boolean);
                if (acts.length) { L.push('    actions:'); acts.forEach(a => L.push(`      - ${q(a)}`)); }
                else L.push('    actions: []');
            }
            if (e.type === 'text') {
                L.push(`    text: ${q(e.text || '')}`);
                L.push(`    color: ${q(e.color || '#ffffff')}`);
                L.push(`    scale: ${M().num(e.scale, 1)}`);
                L.push(`    shadow: ${!!e.shadow}`);
                L.push(`    align: ${q(e.align || 'center')}`);
                if (slots.has(e.id)) L.push(`    bedrock-slot: ${slots.get(e.id)}`);
            }
            if (e.type === 'map') {
                L.push(`    map-center: ${q(e.mapCenter === 'point' ? 'point' : 'player')}`);
                // the big map's world can come from the page link ({world}); a fixed point has its own
                if (e.mapCenter === 'point' || e.mapMode === 'world') L.push(`    map-world: ${q(e.mapWorld || '')}`);
                if (e.mapCenter === 'point') {
                    L.push(`    map-x: ${M().int(e.mapX, 0)}`);
                    L.push(`    map-z: ${M().int(e.mapZ, 0)}`);
                }
                L.push(`    map-border: ${e.mapBorder !== false}`);
                L.push(`    map-border-color: ${q(e.mapBorderColor || '#d9d9d9')}`);
                L.push(`    map-java-tiles: ${M().clamp(M().int(e.mapJavaTiles, 1), 1, 4)}`);
                L.push(`    map-blocks-per-cell: ${M().int(e.mapBlocksPerCell, 2)}`);
                L.push(`    map-shape: ${q(e.mapShape === 'circle' ? 'circle' : 'square')}`);
                L.push(`    map-bg-color: ${q(e.mapBgColor || '#000000')}`);
                L.push(`    map-bg-alpha: ${M().clamp(M().num(e.mapBgAlpha, 0.45), 0, 1)}`);
                if (e.mapMode === 'world') {
                    const bm = bigMapSize(M().int(e.mapViewCells, 24));
                    L.push('    map-mode: "world"');
                    L.push(`    map-view-cells: ${bm.view}`);
                    L.push(`    map-data-cells: ${bm.n}`);
                }
            }
            if (slots.has(e.id) && !['button', 'input', 'item', 'text'].includes(e.type)) {
                L.push(`    bedrock-slot: ${slots.get(e.id)}`);
            }
            if (hasVisibility(e)) {
                L.push(`    visibility: ${flow(e.visibility.filter(c => c && String(c.papi || '').trim() && c.op !== 'always'))}`);
            }
            if (e.tooltip && String(e.tooltip).trim()) {
                L.push(`    tooltip: ${q(e.tooltip)}`);
            }
        });
        return L.join('\n') + '\n';
    }

    function studioYaml(p, cursorGlyph, signature) {
        const s = p.settings;
        return [
            '# Written by KaizerHUD Studio (GUI Studio) on every export. Do not edit: export again instead.',
            '# Your own settings go in config.yml.',
            `namespace: ${q(p.namespace)}`,
            `font: ${q(p.namespace + ':gui')}`,
            `skin-font: ${q(p.namespace + ':' + SKIN_FONT)}`,
            ...(p.menus.some(m => m.elements.some(e => !e.hidden && e.type === 'map')) ? [`map-font: ${q(p.namespace + ':' + MAP_FONT)}`] : []),
            `pack-version: ${p.packVersion}`,
            `pack-signature: ${q(signature || '')}`,
            'cursor:',
            `  glyph: ${glyphEsc(cursorGlyph.cp)}`,
            `  glyph-ascent: ${cursorGlyph.ascent}`,
            `  width: ${cursorGlyph.w}`,
            `  height: ${cursorGlyph.h}`,
            `  hot-x: ${M().int(p.cursor.hotX, 0)}`,
            `  hot-y: ${M().int(p.cursor.hotY, 0)}`,
            'java:',
            `  camera-lock: ${s.cameraLock !== false}`,
            `  distance: ${M().num(s.distance, 1.2)}`,
            `  fill: ${M().num(s.fill, 0.85)}`,
            `  sensitivity: ${M().num(s.sensitivity, 1)}`,
            `  exit-on-sneak: ${s.exitOnSneak !== false}`,
            'sounds:',
            `  click: ${q(s.clickSound || '')}`,
            `  hover: ${q(s.hoverSound || '')}`,
            ''
        ].join('\n');
    }

    const GEYSER_DIRS = {
        spigot: { dir: 'plugins/Geyser-Spigot/packs', hint: "Drag the plugins/ folder of this zip onto the server's plugins/ folder." },
        velocity: { dir: 'plugins/geyser-velocity/packs', hint: 'Copy plugins/geyser-velocity/ onto your Velocity proxy, and plugins/KaizerCore/ onto the backend server.' },
        bungeecord: { dir: 'plugins/Geyser-BungeeCord/packs', hint: 'Copy plugins/Geyser-BungeeCord/ onto your BungeeCord/Waterfall proxy, and plugins/KaizerCore/ onto the backend server.' },
        standalone: { dir: 'packs', hint: 'Copy packs/ into your Geyser Standalone folder, and plugins/KaizerCore/ onto the backend server.' },
        fabric: { dir: 'config/Geyser-Fabric/packs', hint: 'Copy config/Geyser-Fabric/ onto your Fabric server, and plugins/KaizerCore/ onto your backend server.' },
        neoforge: { dir: 'config/Geyser-NeoForge/packs', hint: 'Copy config/Geyser-NeoForge/ onto your NeoForge server, and plugins/KaizerCore/ onto your backend server.' },
        viaproxy: { dir: 'plugins/Geyser-ViaProxy/packs', hint: 'Copy plugins/Geyser-ViaProxy/ into your ViaProxy folder, and plugins/KaizerCore/ onto the backend server.' }
    };
    function geyserInfo(platform) {
        const key = String(platform || '').trim().toLowerCase();
        if (typeof window !== 'undefined' && window.GeyserPlatforms) return window.GeyserPlatforms.get(key);
        return GEYSER_DIRS[key] || GEYSER_DIRS.spigot;
    }

    function readme(p, javaPackName, bedrockPackPath, geyserPlatform) {
        const cmds = p.menus.map(m => `  /kcore open ${m.id}${m.command ? `   (or /${m.command})` : ''}`).join('\n')
            + `\n  (when another GUI set has a page with the same id: /kcore open ${p.namespace}:<id>)`;
        const host = PACK_HOSTS[p.settings.packHost] || PACK_HOSTS.itemsadder;
        const geyser = geyserInfo(geyserPlatform);
        const pad = '\n                                   ';
        const javaLine = host.dir ? `${host.dir(p.namespace)}${pad}Java pictures, merged by ${host.label}` : `${javaPackName}${pad}Java resource pack (send it to players)`;
        const credits = GS.Assets ? GS.Assets.credits(p) : [];
        const creditText = credits.length ? `\nIcon credits (these icon sets ask to be credited — put this on your website / store page)\n--------------------------------------------------------------\n${credits.join('\n')}\n` : '';
        return `KaizerCore — cursor GUI export (${p.namespace})
==============================================

What is in this zip
-------------------
plugins/KaizerCore/gui/${p.namespace}/menus/*.yml
                                   your menus (one file per page)
plugins/KaizerCore/gui/${p.namespace}/studio.yml
                                   cursor + in-game settings of this GUI set
                                   (the plugin's own settings stay in plugins/KaizerCore/config.yml)
${bedrockPackPath}
                                   Bedrock pack: Geyser sends it to Bedrock players
${javaLine}

Every GUI set (namespace) has its own folder, so several sets can be installed side by side.
An older export put this set in plugins/KaizerCore/gui/menus/ + gui/studio.yml: delete those
when you install this one (KaizerCore warns about them on /kcore reload).

Install
-------
1. Put KaizerCore-1.1.0.jar (or newer) in plugins/ (from GitHub Releases, or plugins/KaizerCore/target).
   Needed: Paper / Purpur / Folia 1.21+.
   Recommended: PacketEvents (locks the camera so the mouse moves a cursor),
                PlaceholderAPI (placeholders in texts and labels),
                Geyser + Floodgate (Bedrock players get the menus as forms).
2. ${geyser.hint}
3. Java pictures (${host.label}): ${host.apply}
   Java players need these pictures; without them they see odd characters instead.
4. Restart, or /kcore reload after replacing menus.

Open a menu
-----------
${cmds}

Java players: move the mouse to move the cursor, left click to press, scroll wheel to switch linked pages, sneak to leave.
Hover tooltips: shown automatically on Java when hovering elements with a tooltip.
3D Player Model (Java): click any 3D model to grab it, move the mouse to rotate it, click again to release.
Button actions: supports open:<menu>, back (previous menu), next, prev, close, event:<key> (fires MenuClickEvent API), player:<cmd>, console:<cmd>, message:<text>, sound:<id>, server:<name>.
Player Head / Player Model: Java shows the real skin of anyone (the server loads skins from Mojang,
so it needs internet). Bedrock shows the player's own paper doll; a head / model of someone else is Steve.
Bedrock players: the menu opens as a form with the real mouse / touch.

Pack version ${p.packVersion}: Bedrock players download the pack again only when this number changes,
so always use the newest export.
${creditText}`;
    }

    /* ───────────── main ───────────── */

    /**
     * Builds every export file. Changes the project only to add pack UUIDs / bump packVersion
     * (the caller saves it afterwards).
     */
    /** Stops on validation errors (same check as the Export window) */
    function assertValid(p) {
        const problems = M().validate(p);
        const errors = problems.filter(x => x.level === 'error');
        if (errors.length) {
            const err = new Error(errors.map(e => '• ' + e.msg).join('\n'));
            err.problems = problems;
            throw err;
        }
        return problems;
    }

    /**
     * The plugin YAML of every menu + studio.yml, with the glyph table they point at. The glyph numbers
     * follow the order pictures are met, so this is the same for a full export and a Live Sync push.
     */
    function pluginFiles(p) {
        const glyphs = new GlyphTable(p.namespace);
        const tilesOf = (imageId, w, h, detail) => glyphs.tiles(imageId, M().int(w, 1), M().int(h, 1), detail);
        // cursor glyph first so it is always U+E000
        const cursorSrc = p.cursor.image && p.images[p.cursor.image] ? p.images[p.cursor.image] : null;
        const cursorH = M().clamp(M().int(p.cursor.height, 12), 4, 64);
        const cursorW = cursorSrc ? Math.max(1, Math.round(cursorSrc.w * cursorH / cursorSrc.h)) : Math.round(8 * cursorH / 12);
        const cursorGlyph = glyphs.get('__cursor', cursorW, cursorH);
        cursorGlyph.file = 'cursor';
        const menus = p.menus.map(m => ({ id: m.id, yml: menuYaml(p, m, tilesOf) }));
        const signature = packSignature(p, glyphs);
        return { glyphs, cursorSrc, cursorGlyph, menus, signature, studio: studioYaml(p, cursorGlyph, signature) };
    }

    /* ───────────── pack signature (Live Sync) ─────────────
       A fingerprint of everything the Java pack draws: each glyph (picture, size, piece, detail, code point,
       ascent) and the pixels of its picture. Live Sync only pushes menus whose signature matches the pack
       players have; a changed picture needs a new export. */
    const imageHashCache = new Map();
    function cyrb53(str, seed) {
        let h1 = 0xdeadbeef ^ (seed || 0), h2 = 0x41c6ce57 ^ (seed || 0);
        for (let i = 0; i < str.length; i++) {
            const ch = str.charCodeAt(i);
            h1 = Math.imul(h1 ^ ch, 2654435761);
            h2 = Math.imul(h2 ^ ch, 1597334677);
        }
        h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
        h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
        return (h2 >>> 0).toString(16).padStart(8, '0') + (h1 >>> 0).toString(16).padStart(8, '0');
    }
    function imageHash(im) {
        if (!im || !im.data) return '-';
        const c = imageHashCache.get(im);
        if (c && c.data === im.data) return c.h;
        const h = cyrb53(im.data);
        imageHashCache.set(im, { data: im.data, h });
        return h;
    }
    function packSignature(p, glyphs) {
        const parts = [p.namespace];
        for (const g of glyphs.all()) {
            const t = g.tile ? `${g.tile.x},${g.tile.y},${g.tile.w},${g.tile.h}` : '';
            const pic = g.imageId === '__cursor' ? imageHash(p.cursor.image && p.images[p.cursor.image]) : imageHash(p.images[g.imageId]);
            parts.push(`${g.cp}|${g.imageId}|${g.fullW}x${g.fullH}|${t}|${g.detail || 1}|${g.ascent}|${pic}`);
        }
        return cyrb53(parts.join('\n'));
    }

    /**
     * The project as it is exported: each element carries its group's visibility conditions in front of
     * its own. A copy (the editor's project is not touched); pictures and everything else are shared.
     */
    function exportView(project) {
        let touched = false;
        const menus = project.menus.map(m => {
            if (!Array.isArray(m.groups) || !m.groups.length) return m;
            touched = true;
            const merged = Object.assign({}, m, {
                elements: m.elements.map(e => {
                    const vis = M().effectiveVisibility(m, e);
                    return vis === e.visibility ? e : Object.assign({}, e, { visibility: vis });
                })
            });
            // repeated groups: every copy becomes an element of its own ({i} filled in)
            merged.elements = M().expandRepeats(merged).map(e => {
                if (!e._copyOf && !e._orig) return e;
                const c = Object.assign({}, e);
                delete c._copyOf; delete c._orig; delete c._i; delete c._i0;
                return c;
            });
            return merged;
        });
        return touched ? Object.assign({}, project, { menus }) : project;
    }

    /** Live Sync: the menus + studio.yml only (no pictures drawn, pack version unchanged) */
    function buildLive(project0) {
        const project = exportView(project0);
        assertValid(project);
        const f = pluginFiles(project);
        return { menus: f.menus, studio: f.studio, signature: f.signature };
    }

    /** The Java pack's content (pictures as glyphs + fonts), without pack.mcmeta */
    async function javaPackFiles(p, files) {
        const ns = p.namespace;
        const { glyphs, cursorSrc } = files;
        const out = [];
        const providers = [];
        for (const g of glyphs.all()) {
            let png;
            if (g.imageId === '__cursor') png = await renderPng(cursorSrc ? cursorSrc.data : defaultCursorPng(), g.w, g.h, null, true);
            else {
                const d = g.detail || 1;
                const t = g.tile ? { x: g.tile.x * d, y: g.tile.y * d, w: g.tile.w * d, h: g.tile.h * d } : null;
                png = await renderPng(p.images[g.imageId].data, g.fullW * d, g.fullH * d, t, true);
            }
            out.push({ path: `assets/${ns}/textures/gui/${g.file}.png`, base64: png });
            providers.push({ type: 'bitmap', file: `${ns}:gui/${g.file}.png`, ascent: g.ascent, height: g.h, chars: [String.fromCodePoint(g.cp)] });
        }
        out.push({ path: `assets/${ns}/font/gui.json`, text: JSON.stringify({ providers }, null, 2) + '\n' });
        if (p.menus.some(m => m.elements.some(e => !e.hidden && (M().isPlayer(e) || e.type === 'map')))) {
            // Player Head / Model and Map (Java): one white pixel per row (see SKIN_ROWS) + spaces
            out.push({ path: `assets/${ns}/textures/gui/kz_px.png`, base64: whitePixelPng() });
            const rows = [];
            for (let r = 0; r < SKIN_ROWS; r++) rows.push({ type: 'bitmap', file: `${ns}:gui/kz_px.png`, ascent: 1 - r, height: 1, chars: [String.fromCodePoint(0xE000 + r)] });
            const adv = {};
            Object.entries(SKIN_SPACES).forEach(([ch, a]) => { adv[JSON.parse('"' + ch + '"')] = a; });
            rows.push({ type: 'space', advances: adv });
            out.push({ path: `assets/${ns}/font/${SKIN_FONT}.json`, text: JSON.stringify({ providers: rows }, null, 2) + '\n' });
        }
        if (p.menus.some(m => m.elements.some(e => !e.hidden && e.type === 'map'))) {
            const png = (w, h, draw) => {
                const c = document.createElement('canvas');
                c.width = w; c.height = h;
                draw(c.getContext('2d'));
                return c.toDataURL('image/png').split(',')[1];
            };
            const prov = [];
            MAP_RUNS.forEach((w, i) => {
                out.push({ path: `assets/${ns}/textures/gui/kz_map_${w}.png`, base64: png(w, 1, (g) => { g.fillStyle = '#fff'; g.fillRect(0, 0, w, 1); }) });
                for (let r = 0; r < MAP_ROWS; r++) prov.push({ type: 'bitmap', file: `${ns}:gui/kz_map_${w}.png`, ascent: 1 - r, height: 1, chars: [String.fromCodePoint(0xE000 + i * MAP_ROWS + r)] });
            });
            for (let d = 0; d < 16; d++) {
                out.push({ path: `assets/${ns}/textures/gui/kz_map_arrow_${d}.png`, base64: png(32, 32, (g) => {
                    g.translate(16, 16); g.rotate(d * Math.PI / 8); g.translate(-16, -16);
                    g.beginPath(); g.moveTo(16, 3); g.lineTo(26, 28); g.lineTo(16, 22); g.lineTo(6, 28); g.closePath();
                    g.fillStyle = '#ffffff'; g.fill();
                    g.lineWidth = 2.5; g.lineJoin = 'round'; g.strokeStyle = '#1e1e1e'; g.stroke();
                }) });
                for (let t = 0; t <= MAP_ROWS - MAP_ARROW_H; t++) {
                    prov.push({ type: 'bitmap', file: `${ns}:gui/kz_map_arrow_${d}.png`, ascent: 1 - t, height: MAP_ARROW_H, chars: [String.fromCodePoint(0xE200 + t * 16 + d)] });
                }
            }
            const adv = {};
            Object.entries(MAP_SPACES).forEach(([ch, a]) => { adv[JSON.parse('"' + ch + '"')] = a; });
            prov.push({ type: 'space', advances: adv });
            out.push({ path: `assets/${ns}/font/${MAP_FONT}.json`, text: JSON.stringify({ providers: prov }, null, 2) + '\n' });
        }
        return out;
    }

    /** Live Sync: the Java pack (standalone, with pack.mcmeta) for the menus as they are now — draft pictures */
    async function buildLivePack(project0) {
        const project = exportView(project0);
        assertValid(project);
        const files = pluginFiles(project);
        const content = await javaPackFiles(project, files);
        return { files: [{ path: 'pack.mcmeta', text: packMcmeta(`KaizerCore menus (${project.namespace}) — Live draft`) }].concat(content), signature: files.signature };
    }

    async function build(project, opts) {
        assertValid(project);
        // kept in the project (saved with it)
        if (!project.packUuids || !project.packUuids.header || !project.packUuids.module) project.packUuids = { header: uuid4(), module: uuid4() };
        project.packVersion = (M().int(project.packVersion, 0) || 0) + 1;
        const p = exportView(project);
        const problems = assertValid(p);

        const ns = p.namespace;
        const files = pluginFiles(p);
        const { glyphs, cursorSrc } = files;

        // every GUI set has its own folder (KaizerCore 1.0.9+): its own studio.yml (font, cursor, camera) next to its menus
        const root = [];
        files.menus.forEach(m => root.push({ path: `plugins/KaizerCore/gui/${ns}/menus/${m.id}.yml`, text: m.yml }));
        root.push({ path: `plugins/KaizerCore/gui/${ns}/studio.yml`, text: files.studio });

        /* Java pack */
        const host = PACK_HOSTS[p.settings.packHost] || PACK_HOSTS.itemsadder;
        const javaContent = await javaPackFiles(p, files);
        const mcmeta = { path: 'pack.mcmeta', text: packMcmeta(`KaizerCore menus (${ns})`) };
        const javaPack = (host.mcmeta ? [mcmeta] : []).concat(javaContent);
        // the same pack as one standalone zip (Live Sync: served by the plugin or written into the host folder)
        const javaStandalone = [mcmeta].concat(javaContent);

        /* Bedrock pack */
        const bedrockPack = [];
        // Pre-render and pack PNG icons for custom plugin items, 3D models, and cached vanilla textures
        const customIconEntries = new Map();
        const vanillaIconEntries = new Map();
        let hasDynamicItem = false;
        if (GS.Items) {
            if (GS.CustomAssets) await GS.CustomAssets.ensureLoaded();
            const collectCustom = async (cid) => {
                if (!cid || !GS.CustomAssets || !GS.CustomAssets.isCustomId(cid)) return;
                const canonical = GS.CustomAssets.findItem(cid);
                let iconUrl = GS.CustomAssets.iconUrl(cid);
                if (!iconUrl && canonical && canonical.hasModel && GS.BbModel) {
                    const mod = await GS.CustomAssets.getModel(canonical.id);
                    if (mod) {
                        iconUrl = await GS.BbModel.renderThumbnail(mod, 64);
                        if (iconUrl) canonical.iconDataUrl = iconUrl;
                    }
                }
                const bpath = GS.Items.customBedrockPath(cid);
                if (iconUrl && bpath && !customIconEntries.has(bpath)) {
                    customIconEntries.set(bpath, iconUrl);
                }
            };
            for (const m of p.menus) {
                for (const el of m.elements) {
                    if (el.hidden) continue;
                    if (isDynamicBedrockItem(el)) hasDynamicItem = true;
                    if (el.type === 'item' && !el.bedrockTexture) {
                        const vp = GS.Items.vanillaPackPath(el.item);
                        const vu = vp ? GS.Items.url(el.item) : null;
                        if (vp && vu && !vanillaIconEntries.has(vp)) vanillaIconEntries.set(vp, vu);
                    }
                    const cid = el.type === 'custom_model' ? el.modelId : (el.type === 'item' ? el.item : '');
                    if (!el.bedrockTexture) await collectCustom(cid);
                    if (el.type === 'roulette' && Array.isArray(el.rewards)) {
                        for (const rw of el.rewards) {
                            const rvp = GS.Items.vanillaPackPath(rw.item);
                            const rvu = rvp ? GS.Items.url(rw.item) : null;
                            if (rvp && rvu && !vanillaIconEntries.has(rvp)) vanillaIconEntries.set(rvp, rvu);
                            await collectCustom(rw.item);
                        }
                    }
                    // Also inspect parameterized open:... actions (e.g. open:confirm?item_id=ia:...)
                    for (const act of (el.actions || [])) {
                        const qm = /\?([^#\s]+)/.exec(String(act));
                        if (!qm) continue;
                        for (const pair of qm[1].split('&')) {
                            const eq = pair.indexOf('=');
                            if (eq > 0) await collectCustom(decodeURIComponent(pair.slice(eq + 1).trim()));
                        }
                    }
                }
            }
            if (hasDynamicItem && GS.CustomAssets) {
                for (const it of GS.CustomAssets.list({ kind: 'item' }).slice(0, 250)) {
                    await collectCustom(it.id);
                }
            }
        }
        for (const [bpath, dataUrl] of customIconEntries) {
            bedrockPack.push({ path: `${bpath}.png`, base64: await renderPng(dataUrl, 64, 64) });
        }
        for (const [vpath, dataUrl] of vanillaIconEntries) {
            bedrockPack.push({ path: `${vpath}.png`, base64: await renderPng(dataUrl, 32, 32) });
        }
        const commonNs = `kz_${ns}_common`;
        const texDir = `${ns}_gui`;
        const usedTex = new Set();
        const texOf = (imageId) => { usedTex.add(imageId); return `textures/${texDir}/${imageId}`; };
        const strips = new Map();
        const flipBooks = {};
        const stripOf = (el) => {
            const ids = [el.image].concat(el.frames || []).filter(id => id && p.images[id]);
            if (!el.image || !p.images[el.image] || ids.length < 2) return null;
            const first = p.images[el.image];
            const key = M().slug(`${el.id}_frames`, 'frames');
            if (!strips.has(key)) strips.set(key, { ids, w: first.w, h: first.h });
            const anim = `fb_${key}`;
            flipBooks[anim] = { anim_type: 'flip_book', initial_uv: [0, 0], frame_count: ids.length, frame_step: first.h, fps: M().clamp(M().num(el.fps, 8), 1, 30), looping: true, easing: 'linear' };
            return { texture: `textures/${texDir}/${key}`, uvSize: [first.w, first.h], uv: `@${commonNs}.${anim}` };
        };
        const uiOut = bedrockUiFiles(p, texOf, stripOf, flipBooks);
        bedrockPack.push({
            path: 'manifest.json',
            text: JSON.stringify({
                format_version: 2,
                header: {
                    name: `KaizerCore menus (${ns})`,
                    description: 'Cursor GUI menus — made with KaizerHUD Studio',
                    uuid: p.packUuids.header,
                    version: [1, 0, p.packVersion],
                    min_engine_version: [1, 20, 0]
                },
                modules: [{ type: 'resources', uuid: p.packUuids.module, version: [1, 0, p.packVersion] }]
            }, null, 2) + '\n'
        });
        bedrockPack.push({ path: 'ui/_ui_defs.json', text: uiOut.defsJson });
        if (p.menus.some(m => m.elements.some(e => e.type === 'map' && !e.hidden))) {
            for (const t of mapTextures()) bedrockPack.push(t);
        }
        bedrockPack.push({ path: 'ui/server_form.json', text: uiOut.serverFormJson });
        for (const uf of uiOut.files) bedrockPack.push({ path: uf.path, text: uf.text });
        // Bedrock stretches a picture smoothly to the GUI scale (2-4x), so one kept at its own size came out blurry.
        // It goes out bigger instead (up to 4x, at most 2048 px), with sharp pixels like the Studio canvas; pictures
        // whose element draws them smooth (Detail > 1) stay smooth.
        const smoothIds = new Set();
        p.menus.forEach(m => m.elements.forEach(e => {
            if ((e.detail || 1) > 1) [e.image, e.hoverImage, e.offImage, e.offHoverImage].forEach(id => id && smoothIds.add(id));
        }));
        for (const id of usedTex) {
            const im = p.images[id];
            if (!im) continue;
            bedrockPack.push({ path: `textures/${texDir}/${id}.png`, base64: await sharpPng(im.data, im.w, im.h, smoothIds.has(id)) });
        }
        for (const [key, st] of strips) bedrockPack.push({ path: `textures/${texDir}/${key}.png`, base64: await stripPng(st.ids.map(id => p.images[id].data), st.w, st.h) });

        const packPaths = new Set(bedrockPack.map(f => f.path));
        const bedrockReport = validateBedrockUi(uiOut, { ns, packPaths });
        if (bedrockReport.errors.length) {
            const err = new Error('Bedrock server_form validation failed:\n' + bedrockReport.errors.map(e => '• ' + e.msg).join('\n'));
            err.problems = bedrockReport.issues;
            throw err;
        }

        let javaPackName = `KaizerUI_${ns}_java_pack.zip`;
        if (host.dir) {
            // merged into the pack plugin's folder: the files go to plugins/<plugin>/… in the main zip
            const dir = host.dir(ns);
            javaPack.forEach(f => root.push(Object.assign({}, f, { path: dir + f.path })));
            javaPack.length = 0;
            javaPackName = null;
            if (host.extraFiles) {
                host.extraFiles(ns, p.packVersion).forEach(f => root.push(f));
            }
        }
        const geyserPlatform = (opts && opts.geyserPlatform) || (typeof window !== 'undefined' && window.GeyserPlatforms ? window.GeyserPlatforms.read() : null) || p.settings.geyserPlatform || 'spigot';
        const bedrockPackPath = `${geyserInfo(geyserPlatform).dir}/KaizerUI_${ns}.mcpack`;
        root.push({ path: 'README_KaizerCore.txt', text: readme(p, javaPackName, bedrockPackPath, geyserPlatform) });

        return {
            root, javaPack, bedrockPack, javaPackName, bedrockPackPath, javaStandalone,
            signature: files.signature,
            menuFiles: files.menus,
            studioYml: files.studio,
            hostDir: host.dir ? host.dir(ns) : null,
            hostExtra: host.extraFiles ? host.extraFiles(ns, p.packVersion) : [],
            fileName: `KaizerUI_${ns}.zip`,
            packHost: p.settings.packHost || 'itemsadder',
            warnings: problems.filter(x => x.level !== 'error').concat(bedrockReport.warnings),
            bedrockReport,
            glyphCount: glyphs.all().length,
            namespace: ns,
            formSlot: formSlotOf(p),
            geyserPlatform
        };
    }

    /** Problems that stop several GUI sets from being installed together (same namespace or same form slot) */
    function bundleProblems(projects) {
        const out = [];
        const byNs = new Map(), bySlot = new Map();
        projects.forEach((p, i) => {
            const label = (p.__tabName || `Tab ${i + 1}`);
            const ns = p.namespace, slot = formSlotOf(p);
            if (byNs.has(ns)) out.push({ level: 'error', msg: `"${byNs.get(ns)}" and "${label}" both use the namespace "${ns}": give every GUI set its own namespace (Project settings).` });
            else byNs.set(ns, label);
            if (bySlot.has(slot)) out.push({ level: 'error', msg: `"${bySlot.get(slot)}" and "${label}" both use Bedrock form slot ${slot}: pick another slot in Export.` });
            else bySlot.set(slot, label);
        });
        return out;
    }

    /**
     * Several GUI sets (the open tabs) as ONE export: every set keeps its own plugin folder and Java pictures,
     * and the Bedrock side is a single .mcpack that holds every set (each in its own router slot), so players
     * download one pack and nothing can be layered wrongly. Each project gets its pack version bumped.
     */
    async function buildBundle(projects, opts) {
        if (!Array.isArray(projects) || !projects.length) throw new Error('Nothing to export');
        if (projects.length === 1) return build(projects[0], opts);
        const clash = bundleProblems(projects);
        if (clash.length) {
            const err = new Error(clash.map(e => '• ' + e.msg).join('\n'));
            err.problems = clash;
            throw err;
        }
        const parts = [];
        for (const p of projects) parts.push(await build(p, opts));
        const nss = parts.map(x => x.namespace);
        const geyserPlatform = parts[0].geyserPlatform;
        const label = nss.length <= 3 ? nss.join('+') : `${nss.slice(0, 2).join('+')}+${nss.length - 2}_more`;
        const bedrockPackPath = `${geyserInfo(geyserPlatform).dir}/KaizerUI_${label}.mcpack`;

        /* plugin folders + Java pictures in pack-plugin folders: every set as it is */
        const root = [];
        parts.forEach(x => x.root.forEach(f => { if (f.path !== 'README_KaizerCore.txt') root.push(f); }));

        /* Java pack for the "Separate .zip" host: one zip with every namespace's assets */
        const seenJava = new Set();
        const javaPack = [];
        parts.forEach(x => x.javaPack.forEach(f => {
            if (seenJava.has(f.path)) return;
            seenJava.add(f.path);
            javaPack.push(f.path === 'pack.mcmeta' ? { path: f.path, text: packMcmeta(`KaizerCore menus (${nss.join(', ')})`) } : f);
        }));
        const javaPackName = javaPack.length ? `KaizerUI_${label}_java_pack.zip` : null;
        const javaStandalone = [];
        const seenSa = new Set();
        parts.forEach(x => x.javaStandalone.forEach(f => {
            if (seenSa.has(f.path)) return;
            seenSa.add(f.path);
            javaStandalone.push(f);
        }));

        /* Bedrock: one pack, the routers merged (every set fills its own slot) */
        const skip = new Set(['manifest.json', 'ui/_ui_defs.json', 'ui/server_form.json']);
        const bedrockPack = [];
        const seenBr = new Set();
        let serverForm = null;
        const defs = [];
        for (const x of parts) {
            for (const f of x.bedrockPack) {
                if (f.path === 'ui/server_form.json') {
                    const doc = JSON.parse(f.text);
                    if (!serverForm) serverForm = doc;
                    else Object.keys(doc).forEach(k => {
                        if (doc[k] && Array.isArray(doc[k].controls) && !(serverForm[k] && Array.isArray(serverForm[k].controls))) serverForm[k] = doc[k];
                    });
                    continue;
                }
                if (f.path === 'ui/_ui_defs.json') {
                    JSON.parse(f.text).ui_defs.forEach(d => { if (!defs.includes(d)) defs.push(d); });
                    continue;
                }
                if (skip.has(f.path) || seenBr.has(f.path)) continue;
                seenBr.add(f.path);
                bedrockPack.push(f);
            }
        }
        const version = Math.max(...projects.map(p => M().int(p.packVersion, 1) || 1));
        const idSeed = 'kaizerui-gui-bundle:' + nss.slice().sort().join(',');
        const uuidFrom = (s) => {
            const h = cyrb53(s, 1) + cyrb53(s, 2);
            return `${h.slice(0, 8)}-${h.slice(8, 12)}-4${h.slice(13, 16)}-a${h.slice(17, 20)}-${h.slice(20, 32)}`;
        };
        bedrockPack.unshift({
            path: 'manifest.json',
            text: JSON.stringify({
                format_version: 2,
                header: {
                    name: `KaizerCore menus (${nss.join(', ')})`,
                    description: 'Cursor GUI menus — made with KaizerHUD Studio',
                    uuid: uuidFrom(idSeed + ':header'),
                    version: [1, 0, version],
                    min_engine_version: [1, 20, 0]
                },
                modules: [{ type: 'resources', uuid: uuidFrom(idSeed + ':module'), version: [1, 0, version] }]
            }, null, 2) + '\n'
        });
        const defsJson = JSON.stringify({ ui_defs: defs }, null, 2) + '\n';
        const serverFormJson = JSON.stringify(serverForm, null, 2) + '\n';
        bedrockPack.push({ path: 'ui/_ui_defs.json', text: defsJson });
        bedrockPack.push({ path: 'ui/server_form.json', text: serverFormJson });
        const uiFiles = bedrockPack.filter(f => f.path.startsWith('ui/') && f.path !== 'ui/_ui_defs.json' && f.path !== 'ui/server_form.json');
        const bedrockReport = validateBedrockUi({ defsJson, serverFormJson, files: uiFiles }, { ns: nss[0], packPaths: new Set(bedrockPack.map(f => f.path)) });
        if (bedrockReport.errors.length) {
            const err = new Error('Bedrock server_form validation failed:\n' + bedrockReport.errors.map(e => '• ' + e.msg).join('\n'));
            err.problems = bedrockReport.issues;
            throw err;
        }

        const readmes = projects.map(p => readme(p, javaPackName, bedrockPackPath, geyserPlatform));
        root.push({
            path: 'README_KaizerCore.txt',
            text: `KaizerCore — ${projects.length} GUI sets in one export (${nss.join(', ')})
==============================================

Every set has its own folder plugins/KaizerCore/gui/<namespace>/ and its own Java pictures.
Bedrock players get ONE pack with every set: ${bedrockPackPath}
If you installed one of these sets before as its own .mcpack (KaizerUI_<namespace>.mcpack),
delete that file from the Geyser packs folder — this pack replaces it.

` + readmes.join('\n\n==============================================\n\n')
        });
        return {
            root, javaPack, bedrockPack, javaPackName, bedrockPackPath, javaStandalone,
            fileName: `KaizerUI_${label}.zip`,
            packHost: parts[0].packHost,
            warnings: parts.reduce((a, x) => a.concat(x.warnings.map(w => Object.assign({}, w, { msg: `[${x.namespace}] ${w.msg}` }))), []).concat(bedrockReport.warnings),
            bedrockReport,
            glyphCount: parts.reduce((n, x) => n + x.glyphCount, 0),
            namespaces: nss,
            parts
        };
    }

    GS.Export = { PACK_HOSTS, GUI_FORM_SLOTS, formSlotOf, guiFormBranch, bundleProblems, buildBundle, buildLive, buildLivePack, bedrockScale, BEDROCK_MAX_W, BEDROCK_MAX_H, build, bedrockMarker, slotMarker, bedrockSlots, hexToRgb, defaultCursorPng, menuYaml, bedrockUiFiles, serverFormJson, sharedFormRouter, validateBedrockUi, inspectBedrockUi, bedrockMotion, mapTextures };
})();
