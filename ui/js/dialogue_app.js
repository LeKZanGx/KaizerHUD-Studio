/* Dialogue Studio frontend — Java + Bedrock Hybrid RPG Dialogue Designer */
(function () {
  'use strict';

  const invoke = window.__TAURI__?.core?.invoke;
  const appWindow = window.__TAURI__?.window?.getCurrentWindow?.();
  const $ = (s) => document.querySelector(s);
  const $$ = (s) => Array.from(document.querySelectorAll(s));
  const STORAGE_KEY = 'kaizerhud.dialogue.project.v1';

  let themes = [];
  let previewMode = 'java'; // 'java' | 'bedrock-hud' | 'bedrock-form'
  let activePageIdx = 0;
  let selectedAnsIdx = 0;
  let typeTimer = null;
  let overrideReply = null;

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
        effect: 'slowness',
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
            'Welcome to KaizerMC, brave adventurer!',
            'This dialogue works on BOTH Java & Bedrock.',
            'Are you ready to accept the Royal Quest?',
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
            'Defeat the Void Sovereign in the dungeon',
            'and bring back the Star Relic to earn',
            'your Royal Crown and 5,000 Coins!',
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
            'Splendid! I have gifted you a starter Diamond.',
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

  let proj = loadSaved() || defaultProject();

  function loadSaved() {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      if (!raw) return null;
      const p = JSON.parse(raw);
      return p && Array.isArray(p.pages) && p.pages.length ? p : null;
    } catch { return null; }
  }

  function saveLocal() {
    try { localStorage.setItem(STORAGE_KEY, JSON.stringify(proj)); } catch {}
    const id = proj.id || 'dialogue';
    $('#dlg-title-name').textContent = id;
    const docName = $('#dlg-doc-name');
    if (docName) docName.textContent = id;
    $('#dlg-cmd-preview').textContent = `/kcore dlg start ${id}`;
  }

  function setStatus(msg) {
    $('#dlg-status-msg').textContent = msg;
  }

  function activeThemeObj() {
    return themes.find(t => t.id === proj.theme) || themes[0] || {
      id: 'royal_kingdom', name: 'Royal Kingdom', accent: '#f5c542',
      textColor: '#fff5d6', nameColor: '#ffea9f', bgPreview: '', portraitPreview: '', answerPreview: ''
    };
  }

  function currentPage() {
    if (!proj.pages.length) proj.pages.push({ id: 'page_1', speaker: '', lines: ['Hello!'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] });
    if (activePageIdx >= proj.pages.length) activePageIdx = proj.pages.length - 1;
    if (activePageIdx < 0) activePageIdx = 0;
    return proj.pages[activePageIdx];
  }

  function renderThemes() {
    const grid = $('#dlg-theme-grid');
    grid.innerHTML = '';
    for (const t of themes) {
      const card = document.createElement('div');
      card.className = 'dlg-theme-card' + (proj.theme === t.id ? ' active' : '');
      card.innerHTML = `
        <img src="${t.bgPreview}" alt="${t.name}" />
        <div class="t-info">
          <span class="t-name">${t.name}</span>
          <span class="t-sub">${t.id}</span>
        </div>`;
      card.addEventListener('click', () => {
        proj.theme = t.id;
        proj.avatarId = proj.customTextures?.avatar ? proj.id : t.id;
        proj.colors.name = t.nameColor;
        proj.colors.dialogue = t.textColor;
        proj.colors.answer = t.textColor;
        proj.colors.selected = t.accent;
        syncSettingsInputs();
        renderThemes();
        renderPreview(true);
        saveLocal();
      });
      grid.appendChild(card);
    }
  }

  function renderPageList() {
    const list = $('#dlg-page-list');
    list.innerHTML = '';
    proj.pages.forEach((p, idx) => {
      const el = document.createElement('div');
      el.className = 'dlg-page-item' + (idx === activePageIdx ? ' active' : '');
      const ansCount = (p.answers || []).length;
      const meta = ansCount > 0 ? `${ansCount} ans` : (p.goto ? `→ ${p.goto}` : 'end');
      el.innerHTML = `
        <span>${p.id || `page_${idx + 1}`} <span class="p-meta">(${meta})</span></span>
        ${proj.pages.length > 1 ? '<button class="dlg-page-del" title="Delete page">✕</button>' : ''}`;
      el.addEventListener('click', (e) => {
        if (e.target.closest('.dlg-page-del')) {
          proj.pages.splice(idx, 1);
          activePageIdx = Math.max(0, activePageIdx - 1);
          overrideReply = null;
          renderAll();
          saveLocal();
          return;
        }
        activePageIdx = idx;
        selectedAnsIdx = 0;
        overrideReply = null;
        renderPageList();
        syncPageInputs();
        renderPreview(true);
      });
      list.appendChild(el);
    });
  }

  function syncSettingsInputs() {
    $('#dlg-id').value = proj.id || 'kingdom_demo';
    $('#dlg-ns').value = proj.namespace || 'kzdlg';
    $('#dlg-platform').value = proj.geyserPlatform || 'spigot';
    $('#inp-speaker').value = proj.speaker || 'NPC';
    $('#inp-typing-speed').value = proj.settings.typingSpeed ?? 1;
    $('#inp-range').value = proj.settings.range ?? 5;
    $('#inp-effect').value = proj.settings.effect || 'slowness';
    $('#inp-bedrock-mode').value = proj.settings.bedrockMode || 'hybrid';
    $('#chk-show-name').checked = proj.settings.showName !== false;
    $('#chk-show-portrait').checked = proj.settings.showPortrait !== false;
    $('#chk-bg-fog').checked = proj.settings.backgroundFog !== false;
    $('#chk-ans-num').checked = proj.settings.answerNumbers !== false;
    $('#chk-prevent-exit').checked = !!proj.settings.preventExit;
    $('#chk-prevent-skip').checked = !!proj.settings.preventSkip;
    $('#col-name').value = proj.colors.name || '#ffea9f';
    $('#col-dialogue').value = proj.colors.dialogue || '#fff5d6';
    $('#col-answer').value = proj.colors.answer || '#fff5d6';
    $('#col-selected').value = proj.colors.selected || '#f5c542';
    $('#snd-typing').value = proj.sounds.typing || '';
    $('#snd-selection').value = proj.sounds.selection || '';
    $('#snd-confirm').value = proj.sounds.confirm || '';
    for (const k of ['dialogueBg', 'portraitFrame', 'avatar', 'nameplate', 'answerBg']) {
      const st = $(`#st-${k}`);
      if (st) st.textContent = proj.customTextures?.[k] ? 'Custom PNG' : (k === 'avatar' ? 'Default' : 'Theme');
    }
  }

  function syncPageInputs() {
    const p = currentPage();
    $('#inp-page-id').value = p.id || '';
    $('#inp-page-speaker').value = p.speaker || '';
    $('#inp-page-lines').value = (p.lines || []).join('\n');
    $('#inp-page-goto').value = p.goto || '';
    $('#inp-page-pre').value = (p.preActions || []).join('\n');
    $('#inp-page-post').value = (p.postActions || []).join('\n');
    renderAnswersEditor();
  }

  function renderAnswersEditor() {
    const p = currentPage();
    const wrap = $('#dlg-answers-editor');
    wrap.innerHTML = '';
    (p.answers || []).forEach((a, idx) => {
      const card = document.createElement('div');
      card.className = 'dlg-ans-card';
      card.innerHTML = `
        <div class="dlg-ans-card-head">
          <span>Answer #${idx + 1}</span>
          <button class="dlg-mini-btn del-ans">Remove</button>
        </div>
        <input type="text" class="a-text" placeholder="Button label" value="${escAttr(a.text || '')}" />
        <input type="text" class="a-goto" placeholder="Goto Page ID (optional)" value="${escAttr(a.goto || '')}" />
        <input type="text" class="a-cond" placeholder="Condition (e.g. %player_level% >= 5)" value="${escAttr(a.condition || '')}" />
        <textarea class="a-reply" rows="1" placeholder="Reply line(s) if no goto">${escHtml((a.reply || []).join('\n'))}</textarea>
        <textarea class="a-acts" rows="2" placeholder="Actions (console:..., player:..., message:...)">${escHtml((a.actions || []).join('\n'))}</textarea>
      `;
      card.querySelector('.del-ans').addEventListener('click', () => {
        p.answers.splice(idx, 1);
        renderPageList();
        renderAnswersEditor();
        renderPreview(false);
        saveLocal();
      });
      card.querySelector('.a-text').addEventListener('input', (e) => { a.text = e.target.value; renderPreview(false); saveLocal(); });
      card.querySelector('.a-goto').addEventListener('input', (e) => { a.goto = e.target.value.trim(); renderPageList(); saveLocal(); });
      card.querySelector('.a-cond').addEventListener('input', (e) => { a.condition = e.target.value; saveLocal(); });
      card.querySelector('.a-reply').addEventListener('input', (e) => { a.reply = splitLines(e.target.value); saveLocal(); });
      card.querySelector('.a-acts').addEventListener('input', (e) => { a.actions = splitLines(e.target.value); saveLocal(); });
      wrap.appendChild(card);
    });
  }

  function escAttr(s) { return String(s).replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;'); }
  function escHtml(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;'); }
  function splitLines(s) { return s.split(/\r?\n/).map(x => x.trim()).filter(Boolean); }

  function stripColorTags(s) {
    return String(s).replace(/#[0-9a-fA-F]{6}/g, '').replace(/[&§][0-9a-fk-or]/gi, '');
  }

  function renderPreview(animate) {
    if (typeTimer) { clearInterval(typeTimer); typeTimer = null; }
    const p = currentPage();
    const t = activeThemeObj();
    const speaker = (p.speaker && p.speaker.trim()) || proj.speaker || 'NPC';

    $('#prev-npc-nametag').textContent = speaker;
    $('#prev-fog').style.opacity = proj.settings.backgroundFog ? '1' : '0';

    const bgSrc = proj.customTextures?.dialogueBg || t.bgPreview;
    const pfSrc = proj.customTextures?.portraitFrame || t.portraitPreview;
    const avSrc = proj.customTextures?.avatar || '';
    const npSrc = proj.customTextures?.nameplate || t.answerPreview;
    const ansSrc = proj.customTextures?.answerBg || t.answerPreview;

    $('#prev-box-img').src = bgSrc;
    $('#prev-portrait-frame').src = pfSrc;
    $('#prev-avatar-img').src = avSrc;
    $('#prev-avatar-img').style.display = avSrc ? 'block' : 'none';
    $('#prev-nameplate-img').src = npSrc;

    const showPortrait = !!(proj.settings.showPortrait && previewMode !== 'bedrock-form');
    $('#prev-portrait').style.display = showPortrait ? 'flex' : 'none';
    const boxWrap = $('#prev-box-wrap');
    if (boxWrap) boxWrap.classList.toggle('has-portrait', showPortrait);
    $('#prev-nameplate').style.display = proj.settings.showName ? 'flex' : 'none';
    $('#prev-speaker-text').textContent = speaker;
    $('#prev-speaker-text').style.color = proj.colors.name || t.nameColor;

    const fullText = (overrideReply || p.lines || []).map(stripColorTags).join('\n');
    const bodyEl = $('#prev-body-text');
    bodyEl.style.color = proj.colors.dialogue || t.textColor;

    const answersEl = $('#prev-answers');
    answersEl.innerHTML = '';
    const showAnswers = !overrideReply && (p.answers || []).length > 0 && previewMode !== 'bedrock-hud';
    if (showAnswers) {
      (p.answers || []).forEach((a, idx) => {
        const btn = document.createElement('div');
        btn.className = 'mc-ans-btn' + (idx === selectedAnsIdx ? ' selected' : '');
        const prefix = proj.settings.answerNumbers ? `${idx + 1}. ` : '';
        btn.innerHTML = `
          <img class="ans-bg" src="${ansSrc}" alt="" />
          <span class="ans-arrow" style="color:${proj.colors.selected || t.accent}">▶</span>
          <span class="ans-txt" style="color:${idx === selectedAnsIdx ? (proj.colors.selected || t.accent) : (proj.colors.answer || t.textColor)}">${escHtml(prefix + (a.text || ''))}</span>`;
        btn.addEventListener('mouseenter', () => { selectedAnsIdx = idx; });
        btn.addEventListener('click', () => triggerAnswer(a));
        answersEl.appendChild(btn);
      });
    }

    const hintEl = $('#prev-footer-hint');
    if (previewMode === 'bedrock-hud') {
      hintEl.textContent = (p.answers || []).length ? 'Typing complete → opens Bedrock Hybrid Choice Form' : 'Tap / Right-Click to continue';
    } else if (previewMode === 'bedrock-form') {
      hintEl.textContent = 'Bedrock Transparent Bottom Form (Tap any answer)';
    } else {
      hintEl.textContent = showAnswers ? 'Scroll Hotbar + Click to select · Sneak to exit' : 'Right-Click to continue · Sneak to exit';
    }

    if (animate && previewMode !== 'bedrock-form') {
      let i = 0;
      bodyEl.textContent = '';
      const ms = Math.max(18, (proj.settings.typingSpeed || 1) * 32);
      typeTimer = setInterval(() => {
        i++;
        bodyEl.textContent = fullText.slice(0, i);
        if (i >= fullText.length) {
          clearInterval(typeTimer);
          typeTimer = null;
        }
      }, ms);
    } else {
      bodyEl.textContent = fullText;
    }
  }

  function triggerAnswer(ans) {
    if (ans.goto) {
      const idx = proj.pages.findIndex(x => x.id === ans.goto);
      if (idx >= 0) {
        activePageIdx = idx;
        selectedAnsIdx = 0;
        overrideReply = null;
        renderPageList();
        syncPageInputs();
        renderPreview(true);
        setStatus(`Branched → page "${ans.goto}"`);
        return;
      }
    }
    if (ans.reply && ans.reply.length) {
      overrideReply = ans.reply;
      renderPreview(true);
      setStatus(`Showing reply from answer "${ans.text}"`);
    } else {
      setStatus(`Selected "${ans.text}" (dialogue ends)`);
    }
  }

  async function importLux() {
    if (!invoke) return;
    try {
      const res = await invoke('dialogue_import_lux');
      if (!res) return;
      res.namespace = proj.namespace || 'kzdlg';
      res.geyserPlatform = proj.geyserPlatform || 'spigot';
      res.customTextures = proj.customTextures || {};
      proj = res;
      activePageIdx = 0;
      selectedAnsIdx = 0;
      overrideReply = null;
      renderAll();
      saveLocal();
      setStatus(`Imported LuxDialogues YAML "${proj.id}" (${proj.pages.length} page(s)) → ready for Java & Bedrock!`);
    } catch (e) {
      setStatus(`Import error: ${e}`);
    }
  }

  async function exportBundle() {
    if (!invoke) return;
    try {
      setStatus('Generating Java Resource Pack + Bedrock Hybrid .mcpack + KaizerCore YAML…');
      const saved = await invoke('dialogue_export_bundle', {
        payload: {
          namespace: proj.namespace || 'kzdlg',
          geyserPlatform: proj.geyserPlatform || 'spigot',
          fileName: `KaizerDialogue_${proj.id || 'dialogue'}.zip`,
          project: proj,
        },
      });
      if (saved) setStatus(`Exported Java + Bedrock bundle → ${saved}`);
      else setStatus('Export cancelled.');
    } catch (e) {
      setStatus(`Export failed: ${e}`);
    }
  }

  function renderAll() {
    renderThemes();
    renderPageList();
    syncSettingsInputs();
    syncPageInputs();
    renderPreview(true);
  }

  function bindEvents() {
    // Window controls
    if (!appWindow) document.body.classList.add('no-native');
    $$('[data-wc]').forEach(b => b.addEventListener('click', () => {
      if (!appWindow) return;
      if (b.dataset.wc === 'min') appWindow.minimize();
      else if (b.dataset.wc === 'max') appWindow.toggleMaximize();
      else if (b.dataset.wc === 'close') appWindow.close();
    }));
    $('#titlebar').addEventListener('mousedown', (e) => {
      if (!appWindow || e.button !== 0 || e.target.closest('.menubar, .tb-controls, .ws-switch, button, input')) return;
      if (e.detail === 2) { appWindow.toggleMaximize(); return; }
      appWindow.startDragging().catch(() => {});
    });

    // Menus
    $$('.menu-trigger').forEach(tr => tr.addEventListener('click', (e) => {
      e.stopPropagation();
      const m = tr.closest('.menu');
      const was = m.classList.contains('open');
      $$('.menu.open').forEach(x => x.classList.remove('open'));
      if (!was) m.classList.add('open');
    }));
    document.addEventListener('click', () => $$('.menu.open').forEach(x => x.classList.remove('open')));

    // Workspace switch
    $('#ws-switch').addEventListener('click', (e) => {
      const b = e.target.closest('[data-ws]');
      if (!b) return;
      if (b.dataset.ws === 'hud') window.location.href = 'index.html';
      else if (b.dataset.ws === 'gui') window.location.href = 'gui.html';
      else if (b.dataset.ws === 'j2b') window.location.href = 'j2b.html';
    });

    // Commands
    document.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-cmd]');
      if (!btn) return;
      const cmd = btn.dataset.cmd;
      if (cmd === 'new') { proj = defaultProject(); activePageIdx = 0; overrideReply = null; renderAll(); saveLocal(); setStatus('Created new dialogue project.'); }
      else if (cmd === 'import-lux') importLux();
      else if (cmd === 'export') exportBundle();
      else if (cmd === 'play-type') { overrideReply = null; renderPreview(true); }
      else if (cmd === 'mode-java') setPreviewMode('java');
      else if (cmd === 'mode-bedrock-hud') setPreviewMode('bedrock-hud');
      else if (cmd === 'mode-bedrock-form') setPreviewMode('bedrock-form');
      else if (cmd === 'to-hud') window.location.href = 'index.html';
      else if (cmd === 'to-gui') window.location.href = 'gui.html';
      else if (cmd === 'to-j2b') window.location.href = 'j2b.html';
      else if (cmd === 'exit' && appWindow) appWindow.close();
    });

    function setPreviewMode(m) {
      previewMode = m;
      $$('#dlg-preview-modes button').forEach(b => b.classList.toggle('active', b.dataset.pmode === m));
      const stage = $('#dlg-stage');
      if (stage) stage.dataset.mode = m;
      overrideReply = null;
      renderPreview(m !== 'bedrock-form');
    }

    function setLeftTab(tab) {
      $$('#dlg-left-tabs [data-ltab]').forEach(x => x.classList.toggle('active', x.dataset.ltab === tab));
      $$('.dlg-ltab-pane').forEach(p => p.classList.toggle('active', p.dataset.lpane === tab));
      $$('#toolstrip [data-left-tab]').forEach(x => x.classList.toggle('active', x.dataset.leftTab === tab));
    }

    const leftTabs = $('#dlg-left-tabs');
    if (leftTabs) {
      leftTabs.addEventListener('click', (e) => {
        const b = e.target.closest('[data-ltab]');
        if (b) setLeftTab(b.dataset.ltab);
      });
    }

    const toolstrip = $('#toolstrip');
    if (toolstrip) {
      toolstrip.addEventListener('click', (e) => {
        const lt = e.target.closest('[data-left-tab]');
        if (lt) { setLeftTab(lt.dataset.leftTab); return; }
        const addBtn = e.target.closest('#tool-add-page');
        if (addBtn) { $('#btn-add-page').click(); return; }
        const cmdBtn = e.target.closest('[data-cmd]');
        if (cmdBtn) {
          const cmd = cmdBtn.dataset.cmd;
          if (cmd === 'import-lux') doImportLux();
          else if (cmd === 'replay') { overrideReply = null; renderPreview(true); }
          else if (cmd === 'export') doExport();
        }
      });
    }

    $('#dlg-preview-modes').addEventListener('click', (e) => {
      const b = e.target.closest('[data-pmode]');
      if (b) setPreviewMode(b.dataset.pmode);
    });

    // Inspector tabs
    $('#dlg-insp-tabs').addEventListener('click', (e) => {
      const b = e.target.closest('[data-itab]');
      if (!b) return;
      const tab = b.dataset.itab;
      $$('#dlg-insp-tabs button').forEach(x => x.classList.toggle('active', x === b));
      $$('.dlg-insp-pane').forEach(p => p.classList.toggle('active', p.dataset.ipane === tab));
    });

    // Add page / answer
    $('#btn-add-page').addEventListener('click', () => {
      const id = `page_${proj.pages.length + 1}`;
      proj.pages.push({ id, speaker: '', lines: ['New dialogue line...'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] });
      activePageIdx = proj.pages.length - 1;
      overrideReply = null;
      renderPageList();
      syncPageInputs();
      renderPreview(true);
      saveLocal();
    });

    $('#btn-add-answer').addEventListener('click', () => {
      const p = currentPage();
      p.answers = p.answers || [];
      p.answers.push({ id: String(p.answers.length + 1), text: `Choice ${p.answers.length + 1}`, goto: '', condition: '', reply: [], sound: 'ui.button.click;0.6;1.2', actions: [] });
      renderPageList();
      renderAnswersEditor();
      renderPreview(false);
      saveLocal();
    });

    // Page inputs
    $('#inp-page-id').addEventListener('input', (e) => { currentPage().id = e.target.value.trim(); renderPageList(); saveLocal(); });
    $('#inp-page-speaker').addEventListener('input', (e) => { currentPage().speaker = e.target.value; renderPreview(false); saveLocal(); });
    $('#inp-page-lines').addEventListener('input', (e) => { currentPage().lines = e.target.value.split(/\r?\n/); overrideReply = null; renderPreview(false); saveLocal(); });
    $('#inp-page-goto').addEventListener('input', (e) => { currentPage().goto = e.target.value.trim(); renderPageList(); saveLocal(); });
    $('#inp-page-pre').addEventListener('input', (e) => { currentPage().preActions = splitLines(e.target.value); saveLocal(); });
    $('#inp-page-post').addEventListener('input', (e) => { currentPage().postActions = splitLines(e.target.value); saveLocal(); });

    // Settings inputs
    $('#dlg-id').addEventListener('input', (e) => { proj.id = e.target.value.trim(); saveLocal(); });
    $('#dlg-ns').addEventListener('input', (e) => { proj.namespace = e.target.value.trim(); saveLocal(); });
    $('#dlg-platform').addEventListener('change', (e) => { proj.geyserPlatform = e.target.value; saveLocal(); });
    $('#inp-speaker').addEventListener('input', (e) => { proj.speaker = e.target.value; renderPreview(false); saveLocal(); });
    $('#inp-typing-speed').addEventListener('input', (e) => { proj.settings.typingSpeed = Math.max(1, parseInt(e.target.value, 10) || 1); saveLocal(); });
    $('#inp-range').addEventListener('input', (e) => { proj.settings.range = parseFloat(e.target.value) || 0; saveLocal(); });
    $('#inp-effect').addEventListener('change', (e) => { proj.settings.effect = e.target.value; saveLocal(); });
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
        proj.customTextures = proj.customTextures || {};
        proj.customTextures[key] = String(reader.result || '');
        if (key === 'avatar') proj.avatarId = proj.id;
        syncSettingsInputs();
        renderPreview(false);
        saveLocal();
        setStatus(`Loaded custom PNG for ${key}`);
      };
      reader.readAsDataURL(f);
    }));

    $('#btn-clear-tex').addEventListener('click', () => {
      proj.customTextures = { dialogueBg: '', portraitFrame: '', avatar: '', nameplate: '', answerBg: '' };
      proj.avatarId = proj.theme;
      syncSettingsInputs();
      renderPreview(false);
      saveLocal();
      setStatus('Reset custom PNG overrides back to theme defaults.');
    });

    // Shortcuts
    window.addEventListener('keydown', (e) => {
      if (e.ctrlKey && e.key.toLowerCase() === 'e') { e.preventDefault(); exportBundle(); }
      else if (e.ctrlKey && e.key.toLowerCase() === 'o') { e.preventDefault(); importLux(); }
      else if (e.key === ' ' && !['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName)) {
        e.preventDefault();
        overrideReply = null;
        renderPreview(true);
      }
    });
  }

  async function init() {
    bindEvents();
    if (invoke) {
      try { themes = await invoke('dialogue_list_themes'); } catch (e) { setStatus(`Theme load failed: ${e}`); }
    }
    renderAll();
    saveLocal();
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
