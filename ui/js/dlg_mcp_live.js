/* ==========================================================
   KaizerHUD Studio — Live MCP Bridge Agent (Dialogue Studio)
   Receives real-time commands from the Rust mcp_bridge over
   Tauri events, applies them to the dialogue project through
   window.DLGStudio (same render + autosave path as manual
   editing), captures the preview DOM via SVG foreignObject,
   and exposes the Help -> Connect AI (MCP) dialog.
   ========================================================== */
(function () {
  'use strict';

  const TAURI = window.__TAURI__;
  const WORKSPACE = 'dlg';

  let bridgeInfo = null;
  let pillLabelTimer = null;
  const sessionActions = [];

  function recordSessionAction(method, ok, summary) {
    const ts = new Date().toTimeString().slice(0, 8);
    sessionActions.unshift({ time: ts, method, ok: !!ok, summary: summary || '' });
    if (sessionActions.length > 40) sessionActions.length = 40;
  }

  function shortMethodLabel(method, params) {
    const clean = String(method || '').replace(/^(studio|dlg|rust)\./, '');
    if (method === 'dlg.manage_page' || method === 'dlg.manage_answer') {
      return `${clean}:${(params && params.action) || '?'}`;
    }
    return clean;
  }

  function tauriInvoke(cmd, args) {
    if (!TAURI || !TAURI.core || typeof TAURI.core.invoke !== 'function') {
      return Promise.reject(new Error('Tauri invoke unavailable'));
    }
    return TAURI.core.invoke(cmd, args || {});
  }

  function escHtml(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    }[c]));
  }

  function notify(msg, kind) {
    const bar = document.getElementById('dlg-status-msg');
    if (bar) bar.textContent = 'MCP: ' + msg;
  }

  function studio() {
    if (!window.DLGStudio) throw new Error('Dialogue Studio is not ready yet');
    return window.DLGStudio;
  }

  /* ───────────── Titlebar MCP Pill & Connect Modal ───────────── */

  function ensurePill() {
    const controls = document.getElementById('window-controls');
    if (!controls || document.getElementById('kz-mcp-pill')) return;
    const pill = document.createElement('button');
    pill.id = 'kz-mcp-pill';
    pill.className = 'tb-mcp-pill';
    pill.type = 'button';
    pill.title = 'AI MCP Live Bridge — click to view config or recent AI actions';
    pill.innerHTML = '<span class="kz-mcp-dot"></span><span id="kz-mcp-pill-label">MCP</span>';
    pill.addEventListener('mousedown', (e) => e.stopPropagation());
    pill.addEventListener('click', () => openConnectDialog());
    controls.parentNode.insertBefore(pill, controls);
  }

  function pulsePill(label) {
    const pill = document.getElementById('kz-mcp-pill');
    if (!pill) return;
    pill.classList.add('busy');
    const lbl = document.getElementById('kz-mcp-pill-label');
    if (lbl && label) {
      lbl.textContent = `MCP · ${label}`;
      clearTimeout(pillLabelTimer);
      pillLabelTimer = setTimeout(() => {
        const cur = document.getElementById('kz-mcp-pill-label');
        if (cur) cur.textContent = 'MCP';
      }, 2600);
    }
    setTimeout(() => pill.classList.remove('busy'), 700);
  }

  async function openConnectDialog() {
    let info = bridgeInfo || {};
    try {
      info = await tauriInvoke('mcp_bridge_info');
      bridgeInfo = info;
    } catch (e) { /* offline browser preview */ }

    const serverPath = info.mcpServerPath || '<path-to-kaizer-studio-mcp>/index.mjs';
    const serverDir = info.mcpServerDir || '';
    const snippet = JSON.stringify({
      mcpServers: { 'kaizer-studio': { command: 'node', args: [serverPath] } },
    }, null, 2);

    const recent = sessionActions.length
      ? sessionActions.slice(0, 20)
      : (Array.isArray(info.recentActions) ? info.recentActions.slice(0, 15) : []);
    const recentHtml = recent.length
      ? recent.map((a) => `<div class="kz-mcp-log-row ${a.ok ? 'ok' : 'err'}"><code>${escHtml(a.time ? `[${a.time}] ${a.method}` : a.method)}</code><span>${escHtml(a.summary || '')}</span></div>`).join('')
      : '<p class="kz-upd-msg muted">No MCP calls in this session yet.</p>';

    document.querySelectorAll('.kz-mcp-back').forEach((n) => n.remove());
    const back = document.createElement('div');
    back.className = 'kz-upd-back kz-mcp-back';
    back.innerHTML = `
      <div class="kz-upd-dialog kz-mcp-dialog" role="dialog" aria-modal="true" aria-label="Connect AI (MCP)">
        <div class="kz-upd-head">
          <div class="kz-upd-head-title">
            <span class="kz-mcp-dot"></span>
            <span>Connect AI (MCP Live Bridge)</span>
          </div>
          <button class="icon-btn small" data-mcp-close title="Close"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg></button>
        </div>
        <div class="kz-upd-body">
          <div class="kz-upd-card ok">
            <div>
              <b>Live Bridge Active (DLG Workspace)</b>
              <p class="kz-upd-msg">Listening on <code>127.0.0.1:${escHtml(info.port || '...')}</code>. AI edits appear live in the editor and autosave like manual editing.</p>
            </div>
          </div>
          <div>
            <div class="kz-upd-label" style="margin-bottom:6px">Client Configuration (Claude Desktop / Claude Code / Antigravity <code>mcp_config.json</code> / Gemini CLI <code>settings.json</code>):</div>
            <pre class="kz-mcp-pre" id="kz-mcp-snippet">${escHtml(snippet)}</pre>
            <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;margin-top:6px;flex-wrap:wrap">
              <span class="kz-upd-msg muted" style="margin:0">Bundled automatically on this PC. Requires Node.js 18+ in PATH.</span>
              <div style="display:flex;gap:6px">
                ${serverDir ? '<button class="ghost-btn" id="kz-mcp-folder-btn">Open MCP Folder</button>' : ''}
                <button class="ghost-btn" id="kz-mcp-copy-btn">Copy Config JSON</button>
              </div>
            </div>
          </div>
          <div>
            <div class="kz-upd-label" style="margin-bottom:6px">Recent AI Activity:</div>
            <div class="kz-mcp-logs">${recentHtml}</div>
          </div>
        </div>
        <div class="kz-upd-foot">
          <button class="primary-btn" data-mcp-close>Close</button>
        </div>
      </div>`;

    const close = () => {
      back.remove();
      document.removeEventListener('keydown', onKey, true);
    };
    const onKey = (e) => { if (e.key === 'Escape') { e.stopPropagation(); close(); } };
    back.addEventListener('click', (e) => {
      if (e.target === back || e.target.closest('[data-mcp-close]')) close();
    });
    const folderBtn = back.querySelector('#kz-mcp-folder-btn');
    if (folderBtn && serverDir) {
      folderBtn.addEventListener('click', () => {
        tauriInvoke('open_folder', { path: serverDir }).catch((err) => notify(String(err), 'error'));
      });
    }
    back.querySelector('#kz-mcp-copy-btn').addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(snippet);
        notify('Copied MCP config JSON');
      } catch {
        notify('Copy failed — select from box manually', 'error');
      }
    });
    document.addEventListener('keydown', onKey, true);
    document.body.appendChild(back);
  }

  /* ───────────── Preview capture (SVG foreignObject rasterizer) ───────────── */

  function collectCssText() {
    let out = '';
    for (const sheet of document.styleSheets) {
      try {
        for (const rule of sheet.cssRules) out += rule.cssText + '\n';
      } catch { /* cross-origin sheets are skipped */ }
    }
    return out;
  }

  function rootVarStyle() {
    // foreignObject content cannot see :root custom properties, so copy them inline.
    const cs = getComputedStyle(document.documentElement);
    let out = '';
    for (const name of cs) {
      if (name.startsWith('--')) out += `${name}:${cs.getPropertyValue(name)};`;
    }
    return out;
  }

  function loadImg(src) {
    return new Promise((resolve, reject) => {
      const img = new Image();
      img.onload = () => resolve(img);
      img.onerror = () => reject(new Error('Failed to decode raster'));
      img.src = src;
    });
  }

  async function captureDlgPreview(scale = 2) {
    const sc = Math.max(1, Math.min(3, Math.round(Number(scale) || 2)));
    const stage = document.getElementById('dlg-stage');
    if (!stage) throw new Error('Preview stage not found (switch the center view to Canvas)');
    // The stage content (.dlg-world) is authored at a fixed 880x495 logical size
    // and scaled to fit with --dlg-scale; capture at the natural size instead.
    const w = 880;
    const h = 495;
    const clone = stage.cloneNode(true);
    clone.removeAttribute('id');
    clone.style.width = `${w}px`;
    clone.style.height = `${h}px`;
    clone.style.aspectRatio = 'auto';
    clone.style.setProperty('--dlg-scale', '1');
    const cssText = collectCssText();
    const varStyle = rootVarStyle();
    const serialized = new XMLSerializer().serializeToString(clone);
    const escAttr = (s) => s.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;');
    const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}">` +
      `<foreignObject width="100%" height="100%">` +
      `<div xmlns="http://www.w3.org/1999/xhtml" style="${escAttr(varStyle)}">` +
      `<style>${cssText.replace(/&/g, '&amp;').replace(/</g, '&lt;')}</style>${serialized}</div>` +
      `</foreignObject></svg>`;
    // A data: URL is required here: blob: URLs taint the canvas in Chromium once
    // the SVG contains a foreignObject, which would block pixel readback.
    const url = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg);
    const img = await loadImg(url);
    const canvas = document.createElement('canvas');
    canvas.width = w * sc;
    canvas.height = h * sc;
    const ctx = canvas.getContext('2d');
    ctx.imageSmoothingEnabled = false;
    ctx.fillStyle = '#171a21';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    return { width: w, height: h, texWidth: canvas.width, texHeight: canvas.height, scale: sc, dataUrl: canvas.toDataURL('image/png') };
  }

  /* ───────────── Dialogue edit helpers ───────────── */

  function findPage(proj, pageId) {
    const p = (proj.pages || []).find((x) => x.id === pageId);
    if (!p) throw new Error(`Page not found: ${pageId}`);
    return p;
  }

  function normText(v) {
    if (Array.isArray(v)) return v.map(String);
    if (typeof v === 'string') return v.split(/\r?\n/);
    return [];
  }

  function applyPageFields(page, fields) {
    if (fields.speaker !== undefined) page.speaker = String(fields.speaker);
    if (fields.lines !== undefined) page.lines = normText(fields.lines);
    if (fields.goto !== undefined) page.goto = String(fields.goto || '');
    if (fields.preActions !== undefined) page.preActions = normText(fields.preActions);
    if (fields.postActions !== undefined) page.postActions = normText(fields.postActions);
    if (fields.exitActions !== undefined) page.exitActions = normText(fields.exitActions);
    if (Array.isArray(fields.answers)) page.answers = fields.answers.map(normAnswer);
  }

  function normAnswer(a, i) {
    return {
      id: String(a.id != null ? a.id : i + 1),
      text: String(a.text != null ? a.text : `Choice ${i + 1}`),
      goto: String(a.goto || ''),
      condition: String(a.condition || ''),
      reply: normText(a.reply),
      sound: String(a.sound || 'ui.button.click;0.6;1.2'),
      actions: normText(a.actions),
    };
  }

  function fixRenamedRefs(proj, oldId, newId) {
    for (const pg of proj.pages || []) {
      if (pg.goto === oldId) pg.goto = newId;
      for (const a of pg.answers || []) {
        if (a.goto === oldId) a.goto = newId;
      }
    }
  }

  /* ───────────── RPC dispatch ───────────── */

  async function dispatchRpc(method, params) {
    const S = studio();

    if (method === 'studio.status') {
      const proj = S.getProject();
      return {
        workspace: 'dlg',
        projectId: S.docPid(),
        projectName: S.projectName(),
        dialogueId: proj.id || 'dialogue',
        namespace: proj.namespace || 'kzdlg',
        theme: proj.theme,
        activePage: (proj.pages[S.pageIndex()] || {}).id || null,
        pages: (proj.pages || []).map((p) => p.id),
      };
    }

    if (method === 'studio.switch_workspace') {
      const target = ['hud', 'gui', 'dlg'].includes(params.workspace) ? params.workspace : 'dlg';
      if (target === WORKSPACE) return { workspace: WORKSPACE, switched: false };
      window.location.href = target === 'gui' ? 'gui.html' : 'index.html';
      return { workspace: target, switched: true };
    }

    if (method === 'studio.capture_preview') {
      const shot = await captureDlgPreview(params.scale);
      notify('Captured preview');
      return shot;
    }

    if (method === 'studio.save') {
      await S.flushSave();
      return { projectId: S.docPid(), name: S.projectName() };
    }

    if (method === 'art.render_svg') {
      throw new Error('art.render_svg is only available in the hud/gui workspace');
    }

    // ── Pixel Studio window (pixelstudio.js): MCP pixel_studio ──
    if (method === 'pixel.read') {
      return { pages: window.KzPixelStudio && KzPixelStudio.isOpen() ? KzPixelStudio.snapshot() : [] };
    }
    if (method === 'pixel.open') {
      if (!window.KzPixelStudio) throw new Error('Pixel Studio is not loaded in this window');
      if (KzPixelStudio.isOpen()) throw new Error('Pixel Studio is already open in the app: ask the user to save or close it first');
      const pages = (params.pages || []).map((p) => ({ id: p.slot || undefined, name: p.name, image: p.data, doc: p.doc, target: !!p.slot }));
      if (!pages.length) throw new Error('No pictures to open');
      await KzPixelStudio.open({
        title: params.title || 'Pixel Studio · from AI',
        saveLabel: 'Use pictures',
        pages,
        onSave: (r) => {
          // pictures named after a dialogue slot go into that slot
          const textures = {}, docs = {};
          for (const x of [r].concat(r.extra || [])) if (x.id) { textures[x.id] = x.data; docs[x.id] = x.doc; }
          if (Object.keys(textures).length) S.setTextures(textures, docs);
        },
      });
      notify(`Opened ${pages.length} picture${pages.length > 1 ? 's' : ''} in Pixel Studio`);
      return { opened: pages.length, workspace: 'dlg', slots: pages.filter((p) => p.id).map((p) => p.id) };
    }

    if (method === 'dlg.set_textures') {
      const res = S.setTextures(params.textures || {}, params.docs || {});
      notify(`Updated ${res.updated.length} dialogue picture${res.updated.length === 1 ? '' : 's'}`);
      return res;
    }

    if (!method.startsWith('dlg.')) {
      throw new Error(`Method ${method} is not available in dlg workspace`);
    }

    if (method === 'dlg.get_project') {
      return { _id: S.docPid(), name: S.projectName(), data: S.getProject() };
    }

    if (method === 'dlg.list_projects') {
      return { projects: await S.listProjects() };
    }

    if (method === 'dlg.open_project') {
      if (!params.id) throw new Error('id is required');
      const ok = await S.openProjectById(String(params.id));
      if (!ok) throw new Error(`Could not open project ${params.id}`);
      notify(`Opened project ${params.id}`);
      return { opened: params.id };
    }

    if (method === 'dlg.create_project') {
      if (params.exampleIndex != null) {
        const r = S.loadExample(Number(params.exampleIndex));
        notify(`Loaded example ${r.name}`);
        return { created: true, from: 'example', name: r.name, pages: r.pages };
      }
      const base = (params.data && Array.isArray(params.data.pages) && params.data.pages.length)
        ? params.data
        : S.blankProject();
      const data = JSON.parse(JSON.stringify(base));
      if (params.dialogueId) data.id = String(params.dialogueId);
      else if (params.name) data.id = String(params.name).trim().replace(/\s+/g, '_').toLowerCase() || data.id;
      await S.adoptNew(data);
      notify(`Created project ${S.projectName()}`);
      return { created: true, projectId: S.docPid(), name: S.projectName() };
    }

    if (method === 'dlg.list_examples') {
      return { examples: S.examples() };
    }

    if (method === 'dlg.apply_example') {
      let idx = -1;
      if (params.index != null) idx = Number(params.index);
      else if (params.name) {
        idx = S.examples().findIndex((e) => e.name.toLowerCase() === String(params.name).toLowerCase());
      }
      if (idx < 0) throw new Error('Example not found (pass index or name)');
      const r = S.loadExample(idx);
      notify(`Loaded example ${r.name}`);
      return { applied: r.name, pages: r.pages };
    }

    if (method === 'dlg.set_style') {
      return S.mutate((proj) => {
        const changed = [];
        if (params.theme) {
          proj.theme = String(params.theme);
          if (!(proj.customTextures && proj.customTextures.avatar)) proj.avatarId = proj.theme;
          changed.push(`theme=${proj.theme}`);
        }
        if (params.colors && typeof params.colors === 'object') {
          for (const k of ['name', 'dialogue', 'answer', 'selected']) {
            if (params.colors[k]) { proj.colors[k] = String(params.colors[k]); changed.push(`color.${k}`); }
          }
        }
        if (params.settings && typeof params.settings === 'object') {
          for (const [k, v] of Object.entries(params.settings)) {
            if (k in proj.settings) { proj.settings[k] = v; changed.push(`setting.${k}`); }
          }
        }
        if (params.sounds && typeof params.sounds === 'object') {
          for (const k of ['typing', 'selection', 'confirm']) {
            if (params.sounds[k] !== undefined) { proj.sounds[k] = String(params.sounds[k]); changed.push(`sound.${k}`); }
          }
        }
        if (params.speaker !== undefined) { proj.speaker = String(params.speaker); changed.push('speaker'); }
        if (params.namespace !== undefined) { proj.namespace = String(params.namespace); changed.push('namespace'); }
        if (params.dialogueId !== undefined) { proj.id = String(params.dialogueId); changed.push('id'); }
        notify(`Style updated (${changed.length} fields)`);
        return { changed };
      });
    }

    if (method === 'dlg.manage_page') {
      return S.mutate((proj) => {
        const act = String(params.action || '');
        if (act === 'add') {
          const src = params.page || {};
          const id = String(src.id || params.pageId || `page_${proj.pages.length + 1}`).trim().replace(/\s+/g, '_');
          if (!id) throw new Error('page id is required');
          if (proj.pages.some((p) => p.id === id)) throw new Error(`Page id already exists: ${id}`);
          const page = { id, speaker: '', lines: ['...'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] };
          applyPageFields(page, src);
          const at = Number.isInteger(params.index) ? Math.max(0, Math.min(proj.pages.length, params.index)) : proj.pages.length;
          proj.pages.splice(at, 0, page);
          notify(`Added page ${id}`);
          return { added: id, index: at };
        }
        if (act === 'update') {
          const page = findPage(proj, String(params.pageId || ''));
          applyPageFields(page, params.page || params.fields || {});
          notify(`Updated page ${page.id}`);
          return { updated: page.id };
        }
        if (act === 'delete') {
          const id = String(params.pageId || '');
          if (proj.pages.length <= 1) throw new Error('A dialogue needs at least 1 page');
          const idx = proj.pages.findIndex((p) => p.id === id);
          if (idx < 0) throw new Error(`Page not found: ${id}`);
          proj.pages.splice(idx, 1);
          fixRenamedRefs(proj, id, '');
          notify(`Deleted page ${id}`);
          return { deleted: id };
        }
        if (act === 'rename') {
          const page = findPage(proj, String(params.pageId || ''));
          const newId = String(params.newId || '').trim().replace(/\s+/g, '_');
          if (!newId) throw new Error('newId is required');
          if (proj.pages.some((p) => p !== page && p.id === newId)) throw new Error(`Page id already exists: ${newId}`);
          const oldId = page.id;
          page.id = newId;
          fixRenamedRefs(proj, oldId, newId);
          notify(`Renamed page ${oldId} -> ${newId}`);
          return { renamed: oldId, to: newId };
        }
        if (act === 'reorder') {
          const id = String(params.pageId || '');
          const from = proj.pages.findIndex((p) => p.id === id);
          if (from < 0) throw new Error(`Page not found: ${id}`);
          const to = Math.max(0, Math.min(proj.pages.length - 1, Number(params.index)));
          const [pg] = proj.pages.splice(from, 1);
          proj.pages.splice(to, 0, pg);
          notify(`Moved page ${id} to position ${to + 1}`);
          return { moved: id, index: to };
        }
        throw new Error(`Unknown page action: ${act} (add/update/delete/rename/reorder)`);
      });
    }

    if (method === 'dlg.manage_answer') {
      return S.mutate((proj) => {
        const page = findPage(proj, String(params.pageId || ''));
        page.answers = Array.isArray(page.answers) ? page.answers : [];
        page.goto = '';
        const act = String(params.action || '');
        const locate = () => {
          if (params.answerId != null) {
            const i = page.answers.findIndex((a) => String(a.id) === String(params.answerId));
            if (i >= 0) return i;
          }
          if (Number.isInteger(params.answerIndex)) {
            if (params.answerIndex >= 0 && params.answerIndex < page.answers.length) return params.answerIndex;
          }
          throw new Error('Answer not found (pass answerId or answerIndex)');
        };
        if (act === 'add') {
          const a = normAnswer(params.answer || {}, page.answers.length);
          page.answers.push(a);
          notify(`Added choice to ${page.id}`);
          return { added: a.id, page: page.id, count: page.answers.length };
        }
        if (act === 'update') {
          const i = locate();
          const cur = page.answers[i];
          const src = params.answer || {};
          const merged = normAnswer({ ...cur, ...src, reply: src.reply !== undefined ? src.reply : cur.reply, actions: src.actions !== undefined ? src.actions : cur.actions }, i);
          page.answers[i] = merged;
          notify(`Updated choice ${merged.id} on ${page.id}`);
          return { updated: merged.id, page: page.id };
        }
        if (act === 'delete') {
          const i = locate();
          const [gone] = page.answers.splice(i, 1);
          notify(`Deleted choice ${gone.id} from ${page.id}`);
          return { deleted: gone.id, page: page.id, count: page.answers.length };
        }
        throw new Error(`Unknown answer action: ${act} (add/update/delete)`);
      });
    }

    if (method === 'dlg.link_pages') {
      return S.mutate((proj) => {
        const from = findPage(proj, String(params.from || ''));
        findPage(proj, String(params.to || ''));
        const to = String(params.to);
        const mode = String(params.mode || 'goto');
        if (mode === 'goto') {
          from.answers = [];
          from.goto = to;
        } else if (mode === 'choice') {
          from.goto = '';
          let idx = Number.isInteger(params.choiceIndex) ? params.choiceIndex : -1;
          if (idx < 0 || idx >= from.answers.length) {
            if (params.createChoice === false) throw new Error('Choice not found (pass choiceIndex or createChoice)');
            from.answers.push(normAnswer({ text: params.choiceLabel || to }, from.answers.length));
            idx = from.answers.length - 1;
          }
          from.answers[idx].goto = to;
          notify(`Linked ${from.id} choice ${idx + 1} -> ${to}`);
          return { from: from.id, to, mode, choiceIndex: idx };
        } else {
          throw new Error('mode must be goto or choice');
        }
        notify(`Linked ${from.id} -> ${to}`);
        return { from: from.id, to, mode };
      });
    }

    if (method === 'dlg.validate') {
      const report = S.validate();
      const proj = S.getProject();
      return {
        errors: report.errors,
        warnings: report.warns,
        pages: proj.pages.length,
        choices: proj.pages.reduce((n, p) => n + (p.answers || []).length, 0),
        ok: report.errors.length === 0,
      };
    }

    throw new Error(`Unknown dlg method: ${method}`);
  }

  /* ───────────── init ───────────── */

  async function init() {
    ensurePill();
    if (!TAURI || !TAURI.event || typeof TAURI.event.listen !== 'function') return;

    try {
      bridgeInfo = await tauriInvoke('mcp_bridge_hello', { workspace: WORKSPACE });
    } catch (e) { /* non-Tauri preview */ }

    await TAURI.event.listen('mcp:request', async (event) => {
      const payload = event && event.payload ? event.payload : {};
      const { reqId, method, params } = payload;
      if (!reqId) return;
      const label = shortMethodLabel(method, params);
      pulsePill(label);
      try {
        const result = await dispatchRpc(method, params || {});
        recordSessionAction(method, true, label);
        await tauriInvoke('mcp_bridge_reply', { reqId, ok: true, result, error: null });
      } catch (err) {
        const msg = err && err.message ? err.message : String(err);
        recordSessionAction(method, false, msg);
        notify(msg, 'error');
        await tauriInvoke('mcp_bridge_reply', { reqId, ok: false, result: null, error: msg }).catch(() => {});
      }
    });
  }

  window.KZMcp = { openConnectDialog, workspace: WORKSPACE };

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
