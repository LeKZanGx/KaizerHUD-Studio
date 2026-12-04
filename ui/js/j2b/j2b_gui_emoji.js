/* ========================================
   KaizerHUD Studio — J2B Chest GUI Positioner & Emoji / Bitmap Font Manager
   - Visual Chest GUI overlay editor (9/18/27/36/45/54 slots, drag & arrow-key positioning,
     live slot grid overlay, auto-detect large font GUI images, live ui/chest_screen.json)
   - Emoji & Bitmap Font Manager (search, 1-click copy Unicode char, include/exclude,
     add/replace PNG at any BMP hex, promote glyph -> Chest GUI, 16x16 glyph_XX.png viewer)
   ======================================== */
(function () {
    'use strict';

    const $ = (s, r) => (r || document).querySelector(s);
    const $$ = (s, r) => Array.from((r || document).querySelectorAll(s));
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

    // Exact pixel coordinates measured from ui/img/chest/generic_5..54.png:
    // Top chest slots start at y = 21 (+18/row), player inventory at invY (+18/row), hotbar at invY + 57
    const CHEST_DIMS = {
        5:  { w: 176, h: 130, rows: 1, topY: 21, invY: 50, hotbarY: 107 },
        9:  { w: 176, h: 130, rows: 1, topY: 21, invY: 50, hotbarY: 107 },
        18: { w: 176, h: 148, rows: 2, topY: 21, invY: 68, hotbarY: 125 },
        27: { w: 176, h: 166, rows: 3, topY: 21, invY: 86, hotbarY: 143 },
        36: { w: 176, h: 184, rows: 4, topY: 21, invY: 104, hotbarY: 161 },
        45: { w: 176, h: 202, rows: 5, topY: 21, invY: 122, hotbarY: 179 },
        54: { w: 176, h: 220, rows: 6, topY: 21, invY: 140, hotbarY: 197 },
    };

    let invokeFn = null;
    let toastFn = () => {};
    let autoSaveTimer = null;
    let emojiSyncTimer = null;
    let emojiSyncInFlight = false;
    const pendingEmojiUpdates = new Map(); // codepoint -> boolean
    const scratchCanvas = document.createElement('canvas');
    const scratchCtx = scratchCanvas.getContext('2d', { willReadFrequently: true });

    function setSyncPill(sel, text, kind) {
        const el = $(sel);
        if (!el) return;
        el.textContent = text;
        el.className = 'j2b-sync-pill' + (kind ? ' ' + kind : '');
    }

    function scheduleAutoSave() {
        setSyncPill('#cgui-sync-status', 'Syncing…', 'busy');
        if (autoSaveTimer) clearTimeout(autoSaveTimer);
        autoSaveTimer = setTimeout(() => {
            autoSaveTimer = null;
            saveChestGuisSilent(false);
        }, 180);
    }

    const state = {
        glyphs: [],
        sheets: [],
        chestGuis: [],
        selectedGuiIdx: -1,
        zoom: 2.0,
        panX: 0,
        panY: 0,
        spaceDown: false,
        dragMode: null, // 'gui' | 'pan'
        dragStartX: 0,
        dragStartY: 0,
        dragOrigOX: 0,
        dragOrigOY: 0,
        dragOrigPanX: 0,
        dragOrigPanY: 0,
    };

    /* ══════════════ Crisp Minecraft Chest Reference Layer ══════════════ */

    function drawChestBlueprint(slots) {
        const key = CHEST_DIMS[slots] ? slots : 54;
        const cfg = CHEST_DIMS[key];
        const bg = $('#cgui-chest-bg');
        const grid = $('#cgui-slot-grid');
        const vp = $('#cgui-viewport');
        if (!bg || !grid || !vp) return;

        vp.style.width = `${cfg.w}px`;
        vp.style.height = `${cfg.h}px`;
        const bgSrc = `img/chest/generic_${key}.png`;
        const gridSrc = `img/chest/i_${key}.png`;
        if (bg.getAttribute('src') !== bgSrc) bg.setAttribute('src', bgSrc);
        if (grid.getAttribute('src') !== gridSrc) grid.setAttribute('src', gridSrc);
    }

    function applyViewportTransform() {
        const vp = $('#cgui-viewport');
        if (vp) vp.style.transform = `translate(${state.panX}px, ${state.panY}px) scale(${state.zoom})`;
        const zl = $('#cgui-zoom-label');
        if (zl) zl.textContent = `${Math.round(state.zoom * 100)}%`;
        const grid = $('#cgui-slot-grid');
        if (grid) grid.style.opacity = $('#cgui-grid-alpha').value;
        const img = $('#cgui-overlay-img');
        const entry = state.chestGuis[state.selectedGuiIdx];
        if (!img || !entry) {
            if (img) img.hidden = true;
            return;
        }
        img.hidden = false;
        if (img.src !== entry.imageDataUrl) img.src = entry.imageDataUrl;
        img.style.left = `calc(50% + ${entry.offsetX}px)`;
        img.style.top = `calc(50% + ${entry.offsetY}px)`;
        img.style.width = `${entry.width}px`;
        img.style.height = `${entry.height}px`;
        img.style.opacity = String(Math.min(entry.alpha, Number($('#cgui-preview-alpha').value) || 1));
    }

    function setZoom(nextZoom, pivotX, pivotY) {
        const clamped = Math.max(0.35, Math.min(6.0, nextZoom));
        if (pivotX !== undefined && pivotY !== undefined) {
            const ratio = clamped / state.zoom;
            state.panX = pivotX - ratio * (pivotX - state.panX);
            state.panY = pivotY - ratio * (pivotY - state.panY);
        }
        state.zoom = clamped;
        applyViewportTransform();
    }

    function fitPreviewViewport() {
        const wrap = $('#cgui-canvas-wrap');
        const slots = Number($('#cgui-slots').value) || 54;
        const cfg = CHEST_DIMS[slots] || CHEST_DIMS[54];
        if (wrap && wrap.clientWidth > 0 && wrap.clientHeight > 0) {
            const fit = Math.min((wrap.clientWidth - 40) / cfg.w, (wrap.clientHeight - 40) / cfg.h);
            state.zoom = Math.max(0.5, Math.min(4.0, Math.round(fit * 20) / 20));
        } else {
            state.zoom = 2.0;
        }
        state.panX = 0;
        state.panY = 0;
        applyViewportTransform();
    }

    /* ══════════════ Chest GUI List & Form Sync ══════════════ */

    function findGlyphForEntry(entry) {
        if (!entry) return null;
        return state.glyphs.find(g => g.ch === entry.symbol || (entry.hex && g.hex === entry.hex)) || null;
    }

    function formatCfgBadge(g) {
        if (!g || (g.configShiftX == null && g.configSlots == null)) return '';
        const parts = [];
        if (g.configShiftX != null) parts.push(`x${g.configShiftX >= 0 ? '+' : ''}${g.configShiftX}`);
        if (g.configSlots != null) parts.push(`${g.configSlots}s`);
        const tip = g.configSource ? ` title="${esc(g.configSource)}"` : '';
        return `<span class="cgui-cfg-pill"${tip}>CFG ${esc(parts.join(' '))}</span>`;
    }

    function renderChestGuiList() {
        $('#tab-count-gui').textContent = state.chestGuis.length;
        const matchedCfgCount = state.glyphs.filter(g => g.configShiftX != null || g.configSlots != null).length;
        const cfgStatus = $('#cgui-cfg-status');
        if (cfgStatus) {
            cfgStatus.textContent = `${matchedCfgCount} matched`;
            cfgStatus.classList.toggle('has-cfg', matchedCfgCount > 0);
        }

        const list = $('#cgui-list');
        if (!state.chestGuis.length) {
            list.innerHTML = '<div class="j2b-muted" style="padding:8px">No Chest GUIs configured yet. Click "+ Pack GUIs" or "+ PNG".</div>';
        } else {
            list.innerHTML = state.chestGuis.map((g, i) => {
                const gl = findGlyphForEntry(g);
                return `
                <div class="cgui-item ${i === state.selectedGuiIdx ? 'active' : ''}" data-gidx="${i}">
                    <img src="${g.imageDataUrl}" alt="" />
                    <div class="cgui-item-info">
                        <strong>${esc(g.name || g.id)}${formatCfgBadge(gl)}</strong>
                        <span>${esc(g.hex || g.symbol)} · ${g.slots} slots · [${g.offsetX}, ${g.offsetY}]</span>
                    </div>
                    <button class="src-rm" data-gdel="${i}" title="Remove">&times;</button>
                </div>
            `;
            }).join('');
        }

        // Detected candidates from scanned font glyphs (green border + "GUI" badge when already configured above)
        const candQuery = (($('#cgui-cand-search') && $('#cgui-cand-search').value) || '').trim().toLowerCase();
        const allCands = state.glyphs.filter(g => g.isGuiCandidate);
        const cands = candQuery
            ? allCands.filter(g => `${g.name} ${g.hex} ${g.configSource || ''}`.toLowerCase().includes(candQuery))
            : allCands;
        $('#cgui-cand-count').textContent = allCands.length;
        const candEl = $('#cgui-candidates');
        if (!cands.length) {
            candEl.innerHTML = `<div class="j2b-muted" style="padding:6px">${allCands.length ? 'No matching GUI glyphs.' : 'No large GUI font glyphs detected in pack.'}</div>`;
        } else {
            candEl.innerHTML = cands.map(g => {
                const cfgIdx = state.chestGuis.findIndex(e => e.symbol === g.ch || (g.hex && e.hex === g.hex));
                const isCfg = cfgIdx >= 0;
                const isAct = isCfg && cfgIdx === state.selectedGuiIdx;
                const cls = `cgui-cand${isCfg ? ' is-configured' : ''}${isAct ? ' active' : ''}`;
                const donePill = isCfg ? '<span class="cgui-done-pill">GUI ✓</span>' : '';
                const tip = isCfg
                    ? 'Configured as Chest GUI — click to select & edit'
                    : (g.configSource ? `Matched config: ${esc(g.configSource)} — click to add` : 'Click to add to Configured GUIs');
                return `
                <div class="${cls}" data-cand-cp="${g.codepoint}" title="${tip}">
                    <img src="${g.dataUrl}" alt="" />
                    <div class="cgui-cand-meta">
                        <span>${esc(g.name)}${donePill}${formatCfgBadge(g)}</span>
                        <code>${esc(g.hex)} (${g.width}×${g.height})</code>
                    </div>
                </div>
            `;
            }).join('');
        }
    }

    function selectGui(idx) {
        state.selectedGuiIdx = idx;
        const entry = state.chestGuis[idx];
        renderChestGuiList();
        if (!entry) {
            drawChestBlueprint(Number($('#cgui-slots').value) || 54);
            applyViewportTransform();
            return;
        }
        $('#cgui-slots').value = String(entry.slots || 54);
        $('#cgui-name').value = entry.name || entry.id;
        $('#cgui-symbol').value = entry.symbol || '';
        $('#cgui-ox').value = entry.offsetX;
        $('#cgui-oy').value = entry.offsetY;
        $('#cgui-w').value = entry.width;
        $('#cgui-h').value = entry.height;
        $('#cgui-layer').value = entry.layer;
        $('#cgui-alpha').value = entry.alpha;
        $('#cgui-strip').checked = entry.stripFromTitle !== false;
        drawChestBlueprint(entry.slots || 54);
        applyViewportTransform();
    }

    /* ══════════════ 3-Layer Auto-Align Engine (Frame + Ascent + 18x18 Slot Snap) ══════════════ */

    function loadImgAsync(src) {
        return new Promise((resolve) => {
            const img = new Image();
            img.onload = () => resolve(img);
            img.onerror = () => resolve(null);
            img.src = src;
        });
    }

    /**
     * Analyze a Chest GUI PNG to compute exact Bedrock [offsetX, offsetY, width, height]:
     * 1. Scales HD textures cleanly using Java `providerHeight` when available.
     * 2. Uses longest contiguous opaque horizontal run per row -> ignores stray 1x1 corner anchor pixels!
     * 3. Detects Main Container Frame (ignoring protruding narrow title headers like "QUEST BOARD", "JOBS MENU").
     * 4. Distinguishes Full GUI (Chest + Player Inventory/Hotbar) vs Chest-Only GUI (Top Half only)!
     * 5. Runs exact 18x18 Minecraft slot-bevel correlation snap using measured generic_*.png coordinates (topY=21).
     */
    async function autoAlignEntry(entry, mode) {
        const img = await loadImgAsync(entry.imageDataUrl);
        if (!img || !img.naturalWidth || !img.naturalHeight) return false;

        const nw = img.naturalWidth;
        const nh = img.naturalHeight;

        const glyph = state.glyphs.find(g => g.ch === entry.symbol || (entry.hex && g.hex === entry.hex));
        let renderW = nw;
        let renderH = nh;
        if (glyph && glyph.providerHeight >= 40 && glyph.providerHeight <= 512) {
            renderH = Math.round(glyph.providerHeight);
            renderW = Math.max(1, Math.round(nw * (renderH / nh)));
        } else if (nw > 320 || nh > 320) {
            const div = nw >= 512 || nh >= 512 ? 2 : 1;
            renderW = Math.round(nw / div);
            renderH = Math.round(nh / div);
        }

        scratchCanvas.width = renderW;
        scratchCanvas.height = renderH;
        scratchCtx.clearRect(0, 0, renderW, renderH);
        scratchCtx.imageSmoothingEnabled = false;
        scratchCtx.drawImage(img, 0, 0, renderW, renderH);
        const rgba = scratchCtx.getImageData(0, 0, renderW, renderH).data;

        // Pass 1: Per-row longest contiguous opaque horizontal span (eliminates stray 1x1 corner anchor pixels!)
        const rowLeft = new Int32Array(renderH).fill(-1);
        const rowRight = new Int32Array(renderH).fill(-1);
        const rowSpan = new Int32Array(renderH).fill(0);
        let maxSpan = 0;
        let visMinY = renderH, visMaxY = -1;

        for (let y = 0; y < renderH; y++) {
            let curStart = -1, curEnd = -1, gap = 0;
            let bestS = -1, bestE = -1, bestLen = 0;
            for (let x = 0; x < renderW; x++) {
                const opaque = rgba[(y * renderW + x) * 4 + 3] > 24;
                if (opaque) {
                    if (curStart < 0) curStart = x;
                    curEnd = x;
                    gap = 0;
                } else if (curStart >= 0) {
                    gap++;
                    // Allow small internal transparent gaps (<= 14px) inside a GUI panel, split on wide gaps
                    if (gap > 14) {
                        const len = curEnd - curStart + 1;
                        if (len > bestLen) { bestLen = len; bestS = curStart; bestE = curEnd; }
                        curStart = -1;
                        curEnd = -1;
                        gap = 0;
                    }
                }
            }
            if (curStart >= 0) {
                const len = curEnd - curStart + 1;
                if (len > bestLen) { bestLen = len; bestS = curStart; bestE = curEnd; }
            }
            // Ignore tiny isolated noise/anchor dots (< 24px wide)
            if (bestLen >= 24) {
                rowLeft[y] = bestS;
                rowRight[y] = bestE;
                rowSpan[y] = bestLen;
                if (bestLen > maxSpan) maxSpan = bestLen;
                if (y < visMinY) visMinY = y;
                if (y > visMaxY) visMaxY = y;
            }
        }
        if (maxSpan < 24 || visMaxY < visMinY) return false;

        // Pass 2: Main Container Frame detection (rows >= 86% of max panel width, ignoring narrow protruding title bars!)
        let frameMinY = visMinY, frameMaxY = visMaxY;
        let sumLeft = 0, sumRight = 0, frameRows = 0;
        let visMinX = renderW, visMaxX = -1;
        const wideThresh = Math.max(100, Math.round(maxSpan * 0.86));
        for (let y = visMinY; y <= visMaxY; y++) {
            if (rowSpan[y] >= 24) {
                if (rowLeft[y] < visMinX) visMinX = rowLeft[y];
                if (rowRight[y] > visMaxX) visMaxX = rowRight[y];
            }
            if (rowSpan[y] >= wideThresh) {
                if (frameRows === 0) frameMinY = y;
                frameMaxY = y;
                sumLeft += rowLeft[y];
                sumRight += rowRight[y];
                frameRows++;
            }
        }
        // Handle split multi-column GUIs (e.g. two side-by-side cards with a center gap) where <16 rows span full width
        let frameLeft, frameRight;
        if (frameRows >= 16) {
            frameLeft = sumLeft / frameRows;
            frameRight = sumRight / frameRows;
        } else {
            frameMinY = visMinY;
            frameMaxY = visMaxY;
            frameLeft = visMinX < renderW ? visMinX : rowLeft[visMinY];
            frameRight = visMaxX >= 0 ? visMaxX : rowRight[visMinY];
        }
        const frameCenterX = (frameLeft + frameRight + 1) * 0.5;
        const frameH = frameMaxY - frameMinY + 1;

        // Pass 3: Detect whether the GUI includes the Player Inventory + Hotbar (bottom 84px) or is Chest-Only!
        const hasPlayerInv = detectBottomPlayerInventory(rgba, renderW, renderH, frameLeft, frameMaxY, frameH);

        // Pass 4: Auto-detect `slots` (plugin menu config YAML takes top priority, then visual frame height)
        const allowAutoRows = !$('#cgui-auto-rows') || $('#cgui-auto-rows').checked;
        let slots = entry.slots || 54;
        if (glyph && glyph.configSlots && (allowAutoRows || mode === 'config')) {
            slots = glyph.configSlots;
        } else if (allowAutoRows) {
            if (hasPlayerInv) {
                // Full GUI (Chest + Player Inventory): match total frame height to generic_9..54 height (130..220)
                let bestSlots = slots;
                let bestDiff = 999;
                for (const sKey of [9, 18, 27, 36, 45, 54]) {
                    const diff = Math.abs(frameH - CHEST_DIMS[sKey].h);
                    if (diff < bestDiff) { bestDiff = diff; bestSlots = sKey; }
                }
                if (bestDiff <= 14) slots = bestSlots;
            } else {
                // Chest-Only GUI (Top Half only, no player inventory):
                // Top chest section height for R rows is approx (21 + R*18 + 7) = 28 + R*18 (46, 64, 82, 100, 118, 136px)
                const estRows = Math.max(1, Math.min(6, Math.round((frameH - 26) / 18)));
                slots = estRows * 9;
            }
        }
        const cfg = CHEST_DIMS[slots] || CHEST_DIMS[54];

        // Pass 5: Exact Java -> Bedrock position (default 'config' mode):
        //   Java title origin = (8, 6), slot (0,0) = (7, 17), glyph top = 13 - ascent
        //   Bedrock generic_*.png slot (0,0) = (7, 21) (+4px vs Java) -> imgTop = 17 - ascent, imgLeft = 8 + shift_x
        const hasCfgX = !!(glyph && glyph.configShiftX != null);
        let ox = hasCfgX
            ? Math.round((8 + glyph.configShiftX) + renderW * 0.5 - 88)
            : Math.round(renderW * 0.5 - frameCenterX);

        let oy;
        let usedAscentY = false;
        if (glyph && Number.isFinite(glyph.providerAscent)) {
            const yTop = 17 - glyph.providerAscent;
            const drawnFrameTop = yTop + frameMinY;
            const drawnFrameBottom = yTop + frameMaxY + 1;
            // Verify that font.json ascent actually places the main 176px frame on the chest
            // (some packs ship top-aligned 256x256 PNGs with ascent=131 which would float at y=-114!)
            const topOk = drawnFrameTop >= -34 && drawnFrameTop <= 26;
            const botOk = hasPlayerInv
                ? Math.abs(drawnFrameBottom - cfg.h) <= 22
                : drawnFrameBottom >= 42;
            if (topOk && botOk) {
                oy = Math.round(yTop + renderH * 0.5 - cfg.h * 0.5);
                usedAscentY = true;
            }
        }
        if (!usedAscentY) {
            if (hasPlayerInv) {
                const imgTop = cfg.h - (frameMaxY + 1);
                oy = Math.round(imgTop + renderH * 0.5 - cfg.h * 0.5);
            } else {
                oy = Math.round(renderH * 0.5 - frameMinY - cfg.h * 0.5);
            }
        }

        // Pass 6: Optional 18x18 Slot-Bevel Micro-Snap (only when explicitly requested via 'snap' or for raw PNGs without font.json)
        if (mode === 'snap' || !glyph) {
            const searchX = hasCfgX ? 3 : (hasPlayerInv ? 8 : 10);
            const searchY = usedAscentY ? 4 : (hasPlayerInv ? 8 : 14);
            const snap = microSnapToSlotGrid(rgba, renderW, renderH, ox, oy, cfg, hasPlayerInv, searchX, searchY);
            ox = snap.ox;
            oy = snap.oy;
        }

        entry.slots = slots;
        entry.width = renderW;
        entry.height = renderH;
        entry.offsetX = ox;
        entry.offsetY = oy;
        return true;
    }

    function pixelLum(rgba, rw, rh, x, y) {
        if (x < 0 || y < 0 || x >= rw || y >= rh) return -1;
        const i = (y * rw + x) * 4;
        if (rgba[i + 3] < 40) return -1;
        return rgba[i] * 0.3 + rgba[i + 1] * 0.59 + rgba[i + 2] * 0.11;
    }

    /**
     * Check if the bottom ~84px of the main frame draws the 9-wide Minecraft player inventory + hotbar.
     * In every standard Minecraft chest GUI (130..220px), the hotbar sits ~23px above the bottom edge
     * and the 3x9 player inventory sits ~80px above the bottom edge.
     */
    function detectBottomPlayerInventory(rgba, rw, rh, frameLeft, frameMaxY, frameH) {
        if (frameH < 120) return false;
        const baseX = Math.round(frameLeft) + 7;
        // Expected bottom-relative Y rows of the 3x9 inventory + 1x9 hotbar (measured from generic_*.png)
        const relYs = [frameMaxY - 79, frameMaxY - 61, frameMaxY - 43, frameMaxY - 22];
        let matchedRows = 0;

        for (const targetY of relYs) {
            let bestRowHits = 0;
            for (let dy = -4; dy <= 4; dy++) {
                const sy = targetY + dy;
                if (sy < 1 || sy + 17 >= rh) continue;
                let colHits = 0;
                for (let c = 0; c < 9; c++) {
                    const sx = baseX + c * 18;
                    if (sx < 1 || sx + 17 >= rw) continue;
                    const tl = pixelLum(rgba, rw, rh, sx, sy);
                    const top = pixelLum(rgba, rw, rh, sx + 8, sy);
                    const mid = pixelLum(rgba, rw, rh, sx + 8, sy + 8);
                    const bot = pixelLum(rgba, rw, rh, sx + 8, sy + 17);
                    const br = pixelLum(rgba, rw, rh, sx + 17, sy + 17);
                    if (tl < 0 || mid < 0 || br < 0) continue;
                    if (top < mid - 12 && bot > mid + 12 && tl < br - 20) colHits++;
                }
                if (colHits > bestRowHits) bestRowHits = colHits;
            }
            if (bestRowHits >= 6) matchedRows++;
        }
        return matchedRows >= 3;
    }

    function microSnapToSlotGrid(rgba, rw, rh, baseOx, baseOy, cfg, hasPlayerInv, searchXArg, searchYArg) {
        const slotXs = [];
        for (let c = 0; c < 9; c++) slotXs.push(7 + c * 18);

        const slotYs = [];
        for (let r = 0; r < cfg.rows; r++) slotYs.push(cfg.topY + r * 18);
        if (hasPlayerInv) {
            for (let r = 0; r < 3; r++) slotYs.push(cfg.invY + r * 18);
            slotYs.push(cfg.hotbarY);
        }

        const searchX = searchXArg != null ? searchXArg : (hasPlayerInv ? 8 : 12);
        const searchY = searchYArg != null ? searchYArg : (hasPlayerInv ? 8 : 16);
        let bestScore = -1;
        let baseScore = 0;
        let bestOx = baseOx;
        let bestOy = baseOy;

        for (let dy = -searchY; dy <= searchY; dy++) {
            for (let dx = -searchX; dx <= searchX; dx++) {
                const ox = baseOx + dx;
                const oy = baseOy + dy;
                const imgLeft = Math.round(cfg.w * 0.5 + ox - rw * 0.5);
                const imgTop = Math.round(cfg.h * 0.5 + oy - rh * 0.5);
                let score = 0;
                let hits = 0;

                for (let yi = 0; yi < slotYs.length; yi++) {
                    const sy = slotYs[yi] - imgTop;
                    if (sy < 1 || sy + 17 >= rh) continue;
                    for (let xi = 0; xi < slotXs.length; xi++) {
                        const sx = slotXs[xi] - imgLeft;
                        if (sx < 1 || sx + 17 >= rw) continue;
                        const tl = pixelLum(rgba, rw, rh, sx, sy);
                        const mid = pixelLum(rgba, rw, rh, sx + 8, sy + 8);
                        const br = pixelLum(rgba, rw, rh, sx + 17, sy + 17);
                        const topEdge = pixelLum(rgba, rw, rh, sx + 8, sy);
                        const botEdge = pixelLum(rgba, rw, rh, sx + 8, sy + 17);
                        const leftEdge = pixelLum(rgba, rw, rh, sx, sy + 8);
                        const rightEdge = pixelLum(rgba, rw, rh, sx + 17, sy + 8);
                        if (tl < 0 || mid < 0 || br < 0 || topEdge < 0 || botEdge < 0) continue;
                        // Match either classic MC bevel slot (dark top/left, bright bottom/right)
                        // OR modern flat bordered slot (dark or light outline surrounding uniform interior)
                        const mcBevel = topEdge < mid - 12 && botEdge > mid + 12 && tl < br - 20;
                        const flatBorder =
                            Math.abs(topEdge - botEdge) < 25 &&
                            Math.abs(leftEdge - rightEdge) < 25 &&
                            Math.abs(topEdge - mid) > 18 &&
                            Math.abs(leftEdge - mid) > 18;
                        if (mcBevel) {
                            score += 14;
                            hits++;
                        } else if (flatBorder) {
                            score += 8;
                            hits++;
                        }
                    }
                }
                const finalScore = score - (Math.abs(dx) + Math.abs(dy)) * 0.08;
                if (dx === 0 && dy === 0) baseScore = finalScore;
                if (hits >= 3 && finalScore > bestScore) {
                    bestScore = finalScore;
                    bestOx = ox;
                    bestOy = oy;
                }
            }
        }

        if (bestScore > baseScore + 10) {
            return { ox: bestOx, oy: bestOy };
        }
        return { ox: baseOx, oy: baseOy };
    }

    async function addGlyphAsChestGui(g) {
        const existsIdx = state.chestGuis.findIndex(e => e.symbol === g.ch);
        if (existsIdx >= 0) {
            selectGui(existsIdx);
            return;
        }
        const entry = {
            id: g.name || `gui_${g.codepoint.toString(16)}`,
            name: g.name || g.hex,
            symbol: g.ch,
            hex: g.hex,
            slots: g.configSlots || Number($('#cgui-slots').value) || 54,
            offsetX: 0,
            offsetY: 0,
            width: Math.min(512, g.width || 176),
            height: Math.min(512, g.height || 220),
            layer: 12,
            alpha: 1.0,
            stripFromTitle: true,
            imageDataUrl: g.dataUrl,
        };
        await autoAlignEntry(entry, 'config');
        state.chestGuis.push(entry);
        g.includeAsEmoji = false;
        selectGui(state.chestGuis.length - 1);
        saveChestGuisSilent(false);
    }

    async function importDetectedPackGuis(silent) {
        const cands = state.glyphs.filter(g => g.isGuiCandidate);
        if (!cands.length) {
            if (!silent) toastFn('No large GUI font glyphs detected in the scanned pack', 'error');
            return 0;
        }
        let added = 0;
        for (let i = 0; i < cands.length; i++) {
            const g = cands[i];
            // Skip invisible negative-space splitters (e.g. ascent=-5000 / height<=0 / space_split)
            if (g.providerHeight <= 0 || g.providerAscent <= -500 || /space_split/i.test(g.name || '')) {
                continue;
            }
            if (!state.chestGuis.some(e => e.symbol === g.ch)) {
                const entry = {
                    id: g.name || `gui_${g.codepoint.toString(16)}`,
                    name: g.name || g.hex,
                    symbol: g.ch,
                    hex: g.hex,
                    slots: g.configSlots || 54,
                    offsetX: 0,
                    offsetY: 0,
                    width: Math.min(512, g.width || 176),
                    height: Math.min(512, g.height || 220),
                    layer: 12,
                    alpha: 1.0,
                    stripFromTitle: true,
                    imageDataUrl: g.dataUrl,
                };
                const aligned = await autoAlignEntry(entry, 'config');
                if (!aligned) continue;
                state.chestGuis.push(entry);
                g.includeAsEmoji = false;
                added++;
                if (added % 24 === 0) {
                    await new Promise(r => setTimeout(r, 0));
                }
            }
        }
        if (state.chestGuis.length && (state.selectedGuiIdx < 0 || state.selectedGuiIdx >= state.chestGuis.length)) {
            state.selectedGuiIdx = 0;
        }
        selectGui(state.selectedGuiIdx);
        renderEmojiGrid();
        await saveChestGuisSilent(!silent);
        if (!silent) toastFn(`Imported & auto-positioned ${added} Chest GUI(s) from pack`, 'ok');
        return added;
    }

    async function saveChestGuisSilent(showToast) {
        if (!invokeFn) return;
        setSyncPill('#cgui-sync-status', 'Syncing…', 'busy');
        try {
            const res = await invokeFn('j2b_save_chest_guis', { entries: state.chestGuis });
            if (res && res.chestScreenJson) {
                $('#cgui-json-preview').textContent = res.chestScreenJson;
            }
            if (res && Array.isArray(res.sheets)) {
                state.sheets = res.sheets;
                renderGlyphSheets();
            }
            if (res && typeof res.glyphCount === 'number' && $('#st-fonts')) {
                $('#st-fonts').textContent = res.glyphCount;
            }
            setSyncPill('#cgui-sync-status', 'Auto-synced ✓', 'ok');
            if (showToast) toastFn(`Auto-synced ${state.chestGuis.length} Chest GUI(s)`, 'ok');
        } catch (err) {
            setSyncPill('#cgui-sync-status', 'Sync error', 'err');
            if (showToast) toastFn(`Failed to sync Chest GUIs: ${err}`, 'error');
        }
    }

    function syncFormToSelected(ev) {
        const slots = Number($('#cgui-slots').value) || 54;
        drawChestBlueprint(slots);
        const entry = state.chestGuis[state.selectedGuiIdx];
        if (!entry) {
            applyViewportTransform();
            return;
        }
        const prevSlots = entry.slots || 54;
        const name = ($('#cgui-name').value || '').trim() || 'custom_gui';
        entry.name = name;
        entry.id = name.toLowerCase().replace(/[^a-z0-9_]+/g, '_');
        entry.symbol = $('#cgui-symbol').value || '';
        entry.slots = slots;
        if (ev && ev.target && ev.target.id === 'cgui-slots' && prevSlots !== slots) {
            // Keep top edge of GUI locked to the same chest slot Y when changing row count
            const oldH = (CHEST_DIMS[prevSlots] || CHEST_DIMS[54]).h;
            const newH = (CHEST_DIMS[slots] || CHEST_DIMS[54]).h;
            entry.offsetY = Math.round(entry.offsetY + (oldH - newH) * 0.5);
            $('#cgui-oy').value = entry.offsetY;
        } else {
            entry.offsetY = Math.round(Number($('#cgui-oy').value) || 0);
        }
        entry.offsetX = Math.round(Number($('#cgui-ox').value) || 0);
        entry.width = Math.max(1, Math.round(Number($('#cgui-w').value) || 176));
        entry.height = Math.max(1, Math.round(Number($('#cgui-h').value) || 220));
        entry.layer = Math.round(Number($('#cgui-layer').value) || 12);
        entry.alpha = Math.max(0, Math.min(1, Number($('#cgui-alpha').value) || 1));
        entry.stripFromTitle = $('#cgui-strip').checked;
        applyViewportTransform();
        renderChestGuiList();
        scheduleAutoSave();
    }

    /* ══════════════ Emoji / Bitmap Font Manager ══════════════ */

    function isNonSquareBarGlyph(g) {
        if (!g || g.isGuiCandidate) return false;
        const w = Math.max(1, g.width || 1);
        const h = Math.max(1, g.height || 1);
        return Math.max(w, h) / Math.min(w, h) >= 1.75;
    }

    function getFilteredGlyphs() {
        const q = (($('#emoji-search') && $('#emoji-search').value) || '').trim().toLowerCase();
        const mode = ($('#emoji-filter') && $('#emoji-filter').value) || 'emoji';
        return state.glyphs.filter(g => {
            if (mode === 'emoji' && !g.includeAsEmoji) return false;
            if (mode === 'gui' && !g.isGuiCandidate) return false;
            if (mode === 'bars' && !isNonSquareBarGlyph(g)) return false;
            if (mode === 'excluded' && g.includeAsEmoji) return false;
            if (q) {
                const hay = `${g.hex} ${g.name} ${g.sheet} ${g.sourceFont}`.toLowerCase();
                if (!hay.includes(q)) return false;
            }
            return true;
        });
    }

    function isGlyphConfiguredAsGui(g) {
        return state.chestGuis.some(e => e.symbol === g.ch || (g.hex && e.hex === g.hex));
    }

    function renderEmojiGrid() {
        const enabledEmojis = state.glyphs.filter(g => g.includeAsEmoji).length;
        $('#tab-count-emoji').textContent = enabledEmojis;

        const filtered = getFilteredGlyphs();
        const bulkInfo = $('#emoji-bulk-info');
        if (bulkInfo) {
            bulkInfo.textContent = `Showing ${filtered.length} · ${enabledEmojis} / ${state.glyphs.length} included`;
        }

        const grid = $('#emoji-grid');
        const empty = $('#emoji-empty');
        empty.hidden = state.glyphs.length > 0;

        const limit = 300;
        const slice = filtered.slice(0, limit);
        grid.innerHTML = slice.map(g => {
            const isGui = isGlyphConfiguredAsGui(g);
            const cardCls = isGui
                ? 'emoji-card is-gui'
                : (g.includeAsEmoji ? 'emoji-card included' : 'emoji-card excluded');
            const guiBadge = isGui ? ' <span class="cgui-done-pill">GUI ✓</span>' : '';
            return `
            <div class="${cardCls}" data-cp="${g.codepoint}" title="Click to toggle Include/Exclude">
                <img class="emoji-thumb" src="${g.dataUrl}" alt="" />
                <div class="emoji-meta">
                    <strong title="${esc(g.name)}">${esc(g.name)}${guiBadge}</strong>
                    <code>${esc(g.hex)} · ${esc(g.sheet)}</code>
                    <span class="emoji-dim">${g.width}×${g.height}</span>
                </div>
                <div class="emoji-actions">
                    <button class="j2b-btn small ghost" data-ecopy="${g.codepoint}" title="Copy Unicode character">Copy</button>
                    <button class="j2b-btn small ghost ${g.includeAsEmoji ? 'is-on' : ''}" data-etoggle="${g.codepoint}" title="Include or exclude from font/glyph_XX.png">${g.includeAsEmoji ? 'On ✓' : 'Off'}</button>
                    <button class="j2b-btn small ghost" data-etogui="${g.codepoint}" title="Position as Chest GUI">${isGui ? 'Edit GUI' : 'GUI'}</button>
                </div>
            </div>
        `;
        }).join('');

        if (filtered.length > limit) {
            grid.insertAdjacentHTML('beforeend', `<div class="j2b-muted" style="grid-column:1/-1;text-align:center;padding:8px">Showing ${limit} of ${filtered.length} glyphs. Use search to narrow down (bulk buttons still apply to all ${filtered.length} matches).</div>`);
        }
    }

    function renderGlyphSheets() {
        $('#emoji-sheet-count').textContent = state.sheets.length;
        const empty = $('#sheets-empty');
        const grid = $('#sheets-grid');
        empty.hidden = state.sheets.length > 0;
        grid.innerHTML = state.sheets.map(s => `
            <div class="sheet-card">
                <div class="sheet-head"><code>${esc(s.path)}</code><span>${s.glyphCount} glyphs</span></div>
                <img src="${s.dataUrl}" alt="${esc(s.path)}" />
            </div>
        `).join('');
    }

    /* ══════════════ Public API & Event Binding ══════════════ */

    async function refresh(opts) {
        if (!invokeFn) return;
        try {
            const data = await invokeFn('j2b_get_fonts_and_guis');
            state.glyphs = (data && data.glyphs) || [];
            state.sheets = (data && data.sheets) || [];
            const autoPopulate = !!(opts && opts.autoPopulate);
            if (data && Array.isArray(data.chestGuis) && data.chestGuis.length) {
                state.chestGuis = data.chestGuis;
                if (state.selectedGuiIdx < 0 || state.selectedGuiIdx >= state.chestGuis.length) {
                    state.selectedGuiIdx = 0;
                }
            } else if (autoPopulate) {
                // Fresh pack scan -> reset old list & auto-import + auto-align all detected Chest GUIs!
                state.chestGuis = [];
                state.selectedGuiIdx = -1;
            }

            if (autoPopulate && state.chestGuis.length === 0) {
                await importDetectedPackGuis(true);
            } else {
                renderChestGuiList();
                renderEmojiGrid();
                selectGui(state.selectedGuiIdx);
            }
            renderGlyphSheets();
        } catch (err) {
            /* ignore before scan */
        }
    }

    function init(opts) {
        invokeFn = opts.invoke;
        toastFn = opts.toast || (() => {});

        drawChestBlueprint(54);
        applyViewportTransform();

        // Chest GUI form bindings
        ['#cgui-name', '#cgui-symbol', '#cgui-ox', '#cgui-oy', '#cgui-w', '#cgui-h', '#cgui-layer', '#cgui-alpha', '#cgui-slots', '#cgui-strip']
            .forEach(sel => {
                const el = $(sel);
                if (!el) return;
                el.addEventListener('input', syncFormToSelected);
                el.addEventListener('change', syncFormToSelected);
            });

        $('#cgui-zoom-in').addEventListener('click', () => setZoom(state.zoom * 1.2));
        $('#cgui-zoom-out').addEventListener('click', () => setZoom(state.zoom / 1.2));
        $('#cgui-zoom-fit').addEventListener('click', fitPreviewViewport);
        $('#cgui-preview-alpha').addEventListener('input', applyViewportTransform);
        $('#cgui-grid-alpha').addEventListener('input', applyViewportTransform);

        $('#cgui-auto-align').addEventListener('click', async () => {
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            await autoAlignEntry(entry, 'config');
            selectGui(state.selectedGuiIdx);
            saveChestGuisSilent(false);
            const g = findGlyphForEntry(entry);
            const tag = g && g.configShiftX != null ? `shift ${g.configShiftX}, ascent ${g.providerAscent}` : (g ? `ascent ${g.providerAscent}` : 'visual');
            toastFn(`Auto-aligned (${tag}) -> [${entry.offsetX}, ${entry.offsetY}] (${entry.slots} slots)`, 'ok');
        });
        $('#cgui-auto-ascent').addEventListener('click', async () => {
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            await autoAlignEntry(entry, 'snap');
            selectGui(state.selectedGuiIdx);
            saveChestGuisSilent(false);
            toastFn(`Pixel-snapped to 18×18 slots -> [${entry.offsetX}, ${entry.offsetY}]`, 'ok');
        });

        const loadCfgBtn = $('#cgui-load-configs');
        if (loadCfgBtn) {
            loadCfgBtn.addEventListener('click', async () => {
                if (!invokeFn) return;
                try {
                    const picked = await invokeFn('j2b_pick_source', { kind: 'folder' });
                    if (!picked) return;
                    loadCfgBtn.disabled = true;
                    const res = await invokeFn('j2b_scan_gui_configs', { paths: [picked] });
                    await refresh();
                    let updated = 0;
                    for (const entry of state.chestGuis) {
                        const g = findGlyphForEntry(entry);
                        if (g && (g.configShiftX != null || g.configSlots != null)) {
                            await autoAlignEntry(entry, 'config');
                            updated++;
                        }
                    }
                    if (updated > 0) {
                        selectGui(state.selectedGuiIdx >= 0 ? state.selectedGuiIdx : 0);
                        await saveChestGuisSilent(false);
                    }
                    const yCount = (res && res.yamlFilesScanned) || 0;
                    const mCount = (res && res.matchedGuis) || 0;
                    toastFn(`Scanned ${yCount} YAML file(s) -> matched ${mCount} GUI config(s)${updated ? `, re-aligned ${updated}` : ''}`, mCount > 0 ? 'ok' : 'info');
                } catch (err) {
                    toastFn(`Config scan failed: ${err}`, 'error');
                } finally {
                    loadCfgBtn.disabled = false;
                }
            });
        }
        $('#cgui-auto-all').addEventListener('click', async () => {
            if (!state.chestGuis.length) return;
            for (let i = 0; i < state.chestGuis.length; i++) {
                await autoAlignEntry(state.chestGuis[i], 'config');
                if ((i + 1) % 24 === 0) await new Promise(r => setTimeout(r, 0));
            }
            selectGui(state.selectedGuiIdx >= 0 ? state.selectedGuiIdx : 0);
            await saveChestGuisSilent(false);
            toastFn(`Auto-aligned all ${state.chestGuis.length} Chest GUI(s)`, 'ok');
        });
        $('#cgui-center').addEventListener('click', () => {
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            entry.offsetX = 0;
            entry.offsetY = 0;
            selectGui(state.selectedGuiIdx);
            scheduleAutoSave();
        });
        $('#cgui-fit').addEventListener('click', () => {
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            const cfg = CHEST_DIMS[entry.slots] || CHEST_DIMS[54];
            entry.offsetX = 0;
            entry.offsetY = 0;
            entry.width = cfg.w;
            entry.height = cfg.h;
            selectGui(state.selectedGuiIdx);
            scheduleAutoSave();
        });

        // Add custom PNG as Chest GUI
        $('#cgui-add-png').addEventListener('change', (e) => {
            const file = e.target.files && e.target.files[0];
            if (!file) return;
            const reader = new FileReader();
            reader.onload = () => {
                const url = String(reader.result || '');
                const img = new Image();
                img.onload = async () => {
                    const base = file.name.replace(/\.png$/i, '');
                    const entry = {
                        id: base.toLowerCase().replace(/[^a-z0-9_]+/g, '_'),
                        name: base,
                        symbol: base,
                        hex: '',
                        slots: Number($('#cgui-slots').value) || 54,
                        offsetX: 0,
                        offsetY: 0,
                        width: img.naturalWidth || 176,
                        height: img.naturalHeight || 220,
                        layer: 12,
                        alpha: 1.0,
                        stripFromTitle: true,
                        imageDataUrl: url,
                    };
                    await autoAlignEntry(entry, 'snap');
                    state.chestGuis.push(entry);
                    selectGui(state.chestGuis.length - 1);
                    saveChestGuisSilent(false);
                    toastFn(`Added & auto-aligned "${base}"`, 'ok');
                };
                img.src = url;
            };
            reader.readAsDataURL(file);
            e.target.value = '';
        });

        // Re-import any missing pack GUI glyphs
        $('#cgui-import-detected').addEventListener('click', async () => {
            await importDetectedPackGuis(false);
        });

        // List & Candidate click handlers
        const candSearch = $('#cgui-cand-search');
        if (candSearch) candSearch.addEventListener('input', renderChestGuiList);
        $('#cgui-list').addEventListener('click', (e) => {
            const del = e.target.closest('[data-gdel]');
            if (del) {
                e.stopPropagation();
                const idx = Number(del.dataset.gdel);
                state.chestGuis.splice(idx, 1);
                if (state.selectedGuiIdx >= state.chestGuis.length) {
                    state.selectedGuiIdx = state.chestGuis.length - 1;
                }
                selectGui(state.selectedGuiIdx);
                renderEmojiGrid();
                saveChestGuisSilent(false);
                return;
            }
            const item = e.target.closest('[data-gidx]');
            if (item) selectGui(Number(item.dataset.gidx));
        });

        $('#cgui-candidates').addEventListener('click', async (e) => {
            const el = e.target.closest('[data-cand-cp]');
            if (!el) return;
            const cp = Number(el.dataset.candCp);
            const g = state.glyphs.find(x => x.codepoint === cp);
            if (!g) return;
            const existsIdx = state.chestGuis.findIndex(x => x.symbol === g.ch || (g.hex && x.hex === g.hex));
            if (existsIdx >= 0) {
                selectGui(existsIdx);
                const rowEl = $(`#cgui-list [data-gidx="${existsIdx}"]`);
                if (rowEl && rowEl.scrollIntoView) rowEl.scrollIntoView({ block: 'nearest' });
                return;
            }
            await addGlyphAsChestGui(g);
            renderEmojiGrid();
            toastFn(`Added & auto-aligned ${g.name} (${g.hex})`, 'ok');
        });

        // Mouse wheel zoom + Pan (Right/Middle/Space+Left) + Left-drag move GUI overlay
        const wrap = $('#cgui-canvas-wrap');
        wrap.addEventListener('contextmenu', (e) => e.preventDefault());
        wrap.addEventListener('wheel', (e) => {
            e.preventDefault();
            const rect = wrap.getBoundingClientRect();
            const cx = e.clientX - rect.left - rect.width / 2;
            const cy = e.clientY - rect.top - rect.height / 2;
            const factor = e.deltaY > 0 ? 0.88 : 1.14;
            setZoom(state.zoom * factor, cx, cy);
        }, { passive: false });

        wrap.addEventListener('mousedown', (e) => {
            const isPan = e.button === 1 || e.button === 2 || (e.button === 0 && state.spaceDown) || !state.chestGuis[state.selectedGuiIdx];
            if (isPan) {
                state.dragMode = 'pan';
                state.dragStartX = e.clientX;
                state.dragStartY = e.clientY;
                state.dragOrigPanX = state.panX;
                state.dragOrigPanY = state.panY;
                wrap.classList.add('is-panning');
                wrap.focus();
                e.preventDefault();
                return;
            }
            if (e.button !== 0) return;
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            state.dragMode = 'gui';
            state.dragStartX = e.clientX;
            state.dragStartY = e.clientY;
            state.dragOrigOX = entry.offsetX;
            state.dragOrigOY = entry.offsetY;
            wrap.focus();
            e.preventDefault();
        });
        window.addEventListener('mousemove', (e) => {
            if (!state.dragMode) return;
            if (state.dragMode === 'pan') {
                state.panX = Math.round(state.dragOrigPanX + (e.clientX - state.dragStartX));
                state.panY = Math.round(state.dragOrigPanY + (e.clientY - state.dragStartY));
                applyViewportTransform();
                return;
            }
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            entry.offsetX = Math.round(state.dragOrigOX + (e.clientX - state.dragStartX) / state.zoom);
            entry.offsetY = Math.round(state.dragOrigOY + (e.clientY - state.dragStartY) / state.zoom);
            $('#cgui-ox').value = entry.offsetX;
            $('#cgui-oy').value = entry.offsetY;
            applyViewportTransform();
        });
        window.addEventListener('mouseup', () => {
            if (!state.dragMode) return;
            const wasGui = state.dragMode === 'gui';
            state.dragMode = null;
            wrap.classList.remove('is-panning');
            if (wasGui) {
                renderChestGuiList();
                saveChestGuisSilent(false);
            }
        });
        window.addEventListener('keydown', (e) => {
            if (e.code === 'Space' && document.activeElement === wrap) {
                state.spaceDown = true;
                wrap.classList.add('is-panning');
                e.preventDefault();
            }
        });
        window.addEventListener('keyup', (e) => {
            if (e.code === 'Space') {
                state.spaceDown = false;
                if (state.dragMode !== 'pan') wrap.classList.remove('is-panning');
            }
        });

        // Arrow key pixel nudging
        wrap.addEventListener('keydown', (e) => {
            const entry = state.chestGuis[state.selectedGuiIdx];
            if (!entry) return;
            const step = e.shiftKey ? 10 : 1;
            if (e.key === 'ArrowLeft') entry.offsetX -= step;
            else if (e.key === 'ArrowRight') entry.offsetX += step;
            else if (e.key === 'ArrowUp') entry.offsetY -= step;
            else if (e.key === 'ArrowDown') entry.offsetY += step;
            else return;
            e.preventDefault();
            $('#cgui-ox').value = entry.offsetX;
            $('#cgui-oy').value = entry.offsetY;
            applyViewportTransform();
            renderChestGuiList();
            scheduleAutoSave();
        });

        // Emoji subtabs & filters
        $('#emoji-subtabs').addEventListener('click', (e) => {
            const b = e.target.closest('[data-etab]');
            if (!b) return;
            const t = b.dataset.etab;
            $$('#emoji-subtabs button').forEach(x => x.classList.toggle('active', x === b));
            $$('.emoji-subpane').forEach(p => p.classList.toggle('active', p.dataset.epane === t));
        });
        $('#emoji-search').addEventListener('input', renderEmojiGrid);
        $('#emoji-filter').addEventListener('change', renderEmojiGrid);

        function applyLiveSheetResult(res) {
            if (res && Array.isArray(res.sheets)) {
                state.sheets = res.sheets;
                renderGlyphSheets();
            }
            if (res && typeof res.glyphCount === 'number' && $('#st-fonts')) {
                $('#st-fonts').textContent = res.glyphCount;
            }
        }

        function updateEmojiCountersOnly() {
            const enabledEmojis = state.glyphs.filter(g => g.includeAsEmoji).length;
            $('#tab-count-emoji').textContent = enabledEmojis;
            const bulkInfo = $('#emoji-bulk-info');
            if (bulkInfo) {
                const shownCount = getFilteredGlyphs().length;
                bulkInfo.textContent = `Showing ${shownCount} · ${enabledEmojis} / ${state.glyphs.length} included`;
            }
        }

        async function flushEmojiSync() {
            if (emojiSyncTimer) {
                clearTimeout(emojiSyncTimer);
                emojiSyncTimer = null;
            }
            if (!invokeFn || pendingEmojiUpdates.size === 0 || emojiSyncInFlight) return;
            const batch = Array.from(pendingEmojiUpdates.entries());
            pendingEmojiUpdates.clear();
            emojiSyncInFlight = true;
            setSyncPill('#emoji-sync-status', 'Syncing…', 'busy');
            try {
                const res = await invokeFn('j2b_sync_emoji_batch', { updates: batch });
                applyLiveSheetResult(res);
                if (pendingEmojiUpdates.size === 0) {
                    setSyncPill('#emoji-sync-status', 'Auto-synced ✓', 'ok');
                }
            } catch (err) {
                setSyncPill('#emoji-sync-status', 'Sync error', 'err');
            } finally {
                emojiSyncInFlight = false;
                if (pendingEmojiUpdates.size > 0) {
                    scheduleEmojiSync();
                }
            }
        }

        function scheduleEmojiSync() {
            setSyncPill('#emoji-sync-status', 'Syncing…', 'busy');
            if (emojiSyncTimer) clearTimeout(emojiSyncTimer);
            emojiSyncTimer = setTimeout(() => {
                emojiSyncTimer = null;
                flushEmojiSync();
            }, 320);
        }

        state._flushEmojiSync = flushEmojiSync;

        async function bulkSetFilteredEmojis(includeFlag) {
            const list = getFilteredGlyphs();
            if (!list.length || !invokeFn) return;
            list.forEach(g => {
                g.includeAsEmoji = includeFlag;
                pendingEmojiUpdates.set(g.codepoint, includeFlag);
            });
            renderEmojiGrid();
            await flushEmojiSync();
            toastFn(`${includeFlag ? 'Included' : 'Excluded'} ${list.length} glyph(s) — sheets updated live`, 'ok');
        }

        const incBtn = $('#emoji-inc-filtered');
        const excBtn = $('#emoji-exc-filtered');
        if (incBtn) incBtn.addEventListener('click', () => bulkSetFilteredEmojis(true));
        if (excBtn) excBtn.addEventListener('click', () => bulkSetFilteredEmojis(false));

        // Emoji card actions (Copy / Toggle / Promote to Chest GUI / Instant zero-lag click toggle)
        $('#emoji-grid').addEventListener('click', async (e) => {
            const copyBtn = e.target.closest('[data-ecopy]');
            if (copyBtn) {
                const cp = Number(copyBtn.dataset.ecopy);
                const ch = String.fromCodePoint(cp);
                try {
                    await navigator.clipboard.writeText(ch);
                    toastFn(`Copied U+${cp.toString(16).toUpperCase().padStart(4, '0')} (${ch})`, 'ok');
                } catch (_) {
                    toastFn(`Codepoint: U+${cp.toString(16).toUpperCase().padStart(4, '0')}`, 'ok');
                }
                return;
            }
            const toGuiBtn = e.target.closest('[data-etogui]');
            if (toGuiBtn) {
                const cp = Number(toGuiBtn.dataset.etogui);
                const g = state.glyphs.find(x => x.codepoint === cp);
                if (!g) return;
                await addGlyphAsChestGui(g);
                pendingEmojiUpdates.set(cp, false);
                g.includeAsEmoji = false;
                scheduleEmojiSync();
                renderEmojiGrid();
                // Switch directly to Chest GUI tab
                const guiTabBtn = $('#j2b-tabs button[data-tab="chestgui"]');
                if (guiTabBtn) guiTabBtn.click();
                toastFn(`Configured ${g.name} (${g.hex}) as Chest GUI`, 'ok');
                return;
            }
            const togBtn = e.target.closest('[data-etoggle]');
            const card = e.target.closest('.emoji-card[data-cp]');
            const cp = togBtn ? Number(togBtn.dataset.etoggle) : (card ? Number(card.dataset.cp) : NaN);
            if (!Number.isFinite(cp)) return;
            const g = state.glyphs.find(x => x.codepoint === cp);
            if (!g) return;

            // Instant in-place DOM update (no 300-card innerHTML rebuild -> 0ms click response!)
            g.includeAsEmoji = !g.includeAsEmoji;
            const mode = ($('#emoji-filter') && $('#emoji-filter').value) || 'emoji';
            if (card) {
                const shouldRemove = (mode === 'emoji' && !g.includeAsEmoji) || (mode === 'excluded' && g.includeAsEmoji);
                if (shouldRemove) {
                    card.remove();
                } else {
                    const isGui = isGlyphConfiguredAsGui(g);
                    card.className = isGui
                        ? 'emoji-card is-gui'
                        : (g.includeAsEmoji ? 'emoji-card included' : 'emoji-card excluded');
                    const btn = card.querySelector('[data-etoggle]');
                    if (btn) {
                        btn.textContent = g.includeAsEmoji ? 'On ✓' : 'Off';
                        btn.classList.toggle('is-on', g.includeAsEmoji);
                    }
                }
            }
            updateEmojiCountersOnly();

            // Coalesce rapid clicks into a single background Rust sheet recompile
            pendingEmojiUpdates.set(cp, g.includeAsEmoji);
            scheduleEmojiSync();
        });

        // Add custom Emoji PNG
        $('#emoji-add-png').addEventListener('change', (e) => {
            const file = e.target.files && e.target.files[0];
            if (!file) return;
            const hexRaw = ($('#emoji-new-hex').value || '').trim().replace(/^u\+/i, '').replace(/^0x/i, '');
            const cp = parseInt(hexRaw || 'E000', 16);
            if (!Number.isFinite(cp) || cp < 1 || cp > 0xFFFF) {
                toastFn('Enter a valid BMP hex codepoint (e.g. E001)', 'error');
                e.target.value = '';
                return;
            }
            const name = ($('#emoji-new-name').value || '').trim() || file.name.replace(/\.png$/i, '');
            const reader = new FileReader();
            reader.onload = async () => {
                try {
                    const url = String(reader.result || '');
                    await invokeFn('j2b_upsert_emoji', {
                        codepoint: cp,
                        name,
                        dataUrl: url,
                        includeAsEmoji: true,
                    });
                    await refresh();
                    toastFn(`Added emoji ${name} (U+${cp.toString(16).toUpperCase().padStart(4, '0')})`, 'ok');
                } catch (err) {
                    toastFn(String(err), 'error');
                }
            };
            reader.readAsDataURL(file);
            e.target.value = '';
        });
    }

    async function flushPending() {
        if (autoSaveTimer) {
            clearTimeout(autoSaveTimer);
            autoSaveTimer = null;
            await saveChestGuisSilent(false);
        }
        if (state._flushEmojiSync) {
            await state._flushEmojiSync();
        }
    }

    function reset() {
        if (autoSaveTimer) {
            clearTimeout(autoSaveTimer);
            autoSaveTimer = null;
        }
        if (emojiSyncTimer) {
            clearTimeout(emojiSyncTimer);
            emojiSyncTimer = null;
        }
        pendingEmojiUpdates.clear();
        emojiSyncInFlight = false;
        state.glyphs = [];
        state.sheets = [];
        state.chestGuis = [];
        state.selectedGuiIdx = -1;
        state.zoom = 2.0;
        state.panX = 0;
        state.panY = 0;
        if ($('#cgui-cand-search')) $('#cgui-cand-search').value = '';
        if ($('#emoji-search')) $('#emoji-search').value = '';
        if ($('#cgui-json-preview')) {
            $('#cgui-json-preview').textContent = '// Configure a Chest GUI above to preview ui/chest_screen.json';
        }
        if ($('#cgui-name')) $('#cgui-name').value = '';
        if ($('#cgui-symbol')) $('#cgui-symbol').value = '';
        if ($('#cgui-ox')) $('#cgui-ox').value = 0;
        if ($('#cgui-oy')) $('#cgui-oy').value = 0;
        if ($('#cgui-w')) $('#cgui-w').value = 176;
        if ($('#cgui-h')) $('#cgui-h').value = 220;
        if ($('#cgui-slots')) $('#cgui-slots').value = '54';
        drawChestBlueprint(54);
        renderChestGuiList();
        renderEmojiGrid();
        renderGlyphSheets();
        applyViewportTransform();
    }

    window.J2BGuiEmoji = { init, refresh, reset, flushPending };
})();
