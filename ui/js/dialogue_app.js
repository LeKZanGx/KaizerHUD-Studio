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
  };

  const FALLBACK_THEMES = [
    { id: 'royal_kingdom', name: 'Royal Kingdom', accent: '#f5c542', textColor: '#fff5d6', nameColor: '#ffea9f' },
    { id: 'warm_parchment', name: 'Warm Parchment', accent: '#d97706', textColor: '#3f2e1d', nameColor: '#fef3c7' },
  ].map(t => ({ ...t, bgPreview: '', portraitPreview: '', answerPreview: '', answerBoxPreview: '', handPreview: '' }));

  const MODE_META = {
    'java': 'Java ActionBar HUD',
    'bedrock-hud': 'Bedrock ActionBar HUD',
    'bedrock-form': 'Bedrock Choice Form',
  };

  let themes = FALLBACK_THEMES;
  let previewMode = 'java';
  let activePageIdx = 0;
  let selectedAnsIdx = 0;
  let typeTimer = null;
  let overrideReply = null;
  let modalPickedTheme = 'royal_kingdom';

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

  function loadLocal() {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      if (!raw) return null;
      const p = JSON.parse(raw);
      if (!p || !Array.isArray(p.pages) || !p.pages.length) return null;
      if (p.theme !== 'royal_kingdom' && p.theme !== 'warm_parchment') {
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

  function saveLocal() {
    try { localStorage.setItem(STORAGE_KEY, JSON.stringify(proj)); } catch {}
    const id = proj.id || 'dialogue';
    const ns = proj.namespace || 'kzdlg';
    const t = activeThemeObj();
    $('#dlg-title-name').textContent = id;
    $('#dlg-doc-name').textContent = id;
    $('#dlg-cmd-preview').textContent = `/kcore dlg start ${id}`;
    const hintCmd = $('#dlg-hint-cmd');
    if (hintCmd) hintCmd.textContent = `/kcore dlg start ${id}`;
    $('#dlg-sb-ns').textContent = ns;
    $('#dlg-sb-theme').textContent = t.name;
    $('#dlg-sb-page').textContent = `Page ${activePageIdx + 1} / ${proj.pages.length}`;
  }

  function setStatus(msg) {
    $('#dlg-status-msg').textContent = msg;
  }

  function escHtml(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function splitLines(s) { return s.split(/\r?\n/).map(x => x.trim()).filter(Boolean); }
  function stripColorTags(s) { return String(s).replace(/#[0-9a-fA-F]{6}/g, '').replace(/[&§][0-9a-fk-or]/gi, ''); }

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

  function renderTemplateModalGrid() {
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

  function applySelectedTemplate() {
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
  function renderPageList() {
    const list = $('#dlg-page-list');
    list.innerHTML = '';
    proj.pages.forEach((p, idx) => {
      const li = document.createElement('li');
      li.className = 'dlg-page-item' + (idx === activePageIdx ? ' active' : '');
      const ansN = (p.answers || []).length;
      const meta = ansN ? `${ansN} choice${ansN > 1 ? 's' : ''}` : (p.goto ? `→ ${p.goto}` : 'End');
      li.innerHTML = `
        <span class="dlg-page-num">${idx + 1}</span>
        <div class="dlg-page-info">
          <span class="dlg-page-id">${escHtml(p.id || `page_${idx + 1}`)}</span>
          <span class="dlg-page-sub">${escHtml(meta)}</span>
        </div>`;
      li.addEventListener('click', () => {
        activePageIdx = idx;
        selectedAnsIdx = 0;
        overrideReply = null;
        renderPageList();
        syncPageInputs();
        renderPreview(true);
        saveLocal();
      });
      list.appendChild(li);
    });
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
    $('#dlg-prop-page-title').textContent = p.id || '(no id)';
    $('#inp-page-id').value = p.id || '';
    $('#inp-page-speaker').value = p.speaker || '';
    $('#inp-page-speaker').placeholder = proj.speaker ? `Default (${proj.speaker})` : 'Default NPC name';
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
          <span class="dlg-page-num">${idx + 1}</span>
          <span class="dlg-ans-label"></span>
          <button type="button" class="icon-btn small danger del-ans" title="Remove choice"><svg><use href="#d-trash"/></svg></button>
        </div>
        <div class="dlg-ans-body">
          <div class="dlg-field">
            <label>Choice text</label>
            <input type="text" class="a-text" placeholder="e.g. Yes, I accept!" />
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
            <select class="a-goto-sel"></select>
          </div>
          <div class="dlg-field a-reply-wrap">
            <label>Reply text</label>
            <textarea class="a-reply" rows="2" placeholder="Farewell, traveler!"></textarea>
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
      label.textContent = a.text || `Choice ${idx + 1}`;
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

      card.querySelector('.del-ans').addEventListener('click', () => {
        p.answers.splice(idx, 1);
        if (selectedAnsIdx >= p.answers.length) selectedAnsIdx = 0;
        renderPageList();
        syncPageInputs();
        renderPreview(false);
        saveLocal();
      });

      card.querySelector('.a-text').addEventListener('input', (e) => {
        a.text = e.target.value;
        label.textContent = a.text || `Choice ${idx + 1}`;
        renderPreview(false);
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

      card.querySelector('.a-reply').addEventListener('input', (e) => { a.reply = splitLines(e.target.value); saveLocal(); });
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
    $('#dlg-platform').value = proj.geyserPlatform || 'spigot';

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
      setImg(boxImg, ansSrc);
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
      hintEl.textContent = 'Bedrock bottom form · tap a choice';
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
        if (i >= fullText.length) { clearInterval(typeTimer); typeTimer = null; }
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
        saveLocal();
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

  /* ───────────── Commands ───────────── */
  function setInspTab(tab) {
    $$('#dlg-insp-tabs [data-itab]').forEach(x => x.classList.toggle('active', x.dataset.itab === tab));
    $$('[data-ipane]').forEach(p => p.classList.toggle('active', p.dataset.ipane === tab));
  }

  function setPreviewMode(m) {
    previewMode = m;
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

  async function importLux() {
    if (!invoke) { setStatus('Import requires the KaizerHUD Studio desktop app.'); return; }
    try {
      setStatus('Opening LuxDialogues YAML…');
      const res = await invoke('dialogue_import_lux');
      if (!res) { setStatus('Ready'); return; }
      proj = {
        ...defaultProject(),
        ...res,
        namespace: proj.namespace || 'kzdlg',
        geyserPlatform: proj.geyserPlatform || 'spigot',
        customTextures: proj.customTextures || defaultProject().customTextures,
      };
      if (proj.theme !== 'royal_kingdom' && proj.theme !== 'warm_parchment') proj.theme = 'royal_kingdom';
      activePageIdx = 0;
      selectedAnsIdx = 0;
      overrideReply = null;
      renderAll();
      saveLocal();
      setStatus(`Imported "${proj.id}" (${proj.pages.length} pages)`);
    } catch (e) { setStatus(`Import error: ${e}`); }
  }

  async function exportBundle() {
    if (!invoke) { setStatus('Export requires the KaizerHUD Studio desktop app.'); return; }
    try {
      setStatus('Building Java + CraftEngine + Bedrock Hybrid bundle…');
      const saved = await invoke('dialogue_export_bundle', {
        payload: {
          namespace: proj.namespace || 'kzdlg',
          geyserPlatform: proj.geyserPlatform || 'spigot',
          fileName: `KaizerDialogue_${proj.id || 'dialogue'}.zip`,
          project: proj,
        },
      });
      if (!saved) { setStatus('Export cancelled.'); return; }
      setStatus(`Exported bundle → ${saved}`);
    } catch (e) { setStatus(`Export error: ${e}`); }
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
      case 'templates': openTemplateModal(); break;
      case 'tab-style': setInspTab('style'); break;
      case 'import-lux': importLux(); break;
      case 'export': exportBundle(); break;
      case 'replay': replay(); break;
      case 'add-page': addPage(); break;
      case 'dup-page': duplicatePage(); break;
      case 'del-page': deletePage(); break;
      case 'add-answer': addAnswer(); break;
      case 'reset-tex': resetTextures(); break;
      case 'mode-java': setPreviewMode('java'); break;
      case 'mode-bedrock-hud': setPreviewMode('bedrock-hud'); break;
      case 'mode-bedrock-form': setPreviewMode('bedrock-form'); break;
      case 'to-hud': window.location.href = 'index.html'; break;
      case 'to-gui': window.location.href = 'gui.html'; break;
      case 'to-j2b': window.location.href = 'j2b.html'; break;
      case 'exit': if (appWindow) appWindow.close(); break;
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
      else if (b.dataset.wc === 'close') appWindow.close();
    }));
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
      if (b.dataset.ws === 'hud') window.location.href = 'index.html';
      else if (b.dataset.ws === 'gui') window.location.href = 'gui.html';
      else if (b.dataset.ws === 'j2b') window.location.href = 'j2b.html';
    });

    document.addEventListener('click', (e) => {
      const btn = e.target.closest('[data-cmd]');
      if (!btn || btn.disabled) return;
      runCommand(btn.dataset.cmd);
    });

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
    $('#dlg-tpl-modal').addEventListener('click', (e) => {
      if (e.target === $('#dlg-tpl-modal')) closeTemplateModal();
    });

    // Page inputs
    $('#inp-page-id').addEventListener('input', (e) => {
      currentPage().id = e.target.value.trim();
      $('#dlg-prop-page-title').textContent = currentPage().id || '(no id)';
      renderPageList();
      saveLocal();
    });
    $('#inp-page-speaker').addEventListener('input', (e) => { currentPage().speaker = e.target.value; renderPreview(false); saveLocal(); });
    $('#inp-page-lines').addEventListener('input', (e) => { currentPage().lines = e.target.value.split(/\r?\n/); overrideReply = null; renderPreview(false); saveLocal(); });
    $('#inp-page-pre').addEventListener('input', (e) => { currentPage().preActions = splitLines(e.target.value); saveLocal(); });
    $('#inp-page-post').addEventListener('input', (e) => { currentPage().postActions = splitLines(e.target.value); saveLocal(); });

    // Style & Settings inputs
    $('#dlg-id').addEventListener('input', (e) => { proj.id = e.target.value.trim(); saveLocal(); });
    $('#dlg-ns').addEventListener('input', (e) => { proj.namespace = e.target.value.trim(); saveLocal(); });
    $('#dlg-platform').addEventListener('change', (e) => { proj.geyserPlatform = e.target.value; saveLocal(); });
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
        proj.customTextures = proj.customTextures || {};
        proj.customTextures[key] = String(reader.result || '');
        if (key === 'avatar') proj.avatarId = proj.id;
        syncStyleInputs();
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
      if (e.key === 'Escape') {
        closeTemplateModal();
        $$('.menu.open').forEach(x => x.classList.remove('open'));
        return;
      }
      if (e.ctrlKey && k === 'e') { e.preventDefault(); exportBundle(); }
      else if (e.ctrlKey && (k === 'i' || k === 'o')) { e.preventDefault(); importLux(); }
      else if (e.ctrlKey && k === 'n') { e.preventDefault(); runCommand('new'); }
      else if (e.ctrlKey && k === 'm') { e.preventDefault(); addPage(); }
      else if (!e.ctrlKey && !e.altKey && k === 'm' && !typing) { e.preventDefault(); openTemplateModal(); }
      else if (e.key === ' ' && !typing && $('#dlg-tpl-modal').hidden) { e.preventDefault(); replay(); }
    });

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
    if (!themes.some(t => t.id === proj.theme)) proj.theme = themes[0].id;
    renderAll();
    saveLocal();
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
