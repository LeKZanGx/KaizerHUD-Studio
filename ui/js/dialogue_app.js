/* Dialogue Studio frontend — Java + Bedrock Hybrid RPG Dialogue Designer */
(function () {
  'use strict';

  const invoke = window.__TAURI__?.core?.invoke;
  const appWindow = window.__TAURI__?.window?.getCurrentWindow?.();
  const $ = (s) => document.querySelector(s);
  const $$ = (s) => Array.from(document.querySelectorAll(s));
  const STORAGE_KEY = 'kaizerhud.dialogue.project.v1';

  // Names and colours of the built-in themes, used until the backend sends the
  // rendered theme art (and in a plain browser, where there is no backend).
  const FALLBACK_THEMES = [
    { id: 'royal_kingdom', name: 'Royal Kingdom', accent: '#f5c542', textColor: '#fff5d6', nameColor: '#ffea9f' },
    { id: 'dark_fantasy', name: 'Dark Fantasy', accent: '#a855f7', textColor: '#e9d5ff', nameColor: '#f5d0fe' },
    { id: 'modern_glass', name: 'Modern Glass', accent: '#38bdf8', textColor: '#f1f5f9', nameColor: '#7dd3fc' },
    { id: 'cyber_scifi', name: 'Cyber Sci-Fi', accent: '#06f7d6', textColor: '#d9fff9', nameColor: '#06f7d6' },
    { id: 'warm_parchment', name: 'Warm Parchment', accent: '#d97706', textColor: '#3f2e1d', nameColor: '#fef3c7' },
  ].map(t => ({ ...t, bgPreview: '', portraitPreview: '', answerPreview: '' }));

  const MODE_META = {
    'java': 'Java ActionBar HUD',
    'bedrock-hud': 'Bedrock ActionBar HUD',
    'bedrock-form': 'Bedrock Choice Form',
  };

  let themes = FALLBACK_THEMES;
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
    $('#dlg-doc-name').textContent = id;
    $('#dlg-cmd-preview').textContent = `/kcore dlg start ${id}`;
    $('#dlg-sb-ns').textContent = proj.namespace || 'kzdlg';
    document.title = `${id} — Dialogue Studio`;
  }

  function setStatus(msg) {
    $('#dlg-status-msg').textContent = msg;
  }

  function activeThemeObj() {
    return themes.find(t => t.id === proj.theme) || themes[0] || FALLBACK_THEMES[0];
  }

  function newPage(id) {
    return { id, speaker: '', lines: ['New dialogue line...'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] };
  }

  function currentPage() {
    if (!proj.pages.length) proj.pages.push(newPage('page_1'));
    if (activePageIdx >= proj.pages.length) activePageIdx = proj.pages.length - 1;
    if (activePageIdx < 0) activePageIdx = 0;
    return proj.pages[activePageIdx];
  }

  function uniquePageId(base) {
    const ids = new Set(proj.pages.map(p => p.id));
    if (!ids.has(base)) return base;
    let n = 2;
    while (ids.has(`${base}_${n}`)) n++;
    return `${base}_${n}`;
  }

  /* ───────────── left dock ───────────── */
  function renderThemes() {
    const grid = $('#dlg-theme-grid');
    grid.innerHTML = '';
    for (const t of themes) {
      const card = document.createElement('button');
      card.type = 'button';
      card.className = 'dlg-theme-card' + (proj.theme === t.id ? ' active' : '');
      card.innerHTML = `
        <span class="dlg-theme-thumb"><i></i></span>
        <span class="dlg-theme-info">
          <span class="dlg-theme-name"></span>
          <span class="dlg-theme-id"></span>
        </span>`;
      const thumb = card.querySelector('.dlg-theme-thumb');
      if (t.bgPreview) thumb.style.backgroundImage = `url("${t.bgPreview}")`;
      else thumb.querySelector('i').style.background = t.accent;
      card.querySelector('.dlg-theme-name').textContent = t.name;
      card.querySelector('.dlg-theme-id').textContent = t.id;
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
        setStatus(`Theme set to ${t.name}`);
      });
      grid.appendChild(card);
    }
    const t = activeThemeObj();
    $('#dlg-left-footer').textContent = `Theme: ${t.name}`;
    $('#dlg-sb-theme').textContent = t.name;
  }

  function pageBadge(p) {
    const ansCount = (p.answers || []).length;
    if (ansCount > 0) return { cls: 'branch', text: `${ansCount} ans` };
    if (p.goto) {
      const exists = proj.pages.some(x => x.id === p.goto);
      return { cls: exists ? '' : 'warn', text: `→ ${p.goto}` };
    }
    return { cls: 'end', text: 'end' };
  }

  function renderPageList() {
    const list = $('#dlg-page-list');
    list.innerHTML = '';
    proj.pages.forEach((p, idx) => {
      const li = document.createElement('li');
      li.className = idx === activePageIdx ? 'active' : '';
      const badge = pageBadge(p);
      const firstLine = stripColorTags((p.lines || [])[0] || '').trim();
      li.innerHTML = `
        <span class="dlg-page-num">${idx + 1}</span>
        <span class="dlg-page-main">
          <span class="dlg-page-title"></span>
          <span class="dlg-page-sub"></span>
        </span>
        <span class="dlg-badge ${badge.cls}"></span>`;
      li.querySelector('.dlg-page-title').textContent = p.id || `page_${idx + 1}`;
      li.querySelector('.dlg-page-sub').textContent = firstLine || '(empty)';
      li.querySelector('.dlg-badge').textContent = badge.text;
      li.title = firstLine;
      li.addEventListener('click', () => selectPage(idx));
      list.appendChild(li);
    });
    $('#dlg-sb-page').textContent = `Page ${activePageIdx + 1} / ${proj.pages.length}`;
    const delBtn = $('.dlg-pages-panel [data-cmd="del-page"]');
    if (delBtn) delBtn.disabled = proj.pages.length <= 1;
  }

  function selectPage(idx) {
    activePageIdx = idx;
    selectedAnsIdx = 0;
    overrideReply = null;
    renderPageList();
    syncPageInputs();
    renderPreview(true);
  }

  /* ───────────── inspector ───────────── */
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
      if (!st) continue;
      const custom = !!proj.customTextures?.[k];
      st.textContent = custom ? 'Custom PNG' : (k === 'avatar' ? 'Default' : 'Theme');
      st.classList.toggle('custom', custom);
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
    $('#dlg-prop-page-title').textContent = p.id || `page_${activePageIdx + 1}`;
    renderAnswersEditor();
  }

  function renderAnswersEditor() {
    const p = currentPage();
    const wrap = $('#dlg-answers-editor');
    wrap.innerHTML = '';
    const answers = p.answers || [];
    $('#dlg-ans-count').textContent = String(answers.length);
    if (!answers.length) {
      wrap.innerHTML = '<div class="dlg-empty-ans">No answers — this page continues to its <b>Auto goto</b> page or ends the dialogue.</div>';
      return;
    }
    answers.forEach((a, idx) => {
      const card = document.createElement('div');
      card.className = 'dlg-ans-card';
      card.innerHTML = `
        <div class="dlg-ans-head">
          <span class="dlg-page-num">${idx + 1}</span>
          <span class="dlg-ans-label"></span>
          <button class="icon-btn small danger del-ans" title="Remove answer"><svg><use href="#d-trash"/></svg></button>
        </div>
        <div class="dlg-ans-body">
          <div class="dlg-field"><label>Button text</label><input type="text" class="a-text" /></div>
          <div class="dlg-grid2">
            <div class="dlg-field"><label>Goto page</label><input type="text" class="a-goto" placeholder="(none)" spellcheck="false" /></div>
            <div class="dlg-field"><label>Condition</label><input type="text" class="a-cond" placeholder="%player_level% >= 5" spellcheck="false" /></div>
          </div>
          <div class="dlg-field"><label>Reply (when no goto)</label><textarea class="a-reply" rows="1"></textarea></div>
          <div class="dlg-field"><label>Actions</label><textarea class="a-acts" rows="2" placeholder="console:give %player_name% diamond 1"></textarea></div>
        </div>`;
      const label = card.querySelector('.dlg-ans-label');
      label.textContent = a.text || `Answer ${idx + 1}`;
      card.querySelector('.a-text').value = a.text || '';
      card.querySelector('.a-goto').value = a.goto || '';
      card.querySelector('.a-cond').value = a.condition || '';
      card.querySelector('.a-reply').value = (a.reply || []).join('\n');
      card.querySelector('.a-acts').value = (a.actions || []).join('\n');

      card.querySelector('.del-ans').addEventListener('click', () => {
        p.answers.splice(idx, 1);
        if (selectedAnsIdx >= p.answers.length) selectedAnsIdx = 0;
        renderPageList();
        renderAnswersEditor();
        renderPreview(false);
        saveLocal();
      });
      card.querySelector('.a-text').addEventListener('input', (e) => { a.text = e.target.value; label.textContent = a.text || `Answer ${idx + 1}`; renderPreview(false); saveLocal(); });
      card.querySelector('.a-goto').addEventListener('input', (e) => { a.goto = e.target.value.trim(); renderPageList(); saveLocal(); });
      card.querySelector('.a-cond').addEventListener('input', (e) => { a.condition = e.target.value; saveLocal(); });
      card.querySelector('.a-reply').addEventListener('input', (e) => { a.reply = splitLines(e.target.value); saveLocal(); });
      card.querySelector('.a-acts').addEventListener('input', (e) => { a.actions = splitLines(e.target.value); saveLocal(); });
      wrap.appendChild(card);
    });
  }

  function escHtml(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;'); }
  function splitLines(s) { return s.split(/\r?\n/).map(x => x.trim()).filter(Boolean); }

  function stripColorTags(s) {
    return String(s).replace(/#[0-9a-fA-F]{6}/g, '').replace(/[&§][0-9a-fk-or]/gi, '');
  }

  /* ───────────── preview ───────────── */
  function setImg(img, src) {
    if (src) img.setAttribute('src', src);
    else img.removeAttribute('src');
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

    setImg($('#prev-box-img'), bgSrc);
    setImg($('#prev-portrait-frame'), pfSrc);
    setImg($('#prev-avatar-img'), avSrc);
    $('#prev-avatar-img').style.display = avSrc ? 'block' : 'none';
    setImg($('#prev-nameplate-img'), npSrc);

    const showPortrait = !!(proj.settings.showPortrait && previewMode !== 'bedrock-form');
    const boxWrap = $('#prev-box-wrap');
    boxWrap.classList.toggle('has-portrait', showPortrait);
    boxWrap.classList.toggle('no-art', !bgSrc);
    $('#prev-portrait').classList.toggle('no-art', !pfSrc);
    $('#prev-nameplate').classList.toggle('no-art', !npSrc);
    $('#prev-portrait').style.display = showPortrait ? 'flex' : 'none';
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
      const boxImg = document.createElement('img');
      boxImg.className = 'ans-panel-bg';
      setImg(boxImg, proj.customTextures?.answerBg || t.answerBoxPreview || ansSrc);
      boxImg.alt = '';
      answersEl.appendChild(boxImg);
      const handSrc = t.handPreview || '';
      (p.answers || []).forEach((a, idx) => {
        const btn = document.createElement('div');
        btn.className = 'mc-ans-btn' + (idx === selectedAnsIdx ? ' selected' : '');
        const prefix = proj.settings.answerNumbers ? `${idx + 1}. ` : '';
        btn.innerHTML = `
          ${handSrc ? '<img class="ans-hand" alt="" />' : ''}
          <span class="ans-txt" style="color:${idx === selectedAnsIdx ? (proj.colors.selected || t.accent) : (proj.colors.answer || t.textColor)}">${escHtml(prefix + (a.text || ''))}</span>`;
        if (handSrc) setImg(btn.querySelector('.ans-hand'), handSrc);
        btn.addEventListener('mouseenter', () => {
          selectedAnsIdx = idx;
          answersEl.querySelectorAll('.mc-ans-btn').forEach((el, j) => {
            el.classList.toggle('selected', j === idx);
            const sp = el.querySelector('.ans-txt');
            if (sp) sp.style.color = j === idx ? (proj.colors.selected || t.accent) : (proj.colors.answer || t.textColor);
          });
        });
        btn.addEventListener('click', () => triggerAnswer(a));
        answersEl.appendChild(btn);
      });
    }

    const hintEl = $('#prev-footer-hint');
    if (previewMode === 'bedrock-hud') {
      hintEl.textContent = (p.answers || []).length ? 'Typing complete → opens Bedrock choice form' : 'Tap / Right-Click to continue';
    } else if (previewMode === 'bedrock-form') {
      hintEl.textContent = 'Bedrock bottom form · tap an answer';
    } else {
      hintEl.textContent = showAnswers ? 'Scroll hotbar + Click to select · Sneak to exit' : 'Right-Click to continue · Sneak to exit';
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
        selectPage(idx);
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

  function setPreviewMode(m) {
    previewMode = m;
    $$('#dlg-preview-modes button').forEach(b => b.classList.toggle('active', b.dataset.pmode === m));
    $('#dlg-stage').dataset.mode = m;
    $('#dlg-doc-meta').textContent = MODE_META[m] || '';
    overrideReply = null;
    renderPreview(m !== 'bedrock-form');
  }

  function setLeftTab(tab) {
    $$('#dlg-left-tabs [data-ltab]').forEach(x => x.classList.toggle('active', x.dataset.ltab === tab));
    $$('[data-lpane]').forEach(p => p.classList.toggle('active', p.dataset.lpane === tab));
    $$('#toolstrip [data-cmd^="tab-"]').forEach(x => x.classList.toggle('active', x.dataset.cmd === `tab-${tab}`));
  }

  /* ───────────── backend ───────────── */
  async function importLux() {
    if (!invoke) { setStatus('Import needs the desktop app.'); return; }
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
      setStatus(`Imported LuxDialogues YAML "${proj.id}" (${proj.pages.length} page(s))`);
    } catch (e) {
      setStatus(`Import error: ${e}`);
    }
  }

  async function exportBundle() {
    if (!invoke) { setStatus('Export needs the desktop app.'); return; }
    try {
      setStatus('Generating Java resource pack + Bedrock .mcpack + KaizerCore YAML…');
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

  /* ───────────── page / answer commands ───────────── */
  function addPage() {
    proj.pages.push(newPage(uniquePageId(`page_${proj.pages.length + 1}`)));
    selectPage(proj.pages.length - 1);
    saveLocal();
    setStatus(`Added page "${currentPage().id}"`);
  }

  function duplicatePage() {
    const src = currentPage();
    const copy = JSON.parse(JSON.stringify(src));
    copy.id = uniquePageId(`${src.id || 'page'}_copy`);
    proj.pages.splice(activePageIdx + 1, 0, copy);
    selectPage(activePageIdx + 1);
    saveLocal();
    setStatus(`Duplicated page → "${copy.id}"`);
  }

  async function deletePage() {
    if (proj.pages.length <= 1) { setStatus('A dialogue needs at least one page.'); return; }
    const p = currentPage();
    const ok = window.kzConfirm ? await window.kzConfirm(`Delete page "${p.id}"?`) : true;
    if (!ok) return;
    proj.pages.splice(activePageIdx, 1);
    selectPage(Math.max(0, activePageIdx - 1));
    saveLocal();
    setStatus(`Deleted page "${p.id}"`);
  }

  function addAnswer() {
    const p = currentPage();
    p.answers = p.answers || [];
    p.answers.push({ id: String(p.answers.length + 1), text: `Choice ${p.answers.length + 1}`, goto: '', condition: '', reply: [], sound: 'ui.button.click;0.6;1.2', actions: [] });
    renderPageList();
    renderAnswersEditor();
    renderPreview(false);
    saveLocal();
  }

  function resetTextures() {
    proj.customTextures = { dialogueBg: '', portraitFrame: '', avatar: '', nameplate: '', answerBg: '' };
    proj.avatarId = proj.theme;
    syncSettingsInputs();
    renderPreview(false);
    saveLocal();
    setStatus('Custom PNGs reset to the theme defaults.');
  }

  function replay() {
    overrideReply = null;
    renderPreview(true);
  }

  function runCommand(cmd) {
    switch (cmd) {
      case 'new':
        proj = defaultProject(); activePageIdx = 0; selectedAnsIdx = 0; overrideReply = null;
        renderAll(); saveLocal(); setStatus('Created a new dialogue.');
        break;
      case 'import-lux': importLux(); break;
      case 'export': exportBundle(); break;
      case 'replay': replay(); break;
      case 'add-page': addPage(); break;
      case 'dup-page': duplicatePage(); break;
      case 'del-page': deletePage(); break;
      case 'add-answer': addAnswer(); break;
      case 'reset-tex': resetTextures(); break;
      case 'tab-themes': setLeftTab('themes'); break;
      case 'tab-textures': setLeftTab('textures'); break;
      case 'mode-java': setPreviewMode('java'); break;
      case 'mode-bedrock-hud': setPreviewMode('bedrock-hud'); break;
      case 'mode-bedrock-form': setPreviewMode('bedrock-form'); break;
      case 'to-hud': window.location.href = 'index.html'; break;
      case 'to-gui': window.location.href = 'gui.html'; break;
      case 'to-j2b': window.location.href = 'j2b.html'; break;
      case 'exit': if (appWindow) appWindow.close(); break;
    }
  }

  /* ───────────── resizable panels (same behaviour as GUI Studio / J2B) ───────────── */
  function setupWidthResizer(opts) {
    const resizer = $(opts.resizer);
    const panel = $(opts.panel);
    if (!resizer || !panel) return;
    try {
      const saved = parseInt(localStorage.getItem(opts.storageKey), 10);
      if (saved >= opts.min && saved <= opts.max) panel.style.width = `${saved}px`;
    } catch { /* ignore */ }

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
      if (cur) { try { localStorage.setItem(opts.storageKey, String(cur)); } catch { /* ignore */ } }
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
      try { localStorage.removeItem(opts.storageKey); } catch { /* ignore */ }
    });
  }

  function setupHeightSplitter() {
    const splitter = $('#dlg-left-splitter');
    const upper = $('.dlg-pages-panel');
    const dock = $('#dlg-left-dock');
    if (!splitter || !upper || !dock) return;
    const STORE = 'kz_dlg_pages_height';
    try {
      const saved = parseInt(localStorage.getItem(STORE), 10);
      if (saved >= 90) upper.style.flexBasis = `${saved}px`;
    } catch { /* ignore */ }

    let startY = 0, startH = 0;
    const onMove = (e) => {
      const dockH = dock.getBoundingClientRect().height;
      const h = Math.max(90, Math.min(dockH - 150, startH + (e.clientY - startY)));
      upper.style.flexBasis = `${h}px`;
    };
    const onUp = () => {
      splitter.classList.remove('dragging');
      document.body.classList.remove('kz-resizing-row');
      document.removeEventListener('mousemove', onMove);
      document.removeEventListener('mouseup', onUp);
      const cur = parseInt(upper.style.flexBasis, 10);
      if (cur) { try { localStorage.setItem(STORE, String(cur)); } catch { /* ignore */ } }
    };
    splitter.addEventListener('mousedown', (e) => {
      if (e.button !== 0) return;
      e.preventDefault();
      startY = e.clientY;
      startH = upper.getBoundingClientRect().height;
      splitter.classList.add('dragging');
      document.body.classList.add('kz-resizing-row');
      document.addEventListener('mousemove', onMove);
      document.addEventListener('mouseup', onUp);
    });
    splitter.addEventListener('dblclick', () => {
      upper.style.flexBasis = '';
      try { localStorage.removeItem(STORE); } catch { /* ignore */ }
    });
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
    $$('.menu-trigger').forEach(tr => tr.addEventListener('mouseenter', () => {
      const open = $('.menu.open');
      const m = tr.closest('.menu');
      if (open && open !== m) { open.classList.remove('open'); m.classList.add('open'); }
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

    // Every [data-cmd] button (menus, options bar, tool strip, dock heads) goes through one place
    document.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-cmd]');
      if (!btn || btn.disabled) return;
      runCommand(btn.dataset.cmd);
    });

    $('#dlg-preview-modes').addEventListener('click', (e) => {
      const b = e.target.closest('[data-pmode]');
      if (b) setPreviewMode(b.dataset.pmode);
    });

    $('#dlg-left-tabs').addEventListener('click', (e) => {
      const b = e.target.closest('[data-ltab]');
      if (b) setLeftTab(b.dataset.ltab);
    });

    // Inspector tabs
    $('#dlg-insp-tabs').addEventListener('click', (e) => {
      const b = e.target.closest('[data-itab]');
      if (!b) return;
      const tab = b.dataset.itab;
      $$('#dlg-insp-tabs [data-itab]').forEach(x => x.classList.toggle('active', x === b));
      $$('[data-ipane]').forEach(p => p.classList.toggle('active', p.dataset.ipane === tab));
    });

    // Page inputs
    $('#inp-page-id').addEventListener('input', (e) => { currentPage().id = e.target.value.trim(); $('#dlg-prop-page-title').textContent = currentPage().id || '(no id)'; renderPageList(); saveLocal(); });
    $('#inp-page-speaker').addEventListener('input', (e) => { currentPage().speaker = e.target.value; renderPreview(false); saveLocal(); });
    $('#inp-page-lines').addEventListener('input', (e) => { currentPage().lines = e.target.value.split(/\r?\n/); overrideReply = null; renderPageList(); renderPreview(false); saveLocal(); });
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
      inp.value = '';
    }));

    // Shortcuts
    window.addEventListener('keydown', (e) => {
      const typing = ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName);
      const k = e.key.toLowerCase();
      if (e.ctrlKey && k === 'e') { e.preventDefault(); exportBundle(); }
      else if (e.ctrlKey && (k === 'i' || k === 'o')) { e.preventDefault(); importLux(); }
      else if (e.ctrlKey && k === 'n') { e.preventDefault(); runCommand('new'); }
      else if (e.ctrlKey && k === 'm') { e.preventDefault(); addPage(); }
      else if (e.key === ' ' && !typing) { e.preventDefault(); replay(); }
      else if (e.key === 'Escape') { $$('.menu.open').forEach(x => x.classList.remove('open')); }
    });

    setupWidthResizer({ resizer: '#dlg-left-resizer', panel: '#dlg-left-dock', side: 'left', min: 180, max: 420, storageKey: 'kz_dlg_left_width' });
    setupWidthResizer({ resizer: '#dlg-dock-resizer', panel: '#dock', side: 'right', min: 260, max: 560, storageKey: 'kz_dlg_dock_width' });
    setupHeightSplitter();

    // Scale the 880×495 preview to the current screen size
    const stage = $('#dlg-stage');
    const fitStage = () => stage.style.setProperty('--dlg-scale', String(stage.clientWidth / 880 || 1));
    if (window.ResizeObserver) new ResizeObserver(fitStage).observe(stage);
    else window.addEventListener('resize', fitStage);
    fitStage();
  }

  async function init() {
    bindEvents();
    setLeftTab('themes');
    $('#dlg-doc-meta').textContent = MODE_META[previewMode];
    if (invoke) {
      try {
        const list = await invoke('dialogue_list_themes');
        if (Array.isArray(list) && list.length) themes = list;
      } catch (e) { setStatus(`Theme load failed: ${e}`); }
    }
    renderAll();
    saveLocal();
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
