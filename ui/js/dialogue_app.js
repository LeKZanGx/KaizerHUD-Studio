/* Dialogue Studio frontend — Easy-Use Dual Java + Bedrock RPG Dialogue Designer */
(function () {
  'use strict';

  const invoke = window.__TAURI__?.core?.invoke;
  const appWindow = window.__TAURI__?.window?.getCurrentWindow?.();
  const $ = (s) => document.querySelector(s);
  const $$ = (s) => Array.from(document.querySelectorAll(s));
  const STORAGE_KEY = 'kaizerhud.dialogue.project.v1';

  const TEMPLATE_DESCS = {
    royal_kingdom: 'Crimson & gold RPG royal frame with crown crest, filigree corners & golden pointer hand.',
    warm_parchment: 'Classic medieval parchment scroll frame with warm ink, leather trim & golden pointer hand.',
    emerald_grove: 'Deep forest green druid frame with leaf filigree, lime gem crest & golden pointer hand.',
    cyber_neon: 'Dark sci-fi angular frame with chamfered corners, neon cyan edges & glowing pointer hand.',
    void_arcane: 'Shadowy violet warlock frame with arcane filigree, void gem crest & pale pointer hand.',
    frost_citadel: 'Light icy crystal frame with sharp chamfered corners, steel-blue trim & frosted pointer hand.',
  };

  const FALLBACK_THEMES = [
    { id: 'royal_kingdom', name: 'Royal Kingdom', accent: '#f5c542', textColor: '#fff5d6', nameColor: '#ffea9f' },
    { id: 'warm_parchment', name: 'Warm Parchment', accent: '#d97706', textColor: '#3f2e1d', nameColor: '#fef3c7' },
    { id: 'emerald_grove', name: 'Emerald Grove', accent: '#a8e063', textColor: '#eefbe2', nameColor: '#dcf7a8' },
    { id: 'cyber_neon', name: 'Cyber Neon', accent: '#22d3ee', textColor: '#d9f6ff', nameColor: '#7ef0ff' },
    { id: 'void_arcane', name: 'Void Arcane', accent: '#c084fc', textColor: '#f0e4ff', nameColor: '#e3b3ff' },
    { id: 'frost_citadel', name: 'Frost Citadel', accent: '#0369a1', textColor: '#122c44', nameColor: '#0e2a40' },
  ].map(t => ({ ...t, bgPreview: '', portraitPreview: '', answerPreview: '', answerBoxPreview: '', handPreview: '' }));

  const isBuiltinTheme = (id) => FALLBACK_THEMES.some(t => t.id === id);

  const MODE_META = {
    'java': 'Java ActionBar HUD',
    'bedrock-hud': 'Bedrock ActionBar HUD',
    'bedrock-form': 'Bedrock Choice Form',
  };

  let themes = FALLBACK_THEMES;
  let previewMode = 'java';
  let activePageIdx = 0;
  let selectedAnsIdx = 0;
const collapsedAnsKeys = new Set();
  let typeTimer = null;
  let overrideReply = null;
  let modalPickedTheme = 'royal_kingdom';
  let modalTab = 'styles';
  let modalPickedExample = 0;
  let idRenameFrom = null;
  let previewPart = 0;        // which 4-line part of a long page the preview shows
  let previewPartCount = 1;

  function blankProject() {
    const base = defaultProject();
    return {
      ...base,
      id: 'new_dialogue',
      speaker: 'NPC',
      pages: [
        {
          id: 'intro',
          speaker: '',
          lines: ['Hello, adventurer!'],
          goto: '',
          preActions: [],
          postActions: [],
          exitActions: [],
          answers: [],
        },
      ],
    };
  }

  function defaultProject() {
    return {
      id: 'kingdom_demo',
      namespace: 'kzdlg',
      geyserPlatform: 'spigot',
      theme: 'royal_kingdom',
      speaker: 'The King',
      avatarId: 'royal_kingdom',
      settings: {
        typingSpeed: 1,
        range: 5,
        effect: 'freeze',
        answerNumbers: true,
        preventExit: false,
        preventSkip: false,
        showName: true,
        showPortrait: true,
        backgroundFog: true,
        bedrockMode: 'hybrid',
      },
      sounds: {
        typing: 'block.note_block.hat;0.45;1.5',
        selection: 'ui.button.click;0.6;1.3',
        confirm: 'entity.experience_orb.pickup;0.7;1.2',
      },
      colors: {
        name: '#ffea9f',
        dialogue: '#fff5d6',
        answer: '#fff5d6',
        selected: '#f5c542',
      },
      customTextures: {
        dialogueBg: '',
        portraitFrame: '',
        avatar: '',
        nameplate: '',
        answerBg: '',
      },
      pages: [
        {
          id: 'intro',
          speaker: '',
          lines: [
            'Welcome, brave adventurer!',
            'This works on Java & Bedrock.',
            'Ready for the &#f5c542Royal Quest&r?',
          ],
          goto: '',
          preActions: [],
          postActions: [],
          exitActions: [],
          answers: [
            {
              id: '1',
              text: 'Accept Quest!',
              goto: 'accepted',
              condition: '',
              reply: [],
              sound: 'entity.experience_orb.pickup;0.7;1.2',
              actions: ['console:give %player_name% diamond 1'],
            },
            {
              id: '2',
              text: 'Tell me more...',
              goto: 'info',
              condition: '',
              reply: [],
              sound: 'ui.button.click;0.6;1.2',
              actions: [],
            },
            {
              id: '3',
              text: 'Maybe later.',
              goto: '',
              condition: '',
              reply: ['#f5c542Come back whenever you are ready!'],
              sound: 'ui.button.click;0.5;0.9',
              actions: [],
            },
          ],
        },
        {
          id: 'info',
          speaker: '',
          lines: [
            'Defeat the Void Sovereign',
            'and bring back the Star Relic',
            'for a crown and 5,000 coins!',
          ],
          goto: 'intro',
          preActions: [],
          postActions: [],
          exitActions: [],
          answers: [],
        },
        {
          id: 'accepted',
          speaker: '',
          lines: [
            'Splendid! Take this Diamond.',
            'May fortune guide your blade!',
          ],
          goto: '',
          preActions: [],
          postActions: [],
          exitActions: [],
          answers: [],
        },
      ],
    };
  }

  /** A pasted "\n" (backslash + n) inside a line becomes a real line break. */
  function splitLiteralNewlines(p) {
    const fix = (arr) => (Array.isArray(arr) ? arr : []).flatMap(l => String(l).split('\\n'));
    for (const pg of p.pages || []) {
      pg.lines = fix(pg.lines);
      for (const a of pg.answers || []) a.reply = fix(a.reply);
    }
  }

  function loadLocal() {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      if (!raw) return null;
      const p = JSON.parse(raw);
      if (!p || !Array.isArray(p.pages) || !p.pages.length) return null;
      splitLiteralNewlines(p);
      if (!isBuiltinTheme(p.theme)) {
        p.theme = 'royal_kingdom';
      }
      return p;
    } catch { return null; }
  }

  let proj = loadLocal() || defaultProject();

  function activeThemeObj() {
    return themes.find(t => t.id === proj.theme) || themes[0] || FALLBACK_THEMES[0];
  }

  function currentPage() {
    if (!proj.pages.length) {
      proj.pages.push({ id: 'page_1', speaker: '', lines: ['Hello!'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] });
    }
    if (activePageIdx >= proj.pages.length) activePageIdx = proj.pages.length - 1;
    return proj.pages[activePageIdx];
  }

  /* ─────── Save model: like other programs, edits wait for File → Save (Ctrl+S).
     File → Auto Save (off by default) saves every change by itself. ─────── */
  const AUTOSAVE_KEY = 'kz_dlg_autosave';
  let autoSave = false;
  try { autoSave = localStorage.getItem(AUTOSAVE_KEY) === '1'; } catch {}
  let revCounter = 0;

  /** Called after every edit: marks the dialogue unsaved (and saves it when Auto Save is on) */
  function saveLocal() {
    try { localStorage.setItem(STORAGE_KEY, JSON.stringify(proj)); } catch {}   // crash-recovery copy only
    Doc.dirty = true;
    Doc.rev = ++revCounter;
    refreshDocUi();
    if (autoSave) scheduleBackendSave();
  }

  /** Title, tabs, status bar — no change to the saved state */
  function refreshDocUi() {
    const id = proj.id || 'dialogue';
    const ns = proj.namespace || 'kzdlg';
    const t = activeThemeObj();
    $('#dlg-title-name').textContent = id;
    renderDlgTabs();
    $('#dlg-cmd-preview').textContent = `/kcore dlg start ${id}`;
    const hintCmd = $('#dlg-hint-cmd');
    if (hintCmd) hintCmd.textContent = `/kcore dlg start ${id}`;
    $('#dlg-sb-ns').textContent = ns;
    $('#dlg-sb-theme').textContent = t.name;
    $('#dlg-sb-page').textContent = `Page ${activePageIdx + 1} / ${proj.pages.length}`;
    document.body.classList.toggle('is-dirty', !!Doc.dirty);
    document.title = `${id}${Doc.dirty ? ' •' : ''} — Dialogue Studio`;
    const st = $('#dlg-save-state');
    if (st) { st.classList.remove('err'); st.textContent = (Doc.dirty ? 'Unsaved changes' : (Doc.pid ? 'Saved' : 'Not saved yet')) + (autoSave ? ' · Auto Save' : ''); }
    const chk = $('#dlg-autosave-check');
    if (chk) chk.classList.toggle('on', autoSave);
  }

  /* ─────── Multi-project storage (Rust dlg_* commands, browser fallback for dev) ─────── */

  const PROJECTS_KEY = 'kz_dlg_projects_dev';
  const CUR_KEY = 'kz_dlg_current_project';

  function tauriInvoke(cmd, args) {
    if (!invoke) return Promise.reject(new Error('Desktop backend is not available'));
    return invoke(cmd, args || {}).catch(err => {
      throw new Error(typeof err === 'string' ? err : (err && err.message) || 'Unknown error');
    });
  }

  const devStore = {
    all() { try { return JSON.parse(localStorage.getItem(PROJECTS_KEY) || '{}'); } catch { return {}; } },
    put(all) { try { localStorage.setItem(PROJECTS_KEY, JSON.stringify(all)); } catch {} },
  };

  const Backend = {
    native: () => !!invoke,
    list() {
      if (invoke) return tauriInvoke('dlg_list_projects');
      return Promise.resolve(Object.values(devStore.all()).map(p => ({ _id: p._id, name: p.name, updatedAt: p.updatedAt, createdAt: p.createdAt }))
        .sort((a, b) => String(b.updatedAt).localeCompare(String(a.updatedAt))));
    },
    get(id) {
      if (invoke) return tauriInvoke('dlg_get_project', { id });
      const p = devStore.all()[id];
      return p ? Promise.resolve(p) : Promise.reject(new Error('Project not found'));
    },
    create(name, data) {
      if (invoke) return tauriInvoke('dlg_create_project', { name, data });
      const all = devStore.all();
      const id = 'dev' + Date.now().toString(36);
      const now = new Date().toISOString();
      all[id] = { _id: id, name, data, createdAt: now, updatedAt: now };
      devStore.put(all);
      return Promise.resolve({ projectId: id });
    },
    update(id, name, data) {
      if (invoke) return tauriInvoke('dlg_update_project', { id, name, data });
      const all = devStore.all();
      if (!all[id]) return Promise.reject(new Error('Project not found'));
      all[id] = { _id: id, name, data, createdAt: all[id].createdAt, updatedAt: new Date().toISOString() };
      devStore.put(all);
      return Promise.resolve({});
    },
    remove(id) {
      if (invoke) return tauriInvoke('dlg_delete_project', { id });
      const all = devStore.all();
      delete all[id];
      devStore.put(all);
      return Promise.resolve({});
    },
    openFolder() { return tauriInvoke('dlg_open_projects_folder'); },
  };

  /** Active storage entry. pid=null means the next save creates a NEW project
      (used by New / Import / Load Example so the previous project is never destroyed).
      dirty = edits not saved yet; rev = number of the last edit (a save clears dirty only if no edit came after). */
  const Doc = { pid: null, ready: false, dirty: false, rev: 0 };
  let backendTimer = null;
  let createPending = false;

  function projectName() { return (proj.id || 'dialogue').trim() || 'dialogue'; }

  function setCurPid(pid) {
    Doc.pid = pid;
    try {
      if (pid) localStorage.setItem(CUR_KEY, pid);
      else localStorage.removeItem(CUR_KEY);
    } catch {}
  }

  /** Writes the active dialogue to its project file. Resolves true when saved. */
  function flushBackendSave() {
    clearTimeout(backendTimer);
    backendTimer = null;
    if (!Doc.ready) return Promise.resolve(false);
    if (createPending) { if (autoSave) scheduleBackendSave(); return Promise.resolve(false); }
    const data = JSON.parse(JSON.stringify(proj));
    // the tab may be switched before the backend answers: the result belongs to the tab that was saved
    const tab = DTabs.list[DTabs.active];
    const rev = Doc.rev;
    const isActive = () => !tab || DTabs.list[DTabs.active] === tab;
    const done = () => {
      if (isActive()) { if (Doc.rev === rev) Doc.dirty = false; refreshDocUi(); }
      else if (tab.rev === rev) { tab.dirty = false; renderDlgTabs(); }
      return true;
    };
    const fail = (e) => {
      const msg = `Save failed: ${(e && e.message) || e}`;
      setStatus(msg);
      const st = $('#dlg-save-state');
      if (st) { st.textContent = msg; st.classList.add('err'); }
      return false;
    };
    if (Doc.pid) return Backend.update(Doc.pid, projectName(), data).then(done, fail);
    createPending = true;
    return Backend.create(projectName(), data)
      .then(r => {
        if (!r || !r.projectId) return false;
        if (isActive()) setCurPid(r.projectId);
        else tab.pid = r.projectId;
        saveOpenDlgTabs();
        return done();
      }, fail)
      .finally(() => { createPending = false; });
  }

  /** File → Save (Ctrl+S) */
  async function saveProject() {
    finishInPlace();
    if (!Doc.ready) { setStatus('Cannot save yet: the editor is still starting — try again in a moment.'); return false; }
    if (!Doc.pid) {
      // first save of a never-saved dialogue: confirm the id (like GUI Studio's Save As)
      const ask = window.kzPrompt || ((m, d) => Promise.resolve(window.prompt(m, d)));
      const n = await ask('Save dialogue — the dialogue id (used in game: /kcore dlg start <id>)', proj.id || 'dialogue');
      if (n == null) return false;
      const id = String(n).trim().replace(/\s+/g, '_');
      if (!id) return false;
      if (id !== proj.id) {
        proj.id = id;
        Doc.dirty = true;
        Doc.rev = ++revCounter;
        syncStyleInputs();
      }
      refreshDocUi();
    }
    const ok = await flushBackendSave();
    if (ok) setStatus(`Saved "${projectName()}"`);
    return ok;
  }

  /** File → Save As (Ctrl+Shift+S): the dialogue under a new id, as a new project (the old file stays as it was saved) */
  async function saveProjectAs() {
    finishInPlace();
    const ask = window.kzPrompt || ((m, d) => Promise.resolve(window.prompt(m, d)));
    const n = await ask('Save as — new dialogue ID', `${proj.id || 'dialogue'}_copy`);
    if (n == null) return false;
    const id = String(n).trim().replace(/\s+/g, '_');
    if (!id) return false;
    proj.id = id;
    setCurPid(null);
    Doc.dirty = true;
    Doc.rev = ++revCounter;
    syncStyleInputs();
    refreshDocUi();
    const ok = await flushBackendSave();
    if (ok) setStatus(`Saved as "${id}" (a new project; the old one is unchanged)`);
    return ok;
  }

  function setAutoSave(on) {
    autoSave = !!on;
    try { localStorage.setItem(AUTOSAVE_KEY, autoSave ? '1' : '0'); } catch {}
    refreshDocUi();
    if (autoSave && Doc.dirty) flushBackendSave();
    setStatus(autoSave ? 'Auto Save on: every change is saved by itself.' : 'Auto Save off: save with Ctrl+S.');
  }

  /* ─────── Tabs: one dialogue per tab, each with its own unsaved state ─────── */

  const DTABS_KEY = 'kz_dlg_open_tabs';
  const DTabs = { list: [], active: 0 };

  /** Copies the live dialogue, its storage id and saved state into the active tab */
  function stashDlgTab() {
    const t = DTabs.list[DTabs.active];
    if (!t) return;
    t.proj = proj;
    t.pid = Doc.pid;
    t.page = activePageIdx;
    t.dirty = Doc.dirty;
    t.rev = Doc.rev;
  }
  /** Shows tab i (the previous tab must be stashed already) */
  function showDlgTab(i) {
    const t = DTabs.list[i];
    if (!t) return;
    finishInPlace();
    DTabs.active = i;
    proj = t.proj;
    activePageIdx = Math.max(0, Math.min(t.page || 0, (proj.pages || []).length - 1));
    selectedAnsIdx = 0;
    overrideReply = null;
    previewPart = 0;
    setCurPid(t.pid || null);
    Doc.dirty = !!t.dirty;
    Doc.rev = t.rev || 0;
    renderAll();
    renderFlowIfOpen();
    refreshDocUi();
  }
  function switchDlgTab(i) {
    if (i === DTabs.active || !DTabs.list[i]) return;
    if (autoSave && Doc.dirty) flushBackendSave();
    stashDlgTab();
    showDlgTab(i);
  }
  /** A dialogue id no other open tab uses: base, base_2, base_3 … */
  function uniqueDlgId(base, except) {
    const used = new Set(DTabs.list.filter(t => t !== except).map(t => (t === DTabs.list[DTabs.active] ? proj : t.proj).id));
    if (!used.has(base)) return base;
    let n = 2;
    while (used.has(`${base}_${n}`)) n++;
    return `${base}_${n}`;
  }
  /** Bedrock picture slot of a dialogue (same rule as dialogue.rs skin_slot_of) */
  const SKIN_SLOTS = 32;
  function skinSlotOf(p) {
    const s = p && p.bedrockSkinSlot;
    if (Number.isInteger(s) && s >= 0 && s < SKIN_SLOTS) return s;
    // safe_id() in dialogue.rs: lower case, other characters → _, outer _ trimmed
    const id = String((p && p.id) || 'dialogue_1').trim().toLowerCase().replace(/[^a-z0-9_-]/g, '_').replace(/^_+|_+$/g, '') || 'dialogue_1';
    let h = 0;
    for (let i = 0; i < id.length; i++) h = (Math.imul(h, 31) + id.charCodeAt(i)) >>> 0;
    return h % SKIN_SLOTS;
  }
  const hasOwnPictures = (p) => !!(p && p.customTextures && Object.values(p.customTextures).some(v => typeof v === 'string' && v.startsWith('data:image/')));
  function freeSkinSlot(except) {
    stashDlgTab();
    const used = new Set(DTabs.list.filter(t => t !== except && hasOwnPictures(t.proj)).map(t => skinSlotOf(t.proj)));
    for (let s = 0; s < SKIN_SLOTS; s++) if (!used.has(s)) return s;
    return 0;
  }
  /** Opens a dialogue in a new tab (pid = its storage entry, null = not saved yet; dirty = has unsaved content) */
  function addDlgTab(p, pid, dirty) {
    if (DTabs.list.length) { if (autoSave && Doc.dirty) flushBackendSave(); stashDlgTab(); }
    const t = { proj: p, pid: pid || null, page: 0, dirty: !!dirty, rev: dirty ? ++revCounter : 0 };
    DTabs.list.push(t);
    // two open dialogues with their own pictures must not share a Bedrock picture slot
    if (hasOwnPictures(p) && DTabs.list.some(o => o !== t && hasOwnPictures(o.proj) && skinSlotOf(o.proj) === skinSlotOf(p))) {
      p.bedrockSkinSlot = freeSkinSlot(t);
      if (pid) { t.dirty = true; t.rev = ++revCounter; }
    }
    showDlgTab(DTabs.list.length - 1);
    if (autoSave && t.dirty) flushBackendSave();
    return t;
  }
  function newDlgTab() {
    stashDlgTab();
    const p = blankProject();
    p.id = uniqueDlgId('new_dialogue');
    p.namespace = proj && proj.namespace ? proj.namespace : p.namespace;
    addDlgTab(p, null, false);
    setStatus(`New dialogue "${p.id}" in a new tab — save it with Ctrl+S.`);
  }

  /** Asks Save / Don't Save / Cancel for unsaved dialogues; resolves true when it is fine to go on */
  async function confirmUnsaved(tabs, what) {
    stashDlgTab();
    const dirty = tabs.filter(t => t.dirty);
    if (!dirty.length) return true;
    const names = dirty.map(t => `"${escAttr((t.proj && t.proj.id) || 'dialogue')}"`).join(', ');
    const r = await dlgWindow('Unsaved changes',
      `<p>${names} ${dirty.length > 1 ? 'have' : 'has'} unsaved changes.</p><p class="dlg-muted">Save before you ${escAttr(what)}?</p>`,
      [['cancel', 'Cancel'], ['discard', "Don't Save"], ['save', 'Save', 'primary']]);
    if (!r || r.button === 'cancel') return false;
    if (r.button === 'discard') { dirty.forEach(t => { t.dirty = false; }); if (dirty.includes(DTabs.list[DTabs.active])) Doc.dirty = false; return true; }
    // save each one by showing it (saving always writes the active dialogue)
    const back = DTabs.active;
    for (const t of dirty) {
      const i = DTabs.list.indexOf(t);
      if (i < 0) continue;
      if (i !== DTabs.active) { stashDlgTab(); showDlgTab(i); }
      if (!(await flushBackendSave())) return false;
      stashDlgTab();
    }
    if (DTabs.list[back] && back !== DTabs.active) { stashDlgTab(); showDlgTab(back); }
    return true;
  }

  async function closeDlgTab(i) {
    if (!DTabs.list[i]) return;
    stashDlgTab();
    if (!(await confirmUnsaved([DTabs.list[i]], 'close it'))) return;
    stashDlgTab();
    i = Math.min(i, DTabs.list.length - 1);
    DTabs.list.splice(i, 1);
    if (!DTabs.list.length) {
      const p = blankProject();
      DTabs.list.push({ proj: p, pid: null, page: 0, dirty: false, rev: 0 });
    }
    let next = DTabs.active;
    if (i < DTabs.active) next = DTabs.active - 1;
    else if (i === DTabs.active) next = Math.min(i, DTabs.list.length - 1);
    showDlgTab(next);
  }
  function renderDlgTabs() {
    const host = $('#dlg-tabs');
    if (!host) return;
    host.innerHTML = DTabs.list.map((t, i) => {
      const on = i === DTabs.active;
      const p = on ? proj : t.proj;
      const id = (p && p.id) || 'dialogue';
      const dirty = on ? Doc.dirty : t.dirty;
      return `<div class="doc-tab${on ? ' active' : ''}${dirty ? ' dirty' : ''}" data-dtab="${i}" title="${escAttr(id)}${dirty ? ' (unsaved)' : ''} — /kcore dlg start ${escAttr(id)}">
          <img src="img/favicon.png" alt="" /><span class="kz-tab-name">${escAttr(id)}</span>
          <span class="kz-tab-dirty">●</span>
          <button class="kz-tab-close" data-dtab-close="${i}" title="Close tab (asks to save unsaved changes)">×</button></div>`;
    }).join('');
    saveOpenDlgTabs();
  }
  function saveOpenDlgTabs() {
    try {
      const pids = DTabs.list.map((t, i) => (i === DTabs.active ? Doc.pid : t.pid)).filter(Boolean);
      localStorage.setItem(DTABS_KEY, JSON.stringify({ pids, active: Doc.pid || null }));
    } catch {}
  }
  /** Every open dialogue (the live one included) */
  function openDialogues() { stashDlgTab(); return DTabs.list.map(t => t.proj); }

  function scheduleBackendSave() {
    if (!Doc.ready) return;
    clearTimeout(backendTimer);
    backendTimer = setTimeout(flushBackendSave, 800);
  }

  /** Replace the whole project and park it in a NEW storage entry so the
      previous project stays untouched in the Open list. */
  function adoptProject(next) {
    // opens in a new tab (not saved yet); the dialogues already open stay where they are
    addDlgTab(next, null, true);
  }

  async function openProjectById(pid) {
    try {
      stashDlgTab();
      const open = DTabs.list.findIndex((t, i) => (i === DTabs.active ? Doc.pid : t.pid) === pid);
      if (open >= 0) { switchDlgTab(open); return true; }
      const p = await Backend.get(pid);
      if (!p || !p.data || !Array.isArray(p.data.pages) || !p.data.pages.length) throw new Error('Project file is corrupted');
      const next = p.data;
      splitLiteralNewlines(next);
      if (!isBuiltinTheme(next.theme)) next.theme = 'royal_kingdom';
      addDlgTab(next, pid);
      setStatus(`Opened "${p.name || proj.id}" (${proj.pages.length} pages) in a new tab`);
      return true;
    } catch (e) {
      setStatus(`Could not open project: ${e.message || e}`);
      return false;
    }
  }

  async function openProjectDialog() {
    finishInPlace();
    let list = [];
    try { list = await Backend.list(); } catch (e) { setStatus(`Could not list projects: ${e.message || e}`); return; }
    const fmt = (d) => { try { return new Date(d).toLocaleString(); } catch { return d || ''; } };
    const body = list.length
      ? `<ul class="dlg-open-list">${list.map(p => `<li data-id="${escAttr(p._id)}"${p._id === Doc.pid ? ' class="current"' : ''}><span><b>${escAttr(p.name || 'dialogue')}${p._id === Doc.pid ? ' (current)' : ''}</b><em>${escAttr(fmt(p.updatedAt))}</em></span><button class="icon-btn small danger" data-del="${escAttr(p._id)}" title="Delete project"><svg><use href="#d-trash"/></svg></button></li>`).join('')}</ul>`
      : '<p class="dlg-muted">No saved dialogue projects yet. Save your dialogue with File → Save (Ctrl+S), or tick File → Auto Save.</p>';
    const buttons = Backend.native()
      ? [['folder', 'Open Projects Folder'], ['close', 'Close', 'primary']]
      : [['close', 'Close', 'primary']];
    const r = await dlgWindow('Open Dialogue Project', body, buttons, {
      onOpen: (root) => {
        root.addEventListener('click', async (e) => {
          const del = e.target.closest('[data-del]');
          if (del) {
            e.stopPropagation();
            const ask = window.kzConfirm || ((m) => Promise.resolve(window.confirm(m)));
            if (!(await ask('Delete this dialogue project? This cannot be undone.'))) return;
            try {
              await Backend.remove(del.dataset.del);
              if (Doc.pid === del.dataset.del) setCurPid(null);
              // a deleted dialogue open in another tab: close that tab (else its auto-save brings it back)
              stashDlgTab();
              const ti = DTabs.list.findIndex((t, i) => i !== DTabs.active && t.pid === del.dataset.del);
              if (ti >= 0) { DTabs.list.splice(ti, 1); if (ti < DTabs.active) DTabs.active--; renderDlgTabs(); }
              del.closest('li').remove();
              if (!root.querySelector('li[data-id]')) root.querySelector('.dlg-open-list').outerHTML = '<p class="dlg-muted">No saved dialogue projects yet.</p>';
              setStatus('Project deleted.');
            } catch (err) { setStatus(`Delete failed: ${err.message || err}`); }
            return;
          }
          const li = e.target.closest('li[data-id]');
          if (li) {
            root.querySelector('[data-close]')?.click();
            openProjectById(li.dataset.id);
          }
        });
      },
    });
    if (r && r.button === 'folder') Backend.openFolder().catch(() => {});
  }

  /** Boot-time project resolution: reopen the last project, or migrate the
      legacy single-slot project into multi-project storage. */
  async function bootProject() {
    // the open tabs of last time (else the single last project)
    let saved = null, pid = null;
    try { saved = JSON.parse(localStorage.getItem(DTABS_KEY) || 'null'); } catch {}
    try { pid = localStorage.getItem(CUR_KEY); } catch {}
    const pids = saved && Array.isArray(saved.pids) && saved.pids.length ? saved.pids : (pid ? [pid] : []);
    const loaded = [];
    for (const id of pids) {
      try {
        const p = await Backend.get(id);
        if (p && p.data && Array.isArray(p.data.pages) && p.data.pages.length) {
          splitLiteralNewlines(p.data);
          if (!isBuiltinTheme(p.data.theme)) p.data.theme = 'royal_kingdom';
          loaded.push({ proj: p.data, pid: id, page: 0 });
        }
      } catch {}
    }
    if (loaded.length) {
      DTabs.list = loaded;
      const want = saved && saved.active ? loaded.findIndex(t => t.pid === saved.active) : -1;
      DTabs.active = want >= 0 ? want : 0;
      const t = DTabs.list[DTabs.active];
      proj = t.proj;
      activePageIdx = 0;
      selectedAnsIdx = 0;
      overrideReply = null;
      Doc.pid = t.pid;
      Doc.ready = true;
      return;
    }
    try { localStorage.removeItem(CUR_KEY); } catch {}
    // nothing saved to reopen: the demo (not saved yet), or the crash-recovery copy of unsaved work
    const recovered = !!loadLocal();
    DTabs.list = [{ proj, pid: null, page: 0, dirty: recovered, rev: recovered ? ++revCounter : 0 }];
    DTabs.active = 0;
    Doc.dirty = recovered;
    Doc.rev = DTabs.list[0].rev;
    Doc.ready = true;
    if (autoSave) flushBackendSave();
  }

  function setStatus(msg) {
    $('#dlg-status-msg').textContent = msg;
  }

  function escHtml(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function splitLines(s) { return s.split(/\r?\n/).map(x => x.trim()).filter(Boolean); }
  /* ───────────── Rich text (same rules as KaizerCore DialogueText.java) ─────────────
     &#RRGGBB · <#RRGGBB> · #RRGGBB (LuxDialogues) · &x&R&R&G&G&B&B · &0-&f · &r · &l &o &n &m  */
  const LEGACY_HEX = ['#000000', '#0000aa', '#00aa00', '#00aaaa', '#aa0000', '#aa00aa', '#ffaa00', '#aaaaaa',
    '#555555', '#5555ff', '#55ff55', '#55ffff', '#ff5555', '#ff55ff', '#ffff55', '#ffffff'];
  const D_BOLD = 1, D_ITALIC = 2, D_UNDER = 4, D_STRIKE = 8;
  const isHex6 = (s, i) => i + 6 <= s.length && /^[0-9a-fA-F]{6}$/.test(s.substr(i, 6));

  function spigotHexAt(s, i, pre) {
    if (i + 14 > s.length) return null;
    let hex = '';
    for (let n = 0; n < 6; n++) {
      const p = i + 2 + n * 2;
      if (s[p] !== pre || !/[0-9a-fA-F]/.test(s[p + 1])) return null;
      hex += s[p + 1];
    }
    return '#' + hex.toLowerCase();
  }

  function codeLen(s, i) {
    const c = s[i];
    if ((c === '&' || c === '§') && i + 1 < s.length) {
      const n = s[i + 1];
      if ((n === 'x' || n === 'X') && spigotHexAt(s, i, c)) return 14;
      if (n === '#' && isHex6(s, i + 2)) return 8;
      if (/[0-9a-fk-orA-FK-OR]/.test(n)) return 2;
      return 0;
    }
    if (c === '<' && s[i + 1] === '#' && s[i + 8] === '>' && isHex6(s, i + 2)) return 9;
    if (c === '#' && isHex6(s, i + 1)) return 7;
    return 0;
  }

  /** → [{ch, rgb: '#rrggbb'|null, deco}] (null rgb = default colour). Colours reset decorations. */
  function parseRich(s) {
    const out = [];
    s = String(s ?? '');
    let rgb = null, deco = 0;
    for (let i = 0; i < s.length;) {
      const cl = codeLen(s, i);
      if (!cl) { out.push({ ch: s[i], rgb, deco }); i++; continue; }
      if (cl === 14) { rgb = spigotHexAt(s, i, s[i]); deco = 0; }
      else if (cl === 8 || cl === 9) { rgb = '#' + s.substr(i + 2, 6).toLowerCase(); deco = 0; }
      else if (cl === 7) { rgb = '#' + s.substr(i + 1, 6).toLowerCase(); deco = 0; }
      else {
        const k = s[i + 1].toLowerCase();
        const li = '0123456789abcdef'.indexOf(k);
        if (li >= 0) { rgb = LEGACY_HEX[li]; deco = 0; }
        else if (k === 'r') { rgb = null; deco = 0; }
        else if (k === 'l') deco |= D_BOLD;
        else if (k === 'o') deco |= D_ITALIC;
        else if (k === 'n') deco |= D_UNDER;
        else if (k === 'm') deco |= D_STRIKE;
      }
      i += cl;
    }
    return out;
  }

  function stripColorTags(s) {
    s = String(s ?? '');
    let out = '';
    for (let i = 0; i < s.length;) { const cl = codeLen(s, i); if (cl) i += cl; else { out += s[i]; i++; } }
    return out;
  }
  const richVisible = (s) => stripColorTags(s).length;

  /** First n visible chars of s, keeping every code before them (typewriter). */
  function richSlice(s, n) {
    s = String(s ?? '');
    let out = '';
    for (let i = 0; i < s.length && n > 0;) {
      const cl = codeLen(s, i);
      if (cl) { out += s.substr(i, cl); i += cl; } else { out += s[i]; i++; n--; }
    }
    return out;
  }

  /** Renders rich text into el as coloured spans; lines joined with '\n' (el uses pre-wrap). */
  function setRich(el, lines, defColor) {
    el.textContent = '';
    (Array.isArray(lines) ? lines : [lines]).forEach((line, li) => {
      if (li) el.appendChild(document.createTextNode('\n'));
      let span = null, key = '';
      for (const g of parseRich(line)) {
        const k = `${g.rgb}|${g.deco}`;
        if (!span || k !== key) {
          span = document.createElement('span');
          span.style.color = g.rgb || defColor || '';
          if (!g.rgb) span.dataset.def = '1';
          if (g.deco & D_BOLD) span.style.fontWeight = '700';
          if (g.deco & D_ITALIC) span.style.fontStyle = 'italic';
          const dec = [(g.deco & D_UNDER) && 'underline', (g.deco & D_STRIKE) && 'line-through'].filter(Boolean).join(' ');
          if (dec) span.style.textDecoration = dec;
          el.appendChild(span);
          key = k;
        }
        span.textContent += g.ch;
      }
    });
  }

  function setImg(img, src) {
    if (!img) return;
    if (src) img.setAttribute('src', src);
    else img.removeAttribute('src');
  }

  function nextUniquePageId() {
    const used = new Set(proj.pages.map(x => x.id));
    let n = proj.pages.length + 1;
    while (used.has(`page_${n}`)) n++;
    return `page_${n}`;
  }

  function createQuickPage() {
    const id = nextUniquePageId();
    proj.pages.push({ id, speaker: '', lines: ['New dialogue line...'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] });
    return id;
  }

  /* ───────────── Template Gallery Modal (GUI Studio style) ───────────── */
  function openTemplateModal() {
    modalPickedTheme = proj.theme;
    renderTemplateModalGrid();
    $('#dlg-tpl-modal').hidden = false;
  }

  function closeTemplateModal() {
    $('#dlg-tpl-modal').hidden = true;
  }

  function syncTemplateModalChrome() {
    $$('.dlg-tpl-tab').forEach(b => b.classList.toggle('active', b.dataset.tplTab === modalTab));
    $('#btn-apply-tpl').textContent = modalTab === 'examples' ? 'Load Example' : 'Apply Template';
    const chk = $('#chk-tpl-colors')?.closest('.dlg-check');
    if (chk) chk.style.display = modalTab === 'examples' ? 'none' : '';
  }

  function renderTemplateModalGrid() {
    syncTemplateModalChrome();
    if (modalTab === 'examples') return renderExampleGrid();
    const grid = $('#dlg-tpl-grid');
    grid.innerHTML = '';
    themes.forEach((t) => {
      const card = document.createElement('button');
      card.type = 'button';
      card.className = 'dlg-tpl-card' + (t.id === modalPickedTheme ? ' selected' : '');
      card.innerHTML = `
        <div class="dlg-tpl-preview">
          <div class="dlg-tpl-mock">
            <img class="t-bg" alt="" />
            <img class="t-pf" alt="" />
            <img class="t-ans" alt="" />
            <img class="t-hand" alt="" />
            <div class="t-txt" style="color:${t.textColor}">Greetings, adventurer!<br/>Ready for a quest?</div>
          </div>
        </div>
        <div class="dlg-tpl-meta">
          <strong>${escHtml(t.name)}</strong>
          <span>${escHtml(TEMPLATE_DESCS[t.id] || t.id)}</span>
        </div>`;
      setImg(card.querySelector('.t-bg'), t.bgPreview);
      setImg(card.querySelector('.t-pf'), t.portraitPreview);
      setImg(card.querySelector('.t-ans'), t.answerBoxPreview || t.answerPreview);
      setImg(card.querySelector('.t-hand'), t.handPreview);
      card.addEventListener('click', () => {
        modalPickedTheme = t.id;
        renderTemplateModalGrid();
      });
      card.addEventListener('dblclick', () => {
        modalPickedTheme = t.id;
        applySelectedTemplate();
      });
      grid.appendChild(card);
    });
  }

  /* Example dialogues tab: full ready-made projects (window.DLG_EXAMPLES) */
  function exampleList() {
    return Array.isArray(window.DLG_EXAMPLES) ? window.DLG_EXAMPLES : [];
  }

  function renderExampleGrid() {
    const grid = $('#dlg-tpl-grid');
    grid.innerHTML = '';
    const list = exampleList();
    if (!list.length) {
      grid.innerHTML = '<div style="padding:24px;color:var(--ink-dim);font-size:12px">No examples bundled.</div>';
      return;
    }
    if (modalPickedExample >= list.length) modalPickedExample = 0;
    list.forEach((ex, i) => {
      const t = themes.find(x => x.id === ex.project.theme) || themes[0] || {};
      const card = document.createElement('button');
      card.type = 'button';
      card.className = 'dlg-tpl-card' + (i === modalPickedExample ? ' selected' : '');
      card.innerHTML = `
        <div class="dlg-tpl-preview">
          <span class="dlg-tpl-pages">${ex.project.pages.length} pages</span>
          <div class="dlg-tpl-mock">
            <img class="t-bg" alt="" />
            <img class="t-pf" alt="" />
            <img class="t-ans" alt="" />
            <img class="t-hand" alt="" />
            <div class="t-txt" style="color:${t.textColor || '#fff'}">${escHtml(String(ex.project.pages[0]?.lines?.[0] || '').replace(/&#[0-9a-fA-F]{6}|<#[0-9a-fA-F]{6}>|&[0-9a-fk-or]/g, ''))}</div>
          </div>
        </div>
        <div class="dlg-tpl-meta">
          <strong>${escHtml(ex.name)}</strong>
          <span>${escHtml(ex.desc)}</span>
          <em class="dlg-tpl-feat">${escHtml(ex.features || '')}</em>
        </div>`;
      setImg(card.querySelector('.t-bg'), t.bgPreview);
      setImg(card.querySelector('.t-pf'), t.portraitPreview);
      setImg(card.querySelector('.t-ans'), t.answerBoxPreview || t.answerPreview);
      setImg(card.querySelector('.t-hand'), t.handPreview);
      card.addEventListener('click', () => {
        modalPickedExample = i;
        renderExampleGrid();
      });
      card.addEventListener('dblclick', () => {
        modalPickedExample = i;
        applySelectedTemplate();
      });
      grid.appendChild(card);
    });
  }

  async function applySelectedExample() {
    const ex = exampleList()[modalPickedExample];
    if (!ex) return;
    const r = await dlgWindow(
      `Load "${ex.name}"?`,
      `<p style="font-size:12px;color:var(--ink-dim);line-height:1.5">This opens the example project
       (${ex.project.pages.length} pages) for editing. Your current dialogue
       <strong style="color:#fff">${escHtml(proj.id)}</strong> stays saved in File &rarr; Open Dialogue Projects.</p>`,
      [['cancel', 'Cancel'], ['load', 'Load Example', 'primary']]
    );
    if (!r || r.button !== 'load') return;
    const next = JSON.parse(JSON.stringify(ex.project));
    splitLiteralNewlines(next);
    closeTemplateModal();
    adoptProject(next);
    setStatus(`Loaded example: ${ex.name}`);
  }

  function applySelectedTemplate() {
    if (modalTab === 'examples') return void applySelectedExample();
    const t = themes.find(x => x.id === modalPickedTheme) || themes[0];
    if (!t) return;
    proj.theme = t.id;
    if (!proj.customTextures?.avatar) proj.avatarId = t.id;
    if ($('#chk-tpl-colors').checked) {
      proj.colors = {
        name: t.nameColor,
        dialogue: t.textColor,
        answer: t.textColor,
        selected: t.accent,
      };
    }
    closeTemplateModal();
    syncStyleInputs();
    renderPreview(false);
    saveLocal();
    setStatus(`Applied template: ${t.name}`);
  }

  /* ───────────── Left Dock: Pages List ───────────── */
  /* ───────────── In-game text box fitting ─────────────
     Java (DialogueManager): word-wrap at 186 px, max 4 lines, the rest is dropped.
     Bedrock HUD label: 196 × 48 px (≈4 lines), Bedrock form label: 188 × 46 px; overflow shows "…". */
  const BOX_WRAP_PX = { java: 186, bedrock: 196, form: 188 };
  const BOX_MAX_LINES = 4;

  /** Minecraft default-font advance (same table as KaizerCore Fonts.java). */
  function mcAdvance(c) {
    if ("i!.,:;|'".includes(c)) return 2;
    if ('l`'.includes(c)) return 3;
    if ('It []'.includes(c)) return 4;
    if ('fk(){}<>"*'.includes(c)) return 5;
    if ('@~'.includes(c)) return 7;
    return c.charCodeAt(0) < 128 ? 6 : 8;
  }

  function glyphWidth(gs) {
    if (!gs.length) return 0;
    let w = 0;
    for (const g of gs) w += mcAdvance(g.ch) + ((g.deco & D_BOLD) ? 1 : 0);
    return Math.max(0, w - 1);
  }

  /** Word-wraps raw lines like DialogueText.wrap (Java plugin); returns every wrapped line. */
  function wrapGlyphLines(rawLines, maxPx) {
    const out = [];
    for (const raw of rawLines) {
      const line = parseRich(raw);
      if (!line.length) { out.push([]); continue; }
      let cur = [];
      let i = 0;
      while (i < line.length) {
        let j = i;
        if (line[j].ch === ' ') j++;
        while (j < line.length && line[j].ch !== ' ') j++;
        const word = line.slice(i, j);
        const cand = cur.concat(word);
        if (cur.length && glyphWidth(cand) > maxPx) {
          out.push(cur);
          cur = word.filter((g, k) => !(k === 0 && g.ch === ' '));
        } else {
          cur = cand;
        }
        // a single word wider than the line (e.g. "aaaaaaaa…") is broken between characters
        while (cur.length > 1 && glyphWidth(cur) > maxPx) {
          let k = 1;
          while (k < cur.length && glyphWidth(cur.slice(0, k + 1)) <= maxPx) k++;
          out.push(cur.slice(0, k));
          cur = cur.slice(k);
        }
        i = j;
      }
      if (cur.length) out.push(cur);
    }
    return out;
  }

  /** Note under "What the NPC says" when the page is longer than one box (KaizerCore shows it in parts). */
  function updateFitWarning() {
    const box = $('#dlg-fit-warn');
    if (!box) return;
    const p = currentPage();
    const n = wrapGlyphLines(p.lines || [], BOX_WRAP_PX.java).length;
    const parts = Math.ceil(n / BOX_MAX_LINES);
    box.hidden = n <= BOX_MAX_LINES;
    if (n > BOX_MAX_LINES) {
      $('#dlg-fit-msg').textContent = `Long text: ${n} lines → shown in ${parts} parts in game (players click to continue; `
        + `choices appear after the last part). Placeholders like %player_name% can change the length.`;
    }
  }

  /** Play mode: click the box like a player (finish typing → next part → next page / end). */
  function advancePreview() {
    if (typeTimer) { clearInterval(typeTimer); typeTimer = null; renderPreview(false); return; }
    const p = currentPage();
    if (previewPart < previewPartCount - 1) {
      previewPart++;
      renderPreview(true);
      setStatus(`Part ${previewPart + 1}/${previewPartCount}`);
      return;
    }
    if (overrideReply || (p.answers || []).length) { setStatus(overrideReply ? 'Dialogue ended (Space to replay)' : 'Pick a choice'); return; }
    if (p.goto && proj.pages.some(x => x.id === p.goto)) { openPageById(p.goto); setStatus(`Continued → page "${p.goto}"`); return; }
    setStatus('Dialogue ended (Space to replay)');
  }

  /** Keeps the first 4 wrapped lines here and moves the rest to new page(s) right after this one. */
  function splitOverflow() {
    finishInPlace();
    const p = currentPage();
    const wrapped = wrapGlyphLines(p.lines || [], BOX_WRAP_PX.java);
    if (wrapped.length <= BOX_MAX_LINES) return;
    const chunks = [];
    for (let i = 0; i < wrapped.length; i += BOX_MAX_LINES) chunks.push(wrapped.slice(i, i + BOX_MAX_LINES).map(serializeLine));
    const tailAnswers = p.answers || [];
    const tailGoto = p.goto || '';
    p.lines = chunks[0];
    let prev = p;
    let insertAt = activePageIdx + 1;
    const used = new Set(proj.pages.map(x => x.id));
    for (let c = 1; c < chunks.length; c++) {
      let id = `${p.id || 'page'}_${c + 1}`;
      let n = c + 1;
      while (used.has(id)) id = `${p.id || 'page'}_${++n}`;
      used.add(id);
      const pg = { id, speaker: p.speaker || '', lines: chunks[c], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] };
      proj.pages.splice(insertAt++, 0, pg);
      prev.goto = id;
      prev.answers = [];
      prev = pg;
    }
    // the choices / next page of the original page now belong to the last part
    prev.answers = tailAnswers;
    prev.goto = tailAnswers.length ? '' : tailGoto;
    renderPageList();
    syncPageInputs();
    renderPreview(true);
    saveLocal();
    setStatus(`Split into ${chunks.length} pages · each part fits the box · choices moved to the last part`);
  }

  /* ───────────── Page links: targets, broken links, reachability ───────────── */
  function pageOutLinks(p) {
    const out = [];
    if ((p.answers || []).length) {
      p.answers.forEach((a, ai) => { if (a.goto) out.push({ kind: 'ans', ai, target: a.goto }); });
    } else if (p.goto) {
      out.push({ kind: 'goto', target: p.goto });
    }
    return out;
  }

  function linkInfo() {
    const byId = new Map(proj.pages.map((p, i) => [p.id, i]));
    const incoming = proj.pages.map(() => 0);
    const broken = proj.pages.map(() => 0);
    proj.pages.forEach((p, i) => {
      for (const l of pageOutLinks(p)) {
        if (byId.has(l.target)) incoming[byId.get(l.target)]++;
        else broken[i]++;
      }
    });
    const reach = proj.pages.map(() => false);
    const queue = proj.pages.length ? [0] : [];
    if (queue.length) reach[0] = true;
    while (queue.length) {
      const i = queue.shift();
      for (const l of pageOutLinks(proj.pages[i])) {
        const j = byId.get(l.target);
        if (j != null && !reach[j]) { reach[j] = true; queue.push(j); }
      }
    }
    const dupes = new Set(proj.pages.map(p => p.id).filter((id, i, arr) => arr.indexOf(id) !== i));
    return { byId, incoming, broken, reach, dupes };
  }

  function selectPage(idx) {
    if (idx < 0 || idx >= proj.pages.length) return;
    activePageIdx = idx;
    previewPart = 0;
    selectedAnsIdx = 0;
    overrideReply = null;
    renderPageList();
    syncPageInputs();
    renderPreview(true);
    refreshDocUi();   // not an edit: the saved state stays
  }

  function openPageById(id) {
    const idx = proj.pages.findIndex(p => p.id === id);
    if (idx < 0) { setStatus(id ? `Page "${id}" does not exist.` : 'No target page selected.'); return; }
    selectPage(idx);
  }

  /** Renaming a page keeps every choice / next-page link (and its Flow position) pointing at it. */
  function renamePageRefs(oldId, newId) {
    if (!oldId || oldId === newId) return;
    if (proj.pages.filter(p => p.id === oldId).length > 1) return;
    for (const pg of proj.pages) {
      if (pg.goto === oldId) pg.goto = newId;
      for (const a of pg.answers || []) if (a.goto === oldId) a.goto = newId;
    }
    const pos = proj.flow?.pos;
    if (pos && pos[oldId] && !pos[newId]) { pos[newId] = pos[oldId]; delete pos[oldId]; }
  }

  function renderPageList() {
    const list = $('#dlg-page-list');
    list.innerHTML = '';
    const info = linkInfo();
    proj.pages.forEach((p, idx) => {
      const li = document.createElement('li');
      const unreachable = !info.reach[idx];
      li.className = 'dlg-page-item' + (idx === activePageIdx ? ' active' : '') + (unreachable ? ' unreachable' : '');
      const ansN = (p.answers || []).length;
      let meta = ansN ? `${ansN} choice${ansN > 1 ? 's' : ''}` : (p.goto ? `→ ${p.goto}` : 'End');
      if (unreachable) meta += ' · not linked';
      const warn = info.broken[idx] ? `${info.broken[idx]} broken link${info.broken[idx] > 1 ? 's' : ''}`
        : (info.dupes.has(p.id) ? 'Duplicate page ID' : (!p.id ? 'Missing page ID' : ''));
      li.innerHTML = `
        <span class="dlg-page-num">${idx + 1}</span>
        <div class="dlg-page-info">
          <span class="dlg-page-id"></span>
          <span class="dlg-page-sub"></span>
        </div>
        ${idx === 0 ? '<span class="dlg-page-tag start" title="First page — where /kcore dlg start begins">Start</span>' : ''}
        ${warn ? '<span class="dlg-page-tag warn">!</span>' : ''}`;
      li.querySelector('.dlg-page-id').textContent = p.id || `page_${idx + 1}`;
      li.querySelector('.dlg-page-sub').textContent = meta;
      const tip = [stripColorTags((p.lines || [])[0] || '')];
      if (info.incoming[idx]) tip.push(`${info.incoming[idx]} link(s) point here`);
      if (warn) tip.push(`⚠ ${warn}`);
      li.title = tip.filter(Boolean).join('\n');
      li.addEventListener('click', () => selectPage(idx));
      list.appendChild(li);
    });
    renderFlowIfOpen();
  }

  /* ───────────── Right Dock: Page Tab (Easy-Use Flow) ───────────── */
  function pageFlowMode(p) {
    if ((p.answers || []).length > 0) return 'choices';
    if (p.goto) return 'goto';
    return 'end';
  }

  function setFlowPaneUI(mode) {
    $$('#dlg-flow-switch [data-flow]').forEach(b => b.classList.toggle('active', b.dataset.flow === mode));
    $$('[data-fpane]').forEach(pane => pane.classList.toggle('active', pane.dataset.fpane === mode));
  }

  function populatePageSelect(sel, currentVal, includeCreate) {
    sel.innerHTML = '';
    const optNone = document.createElement('option');
    optNone.value = '';
    optNone.textContent = '— Choose a page —';
    sel.appendChild(optNone);
    proj.pages.forEach((pg, i) => {
      const o = document.createElement('option');
      o.value = pg.id;
      o.textContent = `${i + 1}. ${pg.id}`;
      sel.appendChild(o);
    });
    if (currentVal && !proj.pages.some(pg => pg.id === currentVal)) {
      const extra = document.createElement('option');
      extra.value = currentVal;
      extra.textContent = `${currentVal} (missing)`;
      sel.appendChild(extra);
    }
    if (includeCreate) {
      const oNew = document.createElement('option');
      oNew.value = '__create_new__';
      oNew.textContent = '+ Create new page…';
      sel.appendChild(oNew);
    }
    sel.value = currentVal || '';
  }

  function syncPageInputs() {
    const p = currentPage();
    idRenameFrom = null;
    $('#dlg-prop-page-title').textContent = p.id || '(no id)';
    $('#inp-page-id').value = p.id || '';
    $('#inp-page-speaker').value = p.speaker || '';
    $('#inp-page-speaker').setAttribute('data-placeholder', proj.speaker ? `Default (${stripColorTags(proj.speaker)})` : 'Default NPC name');
    $('#inp-page-lines').value = (p.lines || []).join('\n');
    $('#inp-page-pre').value = (p.preActions || []).join('\n');
    $('#inp-page-post').value = (p.postActions || []).join('\n');

    const flow = pageFlowMode(p);
    setFlowPaneUI(flow);
    populatePageSelect($('#sel-page-goto'), p.goto || '', true);
    renderAnswersEditor();
  }

  function renderAnswersEditor() {
    const p = currentPage();
    const wrap = $('#dlg-answers-editor');
    wrap.innerHTML = '';
    const answers = p.answers || [];
    $('#dlg-ans-count').textContent = String(answers.length);
    if (!answers.length) {
      wrap.innerHTML = '<div class="dlg-empty-ans">No choices yet. Click <b>+ Add Choice</b> to give players clickable options.</div>';
      return;
    }

    answers.forEach((a, idx) => {
      const actType = a.goto ? 'goto' : ((a.reply && a.reply.length) ? 'reply' : 'close');
      const card = document.createElement('div');
      card.className = 'dlg-ans-card';
      card.innerHTML = `
        <div class="dlg-ans-head">
          <span class="dlg-ans-chev"><svg><use href="#d-chev"/></svg></span>
          <span class="dlg-page-num">${idx + 1}</span>
          <span class="dlg-ans-label"></span>
          <span class="dlg-ans-mode-tag"></span>
          <button type="button" class="icon-btn small danger del-ans" title="Remove choice"><svg><use href="#d-trash"/></svg></button>
        </div>
        <div class="dlg-ans-body">
          <div class="dlg-field">
            <label>Choice text</label>
            <div class="a-text" data-placeholder="e.g. Yes, I accept!" data-rich-name="Choice ${idx + 1} text"></div>
          </div>
          <div class="dlg-field">
            <label>When clicked</label>
            <select class="a-mode">
              <option value="goto">Go to another page</option>
              <option value="reply">Show a short reply &amp; close</option>
              <option value="close">Close dialogue</option>
            </select>
          </div>
          <div class="dlg-field a-goto-wrap">
            <label>Target page</label>
            <div class="dlg-sel-row">
              <select class="a-goto-sel"></select>
              <button type="button" class="icon-btn small a-goto-open" title="Open target page"><svg><use href="#d-arrow"/></svg></button>
            </div>
          </div>
          <div class="dlg-field a-reply-wrap">
            <label>Reply text</label>
            <div class="a-reply" data-placeholder="Farewell, traveler!" data-rich-name="Choice ${idx + 1} reply"></div>
          </div>
          <details class="dlg-adv">
            <summary>Actions &amp; Condition (Optional)</summary>
            <div class="dlg-adv-body">
              <div class="dlg-field">
                <label>Only show if (PAPI condition)</label>
                <input type="text" class="a-cond" placeholder="e.g. %player_level% >= 5" spellcheck="false" />
              </div>
              <div class="dlg-field">
                <label>Run actions on click</label>
                <div class="dlg-chips">
                  <button type="button" class="dlg-chip" data-add-act="console:give %player_name% diamond 1">+ Give Item</button>
                  <button type="button" class="dlg-chip" data-add-act="message:&6[NPC] &eQuest accepted!">+ Message</button>
                  <button type="button" class="dlg-chip" data-add-act="sound:entity.player.levelup;0.8;1.2">+ Sound</button>
                  <button type="button" class="dlg-chip" data-add-act="player:spawn">+ Player Cmd</button>
                </div>
                <textarea class="a-acts" rows="2" placeholder="console:give %player_name% diamond 1"></textarea>
              </div>
            </div>
          </details>
        </div>`;

      const label = card.querySelector('.dlg-ans-label');
      label.textContent = stripColorTags(a.text) || `Choice ${idx + 1}`;
      card.querySelector('.dlg-ans-mode-tag').textContent = actType === 'goto' ? 'goto' : actType;
      const ansKey = `${p.id}#${idx}`;
      if (collapsedAnsKeys.has(ansKey)) card.classList.add('collapsed');
      card.querySelector('.dlg-ans-head').addEventListener('click', () => {
        const collapsed = card.classList.toggle('collapsed');
        if (collapsed) collapsedAnsKeys.add(ansKey);
        else collapsedAnsKeys.delete(ansKey);
      });
      makeRichEditor(card.querySelector('.a-text'), { multiline: false });
      makeRichEditor(card.querySelector('.a-reply'), { multiline: true });
      card.querySelector('.a-text').value = a.text || '';
      const modeSel = card.querySelector('.a-mode');
      modeSel.value = actType;
      const gotoWrap = card.querySelector('.a-goto-wrap');
      const replyWrap = card.querySelector('.a-reply-wrap');
      const gotoSel = card.querySelector('.a-goto-sel');
      populatePageSelect(gotoSel, a.goto || '', true);
      card.querySelector('.a-reply').value = (a.reply || []).join('\n');
      card.querySelector('.a-cond').value = a.condition || '';
      card.querySelector('.a-acts').value = (a.actions || []).join('\n');

      const syncModeVis = (m) => {
        gotoWrap.style.display = m === 'goto' ? 'flex' : 'none';
        replyWrap.style.display = m === 'reply' ? 'flex' : 'none';
      };
      syncModeVis(actType);

      if (a.condition || (a.actions && a.actions.length)) {
        card.querySelector('.dlg-adv').open = true;
      }

      card.querySelector('.del-ans').addEventListener('click', (e) => {
        e.stopPropagation();
        p.answers.splice(idx, 1);
        if (selectedAnsIdx >= p.answers.length) selectedAnsIdx = 0;
        renderPageList();
        syncPageInputs();
        renderPreview(false);
        saveLocal();
      });

      card.querySelector('.a-text').addEventListener('input', (e) => {
        a.text = e.target.value;
        label.textContent = stripColorTags(a.text) || `Choice ${idx + 1}`;
        renderPreview(false);
        renderFlowIfOpen();
        saveLocal();
      });

      modeSel.addEventListener('change', (e) => {
        const m = e.target.value;
        syncModeVis(m);
        if (m === 'goto') {
          a.reply = [];
          if (!a.goto && proj.pages.length > 1) {
            const other = proj.pages.find((_, i) => i !== activePageIdx);
            if (other) a.goto = other.id;
          }
          populatePageSelect(gotoSel, a.goto || '', true);
        } else if (m === 'reply') {
          a.goto = '';
          if (!a.reply || !a.reply.length) a.reply = ['Thank you, adventurer!'];
          card.querySelector('.a-reply').value = a.reply.join('\n');
        } else {
          a.goto = '';
          a.reply = [];
        }
        renderPageList();
        saveLocal();
      });

      gotoSel.addEventListener('change', (e) => {
        if (e.target.value === '__create_new__') {
          const newId = createQuickPage();
          a.goto = newId;
          renderPageList();
          populatePageSelect(gotoSel, newId, true);
          setStatus(`Created & linked page "${newId}"`);
        } else {
          a.goto = e.target.value;
          renderPageList();
        }
        saveLocal();
      });

      card.querySelector('.a-goto-open').addEventListener('click', () => openPageById(a.goto));
      card.querySelector('.a-reply').addEventListener('input', (e) => { a.reply = splitLines(e.target.value); renderFlowIfOpen(); saveLocal(); });
      card.querySelector('.a-cond').addEventListener('input', (e) => { a.condition = e.target.value; saveLocal(); });
      const actsEl = card.querySelector('.a-acts');
      actsEl.addEventListener('input', (e) => { a.actions = splitLines(e.target.value); saveLocal(); });
      card.querySelectorAll('[data-add-act]').forEach(chip => {
        chip.addEventListener('click', () => {
          const line = chip.dataset.addAct;
          a.actions = a.actions || [];
          a.actions.push(line);
          actsEl.value = a.actions.join('\n');
          saveLocal();
        });
      });

      wrap.appendChild(card);
    });
  }

  /* ───────────── Right Dock: Style & Settings Tab ───────────── */
  function syncStyleInputs() {
    const t = activeThemeObj();
    $('#dlg-id').value = proj.id || 'kingdom_demo';
    $('#dlg-ns').value = proj.namespace || 'kzdlg';

    $('#dlg-active-tpl-name').textContent = t.name;
    $('#dlg-active-tpl-id').textContent = t.id;
    setImg($('#dlg-active-tpl-thumb'), t.bgPreview);

    $('#inp-speaker').value = proj.speaker || 'NPC';
    $('#inp-typing-speed').value = proj.settings.typingSpeed ?? 1;
    $('#inp-range').value = proj.settings.range ?? 5;
    $('#inp-effect').value = proj.settings.effect || 'freeze';
    $('#chk-freeze-player').checked = (proj.settings.effect || 'freeze') !== 'none';
    $('#inp-bedrock-mode').value = proj.settings.bedrockMode || 'hybrid';

    $('#chk-show-name').checked = proj.settings.showName !== false;
    $('#chk-show-portrait').checked = proj.settings.showPortrait !== false;
    $('#chk-bg-fog').checked = proj.settings.backgroundFog !== false;
    $('#chk-ans-num').checked = proj.settings.answerNumbers !== false;
    $('#chk-prevent-exit').checked = !!proj.settings.preventExit;
    $('#chk-prevent-skip').checked = !!proj.settings.preventSkip;

    $('#col-name').value = proj.colors.name || t.nameColor;
    $('#col-dialogue').value = proj.colors.dialogue || t.textColor;
    $('#col-answer').value = proj.colors.answer || t.textColor;
    $('#col-selected').value = proj.colors.selected || t.accent;

    $('#snd-typing').value = proj.sounds.typing || '';
    $('#snd-selection').value = proj.sounds.selection || '';
    $('#snd-confirm').value = proj.sounds.confirm || '';

    for (const k of ['dialogueBg', 'portraitFrame', 'avatar', 'nameplate', 'answerBg']) {
      const st = $(`#st-${k}`);
      const has = !!(proj.customTextures && proj.customTextures[k]);
      if (st) {
        st.textContent = has ? 'Custom PNG' : (k === 'avatar' ? 'Default' : 'Template');
        st.classList.toggle('custom', has);
      }
    }
  }

  /* ───────────── Live Preview ───────────── */
  function renderPreview(animate) {
    if (typeTimer) { clearInterval(typeTimer); typeTimer = null; }
    const p = currentPage();
    const t = activeThemeObj();
    const speaker = (p.speaker && p.speaker.trim()) || proj.speaker || 'NPC';

    $('#prev-fog').style.opacity = proj.settings.backgroundFog ? '1' : '0';

    const bgSrc = proj.customTextures?.dialogueBg || t.bgPreview;
    const pfSrc = proj.customTextures?.portraitFrame || t.portraitPreview;
    const avSrc = proj.customTextures?.avatar || '';
    const npSrc = proj.customTextures?.nameplate || t.answerPreview;
    const ansSrc = proj.customTextures?.answerBg || t.answerBoxPreview || t.answerPreview;

    setImg($('#prev-box-img'), bgSrc);
    setImg($('#prev-portrait-frame'), pfSrc);
    setImg($('#prev-avatar-img'), avSrc);
    $('#prev-avatar-img').style.display = avSrc ? 'block' : 'none';
    setImg($('#prev-nameplate-img'), npSrc);

    const showPortrait = !!proj.settings.showPortrait;
    const boxWrap = $('#prev-box-wrap');
    boxWrap.classList.toggle('has-portrait', showPortrait);
    boxWrap.classList.toggle('no-art', !bgSrc);
    $('#prev-portrait').classList.toggle('no-art', !pfSrc);
    $('#prev-nameplate').classList.toggle('no-art', !npSrc);
    $('#prev-portrait').style.display = showPortrait ? 'flex' : 'none';
    $('#prev-nameplate').style.display = proj.settings.showName ? 'flex' : 'none';
    if (inPlaceEl !== $('#prev-speaker-text')) setRich($('#prev-speaker-text'), speaker, proj.colors.name || t.nameColor);

    const srcLines = (overrideReply || p.lines || []).map(String);
    const bodyCol = proj.colors.dialogue || t.textColor;
    const bodyEl = $('#prev-body-text');
    bodyEl.style.color = bodyCol;
    // Wrap exactly like KaizerCore (186 px, Minecraft widths); long text = several 4-line parts, click to continue
    const wrapped = wrapGlyphLines(srcLines, BOX_WRAP_PX.java);
    previewPartCount = Math.max(1, Math.ceil(wrapped.length / BOX_MAX_LINES));
    if (previewPart >= previewPartCount) previewPart = previewPartCount - 1;
    const lastPart = previewPart === previewPartCount - 1;
    const shownGlyphs = [];
    wrapped.slice(previewPart * BOX_MAX_LINES, previewPart * BOX_MAX_LINES + BOX_MAX_LINES)
      .forEach((l, i) => { if (i) shownGlyphs.push(NL()); shownGlyphs.push(...l); });
    const totalVisible = shownGlyphs.filter(g => g.ch !== '\n').length;
    const showTyped = (n) => {
      if (inPlaceEl === bodyEl) return;
      const out = [];
      let k = 0;
      for (const g of shownGlyphs) {
        if (g.ch === '\n') { out.push(g); continue; }
        if (k >= n) break;
        out.push(g);
        k++;
      }
      renderGlyphsInto(bodyEl, out, bodyCol);
      bodyEl.classList.toggle('has-parts', previewPartCount > 1);
      bodyEl.dataset.part = previewPartCount > 1
        ? `Part ${previewPart + 1}/${previewPartCount}${lastPart ? '' : ' · click to continue ▶'}` : '';
    };
    updateFitWarning();

    const answersEl = $('#prev-answers');
    const editingAnswer = !!(inPlaceEl && answersEl.contains(inPlaceEl));
    if (!editingAnswer) answersEl.innerHTML = '';
    const showAnswers = !overrideReply && lastPart && (p.answers || []).length > 0 && previewMode !== 'bedrock-hud';
    if (showAnswers && !editingAnswer) {
      const boxImg = document.createElement('img');
      boxImg.className = 'ans-panel-bg';
      setImg(boxImg, ansSrc);
      boxImg.alt = '';
      answersEl.appendChild(boxImg);
      const handSrc = t.handPreview || '';
      (p.answers || []).forEach((a, idx) => {
        const btn = document.createElement('div');
        btn.className = 'mc-ans-btn' + (idx === selectedAnsIdx ? ' selected' : '');
        btn.dataset.ai = String(idx);
        const prefix = proj.settings.answerNumbers ? `${idx + 1}. ` : '';
        btn.innerHTML = `
          ${handSrc ? '<img class="ans-hand" alt="" />' : ''}
          <span class="ans-txt"><span class="ans-num"></span><span class="ans-label"></span></span>`;
        if (handSrc) setImg(btn.querySelector('.ans-hand'), handSrc);
        const paintAns = (sel) => {
          const col = sel ? (proj.colors.selected || t.accent) : (proj.colors.answer || t.textColor);
          const num = btn.querySelector('.ans-num');
          num.textContent = prefix;
          num.style.color = col;
          const lbl = btn.querySelector('.ans-label');
          if (lbl === inPlaceEl) return;
          // only recolour on hover: replacing the nodes under the mouse would swallow the click
          if (lbl._txt !== (a.text || '')) { setRich(lbl, a.text || '', col); lbl._txt = a.text || ''; }
          else lbl.querySelectorAll('span[data-def]').forEach(s => { s.style.color = col; });
        };
        btn._paint = paintAns;
        paintAns(idx === selectedAnsIdx);
        btn.addEventListener('mouseenter', () => {
          selectedAnsIdx = idx;
          answersEl.querySelectorAll('.mc-ans-btn').forEach((el, j) => {
            el.classList.toggle('selected', j === idx);
            if (el._paint) el._paint(j === idx);
          });
        });
        btn.addEventListener('click', () => { if (previewInteract === 'test') triggerAnswer(a); });
        answersEl.appendChild(btn);
      });
    }

    const hintEl = $('#prev-footer-hint');
    if (!lastPart) {
      hintEl.textContent = previewMode === 'java' ? 'Click to continue ▶ · Sneak to exit' : '[Tap / Click to continue ▶]';
    } else if (previewMode === 'bedrock-hud') {
      hintEl.textContent = (p.answers || []).length ? 'Typing complete → opens Bedrock choice form' : 'Tap / Right-Click to continue';
    } else if (previewMode === 'bedrock-form') {
      hintEl.textContent = 'Bedrock bottom form · tap a choice';
    } else {
      hintEl.textContent = showAnswers ? 'Scroll hotbar + Click to select · Sneak to exit' : 'Right-Click to continue · Sneak to exit';
    }

    if (animate && previewMode !== 'bedrock-form') {
      let i = 0;
      showTyped(0);
      const ms = Math.max(18, (proj.settings.typingSpeed || 1) * 32);
      typeTimer = setInterval(() => {
        i++;
        showTyped(i);
        if (i >= totalVisible) { clearInterval(typeTimer); typeTimer = null; }
      }, ms);
    } else {
      showTyped(totalVisible);
    }
  }

  function triggerAnswer(ans) {
    previewPart = 0;
    if (ans.goto) {
      const idx = proj.pages.findIndex(x => x.id === ans.goto);
      if (idx >= 0) {
        activePageIdx = idx;
        selectedAnsIdx = 0;
        overrideReply = null;
        renderPageList();
        syncPageInputs();
        renderPreview(true);
        refreshDocUi();   // not an edit: the saved state stays
        setStatus(`Branched → page "${ans.goto}"`);
        return;
      }
    }
    if (ans.reply && ans.reply.length) {
      overrideReply = ans.reply;
      renderPreview(true);
      setStatus('Showing answer reply (press Space to replay)');
      return;
    }
    setStatus('Dialogue ended (press Space to replay)');
  }

  /* ───────────── Flow view: page map, drag a port onto a page to link it ───────────── */
  let centerView = 'preview';
  const FLOW_COL_W = 250, FLOW_NODE_W = 200;

  function flowPos() {
    proj.flow = proj.flow || {};
    proj.flow.pos = proj.flow.pos || {};
    return proj.flow.pos;
  }

  function estNodeH(p) { return 64 + Math.max(1, (p.answers || []).length) * 22; }

  /** Columns by link depth from the start page; pages nobody links to go in a last column. */
  function autoLayout(force) {
    const pos = flowPos();
    const info = linkInfo();
    const depth = proj.pages.map(() => -1);
    if (proj.pages.length) depth[0] = 0;
    const q = proj.pages.length ? [0] : [];
    while (q.length) {
      const i = q.shift();
      for (const l of pageOutLinks(proj.pages[i])) {
        const j = info.byId.get(l.target);
        if (j != null && depth[j] < 0) { depth[j] = depth[i] + 1; q.push(j); }
      }
    }
    const maxD = Math.max(0, ...depth);
    const colY = {};
    delete pos[''];
    proj.pages.forEach((p, i) => {
      if (!p.id || (!force && pos[p.id])) return;
      const d = depth[i] < 0 ? maxD + 1 : depth[i];
      const y = colY[d] ?? 70;
      pos[p.id] = { x: 60 + d * FLOW_COL_W, y };
      colY[d] = y + estNodeH(p) + 26;
    });
  }

  function setCenterView(v) {
    centerView = v;
    $$('#dlg-center-view [data-cview]').forEach(b => b.classList.toggle('active', b.dataset.cview === v));
    $('.dlg-pasteboard').hidden = v !== 'preview';
    $('#dlg-flow').hidden = v !== 'flow';
    $('#dlg-preview-modes').hidden = v !== 'preview';
    $('#dlg-doc-meta').textContent = v === 'flow' ? 'Page Flow' : (MODE_META[previewMode] || '');
    try { localStorage.setItem('kz_dlg_center_view', v); } catch {}
    if (v === 'flow') renderFlow();
  }

  function renderFlowIfOpen() { if (centerView === 'flow') renderFlow(); }

  function renderFlow() {
    const nodesEl = $('#dlg-flow-nodes');
    const canvas = $('#dlg-flow-canvas');
    if (!nodesEl || !canvas) return;
    autoLayout(false);
    const pos = flowPos();
    const info = linkInfo();
    nodesEl.innerHTML = '';
    let maxX = 0, maxY = 0;

    proj.pages.forEach((p, idx) => {
      const at = pos[p.id] || { x: 30, y: 30 };
      const node = document.createElement('div');
      node.className = 'dlg-fnode' + (idx === activePageIdx ? ' active' : '') + (idx === 0 ? ' start' : '') + (!info.reach[idx] ? ' unreachable' : '');
      node.style.left = `${at.x}px`;
      node.style.top = `${at.y}px`;
      node.dataset.idx = String(idx);
      node.innerHTML = `
        <div class="dlg-fnode-head">
          <span class="dlg-page-num">${idx + 1}</span>
          <span class="dlg-fnode-id"></span>
          ${idx === 0 ? '<span class="dlg-page-tag start">Start</span>' : ''}
        </div>
        <div class="dlg-fnode-text"></div>
        <div class="dlg-fnode-outs"></div>`;
      node.querySelector('.dlg-fnode-id').textContent = p.id || `page_${idx + 1}`;
      setRich(node.querySelector('.dlg-fnode-text'), stripColorTags((p.lines || [])[0] || '') ? (p.lines || [])[0] : '(empty)', '#cfcfcf');
      const outs = node.querySelector('.dlg-fnode-outs');
      const addRow = (label, kind, ai, target, cls) => {
        const row = document.createElement('div');
        row.className = 'dlg-fport-row ' + (cls || '');
        row.innerHTML = '<span class="dlg-fport-label"></span><span class="dlg-fport" title="Drag onto a page to link · right-click to unlink"></span>';
        setRich(row.querySelector('.dlg-fport-label'), label, '');
        const port = row.querySelector('.dlg-fport');
        port.dataset.kind = kind;
        port.dataset.page = String(idx);
        if (ai != null) port.dataset.ai = String(ai);
        if (target) {
          port.dataset.target = target;
          port.classList.add(info.byId.has(target) ? 'linked' : 'broken');
        }
        outs.appendChild(row);
      };
      if ((p.answers || []).length) {
        p.answers.forEach((a, ai) => {
          const tail = a.goto ? '' : ((a.reply && a.reply.length) ? ' (reply)' : ' (close)');
          addRow(`${ai + 1}. ${a.text || 'Choice'}${tail}`, 'ans', ai, a.goto, '');
        });
      } else {
        addRow(p.goto ? 'Next page' : 'End — drag to link', 'goto', null, p.goto, p.goto ? '' : 'end');
      }
      nodesEl.appendChild(node);
      maxX = Math.max(maxX, at.x + FLOW_NODE_W);
      maxY = Math.max(maxY, at.y + estNodeH(p));
    });

    canvas.style.width = `${maxX + 320}px`;
    canvas.style.height = `${maxY + 240}px`;
    drawFlowEdges();
  }

  function portPoint(port, canvasRect) {
    const r = port.getBoundingClientRect();
    return { x: r.left + r.width / 2 - canvasRect.left, y: r.top + r.height / 2 - canvasRect.top };
  }

  function edgePath(a, b) {
    if (b.x < a.x + 30) {
      // link back to an earlier page: arc over the top instead of cutting through the cards
      const lift = Math.max(6, Math.min(a.y, b.y) - 50);
      const inX = Math.max(4, b.x - 60);
      return `M${a.x},${a.y} C${a.x + 90},${a.y} ${a.x + 90},${lift} ${(a.x + b.x) / 2},${lift} S${inX},${b.y} ${b.x},${b.y}`;
    }
    const dx = Math.max(40, Math.abs(b.x - a.x) / 2);
    return `M${a.x},${a.y} C${a.x + dx},${a.y} ${b.x - dx},${b.y} ${b.x},${b.y}`;
  }

  function drawFlowEdges(temp) {
    const svg = $('#dlg-flow-edges');
    const canvas = $('#dlg-flow-canvas');
    const cr = canvas.getBoundingClientRect();
    svg.setAttribute('width', canvas.style.width);
    svg.setAttribute('height', canvas.style.height);
    const nodes = $$('#dlg-flow-nodes .dlg-fnode');
    const idToNode = new Map(nodes.map(n => [proj.pages[+n.dataset.idx]?.id, n]));
    let html = '<defs>'
      + '<marker id="dlg-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#6aa9ef"/></marker>'
      + '<marker id="dlg-arrow-sel" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#f5c542"/></marker>'
      + '</defs>';
    let selPath = null;
    $$('#dlg-flow-nodes .dlg-fport.linked').forEach(port => {
      const tgt = idToNode.get(port.dataset.target);
      if (!tgt) return;
      const a = portPoint(port, cr);
      const tr = tgt.getBoundingClientRect();
      const b = { x: tr.left - cr.left - 2, y: tr.top - cr.top + 15 };
      const key = edgeKey(+port.dataset.page, port.dataset.kind, port.dataset.ai);
      const isSel = selectedEdge === key;
      const active = +port.dataset.page === activePageIdx;
      const d = edgePath(a, b);
      html += `<path class="dlg-fedge${active ? ' active' : ''}${isSel ? ' selected' : ''}" d="${d}" marker-end="url(#${isSel ? 'dlg-arrow-sel' : 'dlg-arrow'})"/>`;
      // wide invisible stroke so the line is easy to click
      html += `<path class="dlg-fedge-hit" d="${d}" data-edge="${key}"><title>Click to select · Delete to remove this link</title></path>`;
      if (isSel) selPath = d;
    });
    if (temp) html += `<path class="dlg-fedge temp" d="${edgePath(temp.a, temp.b)}"/>`;
    svg.innerHTML = html;

    // ✕ button at the middle of the selected link
    const del = $('#dlg-flow-edge-del');
    if (del) {
      if (selPath && !temp) {
        const probe = svg.querySelector(`.dlg-fedge-hit[data-edge="${selectedEdge}"]`);
        const mid = probe.getPointAtLength(probe.getTotalLength() / 2);
        del.style.left = `${mid.x}px`;
        del.style.top = `${mid.y}px`;
        del.hidden = false;
      } else {
        del.hidden = true;
        if (!selPath) selectedEdge = null;
      }
    }
  }

  let selectedEdge = null;
  const edgeKey = (page, kind, ai) => `${page}:${kind}:${ai ?? ''}`;

  function deleteSelectedEdge() {
    if (!selectedEdge) return false;
    const [page, kind, ai] = selectedEdge.split(':');
    const p = proj.pages[+page];
    const from = p?.id;
    const to = kind === 'ans' ? p?.answers?.[+ai]?.goto : p?.goto;
    selectedEdge = null;
    setPortTarget(+page, kind, ai === '' ? null : +ai, '');
    setStatus(`Removed link "${from}" → "${to}"`);
    return true;
  }

  /** Point a port (choice or next-page) at a page id ('' = unlink). */
  function setPortTarget(pageIdx, kind, ai, targetId) {
    const p = proj.pages[pageIdx];
    if (!p) return;
    if (kind === 'ans') {
      const a = p.answers?.[ai];
      if (!a) return;
      a.goto = targetId;
      if (targetId) a.reply = [];
    } else {
      p.goto = targetId;
      if (targetId) p.answers = [];
    }
    renderPageList();
    if (pageIdx === activePageIdx) syncPageInputs();
    renderPreview(false);
    saveLocal();
  }

  function bindFlow() {
    const wrap = $('#dlg-flow');
    const canvas = $('#dlg-flow-canvas');
    let drag = null;

    canvas.addEventListener('mousedown', (e) => {
      if (e.button !== 0) return;
      if (e.target.closest('#dlg-flow-edge-del')) return;
      const hit = e.target.closest('.dlg-fedge-hit');
      if (hit) {
        e.preventDefault();
        selectedEdge = hit.dataset.edge;
        drawFlowEdges();
        setStatus('Link selected · press Delete or click ✕ to remove it');
        return;
      }
      if (selectedEdge) { selectedEdge = null; drawFlowEdges(); }
      const port = e.target.closest('.dlg-fport');
      const node = e.target.closest('.dlg-fnode');
      if (port) {
        e.preventDefault();
        drag = { type: 'link', port };
        return;
      }
      if (node) {
        e.preventDefault();
        const idx = +node.dataset.idx;
        const at = flowPos()[proj.pages[idx].id] || { x: 0, y: 0 };
        drag = { type: 'node', node, idx, sx: e.clientX, sy: e.clientY, ox: at.x, oy: at.y, moved: false };
      }
    });

    document.addEventListener('mousemove', (e) => {
      if (!drag) return;
      if (drag.type === 'node') {
        const dx = e.clientX - drag.sx, dy = e.clientY - drag.sy;
        if (Math.abs(dx) + Math.abs(dy) > 3) drag.moved = true;
        if (!drag.moved) return;
        const x = Math.max(0, Math.round(drag.ox + dx)), y = Math.max(0, Math.round(drag.oy + dy));
        drag.node.style.left = `${x}px`;
        drag.node.style.top = `${y}px`;
        flowPos()[proj.pages[drag.idx].id] = { x, y };
        drawFlowEdges();
      } else {
        const cr = canvas.getBoundingClientRect();
        drawFlowEdges({ a: portPoint(drag.port, cr), b: { x: e.clientX - cr.left, y: e.clientY - cr.top } });
        $$('.dlg-fnode.drop').forEach(n => n.classList.remove('drop'));
        document.elementFromPoint(e.clientX, e.clientY)?.closest?.('.dlg-fnode')?.classList.add('drop');
      }
    });

    document.addEventListener('mouseup', (e) => {
      if (!drag) return;
      const d = drag;
      drag = null;
      $$('.dlg-fnode.drop').forEach(n => n.classList.remove('drop'));
      if (d.type === 'node') {
        if (!d.moved) selectPage(d.idx);
        else { saveLocal(); renderFlow(); }
        return;
      }
      const port = d.port;
      const from = +port.dataset.page;
      const ai = port.dataset.ai != null ? +port.dataset.ai : null;
      const hit = document.elementFromPoint(e.clientX, e.clientY);
      const targetNode = hit?.closest?.('.dlg-fnode');
      if (targetNode) {
        const target = proj.pages[+targetNode.dataset.idx];
        setPortTarget(from, port.dataset.kind, ai, target.id);
        setStatus(`Linked "${proj.pages[from].id}" → "${target.id}"`);
      } else if (hit && canvas.contains(hit)) {
        // dropped on empty canvas: create a new page there and link to it
        const cr = canvas.getBoundingClientRect();
        const id = createQuickPage();
        flowPos()[id] = { x: Math.round(e.clientX - cr.left), y: Math.max(0, Math.round(e.clientY - cr.top - 15)) };
        setPortTarget(from, port.dataset.kind, ai, id);
        setStatus(`Created page "${id}" and linked it`);
      } else {
        drawFlowEdges();
      }
    });

    canvas.addEventListener('contextmenu', (e) => {
      const port = e.target.closest('.dlg-fport');
      if (!port || !port.dataset.target) return;
      e.preventDefault();
      setPortTarget(+port.dataset.page, port.dataset.kind, port.dataset.ai != null ? +port.dataset.ai : null, '');
      setStatus('Link removed');
    });

    $('#dlg-flow-edge-del').addEventListener('click', () => deleteSelectedEdge());
    document.addEventListener('keydown', (e) => {
      if (centerView !== 'flow' || !selectedEdge) return;
      if (document.activeElement?.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(document.activeElement?.tagName || '')) return;
      if (e.key === 'Delete' || e.key === 'Backspace') { e.preventDefault(); deleteSelectedEdge(); }
      else if (e.key === 'Escape') { selectedEdge = null; drawFlowEdges(); }
    });

    $('#btn-flow-layout').addEventListener('click', () => { autoLayout(true); renderFlow(); saveLocal(); setStatus('Pages arranged by link order'); });
    $('#dlg-center-view').addEventListener('click', (e) => {
      const b = e.target.closest('[data-cview]');
      if (b) setCenterView(b.dataset.cview);
    });
    if (window.ResizeObserver) new ResizeObserver(() => { if (centerView === 'flow') drawFlowEdges(); }).observe(wrap);
  }

  function makeStartPage() {
    if (activePageIdx === 0) { setStatus('This page is already the start page.'); return; }
    const [p] = proj.pages.splice(activePageIdx, 1);
    proj.pages.unshift(p);
    activePageIdx = 0;
    renderPageList();
    syncPageInputs();
    saveLocal();
    setStatus(`"${p.id}" is now the start page`);
  }

  /* ───────────── WYSIWYG rich text editors ─────────────
     Fields show colours instead of raw codes. The stored value is still plain "&#RRGGBB…" text
     (lines joined by '\n'), so export, YAML and the KaizerCore runtime are unchanged. */
  let richTarget = null;
  let showCodes = false;
  let inPlaceEl = null;
  const NL = () => ({ ch: '\n', rgb: null, deco: 0 });
  const RICH_LABELS = { 'inp-page-lines': 'NPC text', 'inp-page-speaker': 'Speaker', 'inp-speaker': 'Default NPC name',
    'prev-body-text': 'NPC text (preview)', 'prev-speaker-text': 'Speaker (preview)' };

  function valueToGlyphs(value) {
    const out = [];
    String(value ?? '').split('\n').forEach((line, i) => { if (i) out.push(NL()); out.push(...parseRich(line)); });
    return out;
  }
  const plainGlyphs = (v) => [...String(v ?? '')].map(ch => ch === '\n' ? NL() : { ch, rgb: null, deco: 0 });

  /** Glyphs of one line → shortest code string (&#RRGGBB + &l &o &n &m, &r back to default). */
  function serializeLine(glyphs) {
    let out = '', rgb = null, deco = 0;
    for (const g of glyphs) {
      if (g.rgb !== rgb || (deco & ~g.deco)) {
        out += g.rgb ? `&#${g.rgb.slice(1)}` : '&r';
        rgb = g.rgb;
        deco = 0;
      }
      const add = g.deco & ~deco;
      if (add & D_BOLD) out += '&l';
      if (add & D_ITALIC) out += '&o';
      if (add & D_UNDER) out += '&n';
      if (add & D_STRIKE) out += '&m';
      deco = g.deco;
      out += g.ch;
    }
    return out;
  }

  function glyphsToValue(glyphs) {
    const lines = [[]];
    for (const g of glyphs) { if (g.ch === '\n') lines.push([]); else lines[lines.length - 1].push(g); }
    return lines.map(serializeLine).join('\n');
  }

  function styleSpan(span, g, defColor) {
    span.style.color = g.rgb || defColor || '';
    if (g.deco & D_BOLD) span.style.fontWeight = '700';
    if (g.deco & D_ITALIC) span.style.fontStyle = 'italic';
    const dec = [(g.deco & D_UNDER) && 'underline', (g.deco & D_STRIKE) && 'line-through'].filter(Boolean).join(' ');
    if (dec) span.style.textDecoration = dec;
  }

  function renderGlyphsInto(el, glyphs, defColor) {
    el.textContent = '';
    let span = null, key = null, buf = '';
    const flush = () => { if (span) span.textContent = buf; buf = ''; };
    for (const g of glyphs) {
      if (g.ch === '\n') { flush(); span = null; el.appendChild(document.createElement('br')); continue; }
      const k = `${g.rgb}|${g.deco}`;
      if (!span || k !== key) {
        flush();
        span = document.createElement('span');
        span.dataset.rgb = g.rgb || '';
        span.dataset.deco = String(g.deco);
        styleSpan(span, g, defColor);
        el.appendChild(span);
        key = k;
      }
      buf += g.ch;
    }
    flush();
    // a trailing line break needs a second <br> to be visible (same as the browser does)
    if (glyphs.length && glyphs[glyphs.length - 1].ch === '\n') el.appendChild(document.createElement('br'));
  }

  /** DOM → glyphs. Style comes from the nearest span carrying data-rgb / data-deco. */
  function readGlyphs(root) {
    const out = [];
    const walk = (node, rgb, deco) => {
      for (const c of node.childNodes) {
        if (c.nodeType === 3) {
          for (const ch of c.data) out.push(ch === '\n' ? NL() : { ch: ch === ' ' ? ' ' : ch, rgb, deco });
        } else if (c.nodeName === 'BR') {
          out.push(NL());
        } else if (c.nodeType === 1) {
          if (/^(DIV|P)$/.test(c.nodeName) && out.length && out[out.length - 1].ch !== '\n') out.push(NL());
          const has = c.dataset && 'rgb' in c.dataset;
          walk(c, has ? (c.dataset.rgb || null) : rgb, has ? (+c.dataset.deco || 0) : deco);
        }
      }
    };
    walk(root, null, 0);
    if (root.lastChild?.nodeName === 'BR' && out.length && out[out.length - 1].ch === '\n') out.pop();
    return root._rich && !root._rich.multiline ? out.filter(g => g.ch !== '\n') : out;
  }

  const countChars = (node) => node.nodeType === 3 ? node.data.length
    : node.nodeName === 'BR' ? 1 : [...node.childNodes].reduce((n, c) => n + countChars(c), 0);

  function offsetOf(root, node, off) {
    const r = document.createRange();
    r.setStart(root, 0);
    r.setEnd(node, off);
    return countChars(r.cloneContents());
  }

  /** Selection inside root as visible-character offsets (a <br> counts as one). */
  function getSel(root) {
    const sel = window.getSelection();
    if (!sel || !sel.rangeCount) return null;
    const r = sel.getRangeAt(0);
    if (!root.contains(r.startContainer) || !root.contains(r.endContainer)) return null;
    return { s: offsetOf(root, r.startContainer, r.startOffset), e: offsetOf(root, r.endContainer, r.endOffset) };
  }

  function pointAt(root, idx) {
    let count = 0, found = null;
    const walk = (node) => {
      for (const c of node.childNodes) {
        if (found) return;
        if (c.nodeType === 3) {
          if (idx <= count + c.data.length) { found = [c, idx - count]; return; }
          count += c.data.length;
        } else if (c.nodeName === 'BR') {
          if (idx <= count) { found = [node, [...node.childNodes].indexOf(c)]; return; }
          count += 1;
        } else if (c.nodeType === 1) walk(c);
      }
    };
    walk(root);
    return found || [root, root.childNodes.length];
  }

  function setSel(root, s, e) {
    const sel = window.getSelection();
    const r = document.createRange();
    const a = pointAt(root, s), b = pointAt(root, e ?? s);
    r.setStart(a[0], a[1]);
    r.setEnd(b[0], b[1]);
    sel.removeAllRanges();
    sel.addRange(r);
  }

  function richRender(el, value) {
    const def = showCodes ? '' : (typeof el._rich.defColor === 'function' ? el._rich.defColor() : (el._rich.defColor || ''));
    renderGlyphsInto(el, showCodes ? plainGlyphs(value) : valueToGlyphs(value), def);
    el.classList.toggle('is-empty', !String(value ?? '').length);
  }

  function richRead(el) {
    const g = readGlyphs(el);
    return showCodes ? g.map(x => x.ch).join('') : glyphsToValue(g);
  }

  /** Replaces glyphs, re-renders, restores the selection and fires 'input' like a normal edit. */
  function commitGlyphs(el, glyphs, s, e) {
    const v = showCodes ? glyphs.map(x => x.ch).join('') : glyphsToValue(glyphs);
    el._rich.value = v;
    richRender(el, v);
    el.focus();
    setSel(el, s, e ?? s);
    el._rich.lastSel = { s, e: e ?? s };
    el.dispatchEvent(new Event('input', { bubbles: true }));
  }

  /** Types / pastes text at the caret. Plain text takes the style of the character before it. */
  function insertText(el, text) {
    const g = readGlyphs(el);
    const sel = getSel(el) || el._rich.lastSel || { s: g.length, e: g.length };
    let ins;
    if (showCodes) ins = plainGlyphs(text);
    else {
      ins = valueToGlyphs(text);
      const before = g[sel.s - 1];
      if (stripColorTags(text) === text && before && before.ch !== '\n') {
        ins.forEach(x => { if (x.ch !== '\n') { x.rgb = before.rgb; x.deco = before.deco; } });
      }
    }
    if (!el._rich.multiline) ins = ins.filter(x => x.ch !== '\n');
    g.splice(sel.s, sel.e - sel.s, ...ins);
    commitGlyphs(el, g, sel.s + ins.length);
  }

  /**
   * Turns a div into a rich text field with a .value property (so it works like an input).
   * Returns a teardown function.
   */
  function makeRichEditor(el, opts = {}) {
    el._rich = { multiline: !!opts.multiline, defColor: opts.defColor || null, value: '', lastSel: null };
    el.contentEditable = 'true';
    el.spellcheck = false;
    el.setAttribute('data-rich-field', '');
    el.setAttribute('role', 'textbox');
    el.classList.add(opts.inline ? 'dlg-inplace' : 'dlg-rich-edit');
    if (opts.multiline && !opts.inline) el.classList.add('multi');
    Object.defineProperty(el, 'value', {
      configurable: true,
      get() { return el._rich ? el._rich.value : ''; },
      set(v) {
        if (!el._rich) return;
        v = String(v ?? '');
        if (v === el._rich.value && el.childNodes.length) return;
        el._rich.value = v;
        richRender(el, v);
      },
    });
    const onInput = () => {
      el._rich.value = richRead(el);
      el.classList.toggle('is-empty', !el._rich.value);
    };
    const onKey = (e) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        if (el._rich.multiline) insertText(el, '\n');
        else if (opts.onEnter) opts.onEnter();
        return;
      }
      if ((e.ctrlKey || e.metaKey) && ['b', 'i', 'u'].includes(e.key.toLowerCase())) {
        e.preventDefault();
        e.stopPropagation();
        applyRich({ b: 'bold', i: 'italic', u: 'underline' }[e.key.toLowerCase()]);
      }
      if (e.key === 'Escape' && opts.onEscape) { e.preventDefault(); opts.onEscape(); }
    };
    const onPaste = (e) => {
      e.preventDefault();
      // Birdflop / &x / &# / <#> codes become colours; a literal "\n" becomes a real line break
      const t = (e.clipboardData?.getData('text/plain') || '').replace(/\r\n?/g, '\n').replace(/\\n/g, '\n');
      insertText(el, t);
    };
    const onDrop = (e) => e.preventDefault();
    el.addEventListener('input', onInput, true);
    el.addEventListener('keydown', onKey);
    el.addEventListener('paste', onPaste);
    el.addEventListener('drop', onDrop);
    el.value = opts.value ?? '';
    return () => {
      el.removeEventListener('input', onInput, true);
      el.removeEventListener('keydown', onKey);
      el.removeEventListener('paste', onPaste);
      el.removeEventListener('drop', onDrop);
      el.contentEditable = 'false';
      el.removeAttribute('data-rich-field');
      el.removeAttribute('role');
      el.classList.remove('dlg-inplace', 'dlg-rich-edit', 'multi', 'rich-target', 'is-empty');
      delete el.value;
      delete el._rich;
    };
  }

  function setShowCodes(on) {
    $$('[data-rich-field]').forEach(el => {
      if (!el._rich) return;
      const v = el.value;
      showCodes = on;
      el._rich.value = null;
      el.value = v;
    });
    showCodes = on;
    $$('[data-rfmt="codes"]').forEach(b => b.classList.toggle('active', on));
    try { localStorage.setItem('kz_dlg_show_codes', on ? '1' : '0'); } catch {}
  }

  /* ── click-to-edit in the live preview ── */
  let previewInteract = 'edit';

  function startInPlace(el, { value, multiline, defColor, onChange }) {
    if (inPlaceEl === el) return;
    finishInPlace();
    if (typeTimer) { clearInterval(typeTimer); typeTimer = null; }
    const teardown = makeRichEditor(el, {
      inline: true, multiline, defColor, value,
      onEnter: () => finishInPlace(), onEscape: () => finishInPlace(),
    });
    const onInput = () => onChange(el.value);
    el.addEventListener('input', onInput);
    inPlaceEl = el;
    inPlaceEl._teardown = () => { el.removeEventListener('input', onInput); teardown(); };
    el.focus();
    setSel(el, countChars(el));
    setRichTarget(el);
    setStatus('Editing in the preview · select text to color it · Esc / click outside to finish');
  }

  function finishInPlace() {
    if (!inPlaceEl) return;
    const el = inPlaceEl;
    inPlaceEl = null;
    el._teardown?.();
    delete el._teardown;
    if (richTarget === el) setRichTarget($('#inp-page-lines'));
    hideBubble();
    renderPreview(false);
  }

  function bindInPlaceEditing() {
    const stage = $('#dlg-stage');
    stage.addEventListener('click', (e) => {
      if (previewInteract === 'test') {
        // Play: clicking anywhere except a choice works like right-click in game
        if (!e.target.closest('.mc-ans-btn')) advancePreview();
        return;
      }
      if (e.target.closest('.dlg-inplace')) return;
      const p = currentPage();
      const t = activeThemeObj();
      if (e.target.closest('#prev-body-text')) {
        overrideReply = null;
        startInPlace($('#prev-body-text'), {
          value: (p.lines || []).join('\n'), multiline: true,
          defColor: () => proj.colors.dialogue || t.textColor,
          onChange: (v) => { p.lines = v.split('\n'); $('#inp-page-lines').value = v; updateFitWarning(); renderPageList(); saveLocal(); },
        });
        return;
      }
      if (e.target.closest('#prev-speaker-text')) {
        const own = !!(p.speaker && p.speaker.trim());
        startInPlace($('#prev-speaker-text'), {
          value: own ? p.speaker : (proj.speaker || 'NPC'), multiline: false,
          defColor: () => proj.colors.name || t.nameColor,
          onChange: (v) => {
            if (own) { p.speaker = v; $('#inp-page-speaker').value = v; }
            else { proj.speaker = v; $('#inp-speaker').value = v; }
            saveLocal();
          },
        });
        return;
      }
      const lbl = e.target.closest('.mc-ans-btn')?.querySelector('.ans-label');
      if (lbl) {
        const ai = +lbl.closest('.mc-ans-btn').dataset.ai;
        const a = p.answers?.[ai];
        if (!a) return;
        startInPlace(lbl, {
          value: a.text || '', multiline: false,
          defColor: () => proj.colors.answer || t.textColor,
          onChange: (v) => { a.text = v; renderAnswersEditor(); renderFlowIfOpen(); saveLocal(); },
        });
      }
    });
    document.addEventListener('mousedown', (e) => {
      if (!inPlaceEl) return;
      if (inPlaceEl.contains(e.target) || e.target.closest('#dlg-rich-bar, #dlg-bubble')) return;
      finishInPlace();
    }, true);
    setPlayMode(false);
  }

  /**
   * One Play button for the whole canvas: off = click text to edit it,
   * on = play like a player (typewriter + clickable choices, Space replays).
   */
  function setPlayMode(on) {
    finishInPlace();
    previewInteract = on ? 'test' : 'edit';
    const btn = $('#btn-play-test');
    if (btn) {
      btn.classList.toggle('active', on);
      btn.querySelector('span').textContent = on ? 'Stop' : 'Play';
      btn.querySelector('use').setAttribute('href', on ? '#d-stop' : '#d-play');
    }
    $$('#toolstrip [data-cmd="play-toggle"]').forEach(b => b.classList.toggle('active', on));
    $('#dlg-stage').classList.toggle('edit-mode', !on);
    $('#dlg-stage').classList.toggle('play-mode', on);
    $('.dlg-stage-hint').textContent = on
      ? 'Playing · click a choice to branch · Space replays · Stop to edit again'
      : 'Click any text to edit it · select text to color it · ▶ Play to test';
    if (on) {
      if (centerView !== 'preview') setCenterView('preview');
      replay();
    } else {
      overrideReply = null;
      renderPreview(false);
    }
  }

  /* ── floating colour bubble above a text selection ── */
  function hideBubble() { const b = $('#dlg-bubble'); if (b) b.hidden = true; }

  function updateBubble() {
    const bubble = $('#dlg-bubble');
    if (!bubble) return;
    const sel = window.getSelection();
    const node = sel && sel.rangeCount ? sel.getRangeAt(0).commonAncestorContainer : null;
    const field = node && (node.nodeType === 1 ? node : node.parentElement)?.closest?.('[data-rich-field]');
    if (field && field._rich) field._rich.lastSel = getSel(field) || field._rich.lastSel;
    if (!field || showCodes || sel.isCollapsed) { hideBubble(); return; }
    const rect = sel.getRangeAt(0).getBoundingClientRect();
    if (!rect.width && !rect.height) { hideBubble(); return; }
    setRichTarget(field);
    bubble.hidden = false;
    const bw = bubble.offsetWidth, bh = bubble.offsetHeight;
    const left = Math.max(6, Math.min(window.innerWidth - bw - 6, rect.left + rect.width / 2 - bw / 2));
    const top = rect.top - bh - 8 < 4 ? rect.bottom + 8 : rect.top - bh - 8;
    bubble.style.left = `${left}px`;
    bubble.style.top = `${top}px`;
  }

  function buildSwatches(container, onPick) {
    const palette = ['#f5c542', '#ff5555', '#55ff55', '#55ffff', '#3a8ee6', '#ff55ff', '#ffffff'];
    container.innerHTML = '';
    palette.forEach(c => {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'dlg-rich-swatch';
      b.style.background = c;
      b.title = `Color ${c}`;
      b.addEventListener('mousedown', (e) => e.preventDefault());
      b.addEventListener('click', () => onPick(c));
      container.appendChild(b);
    });
  }

  function setRichTarget(el) {
    richTarget = el;
    $$('.rich-target').forEach(x => x.classList.remove('rich-target'));
    if (el) el.classList.add('rich-target');
    const lbl = $('#dlg-rich-target');
    if (lbl) lbl.textContent = el ? (RICH_LABELS[el.id] || el.dataset.richName || 'Text') : 'NPC text';
  }

  /** Colour code active right before position pos (so text after a styled selection keeps its colour). */
  function activeColorAt(v, pos) {
    let code = '';
    for (let i = 0; i < pos;) {
      const cl = codeLen(v, i);
      if (!cl) { i++; continue; }
      const k = (v[i + 1] || '').toLowerCase();
      if (cl >= 7 || '0123456789abcdef'.includes(k)) code = cl === 7 ? '&' + v.substr(i, 7) : v.substr(i, cl);
      else if (k === 'r') code = '';
      i += cl;
    }
    return code;
  }

  const hexNoHash = (c) => String(c || '#ffffff').replace('#', '').toLowerCase();
  function lerpHex(a, b, t) {
    const pa = parseInt(hexNoHash(a), 16), pb = parseInt(hexNoHash(b), 16);
    const ch = (sh) => Math.round(((pa >> sh) & 255) + ((((pb >> sh) & 255) - ((pa >> sh) & 255)) * t));
    return ((ch(16) << 16) | (ch(8) << 8) | ch(0)).toString(16).padStart(6, '0');
  }

  function applyRich(kind, color) {
    if (kind === 'codes') { setShowCodes(!showCodes); return; }
    const el = richTarget && document.body.contains(richTarget) && richTarget._rich ? richTarget : $('#inp-page-lines');
    if (!el || !el._rich) return;
    if (!showCodes) { applyRichVisual(el, kind, color); return; }

    // "Show codes" mode: insert raw codes around the selection
    const v = el.value;
    const cur = getSel(el) || el._rich.lastSel || { s: v.length, e: v.length };
    let s = cur.s, e = cur.e;
    const sel = v.slice(s, e);
    const restore = '&r' + activeColorAt(v, s);
    let ins;
    if (kind === 'color') ins = sel ? `&#${hexNoHash(color)}${sel}${restore}` : `&#${hexNoHash(color)}`;
    else if (kind === 'bold') ins = sel ? `&l${sel}${restore}` : '&l';
    else if (kind === 'italic') ins = sel ? `&o${sel}${restore}` : '&o';
    else if (kind === 'reset') ins = '&r';
    else if (kind === 'gradient') {
      const plain = stripColorTags(sel);
      if (!plain.trim()) { setStatus('Select some text first, then click Gradient.'); return; }
      const chars = [...plain];
      const steps = Math.max(1, chars.filter(c => c !== ' ' && c !== '\n').length - 1);
      let k = 0;
      ins = chars.map(c => (c === ' ' || c === '\n') ? c : `&#${lerpHex($('#rich-grad-a').value, $('#rich-grad-b').value, (k++) / steps)}${c}`).join('') + restore;
    } else if (kind === 'clear') {
      if (!sel) { s = 0; e = v.length; ins = stripColorTags(v); }
      else ins = stripColorTags(sel);
    }
    if (ins == null) return;
    const out = v.slice(0, s) + ins + v.slice(e);
    commitGlyphs(el, plainGlyphs(out), s, s + ins.length);
  }

  /** Normal mode: restyle the selected glyphs directly (no codes visible to the user). */
  function applyRichVisual(el, kind, color) {
    const g = readGlyphs(el);
    let sel = getSel(el) || el._rich.lastSel;
    if (!sel || sel.s === sel.e) {
      if (kind === 'clear') sel = { s: 0, e: g.length };
      else { setStatus('Select (drag over) the text first, then pick a color or style.'); return; }
    }
    const s = Math.min(sel.s, sel.e), e = Math.max(sel.s, sel.e);
    const range = g.slice(s, e).filter(x => x.ch !== '\n');
    if (kind === 'color') range.forEach(x => { x.rgb = String(color).toLowerCase(); });
    else if (kind === 'bold' || kind === 'italic' || kind === 'underline') {
      const bit = kind === 'bold' ? D_BOLD : kind === 'italic' ? D_ITALIC : D_UNDER;
      const all = range.length && range.every(x => x.deco & bit);
      range.forEach(x => { x.deco = all ? (x.deco & ~bit) : (x.deco | bit); });
    } else if (kind === 'gradient') {
      const vis = range.filter(x => x.ch !== ' ');
      const steps = Math.max(1, vis.length - 1);
      vis.forEach((x, k) => { x.rgb = '#' + lerpHex($('#rich-grad-a').value, $('#rich-grad-b').value, k / steps); });
    } else if (kind === 'reset' || kind === 'clear') {
      range.forEach(x => { x.rgb = null; x.deco = 0; });
    }
    commitGlyphs(el, g, s, e);
  }

  function initRichBar() {
    const sw = $('#dlg-rich-swatches');
    if (sw) buildSwatches(sw, (c) => applyRich('color', c));
    $$('#dlg-rich-bar [data-rfmt]').forEach(b => {
      b.addEventListener('mousedown', (e) => e.preventDefault());
      b.addEventListener('click', () => {
        const k = b.dataset.rfmt;
        applyRich(k, k === 'color' ? $('#rich-color').value : null);
      });
    });

    // Floating bubble: shows up above any selected text in a rich field
    const bubble = document.createElement('div');
    bubble.id = 'dlg-bubble';
    bubble.className = 'dlg-bubble';
    bubble.hidden = true;
    bubble.innerHTML = `
      <div class="dlg-rich-swatches"></div>
      <span class="dlg-rich-sep"></span>
      <button type="button" class="dlg-rich-btn" data-bfmt="bold" title="Bold (Ctrl+B)"><b>B</b></button>
      <button type="button" class="dlg-rich-btn" data-bfmt="italic" title="Italic (Ctrl+I)"><i>I</i></button>
      <button type="button" class="dlg-rich-btn" data-bfmt="gradient" title="Gradient (colors from the Page panel)">Grad</button>
      <button type="button" class="dlg-rich-btn" data-bfmt="clear" title="Remove colors">✕</button>`;
    document.body.appendChild(bubble);
    buildSwatches(bubble.querySelector('.dlg-rich-swatches'), (c) => applyRich('color', c));
    bubble.addEventListener('mousedown', (e) => e.preventDefault());
    bubble.querySelectorAll('[data-bfmt]').forEach(b => b.addEventListener('click', () => applyRich(b.dataset.bfmt)));
    document.addEventListener('selectionchange', updateBubble);
    $('.dlg-props[data-ipane="page"]')?.addEventListener('scroll', hideBubble);

    // The main toolbar targets whichever rich field was focused last
    document.addEventListener('focusin', (e) => {
      const f = e.target.closest?.('[data-rich-field]');
      if (f) setRichTarget(f);
    });

    makeRichEditor($('#inp-page-lines'), { multiline: true });
    makeRichEditor($('#inp-page-speaker'), { multiline: false });
    makeRichEditor($('#inp-speaker'), { multiline: false });
    setRichTarget($('#inp-page-lines'));
    let codes = false;
    try { codes = localStorage.getItem('kz_dlg_show_codes') === '1'; } catch {}
    if (codes) setShowCodes(true);
  }

  /* ───────────── Commands ───────────── */
  function setInspTab(tab) {
    $$('#dlg-insp-tabs [data-itab]').forEach(x => x.classList.toggle('active', x.dataset.itab === tab));
    $$('[data-ipane]').forEach(p => p.classList.toggle('active', p.dataset.ipane === tab));
  }

  function setPreviewMode(m) {
    previewMode = m;
    previewPart = 0;
    $$('#dlg-preview-modes [data-pmode]').forEach(b => b.classList.toggle('active', b.dataset.pmode === m));
    $('#dlg-stage').dataset.mode = m;
    $('#dlg-doc-meta').textContent = MODE_META[m] || '';
    overrideReply = null;
    renderPreview(m !== 'bedrock-form');
  }

  function addPage() {
    const id = createQuickPage();
    activePageIdx = proj.pages.length - 1;
    selectedAnsIdx = 0;
    overrideReply = null;
    renderPageList();
    syncPageInputs();
    renderPreview(true);
    saveLocal();
    setStatus(`Added page "${id}"`);
  }

  function duplicatePage() {
    const src = currentPage();
    const copy = JSON.parse(JSON.stringify(src));
    copy.id = nextUniquePageId();
    proj.pages.splice(activePageIdx + 1, 0, copy);
    activePageIdx += 1;
    overrideReply = null;
    renderPageList();
    syncPageInputs();
    renderPreview(true);
    saveLocal();
    setStatus(`Duplicated → "${copy.id}"`);
  }

  async function deletePage() {
    if (proj.pages.length <= 1) { setStatus('A dialogue needs at least 1 page.'); return; }
    const p = currentPage();
    const ask = window.kzConfirm || ((m) => Promise.resolve(window.confirm(m)));
    if (!(await ask(`Delete page "${p.id}"?`))) return;
    proj.pages.splice(activePageIdx, 1);
    activePageIdx = Math.max(0, activePageIdx - 1);
    overrideReply = null;
    renderPageList();
    syncPageInputs();
    renderPreview(true);
    saveLocal();
    setStatus(`Deleted page "${p.id}"`);
  }

  function addAnswer() {
    const p = currentPage();
    p.goto = '';
    p.answers = p.answers || [];
    p.answers.push({
      id: String(p.answers.length + 1),
      text: `Choice ${p.answers.length + 1}`,
      goto: '',
      condition: '',
      reply: [],
      sound: 'ui.button.click;0.6;1.2',
      actions: [],
    });
    setInspTab('page');
    renderPageList();
    syncPageInputs();
    renderPreview(false);
    saveLocal();
  }

  function resetTextures() {
    proj.customTextures = { dialogueBg: '', portraitFrame: '', avatar: '', nameplate: '', answerBg: '' };
    proj.avatarId = proj.theme;
    syncStyleInputs();
    renderPreview(false);
    saveLocal();
    setStatus('Reset custom PNG overrides to active template');
  }

  /** own pictures for some of the slots: { dialogueBg: dataUrl, ... } */
  function applyCustomTextures(map) {
    proj.customTextures = proj.customTextures || {};
    Object.assign(proj.customTextures, map);
    if (map.avatar) proj.avatarId = proj.id;
    // own pictures need a Bedrock picture slot no other open dialogue uses
    stashDlgTab();
    const me = DTabs.list[DTabs.active];
    if (DTabs.list.some(o => o !== me && hasOwnPictures(o.proj) && skinSlotOf(o.proj) === skinSlotOf(proj))) proj.bedrockSkinSlot = freeSkinSlot(me);
    else if (!Number.isInteger(proj.bedrockSkinSlot)) proj.bedrockSkinSlot = skinSlotOf(proj);
    syncStyleInputs();
    renderPreview(false);
    saveLocal();
  }

  /* Pixel Studio (pixelstudio.js): every dialogue picture as a tab, starting from the own PNG or the template */
  const TEX_SLOTS = [
    ['dialogueBg', 'Dialogue Frame', (t) => t.bgPreview, [256, 64]],
    ['portraitFrame', 'Portrait Frame', (t) => t.portraitPreview, [64, 64]],
    ['avatar', 'NPC Avatar', () => '', [48, 48]],
    ['nameplate', 'Nameplate', (t) => t.answerPreview, [96, 16]],
    ['answerBg', 'Answer Box', (t) => t.answerBoxPreview || t.answerPreview, [160, 20]],
  ];
  function drawTextures() {
    if (!window.KzPixelStudio) { setStatus('Pixel Studio is not available here'); return; }
    const t = activeThemeObj();
    const docs = proj.pixelDocs || {};
    const pages = TEX_SLOTS.map(([key, label, tpl, size]) => {
      const own = (proj.customTextures && proj.customTextures[key]) || '';
      return { id: key, label, name: key, image: own || tpl(t) || null, doc: own ? docs[key] : null, w: size[0], h: size[1], target: true };
    });
    KzPixelStudio.open({
      title: 'Pixel Studio · Dialogue pictures', saveLabel: 'Use pictures', pages,
      onSave: (r) => {
        const map = {};
        proj.pixelDocs = proj.pixelDocs || {};
        for (const x of [r].concat(r.extra || [])) {
          // only the pictures that were drawn on become own PNGs; new tabs have no slot
          if (!x.id || !x.edited) continue;
          map[x.id] = x.data;
          if (x.doc) proj.pixelDocs[x.id] = x.doc; else delete proj.pixelDocs[x.id];
        }
        const n = Object.keys(map).length;
        if (!n) { setStatus('Pixel Studio: nothing was changed'); return; }
        applyCustomTextures(map);
        setStatus(`Pixel Studio: ${n} picture${n > 1 ? 's' : ''} updated (${Object.keys(map).join(', ')})`);
      },
    }).catch(err => setStatus('Could not open Pixel Studio: ' + err.message));
  }

  async function importLux() {
    if (!invoke) { setStatus('Import requires the KaizerHUD Studio desktop app.'); return; }
    try {
      setStatus('Opening LuxDialogues YAML…');
      const res = await invoke('dialogue_import_lux');
      if (!res) { setStatus('Ready'); return; }
      const next = {
        ...defaultProject(),
        ...res,
        namespace: proj.namespace || 'kzdlg',
        geyserPlatform: proj.geyserPlatform || 'spigot',
        customTextures: proj.customTextures || defaultProject().customTextures,
      };
      if (!isBuiltinTheme(next.theme)) next.theme = 'royal_kingdom';
      splitLiteralNewlines(next);
      adoptProject(next);
      setStatus(`Imported "${proj.id}" as a new project (${proj.pages.length} pages)`);
    } catch (e) { setStatus(`Import error: ${e}`); }
  }

  /* ───────────── Export window (same layout as GUI Studio's Export GUI) ───────────── */

  /** Where the Java resource pack goes — same folders as the HUD Java export and GUI Studio. */
  const PACK_HOSTS = {
    itemsadder: { label: 'ItemsAdder', dir: (ns) => `plugins/ItemsAdder/contents/${ns}_dialogue/resourcepack/`,
      apply: 'Run /iazip — ItemsAdder rebuilds its pack and sends it to players.' },
    nexo: { label: 'Nexo', dir: (ns) => `plugins/Nexo/pack/external_packs/${ns}_dialogue/`,
      apply: 'Reload Nexo (or restart) so it rebuilds its pack.' },
    oraxen: { label: 'Oraxen', dir: () => 'plugins/Oraxen/pack/',
      apply: 'Reload Oraxen (or restart) so it rebuilds its pack.' },
    craftengine: { label: 'CraftEngine', dir: (ns) => `plugins/CraftEngine/resources/kaizer_dialogue_${ns}/`,
      apply: 'Run /ce reload all — CraftEngine rebuilds its pack and sends it to players.' },
    zip: { label: 'Zip only (no pack plugin)', dir: null,
      apply: 'Set the zip as the server resource pack (server.properties, or resource-pack.url in KaizerCore config).' },
  };
  const escAttr = (s) => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  /** Small modal window (title, HTML body, buttons) — resolves { button, root } or null. */
  function dlgWindow(title, bodyHtml, buttons, opts = {}) {
    return new Promise(resolve => {
      const back = document.createElement('div');
      back.className = 'dlg-wmodal';
      back.innerHTML = `<div class="dlg-window">
          <div class="dlg-window-head"><span>${escAttr(title)}</span><button class="icon-btn small" data-close title="Close (Esc)"><svg><use href="#d-close"/></svg></button></div>
          <div class="dlg-window-body">${bodyHtml}</div>
          <div class="dlg-window-foot">${buttons.map(b => `<button class="${b[2] === 'primary' ? 'primary-btn' : 'ghost-btn'}" data-btn="${b[0]}">${escAttr(b[1])}</button>`).join('')}</div>
        </div>`;
      const done = (v) => { back.remove(); document.removeEventListener('keydown', onKey, true); resolve(v); };
      const onKey = (e) => { if (e.key === 'Escape') { e.stopPropagation(); done(null); } };
      back.addEventListener('click', (e) => {
        if (e.target === back || e.target.closest('[data-close]')) return done(null);
        const b = e.target.closest('[data-btn]');
        if (b) done({ button: b.dataset.btn, root: back });
      });
      document.addEventListener('keydown', onKey, true);
      document.body.appendChild(back);
      if (opts.onOpen) opts.onOpen(back);
    });
  }

  /** Problems that block the export (errors) or are worth a look (warnings). */
  function exportProblems() {
    const errors = [], warns = [];
    const info = linkInfo();
    if (!String(proj.id || '').trim()) errors.push('The dialogue has no ID (top bar → Dialogue).');
    proj.pages.forEach((p, i) => {
      const name = p.id || `page ${i + 1}`;
      if (!p.id) errors.push(`Page ${i + 1} has no Page ID.`);
      if (info.broken[i]) warns.push(`"${name}" links to a page that does not exist.`);
      if (i > 0 && !info.reach[i]) warns.push(`"${name}" is not linked from any page (players can never reach it).`);
      if (!(p.lines || []).some(l => stripColorTags(l).trim())) warns.push(`"${name}" has no text.`);
      (p.answers || []).forEach((a, ai) => { if (!stripColorTags(a.text).trim()) warns.push(`"${name}" choice ${ai + 1} has no text.`); });
    });
    info.dupes.forEach(id => { if (id) errors.push(`Page ID "${id}" is used more than once.`); });
    return { errors, warns };
  }

  async function openExportDialog() {
    finishInPlace();
    const ns = proj.namespace || 'kzdlg';
    const id = proj.id || 'dialogue';
    const gp = window.GeyserPlatforms;
    let geyserPlatform = gp ? gp.read() : (proj.geyserPlatform || 'spigot');
    let host = PACK_HOSTS[proj.packHost] ? proj.packHost : 'craftengine';
    const one = exportProblems();
    const choices = proj.pages.reduce((n, p) => n + (p.answers || []).length, 0);
    const longPages = proj.pages.filter(p => wrapGlyphLines(p.lines || [], BOX_WRAP_PX.java).length > BOX_MAX_LINES).length;
    const all = openDialogues();
    const multi = all.length > 1;
    let scope = multi ? 'all' : 'one';
    const own = hasOwnPictures(proj);
    const safe = (s) => String(s || 'dialogue_1').trim().toLowerCase().replace(/[^a-z0-9_-]/g, '_').replace(/^_+|_+$/g, '') || 'dialogue_1';
    // problems of the whole set: the same id twice, two dialogues with own pictures in one slot
    const issues = () => {
      if (scope !== 'all') {
        const errors = one.errors.slice();
        const other = all.find(p => p !== proj && hasOwnPictures(p) && own && skinSlotOf(p) === skinSlotOf(proj));
        if (other) errors.push(`Bedrock picture slot ${skinSlotOf(proj)} is used by the open dialogue "${other.id}": pick a free slot below.`);
        return { errors, warns: one.warns };
      }
      const errors = [], warns = [];
      one.errors.forEach(x => errors.push(`[${proj.id}] ${x}`));
      one.warns.forEach(x => warns.push(`[${proj.id}] ${x}`));
      all.forEach(p => { if (p !== proj && !String(p.id || '').trim()) errors.push('An open dialogue has no ID.'); });
      const ids = new Map(), slots = new Map();
      all.forEach(p => {
        const sid = safe(p.id);
        if (ids.has(sid)) errors.push(`Two open dialogues use the id "${sid}": give every dialogue its own id.`);
        ids.set(sid, true);
        if (hasOwnPictures(p)) {
          const s = skinSlotOf(p);
          if (slots.has(s)) errors.push(`"${slots.get(s)}" and "${p.id}" both use Bedrock picture slot ${s}.`);
          slots.set(s, p.id);
        }
      });
      return { errors, warns };
    };
    const issuesHtml = () => {
      const { errors, warns } = issues();
      return (errors.length ? `<div class="dlg-problems error"><b>Fix these first:</b><br>${errors.map(x => '• ' + escAttr(x)).join('<br>')}</div>` : '')
        + (warns.length ? `<div class="dlg-problems"><b>Check:</b><br>${warns.map(x => '• ' + escAttr(x)).join('<br>')}</div>` : '');
    };
    // one dialogue with its own pictures gets a pack of its own (it can sit next to the others)
    const packLabel = () => (scope === 'one' && own ? `${ns}_${safe(id)}` : ns);
    const bedrockDestOf = (plat) => gp ? gp.packPath(plat, `KaizerDialogue_${packLabel()}.mcpack`) : `plugins/Geyser-Spigot/packs/KaizerDialogue_${packLabel()}.mcpack`;
    const geyserHintOf = (plat) => gp ? gp.get(plat).hint : "Drag this zip's plugins/ folder onto the server's plugins/ folder.";
    const javaDestOf = (h) => PACK_HOSTS[h].dir ? PACK_HOSTS[h].dir(ns) : `KaizerDialogue_${packLabel()}_java_pack.zip`;
    const ymlList = () => (scope === 'all' ? all.map(p => safe(p.id)) : [safe(id)]).map(x => `plugins/KaizerCore/dialogues/${escAttr(x)}.yml`).join('<br>');
    const slotOwner = (s) => { const o = all.find(p => p !== proj && hasOwnPictures(p) && skinSlotOf(p) === s); return o ? o.id : ''; };
    const mySlot = skinSlotOf(proj);

    const body = `
      <div class="dlg-summary">
        <div><span>Pages</span><b>${proj.pages.length}</b></div>
        <div><span>Choices</span><b>${choices}</b></div>
        <div><span>Long pages</span><b title="Pages that show in several parts (click to continue)">${longPages}</b></div>
        <div><span>Template</span><b>${escAttr(activeThemeObj().name)}</b></div>
      </div>
      ${multi ? `<fieldset class="dlg-fieldset">
        <legend>What to export</legend>
        <label class="dlg-check"><input type="radio" name="dlg-x-scope" value="all" checked> <span><b>All ${all.length} open tabs together</b> <em>— one zip, ONE Bedrock pack and one Java pack for every dialogue (recommended)</em></span></label>
        <label class="dlg-check"><input type="radio" name="dlg-x-scope" value="one"> <span><b>Only this tab (${escAttr(id)})</b> <em>— still works next to the other dialogues' packs</em></span></label>
        <p class="dlg-muted small" style="margin:4px 0 0">All dialogues in one export share the namespace <b>${escAttr(ns)}</b> (Java pictures + fonts).</p>
      </fieldset>` : ''}
      <p class="dlg-muted" id="dlg-x-geyser-hint">${escAttr(geyserHintOf(geyserPlatform))}</p>
      <ul class="dlg-export-list">
        <li><b id="dlg-x-yml">${ymlList()}</b> dialogue file(s)</li>
        <li><b id="dlg-x-bedrock">${escAttr(bedrockDestOf(geyserPlatform))}</b> Bedrock players</li>
        <li><b id="dlg-x-java"></b> Java players</li>
      </ul>
      ${own ? `<fieldset class="dlg-fieldset">
        <legend>Bedrock picture slot (this dialogue has its own PNGs)</legend>
        <div class="dlg-x-row">
          <label class="dlg-muted" for="dlg-x-slot">Slot</label>
          <select id="dlg-x-slot">${Array.from({ length: SKIN_SLOTS }, (_, s) => `<option value="${s}" ${s === mySlot ? 'selected' : ''}>Slot ${s}${slotOwner(s) ? ` — used by "${escAttr(slotOwner(s))}"` : ''}</option>`).join('')}</select>
        </div>
        <p class="dlg-muted small" style="margin:4px 0 0">Every dialogue with its own pictures needs its own slot (32 in all), so dialogue packs installed side by side never swap pictures.</p>
      </fieldset>` : ''}
      <fieldset class="dlg-fieldset">
        <legend>Geyser server (shared with HUD &amp; GUI Studio)</legend>
        <div class="dlg-x-row">
          <label class="dlg-muted" for="dlg-x-platform">Geyser on</label>
          <select id="dlg-x-platform">${gp ? gp.optionsHtml(geyserPlatform) : '<option value="spigot">Spigot / Paper / Purpur / Folia — plugins/Geyser-Spigot/packs/</option>'}</select>
        </div>
      </fieldset>
      <fieldset class="dlg-fieldset">
        <legend>Java resource pack goes into</legend>
        ${Object.entries(PACK_HOSTS).map(([k, h]) => `<label class="dlg-check dlg-x-host"><input type="radio" name="dlg-x-host" value="${k}" ${k === host ? 'checked' : ''}> <span><b>${escAttr(h.label)}</b> <em>— ${escAttr(h.apply)}</em></span></label>`).join('')}
      </fieldset>
      <div id="dlg-x-issues">${issuesHtml()}</div>
      <p class="dlg-muted small">The server also needs the <b>KaizerCore</b> plugin 1.0.9+ (and Geyser + Floodgate for Bedrock players). In game: <code>/kcore dlg start ${escAttr(id)}</code></p>`;

    const r = await dlgWindow('Export Dialogue', body, [['cancel', 'Cancel'], ['export', 'Export…', 'primary']], {
        onOpen: (root) => {
          const refresh = () => {
            root.querySelector('#dlg-x-java').textContent = javaDestOf(host);
            root.querySelector('#dlg-x-bedrock').textContent = bedrockDestOf(geyserPlatform);
            root.querySelector('#dlg-x-yml').innerHTML = ymlList();
            root.querySelector('#dlg-x-issues').innerHTML = issuesHtml();
            const btn = root.querySelector('[data-btn="export"]');
            if (btn) btn.disabled = issues().errors.length > 0;
          };
          refresh();
          root.querySelectorAll('[name="dlg-x-host"]').forEach(x => x.addEventListener('change', () => { host = x.value; refresh(); }));
          root.querySelectorAll('[name="dlg-x-scope"]').forEach(x => x.addEventListener('change', () => { scope = x.value; refresh(); }));
          const slotSel = root.querySelector('#dlg-x-slot');
          if (slotSel) slotSel.addEventListener('change', () => { proj.bedrockSkinSlot = parseInt(slotSel.value, 10) || 0; saveLocal(); refresh(); });
          const sel = root.querySelector('#dlg-x-platform');
          sel.addEventListener('change', () => {
            geyserPlatform = sel.value;
            root.querySelector('#dlg-x-geyser-hint').textContent = geyserHintOf(geyserPlatform);
            refresh();
          });
        },
      });
    if (!r || r.button !== 'export') return;
    if (issues().errors.length) return;
    if (gp) geyserPlatform = gp.write(geyserPlatform);
    proj.geyserPlatform = geyserPlatform;
    proj.packHost = host;
    // keep the picture slot with the dialogue, so the next export of it uses the same one
    if (own && !Number.isInteger(proj.bedrockSkinSlot)) proj.bedrockSkinSlot = skinSlotOf(proj);
    saveLocal();
    exportBundle(scope === 'all' ? openDialogues() : null);
  }

  /** Exports the active dialogue, or several (the open tabs) together when `list` is given */
  async function exportBundle(list) {
    if (!invoke) { setStatus('Export requires the KaizerHUD Studio desktop app.'); return; }
    const host = PACK_HOSTS[proj.packHost] ? proj.packHost : 'craftengine';
    const ns = proj.namespace || 'kzdlg';
    try {
      setStatus(`Building KaizerCore YAML + Bedrock .mcpack + Java pack (${PACK_HOSTS[host].label})…`);
      const several = Array.isArray(list) && list.length > 1;
      const saved = await invoke('dialogue_export_bundle', {
        payload: {
          namespace: ns,
          geyserPlatform: proj.geyserPlatform || 'spigot',
          fileName: several ? `KaizerDialogue_${ns}_${list.length}_dialogues.zip` : `KaizerDialogue_${proj.id || 'dialogue'}.zip`,
          packHost: host,
          project: proj,
          projects: several ? list : [],
        },
      });
      if (!saved) { setStatus('Export cancelled.'); return; }
      setStatus(`Exported bundle → ${saved}`);
    } catch (e) { setStatus(`Export error: ${e}`); }
  }

  function replay() {
    overrideReply = null;
    previewPart = 0;
    renderPreview(true);
  }

  /** Close the app window (asks about unsaved dialogues first); if a stale close handler swallows the
      request, force it shut. */
  let closing = false;
  async function closeWindow() {
    if (!appWindow || closing) return;
    if (!(await confirmUnsaved(DTabs.list.slice(), 'close Dialogue Studio'))) return;
    closing = true;
    appWindow.close().catch(() => {});
    setTimeout(() => { appWindow.destroy?.().catch(() => {}); }, 600);
  }

  /** Leave for another workspace page (asks about unsaved dialogues first) */
  async function toWorkspace(href, label) {
    if (!(await confirmUnsaved(DTabs.list.slice(), `switch to ${label}`))) return;
    DTabs.list.forEach(t => { t.dirty = false; });
    Doc.dirty = false;
    window.location.href = href;
  }

  function runCommand(cmd) {
    switch (cmd) {
      case 'new': newDlgTab(); break;
      case 'open-project': openProjectDialog(); break;
      case 'save': saveProject(); break;
      case 'save-as': saveProjectAs(); break;
      case 'toggle-autosave': setAutoSave(!autoSave); break;
      case 'templates': openTemplateModal(); break;
      case 'tab-style': setInspTab('style'); break;
      case 'import-lux': importLux(); break;
      case 'export': openExportDialog(); break;
      case 'replay': replay(); break;
      case 'play-toggle': setPlayMode(previewInteract !== 'test'); break;
      case 'add-page': addPage(); break;
      case 'dup-page': duplicatePage(); break;
      case 'del-page': deletePage(); break;
      case 'add-answer': addAnswer(); break;
      case 'reset-tex': resetTextures(); break;
      case 'draw-tex': drawTextures(); break;
      case 'make-start': makeStartPage(); break;
      case 'split-overflow': splitOverflow(); break;
      case 'view-preview': setCenterView('preview'); break;
      case 'view-flow': setCenterView('flow'); break;
      case 'mode-java': setPreviewMode('java'); break;
      case 'mode-bedrock-hud': setPreviewMode('bedrock-hud'); break;
      case 'mode-bedrock-form': setPreviewMode('bedrock-form'); break;
      case 'to-hud': toWorkspace('index.html', 'the HUD editor'); break;
      case 'to-gui': toWorkspace('gui.html', 'GUI Studio'); break;
      case 'to-j2b': toWorkspace('j2b.html', 'J2B Pack Converter'); break;
      case 'exit': closeWindow(); break;
    }
  }

  /* ───────────── Resizable Panels ───────────── */
  function setupWidthResizer(opts) {
    const resizer = $(opts.resizer);
    const panel = $(opts.panel);
    if (!resizer || !panel) return;
    try {
      const saved = parseInt(localStorage.getItem(opts.storageKey), 10);
      if (saved >= opts.min && saved <= opts.max) panel.style.width = `${saved}px`;
    } catch {}

    let startX = 0, startW = 0;
    const clamp = (raw) => {
      const container = resizer.parentElement ? resizer.parentElement.getBoundingClientRect().width : window.innerWidth;
      const maxAllowed = Math.max(opts.min, Math.min(opts.max, container - 420));
      return Math.max(opts.min, Math.min(maxAllowed, Math.round(raw)));
    };
    const onMove = (e) => {
      const dx = e.clientX - startX;
      panel.style.width = `${clamp(opts.side === 'right' ? startW - dx : startW + dx)}px`;
    };
    const onUp = () => {
      resizer.classList.remove('dragging');
      document.body.classList.remove('kz-resizing-col');
      document.removeEventListener('mousemove', onMove);
      document.removeEventListener('mouseup', onUp);
      const cur = parseInt(panel.style.width, 10);
      if (cur) { try { localStorage.setItem(opts.storageKey, String(cur)); } catch {} }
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
      try { localStorage.removeItem(opts.storageKey); } catch {}
    });
  }

  function renderAll() {
    renderPageList();
    syncStyleInputs();
    syncPageInputs();
    renderPreview(true);
  }

  function bindEvents() {
    if (!appWindow) document.body.classList.add('no-native');
    $$('[data-wc]').forEach(b => b.addEventListener('click', () => {
      if (!appWindow) return;
      if (b.dataset.wc === 'min') appWindow.minimize();
      else if (b.dataset.wc === 'max') appWindow.toggleMaximize();
      else if (b.dataset.wc === 'close') closeWindow();
    }));
    // HUD / GUI Studio register onCloseRequested. After switching to this page their handler is gone,
    // but Tauri still waits for JS to finish the close, so X / Alt+F4 did nothing. Our own handler lets
    // the close go through, and with unsaved dialogues stops it and asks Save / Don't Save / Cancel first.
    if (appWindow?.onCloseRequested) appWindow.onCloseRequested((event) => {
      if (closing) return;
      stashDlgTab();
      if (!DTabs.list.some(t => t.dirty)) return;
      event.preventDefault();
      closeWindow();
    }).catch(() => {});
    $('#titlebar').addEventListener('mousedown', (e) => {
      if (!appWindow || e.button !== 0 || e.target.closest('.menubar, .tb-controls, .ws-switch, button, input')) return;
      if (e.detail === 2) { appWindow.toggleMaximize(); return; }
      appWindow.startDragging().catch(() => {});
    });

    $$('.menu-trigger').forEach(tr => tr.addEventListener('click', (e) => {
      e.stopPropagation();
      const m = tr.closest('.menu');
      const was = m.classList.contains('open');
      $$('.menu.open').forEach(x => x.classList.remove('open'));
      if (!was) m.classList.add('open');
    }));
    $$('.menu-trigger').forEach(tr => tr.addEventListener('mouseenter', () => {
      const open = $('.menu.open');
      const m = tr.closest('.menu');
      if (open && open !== m) { open.classList.remove('open'); m.classList.add('open'); }
    }));
    document.addEventListener('click', () => $$('.menu.open').forEach(x => x.classList.remove('open')));

    $('#ws-switch').addEventListener('click', (e) => {
      const b = e.target.closest('[data-ws]');
      if (!b) return;
      if (b.dataset.ws === 'hud') toWorkspace('index.html', 'the HUD editor');
      else if (b.dataset.ws === 'gui') toWorkspace('gui.html', 'GUI Studio');
      else if (b.dataset.ws === 'j2b') toWorkspace('j2b.html', 'J2B Pack Converter');
    });

    document.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-cmd]');
      if (!btn || btn.disabled) return;
      runCommand(btn.dataset.cmd);
    });

    // dialogue tabs: click switches, × / middle click closes, + opens a new dialogue
    const dtabs = $('#dlg-tabs');
    if (dtabs) {
      dtabs.addEventListener('click', (e) => {
        const c = e.target.closest('[data-dtab-close]');
        if (c) { e.stopPropagation(); closeDlgTab(parseInt(c.dataset.dtabClose, 10)); return; }
        const t = e.target.closest('[data-dtab]');
        if (t) switchDlgTab(parseInt(t.dataset.dtab, 10));
      });
      dtabs.addEventListener('wheel', (e) => {
        if (dtabs.scrollWidth <= dtabs.clientWidth || Math.abs(e.deltaY) < Math.abs(e.deltaX)) return;
        e.preventDefault();
        dtabs.scrollLeft += e.deltaY;
      }, { passive: false });
      dtabs.addEventListener('auxclick', (e) => {
        const t = e.target.closest('[data-dtab]');
        if (t && e.button === 1) { e.preventDefault(); closeDlgTab(parseInt(t.dataset.dtab, 10)); }
      });
    }
    $('#dlg-tab-add')?.addEventListener('click', () => newDlgTab());

    $('#dlg-preview-modes').addEventListener('click', (e) => {
      const b = e.target.closest('[data-pmode]');
      if (b) setPreviewMode(b.dataset.pmode);
    });

    $('#dlg-insp-tabs').addEventListener('click', (e) => {
      const b = e.target.closest('[data-itab]');
      if (b) setInspTab(b.dataset.itab);
    });

    // Easy-Use Flow Switch (Choices | Next Page | End)
    $('#dlg-flow-switch').addEventListener('click', (e) => {
      const b = e.target.closest('[data-flow]');
      if (!b) return;
      const mode = b.dataset.flow;
      const p = currentPage();
      if (mode === 'choices') {
        p.goto = '';
        if (!p.answers || !p.answers.length) {
          p.answers = [{ id: '1', text: 'Continue', goto: '', condition: '', reply: [], sound: 'ui.button.click;0.6;1.2', actions: [] }];
        }
      } else if (mode === 'goto') {
        p.answers = [];
        if (!p.goto && proj.pages.length > 1) {
          const other = proj.pages.find((_, i) => i !== activePageIdx);
          if (other) p.goto = other.id;
        }
      } else {
        p.answers = [];
        p.goto = '';
      }
      renderPageList();
      syncPageInputs();
      renderPreview(false);
      saveLocal();
    });

    $('#sel-page-goto').addEventListener('change', (e) => {
      const p = currentPage();
      if (e.target.value === '__create_new__') {
        const newId = createQuickPage();
        p.goto = newId;
        renderPageList();
        populatePageSelect($('#sel-page-goto'), newId, true);
        setStatus(`Created & linked next page "${newId}"`);
      } else {
        p.goto = e.target.value;
        renderPageList();
      }
      saveLocal();
    });

    // Template Modal controls
    $('#btn-close-tpl').addEventListener('click', closeTemplateModal);
    $('#btn-cancel-tpl').addEventListener('click', closeTemplateModal);
    $('#btn-apply-tpl').addEventListener('click', applySelectedTemplate);
    $$('.dlg-tpl-tab').forEach(b => b.addEventListener('click', () => {
      modalTab = b.dataset.tplTab === 'examples' ? 'examples' : 'styles';
      renderTemplateModalGrid();
    }));
    $('#dlg-tpl-modal').addEventListener('click', (e) => {
      if (e.target === $('#dlg-tpl-modal')) closeTemplateModal();
    });

    // Page inputs
    $('#inp-page-id').addEventListener('input', (e) => {
      const p = currentPage();
      const next = e.target.value.trim().replace(/\s+/g, '_');
      // While the field is briefly empty, keep links waiting on the last real ID
      if (!next) { if (p.id) idRenameFrom = p.id; }
      else { renamePageRefs(idRenameFrom || p.id, next); idRenameFrom = null; }
      p.id = next;
      $('#dlg-prop-page-title').textContent = p.id || '(no id)';
      renderPageList();
      renderAnswersEditor();
      saveLocal();
    });
    $('#inp-page-speaker').addEventListener('input', (e) => { currentPage().speaker = e.target.value; renderPreview(false); saveLocal(); });
    $('#inp-page-lines').addEventListener('input', (e) => { currentPage().lines = e.target.value.split(/\r?\n/); overrideReply = null; renderPreview(false); renderFlowIfOpen(); saveLocal(); });
    $('#btn-goto-open').addEventListener('click', () => openPageById(currentPage().goto));
    $('#inp-page-pre').addEventListener('input', (e) => { currentPage().preActions = splitLines(e.target.value); saveLocal(); });
    $('#inp-page-post').addEventListener('input', (e) => { currentPage().postActions = splitLines(e.target.value); saveLocal(); });

    // Style & Settings inputs
    $('#dlg-id').addEventListener('input', (e) => { proj.id = e.target.value.trim(); saveLocal(); });
    $('#dlg-ns').addEventListener('input', (e) => { proj.namespace = e.target.value.trim(); saveLocal(); });
    $('#inp-speaker').addEventListener('input', (e) => { proj.speaker = e.target.value; syncPageInputs(); renderPreview(false); saveLocal(); });
    $('#inp-typing-speed').addEventListener('input', (e) => { proj.settings.typingSpeed = Math.max(1, parseInt(e.target.value, 10) || 1); saveLocal(); });
    $('#inp-range').addEventListener('input', (e) => { proj.settings.range = parseFloat(e.target.value) || 0; saveLocal(); });
    $('#inp-effect').addEventListener('change', (e) => {
      proj.settings.effect = e.target.value;
      $('#chk-freeze-player').checked = proj.settings.effect !== 'none';
      saveLocal();
    });
    $('#chk-freeze-player').addEventListener('change', (e) => {
      proj.settings.effect = e.target.checked ? 'freeze' : 'none';
      $('#inp-effect').value = proj.settings.effect;
      saveLocal();
    });
    $('#inp-bedrock-mode').addEventListener('change', (e) => { proj.settings.bedrockMode = e.target.value; saveLocal(); });

    const bindChk = (sel, key) => $(sel).addEventListener('change', (e) => { proj.settings[key] = e.target.checked; renderPreview(false); saveLocal(); });
    bindChk('#chk-show-name', 'showName');
    bindChk('#chk-show-portrait', 'showPortrait');
    bindChk('#chk-bg-fog', 'backgroundFog');
    bindChk('#chk-ans-num', 'answerNumbers');
    bindChk('#chk-prevent-exit', 'preventExit');
    bindChk('#chk-prevent-skip', 'preventSkip');

    const bindCol = (sel, key) => $(sel).addEventListener('input', (e) => { proj.colors[key] = e.target.value; renderPreview(false); saveLocal(); });
    bindCol('#col-name', 'name');
    bindCol('#col-dialogue', 'dialogue');
    bindCol('#col-answer', 'answer');
    bindCol('#col-selected', 'selected');

    $('#snd-typing').addEventListener('input', (e) => { proj.sounds.typing = e.target.value; saveLocal(); });
    $('#snd-selection').addEventListener('input', (e) => { proj.sounds.selection = e.target.value; saveLocal(); });
    $('#snd-confirm').addEventListener('input', (e) => { proj.sounds.confirm = e.target.value; saveLocal(); });

    // Custom PNG upload
    $$('input[type="file"][data-tex]').forEach(inp => inp.addEventListener('change', () => {
      const f = inp.files?.[0];
      if (!f) return;
      const key = inp.dataset.tex;
      const reader = new FileReader();
      reader.onload = () => {
        applyCustomTextures({ [key]: String(reader.result || '') });
        setStatus(`Loaded custom PNG for ${key}`);
      };
      reader.readAsDataURL(f);
      inp.value = '';
    }));

    // Shortcuts
    window.addEventListener('keydown', (e) => {
      const typing = ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName) || !!document.activeElement?.isContentEditable;
      const k = e.key.toLowerCase();
      if (e.key === 'Escape') {
        closeTemplateModal();
        $$('.menu.open').forEach(x => x.classList.remove('open'));
        return;
      }
      if (e.ctrlKey && k === 'e') { e.preventDefault(); if (!$('.dlg-wmodal')) openExportDialog(); }
      else if (e.ctrlKey && k === 's') { e.preventDefault(); if (!$('.dlg-wmodal')) runCommand(e.shiftKey ? 'save-as' : 'save'); }
      else if (e.ctrlKey && k === 'o') { e.preventDefault(); if (!$('.dlg-wmodal')) openProjectDialog(); }
      else if (e.ctrlKey && k === 'i') { e.preventDefault(); importLux(); }
      else if (e.ctrlKey && k === 'n') { e.preventDefault(); runCommand('new'); }
      else if (e.ctrlKey && k === 'm') { e.preventDefault(); addPage(); }
      else if (!e.ctrlKey && !e.altKey && k === 'm' && !typing) { e.preventDefault(); openTemplateModal(); }
      else if (!e.ctrlKey && !e.altKey && e.shiftKey && k === 'p' && !typing && !$('.dlg-wmodal')) { e.preventDefault(); drawTextures(); }
      else if (e.key === ' ' && !typing && $('#dlg-tpl-modal').hidden && !$('.dlg-wmodal')) {
        e.preventDefault();
        if (previewInteract === 'test') replay(); else setPlayMode(true);
      }
    });

    bindFlow();
    initRichBar();
    bindInPlaceEditing();

    setupWidthResizer({ resizer: '#dlg-left-resizer', panel: '#dlg-left-dock', side: 'left', min: 170, max: 380, storageKey: 'kz_dlg_left_width' });
    setupWidthResizer({ resizer: '#dlg-dock-resizer', panel: '#dock', side: 'right', min: 270, max: 520, storageKey: 'kz_dlg_dock_width' });

    const stage = $('#dlg-stage');
    const fitStage = () => stage.style.setProperty('--dlg-scale', String(stage.clientWidth / 880 || 1));
    if (window.ResizeObserver) new ResizeObserver(fitStage).observe(stage);
    else window.addEventListener('resize', fitStage);
    fitStage();
  }

  async function init() {
    bindEvents();
    $('#dlg-doc-meta').textContent = MODE_META[previewMode];
    if (invoke) {
      try {
        const list = await invoke('dialogue_list_themes');
        if (Array.isArray(list) && list.length) themes = list;
      } catch (e) { setStatus(`Template load failed: ${e}`); }
    }
    await bootProject();
    if (!themes.some(t => t.id === proj.theme)) proj.theme = themes[0].id;
    renderAll();
    refreshDocUi();   // not an edit: the saved state stays
    let view = 'preview';
    try { view = localStorage.getItem('kz_dlg_center_view') === 'flow' ? 'flow' : 'preview'; } catch {}
    setCenterView(view);
  }

  /* Controlled surface for the MCP live agent (ui/js/dlg_mcp_live.js). Everything
     routes through renderAll + saveLocal so edits look and persist exactly like
     manual editing. */
  window.DLGStudio = {
    getProject: () => JSON.parse(JSON.stringify(proj)),
    /** Replace the project data in place (same storage entry). */
    replaceData(p) {
      proj = p;
      activePageIdx = 0;
      selectedAnsIdx = 0;
      overrideReply = null;
      renderAll();
      saveLocal();
    },
    /** Mutate proj through fn(proj), then re-render and persist. Returns fn's result. */
    mutate(fn) {
      const r = fn(proj);
      renderAll();
      saveLocal();
      return r;
    },
    render: () => { renderAll(); saveLocal(); },
    /** own pictures for dialogue slots (+ their Pixel Studio layers): MCP pixel_place / pixel_studio */
    setTextures(map, docs) {
      const clean = {};
      for (const [k, v] of Object.entries(map || {})) if (TEX_SLOTS.some(s => s[0] === k) && typeof v === 'string' && /^data:image\/png;/.test(v)) clean[k] = v;
      proj.pixelDocs = proj.pixelDocs || {};
      for (const k of Object.keys(clean)) { if (docs && docs[k]) proj.pixelDocs[k] = docs[k]; else delete proj.pixelDocs[k]; }
      if (Object.keys(clean).length) applyCustomTextures(clean);
      return { updated: Object.keys(clean) };
    },
    drawTextures: () => drawTextures(),
    /** Replace the project and park it in a NEW storage entry (old one is preserved). */
    adoptNew(p) {
      splitLiteralNewlines(p);
      adoptProject(p);
      return flushBackendSave();
    },
    selectPage: (i) => selectPage(i),
    pageIndex: () => activePageIdx,
    openProjectById,
    listProjects: () => Backend.list(),
    deleteProject: (id) => Backend.remove(id),
    createProject: (name, data) => Backend.create(name, data),
    flushSave: flushBackendSave,
    docPid: () => Doc.pid,
    projectName,
    validate: exportProblems,
    linkInfo,
    examples: () => (Array.isArray(window.DLG_EXAMPLES) ? window.DLG_EXAMPLES.map(e => ({ name: e.name, desc: e.desc, features: e.features, pages: e.project.pages.length })) : []),
    loadExample: (i) => {
      const ex = (window.DLG_EXAMPLES || [])[i];
      if (!ex) throw new Error(`No example at index ${i}`);
      const next = JSON.parse(JSON.stringify(ex.project));
      splitLiteralNewlines(next);
      adoptProject(next);
      return { name: ex.name, pages: next.pages.length };
    },
    defaultProject,
    blankProject,
  };

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
