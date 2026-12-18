/* ========================================
   GUI Studio — data model, undo and backend
   A GUI project is separate from HUD projects: it has its own file format
   (kind "kaizer-gui"), its own folder (%APPDATA%\...\gui_projects) and its
   own Rust commands (gui_*). Nothing here touches the HUD editor's App.
   ======================================== */
(function () {
    'use strict';

    const GS = window.GS = window.GS || {};

    const ID_RE = /^[a-z0-9_]{1,32}$/;
    // new pages: 640 × 360 (the size the user works at)
    const DEFAULT_W = 640;
    const DEFAULT_H = 360;
    const MAX_SIDE = 960;

    function uid(prefix) {
        return (prefix || 'e') + Math.random().toString(36).slice(2, 8) + Date.now().toString(36).slice(-3);
    }

    const TYPES = ['image', 'button', 'text', 'player_head', 'player_model', 'item', 'custom_model', 'input', 'control', 'roulette', 'scroll_area', 'map'];
    const isPlayer = (e) => !!e && (e.type === 'player_head' || e.type === 'player_model');
    /** [a, b] numbers, or null (= worked out from the size) */
    function pair(v) {
        if (!Array.isArray(v) || v.length < 2) return null;
        const a = Number(v[0]), b = Number(v[1]);
        return Number.isFinite(a) && Number.isFinite(b) ? [a, b] : null;
    }
    /** true when the head / model shows the player who opened the menu (Bedrock can only draw that one) */
    function showsViewer(e) {
        const s = String(e.player == null ? '%player_name%' : e.player).trim().toLowerCase();
        return s === '' || s === '%player_name%' || s === '%player%';
    }
    /**
     * Bedrock paper doll box of a head (like the HUD: doll 75×205 at 1, 18 inside a 35×31 clip),
     * scaled to the element; a model shows the whole doll in its box.
     */
    /**
     * Bedrock paper doll box. The renderer draws the player at about 3/4 of its height, feet on the
     * bottom (measured in game, camera tilt −10°): the box is made taller by 1/0.75 and moved up (plus 5.5%) so the
     * player fills the element like the picture in GUI Studio, feet on its bottom edge.
     */
    const DOLL_FILL = 0.75;
    const DOLL_LIFT = 0.055;   // the feet still came out ~5% of the height below the box (camera tilt): lift that much
    function dollBox(e) {
        const r1 = (v) => Math.round(v * 10) / 10;
        if (e.type === 'player_model') {
            const h = e.h / DOLL_FILL;
            return { size: e.dollSize || [r1(e.w / DOLL_FILL), r1(h)], offset: e.dollOffset || [0, r1(-(h - e.h) / 2 - e.h * DOLL_LIFT)] };
        }
        const k = Math.min(e.w / 35, e.h / 31);
        return { size: e.dollSize || [r1(75 * k), r1(205 * k)], offset: e.dollOffset || [r1(1 * k), r1(18 * k)] };
    }

    function clamp(v, lo, hi) { return Math.max(lo, Math.min(hi, v)); }
    function int(v, def) { if (v === null || v === undefined || v === '') return def; const n = Math.round(Number(v)); return Number.isFinite(n) ? n : def; }
    function num(v, def) { if (v === null || v === undefined || v === '') return def; const n = Number(v); return Number.isFinite(n) ? n : def; }

    /** a-z 0-9 _ only, from any text */
    function slug(s, fallback) {
        const out = String(s || '').toLowerCase().replace(/[^a-z0-9_]+/g, '_').replace(/^_+|_+$/g, '').slice(0, 32);
        return out || fallback || 'menu';
    }

    /** { name: value } with usable names only */
    function cleanVars(v) {
        const out = {};
        if (v && typeof v === 'object' && !Array.isArray(v)) {
            Object.entries(v).forEach(([k, x]) => { if (/^[A-Za-z0-9_.-]{1,48}$/.test(k)) out[k] = String(x == null ? '' : x); });
        }
        return out;
    }

    function newMenu(id, title) {
        return {
            id: id || 'main',
            title: title || 'Main Menu',
            command: '',
            width: DEFAULT_W,
            height: DEFAULT_H,
            refreshTicks: 20,
            openSound: '',
            // Java: size the menu to (almost) the whole screen and dim everything around it
            fullscreen: true,
            // Java display mode: 'hologram' (default) or 'mouse' (Minecraft Dialog window, 1.21.6+)
            javaMode: 'hologram',
            mouseClose: 'Close',
            // starting values of the page's own {variables}
            vars: {},
            mouseTitle: false,
            backdrop: '#000000',
            backdropAlpha: 0.6,
            bedrockBackdrop: false,
            prevPage: '',
            nextPage: '',
            // opening + cascade animation (GS.Motion presets)
            motion: GS.Motion.defaults(),
            elements: []
        };
    }

    function newProject() {
        return {
            kind: 'kaizer-gui',
            version: 1,
            namespace: 'kaizerui',
            menus: [newMenu('main', 'Main Menu')],
            images: {},
            cursor: { image: null, height: 12, hotX: 0, hotY: 0 },
            settings: {
                cameraLock: true,
                distance: 1.2,
                fill: 0.85,
                sensitivity: 1.0,
                clickSound: 'minecraft:ui.button.click',
                hoverSound: 'minecraft:block.note_block.hat',
                exitOnSneak: true,
                // where the Java resource pack goes: itemsadder | nexo | oraxen | craftengine | zip
                packHost: 'itemsadder',
                // hide Minecraft's yellow warning button [!] in dialog windows (affects all dialogs on the server)
                mouseHideWarning: true,
                // Bedrock Dynamic HUD hover tooltip frame style: kaizer_slate | amethyst_dark | emerald_dark | crimson_dark | frosted_slate | custom
                bedrockTooltipStyle: 'kaizer_slate',
                bedrockTooltipImage: '',
                bedrockTooltipSlice: 4
            },
            packUuids: null,
            packVersion: 0,
            // Live Sync: which project published which menu files on a server (renamed / removed pages)
            liveId: newLiveId()
        };
    }

    function newLiveId() {
        return (window.crypto && crypto.randomUUID) ? crypto.randomUUID() : 'p' + Date.now().toString(36) + Math.random().toString(36).slice(2, 10);
    }

    function newElement(type, menu) {
        const base = { id: uid(type[0]), type, name: '', x: 0, y: 0, w: 32, h: 16, hidden: false, locked: false, scrollGroup: '', visibility: [], motion: GS.Motion.elementDefaults(type) };
        if (type === 'image') {
            // frames: more pictures after `image` that play as an animation, fps frames a second
            Object.assign(base, { w: 64, h: 64, image: null, frames: [], fps: 8 });
        } else if (type === 'button') {
            Object.assign(base, {
                w: 80, h: 20, image: null, hoverImage: null, frames: [], fps: 8,
                label: 'Button', labelColor: '#ffffff', labelScale: 1, labelShadow: true, live: false,
                actions: ['message:&aYou clicked a button!'],
                closeOnClick: false, hoverSound: '', tooltip: '',
                toggleVar: '', togglePapi: '', toggleOnValue: '', toggleDefault: true,
                offImage: null, offHoverImage: null, onActions: [], offActions: []
            });
        } else if (type === 'text') {
            Object.assign(base, { w: 120, h: 12, text: 'Hello %player_name%', color: '#ffffff', scale: 1, shadow: true, align: 'center', live: false });
        } else if (type === 'player_head' || type === 'player_model') {
            // same idea as the HUD's Player Head: Bedrock = the game's paper doll (only the player
            // looking at the menu), Java = KaizerUI draws the skin. player = whose skin (PAPI ok).
            const head = type === 'player_head';
            Object.assign(base, { w: 32, h: head ? 32 : 64, player: '%player_name%', hat: true, dollSize: null, dollOffset: null, tooltip: '' });
            // model on Java: a real 3D player (Mannequin, 1.21.9+) wearing the player's armour,
            // turning as set; flat = the skin drawn as pixels like the head
            if (!head) Object.assign(base, { java3d: true, outfit: 'own', pose: 'standing', turn: 'none', angle: 20, spinSpeed: 45, bedrockRenderer: 'auto' });
        } else if (type === 'item') {
            // a Minecraft item: Java = the real item (ItemDisplay), Bedrock = the game's texture
            Object.assign(base, { w: 24, h: 24, item: 'minecraft:diamond_sword', glint: false, look: 'flat', spin: false, bedrockTexture: '', tooltip: '' });
        } else if (type === 'custom_model') {
            // a 3D animated model from ModelEngine 4 / BetterModel on Java, auto-rendered icon on Bedrock
            Object.assign(base, {
                w: 48, h: 64, modelId: 'meg:dragon', animation: 'idle',
                scale3d: 1, angle: 20, spin: false, spinSpeed: 45,
                hitboxW: 1, hitboxH: 2, bedrockTexture: '', tooltip: ''
            });
        } else if (type === 'input') {
            // interactive input box: Java = chat prompt + hologram refresh, Bedrock = Cumulus CustomForm
            Object.assign(base, {
                w: 96, h: 20, varName: 'qty', inputType: 'number', defaultValue: '1',
                min: 1, max: 64, step: 1, prefix: 'Qty: ', suffix: '',
                promptTitle: 'Enter amount', placeholder: 'Type value...',
                textColor: '#ffffff', bgColor: '#161b26', borderColor: '#52a0f0',
                scale: 1, shadow: true, align: 'center', actions: [], tooltip: ''
            });
        } else if (type === 'control') {
            // inline stateful control (slider, stepper, segmented, dropdown, switch, checkbox)
            const defs = GS.Controls && GS.Controls.defaultsFor ? GS.Controls.defaultsFor('slider') : {
                w: 136, h: 18, controlKind: 'slider', varName: 'density', defaultValue: '70',
                min: 0, max: 100, step: 10, unit: '%', showArrows: true, showValue: true,
                choices: ['Low', 'Med', 'High'], onLabel: 'On', offLabel: 'Off',
                accentColor: '#58a6ff', bgColor: '#1b2434', textColor: '#eef4ff', borderColor: '#3b4f73',
                actions: [], tooltip: ''
            };
            Object.assign(base, defs);
        } else if (type === 'roulette') {
            // CS:GO crate roller with weighted rewards and selectable spin animations
            Object.assign(base, {
                w: 260, h: 56, slotSize: 44, slotGap: 6, durationSec: 4.2, spinStyle: 'csgo',
                reels: 3, cardCount: 5, winChance: 100,
                bgColor: '#0d111a', borderColor: '#e5a43a', pointerColor: '#ff4d4f',
                tickSound: 'minecraft:block.note_block.hat;0.7;1.4',
                winSound: 'minecraft:entity.player.levelup;1.0;1.1',
                loseSound: 'minecraft:entity.villager.no;1.0;0.82',
                loseMessage: '&c&lMISS! &7No match this time — try again!',
                tooltip: '',
                rewards: [
                    { id: 'r1', name: 'Iron Ingot', item: 'minecraft:iron_ingot', color: '#9ca3af', weight: 45, actions: ['console:give %player_name% iron_ingot 16', 'message:&7You won &fIron Ingot x16&7!'] },
                    { id: 'r2', name: 'Golden Apple', item: 'minecraft:golden_apple', color: '#22c55e', weight: 28, actions: ['console:give %player_name% golden_apple 4', 'message:&aYou won &eGolden Apple x4&a!'] },
                    { id: 'r3', name: 'Diamond Sword', item: 'minecraft:diamond_sword', color: '#3b82f6', weight: 15, actions: ['console:give %player_name% diamond_sword 1', 'message:&bYou won &bDiamond Sword&b!'] },
                    { id: 'r4', name: 'Undying Totem', item: 'minecraft:totem_of_undying', color: '#a855f7', weight: 8, actions: ['console:give %player_name% totem_of_undying 1', 'message:&dYou won &dTotem of Undying&d!'] },
                    { id: 'r5', name: 'Netherite Blade', item: 'minecraft:netherite_sword', color: '#f59e0b', weight: 4, actions: ['console:give %player_name% netherite_sword 1', 'message:&6&lLEGENDARY! &eYou won Netherite Blade!'] }
                ]
            });
        } else if (type === 'map') {
            // a live map of the area (KaizerCore draws it when the menu opens): Bedrock form; Java later
            Object.assign(base, {
                w: 128, h: 128, mapMode: 'area', mapViewCells: 24, mapCenter: 'player', mapWorld: '', mapX: 0, mapZ: 0, mapBlocksPerCell: 2,
                mapShape: 'square', mapBgColor: '#000000', mapBgAlpha: 0.45, mapBorder: true, mapBorderColor: '#d9d9d9', mapJavaTiles: 1, tooltip: ''
            });
        } else if (type === 'scroll_area') {
            // Scrollable / 2D Pannable viewport container inside a menu
            Object.assign(base, {
                w: 360, h: 200, scrollMode: 'pan2d', contentW: 720, contentH: 480,
                stepPx: 28, bgColor: '#0e131f', borderColor: '#3a8ee6', showScrollbar: true, tooltip: ''
            });
        }
        if (menu) {
            base.x = Math.max(0, Math.round((menu.width - base.w) / 2));
            base.y = Math.max(0, Math.round((menu.height - base.h) / 2));
            base.name = defaultName(type, menu);
        }
        return base;
    }

    function defaultName(type, menu) {
        const label = { image: 'Image', button: 'Button', text: 'Text', player_head: 'Player Head', player_model: 'Player Model', item: 'Item', custom_model: '3D Model', input: 'Input', control: 'Control', roulette: 'Crate Roulette', scroll_area: 'Scroll / Map Area', map: 'Map' }[type] || 'Element';
        let n = 1;
        const names = new Set(menu.elements.map(e => e.name));
        while (names.has(`${label} ${n}`)) n++;
        return `${label} ${n}`;
    }

    /** Fills missing fields of a loaded project so older files keep working */
    function normalize(p) {
        const d = newProject();
        p = p && typeof p === 'object' ? p : {};
        const out = Object.assign(d, p);
        out.kind = 'kaizer-gui';
        out.liveId = typeof out.liveId === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(out.liveId) ? out.liveId : newLiveId();
        out.namespace = slug(out.namespace, 'kaizerui');
        out.images = out.images && typeof out.images === 'object' ? out.images : {};
        out.cursor = Object.assign(newProject().cursor, out.cursor || {});
        out.settings = Object.assign(newProject().settings, out.settings || {});
        out.settings.mouseHideWarning = out.settings.mouseHideWarning !== false;
        out.settings.bedrockTooltipStyle = String(out.settings.bedrockTooltipStyle || 'kaizer_slate');
        out.settings.bedrockTooltipImage = String(out.settings.bedrockTooltipImage || '');
        out.settings.bedrockTooltipSlice = clamp(int(out.settings.bedrockTooltipSlice, 4), 2, 16);
        if (!Array.isArray(out.menus) || !out.menus.length) out.menus = [newMenu()];
        out.menus = out.menus.map(m => {
            const mm = Object.assign(newMenu(), m);
            mm.id = slug(mm.id, 'menu');
            mm.javaMode = mm.javaMode === 'mouse' ? 'mouse' : 'hologram';
            mm.vars = cleanVars(mm.vars);
            mm.mouseClose = String(mm.mouseClose == null || mm.mouseClose === '' ? 'Close' : mm.mouseClose);
            mm.mouseTitle = !!mm.mouseTitle;
            mm.width = clamp(int(mm.width, DEFAULT_W), 16, MAX_SIDE);
            mm.height = clamp(int(mm.height, DEFAULT_H), 16, MAX_SIDE);
            mm.prevPage = String(mm.prevPage || '');
            mm.nextPage = String(mm.nextPage || '');
            mm.motion = Object.assign(GS.Motion.defaults(), mm.motion || {});
            mm.elements = (Array.isArray(mm.elements) ? mm.elements : []).filter(e => e && TYPES.includes(e.type))
                .map(e => {
                    const ee = Object.assign(newElement(e.type), e);
                    ee.id = ee.id || uid(e.type[0]);
                    if (ee.type === 'button') {
                        if (!Array.isArray(ee.actions)) ee.actions = [];
                        ee.live = !!ee.live;
                        ee.toggleVar = String(ee.toggleVar || '').trim();
                        ee.togglePapi = String(ee.togglePapi || '').trim();
                        ee.toggleOnValue = String(ee.toggleOnValue || '').trim();
                        ee.toggleDefault = ee.toggleDefault !== false;
                        ee.offImage = ee.offImage || null;
                        ee.offHoverImage = ee.offHoverImage || null;
                        if (!Array.isArray(ee.onActions)) ee.onActions = [];
                        if (!Array.isArray(ee.offActions)) ee.offActions = [];
                    }
                    ee.visibility = normVisibility(ee.visibility);
                    ee.group = String(ee.group || '');
                    if (['button', 'item', 'player_head', 'player_model', 'custom_model', 'input', 'control', 'roulette', 'scroll_area'].includes(ee.type)) {
                        ee.tooltip = String(ee.tooltip || '');
                    }
                    ee.scrollGroup = ee.type === 'scroll_area' ? '' : String(ee.scrollGroup || '');
                    ee.locked = !!ee.locked;
                    ee.motion = Object.assign(GS.Motion.elementDefaults(ee.type), e.motion || {});
                    if (isPlayer(ee)) {
                        ee.player = String(ee.player == null ? '%player_name%' : ee.player);
                        ee.hat = ee.hat !== false;
                        ee.dollSize = pair(ee.dollSize);
                        ee.dollOffset = pair(ee.dollOffset);
                        if (ee.type === 'player_model') {
                            ee.java3d = ee.java3d !== false;
                            ee.outfit = ['own', 'none'].includes(ee.outfit) ? ee.outfit : 'own';
                            ee.pose = ['standing', 'crouching'].includes(ee.pose) ? ee.pose : 'standing';
                            ee.turn = ['none', 'spin', 'cursor', 'mouse', 'drag'].includes(ee.turn) ? ee.turn : 'none';
                            ee.angle = num(ee.angle, 0);
                            ee.spinSpeed = clamp(num(ee.spinSpeed, 45), 1, 720);
                            ee.bedrockRenderer = ['auto', 'live', 'doll'].includes(ee.bedrockRenderer) ? ee.bedrockRenderer : 'auto';
                        }
                    } else if (ee.type === 'item') {
                        ee.item = String(ee.item || '');
                        ee.glint = !!ee.glint;
                        ee.look = ee.look === '3d' ? '3d' : 'flat';
                        ee.spin = !!ee.spin;
                        ee.bedrockTexture = String(ee.bedrockTexture || '');
                    } else if (ee.type === 'custom_model') {
                        ee.modelId = String(ee.modelId || '');
                        ee.animation = String(ee.animation || 'idle');
                        ee.scale3d = clamp(num(ee.scale3d, 1), 0.1, 10);
                        ee.angle = num(ee.angle, 20);
                        ee.spin = !!ee.spin;
                        ee.spinSpeed = clamp(num(ee.spinSpeed, 45), 1, 720);
                        ee.hitboxW = clamp(num(ee.hitboxW, 1), 0.2, 8);
                        ee.hitboxH = clamp(num(ee.hitboxH, 2), 0.2, 8);
                        ee.bedrockTexture = String(ee.bedrockTexture || '');
                    } else if (ee.type === 'input') {
                        ee.varName = String(ee.varName || 'qty').trim();
                        ee.inputType = ['number', 'text', 'slider'].includes(ee.inputType) ? ee.inputType : 'number';
                        ee.defaultValue = String(ee.defaultValue == null ? '1' : ee.defaultValue);
                        ee.min = num(ee.min, 1);
                        ee.max = num(ee.max, 64);
                        ee.step = Math.max(0.01, num(ee.step, 1));
                        ee.prefix = String(ee.prefix == null ? '' : ee.prefix);
                        ee.suffix = String(ee.suffix == null ? '' : ee.suffix);
                        ee.promptTitle = String(ee.promptTitle || 'Enter value');
                        ee.placeholder = String(ee.placeholder || 'Type value...');
                        ee.textColor = String(ee.textColor || '#ffffff');
                        ee.bgColor = String(ee.bgColor || '#161b26');
                        ee.borderColor = String(ee.borderColor || '#52a0f0');
                        ee.scale = Math.max(0.25, num(ee.scale, 1));
                        ee.shadow = ee.shadow !== false;
                        ee.align = ['left', 'center', 'right'].includes(ee.align) ? ee.align : 'center';
                        ee.actions = Array.isArray(ee.actions) ? ee.actions.filter(Boolean) : [];
                    } else if (ee.type === 'control') {
                        const kinds = ['slider', 'stepper', 'segmented', 'dropdown', 'switch', 'checkbox', 'picture'];
                        // controls made before these existed keep working as they did
                        ee.skin = e && e.skin === 'pixel' ? 'pixel' : 'smooth';
                        ee.remember = !!(e && e.remember);
                        ee.applyOnJoin = ee.remember && !!(e && e.applyOnJoin);
                        ee.onActions = Array.isArray(ee.onActions) ? ee.onActions.filter(Boolean) : [];
                        ee.offActions = Array.isArray(ee.offActions) ? ee.offActions.filter(Boolean) : [];
                        ee.controlKind = kinds.includes(ee.controlKind) ? ee.controlKind : 'slider';
                        ee.varName = String(ee.varName || 'setting').trim() || 'setting';
                        ee.defaultValue = String(ee.defaultValue == null ? '' : ee.defaultValue);
                        ee.min = num(ee.min, 0);
                        ee.max = num(ee.max, 100);
                        ee.step = Math.max(0.01, num(ee.step, 1));
                        ee.unit = (ee.controlKind === 'slider' || ee.controlKind === 'stepper')
                            ? String(e && e.unit != null ? e.unit : (ee.controlKind === 'slider' ? '%' : ''))
                            : '';
                        ee.showArrows = ee.showArrows !== false;
                        ee.showValue = ee.showValue !== false;
                        const rawChoices = Array.isArray(ee.choices) ? ee.choices : String(ee.choices || '').split(/\r?\n/);
                        ee.choices = rawChoices.map(x => String(x == null ? '' : x).trim()).filter(Boolean);
                        if (!ee.choices.length) ee.choices = ['Low', 'Med', 'High'];
                        ee.onLabel = String(ee.onLabel == null ? 'On' : ee.onLabel);
                        ee.offLabel = String(ee.offLabel == null ? 'Off' : ee.offLabel);
                        ee.accentColor = String(ee.accentColor || '#58a6ff');
                        ee.bgColor = String(ee.bgColor || '#1b2434');
                        ee.textColor = String(ee.textColor || '#eef4ff');
                        ee.borderColor = String(ee.borderColor || '#3b4f73');
                        ee.actions = Array.isArray(ee.actions) ? ee.actions.filter(Boolean) : [];
                    } else if (ee.type === 'map') {
                        ee.mapMode = ee.mapMode === 'world' ? 'world' : 'area';
                        ee.mapViewCells = 24;   // Bedrock big map: 24 x 24 only (bigger ones froze the form in game)
                        ee.mapCenter = ee.mapCenter === 'point' ? 'point' : 'player';
                        ee.mapWorld = String(ee.mapWorld || '').trim();
                        ee.mapX = int(ee.mapX, 0);
                        ee.mapZ = int(ee.mapZ, 0);
                        ee.mapBlocksPerCell = [1, 2, 4, 8, 16].includes(int(ee.mapBlocksPerCell, 2)) ? int(ee.mapBlocksPerCell, 2) : 2;
                        ee.mapShape = ee.mapShape === 'circle' ? 'circle' : 'square';
                        ee.mapBgColor = String(ee.mapBgColor || '#000000');
                        ee.mapBgAlpha = clamp(num(ee.mapBgAlpha, 0.45), 0, 1);
                        ee.mapBorder = ee.mapBorder !== false;
                        ee.mapBorderColor = String(ee.mapBorderColor || '#d9d9d9');
                        ee.mapJavaTiles = clamp(int(ee.mapJavaTiles, 1), 1, 4);
                    } else if (ee.type === 'roulette') {
                        ee.slotSize = clamp(int(ee.slotSize, 44), 16, 128);
                        ee.slotGap = clamp(int(ee.slotGap, 6), 0, 32);
                        ee.durationSec = clamp(num(ee.durationSec, 4.2), 1, 60);
                        ee.spinStyle = ['csgo', 'tease', 'slot_v', 'flash', 'flip'].includes(ee.spinStyle) ? ee.spinStyle : 'csgo';
                        ee.reels = clamp(int(ee.reels, 3), 1, 5);
                        ee.cardCount = clamp(int(ee.cardCount, 5), 3, 9);
                        const defWinChance = (ee.spinStyle === 'slot_v' && ee.reels >= 2) ? 65 : 100;
                        ee.winChance = clamp(num(e && e.winChance != null ? e.winChance : defWinChance, defWinChance), 1, 100);
                        ee.bgColor = String(ee.bgColor || '#0d111a');
                        ee.borderColor = String(ee.borderColor || '#e5a43a');
                        ee.pointerColor = String(ee.pointerColor || '#ff4d4f');
                        ee.tickSound = String(ee.tickSound || 'minecraft:block.note_block.hat;0.7;1.4');
                        ee.winSound = String(ee.winSound || 'minecraft:entity.player.levelup;1.0;1.1');
                        ee.loseSound = String(ee.loseSound || 'minecraft:entity.villager.no;1.0;0.82');
                        ee.loseMessage = String(ee.loseMessage != null ? ee.loseMessage : '&c&lMISS! &7No match this time — try again!');
                        const defRewards = newElement('roulette').rewards;
                        const srcR = Array.isArray(ee.rewards) && ee.rewards.length ? ee.rewards : defRewards;
                        ee.rewards = srcR.map((r, idx) => ({
                            id: String((r && r.id) || ('r' + (idx + 1))),
                            name: String((r && r.name) || 'Reward'),
                            item: String((r && r.item) || 'minecraft:diamond'),
                            color: String((r && r.color) || '#3b82f6'),
                            weight: Math.max(0.01, num(r && r.weight, 10)),
                            actions: Array.isArray(r && r.actions) ? r.actions.filter(Boolean).map(String) : []
                        }));
                    } else if (ee.type === 'scroll_area') {
                        ee.scrollMode = ['vertical', 'horizontal', 'pan2d'].includes(ee.scrollMode) ? ee.scrollMode : 'pan2d';
                        ee.w = Math.max(16, int(ee.w, 360));
                        ee.h = Math.max(16, int(ee.h, 200));
                        ee.contentW = Math.max(ee.w, int(ee.contentW, Math.max(ee.w, 720)));
                        ee.contentH = Math.max(ee.h, int(ee.contentH, Math.max(ee.h, 480)));
                        ee.stepPx = clamp(int(ee.stepPx, 28), 4, 200);
                        ee.bgColor = String(ee.bgColor || '#0e131f');
                        ee.borderColor = String(ee.borderColor || '#3a8ee6');
                        ee.showScrollbar = ee.showScrollbar !== false;
                    } else if (ee.type === 'text') {
                        ee.live = !!ee.live;
                    } else {
                        ee.detail = [1, 2, 4, 8].includes(Number(ee.detail)) ? Number(ee.detail) : 1;
                        ee.frames = Array.isArray(ee.frames) ? ee.frames.filter(Boolean) : [];
                        ee.fps = clamp(num(ee.fps, 8), 1, 20);
                    }
                    return ee;
                });
            mm.groups = (Array.isArray(mm.groups) ? mm.groups : [])
                .filter(g => g && typeof g === 'object' && typeof g.id === 'string' && g.id)
                .map(g => ({ id: g.id, name: String(g.name || 'Group'), collapsed: !!g.collapsed, visibility: normVisibility(g.visibility), repeat: normRepeat(g.repeat), component: typeof g.component === 'string' ? g.component : '' }));
            pruneGroups(mm);
            return mm;
        });
        return out;
    }

    /* ───────────── components: a group used on many pages, edited once ─────────────
       project.components = [{ id, name, origin: {x, y}, members: [{ cid, rx, ry, data }] }]
       A group with `component` is one use of it; its members carry `cid`. After an edit, the use that no longer
       matches the stored members becomes the new design and every other use is rebuilt from it, each keeping
       its own position (and its own hidden / locked state and group conditions). */
    const COMP_SKIP = ['id', 'group', 'x', 'y', 'hidden', 'locked', 'cid'];

    function componentUses(project, compId) {
        const out = [];
        (project.menus || []).forEach(m => (m.groups || []).forEach(g => {
            if (g.component === compId) out.push({ menu: m, group: g, members: m.elements.filter(e => e.group === g.id) });
        }));
        return out;
    }

    function useSnapshot(use) {
        const els = use.members;
        if (!els.length) return null;
        const ox = Math.min(...els.map(e => e.x)), oy = Math.min(...els.map(e => e.y));
        return els.map(e => {
            const data = {};
            Object.keys(e).forEach(k => { if (!COMP_SKIP.includes(k)) data[k] = e[k]; });
            return { cid: e.cid || e.id, rx: e.x - ox, ry: e.y - oy, data: JSON.parse(JSON.stringify(data)) };
        });
    }

    /** Brings every use in line with the one just edited (the first that differs, the open page first) */
    function syncComponents(project, preferMenu) {
        const comps = Array.isArray(project.components) ? project.components : [];
        comps.forEach(comp => {
            const uses = componentUses(project, comp.id).filter(u => u.members.length);
            if (!uses.length) return;
            const want = JSON.stringify(comp.members || []);
            uses.sort((a, b) => (b.menu === preferMenu) - (a.menu === preferMenu));
            const edited = uses.find(u => JSON.stringify(useSnapshot(u)) !== want);
            if (!edited) return;
            comp.members = useSnapshot(edited);
            const target = JSON.stringify(comp.members);
            uses.forEach(u => {
                if (u === edited || JSON.stringify(useSnapshot(u)) === target) return;
                const els = u.members;
                const ox = Math.min(...els.map(e => e.x)), oy = Math.min(...els.map(e => e.y));
                const byCid = new Map(els.map(e => [e.cid || e.id, e]));
                const keep = new Set();
                let at = Math.max(...els.map(e => u.menu.elements.indexOf(e)));
                comp.members.forEach(mb => {
                    let e = byCid.get(mb.cid);
                    const fresh = JSON.parse(JSON.stringify(mb.data));
                    if (e) {
                        Object.keys(e).forEach(k => { if (!COMP_SKIP.includes(k)) delete e[k]; });
                        Object.assign(e, fresh, { x: ox + mb.rx, y: oy + mb.ry });
                    } else {
                        e = Object.assign(fresh, { id: uid((fresh.type || 'e')[0]), group: u.group.id, cid: mb.cid, x: ox + mb.rx, y: oy + mb.ry, hidden: false, locked: false });
                        u.menu.elements.splice(++at, 0, e);
                    }
                    keep.add(e);
                });
                u.menu.elements = u.menu.elements.filter(e => e.group !== u.group.id || keep.has(e));
            });
        });
    }

    /** The group becomes a component (its first use) */
    function makeComponent(project, menu, group) {
        project.components = Array.isArray(project.components) ? project.components : [];
        const members = menu.elements.filter(e => e.group === group.id);
        members.forEach(e => { e.cid = e.cid || e.id; });
        const comp = { id: uid('c'), name: group.name, origin: { x: Math.min(...members.map(e => e.x)), y: Math.min(...members.map(e => e.y)) }, members: [] };
        comp.members = useSnapshot({ menu, group, members });
        project.components.push(comp);
        group.component = comp.id;
        return comp;
    }

    /** A new use of the component on a page, where the component was made */
    function insertComponent(project, menu, compId) {
        const comp = (project.components || []).find(c => c.id === compId);
        if (!comp) return null;
        menu.groups = menu.groups || [];
        const g = { id: uid('g'), name: comp.name, collapsed: false, visibility: [], repeat: normRepeat(null), component: comp.id };
        menu.groups.push(g);
        const ox = clamp(comp.origin ? comp.origin.x : 0, 0, Math.max(0, menu.width - 8));
        const oy = clamp(comp.origin ? comp.origin.y : 0, 0, Math.max(0, menu.height - 8));
        const made = comp.members.map(mb => Object.assign(JSON.parse(JSON.stringify(mb.data)), {
            id: uid((mb.data.type || 'e')[0]), group: g.id, cid: mb.cid, x: ox + mb.rx, y: oy + mb.ry, hidden: false, locked: false
        }));
        menu.elements.push(...made);
        return { group: g, elements: made };
    }

    /* ───────────── repeater: a group drawn N times, {i} = copy number ───────────── */
    function normRepeat(r) {
        r = r && typeof r === 'object' ? r : {};
        return {
            count: clamp(int(r.count, 1), 1, 100),
            cols: clamp(int(r.cols, 1), 1, 100),
            dx: clamp(int(r.dx, 0), -2000, 2000),
            dy: clamp(int(r.dy, 0), -2000, 2000),
            start: clamp(int(r.start, 1), -100000, 100000)
        };
    }

    /** {i} = start + k, {i0} = k (0-based) in every text of the element */
    function fillIndex(e, i, i0) {
        const json = JSON.stringify(e);
        if (!json.includes('{i')) return e;
        return JSON.parse(json.replace(/\{i\}/g, String(i)).replace(/\{i0\}/g, String(i0)));
    }

    /**
     * The page's elements with every repeated group laid out: the first copy keeps the members' ids, the others
     * get "<id>_r<n>" and _copyOf = the original id (Studio draws them faded, the export writes them as elements).
     */
    function expandRepeats(menu) {
        const groups = (menu.groups || []).filter(g => g.repeat && (g.repeat.count > 1 || g.repeat.start !== 1));
        const els = menu.elements || [];
        if (!groups.length) return els;
        const byGroup = new Map(groups.map(g => [g.id, g]));
        const out = [];
        const emitted = new Set();
        els.forEach(e => {
            const g = e.group && byGroup.get(e.group);
            if (!g) { out.push(e); return; }
            if (emitted.has(g.id)) return;
            emitted.add(g.id);
            const members = els.filter(x => x.group === g.id);
            const r = normRepeat(g.repeat);
            for (let k = 0; k < r.count; k++) {
                const col = k % r.cols, row = Math.floor(k / r.cols);
                members.forEach(mbr => {
                    const c = fillIndex(mbr, r.start + k, k);
                    if (k === 0) { out.push(c === mbr ? mbr : Object.assign(c, { _orig: mbr, _i: r.start, _i0: 0 })); return; }
                    out.push(Object.assign(c, { id: `${mbr.id}_r${k + 1}`, x: mbr.x + col * r.dx, y: mbr.y + row * r.dy, _copyOf: mbr.id, _i: r.start + k, _i0: k }));
                });
            }
        });
        return out;
    }

    function normVisibility(list) {
        return (Array.isArray(list) ? list : [])
            .filter(c => c && typeof c === 'object')
            .map(c => ({
                papi: String(c.papi || ''),
                op: String(c.op || '=='),
                value: String(c.value == null ? '' : c.value),
                invert: !!c.invert
            }));
    }

    /* ───────────── groups ─────────────
       A group gathers elements of one page (Layers panel) and holds PAPI visibility conditions for all of
       them. Exported, every member gets the group's conditions in front of its own (all must pass), so the
       plugin and Bedrock need nothing new. */
    function groupOf(menu, e) {
        if (!menu || !e || !e.group || !Array.isArray(menu.groups)) return null;
        return menu.groups.find(g => g.id === e.group) || null;
    }

    /** The group's conditions + the element's own (the same array when the group adds none) */
    function effectiveVisibility(menu, e) {
        const g = groupOf(menu, e);
        const own = Array.isArray(e.visibility) ? e.visibility : [];
        if (!g || !Array.isArray(g.visibility) || !g.visibility.length) return own;
        return g.visibility.concat(own);
    }

    /** MCP gui_group: create / update / ungroup / list on one menu (same code as mcp-server/studio_bridge.mjs) */
    function groupOp(menu, args) {
    const els = menu.elements;
    menu.groups = Array.isArray(menu.groups) ? menu.groups : [];
    const elById = (id) => {
      const e = els.find((x) => x.id === id);
      if (!e) throw new Error(`Element not found: ${id}`);
      return e;
    };
    const findGroup = (id) => {
      const g = menu.groups.find((x) => x.id === id) || menu.groups.find((x) => x.name === id);
      if (!g) throw new Error(`Group not found: ${id} (use action "list")`);
      return g;
    };
    const normVis = (list) => (Array.isArray(list) ? list : [])
      .filter((c) => c && typeof c === 'object')
      .map((c) => ({ papi: String(c.papi || ''), op: String(c.op || '=='), value: String(c.value == null ? '' : c.value), invert: !!c.invert }));
    const prune = () => {
      const ids = new Set(menu.groups.map((g) => g.id));
      menu.elements.forEach((e) => { if (e.group && !ids.has(e.group)) e.group = ''; });
      const used = new Set(menu.elements.map((e) => e.group).filter(Boolean));
      menu.groups = menu.groups.filter((g) => used.has(g.id));
    };
    const info = (g) => ({ group_id: g.id, name: g.name, visibility: g.visibility, repeat: g.repeat || null, element_ids: menu.elements.filter((e) => e.group === g.id).map((e) => e.id) });
    const action = args.action || 'create';
    if (action === 'list') return { menu_id: menu.id, groups: menu.groups.map(info) };
    if (action === 'create') {
      const ids = Array.isArray(args.element_ids) ? args.element_ids : [];
      if (!ids.length) throw new Error('element_ids is required to create a group');
      const members = ids.map(elById);
      const used = new Set(menu.groups.map((g) => g.name));
      let n = menu.groups.length + 1;
      while (used.has('Group ' + n)) n++;
      const g = { id: uid('g'), name: String(args.name || 'Group ' + n), collapsed: false, visibility: normVis(args.visibility) };
      menu.groups.push(g);
      // the members' layers go together, where the top one was
      const top = Math.max(...members.map((e) => els.indexOf(e)));
      const rest = els.filter((e) => !members.includes(e));
      const before = els.slice(0, top + 1).filter((e) => !members.includes(e)).length;
      members.forEach((e) => { e.group = g.id; });
      rest.splice(before, 0, ...members);
      menu.elements = rest;
      prune();
      return Object.assign({ created: true }, info(g));
    }
    if (action === 'update') {
      const g = findGroup(args.group_id);
      if (args.name != null) g.name = String(args.name);
      if (args.visibility !== undefined) g.visibility = normVis(args.visibility);
      if (args.repeat !== undefined) {
        const r = args.repeat || {};
        const n = (v, d, lo, hi) => Math.max(lo, Math.min(hi, Number.isFinite(Number(v)) ? Math.round(Number(v)) : d));
        g.repeat = { count: n(r.count, 1, 1, 100), cols: n(r.cols, 1, 1, 100), dx: n(r.dx, 0, -2000, 2000), dy: n(r.dy, 0, -2000, 2000), start: n(r.start, 1, -100000, 100000) };
      }
      (args.add_element_ids || []).forEach((id) => { elById(id).group = g.id; });
      (args.remove_element_ids || []).forEach((id) => { const e = elById(id); if (e.group === g.id) e.group = ''; });
      prune();
      return Object.assign({ updated: true, removed_group: !menu.groups.includes(g) }, info(g));
    }
    if (action === 'ungroup') {
      const g = findGroup(args.group_id);
      const members = menu.elements.filter((e) => e.group === g.id);
      members.forEach((e) => {
        if (args.keep_conditions !== false && g.visibility.length) e.visibility = g.visibility.map((c) => Object.assign({}, c)).concat(e.visibility || []);
        e.group = '';
      });
      menu.groups = menu.groups.filter((x) => x !== g);
      return { ungrouped: g.id, element_ids: members.map((e) => e.id), kept_conditions: args.keep_conditions !== false };
    }
    throw new Error(`Unknown group action: ${action} (create, update, ungroup, list)`);
    }

    /* ───────────── text placeholders {bar:…} {countdown:…} (same as KaizerUI TextTokens) ───────────── */
    function fmtLeft(sec) {
        if (sec <= 0) return '';
        const d = Math.floor(sec / 86400), h = Math.floor(sec % 86400 / 3600), m = Math.floor(sec % 3600 / 60), s = sec % 60;
        if (d > 0) return `${d}d ${h}h`;
        if (h > 0) return `${h}h ${m}m`;
        if (m > 0) return `${m}m ${s}s`;
        return `${s}s`;
    }

    function barText(spec) {
        const parts = spec.split(':');
        const vm = parts[0].split('/');
        const value = condNum(vm[0]), max = vm.length > 1 ? condNum(vm[1]) : 100;
        const lenN = parts.length > 1 ? condNum(parts[1]) : null;
        const len = lenN == null ? 10 : Math.max(1, Math.min(100, Math.round(lenN)));
        const fill = parts.length > 2 && parts[2] ? parts[2] : '&a■';
        const empty = parts.length > 3 && parts[3] ? parts[3] : '&8■';
        const ratio = value == null || max == null || max <= 0 ? 0 : Math.max(0, Math.min(1, value / max));
        const on = Math.round(ratio * len);
        const run = (cell, n) => {
            if (n <= 0) return '';
            const m = /^((?:[&§](?:#[0-9a-fA-F]{6}|[0-9a-fk-orA-FK-OR]))*)(.*)$/.exec(cell);
            return m[1] + (m[2] || '■').repeat(n);
        };
        return run(fill, on) + run(empty, len - on);
    }

    const DOW = { sun: 0, mon: 1, tue: 2, wed: 3, thu: 4, fri: 5, sat: 6 };
    function countdownTarget(t, now) {
        const low = t.trim().toLowerCase();
        if (/^\d{9,13}$/.test(low)) { const v = Number(low); return v > 99999999999 ? v : v * 1000; }
        const hm = (x) => { const m = /^(\d{1,2}):(\d{2})$/.exec(x || '00:00'); return m ? [Number(m[1]), Number(m[2])] : null; };
        if (low.startsWith('daily ')) {
            const t2 = hm(low.slice(6).trim()); if (!t2) return null;
            const d = new Date(now); d.setHours(t2[0], t2[1], 0, 0);
            if (d.getTime() <= now) d.setDate(d.getDate() + 1);
            return d.getTime();
        }
        if (low.startsWith('weekly ')) {
            const p = low.slice(7).trim().split(/\s+/);
            const dow = DOW[(p[0] || '').slice(0, 3)]; const t2 = hm(p[1] || '00:00');
            if (dow == null || !t2) return null;
            const d = new Date(now); d.setHours(t2[0], t2[1], 0, 0);
            d.setDate(d.getDate() + ((dow - d.getDay() + 7) % 7));
            if (d.getTime() <= now) d.setDate(d.getDate() + 7);
            return d.getTime();
        }
        const m = /^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2})(?::(\d{2}))?)?$/.exec(t.trim());
        if (!m) return null;
        return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4] || 0), Number(m[5] || 0), Number(m[6] || 0)).getTime();
    }

    /** {bar:value/max:length:fill:empty} and {countdown:target|done text} — run after placeholders are filled */
    function applyTextTokens(s, nowMs) {
        s = String(s == null ? '' : s);
        if (!s.includes('{')) return s;
        const now = nowMs == null ? Date.now() : nowMs;
        if (s.includes('{bar:')) s = s.replace(/\{bar:([^{}]+)\}/g, (full, spec) => barText(spec));
        if (s.includes('{countdown:')) {
            s = s.replace(/\{countdown:([^{}|]+)(?:\|([^{}]*))?\}/g, (full, target, done) => {
                const at = countdownTarget(target, now);
                if (at == null) return full;
                const left = Math.floor((at - now) / 1000);
                return left <= 0 ? (done == null ? '' : done) : fmtLeft(left);
            });
        }
        return s;
    }

    /* ───────────── PAPI conditions (same rules as KaizerUI ConditionEval) ───────────── */
    function condNum(s) {
        const c = String(s == null ? '' : s).trim().replace(/,/g, '').replace(/\$/g, '');
        if (!c) return null;
        const v = Number(c);
        return Number.isFinite(v) ? v : null;
    }

    function compareCond(left, op, right) {
        const ln = condNum(left), rn = condNum(right), both = ln != null && rn != null;
        const L = left.toLowerCase(), R = right.toLowerCase();
        switch (op) {
            case '==': return both ? Math.abs(ln - rn) < 1e-6 : L === R;
            case '!=': return both ? Math.abs(ln - rn) >= 1e-6 : L !== R;
            case '>=': return both && ln >= rn;
            case '<=': return both && ln <= rn;
            case '>': return both && ln > rn;
            case '<': return both && ln < rn;
            case 'contains': return L.includes(R);
            case '!contains': return !L.includes(R);
            case 'starts': return L.startsWith(R);
            case 'ends': return L.endsWith(R);
            case 'empty': return left === '';
            case '!empty': return left !== '';
            default: return L === R;
        }
    }

    /**
     * One visibility condition. resolve(text) fills placeholders; hasPerm(node) answers permission checks.
     * An empty placeholder passes, like on the server.
     */
    function evalCondition(c, resolve, hasPerm) {
        if (!c || !String(c.papi || '').trim()) return true;
        const op = String(c.op || '==').toLowerCase();
        let res;
        if (op === 'perm' || op === 'permission') res = !!hasPerm(String(resolve(c.papi)).trim());
        else res = compareCond(String(resolve(c.papi)).trim(), op, String(resolve(c.value == null ? '' : c.value)).trim());
        return c.invert ? !res : res;
    }

    function evalConditions(list, resolve, hasPerm) {
        return (list || []).every(c => evalCondition(c, resolve, hasPerm));
    }

    /** Drops groups with no members and memberships of groups that are gone */
    function pruneGroups(menu) {
        if (!menu) return;
        if (!Array.isArray(menu.groups)) menu.groups = [];
        const els = Array.isArray(menu.elements) ? menu.elements : [];
        const ids = new Set(menu.groups.map(g => g.id));
        els.forEach(e => { if (e.group && !ids.has(e.group)) e.group = ''; });
        const used = new Set(els.map(e => e.group).filter(Boolean));
        menu.groups = menu.groups.filter(g => used.has(g.id));
    }

    /** Problems that would break the export or the plugin: [{level, menu, element, msg}] */
    function validate(p) {
        const out = [];
        if (!ID_RE.test(p.namespace)) out.push({ level: 'error', msg: 'Namespace must use a-z, 0-9 and _ only' });
        const ids = new Set();
        // pages that open from each other should look the same: full screen on all, or on none
        const holoMenus = p.menus.filter(m => m.javaMode !== 'mouse');
        const fsOn = holoMenus.filter(m => m.fullscreen).length;
        if (fsOn && fsOn < holoMenus.length) {
            holoMenus.filter(m => !m.fullscreen).forEach(m => out.push({ level: 'warn', menu: m.id, msg: `Menu "${m.title || m.id}" is not full screen but ${fsOn} other page${fsOn > 1 ? 's are' : ' is'} — tick Full screen on it so they all match` }));
        }
        // Bedrock builds every page of the pack whenever a form opens: each Map adds ~1100 pictures to every form
        const mapPages = p.menus.filter(m => m.elements.some(e => e.type === 'map' && !e.hidden));
        if (mapPages.length > 2) {
            out.push({ level: 'warn', msg: `${mapPages.length} pages have a Map (${mapPages.map(m => m.id).join(', ')}). Bedrock loads every page each time a form opens, so each map slows every form a little — keep it to 1 or 2 pages` });
        }
        p.menus.forEach(m => {
            if (!ID_RE.test(m.id)) out.push({ level: 'error', menu: m.id, msg: `Menu id "${m.id}" must use a-z, 0-9 and _ only` });
            if (ids.has(m.id)) out.push({ level: 'error', menu: m.id, msg: `Two menus have the id "${m.id}"` });
            ids.add(m.id);
            if (m.command && !/^[a-z0-9_\-]{1,32}$/i.test(m.command)) out.push({ level: 'error', menu: m.id, msg: `Command "${m.command}" must be one word (a-z, 0-9, _ -)` });
            if (m.prevPage && !p.menus.some(mm => mm.id === m.prevPage)) out.push({ level: 'warn', menu: m.id, msg: `Menu "${m.id}": prevPage "${m.prevPage}" does not exist` });
            if (m.nextPage && !p.menus.some(mm => mm.id === m.nextPage)) out.push({ level: 'warn', menu: m.id, msg: `Menu "${m.id}": nextPage "${m.nextPage}" does not exist` });
            if (!m.elements.length) out.push({ level: 'warn', menu: m.id, msg: `Menu "${m.id}" is empty` });
            const mousePage = m.javaMode === 'mouse';
            if (mousePage && m.width > 388) {
                out.push({ level: 'warn', menu: m.id, msg: `Menu "${m.title || m.id}" is ${m.width} px wide — Real mouse pages wider than 388 px may overflow small screens (use "Fit to 388 wide")` });
            }
            m.elements.forEach(e => {
                const where = `${m.id} › ${e.name || e.id}`;
                if (mousePage && !e.hidden && GS.Mouse) {
                    const whyOff = GS.Mouse.elementOff(e, m);
                    if (whyOff) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: ${whyOff} (stays on Bedrock)` });
                    if ((e.type === 'button' || e.type === 'input' || e.type === 'control') && e.h < GS.Mouse.ROW) {
                        out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: height ${e.h} px is shorter than one 9 px click row on Real mouse pages` });
                    }
                    const badActs = GS.Mouse.badActions(e);
                    if (badActs.length) {
                        out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: action "${badActs[0]}" has no effect on Real mouse pages` });
                    }
                }
                if (e.type === 'image' && !p.images[e.image]) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: no picture chosen (skipped)` });
                if ((e.frames || []).some(f => !p.images[f])) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: an animation frame picture is missing (skipped)` });
                if ((e.frames || []).length && e.w * e.h * ((e.frames || []).length + 1) > 2000000) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: many large frames make the Java pack big — fewer frames or a smaller picture loads faster` });
                if ((e.detail || 1) > 1 && (e.type === 'image' || e.type === 'button')) {
                    // a glyph is at most 256 picture px: finer pictures are cut into more pieces (one entity each in game)
                    const max = Math.max(2, Math.floor(256 / e.detail)) - 1;
                    const pieces = Math.ceil(e.w / max) * Math.ceil(e.h / max);
                    if (pieces > 6) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: Detail ${e.detail}× cuts this ${e.w}×${e.h} picture into ${pieces} pieces on Java — use 1× or 2× for big backgrounds` });
                }
                if (e.type === 'item' && !String(e.item || '').trim()) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: no item chosen (skipped)` });
                if (e.type === 'item' && String(e.item || '').trim() && GS.Items && !GS.Items.isDynamic(e.item) && !GS.Items.bedrockTexture(e)) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: Bedrock cannot show "${e.item}" (import Plugin Packs or set a Bedrock texture to show a picture there)` });
                if (e.type === 'custom_model' && !String(e.modelId || '').trim()) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: no 3D model id set (skipped)` });
                if (e.type === 'input' && !String(e.varName || '').trim()) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: input variable name is empty` });
                if (e.type === 'control' && !String(e.varName || '').trim()) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: control variable name is empty` });
                if (e.type === 'roulette' && !(Array.isArray(e.rewards) && e.rewards.length)) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: roulette has no rewards configured` });
                if (isPlayer(e) && !String(e.player || '').trim()) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: no player set — the player who opens the menu is shown` });
                if (e.w < 1 || e.h < 1) out.push({ level: 'error', menu: m.id, element: e.id, msg: `${where}: size must be at least 1×1` });
                if (e.type === 'button' || e.type === 'input' || e.type === 'control') {
                    (e.actions || []).forEach(a => {
                        const m2 = /^open:([^?]+)/.exec(String(a).trim());
                        if (m2 && !/\{[^}]+\}/.test(m2[1]) && !p.menus.some(mm => mm.id === m2[1].trim())) out.push({ level: 'warn', menu: m.id, element: e.id, msg: `${where}: opens menu "${m2[1].trim()}" which does not exist` });
                    });
                }
            });
        });
        return out;
    }

    /* ───────────── design review (hints, not errors) ─────────────
       Things that work but players will trip over. Used by MCP gui_review_menu / validate_project. */
    const EXIT_RE = /^(back|close|prev|next)$|^open:/i;

    /** rough width in GUI px of a text line as Java draws it (placeholders count as 8 characters) */
    function textWidth(text, scale) {
        const lines = String(text || '').split('\n');
        const w = (l) => l.replace(/[&§](#[0-9a-f]{6}|[0-9a-fk-or])/gi, '')
            .replace(/%[^%\s]+%|\{[^{}]+\}/g, 'xxxxxxxx').length * 6;
        return Math.max(...lines.map(w)) * (Number(scale) || 1);
    }

    function review(p, onlyMenu) {
        const out = [];
        const opened = new Set();
        p.menus.forEach(m => {
            if (m.nextPage) opened.add(m.nextPage);
            if (m.prevPage) opened.add(m.prevPage);
            m.elements.forEach(e => (e.actions || []).concat(e.onActions || [], e.offActions || []).forEach(a => {
                const mm = /^open:([^?]+)/i.exec(String(a).trim());
                if (mm) opened.add(mm[1].trim());
            }));
        });
        p.menus.forEach((m, mi) => {
            if (onlyMenu && m.id !== onlyMenu) return;
            const els = expandRepeats(m).filter(e => !e.hidden);
            const hint = (e, msg) => out.push({ level: 'hint', menu: m.id, element: e ? (e._copyOf || e.id) : undefined, msg: `${m.id}${e ? ' › ' + (e.name || e._copyOf || e.id) : ''}: ${msg}` });
            if (mi > 0 && !m.command && !opened.has(m.id)) hint(null, 'no button, page link or command opens this page');
            const clickable = els.filter(e => e.type === 'button' || e.type === 'input' || e.type === 'control');
            if (els.length && !clickable.some(e => (e.actions || []).some(a => EXIT_RE.test(String(a).trim())))) {
                hint(null, 'no Back / Close / Open button — players can only leave with Esc (Java) or the form close (Bedrock)');
            }
            els.forEach(e => {
                if (e.x + e.w < 0 || e.y + e.h < 0 || e.x > m.width || e.y > m.height) hint(e, 'is outside the page');
                else if (e.x < 0 || e.y < 0 || e.x + e.w > m.width || e.y + e.h > m.height) hint(e, 'sticks out of the page');
                if (e.type === 'button' && !(e.actions || []).length && !e.toggleVar && !e.togglePapi) hint(e, 'does nothing when clicked (no actions)');
                if ((e.type === 'button' || e.type === 'input') && (e.w < 12 || e.h < 10)) hint(e, `is small to click (${e.w}×${e.h}) — 16×12 or more is easier`);
                const txt = e.type === 'text' ? e.text : e.type === 'button' ? e.label : '';
                const sc = e.type === 'text' ? e.scale : e.labelScale;
                if (txt && textWidth(txt, sc) > e.w + 4) hint(e, `text may not fit (about ${Math.round(textWidth(txt, sc))} px wide in a ${e.w} px box)`);
            });
            for (let i = 0; i < clickable.length; i++) {
                for (let j = i + 1; j < clickable.length; j++) {
                    const a = clickable[i], b = clickable[j];
                    const ow = Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x);
                    const oh = Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y);
                    if (ow > 0 && oh > 0 && ow * oh > 0.3 * Math.min(a.w * a.h, b.w * b.h)) {
                        hint(b, `overlaps "${a.name || a.id}" — only the top one gets the click`);
                    }
                }
            }
        });
        return out;
    }

    /* ───────────── images ───────────── */

    function readImageFile(file) {
        return new Promise((resolve, reject) => {
            const fr = new FileReader();
            fr.onerror = () => reject(new Error('Could not read ' + file.name));
            fr.onload = () => {
                const img = new Image();
                img.onload = () => resolve({ name: file.name, data: fr.result, w: img.naturalWidth, h: img.naturalHeight });
                img.onerror = () => reject(new Error(file.name + ' is not a picture'));
                img.src = fr.result;
            };
            fr.readAsDataURL(file);
        });
    }

    /** Adds a picture to the project (same data = same id) and returns its id */
    function addImage(p, info) {
        for (const [id, im] of Object.entries(p.images)) {
            if (im.data === info.data) return id;
        }
        const base = slug(String(info.name || 'image').replace(/\.[a-z0-9]+$/i, ''), 'image');
        let id = base, n = 2;
        while (p.images[id]) id = `${base}_${n++}`;
        // res = picture pixels per GUI pixel (studio-made smooth pictures are drawn 2–8× finer)
        p.images[id] = { name: info.name, data: info.data, w: info.w, h: info.h, res: Math.max(1, info.res | 0 || 1) };
        return id;
    }

    /** Pictures no element or the cursor uses any more */
    /** Size in GUI px of a picture drawn with `detail` picture pixels per GUI pixel */
    function imageGuiSize(im, detail) {
        const d = Math.max(1, Number(detail) || (im && im.res) || 1);
        return { w: Math.max(1, Math.round(im.w / d)), h: Math.max(1, Math.round(im.h / d)) };
    }

    function pruneImages(p) {
        const used = new Set();
        if (p.cursor.image) used.add(p.cursor.image);
        p.menus.forEach(m => m.elements.forEach(e => {
            if (e.image) used.add(e.image);
            if (e.hoverImage) used.add(e.hoverImage);
            if (e.offImage) used.add(e.offImage);
            if (e.offHoverImage) used.add(e.offHoverImage);
            (e.frames || []).forEach(f => used.add(f));
        }));
        Object.keys(p.images).forEach(id => { if (!used.has(id)) delete p.images[id]; });
    }

    /* ───────────── undo (structure only; pictures are kept by id) ───────────── */

    class History {
        constructor(limit) { this.limit = limit || 100; this.undoStack = []; this.redoStack = []; }
        static snap(p) { return JSON.stringify({ namespace: p.namespace, menus: p.menus, cursor: p.cursor, settings: p.settings }); }
        push(p) {
            const s = History.snap(p);
            if (this.undoStack[this.undoStack.length - 1] === s) return;
            this.undoStack.push(s);
            if (this.undoStack.length > this.limit) this.undoStack.shift();
            this.redoStack = [];
        }
        apply(p, s) { Object.assign(p, JSON.parse(s)); }
        undo(p) {
            if (!this.undoStack.length) return false;
            this.redoStack.push(History.snap(p));
            this.apply(p, this.undoStack.pop());
            return true;
        }
        redo(p) {
            if (!this.redoStack.length) return false;
            this.undoStack.push(History.snap(p));
            this.apply(p, this.redoStack.pop());
            return true;
        }
        clear() { this.undoStack = []; this.redoStack = []; }
    }

    /* ───────────── backend: Rust (gui_* commands) or browser storage for testing ───────────── */

    function tauri() { return window.__TAURI__ && window.__TAURI__.core ? window.__TAURI__ : null; }

    function invoke(cmd, args) {
        const T = tauri();
        if (!T) return Promise.reject(new Error('Desktop backend is not available'));
        return T.core.invoke(cmd, args || {}).catch(err => {
            throw new Error(typeof err === 'string' ? err : (err && err.message) || 'Unknown error');
        });
    }

    const LS_KEY = 'kz_gui_projects_dev';
    const localStore = {
        all() { try { return JSON.parse(localStorage.getItem(LS_KEY) || '{}'); } catch (e) { return {}; } },
        put(all) { localStorage.setItem(LS_KEY, JSON.stringify(all)); }
    };

    const Backend = {
        native: () => !!tauri(),
        list() {
            if (tauri()) return invoke('gui_list_projects');
            return Promise.resolve(Object.values(localStore.all()).map(p => ({ _id: p._id, name: p.name, updatedAt: p.updatedAt }))
                .sort((a, b) => String(b.updatedAt).localeCompare(String(a.updatedAt))));
        },
        get(id) {
            if (tauri()) return invoke('gui_get_project', { id });
            const p = localStore.all()[id];
            return p ? Promise.resolve(p) : Promise.reject(new Error('Project not found'));
        },
        create(name, data) {
            if (tauri()) return invoke('gui_create_project', { name, data });
            const all = localStore.all();
            const id = 'dev' + Date.now().toString(36);
            all[id] = { _id: id, name, data, updatedAt: new Date().toISOString() };
            localStore.put(all);
            return Promise.resolve({ projectId: id });
        },
        update(id, name, data) {
            if (tauri()) return invoke('gui_update_project', { id, name, data });
            const all = localStore.all();
            if (!all[id]) return Promise.reject(new Error('Project not found'));
            all[id] = { _id: id, name, data, updatedAt: new Date().toISOString() };
            localStore.put(all);
            return Promise.resolve({});
        },
        remove(id) {
            if (tauri()) return invoke('gui_delete_project', { id });
            const all = localStore.all(); delete all[id]; localStore.put(all);
            return Promise.resolve({});
        },
        openFolder() { return invoke('gui_open_projects_folder'); },
        /** export = { root: [files], javaPack: [files], bedrockPack: [files], javaPackName, bedrockPackPath, fileName } */
        exportZip(payload) { return invoke('gui_export', { payload }); }
    };

    GS.Model = { TYPES, isPlayer, showsViewer, dollBox, ID_RE, DEFAULT_W, DEFAULT_H, MAX_SIDE, uid, clamp, int, num, slug, newMenu, newProject, newElement, normalize, validate, review, readImageFile, groupOf, effectiveVisibility, pruneGroups, normVisibility, groupOp, evalCondition, evalConditions, applyTextTokens, expandRepeats, normRepeat, syncComponents, makeComponent, insertComponent, componentUses, addImage, imageGuiSize, pruneImages, History };
    GS.Backend = Backend;
})();
