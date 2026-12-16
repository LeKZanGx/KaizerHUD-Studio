/* ========================================
   GUI Studio — window, menus, shortcuts, open / save / export dialogs
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const M = GS.Model, E = GS.Editor, B = GS.Backend;
    const $ = (s, r) => (r || document).querySelector(s);
    const $$ = (s, r) => Array.from((r || document).querySelectorAll(s));
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    const TAURI = window.__TAURI__;
    const appWindow = TAURI && TAURI.window ? TAURI.window.getCurrentWindow() : null;
    const CUR_KEY = 'kz_gui_current_project';

    /* ───────────── toast ───────────── */
    let toastTimer = null;
    GS.toast = function (msg, kind) {
        const t = $('#gs-toast');
        t.textContent = msg;
        t.className = 'gs-toast show' + (kind === 'error' ? ' error' : kind === 'ok' ? ' ok' : '');
        clearTimeout(toastTimer);
        toastTimer = setTimeout(() => t.classList.remove('show'), kind === 'error' ? 5000 : 2600);
    };

    /* ───────────── document state ─────────────
       Doc is the ACTIVE tab. Every tab is one GUI set: its own project (menus, namespace, pictures),
       undo history and selection. Switching tabs swaps them in and out of the editor. */
    const TABS_KEY = 'kz_gui_open_tabs';
    const Doc = {
        id: null, name: 'Untitled GUI', dirty: false,
        markDirty() { if (!this.dirty) { this.dirty = true; refreshDoc(); } },
        markSaved(id, name) { this.id = id; if (name) this.name = name; this.dirty = false; refreshDoc(); }
    };
    const Tabs = { list: [], active: 0 };

    function newTab(project, id, name) {
        return { id: id || null, name: name || 'Untitled GUI', dirty: false, project: M.normalize(project), history: new M.History(120), menuIndex: 0, selected: null };
    }
    /** Copies the editor + Doc state into the active tab */
    function stashActive() {
        const t = Tabs.list[Tabs.active];
        if (!t) return;
        t.id = Doc.id; t.name = Doc.name; t.dirty = Doc.dirty; t.rev = Doc.rev;
        t.project = E.project; t.history = E.history; t.menuIndex = E.menuIndex; t.selected = E.selected;
    }
    /** Shows tab i (the previous one must be stashed already) */
    function showTab(i) {
        const t = Tabs.list[i];
        if (!t) return;
        Tabs.active = i;
        if (E.previewMode) E.togglePreview();
        E.project = t.project;
        E.history = t.history;
        E.menuIndex = Math.max(0, Math.min(t.menuIndex || 0, t.project.menus.length - 1));
        E.selected = t.selected;
        E.propsMode = null;
        E.previewVars = {};
        Doc.id = t.id; Doc.name = t.name; Doc.dirty = t.dirty; Doc.rev = t.rev || 0;
        E.renderAll();
        E.zoomFit();
        refreshDoc();
    }
    function switchTab(i) {
        if (i === Tabs.active || !Tabs.list[i]) return;
        if (autoTimer) autoSaveNow();   // a pending Auto Save belongs to the tab being left
        stashActive();
        showTab(i);
    }
    function openProjects() { stashActive(); return Tabs.list.map(t => t.project); }
    /** A namespace no other open tab uses: base, base_2, base_3 … */
    function uniqueNamespace(base, except) {
        const used = new Set(Tabs.list.filter(t => t !== except).map(t => t.project.namespace));
        if (!used.has(base)) return base;
        let n = 2;
        while (used.has(`${base}_${n}`)) n++;
        return `${base}_${n}`;
    }
    /** The lowest Bedrock form slot no other open tab uses (16 slots; see gs_export.js) */
    function freeSlot(except) {
        const X = GS.Export;
        const used = new Set(Tabs.list.filter(t => t !== except).map(t => X.formSlotOf(t.project)));
        for (let s = 0; s < X.GUI_FORM_SLOTS; s++) if (!used.has(s)) return s;
        return 0;
    }
    function freshProject() {
        const p = M.newProject();
        p.namespace = uniqueNamespace('kaizerui');
        p.settings.bedrockFormSlot = freeSlot();
        return p;
    }
    function addTab(project, id, name) {
        stashActive();
        const t = newTab(project, id, name);
        Tabs.list.push(t);
        // two open sets must not share a Bedrock form slot (their packs would hide each other)
        const X = GS.Export;
        if (Tabs.list.some(o => o !== t && X.formSlotOf(o.project) === X.formSlotOf(t.project))) {
            t.project.settings.bedrockFormSlot = freeSlot(t);
            if (id) { t.dirty = true; GS.toast(`"${t.name}" moved to Bedrock form slot ${t.project.settings.bedrockFormSlot} (another tab used its slot) — save it.`); }
        }
        showTab(Tabs.list.length - 1);
        return t;
    }
    async function closeTab(i) {
        stashActive();
        const t = Tabs.list[i];
        if (!t) return;
        if (t.dirty && !(await window.kzConfirm(`"${t.name}" has unsaved changes.\n\nClose this tab anyway?`))) return;
        Tabs.list.splice(i, 1);
        if (!Tabs.list.length) Tabs.list.push(newTab(freshProject()));
        let next = Tabs.active;
        if (i < Tabs.active) next = Tabs.active - 1;
        else if (i === Tabs.active) next = Math.min(i, Tabs.list.length - 1);
        showTab(next);
    }
    function anyDirty() { stashActive(); return Tabs.list.some(t => t.dirty); }

    function renderTabs() {
        const host = $('#gs-tabs');
        if (!host) return;
        host.innerHTML = Tabs.list.map((t, i) => {
            const on = i === Tabs.active;
            const name = on ? Doc.name : t.name;
            const dirty = on ? Doc.dirty : t.dirty;
            const ns = (on ? E.project : t.project).namespace;
            return `<div class="doc-tab${on ? ' active' : ''}${dirty ? ' dirty' : ''}" data-tab="${i}" title="${esc(name)} — namespace ${esc(ns)}">
                <img src="img/favicon.png" alt="" /><span class="kz-tab-name">${esc(name)}</span><span class="kz-tab-ns">${esc(ns)}</span>
                <span class="kz-tab-dirty">●</span>
                <button class="kz-tab-close" data-tab-close="${i}" title="Close tab">×</button></div>`;
        }).join('');
        const act = host.querySelector('.doc-tab.active');
        if (act && act.scrollIntoView) act.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    }
    function saveOpenTabs() {
        try {
            const ids = Tabs.list.map((t, i) => (i === Tabs.active ? Doc.id : t.id)).filter(Boolean);
            const activeId = Doc.id;
            localStorage.setItem(TABS_KEY, JSON.stringify({ ids, active: activeId }));
        } catch (e) { /* ignore */ }
    }
    function refreshDoc() {
        $('#doc-title').textContent = Doc.name;
        document.title = `${Doc.name}${Doc.dirty ? ' •' : ''} — GUI Studio`;
        document.body.classList.toggle('is-dirty', Doc.dirty);
        $('#gs-save-state').textContent = (Doc.dirty ? 'Unsaved changes' : (Doc.id ? 'Saved' : 'Ready')) + (autoSave ? ' · Auto Save' : '');
        const chk = $('#gs-autosave-check');
        if (chk) chk.classList.toggle('on', autoSave);
        try { if (Doc.id) localStorage.setItem(CUR_KEY, Doc.id); else localStorage.removeItem(CUR_KEY); } catch (e) { /* ignore */ }
        renderTabs();
        saveOpenTabs();
    }
    E.onChange = () => { Doc.rev = ++revCounter; Doc.markDirty(); renderTabs(); scheduleAutoSave(); };

    /* ───────────── File → Auto Save (off by default) ─────────────
       On: a saved project is saved again ~1 s after each change (a never-saved one still waits for
       Save, which asks for its name). rev = last change, so a save never hides a newer change. */
    const AUTOSAVE_KEY = 'kz_gui_autosave';
    let autoSave = false;
    try { autoSave = localStorage.getItem(AUTOSAVE_KEY) === '1'; } catch (e) { /* ignore */ }
    let revCounter = 0;
    let autoTimer = null;
    function scheduleAutoSave() {
        if (!autoSave) return;
        clearTimeout(autoTimer);
        autoTimer = setTimeout(autoSaveNow, 1000);
    }
    /** Saves the active tab now if it has a name (Auto Save) */
    function autoSaveNow() {
        clearTimeout(autoTimer);
        autoTimer = null;
        if (!autoSave || !Doc.dirty || !Doc.id) return;
        const tab = Tabs.list[Tabs.active];
        const id = Doc.id, name = Doc.name, rev = Doc.rev;
        B.update(id, name, projectData()).then(() => {
            if (Tabs.list[Tabs.active] === tab) { if (Doc.rev === rev) Doc.markSaved(id); }
            else if (tab && tab.rev === rev) { tab.dirty = false; renderTabs(); }
        }).catch(err => GS.toast('Auto Save failed: ' + err.message, 'error'));
    }
    function setAutoSave(on) {
        autoSave = !!on;
        try { localStorage.setItem(AUTOSAVE_KEY, autoSave ? '1' : '0'); } catch (e) { /* ignore */ }
        refreshDoc();
        if (autoSave) autoSaveNow();
        GS.toast(autoSave ? 'Auto Save on — saved projects save every change by themselves' : 'Auto Save off — save with Ctrl+S', 'ok');
    }

    /* ───────────── modal helper ───────────── */
    function modal(title, bodyHtml, buttons, opts) {
        opts = opts || {};
        return new Promise(resolve => {
            const back = document.createElement('div');
            back.className = 'gs-modal';
            back.innerHTML = `<div class="gs-window ${opts.wide ? 'wide' : ''} ${opts.cls || ''}">
                <div class="gs-window-head"><span>${esc(title)}</span><button class="icon-btn small" data-close title="Close"><svg><use href="#g-close"/></svg></button></div>
                <div class="gs-window-body">${bodyHtml}</div>
                <div class="gs-window-foot">${(buttons || [['ok', 'Close', 'primary']]).map(b => `<button class="${b[2] === 'primary' ? 'primary-btn' : 'ghost-btn'}" data-btn="${b[0]}">${esc(b[1])}</button>`).join('')}</div>
              </div>`;
            const done = (v) => { back.remove(); document.removeEventListener('keydown', onKey, true); resolve(v); };
            const onKey = (e) => { if (e.key === 'Escape') { e.stopPropagation(); done(null); } };
            back.addEventListener('click', (e) => {
                if (e.target.closest('[data-close]')) return done(null);
                const b = e.target.closest('[data-btn]');
                if (b) done({ button: b.dataset.btn, root: back });
            });
            document.addEventListener('keydown', onKey, true);
            document.body.appendChild(back);
            if (opts.onOpen) opts.onOpen(back, done);
        });
    }
    GS.modal = modal;

    /* ───────────── open / save ───────────── */
    function projectData() {
        M.pruneImages(E.project);
        return E.project;
    }

    async function save(asNew) {
        let name = Doc.name;
        if (asNew || !Doc.id) {
            const n = await window.kzPrompt('GUI project name', Doc.id ? Doc.name + ' copy' : (Doc.name === 'Untitled GUI' ? 'My GUI' : Doc.name));
            if (n == null || !n.trim()) return false;
            name = n.trim();
        }
        try {
            if (Doc.id && !asNew) {
                await B.update(Doc.id, name, projectData());
                Doc.markSaved(Doc.id, name);
            } else {
                const r = await B.create(name, projectData());
                Doc.markSaved(r.projectId, name);
            }
            GS.toast('Saved', 'ok');
            return true;
        } catch (err) {
            GS.toast('Save failed: ' + err.message, 'error');
            return false;
        }
    }

    async function confirmDiscard(what) {
        if (!anyDirty()) return true;
        const names = Tabs.list.filter(t => t.dirty).map(t => `"${t.name}"`).join(', ');
        return window.kzConfirm(`You have unsaved changes in ${names}.\n\n${what} anyway?`);
    }

    /** A new GUI set in a new tab (its own menus, a namespace and Bedrock slot no other tab uses) */
    function newProject() {
        addTab(freshProject());
        GS.toast(`New GUI set "${E.project.namespace}" — each tab is its own set of menus`, 'ok');
    }

    /** The active tab is a blank, unsaved, untouched document (opening a project can reuse it) */
    function activeIsBlank() {
        return !Doc.id && !Doc.dirty && E.project.menus.length === 1 && !E.project.menus[0].elements.length;
    }

    function openProjectData(raw, fallbackName, id) {
        if (!raw || typeof raw !== 'object') throw new Error('Invalid JSON project file');
        const wrapped = raw.data && typeof raw.data === 'object' ? raw : null;
        const data = wrapped ? wrapped.data : raw;
        if (!Array.isArray(data.menus) && typeof data.namespace !== 'string') {
            throw new Error('This JSON file does not look like a GUI Studio project (missing "menus")');
        }
        const name = String(
            (wrapped && wrapped.name) || raw.name || raw.title || data.namespace || fallbackName || 'Imported GUI'
        ).trim() || 'Imported GUI';
        stashActive();
        if (activeIsBlank() && Tabs.list.length) {
            const i = Tabs.active;
            Tabs.list[i] = newTab(data, id || null, name);
            showTab(i);
            const X = GS.Export, t = Tabs.list[i];
            if (Tabs.list.some(o => o !== t && X.formSlotOf(o.project) === X.formSlotOf(t.project))) {
                t.project.settings.bedrockFormSlot = freeSlot(t);
                Doc.markDirty();
            }
        } else {
            addTab(data, id || null, name);
        }
        if (!id) Doc.markDirty();
        if (Tabs.list.some((t, i) => i !== Tabs.active && t.project.namespace === E.project.namespace)) {
            GS.toast(`Another open tab also uses the namespace "${E.project.namespace}" — change one before exporting them together.`, 'error');
        } else {
            GS.toast(id ? `Opened "${name}"` : `Imported "${name}" — press Ctrl+S to save`, 'ok');
        }
    }

    function importJsonProject() {
        const inp = document.createElement('input');
        inp.type = 'file';
        inp.accept = '.json,application/json';
        inp.onchange = async () => {
            const f = inp.files && inp.files[0];
            if (!f) return;
            try {
                const text = await f.text();
                const parsed = JSON.parse(text);
                const stem = f.name.replace(/\.json$/i, '');
                openProjectData(parsed, stem, null);
            } catch (err) {
                GS.toast('Could not import JSON: ' + err.message, 'error');
            }
        };
        inp.click();
    }

    function downloadJsonProject() {
        try {
            const data = projectData();
            const safe = String(data.namespace || Doc.name || 'kaizer_gui').replace(/[^a-zA-Z0-9_-]+/g, '_');
            const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = `${safe}.json`;
            a.click();
            setTimeout(() => URL.revokeObjectURL(url), 1000);
            GS.toast(`Downloaded ${safe}.json`, 'ok');
        } catch (err) {
            GS.toast('Download failed: ' + err.message, 'error');
        }
    }

    async function loadById(id, quiet) {
        stashActive();
        const open = Tabs.list.findIndex(t => t.id === id);
        if (open >= 0) { switchTab(open); return true; }
        try {
            const p = await B.get(id);
            const data = (p && p.data && typeof p.data === 'object') ? p.data : p;
            const name = (p && p.name) || (data && data.namespace) || id;
            const pid = (p && p._id) || id;
            if (activeIsBlank() && Tabs.list.length) {
                // replace the empty tab instead of leaving it behind
                const i = Tabs.active;
                Tabs.list[i] = newTab(data, pid, name);
                showTab(i);
                const X = GS.Export, t = Tabs.list[i];
                if (Tabs.list.some(o => o !== t && X.formSlotOf(o.project) === X.formSlotOf(t.project))) {
                    t.project.settings.bedrockFormSlot = freeSlot(t);
                    Doc.markDirty();
                }
            } else {
                addTab(data, pid, name);
            }
            if (Tabs.list.some((t, i) => i !== Tabs.active && t.project.namespace === E.project.namespace)) {
                GS.toast(`Another open tab also uses the namespace "${E.project.namespace}" — change one before exporting them together.`, 'error');
            } else if (!quiet) GS.toast(`Opened "${name}"`, 'ok');
            return true;
        } catch (err) {
            if (!quiet) GS.toast('Could not open: ' + err.message, 'error');
            return false;
        }
    }

    async function openDialog() {
        let list = [];
        try { list = await B.list(); } catch (err) { GS.toast(err.message, 'error'); return; }
        const fmt = (d) => { try { return new Date(d).toLocaleString(); } catch (e) { return d || ''; } };
        const body = list.length
            ? `<ul class="gs-open-list">${list.map(p => `<li data-id="${esc(p._id)}"><span><b>${esc(p.name)}</b><em>${esc(fmt(p.updatedAt))}</em></span>
                 <button class="icon-btn small danger" data-del="${esc(p._id)}" title="Delete"><svg><use href="#g-trash"/></svg></button></li>`).join('')}</ul>`
            : '<p class="gs-muted">No GUI projects yet. Use File → Save or Import .json below.</p>';
        const res = await modal('Open GUI Project', body, [['import', 'Import .json…', 'primary'], ['cancel', 'Cancel']], {
            wide: true,
            onOpen: (root, done) => {
                root.addEventListener('click', async (e) => {
                    const del = e.target.closest('[data-del]');
                    if (del) {
                        e.stopPropagation();
                        if (!(await window.kzConfirm('Delete this GUI project? This cannot be undone.'))) return;
                        try {
                            await B.remove(del.dataset.del);
                            del.closest('li').remove();
                            if (Doc.id === del.dataset.del) Doc.markSaved(null);
                            Tabs.list.forEach(t => { if (t.id === del.dataset.del) { t.id = null; t.dirty = true; } });
                            renderTabs();
                        } catch (err) { GS.toast(err.message, 'error'); }
                        return;
                    }
                    const li = e.target.closest('li[data-id]');
                    if (li) { done(null); loadById(li.dataset.id); }
                });
            }
        });
        if (res && res.button === 'import') importJsonProject();
    }

    /* ───────────── export ───────────── */
    /** Errors / warnings of one project as the Export window lists them (model + Bedrock UI check) */
    function exportCheck(p) {
        const problems = M.validate(p);
        let bedrockReport = null;
        if (!problems.some(x => x.level === 'error') && GS.Export && GS.Export.inspectBedrockUi) {
            try { bedrockReport = GS.Export.inspectBedrockUi(p); } catch (e) {
                bedrockReport = { valid: false, errors: [{ level: 'error', msg: 'Bedrock server_form check failed: ' + e.message }], warnings: [], totalControls: 0 };
            }
        }
        return {
            bedrockReport,
            errors: problems.filter(x => x.level === 'error').concat(bedrockReport ? bedrockReport.errors : []),
            warns: problems.filter(x => x.level !== 'error').concat(bedrockReport ? bedrockReport.warnings : [])
        };
    }

    async function exportDialog() {
        const p = E.project;
        stashActive();
        const multi = Tabs.list.length > 1;
        const X = GS.Export;
        const one = exportCheck(p);
        const { bedrockReport } = one;
        // every open tab, for "all open tabs together"
        const tabChecks = multi ? Tabs.list.map((t, i) => ({ t, i, c: i === Tabs.active ? one : exportCheck(t.project) })) : [];
        const allIssues = () => {
            const errors = [], warns = [];
            tabChecks.forEach(({ t, c }) => {
                c.errors.forEach(x => errors.push({ msg: `[${t.name}] ${x.msg}` }));
                c.warns.forEach(x => warns.push({ msg: `[${t.name}] ${x.msg}` }));
            });
            Tabs.list.forEach(t => Object.defineProperty(t.project, '__tabName', { value: t.name, configurable: true, enumerable: false }));
            X.bundleProblems(Tabs.list.map(t => t.project)).forEach(x => errors.push(x));
            return { errors, warns };
        };
        let scope = multi ? 'all' : 'one';
        const issuesOf = () => {
            if (scope === 'all') return allIssues();
            const owner = slotOwner(X.formSlotOf(p));
            const errors = owner ? one.errors.concat({ msg: `Bedrock form slot ${X.formSlotOf(p)} is used by the open tab "${owner}": pick a free slot below.` }) : one.errors;
            return { errors, warns: one.warns };
        };
        const issuesHtml = () => {
            const { errors, warns } = issuesOf();
            return (errors.length ? `<div class="gs-problems error"><b>Fix these first:</b><br>${errors.map(x => '• ' + esc(x.msg)).join('<br>')}</div>` : '')
                + (warns.length ? `<div class="gs-problems"><b>Check:</b><br>${warns.map(x => '• ' + esc(x.msg)).join('<br>')}</div>` : '');
        };
        const elCount = p.menus.reduce((n, m) => n + m.elements.length, 0);
        const gp = window.GeyserPlatforms;
        let geyserPlatform = gp ? gp.read() : (p.settings.geyserPlatform || 'spigot');
        const packLabel = () => {
            if (scope !== 'all') return p.namespace;
            const nss = Tabs.list.map(t => t.project.namespace);
            return nss.length <= 3 ? nss.join('+') : `${nss.slice(0, 2).join('+')}+${nss.length - 2}_more`;
        };
        const bedrockDestOf = (plat) => gp ? gp.packPath(plat, `KaizerUI_${packLabel()}.mcpack`) : `plugins/Geyser-Spigot/packs/KaizerUI_${packLabel()}.mcpack`;
        const geyserHintOf = (plat) => gp ? gp.get(plat).hint : "Drag this zip's plugins/ folder onto the server's plugins/ folder.";
        const bedrockCtrlLabel = bedrockReport
            ? `${bedrockReport.totalControls.toLocaleString()} ${bedrockReport.errors.length ? '✕' : bedrockReport.warnings.length ? '⚠' : '✓'}`
            : '—';
        const mySlot = X.formSlotOf(p);
        const slotOwner = (s) => { const o = Tabs.list.find((t, i) => i !== Tabs.active && X.formSlotOf(t.project) === s); return o ? o.name : ''; };
        const slotOptions = () => Array.from({ length: X.GUI_FORM_SLOTS }, (_, s) => {
            const owner = slotOwner(s);
            return `<option value="${s}" ${s === mySlot ? 'selected' : ''}>Slot ${s}${owner ? ` — used by "${esc(owner)}"` : ''}</option>`;
        }).join('');
        const pluginLine = () => scope === 'all'
            ? Tabs.list.map(t => `plugins/KaizerCore/gui/${t.project.namespace}/`).join('<br>')
            : `plugins/KaizerCore/gui/${p.namespace}/`;
        const body = `
            <div class="gs-summary">
              <div><span>Menus</span><b>${p.menus.length}</b></div>
              <div><span>Elements</span><b>${elCount}</b></div>
              <div><span>Bedrock UI</span><b title="Generated Bedrock server_form JSON UI controls">${esc(bedrockCtrlLabel)}</b></div>
              <div><span>Next pack version</span><b>${(M.int(p.packVersion, 0) || 0) + 1}</b></div>
            </div>
            ${multi ? `<fieldset class="gs-fieldset">
              <legend>What to export</legend>
              <label class="gs-check"><input type="radio" name="gs-export-scope" value="all" checked> <span><b>All ${Tabs.list.length} open tabs together</b> <em>— one zip, ONE Bedrock pack with every GUI set (recommended: nothing to layer wrongly)</em></span></label>
              <label class="gs-check"><input type="radio" name="gs-export-scope" value="one"> <span><b>Only this tab (${esc(Doc.name)})</b> <em>— its own Bedrock pack; it still works next to the other sets' packs</em></span></label>
            </fieldset>` : ''}
            <p class="gs-muted" id="gs-geyser-hint">${esc(geyserHintOf(geyserPlatform))}</p>
            <ul class="gs-export-list">
              <li><b id="gs-plugin-dest">${pluginLine()}</b> menus/*.yml + studio.yml (needs KaizerCore 1.0.9+)</li>
              <li><b id="gs-bedrock-dest">${esc(bedrockDestOf(geyserPlatform))}</b> Bedrock players (server form)</li>
              <li><b id="gs-java-dest"></b> Java players (menu pictures)</li>
            </ul>
            <fieldset class="gs-fieldset" style="min-width:0">
              <legend>Bedrock form slot of this GUI set</legend>
              <div style="display:grid;grid-template-columns:auto minmax(0,1fr);gap:6px 10px;align-items:center">
                <label class="gs-muted" for="gs-form-slot" style="white-space:nowrap">Slot</label>
                <select id="gs-form-slot" style="width:100%;min-width:0;max-width:100%;box-sizing:border-box">${slotOptions()}</select>
              </div>
              <p class="gs-muted small" style="margin:6px 0 0">Every GUI set (namespace) needs its own slot (16 in all), so separately installed GUI packs never hide each other on Bedrock.</p>
            </fieldset>
            <fieldset class="gs-fieldset" style="min-width:0">
              <legend>Geyser server (shared with HUD Studio)</legend>
              <div style="display:grid;grid-template-columns:auto minmax(0,1fr);gap:6px 10px;align-items:center">
                <label class="gs-muted" for="gs-geyser-platform" style="white-space:nowrap">Geyser on</label>
                <select id="gs-geyser-platform" style="width:100%;min-width:0;max-width:100%;box-sizing:border-box">${gp ? gp.optionsHtml(geyserPlatform) : '<option value="spigot">Spigot / Paper / Purpur / Folia — plugins/Geyser-Spigot/packs/</option>'}</select>
              </div>
            </fieldset>
            <fieldset class="gs-fieldset">
              <legend>Java resource pack goes into</legend>
              ${Object.entries(GS.Export.PACK_HOSTS).map(([k, h]) => `<label class="gs-check"><input type="radio" name="gs-pack-host" value="${k}" ${(p.settings.packHost || 'itemsadder') === k ? 'checked' : ''}> <span><b>${esc(h.label)}</b> <em>— ${esc(h.apply)}</em></span></label>`).join('')}
            </fieldset>
            ${(Tabs.list.some(t => (t.project.menus || []).some(m => m.javaMode === 'mouse'))) ? `<fieldset class="gs-fieldset" id="gs-mouse-opts">
              <legend>Real mouse &amp; Bedrock Dynamic HUD options</legend>
              <label class="gs-check"><input type="checkbox" id="gs-mouse-hide-warn" ${p.settings.mouseHideWarning !== false ? 'checked' : ''}> <span><b>Hide the yellow warning button [!]</b> <em>— replaces the game's dialog warning icon with a transparent pixel (applies to all dialogs on the server)</em></span></label>
              <div style="margin-top:8px;padding-top:8px;border-top:1px solid rgba(255,255,255,.08)">
                <div style="font-size:12px;font-weight:600;margin-bottom:6px">Bedrock hover tooltip frame</div>
                <div id="gs-tip-styles" style="display:flex;flex-wrap:wrap;gap:6px;align-items:center">
                  ${Object.entries(X.BEDROCK_TOOLTIP_STYLES || {}).map(([k, st]) => `<label style="display:inline-flex;align-items:center;gap:5px;padding:4px 8px;border-radius:4px;cursor:pointer;background:rgba(255,255,255,.05);border:1px solid ${(p.settings.bedrockTooltipStyle || 'kaizer_slate') === k ? st.border : 'rgba(255,255,255,.12)'};font-size:11px"><input type="radio" name="gs-tip-style" value="${k}" ${(p.settings.bedrockTooltipStyle || 'kaizer_slate') === k ? 'checked' : ''} style="margin:0"><span style="width:12px;height:12px;border-radius:2px;background:${st.fill};border:2px solid ${st.border};display:inline-block"></span><span>${esc(st.label)}</span></label>`).join('')}
                  <label style="display:inline-flex;align-items:center;gap:5px;padding:4px 8px;border-radius:4px;cursor:pointer;background:rgba(255,255,255,.05);border:1px solid ${(p.settings.bedrockTooltipStyle || 'kaizer_slate') === 'custom' ? '#38bdf8' : 'rgba(255,255,255,.12)'};font-size:11px"><input type="radio" name="gs-tip-style" value="custom" ${(p.settings.bedrockTooltipStyle || 'kaizer_slate') === 'custom' ? 'checked' : ''} style="margin:0"><span>Custom PNG…</span></label>
                </div>
                <div id="gs-tip-custom-row" style="display:${(p.settings.bedrockTooltipStyle || 'kaizer_slate') === 'custom' ? 'flex' : 'none'};gap:8px;align-items:center;margin-top:6px;font-size:11px">
                  <input type="file" id="gs-tip-file" accept="image/png" style="max-width:210px;font-size:11px">
                  <label style="display:inline-flex;align-items:center;gap:4px"><span>9-slice px:</span><input type="number" id="gs-tip-slice" min="2" max="16" value="${p.settings.bedrockTooltipSlice || 4}" style="width:46px"></label>
                  <span id="gs-tip-file-state" class="gs-muted">${p.settings.bedrockTooltipImage ? 'Custom PNG loaded' : 'Pick a 9-slice PNG'}</span>
                </div>
                <div id="gs-tip-preview" style="margin-top:8px;display:inline-block;padding:6px 10px;font-size:11px;line-height:1.35;color:#e2e8f0;image-rendering:pixelated"></div>
              </div>
            </fieldset>` : ''}
            <div id="gs-export-issues">${issuesHtml()}</div>
            <p class="gs-muted small">The server also needs the KaizerCore plugin: <code>plugins/KaizerCore</code> (build with <code>mvn package</code> there, or get the jar from GitHub Releases).</p>`;
        const destOf = (host) => {
            const h = X.PACK_HOSTS[host] || X.PACK_HOSTS.itemsadder;
            const nss = scope === 'all' ? Tabs.list.map(t => t.project.namespace) : [p.namespace];
            return h.dir ? Array.from(new Set(nss.map(ns => h.dir(ns)))).join(' · ') : `KaizerUI_${packLabel()}_java_pack.zip`;
        };
        let host = p.settings.packHost || 'itemsadder';
        let hideWarn = p.settings.mouseHideWarning !== false;
        let tipStyle = p.settings.bedrockTooltipStyle || 'kaizer_slate';
        let tipImage = p.settings.bedrockTooltipImage || '';
        let tipSlice = parseInt(p.settings.bedrockTooltipSlice, 10) || 4;
        const r = await modal('Export GUI', body, [['cancel', 'Cancel'], ['export', 'Export…', 'primary']], {
            onOpen: (root) => {
                const refreshTipPreview = () => {
                    const prev = root.querySelector('#gs-tip-preview');
                    const crow = root.querySelector('#gs-tip-custom-row');
                    if (crow) crow.style.display = tipStyle === 'custom' ? 'flex' : 'none';
                    if (!prev) return;
                    const st = (X.BEDROCK_TOOLTIP_STYLES && X.BEDROCK_TOOLTIP_STYLES[tipStyle]) || null;
                    if (tipStyle === 'custom' && tipImage) {
                        prev.style.background = `url(${tipImage}) center/100% 100% no-repeat`;
                        prev.style.border = '1px solid rgba(255,255,255,.2)';
                    } else if (st) {
                        prev.style.background = st.fill;
                        prev.style.border = `2px solid ${st.border}`;
                        prev.style.boxShadow = '0 0 0 1px #050810';
                    } else {
                        prev.style.background = '#0e1525';
                        prev.style.border = '2px solid #38bdf8';
                    }
                    prev.innerHTML = `<div style="color:${st ? st.accent : '#7dd3fc'};font-weight:700">Diamond Sword</div><div style="color:#94a3b8">Price: <span style="color:#f5c542">1,250$</span></div>`;
                };
                const refresh = () => {
                    root.querySelector('#gs-java-dest').textContent = destOf(host);
                    root.querySelector('#gs-bedrock-dest').textContent = bedrockDestOf(geyserPlatform);
                    root.querySelector('#gs-plugin-dest').innerHTML = pluginLine();
                    root.querySelector('#gs-export-issues').innerHTML = issuesHtml();
                    refreshTipPreview();
                    const btn = root.querySelector('[data-btn="export"]');
                    if (btn) btn.disabled = issuesOf().errors.length > 0;
                };
                refresh();
                root.querySelectorAll('[name="gs-pack-host"]').forEach(x => x.addEventListener('change', () => { host = x.value; refresh(); }));
                const hw = root.querySelector('#gs-mouse-hide-warn');
                if (hw) hw.addEventListener('change', () => { hideWarn = hw.checked; });
                root.querySelectorAll('[name="gs-tip-style"]').forEach(x => x.addEventListener('change', () => {
                    tipStyle = x.value;
                    root.querySelectorAll('#gs-tip-styles label').forEach(lb => {
                        const inp = lb.querySelector('input');
                        const st = inp && X.BEDROCK_TOOLTIP_STYLES && X.BEDROCK_TOOLTIP_STYLES[inp.value];
                        lb.style.borderColor = (inp && inp.checked) ? (st ? st.border : '#38bdf8') : 'rgba(255,255,255,.12)';
                    });
                    refreshTipPreview();
                }));
                const tf = root.querySelector('#gs-tip-file');
                if (tf) tf.addEventListener('change', () => {
                    const f = tf.files && tf.files[0];
                    if (!f) return;
                    const rd = new FileReader();
                    rd.onload = () => {
                        tipImage = String(rd.result || '');
                        const stEl = root.querySelector('#gs-tip-file-state');
                        if (stEl) stEl.textContent = f.name;
                        refreshTipPreview();
                    };
                    rd.readAsDataURL(f);
                });
                const ts = root.querySelector('#gs-tip-slice');
                if (ts) ts.addEventListener('change', () => { tipSlice = Math.max(2, Math.min(16, parseInt(ts.value, 10) || 4)); });
                root.querySelectorAll('[name="gs-export-scope"]').forEach(x => x.addEventListener('change', () => { scope = x.value; refresh(); }));
                const slotSel = root.querySelector('#gs-form-slot');
                if (slotSel) slotSel.addEventListener('change', () => {
                    p.settings.bedrockFormSlot = parseInt(slotSel.value, 10) || 0;
                    Doc.markDirty();
                    refresh();
                });
                const gSel = root.querySelector('#gs-geyser-platform');
                if (gSel) gSel.addEventListener('change', () => {
                    geyserPlatform = gSel.value;
                    root.querySelector('#gs-geyser-hint').textContent = geyserHintOf(geyserPlatform);
                    refresh();
                });
            }
        });
        if (!r || r.button !== 'export') return;
        if (issuesOf().errors.length) return;
        if (gp) geyserPlatform = gp.write(geyserPlatform);
        stashActive();
        const targets = scope === 'all' ? Tabs.list.slice() : [Tabs.list[Tabs.active]];
        // the slot is kept with the project, so the next export of this set uses the same one
        targets.forEach(t => {
            let changed = false;
            if (t.project.settings.packHost !== host) { t.project.settings.packHost = host; changed = true; }
            if ((t.project.settings.mouseHideWarning !== false) !== hideWarn) { t.project.settings.mouseHideWarning = hideWarn; changed = true; }
            if (t.project.settings.bedrockTooltipStyle !== tipStyle) { t.project.settings.bedrockTooltipStyle = tipStyle; changed = true; }
            if (t.project.settings.bedrockTooltipImage !== tipImage) { t.project.settings.bedrockTooltipImage = tipImage; changed = true; }
            if ((parseInt(t.project.settings.bedrockTooltipSlice, 10) || 4) !== tipSlice) { t.project.settings.bedrockTooltipSlice = tipSlice; changed = true; }
            if (!Number.isInteger(t.project.settings.bedrockFormSlot)) { t.project.settings.bedrockFormSlot = X.formSlotOf(t.project); changed = true; }
            if (changed) t.dirty = true;
        });
        Doc.dirty = Tabs.list[Tabs.active].dirty;
        refreshDoc();
        let out;
        const before = targets.map(t => ({ p: t.project, packUuids: t.project.packUuids, packVersion: t.project.packVersion }));
        const undo = () => before.forEach(b => Object.assign(b.p, { packUuids: b.packUuids, packVersion: b.packVersion }));
        try {
            GS.toast('Building export…');
            out = targets.length > 1
                ? await X.buildBundle(targets.map(t => t.project), { geyserPlatform })
                : await X.build(targets[0].project, { geyserPlatform });
        } catch (err) {
            undo();
            GS.toast(err.message, 'error');
            return;
        }
        if (!B.native()) {
            // Browser test mode: show what would be written
            const list = [...out.root.map(f => f.path), ...out.javaPack.map(f => out.javaPackName + ' › ' + f.path), ...out.bedrockPack.map(f => out.bedrockPackPath + ' › ' + f.path)];
            window.__gsLastExport = out;
            await modal('Export (browser test mode)', `<p>${list.length} files</p><pre class="gs-pre">${esc(list.join('\n'))}</pre>`);
            return;
        }
        try {
            const path = await B.exportZip({
                fileName: out.fileName,
                root: out.root,
                javaPack: out.javaPack,
                javaPackName: out.javaPackName,
                bedrockPack: out.bedrockPack,
                bedrockPackPath: out.bedrockPackPath
            });
            if (!path) { undo(); return; }
            GS.toast('Exported: ' + path, 'ok');
            // pack version / UUIDs changed: keep them with every exported project
            stashActive();
            for (const t of targets) {
                if (t.id) {
                    try { M.pruneImages(t.project); await B.update(t.id, t.name, t.project); t.dirty = false; } catch (e) { t.dirty = true; }
                } else t.dirty = true;
            }
            Doc.dirty = Tabs.list[Tabs.active].dirty;
            refreshDoc();
        } catch (err) {
            undo();
            GS.toast('Export failed: ' + err.message, 'error');
        }
    }

    /* ───────────── help ───────────── */
    function showHelp() {
        modal('GUI Studio Guide', `
          <div class="gs-help">
            <h4>What it makes</h4>
            <p>Mouse-driven menus for your server — no chest GUIs. One design works for both editions:</p>
            <ul>
              <li><b>Java</b> — the KaizerCore plugin shows the menu as holograms (TextDisplay) in front of the player. With PacketEvents the camera locks and the mouse moves a cursor; left click presses, sneak leaves.</li>
              <li><b>Bedrock</b> — the menu opens as a server form (Geyser / Floodgate). The pack redraws the form with your layout, so the real mouse and touch work.</li>
            </ul>
            <h4>Build a menu</h4>
            <ul>
              <li>Add panels, buttons and texts from the left toolbar (I / B / T). Drag to move. Drag a <b>corner</b> to resize in proportion (hold Shift to resize freely), or a <b>side</b> to stretch.</li>
              <li>A <b>Panel (I)</b> is a ready-made frame: pick its style, colour and opacity in Properties. It is drawn again at every size, so its edges stay sharp. <b>Panel / Shape / Icon / Picture</b> in Properties changes what it shows; Picture uses a file of your own (Shift+I adds one directly).</li>
              <li><b>Item / 3D Model (K)</b>: pick a Minecraft or plugin item, or a ModelEngine / BetterModel model, in one window.</li>
              <li>A <b>Button (B)</b> comes with a ready-made look: pick its style and colour in Properties, and its hover (and off) look is made for you. It also has a label and actions.</li>
              <li><b>Shapes (S)</b> make pictures in 2D or pixel style (rectangle, circle, star, heart…); a button's picture can be made the same way with <b>Preset…</b>. <b>Icons (O)</b>: two pixel icon sets work offline, or search every free icon set online (the licence is shown; icons that need credit are listed in the export README).</li>
              <li>Each menu page has an id. <code>open:&lt;id&gt;</code> on a button goes to another page.</li>
              <li>Press <b>P</b> to try the menu: hover and click like in game — animations play too.</li>
              <li><b>Motion</b>: a page has an <b>Opening</b> (the whole menu) and a <b>Cascade</b> (its parts appear one after another). Each element can have its own entrance, a loop (pulse, bob, spin…), and buttons a hover and click motion. Add several pictures or a GIF under <b>Animated picture</b> to make it play.</li>
            </ul>
            <h4>Button actions</h4>
            <table class="gs-table">
              <tr><td><code>player:spawn</code></td><td>run a command as the player</td></tr>
              <tr><td><code>console:give %player_name% diamond</code></td><td>run a command as the console</td></tr>
              <tr><td><code>open:shop</code></td><td>open another menu page</td></tr>
              <tr><td><code>close</code></td><td>close the menu</td></tr>
              <tr><td><code>message:&amp;aHello</code></td><td>chat message to the player</td></tr>
              <tr><td><code>sound:entity.player.levelup</code></td><td>play a sound</td></tr>
              <tr><td><code>server:lobby</code></td><td>send to a proxy server</td></tr>
            </table>
            <h4>Export and install</h4>
            <p>File → Export makes one zip. Its README says where each file goes. The server needs <b>KaizerCore</b> (in <code>plugins/KaizerCore</code>), Paper 1.21+, and for the best result PacketEvents, PlaceholderAPI, Geyser + Floodgate.</p>
          </div>`, null, { wide: true });
    }

    function showShortcuts() {
        const rows = [
            ['Ctrl+N / O / S', 'New / Open / Save'], ['Ctrl+Shift+S', 'Save As'], ['Ctrl+E', 'Export'],
            ['I / B / T', 'Add image / button / text'], ['H / L / K', 'Add player head / player model / item'], ['M', 'Menu from template'], ['Ctrl+M', 'New menu page'],
            ['Ctrl+Z / Ctrl+Y', 'Undo / Redo'], ['Ctrl+C / V / D', 'Copy / Paste / Duplicate'], ['Ctrl+G / Ctrl+Shift+G', 'Group / Ungroup (one set of PAPI conditions for many)'], ['Del', 'Delete'], ['Ctrl+A · Ctrl/Shift+click · drag on empty space', 'Select many (move, align, delete together)'],
            ['Arrows (Shift = 10px)', 'Move the selection'], ['Alt+Click', 'Select the element underneath'], ['Mouse wheel, Ctrl++ / −', 'Zoom (at the mouse)'], ['Space + drag / middle button', 'Move around'], ['Shift+Wheel', 'Scroll sideways'], ['Ctrl+0', 'Fit to window'],
            ['G', 'Snap to 4px'], ['P', 'Play preview'], ['Esc', 'Deselect / leave preview'], ['F1', 'Guide']
        ];
        modal('Keyboard Shortcuts', `<table class="gs-table">${rows.map(r => `<tr><td><kbd>${esc(r[0])}</kbd></td><td>${esc(r[1])}</td></tr>`).join('')}</table>`);
    }

    /* ───────────── workspace switch ───────────── */
    async function toWorkspace(target, label) {
        if (!(await confirmDiscard(`Switch to ${label}`))) return;
        Doc.dirty = false; // already confirmed
        Tabs.list.forEach(t => { t.dirty = false; });
        window.location.href = target;
    }

    /* ───────────── commands ───────────── */
    const commands = {
        'new': newProject,
        'open': openDialog,
        'import-json': importJsonProject,
        'export-json': downloadJsonProject,
        'save': () => save(false),
        'save-as': () => save(true),
        'toggle-autosave': () => setAutoSave(!autoSave),
        'projects-folder': () => B.openFolder().catch(err => GS.toast(err.message, 'error')),
        'export': exportDialog,
        'to-hud': () => toWorkspace('index.html', 'the HUD editor'),
        'to-j2b': () => toWorkspace('j2b.html', 'J2B Pack Converter'),
        'to-dlg': () => toWorkspace('dialogue.html', 'Dialogue Studio'),
        'exit': () => appWindow ? appWindow.close() : null,
        'undo': () => E.undo(),
        'redo': () => E.redo(),
        'copy': () => E.copy(),
        'paste': () => E.paste(),
        'duplicate': () => E.duplicate(),
        'group': () => E.groupSelection(),
        'ungroup': () => E.ungroupSelection(),
        'delete': () => E.remove(),
        'select-all': () => E.selectAll(),
        'center-h': () => E.center('h'),
        'center-v': () => E.center('v'),
        'fit-image': () => E.fitImage(),
        'deselect': () => { E.selected = null; E.propsMode = null; E.renderAll(); },
        'add-image': () => E.add('image'),       // Panel: a ready-made frame
        'add-picture': () => E.add('picture'),   // a picture file
        'add-pixel': () => E.addPixel(),         // draw one in Pixel Studio
        'add-button': () => E.add('button'),
        'add-text': () => E.add('text'),
        'add-head': () => E.add('player_head'),
        'add-model': () => E.add('player_model'),
        'add-item': () => E.add('item'),
        'add-custom-model': () => E.add('custom_model'),
        'add-input': () => E.add('input'),
        'add-control': () => E.addControl('slider'),
        'add-slider': () => E.addControl('slider'),
        'add-stepper': () => E.addControl('stepper'),
        'add-segmented': () => E.addControl('segmented'),
        'add-dropdown': () => E.addControl('dropdown'),
        'add-switch': () => E.addControl('switch'),
        'add-checkbox': () => E.addControl('checkbox'),
        'add-roulette': () => E.add('roulette'),
        'add-map': () => E.add('map'),
        'add-scroll-area': () => E.add('scroll_area'),
        'add-block': () => GS.Blocks && GS.Blocks.open(E),
        'custom-assets': () => GS.CustomAssets && GS.CustomAssets.openManagerDialog(() => E.renderAll()),
        'mc-assets': () => GS.Items && GS.Items.downloadDialog(),   // the editor redraws through GS.Items.onUpdate
        'add-shape': () => E.openAssets('shapes'),
        'add-icon': () => E.openAssets('icons'),
        'add-preset': () => E.openAssets('presets'),
        'add-menu': () => E.addMenu(),
        'templates': () => GS.TemplateDialog ? GS.TemplateDialog.open() : null,
        'dup-menu': () => E.duplicateMenu(),
        'del-menu': () => E.deleteMenu(),
        'layer-up': () => E.layer(1),
        'layer-down': () => E.layer(-1),
        'zoom-in': () => E.zoomStep(1),
        'zoom-out': () => E.zoomStep(-1),
        'zoom-fit': () => E.zoomFit(),
        'grid': () => { E.snap = !E.snap; E.renderStatus(); },
        'mouse-fold': () => {
            E.showMouseFold = !E.showMouseFold;
            try { localStorage.setItem('kz_gs_mouse_fold', E.showMouseFold ? '1' : '0'); } catch (err) {}
            E.renderCanvas(); E.renderStatus();
        },
        'preview': () => E.togglePreview(),
        'live': () => GS.Live && GS.Live.open(),
        'ui-flow': () => E.openFlowDialog(),
        'cursor-settings': () => { E.selected = null; E.propsMode = 'cursor'; E.renderAll(); },
        'fullscreen': () => appWindow ? appWindow.toggleMaximize() : null,
        'help': showHelp,
        'shortcuts': showShortcuts,
        'mcp-connect': () => window.KZMcp && window.KZMcp.openConnectDialog(),
        'check-updates': () => window.KZUpdater && window.KZUpdater.checkManual()
    };
    function run(cmd) {
        const why = GS.Mouse && GS.Mouse.toolOff(cmd, E.menu());
        if (why) { GS.toast(why, 'warn'); return; }
        const f = commands[cmd];
        if (f) { try { const r = f(); if (r && r.catch) r.catch(err => GS.toast(err.message, 'error')); } catch (err) { GS.toast(err.message, 'error'); } }
    }
    GS.run = run;

    /* ───────────── menus ───────────── */
    let menuOpen = false;
    function closeMenus() { $$('.menu.open').forEach(m => m.classList.remove('open')); menuOpen = false; }
    function setupMenus() {
        $$('.menu').forEach(menu => {
            const trigger = $('.menu-trigger', menu);
            trigger.addEventListener('mousedown', (e) => {
                e.preventDefault();
                const was = menu.classList.contains('open');
                closeMenus();
                if (!was) { menu.classList.add('open'); menuOpen = true; }
            });
            trigger.addEventListener('mouseenter', () => {
                if (menuOpen && !menu.classList.contains('open')) { closeMenus(); menu.classList.add('open'); menuOpen = true; }
            });
        });
        document.addEventListener('click', (e) => {
            const item = e.target.closest('[data-cmd]');
            if (!item) return;
            if (item.closest('.menu-pop')) closeMenus();
            run(item.dataset.cmd);
        });
        document.addEventListener('mousedown', (e) => { if (menuOpen && !e.target.closest('.menu')) closeMenus(); });
        window.addEventListener('blur', closeMenus);
        $('#gs-zoom').addEventListener('click', () => E.zoomFit());
        // GUI set tabs: click switches, × closes, middle click closes, + adds a new set
        const tabsEl = $('#gs-tabs');
        if (tabsEl) {
            tabsEl.addEventListener('click', (e) => {
                const c = e.target.closest('[data-tab-close]');
                if (c) { e.stopPropagation(); closeTab(parseInt(c.dataset.tabClose, 10)); return; }
                const t = e.target.closest('[data-tab]');
                if (t) switchTab(parseInt(t.dataset.tab, 10));
            });
            // many tabs: the mouse wheel scrolls them sideways
            tabsEl.addEventListener('wheel', (e) => {
                if (tabsEl.scrollWidth <= tabsEl.clientWidth || Math.abs(e.deltaY) < Math.abs(e.deltaX)) return;
                e.preventDefault();
                tabsEl.scrollLeft += e.deltaY;
            }, { passive: false });
            tabsEl.addEventListener('auxclick', (e) => {
                const t = e.target.closest('[data-tab]');
                if (t && e.button === 1) { e.preventDefault(); closeTab(parseInt(t.dataset.tab, 10)); }
            });
        }
        const addBtn = $('#gs-tab-add');
        if (addBtn) addBtn.addEventListener('click', () => newProject());
        $('#ws-switch').addEventListener('click', (e) => {
            const b = e.target.closest('[data-ws]');
            if (!b) return;
            if (b.dataset.ws === 'hud') toWorkspace('index.html', 'the HUD editor');
            else if (b.dataset.ws === 'j2b') toWorkspace('j2b.html', 'J2B Pack Converter');
            else if (b.dataset.ws === 'dlg') toWorkspace('dialogue.html', 'Dialogue Studio');
        });
    }

    /* ───────────── window ───────────── */
    function setupWindow() {
        if (!appWindow) { document.body.classList.add('no-native'); return; }
        $$('[data-wc]').forEach(b => b.addEventListener('click', () => {
            const a = b.dataset.wc;
            if (a === 'min') appWindow.minimize();
            else if (a === 'max') appWindow.toggleMaximize();
            else if (a === 'close') appWindow.close();
        }));
        const bar = $('#titlebar');
        bar.addEventListener('mousedown', (e) => {
            if (e.button !== 0 || e.target.closest('.menubar, .tb-controls, .ws-switch, button, a, input')) return;
            if (e.detail === 2) { appWindow.toggleMaximize(); return; }
            appWindow.startDragging().catch(() => { });
        });
        appWindow.onCloseRequested(async (event) => {
            if (!anyDirty()) return;
            const ok = await window.kzConfirm('You have unsaved changes in GUI Studio.\n\nClose anyway?');
            if (!ok) event.preventDefault();
        });
    }

    /* ───────────── keys ───────────── */
    function isTyping(e) {
        const t = e.target;
        return t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.tagName === 'SELECT' || t.isContentEditable);
    }
    function setupKeys() {
        document.addEventListener('keydown', (e) => {
            if (document.querySelector('.gs-modal, .kz-dlg-back, .kz-upd-back')) return;
            const ctrl = e.ctrlKey || e.metaKey;
            const k = e.key;
            if (ctrl) {
                const map = { n: 'new', o: 'open', e: 'export', m: 'add-menu', '0': 'zoom-fit', '=': 'zoom-in', '+': 'zoom-in', '-': 'zoom-out' };
                if (k.toLowerCase() === 's') { e.preventDefault(); run(e.shiftKey ? 'save-as' : 'save'); return; }
                if (map[k.toLowerCase()]) { e.preventDefault(); run(map[k.toLowerCase()]); return; }
                if (isTyping(e)) return;
                const map2 = { z: e.shiftKey ? 'redo' : 'undo', y: 'redo', c: 'copy', v: 'paste', d: 'duplicate', a: 'select-all', g: e.shiftKey ? 'ungroup' : 'group' };
                if (map2[k.toLowerCase()]) { e.preventDefault(); run(map2[k.toLowerCase()]); }
                return;
            }
            if (k === 'F1') { e.preventDefault(); run('help'); return; }
            if (k === 'F11') { e.preventDefault(); run('fullscreen'); return; }
            if (isTyping(e)) return;
            if (k === 'Escape') { if (E.previewMode) E.togglePreview(); else run('deselect'); return; }
            if (k === 'Delete' || k === 'Backspace') { e.preventDefault(); run('delete'); return; }
            const step = e.shiftKey ? 10 : 1;
            const arrows = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] };
            if (arrows[k] && E.selected) { e.preventDefault(); E.nudge(...arrows[k]); return; }
            const single = { i: 'add-image', b: 'add-button', t: 'add-text', h: 'add-head', l: 'add-model', k: 'add-item', s: 'add-shape', o: 'add-icon', g: 'grid', p: 'preview', m: 'templates' };
            if (k.toLowerCase() === 'i' && e.shiftKey && !e.altKey) { e.preventDefault(); run('add-picture'); return; }
            if (k.toLowerCase() === 'p' && e.shiftKey && !e.altKey) { e.preventDefault(); run('add-pixel'); return; }
            if (single[k.toLowerCase()] && !e.altKey) { e.preventDefault(); run(single[k.toLowerCase()]); }
        });
    }

    function setupTooltips() {
        $$('[data-tip]').forEach(b => { b.title = b.dataset.tip; });
    }

    /* ───────────── resizable panels ───────────── */
    function setupWidthResizer(opts) {
        const resizer = $(opts.resizer);
        const panel = $(opts.panel);
        if (!resizer || !panel) return;

        try {
            const saved = parseInt(localStorage.getItem(opts.storageKey), 10);
            if (saved >= opts.min && saved <= opts.max) panel.style.width = `${saved}px`;
        } catch (e) { /* ignore */ }

        let startX = 0, startW = 0;
        const clamp = (raw) => {
            const container = resizer.parentElement ? resizer.parentElement.getBoundingClientRect().width : window.innerWidth;
            const maxAllowed = Math.max(opts.min, Math.min(opts.max, container - 280));
            return Math.max(opts.min, Math.min(maxAllowed, Math.round(raw)));
        };

        const onMove = (e) => {
            const dx = e.clientX - startX;
            const next = clamp(opts.side === 'right' ? startW - dx : startW + dx);
            panel.style.width = `${next}px`;
            E.applyZoom();
        };
        const onUp = () => {
            resizer.classList.remove('dragging');
            document.body.classList.remove('kz-resizing-col');
            document.removeEventListener('mousemove', onMove);
            document.removeEventListener('mouseup', onUp);
            const cur = parseInt(panel.style.width, 10);
            if (cur) {
                try { localStorage.setItem(opts.storageKey, String(cur)); } catch (e) { /* ignore */ }
            }
            E.applyZoom();
        };

        resizer.addEventListener('mousedown', (e) => {
            if (e.button !== 0) return;
            e.preventDefault();
            startX = e.clientX;
            startW = panel.getBoundingClientRect().width;
            resizer.classList.add('dragging');
            document.body.classList.add('kz-resizing-col');
            document.addEventListener('mousemove', onMove);
            document.addEventListener('mouseup', onUp);
        });
        resizer.addEventListener('dblclick', () => {
            panel.style.width = '';
            try { localStorage.removeItem(opts.storageKey); } catch (e) { /* ignore */ }
            E.applyZoom();
        });
    }

    function setupResizers() {
        setupWidthResizer({
            resizer: '#gs-pages-resizer',
            panel: '#gs-pages',
            side: 'left',
            min: 150,
            max: 400,
            storageKey: 'kz_gs_pages_width'
        });
        setupWidthResizer({
            resizer: '#gs-dock-resizer',
            panel: '#dock',
            side: 'right',
            min: 240,
            max: 620,
            storageKey: 'kz_gs_dock_width'
        });

        const splitter = $('#gs-dock-splitter');
        const lower = $('#gs-layers-panel');
        const dock = $('#dock');
        if (!splitter || !lower || !dock) return;
        const STORE = 'kz_gs_layers_height';
        try {
            const saved = parseInt(localStorage.getItem(STORE), 10);
            if (saved >= 120) lower.style.flexBasis = `${saved}px`;
        } catch (e) { /* ignore */ }

        let startY = 0, startH = 0;
        const onMove = (e) => {
            const dockH = dock.getBoundingClientRect().height;
            const h = Math.max(120, Math.min(dockH - 160, startH - (e.clientY - startY)));
            lower.style.flexBasis = `${h}px`;
        };
        const onUp = () => {
            splitter.classList.remove('dragging');
            document.body.classList.remove('kz-resizing-row');
            document.removeEventListener('mousemove', onMove);
            document.removeEventListener('mouseup', onUp);
            const cur = parseInt(lower.style.flexBasis, 10);
            if (cur) {
                try { localStorage.setItem(STORE, String(cur)); } catch (e) { /* ignore */ }
            }
        };
        splitter.addEventListener('mousedown', (e) => {
            if (e.button !== 0) return;
            e.preventDefault();
            startY = e.clientY;
            startH = lower.getBoundingClientRect().height;
            splitter.classList.add('dragging');
            document.body.classList.add('kz-resizing-row');
            document.addEventListener('mousemove', onMove);
            document.addEventListener('mouseup', onUp);
        });
        splitter.addEventListener('dblclick', () => {
            lower.style.flexBasis = '';
            try { localStorage.removeItem(STORE); } catch (e) { /* ignore */ }
        });
    }

    /* ───────────── start ───────────── */
    async function start() {
        setupWindow();
        setupMenus();
        setupKeys();
        setupTooltips();
        setupResizers();
        // read the open tabs (and the older single "last project") before refreshDoc() overwrites them
        let saved = null, last = null;
        try { saved = JSON.parse(localStorage.getItem(TABS_KEY) || 'null'); } catch (e) { /* ignore */ }
        try { last = localStorage.getItem(CUR_KEY); } catch (e) { /* ignore */ }
        E.init(M.newProject());
        Tabs.list = [newTab(E.project)];
        E.project = Tabs.list[0].project;
        E.history = Tabs.list[0].history;
        Tabs.active = 0;
        const ids = saved && Array.isArray(saved.ids) && saved.ids.length ? saved.ids : (last ? [last] : []);
        for (const id of ids) await loadById(id, true);
        if (saved && saved.active) {
            const i = Tabs.list.findIndex(t => t.id === saved.active);
            if (i >= 0) switchTab(i);
        }
        refreshDoc();
        window.addEventListener('resize', () => E.applyZoom());
        // Minecraft item / block pictures: redraw when they arrive; fetch them by themselves if missing
        if (GS.Items && GS.Items.onUpdate) {
            GS.Items.onUpdate(() => E.renderAll());
            setTimeout(() => GS.Items.autoStart(), 1200);
        }
    }

    GS.Doc = Doc;
    GS.Tabs = { list: () => { stashActive(); return Tabs.list; }, active: () => Tabs.active, switchTo: switchTab, add: () => newProject(), close: closeTab };
    GS.save = save;
    GS.loadById = loadById;
    GS.newProject = newProject;
    GS.exportDialog = exportDialog;
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
    else start();
})();
