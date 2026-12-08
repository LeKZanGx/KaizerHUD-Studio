/* ========================================
   GUI Studio — KaizerLive Sync
   Send menus to the KaizerCore plugin while you edit.
   - Draft (auto-sync / Push draft): only players with kaizerui.live see it, in place, at once.
     Changed pictures go to them as a temporary pack first (no export, no /iazip).
   - Publish: everyone gets it — menus + backups on the server, the Java pack into the pack host's folder
     (+ its reload command), the Bedrock pack for players' next join.
   - Pull: merge menu files edited on the server back into this project.
   - Link once with the code from /kcore link (key + secret kept on this computer); every request is signed
     with HMAC-SHA256(secret, method \n path \n time \n body). The desktop app sends through Rust
     (live_request); a browser (dev mode) uses fetch.
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const E = () => GS.Editor;
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    const STORE = 'kz_live_sync';
    const DEBOUNCE_MS = 400;

    const state = {
        conf: load(),          // { url, key, secret, server, auto, pictures }
        status: 'off',         // off | ok | warn | bad | busy
        message: 'Not linked',
        lastStatus: null,
        pushing: false,
        queued: false,
        timer: 0,
        quiet: false           // our own project change (publish / pull): do not auto-push it
    };

    function defaults() { return { url: '', key: '', secret: '', server: '', auto: true, pictures: true }; }
    function load() {
        try { return Object.assign(defaults(), JSON.parse(localStorage.getItem(STORE) || '{}')); } catch (e) { return defaults(); }
    }
    function save() { try { localStorage.setItem(STORE, JSON.stringify(state.conf)); } catch (e) { /* ignore */ } }
    const linked = () => !!(state.conf.url && state.conf.key && state.conf.secret);

    /* ───────────── transport ───────────── */

    function normUrl(u) {
        u = String(u || '').trim().replace(/\/+$/, '');
        if (!u) return '';
        return /^https?:\/\//i.test(u) ? u : 'http://' + u;
    }

    async function hmacHex(secretHex, text) {
        const key = await crypto.subtle.importKey('raw', new Uint8Array(secretHex.match(/../g).map(h => parseInt(h, 16))), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
        const sig = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(text));
        return Array.from(new Uint8Array(sig)).map(b => b.toString(16).padStart(2, '0')).join('');
    }

    /** One request; signed unless `unsigned`. Resolves { status, json } */
    async function request(method, path, payload, unsigned) {
        const url = normUrl(state.conf.url);
        if (!url) throw new Error('Enter the server address first');
        const body = payload == null ? '' : JSON.stringify(payload);
        const headers = [];
        if (!unsigned) {
            const time = String(Date.now());
            headers.push(['X-KUI-Key', state.conf.key], ['X-KUI-Time', time], ['X-KUI-Sig', await hmacHex(state.conf.secret, `${method}\n${path}\n${time}\n${body}`)]);
        }
        const T = window.__TAURI__;
        let status, text;
        if (T && T.core) {
            const r = await T.core.invoke('live_request', { url, method, path, headers, body: body || null }).catch(err => { throw new Error(typeof err === 'string' ? err : (err && err.message) || 'Request failed'); });
            status = r.status; text = r.body;
        } else {
            const h = {}; headers.forEach(([k, v]) => { h[k] = v; });
            if (body) h['Content-Type'] = 'application/json';
            let res;
            try { res = await fetch(url + path, { method, headers: h, body: method === 'GET' ? undefined : body }); } catch (e) { throw new Error(`Cannot connect to ${url} — is the server on and live-sync enabled?`); }
            status = res.status; text = await res.text();
        }
        let json = null;
        try { json = JSON.parse(text); } catch (e) { /* not json */ }
        return { status, json: json || { ok: false, message: text || `HTTP ${status}` } };
    }

    /* ───────────── status dot ───────────── */

    function setStatus(kind, message) {
        state.status = kind;
        state.message = message;
        const btn = document.getElementById('gs-btn-live');
        if (btn) {
            btn.dataset.live = kind;
            btn.title = `Live Sync — ${message}`;
            btn.classList.toggle('active', linked() && state.conf.auto);
        }
        const msg = document.getElementById('gs-live-msg');
        if (msg) msg.textContent = message;
    }
    const clock = () => new Date().toLocaleTimeString();
    const plural = (n, w) => `${n} ${w}${n === 1 ? '' : 's'}`;

    /* ───────────── actions ───────────── */

    async function link(url, code) {
        state.conf.url = normUrl(url);
        const r = await request('POST', '/api/pair', { code: String(code || '').trim(), client: 'KaizerHUD Studio' }, true);
        if (!r.json.ok) throw new Error(r.json.message || 'Linking failed');
        Object.assign(state.conf, { key: r.json.key, secret: r.json.secret, server: r.json.server || '' });
        save();
        setStatus('ok', `Linked to ${state.conf.server || state.conf.url}`);
        return r.json;
    }

    function unlink() {
        Object.assign(state.conf, { key: '', secret: '', server: '' });
        save();
        setStatus('off', 'Not linked');
    }

    async function fetchStatus() {
        const r = await request('GET', '/api/status');
        if (!r.json.ok) throw new Error(r.json.message || `HTTP ${r.status}`);
        state.lastStatus = r.json;
        return r.json;
    }

    function failed(r, manual) {
        const m = r.status === 401 ? 'The server does not know this Studio any more (/kcore unlink?) — link again' : (r.json.message || `HTTP ${r.status}`);
        setStatus(r.status === 409 ? 'warn' : 'bad', m);
        if (manual) GS.toast(m, 'error');
    }

    /** Draft pictures: the Java pack for the menus as they are now, to kaizerui.live players */
    async function pushPictures(manual) {
        setStatus('busy', 'Sending pictures…');
        const pack = await GS.Export.buildLivePack(E().project);
        const r = await request('POST', '/api/sync/pack', { files: pack.files, signature: pack.signature });
        if (!r.json.ok) { failed(r, manual); return false; }
        return true;
    }

    /**
     * Draft: every menu to kaizerui.live players. `manual` = also toast the result.
     * Changed pictures are sent first as a draft pack (when "Send changed pictures" is on).
     */
    async function push(manual) {
        if (!linked()) { if (manual) GS.toast('Live Sync is not linked yet', 'error'); return; }
        if (state.pushing) { state.queued = true; return; }
        let live;
        try {
            live = GS.Export.buildLive(E().project);
        } catch (err) {
            setStatus('warn', 'Fix the problems shown in Export first');
            if (manual) GS.toast(err.message, 'error');
            return;
        }
        state.pushing = true;
        setStatus('busy', 'Sending draft…');
        try {
            const send = () => request('POST', '/api/sync/menus', { project: E().project.liveId, menus: live.menus, signature: live.signature });
            let r = await send();
            if (!r.json.ok && r.json.error === 'pack_changed' && state.conf.pictures) {
                if (!(await pushPictures(manual))) return;
                setStatus('busy', 'Sending draft…');
                r = await send();
            }
            if (r.json.ok) {
                const msg = `Draft ${clock()} · ${plural(live.menus.length, 'menu')}` + (r.json.refreshed ? ` · ${plural(r.json.refreshed, 'open menu')} updated` : '') + ' · testers only — Publish for everyone';
                setStatus('ok', msg);
                if (manual) GS.toast(msg, 'ok');
            } else {
                failed(r, manual);
            }
        } catch (err) {
            setStatus('bad', err.message);
            if (manual) GS.toast(err.message, 'error');
        } finally {
            state.pushing = false;
            if (state.queued) { state.queued = false; schedule(); }
        }
    }

    function schedule() {
        if (state.quiet || !linked() || !state.conf.auto) return;
        clearTimeout(state.timer);
        state.timer = setTimeout(() => push(false), DEBOUNCE_MS);
    }

    /** A project change made by Live Sync itself (no auto-push for it) */
    function quietChange() {
        state.quiet = true;
        try { E().changed(); } finally { state.quiet = false; }
    }

    /** Publish: everyone gets it. Builds like Export (pack version + 1) and sends everything. */
    async function publish() {
        if (!linked()) { GS.toast('Live Sync is not linked yet', 'error'); return null; }
        const p = E().project;
        const before = { packUuids: p.packUuids, packVersion: p.packVersion };
        setStatus('busy', 'Building packs…');
        let out;
        try {
            out = await GS.Export.build(p);
        } catch (err) {
            Object.assign(p, before);
            setStatus('warn', 'Fix the problems shown in Export first');
            GS.toast(err.message, 'error');
            return null;
        }
        setStatus('busy', 'Publishing…');
        const payload = {
            project: p.liveId,
            menus: out.menuFiles,
            studio: out.studioYml,
            signature: out.signature,
            javaPack: out.javaStandalone,
            host: { id: out.packHost, dir: out.hostDir, extra: out.hostExtra },
            bedrock: { files: out.bedrockPack }
        };
        try {
            const r = await request('POST', '/api/publish', payload);
            if (!r.json.ok) { Object.assign(p, before); failed(r, true); return null; }
            quietChange();   // pack version changed: the project needs saving
            const j = r.json;
            const parts = [`Published ${clock()} · ${plural(j.menus, 'menu')}`];
            if (j.removed && j.removed.length) parts.push(`removed ${j.removed.join(', ')}`);
            if (j.hostCommand) parts.push(`ran ${j.hostCommand}`);
            setStatus('ok', parts.join(' · '));
            GS.toast(parts.join(' · '), 'ok');
            return j;
        } catch (err) {
            Object.assign(p, before);
            setStatus('bad', err.message);
            GS.toast(err.message, 'error');
            return null;
        }
    }

    async function openInGame(player) {
        const menu = E().menu().id;
        const r = await request('POST', '/api/open', { menu, player });
        if (!r.json.ok) throw new Error(r.json.message || `HTTP ${r.status}`);
        GS.toast(`Opened ${menu}${r.json.draft ? ' (draft)' : ''} for ${player}`, 'ok');
    }

    /* ───────────── pull (menu files edited on the server) ───────────── */

    /** Reads the plugin YAML GUI Studio writes (key: JSON-value lines, elements list, string lists) */
    function parseMenuYaml(text) {
        const val = (v) => { v = v.trim(); if (v === '') return null; try { return JSON.parse(v); } catch (e) { return v; } };
        const menu = { elements: [] };
        let el = null, listKey = null;
        String(text).split(/\r?\n/).forEach(line => {
            if (!line.trim() || line.trim().startsWith('#')) return;
            let m;
            if ((m = /^  - id: (.*)$/.exec(line))) { el = { id: val(m[1]) }; menu.elements.push(el); listKey = null; return; }
            if (el && (m = /^    ([a-z0-9-]+):\s?(.*)$/.exec(line))) { const v = val(m[2]); listKey = v === null ? m[1] : null; el[m[1]] = v === null ? [] : v; return; }
            if (el && listKey && (m = /^      - (.*)$/.exec(line))) { const v = val(m[1]); if (typeof v === 'string') el[listKey].push(v); return; }
            if ((m = /^([a-z0-9-]+):\s?(.*)$/.exec(line))) { el = null; listKey = null; if (m[1] !== 'elements') menu[m[1]] = val(m[2]); }
        });
        return menu;
    }

    const MENU_FIELDS = { title: 'title', command: 'command', width: 'width', height: 'height', 'refresh-ticks': 'refreshTicks', 'open-sound': 'openSound', 'next-page': 'nextPage', 'prev-page': 'prevPage', fullscreen: 'fullscreen' };
    const EL_FIELDS = {
        x: 'x', y: 'y', w: 'w', h: 'h', label: 'label', text: 'text', actions: 'actions', tooltip: 'tooltip', color: 'color',
        'label-color': 'labelColor', 'label-scale': 'labelScale', scale: 'scale', align: 'align', item: 'item', 'close-on-click': 'closeOnClick',
        'on-actions': 'onActions', 'off-actions': 'offActions', 'toggle-var': 'toggleVar', 'var-name': 'varName', 'default-value': 'defaultValue',
        'prompt-title': 'promptTitle', prefix: 'prefix', suffix: 'suffix'
    };

    /** Merges the server's menu files into the project (only menus / elements this project has) */
    async function pull() {
        const r = await request('GET', '/api/menus');
        if (!r.json.ok) throw new Error(r.json.message || `HTTP ${r.status}`);
        const p = E().project;
        let fields = 0, elements = 0;
        const unknown = [];
        E().checkpoint();
        r.json.menus.forEach(({ id, yml, set }) => {
            // KaizerCore 1.0.9+ says which GUI set (namespace) a file belongs to: only ours
            if (set && set !== p.namespace) return;
            const m = p.menus.find(x => x.id === id);
            if (!m) { unknown.push(id); return; }
            const y = parseMenuYaml(yml);
            Object.entries(MENU_FIELDS).forEach(([k, f]) => { if (y[k] != null && JSON.stringify(m[f]) !== JSON.stringify(y[k])) { m[f] = y[k]; fields++; } });
            // elements by id; two with the same id are matched in order (first with first)
            const queues = new Map();
            m.elements.forEach(x => { if (!queues.has(x.id)) queues.set(x.id, []); queues.get(x.id).push(x); });
            y.elements.forEach(ye => {
                const q = queues.get(ye.id);
                const e = q && q.shift();
                if (!e) return;
                // a repeated group is written out with {i} filled in: its texts on the server are not the design
                const g = GS.Model.groupOf(m, e);
                if (g && g.repeat && (g.repeat.count > 1 || g.repeat.start !== 1)) return;
                let touched = false;
                Object.entries(EL_FIELDS).forEach(([k, f]) => {
                    if (ye[k] == null || !(f in e)) return;
                    if (JSON.stringify(e[f]) !== JSON.stringify(ye[k])) { e[f] = ye[k]; fields++; touched = true; }
                });
                if (touched) elements++;
            });
        });
        quietChange();
        return { fields, elements, unknown };
    }

    /* ───────────── window ───────────── */

    async function open() {
        if (!linked()) return openLinkDialog();
        let st = null, stErr = '';
        try { st = await fetchStatus(); } catch (err) { stErr = err.message; }
        const sigNow = (() => { try { return GS.Export.buildLive(E().project).signature; } catch (e) { return ''; } })();
        const picturesOk = st && (st.signature === sigNow || st.draftSignature === sigNow);
        const players = st ? st.players.filter(p => !p.bedrock) : [];
        const testers = st ? st.players.filter(p => p.tester).map(p => p.name) : [];
        const host = (GS.Export.PACK_HOSTS[E().project.settings.packHost] || GS.Export.PACK_HOSTS.itemsadder).label;
        const body = `
            <div class="gs-summary">
              <div><span>Server</span><b>${esc(st ? st.server : state.conf.server || '—')}</b></div>
              <div><span>Address</span><b>${esc(state.conf.url.replace(/^https?:\/\//, ''))}</b></div>
              <div><span>Menus on server</span><b>${st ? st.menus.length : '—'}${st && st.drafts ? ` <em class="gs-muted">+ ${st.drafts} draft</em>` : ''}</b></div>
              <div><span>Players online</span><b>${st ? st.players.length : '—'}</b></div>
            </div>
            ${stErr ? `<div class="gs-problems error"><b>Cannot reach the server:</b> ${esc(stErr)}</div>` : ''}
            ${st && !picturesOk ? `<div class="gs-problems"><b>Pictures differ from what players have.</b> ${state.conf.pictures ? 'The next draft sends them to testers first; Publish gives them to everyone.' : 'Turn on "Send changed pictures", or Publish.'}</div>` : ''}
            <fieldset class="gs-fieldset">
              <legend>Draft — testers only (${testers.length ? esc(testers.join(', ')) : 'nobody online has kaizerui.live'})</legend>
              <label class="gs-check"><input type="checkbox" id="gs-live-auto" ${state.conf.auto ? 'checked' : ''}> <span><b>Auto-sync</b> <em>— send every change while you edit</em></span></label>
              <label class="gs-check"><input type="checkbox" id="gs-live-pics" ${state.conf.pictures ? 'checked' : ''}> <span><b>Send changed pictures</b> <em>— a temporary pack for testers (no export, no /iazip)</em></span></label>
              <div class="gs-muted small" id="gs-live-msg">${esc(state.message)}</div>
            </fieldset>
            <fieldset class="gs-fieldset">
              <legend>Publish — everyone</legend>
              <div class="gs-muted small">Writes the menus into <code>plugins/KaizerCore/gui/</code> (backups in <code>plugins/KaizerCore/backups/</code>, removed pages moved there), puts the Java pack into the ${esc(host)} folder and runs its reload, and gives Bedrock players the new look when they rejoin${st && st.geyser === false ? ' — <b>Geyser is not on this server: copy the Bedrock pack to your proxy</b>' : ''}.</div>
            </fieldset>
            <fieldset class="gs-fieldset">
              <legend>Open in game</legend>
              <div class="gs-live-row">
                <select id="gs-live-player" ${players.length ? '' : 'disabled'}>${players.length ? players.map(p => `<option>${esc(p.name)}</option>`).join('') : '<option>No Java players online</option>'}</select>
                <button class="ghost-btn" data-live="open" ${players.length ? '' : 'disabled'}>Open "${esc(E().menu().id)}"</button>
              </div>
            </fieldset>`;
        await GS.modal('Live Sync', body, [['unlink', 'Unlink'], ['pull', 'Pull from server'], ['close', 'Close'], ['push', 'Push draft'], ['publish', 'Publish', 'primary']], {
            wide: true,
            onOpen: (root, done) => {
                root.querySelector('#gs-live-auto').addEventListener('change', (ev) => {
                    state.conf.auto = ev.target.checked; save();
                    setStatus(state.status, state.message);
                    if (state.conf.auto) schedule();
                });
                root.querySelector('#gs-live-pics').addEventListener('change', (ev) => { state.conf.pictures = ev.target.checked; save(); });
                const ob = root.querySelector('[data-live="open"]');
                if (ob) ob.addEventListener('click', () => openInGame(root.querySelector('#gs-live-player').value).catch(err => GS.toast(err.message, 'error')));
                // footer: keep the window open while working (the modal closes on any footer button otherwise)
                root.addEventListener('click', async (ev) => {
                    const b = ev.target.closest('[data-btn]');
                    if (!b || b.dataset.btn === 'close') return;
                    ev.stopPropagation();
                    const all = root.querySelectorAll('[data-btn]');
                    all.forEach(x => { x.disabled = true; });
                    try {
                        if (b.dataset.btn === 'push') await push(true);
                        if (b.dataset.btn === 'publish') {
                            const ok = await (window.kzConfirm ? window.kzConfirm('Publish to every player?\n\nMenus are written on the server (old ones backed up), the Java pack goes to the pack host and Bedrock players get the new look when they rejoin.') : Promise.resolve(true));
                            if (ok) await publish();
                        }
                        if (b.dataset.btn === 'pull') {
                            const res = await pull();
                            GS.toast(`Pulled ${plural(res.fields, 'change')} in ${plural(res.elements, 'element')}` + (res.unknown.length ? ` · not in this project: ${res.unknown.join(', ')}` : ''), 'ok');
                        }
                        if (b.dataset.btn === 'unlink') { unlink(); GS.toast('Live Sync unlinked on this computer (the server still knows it until /kcore unlink)'); done(null); }
                    } catch (err) {
                        GS.toast(err.message, 'error');
                    } finally {
                        all.forEach(x => { x.disabled = false; });
                    }
                }, true);
            }
        });
    }

    async function openLinkDialog() {
        const body = `
            <p class="gs-muted">Send menu changes straight to your server while you edit. Menus players have open update at once.</p>
            <ol class="gs-export-list">
              <li>On the server, in <code>plugins/KaizerCore/config.yml</code>: <code>live-sync: enabled: true</code> (other computers: <code>bind: "0.0.0.0"</code> and open the port), then <code>/kcore reload</code>.</li>
              <li>Type <code>/kcore link</code> in game or in the console — it shows a 6-digit code.</li>
              <li>Enter the server address and the code here.</li>
            </ol>
            <div class="gs-live-grid">
              <div class="gs-field"><label for="gs-live-url">Server address</label><input type="text" id="gs-live-url" spellcheck="false" placeholder="127.0.0.1:28420" value="${esc(state.conf.url.replace(/^http:\/\//, ''))}"></div>
              <div class="gs-field"><label for="gs-live-code">Pairing code</label><input type="text" id="gs-live-code" spellcheck="false" maxlength="6" placeholder="123456" inputmode="numeric"></div>
            </div>
            <div class="gs-problems error" id="gs-live-err" hidden></div>
            <p class="gs-muted small">Requests are signed with a secret only this computer and the server know, so they cannot be faked or replayed. They are not encrypted: over the internet, an SSH tunnel keeps the server port private.</p>`;
        let ok = false;
        await GS.modal('Link Live Sync', body, [['cancel', 'Cancel'], ['link', 'Link', 'primary']], {
            onOpen: (root, done) => {
                const go = async () => {
                    const err = root.querySelector('#gs-live-err');
                    const btn = root.querySelector('[data-btn="link"]');
                    err.hidden = true;
                    btn.disabled = true;
                    try {
                        const info = await link(root.querySelector('#gs-live-url').value, root.querySelector('#gs-live-code').value);
                        ok = true;
                        GS.toast(`Linked to ${info.server}`, 'ok');
                        done(null);
                    } catch (e) {
                        err.textContent = e.message;
                        err.hidden = false;
                    } finally { btn.disabled = false; }
                };
                root.addEventListener('click', (ev) => {
                    const b = ev.target.closest('[data-btn="link"]');
                    if (!b) return;
                    ev.stopPropagation();
                    go();
                }, true);
                root.querySelector('#gs-live-code').addEventListener('keydown', (ev) => { if (ev.key === 'Enter') go(); });
                setTimeout(() => root.querySelector(state.conf.url ? '#gs-live-code' : '#gs-live-url').focus(), 0);
            }
        });
        if (ok) { if (state.conf.auto) push(false); open(); }
    }

    /* ───────────── start ───────────── */

    function init() {
        const ed = E();
        if (!ed) return;
        // every change in the editor (also undo / redo) → a draft after a short pause
        const prev = ed.onChange;
        ed.onChange = function () { if (prev) prev.apply(this, arguments); schedule(); };
        setStatus(linked() ? 'ok' : 'off', linked() ? `Linked to ${state.conf.server || state.conf.url}` : 'Not linked');
        if (linked()) fetchStatus().then(() => setStatus('ok', `Linked to ${state.conf.server || state.conf.url}`)).catch(err => setStatus('bad', err.message));
    }

    /** For MCP: the server's /api/status (players, drafts, pack signature) */
    async function serverStatus() {
        if (!linked()) return { linked: false };
        const r = await request('GET', '/api/status');
        return Object.assign({ linked: true, url: state.conf.url }, r.json);
    }

    /** Preview: what the placeholders read for an online player, and which permissions they have */
    async function playerValues(player, texts, perms) {
        const r = await request('POST', '/api/papi', { player, texts, perms });
        if (!r.json.ok) throw new Error(r.json.message || `HTTP ${r.status}`);
        return r.json;
    }

    /** For MCP: push the draft and report how it went */
    async function pushNow() {
        await push(true);
        return { status: state.status, message: state.message };
    }

    GS.Live = { open, push, pushNow, publish, pull, link, unlink, parseMenuYaml, state, serverStatus, openInGame, linked, playerValues };
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
