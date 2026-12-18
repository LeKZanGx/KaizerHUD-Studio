/* ========================================
   GUI Studio — rules of the "Real mouse" (Minecraft Dialog) page type.
   Single source of truth for what works, what is disabled, row snapping,
   screen simulator math, and static vs dynamic classification.
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};
    const ROW = 9;
    const SAFE_W = 388;
    const SAFE_H = 162;

    const isMouse = (menu) => !!menu && menu.javaMode === 'mouse';

    // data-cmd -> why it is off on a Real mouse page
    const OFF_TOOLS = {
        'add-model': 'A turning player model needs a Hologram page.',
        'add-roulette': 'The crate roulette needs a Hologram page.',
        'add-map': 'The live map needs a Hologram page.',
        'add-scroll-area': 'Scroll areas need a Hologram page. Use pages instead.'
    };

    // element type -> why Java players do not see it
    const OFF_TYPES = {
        player_model: OFF_TOOLS['add-model'],
        roulette: OFF_TOOLS['add-roulette'],
        map: OFF_TOOLS['add-map'],
        scroll_area: OFF_TOOLS['add-scroll-area']
    };

    const TYPE_LABELS = {
        player_head: 'Player Head',
        player_model: 'Player Model',
        roulette: 'Crate Roulette',
        map: 'Map',
        scroll_area: 'Scroll Area',
        item: 'Dynamic Item'
    };

    const OFF_ACTIONS_RE = /^(spin|map|scroll):/i;
    const LIVE_TEXT_RE = /%[^%\s]+%|\{[^{}]+\}/;

    const PRESETS = [
        { label: '388 x 162 — fits every screen', w: 388, h: 162 },
        { label: '388 x 243 — scrolls on small screens', w: 388, h: 243 },
        { label: '440 x 189 — 1080p', w: 440, h: 189 },
        { label: '600 x 279 — GUI Scale 3 or lower', w: 600, h: 279 }
    ];

    const MONITORS = [
        { id: '768p', label: '768p', w: 1366, h: 768 },
        { id: '1080p', label: '1080p', w: 1920, h: 1080 },
        { id: '1440p', label: '1440p', w: 2560, h: 1440 },
        { id: '4k', label: '4K', w: 3840, h: 2160 }
    ];

    function snapHeight(h) {
        const n = Math.max(ROW, Math.round((Number(h) || SAFE_H) / ROW) * ROW);
        return Math.min(954, n);
    }

    function toolOff(cmd, menu) {
        return (isMouse(menu) && OFF_TOOLS[cmd]) || '';
    }

    function isDynamicItem(itemId) {
        const s = String(itemId || '').trim().toLowerCase();
        if (!s) return false;
        if (GS.Items && GS.Items.isDynamic) return !!GS.Items.isDynamic(s);
        return s.includes('%') || s.includes('{') || s.startsWith('slot:') || s.startsWith('ah:');
    }

    function elementOff(e, menu) {
        if (!isMouse(menu) || !e) return '';
        if (OFF_TYPES[e.type]) return OFF_TYPES[e.type];
        return '';
    }

    function badActions(e) {
        if (!e) return [];
        const all = [].concat(e.actions || [], e.onActions || [], e.offActions || []);
        return all.filter(a => OFF_ACTIONS_RE.test(String(a || '').trim()));
    }

    /** True when a text/button/input string changes at runtime in game. */
    function isLiveText(e) {
        if (!e) return false;
        if (e.type === 'input') return true;
        if (e.type !== 'text' && e.type !== 'button') return false;
        if (e.live) return true;
        const s = e.type === 'button' ? String(e.label || '') : String(e.text || '');
        return LIVE_TEXT_RE.test(s);
    }

    function isToggle(e) {
        return !!e && e.type === 'button' && !!(String(e.toggleVar || '').trim() || String(e.togglePapi || '').trim());
    }

    /** True when the element cannot be flattened into the static background picture. */
    function isDynamicElement(e, menu) {
        if (!e) return false;
        if (e.type === 'input' || e.type === 'player_head' || e.type === 'control') return true;
        if (e.type === 'item' && isDynamicItem(e.item)) return true;
        if (isToggle(e)) return true;
        const vis = GS.Model && GS.Model.effectiveVisibility ? GS.Model.effectiveVisibility(menu, e) : (e.visibility || []);
        if (vis && vis.length) return true;
        if (isLiveText(e)) return true;
        return false;
    }

    /** Summary of elements on a page that Java players will not see in Real mouse mode. */
    function incompatibleSummary(menu) {
        const counts = new Map();
        const fakeMouse = { javaMode: 'mouse' };
        (menu && menu.elements || []).forEach(e => {
            if (e.hidden) return;
            const why = elementOff(e, fakeMouse);
            if (!why) return;
            const label = TYPE_LABELS[e.type] || e.type;
            counts.set(label, (counts.get(label) || 0) + 1);
        });
        return Array.from(counts.entries()).map(([label, count]) => `${label} (${count})`);
    }

    /**
     * Screen simulator math: how many GUI pixels fit in the dialog body without scrolling.
     * Auto scale = largest integer s where w/s >= 320 and h/s >= 240.
     */
    function screenMetrics(monitorId, scaleMode) {
        const mon = MONITORS.find(m => m.id === monitorId) || MONITORS[1];
        let s = Number(scaleMode);
        if (!Number.isFinite(s) || s < 1) {
            s = 1;
            while (Math.floor(mon.w / (s + 1)) >= 320 && Math.floor(mon.h / (s + 1)) >= 240) s++;
        }
        const guiW = Math.ceil(mon.w / s);
        const guiH = Math.ceil(mon.h / s);
        // header 33 + footer 33 + text padding 8 = 74 px
        const visibleH = Math.max(ROW, guiH - 66 - 8);
        // scrollbar margin 20 + text padding 8 = 28 px
        const visibleW = Math.max(100, guiW - 28);
        return { monitor: mon, scale: s, auto: !(Number.isFinite(Number(scaleMode)) && Number(scaleMode) >= 1), guiW, guiH, visibleW, visibleH };
    }

    /** Scales a menu proportionally to targetWidth (default 388) and snaps height to a multiple of 9. */
    function fitMenuToWidth(menu, targetWidth) {
        if (!menu || !menu.width) return false;
        const tw = Math.max(36, Math.round(targetWidth || SAFE_W));
        const k = tw / menu.width;
        menu.width = tw;
        menu.height = snapHeight(Math.round(menu.height * k));
        (menu.elements || []).forEach(e => {
            e.x = Math.round(e.x * k);
            e.y = Math.round(e.y * k);
            e.w = Math.max(1, Math.round(e.w * k));
            e.h = Math.max(1, Math.round(e.h * k));
            if (e.type === 'button' || e.type === 'input' || e.type === 'control') {
                e.y = Math.round(e.y / ROW) * ROW;
                e.h = Math.max(ROW, Math.round(e.h / ROW) * ROW);
            }
            if (e.type === 'text' && e.scale) e.scale = Math.max(0.5, Math.round(e.scale * k * 100) / 100);
            if (e.type === 'button' && e.labelScale) e.labelScale = Math.max(0.5, Math.round(e.labelScale * k * 100) / 100);
        });
        return true;
    }

    GS.Mouse = {
        ROW, SAFE_W, SAFE_H,
        PRESETS, MONITORS,
        OFF_TOOLS, OFF_TYPES,
        isMouse, snapHeight, toolOff, elementOff,
        isDynamicItem, badActions, isLiveText, isToggle, isDynamicElement,
        incompatibleSummary, screenMetrics, fitMenuToWidth
    };
})();
