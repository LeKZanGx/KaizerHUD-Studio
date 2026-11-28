/* ========================================
   GUI Studio — KaizerLive Sync
   Sends the menus to the KaizerUI plugin while you edit: menus players have open update at once.
   - Link once with the code from /kui link (gives a key + secret, kept on this computer).
   - Every request is signed: HMAC-SHA256(secret, method \n path \n time \n body).
   - The desktop app sends through Rust (live_request); a browser (dev mode) uses fetch.
   - Only menus whose pictures match the pack players have are sent (pack signature); a changed
     picture needs a normal Export.
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const E = () => GS.Editor;
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    const STORE = 'kz_live_sync';
    const DEBOUNCE_MS = 400;

    const state = {
        conf: load(),          // { url, key, secret, server, auto }
        status: 'off',         // off | ok | warn | bad | busy
        message: 'Not linked',
        lastStatus: null,      // last /api/status answer
        pushing: false,
        queued: false,
        timer: 0
    };

    function load() {
        try { return Object.assign({ url: '', key: '', secret: '', server: '', auto: true }, JSON.parse(localStorage.getItem(STORE) || '{}')); } catch (e) { return { url: '', key: '', secret: '', server: '', auto: true }; }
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
        if (!btn) return;
        btn.dataset.live = kind;
        btn.title = `Live Sync — ${message}`;
        btn.classList.toggle('active', linked() && state.conf.auto);
    }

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

    /**
     * Sends every menu now. `manual` = show the result as a toast too.
     * `adopt` = the pack on the server is already this project's (e.g. exported by an older Studio without a
     * pack signature): send anyway, and the server takes this signature from now on.
     */
    async function push(manual, adopt) {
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
        setStatus('busy', 'Sending…');
        try {
            const r = await request('POST', '/api/sync/menus', { menus: live.menus, studio: live.studio, signature: live.signature, force: !!adopt });
            if (r.json.ok) {
                const t = new Date().toLocaleTimeString();
                const msg = `Synced ${t} · ${live.menus.length} menu${live.menus.length === 1 ? '' : 's'}` + (r.json.refreshed ? ` · ${r.json.refreshed} open menu${r.json.refreshed === 1 ? '' : 's'} updated` : '');
                setStatus('ok', msg);
                if (manual) GS.toast(msg, 'ok');
            } else if (r.json.error === 'pack_changed') {
                setStatus('warn', r.json.message);
                if (manual) GS.toast(r.json.message, 'error');
            } else if (r.status === 401) {
                setStatus('bad', 'The server forgot this link (/kui unlink?) — link again');
                if (manual) GS.toast('The server does not know this Studio any more — link again', 'error');
            } else {
                setStatus('bad', r.json.message || `HTTP ${r.status}`);
                if (manual) GS.toast(r.json.message || `HTTP ${r.status}`, 'error');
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
        if (!linked() || !state.conf.auto) return;
        clearTimeout(state.timer);
        state.timer = setTimeout(() => push(false), DEBOUNCE_MS);
    }

    async function openInGame(player) {
        const menu = E().menu().id;
        const r = await request('POST', '/api/open', { menu, player });
        if (!r.json.ok) throw new Error(r.json.message || `HTTP ${r.status}`);
        GS.toast(`Opened ${menu} for ${player}`, 'ok');
    }

    /* ───────────── window ───────────── */

    async function open() {
        if (!linked()) return openLinkDialog();
        let st = null, stErr = '';
        try { st = await fetchStatus(); } catch (err) { stErr = err.message; }
        const sigNow = (() => { try { return GS.Export.buildLive(E().project).signature; } catch (e) { return ''; } })();
        const sigOk = st && st.signature && st.signature === sigNow;
        const players = st ? st.players.filter(p => !p.bedrock) : [];
        const body = `
            <div class="gs-summary">
              <div><span>Server</span><b>${esc(st ? st.server : state.conf.server || '—')}</b></div>
              <div><span>Address</span><b>${esc(state.conf.url.replace(/^https?:\/\//, ''))}</b></div>
              <div><span>Menus on server</span><b>${st ? st.menus.length : '—'}</b></div>
              <div><span>Players online</span><b>${st ? st.players.length : '—'}</b></div>
            </div>
            ${stErr ? `<div class="gs-problems error"><b>Cannot reach the server:</b> ${esc(stErr)}</div>` : ''}
            ${st && !sigOk ? `<div class="gs-problems"><b>${st.signature ? 'Pictures differ from the pack players have.' : 'The server cannot tell which pack its players have.'}</b><br>
                ${st.signature ? 'Export (menus + pack) and install it on the server' : 'Its menus come from an export by an older Studio. Export once (menus + pack) and install it'}; after that, layout, text and action changes are sent live.
                <div class="gs-row-actions"><button class="ghost-btn small" data-live="adopt" title="Only when the pictures have not changed since the pack on the server was exported — otherwise players see the wrong pictures until you export">The pack on the server is up to date — sync anyway</button></div></div>` : ''}
            <p class="gs-muted">Java players see layout, text, action and motion changes at once — open menus update in place. Changed pictures and the Bedrock layout still need an Export.</p>
            <fieldset class="gs-fieldset">
              <legend>Sync</legend>
              <label class="gs-check"><input type="checkbox" id="gs-live-auto" ${state.conf.auto ? 'checked' : ''}> <span><b>Auto-sync</b> <em>— send every change while you edit</em></span></label>
              <div class="gs-muted small" id="gs-live-msg">${esc(state.message)}</div>
            </fieldset>
            <fieldset class="gs-fieldset">
              <legend>Open in game</legend>
              <div class="gs-live-row">
                <select id="gs-live-player" ${players.length ? '' : 'disabled'}>${players.length ? players.map(p => `<option>${esc(p.name)}</option>`).join('') : '<option>No Java players online</option>'}</select>
                <button class="ghost-btn" data-live="open" ${players.length ? '' : 'disabled'}>Open "${esc(E().menu().id)}"</button>
              </div>
            </fieldset>`;
        await GS.modal('Live Sync', body, [['unlink', 'Unlink'], ['close', 'Close'], ['push', 'Push now', 'primary']], {
            onOpen: (root) => {
                root.querySelector('#gs-live-auto').addEventListener('change', (ev) => {
                    state.conf.auto = ev.target.checked; save();
                    setStatus(state.status, state.message);
                    if (state.conf.auto) schedule();
                });
                const ad = root.querySelector('[data-live="adopt"]');
                if (ad) ad.addEventListener('click', async () => {
                    ad.disabled = true;
                    await push(true, true);
                    if (state.status === 'ok') ad.closest('.gs-problems').remove(); else ad.disabled = false;
                    const msg = root.querySelector('#gs-live-msg');
                    if (msg) msg.textContent = state.message;
                });
                const ob = root.querySelector('[data-live="open"]');
                if (ob) ob.addEventListener('click', () => openInGame(root.querySelector('#gs-live-player').value).catch(err => GS.toast(err.message, 'error')));
                root.addEventListener('click', (ev) => {
                    const b = ev.target.closest('[data-btn]');
                    if (!b) return;
                    if (b.dataset.btn === 'push') push(true);
                    if (b.dataset.btn === 'unlink') { unlink(); GS.toast('Live Sync unlinked on this computer (the server still knows it until /kui unlink)'); }
                }, true);
            }
        });
    }

    async function openLinkDialog() {
        const body = `
            <p class="gs-muted">Send menu changes straight to your server while you edit. Menus players have open update at once.</p>
            <ol class="gs-export-list">
              <li>On the server, in <code>plugins/KaizerUI/config.yml</code>: <code>live-sync: enabled: true</code> (other computers: <code>bind: "0.0.0.0"</code> and open the port), then <code>/kui reload</code>.</li>
              <li>Type <code>/kui link</code> in game or in the console — it shows a 6-digit code.</li>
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
                // keep the window open while linking (the modal closes on any footer button otherwise)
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
        // every change in the editor (also undo / redo) → send after a short pause
        const prev = ed.onChange;
        ed.onChange = function () { if (prev) prev.apply(this, arguments); schedule(); };
        setStatus(linked() ? 'ok' : 'off', linked() ? `Linked to ${state.conf.server || state.conf.url}` : 'Not linked');
        if (linked()) fetchStatus().then(() => setStatus('ok', `Linked to ${state.conf.server || state.conf.url}`)).catch(err => setStatus('bad', err.message));
    }

    GS.Live = { open, push, link, unlink, state };
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
