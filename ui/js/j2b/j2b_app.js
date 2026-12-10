/* ========================================
   KaizerHUD Studio — J2B Pack Converter UI Controller
   Wires the 3-column J2B workspace to Rust Tauri commands & WebGL FBO icon rendering.
   ======================================== */
(function () {
    'use strict';

    const $ = (s, r) => (r || document).querySelector(s);
    const $$ = (s, r) => Array.from((r || document).querySelectorAll(s));
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

    const TAURI = window.__TAURI__;
    const invoke = (cmd, args) => {
        if (!TAURI || !TAURI.core || !TAURI.core.invoke) {
            return Promise.reject(new Error('Tauri runtime is not available'));
        }
        return TAURI.core.invoke(cmd, args || {});
    };
    const appWindow = TAURI && TAURI.window ? TAURI.window.getCurrentWindow() : null;

    const state = {
        sources: [],
        mergePacks: [],
        extraBbmodels: [],
        autoBbmodels: [],
        items: [],
        armorLayers: [],
        selectedKey: null,
        scanned: false,
        converted: false,
        optionsDirty: false,
        busy: false,
        inspectData: null,
        codeTab: 'att',
        orbit: null,
    };

    function markOptionsDirty(dirty) {
        state.optionsDirty = !!dirty && state.scanned;
        document.body.classList.toggle('is-dirty', state.optionsDirty);
        const btn = $('#btn-convert');
        if (btn) btn.classList.toggle('needs-reconvert', state.optionsDirty);
    }

    function updateSummaryFooters(itemsCount, items3d, sheets, glyphs) {
        const sb = $('#j2b-sb-counts');
        if (sb) sb.textContent = `${itemsCount} items · ${items3d} 3D` + (glyphs ? ` · ${glyphs} glyphs` : '');
        const lf = $('#j2b-left-footer');
        if (lf) lf.textContent = itemsCount > 0 ? `${itemsCount} items · ${items3d} 3D · ${sheets} sheets` : 'No pack loaded';
    }

    function syncActionButtons() {
        const has = state.sources.length > 0;
        document.body.classList.toggle('is-busy', !!state.busy);
        $('#btn-scan').disabled = !has || state.busy;
        $('#btn-convert').disabled = !has || !state.scanned || state.busy;
        $('#btn-export').disabled = (!state.converted && !state.scanned) || state.busy;
        $('#btn-add-zip').disabled = state.busy;
        $('#btn-add-folder').disabled = state.busy;
        if ($('#btn-empty-add-zip')) $('#btn-empty-add-zip').disabled = state.busy;
        if ($('#btn-empty-add-folder')) $('#btn-empty-add-folder').disabled = state.busy;
    }

    let toastTimer = null;
    function toast(msg, kind) {
        const el = $('#j2b-toast');
        el.textContent = msg;
        el.className = 'j2b-toast show' + (kind ? ' ' + kind : '');
        clearTimeout(toastTimer);
        toastTimer = setTimeout(() => el.classList.remove('show'), kind === 'error' ? 4800 : 2800);
    }

    function setStatus(text) {
        const el = $('#j2b-status');
        if (el) el.textContent = text;
    }

    function setProgress(show, pct, text) {
        const bar = $('#j2b-progress');
        bar.hidden = !show;
        if (show) {
            $('#j2b-progress-fill').style.width = `${Math.max(0, Math.min(100, pct))}%`;
            $('#j2b-progress-text').textContent = text || '';
        }
    }

    function readOptions() {
        return {
            packName: ($('#j2b-pack-name').value || 'KaizerJ2B').trim(),
            namespace: ($('#j2b-namespace').value || 'kaizer_j2b').trim(),
            mappingVersion: $('#j2b-mapping-ver').value || 'v2',
            geyserPlatform: $('#j2b-geyser-platform').value || 'spigot',
            convertAnimations: $('#opt-anim').checked,
            convertArmor: $('#opt-armor').checked,
            convertBlocks: $('#opt-blocks').checked,
            convertFonts: $('#opt-fonts').checked,
            convertSounds: $('#opt-sounds').checked,
            moreRows: $('#opt-more-rows') ? $('#opt-more-rows').checked : true,
            bedrockHex: $('#opt-bedrock-hex') ? $('#opt-bedrock-hex').checked : true,
            hideBackCosmeticsFp: $('#opt-hide-fp').checked,
            normalizeFirstperson: $('#opt-norm-fp') ? $('#opt-norm-fp').checked : true,
            shortenPaths: $('#opt-shorten').checked,
            iconSize: Number($('#opt-icon-size').value) || 64,
            mergeBedrockPack: state.mergePacks[0] || null,
            mergeBedrockPacks: state.mergePacks.slice(),
            extraBbmodelPaths: state.extraBbmodels.slice(),
        };
    }

    /* ══════════════ Sources & Scanning ══════════════ */

    function renderSources() {
        const ul = $('#j2b-source-list');
        ul.innerHTML = state.sources.map((p, i) => {
            const name = p.split(/[\\/]/).pop() || p;
            return `<li title="${esc(p)}"><span class="src-name">${esc(name)}</span><button class="src-rm" data-rm="${i}" title="Remove">&times;</button></li>`;
        }).join('');
        syncActionButtons();
    }

    function renderMergeSidebar() {
        const ul = $('#j2b-merge-list');
        const lbl = $('#j2b-merge-label');
        if (lbl) {
            lbl.textContent = state.mergePacks.length
                ? `${state.mergePacks.length} pack(s) queued — will deep-merge on Export`
                : 'None (deep-merges automatically on Export)';
        }
        if (!ul) return;
        ul.innerHTML = state.mergePacks.map((p, i) => {
            const name = p.split(/[\\/]/).pop() || p;
            return `<li title="${esc(p)}"><span class="src-name">${esc(name)}</span><button class="src-rm" data-mrm="${i}" title="Remove">&times;</button></li>`;
        }).join('');
        $$('button.src-rm', ul).forEach(b => b.addEventListener('click', () => {
            state.mergePacks.splice(Number(b.dataset.mrm), 1);
            renderMergeSidebar();
            if (state.converted) markOptionsDirty(true);
        }));
    }

    function renderBbmodelSidebar() {
        const ul = $('#j2b-bb-list');
        const lbl = $('#j2b-bb-label');
        const totalAuto = state.autoBbmodels.length;
        const totalExtra = state.extraBbmodels.length;
        if (lbl) {
            if (totalAuto > 0 && totalExtra > 0) {
                lbl.textContent = `Auto: ${totalAuto} .bbmodel(s) + ${totalExtra} added (exports with J2B)`;
            } else if (totalAuto > 0) {
                lbl.textContent = `Auto: ${totalAuto} .bbmodel(s) detected (exports with J2B)`;
            } else if (totalExtra > 0) {
                lbl.textContent = `${totalExtra} folder/file(s) added (exports with J2B)`;
            } else {
                lbl.textContent = 'Auto-detects .bbmodel from Input Sources (exports with J2B)';
            }
        }
        if (!ul) return;
        ul.innerHTML = state.extraBbmodels.map((p, i) => {
            const name = p.split(/[\\/]/).pop() || p;
            return `<li title="${esc(p)}"><span class="src-name">${esc(name)}</span><button class="src-rm" data-brm="${i}" title="Remove">&times;</button></li>`;
        }).join('');
        $$('button.src-rm', ul).forEach(b => b.addEventListener('click', () => {
            state.extraBbmodels.splice(Number(b.dataset.brm), 1);
            renderBbmodelSidebar();
            if (state.converted) markOptionsDirty(true);
        }));
    }

    async function addSource(kind) {
        try {
            const picked = await invoke('j2b_pick_source', { kind });
            if (!picked) return;
            if (!state.sources.includes(picked)) {
                state.sources.push(picked);
            }
            renderSources();
            await scanSources({ autoConvert: true });
        } catch (err) {
            toast(String(err), 'error');
        }
    }

    async function scanSources(optsArg) {
        const autoConvert = !optsArg || optsArg.autoConvert !== false;
        if (!state.sources.length || state.busy) return;
        state.busy = true;
        state.scanned = false;
        state.converted = false;
        markOptionsDirty(false);
        syncActionButtons();
        setProgress(true, 6, 'Step 1/3 · Scanning Java resource packs & plugin configs…');
        setStatus('Scanning pack sources…');
        let scanOk = false;
        try {
            const res = await invoke('j2b_scan_sources', { paths: state.sources });
            state.items = res.items || [];
            state.armorLayers = res.armorLayers || [];
            state.autoBbmodels = res.bbmodels || [];
            state.scanned = true;
            state.converted = false;
            renderBbmodelSidebar();

            $('#j2b-pack-title').textContent = `${res.packLabel} (${state.items.length} items)`;
            $('#j2b-eco-badges').innerHTML = (res.stats.detectedEcosystems || [])
                .map(e => `<span class="j2b-eco-badge">${esc(e)}</span>`).join('');

            $('#st-items').textContent = res.stats.itemsCount;
            $('#st-3d').textContent = res.stats.items3d;
            $('#st-sheets').textContent = '0';
            $('#st-anim').textContent = '0';
            $('#st-armor').textContent = res.stats.armorSets;
            $('#st-blocks').textContent = res.stats.blocksCount;
            $('#st-fonts').textContent = res.stats.fontProviders;
            $('#st-sounds').textContent = res.stats.soundEvents;
            updateSummaryFooters(res.stats.itemsCount, res.stats.items3d, 0, res.stats.fontProviders);

            $('#tab-count-items').textContent = state.items.length;
            $('#tab-count-armor').textContent = state.armorLayers.length;
            $('#tab-count-warn').textContent = (res.diagnostics || []).length;

            renderItemGrid();
            renderArmorTable();
            if (window.J2BGuiEmoji) {
                setProgress(true, 22, 'Step 1/3 · Auto-positioning detected Chest GUIs…');
                await window.J2BGuiEmoji.refresh({ autoPopulate: true });
            }
            if (window.J2BTooltip) await window.J2BTooltip.refresh();
            scanOk = true;
            if (!autoConvert) {
                setStatus(`Scanned ${res.stats.totalFiles} files — ${state.items.length} valid items`);
                toast(`Scanned ${state.items.length} items`, 'ok');
            }
        } catch (err) {
            toast(`Scan failed: ${err}`, 'error');
            setStatus('Scan failed');
        } finally {
            if (!scanOk || !autoConvert) {
                state.busy = false;
                syncActionButtons();
                setProgress(false, 0, '');
            }
        }
        if (scanOk && autoConvert) {
            await runConvertAndRender({ chained: true });
        }
    }

    /* ══════════════ Conversion & WebGL Batch Icon Rendering ══════════════ */

    async function runConvertAndRender(optsArg) {
        const chained = !!(optsArg && optsArg.chained);
        if (!state.sources.length || !state.scanned) return;
        if (!chained && state.busy) return;
        if (window.J2BGuiEmoji && window.J2BGuiEmoji.flushPending) {
            await window.J2BGuiEmoji.flushPending();
        }
        if (window.J2BTooltip) await window.J2BTooltip.flushPending();
        const opts = readOptions();
        state.busy = true;
        syncActionButtons();
        setProgress(true, chained ? 28 : 10, 'Step 2/3 · Compiling Bedrock geometries, BedrockHex RGB & mappings…');
        setStatus('Converting pack & BedrockHex…');
        try {
            const summary = await invoke('j2b_convert', { options: opts });
            state.items = summary.items || [];
            state.converted = true;
            markOptionsDirty(false);

            $('#st-items').textContent = summary.itemsConverted;
            $('#st-3d').textContent = summary.items3d;
            $('#st-sheets').textContent = summary.atlasesGenerated;
            $('#st-anim').textContent = summary.animatedLayers;
            $('#st-armor').textContent = summary.armorAttachables;
            $('#st-blocks').textContent = summary.blocksConverted;
            $('#st-fonts').textContent = summary.fontGlyphs;
            $('#st-sounds').textContent = summary.soundsConverted;
            updateSummaryFooters(summary.itemsConverted, summary.items3d, summary.atlasesGenerated, summary.fontGlyphs);
            $('#tab-count-warn').textContent = summary.warnings + summary.errors;
            $('#j2b-report-text').textContent = summary.reportText || '';

            // Render 3D icons in fast offscreen WebGL batches (yielding between batches to keep UI responsive)
            const toRender = state.items.filter(it => it.needsWebglIcon);
            if (toRender.length > 0 && window.J2BRenderer) {
                const BATCH = 16;
                let done = 0;
                for (let i = 0; i < toRender.length; i += BATCH) {
                    const chunk = toRender.slice(i, i + BATCH);
                    const pct = 55 + Math.round((done / toRender.length) * 43);
                    setProgress(true, pct, `Step 3/3 · Rendering 3D WebGL icons (${done}/${toRender.length})…`);
                    const payloads = await invoke('j2b_get_preview_models', {
                        keys: chunk.map(c => c.key),
                    });
                    const iconMap = {};
                    for (const p of payloads) {
                        const url = await window.J2BRenderer.renderIconDataUrl(p, opts.iconSize);
                        if (url) {
                            iconMap[p.iconKey] = url;
                            const row = state.items.find(r => r.key === p.key);
                            if (row) {
                                row.iconDataUrl = url;
                                row.needsWebglIcon = false;
                            }
                        }
                        done++;
                    }
                    if (Object.keys(iconMap).length > 0) {
                        await invoke('j2b_submit_icons', { icons: iconMap });
                    }
                    await new Promise(r => setTimeout(r, 0));
                }
            }

            renderItemGrid();
            if (window.J2BGuiEmoji) await window.J2BGuiEmoji.refresh();
            if (window.J2BTooltip) await window.J2BTooltip.refresh();
            if (state.selectedKey) {
                await selectItem(state.selectedKey);
            }
            setStatus(`Ready · ${summary.itemsConverted} items converted (${summary.atlasesGenerated} sheets, ${summary.warnings} warnings)`);
            toast(`Ready! Converted ${summary.itemsConverted} items — inspect & click Export`, 'ok');
        } catch (err) {
            toast(`Conversion failed: ${err}`, 'error');
            setStatus('Conversion failed');
        } finally {
            state.busy = false;
            syncActionButtons();
            setProgress(false, 0, '');
        }
    }

    async function exportZip() {
        try {
            if (state.scanned && (!state.converted || state.optionsDirty)) {
                await runConvertAndRender();
                if (!state.converted) return;
            }
            if (window.J2BGuiEmoji && window.J2BGuiEmoji.flushPending) {
                await window.J2BGuiEmoji.flushPending();
            }
            if (window.J2BTooltip) await window.J2BTooltip.flushPending();
            setStatus('Packaging Geyser server bundle (.zip)…');
            const res = await invoke('j2b_export_zip');
            if (res && !res.cancelled) {
                const kb = Math.round((res.bytes || 0) / 1024);
                toast(`Exported (${kb} KB): ${res.path}`, 'ok');
                setStatus(`Exported ${res.path}`);
            } else {
                setStatus('Export cancelled');
            }
        } catch (err) {
            toast(`Export failed: ${err}`, 'error');
        }
    }

    /* ══════════════ Grid, Armor Table & Inspector ══════════════ */

    function renderItemGrid() {
        const grid = $('#j2b-item-grid');
        const empty = $('#j2b-items-empty');
        const q = ($('#j2b-search').value || '').trim().toLowerCase();
        const dim = $('#j2b-filter-dim').value || 'all';

        const filtered = state.items.filter(it => {
            if (dim === 'bones') {
                if (!it.isEntityBone) return false;
            } else if (dim !== 'excluded') {
                if (it.isEntityBone) return false;
            }
            if (dim === '3d' && !it.is3d) return false;
            if (dim === '2d' && it.is3d) return false;
            if (dim === 'anim' && !it.hasAnimation) return false;
            if (dim === 'armor' && !it.hasArmorLayer) return false;
            if (dim === 'excluded' && !it.excluded) return false;
            if (q) {
                const hay = `${it.displayName} ${it.bedrockId} ${it.baseItem} ${it.modelRef} ${it.itemModel || ''} ${it.customModelData || ''}`.toLowerCase();
                if (!hay.includes(q)) return false;
            }
            return true;
        });

        empty.hidden = state.items.length > 0;
        const limit = 400;
        const slice = filtered.slice(0, limit);
        grid.innerHTML = slice.map(it => {
            const pills = [
                it.excluded ? '<span class="j2b-pill poff">OFF</span>' : '',
                `<span class="j2b-pill ${it.is3d ? 'p3d' : ''}">${it.is3d ? '3D' : '2D'}</span>`,
                it.hasAnimation ? '<span class="j2b-pill panim">ANIM</span>' : '',
                it.hasArmorLayer ? '<span class="j2b-pill parmor">ARMOR</span>' : '',
                it.itemModel && !it.itemModel.startsWith('minecraft:')
                    ? '<span class="j2b-pill">MODEL</span>'
                    : (it.customModelData != null ? `<span class="j2b-pill">CMD:${it.customModelData}</span>` : ''),
            ].join('');
            const sel = it.key === state.selectedKey ? 'selected' : '';
            const excCls = it.excluded ? 'excluded' : '';
            const srcAttr = it.iconDataUrl ? `src="${it.iconDataUrl}"` : '';
            return `<div class="j2b-item-card ${sel} ${excCls}" data-key="${esc(it.key)}">
                <img class="j2b-item-thumb" ${srcAttr} alt="" />
                <div class="j2b-item-name" title="${esc(it.displayName)}">${esc(it.displayName)}</div>
                <div class="j2b-item-meta">${pills}</div>
            </div>`;
        }).join('');

        if (filtered.length > limit) {
            grid.insertAdjacentHTML('beforeend', `<div class="j2b-muted" style="grid-column:1/-1;text-align:center;padding:8px">Showing ${limit} of ${filtered.length} matching items. Refine search to view more.</div>`);
        }
    }

    function renderArmorTable() {
        const tbody = $('#j2b-armor-tbody');
        if (!state.armorLayers.length) {
            tbody.innerHTML = '<tr><td colspan="6" class="j2b-muted">No armor or equipment layers detected.</td></tr>';
            return;
        }
        tbody.innerHTML = state.armorLayers.map(a => `<tr>
            <td><code>${esc(a.assetId)}</code></td>
            <td>${esc(a.source)}</td>
            <td><code>${esc(a.humanoidTexture || '-')}</code></td>
            <td><code>${esc(a.leggingsTexture || '-')}</code></td>
            <td><code>${esc(a.wingsTexture || '-')}</code></td>
            <td>${a.dyeable ? 'Yes' : 'No'}</td>
        </tr>`).join('');
    }

    async function selectItem(key) {
        state.selectedKey = key;
        $$('.j2b-item-card').forEach(c => c.classList.toggle('selected', c.dataset.key === key));
        const row = state.items.find(it => it.key === key);
        if (!row) return;

        $('#j2b-prop-empty').hidden = true;
        $('#j2b-prop-body').hidden = false;
        if ($('#prop-sync-status')) {
            $('#prop-sync-status').hidden = false;
            $('#prop-sync-status').textContent = 'Auto-synced ✓';
            $('#prop-sync-status').className = 'j2b-sync-pill ok';
        }
        $('#btn-rerender-icon').disabled = false;

        $('#prop-bid').textContent = row.bedrockId;
        $('#prop-src').textContent = row.source;
        $('#prop-base').textContent = row.baseItem;
        $('#prop-model').textContent = row.modelRef;
        $('#prop-name').value = row.displayName;
        if ($('#prop-included')) $('#prop-included').checked = !row.excluded;
        $('#prop-handheld').checked = !!row.isHandheld;
        $('#prop-hide-fp').checked = !!row.hideFp;
        $('#j2b-sel-icon').src = row.iconDataUrl || '';

        try {
            const [payloads, inspect] = await Promise.all([
                invoke('j2b_get_preview_models', { keys: [key], includeAnimations: true }),
                invoke('j2b_inspect_item', { key }),
            ]);
            state.inspectData = inspect;
            renderCodeView();
            if (state.orbit && payloads && payloads[0]) {
                await state.orbit.setModel(payloads[0]);
                const animBtn = $('#btn-toggle-anim');
                if (animBtn) {
                    const hasAnim = state.orbit.hasAnimations();
                    animBtn.hidden = !hasAnim;
                    animBtn.textContent = state.orbit.animPlaying ? 'Pause Anim' : 'Play Anim';
                }
            }
        } catch (err) {
            toast(`Inspect failed: ${err}`, 'error');
        }
    }

    function setCodeStatus(text, kind) {
        const el = $('#j2b-code-status');
        if (!el) return;
        el.textContent = text || '';
        el.className = 'j2b-code-status' + (kind ? ' ' + kind : '');
    }

    function renderCodeView() {
        const ed = $('#j2b-code-view');
        if (!ed) return;
        ed.classList.remove('invalid');
        if (!state.inspectData) {
            ed.value = '';
            ed.disabled = true;
            setCodeStatus('Run Convert to inspect or live-edit generated JSON.', '');
            return;
        }
        const raw = state.codeTab === 'geo'
            ? state.inspectData.geometryJson
            : state.inspectData.attachableJson;
        if (!raw) {
            ed.value = state.codeTab === 'geo'
                ? '// No geometry file for this 2D item (uses item_texture.json)'
                : '// No attachable file for this item';
            ed.disabled = true;
            setCodeStatus('', '');
        } else {
            ed.value = raw;
            ed.disabled = false;
            setCodeStatus('Editable JSON · auto-syncs live', 'ok');
        }
    }

    /* ══════════════ Window & Event Wiring ══════════════ */

    function initWindow() {
        if (TAURI && TAURI.event && TAURI.event.listen) {
            TAURI.event.listen('j2b-progress', (ev) => {
                if (!ev || !ev.payload) return;
                setProgress(true, ev.payload.pct || 0, ev.payload.text || '');
                setStatus(ev.payload.text || '');
            }).catch(() => {});
        }
        if (window.GeyserPlatforms) {
            const sel = $('#j2b-geyser-platform');
            sel.innerHTML = window.GeyserPlatforms.optionsHtml(window.GeyserPlatforms.read());
            sel.addEventListener('change', () => window.GeyserPlatforms.write(sel.value));
        }

        // Titlebar window drag & controls
        if (appWindow) {
            $('#titlebar').addEventListener('mousedown', (e) => {
                if (e.button !== 0 || e.target.closest('.menubar, .tb-controls, .ws-switch, button, a, input')) return;
                if (e.detail === 2) { appWindow.toggleMaximize(); return; }
                appWindow.startDragging().catch(() => {});
            });
            $$('[data-wc]').forEach(b => b.addEventListener('click', () => {
                const a = b.dataset.wc;
                if (a === 'min') appWindow.minimize();
                else if (a === 'max') appWindow.toggleMaximize();
                else if (a === 'close') {
                    appWindow.close().catch(() => {});
                    setTimeout(() => { appWindow.destroy?.().catch(() => {}); }, 600);
                }
            }));
            // HUD / GUI Studio register onCloseRequested; after switching pages that handler is gone and
            // Tauri waits forever for it. Our own (no-op) handler lets X / Alt+F4 close the window again.
            if (appWindow.onCloseRequested) appWindow.onCloseRequested(() => {}).catch(() => {});
        }

        // Menubar dropdowns
        $$('.menu-trigger').forEach(btn => btn.addEventListener('click', (e) => {
            e.stopPropagation();
            const menu = btn.closest('.menu');
            const wasOpen = menu.classList.contains('open');
            $$('.menu.open').forEach(m => m.classList.remove('open'));
            if (!wasOpen) menu.classList.add('open');
        }));
        document.addEventListener('click', () => $$('.menu.open').forEach(m => m.classList.remove('open')));

        // Workspace switcher
        $('#ws-switch').addEventListener('click', (e) => {
            const b = e.target.closest('[data-ws]');
            if (!b) return;
            if (b.dataset.ws === 'hud') window.location.href = 'index.html';
            else if (b.dataset.ws === 'gui') window.location.href = 'gui.html';
            else if (b.dataset.ws === 'dlg') window.location.href = 'dialogue.html';
        });

        function switchMainTab(tab) {
            $$('#j2b-tabs [data-tab]').forEach(x => x.classList.toggle('active', x.dataset.tab === tab));
            $$('#toolstrip [data-tool-tab]').forEach(x => x.classList.toggle('active', x.dataset.toolTab === tab));
            $$('.j2b-pane').forEach(p => p.classList.toggle('active', p.dataset.pane === tab));
            $('#j2b-item-filters').hidden = tab !== 'items';
        }

        // Menu & toolstrip commands
        document.addEventListener('click', (e) => {
            const btn = e.target.closest('[data-cmd]');
            if (!btn) return;
            const cmd = btn.dataset.cmd;
            if (cmd === 'add-zip') addSource('zip');
            else if (cmd === 'add-folder') addSource('folder');
            else if (cmd === 'convert') runConvertAndRender();
            else if (cmd === 'export') exportZip();
            else if (cmd === 'zip-guide') { const m = $('#j2b-zip-guide-modal'); if (m) m.hidden = false; }
            else if (cmd.startsWith('tab-')) switchMainTab(cmd.slice(4));
            else if (cmd === 'to-hud') window.location.href = 'index.html';
            else if (cmd === 'to-gui') window.location.href = 'gui.html';
            else if (cmd === 'to-dlg') window.location.href = 'dialogue.html';
            else if (cmd === 'exit' && appWindow) { appWindow.close().catch(() => {}); setTimeout(() => { appWindow.destroy?.().catch(() => {}); }, 600); }
        });

        $$('#toolstrip [data-tool-tab]').forEach(b => b.addEventListener('click', () => {
            switchMainTab(b.dataset.toolTab);
        }));

        // Left dock lower tabs (Features / Packs / Stats)
        $('#j2b-left-tabs')?.addEventListener('click', (e) => {
            const b = e.target.closest('[data-ltab]');
            if (!b) return;
            const ltab = b.dataset.ltab;
            $$('#j2b-left-tabs [data-ltab]').forEach(x => x.classList.toggle('active', x === b));
            $$('.j2b-ltab-pane').forEach(p => p.classList.toggle('active', p.dataset.lpane === ltab));
        });

        // Resizable vertical dock dividers (matching HUD & GUI Studio)
        function wireVerticalResizer(resizerSel, targetSel, side, minW, maxW, defW) {
            const resizer = $(resizerSel);
            const target = $(targetSel);
            if (!resizer || !target) return;
            resizer.addEventListener('dblclick', () => {
                target.style.width = `${defW}px`;
            });
            resizer.addEventListener('mousedown', (e) => {
                if (e.button !== 0) return;
                e.preventDefault();
                const startX = e.clientX;
                const startW = target.getBoundingClientRect().width;
                resizer.classList.add('dragging');
                document.body.classList.add('kz-resizing-col');
                const onMove = (ev) => {
                    const dx = ev.clientX - startX;
                    const next = side === 'left' ? startW + dx : startW - dx;
                    target.style.width = `${Math.max(minW, Math.min(maxW, Math.round(next)))}px`;
                };
                const onUp = () => {
                    resizer.classList.remove('dragging');
                    document.body.classList.remove('kz-resizing-col');
                    window.removeEventListener('mousemove', onMove);
                    window.removeEventListener('mouseup', onUp);
                };
                window.addEventListener('mousemove', onMove);
                window.addEventListener('mouseup', onUp);
            });
        }
        wireVerticalResizer('#j2b-left-resizer', '#j2b-left-dock', 'left', 220, 400, 276);
        wireVerticalResizer('#j2b-dock-resizer', '#dock', 'right', 260, 460, 320);

        // Track option changes so Export auto-re-converts cleanly if user tweaks features after auto-convert
        ['#j2b-pack-name', '#j2b-namespace', '#j2b-mapping-ver', '#j2b-geyser-platform',
         '#opt-anim', '#opt-armor', '#opt-blocks', '#opt-fonts', '#opt-sounds',
         '#opt-more-rows', '#opt-bedrock-hex', '#opt-hide-fp', '#opt-norm-fp',
         '#opt-shorten', '#opt-icon-size'].forEach(sel => {
            const el = $(sel);
            if (el) el.addEventListener('change', () => { if (state.converted) markOptionsDirty(true); });
        });

        // Buttons
        async function clearAllSession() {
            state.sources = [];
            state.items = [];
            state.armorLayers = [];
            state.selectedKey = null;
            state.inspectData = null;
            state.scanned = false;
            state.converted = false;
            markOptionsDirty(false);
            state.mergePacks = [];
            state.extraBbmodels = [];
            state.autoBbmodels = [];

            await invoke('j2b_clear_session').catch(() => {});

            $('#j2b-pack-title').textContent = 'Java-to-Bedrock Converter';
            $('#j2b-eco-badges').innerHTML = '';
            renderMergeSidebar();
            renderBbmodelSidebar();
            ['#st-items', '#st-3d', '#st-sheets', '#st-anim', '#st-armor', '#st-blocks', '#st-fonts', '#st-sounds']
                .forEach(s => { if ($(s)) $(s).textContent = '0'; });
            updateSummaryFooters(0, 0, 0, 0);
            ['#tab-count-items', '#tab-count-gui', '#tab-count-emoji', '#tab-count-armor', '#tab-count-warn']
                .forEach(s => { if ($(s)) $(s).textContent = '0'; });
            $('#j2b-report-text').textContent = 'Add a pack to generate a conversion report.';
            $('#j2b-search').value = '';
            $('#j2b-filter-dim').value = 'all';

            $('#j2b-prop-empty').hidden = false;
            $('#j2b-prop-body').hidden = true;
            if ($('#prop-sync-status')) $('#prop-sync-status').hidden = true;
            $('#j2b-sel-icon').removeAttribute('src');
            $('#btn-rerender-icon').disabled = true;
            if ($('#j2b-code-view')) {
                $('#j2b-code-view').value = '';
                $('#j2b-code-view').disabled = true;
            }
            setCodeStatus('', '');
            if ($('#btn-toggle-anim')) $('#btn-toggle-anim').hidden = true;
            if (state.orbit) await state.orbit.setModel(null);
            if (window.J2BGuiEmoji && window.J2BGuiEmoji.reset) window.J2BGuiEmoji.reset();
            if (window.J2BTooltip) window.J2BTooltip.reset();

            renderSources();
            renderItemGrid();
            renderArmorTable();
            syncActionButtons();
            setProgress(false, 0, '');
            setStatus('Cleared — ready for a new pack');
        }

        $('#btn-add-zip').addEventListener('click', () => addSource('zip'));
        $('#btn-add-folder').addEventListener('click', () => addSource('folder'));
        $('#btn-empty-add-zip')?.addEventListener('click', () => addSource('zip'));
        $('#btn-empty-add-folder')?.addEventListener('click', () => addSource('folder'));
        $('#btn-clear-sources').addEventListener('click', () => { clearAllSession(); });
        $('#j2b-source-list').addEventListener('click', (e) => {
            const rm = e.target.closest('[data-rm]');
            if (!rm) return;
            state.sources.splice(Number(rm.dataset.rm), 1);
            if (!state.sources.length) {
                clearAllSession();
            } else {
                renderSources();
                scanSources({ autoConvert: true });
            }
        });

        $('#btn-scan').addEventListener('click', () => scanSources({ autoConvert: true }));
        $('#btn-convert').addEventListener('click', () => runConvertAndRender());
        $('#btn-export').addEventListener('click', exportZip);

        $('#btn-pick-merge').addEventListener('click', async () => {
            const picked = await invoke('j2b_pick_source', { kind: 'mcpack' }).catch(() => null);
            if (picked && !state.mergePacks.includes(picked)) {
                state.mergePacks.push(picked);
                renderMergeSidebar();
                if (state.converted) markOptionsDirty(true);
            }
        });

        $('#btn-bb-folder')?.addEventListener('click', async () => {
            const picked = await invoke('j2b_pick_source', { kind: 'folder' }).catch(() => null);
            if (picked && !state.extraBbmodels.includes(picked)) {
                state.extraBbmodels.push(picked);
                renderBbmodelSidebar();
                if (state.converted) markOptionsDirty(true);
            }
        });

        $('#btn-bb-file')?.addEventListener('click', async () => {
            const picked = await invoke('j2b_pick_source', { kind: 'bbmodel' }).catch(() => null);
            if (picked && !state.extraBbmodels.includes(picked)) {
                state.extraBbmodels.push(picked);
                renderBbmodelSidebar();
                if (state.converted) markOptionsDirty(true);
            }
        });

        async function refreshVanillaStatus() {
            const el = $('#j2b-vanilla-label');
            if (!el) return;
            try {
                const res = await invoke('j2b_get_vanilla_status');
                if (res && res.loaded) {
                    el.textContent = `Auto: ${res.label} (${res.fileCount} assets)`;
                    el.title = res.path || res.label;
                } else {
                    el.textContent = 'Not detected — click Change… to pick .jar/.zip';
                }
            } catch (_) {
                el.textContent = 'Unavailable';
            }
        }
        refreshVanillaStatus();

        const pickVanillaBtn = $('#btn-pick-vanilla');
        if (pickVanillaBtn) {
            pickVanillaBtn.addEventListener('click', async () => {
                try {
                    const res = await invoke('j2b_pick_vanilla_pack');
                    if (res && !res.cancelled && res.loaded) {
                        const el = $('#j2b-vanilla-label');
                        if (el) {
                            el.textContent = `${res.label} (${res.fileCount} assets)`;
                            el.title = res.path || res.label;
                        }
                        toast(`Loaded vanilla default assets: ${res.label}`, 'ok');
                        if (state.sources.length) await scanSources({ autoConvert: true });
                    }
                } catch (err) {
                    toast(`Failed to load vanilla pack: ${err}`, 'error');
                }
            });
        }

        // Tabs
        $('#j2b-tabs').addEventListener('click', (e) => {
            const b = e.target.closest('[data-tab]');
            if (!b) return;
            switchMainTab(b.dataset.tab);
        });

        $('#j2b-search').addEventListener('input', renderItemGrid);
        $('#j2b-filter-dim').addEventListener('change', renderItemGrid);

        $('#j2b-item-grid').addEventListener('click', (e) => {
            const card = e.target.closest('.j2b-item-card');
            if (card) selectItem(card.dataset.key);
        });

        // Inspector actions
        state.orbit = window.J2BRenderer ? new window.J2BRenderer.OrbitPreview($('#j2b-orbit-canvas')) : null;
        if (window.J2BGuiEmoji) window.J2BGuiEmoji.init({ invoke, toast });
        if (window.J2BTooltip) window.J2BTooltip.init({ invoke, toast });
        $('#btn-reset-cam').addEventListener('click', () => state.orbit && state.orbit.resetCamera());
        const toggleAnimBtn = $('#btn-toggle-anim');
        if (toggleAnimBtn) {
            toggleAnimBtn.addEventListener('click', () => {
                if (!state.orbit) return;
                const playing = state.orbit.toggleAnim();
                toggleAnimBtn.textContent = playing ? 'Pause Anim' : 'Play Anim';
            });
        }

        $('#btn-rerender-icon').addEventListener('click', async () => {
            if (!state.selectedKey || !window.J2BRenderer) return;
            try {
                const payloads = await invoke('j2b_get_preview_models', { keys: [state.selectedKey] });
                if (!payloads || !payloads[0]) return;
                const url = await window.J2BRenderer.renderIconDataUrl(payloads[0], Number($('#opt-icon-size').value) || 64);
                if (url) {
                    await invoke('j2b_submit_icons', { icons: { [payloads[0].iconKey]: url } });
                    const row = state.items.find(r => r.key === state.selectedKey);
                    if (row) row.iconDataUrl = url;
                    $('#j2b-sel-icon').src = url;
                    renderItemGrid();
                    toast('Icon re-rendered', 'ok');
                }
            } catch (err) {
                toast(String(err), 'error');
            }
        });

        $('#inp-replace-icon').addEventListener('change', (e) => {
            const file = e.target.files && e.target.files[0];
            if (!file || !state.selectedKey) return;
            const row = state.items.find(r => r.key === state.selectedKey);
            if (!row) return;
            const reader = new FileReader();
            reader.onload = async () => {
                const url = String(reader.result || '');
                await invoke('j2b_submit_icons', { icons: { [row.iconKey]: url } });
                row.iconDataUrl = url;
                $('#j2b-sel-icon').src = url;
                renderItemGrid();
                toast('Custom PNG icon applied', 'ok');
            };
            reader.readAsDataURL(file);
            e.target.value = '';
        });

        let tweakTimer = null;
        function setPropSync(text, kind) {
            const el = $('#prop-sync-status');
            if (!el) return;
            el.hidden = false;
            el.textContent = text;
            el.className = 'j2b-sync-pill' + (kind ? ' ' + kind : '');
        }
        async function syncItemTweakNow() {
            const key = state.selectedKey;
            if (!key) return;
            const row = state.items.find(r => r.key === key);
            if (!row) return;
            const nextName = ($('#prop-name').value || '').trim() || row.displayName;
            const nextHandheld = $('#prop-handheld').checked;
            const nextHideFp = $('#prop-hide-fp').checked;
            const nextExcluded = $('#prop-included') ? !$('#prop-included').checked : false;

            row.displayName = nextName;
            row.isHandheld = nextHandheld;
            row.hideFp = nextHideFp;
            row.excluded = nextExcluded;
            renderItemGrid();
            setPropSync('Syncing…', 'busy');
            try {
                const res = await invoke('j2b_tweak_item', {
                    key,
                    displayName: nextName,
                    isHandheld: nextHandheld,
                    hideFp: nextHideFp,
                    excluded: nextExcluded,
                });
                if (res && typeof res.itemsConverted === 'number') {
                    $('#st-items').textContent = res.itemsConverted;
                    $('#tab-count-items').textContent = res.itemsConverted;
                }
                if (res && state.inspectData && state.selectedKey === key) {
                    if (res.attachableJson != null) state.inspectData.attachableJson = res.attachableJson;
                    if (res.geometryJson != null) state.inspectData.geometryJson = res.geometryJson;
                    renderCodeView();
                }
                setPropSync('Auto-synced ✓', 'ok');
            } catch (err) {
                setPropSync('Sync error', 'err');
                toast(String(err), 'error');
            }
        }
        function scheduleItemTweak(immediate) {
            if (tweakTimer) clearTimeout(tweakTimer);
            if (immediate) {
                syncItemTweakNow();
            } else {
                setPropSync('Syncing…', 'busy');
                tweakTimer = setTimeout(() => {
                    tweakTimer = null;
                    syncItemTweakNow();
                }, 220);
            }
        }

        $('#prop-name').addEventListener('input', () => scheduleItemTweak(false));
        $('#prop-handheld').addEventListener('change', () => scheduleItemTweak(true));
        $('#prop-hide-fp').addEventListener('change', () => scheduleItemTweak(true));
        if ($('#prop-included')) {
            $('#prop-included').addEventListener('change', () => scheduleItemTweak(true));
        }

        let jsonEditTimer = null;
        $('#j2b-code-view').addEventListener('input', () => {
            const ed = $('#j2b-code-view');
            const key = state.selectedKey;
            const tab = state.codeTab;
            if (!ed || ed.disabled || !key || !state.inspectData) return;
            const raw = ed.value;
            try {
                JSON.parse(raw);
            } catch (err) {
                ed.classList.add('invalid');
                setCodeStatus(`Invalid JSON: ${err.message}`, 'err');
                return;
            }
            ed.classList.remove('invalid');
            setCodeStatus('Syncing JSON…', '');
            if (jsonEditTimer) clearTimeout(jsonEditTimer);
            jsonEditTimer = setTimeout(async () => {
                jsonEditTimer = null;
                try {
                    await invoke('j2b_update_item_json', { key, kind: tab, jsonText: raw });
                    if (state.inspectData && state.selectedKey === key) {
                        if (tab === 'geo') state.inspectData.geometryJson = raw;
                        else state.inspectData.attachableJson = raw;
                    }
                    setCodeStatus('Valid JSON · Auto-synced ✓', 'ok');
                } catch (err) {
                    ed.classList.add('invalid');
                    setCodeStatus(String(err), 'err');
                }
            }, 300);
        });

        $$('.j2b-code-tabs button').forEach(b => b.addEventListener('click', () => {
            state.codeTab = b.dataset.code;
            $$('.j2b-code-tabs button').forEach(x => x.classList.toggle('active', x === b));
            renderCodeView();
        }));

        // Zip Bundle Setup Guide Modal
        const guideModal = $('#j2b-zip-guide-modal');
        const closeGuide = () => { if (guideModal) guideModal.hidden = true; };
        const btnGuide = $('#btn-zip-guide');
        if (btnGuide && guideModal) {
            btnGuide.addEventListener('click', () => { guideModal.hidden = false; });
            $('#btn-close-zip-guide')?.addEventListener('click', closeGuide);
            $('#btn-ok-zip-guide')?.addEventListener('click', closeGuide);
            guideModal.addEventListener('click', (e) => { if (e.target === guideModal) closeGuide(); });
        }

        // Keyboard shortcuts
        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape' && guideModal && !guideModal.hidden) { closeGuide(); return; }
            if (e.key === 'F1') { e.preventDefault(); if (guideModal) guideModal.hidden = false; return; }
            if (e.ctrlKey && e.key.toLowerCase() === 'o') { e.preventDefault(); addSource('zip'); }
            else if (e.ctrlKey && e.key.toLowerCase() === 'e' && !$('#btn-export').disabled) { e.preventDefault(); exportZip(); }
            else if (e.key === 'F5' && !$('#btn-convert').disabled) { e.preventDefault(); runConvertAndRender(); }
        });
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', initWindow);
    else initWindow();
})();
