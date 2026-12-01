/* ========================================
   Shared Geyser server platform selector (HUD Studio + GUI Studio)
   Both workspaces read/write the same localStorage key so the user only picks
   their Geyser server type once, and both exports place their Bedrock .mcpack
   in the exact folder matching that server.
   Keep platform IDs and dirs in sync with src-tauri/src/export.rs (geyser_packs_dir).
   ======================================== */
(function () {
    'use strict';

    const STORAGE_KEY = 'kz_geyser_platform';
    const DEFAULT_ID = 'spigot';

    const LIST = [
        {
            id: 'spigot',
            label: 'Spigot / Paper / Purpur / Folia',
            dir: 'plugins/Geyser-Spigot/packs',
            hint: "Drag this zip's plugins/ folder straight onto your server's plugins/ folder."
        },
        {
            id: 'velocity',
            label: 'Velocity (proxy)',
            dir: 'plugins/geyser-velocity/packs',
            hint: 'Copy plugins/geyser-velocity/ onto your Velocity proxy, and plugins/KaizerCore/ onto the backend server.'
        },
        {
            id: 'bungeecord',
            label: 'BungeeCord / Waterfall (proxy)',
            dir: 'plugins/Geyser-BungeeCord/packs',
            hint: 'Copy plugins/Geyser-BungeeCord/ onto your BungeeCord/Waterfall proxy, and plugins/KaizerCore/ onto the backend server.'
        },
        {
            id: 'standalone',
            label: 'Geyser Standalone',
            dir: 'packs',
            hint: 'Copy packs/ into your Geyser Standalone folder, and plugins/KaizerCore/ onto the backend server.'
        },
        {
            id: 'fabric',
            label: 'Fabric',
            dir: 'config/Geyser-Fabric/packs',
            hint: 'Copy config/Geyser-Fabric/ into your Fabric server folder, and plugins/KaizerCore/ onto your Paper/Spigot backend if used.'
        },
        {
            id: 'neoforge',
            label: 'NeoForge',
            dir: 'config/Geyser-NeoForge/packs',
            hint: 'Copy config/Geyser-NeoForge/ into your NeoForge server folder, and plugins/KaizerCore/ onto your Paper/Spigot backend if used.'
        },
        {
            id: 'viaproxy',
            label: 'ViaProxy',
            dir: 'plugins/Geyser-ViaProxy/packs',
            hint: 'Copy plugins/Geyser-ViaProxy/ into your ViaProxy folder, and plugins/KaizerCore/ onto the backend server.'
        }
    ];

    const BY_ID = Object.fromEntries(LIST.map((p) => [p.id, p]));

    function normalize(id) {
        const key = String(id || '').trim().toLowerCase();
        return BY_ID[key] ? key : DEFAULT_ID;
    }

    function get(id) {
        return BY_ID[normalize(id)];
    }

    function read() {
        try {
            return normalize(localStorage.getItem(STORAGE_KEY));
        } catch (e) {
            return DEFAULT_ID;
        }
    }

    function write(id) {
        const clean = normalize(id);
        try {
            localStorage.setItem(STORAGE_KEY, clean);
        } catch (e) { /* private mode */ }
        return clean;
    }

    function packPath(id, fileName) {
        const p = get(id);
        return `${p.dir}/${fileName}`;
    }

    function esc(s) {
        return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
    }

    function optionsHtml(selectedId) {
        const cur = normalize(selectedId);
        return LIST.map((p) =>
            `<option value="${esc(p.id)}"${p.id === cur ? ' selected' : ''}>${esc(p.label)} — ${esc(p.dir)}/</option>`
        ).join('');
    }

    const api = { STORAGE_KEY, DEFAULT_ID, LIST, BY_ID, normalize, get, read, write, packPath, optionsHtml };
    if (typeof window !== 'undefined') window.GeyserPlatforms = api;
    if (typeof module !== 'undefined' && module.exports) module.exports = api;
})();
