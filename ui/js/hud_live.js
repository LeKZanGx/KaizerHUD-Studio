/* ========================================
   HUD Studio — KaizerLive Sync (send the HUD to a server)
   Uses the same link as GUI Studio's Live window (stored in this app): the HUD's Bedrock pack and
   hud.yml go to KaizerCore on the server, which writes plugins/KaizerCore/hud/hud.yml (with a backup),
   reloads the HUD and gives Bedrock players the new pack when they rejoin.
   ======================================== */
(function () {
    'use strict';

    const STORE = 'kz_live_sync';

    function conf() {
        try { return JSON.parse(localStorage.getItem(STORE) || '{}') || {}; } catch (e) { return {}; }
    }
    const linked = (c) => !!(c.url && c.key && c.secret);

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

    /** Signed request, same protocol as GUI Studio's Live Sync */
    async function request(c, method, path, payload) {
        const url = normUrl(c.url);
        const body = payload == null ? '' : JSON.stringify(payload);
        const time = String(Date.now());
        const headers = [['X-KUI-Key', c.key], ['X-KUI-Time', time], ['X-KUI-Sig', await hmacHex(c.secret, `${method}\n${path}\n${time}\n${body}`)]];
        const T = window.__TAURI__;
        let status, text;
        if (T && T.core) {
            const r = await T.core.invoke('live_request', { url, method, path, headers, body: body || null })
                .catch(err => { throw new Error(typeof err === 'string' ? err : (err && err.message) || 'Request failed'); });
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

    function toast(msg, kind) {
        if (window.App && App.showToast) App.showToast(msg, kind || 'info');
    }

    async function send() {
        const c = conf();
        if (!linked(c)) {
            toast('Not linked yet: open GUI Studio → Live and link with /kcore link (the same link sends the HUD)', 'error');
            return;
        }
        if (!window.App || !App.elements || !App.elements.length) { toast('Add at least one element first!', 'error'); return; }
        if (typeof validateElements === 'function' && !validateElements()) return;
        const where = c.server || normUrl(c.url);
        const ok = window.kzConfirm
            ? await window.kzConfirm(`Send this HUD to ${where}?\n\nKaizerCore's hud/hud.yml is replaced (the old one is backed up in plugins/KaizerCore/backups) and reloaded. Bedrock players get the new HUD pack when they rejoin.`, { okText: 'Send HUD' })
            : true;
        if (!ok) return;
        const btn = document.getElementById('btn-live-hud');
        if (btn) btn.classList.add('busy');
        try {
            const data = window.KZCode ? KZCode.fullData() : { elements: App.elements, namespace: App.getNamespace ? App.getNamespace() : '' };
            data.hudChannel = 'title';
            const T = window.__TAURI__;
            if (!(T && T.core)) throw new Error('Sending the HUD needs the desktop app');
            toast('Building the HUD pack…', 'info');
            const b = await T.core.invoke('hud_live_bundle', { data });
            toast('Sending to the server…', 'info');
            const r = await request(c, 'POST', '/api/hud/publish', { namespace: b.namespace, mcpack: b.mcpack, configYml: b.configYml });
            if (!r.json.ok) throw new Error(r.json.message || `HTTP ${r.status}`);
            const j = r.json;
            const parts = ['HUD sent'];
            if (j.config) parts.push(j.config);
            if (j.bedrock) parts.push(j.bedrock);
            toast(parts.join(' · '), 'success');
        } catch (err) {
            toast('Live HUD: ' + err.message, 'error');
        } finally {
            if (btn) btn.classList.remove('busy');
        }
    }

    function init() {
        const exportBtn = document.getElementById('btn-export');
        if (!exportBtn || document.getElementById('btn-live-hud')) return;
        const b = document.createElement('button');
        b.id = 'btn-live-hud';
        b.className = 'ghost-btn';
        b.title = 'KaizerLive Sync: send this HUD to the linked server';
        b.innerHTML = '<span class="hud-live-dot"></span><span>Live</span>';
        b.addEventListener('click', send);
        exportBtn.parentNode.insertBefore(b, exportBtn);
        const dot = b.querySelector('.hud-live-dot');
        const paint = () => { dot.classList.toggle('on', linked(conf())); };
        paint();
        window.addEventListener('focus', paint);
        window.addEventListener('storage', paint);
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();

    window.HudLive = { send };
})();
