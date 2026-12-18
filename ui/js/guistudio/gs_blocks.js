/* ========================================
   GUI Studio — Smart Blocks / 1-Click Card Generator
   Creates complete Shop Cards, Feature Cards, Confirm pages, and Nav Bars
   with one click (supports both Built-in Vault Economy and External Commands).
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const M = GS.Model;
    const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

    function makePanelDataUrl(w, h, bgHex, borderHex, accentHex) {
        const c = document.createElement('canvas');
        c.width = Math.max(8, w); c.height = Math.max(8, h);
        const g = c.getContext('2d');
        g.fillStyle = bgHex || '#161b26';
        g.fillRect(0, 0, c.width, c.height);
        g.strokeStyle = borderHex || '#3a4660';
        g.lineWidth = 1;
        g.strokeRect(0.5, 0.5, c.width - 1, c.height - 1);
        if (accentHex) {
            g.fillStyle = accentHex;
            g.fillRect(Math.round(c.width * 0.25), 0, Math.round(c.width * 0.5), 2);
        }
        return { name: `block_${w}x${h}_${Date.now()}.png`, data: c.toDataURL('image/png'), w: c.width, h: c.height };
    }

    /** Puts a block's elements on a menu; their pictures (_pic / _offPic) join the project */
    function addElements(p, menu, els) {
        els.forEach(e => {
            if (e._pic) e.image = M.addImage(p, e._pic);
            if (e._offPic) e.offImage = M.addImage(p, e._offPic);
            delete e._pic;
            delete e._offPic;
            menu.elements.push(e);
        });
        return els.map(e => e.id);
    }
    /** An empty page that looks like the open one */
    function pageLike(cur, id, title) {
        const cm = M.newMenu(id, title);
        cm.width = cur.width; cm.height = cur.height; cm.fullscreen = !!cur.fullscreen;
        cm.javaMode = cur.javaMode === 'mouse' ? 'mouse' : 'hologram';
        cm.mouseClose = cur.mouseClose || 'Close';
        cm.mouseTitle = !!cur.mouseTitle;
        cm.backdrop = cur.backdrop; cm.backdropAlpha = cur.backdropAlpha;
        return cm;
    }
    const hasTradePage = (p) => p.menus.some(m => m.id === 'confirm');

    function ensureConfirmPage(editor) {
        const p = editor.project;
        if (hasTradePage(p)) return;
        const cm = pageLike(editor.menu(), 'confirm', 'Confirm Trade');
        addElements(p, cm, tradePage(cm));
        p.menus.push(cm);
    }

    /** "Are you sure?": a question with Yes / No */
    function yesNoPage(cm, o) {
        const mw = 240, mh = 112;
        const mx = Math.round((cm.width - mw) / 2), my = Math.round((cm.height - mh) / 2);
        return [
            Object.assign(M.newElement('image', cm), { name: 'Modal Bg', x: mx, y: my, w: mw, h: mh, _pic: makePanelDataUrl(mw, mh, '#141923', '#e5a43a', '#e5a43a'), detail: 2 }),
            Object.assign(M.newElement('text', cm), { name: 'Question', x: mx + 12, y: my + 18, w: mw - 24, h: 16, text: o.question, color: '#f5d57a', scale: 1.2 }),
            o.detail ? Object.assign(M.newElement('text', cm), { name: 'Detail', x: mx + 12, y: my + 42, w: mw - 24, h: 12, text: o.detail, color: '#cbd5e1', scale: 0.85 }) : null,
            Object.assign(M.newElement('button', cm), { name: 'Yes', label: 'YES', x: mx + 14, y: my + 72, w: 100, h: 22, _pic: makePanelDataUrl(100, 22, '#1f6f3d', '#3fb950'), labelScale: 0.9, actions: o.yes || [] }),
            Object.assign(M.newElement('button', cm), { name: 'No', label: 'NO', x: mx + mw - 114, y: my + 72, w: 100, h: 22, _pic: makePanelDataUrl(100, 22, '#6b2226', '#e5534b'), labelScale: 0.9, actions: ['back', 'sound:minecraft:ui.button.click'] })
        ].filter(Boolean);
    }

    /** Buy / Sell with an amount: {mode} {item_id} {item_name} {price} come from the shop card that opens it */
    function tradePage(cm) {
        const mw = 280, mh = 180;
        const mx = Math.round((cm.width - mw) / 2), my = Math.round((cm.height - mh) / 2);
        const bgPic = makePanelDataUrl(mw, mh, '#141923', '#e5a43a', '#e5a43a');
        const okPic = makePanelDataUrl(104, 22, '#1f6f3d', '#3fb950');
        const noPic = makePanelDataUrl(104, 22, '#6b2226', '#e5534b');
        const stepPic = makePanelDataUrl(28, 18, '#262d3d', '#4e5d7a');

        return [
            Object.assign(M.newElement('image', cm), { name: 'Modal Bg', x: mx, y: my, w: mw, h: mh, _pic: bgPic, detail: 2 }),
            Object.assign(M.newElement('text', cm), { name: 'Modal Title', x: mx + 12, y: my + 10, w: mw - 24, h: 14, text: 'CONFIRM {mode}', color: '#f5d57a', scale: 1.1 }),
            Object.assign(M.newElement('item', cm), { name: 'Preview Item', x: mx + mw / 2 - 14, y: my + 32, w: 28, h: 28, item: '{item_id}' }),
            Object.assign(M.newElement('text', cm), { name: 'Item Title', x: mx + 12, y: my + 66, w: mw - 24, h: 12, text: '{item_name}', color: '#ffffff', scale: 0.95 }),
            Object.assign(M.newElement('text', cm), { name: 'Total Text', x: mx + 12, y: my + 82, w: mw - 24, h: 12, text: 'Unit: ${price}  •  Total: ${qty*price}', color: '#84e8b0', scale: 0.85 }),
            Object.assign(M.newElement('button', cm), { name: 'Qty -16', label: '-16', x: mx + 34, y: my + 102, w: 28, h: 18, _pic: stepPic, labelScale: 0.8, actions: ['add:qty=-16', 'sound:minecraft:ui.button.click'] }),
            Object.assign(M.newElement('button', cm), { name: 'Qty -1', label: '-1', x: mx + 66, y: my + 102, w: 28, h: 18, _pic: stepPic, labelScale: 0.8, actions: ['add:qty=-1', 'sound:minecraft:ui.button.click'] }),
            Object.assign(M.newElement('input', cm), { name: 'Qty Box', varName: 'qty', defaultValue: '1', prefix: 'x', x: mx + 98, y: my + 102, w: 84, h: 18, scale: 0.85 }),
            Object.assign(M.newElement('button', cm), { name: 'Qty +1', label: '+1', x: mx + 186, y: my + 102, w: 28, h: 18, _pic: stepPic, labelScale: 0.8, actions: ['add:qty=1', 'sound:minecraft:ui.button.click'] }),
            Object.assign(M.newElement('button', cm), { name: 'Qty +16', label: '+16', x: mx + 218, y: my + 102, w: 28, h: 18, _pic: stepPic, labelScale: 0.8, actions: ['add:qty=16', 'sound:minecraft:ui.button.click'] }),
            Object.assign(M.newElement('button', cm), { name: 'Confirm Trade', label: 'CONFIRM {mode}', x: mx + 28, y: my + 140, w: 104, h: 22, _pic: okPic, labelScale: 0.9, actions: ['trade:{mode}:{item_id}:{qty}:{qty*price}', 'sound:minecraft:entity.player.levelup', 'back'] }),
            Object.assign(M.newElement('button', cm), { name: 'Cancel', label: 'CANCEL', x: mx + mw - 132, y: my + 140, w: 104, h: 22, _pic: noPic, labelScale: 0.9, actions: ['back', 'sound:minecraft:ui.button.click'] })
        ];
    }

    /** The elements of a block, read from the window's fields; nothing is added to the project yet (_pic = picture to add) */
    function buildBlock(tab, r, m) {
        const out = [];
        if (tab === 'shop') {
            const item = r.querySelector('#blk-s-item').value.trim() || 'minecraft:diamond_sword';
            const name = r.querySelector('#blk-s-name').value.trim() || 'Item';
            const buyP = Math.max(0, Number(r.querySelector('#blk-s-buy').value) || 0);
            const sellP = Math.max(0, Number(r.querySelector('#blk-s-sell').value) || 0);
            const mode = r.querySelector('#blk-s-mode').value;
            const bcmd = r.querySelector('#blk-s-bcmd').value.trim();
            const scmd = r.querySelector('#blk-s-scmd').value.trim();

            const cw = 122, ch = 104;
            const cx = Math.round((m.width - cw) / 2), cy = Math.round((m.height - ch) / 2);
            const cardBg = makePanelDataUrl(cw, ch, '#141925', '#3e4d69', '#52a0f0');
            const buyBg = makePanelDataUrl(sellP > 0 ? 50 : 104, 18, '#1f6f3d', '#3fb950');
            const sellBg = sellP > 0 ? makePanelDataUrl(50, 18, '#7a252a', '#e5534b') : null;
            const subTxt = sellP > 0 ? `Buy $${buyP} | Sell $${sellP}` : `Price: $${buyP}`;

            const buyAct = mode === 'vault'
                ? [`open:confirm?mode=BUY&item_id=${encodeURIComponent(item)}&item_name=${encodeURIComponent(name)}&price=${buyP}&qty=1`, 'sound:minecraft:ui.button.click']
                : mode === 'vault_direct'
                ? [`buy:${item}:1:${buyP}`, 'sound:minecraft:entity.player.levelup']
                : [`player:${bcmd}`, 'sound:minecraft:ui.button.click'];

            const els = [
                Object.assign(M.newElement('image', m), { name: `${name} Card`, x: cx, y: cy, w: cw, h: ch, _pic: cardBg, detail: 2 }),
                Object.assign(M.newElement('item', m), { name: `${name} Icon`, x: cx + 45, y: cy + 12, w: 32, h: 32, item }),
                Object.assign(M.newElement('text', m), { name: `${name} Title`, x: cx + 6, y: cy + 48, w: cw - 12, h: 12, text: name, color: '#ffffff', scale: 0.85 }),
                Object.assign(M.newElement('text', m), { name: `${name} Price`, x: cx + 6, y: cy + 62, w: cw - 12, h: 10, text: subTxt, color: '#94a3b8', scale: 0.72 }),
                Object.assign(M.newElement('button', m), { name: `Buy ${name}`, label: 'BUY', x: cx + 9, y: cy + 78, w: sellP > 0 ? 50 : 104, h: 18, _pic: buyBg, labelScale: 0.8, actions: buyAct })
            ];
            if (sellP > 0) {
                const sellAct = mode === 'vault'
                    ? [`open:confirm?mode=SELL&item_id=${encodeURIComponent(item)}&item_name=${encodeURIComponent(name)}&price=${sellP}&qty=1`, 'sound:minecraft:ui.button.click']
                    : mode === 'vault_direct'
                    ? [`sell:${item}:1:${sellP}`, 'sound:minecraft:entity.experience_orb.pickup']
                    : [`player:${scmd}`, 'sound:minecraft:ui.button.click'];
                els.push(Object.assign(M.newElement('button', m), { name: `Sell ${name}`, label: 'SELL', x: cx + 63, y: cy + 78, w: 50, h: 18, _pic: sellBg, labelScale: 0.8, actions: sellAct }));
            }
            els.forEach(e => { out.push(e); });
        } else if (tab === 'feature') {
            const item = r.querySelector('#blk-f-item').value.trim() || 'minecraft:ender_pearl';
            const title = r.querySelector('#blk-f-title').value.trim() || 'FEATURE';
            const sub = r.querySelector('#blk-f-sub').value.trim() || 'Open menu';
            const target = r.querySelector('#blk-f-target').value || m.id;
            const cw = 122, ch = 104;
            const cx = Math.round((m.width - cw) / 2), cy = Math.round((m.height - ch) / 2);
            const cardBg = makePanelDataUrl(cw, ch, '#141925', '#3e4d69', '#52a0f0');
            const btnBg = makePanelDataUrl(98, 19, '#195c7a', '#38bdf8');
            [
                Object.assign(M.newElement('image', m), { name: `${title} Card`, x: cx, y: cy, w: cw, h: ch, _pic: cardBg, detail: 2 }),
                Object.assign(M.newElement('item', m), { name: `${title} Icon`, x: cx + 45, y: cy + 12, w: 32, h: 32, item }),
                Object.assign(M.newElement('text', m), { name: `${title} Title`, x: cx + 6, y: cy + 48, w: cw - 12, h: 12, text: title, color: '#fde68a', scale: 0.9 }),
                Object.assign(M.newElement('text', m), { name: `${title} Sub`, x: cx + 6, y: cy + 62, w: cw - 12, h: 10, text: sub, color: '#94a3b8', scale: 0.72 }),
                Object.assign(M.newElement('button', m), { name: `Open ${title}`, label: 'OPEN', x: cx + 12, y: cy + 77, w: 98, h: 19, _pic: btnBg, labelScale: 0.82, actions: [`open:${target}`, 'sound:minecraft:ui.button.click'] })
            ].forEach(e => { out.push(e); });
        } else if (tab === 'confirm') {
            const page = M.newMenu('preview', '');
            page.width = m.width; page.height = m.height;
            const c = confirmFields(r);
            return c.kind === 'trade' ? tradePage(page) : yesNoPage(page, c);
        } else if (tab === 'bar') {
            const label = r.querySelector('#blk-b-label').value.trim();
            const val = r.querySelector('#blk-b-val').value.trim() || '0';
            const max = r.querySelector('#blk-b-max').value.trim() || '100';
            const len = Math.max(1, Math.min(100, Number(r.querySelector('#blk-b-len').value) || 20));
            const ch = r.querySelector('#blk-b-ch').value || '■';
            const on = r.querySelector('#blk-b-on').value, off = r.querySelector('#blk-b-off').value;
            const w = Math.max(80, len * 6 + 8);
            const bx = Math.round((m.width - w) / 2), by = Math.round(m.height / 2 - 18);
            [
                label ? Object.assign(M.newElement('text', m), { name: 'Bar Label', x: bx, y: by, w, h: 12, text: label, color: '#e2e8f0', scale: 0.85, align: 'left' }) : null,
                Object.assign(M.newElement('text', m), { name: 'Bar', x: bx, y: by + 14, w, h: 12, text: `{bar:${val}/${max}:${len}:&${on}${ch}:&${off}${ch}}`, color: '#ffffff', scale: 1, align: 'left', shadow: false }),
                Object.assign(M.newElement('text', m), { name: 'Bar Value', x: bx, y: by + 14, w, h: 12, text: `${val} / ${max}`, color: '#94a3b8', scale: 0.72, align: 'right' })
            ].filter(Boolean).forEach(e => { out.push(e); });
        } else if (tab === 'countdown') {
            const title = r.querySelector('#blk-c-title').value.trim();
            const kind = r.querySelector('#blk-c-kind').value;
            const day = r.querySelector('#blk-c-day').value.trim();
            const time = r.querySelector('#blk-c-time').value.trim() || '00:00';
            const done = r.querySelector('#blk-c-done').value;
            const target = kind === 'daily' ? `daily ${time}` : kind === 'weekly' ? `weekly ${day || 'sat'} ${time}` : `${day || '2026-12-31'} ${time}`;
            const w = 160, cx = Math.round((m.width - w) / 2), cy = Math.round(m.height / 2 - 14);
            [
                title ? Object.assign(M.newElement('text', m), { name: 'Countdown Title', x: cx, y: cy, w, h: 12, text: title, color: '#94a3b8', scale: 0.8 }) : null,
                Object.assign(M.newElement('text', m), { name: 'Countdown', x: cx, y: cy + 14, w, h: 16, text: `{countdown:${target}${done ? '|' + done : ''}}`, color: '#fde68a', scale: 1.3 })
            ].filter(Boolean).forEach(e => { out.push(e); });
        } else if (tab === 'nav') {
            const by = Math.max(8, m.height - 34);
            const btnImg = makePanelDataUrl(64, 20, '#1e2536', '#4a5a78');
            const clsImg = makePanelDataUrl(22, 20, '#6b2226', '#e5534b');
            [
                Object.assign(M.newElement('button', m), { name: 'Back', label: '← BACK', x: 16, y: by, w: 64, h: 20, _pic: btnImg, labelScale: 0.8, actions: ['back', 'sound:minecraft:ui.button.click'] }),
                Object.assign(M.newElement('button', m), { name: 'Prev Page', label: '< PREV', x: m.width - 178, y: by, w: 64, h: 20, _pic: btnImg, labelScale: 0.8, actions: ['prev', 'sound:minecraft:ui.button.click'] }),
                Object.assign(M.newElement('button', m), { name: 'Next Page', label: 'NEXT >', x: m.width - 108, y: by, w: 64, h: 20, _pic: btnImg, labelScale: 0.8, actions: ['next', 'sound:minecraft:ui.button.click'] }),
                Object.assign(M.newElement('button', m), { name: 'Close', label: 'X', x: m.width - 38, y: by, w: 22, h: 20, _pic: clsImg, labelScale: 0.85, actions: ['close'] })
            ].forEach(e => { out.push(e); });
        } else if (tab === 'sidebar') {
            const pos = r.querySelector('#blk-sb-pos').value;
            const rawLabels = r.querySelector('#blk-sb-tabs').value.split(',').map(s => s.trim()).filter(Boolean).slice(0, 6);
            const labels = rawLabels.length ? rawLabels : ['Home', 'Shop', 'Settings'];
            const accent = r.querySelector('#blk-sb-col').value || '#3b82f6';
            if (pos === 'top') {
                const bw = Math.min(84, Math.floor((m.width - 16) / labels.length) - 4);
                const barBg = makePanelDataUrl(m.width, 27, '#121722', '#2b364d');
                out.push(Object.assign(M.newElement('image', m), { name: 'Tab Bar Bg', x: 0, y: 0, w: m.width, h: 27, _pic: barBg }));
                labels.forEach((lab, i) => {
                    const active = i === 0;
                    const pic = makePanelDataUrl(bw, 18, active ? '#1e3252' : '#192030', active ? accent : '#34415c', active ? accent : null);
                    const target = M.slug(lab, 'page_' + (i + 1));
                    out.push(Object.assign(M.newElement('button', m), {
                        name: `Tab ${lab}`, label: lab, x: 8 + i * (bw + 4), y: 9, w: bw, h: 18,
                        _pic: pic, labelColor: active ? '#ffffff' : '#9aa8c2', labelScale: 0.85,
                        actions: active ? [] : [`open:${target}`, 'sound:minecraft:ui.button.click']
                    }));
                });
            } else {
                const sw = 84;
                const barBg = makePanelDataUrl(sw, m.height, '#121722', '#2b364d');
                out.push(Object.assign(M.newElement('image', m), { name: 'Sidebar Bg', x: 0, y: 0, w: sw, h: m.height, _pic: barBg }));
                labels.forEach((lab, i) => {
                    const active = i === 0;
                    const pic = makePanelDataUrl(sw - 12, 18, active ? '#1e3252' : '#192030', active ? accent : '#34415c', active ? accent : null);
                    const target = M.slug(lab, 'page_' + (i + 1));
                    out.push(Object.assign(M.newElement('button', m), {
                        name: `Tab ${lab}`, label: lab, x: 6, y: 18 + i * 27, w: sw - 12, h: 18,
                        _pic: pic, labelColor: active ? '#ffffff' : '#9aa8c2', labelScale: 0.85,
                        actions: active ? [] : [`open:${target}`, 'sound:minecraft:ui.button.click']
                    }));
                });
            }
        } else if (tab === 'settings') {
            const title = r.querySelector('#blk-st-title').value.trim() || 'Player Settings';
            const cw = Math.min(280, m.width - 16), ch = 126;
            const cx = Math.max(8, Math.round((m.width - cw) / 2));
            const cy = Math.max(9, Math.round((m.height - ch) / 18) * 9);
            const cardBg = makePanelDataUrl(cw, ch, '#141a26', '#33415c', '#3b82f6');
            const divBg = makePanelDataUrl(cw - 16, 2, '#28344b', '#28344b');
            const onPic = makePanelDataUrl(54, 18, '#1e5e32', '#38c172');
            const offPic = makePanelDataUrl(54, 18, '#2b3140', '#58657f');
            const optPic = makePanelDataUrl(26, 18, '#1d2536', '#4a5a78');
            const stepPic = makePanelDataUrl(18, 18, '#1d2536', '#4a5a78');
            out.push(Object.assign(M.newElement('image', m), { name: 'Settings Card', x: cx, y: cy, w: cw, h: ch, _pic: cardBg }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Settings Title', x: cx + 10, y: cy + 6, w: cw - 20, h: 12, text: '&l' + title, color: '#ffd56a', scale: 0.95, align: 'left' }));
            out.push(Object.assign(M.newElement('image', m), { name: 'Divider', x: cx + 8, y: cy + 22, w: cw - 16, h: 2, _pic: divBg }));
            // Row 1: Toggle switch (y = cy + 27)
            const r1 = cy + 27;
            out.push(Object.assign(M.newElement('text', m), { name: 'Row 1 Title', x: cx + 10, y: r1, w: cw - 80, h: 9, text: 'Chat Alerts', color: '#ffffff', scale: 0.85, align: 'left' }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Row 1 Sub', x: cx + 10, y: r1 + 10, w: cw - 80, h: 8, text: 'Show trade and friend pings', color: '#8a96ad', scale: 0.72, align: 'left' }));
            out.push(Object.assign(M.newElement('button', m), {
                name: 'Alert Toggle', label: '{alerts_state}', x: cx + cw - 64, y: r1, w: 54, h: 18,
                _pic: onPic, _offPic: offPic, labelScale: 0.8, toggleVar: 'alerts', toggleDefault: true,
                onActions: ['message:&aChat alerts enabled'], offActions: ['message:&cChat alerts muted']
            }));
            // Row 2: 3-choice selector (y = cy + 63)
            const r2 = cy + 63;
            out.push(Object.assign(M.newElement('text', m), { name: 'Row 2 Title', x: cx + 10, y: r2, w: cw - 104, h: 9, text: 'Particle Level', color: '#ffffff', scale: 0.85, align: 'left' }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Row 2 Sub', x: cx + 10, y: r2 + 10, w: cw - 104, h: 8, text: 'Current: {particles}', color: '#8a96ad', scale: 0.72, align: 'left' }));
            ['Low', 'Med', 'High'].forEach((opt, i) => {
                out.push(Object.assign(M.newElement('button', m), {
                    name: `Opt ${opt}`, label: opt, x: cx + cw - 92 + i * 28, y: r2, w: 26, h: 18,
                    _pic: optPic, labelScale: 0.75, actions: [`set:particles=${opt}`, `message:&bParticles set to &f${opt}`]
                }));
            });
            // Row 3: - value + stepper (y = cy + 99)
            const r3 = cy + 99;
            out.push(Object.assign(M.newElement('text', m), { name: 'Row 3 Title', x: cx + 10, y: r3, w: cw - 96, h: 9, text: 'Volume', color: '#ffffff', scale: 0.85, align: 'left' }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Row 3 Sub', x: cx + 10, y: r3 + 10, w: cw - 96, h: 8, text: 'Adjust menu sound volume', color: '#8a96ad', scale: 0.72, align: 'left' }));
            out.push(Object.assign(M.newElement('button', m), { name: 'Vol -', label: '-', x: cx + cw - 82, y: r3, w: 18, h: 18, _pic: stepPic, labelScale: 0.9, actions: ['add:vol=-10', 'message:&7Volume: &f{vol}%'] }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Vol Value', x: cx + cw - 62, y: r3 + 4, w: 32, h: 10, text: '{vol}%', color: '#84e8b0', scale: 0.85, align: 'center' }));
            out.push(Object.assign(M.newElement('button', m), { name: 'Vol +', label: '+', x: cx + cw - 28, y: r3, w: 18, h: 18, _pic: stepPic, labelScale: 0.9, actions: ['add:vol=10', 'message:&7Volume: &f{vol}%'] }));
        } else if (tab === 'grid') {
            const cols = Math.max(2, Math.min(5, Number(r.querySelector('#blk-g-cols').value) || 4));
            const rows = Math.max(1, Math.min(3, Number(r.querySelector('#blk-g-rows').value) || 2));
            const cw = 64, ch = 54, gapX = 6, gapY = 9;
            const totalW = cols * cw + (cols - 1) * gapX;
            const totalH = rows * ch + (rows - 1) * gapY;
            const x0 = Math.max(4, Math.round((m.width - totalW) / 2));
            const y0 = Math.max(18, Math.round((m.height - totalH) / 18) * 9);
            const samples = [
                ['minecraft:diamond_sword', 'Diamond Sword', 500],
                ['minecraft:golden_apple', 'Golden Apple', 120],
                ['minecraft:ender_pearl', 'Ender Pearl', 80],
                ['minecraft:netherite_ingot', 'Netherite', 1500],
                ['minecraft:totem_of_undying', 'Totem', 2500],
                ['minecraft:elytra', 'Elytra', 4000],
                ['minecraft:trident', 'Trident', 1800],
                ['minecraft:beacon', 'Beacon', 5000]
            ];
            const cardPic = makePanelDataUrl(cw, ch, '#151b28', '#33415c');
            const buyPic = makePanelDataUrl(cw - 8, 18, '#1c6b36', '#38c172');
            for (let ri = 0; ri < rows; ri++) {
                for (let ci = 0; ci < cols; ci++) {
                    const idx = ri * cols + ci;
                    const [itemId, itemLabel, price] = samples[idx % samples.length];
                    const x = x0 + ci * (cw + gapX), y = y0 + ri * (ch + gapY);
                    out.push(Object.assign(M.newElement('image', m), { name: `Card ${idx + 1}`, x, y, w: cw, h: ch, _pic: cardPic }));
                    out.push(Object.assign(M.newElement('item', m), { name: itemLabel, x: x + Math.round((cw - 20) / 2), y: y + 4, w: 20, h: 20, item: itemId }));
                    out.push(Object.assign(M.newElement('text', m), { name: `Price ${idx + 1}`, x: x + 2, y: y + 25, w: cw - 4, h: 9, text: `$${price}`, color: '#ffd56a', scale: 0.78, align: 'center' }));
                    out.push(Object.assign(M.newElement('button', m), {
                        name: `Buy ${itemLabel}`, label: 'BUY', x: x + 4, y: y + 36, w: cw - 8, h: 18,
                        _pic: buyPic, labelScale: 0.78, tooltip: `&e${itemLabel}\n&7Price: &6$${price}\n&aClick to buy`,
                        actions: [`money:take:${price}`, `console:give %player_name% ${itemId.replace(/^minecraft:/, '')} 1`, `message:&aBought &f${itemLabel} &afor &6$${price}`]
                    }));
                }
            }
        } else if (tab === 'header') {
            const title = r.querySelector('#blk-h-title').value.trim() || 'SERVER SHOP';
            const bal = r.querySelector('#blk-h-bal').value.trim() || '$%vault_eco_balance%';
            const barBg = makePanelDataUrl(m.width, 18, '#111622', '#2c3952', '#ffd56a');
            const clsBg = makePanelDataUrl(18, 18, '#6b2226', '#e5534b');
            out.push(Object.assign(M.newElement('image', m), { name: 'Header Bar', x: 0, y: 0, w: m.width, h: 18, _pic: barBg }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Header Title', x: 8, y: 4, w: Math.round(m.width * 0.5), h: 10, text: '&l' + title, color: '#ffd56a', scale: 0.95, align: 'left' }));
            out.push(Object.assign(M.newElement('text', m), { name: 'Header Balance', x: m.width - 134, y: 4, w: 108, h: 10, text: bal, color: '#84e8b0', scale: 0.85, align: 'right' }));
            out.push(Object.assign(M.newElement('button', m), { name: 'Close', label: 'X', x: m.width - 20, y: 0, w: 18, h: 18, _pic: clsBg, labelScale: 0.85, actions: ['close'] }));
        }
        return out;
    }

    /** Confirm tab → { kind, button, question, detail, yes: [actions] } */
    function confirmFields(r) {
        const v = (id) => r.querySelector(id).value.trim();
        const does = v('#blk-y-does'), cmd = v('#blk-y-cmd').replace(/^\//, '');
        const click = 'sound:minecraft:ui.button.click';
        return {
            kind: v('#blk-y-kind'), button: v('#blk-y-button') || 'DELETE', question: v('#blk-y-question') || 'Are you sure?', detail: v('#blk-y-detail'),
            yes: does === 'open' ? [`open:${v('#blk-y-target')}`, click] : [`${does}:${cmd}`, click, 'back']
        };
    }

    const ABOUT = {
        shop: ['One item for sale', 'A card with the item, its name, its price and Buy / Sell buttons.'],
        feature: ['A doorway to another page', 'A card with an icon, a title and an OPEN button. Good for a main menu.'],
        nav: ['Page buttons', 'Back, previous page, next page and close, along the bottom of the menu.'],
        sidebar: ['Sidebar or tab bar', 'Linked page buttons with an active highlight — great for multi-tab Real mouse menus.'],
        settings: ['Settings card', 'Header, divider and 3 ready rows: Toggle switch, 3-choice selector, and -/+ stepper.'],
        grid: ['Product grid', 'Compact 9px-aligned item cards with icon, price and 1-click Buy buttons.'],
        header: ['Header bar', 'Top title on the left, live player balance and Close button on the right.'],
        bar: ['A bar that fills up', 'Shows a value out of a maximum, such as quest progress or level.'],
        countdown: ['A timer', 'Counts down to an event, such as a daily reset or a boss.']
    };
    const WHAT = { image: ['panel', 'panels'], button: ['button', 'buttons'], text: ['text', 'texts'], item: ['item', 'items'], input: ['input box', 'input boxes'] };

    /** What the preview shows for values that a shop card passes on */
    const SAMPLE = { mode: 'BUY', item_id: 'minecraft:diamond_sword', item_name: 'Diamond Sword', price: '500', qty: '1' };

    /** One element drawn like on the canvas */
    function elementDom(editor, e) {
        const d = document.createElement('div');
        d.className = `gs-el gs-${e.type}`;
        Object.assign(d.style, { left: e.x + 'px', top: e.y + 'px', width: e.w + 'px', height: e.h + 'px' });
        const label = (cls, text, color, scale, align) => {
            const s = document.createElement('span');
            s.className = cls;
            s.style.fontSize = (8 * M.num(scale, 1)) + 'px';
            s.style.justifyContent = align === 'left' ? 'flex-start' : align === 'right' ? 'flex-end' : 'center';
            s.innerHTML = GS.mcToHtml(editor.resolvePreviewVars(text, SAMPLE), color || '#ffffff');
            d.appendChild(s);
        };
        if (e._pic) d.style.backgroundImage = `url("${e._pic.data}")`;
        if (e.type === 'button') label('gs-label' + (e.labelShadow !== false ? ' shadow' : ''), e.label, e.labelColor, e.labelScale);
        if (e.type === 'text') label('gs-text-inner' + (e.shadow ? ' shadow' : ''), e.text, e.color, e.scale, e.align);
        if (e.type === 'input') {
            d.style.background = e.bgColor || '#161b26';
            d.style.border = `1px solid ${e.borderColor || '#52a0f0'}`;
            label('gs-input-inner shadow', `${e.prefix || ''}${e.defaultValue}${e.suffix || ''}`, e.textColor, e.scale, e.align);
        }
        if (e.type === 'item') {
            const item = editor.resolvePreviewVars(e.item, SAMPLE);
            const url = GS.Items && GS.Items.url(item);
            if (url) d.style.backgroundImage = `url("${url}")`;
            else {
                d.classList.add('no-item');
                const s = document.createElement('span');
                s.className = 'gs-item-id';
                s.textContent = String(item || '').replace(/^minecraft:/, '');
                d.appendChild(s);
            }
        }
        return d;
    }

    /** Preview at the top of the window: the block as it will look, what it is and what it adds */
    function drawPreview(editor, root, tab) {
        const box = root.querySelector('.gs-blk-stage'), about = root.querySelector('.gs-blk-about');
        if (!box) return;
        const els = buildBlock(tab, root, editor.menu());
        const x0 = Math.min(...els.map(e => e.x)), y0 = Math.min(...els.map(e => e.y));
        const w = Math.max(...els.map(e => e.x + e.w)) - x0, h = Math.max(...els.map(e => e.y + e.h)) - y0;
        const k = Math.min(2, (box.clientWidth - 24) / w, (box.clientHeight - 24) / h);
        const world = document.createElement('div');
        world.className = 'gs-blk-world';
        Object.assign(world.style, { width: w + 'px', height: h + 'px', transform: `scale(${k})`, left: (box.clientWidth - w * k) / 2 + 'px', top: (box.clientHeight - h * k) / 2 + 'px' });
        els.forEach(e => world.appendChild(elementDom(editor, Object.assign({}, e, { x: e.x - x0, y: e.y - y0 }))));
        box.replaceChildren(world);
        const n = {};
        els.forEach(e => { n[e.type] = (n[e.type] || 0) + 1; });
        const adds = Object.entries(n).map(([t, c]) => `${c} ${(WHAT[t] || [t, t])[c > 1 ? 1 : 0]}`).join(', ');
        const have = hasTradePage(editor.project);
        let info = ABOUT[tab], foot = `Adds ${adds}`;
        if (tab === 'shop' && root.querySelector('#blk-s-mode').value === 'vault' && !have) foot += ' · and one Confirm page shared by every shop card';
        if (tab === 'confirm') {
            const trade = root.querySelector('#blk-y-kind').value === 'trade';
            info = trade ? ['Buy / Sell check', 'Players pick the amount and see the total before paying. Every shop card opens this same page.']
                : ['Are you sure?', 'A question with Yes and No, so nobody presses something important by mistake.'];
            foot = trade ? (have ? 'Already in this project: opens it so you can edit it' : 'Adds one new page (confirm)')
                : `Adds one new page, and the button "${confirmFields(root).button}" here that opens it`;
        }
        about.innerHTML = `<b>${esc(info[0])}</b><span>${esc(info[1])}</span><em>${esc(foot)}</em>`;
    }

    async function open(editor) {
        const m = editor.menu();
        const isMouse = GS.Mouse && GS.Mouse.isMouse(m);
        const menuOpts = editor.project.menus.map(x => `<option value="${esc(x.id)}">${esc(x.title || x.id)} (${esc(x.id)})</option>`).join('');
        const body = `
            <div class="gs-blocks-tabs">
              <button type="button" class="gs-blk-tab active" data-tab="shop">Shop Item Card</button>
              <button type="button" class="gs-blk-tab" data-tab="grid">Product Grid</button>
              <button type="button" class="gs-blk-tab" data-tab="settings">Settings Card</button>
              <button type="button" class="gs-blk-tab" data-tab="sidebar">Sidebar / Tabs</button>
              <button type="button" class="gs-blk-tab" data-tab="header">Header Bar</button>
              <button type="button" class="gs-blk-tab" data-tab="feature">Menu Feature Card</button>
              <button type="button" class="gs-blk-tab" data-tab="confirm">Confirm Page</button>
              <button type="button" class="gs-blk-tab" data-tab="nav">Navigation Bar</button>
              <button type="button" class="gs-blk-tab" data-tab="bar">Progress Bar</button>
              <button type="button" class="gs-blk-tab${isMouse ? ' is-off' : ''}" data-tab="countdown"${isMouse ? ' aria-disabled="true" title="Countdowns do not tick live in Real mouse windows."' : ''}>Countdown</button>
            </div>
            <div class="gs-blk-preview"><div class="gs-blk-stage"></div><div class="gs-blk-about"></div></div>
            <div class="gs-blk-pane active" data-pane="shop">
              <div class="gs-ab-rowitem">
                <label class="gs-field"><span>Item ID</span><input type="text" id="blk-s-item" value="minecraft:diamond_sword" /></label>
                <button type="button" class="ghost-btn small" id="blk-s-pick">Choose Item…</button>
              </div>
              <label class="gs-field"><span>Display Name</span><input type="text" id="blk-s-name" value="Diamond Sword" /></label>
              <div class="gs-grid2">
                <label class="gs-field"><span>Buy Price ($)</span><input type="number" id="blk-s-buy" value="500" min="0" /></label>
                <label class="gs-field"><span>Sell Price ($ · 0 = hide)</span><input type="number" id="blk-s-sell" value="200" min="0" /></label>
              </div>
              <label class="gs-field"><span>Action Integration</span>
                <select id="blk-s-mode">
                  <option value="vault">Built-in Vault Economy + Shared Confirm (Ready to use)</option>
                  <option value="vault_direct">Built-in Vault Direct Buy/Sell (1-click, no confirm)</option>
                  <option value="external">External Plugin Command (Custom)</option>
                </select>
              </label>
              <div id="blk-s-ext" style="display:none">
                <div class="gs-grid2">
                  <label class="gs-field"><span>Buy Command (player:)</span><input type="text" id="blk-s-bcmd" value="shop buy diamond_sword" /></label>
                  <label class="gs-field"><span>Sell Command (player:)</span><input type="text" id="blk-s-scmd" value="shop sell diamond_sword" /></label>
                </div>
              </div>
            </div>
            <div class="gs-blk-pane" data-pane="feature">
              <div class="gs-ab-rowitem">
                <label class="gs-field"><span>Card Icon Item</span><input type="text" id="blk-f-item" value="minecraft:ender_pearl" /></label>
                <button type="button" class="ghost-btn small" id="blk-f-pick">Choose Item…</button>
              </div>
              <div class="gs-grid2">
                <label class="gs-field"><span>Title</span><input type="text" id="blk-f-title" value="WARPS" /></label>
                <label class="gs-field"><span>Subtitle</span><input type="text" id="blk-f-sub" value="Spawn &amp; Arena" /></label>
              </div>
              <label class="gs-field"><span>Button Opens Menu</span><select id="blk-f-target">${menuOpts}</select></label>
            </div>
            <div class="gs-blk-pane" data-pane="confirm">
              <label class="gs-field"><span>Asks about</span>
                <select id="blk-y-kind"><option value="trade">Buy / Sell — amount and total (for shop cards)</option><option value="yesno">Yes / No question (for any button)</option></select></label>
              <div id="blk-y-more" class="gs-blk-more" style="display:none">
                <div class="gs-grid2">
                  <label class="gs-field"><span>Button on this page</span><input type="text" id="blk-y-button" value="DELETE HOME" /></label>
                  <label class="gs-field"><span>Question</span><input type="text" id="blk-y-question" value="Are you sure?" /></label>
                </div>
                <label class="gs-field"><span>Small text (optional)</span><input type="text" id="blk-y-detail" value="This cannot be undone." /></label>
                <div class="gs-grid2">
                  <label class="gs-field"><span>Yes does</span><select id="blk-y-does"><option value="player">Run a command as the player</option><option value="console">Run a command as the console</option><option value="open">Open a menu page</option></select></label>
                  <label class="gs-field" id="blk-y-cmdbox"><span>Command</span><input type="text" id="blk-y-cmd" value="delhome home" /></label>
                  <label class="gs-field" id="blk-y-targetbox" style="display:none"><span>Page</span><select id="blk-y-target">${menuOpts}</select></label>
                </div>
              </div>
            </div>
            <div class="gs-blk-pane" data-pane="nav">
              <p class="gs-hint">Inserts a bottom navigation row with <code>← BACK</code>, <code>&lt; PREV</code>, <code>NEXT &gt;</code>, and <code>X</code> Close buttons.</p>
            </div>
            <div class="gs-blk-pane" data-pane="sidebar">
              <div class="gs-grid2">
                <label class="gs-field"><span>Position</span><select id="blk-sb-pos"><option value="left">Left sidebar</option><option value="top">Top tab bar</option></select></label>
                <label class="gs-field"><span>Highlight colour</span><input type="color" id="blk-sb-col" value="#3b82f6" /></label>
              </div>
              <label class="gs-field"><span>Tabs (comma separated, each opens its page id)</span><input type="text" id="blk-sb-tabs" value="Home, Shop, Settings, Help" /></label>
            </div>
            <div class="gs-blk-pane" data-pane="settings">
              <label class="gs-field"><span>Card title</span><input type="text" id="blk-st-title" value="Player Settings" /></label>
              <p class="gs-hint">Inserts a 9px-aligned card with 3 rows: Toggle switch (ON/OFF), 3-choice selector (<code>set:</code>), and <code>- / +</code> stepper (<code>add:</code>).</p>
            </div>
            <div class="gs-blk-pane" data-pane="grid">
              <div class="gs-grid2">
                <label class="gs-field"><span>Columns</span><input type="number" id="blk-g-cols" value="4" min="2" max="5" /></label>
                <label class="gs-field"><span>Rows</span><input type="number" id="blk-g-rows" value="2" min="1" max="3" /></label>
              </div>
              <p class="gs-hint">Inserts compact 9px-aligned shop cards with item icon, price and 1-click Buy button. Fits cleanly inside a 388 px Real mouse page.</p>
            </div>
            <div class="gs-blk-pane" data-pane="header">
              <div class="gs-grid2">
                <label class="gs-field"><span>Title</span><input type="text" id="blk-h-title" value="SERVER SHOP" /></label>
                <label class="gs-field"><span>Balance placeholder</span><input type="text" id="blk-h-bal" value="$%vault_eco_balance%" /></label>
              </div>
              <p class="gs-hint">Inserts an 18 px top header bar with title on the left, live balance and Close button on the right.</p>
            </div>
            <div class="gs-blk-pane" data-pane="bar">
              <label class="gs-field"><span>Label</span><input type="text" id="blk-b-label" value="Quest progress" /></label>
              <div class="gs-grid2">
                <label class="gs-field"><span>Value (placeholder or number)</span><input type="text" id="blk-b-val" value="%player_level%" /></label>
                <label class="gs-field"><span>Max</span><input type="text" id="blk-b-max" value="100" /></label>
              </div>
              <div class="gs-grid3">
                <label class="gs-field"><span>Cells</span><input type="number" id="blk-b-len" value="20" min="1" max="100" /></label>
                <label class="gs-field"><span>Fill colour</span><input type="color" id="blk-b-on" value="#55ff55" /></label>
                <label class="gs-field"><span>Empty colour</span><input type="color" id="blk-b-off" value="#555555" /></label>
              </div>
              <label class="gs-field"><span>Cell</span><select id="blk-b-ch"><option value="■">■ Square</option><option value="|">| Thin line</option><option value="▮">▮ Tall block</option><option value="●">● Dot</option></select></label>
              <p class="gs-hint">Inserts a label, the bar and a <code>value / max</code> text, grouped. The bar is text: <code>{bar:value/max:cells:fill:empty}</code> — it works on Java and Bedrock and updates with the menu.</p>
            </div>
            <div class="gs-blk-pane" data-pane="countdown">
              <label class="gs-field"><span>Title</span><input type="text" id="blk-c-title" value="Next event in" /></label>
              <label class="gs-field"><span>Counts down to</span>
                <select id="blk-c-kind"><option value="daily">Every day at…</option><option value="weekly">Every week on…</option><option value="date">A date</option></select></label>
              <div class="gs-grid2">
                <label class="gs-field"><span>Day / date</span><input type="text" id="blk-c-day" value="sat" placeholder="sat · 2026-12-31" /></label>
                <label class="gs-field"><span>Time (server time)</span><input type="text" id="blk-c-time" value="20:00" /></label>
              </div>
              <label class="gs-field"><span>Text when it is over</span><input type="text" id="blk-c-done" value="&aLive now!" /></label>
              <p class="gs-hint">Inserts a title and <code>{countdown:…}</code> text (e.g. <code>2d 4h</code>), grouped. Java menus tick while open; Bedrock forms show the time when opened.</p>
            </div>`;

        let activeTab = 'shop';
        const res = await GS.modal('Insert Smart Block (1-Click Component)', body, [['cancel', 'Cancel'], ['insert', 'Insert into Menu', 'primary']], {
            wide: true, cls: 'gs-blk-window',
            onOpen(root) {
                const preview = () => drawPreview(editor, root, activeTab);
                root.addEventListener('input', preview);
                root.addEventListener('change', preview);
                preview();
                // countdowns tick, and item pictures that are still downloading show up
                const timer = setInterval(() => {
                    if (!document.body.contains(root)) return clearInterval(timer);
                    if (activeTab === 'countdown') preview();
                }, 1000);
                if (GS.Items && GS.Items.onUpdate) { const off = GS.Items.onUpdate(() => { if (document.body.contains(root)) preview(); else off(); }); }
                root.querySelectorAll('.gs-blk-tab').forEach(btn => btn.addEventListener('click', () => {
                    if (btn.classList.contains('is-off')) {
                        GS.toast(btn.title || 'Not available on Real mouse pages.', 'warn');
                        return;
                    }
                    activeTab = btn.dataset.tab;
                    root.querySelectorAll('.gs-blk-tab').forEach(x => x.classList.toggle('active', x === btn));
                    root.querySelectorAll('.gs-blk-pane').forEach(p => p.classList.toggle('active', p.dataset.pane === activeTab));
                    preview();
                }));
                root.querySelector('#blk-s-mode').addEventListener('change', (ev) => {
                    root.querySelector('#blk-s-ext').style.display = ev.target.value === 'external' ? 'block' : 'none';
                });
                root.querySelector('#blk-y-kind').addEventListener('change', (ev) => { root.querySelector('#blk-y-more').style.display = ev.target.value === 'yesno' ? '' : 'none'; });
                root.querySelector('#blk-y-does').addEventListener('change', (ev) => {
                    const page = ev.target.value === 'open';
                    root.querySelector('#blk-y-cmdbox').style.display = page ? 'none' : '';
                    root.querySelector('#blk-y-targetbox').style.display = page ? '' : 'none';
                });
                const wirePick = (btnId, inpId) => {
                    root.querySelector(btnId).addEventListener('click', () => {
                        if (!GS.Items) return;
                        const inp = root.querySelector(inpId);
                        GS.Items.pick(inp.value).then(id => { if (id) { inp.value = id; inp.dispatchEvent(new Event('input', { bubbles: true })); } });
                    });
                };
                wirePick('#blk-s-pick', '#blk-s-item');
                // the name (and the example commands) follow the item until the user types their own
                const niceName = (id) => { const c = GS.CustomAssets && GS.CustomAssets.findItem(id); return (c && c.name) || GS.itemName(id); };
                const bare = (id) => String(id).trim().replace(/^.*:/, '');
                const itemInp = root.querySelector('#blk-s-item'), nameInp = root.querySelector('#blk-s-name');
                let lastItem = itemInp.value;
                itemInp.addEventListener('input', () => {
                    const id = itemInp.value.trim();
                    if (!id) return;   // emptied to type another one
                    const follow = (inp, was, now) => { if (!inp.value.trim() || inp.value.trim() === was) inp.value = now; };
                    follow(nameInp, niceName(lastItem), niceName(id));
                    follow(root.querySelector('#blk-s-bcmd'), `shop buy ${bare(lastItem)}`, `shop buy ${bare(id)}`);
                    follow(root.querySelector('#blk-s-scmd'), `shop sell ${bare(lastItem)}`, `shop sell ${bare(id)}`);
                    lastItem = id;
                });
                wirePick('#blk-f-pick', '#blk-f-item');
            }
        });
        if (!res || res.button !== 'insert') return;

        const r = res.root;
        const p = editor.project;
        const createdIds = [];
        editor.checkpoint();

        if (activeTab === 'shop' && r.querySelector('#blk-s-mode').value === 'vault') ensureConfirmPage(editor);
        if (activeTab === 'confirm') {
            const c = confirmFields(r);
            if (c.kind === 'trade') {
                const had = hasTradePage(p);
                ensureConfirmPage(editor);
                editor.menuIndex = p.menus.findIndex(x => x.id === 'confirm');
                editor.setSel([]);
                editor.changed();
                GS.toast(had ? 'This project already has the Confirm page: here it is' : 'Added the Confirm page. Shop cards open it by themselves', 'ok');
                return;
            }
            // never plain "confirm": that id is the shop's page
            const plain = c.button.replace(/[&§](#[0-9a-f]{6}|[0-9a-fk-or])/gi, '');
            const page = pageLike(m, editor.uniqueMenuId(`confirm_${M.slug(plain, 'action')}`.slice(0, 28)), `Confirm: ${plain}`);
            addElements(p, page, yesNoPage(page, c));
            p.menus.push(page);
            createdIds.push(...addElements(p, m, [Object.assign(M.newElement('button', m), {
                name: plain, label: c.button, x: Math.round((m.width - 104) / 2), y: Math.round((m.height - 22) / 2), w: 104, h: 22,
                _pic: makePanelDataUrl(104, 22, '#1e2536', '#4a5a78'), labelScale: 0.9, actions: [`open:${page.id}`, 'sound:minecraft:ui.button.click']
            })]));
            editor.setSel(createdIds);
            editor.changed();
            GS.toast(`Added "${plain}" and its question page (${page.id})`, 'ok');
            return;
        }
        createdIds.push(...addElements(p, m, buildBlock(activeTab, r, m)));

        if (activeTab === 'bar' || activeTab === 'countdown') {
            // keep the pieces together: one group (move / hide / conditions in one place)
            M.groupOp(m, { action: 'create', element_ids: createdIds, name: activeTab === 'bar' ? 'Progress Bar' : 'Countdown' });
        }
        editor.setSel(createdIds);
        editor.changed();
        GS.toast(`Inserted ${createdIds.length} elements`, 'ok');
    }

    GS.Blocks = { open };
})();
