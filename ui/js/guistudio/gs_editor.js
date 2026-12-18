/* ========================================
   GUI Studio — editor (canvas, selection, properties, layers, menu pages)
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const M = GS.Model;
    const $ = (s, r) => (r || document).querySelector(s);
    const $$ = (s, r) => Array.from((r || document).querySelectorAll(s));
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

    /* roulette rewards: rarity presets [label, colour] (the colours the default rewards use) */
    const REWARD_RARITIES = [
        ['Common', '#9ca3af'], ['Uncommon', '#22c55e'], ['Rare', '#3b82f6'],
        ['Epic', '#a855f7'], ['Legendary', '#f59e0b'], ['Mythic', '#ef4444']
    ];

    /** "minecraft:iron_ingot" / "iron_ingot" -> "iron_ingot"; null for custom (namespaced) items */
    function vanillaItem(id) {
        const m = /^(?:minecraft:)?([a-z0-9_]+)$/.exec(String(id || '').trim().toLowerCase());
        return m ? m[1] : null;
    }

    function prettyItemName(id) {
        const raw = String(id || '').trim().replace(/^[a-z0-9_.-]+:/i, '');
        return raw ? raw.split(/[_\s]+/).filter(Boolean).map(w => w[0].toUpperCase() + w.slice(1)).join(' ') : '';
    }

    /** the reward's "console:give %player_name% <item> <amount>" line, if it has one */
    function parseRewardGive(rw) {
        const list = (rw && rw.actions) || [];
        for (let i = 0; i < list.length; i++) {
            const m = /^console:give %player_name% (\S+)(?: (\d+))?\s*$/i.exec(list[i]);
            if (m) return { line: i, item: m[1], amount: Math.max(1, parseInt(m[2] || '1', 10)) };
        }
        return null;
    }

    function newRewardId(list) {
        const used = new Set((list || []).map(r => r.id));
        let n = (list || []).length + 1;
        while (used.has('r' + n)) n++;
        return 'r' + n;
    }

    /* Minecraft & colour codes → HTML for the canvas preview */
    const MC_COLORS = { 0: '#000000', 1: '#0000AA', 2: '#00AA00', 3: '#00AAAA', 4: '#AA0000', 5: '#AA00AA', 6: '#FFAA00', 7: '#AAAAAA', 8: '#555555', 9: '#5555FF', a: '#55FF55', b: '#55FFFF', c: '#FF5555', d: '#FF55FF', e: '#FFFF55', f: '#FFFFFF' };
    function mcToHtml(text, baseColor) {
        let out = '', runOpen = '', color = baseColor, bold = false, italic = false, under = false, strike = false;
        const s = String(text || '');
        for (let i = 0; i < s.length; i++) {
            const ch = s[i];
            if ((ch === '&' || ch === '§') && i + 1 < s.length) {
                const c = s[i + 1].toLowerCase();
                if (c === '#' && /^[0-9a-f]{6}$/i.test(s.substr(i + 2, 6))) { color = '#' + s.substr(i + 2, 6); i += 7; continue; }
                if (MC_COLORS[c]) { color = MC_COLORS[c]; bold = italic = under = strike = false; i++; continue; }
                if (c === 'l') { bold = true; i++; continue; }
                if (c === 'o') { italic = true; i++; continue; }
                if (c === 'n') { under = true; i++; continue; }
                if (c === 'm') { strike = true; i++; continue; }
                if (c === 'r') { color = baseColor; bold = italic = under = strike = false; i++; continue; }
                if (c === 'k') { i++; continue; }
            }
            const deco = [under && 'underline', strike && 'line-through'].filter(Boolean).join(' ');
            // Thai has no Minecraftia glyphs: it gets its own font, lifted to Minecraftia's baseline (see .gs-text-inner .th)
            const cls = /[\u0E00-\u0E7F]/.test(ch) ? ' class="th"' : '';
            const open = `<span${cls} style="color:${color};${bold ? 'font-weight:bold;' : ''}${italic ? 'font-style:italic;' : ''}${deco ? 'text-decoration:' + deco + ';' : ''}">`;
            // one span per run of same-styled characters, so Thai vowel and tone marks stay with their letter
            if (open === runOpen) out += esc(ch);
            else { out += (runOpen ? '</span>' : '') + open + esc(ch); runOpen = open; }
        }
        return out + (runOpen ? '</span>' : '');
    }
    /* Placeholders shown with example values on the canvas */
    /** Is this id a ModelEngine / BetterModel 3D model (not an item)? */
    function isModelId(id) {
        const meta = GS.CustomAssets && GS.CustomAssets.findItem(id);
        if (meta) return meta.kind === 'custom_model' || meta.provider === 'modelengine' || meta.provider === 'bettermodel';
        return /^(meg|modelengine|bm|bettermodel):/i.test(String(id || '').trim());
    }
    /** "minecraft:diamond_sword" → "Diamond Sword" */
    function itemName(id) {
        const s = String(id || '');
        const slot = GS.Items && GS.Items.SLOTS.find(x => x[0] === s.toLowerCase());
        if (slot) return slot[1];
        return s.replace(/^.*:/, '').split('_').filter(Boolean).map(w => w[0].toUpperCase() + w.slice(1)).join(' ') || 'Item';
    }

    function samplePapi(t) {
        return String(t || '').replace(/%player_name%/g, 'Steve').replace(/%vault_eco_balance(_formatted)?%/g, '1,250')
            .replace(/%player_level%/g, '12').replace(/%player_health(_rounded)?%/g, '20').replace(/%player_max_health_rounded%/g, '120')
            .replace(/%player_armor%/g, '18').replace(/%server_online%/g, '42').replace(/%server_max_players%/g, '100')
            .replace(/%player_food_level%/g, '18').replace(/%statistic_player_kills%/g, '37').replace(/%statistic_mob_kills%/g, '1,017')
            .replace(/%statistic_deaths%/g, '5').replace(/%statistic_hours_played%/g, '48')
            .replace(/%vault_rank%/g, 'VIP').replace(/%player_ping%/g, '32').replace(/%bungee_[a-z]+%/g, '24')
            .replace(/%playerpoints_points%/g, '2,450').replace(/%gems%/g, '180').replace(/%coinsengine_balance_[a-z0-9_]+%/g, '180')
            .replace(/%mmocore_class%/g, 'Blade Master').replace(/%mmocore_level%/g, '60')
            .replace(/%mmocore_skill_points%/g, '4').replace(/%mmocore_attribute_points%/g, '12')
            .replace(/%mmocore_mana%/g, '120').replace(/%mmocore_max_mana%/g, '120')
            .replace(/%auraskills_power%/g, '145').replace(/%luckperms_primary_group_name%/g, 'VIP').replace(/%luckperms_prefix%/g, '[VIP]')
            // leaderboards (ajLeaderboards): sample names / values so the layout reads like in game
            .replace(/%ajlb_lb_[a-z_]+?_(\d+)_[a-z]+_name%/g, (m, n) => ['Notch', 'Alex', 'Kaizer', 'Mochi', 'Boba', 'Taro', 'Kiwi'][(n - 1) % 7])
            .replace(/%ajlb_lb_[a-z_]+?_(\d+)_[a-z]+_value%/g, (m, n) => String(Math.max(40, 980 - n * 115))).replace(/%ajlb_position_[a-z_]+%/g, '24');
    }

    /**
     * GIF → frames with the browser's ImageDecoder (WebView2 / Chromium): every frame comes out
     * whole (disposal applied). Returns null when the decoder is not available.
     */
    async function decodeGif(file) {
        if (typeof window.ImageDecoder !== 'function') {
            GS.toast('This WebView cannot split GIFs — export the frames as PNG files and add those instead', 'error');
            return null;
        }
        const dec = new window.ImageDecoder({ data: await file.arrayBuffer(), type: 'image/gif' });
        await dec.tracks.ready;
        const n = Math.min(64, dec.tracks.selectedTrack ? dec.tracks.selectedTrack.frameCount : 1);
        const frames = [];
        let total = 0;
        const base = file.name.replace(/\.gif$/i, '');
        for (let i = 0; i < n; i++) {
            const { image } = await dec.decode({ frameIndex: i });
            const c = document.createElement('canvas');
            c.width = image.displayWidth; c.height = image.displayHeight;
            c.getContext('2d').drawImage(image, 0, 0);
            total += image.duration || 100000;
            frames.push({ name: `${base}_${i + 1}.png`, data: c.toDataURL('image/png'), w: c.width, h: c.height });
            image.close();
        }
        dec.close();
        const avgMs = total / Math.max(1, n) / 1000;
        return { frames, fps: Math.max(1, Math.min(20, Math.round(1000 / Math.max(50, avgMs)))) };
    }

    const Editor = {
        project: null,
        history: new M.History(120),
        menuIndex: 0,
        selected: null,          // element id
        zoom: 2,
        snap: false,
        propTab: 'general',
        previewMode: false,
        previewHistory: [],
        previewVars: {},
        previewScroll: {},
        previewSpins: {},
        platform: 'java',
        simMonitor: '1080p',
        simScale: 'auto',
        showMouseFold: (() => { try { return localStorage.getItem('kz_gs_mouse_fold') !== '0'; } catch (err) { return true; } })(),
        clipboard: null,
        onChange: null,          // set by shell: marks the document dirty

        init(project) {
            this.project = M.normalize(project || M.newProject());
            this.history.clear();
            this.menuIndex = 0;
            this.selected = null;
            this.previewVars = {};
            if (GS.CustomAssets && !this._caHooked) {
                this._caHooked = true;
                GS.CustomAssets.onUpdate(() => {
                    if (this._caTimer) return;
                    this._caTimer = setTimeout(() => { this._caTimer = 0; this.renderCanvas(); }, 80);
                });
                GS.CustomAssets.ensureLoaded();
            }
            this.bindCanvas();
            this.renderAll();
            requestAnimationFrame(() => this.zoomFit());
        },

        load(project) {
            this.project = M.normalize(project);
            this.history.clear();
            this.menuIndex = 0;
            this.selected = null;
            this.previewVars = {};
            this.renderAll();
            this.zoomFit();
        },

        isToggleOn(e) {
            if (!e || !(e.toggleVar || e.togglePapi)) return true;
            if (this.previewMode && e.toggleVar && this.previewVars && (e.toggleVar in this.previewVars)) {
                const v = String(this.previewVars[e.toggleVar]).trim().toLowerCase();
                return v !== 'false' && v !== '0' && v !== 'off';
            }
            if (this.previewMode && e.togglePapi) {
                const res = this.resolvePreviewVars(e.togglePapi).trim();
                if (res && res !== e.togglePapi) {
                    if (e.toggleOnValue) return res.toLowerCase() === String(e.toggleOnValue).trim().toLowerCase();
                    return /^(true|yes|on|enabled|1)$/i.test(res) || (Number.isFinite(Number(res)) && Number(res) > 0);
                }
            }
            return e.toggleDefault !== false;
        },

        /* ───────────── preview: PAPI test values ───────────── */

        /** project.previewPapi: { "%vault_rank%": "VIP", "perm:kaizer.vip": "false" } — test values for Preview */
        previewTestValues() {
            if (!this.project.previewPapi || typeof this.project.previewPapi !== 'object') this.project.previewPapi = {};
            return this.project.previewPapi;
        },

        /** a placeholder text as Preview sees it: test values first, then the built-in sample values */
        resolvePreviewPapi(text) {
            const tv = this.previewTestValues();
            const s = String(text == null ? '' : text).replace(/%[^%\s]+%/g, tok => (tok in tv ? String(tv[tok]) : tok));
            return this.resolvePreviewVars(s);
        },

        /** shown in Preview: not hidden, and its (and its group's) PAPI conditions pass with the test values */
        shownInPreview(e) {
            if (!e || e.hidden) return false;
            if (!this.previewMode) return true;
            let vis = M.effectiveVisibility(this.menu(), e);
            if (!vis.length) return true;
            // a copy of a repeated group: {i} in the group's conditions is its number
            const g = M.groupOf(this.menu(), e);
            if (g && g.repeat && JSON.stringify(vis).includes('{i')) {
                const i = e._i != null ? e._i : M.normRepeat(g.repeat).start, i0 = e._i0 != null ? e._i0 : 0;
                vis = JSON.parse(JSON.stringify(vis).replace(/\{i\}/g, String(i)).replace(/\{i0\}/g, String(i0)));
            }
            const tv = this.previewTestValues();
            return M.evalConditions(vis, t => this.resolvePreviewPapi(t), node => tv['perm:' + node] !== 'false');
        },

        /** placeholders and permission nodes the page's conditions use */
        previewConditionInputs(m) {
            const papi = new Set(), perms = new Set();
            const add = (list) => (list || []).forEach(c => {
                if (!c || !String(c.papi || '').trim()) return;
                if (/^perm(ission)?$/i.test(c.op || '')) { perms.add(String(c.papi).trim()); return; }
                [c.papi, c.value].forEach(t => String(t || '').replace(/%[^%\s]+%/g, tok => { papi.add(tok); return tok; }));
            });
            m.elements.forEach(e => add(e.visibility));
            (m.groups || []).forEach(g => add(g.visibility));
            return { papi: [...papi].sort(), perms: [...perms].sort() };
        },

        previewValuesHtml() {
            const m = this.menu();
            const { papi, perms } = this.previewConditionInputs(m);
            const tv = this.previewTestValues();
            const hidden = m.elements.filter(e => !e.hidden && !this.shownInPreview(e));
            let h = `<div class="gs-prop-title"><svg><use href="#g-play"/></svg>Preview · test values</div>`;
            h += `<div class="gs-section"><div class="gs-hint">Elements with PAPI Visibility show here the way they would for a player with these values. Empty = the sample value.</div>`;
            if (!papi.length && !perms.length) h += `<div class="gs-hint">This page has no PAPI conditions.</div>`;
            if (GS.Live && GS.Live.linked() && (papi.length || perms.length)) {
                const players = this.livePlayers || [];
                h += `<div class="gs-section gs-live-values"><div class="gs-sec-head">Real values from the server</div>
                    <div class="gs-rw-itemrow" style="grid-template-columns:1fr auto">
                      ${players.length ? this.field('Player', 'livevals.player', this.livePlayer || players[0], { type: 'select', options: players.map(n => [n, n]) }) : '<div class="gs-hint">Load the online players first.</div>'}
                      <button class="ghost-btn small" data-action="${players.length ? 'live-values' : 'live-players'}">${players.length ? 'Use their values' : 'Online players'}</button>
                    </div>
                    <div class="gs-hint">Fills the test values with what this player has now (PlaceholderAPI and permissions), via Live Sync.</div></div>`;
            }
            papi.forEach(tok => {
                const sample = this.resolvePreviewVars(tok);
                h += this.field(tok, `ppapi.${tok}`, tok in tv ? tv[tok] : '', { placeholder: sample === tok ? '(no sample value)' : sample });
            });
            perms.forEach(node => {
                h += this.field(`Has permission ${esc(node)}`, `pperm.${node}`, tv['perm:' + node] !== 'false', { type: 'checkbox' });
            });
            h += `</div>`;
            h += `<div class="gs-section"><div class="gs-sec-head">Hidden by conditions (${hidden.length})</div>${hidden.length
                ? hidden.map(e => `<div class="gs-hint">• ${esc(e.name || e.id)}</div>`).join('')
                : '<div class="gs-hint">Every element shows.</div>'}
                ${Object.keys(tv).length ? '<button class="ghost-btn small" data-action="preview-values-reset">Clear test values</button>' : ''}</div>`;
            return h;
        },

        resolvePreviewVars(text, varsOverride) {
            let s = samplePapi(text);
            // cooldowns / usage limits: Preview shows them ready
            if (s.includes(':')) {
                s = s.replace(/\{(cooldown|ready|uses):([A-Za-z0-9_.-]+)\}/g, (full, what, key) => {
                    if (what === 'cooldown') return '';
                    if (what === 'ready') return 'true';
                    const g = (this.project.menus || []).flatMap(mm => mm.elements).flatMap(el => el.actions || [])
                        .map(a => /^limit:\s*(\d+)[^@|]*@\s*([A-Za-z0-9_.-]+)/i.exec(String(a))).find(mm => mm && mm[2] === key);
                    return g ? g[1] : '';
                });
            }
            if (!s.includes('{')) return s;
            if (!/\{(?!bar:|countdown:)[^{}]+\}/.test(s)) return M.applyTextTokens(s);
            const vars = Object.create(null);
            Object.assign(vars, (this.menu() && this.menu().vars) || {});
            (this.project && this.project.menus || []).forEach(mm => {
                Object.entries(mm.vars || {}).forEach(([k, v]) => { if (!(k in vars)) vars[k] = String(v); });
                (mm.elements || []).forEach(el => {
                    if (el.type === 'input' && el.varName && !(el.varName in vars)) {
                        vars[el.varName] = el.defaultValue == null ? '1' : String(el.defaultValue);
                    }
                    if (el.type === 'control' && el.varName && !(el.varName in vars)) {
                        vars[el.varName] = GS.Controls ? GS.Controls.resolveValue(el) : String(el.defaultValue || '');
                    }
                    if (el.type === 'button' && el.toggleVar && !(el.toggleVar in vars)) {
                        const on = el.toggleDefault !== false;
                        vars[el.toggleVar] = on ? 'true' : 'false';
                        vars[el.toggleVar + '_state'] = on ? 'ON' : 'OFF';
                    }
                });
            });
            Object.entries(this.previewVars || {}).forEach(([k, v]) => { vars[k] = String(v); });
            if (varsOverride) Object.entries(varsOverride).forEach(([k, v]) => { vars[k] = String(v); });
            const fmtNum = (n) => Number.isInteger(n) ? String(n) : String(Math.round(n * 100) / 100);
            const lookup = (tok) => {
                if (tok in vars) return vars[tok];
                if (/^-?\d+(\.\d+)?$/.test(tok)) return tok;
                return null;
            };
            for (let pass = 0; pass < 2; pass++) {
                s = s.replace(/\{([^{}]+)\}/g, (full, expr) => {
                    const t = expr.trim();
                    const direct = lookup(t);
                    if (direct != null) return direct;
                    const m = /^([A-Za-z0-9_.\-]+)\s*([+\-*/])\s*([A-Za-z0-9_.\-]+)$/.exec(t);
                    if (m) {
                        const la = lookup(m[1]), lb = lookup(m[3]);
                        if (la != null && lb != null) {
                            const a = Number(la), b = Number(lb);
                            if (Number.isFinite(a) && Number.isFinite(b)) {
                                if (m[2] === '+') return fmtNum(a + b);
                                if (m[2] === '-') return fmtNum(a - b);
                                if (m[2] === '*') return fmtNum(a * b);
                                if (m[2] === '/') return b === 0 ? '0' : fmtNum(a / b);
                            }
                        }
                    }
                    return full;
                });
            }
            return M.applyTextTokens(s);
        },

        menu() { return this.project.menus[Math.min(this.menuIndex, this.project.menus.length - 1)]; },
        element(id) { return this.menu().elements.find(e => e.id === (id || this.selected)) || null; },

        /* ───────────── selection (one or many, like the HUD editor) ─────────────
           `selected` = the main element (its properties are shown); `multi` = every selected id.
           Code that sets `selected` alone (to an id outside `multi`) makes it a single selection again. */
        selIds() {
            if (!this.selected) return [];
            const ids = this.menu().elements.map(e => e.id);
            if (this.multi && this.multi.length > 1 && this.multi.includes(this.selected)) return this.multi.filter(id => ids.includes(id));
            return ids.includes(this.selected) ? [this.selected] : [];
        },
        /** selected elements, bottom layer first */
        selElements() { const ids = this.selIds(); return this.menu().elements.filter(e => ids.includes(e.id)); },
        isSel(id) { return this.selIds().includes(id); },
        isMulti() { return this.selIds().length > 1; },
        setSel(ids, primary) {
            ids = [...new Set(ids)];
            this.multi = ids;
            this.selected = ids.length ? (primary && ids.includes(primary) ? primary : ids[ids.length - 1]) : null;
            this.propsMode = null;
            this.activeGroup = null;
        },
        toggleSel(id) {
            const ids = this.selIds();
            if (ids.includes(id)) this.setSel(ids.filter(x => x !== id), this.selected === id ? null : this.selected);
            else this.setSel(ids.concat(id), id);
        },
        selectAll() {
            this.setSel(this.menu().elements.filter(e => !e.hidden).map(e => e.id));
            this.renderAll();
        },
        /** bounding box of the selection */
        selBounds() {
            const els = this.selElements();
            if (!els.length) return null;
            const x = Math.min(...els.map(e => e.x)), y = Math.min(...els.map(e => e.y));
            const r = Math.max(...els.map(e => e.x + e.w)), b = Math.max(...els.map(e => e.y + e.h));
            return { x, y, w: r - x, h: b - y };
        },

        /** call BEFORE changing the project */
        checkpoint() { this.history.push(this.project); },
        changed() {
            if (this.project) {
                M.syncComponents(this.project, this.menu());
                this.project.menus.forEach(m => M.pruneGroups(m));
                this.redrawPanels();
            }
            if (this.onChange) this.onChange();
            this.renderAll();
        },

        undo() { if (this.history.undo(this.project)) { this.fixSelection(); this.changed(); } },
        redo() { if (this.history.redo(this.project)) { this.fixSelection(); this.changed(); } },
        fixSelection() {
            if (this.menuIndex >= this.project.menus.length) this.menuIndex = this.project.menus.length - 1;
            if (this.selected && !this.element()) this.selected = null;
            if (this.multi) this.multi = this.multi.filter(id => this.element(id));
        },

        /* ───────────── rendering ───────────── */

        renderAll() {
            this.renderPages();
            this.renderCanvas();
            this.renderLayers();
            this.renderProps();
            this.renderStatus();
            const ns = $('#gs-namespace');
            if (ns && document.activeElement !== ns) ns.value = this.project.namespace;
        },

        imageUrl(id) {
            const im = id && this.project.images[id];
            return im ? im.data : null;
        },

        scrollOffset(areaId) {
            const o = (this.previewScroll && this.previewScroll[areaId]) || null;
            return o ? { x: Number(o.x) || 0, y: Number(o.y) || 0 } : { x: 0, y: 0 };
        },
        scrollAreaOf(e) {
            if (!e || !e.scrollGroup) return null;
            return this.menu().elements.find(a => a.id === e.scrollGroup && a.type === 'scroll_area' && !a.hidden) || null;
        },
        effectivePos(e) {
            const area = this.scrollAreaOf(e);
            if (!area) return { x: e.x, y: e.y, area: null };
            const off = this.scrollOffset(area.id);
            return { x: e.x - off.x, y: e.y - off.y, area, off };
        },
        fitRouletteFrame(e) {
            if (!e || e.type !== 'roulette') return;
            const m = this.menu();
            const style = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(e.spinStyle) ? e.spinStyle : 'csgo';
            const slot = Math.max(16, M.int(e.slotSize, 44));
            const gap = Math.max(0, M.int(e.slotGap, 6));
            const reels = M.clamp(M.int(e.reels, 3), 1, 5);
            const cards = M.clamp(M.int(e.cardCount, 5), 3, 9);
            let targetW, targetH;
            if (style === 'slot_v') {
                targetW = reels * slot + (reels - 1) * gap + 20;
                targetH = slot * 3 + gap * 2 + 16;
            } else if (style === 'flash' || style === 'flip') {
                const rows = cards >= 6 ? 2 : 1;
                const cols = Math.ceil(cards / rows);
                targetW = cols * slot + (cols - 1) * gap + 24;
                targetH = rows * slot + (rows - 1) * gap + 24;
            } else {
                targetW = slot * 5 + gap * 4 + 16;
                targetH = slot + 14;
            }
            const maxW = Math.max(48, m.width - 12);
            const maxH = Math.max(36, m.height - 12);
            const w = M.clamp(Math.round(targetW), 48, maxW);
            const h = M.clamp(Math.round(targetH), 36, maxH);
            const cx = e.x + e.w / 2;
            const cy = e.y + e.h / 2;
            e.w = w;
            e.h = h;
            e.x = M.clamp(Math.round(cx - w / 2), 0, Math.max(0, m.width - w));
            e.y = M.clamp(Math.round(cy - h / 2), 0, Math.max(0, m.height - h));
        },
        rouletteGridLayout(e, count, slotW, gap) {
            const rows = count >= 6 ? 2 : 1;
            const colsTop = Math.ceil(count / rows);
            const availW = Math.max(24, e.w - 16);
            const availH = Math.max(24, e.h - 14);
            const maxCardW = Math.floor((availW - (colsTop - 1) * gap) / colsTop);
            const maxCardH = Math.floor((availH - (rows - 1) * gap) / rows);
            const size = Math.max(14, Math.min(slotW, maxCardW, maxCardH));
            const totalH = rows * size + (rows - 1) * gap;
            const startY = (e.h - totalH) * 0.5;
            const boxes = [];
            for (let idx = 0; idx < count; idx++) {
                const row = idx < colsTop ? 0 : 1;
                const rowCols = row === 0 ? colsTop : (count - colsTop);
                const col = row === 0 ? idx : (idx - colsTop);
                const rowW = rowCols * size + (rowCols - 1) * gap;
                const startX = (e.w - rowW) * 0.5;
                boxes.push({
                    x: Math.round(startX + col * (size + gap)),
                    y: Math.round(startY + row * (size + gap)),
                    size
                });
            }
            return boxes;
        },
        renderRoulette(d, e) {
            d.innerHTML = '';
            d.style.background = e.bgColor || '#0d111a';
            d.style.border = `1px solid ${e.borderColor || '#e5a43a'}`;
            const rewards = Array.isArray(e.rewards) && e.rewards.length ? e.rewards : [{ name: 'Prize', item: 'minecraft:diamond', color: '#3b82f6' }];
            const style = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(e.spinStyle) ? e.spinStyle : 'csgo';
            const slotW = Math.max(16, M.int(e.slotSize, 44));
            const gap = Math.max(0, M.int(e.slotGap, 6));
            const step = slotW + gap;
            const reels = M.clamp(M.int(e.reels, 3), 1, 5);
            const cardCount = M.clamp(M.int(e.cardCount, 5), 3, 9);
            const track = document.createElement('div');
            track.className = 'gs-roulette-track';
            const spinState = this.previewMode && this.previewSpins && this.previewSpins[e.id];
            const makeCardDom = (rw) => {
                const card = document.createElement('div');
                card.className = 'gs-roulette-card';
                card.innerHTML = `<i style="background:${esc(rw.color || '#3b82f6')}"></i>`;
                const u = GS.Items && GS.Items.url(rw.item);
                if (u) {
                    const im = document.createElement('img');
                    im.src = u;
                    card.appendChild(im);
                }
                const sp = document.createElement('span');
                sp.textContent = String(rw.name || rw.item || '').replace(/^minecraft:/, '');
                card.appendChild(sp);
                return card;
            };
            const makeMysteryCardDom = () => {
                const card = document.createElement('div');
                card.className = 'gs-roulette-card mystery';
                card.innerHTML = `<i style="background:${esc(e.borderColor || '#e5a43a')}"></i><div class="gs-roulette-q">?</div>`;
                return card;
            };

            if (style === 'flash') {
                const boxes = this.rouletteGridLayout(e, cardCount, slotW, gap);
                const board = (spinState && Array.isArray(spinState.board) && spinState.board.length === cardCount)
                    ? spinState.board
                    : Array.from({ length: cardCount }, (_, i) => rewards[i % rewards.length]);
                boxes.forEach((b, idx) => {
                    const card = makeCardDom(board[idx]);
                    const lit = spinState ? (spinState.litIdx === idx) : (idx === 0);
                    if (spinState) card.classList.add(lit ? 'lit' : 'dim');
                    Object.assign(card.style, {
                        left: b.x + 'px',
                        top: b.y + 'px',
                        width: b.size + 'px',
                        height: b.size + 'px',
                        transform: lit ? 'scale(1.08)' : (spinState ? 'scale(0.95)' : 'scale(1)')
                    });
                    track.appendChild(card);
                });
                d.appendChild(track);
            } else if (style === 'flip') {
                const boxes = this.rouletteGridLayout(e, cardCount, slotW, gap);
                boxes.forEach((b, idx) => {
                    const cState = spinState && spinState.cards && spinState.cards[idx];
                    const revealed = !!(cState && cState.revealed);
                    const rw = (cState && cState.rw) || rewards[idx % rewards.length];
                    const card = revealed ? makeCardDom(rw) : makeMysteryCardDom();
                    const sx = cState && cState.scaleX != null ? cState.scaleX : 1;
                    const lit = !!(cState && cState.lit);
                    const dim = !!(cState && cState.dim);
                    if (lit) card.classList.add('lit');
                    else if (dim) card.classList.add('dim');
                    const sy = (lit && revealed) ? 1.08 : 1;
                    const scaleXVal = (lit && revealed) ? sx * 1.08 : sx;
                    Object.assign(card.style, {
                        left: b.x + 'px',
                        top: b.y + 'px',
                        width: b.size + 'px',
                        height: b.size + 'px',
                        transform: `scale(${scaleXVal.toFixed(3)}, ${sy.toFixed(3)})`
                    });
                    track.appendChild(card);
                });
                d.appendChild(track);
            } else if (style === 'slot_v') {
                const availW = Math.max(20, e.w - 12 - (reels - 1) * gap);
                const colW = availW / reels;
                const cardW = Math.max(14, Math.min(slotW, Math.floor(colW)));
                const cardH = Math.max(14, Math.min(slotW, Math.floor((e.h - 8) * 0.52)));
                const stepV = cardH + gap;
                const totalW = reels * cardW + (reels - 1) * gap;
                const startX = (e.w - totalW) * 0.5;
                const baseOffY = (e.h - cardH) * 0.5 - 2 * stepV;
                for (let r = 0; r < reels; r++) {
                    const lx = Math.round(startX + r * (cardW + gap));
                    if (r > 0) {
                        const sep = document.createElement('div');
                        sep.className = 'gs-roulette-reel-sep';
                        sep.style.left = Math.round(lx - gap * 0.5) + 'px';
                        d.appendChild(sep);
                    }
                    const strip = (spinState && spinState.reelStrips && spinState.reelStrips[r])
                        || Array.from({ length: 24 }, (_, idx) => rewards[(idx + r) % rewards.length]);
                    const ty = (spinState && spinState.reelOffsets && spinState.reelOffsets[r] != null)
                        ? spinState.reelOffsets[r]
                        : baseOffY;
                    strip.forEach((rw, idx) => {
                        const cy = idx * stepV + ty;
                        if (cy + cardH < -24 || cy > e.h + 24) return;
                        const card = makeCardDom(rw);
                        Object.assign(card.style, { left: lx + 'px', top: cy.toFixed(2) + 'px', width: cardW + 'px', height: cardH + 'px' });
                        track.appendChild(card);
                    });
                }
                d.appendChild(track);
                const needle = document.createElement('div');
                needle.className = 'gs-roulette-needle horiz';
                needle.style.background = e.pointerColor || '#ff4d4f';
                needle.style.color = e.pointerColor || '#ff4d4f';
                d.appendChild(needle);
            } else {
                const strip = (spinState && spinState.strip) || Array.from({ length: 24 }, (_, idx) => rewards[idx % rewards.length]);
                const baseOffset = (e.w - slotW) * 0.5 - 3 * step;
                const tx = spinState ? spinState.offsetPx : baseOffset;
                track.style.transform = `translate3d(${tx.toFixed(2)}px, 0, 0)`;
                const cardH = Math.max(12, Math.min(e.h - 8, slotW));
                strip.forEach((rw, idx) => {
                    const cx = idx * step;
                    if (cx + tx + slotW < -24 || cx + tx > e.w + 24) return;
                    const card = makeCardDom(rw);
                    Object.assign(card.style, {
                        left: cx + 'px',
                        top: Math.round((e.h - cardH) * 0.5) + 'px',
                        width: slotW + 'px',
                        height: cardH + 'px'
                    });
                    track.appendChild(card);
                });
                d.appendChild(track);
                const needle = document.createElement('div');
                needle.className = 'gs-roulette-needle';
                needle.style.background = e.pointerColor || '#ff4d4f';
                needle.style.color = e.pointerColor || '#ff4d4f';
                d.appendChild(needle);
            }
            d.title = `${e.name || 'Crate Roulette'} (${style}) · ${rewards.length} rewards`;
        },
        startPreviewSpin(rouletteId) {
            const m = this.menu();
            const rEl = (rouletteId ? m.elements.find(x => x.id === rouletteId && x.type === 'roulette') : null)
                || m.elements.find(x => x.type === 'roulette' && !x.hidden);
            if (!rEl || !rEl.rewards || !rEl.rewards.length) {
                GS.toast('No crate roulette configured in this menu', 'warn');
                return;
            }
            const style = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(rEl.spinStyle) ? rEl.spinStyle : 'csgo';
            const reels = M.clamp(M.int(rEl.reels, 3), 1, 5);
            const cardCount = M.clamp(M.int(rEl.cardCount, 5), 3, 9);
            const winChance = M.clamp(M.num(rEl.winChance != null ? rEl.winChance : ((style === 'slot_v' && reels >= 2) ? 65 : 100), 100), 1, 100);
            const isWin = winChance >= 100 || (Math.random() * 100 < winChance);

            const totalW = rEl.rewards.reduce((s, r) => s + Math.max(0.01, Number(r.weight) || 1), 0);
            let roll = Math.random() * totalW, winIdx = 0;
            for (let i = 0; i < rEl.rewards.length; i++) {
                roll -= Math.max(0.01, Number(rEl.rewards[i].weight) || 1);
                if (roll <= 0) { winIdx = i; break; }
            }
            const winner = rEl.rewards[winIdx];
            const missCard = { id: 'miss', name: 'MISS!', item: 'minecraft:barrier', color: '#ef4444', weight: 1, actions: [] };
            const outcome = isWin ? winner : missCard;
            const sameRw = (a, b) => !!a && !!b && (a.id === b.id || String(a.item).toLowerCase() === String(b.item).toLowerCase());
            const rarestOf = (excl) => {
                let best = null;
                for (const r of rEl.rewards) {
                    if (excl && sameRw(r, excl)) continue;
                    if (!best || (Number(r.weight) || 10) < (Number(best.weight) || 10)) best = r;
                }
                return best || rEl.rewards[0];
            };
            const pickDiff = (excl) => {
                const list = rEl.rewards.filter(r => !sameRw(r, excl));
                return list.length ? list[Math.floor(Math.random() * list.length)] : missCard;
            };
            const rareBait = rarestOf(outcome);
            const secondBait = rarestOf(rareBait);
            const randRw = () => rEl.rewards[Math.floor(Math.random() * rEl.rewards.length)];
            const spinSec = M.clamp(M.num(rEl.durationSec, 4.2), 1, 60);
            // same as RoulettePart.winSlot: a longer spin runs over a longer tape
            const WIN_SLOT = Math.max(34, Math.min(320, Math.round(spinSec * 8)));
            const STRIP = WIN_SLOT + 8;
            const teaseTail = Math.min(0.28, 2.0 / spinSec);
            const pRun = 1 - teaseTail, pHold = pRun + teaseTail * (0.12 / 0.28);
            const reveal = Math.min(0.5, 2.5 / spinSec);
            const pShuffle = 1 - reveal, pFlip = pShuffle + reveal * 0.44, pBeat = pFlip + reveal * 0.20;

            const edgeDir = Math.random() < 0.5 ? 1 : -1;
            const strip = [];
            for (let i = 0; i < STRIP; i++) {
                if (i === WIN_SLOT) strip.push(outcome);
                else if (style === 'tease' && i === WIN_SLOT + 1) strip.push(rareBait);
                else if (style === 'tease' && i === WIN_SLOT - 1) strip.push(secondBait);
                else if (style !== 'tease' && i === WIN_SLOT + edgeDir) strip.push(rareBait);
                else if (style !== 'tease' && i === WIN_SLOT - edgeDir) strip.push(secondBait);
                else strip.push(randRw());
            }

            const slotW = Math.max(16, M.int(rEl.slotSize, 44));
            const gap = Math.max(0, M.int(rEl.slotGap, 6));
            const step = slotW + gap;
            const slotCardH = Math.max(14, Math.min(slotW, Math.floor((rEl.h - 8) * 0.52)));
            const stepV = slotCardH + gap;
            const startX = (rEl.w - slotW) * 0.5 - 2 * step;
            const jitter = style === 'tease'
                ? (Math.random() - 0.5) * slotW * 0.24
                : edgeDir * (0.28 + Math.random() * 0.16) * slotW;
            const targetX = (rEl.w - slotW) * 0.5 - WIN_SLOT * step + jitter;
            const overshootX = targetX - step * 0.92;
            const startY = (rEl.h - slotCardH) * 0.5 - 2 * stepV;
            const targetY = (rEl.h - slotCardH) * 0.5 - WIN_SLOT * stepV;
            const durMs = spinSec * 1000;
            const t0 = performance.now();

            const reelTargets = Array(reels).fill(winner);
            const slotBait = Math.random() < 0.65 ? rarestOf(null) : winner;
            if (!isWin) {
                if (reels >= 2) {
                    if (Math.random() < 0.75) {
                        for (let r = 0; r < reels - 1; r++) reelTargets[r] = slotBait;
                        reelTargets[reels - 1] = pickDiff(slotBait);
                    } else {
                        for (let r = 0; r < reels; r++) reelTargets[r] = randRw();
                        if (reelTargets.every(x => sameRw(x, reelTargets[0]))) {
                            reelTargets[reels - 1] = pickDiff(reelTargets[0]);
                        }
                    }
                } else {
                    reelTargets[0] = missCard;
                }
            }
            const reelStrips = Array.from({ length: reels }, (_, r) => {
                const target = reelTargets[r];
                const neighbor = (!isWin && r === reels - 1 && reels >= 2) ? slotBait : rarestOf(target);
                const nSlot = Math.random() < 0.5 ? WIN_SLOT - 1 : WIN_SLOT + 1;
                return Array.from({ length: STRIP }, (_, i) => (i === WIN_SLOT ? target : (i === nSlot ? neighbor : randRw())));
            });
            const reelEndPs = Array.from({ length: reels }, (_, r) =>
                reels === 1 ? 1 : (0.38 + 0.62 * Math.pow(r / (reels - 1), 1.35))
            );

            const pickSlot = Math.floor(Math.random() * cardCount);
            const baitSlot = (pickSlot - 1 + cardCount) % cardCount;
            const flashHops = Math.max(20, Math.round((durMs / 1000) * 8));
            const flashStart = ((pickSlot - flashHops) % cardCount + cardCount) % cardCount;
            let lastFlashHop = -1;

            const flipHops = Math.max(14, Math.round((durMs / 1000) * 6));
            const flipStart = ((pickSlot - flipHops) % cardCount + cardCount) % cardCount;
            const rareDecoy = (pickSlot + 1) % cardCount;
            const flipFinalBoard = Array.from({ length: cardCount }, (_, i) =>
                i === pickSlot ? outcome : (i === rareDecoy ? rareBait : randRw())
            );

            const spinObj = this.previewSpins[rEl.id] = {
                strip,
                offsetPx: startX,
                reelStrips,
                reelOffsets: Array(reels).fill(startY),
                board: Array.from({ length: cardCount }, (_, i) => rEl.rewards[i % rEl.rewards.length]),
                litIdx: 0,
                cards: Array.from({ length: cardCount }, () => ({ rw: outcome, revealed: false, scaleX: 1, lit: false, dim: false })),
                done: false,
                running: true
            };

            const stepFrame = (now) => {
                if (!this.previewMode || this.previewSpins[rEl.id] !== spinObj) return;
                const p = Math.min(1, (now - t0) / durMs);
                if (style === 'flash') {
                    const hop = Math.min(flashHops, Math.floor((1 - Math.pow(1 - p, 3.5)) * (flashHops + 0.99)));
                    if (hop !== lastFlashHop || p >= 1) {
                        lastFlashHop = hop;
                        spinObj.board = Array.from({ length: cardCount }, () => randRw());
                        spinObj.board[baitSlot] = rareBait;
                        const active = (hop >= flashHops || p >= 1) ? pickSlot : (flashStart + hop) % cardCount;
                        if (hop >= flashHops || p >= 1) spinObj.board[pickSlot] = outcome;
                        spinObj.litIdx = active;
                    }
                } else if (style === 'flip') {
                    if (p < pShuffle) {
                        const sp = p / pShuffle;
                        const hop = Math.min(flipHops, Math.floor((1 - Math.pow(1 - sp, 2.8)) * (flipHops + 0.99)));
                        const active = hop >= flipHops ? pickSlot : (flipStart + hop) % cardCount;
                        spinObj.cards = spinObj.cards.map((_, i) => ({
                            rw: flipFinalBoard[i],
                            revealed: false,
                            scaleX: 1,
                            lit: i === active,
                            dim: i !== active
                        }));
                    } else if (p < pFlip) {
                        const fp = (p - pShuffle) / (pFlip - pShuffle);
                        const sx = Math.max(0.06, Math.abs(Math.cos(fp * Math.PI)));
                        spinObj.cards = spinObj.cards.map((_, i) => i === pickSlot
                            ? { rw: outcome, revealed: false, scaleX: 1, lit: true, dim: false }
                            : { rw: flipFinalBoard[i], revealed: fp >= 0.5, scaleX: sx, lit: false, dim: true }
                        );
                    } else if (p < pBeat) {
                        const beat = Math.sin((p - pFlip) / (pBeat - pFlip) * Math.PI);
                        spinObj.cards = spinObj.cards.map((_, i) => i === pickSlot
                            ? { rw: outcome, revealed: false, scaleX: 1 + 0.08 * beat, lit: true, dim: false }
                            : { rw: flipFinalBoard[i], revealed: true, scaleX: 1, lit: false, dim: true }
                        );
                    } else {
                        const fp2 = Math.min(1, (p - pBeat) / (1 - pBeat));
                        const sx2 = Math.max(0.06, Math.abs(Math.cos(fp2 * Math.PI)));
                        spinObj.cards = spinObj.cards.map((_, i) => i === pickSlot
                            ? { rw: outcome, revealed: fp2 >= 0.5, scaleX: p >= 1 ? 1 : sx2, lit: true, dim: false }
                            : { rw: flipFinalBoard[i], revealed: true, scaleX: 1, lit: false, dim: true }
                        );
                    }
                } else if (style === 'slot_v') {
                    for (let r = 0; r < reels; r++) {
                        const rp = Math.min(1, p / reelEndPs[r]);
                        const ease = 1 - Math.pow(1 - rp, 4.6);
                        spinObj.reelOffsets[r] = startY + (targetY - startY) * ease;
                    }
                } else if (style === 'tease') {
                    if (p <= pRun) {
                        const q = p / pRun;
                        const ease = 1 - Math.pow(1 - q, 3.6);
                        spinObj.offsetPx = startX + (overshootX - startX) * ease;
                    } else if (p <= pHold) {
                        const q = (p - pRun) / (pHold - pRun);
                        spinObj.offsetPx = overshootX + step * 0.08 * q;
                    } else {
                        const q = (p - pHold) / (1 - pHold);
                        const smooth = q < 0.5 ? 4 * q * q * q : 1 - Math.pow(-2 * q + 2, 3) / 2;
                        const holdEnd = overshootX + step * 0.08;
                        spinObj.offsetPx = holdEnd + (targetX - holdEnd) * smooth;
                    }
                } else {
                    const ease = 1 - Math.pow(1 - p, 4.5);
                    spinObj.offsetPx = startX + (targetX - startX) * ease;
                }
                const dom = document.querySelector(`#gs-elements .gs-el[data-id="${rEl.id}"]`);
                if (dom) this.renderRoulette(dom, rEl);
                if (p < 1) {
                    requestAnimationFrame(stepFrame);
                } else {
                    spinObj.running = false;
                    spinObj.done = true;
                    if (isWin) {
                        this.previewVars.reward_name = winner.name;
                        this.previewVars.reward_item = winner.item;
                        this.previewVars.reward_id = winner.id;
                        GS.toast(`Won: ${winner.name}!`, 'ok');
                    } else {
                        this.previewVars.reward_name = 'MISS';
                        this.previewVars.reward_item = '';
                        this.previewVars.reward_id = 'miss';
                        GS.toast('MISS! Better luck next time!', 'warn');
                    }
                    this.renderCanvas();
                }
            };
            requestAnimationFrame(stepFrame);
        },

        renderCanvas() {
            const m = this.menu();
            const isMouse = GS.Mouse && GS.Mouse.isMouse(m);
            const mouseJava = isMouse && this.platform !== 'bedrock';
            const screen = $('#gs-screen');
            screen.style.width = m.width + 'px';
            screen.style.height = m.height + 'px';
            screen.classList.toggle('preview', this.previewMode);
            screen.classList.toggle('bedrock', this.platform === 'bedrock');
            screen.classList.toggle('mouse-mode', mouseJava);
            screen.classList.toggle('fullscreen', !mouseJava && !!m.fullscreen);
            if (!mouseJava && m.fullscreen) {
                const a = M.clamp(M.num(m.backdropAlpha, 0.6), 0, 1);
                const [r, g, b] = (m.backdrop || '#000000').replace('#', '').match(/../g).map(x => parseInt(x, 16));
                screen.style.setProperty('--backdrop', `rgba(${r},${g},${b},${a})`);
            }
            const wrap = $('#gs-elements');
            wrap.innerHTML = '';
            const tipBox = $('#gs-tooltip');
            if (tipBox) tipBox.style.display = 'none';
            const selIds = this.selIds();
            M.expandRepeats(m).forEach((e, i) => {
                if (e.hidden || (this.previewMode && !this.shownInPreview(e))) return;
                const d = document.createElement('div');
                const ghost = !!e._copyOf && !this.previewMode;
                d.className = `gs-el gs-${e.type}` + (selIds.includes(e.id) && !this.previewMode ? ' selected' : '') + (e.locked && !this.previewMode ? ' locked' : '') + (ghost ? ' gs-repeat-copy' : '');
                // layer order stays as in the Layers list even when selected (the frame is drawn on top separately)
                d.dataset.id = e._copyOf && !this.previewMode ? '' : e.id;
                const eff = this.effectivePos(e);
                Object.assign(d.style, { left: eff.x + 'px', top: eff.y + 'px', width: e.w + 'px', height: e.h + 'px', zIndex: i + 1 });
                if (eff.area) {
                    const topC = Math.max(0, eff.area.y - eff.y);
                    const leftC = Math.max(0, eff.area.x - eff.x);
                    const botC = Math.max(0, (eff.y + e.h) - (eff.area.y + eff.area.h));
                    const rightC = Math.max(0, (eff.x + e.w) - (eff.area.x + eff.area.w));
                    if (topC + botC >= e.h || leftC + rightC >= e.w) {
                        if (this.previewMode) d.style.display = 'none';
                        else d.style.opacity = '0.28';
                    } else if (topC > 0 || leftC > 0 || botC > 0 || rightC > 0) {
                        d.style.clipPath = `inset(${topC}px ${rightC}px ${botC}px ${leftC}px)`;
                    }
                }
                if (e.type === 'roulette') this.renderRoulette(d, e);
                if (e.type === 'map') this.renderMap(d, e);
                if (e.type === 'scroll_area') {
                    d.style.background = e.bgColor || '#0e131f';
                    d.style.borderColor = e.borderColor || '#3a8ee6';
                    const b = document.createElement('span');
                    b.className = 'gs-scroll-badge';
                    b.textContent = e.scrollMode === 'vertical' ? 'SCROLL V' : e.scrollMode === 'horizontal' ? 'SCROLL H' : 'PAN 2D';
                    d.appendChild(b);
                    if (e.showScrollbar !== false && e.scrollMode !== 'horizontal') {
                        const bar = document.createElement('span');
                        bar.className = 'gs-scroll-bar';
                        const thumb = document.createElement('b');
                        const maxY = Math.max(1, (e.contentH || e.h) - e.h);
                        const ratio = Math.min(1, e.h / Math.max(e.h, e.contentH || e.h));
                        const sy = this.scrollOffset(e.id).y / maxY;
                        thumb.style.height = Math.max(12, ratio * 100) + '%';
                        thumb.style.top = (sy * (100 - Math.max(12, ratio * 100))) + '%';
                        bar.appendChild(thumb);
                        d.appendChild(bar);
                    }
                }
                if (e.type === 'image' || e.type === 'button') {
                    if ((e.detail || 1) > 1) d.classList.add('smooth');
                    const tgOn = e.type === 'button' ? this.isToggleOn(e) : true;
                    const normId = tgOn ? e.image : (e.offImage || e.image);
                    const hovId = tgOn ? e.hoverImage : (e.offHoverImage || e.offImage || e.hoverImage);
                    const url = (tgOn ? this.liveArt(e) : null) || this.imageUrl(normId);
                    if (url) d.style.backgroundImage = `url("${url}")`;
                    else d.classList.add('no-image');
                    const hov = mouseJava ? null : this.imageUrl(hovId);
                    if (hov) d.style.setProperty('--hover', `url("${hov}")`);
                    else d.classList.add('no-hover');
                }
                if (e.type === 'button') {
                    const lab = document.createElement('span');
                    lab.className = 'gs-label' + (e.labelShadow !== false ? ' shadow' : '');
                    lab.style.fontSize = (8 * M.num(e.labelScale, 1)) + 'px';
                    lab.innerHTML = mcToHtml(this.resolvePreviewVars(e.label), e.labelColor || '#ffffff');
                    d.appendChild(lab);
                }
                if (e.type === 'item') {
                    const resolvedItem = this.resolvePreviewVars(e.item);
                    const url = GS.Items && GS.Items.url(resolvedItem);
                    const isCustom = GS.CustomAssets && GS.CustomAssets.isCustomId(resolvedItem);
                    const assetMeta = isCustom ? GS.CustomAssets.findItem(resolvedItem) : null;
                    if (assetMeta && assetMeta.hasModel && GS.BbModel) {
                        const cv = document.createElement('canvas');
                        cv.className = 'gs-cmodel-cv';
                        const k = Math.max(4, Math.min(10, Math.round(320 / Math.max(e.w, e.h))));
                        cv.width = Math.max(32, Math.round(e.w * k));
                        cv.height = Math.max(32, Math.round(e.h * k));
                        d.appendChild(cv);
                        GS.CustomAssets.getModel(resolvedItem).then(mod => {
                            if (mod && d.isConnected) {
                                GS.BbModel.drawToCanvas(mod, cv, { useGui: true, angle: e.look === '3d' ? 20 : 0 });
                            } else if (url && d.isConnected) {
                                cv.remove();
                                d.style.backgroundImage = `url("${url}")`;
                            }
                        });
                    } else if (url) {
                        d.style.backgroundImage = `url("${url}")`;
                    } else {
                        d.classList.add('no-item');
                        const t = document.createElement('span');
                        t.className = 'gs-item-id';
                        t.textContent = GS.Items && GS.Items.isSlot(resolvedItem) ? (GS.Items.SLOTS.find(x => x[0] === String(resolvedItem).trim().toLowerCase()) || [0, resolvedItem])[1] : String(resolvedItem || 'no item').replace(/^minecraft:/, '');
                        d.appendChild(t);
                    }
                    if (e.glint) d.classList.add('glint');
                    d.title = `${resolvedItem}${e.look === '3d' ? ' · 3D' : ''}${e.spin ? ' · spinning' : ''}`;
                }
                if (e.type === 'custom_model') {
                    const mid = this.resolvePreviewVars(e.modelId);
                    const icon = GS.CustomAssets && GS.CustomAssets.iconUrl(mid);
                    const hasModelData = GS.CustomAssets && GS.CustomAssets.findItem(mid);
                    if (hasModelData && hasModelData.hasModel && GS.BbModel) {
                        const cv = document.createElement('canvas');
                        cv.className = 'gs-cmodel-cv';
                        const k = Math.max(4, Math.min(10, Math.round(320 / Math.max(e.w, e.h))));
                        cv.width = Math.max(32, Math.round(e.w * k));
                        cv.height = Math.max(32, Math.round(e.h * k));
                        d.appendChild(cv);
                        GS.CustomAssets.getModel(mid).then(mod => {
                            if (mod && d.isConnected) {
                                GS.BbModel.drawToCanvas(mod, cv, { angle: M.num(e.angle, 20), pitch: 12 });
                            } else if (icon && d.isConnected) {
                                cv.remove();
                                d.style.backgroundImage = `url("${icon}")`;
                            }
                        });
                    } else if (icon) {
                        d.style.backgroundImage = `url("${icon}")`;
                    } else {
                        d.classList.add('no-model');
                        const t = document.createElement('span');
                        t.className = 'gs-item-id';
                        t.textContent = mid || 'meg:model';
                        d.appendChild(t);
                    }
                    d.title = `${mid}${e.animation ? ' · ' + e.animation : ''}${e.spin ? ' · spinning' : ''}`;
                }
                if (e.type === 'input') {
                    const bg = e.bgColor || '#161b26';
                    const br = e.borderColor || '#52a0f0';
                    d.style.background = bg;
                    d.style.border = `1px solid ${br}`;
                    const curVal = (e.varName && e.varName in this.previewVars) ? this.previewVars[e.varName] : (e.defaultValue == null ? '1' : String(e.defaultValue));
                    const disp = `${e.prefix || ''}${curVal}${e.suffix || ''}`;
                    const inner = document.createElement('span');
                    inner.className = 'gs-input-inner' + (e.shadow !== false ? ' shadow' : '');
                    inner.style.fontSize = (8 * M.num(e.scale, 1)) + 'px';
                    inner.style.justifyContent = e.align === 'left' ? 'flex-start' : e.align === 'right' ? 'flex-end' : 'center';
                    inner.innerHTML = mcToHtml(this.resolvePreviewVars(disp), e.textColor || '#ffffff');
                    const ed = document.createElement('span');
                    ed.className = 'gs-input-edit';
                    ed.textContent = '✎';
                    d.appendChild(inner);
                    d.appendChild(ed);
                    d.title = `Input: {${e.varName || 'qty'}} (${e.inputType || 'number'})`;
                }
                if (e.type === 'control' && GS.Controls) {
                    const curVal = (e.varName && e.varName in this.previewVars)
                        ? this.previewVars[e.varName]
                        : GS.Controls.resolveValue(e, (m.vars || {})[e.varName]);
                    const cv = document.createElement('canvas');
                    const dpr = 2;
                    cv.width = Math.max(2, Math.round(e.w * dpr));
                    cv.height = Math.max(2, Math.round(e.h * dpr));
                    cv.style.width = '100%';
                    cv.style.height = '100%';
                    cv.style.display = 'block';
                    cv.style.pointerEvents = 'none';
                    const ctx = cv.getContext('2d');
                    if (ctx) {
                        ctx.scale(dpr, dpr);
                        GS.Controls.drawControl(ctx, e, curVal, e.w, e.h);
                    }
                    d.appendChild(cv);
                    d.title = `${GS.Controls.KIND_LABELS[e.controlKind] || 'Control'}: {${e.varName}} = ${curVal}`;
                }
                if (M.isPlayer(e)) {
                    // stand-in picture like the HUD's Player Head; Java draws the real skin,
                    // Bedrock the paper doll of the player looking at the menu (anyone else = Steve)
                    d.title = M.showsViewer(e) ? 'The player who opens the menu' : `${e.player} — Java: their skin · Bedrock: Steve`;
                    // the game's own default skin, once Minecraft assets are downloaded
                    if (e.type === 'player_model' && GS.Items && GS.Items.drawPlayer) {
                        // the whole player in 3D, turned by its Angle (and live in Preview: spin / cursor)
                        const cv = document.createElement('canvas');
                        cv.className = 'gs-doll';
                        const k = Math.max(4, Math.min(12, Math.round(480 / Math.max(e.w, e.h))));
                        cv.width = Math.max(32, Math.round(e.w * k)); cv.height = Math.max(64, Math.round(e.h * k));
                        if (GS.Items.drawPlayer(cv, this.dollView(e))) { d.appendChild(cv); d.classList.add('has-doll'); }
                    } else {
                        const art = GS.Items && GS.Items.skinArt(e.type);
                        if (art) d.style.backgroundImage = `url("${art}")`;
                    }
                    if (!M.showsViewer(e)) d.classList.add('other');
                }
                if (e.type === 'text') {
                    const t = document.createElement('span');
                    t.className = 'gs-text-inner' + (e.shadow ? ' shadow' : '');
                    t.style.fontSize = (8 * M.num(e.scale, 1)) + 'px';
                    t.style.justifyContent = e.align === 'left' ? 'flex-start' : e.align === 'right' ? 'flex-end' : 'center';
                    t.innerHTML = mcToHtml(this.resolvePreviewVars(e.text), e.color || '#ffffff');
                    d.appendChild(t);
                }
                if (mouseJava) {
                    const offReason = GS.Mouse.elementOff(e, m);
                    if (offReason) {
                        if (this.previewMode) return;
                        d.classList.add('gs-mouse-off');
                        d.title = offReason + ' (Bedrock still shows it.)';
                        const badge = document.createElement('span');
                        badge.className = 'gs-mouse-off-badge';
                        badge.textContent = 'Not shown in Real mouse';
                        d.appendChild(badge);
                    }
                }
                wrap.appendChild(d);
            });
            if (this.previewMode && this.previewDropdownId && GS.Controls) {
                const ddEl = m.elements.find(x => x.id === this.previewDropdownId && x.type === 'control' && x.controlKind === 'dropdown' && !x.hidden);
                if (ddEl) {
                    const lay = GS.Controls.popupLayoutOf(ddEl, m);
                    const curVal = (ddEl.varName && ddEl.varName in this.previewVars) ? this.previewVars[ddEl.varName] : GS.Controls.resolveValue(ddEl);
                    const pop = document.createElement('canvas');
                    const dpr = 2;
                    pop.width = Math.max(2, Math.round(lay.w * dpr));
                    pop.height = Math.max(2, Math.round(lay.h * dpr));
                    Object.assign(pop.style, {
                        position: 'absolute', left: lay.x + 'px', top: lay.y + 'px',
                        width: lay.w + 'px', height: lay.h + 'px', zIndex: 90, pointerEvents: 'none'
                    });
                    const pctx = pop.getContext('2d');
                    if (pctx) {
                        pctx.scale(dpr, dpr);
                        GS.Controls.drawDropdownPopupBg(pctx, ddEl, lay);
                        const activeIdx = lay.items.findIndex(it => it.value === curVal);
                        if (activeIdx >= 0) {
                            pctx.save();
                            pctx.translate(0, activeIdx * lay.itemH);
                            GS.Controls.drawDropdownPopupSel(pctx, ddEl, lay.items[activeIdx].value, lay.w, lay.itemH);
                            pctx.restore();
                        }
                    }
                    wrap.appendChild(pop);
                } else {
                    this.previewDropdownId = null;
                }
            }
            // selection frame + handles: a separate layer above everything, so selecting a
            // picture does not bring it in front of the other elements
            const sel = this.element();
            if (selIds.length > 1 && !this.previewMode) {
                // many selected: a thin frame on each, a dashed box around all (move them together)
                this.selElements().forEach(e => {
                    if (e.hidden) return;
                    const eff = this.effectivePos(e);
                    const f = document.createElement('div');
                    f.className = 'gs-selframe multi' + (e.id === this.selected ? ' main' : '');
                    Object.assign(f.style, { left: eff.x + 'px', top: eff.y + 'px', width: e.w + 'px', height: e.h + 'px' });
                    wrap.appendChild(f);
                });
                const b = this.selBounds();
                const g = document.createElement('div');
                g.className = 'gs-groupframe';
                Object.assign(g.style, { left: b.x + 'px', top: b.y + 'px', width: b.w + 'px', height: b.h + 'px' });
                wrap.appendChild(g);
            } else if (sel && !sel.hidden && !this.previewMode) {
                const eff = this.effectivePos(sel);
                const f = document.createElement('div');
                f.className = 'gs-selframe';
                Object.assign(f.style, { left: eff.x + 'px', top: eff.y + 'px', width: sel.w + 'px', height: sel.h + 'px' });
                ['nw', 'n', 'ne', 'e', 'se', 's', 'sw', 'w'].forEach(h => {
                    const k = document.createElement('i');
                    k.className = 'gs-handle h-' + h;
                    k.dataset.handle = h;
                    f.appendChild(k);
                });
                if (sel.type === 'player_model') {
                    // drag left / right to turn the player all the way round (sets Angle)
                    const t = document.createElement('i');
                    t.className = 'gs-turn';
                    t.title = 'Drag to turn (Angle)';
                    t.innerHTML = '<svg viewBox="0 0 16 16"><path d="M3 8a5 5 0 0 1 9-3M13 8a5 5 0 0 1-9 3" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M12.6 2.2v3.2H9.4M3.4 13.8v-3.2h3.2" fill="none" stroke="currentColor" stroke-width="1.6"/></svg>';
                    f.appendChild(t);
                }
                wrap.appendChild(f);
            }
            if (mouseJava && !this.previewMode) {
                if (sel && (sel.type === 'button' || sel.type === 'text' || sel.type === 'input' || sel.type === 'control')) {
                    const rows = document.createElement('div');
                    rows.className = 'gs-mouse-rows';
                    wrap.appendChild(rows);
                }
                if (sel && !sel.hidden && sel.type === 'control' && GS.Controls) {
                    const ROW = GS.Mouse.ROW;
                    const lines = Math.ceil(m.height / ROW);
                    GS.Controls.zonesOf(sel).forEach(z => {
                        let minL = lines, maxL = -1, bestL = -1, bestO = 0;
                        for (let l = 0; l < lines; l++) {
                            const over = Math.min(z.y + z.h, (l + 1) * ROW) - Math.max(z.y, l * ROW);
                            if (over > bestO) { bestO = over; bestL = l; }
                            if (over >= 5) { minL = Math.min(minL, l); maxL = Math.max(maxL, l); }
                        }
                        if (maxL < minL && bestL >= 0) { minL = maxL = bestL; }
                        if (maxL >= minL) {
                            const hit = document.createElement('div');
                            hit.className = 'gs-mouse-hit';
                            const hx = Math.max(0, z.x);
                            const hw = Math.max(1, Math.min(m.width, z.x + z.w) - hx);
                            Object.assign(hit.style, { left: hx + 'px', top: (minL * ROW) + 'px', width: hw + 'px', height: ((maxL - minL + 1) * ROW) + 'px' });
                            hit.title = `Click zone: ${z.op}${z.val ? '=' + z.val : ''}`;
                            wrap.appendChild(hit);
                        }
                    });
                } else if (sel && !sel.hidden && (sel.type === 'button' || sel.type === 'input')) {
                    const ROW = GS.Mouse.ROW;
                    const lines = Math.ceil(m.height / ROW);
                    let minL = lines, maxL = -1, bestL = -1, bestO = 0;
                    for (let l = 0; l < lines; l++) {
                        const over = Math.min(sel.y + sel.h, (l + 1) * ROW) - Math.max(sel.y, l * ROW);
                        if (over > bestO) { bestO = over; bestL = l; }
                        if (over >= 5) { minL = Math.min(minL, l); maxL = Math.max(maxL, l); }
                    }
                    if (maxL < minL && bestL >= 0) { minL = maxL = bestL; }
                    if (maxL >= minL) {
                        const hit = document.createElement('div');
                        hit.className = 'gs-mouse-hit';
                        const hx = Math.max(0, sel.x);
                        const hw = Math.max(1, Math.min(m.width, sel.x + sel.w) - hx);
                        Object.assign(hit.style, { left: hx + 'px', top: (minL * ROW) + 'px', width: hw + 'px', height: ((maxL - minL + 1) * ROW) + 'px' });
                        hit.title = `Real click zone (rows ${minL + 1}-${maxL + 1})`;
                        wrap.appendChild(hit);
                    }
                }
                const sim = GS.Mouse.screenMetrics(this.simMonitor, this.simScale);
                if (this.showMouseFold && m.height > sim.visibleH) {
                    const fold = document.createElement('div');
                    fold.className = 'gs-sim-fold';
                    fold.style.top = sim.visibleH + 'px';
                    fold.style.height = (m.height - sim.visibleH) + 'px';
                    fold.innerHTML = '<span>players scroll to see this</span>';
                    wrap.appendChild(fold);
                }
            }
            const foldBtn = $('#gs-btn-fold');
            if (foldBtn) {
                foldBtn.style.display = mouseJava ? '' : 'none';
                foldBtn.classList.toggle('active', !!this.showMouseFold);
            }
            const simBtn = $('#gs-sim-btn');
            if (simBtn) {
                simBtn.style.display = mouseJava ? '' : 'none';
                if (mouseJava) {
                    const sim = GS.Mouse.screenMetrics(this.simMonitor, this.simScale);
                    simBtn.textContent = `${sim.monitor.label} · ${sim.auto ? `Auto (${sim.scale})` : `GUI ${sim.scale}`} ▾`;
                }
            }
            this.renderCursorPreview();
            this.applyZoom();
            if (this.previewMode && !mouseJava) this.motionAttach(); else this.motionStop();
            this.dollsSpin();
            const meta = $('#gs-doc-meta');
            const kB = GS.Export.bedrockScale(m);
            if (meta) meta.textContent = this.platform === 'bedrock'
                ? `Bedrock form · ${kB < 1 ? `shown at ${Math.round(kB * 100)}% (${Math.round(m.width * kB)} × ${Math.round(m.height * kB)})` : `${m.width} × ${m.height}`}`
                : mouseJava
                    ? `Java real mouse · ${m.width} × ${m.height}`
                    : `Java hologram · ${m.width} × ${m.height}`;
            const sz = $('#gs-sb-size');
            if (sz) sz.textContent = `${m.width} × ${m.height} GUI px`;
            this.syncTools();
        },

        /** Greys out tools and Insert menu items that do not work on a Real mouse page. */
        syncTools() {
            const m = this.menu();
            $$('.tool[data-cmd], .menu-pop [data-cmd]').forEach(el => {
                const cmd = el.dataset.cmd;
                const why = GS.Mouse ? GS.Mouse.toolOff(cmd, m) : '';
                el.classList.toggle('is-off', !!why);
                if (why) {
                    el.setAttribute('aria-disabled', 'true');
                    if (el.hasAttribute('data-tip')) {
                        if (!el.hasAttribute('data-tip-was')) el.setAttribute('data-tip-was', el.getAttribute('data-tip') || '');
                        el.setAttribute('data-tip', why);
                    } else {
                        if (!el.hasAttribute('data-title-was')) el.setAttribute('data-title-was', el.getAttribute('title') || '');
                        el.setAttribute('title', why);
                    }
                } else {
                    el.removeAttribute('aria-disabled');
                    if (el.hasAttribute('data-tip-was')) {
                        el.setAttribute('data-tip', el.getAttribute('data-tip-was'));
                        el.removeAttribute('data-tip-was');
                    }
                    if (el.hasAttribute('data-title-was')) {
                        const orig = el.getAttribute('data-title-was');
                        if (orig) el.setAttribute('title', orig); else el.removeAttribute('title');
                        el.removeAttribute('data-title-was');
                    }
                }
            });
        },

        openSimPopover(anchor) {
            const old = $('.gs-sim-pop');
            if (old) { old.remove(); return; }
            const pop = document.createElement('div');
            pop.className = 'gs-sim-pop';
            const draw = () => {
                const sim = GS.Mouse.screenMetrics(this.simMonitor, this.simScale);
                pop.innerHTML = `
                    <div class="gs-sim-row"><span>Monitor</span><div class="gs-sim-seg">
                        ${GS.Mouse.MONITORS.map(x => `<button type="button" data-sim-mon="${x.id}" class="${this.simMonitor === x.id ? 'active' : ''}">${x.label}</button>`).join('')}
                    </div></div>
                    <div class="gs-sim-row"><span>GUI Scale</span><div class="gs-sim-seg">
                        ${[['auto', 'Auto'], ['2', '2'], ['3', '3'], ['4', '4']].map(([v, l]) => `<button type="button" data-sim-scale="${v}" class="${String(this.simScale) === v ? 'active' : ''}">${l}</button>`).join('')}
                    </div></div>
                    <div class="gs-hint">Screen: ${sim.guiW} × ${sim.guiH} GUI px · fits ${sim.visibleW} × ${sim.visibleH} without scroll</div>`;
            };
            draw();
            const rc = anchor.getBoundingClientRect();
            pop.style.top = (rc.bottom + 4) + 'px';
            pop.style.left = Math.max(8, rc.right - 256) + 'px';
            document.body.appendChild(pop);
            pop.addEventListener('click', (ev) => {
                const bm = ev.target.closest('[data-sim-mon]');
                const bs = ev.target.closest('[data-sim-scale]');
                if (bm) { this.simMonitor = bm.dataset.simMon; draw(); this.renderCanvas(); }
                if (bs) { this.simScale = bs.dataset.simScale; draw(); this.renderCanvas(); }
            });
            const close = (ev) => {
                if (!pop.contains(ev.target) && ev.target !== anchor) {
                    pop.remove();
                    document.removeEventListener('mousedown', close);
                }
            };
            setTimeout(() => document.addEventListener('mousedown', close), 0);
        },

        /**
         * 2D shapes and smooth icons made in the studio are redrawn for the canvas at the zoom
         * being looked at, so they stay sharp however far you zoom in (like vector art). Only for
         * showing: the exported picture is the one stored in the project (its Detail).
         */
        liveArt(e) {
            const g = e.gen;
            if (this.needsRedraw(e)) {
                try { return GS.Presets.render(Object.assign({}, g.opts, { w: e.w, h: e.h }, e.type === 'button' ? { state: 'normal', on: true } : {})).data; } catch (err) { return null; }
            }
            if (!g || !GS.Assets || !g.opts || g.opts.look === 'pixel') return null;
            const k = Math.min(16, Math.max(1, Math.ceil(this.zoom * (window.devicePixelRatio || 1))));
            const key = `${e.id}|${k}|${JSON.stringify(g)}`;
            const cache = this._art || (this._art = new Map());
            if (cache.has(key)) return cache.get(key);
            if (cache.size > 300) cache.clear();
            try {
                if (g.kind === 'shape') {
                    const pic = GS.Assets.renderShape(g.shape, Object.assign({}, g.opts, { res: k }));
                    cache.set(key, pic.data);
                    return pic.data;
                }
                if (g.kind === 'icon' && g.icon && g.icon.body) {
                    cache.set(key, null);
                    GS.Assets.renderIcon(g.icon, Object.assign({ native: g.icon.native }, g.opts, { res: k })).then(pic => {
                        cache.set(key, pic.data);
                        const d = document.querySelector(`#gs-elements .gs-el[data-id="${CSS.escape(e.id)}"]`);
                        if (d && !d.style.getPropertyValue('--frame')) d.style.backgroundImage = `url("${pic.data}")`;
                    }).catch(() => {});
                }
            } catch (err) { /* fall back to the stored picture */ }
            return null;
        },

        renderCursorPreview() {
            const c = $('#gs-cursor');
            const show = this.previewMode && this.platform === 'java';
            c.style.display = show ? 'block' : 'none';
            if (!show) return;
            const p = this.project;
            const url = this.imageUrl(p.cursor.image) || GS.Export.defaultCursorPng();
            const h = M.clamp(M.int(p.cursor.height, 12), 4, 64);
            const im = p.images[p.cursor.image];
            const w = im ? Math.max(1, Math.round(im.w * h / im.h)) : Math.round(8 * h / 12);
            Object.assign(c.style, { width: w + 'px', height: h + 'px', backgroundImage: `url("${url}")`, marginLeft: -M.int(p.cursor.hotX, 0) + 'px', marginTop: -M.int(p.cursor.hotY, 0) + 'px' });
        },

        /** Pages whose Full screen differs from most of the others */
        fullscreenOdd(m) {
            const ms = this.project.menus;
            const on = ms.filter(x => x.fullscreen).length;
            return on > 0 && on < ms.length && !m.fullscreen;
        },
        fullscreenNotice(m) {
            if (!this.fullscreenOdd(m)) return '';
            const on = this.project.menus.filter(x => x.fullscreen).length;
            return `<div class="gs-warnbox">⚠ The other ${on > 1 ? `${on} pages are` : 'page is'} full screen, this one is not — players would see the size jump when they switch pages.
                <div class="gs-row-actions"><button class="ghost-btn small" data-action="fs-this">Make this page full screen</button><button class="ghost-btn small" data-action="fs-all">All pages full screen</button></div></div>`;
        },

        renderPages() {
            const ul = $('#gs-page-list');
            const ids = new Set(this.project.menus.map(x => x.id));
            ul.innerHTML = this.project.menus.map((m, i) => {
                const counts = new Map();
                m.elements.forEach(e => {
                    if ((e.type !== 'button' && e.type !== 'input') || e.hidden) return;
                    (e.actions || []).forEach(a => {
                        const t = /^open:(.+)$/i.exec(String(a).trim());
                        if (t) {
                            const raw = t[1].trim();
                            const qi = raw.indexOf('?');
                            const tid = (qi >= 0 ? raw.slice(0, qi) : raw).trim();
                            if (tid) counts.set(tid, (counts.get(tid) || 0) + 1);
                        }
                    });
                });
                const outs = [];
                counts.forEach((cnt, tid) => {
                    const isWarn = !ids.has(tid) && !/\{[^}]+\}/.test(tid);
                    const tip = cnt > 1 ? `Opens ${tid} (${cnt} buttons)` : `Opens ${tid}`;
                    outs.push(`<span class="gs-page-badge ${isWarn ? 'warn' : ''}" title="${esc(tip)}">→ ${esc(tid)}${cnt > 1 ? ` ×${cnt}` : ''}</span>`);
                });
                if (m.nextPage) outs.push(`<span class="gs-page-badge page" title="Next page">⇄ ${esc(m.nextPage)}</span>`);
                return `<li class="${i === this.menuIndex ? 'active' : ''}" data-i="${i}">
                  <span class="gs-page-title">${esc(m.title || m.id)}${this.fullscreenOdd(m) ? ' <span class="gs-page-warn" title="Not full screen like the other pages">⚠</span>' : ''}</span>
                  <span class="gs-page-id">${esc(m.id)}${m.command ? ' · /' + esc(m.command) : ''}</span>
                  ${outs.length ? `<span class="gs-page-links">${outs.slice(0, 4).join('')}${outs.length > 4 ? `<span class="gs-page-badge">+${outs.length - 4}</span>` : ''}</span>` : ''}
                </li>`;
            }).join('');
        },

        renderLayers() {
            const m = this.menu();
            const ul = $('#gs-layer-list');
            const icon = { image: '#g-image', button: '#g-button', text: '#g-text', player_head: '#g-head', player_model: '#g-model', item: '#g-item', custom_model: '#g-cmodel', input: '#g-input', control: '#g-sliders', roulette: '#g-roulette', scroll_area: '#g-scroll' };
            const row = (e, inGroup) => {
                const offWhy = GS.Mouse ? GS.Mouse.elementOff(e, m) : '';
                return `
                <li class="${this.isSel(e.id) ? 'active' : ''} ${e.id === this.selected && this.isMulti() ? 'main' : ''} ${e.hidden ? 'is-hidden' : ''} ${inGroup ? 'in-group' : ''}" data-id="${esc(e.id)}">
                  <svg class="gs-layer-ico"><use href="${icon[e.type] || '#g-map'}"/></svg>
                  <span class="gs-layer-name">${esc(e.name || e.id)}</span>
                  ${offWhy ? `<span class="gs-layer-warn" title="${esc(offWhy)}">⚠</span>` : ''}
                  ${e.visibility && e.visibility.length ? `<span class="gs-layer-badge" title="${e.visibility.length} PAPI condition(s)">if</span>` : ''}
                  <button class="icon-btn small gs-lock ${e.locked ? 'active' : ''}" data-lock="${esc(e.id)}" title="${e.locked ? 'Unlock layer' : 'Lock layer'}"><svg><use href="#g-${e.locked ? 'lock' : 'unlock'}"/></svg></button>
                  <button class="icon-btn small gs-eye" data-eye="${esc(e.id)}" title="Show / hide"><svg><use href="#g-eye"/></svg></button>
                </li>`;
            };
            // a group is listed where its top member is, with all its members under it
            const groups = new Map((m.groups || []).map(g => [g.id, g]));
            const done = new Set();
            let html = '';
            m.elements.slice().reverse().forEach(e => {
                const g = e.group && groups.get(e.group);
                if (!g) { html += row(e, false); return; }
                if (done.has(g.id)) return;
                done.add(g.id);
                const members = m.elements.filter(x => x.group === g.id).reverse();
                const allSel = members.every(x => this.isSel(x.id));
                const allHidden = members.every(x => x.hidden), allLocked = members.every(x => x.locked);
                html += `<li class="gs-layer-group ${allSel && this.activeGroup === g.id ? 'active' : ''} ${allHidden ? 'is-hidden' : ''}" data-group="${esc(g.id)}">
                    <button class="icon-btn small gs-gfold" data-gfold="${esc(g.id)}" title="${g.collapsed ? 'Expand' : 'Collapse'}"><svg class="${g.collapsed ? '' : 'open'}"><use href="#g-down"/></svg></button>
                    <svg class="gs-layer-ico"><use href="#g-layers"/></svg>
                    <span class="gs-layer-name">${esc(g.name || 'Group')} <em>${members.length}</em></span>
                    ${g.visibility && g.visibility.length ? `<span class="gs-layer-badge" title="${g.visibility.length} PAPI condition(s) for the whole group">if</span>` : ''}
                    ${g.repeat && g.repeat.count > 1 ? `<span class="gs-layer-badge" title="Repeated ${g.repeat.count} times ({i})">×${g.repeat.count}</span>` : ''}
                    ${g.component ? '<span class="gs-layer-badge comp" title="Component: edit one use, all update">◆</span>' : ''}
                    <button class="icon-btn small gs-lock ${allLocked ? 'active' : ''}" data-glock="${esc(g.id)}" title="${allLocked ? 'Unlock group' : 'Lock group'}"><svg><use href="#g-${allLocked ? 'lock' : 'unlock'}"/></svg></button>
                    <button class="icon-btn small gs-eye" data-geye="${esc(g.id)}" title="Show / hide the group"><svg><use href="#g-eye"/></svg></button>
                  </li>`;
                if (!g.collapsed) members.forEach(x => { html += row(x, true); });
            });
            ul.innerHTML = html || '<li class="gs-empty">No elements yet. Add one from the left toolbar, or <button class="link-btn" data-cmd="templates">start from a template</button> (M).</li>';
            const info = $('#gs-layer-info');
            if (info) {
                const n = m.elements.length, ng = (m.groups || []).length;
                info.textContent = `${n} element${n === 1 ? '' : 's'}` + (ng ? ` · ${ng} group${ng === 1 ? '' : 's'}` : '');
            }
        },

        renderStatus() {
            const e = this.element();
            const b = this.isMulti() ? this.selBounds() : null;
            $('#gs-sb-selection').textContent = b ? `${this.selIds().length} selected · ${b.x}, ${b.y} · ${b.w} × ${b.h}`
                : e ? `${e.name || e.id} · ${e.x}, ${e.y} · ${e.w} × ${e.h}` : 'No selection';
            const m = this.menu();
            $('#gs-sb-menu').textContent = `Menu ${this.menuIndex + 1}/${this.project.menus.length}: ${m.id}`;
            $('#gs-sb-zoom').textContent = Math.round(this.zoom * 100) + '%';
            const sbNs = $('#gs-sb-namespace');
            if (sbNs) sbNs.textContent = this.project.namespace || 'kaizerui';
            $('#gs-zoom').textContent = Math.round(this.zoom * 100) + '%';
            $('#gs-btn-grid').classList.toggle('active', this.snap);
            const fb = $('#gs-btn-fold');
            if (fb) fb.classList.toggle('active', !!this.showMouseFold);
            $('#gs-btn-preview').classList.toggle('active', this.previewMode);
            $$('#gs-platform [data-platform]').forEach(b => b.classList.toggle('active', b.dataset.platform === this.platform));
        },

        /* ───────────── properties panel ───────────── */

        /**
         * Map element settings in plain words: what kind of map, how far it shows, where it is centred, how it
         * looks, how sharp it is on each edition, and a short "how players use it". Every choice says what it does
         * on Java and on Bedrock right under it.
         */
        mapPanel(e) {
            const big = e.mapMode === 'world';
            const bpc = M.int(e.mapBlocksPerCell, 2);
            const view = big ? 24 : 32;   // Bedrock squares across (the most it draws without freezing)
            const tiles = M.clamp(M.int(e.mapJavaTiles, 1), 1, 4);
            const point = e.mapCenter === 'point';
            const world = String(e.mapWorld || '');
            const worldMode = world === '' ? 'own' : world === '{world}' ? 'link' : 'named';
            const javaStep = Math.max(1, Math.floor(bpc / 2));
            const javaDots = tiles * 64;
            const near = [[1, 'Very close'], [2, 'Close'], [4, 'Medium'], [8, 'Far'], [16, 'Very far']].filter(o => big || o[0] <= 8);
            const sub = (t) => `<div class="gs-map-sub">${t}</div>`;
            const say = (t) => `<div class="gs-hint">${t}</div>`;
            let h = `<div class="gs-section"><div class="gs-sec-head">Map (KaizerCore)</div>`;
            // 1. kind
            h += sub('1. Kind of map');
            h += `<div class="gs-map-kinds">
                    <button type="button" class="gs-map-kind ${big ? '' : 'on'}" data-map-kind="area"><b>Small map</b><span>the area around the player</span></button>
                    <button type="button" class="gs-map-kind ${big ? 'on' : ''}" data-map-kind="world"><b>World map</b><span>players move it · homes · worlds</span></button>
                  </div>`;
            // 2. how far
            h += sub('2. How far it shows');
            h += this.field('Distance', 'mapBlocksPerCell', bpc, { type: 'select', wide: true, options: near.map(([n, t]) => {
                const js = Math.max(1, Math.floor(n / 2));
                return [n, `${t} — Bedrock ${view * n} blocks · Java ${js === 1 ? 'every block' : js + ' blocks per dot'}`];
            }) });
            h += say(`Bedrock: ${view * bpc} × ${view * bpc} blocks · Java: ${javaStep === 1 ? 'every block' : javaStep + ' blocks per dot'}, about ${javaDots * javaStep} blocks across${big ? ' (players can zoom)' : ''}`);
            // 3. where
            h += sub('3. Where');
            h += this.field('Centre on', 'mapCenter', point ? 'point' : 'player', { type: 'select', wide: true, options: [['player', 'The player (follows them)'], ['point', 'A fixed spot (X / Z)']] });
            if (point) h += `<div class="gs-grid2">${this.field('X', 'mapX', e.mapX || 0, { type: 'number', step: 1 })}${this.field('Z', 'mapZ', e.mapZ || 0, { type: 'number', step: 1 })}</div>`;
            if (big || point) {
                h += this.field('World', 'mapWorldMode', worldMode, { type: 'select', wide: true, options: [['own', 'The player\'s world'], ['link', 'Chosen by the button that opens this page'], ['named', 'One world by name…']] });
                if (worldMode === 'named') h += this.field('World name', 'mapWorld', world, { wide: true, placeholder: 'world_nether' });
                if (worldMode === 'link') h += say('A button opens this page with <code>open:' + esc(this.menu().id) + '?world=world_nether</code> — the World Map template has them ready.');
            }
            // 4. look
            h += sub('4. Look');
            h += `<div class="gs-grid2">${this.field('Shape', 'mapShape', e.mapShape === 'circle' ? 'circle' : 'square', { type: 'select', options: [['square', 'Square'], ['circle', 'Round']] })}${this.field('Frame colour', 'mapBorderColor', e.mapBorderColor || '#d9d9d9', { type: 'color' })}</div>`;
            h += `<div class="gs-grid2">${this.field('Unexplored colour', 'mapBgColor', e.mapBgColor || '#000000', { type: 'color' })}${this.field('Unexplored opacity', 'mapBgAlpha', e.mapBgAlpha == null ? 0.45 : e.mapBgAlpha, { type: 'number', step: 0.05, min: 0, max: 1 })}</div>`;
            h += this.field('Frame', 'mapBorder', e.mapBorder !== false, { type: 'checkbox' });
            // 5. sharpness
            h += sub('5. Sharpness');
            h += this.field('Java', 'mapJavaTiles', tiles, { type: 'select', wide: true, options: [[1, 'Normal — 64 dots'], [2, 'Sharp — 128 dots'], [3, 'Very sharp — 192 dots'], [4, 'Full-screen — 256 dots (fills wide boxes)']] });
            h += say(`Bedrock: ${view} × ${view} squares — the most it can draw without the form freezing. To see further on Bedrock, pick a longer Distance (or add zoom buttons: map:out).`);
            // how players use it
            h += sub('How players use it');
            h += `<div class="gs-map-use">${big
                ? `<div><b>Java</b> click the map to grab it → move the mouse to drag → click to let go (a click without moving = back to you) · scroll = zoom</div>
                   <div><b>Bedrock</b> the bars under and right of the map move the view</div>
                   <div><b>Homes</b> show as orange pins · list them with <code>{home_1}</code> … and <code>player:home {home_1}</code></div>`
                : `<div><b>Java &amp; Bedrock</b> shows the land around the player when the page opens (a button that reopens the page refreshes it)</div>`}
                   <div class="gs-hint">Only places someone has walked past show. Needs KaizerCore on Paper.</div></div>`;
            return h + '</div>';
        },

        field(label, key, value, opts) {
            opts = opts || {};
            const type = opts.type || 'text';
            const id = 'gsf-' + key.replace(/[^a-z0-9]/gi, '_');
            const off = opts.off ? String(opts.off) : '';
            const offCls = off ? ' is-off' : '';
            const offTitle = off ? ` title="${esc(off)}"` : '';
            const dis = off ? ' disabled' : '';
            const tag = opts.tag ? `<span class="gs-tag">${esc(opts.tag)}</span>` : '';
            if (type === 'checkbox') {
                return `<label class="gs-check${offCls}"${offTitle}><input type="checkbox" data-k="${key}" ${value ? 'checked' : ''}${dis}/> <span>${label}${tag}</span></label>`;
            }
            if (type === 'select') {
                return `<div class="gs-field${offCls}"${offTitle}><label for="${id}">${label}${tag}</label><select id="${id}" data-k="${key}"${dis}>${opts.options.map(o => `<option value="${esc(o[0])}" ${String(value) === String(o[0]) ? 'selected' : ''}>${esc(o[1])}</option>`).join('')}</select></div>`;
            }
            if (type === 'textarea') {
                const body = `<textarea id="${id}" data-k="${key}" rows="${opts.rows || 4}" spellcheck="false"${dis}>${esc(value)}</textarea>`;
                const ctrl = opts.varBtn ? `<div class="gs-varwrap">${body}<button type="button" class="ghost-btn small" data-var-field="${key}" title="Insert Variable"${dis}>{ }</button></div>` : body;
                return `<div class="gs-field wide${offCls}"${offTitle}><label for="${id}">${label}${tag}</label>${ctrl}${opts.hint ? `<div class="gs-hint">${opts.hint}</div>` : ''}</div>`;
            }
            const attrs = type === 'number' ? `step="${opts.step || 1}" ${opts.min != null ? `min="${opts.min}"` : ''} ${opts.max != null ? `max="${opts.max}"` : ''}` : 'spellcheck="false"';
            const ph = opts.placeholder != null ? ` placeholder="${esc(opts.placeholder)}"` : '';
            const inp = `<input id="${id}" type="${type === 'color' ? 'color' : type}" data-k="${key}" value="${esc(value)}" ${attrs}${ph}${dis}/>`;
            const ctrl = opts.varBtn ? `<div class="gs-varwrap">${inp}<button type="button" class="ghost-btn small" data-var-field="${key}" title="Insert Variable"${dis}>{ }</button></div>` : inp;
            return `<div class="gs-field ${opts.wide ? 'wide' : ''}${offCls}"${offTitle}><label for="${id}">${label}${tag}</label>${ctrl}${opts.hint ? `<div class="gs-hint">${opts.hint}</div>` : ''}</div>`;
        },

        imagePicker(label, key, imageId, opts) {
            opts = opts || {};
            const url = this.imageUrl(imageId);
            const im = imageId && this.project.images[imageId];
            const tag = opts.tag ? `<span class="gs-tag">${esc(opts.tag)}</span>` : '';
            return `<div class="gs-field wide"><label>${label}${tag}</label>
                <div class="gs-imgpick">
                  <div class="gs-imgthumb" style="${url ? `background-image:url('${url}')` : ''}">${url ? '' : 'none'}</div>
                  <div class="gs-imgmeta">${im ? `${esc(im.name)}<br><em>${im.w} × ${im.h}</em>` : '<em>No picture</em>'}</div>
                  <button class="ghost-btn" data-pick="${key}">Choose…</button>
                  ${/^(image|hoverImage|offImage|offHoverImage)$/.test(key) && this.element() && this.element().type === 'button' && GS.Presets ? `<button class="ghost-btn" data-gen-pick="${key}" data-gen-tab="presets" title="Ready-made look, shape or icon for this picture">Preset…</button>` : ''}
                  ${url ? `<button class="icon-btn small danger" data-clear="${key}" title="Remove"><svg><use href="#g-close"/></svg></button>` : ''}
                </div></div>`;
        },

        /* ───────────── groups (Layers) ───────────── */

        /** the group shown in Properties: picked in Layers and still exactly the selection */
        activeGroupDef() {
            if (!this.activeGroup) return null;
            const m = this.menu();
            const g = (m.groups || []).find(x => x.id === this.activeGroup);
            if (!g) return null;
            const members = m.elements.filter(e => e.group === g.id).map(e => e.id);
            const sel = this.selIds();
            return members.length && members.length === sel.length && members.every(id => sel.includes(id)) ? g : null;
        },

        /** page settings: the project's components, to put on this page */
        componentsHtml() {
            const comps = this.project.components || [];
            let h = `<div class="gs-section"><div class="gs-sec-head">Components (${comps.length})</div>`;
            if (!comps.length) h += `<div class="gs-hint">Group elements, then <b>Make component</b> in the group's settings to reuse them on other pages.</div>`;
            comps.forEach(c => {
                const n = M.componentUses(this.project, c.id).length;
                h += `<div class="gs-comp-row"><span title="${esc(c.name)}">◆ ${esc(c.name)} <em class="gs-hint">· ${n} use${n === 1 ? '' : 's'}</em></span>
                    <button class="ghost-btn small" data-action="insert-component" data-insert-component="${esc(c.id)}">Insert</button>
                    ${n ? '' : `<button class="icon-btn small danger" data-action="delete-component" data-delete-component="${esc(c.id)}" title="Delete (not used)"><svg><use href="#g-close"/></svg></button>`}</div>`;
            });
            return h + `</div>`;
        },

        groupBounds(gid) {
            const els = this.menu().elements.filter(e => e.group === gid);
            if (!els.length) return null;
            const x = Math.min(...els.map(e => e.x)), y = Math.min(...els.map(e => e.y));
            return { x, y, w: Math.max(...els.map(e => e.x + e.w)) - x, h: Math.max(...els.map(e => e.y + e.h)) - y };
        },

        selectGroup(gid) {
            const m = this.menu();
            const ids = m.elements.filter(e => e.group === gid).map(e => e.id);
            if (!ids.length) return;
            this.setSel(ids);
            this.activeGroup = gid;
            this.renderAll();
        },

        /** Ctrl+G: the selection becomes one group, its layers kept together at the top member's place */
        groupSelection() {
            const m = this.menu();
            const els = this.selElements();
            if (!els.length) return;
            if (els.length > 1 && els.every(e => e.group && e.group === els[0].group)
                && m.elements.filter(e => e.group === els[0].group).length === els.length) {
                return this.selectGroup(els[0].group);
            }
            this.checkpoint();
            m.groups = m.groups || [];
            const used = new Set(m.groups.map(g => g.name));
            let n = m.groups.length + 1;
            while (used.has('Group ' + n)) n++;
            const g = { id: M.uid('g'), name: 'Group ' + n, collapsed: false, visibility: [] };
            m.groups.push(g);
            const top = Math.max(...els.map(e => m.elements.indexOf(e)));
            const rest = m.elements.filter(e => !els.includes(e));
            const before = m.elements.slice(0, top + 1).filter(e => !els.includes(e)).length;
            els.forEach(e => { e.group = g.id; });
            rest.splice(before, 0, ...els);
            m.elements = rest;
            M.pruneGroups(m);
            this.setSel(els.map(e => e.id));
            this.activeGroup = g.id;
            this.changed();
            GS.toast(`${g.name}: ${els.length} element(s). Its PAPI conditions apply to all of them.`, 'ok');
        },

        /** Ctrl+Shift+G: members go back to plain layers, each keeping the group's conditions */
        ungroup(gid) {
            const m = this.menu();
            const g = (m.groups || []).find(x => x.id === gid);
            if (!g) return;
            this.checkpoint();
            const members = m.elements.filter(e => e.group === gid);
            members.forEach(e => {
                if (g.visibility.length) e.visibility = g.visibility.map(c => Object.assign({}, c)).concat(e.visibility || []);
                e.group = '';
            });
            m.groups = m.groups.filter(x => x.id !== gid);
            this.setSel(members.map(e => e.id));
            this.changed();
        },

        ungroupSelection() {
            const gid = this.activeGroup || (this.element() && this.element().group);
            if (gid) this.ungroup(gid);
        },

        groupPropsHtml(g) {
            const m = this.menu();
            const n = m.elements.filter(e => e.group === g.id).length;
            const visOps = [['==', 'Equals (==)'], ['!=', 'Not Equals (!=)'], ['>=', '>='], ['<=', '<='], ['>', '>'], ['<', '<'], ['contains', 'Contains'], ['!contains', 'Not Contains'], ['empty', 'Is Empty'], ['!empty', 'Not Empty'], ['perm', 'Has Permission']];
            let h = `<div class="gs-prop-title"><svg><use href="#g-layers"/></svg>Group · ${n} element${n === 1 ? '' : 's'}</div>`;
            h += `<div class="gs-section">${this.field('Name', 'group.name', g.name, { wide: true })}</div>`;
            h += `<div class="gs-section"><div class="gs-sec-head gs-head-row"><span>PAPI Visibility for the group (${g.visibility.length})</span><button class="ghost-btn small" data-action="add-gvis"><span>+ Add Condition</span></button></div>`;
            g.visibility.forEach((vc, idx) => {
                h += `<div class="gs-vis-row">
                    <div class="gs-vis-head"><span>AND Condition #${idx + 1}</span><button type="button" class="icon-btn small danger" data-del-gvis="${idx}" title="Remove">×</button></div>
                    ${this.field(vc.op === 'perm' ? 'Permission Node' : 'PAPI Placeholder', `gvis.${idx}.papi`, vc.papi || '', { wide: true, varBtn: vc.op !== 'perm', placeholder: vc.op === 'perm' ? 'kaizer.vip' : '%mmocore_level%' })}
                    <div class="gs-grid2">${this.field('Operator', `gvis.${idx}.op`, vc.op || '==', { type: 'select', options: visOps })}${['empty', '!empty', 'perm'].includes(vc.op) ? '<div></div>' : this.field('Compare Value', `gvis.${idx}.value`, vc.value || '', { placeholder: '10' })}</div>
                    ${this.field('Invert result (NOT)', `gvis.${idx}.invert`, !!vc.invert, { type: 'checkbox' })}
                </div>`;
            });
            h += `<div class="gs-hint">${g.visibility.length ? 'Every element of the group shows only when all of these pass (and its own conditions, if any).' : 'Add a condition here once instead of on each element (Java &amp; Bedrock).'}</div></div>`;
            const comp = g.component && (this.project.components || []).find(c => c.id === g.component);
            if (comp) {
                const uses = M.componentUses(this.project, comp.id).length;
                h += `<div class="gs-section"><div class="gs-sec-head">Component</div>
                    <div class="gs-hint"><b>${esc(comp.name)}</b> · used ${uses} time${uses === 1 ? '' : 's'}. Edit any use and every other one updates (each keeps its own place, hide / lock and group conditions).</div>
                    <div class="gs-row-actions"><button class="ghost-btn small" data-action="detach-component" title="This use stops following the component">Detach</button></div></div>`;
            } else {
                h += `<div class="gs-section"><div class="gs-sec-head">Component</div>
                    <div class="gs-hint">Use this group on other pages (a header, a nav bar, a player card) and edit it once.</div>
                    <div class="gs-row-actions"><button class="ghost-btn small" data-action="make-component"><span>Make component</span></button></div></div>`;
            }
            const r = M.normRepeat(g.repeat);
            h += `<div class="gs-section"><div class="gs-sec-head gs-head-row"><span>Repeat (list / grid)</span>${r.count > 1 ? '<button class="ghost-btn small" data-action="repeat-fit" title="Step = the group size + 4 px">Fit step</button>' : ''}</div>
                <div class="gs-grid3">${this.field('Copies', 'grepeat.count', r.count, { type: 'number', min: 1, max: 100 })}${this.field('Per row', 'grepeat.cols', r.cols, { type: 'number', min: 1, max: 100 })}${this.field('First {i}', 'grepeat.start', r.start, { type: 'number' })}</div>
                ${r.count > 1 ? `<div class="gs-grid2">${this.field('Step X (px)', 'grepeat.dx', r.dx, { type: 'number' })}${this.field('Step Y (px)', 'grepeat.dy', r.dy, { type: 'number' })}</div>` : ''}
                <div class="gs-hint">Draws the group several times. Write <code>{i}</code> in texts, placeholders, items, actions or conditions: it becomes 1, 2, 3… in each copy (<code>{i0}</code> starts at 0). E.g. a top-10 list: <code>%ajlb_lb_kills_{i}_alltime_name%</code>.</div></div>`;
            h += `<div class="gs-section gs-row-actions">
                    <button class="ghost-btn" data-action="ungroup" title="Ctrl+Shift+G — each element keeps the group's conditions"><span>Ungroup</span></button>
                  </div>`;
            return h;
        },

        /* ───────────── roulette reward pool ───────────── */

        /** Weight share of each reward (what the spin picks when the player wins) */
        rewardShares(rws) {
            const total = rws.reduce((s, r) => s + Math.max(0.01, M.num(r.weight, 10)), 0) || 1;
            return rws.map(r => Math.max(0.01, M.num(r.weight, 10)) / total * 100);
        },

        rewardPoolHtml(e, rws) {
            const open = this.rewardOpen && this.rewardOpen.el === e.id ? this.rewardOpen.idx : -1;
            const shares = this.rewardShares(rws);
            const total = rws.reduce((s, r) => s + Math.max(0.01, M.num(r.weight, 10)), 0);
            const pct = v => (v >= 10 ? v.toFixed(0) : v >= 1 ? v.toFixed(1) : v.toFixed(2)) + '%';
            let h = `<div class="gs-section"><div class="gs-sec-head gs-head-row"><span>Rewards Pool (${rws.length})</span>
                <button class="ghost-btn small" data-action="add-reward"><svg><use href="#g-plus"/></svg><span>Add</span></button></div>`;
            h += `<div class="gs-rw-bar" title="Share of each reward">${rws.map((rw, i) => `<i style="flex:${shares[i].toFixed(3)};background:${esc(rw.color || '#3b82f6')}" title="${esc(rw.name || 'Reward')}: ${pct(shares[i])}"></i>`).join('')}</div>`;
            h += `<div class="gs-rw-sum"><span>Total weight ${+total.toFixed(2)}</span>${Math.abs(total - 100) > 0.05 ? '<button class="ghost-btn small" data-action="reward-normalize" title="Scale the weights so they add up to 100 (the chances stay the same)">Make total 100</button>' : ''}</div>`;
            h += `<div class="gs-rw-list">`;
            rws.forEach((rw, idx) => {
                const isOpen = idx === open;
                const icon = GS.Items && GS.Items.url ? GS.Items.url(rw.item) : null;
                h += `<div class="gs-rw${isOpen ? ' open' : ''}" style="--rw:${esc(rw.color || '#3b82f6')}">
                    <div class="gs-rw-head" data-reward-toggle="${idx}" title="${isOpen ? 'Collapse' : 'Edit this reward'}">
                      <span class="gs-rw-icon">${icon ? `<img src="${esc(icon)}" alt="">` : ''}</span>
                      <span class="gs-rw-name">${esc(rw.name || 'Reward')}</span>
                      <input class="gs-rw-weight" type="number" step="1" min="0.01" data-k="reward.${idx}.weight" value="${esc(rw.weight ?? 10)}" title="Weight: a higher number is picked more often">
                      <span class="gs-rw-pct">${pct(shares[idx])}</span>
                      <button class="icon-btn small" data-dup-reward="${idx}" title="Duplicate"><svg><use href="#g-copy"/></svg></button>
                      ${rws.length > 1 ? `<button class="icon-btn small danger" data-del-reward="${idx}" title="Remove"><svg><use href="#g-close"/></svg></button>` : ''}
                    </div>`;
                if (isOpen) h += this.rewardDetailHtml(rw, idx);
                h += `</div>`;
            });
            h += `</div><div class="gs-hint">Chance = weight ÷ total weight. Win Chance above is rolled first.</div></div>`;
            return h;
        },

        rewardDetailHtml(rw, idx) {
            const preset = REWARD_RARITIES.find(r => r[1].toLowerCase() === String(rw.color || '').toLowerCase());
            const give = parseRewardGive(rw);
            let h = `<div class="gs-rw-body">
                <div class="gs-grid2">${this.field('Name', `reward.${idx}.name`, rw.name || '')}${this.field('Rarity', `reward.${idx}.rarity`, preset ? preset[1] : 'custom', { type: 'select', options: REWARD_RARITIES.map(r => [r[1], r[0]]).concat([['custom', 'Custom colour']]) })}</div>
                <div class="gs-rw-itemrow">${this.field('Item', `reward.${idx}.item`, rw.item || 'minecraft:diamond')}<button class="ghost-btn small" data-pick-reward="${idx}"><span>Choose…</span></button>${this.field('Colour', `reward.${idx}.color`, rw.color || '#3b82f6', { type: 'color' })}</div>`;
            h += give
                ? `<div class="gs-grid2">${this.field('Give Amount', `reward.${idx}.amount`, give.amount, { type: 'number', min: 1, max: 6400, step: 1 })}<div class="gs-field"><label>&nbsp;</label><div class="gs-hint">Edits the give line below</div></div></div>`
                : `<div class="gs-row-actions"><button class="ghost-btn small" data-reward-give="${idx}"><svg><use href="#g-plus"/></svg><span>Give this item</span></button></div>`;
            h += this.field('Win Actions (one per line)', `reward.${idx}.actions`, (rw.actions || []).join('\n'), { type: 'textarea', rows: 3 });
            return h + `</div>`;
        },

        /** Picking another item: follow it in the give line, and in the name while that was still the old item's */
        setRewardItem(rw, id) {
            const oldItem = rw.item;
            const oldName = prettyItemName(oldItem);
            rw.item = id;
            const give = parseRewardGive(rw);
            const vn = vanillaItem(id);
            if (give && vn) rw.actions[give.line] = `console:give %player_name% ${vn} ${give.amount}`;
            if (!rw.name || rw.name === 'New Prize' || rw.name === oldName) rw.name = prettyItemName(id) || rw.name;
            if (oldItem !== id && rw.actions) {
                const on = oldName, nn = prettyItemName(id);
                if (on && nn) rw.actions = rw.actions.map(a => /^message:/i.test(a) ? a.split(on).join(nn) : a);
            }
        },

        /** Map element on the canvas: a made-up map in the element's shape (the server draws the real one) */
        renderMap(d, e) {
            if (!GS._mapPreview) {
                const n = 32, cv = document.createElement('canvas');
                cv.width = n; cv.height = n;
                const g = cv.getContext('2d');
                for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) {
                    const lake = (x - 8) * (x - 8) + (y - 22) * (y - 22) < 30;
                    const path = Math.abs(y - (x * 0.6 + 4)) < 1;
                    const h = Math.abs((Math.sin(x * 12.9898 + y * 78.233) * 43758.5453) % 1);
                    const sh = ((x + y) & 1) ? 0 : 12;
                    g.fillStyle = lake ? `rgb(${52 + sh},${52 + sh},230)` : path ? 'rgb(160,130,90)' : h < 0.12 ? 'rgb(0,100,0)' : `rgb(${100 + sh},${150 + sh},44)`;
                    g.fillRect(x, y, 1, 1);
                }
                GS._mapPreview = cv.toDataURL();
            }
            const circle = e.mapShape === 'circle';
            const hex = (h, a) => { const c = String(h || '#000000').replace('#', ''); const v = (i) => parseInt(c.substr(i, 2), 16) || 0; return `rgba(${v(0)},${v(2)},${v(4)},${a})`; };
            const inner = document.createElement('div');
            inner.style.cssText = `position:absolute;inset:0;overflow:hidden;border-radius:${circle ? '50%' : '0'};background:${hex(e.mapBgColor, e.mapBgAlpha == null ? 0.45 : e.mapBgAlpha)};`;
            const img = document.createElement('img');
            img.src = GS._mapPreview;
            img.draggable = false;
            img.style.cssText = 'width:100%;height:100%;image-rendering:pixelated;display:block;';
            inner.appendChild(img);
            if (e.mapCenter !== 'point') {
                // the player arrow (in game it turns the way the player faces)
                const arrow = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
                arrow.setAttribute('viewBox', '0 0 32 32');
                arrow.style.cssText = 'position:absolute;left:45.3%;top:45.3%;width:9.4%;height:9.4%;pointer-events:none;';
                arrow.innerHTML = '<path d="M16 3 L26 28 L16 22 L6 28 Z" fill="#fff" stroke="#1e1e1e" stroke-width="2" stroke-linejoin="round"/>';
                inner.appendChild(arrow);
            }
            if (circle) {
                // as in game (gs_export bedrockMap): map inside 88.7% of the box, a ring covers 88.7%..103%
                inner.style.inset = '5.65%';
                inner.style.boxShadow = `0 0 0 ${(0.0722 * e.w).toFixed(2)}px ${e.mapBorder !== false ? (e.mapBorderColor || '#d9d9d9') : (e.mapBgColor || '#000000')}`;
            } else if (e.mapBorder !== false) inner.style.boxShadow = `0 0 0 2px ${e.mapBorderColor || '#d9d9d9'}`;
            if (e.mapMode === 'world') {
                // as exported: map box, then a 2 px gap and the 7 px position bars (5 each) under and right of it
                inner.style.inset = '0 9px 9px 0';
                inner.style.borderRadius = '0';
                const bars = document.createElement('div');
                bars.style.cssText = 'position:absolute;inset:0;pointer-events:none;';
                for (let j = 0; j < 5; j++) {
                    const on = j === 2 ? (e.mapBorderColor || '#d9d9d9') : 'rgba(38,46,61,0.9)';
                    bars.insertAdjacentHTML('beforeend', `<span style="position:absolute;bottom:0;height:7px;left:calc((100% - 9px) * ${j / 5} + 1px);width:calc((100% - 9px) / 5 - 2px);background:${on}"></span>`
                        + `<span style="position:absolute;right:0;width:7px;top:calc((100% - 9px) * ${j / 5} + 1px);height:calc((100% - 9px) / 5 - 2px);background:${on}"></span>`);
                }
                d.appendChild(bars);
            }
            d.appendChild(inner);
        },

        renderProps() {
            const box = $('#gs-props');
            const e = this.element();
            if (this.previewMode) { box.innerHTML = this.previewValuesHtml(); return; }
            if (this.propsMode === 'cursor') { box.innerHTML = this.cursorPropsHtml(); return; }
            if (!e) { box.innerHTML = this.menuPropsHtml() + this.componentsHtml(); return; }
            const ag = this.activeGroupDef();
            if (ag) { box.innerHTML = this.groupPropsHtml(ag) + (this.isMulti() ? this.multiPropsHtml() : ''); return; }
            if (this.isMulti()) { box.innerHTML = this.multiPropsHtml(); return; }
            const m = this.menu();
            const isMouse = GS.Mouse && GS.Mouse.isMouse(m);
            const offWhy = isMouse ? GS.Mouse.elementOff(e, m) : '';
            const hasAct = e.type === 'button' || e.type === 'input' || e.type === 'control';
            const tab = (!['general', 'actions', 'effects'].includes(this.propTab) || (this.propTab === 'actions' && !hasAct)) ? 'general' : this.propTab;
            let h = `<div class="gs-prop-title"><svg><use href="${{ image: '#g-image', button: '#g-button', text: '#g-text', player_head: '#g-head', player_model: '#g-model', item: '#g-item', custom_model: '#g-cmodel', input: '#g-input', roulette: '#g-roulette', scroll_area: '#g-scroll', map: '#g-map' }[e.type]}"/></svg>${{ image: 'Image', button: 'Button', text: 'Text', player_head: 'Player Head', player_model: 'Player Model', item: 'Item', custom_model: '3D Model', input: 'Input Box', roulette: 'Crate Roulette', scroll_area: 'Scroll / Map Area', map: 'Map' }[e.type]}</div>`;
            if (this.isPanel(e)) h = '<div class="gs-prop-title"><svg><use href="#g-panel"/></svg>Panel</div>';
            if (offWhy) h += `<div class="gs-mouse-warn"><b>Not shown in Real mouse (Java)</b><span>${esc(offWhy)} It stays on Bedrock.</span></div>`;
            h += `<div class="gs-prop-tabs">
                <button type="button" class="gs-prop-tab ${tab === 'general' ? 'active' : ''}" data-prop-tab="general">General</button>
                ${hasAct ? `<button type="button" class="gs-prop-tab ${tab === 'actions' ? 'active' : ''}" data-prop-tab="actions">Actions</button>` : ''}
                <button type="button" class="gs-prop-tab ${tab === 'effects' ? 'active' : ''}" data-prop-tab="effects">Effects</button>
            </div>`;

            if (tab === 'general') {
                h += `<div class="gs-section">`;
                h += this.field('Name', 'name', e.name, { wide: true });
                h += `<div class="gs-grid4">${this.field('X', 'x', e.x, { type: 'number' })}${this.field('Y', 'y', e.y, { type: 'number' })}${this.field('W', 'w', e.w, { type: 'number', min: 1 })}${this.field('H', 'h', e.h, { type: 'number', min: 1 })}</div>`;
                h += this.field('Lock on canvas (prevent accidental drag)', 'locked', !!e.locked, { type: 'checkbox' });
                h += `</div>`;
                if (e.type === 'image' || e.type === 'button') h += this.panelPropsHtml(e);
                if (e.type === 'button') {
                    h += `<div class="gs-section"><div class="gs-sec-head">Toggle Switch (ON / OFF)</div>
                          ${this.field('Toggle variable (blank = disabled)', 'toggleVar', e.toggleVar || '', { wide: true, placeholder: 'e.g. setting_tpa' })}
                          ${this.field('Sync state from PAPI (optional)', 'togglePapi', e.togglePapi || '', { wide: true, varBtn: true, placeholder: 'e.g. %essentials_tptoggle%' })}
                          ${(e.toggleVar || e.togglePapi) ? `
                          ${e.togglePapi ? this.field('ON match value (blank = true/yes/on/1)', 'toggleOnValue', e.toggleOnValue || '', { wide: true, placeholder: 'true' }) : ''}
                          ${this.field('Default ON', 'toggleDefault', e.toggleDefault !== false, { type: 'checkbox' })}
                          ${this.isStyled(e) && e.gen.offPic === e.offImage ? '<div class="gs-hint">The OFF look is made for you from the style above.</div>'
                            : this.imagePicker('OFF picture', 'offImage', e.offImage) + this.imagePicker('OFF hover picture', 'offHoverImage', e.offHoverImage, isMouse ? { tag: 'Bedrock only' } : null)}
                          ${this.field('Actions when turned ON (one per line)', 'onActions', (e.onActions || []).join('\n'), { type: 'textarea', rows: 2 })}
                          ${this.field('Actions when turned OFF (one per line)', 'offActions', (e.offActions || []).join('\n'), { type: 'textarea', rows: 2 })}` : ''}</div>`;
                    const liveBtn = isMouse && GS.Mouse.isLiveText(e);
                    h += `<div class="gs-section"><div class="gs-sec-head">Label</div>
                          ${this.field('Text', 'label', e.label, { wide: true, varBtn: true, hint: '&amp; colour codes and {variables} work' })}
                          <div class="gs-grid2">${this.field('Colour', 'labelColor', e.labelColor || '#ffffff', { type: 'color' })}${this.field('Size', 'labelScale', liveBtn ? 1 : e.labelScale, { type: 'number', step: 0.25, min: 0.25, off: liveBtn ? 'Live text on Real mouse pages is always size 1.0.' : '' })}</div>
                          ${this.field('Shadow', 'labelShadow', e.labelShadow !== false, { type: 'checkbox' })}
                          ${isMouse ? this.field('Changes in game (set by a plugin)', 'live', !!e.live, { type: 'checkbox' }) : ''}</div>`;
                }
                if (e.type === 'text') {
                    const liveTxt = isMouse && GS.Mouse.isLiveText(e);
                    h += `<div class="gs-section"><div class="gs-sec-head">Text</div>
                          ${this.field('Text', 'text', e.text, { type: 'textarea', rows: 2, varBtn: true, hint: '&amp; colour codes, {variables}, and {qty*price} math work.' })}
                          <div class="gs-grid2">${this.field('Colour', 'color', e.color || '#ffffff', { type: 'color' })}${this.field('Size', 'scale', liveTxt ? 1 : e.scale, { type: 'number', step: 0.25, min: 0.25, off: liveTxt ? 'Live text on Real mouse pages is always size 1.0.' : '' })}</div>
                          ${this.field('Align', 'align', e.align, { type: 'select', options: [['left', 'Left'], ['center', 'Center'], ['right', 'Right']] })}
                          ${this.field('Shadow', 'shadow', !!e.shadow, { type: 'checkbox' })}
                          ${isMouse ? this.field('Changes in game (set by a plugin)', 'live', !!e.live, { type: 'checkbox' }) : ''}</div>`;
                }
                if (M.isPlayer(e)) {
                    h += `<div class="gs-section"><div class="gs-sec-head">Player</div>
                          ${this.field('Whose skin', 'player', e.player, { wide: true, hint: '<code>%player_name%</code> = viewer.' })}
                          ${this.field('Hat layer (Java)', 'hat', e.hat !== false, { type: 'checkbox' })}</div>`;
                    if (e.type === 'player_model') {
                        h += `<div class="gs-section"><div class="gs-sec-head">Java 3D model</div>
                          ${this.field('Real 3D player (Mannequin)', 'java3d', e.java3d !== false, { type: 'checkbox' })}
                          ${e.java3d !== false ? `
                          ${this.field('Outfit', 'outfit', e.outfit || 'own', { type: 'select', options: [['own', 'What that player wears (armour + held items)'], ['none', 'No armour']] })}
                          <div class="gs-grid2">${this.field('Pose', 'pose', e.pose || 'standing', { type: 'select', options: [['standing', 'Standing'], ['crouching', 'Crouching']] })}${this.field('Turn', 'turn', e.turn || 'none', { type: 'select', options: [['none', 'Still'], ['spin', 'Spin'], ['cursor', 'Look at the cursor'], ['mouse', 'Turn with the cursor'], ['drag', 'Drag to turn']] })}</div>
                          <div class="gs-grid2">${this.field('Angle (°)', 'angle', e.angle || 0, { type: 'number', step: 5 })}${e.turn === 'spin' ? this.field('Spin (° / s)', 'spinSpeed', e.spinSpeed || 45, { type: 'number', step: 5, min: 1 }) : ''}</div>` : ''}</div>`;
                    }
                }
                if (e.type === 'item') {
                    const itemOff = isMouse ? 'Items on Real mouse pages are drawn as still flat icons.' : '';
                    h += `<div class="gs-section"><div class="gs-sec-head">Item</div>
                          ${this.field('Item id (supports {var} & worn slot:)', 'item', e.item, { wide: true, hint: '<code>minecraft:diamond_sword</code> · <code>itemsadder:ns:id</code> · <code>nexo:id</code> · <code>slot:head..feet</code> · <code>{item_id}</code>' })}
                          <div class="gs-row-actions">
                            <button class="ghost-btn" data-action="pick-item"><svg><use href="#g-item"/></svg><span>Choose item…</span></button>
                            <button class="ghost-btn" data-action="open-custom-assets"><span>Plugin Packs…</span></button>
                          </div>
                          <div class="gs-grid2">${this.field('Look (Java)', 'look', e.look || 'flat', { type: 'select', options: [['flat', 'Like inventory'], ['3d', '3D held item']], off: itemOff })}${this.field('Enchant glint', 'glint', !!e.glint, { type: 'checkbox', off: itemOff })}</div>
                          ${this.field('Spin (Java)', 'spin', !!e.spin, { type: 'checkbox', off: itemOff })}</div>`;
                }
                if (e.type === 'custom_model') {
                    h += `<div class="gs-section"><div class="gs-sec-head">3D Model (ModelEngine / BetterModel)</div>
                          ${this.field('Model id (or {model_id})', 'modelId', e.modelId || '', { wide: true })}
                          <div class="gs-row-actions">
                            <button class="ghost-btn" data-action="pick-model"><svg><use href="#g-cmodel"/></svg><span>Choose 3D model…</span></button>
                            <button class="ghost-btn" data-action="open-custom-assets"><span>Plugin Packs…</span></button>
                          </div>
                          ${this.field('Animation name', 'animation', e.animation || 'idle', { wide: true, placeholder: 'idle' })}
                          <div class="gs-grid2">${this.field('Scale 3D', 'scale3d', e.scale3d || 1, { type: 'number', step: 0.1, min: 0.1, max: 10 })}${this.field('Angle (°)', 'angle', e.angle || 0, { type: 'number', step: 5 })}</div>
                          <div class="gs-grid2">${this.field('Spin (Java)', 'spin', !!e.spin, { type: 'checkbox' })}${e.spin ? this.field('Spin (° / s)', 'spinSpeed', e.spinSpeed || 45, { type: 'number', step: 5, min: 1 }) : '<div></div>'}</div></div>`;
                }
                if (e.type === 'map') h += this.mapPanel(e);
                if (e.type === 'input') {
                    h += `<div class="gs-section"><div class="gs-sec-head">Interactive Input (Java + Bedrock)</div>
                          <div class="gs-grid2">${this.field('Variable name', 'varName', e.varName || 'qty', { placeholder: 'qty' })}${this.field('Input type', 'inputType', e.inputType || 'number', { type: 'select', options: [['number', 'Number'], ['slider', 'Slider'], ['text', 'Text']] })}</div>
                          ${this.field('Default value', 'defaultValue', e.defaultValue == null ? '1' : e.defaultValue, { wide: true })}
                          ${e.inputType !== 'text' ? `<div class="gs-grid3">${this.field('Min', 'min', e.min, { type: 'number', step: 1 })}${this.field('Max', 'max', e.max, { type: 'number', step: 1 })}${this.field('Step', 'step', e.step || 1, { type: 'number', step: 0.5, min: 0.01 })}</div>` : ''}
                          <div class="gs-grid2">${this.field('Prefix', 'prefix', e.prefix || '')}${this.field('Suffix', 'suffix', e.suffix || '')}</div>
                          ${this.field('Prompt title', 'promptTitle', e.promptTitle || '', { wide: true })}
                          <div class="gs-grid3">${this.field('Text', 'textColor', e.textColor || '#ffffff', { type: 'color' })}${this.field('Background', 'bgColor', e.bgColor || '#161b26', { type: 'color' })}${this.field('Border', 'borderColor', e.borderColor || '#52a0f0', { type: 'color' })}</div>
                          <div class="gs-grid2">${this.field('Text size', 'scale', e.scale || 1, { type: 'number', step: 0.25, min: 0.25 })}${this.field('Align', 'align', e.align || 'center', { type: 'select', options: [['left', 'Left'], ['center', 'Center'], ['right', 'Right']] })}</div></div>`;
                }
                if (e.type === 'control' && GS.Controls) {
                    const ck = e.controlKind || 'slider';
                    const stCount = GS.Controls.valuesOf(e).length;
                    const isNum = ck === 'slider' || ck === 'stepper';
                    const isChoice = ck === 'segmented' || ck === 'dropdown' || ck === 'picture';
                    const isBool = ck === 'switch' || ck === 'checkbox';
                    h += `<div class="gs-section"><div class="gs-sec-head">Inline Control (Updates in place)</div>
                          <div class="gs-grid2">${this.field('Control type', 'controlKind', ck, { type: 'select', options: [
                              ['slider', 'Slider (bar + arrows)'],
                              ['stepper', 'Stepper (< N >)'],
                              ['segmented', 'Segmented choices'],
                              ['dropdown', 'Dropdown list'],
                              ['switch', 'Switch (On / Off)'],
                              ['checkbox', 'Checkbox'],
                              ['picture', 'Item picture (follows a variable)']
                          ] })}${this.field('Variable name', 'varName', e.varName || 'setting', { placeholder: 'setting' })}</div>
                          ${this.field('Default value', 'defaultValue', e.defaultValue == null ? '' : e.defaultValue, { wide: true, placeholder: isBool ? 'on or off' : '' })}
                          ${isNum ? `<div class="gs-grid3">${this.field('Min', 'min', e.min, { type: 'number', step: 1 })}${this.field('Max', 'max', e.max, { type: 'number', step: 1 })}${this.field('Step', 'step', e.step || 1, { type: 'number', step: 1, min: 0.01 })}</div>
                          <div class="gs-grid2">${this.field('Unit (suffix)', 'unit', e.unit || '', { placeholder: '% or px' })}${ck === 'slider' ? this.field('Show arrows', 'showArrows', e.showArrows !== false, { type: 'checkbox' }) : '<div></div>'}</div>
                          ${ck === 'slider' ? this.field('Show value beside bar', 'showValue', e.showValue !== false, { type: 'checkbox' }) : ''}` : ''}
                          ${isChoice ? this.field(ck === 'picture' ? 'Item ids (one per line)' : 'Choices (one per line)', 'choices', (e.choices || []).join('\n'), { type: 'textarea', rows: 4, hint: ck === 'picture' ? 'Shows the item whose id is in the variable.' : 'Words and value can differ: <code>Night=midnight</code>' }) : ''}
                          ${ck !== 'picture' ? this.field('Look', 'skin', e.skin === 'pixel' ? 'pixel' : 'smooth', { type: 'select', options: [['pixel', 'Pixel (like the game)'], ['smooth', 'Smooth (rounded)']] }) : ''}
                          ${ck !== 'picture' ? this.field('Remember the player\'s choice', 'remember', !!e.remember, { type: 'checkbox' }) : ''}
                          ${ck !== 'picture' && e.remember ? this.field('Do it again when they join or respawn', 'applyOnJoin', !!e.applyOnJoin, { type: 'checkbox' }) : ''}
                          ${isBool ? `${this.field('Actions when turned ON (one per line)', 'onActions', (e.onActions || []).join('\n'), { type: 'textarea', rows: 2 })}${this.field('Actions when turned OFF (one per line)', 'offActions', (e.offActions || []).join('\n'), { type: 'textarea', rows: 2 })}` : ''}
                          ${isBool ? `<div class="gs-grid2">${this.field('On label', 'onLabel', e.onLabel != null ? e.onLabel : 'On')}${this.field('Off label', 'offLabel', e.offLabel != null ? e.offLabel : 'Off')}</div>` : ''}
                          <div class="gs-grid2">${this.field('Accent', 'accentColor', e.accentColor || '#58a6ff', { type: 'color' })}${this.field('Background', 'bgColor', e.bgColor || '#1b2434', { type: 'color' })}</div>
                          <div class="gs-grid2">${this.field('Border', 'borderColor', e.borderColor || '#3b4f73', { type: 'color' })}${this.field('Text', 'textColor', e.textColor || '#eef4ff', { type: 'color' })}</div>
                          <div class="gs-hint">${stCount} state${stCount === 1 ? '' : 's'} · Use <code>{${esc(e.varName || 'setting')}}</code> in text, tooltips or actions.</div></div>`;
                }
                if (e.type === 'roulette') {
                    const rws = Array.isArray(e.rewards) ? e.rewards : [];
                    const st = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(e.spinStyle) ? e.spinStyle : 'csgo';
                    h += `<div class="gs-section"><div class="gs-sec-head">Crate Roulette Animation</div>
                          ${this.field('Spin Style', 'spinStyle', st, { type: 'select', options: [
                              ['csgo', 'CS:GO Tape — Classic Smooth Ease-Out'],
                              ['tease', 'Near-Miss Tease — Overshoot & Pull Back'],
                              ['slot_v', 'Slot Machine — Multi-Reel Vertical'],
                              ['flash', 'Mystery Spotlight — Random Shuffle'],
                              ['flip', 'Mystery Cards — Multi-Card Pick & Flip']
                          ] })}
                          ${st === 'slot_v' ? this.field('Slot Reels (Columns)', 'reels', M.clamp(M.int(e.reels, 3), 1, 5), { type: 'select', options: [
                              ['1', '1 Reel (Single)'], ['2', '2 Reels'], ['3', '3 Reels (Classic Casino)'], ['4', '4 Reels'], ['5', '5 Reels']
                          ] }) : ''}
                          ${(st === 'flash' || st === 'flip') ? this.field('Card Count', 'cardCount', M.clamp(M.int(e.cardCount, 5), 3, 9), { type: 'select', options: [
                              ['3', '3 Cards'], ['4', '4 Cards'], ['5', '5 Cards'], ['6', '6 Cards (2 rows)'], ['7', '7 Cards (2 rows)'], ['8', '8 Cards (2 rows)'], ['9', '9 Cards (2 rows)']
                          ] }) : ''}
                          <div class="gs-grid3">${this.field('Slot Size', 'slotSize', e.slotSize || 44, { type: 'number', min: 16, max: 128 })}${this.field('Gap (px)', 'slotGap', e.slotGap ?? 6, { type: 'number', min: 0, max: 32 })}${this.field('Spin Time (s)', 'durationSec', e.durationSec || 4.2, { type: 'number', step: 0.5, min: 1, max: 60 })}</div>
                          <div class="gs-grid2">${this.field('Win Chance (%)', 'winChance', e.winChance != null ? e.winChance : (st === 'slot_v' && M.int(e.reels, 3) >= 2 ? 65 : 100), { type: 'number', step: 5, min: 1, max: 100 })}${this.field('Needle', 'pointerColor', e.pointerColor || '#ff4d4f', { type: 'color' })}</div>
                          <div class="gs-grid2">${this.field('Background', 'bgColor', e.bgColor || '#0d111a', { type: 'color' })}${this.field('Border', 'borderColor', e.borderColor || '#e5a43a', { type: 'color' })}</div>
                          <div class="gs-grid2">${this.field('Tick Sound', 'tickSound', e.tickSound || '')}${this.field('Win Sound', 'winSound', e.winSound || '')}</div>
                          <div class="gs-grid2">${this.field('Lose Sound', 'loseSound', e.loseSound || 'minecraft:entity.villager.no;1.0;0.82')}${this.field('Lose Message', 'loseMessage', e.loseMessage != null ? e.loseMessage : '&c&lMISS! &7No match this time — try again!')}</div>
                          <div class="gs-row-actions">
                            <button class="primary-btn small" data-action="test-spin"><svg><use href="#g-play"/></svg><span>Test Spin</span></button>
                            <button class="ghost-btn small" data-action="fit-roulette" title="Resize frame to match selected spin style"><span>Fit Frame</span></button>
                            <button class="ghost-btn small" data-action="add-spin-btn"><span>+ SPIN Button</span></button>
                          </div></div>`;
                    h += this.rewardPoolHtml(e, rws);
                }
                if (e.type === 'scroll_area') {
                    const off = this.scrollOffset(e.id);
                    h += `<div class="gs-section"><div class="gs-sec-head">Scrollable / 2D Map Viewport</div>
                          ${this.field('Scroll Mode', 'scrollMode', e.scrollMode || 'pan2d', { type: 'select', options: [['pan2d', '2D Panning Map / Skill Tree (drag or arrows)'], ['vertical', 'Vertical Scroll List (mouse wheel / swipe)'], ['horizontal', 'Horizontal Scroll Strip']] })}
                          <div class="gs-grid3">${this.field('Content W', 'contentW', e.contentW || Math.max(e.w, 720), { type: 'number', min: e.w })}${this.field('Content H', 'contentH', e.contentH || Math.max(e.h, 480), { type: 'number', min: e.h })}${this.field('Wheel Step', 'stepPx', e.stepPx || 28, { type: 'number', min: 4, max: 200 })}</div>
                          <div class="gs-grid2">${this.field('Background', 'bgColor', e.bgColor || '#0e131f', { type: 'color' })}${this.field('Border', 'borderColor', e.borderColor || '#3a8ee6', { type: 'color' })}</div>
                          ${this.field('Show Scrollbar', 'showScrollbar', e.showScrollbar !== false, { type: 'checkbox' })}
                          <div class="gs-grid2">${this.field('Preview Scroll X', `scrollPreview.${e.id}.x`, off.x, { type: 'number', min: 0 })}${this.field('Preview Scroll Y', `scrollPreview.${e.id}.y`, off.y, { type: 'number', min: 0 })}</div>
                          <div class="gs-row-actions"><button class="ghost-btn small" data-action="assign-scroll-children"><span>Assign elements inside box</span></button></div></div>`;
                }
            } else if (tab === 'actions' && hasAct) {
                const navCurRaw = (e.actions || []).map(s => String(s).trim()).find(s => /^open:/.test(s) || s === 'back' || s === 'close' || s === 'next' || s === 'prev') || '';
                const navCur = /^open:([^?]+)/.exec(navCurRaw) ? 'open:' + /^open:([^?]+)/.exec(navCurRaw)[1].trim() : navCurRaw;
                const linkOpts = [['', '(No quick link)'], ['back', '← Back'], ['next', '▶ Next page'], ['prev', '◀ Prev page'], ['close', '✕ Close']]
                    .concat(this.project.menus.map(mm => ['open:' + mm.id, `Open: ${mm.title || mm.id} (${mm.id})`]));
                const openTarget = /^open:([^?]+)/.exec(navCurRaw);
                const canJump = openTarget && this.project.menus.some(mm => mm.id === openTarget[1].trim());
                h += `<div class="gs-section"><div class="gs-sec-head">Quick Navigation</div>
                      ${this.field('Quick link', 'quickLink', navCur, { type: 'select', options: linkOpts })}
                      <div class="gs-row-actions">
                        ${canJump ? `<button class="ghost-btn small" data-action="jump-link"><span>Go → ${esc(openTarget[1].trim())}</span></button>` : ''}
                        <button class="ghost-btn small" data-action="create-link"><span>+ New page</span></button>
                        <button class="ghost-btn small" data-action="link-confirm"><span>+ Ask Confirm</span></button>
                      </div></div>`;
                const badActs = isMouse ? GS.Mouse.badActions(e) : [];
                if (badActs.length) {
                    h += `<div class="gs-mouse-warn"><b>Action has no effect in Real mouse</b><span><code>${esc(badActs.join(', '))}</code> only works on Hologram pages.</span></div>`;
                }
                h += `<div class="gs-section"><div class="gs-sec-head">Click / Submit Actions</div>
                      ${GS.ActionBuilder ? GS.ActionBuilder.renderHtml(e, this) : this.field('Actions', 'actions', (e.actions || []).join('\n'), { type: 'textarea', rows: 4 })}
                      ${e.type === 'button' ? this.field('Close the menu after clicking', 'closeOnClick', !!e.closeOnClick, { type: 'checkbox' }) : ''}</div>`;
            } else if (tab === 'effects') {
                const scrollAreas = e.type !== 'scroll_area' ? this.menu().elements.filter(x => x.type === 'scroll_area') : [];
                if (scrollAreas.length) {
                    h += `<div class="gs-section">${this.field('Inside Scroll / Map Area', 'scrollGroup', e.scrollGroup || '', { type: 'select', options: [['', '(Fixed on screen)']].concat(scrollAreas.map(a => [a.id, `${a.name || a.id} (${a.scrollMode})`])), off: isMouse ? 'Scroll areas need a Hologram page.' : '' })}</div>`;
                }
                if (e.type === 'image' || e.type === 'button') {
                    h += `<div class="gs-section">${this.detailField(e)}</div>`;
                    if (e.type === 'image' && e.gen) {
                        const g = e.gen, what = g.kind === 'icon' ? 'icon' : g.kind === 'preset' ? 'preset' : 'shape';
                        h += `<div class="gs-section"><button class="ghost-btn" data-action="edit-gen"><svg><use href="#g-${what === 'preset' ? 'button' : what}"/></svg><span>Edit ${what}…</span></button></div>`;
                    }
                    h += this.framesHtml(e);
                }
                if (M.isPlayer(e)) {
                    const db = M.dollBox(e), ds = e.dollSize || ['', ''], dof = e.dollOffset || ['', ''];
                    h += `<div class="gs-section"><div class="gs-sec-head">Bedrock 3D model</div>
                          ${e.type === 'player_model' ? this.field('Renderer on Bedrock', 'bedrockRenderer', e.bedrockRenderer || 'auto', { type: 'select', options: [
                              ['auto', 'Auto (Live Player w/ armor, Paper Doll if Drag)'],
                              ['live', 'Live Player (Inventory — armor & held item)'],
                              ['doll', 'Paper Doll (Pause — skin only, 360° drag)']
                          ] }) : ''}
                          <div class="gs-grid2">${this.field('Doll W', 'dollSize.0', ds[0], { placeholder: String(db.size[0]) })}${this.field('Doll H', 'dollSize.1', ds[1], { placeholder: String(db.size[1]) })}</div>
                          <div class="gs-grid2">${this.field('Doll X', 'dollOffset.0', dof[0], { placeholder: String(db.offset[0]) })}${this.field('Doll Y', 'dollOffset.1', dof[1], { placeholder: String(db.offset[1]) })}</div></div>`;
                }
                if (e.type === 'item' || e.type === 'custom_model') {
                    h += `<div class="gs-section"><div class="gs-sec-head">Bedrock &amp; Hitbox</div>
                          ${this.field('Bedrock texture override', 'bedrockTexture', e.bedrockTexture || '', { wide: true, placeholder: '(auto-packed on export)' })}
                          ${e.type === 'custom_model' ? `<div class="gs-grid2">${this.field('Hitbox W', 'hitboxW', e.hitboxW || 1, { type: 'number', step: 0.25, min: 0.2, max: 8 })}${this.field('Hitbox H', 'hitboxH', e.hitboxH || 2, { type: 'number', step: 0.25, min: 0.2, max: 8 })}</div>` : ''}</div>`;
                }
                if (e.type === 'button') {
                    h += `<div class="gs-section">${this.field('Hover sound (optional)', 'hoverSound', e.hoverSound || '', { wide: true, off: isMouse ? 'Real mouse windows have no hover sound.' : '' })}</div>`;
                }
                if (['button', 'item', 'player_head', 'player_model', 'custom_model', 'input', 'roulette', 'scroll_area'].includes(e.type)) {
                    h += `<div class="gs-section">${this.field('Tooltip (hover popup, Java)', 'tooltip', e.tooltip || '', { type: 'textarea', rows: 2 })}</div>`;
                }
                const vis = Array.isArray(e.visibility) ? e.visibility : [];
                const visOps = [['==', 'Equals (==)'], ['!=', 'Not Equals (!=)'], ['>=', '>='], ['<=', '<='], ['>', '>'], ['<', '<'], ['contains', 'Contains'], ['!contains', 'Not Contains'], ['empty', 'Is Empty'], ['!empty', 'Not Empty'], ['perm', 'Has Permission']];
                h += `<div class="gs-section"><div class="gs-sec-head gs-head-row"><span>PAPI Visibility (${vis.length})</span><button class="ghost-btn small" data-action="add-vis"><span>+ Add Condition</span></button></div>`;
                vis.forEach((vc, idx) => {
                    h += `<div class="gs-vis-row">
                        <div class="gs-vis-head"><span>AND Condition #${idx + 1}</span><button type="button" class="icon-btn small danger" data-del-vis="${idx}" title="Remove">×</button></div>
                        ${this.field(vc.op === 'perm' ? 'Permission Node' : 'PAPI Placeholder', `vis.${idx}.papi`, vc.papi || '', { wide: true, varBtn: vc.op !== 'perm', placeholder: vc.op === 'perm' ? 'kaizer.vip' : '%mmocore_level%' })}
                        <div class="gs-grid2">${this.field('Operator', `vis.${idx}.op`, vc.op || '==', { type: 'select', options: visOps })}${['empty', '!empty', 'perm'].includes(vc.op) ? '<div></div>' : this.field('Compare Value', `vis.${idx}.value`, vc.value || '', { placeholder: '10' })}</div>
                        ${this.field('Invert result (NOT)', `vis.${idx}.invert`, !!vc.invert, { type: 'checkbox' })}
                    </div>`;
                });
                const eg = M.groupOf(this.menu(), e);
                if (eg) h += `<div class="gs-hint">In group <b>${esc(eg.name)}</b>${eg.visibility.length ? ` — its ${eg.visibility.length} condition(s) apply too` : ''}. <button class="link-btn" data-select-group="${esc(eg.id)}">Edit group</button></div>`;
                if (!vis.length && !(eg && eg.visibility.length)) h += `<div class="gs-hint">Always visible. Add PAPI conditions to show/hide dynamically in game (Java &amp; Bedrock).</div>`;
                h += `</div>`;
                h += this.motionHtml(e);
            }

            h += `<div class="gs-section gs-row-actions">
                    <button class="ghost-btn" data-action="duplicate"><svg><use href="#g-copy"/></svg><span>Duplicate</span></button>
                    <button class="ghost-btn danger" data-action="delete"><svg><use href="#g-trash"/></svg><span>Delete</span></button></div>`;
            box.innerHTML = h;
            if (tab === 'actions' && GS.ActionBuilder) GS.ActionBuilder.bind(box, e, this);
        },

        /** How finely the picture is drawn in game: 1× = pixel art, 2–8× = smooth */
        detailField(e) {
            return this.field('Detail in game', 'detail', e.detail || 1, {
                type: 'select', options: [['1', '1× — pixel art (sharp pixels)'], ['2', '2× — smoother'], ['4', '4× — smooth (photos, 2D shapes)'], ['8', '8× — very fine (big pack)']],
                hint: 'Java draws the picture this many times finer than 1 GUI pixel. Pixel art: keep 1×. Small smooth pictures (2D shapes, icons, photos): 4×. Big backgrounds: 1–2× (finer = more pieces in game). Bedrock always uses the picture as it is.'
            });
        },

        /** Animation frames of a picture (image / button face) */
        framesHtml(e) {
            const isMouse = GS.Mouse && GS.Mouse.isMouse(this.menu());
            const list = [e.image].concat(e.frames || []).filter(Boolean);
            const thumbs = list.map((id, i) => {
                const url = this.imageUrl(id);
                return `<div class="gs-frame" title="Frame ${i + 1}" style="${url ? `background-image:url('${url}')` : ''}">
                    <span>${i + 1}</span>${i > 0 ? `<button class="gs-frame-del" data-frame-del="${i - 1}" title="Remove this frame">×</button>` : ''}</div>`;
            }).join('');
            return `<div class="gs-section"><div class="gs-sec-head">Animated picture${isMouse ? '<span class="gs-tag">Bedrock only</span>' : ''}</div>
                ${list.length > 1 ? `<div class="gs-frames">${thumbs}</div>` : '<div class="gs-hint">Add more pictures (or one GIF) and they play as an animation — a spinning coin, a glowing banner…' + (isMouse ? ' (Java Real mouse uses the first frame.)' : '') + '</div>'}
                <div class="gs-row-actions">
                  <button class="ghost-btn" data-action="add-frames"><svg><use href="#g-image"/></svg><span>Add frames / GIF…</span></button>
                  ${list.length > 1 ? '<button class="ghost-btn danger" data-action="clear-frames"><span>Clear</span></button>' : ''}
                </div>
                ${list.length > 1 ? this.field('Frames a second', 'fps', e.fps || 8, { type: 'number', min: 1, max: 20, hint: 'Java changes frames on server ticks (at most 20 a second). Bedrock plays them itself.' }) : ''}
            </div>`;
        },

        /** Motion of one element */
        motionHtml(e) {
            const Mo = GS.Motion;
            const isMouse = GS.Mouse && GS.Mouse.isMouse(this.menu());
            const em = Object.assign(Mo.elementDefaults(e.type), e.motion || {});
            const menuCascade = (this.menu().motion || {}).cascade;
            const autoLabel = menuCascade && menuCascade !== 'none' ? `Follow the menu (${(Mo.INTRO[menuCascade] || ['?'])[0]})` : 'Follow the menu (no cascade)';
            let h = `<div class="gs-section"><div class="gs-sec-head gs-head-row"><span>Motion${isMouse ? '<span class="gs-tag">Bedrock only</span>' : ''}</span><button class="ghost-btn small" data-action="play-motion" title="Play in preview (P)"><svg><use href="#g-play"/></svg><span>Play</span></button></div>`;
            h += this.field('Appear', 'motion.intro', em.intro, { type: 'select', options: Mo.options(Mo.INTRO, [['auto', autoLabel], ['none', 'None — no entrance']]) });
            const cascadeOn = menuCascade && menuCascade !== 'none';
            if (em.intro !== 'none' && (em.intro !== 'auto' || cascadeOn)) {
                h += `<div class="gs-grid2">${this.field('Delay (ms)', 'motion.introDelay', em.introDelay, { type: 'number', step: 10, min: 0 })}${em.intro !== 'auto' ? this.field('Length (ms)', 'motion.introMs', em.introMs || '', { type: 'number', step: 10, min: 0 }) : ''}</div>`;
            }
            h += this.field('Loop', 'motion.loop', em.loop, { type: 'select', options: Mo.options(Mo.LOOP, [['none', 'None']]) });
            if (em.loop !== 'none') {
                h += `<div class="gs-grid2">${this.field('Strength', 'motion.loopAmount', em.loopAmount, { type: 'number', step: 0.25, min: 0 })}${this.field('One cycle (ms)', 'motion.loopMs', em.loopMs || '', { type: 'number', step: 50, min: 0 })}</div>`;
            }
            if (e.type === 'button') {
                h += `<div class="gs-grid2">${this.field('Hover', 'motion.hover', em.hover, { type: 'select', options: Mo.options(Mo.HOVER) })}${this.field('Click', 'motion.press', em.press, { type: 'select', options: Mo.options(Mo.PRESS) })}</div>`;
                h += '<div class="gs-hint">Hover and click motion are Java only (Bedrock shows the hover picture).</div>';
            }
            h += '<div class="gs-hint">Length empty = the effect\'s own speed. Bedrock plays fade, slide, rise / drop, bounce, bob, float, sway, blink and pulse; turning effects are Java only.</div>';
            return h + '</div>';
        },

        menuPropsHtml() {
            const m = this.menu();
            const isMouse = GS.Mouse && GS.Mouse.isMouse(m);
            const mo = Object.assign(GS.Motion.defaults(), m.motion || {});
            const pageOpts = [['', '(None)']].concat(this.project.menus.filter(x => x !== m).map(x => [x.id, `${x.title || x.id} (${x.id})`]));
            const presetOpts = isMouse
                ? [[`${m.width}x${m.height}`, `${m.width} × ${m.height} (now)`]].concat(GS.Mouse.PRESETS.map(pr => [`${pr.w}x${pr.h}`, pr.label]))
                : [[`${m.width}x${m.height}`, `${m.width} × ${m.height} (now)`], ['320x180', '320 × 180 — big pixels'], ['400x225', '400 × 225'], ['480x270', '480 × 270'], ['640x360', '640 × 360 — default']];
            const bdOff = isMouse && !m.bedrockBackdrop ? 'Real mouse uses the game window blur. Tick "Dim the screen on Bedrock too" to edit this for Bedrock.' : '';
            const bdTag = isMouse && m.bedrockBackdrop ? 'Bedrock only' : '';
            return `<div class="gs-prop-title">Menu page</div>
                <div class="gs-section"><div class="gs-sec-head">Java players see</div>
                  <div class="gs-mode-cards">
                    <button type="button" class="gs-mode-card ${!isMouse ? 'active' : ''}" data-java-mode="hologram"><b>Hologram</b><span>Floats in the world. Animations, 3D models, roulette, maps.</span></button>
                    <button type="button" class="gs-mode-card ${isMouse ? 'active' : ''}" data-java-mode="mouse"><b>Real mouse</b><span>A game window with a real cursor and blur. Best for shops and settings. 1.21.6+</span></button>
                  </div>
                  ${isMouse ? `${this.field('Close button text', 'menu.mouseClose', m.mouseClose || 'Close', { wide: true })}
                  ${this.field('Show the title bar', 'menu.mouseTitle', !!m.mouseTitle, { type: 'checkbox' })}` : ''}
                </div>
                <div class="gs-section">
                  ${this.field('Id', 'menu.id', m.id, { wide: true, hint: 'a-z 0-9 _ · used by <code>/kcore open ' + esc(m.id) + '</code> and <code>open:' + esc(m.id) + '</code>' })}
                  ${this.field('Title', 'menu.title', m.title, { wide: true })}
                  ${this.field('Command (optional)', 'menu.command', m.command, { wide: true, hint: 'e.g. <code>shop</code> → players type /shop' })}
                  <div class="gs-grid2">${this.field('Width', 'menu.width', m.width, { type: 'number', min: 16, max: M.MAX_SIDE })}${this.field('Height', 'menu.height', m.height, { type: 'number', min: isMouse ? 9 : 16, max: M.MAX_SIDE, step: isMouse ? 9 : 1 })}</div>
                  ${this.field('Starting values (one per line: name = value)', 'menu.vars', Object.entries(m.vars || {}).map(([k, v]) => k + ' = ' + v).join('\n'), { type: 'textarea', rows: 2, hint: 'What the page\'s own <code>{name}</code> shows before anything is picked.' })}
                  ${isMouse && m.width > GS.Mouse.SAFE_W ? `<div class="gs-mouse-warn"><b>Wider than 388 px</b><span>May overflow on small screens or Auto GUI Scale.</span><div><button type="button" class="ghost-btn small" data-action="fit-388">Fit to 388 wide</button></div></div>` : ''}
                  ${this.field('Size preset', 'menu.sizePreset', `${m.width}x${m.height}`, { type: 'select', options: presetOpts })}
                  <div class="gs-grid2">${this.field('Text refresh (ticks)', 'menu.refreshTicks', m.refreshTicks, { type: 'number', min: 0, off: isMouse ? 'Updates when opened and after each click.' : '' })}${this.field('Open sound', 'menu.openSound', m.openSound)}</div>
                </div>
                <div class="gs-section"><div class="gs-sec-head">Navigation &amp; Pagination</div>
                  <div class="gs-grid2">
                    ${this.field('Previous page (scroll ↑)', 'menu.prevPage', m.prevPage || '', { type: 'select', options: pageOpts })}
                    ${this.field('Next page (scroll ↓)', 'menu.nextPage', m.nextPage || '', { type: 'select', options: pageOpts })}
                  </div>
                  <div class="gs-row-actions">
                    <button class="ghost-btn small" data-action="add-next-page"><span>+ Add Next Page (Paginate)</span></button>
                    <button class="ghost-btn small" data-action="open-flow"><span>UI Flow…</span></button>
                  </div>
                  <div class="gs-hint">${isMouse ? 'On Real mouse pages the mouse wheel scrolls the window itself — use buttons with <code>next</code> / <code>prev</code> / <code>open:&lt;id&gt;</code>.' : 'Java players can scroll the mouse wheel to turn pages, or use buttons with <code>next</code> / <code>prev</code> / <code>open:&lt;id&gt;</code>.'}</div>
                </div>
                <div class="gs-section"><div class="gs-sec-head">Full screen</div>
                  ${isMouse ? '' : this.fullscreenNotice(m)}
                  ${this.field('Full screen on Java (as big as the screen allows)', 'menu.fullscreen', !!m.fullscreen, { type: 'checkbox', off: isMouse ? 'Real mouse pages always open in a game window.' : '' })}
                  <div class="gs-hint">Java: the menu fills about 94% of the screen height (16:9 menus fill the width too) and everything around it is dimmed. Bedrock is sized on its own: pages bigger than 480 × 270 are shrunk to fit Bedrock screens.</div>
                  <div class="gs-grid2">${this.field('Backdrop colour', 'menu.backdrop', m.backdrop || '#000000', { type: 'color', off: bdOff, tag: bdTag })}${this.field('Backdrop opacity', 'menu.backdropAlpha', m.backdropAlpha, { type: 'number', step: 0.05, min: 0, max: 1, off: bdOff, tag: bdTag })}</div>
                  ${this.field('Dim the screen on Bedrock too', 'menu.bedrockBackdrop', !!m.bedrockBackdrop, { type: 'checkbox' })}
                </div>
                <div class="gs-section"><div class="gs-sec-head gs-head-row"><span>Opening${isMouse ? '<span class="gs-tag">Bedrock only</span>' : ''}</span><button class="ghost-btn small" data-action="play-motion" title="Play in preview (P)"><svg><use href="#g-play"/></svg><span>Play</span></button></div>
                  ${this.field('Whole menu', 'menu.motion.open', mo.open, { type: 'select', options: GS.Motion.options(GS.Motion.OPEN) })}
                  ${mo.open !== 'none' ? this.field('Length (ms, empty = its own)', 'menu.motion.openMs', mo.openMs || '', { type: 'number', step: 10, min: 0 }) : ''}
                  ${this.field('Cascade (elements appear one after another)', 'menu.motion.cascade', mo.cascade, { type: 'select', options: GS.Motion.options(GS.Motion.INTRO, [['none', 'None']]) })}
                  ${mo.cascade !== 'none' ? `<div class="gs-grid2">${this.field('Gap between (ms)', 'menu.motion.cascadeGap', mo.cascadeGap, { type: 'number', step: 5, min: 0 })}${this.field('Each length (ms)', 'menu.motion.cascadeMs', mo.cascadeMs || '', { type: 'number', step: 10, min: 0 })}</div>` : ''}
                  <div class="gs-hint">Plays every time the page opens. Elements set to "Follow the menu" take part in the cascade, in layer order (bottom first). Pick an element to give it its own entrance or a loop.</div>
                </div>
                <div class="gs-section gs-note">
                  <b>Tips</b><br>
                  • 1 px here = 1 GUI pixel in game. ${isMouse ? '388 × 162 fits every screen without a scrollbar.' : '480 × 270 + Full screen = the whole screen on Java (like GUI scale 4 at 1080p).'}<br>
                  • Java: ${isMouse ? 'Real mouse opens in a native 1.21.6+ window (older players fall back to Hologram).' : 'the menu floats in front of the player; the mouse moves the cursor.'}<br>
                  • Bedrock: the same layout is shown as a form, with the real mouse / touch — automatically shrunk to fit Bedrock (at most 480 × 270).<br>
                  • Switch <b>Show as</b> in the top bar to check both looks.
                </div>`;
        },

        async switchJavaMode(nextMode) {
            const m = this.menu();
            const want = nextMode === 'mouse' ? 'mouse' : 'hologram';
            if ((m.javaMode || 'hologram') === want) return;
            if (want === 'mouse' && GS.Mouse) {
                const bad = GS.Mouse.incompatibleSummary(m);
                if (bad.length && GS.modal) {
                    const r = await GS.modal('Switch to Real mouse?',
                        `<p>These will not show for Java players in Real mouse: <b>${esc(bad.join(', '))}</b>. They stay on Bedrock.</p>`,
                        [['cancel', 'Cancel'], ['ok', 'Switch anyway', 'primary']]);
                    if (!r || r.button !== 'ok') return;
                }
            }
            this.checkpoint();
            m.javaMode = want;
            if (want === 'mouse' && GS.Mouse) {
                m.height = GS.Mouse.snapHeight(m.height);
            }
            this.changed();
        },

        cursorPropsHtml() {
            const p = this.project, s = p.settings;
            return `<div class="gs-prop-title"><svg><use href="#g-cursor"/></svg>Cursor &amp; in-game settings</div>
                <div class="gs-section"><div class="gs-sec-head">Java cursor</div>
                  <div class="gs-hint">Real mouse pages use the game's own cursor.</div>
                  ${this.imagePicker('Cursor picture (empty = built-in arrow)', 'cursor.image', p.cursor.image)}
                  <div class="gs-grid3">${this.field('Height', 'cursor.height', p.cursor.height, { type: 'number', min: 4, max: 64 })}${this.field('Hot X', 'cursor.hotX', p.cursor.hotX, { type: 'number' })}${this.field('Hot Y', 'cursor.hotY', p.cursor.hotY, { type: 'number' })}</div>
                  <div class="gs-hint">Hot X / Y: the pixel of the picture that clicks (0, 0 = top-left tip).</div>
                </div>
                <div class="gs-section"><div class="gs-sec-head">Java hologram</div>
                  ${this.field('Lock the camera (mouse moves a cursor — needs PacketEvents)', 'settings.cameraLock', s.cameraLock !== false, { type: 'checkbox' })}
                  <div class="gs-hint">Off: the camera turns and the crosshair is the cursor.</div>
                  <div class="gs-grid3">${this.field('Distance', 'settings.distance', s.distance, { type: 'number', step: 0.1, min: 0.3 })}${this.field('Screen fill', 'settings.fill', s.fill, { type: 'number', step: 0.05, min: 0.2, max: 1 })}${this.field('Mouse speed', 'settings.sensitivity', s.sensitivity, { type: 'number', step: 0.1, min: 0.1 })}</div>
                  <div class="gs-hint">Screen fill: how much of the screen height the menu covers (at FOV 70).</div>
                  ${this.field('Sneak to leave the menu', 'settings.exitOnSneak', s.exitOnSneak !== false, { type: 'checkbox' })}
                </div>
                <div class="gs-section"><div class="gs-sec-head">Sounds</div>
                  ${this.field('Click', 'settings.clickSound', s.clickSound, { wide: true })}
                  ${this.field('Hover', 'settings.hoverSound', s.hoverSound, { wide: true })}
                </div>
                <div class="gs-section"><button class="ghost-btn block" data-action="close-cursor">Back to menu properties</button></div>`;
        },

        /** apply one property input (data-k) */
        applyField(key, raw, isCheckbox) {
            const p = this.project;
            const val = isCheckbox ? !!raw : raw;
            if (key.startsWith('panel.')) {
                const k = key.slice(6);
                const patch = {};
                patch[k] = k === 'alpha' ? M.clamp(M.int(val, 100), 0, 100) : k === 'title' ? M.clamp(M.int(val, 16), 8, 64) : val;
                if (k === 'custom') patch.color = 'custom';
                return this.setPanelStyle(patch);
            }
            if (key.startsWith('menu.motion.')) {
                const m = this.menu(), k = key.slice(12);
                this.checkpoint();
                m.motion = Object.assign(GS.Motion.defaults(), m.motion || {});
                m.motion[k] = ['openMs', 'cascadeMs', 'cascadeGap'].includes(k) ? Math.max(0, M.int(val, 0)) : val;
                this.changed();
                if (this.previewMode) this.motionReplay();
                return;
            }
            if (key.startsWith('menu.')) {
                const m = this.menu(), k = key.slice(5);
                this.checkpoint();
                if (k === 'id') {
                    const nid = M.slug(val, m.id);
                    if (p.menus.some(x => x !== m && x.id === nid)) { GS.toast(`A menu with id "${nid}" already exists`, 'error'); this.renderProps(); return; }
                    // keep open:<id> actions and pagination pointing at the renamed menu
                    p.menus.forEach(mm => {
                        if (mm.prevPage === m.id) mm.prevPage = nid;
                        if (mm.nextPage === m.id) mm.nextPage = nid;
                        mm.elements.forEach(e => {
                            if (Array.isArray(e.actions)) e.actions = e.actions.map(a => String(a).trim() === 'open:' + m.id ? 'open:' + nid : a);
                        });
                    });
                    m.id = nid;
                } else if (k === 'prevPage' || k === 'nextPage') m[k] = String(val || '').trim();
                else if (k === 'width') m.width = M.clamp(M.int(val, m.width), 16, M.MAX_SIDE);
                else if (k === 'height') m.height = (GS.Mouse && GS.Mouse.isMouse(m)) ? GS.Mouse.snapHeight(val) : M.clamp(M.int(val, m.height), 16, M.MAX_SIDE);
                else if (k === 'mouseClose') m.mouseClose = String(val || 'Close');
                else if (k === 'mouseTitle') m.mouseTitle = !!val;
                else if (k === 'vars') {
                    m.vars = {};
                    String(val || '').split(/\r?\n/).forEach(line => {
                        const eq = line.indexOf('=');
                        const name = eq > 0 ? line.slice(0, eq).trim() : '';
                        if (/^[A-Za-z0-9_.-]{1,48}$/.test(name)) m.vars[name] = line.slice(eq + 1).trim();
                    });
                }
                else if (k === 'sizePreset') {
                    const [w, h] = String(val).split('x').map(Number);
                    if (w && h) {
                        // keep what is on the page in the middle of the new size
                        const dx = Math.round((w - m.width) / 2), dy = Math.round((h - m.height) / 2);
                        if (dx || dy) m.elements.forEach(el => { el.x += dx; el.y += dy; });
                        m.width = w; m.height = h;
                        // content keeps its size (no scaling): it only moves to the middle
                        if (dx || dy) GS.toast('Content moved to stay in the middle');
                    }
                } else if (k === 'fullscreen') m.fullscreen = !!val;
                else if (k === 'bedrockBackdrop') m.bedrockBackdrop = !!val;
                else if (k === 'backdropAlpha') m.backdropAlpha = M.clamp(M.num(val, 0.6), 0, 1);
                else if (k === 'refreshTicks') m[k] = Math.max(0, M.int(val, 20));
                else if (k === 'command') m[k] = String(val).trim().replace(/^\//, '');
                else m[k] = val;
                this.changed();
                if (['width', 'height', 'sizePreset'].includes(k)) this.zoomFit();
                return;
            }
            if (key.startsWith('cursor.') || key.startsWith('settings.')) {
                const [grp, k] = key.split('.');
                this.checkpoint();
                const target = grp === 'cursor' ? p.cursor : p.settings;
                if (isCheckbox) target[k] = val;
                else if (['height', 'hotX', 'hotY'].includes(k)) target[k] = M.int(val, target[k]);
                else if (['distance', 'fill', 'sensitivity'].includes(k)) target[k] = M.num(val, target[k]);
                else target[k] = val;
                return this.changed();
            }
            if (key.startsWith('scrollPreview.')) {
                const [, areaId, axis] = key.split('.');
                const area = this.menu().elements.find(a => a.id === areaId && a.type === 'scroll_area');
                if (area) {
                    const maxX = Math.max(0, (area.contentW || area.w) - area.w);
                    const maxY = Math.max(0, (area.contentH || area.h) - area.h);
                    const cur = Object.assign({}, this.scrollOffset(areaId));
                    cur[axis] = M.clamp(M.num(val, 0), 0, axis === 'x' ? maxX : maxY);
                    this.previewScroll[areaId] = cur;
                    this.renderCanvas();
                }
                return;
            }
            if (key === 'livevals.player') { this.livePlayer = String(val || ''); return; }
            if (key.startsWith('ppapi.') || key.startsWith('pperm.')) {
                const tv = this.previewTestValues();
                if (key.startsWith('ppapi.')) {
                    const tok = key.slice(6), v = String(val == null ? '' : val);
                    if (v === '') delete tv[tok]; else tv[tok] = v;
                } else {
                    const node = key.slice(6);
                    if (val) delete tv['perm:' + node]; else tv['perm:' + node] = 'false';
                }
                if (this.onChange) this.onChange();
                this.renderCanvas();
                this.renderProps();
                return;
            }
            const e = this.element();
            if (!e) return;
            this.checkpoint();
            if (key.startsWith('vis.')) {
                const [, idxS, field] = key.split('.');
                const idx = Number(idxS);
                if (Array.isArray(e.visibility) && e.visibility[idx]) {
                    e.visibility[idx][field] = field === 'invert' ? !!val : String(val == null ? '' : val);
                    this.changed();
                    if (field === 'op') this.renderProps();
                }
                return;
            }
            if (key === 'group.name' || key.startsWith('gvis.') || key.startsWith('grepeat.')) {
                const g = this.activeGroupDef();
                if (!g) return;
                if (key.startsWith('grepeat.')) {
                    const r = M.normRepeat(g.repeat);
                    r[key.slice(8)] = M.int(val, r[key.slice(8)]);
                    if (key === 'grepeat.count' && r.count > 1 && !r.dx && !r.dy) {
                        // first time: one copy under the other
                        const b = this.groupBounds(g.id);
                        if (b) r.dy = b.h + 4;
                    }
                    g.repeat = M.normRepeat(r);
                    this.changed();
                    return;
                }
                if (key === 'group.name') g.name = String(val || '').trim() || g.name;
                else {
                    const [, idxS, field] = key.split('.');
                    const c = g.visibility[Number(idxS)];
                    if (c) c[field] = field === 'invert' ? !!val : String(val == null ? '' : val);
                }
                this.changed();
                return;
            }
            if (key.startsWith('reward.')) {
                const [, idxS, field] = key.split('.');
                const idx = Number(idxS);
                if (Array.isArray(e.rewards) && e.rewards[idx]) {
                    const rw = e.rewards[idx];
                    if (field === 'weight') rw.weight = Math.max(0.01, M.num(val, 10));
                    else if (field === 'rarity') { if (val !== 'custom') rw.color = String(val); }
                    else if (field === 'item') this.setRewardItem(rw, String(val).trim());
                    else if (field === 'amount') {
                        const give = parseRewardGive(rw);
                        const n = Math.max(1, Math.min(6400, M.int(val, 1)));
                        if (give) {
                            rw.actions[give.line] = `console:give %player_name% ${give.item} ${n}`;
                            // keep a "x16" in the win message in step
                            rw.actions = rw.actions.map(a => /^message:/i.test(a) ? a.replace(new RegExp('x' + give.amount + '(?!\\d)', 'g'), 'x' + n) : a);
                        }
                    }
                    else if (field === 'actions') rw.actions = String(val).split('\n').map(s => s.trim()).filter(Boolean);
                    else rw[field] = String(val);
                    this.changed();
                }
                return;
            }
            if (key.startsWith('motion.')) {
                const k = key.slice(7);
                e.motion = Object.assign(GS.Motion.elementDefaults(e.type), e.motion || {});
                if (['introMs', 'introDelay', 'loopMs', 'hoverMs'].includes(k)) e.motion[k] = Math.max(0, M.int(val, 0));
                else if (k === 'loopAmount') e.motion[k] = Math.max(0, M.num(val, 1));
                else e.motion[k] = val;
                this.changed();
                if (this.previewMode) this.motionReplay();
                return;
            }
            if (key === 'quickLink') {
                const kept = (e.actions || []).filter(s => {
                    const t = String(s).trim().toLowerCase();
                    return !(t.startsWith('open:') || t === 'back' || t === 'close' || t === 'next' || t === 'prev');
                });
                if (val) kept.push(val);
                e.actions = kept;
                if (val && val !== 'close') e.closeOnClick = false;
                return this.changed();
            }
            if (key === 'fps') { e.fps = M.clamp(M.num(val, 8), 1, 20); return this.changed(); }
            if (key === 'detail') { e.detail = [1, 2, 4, 8].includes(Number(val)) ? Number(val) : 1; return this.changed(); }
            if (/^doll(Size|Offset)\.[01]$/.test(key)) {
                const [k, i] = key.split('.');
                const v = String(val).trim();
                if (v === '') e[k] = null;
                else {
                    const box = M.dollBox(e)[k === 'dollSize' ? 'size' : 'offset'];
                    const cur = (e[k] || box).slice();
                    cur[+i] = M.num(v, cur[+i]);
                    e[k] = cur;
                }
                return this.changed();
            }
            if (key === 'angle') { e.angle = M.num(val, 0); return this.changed(); }
            if (key === 'spinSpeed') { e.spinSpeed = M.clamp(M.num(val, 45), 1, 720); return this.changed(); }
            if (key === 'scale3d') { e.scale3d = M.clamp(M.num(val, 1), 0.1, 10); return this.changed(); }
            if (key === 'hitboxW') { e.hitboxW = M.clamp(M.num(val, 1), 0.2, 8); return this.changed(); }
            if (key === 'hitboxH') { e.hitboxH = M.clamp(M.num(val, 2), 0.2, 8); return this.changed(); }
            if (key === 'min' || key === 'max') { e[key] = M.num(val, e[key]); return this.changed(); }
            if (key === 'step') { e.step = Math.max(0.01, M.num(val, 1)); return this.changed(); }
            if (e.type === 'map') {
                if (key === 'mapWorldMode') {
                    e.mapWorld = val === 'link' ? '{world}' : val === 'named' ? (e.mapWorld && e.mapWorld !== '{world}' ? e.mapWorld : 'world') : '';
                    return this.changed();
                }
                if (['mapBlocksPerCell', 'mapViewCells', 'mapJavaTiles', 'mapX', 'mapZ'].includes(key)) { e[key] = M.int(val, e[key]); return this.changed(); }
                if (key === 'mapBgAlpha') { e.mapBgAlpha = M.clamp(M.num(val, 0.45), 0, 1); return this.changed(); }
                if (key === 'mapMode') {
                    e.mapMode = val === 'world' ? 'world' : 'area';
                    if (e.mapMode === 'area' && M.int(e.mapBlocksPerCell, 2) > 8) e.mapBlocksPerCell = 8;
                    // a world map opened from a world button shows that world
                    if (e.mapMode === 'world' && !e.mapWorld) e.mapWorld = '{world}';
                    return this.changed();
                }
            }
            if (key === 'varName') { e.varName = String(val || 'qty').trim(); return this.changed(); }
            if (e.type === 'control') {
                if (key === 'controlKind' && GS.Controls) {
                    const nextK = String(val || 'slider');
                    const defs = GS.Controls.defaultsFor(nextK);
                    e.controlKind = defs.controlKind;
                    e.w = defs.w;
                    e.h = defs.h;
                    if (!GS.Controls.valuesOf(e).includes(e.defaultValue)) e.defaultValue = defs.defaultValue;
                    this.changed();
                    this.renderProps();
                    return;
                }
                if (key === 'choices') {
                    const list = String(val || '').split(/\r?\n/).map(s => s.trim()).filter(Boolean);
                    e.choices = list.length ? list : ['Option 1', 'Option 2'];
                    return this.changed();
                }
                if (['showArrows', 'showValue', 'remember', 'applyOnJoin'].includes(key)) { e[key] = !!val; this.changed(); if (key === 'remember') this.renderProps(); return; }
                if (key === 'skin') { e.skin = val === 'pixel' ? 'pixel' : 'smooth'; return this.changed(); }
            }
            if (key === 'spinStyle') {
                e.spinStyle = val;
                if (val === 'slot_v' && M.int(e.reels, 3) >= 2 && (e.winChance == null || e.winChance >= 100)) {
                    e.winChance = 65;
                }
                if (this.previewSpins) delete this.previewSpins[e.id];
                this.fitRouletteFrame(e);
                return this.changed();
            }
            if (key === 'reels') {
                const prev = M.int(e.reels, 3);
                e.reels = M.clamp(M.int(val, 3), 1, 5);
                if (e.spinStyle === 'slot_v' && prev < 2 && e.reels >= 2 && (e.winChance == null || e.winChance >= 100)) {
                    e.winChance = 65;
                }
                if (this.previewSpins) delete this.previewSpins[e.id];
                this.fitRouletteFrame(e);
                return this.changed();
            }
            if (key === 'cardCount') {
                e.cardCount = M.clamp(M.int(val, 5), 3, 9);
                if (this.previewSpins) delete this.previewSpins[e.id];
                this.fitRouletteFrame(e);
                return this.changed();
            }
            if (key === 'winChance') { e.winChance = M.clamp(M.num(val, 100), 1, 100); return this.changed(); }
            if (key === 'slotSize') { e.slotSize = M.clamp(M.int(val, 44), 16, 128); return this.changed(); }
            if (key === 'slotGap') { e.slotGap = M.clamp(M.int(val, 6), 0, 32); return this.changed(); }
            if (key === 'durationSec') { e.durationSec = M.clamp(M.num(val, 4.2), 1, 60); return this.changed(); }
            if (key === 'contentW') { e.contentW = Math.max(e.w, M.int(val, e.w)); return this.changed(); }
            if (key === 'contentH') { e.contentH = Math.max(e.h, M.int(val, e.h)); return this.changed(); }
            if (key === 'stepPx') { e.stepPx = M.clamp(M.int(val, 28), 4, 200); return this.changed(); }
            if (key === 'modelId' || key === 'item') { e[key] = String(val).trim(); return this.changed(); }
            if (['x', 'y'].includes(key)) e[key] = M.int(val, e[key]);
            else if (['w', 'h'].includes(key)) e[key] = Math.max(1, M.int(val, e[key]));
            else if (['labelScale', 'scale'].includes(key)) e[key] = Math.max(0.25, M.num(val, 1));
            else if (key === 'toggleVar' || key === 'togglePapi') { e[key] = String(val || '').trim(); this.changed(); this.renderProps(); return; }
            else if (key === 'toggleOnValue') { e.toggleOnValue = String(val || '').trim(); }
            else if (key === 'toggleDefault') { e.toggleDefault = !!val; }
            else if (key === 'actions' || key === 'onActions' || key === 'offActions') e[key] = String(val).split('\n').map(s => s.trim()).filter(Boolean);
            else e[key] = val;
            this.changed();
        },

        /* ───────────── element operations ───────────── */

        add(type) {
            if (type === 'image') return this.addPanel();
            if (type === 'button' && GS.Presets) return this.addButton();
            if (type === 'picture') { this.pickImage(id => this.addElement('image', id)); return; }
            if ((type === 'item' || type === 'custom_model') && GS.Items) {
                GS.Items.pick('', { tab: type === 'custom_model' ? 'models' : 'all', title: 'Choose an item or a 3D model' }).then(id => {
                    if (!id) return;
                    const model = isModelId(id);
                    this.addElement(model ? 'custom_model' : 'item');
                    const e = this.element();
                    e[model ? 'modelId' : 'item'] = id;
                    e.name = itemName(id);
                    this.changed();
                });
                return;
            }
            this.addElement(type);
        },

        addControl(kind) {
            this.addElement('control');
            const e = this.element();
            if (!e || !GS.Controls) return;
            const defs = GS.Controls.defaultsFor(kind || 'slider');
            Object.assign(e, defs);
            const m = this.menu();
            e.x = Math.max(0, Math.round((m.width - e.w) / 2));
            e.y = Math.max(0, Math.round((m.height - e.h) / 2));
            if (GS.Mouse && GS.Mouse.isMouse(m)) {
                e.y = Math.round(e.y / GS.Mouse.ROW) * GS.Mouse.ROW;
            }
            const baseLabel = GS.Controls.KIND_LABELS[e.controlKind] || 'Control';
            const names = new Set(m.elements.filter(x => x !== e).map(x => x.name));
            let n = 1;
            while (names.has(`${baseLabel} ${n}`)) n++;
            e.name = `${baseLabel} ${n}`;
            this.changed();
            this.renderProps();
        },

        addElement(type, imageId) {
            const m = this.menu();
            const e = M.newElement(type, m);
            if (imageId) {
                const im = this.project.images[imageId];
                e.image = imageId;
                e.detail = Math.max(1, im.res || 1);
                const gs = M.imageGuiSize(im, e.detail);
                e.w = Math.min(gs.w, m.width); e.h = Math.min(gs.h, m.height);
                e.x = Math.max(0, Math.round((m.width - e.w) / 2)); e.y = Math.max(0, Math.round((m.height - e.h) / 2));
                e.name = String(im.name || e.name).replace(/\.[a-z0-9]+$/i, '');
            }
            this.checkpoint();
            m.elements.push(e);
            this.selected = e.id;
            this.propsMode = null;
            this.changed();
        },

        /* ───────────── panels: ready-made frames (GS.Presets), no picture file needed ───────────── */

        isPanel(e) { return !!(e && e.type === 'image' && this.isStyled(e)); },
        /** Does this panel / button show a ready-made look (not a picture put over it since)? */
        isStyled(e) { return !!(e && (e.type === 'image' || e.type === 'button') && e.gen && e.gen.kind === 'preset' && e.gen.opts && e.gen.pic === e.image); },

        /** Is this panel's picture missing (undo after a save) or another size than the element? */
        needsRedraw(e) {
            if (!GS.Presets || !this.isStyled(e) || (e.frames || []).length || !GS.Presets.canDraw(e.gen.opts)) return false;
            const g = e.gen;
            if (e.type === 'button') {
                // switched on or off as a toggle since, or a picture lost
                if (GS.Presets.KINDS[g.opts.kind] && this.isSwitch(e) ? !e.offImage : g.offPic) return true;
                if ([['hoverImage', 'hoverPic'], ['offImage', 'offPic'], ['offHoverImage', 'offHoverPic']].some(([k, p]) => g[p] && e[k] === g[p] && !this.project.images[e[k]])) return true;
            }
            const im = this.project.images[e.image];
            return !im || im.w !== Math.min(960, e.w) || im.h !== Math.min(960, e.h);
        },

        isSwitch(e) { return !!(e.toggleVar || e.togglePapi); },

        /** Draws a panel's or button's pictures at the element's size (a button: also hover, and off for a switch) */
        drawPanel(e) {
            const g = e.gen;
            g.opts.w = e.w; g.opts.h = e.h;
            const make = (extra) => {
                const o = Object.assign({}, g.opts, extra);
                const pic = GS.Presets.render(o);
                pic.name = `${GS.Presets.labelOf(o)}.png`;
                return M.addImage(this.project, pic);
            };
            e.detail = 1;
            if (e.type !== 'button') { e.image = g.pic = make({}); return; }
            const K = GS.Presets.KINDS[g.opts.kind];
            const on = { state: 'normal', on: true };
            const off = K && this.isSwitch(e) ? (K.onoff ? { on: false } : { color: g.opts.color === 'stone' ? 'dark' : 'stone' }) : null;
            e.image = g.pic = make(on);
            // a picture the user chose themselves stays
            const set = (key, mine, extra) => { if (!e[key] || e[key] === g[mine]) e[key] = g[mine] = extra ? make(Object.assign({}, on, extra)) : null; };
            set('hoverImage', 'hoverPic', K && K.states ? { state: 'hover' } : null);
            set('offImage', 'offPic', off);
            set('offHoverImage', 'offHoverPic', off && K.states ? Object.assign({ state: 'hover' }, off) : null);
        },
        /** Takes the ready-made look off (its extra pictures go; the user's own stay) */
        dropStyle(e) {
            const g = e.gen;
            if (g) [['hoverImage', 'hoverPic'], ['offImage', 'offPic'], ['offHoverImage', 'offHoverPic']].forEach(([k, p]) => { if (g[p] && e[k] === g[p]) e[k] = null; });
            delete e.gen;
        },
        redrawPanels() {
            this.project.menus.forEach(m => m.elements.forEach(e => { if (this.needsRedraw(e)) this.drawPanel(e); }));
        },

        panelDefaults() { return Object.assign({ look: 'pixel', cat: 'panels', kind: 'panel', color: 'stone', custom: '#3c8527', state: 'normal', tone: 'full', alpha: 100, round: false, title: 16, body: 'dark' }, this._panelStyle || {}); },

        buttonDefaults() { return Object.assign({ look: 'pixel', cat: 'buttons', kind: 'button', color: 'green', custom: '#3c8527', state: 'normal', on: true, glyph: 'close', round: false, depth: 0 }, this._buttonStyle || {}); },

        /** B: a button with a ready-made look, in the style used last */
        addButton() {
            const m = this.menu();
            const e = M.newElement('button', m);
            while (m.elements.some(x => x.x === e.x && x.y === e.y) && e.x + e.w + 8 <= m.width && e.y + e.h + 8 <= m.height) { e.x += 8; e.y += 8; }
            e.gen = { kind: 'preset', opts: this.buttonDefaults() };
            this.fitStyle(e, 'button');
            this.styleLabel(e);
            this.checkpoint();
            this.drawPanel(e);
            m.elements.push(e);
            this.setSel([e.id]);
            this.propsMode = null;
            this.changed();
        },
        /** Square looks (checkbox, icon button…) and wide ones: give the element the shape of its new look, same height and middle */
        fitStyle(e, was) {
            const SQUARE = ['button_icon', 'button_close', 'checkbox', 'radio', 'slot', 'toggle'];
            const kind = e.gen.opts.kind, K = GS.Presets.KINDS[kind];
            if (!K || (!SQUARE.includes(kind) && !SQUARE.includes(was))) return;
            const w = Math.max(1, Math.round(e.h * K.w / K.h));
            e.x = Math.max(0, Math.round(e.x + (e.w - w) / 2));
            e.w = w;
        },
        /** Label of a button that can be read on its look (a colour the user chose stays) */
        styleLabel(e, was) {
            const o = e.gen.opts;
            if (/^#(ffffff|1e1e1f)$/i.test(e.labelColor || '#ffffff')) {
                e.labelColor = GS.Presets.inkOf(o);
                e.labelShadow = e.labelColor === '#ffffff';
            }
            // the symbol / box is the label
            const symbol = (kind) => ['button_icon', 'button_close', 'icon', 'checkbox', 'radio', 'toggle', 'slot'].includes(kind);
            if (symbol(o.kind) && e.label === 'Button') e.label = '';
            else if (!symbol(o.kind) && symbol(was) && e.label === '') e.label = 'Button';
        },

        /** I: a ready-made empty frame, in the style used last */
        addPanel() {
            const m = this.menu();
            const e = M.newElement('image', m);
            const names = new Set(m.elements.map(x => x.name));
            let n = 1;
            while (names.has(`Panel ${n}`)) n++;
            e.name = `Panel ${n}`;
            e.w = Math.min(160, m.width); e.h = Math.min(100, m.height);
            e.x = Math.max(0, Math.round((m.width - e.w) / 2)); e.y = Math.max(0, Math.round((m.height - e.h) / 2));
            // not exactly on top of the one added before
            while (m.elements.some(x => x.x === e.x && x.y === e.y) && e.x + e.w + 8 <= m.width && e.y + e.h + 8 <= m.height) { e.x += 8; e.y += 8; }
            e.gen = { kind: 'preset', opts: this.panelDefaults() };
            this.checkpoint();
            this.drawPanel(e);
            m.elements.push(e);
            this.setSel([e.id]);
            this.propsMode = null;
            this.changed();
        },

        /** Style, colour, opacity… of the selected panel (a picture of one's own becomes a panel) */
        setPanelStyle(patch) {
            const e = this.element();
            if (!e || (e.type !== 'image' && e.type !== 'button') || !GS.Presets) return;
            this.checkpoint();
            const btn = e.type === 'button', old = this.isStyled(e) ? e.gen : null;
            const opts = Object.assign(old ? JSON.parse(JSON.stringify(old.opts)) : btn ? this.buttonDefaults() : this.panelDefaults(), patch);
            if (opts.kind !== 'imported') { opts.pack = ''; opts.item = ''; }
            if (GS.Presets.KINDS[opts.kind]) opts.cat = GS.Presets.KINDS[opts.kind].cat;
            // a look put over the user's own pictures replaces them
            if (!old) { this.dropStyle(e); if (btn) e.hoverImage = e.offImage = e.offHoverImage = null; }
            e.gen = Object.assign({}, old || {}, { kind: 'preset', opts });
            e.frames = [];
            if (btn) {
                if (patch.kind && old && old.opts.kind !== opts.kind) this.fitStyle(e, old.opts.kind);
                this.styleLabel(e, old && old.opts.kind);
                const { kind, color, custom, round, depth, glyph, cat } = opts;
                if (kind !== 'imported') this._buttonStyle = { kind, color, custom, round, depth, glyph, cat };
            }
            this.drawPanel(e);
            if (!btn && opts.cat === 'panels') { const { kind, color, custom, tone, alpha, round, title, body } = opts; this._panelStyle = { kind, color, custom, tone, alpha, round, title, body }; }
            this.changed();
        },

        panelPropsHtml(e) {
            const Pr = GS.Presets;
            const is = this.lookOf(e);
            const btn = e.type === 'button';
            const seg = `<div class="gs-seg gs-lookseg${btn ? ' five' : ''}">${[['panel', btn ? 'Button' : 'Panel'], ['shape', 'Shape'], ['icon', 'Icon'], ['picture', 'Picture']].concat(btn ? [['none', 'None']] : []).map(([v, l]) => `<button type="button" class="${is === v ? 'active' : ''}" data-look="${v}">${l}</button>`).join('')}</div>`;
            const px = window.KzPixelStudio ? '<button type="button" class="ghost-btn block" data-action="pixel-edit" title="Redraw it pixel by pixel in Pixel Studio">Edit pixels…</button>' : '';
            if (is === 'shape' || is === 'icon') return `<div class="gs-section"><div class="gs-sec-head">Look</div>${seg}<button type="button" class="ghost-btn block" data-action="edit-gen">Edit ${is}…</button>${px}</div>`;
            if (is === 'none' && Pr) return `<div class="gs-section"><div class="gs-sec-head">Look</div>${seg}<div class="gs-hint">See-through: only the label shows. Good for a click area over a picture.</div></div>`;
            if (!Pr || is !== 'panel') return `<div class="gs-section"><div class="gs-sec-head">Look</div>${Pr ? seg : ''}${this.imagePicker('Picture', 'image', e.image)}${btn ? this.imagePicker('Hover picture', 'hoverImage', e.hoverImage, GS.Mouse && GS.Mouse.isMouse(this.menu()) ? { tag: 'Bedrock only' } : null) : ''}
                  <button class="ghost-btn block" data-action="fit-image">Size to picture</button>${e.image ? px : ''}</div>`;
            const o = e.gen.opts, K = Pr.KINDS[o.kind];
            let h = '<div class="gs-section"><div class="gs-sec-head">Look</div>' + seg;
            if (o.kind !== 'icon') {
                const list = Object.entries(Pr.KINDS).filter(([id, x]) => (btn ? x.cat === 'buttons' || ['dropdown', 'toggle', 'checkbox', 'radio', 'slot'].includes(id) : x.cat === (K ? K.cat : 'panels')));
                h += `<div class="gs-panelstyles">${list.map(([id, x]) => `<button type="button" class="gs-panelstyle ${o.kind === id ? 'active' : ''}" data-panel-kind="${id}" title="${esc(x.label)}"><img src="${this.panelThumb(id, o)}" alt=""></button>`).join('')}</div>`;
            }
            if (K) {
                h += `<div class="gsa-swatches">${Pr.COLORS.map(([id, name, hex]) => `<button type="button" class="gsa-swatch ${o.color === id ? 'active' : ''}" data-panel-color="${id}" title="${name}" style="background:${hex}"></button>`).join('')}
                      <label class="gsa-swatch gsa-swatch-custom ${o.color === 'custom' ? 'active' : ''}" title="Your own colour"><input type="color" data-k="panel.custom" value="${esc(o.custom || '#3c8527')}"></label></div>`;
                if (K.alpha) h += `<div class="gs-grid2">${this.field('Opacity %', 'panel.alpha', o.alpha == null ? 100 : o.alpha, { type: 'number', min: 0, max: 100, step: 5 })}${this.field('Tint', 'panel.tone', o.tone || 'full', { type: 'select', options: [['full', 'Full colour'], ['dark', 'Dark'], ['soft', 'Soft (light)']] })}</div>`;
                if (K.title) h += `<div class="gs-grid2">${this.field('Title height', 'panel.title', o.title || 16, { type: 'number', min: 8, max: 64 })}${this.field('Body', 'panel.body', o.body || 'dark', { type: 'select', options: [['dark', 'Dark'], ['light', 'Light']] })}</div>`;
                else if (o.kind === 'card') h += this.field('Body', 'panel.body', o.body || 'dark', { type: 'select', options: [['dark', 'Dark'], ['light', 'Light']] });
                if (K.glyph && o.kind !== 'icon') h += this.field('Symbol', 'panel.glyph', o.glyph || 'close', { type: 'select', options: Object.keys(Pr.GLYPHS).map(x => [x, Pr.GLYPH_LABELS[x] || x]) });
                if (btn && K.onoff && !this.isSwitch(e)) h += '<div class="gs-hint">To make it switch on and off, fill in a Toggle variable below.</div>';
                if (['panel', 'panel_flat', 'button', 'button_secondary'].includes(o.kind)) h += this.field('Rounded corners', 'panel.round', !!o.round, { type: 'checkbox' });
            }
            h += '<button type="button" class="ghost-btn block" data-action="edit-gen">More styles and sizes…</button></div>';
            return h;
        },
        /** What a picture element / button shows: 'panel' (ready-made) | 'shape' | 'icon' | 'picture' | 'none' */
        lookOf(e) {
            if (this.isStyled(e)) return 'panel';
            if (e.type === 'button' && !e.image) return 'none';
            const k = e.gen && e.gen.kind;
            return k === 'shape' || k === 'icon' ? k : 'picture';
        },
        /** Properties → Panel / Shape / Icon / Picture */
        setLook(look) {
            const e = this.element();
            if (!e || (e.type !== 'image' && e.type !== 'button')) return;
            const is = this.lookOf(e);
            if (look === 'none') {
                if (is === 'none') return;
                this.checkpoint();
                this.dropStyle(e);
                e.image = e.hoverImage = null;
                return this.changed();
            }
            if (look === 'panel') { if (is !== 'panel') this.setPanelStyle({}); return; }
            if (look === 'picture') return this.setImage('image');
            if (look === is) return this.editGenerated();
            GS.Assets.open({ tab: look === 'icon' ? 'icons' : 'shapes', size: { w: e.w, h: e.h }, replace: true, forButton: e.type === 'button' ? 'image' : null, onApply: (pic, g, hover) => this.applyArt(e.id, pic, g, hover), onPicture: () => this.setImage('image') });
        },
        /** A picture made in the Shapes, Icons & Presets window → an element */
        applyArt(id, pic, gen, hover) {
            const e = this.element(id);
            if (!e) return;
            this.checkpoint();
            const btn = e.type === 'button';
            if (btn) { this.dropStyle(e); e.hoverImage = null; }
            e.image = M.addImage(this.project, pic);
            e.gen = gen;
            if (btn || gen.kind === 'preset') gen.pic = e.image;
            if (btn && hover) e.hoverImage = gen.hoverPic = M.addImage(this.project, hover);
            e.frames = [];
            e.detail = pic.res || 1; e.w = pic.gw; e.h = pic.gh;
            if (btn && gen.kind === 'preset') { this.styleLabel(e); this.drawPanel(e); }
            this.changed();
        },
        /** small picture of one panel style in the colours of `o` */
        panelThumb(kind, o) {
            const key = [kind, o.color, o.custom, o.tone, o.alpha, o.round, o.body, o.on, o.state, o.glyph].join('|');
            const cache = this._panelThumbs || (this._panelThumbs = new Map());
            if (cache.size > 400) cache.clear();
            if (!cache.has(key)) {
                const K = GS.Presets.KINDS[kind];
                cache.set(key, GS.Presets.render(Object.assign({}, o, { kind, w: Math.min(K.w, 48), h: Math.min(K.h, 30), title: 10 })).data);
            }
            return cache.get(key);
        },

        pickItem() {
            const e = this.element();
            if (!e || e.type !== 'item' || !GS.Items) return;
            GS.Items.pick(e.item, { title: 'Choose an item or a 3D model' }).then(id => {
                if (!id) return;
                if (isModelId(id)) return this.swapItemModel(e, id);
                this.checkpoint();
                const auto = !e.name || /^Item \d+$/.test(e.name) || e.name === itemName(e.item);
                e.item = id;
                if (auto) e.name = itemName(id);
                this.changed();
            });
        },

        /** An item element given a 3D model becomes a 3D model, and the other way round (same place, group, conditions) */
        swapItemModel(old, id) {
            const m = this.menu(), i = m.elements.indexOf(old);
            if (i < 0) return;
            const model = isModelId(id);
            this.checkpoint();
            const e = M.newElement(model ? 'custom_model' : 'item', m);
            ['id', 'hidden', 'locked', 'scrollGroup', 'visibility', 'motion', 'group', 'component', 'tooltip', 'spin'].forEach(k => { if (k in old) e[k] = old[k]; });
            e.x = Math.round(old.x + (old.w - e.w) / 2); e.y = Math.round(old.y + (old.h - e.h) / 2);
            e.name = itemName(id);
            e[model ? 'modelId' : 'item'] = id;
            m.elements[i] = e;
            this.changed();
        },

        pickModel() {
            const e = this.element();
            if (!e || e.type !== 'custom_model' || !GS.Items) return;
            GS.Items.pick(e.modelId, { tab: 'models', title: 'Choose an item or a 3D model' }).then(id => {
                if (!id) return;
                if (!isModelId(id) && !String(id).includes('{')) return this.swapItemModel(e, id);
                this.checkpoint();
                const auto = !e.name || /^3D Model \d+$/.test(e.name) || e.name === itemName(e.modelId);
                e.modelId = id;
                if (auto) e.name = itemName(id);
                this.changed();
            });
        },

        pickImage(cb) {
            const input = $('#gs-image-input');
            input.value = '';
            input.onchange = async () => {
                const f = input.files && input.files[0];
                if (!f) return;
                try {
                    const info = await M.readImageFile(f);
                    const id = M.addImage(this.project, info);
                    cb(id, info);
                } catch (err) { GS.toast(err.message, 'error'); }
            };
            input.click();
        },

        setImage(key) {
            this.pickImage((id) => {
                this.checkpoint();
                if (key === 'cursor.image') this.project.cursor.image = id;
                else {
                    const e = this.element();
                    if (!e) return;
                    const first = (!e.image || this.isStyled(e)) && key === 'image';
                    if (e.type === 'button' && key === 'image') this.dropStyle(e);
                    e[key] = id;
                    if (key === 'image' && first) e.detail = Math.max(1, this.project.images[id].res || 1);
                    if (e.type === 'image' && e.gen) { delete e.gen; e.detail = Math.max(1, this.project.images[id].res || 1); }
                    if (first) { const gs = M.imageGuiSize(this.project.images[id], e.detail); e.w = gs.w; e.h = gs.h; }
                }
                this.changed();
            });
        },

        /* ───────────── Pixel Studio (js/pixelstudio.js) ───────────── */

        /** Insert → Draw pixel art: a new picture element */
        addPixel() {
            if (!window.KzPixelStudio) return;
            KzPixelStudio.open({
                title: 'Pixel Studio · GUI picture', saveLabel: 'Add to menu', w: 32, h: 32,
                onSave: (r) => {
                    [r].concat(r.extra || []).forEach((x, n) => this.addPixelElement(x, n));
                },
            }).catch(err => GS.toast('Could not open Pixel Studio: ' + err.message, 'error'));
        },
        /** one Pixel Studio picture → a new picture element (n staggers several) */
        addPixelElement(r, n) {
            const ids = r.frames.map((d, i) => M.addImage(this.project, { name: r.name + (i ? '_' + (i + 1) : '') + '.png', data: d, w: r.w, h: r.h }));
            this.addElement('image', ids[0]);
            const e = this.element();
            if (!e) return;
            if (n) { const m = this.menu(); e.x = Math.min(Math.max(0, m.width - e.w), e.x + 8 * n); e.y = Math.min(Math.max(0, m.height - e.h), e.y + 8 * n); }
            if (ids.length > 1) { e.frames = ids.slice(1, 64); e.fps = r.fps; }
            if (r.doc) e.pixelDoc = r.doc;
            this.changed();
        },
        /** Properties → Edit pixels: redraw the element's picture (a shape or icon becomes a plain picture) */
        pixelEdit() {
            const e = this.element();
            if (!e || !window.KzPixelStudio) return;
            const im = this.project.images[e.image];
            if (!im) return this.addPixel();
            const frames = [im.data].concat((e.frames || []).map(id => this.project.images[id] && this.project.images[id].data).filter(Boolean));
            const elId = e.id;
            KzPixelStudio.open({
                title: 'Pixel Studio · GUI picture', saveLabel: 'Apply',
                name: String(im.name || 'pixel_art').replace(/\.[a-z0-9]+$/i, ''),
                image: im.data, frames: frames.length > 1 ? frames : null, fps: e.fps, doc: e.pixelDoc,
                onSave: (r) => {
                    const el = this.element(elId);
                    if (!el) return;
                    this.checkpoint();
                    const res = Math.max(1, im.res || 1);
                    const ids = r.frames.map((d, i) => M.addImage(this.project, { name: r.name + (i ? '_' + (i + 1) : '') + '.png', data: d, w: r.w, h: r.h, res }));
                    const old = M.imageGuiSize(im, el.detail);
                    const follows = el.w === old.w && el.h === old.h;
                    if (el.type === 'button') this.dropStyle(el);
                    if (el.type === 'image' && el.gen) delete el.gen;
                    el.image = ids[0];
                    el.frames = ids.slice(1, 64);
                    if (ids.length > 1) el.fps = r.fps;
                    el.pixelDoc = r.doc || null;
                    if (follows) { const gs = M.imageGuiSize(this.project.images[ids[0]], el.detail); el.w = gs.w; el.h = gs.h; }
                    this.changed();
                    (r.extra || []).forEach((x, n) => this.addPixelElement(x, n + 1));
                },
            }).catch(err => GS.toast('Could not open Pixel Studio: ' + err.message, 'error'));
        },

        clearImage(key) {
            this.checkpoint();
            if (key === 'cursor.image') this.project.cursor.image = null;
            else { const e = this.element(); if (e) { e[key] = null; if (key === 'image') this.dropStyle(e); } }
            this.changed();
        },

        fitImage() {
            const e = this.element();
            const im = e && this.project.images[e.image];
            if (!im) return;
            this.checkpoint();
            const gs = M.imageGuiSize(im, e.detail);
            e.w = gs.w; e.h = gs.h;
            this.changed();
        },

        /* ───────────── shapes & icons ───────────── */

        /** S / O: new picture element from the Shapes & Icons window */
        openAssets(tab) {
            GS.Assets.open({
                tab,
                onPicture: () => this.add('picture'),
                onApply: (pic, gen) => {
                    const id = M.addImage(this.project, pic);
                    this.addElement('image', id);
                    const e = this.element();
                    if (e) { e.gen = gen; if (gen.kind === 'preset') gen.pic = id; e.detail = pic.res || 1; e.w = pic.gw; e.h = pic.gh; this.changed(); }
                }
            });
        },
        /** Edit… on a picture made in the studio: redraw it with new settings */
        editGenerated() {
            const e = this.element();
            if (!e || !e.gen) return;
            const gen = JSON.parse(JSON.stringify(e.gen));
            if (gen.kind === 'shape') { gen.opts.w = e.w; gen.opts.h = e.h; if (gen.opts.look === 'pixel' && gen.opts.shadow) { gen.opts.w--; gen.opts.h--; } }
            if (gen.kind === 'preset') { gen.opts.w = e.w; gen.opts.h = e.h; }
            GS.Assets.open({ gen, forButton: e.type === 'button' && gen.kind === 'shape' ? 'image' : null, onApply: (pic, g, hover) => this.applyArt(e.id, pic, g, hover), onPicture: () => this.setImage('image') });
        },
        /** Shape… on a button picture: draws it at the button's size (+ the hover picture one shade lighter) */
        shapeForButton(key, tab) {
            const e = this.element();
            if (!e || e.type !== 'button') return;
            GS.Assets.open({
                tab: tab || 'shapes', size: { w: e.w, h: e.h }, forButton: key,
                onApply: (pic, gen, hover) => {
                    this.checkpoint();
                    e[key] = M.addImage(this.project, pic);
                    if (hover && key === 'image') e.hoverImage = M.addImage(this.project, hover);
                    if (hover && key === 'offImage') e.offHoverImage = M.addImage(this.project, hover);
                    if (key === 'image') {
                        this.dropStyle(e);
                        e.w = pic.gw; e.h = pic.gh; e.detail = pic.res || 1;
                        e.gen = Object.assign(gen, { pic: e.image }, hover ? { hoverPic: e.hoverImage } : {});
                        if (gen.kind === 'preset') { this.styleLabel(e); this.drawPanel(e); }
                    }
                    this.changed();
                }
            });
        },

        /** Pick pictures (several, or a GIF that is split into its frames) and add them as frames */
        addFrames() {
            const e = this.element();
            if (!e) return;
            const input = document.createElement('input');
            input.type = 'file';
            input.multiple = true;
            input.accept = 'image/png,image/jpeg,image/webp,image/gif';
            input.onchange = async () => {
                const files = Array.from(input.files || []).sort((a, b) => a.name.localeCompare(b.name, undefined, { numeric: true }));
                if (!files.length) return;
                const ids = [];
                let fps = null;
                try {
                    for (const f of files) {
                        if (/gif$/i.test(f.type) || /\.gif$/i.test(f.name)) {
                            const g = await decodeGif(f);
                            if (g) {
                                g.frames.forEach(info => ids.push(M.addImage(this.project, info)));
                                fps = g.fps;
                                continue;
                            }
                        }
                        ids.push(M.addImage(this.project, await M.readImageFile(f)));
                    }
                } catch (err) { GS.toast(err.message, 'error'); return; }
                if (!ids.length) return;
                this.checkpoint();
                if (!e.image) {
                    e.image = ids.shift();
                    const gs = M.imageGuiSize(this.project.images[e.image], e.detail);
                    e.w = gs.w; e.h = gs.h;
                }
                e.frames = (e.frames || []).concat(ids).slice(0, 63);
                if (fps) e.fps = fps;
                this.changed();
                GS.toast(`${(e.frames.length + 1)} frames — press P to see it play`);
            };
            input.click();
        },
        removeFrame(i) {
            const e = this.element();
            if (!e || !e.frames) return;
            this.checkpoint();
            e.frames.splice(i, 1);
            this.changed();
        },
        clearFrames() {
            const e = this.element();
            if (!e) return;
            this.checkpoint();
            e.frames = [];
            this.changed();
        },

        /** Drag on an empty spot: box-select (Ctrl / Shift adds to what is selected) */
        marquee(ev, toLocal, additive) {
            const screen = $('#gs-screen');
            const start = toLocal(ev);
            const before = additive ? this.selIds() : [];
            let box = null;
            const onMove = (mv) => {
                const p = toLocal(mv);
                if (!box) {
                    if (Math.abs(p.x - start.x) * this.zoom < 4 && Math.abs(p.y - start.y) * this.zoom < 4) return;
                    box = document.createElement('div');
                    box.className = 'gs-marquee';
                    screen.appendChild(box);
                }
                const x = Math.min(p.x, start.x), y = Math.min(p.y, start.y), w = Math.abs(p.x - start.x), h = Math.abs(p.y - start.y);
                Object.assign(box.style, { left: x + 'px', top: y + 'px', width: w + 'px', height: h + 'px' });
                // live: everything the box touches
                const hit = this.menu().elements.filter(e => !e.hidden && !e.locked && e.x < x + w && e.x + e.w > x && e.y < y + h && e.y + e.h > y).map(e => e.id);
                this.setSel(before.concat(hit));
                this.renderCanvas();
                this.renderStatus();
            };
            const onUp = () => {
                window.removeEventListener('mousemove', onMove);
                window.removeEventListener('mouseup', onUp);
                if (box) box.remove();
                else if (!additive) this.setSel([]);
                this.renderAll();
            };
            window.addEventListener('mousemove', onMove);
            window.addEventListener('mouseup', onUp);
        },

        /** Properties when several elements are selected */
        multiPropsHtml() {
            const els = this.selElements();
            const b = this.selBounds();
            const n = els.length;
            const types = [...new Set(els.map(e => e.type))];
            const Mo = GS.Motion;
            const first = Object.assign(Mo.elementDefaults(els[0].type), els[0].motion || {});
            const same = (k) => els.every(e => (Object.assign(Mo.elementDefaults(e.type), e.motion || {}))[k] === first[k]);
            const btn = (a, label, tip) => `<button class="ghost-btn small" data-action="${a}" title="${tip}">${label}</button>`;
            let h = `<div class="gs-prop-title"><svg><use href="#g-copy"/></svg>${n} elements selected</div>`;
            h += `<div class="gs-section"><div class="gs-sec-head">Move together</div>
                <div class="gs-grid4">${this.field('X', 'multi.x', b.x, { type: 'number' })}${this.field('Y', 'multi.y', b.y, { type: 'number' })}
                <div class="gs-field"><label>W</label><input type="text" value="${b.w}" disabled></div><div class="gs-field"><label>H</label><input type="text" value="${b.h}" disabled></div></div>
                <div class="gs-hint">Drag any of them on the canvas, use the arrow keys (Shift = 10 px) or type X / Y here.</div></div>`;
            h += `<div class="gs-section"><div class="gs-sec-head">Align (to the selection box)</div>
                <div class="gs-align-row">${btn('align-left', '⇤ Left', 'Line up left edges')}${btn('align-hcenter', '↔ Center', 'Line up centres (horizontal)')}${btn('align-right', 'Right ⇥', 'Line up right edges')}</div>
                <div class="gs-align-row">${btn('align-top', '⤒ Top', 'Line up top edges')}${btn('align-vcenter', '↕ Middle', 'Line up centres (vertical)')}${btn('align-bottom', 'Bottom ⤓', 'Line up bottom edges')}</div>
                <div class="gs-align-row">${btn('dist-h', '⋯ Space evenly ↔', 'Same gap between them, left to right (3 or more)')}${btn('dist-v', '⋮ Space evenly ↕', 'Same gap between them, top to bottom (3 or more)')}</div>
                <div class="gs-align-row">${btn('center-page-h', 'Center on page ↔', 'Move the group to the middle of the page')}${btn('center-page-v', 'Center on page ↕', 'Move the group to the middle of the page')}</div>
                ${n > 1 ? `<div class="gs-align-row">${btn('match-w', 'Same width', 'Give all the width of the main one (blue)')}${btn('match-h', 'Same height', 'Give all the height of the main one (blue)')}</div>` : ''}
            </div>`;
            h += `<div class="gs-section"><div class="gs-sec-head">Motion for all ${n}</div>
                ${this.field('Appear', 'multi.motion.intro', same('intro') ? first.intro : '', { type: 'select', options: (same('intro') ? [] : [['', '— mixed —']]).concat(Mo.options(Mo.INTRO, [['auto', 'Follow the menu'], ['none', 'None — no entrance']])) })}
                ${this.field('Loop', 'multi.motion.loop', same('loop') ? first.loop : '', { type: 'select', options: (same('loop') ? [] : [['', '— mixed —']]).concat(Mo.options(Mo.LOOP, [['none', 'None']])) })}
                ${types.includes('button') ? `<div class="gs-grid2">${this.field('Hover (buttons)', 'multi.motion.hover', same('hover') ? first.hover : '', { type: 'select', options: (same('hover') ? [] : [['', '— mixed —']]).concat(Mo.options(Mo.HOVER)) })}${this.field('Click (buttons)', 'multi.motion.press', same('press') ? first.press : '', { type: 'select', options: (same('press') ? [] : [['', '— mixed —']]).concat(Mo.options(Mo.PRESS)) })}</div>` : ''}
                ${this.field('Delay between each (ms) — 0 = all at once', 'multi.stagger', 0, { type: 'number', step: 10, min: 0, hint: 'Sets each one\'s Appear delay so they come in one after another (bottom layer first).' })}
            </div>`;
            h += `<div class="gs-section gs-actions-grid">
                    <button class="ghost-btn" data-action="group" title="Group them (Ctrl+G): one set of PAPI conditions for all"><svg><use href="#g-layers"/></svg><span>Group</span></button>
                    <button class="ghost-btn" data-action="multi-hide"><svg><use href="#g-eye"/></svg><span>Hide all</span></button>
                    <button class="ghost-btn" data-action="duplicate"><svg><use href="#g-copy"/></svg><span>Duplicate</span></button>
                    <button class="ghost-btn danger" data-action="delete"><svg><use href="#g-trash"/></svg><span>Delete ${n}</span></button></div>
                <div class="gs-section gs-note">Ctrl / Shift + click adds or removes one · drag on an empty spot to box-select · Ctrl+A selects all · Esc clears. The blue frame is the main one (used by "Same width / height").</div>`;
            return h;
        },

        /** X / Y of the group, motion for all */
        applyMulti(k, val) {
            const els = this.selElements();
            if (!els.length) return;
            this.checkpoint();
            if (k === 'x' || k === 'y') {
                const b = this.selBounds();
                const d = M.int(val, b[k]) - b[k];
                els.forEach(e => { e[k] += d; });
            } else if (k.startsWith('motion.')) {
                if (val === '') return;
                const mk = k.slice(7);
                els.forEach(e => {
                    if ((mk === 'hover' || mk === 'press') && e.type !== 'button') return;
                    e.motion = Object.assign(GS.Motion.elementDefaults(e.type), e.motion || {});
                    e.motion[mk] = val;
                });
            } else if (k === 'stagger') {
                const gap = Math.max(0, M.int(val, 0));
                els.forEach((e, i) => {
                    e.motion = Object.assign(GS.Motion.elementDefaults(e.type), e.motion || {});
                    e.motion.introDelay = i * gap;
                });
                if (gap) GS.toast(`Delays set: 0, ${gap}, ${gap * 2} … ms`);
            }
            this.changed();
            if (this.previewMode) this.motionReplay();
        },

        /** Align / spread / match the selection */
        arrange(how) {
            const els = this.selElements();
            if (els.length < 1) return;
            const b = this.selBounds(), m = this.menu(), main = this.element();
            this.checkpoint();
            const byX = els.slice().sort((a, c) => a.x - c.x), byY = els.slice().sort((a, c) => a.y - c.y);
            switch (how) {
                case 'align-left': els.forEach(e => { e.x = b.x; }); break;
                case 'align-right': els.forEach(e => { e.x = b.x + b.w - e.w; }); break;
                case 'align-hcenter': els.forEach(e => { e.x = Math.round(b.x + (b.w - e.w) / 2); }); break;
                case 'align-top': els.forEach(e => { e.y = b.y; }); break;
                case 'align-bottom': els.forEach(e => { e.y = b.y + b.h - e.h; }); break;
                case 'align-vcenter': els.forEach(e => { e.y = Math.round(b.y + (b.h - e.h) / 2); }); break;
                case 'dist-h': {
                    if (els.length < 3) { GS.toast('Pick 3 or more to space them evenly'); return; }
                    const gap = (b.w - els.reduce((t, e) => t + e.w, 0)) / (els.length - 1);
                    let x = b.x;
                    byX.forEach(e => { e.x = Math.round(x); x += e.w + gap; });
                    break;
                }
                case 'dist-v': {
                    if (els.length < 3) { GS.toast('Pick 3 or more to space them evenly'); return; }
                    const gap = (b.h - els.reduce((t, e) => t + e.h, 0)) / (els.length - 1);
                    let y = b.y;
                    byY.forEach(e => { e.y = Math.round(y); y += e.h + gap; });
                    break;
                }
                case 'center-page-h': { const d = Math.round((m.width - b.w) / 2) - b.x; els.forEach(e => { e.x += d; }); break; }
                case 'center-page-v': { const d = Math.round((m.height - b.h) / 2) - b.y; els.forEach(e => { e.y += d; }); break; }
                case 'match-w': if (main) els.forEach(e => { e.w = main.w; }); break;
                case 'match-h': if (main) els.forEach(e => { e.h = main.h; }); break;
            }
            this.changed();
        },

        center(axis) {
            if (this.isMulti()) return this.arrange(axis === 'h' ? 'center-page-h' : 'center-page-v');
            const e = this.element(); if (!e) return;
            const m = this.menu();
            this.checkpoint();
            if (axis === 'h') e.x = Math.round((m.width - e.w) / 2);
            else e.y = Math.round((m.height - e.h) / 2);
            this.changed();
        },

        remove() {
            const m = this.menu();
            const ids = this.selIds();
            if (!ids.length) return;
            this.checkpoint();
            m.elements = m.elements.filter(e => !ids.includes(e.id));
            this.setSel([]);
            this.changed();
        },

        duplicate() {
            const els = this.selElements();
            if (!els.length) return;
            const m = this.menu();
            this.checkpoint();
            const made = [];
            // copies go right above the topmost original, in the same order
            const top = Math.max(...els.map(e => m.elements.indexOf(e)));
            const copies = els.map(e => {
                const c = JSON.parse(JSON.stringify(e));
                c.id = M.uid(e.type[0]);
                c.x += 6; c.y += 6;
                c.name = (e.name || e.type) + ' copy';
                made.push(c.id);
                return c;
            });
            m.elements.splice(top + 1, 0, ...copies);
            this.regroupCopies(m, m, els, copies);
            this.setSel(made);
            this.changed();
        },

        /**
         * Copies of grouped elements: a group copied whole becomes a new group (same conditions, repeat and
         * component); a part of a group stays in that group when it is on the same page.
         */
        regroupCopies(fromMenu, toMenu, originals, copies, groupDefs) {
            const defs = new Map(((groupDefs || fromMenu.groups) || []).map(g => [g.id, g]));
            const fresh = new Map();
            const copySet = new Set(copies);
            toMenu.groups = toMenu.groups || [];
            originals.forEach((o, i) => {
                const c = copies[i];
                if (!o.group || !defs.has(o.group)) { c.group = ''; delete c.cid; return; }
                const whole = fromMenu === toMenu
                    ? fromMenu.elements.filter(e => e.group === o.group && !copySet.has(e)).every(e => originals.includes(e))
                    : true;
                if (!whole) {
                    c.group = o.group;
                    if (c.cid) c.cid = c.id;   // a new member of the component, not a second copy of one
                    return;
                }
                if (!fresh.has(o.group)) {
                    const g = JSON.parse(JSON.stringify(defs.get(o.group)));
                    g.id = M.uid('g');
                    if (fromMenu === toMenu) g.name += ' copy';
                    toMenu.groups.push(g);
                    fresh.set(o.group, g.id);
                }
                c.group = fresh.get(o.group);
            });
        },

        copy() {
            const els = this.selElements();
            if (!els.length) return;
            const m = this.menu();
            this.clipboard = JSON.stringify({ els, groups: (m.groups || []).filter(g => els.some(e => e.group === g.id)), menu: m.id });
            GS.toast(els.length > 1 ? `Copied ${els.length}` : 'Copied');
        },
        paste() {
            if (!this.clipboard) return;
            let clip = JSON.parse(this.clipboard);
            let list = Array.isArray(clip) ? clip : clip && clip.els ? clip.els : [clip];
            const m = this.menu();
            const originals = JSON.parse(JSON.stringify(list));
            const x0 = Math.min(...list.map(c => c.x)), y0 = Math.min(...list.map(c => c.y));
            const w = Math.max(...list.map(c => c.x + c.w)) - x0, h = Math.max(...list.map(c => c.y + c.h)) - y0;
            const dx = Math.min(x0 + 6, Math.max(0, m.width - w)) - x0, dy = Math.min(y0 + 6, Math.max(0, m.height - h)) - y0;
            this.checkpoint();
            const made = list.map(c => {
                c.id = M.uid(c.type[0]);
                c.x += dx; c.y += dy;
                m.elements.push(c);
                return c.id;
            });
            if (clip && clip.groups) {
                // pasted on the page it came from: a part of a group stays in it, a whole group is a new one
                const from = clip.menu === m.id ? m : { id: clip.menu, groups: clip.groups, elements: originals };
                this.regroupCopies(from, m, from === m ? originals.map(o => m.elements.find(e => e.id === o.id) || o) : originals, list, clip.groups);
            } else list.forEach(c => { c.group = ''; });
            this.setSel(made);
            this.changed();
        },

        layer(dir) {
            const m = this.menu();
            const ids = this.selIds();
            if (!ids.length) return;
            const idx = m.elements.map((e, i) => ids.includes(e.id) ? i : -1).filter(i => i >= 0);
            if (dir > 0 ? idx[idx.length - 1] >= m.elements.length - 1 : idx[0] <= 0) return;
            this.checkpoint();
            // move each selected one step, starting from the end it moves toward
            (dir > 0 ? idx.slice().reverse() : idx).forEach(i => {
                const j = i + dir;
                [m.elements[i], m.elements[j]] = [m.elements[j], m.elements[i]];
            });
            this.changed();
        },

        nudge(dx, dy) {
            const els = this.selElements();
            if (!els.length) return;
            this.checkpoint();
            els.forEach(e => { e.x += dx; e.y += dy; });
            this.changed();
        },

        /* ───────────── menu pages ───────────── */

        selectMenu(i) {
            this.menuIndex = M.clamp(i, 0, this.project.menus.length - 1);
            this.selected = null;
            this.propsMode = null;
            this.renderAll();
            this.zoomFit();
        },

        uniqueMenuId(base) {
            let id = M.slug(base, 'menu'), n = 2;
            while (this.project.menus.some(m => m.id === id)) id = `${M.slug(base, 'menu')}_${n++}`;
            return id;
        },

        addMenu() {
            this.checkpoint();
            const id = this.uniqueMenuId('menu');
            const cur = this.menu();
            const m = M.newMenu(id, 'New Menu');
            m.width = cur.width; m.height = cur.height;
            m.fullscreen = !!cur.fullscreen;
            m.javaMode = cur.javaMode === 'mouse' ? 'mouse' : 'hologram';
            m.mouseClose = cur.mouseClose || 'Close';
            m.mouseTitle = !!cur.mouseTitle;
            this.project.menus.push(m);
            this.menuIndex = this.project.menus.length - 1;
            this.selected = null;
            this.changed();
        },

        duplicateMenu() {
            const cur = this.menu();
            const c = JSON.parse(JSON.stringify(cur));
            c.id = this.uniqueMenuId(cur.id + '_copy');
            c.title = cur.title + ' (copy)';
            c.command = '';
            c.elements.forEach(e => { e.id = M.uid(e.type[0]); });
            this.checkpoint();
            this.project.menus.splice(this.menuIndex + 1, 0, c);
            this.menuIndex++;
            this.selected = null;
            this.changed();
        },

        async deleteMenu() {
            if (this.project.menus.length <= 1) { GS.toast('A project needs at least one menu', 'error'); return; }
            const m = this.menu();
            if (!(await window.kzConfirm(`Delete menu "${m.title || m.id}" and its ${m.elements.length} elements?`))) return;
            this.checkpoint();
            this.project.menus.splice(this.menuIndex, 1);
            this.fixSelection();
            this.selected = null;
            this.changed();
        },

        /* ───────────── zoom ───────────── */

        applyZoom() {
            const m = this.menu();
            const world = $('#gs-world');
            world.style.width = Math.ceil(m.width * this.zoom) + 'px';
            world.style.height = Math.ceil(m.height * this.zoom) + 'px';
            // room around the page (half the view on each side) so zooming at the mouse can
            // always keep that point under it, also near the edges
            const pb = $('#gs-pasteboard');
            if (pb && pb.clientWidth) world.style.margin = `${Math.round(pb.clientHeight / 2)}px ${Math.round(pb.clientWidth / 2)}px`;
            $('#gs-screen').style.transform = `scale(${this.zoom})`;
            $('#gs-screen').style.setProperty('--z', this.zoom);
        },
        setZoom(z) {
            const before = this.zoom;
            this.zoom = M.clamp(Math.round(z * 100) / 100, 0.5, 8);
            // studio-made 2D art is redrawn sharp for the new zoom
            if (before !== this.zoom && this.menu().elements.some(e => e.gen && e.gen.opts && e.gen.opts.look !== 'pixel')) this.renderCanvas();
            else this.applyZoom();
            this.renderStatus();
        },
        /** Zoom keeping the point under the mouse where it is */
        zoomAt(z, cx, cy) {
            const screen = $('#gs-screen'), pb = $('#gs-pasteboard');
            const r0 = screen.getBoundingClientRect();
            const gx = (cx - r0.left) / this.zoom, gy = (cy - r0.top) / this.zoom;
            this.setZoom(z);
            const r1 = screen.getBoundingClientRect();
            pb.scrollLeft += (r1.left + gx * this.zoom) - cx;
            pb.scrollTop += (r1.top + gy * this.zoom) - cy;
        },
        zoomStep(dir) {
            const pb = $('#gs-pasteboard');
            const r = pb.getBoundingClientRect();
            const before = this.zoom;
            this._zoomStep(dir);
            const after = this.zoom;
            if (after !== before) { this.zoom = before; this.zoomAt(after, r.left + r.width / 2, r.top + r.height / 2); }
        },
        _zoomStep(dir) {
            const steps = [0.5, 0.75, 1, 1.5, 2, 2.5, 3, 4, 5, 6, 8];
            let i = steps.findIndex(s => s >= this.zoom - 0.001);
            if (i < 0) i = steps.length - 1;
            if (dir > 0) i = Math.min(steps.length - 1, steps[i] > this.zoom + 0.001 ? i : i + 1);
            else i = Math.max(0, steps[i] < this.zoom - 0.001 ? i : i - 1);
            this.setZoom(steps[i]);
        },
        zoomFit() {
            const pb = $('#gs-pasteboard');
            const m = this.menu();
            if (!pb || !pb.clientWidth) return;
            const z = Math.min((pb.clientWidth - 80) / m.width, (pb.clientHeight - 80) / m.height);
            this.setZoom(Math.max(0.5, Math.floor(z * 4) / 4));
            this.applyZoom();
            // the page in the middle of the view
            pb.scrollLeft = (pb.scrollWidth - pb.clientWidth) / 2;
            pb.scrollTop = (pb.scrollHeight - pb.clientHeight) / 2;
        },

        /* ───────────── canvas input ───────────── */

        bindCanvas() {
            if (this._bound) return;
            this._bound = true;
            const screen = $('#gs-screen');
            const pb = $('#gs-pasteboard');

            const toLocal = (ev) => {
                const r = screen.getBoundingClientRect();
                return { x: (ev.clientX - r.left) / this.zoom, y: (ev.clientY - r.top) / this.zoom };
            };

            pb.addEventListener('mousedown', (ev) => {
                if (ev.button !== 0) return;
                if (this.previewMode) {
                    const pt = toLocal(ev);
                    if (this.dollGrab(ev, pt)) return;
                    const hit = this.hitTest(pt);
                    const panArea = !hit ? this.menu().elements.slice().reverse().find(a => a.type === 'scroll_area' && !a.hidden && a.scrollMode === 'pan2d' && pt.x >= a.x && pt.y >= a.y && pt.x < a.x + a.w && pt.y < a.y + a.h) : null;
                    if (panArea) {
                        const sx0 = ev.clientX, sy0 = ev.clientY;
                        const o0 = this.scrollOffset(panArea.id);
                        const maxX = Math.max(0, (panArea.contentW || panArea.w) - panArea.w);
                        const maxY = Math.max(0, (panArea.contentH || panArea.h) - panArea.h);
                        let panned = false;
                        const mv = (mEv) => {
                            const dx = (mEv.clientX - sx0) / this.zoom, dy = (mEv.clientY - sy0) / this.zoom;
                            if (!panned && Math.abs(dx) + Math.abs(dy) < 3) return;
                            panned = true;
                            this.previewScroll[panArea.id] = { x: M.clamp(o0.x - dx, 0, maxX), y: M.clamp(o0.y - dy, 0, maxY) };
                            this.renderCanvas();
                        };
                        const up = () => {
                            window.removeEventListener('mousemove', mv);
                            window.removeEventListener('mouseup', up);
                            if (!panned) this.previewClick(pt);
                        };
                        window.addEventListener('mousemove', mv);
                        window.addEventListener('mouseup', up);
                        return;
                    }
                    this.previewClick(pt);
                    return;
                }
                if (ev.target.closest('.gs-turn')) { this.dragTurn(ev); return; }
                const handle = ev.target.closest('.gs-handle');
                const elDiv = ev.target.closest('.gs-el');
                const additive = ev.ctrlKey || ev.shiftKey || ev.metaKey;
                let id = handle ? this.selected : (elDiv && !(this.element(elDiv.dataset.id) || {}).locked ? elDiv.dataset.id : null);
                if (!handle && elDiv && ev.altKey) {
                    // Alt+click: the next element underneath the one selected (cycles through the stack)
                    const pt = toLocal(ev);
                    const under = this.menu().elements.filter(e => !e.hidden && !e.locked && pt.x >= e.x && pt.y >= e.y && pt.x < e.x + e.w && pt.y < e.y + e.h).reverse();
                    const i = under.findIndex(e => e.id === this.selected);
                    if (under.length) id = under[(i + 1) % under.length].id;
                }
                if (!id) { this.enteredGroup = null; this.marquee(ev, toLocal, additive); return; }
                // Ctrl / Shift + click: add to or take out of the selection
                if (!handle && additive) {
                    this.toggleSel(id);
                    this.renderAll();
                    if (!this.isSel(id)) return;
                } else if (!this.isSel(id)) {
                    const el0 = this.element(id);
                    const g0 = !handle && el0 && M.groupOf(this.menu(), el0);
                    if (g0 && this.enteredGroup !== g0.id) {
                        // a click on a grouped element picks the whole group (double-click to pick one inside)
                        this.setSel(this.menu().elements.filter(x => x.group === g0.id).map(x => x.id), id);
                        this.activeGroup = g0.id;
                    } else this.setSel([id]);
                    this.renderAll();
                }
                const e = this.element(id);
                const group = handle ? [e] : this.selElements();
                const start = toLocal(ev);
                const origs = new Map(group.map(g => [g.id, { x: g.x, y: g.y, w: g.w, h: g.h }]));
                const orig = origs.get(e.id);
                const mode = handle ? handle.dataset.handle : 'move';
                let moved = false;
                const snap = (v) => this.snap ? Math.round(v / 4) * 4 : Math.round(v);
                const guidesEl = $('#gs-guides');
                const m = this.menu();
                const refXs = [Math.round(m.width / 2)];
                const refYs = [Math.round(m.height / 2)];
                m.elements.forEach(o => {
                    if (o.hidden || origs.has(o.id)) return;
                    refXs.push(o.x, Math.round(o.x + o.w / 2), o.x + o.w);
                    refYs.push(o.y, Math.round(o.y + o.h / 2), o.y + o.h);
                });
                const onMove = (mv) => {
                    const p = toLocal(mv);
                    const dx = p.x - start.x, dy = p.y - start.y;
                    if (!moved && Math.abs(dx) * this.zoom < 3 && Math.abs(dy) * this.zoom < 3) return;
                    if (!moved) { this.checkpoint(); moved = true; }
                    if (mode === 'move') {
                        // the element under the mouse snaps + magnetizes to smart alignment guides
                        const mouseBtnSnap = !mv.altKey && GS.Mouse && GS.Mouse.isMouse(m) && (e.type === 'button' || e.type === 'input' || e.type === 'control');
                        let ddx = snap(orig.x + dx) - orig.x;
                        let ddy = mouseBtnSnap ? (Math.round((orig.y + dy) / GS.Mouse.ROW) * GS.Mouse.ROW - orig.y) : (snap(orig.y + dy) - orig.y);
                        let gx = null, gy = null;
                        if (!mv.altKey) {
                            const candX = orig.x + ddx;
                            const ptsX = [candX, Math.round(candX + orig.w / 2), candX + orig.w];
                            let bestDx = 5;
                            for (const px of ptsX) for (const rx of refXs) {
                                const diff = rx - px;
                                if (Math.abs(diff) < Math.abs(bestDx)) { bestDx = diff; gx = rx; }
                            }
                            if (gx != null) ddx += bestDx;
                            if (!mouseBtnSnap) {
                                const candY = orig.y + ddy;
                                const ptsY = [candY, Math.round(candY + orig.h / 2), candY + orig.h];
                                let bestDy = 5;
                                for (const py of ptsY) for (const ry of refYs) {
                                    const diff = ry - py;
                                    if (Math.abs(diff) < Math.abs(bestDy)) { bestDy = diff; gy = ry; }
                                }
                                if (gy != null) ddy += bestDy;
                            }
                        }
                        if (guidesEl) {
                            guidesEl.innerHTML = (gx != null ? `<div class="gs-guide-v" style="left:${gx}px"></div>` : '')
                                + (gy != null ? `<div class="gs-guide-h" style="top:${gy}px"></div>` : '');
                        }
                        group.forEach(g => { const o = origs.get(g.id); g.x = o.x + ddx; g.y = o.y + ddy; });
                    } else {
                        let { x, y, w, h } = orig;
                        if (mode.includes('e')) w = Math.max(1, snap(orig.w + dx));
                        if (mode.includes('s')) h = Math.max(1, snap(orig.h + dy));
                        if (mode.includes('w')) { const nx = snap(orig.x + dx); w = Math.max(1, orig.x + orig.w - nx); x = orig.x + orig.w - w; }
                        if (mode.includes('n')) { const ny = snap(orig.y + dy); h = Math.max(1, orig.y + orig.h - ny); y = orig.y + orig.h - h; }
                        // a corner scales in proportion (Shift = freely), a side stretches
                        if (mode.length === 2 && !mv.shiftKey) {
                            const sx = w / orig.w, sy = h / orig.h;
                            const s = Math.abs(sx - 1) >= Math.abs(sy - 1) ? sx : sy;
                            w = Math.max(1, Math.round(orig.w * s));
                            h = Math.max(1, Math.round(orig.h * s));
                            if (mode.includes('w')) x = orig.x + orig.w - w;
                            if (mode.includes('n')) y = orig.y + orig.h - h;
                        }
                        Object.assign(e, { x, y, w, h });
                    }
                    this.renderCanvas();
                    this.renderStatus();
                };
                const onUp = () => {
                    window.removeEventListener('mousemove', onMove);
                    window.removeEventListener('mouseup', onUp);
                    if (guidesEl) guidesEl.innerHTML = '';
                    if (moved) this.changed();
                    else if (!handle && !additive && this.isMulti() && !this.activeGroupDef()) {
                        // a plain click (no drag) on one of many: select just that one (a picked group stays picked)
                        this.setSel([id]);
                        this.renderAll();
                    }
                };
                window.addEventListener('mousemove', onMove);
                window.addEventListener('mouseup', onUp);
            });

            pb.addEventListener('mousemove', (ev) => {
                const p = toLocal(ev);
                const m = this.menu();
                const inside = p.x >= 0 && p.y >= 0 && p.x < m.width && p.y < m.height;
                $('#gs-sb-cursor').textContent = inside ? `${Math.floor(p.x)}, ${Math.floor(p.y)}` : '';
                if (this.previewMode) {
                    const c = $('#gs-cursor');
                    c.style.left = M.clamp(p.x, 0, m.width) + 'px';
                    c.style.top = M.clamp(p.y, 0, m.height) + 'px';
                    this.previewHover(p);
                    this.dollsFollow(p);
                }
            });

            // mouse wheel = scroll pages in preview, or zoom at the mouse while editing (Shift + wheel = scroll sideways)
            pb.addEventListener('wheel', (ev) => {
                if (this.previewMode && !ev.ctrlKey) {
                    const pt = toLocal(ev);
                    const sArea = this.menu().elements.slice().reverse().find(a => a.type === 'scroll_area' && !a.hidden && pt.x >= a.x && pt.y >= a.y && pt.x < a.x + a.w && pt.y < a.y + a.h);
                    if (sArea) {
                        ev.preventDefault();
                        const dyRaw = ev.deltaMode === 1 ? ev.deltaY * 33 : ev.deltaY;
                        const dir = dyRaw > 0 ? 1 : -1;
                        const step = M.int(sArea.stepPx, 28);
                        const cur = Object.assign({}, this.scrollOffset(sArea.id));
                        const maxX = Math.max(0, (sArea.contentW || sArea.w) - sArea.w);
                        const maxY = Math.max(0, (sArea.contentH || sArea.h) - sArea.h);
                        if (sArea.scrollMode === 'horizontal' || (ev.shiftKey && sArea.scrollMode === 'pan2d')) {
                            cur.x = M.clamp(cur.x + dir * step, 0, maxX);
                        } else {
                            cur.y = M.clamp(cur.y + dir * step, 0, maxY);
                        }
                        this.previewScroll[sArea.id] = cur;
                        this.renderCanvas();
                        return;
                    }
                    const m = this.menu();
                    const dy = ev.deltaMode === 1 ? ev.deltaY * 33 : ev.deltaY;
                    const targetId = dy > 0 ? m.nextPage : dy < 0 ? m.prevPage : '';
                    if (targetId) {
                        const idx = this.project.menus.findIndex(x => x.id === targetId);
                        if (idx >= 0) {
                            ev.preventDefault();
                            this.menuIndex = idx;
                            this.renderAll();
                            this.zoomFit();
                            return;
                        }
                    }
                }
                if (ev.shiftKey && !ev.ctrlKey) return;
                ev.preventDefault();
                const dy = ev.deltaMode === 1 ? ev.deltaY * 33 : ev.deltaY;   // lines → pixels
                if (!dy) return;
                const f = Math.pow(1.0018, -Math.max(-240, Math.min(240, dy)));  // one notch ≈ ×1.2
                this.zoomAt(this.zoom * f, ev.clientX, ev.clientY);
            }, { passive: false });

            // pan: middle mouse button, or Space + drag
            let space = false;
            document.addEventListener('keydown', (ev) => {
                if (ev.code === 'Space' && !/INPUT|TEXTAREA|SELECT/.test((ev.target && ev.target.tagName) || '') && !document.querySelector('.gs-modal')) {
                    if (!space) { space = true; pb.classList.add('panning'); }
                    ev.preventDefault();
                }
            });
            document.addEventListener('keyup', (ev) => { if (ev.code === 'Space') { space = false; pb.classList.remove('panning'); } });
            pb.addEventListener('mousedown', (ev) => {
                if (!(ev.button === 1 || (ev.button === 0 && space))) return;
                ev.preventDefault();
                ev.stopImmediatePropagation();
                const sx = ev.clientX, sy = ev.clientY, sl = pb.scrollLeft, st = pb.scrollTop;
                pb.classList.add('grabbing');
                const mv = (m) => { pb.scrollLeft = sl - (m.clientX - sx); pb.scrollTop = st - (m.clientY - sy); };
                const up = () => { pb.classList.remove('grabbing'); window.removeEventListener('mousemove', mv); window.removeEventListener('mouseup', up); };
                window.addEventListener('mousemove', mv);
                window.addEventListener('mouseup', up);
            }, true);

            // double-click a grouped element: go inside the group and pick just that one
            pb.addEventListener('dblclick', (ev) => {
                if (this.previewMode) return;
                const elDiv = ev.target.closest('.gs-el');
                const e = elDiv && this.element(elDiv.dataset.id);
                if (!e || !e.group) return;
                this.enteredGroup = e.group;
                this.setSel([e.id]);
                this.renderAll();
            });

            // pages
            $('#gs-page-list').addEventListener('click', (ev) => {
                const li = ev.target.closest('li[data-i]');
                if (li) this.selectMenu(Number(li.dataset.i));
            });
            $('#gs-page-list').addEventListener('dblclick', async (ev) => {
                const li = ev.target.closest('li[data-i]');
                if (!li) return;
                const m = this.project.menus[Number(li.dataset.i)];
                const t = await window.kzPrompt('Menu title', m.title);
                if (t == null) return;
                this.checkpoint(); m.title = t; this.changed();
            });

            // layers
            $('#gs-layer-list').addEventListener('click', (ev) => {
                const gfold = ev.target.closest('[data-gfold]');
                if (gfold) {
                    const g = (this.menu().groups || []).find(x => x.id === gfold.dataset.gfold);
                    if (g) { g.collapsed = !g.collapsed; this.renderLayers(); if (this.onChange) this.onChange(); }
                    return;
                }
                const glock = ev.target.closest('[data-glock]');
                const geye = ev.target.closest('[data-geye]');
                if (glock || geye) {
                    const gid = (glock || geye).dataset[glock ? 'glock' : 'geye'];
                    const members = this.menu().elements.filter(e => e.group === gid);
                    if (!members.length) return;
                    this.checkpoint();
                    if (glock) { const v = !members.every(e => e.locked); members.forEach(e => { e.locked = v; }); }
                    else { const v = !members.every(e => e.hidden); members.forEach(e => { e.hidden = v; }); }
                    this.changed();
                    return;
                }
                const gli = ev.target.closest('li[data-group]');
                if (gli) return this.selectGroup(gli.dataset.group);
                const lock = ev.target.closest('[data-lock]');
                if (lock) {
                    const e = this.element(lock.dataset.lock);
                    if (e) { this.checkpoint(); e.locked = !e.locked; this.changed(); }
                    return;
                }
                const eye = ev.target.closest('[data-eye]');
                if (eye) {
                    const e = this.element(eye.dataset.eye);
                    if (e) { this.checkpoint(); e.hidden = !e.hidden; this.changed(); }
                    return;
                }
                const li = ev.target.closest('li[data-id]');
                if (!li) return;
                const id = li.dataset.id;
                if (ev.ctrlKey || ev.metaKey) this.toggleSel(id);
                else if (ev.shiftKey && this.selected) {
                    // Shift: everything between the main selection and this one
                    const ids = this.menu().elements.map(e => e.id);
                    const a = ids.indexOf(this.selected), b = ids.indexOf(id);
                    const range = ids.slice(Math.min(a, b), Math.max(a, b) + 1);
                    this.setSel([...new Set(this.selIds().concat(range))], id);
                } else this.setSel([id]);
                this.renderAll();
            });

            // properties
            const props = $('#gs-props');
            props.addEventListener('change', (ev) => {
                const k = ev.target.dataset && ev.target.dataset.k;
                if (!k) return;
                if (k.startsWith('multi.')) return this.applyMulti(k.slice(6), ev.target.value);
                this.applyField(k, ev.target.type === 'checkbox' ? ev.target.checked : ev.target.value, ev.target.type === 'checkbox');
            });
            props.addEventListener('click', (ev) => {
                const ptab = ev.target.closest('[data-prop-tab]');
                if (ptab) {
                    this.propTab = ptab.dataset.propTab;
                    this.renderProps();
                    return;
                }
                const vbtn = ev.target.closest('[data-var-field]');
                if (vbtn && GS.ActionBuilder) {
                    const fk = vbtn.dataset.varField;
                    const id = 'gsf-' + fk.replace(/[^a-z0-9]/gi, '_');
                    const inp = document.getElementById(id);
                    if (inp) {
                        const isReplace = fk === 'togglePapi' || fk.startsWith('vis.') || fk.startsWith('gvis.');
                        const label = fk === 'label' ? 'Label' : fk === 'togglePapi' ? 'Toggle PAPI' : (fk.startsWith('vis.') || fk.startsWith('gvis.')) ? 'Condition' : 'Text';
                        GS.ActionBuilder.openVarMenu(vbtn, (token) => {
                            const st = inp.selectionStart != null ? inp.selectionStart : inp.value.length;
                            const en = inp.selectionEnd != null ? inp.selectionEnd : st;
                            const nextVal = isReplace ? token : (inp.value.slice(0, st) + token + inp.value.slice(en));
                            const from = isReplace ? 0 : st;
                            inp.value = nextVal;
                            this.applyField(fk, nextVal, false);
                            setTimeout(() => {
                                const liveInp = document.getElementById(id) || inp;
                                if (window.PapiPicker && window.PapiPicker.selectParamInInput) {
                                    window.PapiPicker.selectParamInInput(liveInp, from, token.length);
                                }
                            }, 0);
                        }, { label });
                    }
                    return;
                }
                const kind = ev.target.closest('[data-map-kind]');
                if (kind) return this.applyField('mapMode', kind.dataset.mapKind, false);
                const look = ev.target.closest('[data-look]');
                if (look) return this.setLook(look.dataset.look);
                const pkind = ev.target.closest('[data-panel-kind]');
                if (pkind) return this.setPanelStyle({ kind: pkind.dataset.panelKind });
                const pcol = ev.target.closest('[data-panel-color]');
                if (pcol) return this.setPanelStyle({ color: pcol.dataset.panelColor });
                const pick = ev.target.closest('[data-pick]');
                if (pick) return this.setImage(pick.dataset.pick);
                const gpick = ev.target.closest('[data-gen-pick]');
                if (gpick) return this.shapeForButton(gpick.dataset.genPick, gpick.dataset.genTab);
                const clear = ev.target.closest('[data-clear]');
                if (clear) return this.clearImage(clear.dataset.clear);
                const fdel = ev.target.closest('[data-frame-del]');
                if (fdel) return this.removeFrame(Number(fdel.dataset.frameDel));
                const sgrp = ev.target.closest('[data-select-group]');
                if (sgrp) return this.selectGroup(sgrp.dataset.selectGroup);
                const gdel = ev.target.closest('[data-del-gvis]');
                if (gdel) {
                    const g = this.activeGroupDef();
                    if (g) { this.checkpoint(); g.visibility.splice(Number(gdel.dataset.delGvis), 1); this.changed(); }
                    return;
                }
                const rdup = ev.target.closest('[data-dup-reward]');
                if (rdup) {
                    const el = this.element(), idx = Number(rdup.dataset.dupReward);
                    if (el && el.type === 'roulette' && el.rewards && el.rewards[idx]) {
                        this.checkpoint();
                        const copy = JSON.parse(JSON.stringify(el.rewards[idx]));
                        copy.id = newRewardId(el.rewards);
                        copy.name = (copy.name || 'Reward') + ' (copy)';
                        el.rewards.splice(idx + 1, 0, copy);
                        this.rewardOpen = { el: el.id, idx: idx + 1 };
                        this.changed();
                    }
                    return;
                }
                const rgive = ev.target.closest('[data-reward-give]');
                if (rgive) {
                    const el = this.element(), idx = Number(rgive.dataset.rewardGive);
                    const rw = el && el.rewards && el.rewards[idx];
                    if (rw) {
                        const vn = vanillaItem(rw.item);
                        if (!vn) { GS.toast('Give works for vanilla items; write the give command of your item plugin in Win Actions', 'warn'); return; }
                        this.checkpoint();
                        rw.actions = [`console:give %player_name% ${vn} 1`].concat(rw.actions || []);
                        if (!rw.actions.some(a => /^message:/i.test(a))) rw.actions.push(`message:&7You won &f${rw.name || prettyItemName(rw.item)}&7!`);
                        this.changed();
                    }
                    return;
                }
                const rtog = ev.target.closest('[data-reward-toggle]');
                if (rtog && !ev.target.closest('input, button')) {
                    const el = this.element(), idx = Number(rtog.dataset.rewardToggle);
                    const isOpen = this.rewardOpen && this.rewardOpen.el === (el && el.id) && this.rewardOpen.idx === idx;
                    this.rewardOpen = isOpen ? null : { el: el && el.id, idx };
                    this.renderProps();
                    return;
                }
                const rdel = ev.target.closest('[data-del-reward]');
                if (rdel) {
                    const el = this.element();
                    if (el && el.type === 'roulette' && Array.isArray(el.rewards) && el.rewards.length > 1) {
                        this.checkpoint();
                        el.rewards.splice(Number(rdel.dataset.delReward), 1);
                        this.rewardOpen = null;
                        this.changed();
                    }
                    return;
                }
                const vdel = ev.target.closest('[data-del-vis]');
                if (vdel) {
                    const el = this.element();
                    if (el && Array.isArray(el.visibility)) {
                        this.checkpoint();
                        el.visibility.splice(Number(vdel.dataset.delVis), 1);
                        this.changed();
                    }
                    return;
                }
                const rpick = ev.target.closest('[data-pick-reward]');
                if (rpick && GS.Items) {
                    const el = this.element(), idx = Number(rpick.dataset.pickReward);
                    if (el && el.type === 'roulette' && el.rewards && el.rewards[idx]) {
                        GS.Items.pick(el.rewards[idx].item || '').then(id => {
                            if (!id) return;
                            this.checkpoint();
                            this.setRewardItem(el.rewards[idx], id);
                            this.changed();
                        });
                    }
                    return;
                }
                const jm = ev.target.closest('[data-java-mode]');
                if (jm) { this.switchJavaMode(jm.dataset.javaMode); return; }
                const act = ev.target.closest('[data-action]');
                if (!act) return;
                const a = act.dataset.action;
                if (a === 'add-vis') {
                    const el = this.element();
                    if (el) {
                        this.checkpoint();
                        el.visibility = el.visibility || [];
                        el.visibility.push({ papi: '%mmocore_level%', op: '>=', value: '1', invert: false });
                        this.changed();
                    }
                }
                else if (a === 'add-gvis') {
                    const g = this.activeGroupDef();
                    if (g) {
                        this.checkpoint();
                        g.visibility.push({ papi: '%mmocore_level%', op: '>=', value: '1', invert: false });
                        this.changed();
                    }
                }
                else if (a === 'live-players') {
                    GS.Live.serverStatus().then(st => {
                        this.livePlayers = (st.players || []).map(p => p.name);
                        if (!this.livePlayers.length) GS.toast('Nobody is online on the server', 'warn');
                        this.renderProps();
                    }).catch(err => GS.toast(err.message, 'error'));
                }
                else if (a === 'live-values') {
                    const player = this.livePlayer || (this.livePlayers || [])[0];
                    const { papi, perms } = this.previewConditionInputs(this.menu());
                    GS.Live.playerValues(player, papi, perms).then(r => {
                        const tv = this.previewTestValues();
                        Object.entries(r.values || {}).forEach(([k, v]) => { tv[k] = String(v); });
                        Object.entries(r.perms || {}).forEach(([k, v]) => { if (v) delete tv['perm:' + k]; else tv['perm:' + k] = 'false'; });
                        if (this.onChange) this.onChange();
                        this.renderCanvas();
                        this.renderProps();
                        GS.toast(`Preview shows the menu as ${r.player} sees it`, 'ok');
                    }).catch(err => GS.toast(err.message, 'error'));
                }
                else if (a === 'preview-values-reset') {
                    this.project.previewPapi = {};
                    if (this.onChange) this.onChange();
                    this.renderCanvas();
                    this.renderProps();
                }
                else if (a === 'make-component') {
                    const g = this.activeGroupDef();
                    if (g) {
                        this.checkpoint();
                        const c = M.makeComponent(this.project, this.menu(), g);
                        this.changed();
                        GS.toast(`Component "${c.name}" made — insert it on other pages from the page settings (click an empty spot)`, 'ok');
                    }
                }
                else if (a === 'detach-component') {
                    const g = this.activeGroupDef();
                    if (g) { this.checkpoint(); g.component = ''; this.changed(); }
                }
                else if (act.dataset.insertComponent) {
                    this.checkpoint();
                    const r = M.insertComponent(this.project, this.menu(), act.dataset.insertComponent);
                    if (r) {
                        this.setSel(r.elements.map(e => e.id));
                        this.activeGroup = r.group.id;
                        this.changed();
                    }
                }
                else if (act.dataset.deleteComponent) {
                    const id = act.dataset.deleteComponent;
                    if (M.componentUses(this.project, id).length) { GS.toast('Detach or delete its uses first', 'warn'); return; }
                    this.checkpoint();
                    this.project.components = (this.project.components || []).filter(c => c.id !== id);
                    this.changed();
                }
                else if (a === 'repeat-fit') {
                    const g = this.activeGroupDef();
                    const b = g && this.groupBounds(g.id);
                    if (g && b) {
                        this.checkpoint();
                        const r = M.normRepeat(g.repeat);
                        if (r.cols > 1) r.dx = b.w + 4;
                        if (r.count > r.cols || r.cols === 1) r.dy = b.h + 4;
                        g.repeat = r;
                        this.changed();
                    }
                }
                else if (a === 'group') this.groupSelection();
                else if (a === 'ungroup') this.ungroupSelection();
                else if (a === 'add-reward') {
                    const el = this.element();
                    if (el && el.type === 'roulette') {
                        this.checkpoint();
                        el.rewards = el.rewards || [];
                        el.rewards.push({ id: newRewardId(el.rewards), name: 'Emerald', item: 'minecraft:emerald', color: '#22c55e', weight: 10, actions: ['console:give %player_name% emerald 8', 'message:&7You won &fEmerald x8&7!'] });
                        this.rewardOpen = { el: el.id, idx: el.rewards.length - 1 };
                        this.changed();
                    }
                }
                else if (a === 'reward-normalize') {
                    const el = this.element();
                    if (el && el.type === 'roulette' && el.rewards && el.rewards.length) {
                        this.checkpoint();
                        const shares = this.rewardShares(el.rewards);
                        el.rewards.forEach((rw, i) => { rw.weight = shares[i] >= 1 ? Math.round(shares[i] * 10) / 10 : Math.max(0.01, Math.round(shares[i] * 100) / 100); });
                        this.changed();
                    }
                }
                else if (a === 'test-spin') {
                    const el = this.element();
                    if (el && el.type === 'roulette') {
                        if (!this.previewMode) this.togglePreview();
                        this.startPreviewSpin(el.id);
                    }
                }
                else if (a === 'fit-roulette') {
                    const el = this.element();
                    if (el && el.type === 'roulette') {
                        this.checkpoint();
                        this.fitRouletteFrame(el);
                        this.changed();
                    }
                }
                else if (a === 'add-spin-btn') {
                    const el = this.element();
                    if (el && el.type === 'roulette') {
                        const m = this.menu();
                        const b = M.newElement('button', m);
                        b.name = 'Spin ' + (el.name || 'Crate');
                        b.label = '&e&lSPIN!';
                        b.w = 96; b.h = 22;
                        b.x = Math.round(el.x + (el.w - b.w) / 2);
                        b.y = Math.min(m.height - b.h - 4, el.y + el.h + 8);
                        b.actions = ['spin:' + el.id];
                        if (el.scrollGroup) b.scrollGroup = el.scrollGroup;
                        this.checkpoint();
                        m.elements.push(b);
                        this.selected = b.id;
                        this.changed();
                    }
                }
                else if (a === 'assign-scroll-children') {
                    const area = this.element();
                    if (area && area.type === 'scroll_area') {
                        let cnt = 0;
                        this.checkpoint();
                        this.menu().elements.forEach(x => {
                            if (x === area || x.type === 'scroll_area') return;
                            if (x.x >= area.x && x.y >= area.y && x.x < area.x + (area.contentW || area.w) && x.y < area.y + (area.contentH || area.h)) {
                                x.scrollGroup = area.id;
                                cnt++;
                            }
                        });
                        this.changed();
                        GS.toast(`Assigned ${cnt} elements into ${area.name || area.id}`, 'ok');
                    }
                }
                else if (a === 'fit-image') this.fitImage();
                else if (a === 'add-frames') this.addFrames();
                else if (a === 'clear-frames') this.clearFrames();
                else if (a === 'play-motion') this.playMotion();
                else if (a === 'edit-gen') this.editGenerated();
                else if (a === 'pixel-edit') this.pixelEdit();
                else if (a === 'pick-item') this.pickItem();
                else if (a === 'pick-model') this.pickModel();
                else if (a === 'open-custom-assets') GS.CustomAssets && GS.CustomAssets.openManagerDialog(() => this.renderAll());
                else if (a === 'jump-link') this.jumpLink();
                else if (a === 'create-link') this.createLinkedPage();
                else if (a === 'link-confirm') this.linkConfirmDialog();
                else if (a === 'add-next-page') this.addNextPage();
                else if (a === 'open-flow') this.openFlowDialog();
                else if (a === 'fit-388') {
                    if (GS.Mouse) {
                        this.checkpoint();
                        GS.Mouse.fitMenuToWidth(this.menu(), GS.Mouse.SAFE_W);
                        this.changed();
                        this.zoomFit();
                        GS.toast('Resized menu to 388 px wide', 'ok');
                    }
                }
                else if (a === 'fs-this' || a === 'fs-all') {
                    this.checkpoint();
                    (a === 'fs-all' ? this.project.menus : [this.menu()]).forEach(mm => { mm.fullscreen = true; });
                    this.changed();
                }
                else if (/^(align-|dist-|center-page-|match-)/.test(a)) this.arrange(a);
                else if (a === 'multi-hide') { this.checkpoint(); this.selElements().forEach(e => { e.hidden = true; }); this.setSel([]); this.changed(); }
                else if (a === 'duplicate') this.duplicate();
                else if (a === 'delete') this.remove();
                else if (a === 'close-cursor') { this.propsMode = null; this.renderProps(); }
            });

            $('#gs-namespace').addEventListener('change', (ev) => {
                const v = M.slug(ev.target.value, 'kaizerui');
                ev.target.value = v;
                if (v === this.project.namespace) return;
                this.checkpoint(); this.project.namespace = v; this.changed();
            });
            $('#gs-platform').addEventListener('click', (ev) => {
                const b = ev.target.closest('[data-platform]');
                if (!b) return;
                this.platform = b.dataset.platform;
                this.renderCanvas(); this.renderStatus();
            });
            const simBtn = $('#gs-sim-btn');
            if (simBtn) simBtn.addEventListener('click', () => this.openSimPopover(simBtn));
        },

        /* ───────────── Player Model in 3D: angle, drag to turn, live turning in Preview ───────────── */

        /** How a Player Model is drawn now: its Angle, or in Preview what the game would show */
        dollView(e) {
            if (e.java3d === false) return { yaw: 0 };       // flat skin in game: just the front
            const live = this.previewMode && this._dolls && this._dolls[e.id];
            return Object.assign({ yaw: M.num(e.angle, 0), headYaw: 0, headPitch: 0 }, live || {});
        },
        redrawDoll(e) {
            const cv = document.querySelector(`#gs-elements .gs-el[data-id="${e.id}"] canvas.gs-doll`);
            if (cv && GS.Items) GS.Items.drawPlayer(cv, this.dollView(e));
        },
        /** Drag the round handle under a selected Player Model: left / right turns it (360°) */
        dragTurn(ev) {
            const e = this.element();
            if (!e || e.type !== 'player_model') return;
            ev.preventDefault();
            const x0 = ev.clientX, a0 = M.num(e.angle, 0);
            let moved = false;
            const wrapDeg = (a) => { a = ((a + 180) % 360 + 360) % 360 - 180; return Math.round(a); };
            const onMove = (mv) => {
                const dx = mv.clientX - x0;
                if (!moved && Math.abs(dx) < 2) return;
                if (!moved) { this.checkpoint(); moved = true; }
                e.angle = wrapDeg(a0 - dx * 1.2);      // drag right = the front turns right
                this.redrawDoll(e);
                const inp = document.getElementById('gsf-angle');
                if (inp) inp.value = e.angle;
            };
            const onUp = () => {
                window.removeEventListener('mousemove', onMove);
                window.removeEventListener('mouseup', onUp);
                if (moved) { this.changed(); this.renderProps && this.renderProps(); }
            };
            window.addEventListener('mousemove', onMove);
            window.addEventListener('mouseup', onUp);
        },
        /**
         * Preview, Turn = drag: press on the player and move to turn it; let go = drop it.
         * A click without moving keeps holding it (like in game on Java) until the next click.
         */
        dollGrab(ev, p) {
            if (this._grab) { if (this._grab.stopMove) this._grab.stopMove(); this._grab = null; return true; }   // second click drops it
            const e = this.menu().elements.slice().reverse().find(x => x.type === 'player_model' && !x.hidden && x.turn !== 'spin'
                && p.x >= x.x && p.y >= x.y && p.x < x.x + x.w && p.y < x.y + x.h);
            if (!e) return false;
            this._dolls = this._dolls || {};
            const yaw0 = (this._dolls[e.id] && this._dolls[e.id].yaw != null) ? this._dolls[e.id].yaw : M.num(e.angle, 0);
            const grab = this._grab = { id: e.id, x: ev.clientX, yaw0, moved: false };
            const onMove = (mv) => {
                if (this._grab !== grab) return;
                const dx = mv.clientX - grab.x;
                if (Math.abs(dx) > 2) grab.moved = true;
                const newYaw = grab.yaw0 - dx * 1.2;
                this._dolls[e.id] = { yaw: newYaw, baseYaw: newYaw };      // drag right = the front turns right
                this.redrawDoll(e);
            };
            const onUp = () => {
                window.removeEventListener('mouseup', onUp);
                if (grab.moved) { window.removeEventListener('mousemove', onMove); if (this._grab === grab) this._grab = null; }
                else grab.stopMove = () => window.removeEventListener('mousemove', onMove);
            };
            window.addEventListener('mousemove', onMove);
            window.addEventListener('mouseup', onUp);
            return true;
        },
        /** Preview: models with Turn = cursor / mouse follow the cursor like in game */
        dollsFollow(p) {
            const m = this.menu();
            this._dolls = this._dolls || {};
            m.elements.forEach(e => {
                if (e.type !== 'player_model' || e.hidden || (this._grab && this._grab.id === e.id)) return;
                const cur = this._dolls[e.id] || {};
                const base = cur.baseYaw != null ? cur.baseYaw : M.num(e.angle, 0);
                if (e.turn === 'mouse') {
                    // the whole player turns as the cursor moves over the menu: one side to the other = a full turn
                    const rel = M.clamp((p.x - (e.x + e.w / 2)) / Math.max(1, m.width / 2), -1, 1);
                    this._dolls[e.id] = { yaw: base - rel * 180, baseYaw: base };   // the front follows the cursor's side
                } else if (e.turn === 'cursor') {
                    // the head looks at the cursor (up to 60° aside, 50° up / down)
                    const hx = e.x + e.w / 2, hy = e.y + e.h * 0.12;
                    const dist = Math.max(e.h, 40);
                    const yawTo = Math.atan2(p.x - hx, dist) * 180 / Math.PI;
                    const pitchTo = Math.atan2(p.y - hy, dist) * 180 / Math.PI;
                    this._dolls[e.id] = { yaw: base, baseYaw: base, headYaw: M.clamp(-yawTo, -60, 60), headPitch: M.clamp(-pitchTo, -50, 50) };
                } else return;
                this.redrawDoll(e);
            });
        },
        /** Preview: spinning models keep turning */
        dollsSpin() {
            if (this._dollRaf) cancelAnimationFrame(this._dollRaf);
            this._dollRaf = 0;
            this._dolls = {};
            if (!this.previewMode && this._grab) { if (this._grab.stopMove) this._grab.stopMove(); this._grab = null; }
            if (!this.previewMode) return;
            const spin = this.menu().elements.filter(e => e.type === 'player_model' && !e.hidden && e.turn === 'spin');
            if (!spin.length) return;
            const t0 = performance.now();
            const tick = (now) => {
                if (!this.previewMode) { this._dollRaf = 0; return; }
                spin.forEach(e => {
                    this._dolls[e.id] = { yaw: M.num(e.angle, 0) + M.num(e.spinSpeed, 45) * (now - t0) / 1000 };
                    this.redrawDoll(e);
                });
                this._dollRaf = requestAnimationFrame(tick);
            };
            this._dollRaf = requestAnimationFrame(tick);
        },

        /* ───────────── play preview ───────────── */

        hitTest(p) {
            const els = this.previewMode ? M.expandRepeats(this.menu()) : this.menu().elements;
            for (let i = els.length - 1; i >= 0; i--) {
                const e = els[i];
                if (!this.shownInPreview(e) || (e.type !== 'button' && e.type !== 'input' && e.type !== 'control')) continue;
                const eff = this.effectivePos(e);
                if (eff.area && (p.x < eff.area.x || p.y < eff.area.y || p.x >= eff.area.x + eff.area.w || p.y >= eff.area.y + eff.area.h)) continue;
                if (p.x >= eff.x && p.y >= eff.y && p.x < eff.x + e.w && p.y < eff.y + e.h) return e;
            }
            return null;
        },
        tooltipAt(p) {
            const els = this.previewMode ? M.expandRepeats(this.menu()) : this.menu().elements;
            for (let i = els.length - 1; i >= 0; i--) {
                const e = els[i];
                if (!this.shownInPreview(e) || !e.tooltip || !String(e.tooltip).trim()) continue;
                if (p.x >= e.x && p.y >= e.y && p.x < e.x + e.w && p.y < e.y + e.h) return e;
            }
            return null;
        },
        previewHover(p) {
            const hit = this.hitTest(p);
            $$('#gs-elements .gs-el').forEach(d => d.classList.toggle('hover', !!hit && d.dataset.id === hit.id));
            if (this._mo) this._mo.hovered = hit ? hit.id : null;
            const box = $('#gs-tooltip');
            if (!box) return;
            const tipEl = this.tooltipAt(p);
            if (!tipEl) { box.style.display = 'none'; return; }
            const html = String(tipEl.tooltip).split('\n').map(line => mcToHtml(samplePapi(line), '#ffffff')).join('<br>');
            box.innerHTML = html;
            box.style.display = 'block';
            const m = this.menu();
            const bw = box.offsetWidth || 80, bh = box.offsetHeight || 20;
            let tx = p.x + 8, ty = p.y + 8;
            if (tx + bw > m.width - 2) tx = Math.max(2, p.x - bw - 6);
            if (ty + bh > m.height - 2) ty = Math.max(2, p.y - bh - 6);
            box.style.left = Math.round(tx) + 'px';
            box.style.top = Math.round(ty) + 'px';
        },
        previewClick(p) {
            const cur = this.menu();
            let hit = null;
            if (this.previewDropdownId && GS.Controls) {
                const ddEl = cur.elements.find(x => x.id === this.previewDropdownId && x.type === 'control' && x.controlKind === 'dropdown');
                this.previewDropdownId = null;
                if (ddEl) {
                    const lay = GS.Controls.popupLayoutOf(ddEl, cur);
                    const picked = lay.items.find(it => p.x >= lay.x && p.x <= lay.x + lay.w && p.y >= it.y && p.y <= it.y + it.h);
                    if (picked) {
                        this.previewVars[ddEl.varName] = picked.value;
                        this.renderCanvas();
                        if (!(ddEl.actions && ddEl.actions.length)) return;
                        hit = ddEl;
                    }
                }
                if (!hit) { this.renderCanvas(); return; }
            }
            if (!hit) {
                hit = this.hitTest(p);
                if (!hit) return;
                if (this._mo) this._mo.press[hit.id] = this._mo.now();
                if (hit.type === 'control' && GS.Controls) {
                    const vals = GS.Controls.valuesOf(hit);
                    const curV = GS.Controls.resolveValue(hit, this.previewVars[hit.varName]);
                    const zones = GS.Controls.zonesOf(hit);
                    const z = zones.find(zz => p.x >= zz.x && p.x <= zz.x + zz.w && p.y >= zz.y && p.y <= zz.y + zz.h) || zones[0];
                    if (!z) return;
                    if (z.op === 'dropdown') {
                        this.previewDropdownId = hit.id;
                        this.renderCanvas();
                        return;
                    }
                    let nextV = curV;
                    const idx = Math.max(0, vals.indexOf(curV));
                    if (z.op === 'prev') nextV = vals[Math.max(0, idx - 1)];
                    else if (z.op === 'next') nextV = vals[Math.min(vals.length - 1, idx + 1)];
                    else if (z.op === 'toggle') nextV = curV === 'on' ? 'off' : 'on';
                    else if (z.op === 'set' && z.val !== '') nextV = z.val;
                    if (z.op === 'none') return;
                    this.previewVars[hit.varName] = nextV;
                    this.renderCanvas();
                    if (!(hit.actions && hit.actions.length) && !(hit.onActions && hit.onActions.length) && !(hit.offActions && hit.offActions.length)) return;
                }
            }
            if (hit.type === 'input') {
                const vname = hit.varName || 'qty';
                const curV = (vname in this.previewVars) ? this.previewVars[vname] : (hit.defaultValue == null ? '1' : String(hit.defaultValue));
                const nextV = window.prompt(hit.promptTitle || `Enter ${vname}`, curV);
                if (nextV == null) return;
                let cleaned = String(nextV).trim();
                if (hit.inputType !== 'text') {
                    let n = Number(cleaned);
                    if (!Number.isFinite(n)) { GS.toast('Please enter a valid number', 'error'); return; }
                    if (hit.min != null) n = Math.max(Number(hit.min), n);
                    if (hit.max != null) n = Math.min(Number(hit.max), n);
                    cleaned = Number.isInteger(n) ? String(n) : String(Math.round(n * 100) / 100);
                }
                this.previewVars[vname] = cleaned;
                this.renderCanvas();
                if (!(hit.actions && hit.actions.length)) return;
            }
            let rawActs = (hit.actions || []).slice();
            if (hit.type === 'control' && (hit.controlKind === 'switch' || hit.controlKind === 'checkbox')) {
                rawActs = rawActs.concat(this.previewVars[hit.varName] === 'on' ? (hit.onActions || []) : (hit.offActions || []));
            }
            const preCheck = rawActs.map(a => String(a).trim()).filter(Boolean);
            for (const ra of preCheck) {
                if (!/^require:/i.test(ra)) continue;
                const rest = ra.slice(8).trim();
                const bar = rest.indexOf('|');
                const expr = (bar >= 0 ? rest.slice(0, bar) : rest).trim();
                const failMsg = (bar >= 0 ? rest.slice(bar + 1) : '&cRequirement not met!').trim().replace(/&[0-9a-fk-or]/gi, '');
                if (!/^perm:/i.test(expr)) {
                    const rm = /^(.*?)\s*(>=|<=|==|!=|!contains|contains|>|<|=)\s*(.*)$/i.exec(expr);
                    if (rm) {
                        const l = this.resolvePreviewVars(rm[1].trim()), r = this.resolvePreviewVars(rm[3].trim());
                        const ln = Number(String(l).replace(/[,$]/g, '')), rn = Number(String(r).replace(/[,$]/g, ''));
                        const bothNum = l !== '' && r !== '' && Number.isFinite(ln) && Number.isFinite(rn);
                        const op = rm[2].toLowerCase();
                        const ok = op === '>=' ? (bothNum && ln >= rn) : op === '<=' ? (bothNum && ln <= rn)
                            : op === '>' ? (bothNum && ln > rn) : op === '<' ? (bothNum && ln < rn)
                            : (op === '==' || op === '=') ? (bothNum ? ln === rn : l.toLowerCase() === r.toLowerCase())
                            : op === '!=' ? (bothNum ? ln !== rn : l.toLowerCase() !== r.toLowerCase())
                            : op === 'contains' ? l.toLowerCase().includes(r.toLowerCase())
                            : op === '!contains' ? !l.toLowerCase().includes(r.toLowerCase()) : true;
                        if (!ok) { GS.toast(failMsg || 'Requirement not met', 'error'); return; }
                    }
                }
            }
            if (hit.type === 'button' && (hit.toggleVar || hit.togglePapi)) {
                const nextOn = !this.isToggleOn(hit);
                if (hit.toggleVar) {
                    this.previewVars[hit.toggleVar] = nextOn ? 'true' : 'false';
                    this.previewVars[hit.toggleVar + '_state'] = nextOn ? 'ON' : 'OFF';
                }
                rawActs = rawActs.concat(nextOn ? (hit.onActions || []) : (hit.offActions || []));
                this.renderCanvas();
            }
            const acts = rawActs.map(a => String(a).trim()).filter(Boolean);
            let toggledInAct = false;
            acts.forEach(a => {
                if (/^require:/i.test(a)) return;
                if (/^toggle:/i.test(a)) {
                    const spec = a.slice(7).trim();
                    const ci = spec.indexOf(':');
                    const tv = (ci >= 0 ? spec.slice(0, ci) : spec).trim();
                    if (tv) {
                        const mode = ci >= 0 ? spec.slice(ci + 1).trim().toLowerCase() : '';
                        const curState = this.isToggleOn({ toggleVar: tv, toggleDefault: true });
                        const nxt = mode === 'on' || mode === 'true' ? true : (mode === 'off' || mode === 'false' ? false : !curState);
                        this.previewVars[tv] = nxt ? 'true' : 'false';
                        this.previewVars[tv + '_state'] = nxt ? 'ON' : 'OFF';
                        toggledInAct = true;
                    }
                } else if (/^set:/i.test(a)) {
                    const kv = a.slice(4), eq = kv.indexOf('=');
                    if (eq > 0) this.previewVars[kv.slice(0, eq).trim()] = this.resolvePreviewVars(kv.slice(eq + 1).trim());
                } else if (/^add:/i.test(a)) {
                    const kv = a.slice(4), eq = kv.indexOf('=');
                    if (eq > 0) {
                        const k = kv.slice(0, eq).trim();
                        const d = Number(this.resolvePreviewVars(kv.slice(eq + 1).trim())) || 0;
                        const c = Number(this.resolvePreviewVars('{' + k + '}')) || 0;
                        this.previewVars[k] = String(c + d);
                    }
                } else if (/^mul:/i.test(a)) {
                    const kv = a.slice(4), eq = kv.indexOf('=');
                    if (eq > 0) {
                        const k = kv.slice(0, eq).trim();
                        const m = Number(this.resolvePreviewVars(kv.slice(eq + 1).trim())) || 1;
                        const c = Number(this.resolvePreviewVars('{' + k + '}')) || 0;
                        this.previewVars[k] = String(c * m);
                    }
                }
            });
            if (toggledInAct) this.renderCanvas();
            const open = acts.map(a => /^open:([^?]+)(?:\?(.*))?$/.exec(a)).find(Boolean);
            const spinAct = acts.map(a => /^spin(?::(.*))?$/i.exec(a)).find(Boolean);
            const scrollAct = acts.map(a => /^scroll:([^:]+):(.+)$/i.exec(a)).find(Boolean);
            const hasBack = acts.some(a => a.toLowerCase() === 'back');
            const hasNext = acts.some(a => a.toLowerCase() === 'next');
            const hasPrev = acts.some(a => a.toLowerCase() === 'prev');
            const others = acts.filter(a => !/^(open:|spin(?::|$)|scroll:|back$|next$|prev$|set:|add:|mul:|toggle:|require:)/i.test(a));
            if (others.length) {
                const msgList = others.map(o => {
                    const res = this.resolvePreviewVars(o);
                    if (/^(buy|sell|trade|pay|sellhand):/i.test(res)) return '[Vault Preview] ' + res;
                    return res;
                });
                GS.toast(msgList.join('  ·  '));
            }
            if (spinAct) this.startPreviewSpin((spinAct[1] || '').trim());
            if (scrollAct) {
                const areaId = scrollAct[1].trim();
                const area = cur.elements.find(a => a.id === areaId && a.type === 'scroll_area');
                if (area) {
                    if (/^reset$/i.test(scrollAct[2].trim())) this.previewScroll[area.id] = { x: 0, y: 0 };
                    else {
                        const [dxS, dyS] = scrollAct[2].split(':');
                        const o = Object.assign({}, this.scrollOffset(area.id));
                        const maxX = Math.max(0, (area.contentW || area.w) - area.w);
                        const maxY = Math.max(0, (area.contentH || area.h) - area.h);
                        o.x = M.clamp(o.x + (Number(dxS) || 0), 0, maxX);
                        o.y = M.clamp(o.y + (Number(dyS) || 0), 0, maxY);
                        this.previewScroll[area.id] = o;
                    }
                    this.renderCanvas();
                }
            }
            if (open) {
                if (open[2]) {
                    open[2].split('&').forEach(pair => {
                        const eq = pair.indexOf('=');
                        if (eq > 0) {
                            const k = decodeURIComponent(pair.slice(0, eq).trim());
                            const v = decodeURIComponent(pair.slice(eq + 1).trim());
                            this.previewVars[k] = this.resolvePreviewVars(v);
                        }
                    });
                }
                const targetId = this.resolvePreviewVars(open[1].trim());
                const i = this.project.menus.findIndex(m => m.id === targetId);
                if (i >= 0) {
                    this.previewHistory.push(cur.id);
                    this.menuIndex = i; this.renderAll(); this.zoomFit();
                } else GS.toast(`Menu "${targetId}" does not exist`, 'error');
            } else if (hasBack) {
                const prevId = this.previewHistory.pop();
                const i = prevId ? this.project.menus.findIndex(m => m.id === prevId) : -1;
                if (i >= 0) { this.menuIndex = i; this.renderAll(); this.zoomFit(); }
                else GS.toast('(menu closes — no previous page)');
            } else if (hasNext && cur.nextPage) {
                const i = this.project.menus.findIndex(m => m.id === cur.nextPage);
                if (i >= 0) { this.menuIndex = i; this.renderAll(); this.zoomFit(); }
            } else if (hasPrev && cur.prevPage) {
                const i = this.project.menus.findIndex(m => m.id === cur.prevPage);
                if (i >= 0) { this.menuIndex = i; this.renderAll(); this.zoomFit(); }
            } else if (hit.closeOnClick || acts.includes('close')) GS.toast('(menu closes)');
            else if (acts.some(a => /^(set|add|mul):/i.test(a))) this.renderCanvas();
        },
        /* ───────────── motion preview (same presets as the game) ───────────── */

        /** Starts (or keeps) the animation loop for the page on the canvas */
        motionAttach() {
            const m = this.menu();
            const replay = !this._mo || this._mo.menu !== m.id || this._mo.replay;
            const els = new Map($$('#gs-elements .gs-el').map(d => [d.dataset.id, d]));
            if (!replay) { Object.assign(this._mo, { els, clips: GS.Motion.resolve(m), frame: {} }); return; }
            const old = this._mo;
            const mo = this._mo = {
                menu: m.id, els, clips: GS.Motion.resolve(m), t0: performance.now(), hovered: old ? old.hovered : null,
                hw: {}, press: {}, frame: {}, last: performance.now(), replay: false,
                now() { return (performance.now() - this.t0) / 1000; }
            };
            if (old && old.raf) cancelAnimationFrame(old.raf);
            const tick = () => {
                if (this._mo !== mo) return;
                this.motionFrame(mo);
                mo.raf = requestAnimationFrame(tick);
            };
            tick();
        },
        motionReplay() { if (this._mo) this._mo.replay = true; this.renderCanvas(); },
        motionStop() {
            if (!this._mo) return;
            if (this._mo.raf) cancelAnimationFrame(this._mo.raf);
            this._mo = null;
            const w = $('#gs-elements');
            if (w) { w.style.transform = ''; w.style.opacity = ''; }
        },
        motionFrame(mo) {
            const Mo = GS.Motion, m = this.menu();
            const t = mo.now();
            const dt = Math.min(0.1, (performance.now() - mo.last) / 1000);
            mo.last = performance.now();
            const wrap = $('#gs-elements');
            const open = Mo.sample(mo.clips.open, t);
            const piv = (mo.clips.open && mo.clips.open.pivot) || [0.5, 0.5];
            wrap.style.transformOrigin = `${piv[0] * 100}% ${piv[1] * 100}%`;
            wrap.style.transform = Mo.css(open);
            wrap.style.opacity = String(open.alpha / 100);
            if (m.fullscreen) {
                const a = M.clamp(M.num(m.backdropAlpha, 0.6), 0, 1) * open.alpha / 100;
                const [r, g, b] = (m.backdrop || '#000000').replace('#', '').match(/../g).map(x => parseInt(x, 16));
                $('#gs-screen').style.setProperty('--backdrop', `rgba(${r},${g},${b},${a})`);
            }
            m.elements.forEach(e => {
                const d = mo.els.get(e.id);
                if (!d) return;
                const c = mo.clips.elements[e.id] || {};
                let st = Mo.rest();
                if (c.intro) st = Mo.combine(st, Mo.sample(c.intro, t));
                if (c.loop && t >= c.loop.delay) st = Mo.combine(st, Mo.sample(c.loop, t));
                if (c.hover) {
                    const target = mo.hovered === e.id ? 1 : 0;
                    let w = mo.hw[e.id] || 0;
                    const step = c.hover.length > 0 ? dt / c.hover.length : 1;
                    w = target > w ? Math.min(1, w + step) : Math.max(0, w - step);
                    mo.hw[e.id] = w;
                    st = Mo.combine(st, Mo.hoverState(c.hover, w));
                }
                if (c.press && mo.press[e.id] != null) {
                    const pt = t - mo.press[e.id];
                    if (pt > c.press.length) delete mo.press[e.id];
                    else st = Mo.combine(st, Mo.sample(c.press, pt));
                }
                const p = (c.intro && c.intro.pivot) || [0.5, 0.5];
                d.style.transformOrigin = `${p[0] * 100}% ${p[1] * 100}%`;
                d.style.transform = Mo.css(st);
                d.style.opacity = String(Math.max(0, Math.min(1, st.alpha / 100)));
                // animated picture
                if (e.frames && e.frames.length && e.image) {
                    const all = [e.image].concat(e.frames);
                    const fi = Math.floor(t * (e.fps || 8)) % all.length;
                    if (mo.frame[e.id] !== fi) {
                        mo.frame[e.id] = fi;
                        const url = this.imageUrl(all[fi]);
                        if (url) d.style.backgroundImage = `url("${url}")`;
                    }
                }
            });
        },
        /** ▶ Play: preview mode, from the start */
        playMotion() {
            if (!this.previewMode) {
                this.previewMode = true;
                this.renderStatus();
            }
            if (this._mo) this._mo.replay = true;
            this.renderCanvas();
        },

        togglePreview() {
            this.previewMode = !this.previewMode;
            if (!this.previewMode) this.previewHistory = [];
            this.renderCanvas();
            this.renderStatus();
            this.renderProps();
            if (this.previewMode) GS.toast('Preview: hover and click the buttons (wheel turns linked pages). PAPI test values are in Properties. Press P or Esc to edit again.');
        },

        /* ───────────── UI-to-UI linking, pagination & flow map ───────────── */

        jumpLink() {
            const e = this.element();
            if (!e || e.type !== 'button') return;
            const open = (e.actions || []).map(s => /^open:(.+)$/.exec(String(s).trim())).find(Boolean);
            if (!open) return;
            const idx = this.project.menus.findIndex(m => m.id === open[1].trim());
            if (idx >= 0) this.selectMenu(idx);
            else GS.toast(`Menu "${open[1].trim()}" does not exist`, 'error');
        },

        async createLinkedPage() {
            const e = this.element();
            if (!e || e.type !== 'button') return;
            const baseName = (e.label || e.name || 'sub_menu').replace(/[&§][0-9a-fk-or]/gi, '').trim() || 'sub_menu';
            const title = await window.kzPrompt('New linked menu title', baseName);
            if (title == null || !title.trim()) return;
            this.checkpoint();
            const cur = this.menu();
            const id = this.uniqueMenuId(title.trim());
            const m = M.newMenu(id, title.trim());
            m.width = cur.width; m.height = cur.height; m.fullscreen = !!cur.fullscreen;
            m.javaMode = cur.javaMode === 'mouse' ? 'mouse' : 'hologram';
            m.mouseClose = cur.mouseClose || 'Close';
            m.mouseTitle = !!cur.mouseTitle;
            // copy window backdrop image if present so style matches
            const bg = cur.elements.find(x => x.type === 'image' && x.x === 0 && x.y === 0 && x.w === cur.width && x.h === cur.height);
            if (bg) m.elements.push(Object.assign(M.newElement('image', m), { name: bg.name, x: 0, y: 0, w: bg.w, h: bg.h, image: bg.image, detail: bg.detail || 1 }));
            m.elements.push(Object.assign(M.newElement('text', m), { name: 'Title', x: Math.round((m.width - 160) / 2), y: 6, w: 160, h: 14, text: '&l' + title.trim(), align: 'center' }));
            m.elements.push(Object.assign(M.newElement('button', m), { name: 'Back', label: '← Back', x: m.width - 82, y: m.height - 27, w: 70, h: 18, actions: ['back'] }));
            this.project.menus.push(m);
            const kept = (e.actions || []).filter(s => {
                const t = String(s).trim().toLowerCase();
                return !(t.startsWith('open:') || t === 'back' || t === 'close' || t === 'next' || t === 'prev');
            });
            kept.push('open:' + id);
            e.actions = kept;
            e.closeOnClick = false;
            this.menuIndex = this.project.menus.length - 1;
            this.selected = null;
            this.changed();
            this.zoomFit();
            GS.toast(`Created & linked "${id}"`, 'ok');
        },

        wireConfirmPair(triggerBtn, confirmMenu) {
            const navRe = /^(open:|back$|close$|next$|prev$)/i;
            const actions = (triggerBtn.actions || []).map(s => String(s).trim()).filter(Boolean);
            const payload = actions.filter(a => !navRe.test(a));
            triggerBtn.actions = ['open:' + confirmMenu.id];
            triggerBtn.closeOnClick = false;

            const stripFmt = (s) => String(s || '').replace(/[&§][0-9a-fk-or]/gi, '').trim();
            const yesBtn = confirmMenu.elements.find(el => el.type === 'button' && /^(✓|✔)?\s*(yes|ok|confirm|accept)\b/i.test(stripFmt(el.label || el.name)));
            const noBtn = confirmMenu.elements.find(el => el.type === 'button' && /^(✕|✖|×)?\s*(no|cancel|back|decline)\b/i.test(stripFmt(el.label || el.name)));
            if (yesBtn && payload.length) {
                const keptYes = (yesBtn.actions || []).filter(a => !navRe.test(String(a).trim()));
                yesBtn.actions = keptYes.concat(payload, ['close']);
                yesBtn.closeOnClick = false;
            }
            if (noBtn) {
                noBtn.actions = ['back'];
                noBtn.closeOnClick = false;
            }
        },

        async linkConfirmDialog() {
            const e = this.element();
            if (!e || e.type !== 'button') return;
            const cur = this.menu();
            const existing = this.project.menus.find(mm => mm !== cur && /confirm|sure/i.test(`${mm.id} ${mm.title || ''}`));
            this.checkpoint();
            if (existing) {
                this.wireConfirmPair(e, existing);
                this.changed();
                GS.toast(`Linked "${e.label || e.name}" → confirm "${existing.id}" (Yes executes action, No returns Back)`, 'ok');
                return;
            }
            const labelClean = (e.label || e.name || 'Action').replace(/[&§][0-9a-fk-or]/gi, '').trim() || 'Action';
            const cid = this.uniqueMenuId('confirm');
            const cm = M.newMenu(cid, `Confirm: ${labelClean}`);
            cm.width = cur.width; cm.height = cur.height; cm.fullscreen = !!cur.fullscreen;
            cm.javaMode = cur.javaMode === 'mouse' ? 'mouse' : 'hologram';
            cm.mouseClose = cur.mouseClose || 'Close';
            cm.mouseTitle = !!cur.mouseTitle;
            cm.backdrop = cur.backdrop; cm.backdropAlpha = cur.backdropAlpha;
            const bg = cur.elements.find(x => x.type === 'image' && x.x === 0 && x.y === 0 && x.w === cur.width && x.h === cur.height);
            if (bg) cm.elements.push(Object.assign(M.newElement('image', cm), { name: bg.name, x: 0, y: 0, w: bg.w, h: bg.h, image: bg.image, detail: bg.detail || 1 }));
            const refBtn = cur.elements.find(x => x.type === 'button' && x.image);
            const bw = refBtn ? refBtn.w : 88, bh = refBtn ? refBtn.h : 22, gap = 16;
            const cy = Math.round(cm.height * 0.56);
            const xYes = Math.round(cm.width / 2 - bw - gap / 2);
            const xNo = Math.round(cm.width / 2 + gap / 2);
            const style = refBtn ? { image: refBtn.image, hoverImage: refBtn.hoverImage || null, detail: refBtn.detail || 1, labelColor: refBtn.labelColor || '#ffffff', labelScale: refBtn.labelScale || 1 } : {};
            cm.elements.push(Object.assign(M.newElement('text', cm), {
                name: 'Title', x: Math.round((cm.width - 220) / 2), y: Math.max(12, cy - 42), w: 220, h: 16,
                text: '&lAre you sure?', align: 'center', scale: 1.25
            }));
            cm.elements.push(Object.assign(M.newElement('text', cm), {
                name: 'Prompt', x: Math.round((cm.width - 240) / 2), y: Math.max(28, cy - 22), w: 240, h: 12,
                text: `&7Confirm &f${labelClean}&7?`, color: '#cccccc', align: 'center'
            }));
            cm.elements.push(Object.assign(M.newElement('button', cm), style, {
                name: 'Yes', label: '&aYes', x: xYes, y: cy, w: bw, h: bh, actions: ['close']
            }));
            cm.elements.push(Object.assign(M.newElement('button', cm), style, {
                name: 'No', label: '&cNo', x: xNo, y: cy, w: bw, h: bh, actions: ['back']
            }));
            this.project.menus.push(cm);
            this.wireConfirmPair(e, cm);
            this.changed();
            GS.toast(`Created Confirm menu "${cid}" and linked button "${labelClean}"`, 'ok');
        },

        addNextPage() {
            const cur = this.menu();
            this.checkpoint();
            const stem = cur.id.replace(/_p\d+$/, '');
            let n = 2;
            while (this.project.menus.some(x => x.id === `${stem}_p${n}`)) n++;
            const id = `${stem}_p${n}`;
            const next = M.newMenu(id, `${cur.title || cur.id} (${n})`);
            next.width = cur.width; next.height = cur.height; next.fullscreen = !!cur.fullscreen;
            next.javaMode = cur.javaMode === 'mouse' ? 'mouse' : 'hologram';
            next.mouseClose = cur.mouseClose || 'Close';
            next.mouseTitle = !!cur.mouseTitle;
            next.backdrop = cur.backdrop; next.backdropAlpha = cur.backdropAlpha;
            const bg = cur.elements.find(x => x.type === 'image' && x.x === 0 && x.y === 0 && x.w === cur.width && x.h === cur.height);
            if (bg) next.elements.push(Object.assign(M.newElement('image', next), { name: bg.name, x: 0, y: 0, w: bg.w, h: bg.h, image: bg.image, detail: bg.detail || 1 }));
            const titleEl = cur.elements.find(x => x.type === 'text' && /^title$/i.test(x.name));
            if (titleEl) next.elements.push(Object.assign(M.newElement('text', next), { name: 'Title', x: titleEl.x, y: titleEl.y, w: titleEl.w, h: titleEl.h, text: `${cur.title || cur.id} (${n})`, color: titleEl.color, scale: titleEl.scale || 1, align: titleEl.align }));
            // link pagination both ways
            cur.nextPage = id;
            next.prevPage = cur.id;
            if (!cur.elements.some(x => x.type === 'button' && (x.actions || []).some(a => a.trim() === 'next' || a.trim() === 'open:' + id))) {
                cur.elements.push(Object.assign(M.newElement('button', cur), { name: 'Next Page', label: 'Next ▶', x: cur.width - 78, y: cur.height - 26, w: 66, h: 17, actions: ['next'] }));
            }
            next.elements.push(Object.assign(M.newElement('button', next), { name: 'Prev Page', label: '◀ Prev', x: 12, y: next.height - 26, w: 66, h: 17, actions: ['prev'] }));
            this.project.menus.splice(this.menuIndex + 1, 0, next);
            this.menuIndex++;
            this.selected = null;
            this.changed();
            this.zoomFit();
            GS.toast(`Added page "${id}" linked to "${cur.id}"`, 'ok');
        },

        /**
         * UI Flow: one card per menu with a row (and a port ●) per button and for Next / Prev page, like the
         * Dialogue editor's Flow. Drag a port onto a card to link it, click a line then Delete / ✕ (or
         * right-click a port) to unlink, drag cards around (positions are kept in project.flow.pos).
         */
        openFlowDialog() {
            const ed = this;
            const NODE_W = 210, COL_W = 290, ROW_H = 22, HEAD_H = 52;
            const strip = (s) => String(s || '').replace(/[&§][0-9a-fk-or]/gi, '').trim();
            const NAV_RE = /^(open:|back$|close$|next$|prev$)/i;
            const menus = () => ed.project.menus;

            const flowPos = () => {
                const p = ed.project;
                if (!p.flow || typeof p.flow !== 'object') p.flow = {};
                if (!p.flow.pos || typeof p.flow.pos !== 'object') p.flow.pos = {};
                return p.flow.pos;
            };

            /** the navigation a button does: {kind:'open', target, raw} | {kind:'back'|'close'|'next'|'prev'} | null */
            const navOf = (el) => {
                for (const a of el.actions || []) {
                    const t = String(a).trim();
                    const m = /^open:(.+)$/i.exec(t);
                    if (m) {
                        const raw = m[1].trim();
                        const qi = raw.indexOf('?');
                        return { kind: 'open', target: (qi >= 0 ? raw.slice(0, qi) : raw).trim(), raw: t };
                    }
                    const low = t.toLowerCase();
                    if (low === 'back' || low === 'close' || low === 'next' || low === 'prev') return { kind: low };
                }
                return null;
            };

            /** buttons shown as rows: every visible button, and inputs that open a menu */
            const rowsOf = (m) => m.elements.filter(e => !e.hidden
                && (e.type === 'button' || (e.type === 'input' && (navOf(e) || {}).kind === 'open')));

            /* View options (each one can be switched off in the bar; kept for the next time) */
            const VIEW_KEY = 'kz_gs_flow_view';
            const view = Object.assign({ hubTags: true, focus: true, compact: true }, (() => {
                try { return JSON.parse(localStorage.getItem(VIEW_KEY) || '{}') || {}; } catch { return {}; }
            })());
            const saveView = () => { try { localStorage.setItem(VIEW_KEY, JSON.stringify(view)); } catch { /* private mode */ } };
            /** cards opened with "+N more" while "Only linked buttons" is on */
            const expanded = new Set();
            /** a menu that many others link to (main, hub, shop...) */
            const HUB_MIN_SOURCES = 4;

            /** what a card shows: link rows, then hidden rows when compact (and not expanded) */
            const cardRows = (m) => {
                const all = rowsOf(m);
                const showAll = !view.compact || expanded.has(m.id);
                const btns = showAll ? all : all.filter(e => navOf(e));
                const pages = (showAll ? ['next', 'prev'] : ['next', 'prev'].filter(k => m[k === 'next' ? 'nextPage' : 'prevPage']));
                const hidden = (all.length - btns.length) + (2 - pages.length);
                return { btns, pages, hidden, showAll };
            };

            const estH = (m) => {
                const r = cardRows(m);
                return HEAD_H + (r.btns.length + r.pages.length + (r.hidden || (view.compact && r.showAll) ? 1 : 0)) * ROW_H + 8;
            };

            /** ids of menus that at least HUB_MIN_SOURCES other menus open with a button */
            const hubIds = () => {
                const sources = new Map();
                menus().forEach(m => rowsOf(m).forEach(e => {
                    const n = navOf(e);
                    if (!n || n.kind !== 'open' || n.target === m.id) return;
                    if (!sources.has(n.target)) sources.set(n.target, new Set());
                    sources.get(n.target).add(m.id);
                }));
                const out = new Set();
                sources.forEach((s, id) => { if (s.size >= HUB_MIN_SOURCES) out.add(id); });
                return out;
            };

            const outTargets = (m) => {
                const out = [];
                rowsOf(m).forEach(e => { const n = navOf(e); if (n && n.kind === 'open') out.push(n.target); });
                if (m.nextPage) out.push(m.nextPage);
                return out;
            };

            /** columns by link depth from the first menu (and menus with their own command); the rest last */
            const autoLayout = (force) => {
                const list = menus();
                const pos = flowPos();
                const byId = new Map(list.map((m, i) => [m.id, i]));
                const depth = list.map(() => -1);
                const q = [];
                list.forEach((m, i) => { if (i === 0 || m.command) { depth[i] = 0; q.push(i); } });
                while (q.length) {
                    const i = q.shift();
                    for (const t of outTargets(list[i])) {
                        const j = byId.get(t);
                        if (j != null && depth[j] < 0) { depth[j] = depth[i] + 1; q.push(j); }
                    }
                }
                const maxD = Math.max(0, ...depth);
                const colOf = (i) => (depth[i] < 0 ? maxD + 1 : depth[i]);
                // Within each column, put a card next to the cards that link to it (average row of its
                // sources in earlier columns), so lines run mostly straight instead of crossing. Links to hub
                // menus are left out: everything points at those and they would pull every card the same way.
                const hubs = hubIds();
                const preds = list.map(() => []);
                list.forEach((m, i) => outTargets(m).forEach(t => {
                    const j = byId.get(t);
                    if (j != null && j !== i && !hubs.has(t)) preds[j].push(i);
                }));
                const cols = {};
                list.forEach((m, i) => { (cols[colOf(i)] = cols[colOf(i)] || []).push(i); });
                const rank = new Map();
                Object.values(cols).forEach(c => c.forEach((i, r) => rank.set(i, r)));
                for (let pass = 0; pass < 3; pass++) {
                    Object.keys(cols).map(Number).sort((a, b) => a - b).forEach(d => {
                        const score = (i) => {
                            const ps = preds[i].filter(j => colOf(j) < d);
                            return ps.length ? ps.reduce((s, j) => s + rank.get(j) + colOf(j) * 0.001, 0) / ps.length : rank.get(i);
                        };
                        const scored = cols[d].map(i => [i, score(i)]);
                        scored.sort((a, b) => a[1] - b[1] || a[0] - b[0]);
                        cols[d] = scored.map(x => x[0]);
                        cols[d].forEach((i, r) => rank.set(i, r));
                    });
                }
                Object.keys(cols).forEach(dk => {
                    const d = Number(dk);
                    let y = 24;
                    cols[d].forEach(i => {
                        const m = list[i];
                        if (force || !pos[m.id]) pos[m.id] = { x: 30 + d * COL_W, y };
                        y += estH(m) + 24;
                    });
                });
                // forget positions of menus that are gone
                Object.keys(pos).forEach(id => { if (!byId.has(id)) delete pos[id]; });
            };

            const legend = `
                <span><i style="background:#6aa9ef"></i>Button → menu (<code>open:</code>)</span>
                <span><i style="background:#46c882"></i>Next / Prev page</span>`;

            const opts = () => menus().map(m => `<option value="${esc(m.id)}">${esc(m.title || m.id)} (${esc(m.id)})</option>`).join('');

            const body = `
                <div class="gs-flow2-bar">
                  <span class="gs-flow2-hint">Drag <b>●</b> onto a menu to link · click a line then <b>Delete</b> / ✕ to unlink · right-click ● to unlink · click a card to edit it</span>
                  <span class="gs-flow-legend">${legend}</span>
                  <button type="button" class="ghost-btn small" id="gs-flow-layout" title="Arrange the menus by link order">Auto Layout</button>
                </div>
                <div class="gs-flow2-view">
                  <span class="gs-muted">Tidy view:</span>
                  <label title="Links to a menu that ${HUB_MIN_SOURCES}+ menus open (main, hub...) show as a small → tag instead of a long line. Hover a card to see its lines.">
                    <input type="checkbox" data-view="hubTags"> Hub links as tags</label>
                  <label title="Hovering a card shows only its own lines; the rest fade out">
                    <input type="checkbox" data-view="focus"> Focus on hover</label>
                  <label title="Cards list only buttons that go somewhere; click &quot;+N more&quot; on a card for the rest">
                    <input type="checkbox" data-view="compact"> Only linked buttons</label>
                </div>
                <div class="gs-flow2-scroll">
                  <div class="gs-flow2-canvas">
                    <svg class="gs-flow2-edges"></svg>
                    <div class="gs-flow2-nodes"></div>
                    <button type="button" class="gs-flow2-del" title="Remove this link" hidden>✕</button>
                  </div>
                </div>
                <details class="gs-flow2-more">
                  <summary>More link types (confirm dialog, new button, back)</summary>
                  <div class="gs-flow-bar">
                    <label>From <select id="gs-flow-from"></select></label>
                    <label>Link type <select id="gs-flow-mode">
                      <option value="confirm">Confirm flow (Button → Confirm → Yes / No)</option>
                      <option value="new-btn">Create new styled button → Open menu</option>
                      <option value="back-btn">Existing button → Back</option>
                      <option value="bind-btn">Existing button → Open menu</option>
                    </select></label>
                    <label id="gs-flow-btn-wrap">Button <select id="gs-flow-btn"></select></label>
                    <label id="gs-flow-to-wrap">Target <select id="gs-flow-to"></select></label>
                    <label id="gs-flow-label-wrap" style="display:none">Label <input type="text" id="gs-flow-label" placeholder="Button label" value="Open" /></label>
                    <button type="button" class="primary-btn small" id="gs-flow-apply">Apply Link</button>
                  </div>
                </details>
                <details class="gs-flow2-more">
                  <summary id="gs-flow-count">All connections</summary>
                  <div class="gs-flow-links"></div>
                </details>`;

            GS.modal('UI Flow & Connections', body, [['ok', 'Close', 'primary']], {
                cls: 'xwide gs-flow2-window',
                onOpen: (root, done) => {
                    const scroll = root.querySelector('.gs-flow2-scroll');
                    const canvas = root.querySelector('.gs-flow2-canvas');
                    const nodesEl = root.querySelector('.gs-flow2-nodes');
                    const svg = root.querySelector('.gs-flow2-edges');
                    const delBtn = root.querySelector('.gs-flow2-del');
                    let selectedEdge = null;
                    let drag = null;
                    let hubs = new Set();
                    /** the card under the mouse (Focus on hover), -1 = none */
                    let focusIdx = -1;

                    /* ── model changes ── */
                    const setTarget = (menuIdx, kind, elId, targetId) => {
                        const list = menus();
                        const m = list[menuIdx];
                        if (!m) return;
                        ed.checkpoint();
                        if (kind === 'btn') {
                            const el = m.elements.find(e => e.id === elId);
                            if (!el) return;
                            if (targetId) {
                                el.actions = (el.actions || []).filter(s => !NAV_RE.test(String(s).trim()));
                                el.actions.push('open:' + targetId);
                                el.closeOnClick = false;
                            } else {
                                el.actions = (el.actions || []).filter(s => !/^open:/i.test(String(s).trim()));
                            }
                        } else if (kind === 'next' || kind === 'prev') {
                            const field = kind === 'next' ? 'nextPage' : 'prevPage';
                            const back = kind === 'next' ? 'prevPage' : 'nextPage';
                            const old = list.find(x => x.id === m[field]);
                            if (old && old[back] === m.id) old[back] = '';
                            m[field] = targetId || '';
                            const t = list.find(x => x.id === targetId);
                            if (t) t[back] = m.id;
                        }
                        ed.changed();
                        render();
                    };

                    /* ── drawing ── */
                    const portPoint = (port, cr) => {
                        const r = port.getBoundingClientRect();
                        return { x: r.left + r.width / 2 - cr.left, y: r.top + r.height / 2 - cr.top };
                    };
                    const edgePath = (a, b) => {
                        if (b.x < a.x + 30) {
                            // back to an earlier column: arc over the top instead of through the cards
                            const lift = Math.max(6, Math.min(a.y, b.y) - 50);
                            const inX = Math.max(4, b.x - 60);
                            return `M${a.x},${a.y} C${a.x + 90},${a.y} ${a.x + 90},${lift} ${(a.x + b.x) / 2},${lift} S${inX},${b.y} ${b.x},${b.y}`;
                        }
                        const dx = Math.max(40, Math.abs(b.x - a.x) / 2);
                        return `M${a.x},${a.y} C${a.x + dx},${a.y} ${b.x - dx},${b.y} ${b.x},${b.y}`;
                    };
                    const edgeKey = (port) => `${port.dataset.menu}:${port.dataset.kind}:${port.dataset.el || ''}`;

                    const drawEdges = (temp) => {
                        const cr = canvas.getBoundingClientRect();
                        svg.setAttribute('width', canvas.style.width);
                        svg.setAttribute('height', canvas.style.height);
                        const idToNode = new Map($$('.gs-fnode', nodesEl).map(n => [n.dataset.id, n]));
                        const active = ed.menuIndex;
                        let html = '<defs>'
                            + '<marker id="gsf-arr" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#6aa9ef"/></marker>'
                            + '<marker id="gsf-arr-p" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#46c882"/></marker>'
                            + '<marker id="gsf-arr-sel" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#f5c542"/></marker>'
                            + '</defs>';
                        let selFound = false;
                        const focusing = view.focus && focusIdx >= 0 && !temp;
                        const related = new Set(focusing ? [focusIdx] : []);
                        $$('.gs-fport.linked', nodesEl).forEach(port => {
                            const tgt = idToNode.get(port.dataset.target);
                            if (!tgt) return;
                            const srcIdx = Number(port.dataset.menu), tgtIdx = Number(tgt.dataset.idx);
                            // a Prev page that only mirrors the other menu's Next page: one line is enough
                            if (port.dataset.kind === 'prev') {
                                const t = menus()[tgtIdx], self = menus()[srcIdx];
                                if (t && self && t.nextPage === self.id) return;
                            }
                            const key = edgeKey(port);
                            const isSel = selectedEdge === key;
                            const touches = srcIdx === focusIdx || tgtIdx === focusIdx;
                            if (focusing && touches) { related.add(srcIdx); related.add(tgtIdx); }
                            // a link to a hub menu is a tag on the port, drawn only when its card is in focus
                            if (port.classList.contains('hub') && !isSel && !(focusing && touches)) return;
                            const a = portPoint(port, cr);
                            const tr = tgt.getBoundingClientRect();
                            const b = { x: tr.left - cr.left - 2, y: tr.top - cr.top + 15 };
                            const isPage = port.dataset.kind !== 'btn';
                            const hot = srcIdx === active || tgtIdx === active;
                            const d = edgePath(a, b);
                            const fade = focusing ? (touches ? ' focus' : ' dim') : '';
                            html += `<path class="gs-fedge${isPage ? ' page' : ''}${hot ? ' active' : ''}${fade}${isSel ? ' selected' : ''}" d="${d}" marker-end="url(#${isSel ? 'gsf-arr-sel' : isPage ? 'gsf-arr-p' : 'gsf-arr'})"/>`;
                            html += `<path class="gs-fedge-hit" d="${d}" data-edge="${key}"><title>Click to select · Delete to remove this link</title></path>`;
                            if (isSel) selFound = true;
                        });
                        if (temp) html += `<path class="gs-fedge temp" d="${edgePath(temp.a, temp.b)}"/>`;
                        svg.innerHTML = html;
                        $$('.gs-fnode', nodesEl).forEach(n => n.classList.toggle('faded', focusing && !related.has(Number(n.dataset.idx))));
                        if (selFound && !temp) {
                            const probe = svg.querySelector(`.gs-fedge-hit[data-edge="${selectedEdge}"]`);
                            const mid = probe.getPointAtLength(probe.getTotalLength() / 2);
                            delBtn.style.left = `${mid.x}px`;
                            delBtn.style.top = `${mid.y}px`;
                            delBtn.hidden = false;
                        } else {
                            delBtn.hidden = true;
                            if (!selFound) selectedEdge = null;
                        }
                    };

                    const renderNodes = () => {
                        const list = menus();
                        const byId = new Set(list.map(m => m.id));
                        const incoming = new Map(list.map(m => [m.id, 0]));
                        list.forEach(m => outTargets(m).forEach(t => incoming.set(t, (incoming.get(t) || 0) + 1)));
                        hubs = view.hubTags ? hubIds() : new Set();
                        autoLayout(false);
                        const pos = flowPos();
                        let maxX = 0, maxY = 0;
                        nodesEl.innerHTML = '';
                        list.forEach((m, idx) => {
                            const at = pos[m.id] || { x: 30, y: 24 };
                            const orphan = idx > 0 && !m.command && !(incoming.get(m.id) || 0);
                            const node = document.createElement('div');
                            node.className = 'gs-fnode' + (idx === ed.menuIndex ? ' active' : '') + (idx === 0 ? ' start' : '') + (orphan ? ' orphan' : '');
                            node.style.left = `${at.x}px`;
                            node.style.top = `${at.y}px`;
                            node.dataset.idx = String(idx);
                            node.dataset.id = m.id;
                            node.innerHTML = `
                                <div class="gs-fnode-head">
                                  <span class="gs-fnode-num">${idx + 1}</span>
                                  <span class="gs-fnode-title">${esc(m.title || m.id)}</span>
                                  ${m.command ? `<span class="gs-page-badge">/${esc(m.command)}</span>` : ''}
                                </div>
                                <div class="gs-fnode-meta">${esc(m.id)} · ${m.width}×${m.height}${orphan ? ' · <em>not linked</em>' : ''}</div>
                                <div class="gs-fnode-outs"></div>`;
                            const outs = node.querySelector('.gs-fnode-outs');
                            const addRow = (label, tail, kind, elId, target, cls) => {
                                const row = document.createElement('div');
                                row.className = 'gs-fport-row ' + (cls || '');
                                row.innerHTML = `<span class="gs-fport-label"></span><span class="gs-fport-tail"></span><span class="gs-fport" title="Drag onto a menu to link · right-click to unlink"></span>`;
                                row.querySelector('.gs-fport-label').textContent = label;
                                row.querySelector('.gs-fport-tail').textContent = tail || '';
                                const port = row.querySelector('.gs-fport');
                                port.dataset.kind = kind;
                                port.dataset.menu = String(idx);
                                if (elId) port.dataset.el = elId;
                                if (kind !== 'btn') port.classList.add('page');
                                if (target) {
                                    port.dataset.target = target;
                                    port.classList.add(byId.has(target) ? 'linked' : (/\{[^}]+\}/.test(target) ? 'dynamic' : 'broken'));
                                    if (kind === 'btn' && hubs.has(target) && target !== m.id) {
                                        port.classList.add('hub');
                                        row.classList.add('hub-row');
                                    }
                                }
                                outs.appendChild(row);
                            };
                            const cr = cardRows(m);
                            cr.btns.forEach(el => {
                                const n = navOf(el);
                                const label = strip(el.label || el.name) || el.id;
                                const hubTag = view.hubTags && n && n.kind === 'open' && hubs.has(n.target) && n.target !== m.id;
                                const tail = !n ? '' : n.kind === 'open' ? (hubTag ? `→ ${n.target}` : byId.has(n.target) || /\{/.test(n.target) ? '' : '⚠ missing') :
                                    n.kind === 'back' ? '↩ back' : n.kind === 'close' ? '✕ close' : n.kind === 'next' ? '▶ next page' : '◀ prev page';
                                addRow(label, tail, 'btn', el.id, n && n.kind === 'open' ? n.target : '', n ? '' : 'idle');
                            });
                            if (cr.pages.includes('next')) addRow('Next page', m.nextPage ? '' : '—', 'next', null, m.nextPage, 'page-row' + (m.nextPage ? '' : ' idle'));
                            if (cr.pages.includes('prev')) addRow('Prev page', m.prevPage ? '' : '—', 'prev', null, m.prevPage, 'page-row' + (m.prevPage ? '' : ' idle'));
                            if (cr.hidden || (view.compact && cr.showAll)) {
                                const more = document.createElement('div');
                                more.className = 'gs-fnode-more';
                                more.dataset.more = m.id;
                                more.textContent = cr.showAll ? '− show linked only' : `+${cr.hidden} more (buttons, pages)`;
                                more.title = cr.showAll ? 'Hide the rows that do not link anywhere' : 'Show every button and the page rows: drag their ● to link them';
                                outs.appendChild(more);
                            }
                            nodesEl.appendChild(node);
                            maxX = Math.max(maxX, at.x + NODE_W);
                            maxY = Math.max(maxY, at.y + estH(m));
                        });
                        canvas.style.width = `${Math.max(scroll.clientWidth, maxX + 260)}px`;
                        canvas.style.height = `${Math.max(scroll.clientHeight, maxY + 160)}px`;
                    };

                    const renderLinks = () => {
                        const list = menus();
                        const byId = new Set(list.map(m => m.id));
                        const rows = [];
                        list.forEach((m, idx) => {
                            rowsOf(m).forEach(el => {
                                const n = navOf(el);
                                if (n && n.kind === 'open') rows.push({ idx, kind: 'btn', el: el.id, from: m.id, label: strip(el.label || el.name) || el.id, to: n.target, broken: !byId.has(n.target) && !/\{/.test(n.target) });
                            });
                            if (m.nextPage) rows.push({ idx, kind: 'next', from: m.id, label: 'nextPage', to: m.nextPage, broken: !byId.has(m.nextPage) });
                            if (m.prevPage) rows.push({ idx, kind: 'prev', from: m.id, label: 'prevPage', to: m.prevPage, broken: !byId.has(m.prevPage) });
                        });
                        root.querySelector('#gs-flow-count').textContent = `All connections (${rows.length})`;
                        const box = root.querySelector('.gs-flow-links');
                        box.innerHTML = rows.length ? rows.map((r, i) => `<div class="gs-flow-link-row">
                              <span><b>${esc(r.from)}</b> <code class="gs-page-badge ${r.kind !== 'btn' ? 'page' : ''}">${esc(r.label)}</code> → <b>${esc(r.to)}</b>${r.broken ? ' <em class="gs-page-badge warn">missing</em>' : ''}</span>
                              <button type="button" class="ghost-btn small danger gs-flow-unlink" data-unlink="${i}">Unlink</button>
                            </div>`).join('')
                            : `<div class="gs-muted small">No menu connections yet: drag a ● onto a menu card.</div>`;
                        box.querySelectorAll('[data-unlink]').forEach(b => b.addEventListener('click', () => {
                            const r = rows[Number(b.dataset.unlink)];
                            if (r) setTarget(r.idx, r.kind, r.el, '');
                        }));
                    };

                    /**
                     * A card that grew (a "+N more" opened, "Only linked buttons" switched off) must not cover the
                     * card under it: cards that overlap one above them in the same column move down (only down, so
                     * the user's own arrangement is kept otherwise).
                     */
                    const unoverlap = () => {
                        const pos = flowPos();
                        const nodes = $$('.gs-fnode', nodesEl).map(n => ({ n, x: n.offsetLeft, y: n.offsetTop, h: n.offsetHeight }));
                        nodes.sort((a, b) => a.y - b.y || a.x - b.x);
                        let moved = false;
                        for (let i = 0; i < nodes.length; i++) {
                            const b = nodes[i];
                            for (let j = 0; j < i; j++) {
                                const a = nodes[j];
                                if (Math.abs(a.x - b.x) >= NODE_W + 8) continue;
                                const minY = a.y + a.h + 16;
                                if (b.y < minY && b.y + b.h > a.y) {
                                    b.y = minY;
                                    b.n.style.top = `${minY}px`;
                                    pos[b.n.dataset.id] = { x: b.x, y: minY };
                                    moved = true;
                                }
                            }
                        }
                        if (moved) {
                            const maxY = Math.max(...nodes.map(o => o.y + o.h));
                            canvas.style.height = `${Math.max(scroll.clientHeight, maxY + 160)}px`;
                        }
                    };

                    const render = () => {
                        renderNodes();
                        unoverlap();
                        drawEdges();
                        renderLinks();
                        fillSelects();
                    };

                    /* ── interaction ── */
                    canvas.addEventListener('mousedown', (e) => {
                        if (e.button !== 0 || e.target.closest('.gs-flow2-del')) return;
                        const hit = e.target.closest('.gs-fedge-hit');
                        if (hit) {
                            e.preventDefault();
                            selectedEdge = hit.dataset.edge;
                            drawEdges();
                            return;
                        }
                        if (selectedEdge) { selectedEdge = null; drawEdges(); }
                        const more = e.target.closest('[data-more]');
                        if (more) {
                            e.preventDefault();
                            const id = more.dataset.more;
                            if (expanded.has(id)) expanded.delete(id); else expanded.add(id);
                            render();
                            return;
                        }
                        const port = e.target.closest('.gs-fport');
                        if (port) { e.preventDefault(); drag = { type: 'link', port }; return; }
                        const node = e.target.closest('.gs-fnode');
                        if (node) {
                            e.preventDefault();
                            const at = flowPos()[node.dataset.id] || { x: 0, y: 0 };
                            drag = { type: 'node', node, sx: e.clientX, sy: e.clientY, ox: at.x, oy: at.y, moved: false };
                        }
                    });
                    root.addEventListener('mousemove', (e) => {
                        if (!drag) return;
                        if (drag.type === 'node') {
                            const dx = e.clientX - drag.sx, dy = e.clientY - drag.sy;
                            if (Math.abs(dx) + Math.abs(dy) > 3) drag.moved = true;
                            if (!drag.moved) return;
                            const x = Math.max(0, Math.round(drag.ox + dx)), y = Math.max(0, Math.round(drag.oy + dy));
                            drag.node.style.left = `${x}px`;
                            drag.node.style.top = `${y}px`;
                            flowPos()[drag.node.dataset.id] = { x, y };
                            drawEdges();
                        } else {
                            const cr = canvas.getBoundingClientRect();
                            drawEdges({ a: portPoint(drag.port, cr), b: { x: e.clientX - cr.left, y: e.clientY - cr.top } });
                            $$('.gs-fnode.drop', nodesEl).forEach(n => n.classList.remove('drop'));
                            const over = document.elementFromPoint(e.clientX, e.clientY);
                            const tn = over && over.closest ? over.closest('.gs-fnode') : null;
                            if (tn && tn.dataset.idx !== drag.port.dataset.menu) tn.classList.add('drop');
                        }
                    });
                    root.addEventListener('mouseup', (e) => {
                        if (!drag) return;
                        const d = drag;
                        drag = null;
                        $$('.gs-fnode.drop', nodesEl).forEach(n => n.classList.remove('drop'));
                        if (d.type === 'node') {
                            if (!d.moved) {
                                done(null);
                                ed.selectMenu(Number(d.node.dataset.idx));
                            } else {
                                ed.changed();
                                render();
                            }
                            return;
                        }
                        const over = document.elementFromPoint(e.clientX, e.clientY);
                        const tn = over && over.closest ? over.closest('.gs-fnode') : null;
                        if (!tn) { drawEdges(); return; }
                        const port = d.port;
                        if (tn.dataset.idx === port.dataset.menu) {
                            GS.toast('Pick another menu: a menu cannot link to itself', 'error');
                            drawEdges();
                            return;
                        }
                        setTarget(Number(port.dataset.menu), port.dataset.kind, port.dataset.el, tn.dataset.id);
                        GS.toast(`Linked ${menus()[Number(port.dataset.menu)].id} → ${tn.dataset.id}`, 'ok');
                    });
                    // Focus on hover: only the hovered card's lines stay bright
                    nodesEl.addEventListener('mouseover', (e) => {
                        if (!view.focus || drag) return;
                        const n = e.target.closest('.gs-fnode');
                        const idx = n ? Number(n.dataset.idx) : -1;
                        if (idx !== focusIdx) { focusIdx = idx; drawEdges(); }
                    });
                    nodesEl.addEventListener('mouseleave', () => {
                        if (focusIdx < 0 || drag) return;
                        focusIdx = -1;
                        drawEdges();
                    });
                    root.querySelectorAll('[data-view]').forEach(cb => {
                        cb.checked = !!view[cb.dataset.view];
                        cb.addEventListener('change', () => {
                            view[cb.dataset.view] = cb.checked;
                            saveView();
                            focusIdx = -1;
                            render();
                        });
                    });

                    canvas.addEventListener('contextmenu', (e) => {
                        const port = e.target.closest('.gs-fport');
                        if (!port || !port.dataset.target) return;
                        e.preventDefault();
                        setTarget(Number(port.dataset.menu), port.dataset.kind, port.dataset.el, '');
                        GS.toast('Link removed');
                    });
                    const deleteSelected = () => {
                        if (!selectedEdge) return;
                        const [mi, kind, el] = selectedEdge.split(':');
                        selectedEdge = null;
                        setTarget(Number(mi), kind, el || null, '');
                        GS.toast('Link removed');
                    };
                    delBtn.addEventListener('click', deleteSelected);
                    const onKey = (e) => {
                        if (!root.isConnected) { document.removeEventListener('keydown', onKey); return; }
                        if (!selectedEdge) return;
                        if (/^(INPUT|TEXTAREA|SELECT)$/.test((document.activeElement || {}).tagName || '')) return;
                        if (e.key === 'Delete' || e.key === 'Backspace') { e.preventDefault(); deleteSelected(); }
                    };
                    document.addEventListener('keydown', onKey);
                    root.querySelector('#gs-flow-layout').addEventListener('click', () => {
                        autoLayout(true);
                        ed.changed();
                        render();
                        scroll.scrollTo({ left: 0, top: 0 });
                        GS.toast('Menus arranged by link order', 'ok');
                    });

                    /* ── "More link types": confirm dialog, new styled button, back ── */
                    const fromSel = root.querySelector('#gs-flow-from');
                    const modeSel = root.querySelector('#gs-flow-mode');
                    const btnSel = root.querySelector('#gs-flow-btn');
                    const toSel = root.querySelector('#gs-flow-to');
                    const labelInput = root.querySelector('#gs-flow-label');
                    const syncControls = () => {
                        const list = menus();
                        const fromM = list.find(m => m.id === fromSel.value);
                        const btns = fromM ? fromM.elements.filter(e => e.type === 'button' && !e.hidden) : [];
                        const keepBtn = btnSel.value;
                        btnSel.innerHTML = btns.length
                            ? btns.map(b => {
                                const nav = (b.actions || []).map(a => String(a).trim()).find(a => NAV_RE.test(a));
                                return `<option value="${esc(b.id)}">${esc(strip(b.label || b.name) || b.id)}${nav ? ` [${esc(nav)}]` : ''}</option>`;
                            }).join('')
                            : '<option value="">(No buttons on this page)</option>';
                        if (btns.some(b => b.id === keepBtn)) btnSel.value = keepBtn;
                        else if (ed.selected && btns.some(b => b.id === ed.selected)) btnSel.value = ed.selected;
                        const mode = modeSel.value;
                        if (mode === 'confirm') {
                            const cm = list.find(m => m.id !== fromSel.value && /confirm|sure/i.test(`${m.id} ${m.title || ''}`));
                            if (cm) toSel.value = cm.id;
                        }
                        root.querySelector('#gs-flow-btn-wrap').style.display = ['bind-btn', 'confirm', 'back-btn'].includes(mode) ? '' : 'none';
                        root.querySelector('#gs-flow-to-wrap').style.display = mode === 'back-btn' ? 'none' : '';
                        root.querySelector('#gs-flow-label-wrap').style.display = mode === 'new-btn' ? '' : 'none';
                    };
                    function fillSelects() {
                        const keepFrom = fromSel.value || ed.menu().id, keepTo = toSel.value;
                        fromSel.innerHTML = opts();
                        toSel.innerHTML = opts();
                        fromSel.value = menus().some(m => m.id === keepFrom) ? keepFrom : menus()[0].id;
                        if (keepTo && menus().some(m => m.id === keepTo)) toSel.value = keepTo;
                        else if (menus().length > 1) toSel.value = menus()[(ed.menuIndex + 1) % menus().length].id;
                        syncControls();
                    }
                    fromSel.addEventListener('change', syncControls);
                    modeSel.addEventListener('change', syncControls);
                    root.querySelector('#gs-flow-apply').addEventListener('click', () => {
                        const list = menus();
                        const fromM = list.find(m => m.id === fromSel.value);
                        const toM = list.find(m => m.id === toSel.value);
                        const mode = modeSel.value;
                        if (!fromM) return;
                        if (mode === 'back-btn') {
                            const btn = fromM.elements.find(e => e.id === btnSel.value);
                            if (!btn) { GS.toast('This menu has no button to bind — pick "Create new styled button" instead', 'error'); return; }
                            ed.checkpoint();
                            btn.actions = (btn.actions || []).filter(s => !NAV_RE.test(String(s).trim())).concat('back');
                            btn.closeOnClick = false;
                            ed.changed();
                            render();
                            GS.toast(`Wired "${strip(btn.label || btn.name)}" → back`, 'ok');
                            return;
                        }
                        if (!toM || fromM === toM) { GS.toast('Pick two different menus', 'error'); return; }
                        if (mode === 'bind-btn' || mode === 'confirm') {
                            const btn = fromM.elements.find(e => e.id === btnSel.value);
                            if (!btn) { GS.toast('No button on this page — use "Create new styled button" or add a button first', 'error'); return; }
                            ed.checkpoint();
                            if (mode === 'confirm') ed.wireConfirmPair(btn, toM);
                            else {
                                btn.actions = (btn.actions || []).filter(s => !NAV_RE.test(String(s).trim())).concat('open:' + toM.id);
                                btn.closeOnClick = false;
                            }
                            ed.changed();
                            render();
                            GS.toast(mode === 'confirm'
                                ? `Wired confirm flow: ${fromM.id} [${strip(btn.label || btn.name)}] → ${toM.id} (Yes/No)`
                                : `Linked "${strip(btn.label || btn.name)}" → ${toM.id}`, 'ok');
                            return;
                        }
                        // new styled button: copies the look of a button already on the page
                        const lbl = labelInput.value.trim() || toM.title || toM.id;
                        const refBtn = fromM.elements.find(e => e.type === 'button' && e.image);
                        const style = refBtn ? {
                            image: refBtn.image, hoverImage: refBtn.hoverImage || null, detail: refBtn.detail || 1,
                            labelColor: refBtn.labelColor || '#ffffff', labelScale: refBtn.labelScale || 1,
                            w: refBtn.w, h: refBtn.h
                        } : { w: 88, h: 22 };
                        const existingCount = fromM.elements.filter(e => e.type === 'button' && e.y >= fromM.height - 40).length;
                        const bx = Math.min(Math.max(12, 16 + existingCount * (style.w + 8)), Math.max(12, fromM.width - style.w - 12));
                        const by = Math.max(8, fromM.height - style.h - 10);
                        ed.checkpoint();
                        fromM.elements.push(Object.assign(M.newElement('button', fromM), style, {
                            name: lbl, label: lbl, x: bx, y: by, actions: ['open:' + toM.id]
                        }));
                        ed.changed();
                        render();
                        GS.toast(`Added button "${lbl}" → ${toM.id}`, 'ok');
                    });

                    render();
                    // bring the menu being edited into view
                    const cur = nodesEl.querySelector('.gs-fnode.active');
                    if (cur) scroll.scrollTo({ left: Math.max(0, cur.offsetLeft - 60), top: Math.max(0, cur.offsetTop - 40) });
                    if (window.ResizeObserver) {
                        const ro = new ResizeObserver(() => { if (!root.isConnected) ro.disconnect(); else drawEdges(); });
                        ro.observe(scroll);
                    }
                }
            });
        }
    };

    GS.Editor = Editor;
    GS.mcToHtml = mcToHtml;
    GS.itemName = itemName;
})();
