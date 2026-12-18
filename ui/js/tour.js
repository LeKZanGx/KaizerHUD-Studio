/* ═══════════════════════════════════════════════════════════════════════════
   Guided tour — a hands-on walk through each workspace (HUD, GUI, J2B, DLG).

   Runs by itself the first time a workspace opens, and again from
   Help > Guided Tour (any element with [data-tour-start]).

   Two kinds of step:
   - explain: the screen dims, one part is outlined and a card says what it is
     and what every field inside it does. Clicks are blocked.
   - do (step.action): the outlined part stays clickable and the card says what
     to do. The tour moves on by itself once it is done; "Do it for me" does it.

   Keys: Enter / Right = next, Left = back, Esc = end the tour.
   Text stays English: ui/js must not contain Thai characters.
   ═══════════════════════════════════════════════════════════════════════════ */
(function () {
    'use strict';

    const STORE_PREFIX = 'kzTour.v2.';
    const PAD = 6;
    const GAP = 12;

    /* ───────────── element finders used by the steps ───────────── */

    const $ = (sel, root) => (root || document).querySelector(sel);
    const $$ = (sel, root) => [...(root || document).querySelectorAll(sel)];
    const txt = n => (n.textContent || '').replace(/\s+/g, ' ').trim();
    const shown = n => !!n && n.getBoundingClientRect().width > 1 && n.getBoundingClientRect().height > 1;

    /** First element matching `sel` inside `root` whose text is `text` (or starts with it when `prefix`). */
    function byText(root, sel, text, prefix) {
        const r = typeof root === 'string' ? $(root) : (root || document);
        if (!r) return null;
        return $$(sel, r).find(n => shown(n) && (prefix ? txt(n).startsWith(text) : txt(n) === text)) || null;
    }

    /** A labelled field: the label's row (`rowSel`) or the label itself. */
    function field(root, label, rowSel, prefix) {
        const l = byText(root, 'label', label, prefix);
        return l ? (l.closest(rowSel) || l) : null;
    }

    // HUD editor properties
    const hudRow = label => field('#properties-content', label, '.prop-row');
    const hudGroup = title => {
        const t = byText('#properties-content', '.prop-group-title', title);
        return t ? t.closest('.prop-group') : null;
    };
    // GUI Studio properties: a section head plus everything under it until the next head
    const gsField = (label, prefix) => field('#gs-props', label, '.gs-field, .gs-check', prefix);
    function gsSection(title, prefix) {
        const head = byText('#gs-props', '.gs-sec-head', title, prefix);
        if (!head) return null;
        const parts = [head];
        for (let n = head.nextElementSibling; n && !n.classList.contains('gs-sec-head'); n = n.nextElementSibling) {
            if (shown(n)) parts.push(n);
        }
        return parts;
    }
    // Dialogue Studio
    const dlgField = label => field('#dock', label, '.dlg-field, .dlg-check, .dlg-tex-row');
    const dlgSection = has => $$('#dock .dlg-section').find(s => shown(s) && txt(s).includes(has)) || null;
    const visibleModal = sel => $$(sel).find(shown) || null;

    function click(target) {
        const n = typeof target === 'string' ? $(target) : target;
        if (n) n.click();
    }
    const countOf = sel => $$(sel).length;
    const inApp = () => !!window.__TAURI__;

    /* ───────────── the tours ───────────── */

    const END = {
        title: 'You are ready',
        text: '<p>Run this tour again any time from <b>Help &gt; Guided Tour</b>. Every workspace (HUD, GUI, J2B, DLG) has its own.</p>'
            + '<p>Anything the tour added is ordinary content: keep it, or remove it with <b>Ctrl+Z</b> or <b>Delete</b>.</p>'
    };

    const TOURS = {};

    /* ── HUD editor ── */
    TOURS.hud = {
        exit() {
            const forge = visibleModal('.kz-forge');
            if (forge) click(byText(forge, 'button', 'Cancel'));
            if (shown($('#export-confirm-modal'))) click('#export-cancel-btn');
        },
        steps: [
            { title: 'Welcome to the HUD Editor',
              text: '<p>Here you design the <b>Bedrock HUD</b>: hearts, food, armour and XP bars, text, pictures and a minimap, placed exactly where you want them.</p>'
                  + '<p>This tour is hands-on. You will add a minimap, build a HUD from a template and open the export window. Anything it adds can be undone with <b>Ctrl+Z</b>.</p>' },
            { target: '#ws-switch', title: 'Four workspaces',
              text: '<p><b>HUD</b> is this editor. <b>GUI</b> builds clickable menus, <b>J2B</b> converts Java resource packs for Bedrock and <b>DLG</b> writes NPC dialogues.</p>'
                  + '<p>Projects are kept per workspace, so switching never mixes them up.</p>' },
            { target: '#namespace-input', title: 'Namespace',
              text: '<p>A short id for this HUD\'s files (letters, numbers, <code>_</code>). Two HUD packs on one server need different namespaces.</p>' },
            { target: '#toolstrip', title: 'The tool strip',
              text: '<p>From the top: <b>Image</b> (I), <b>Scoreboard Text</b> (T), <b>Player Head</b> (H), <b>Status Bar</b> (B), <b>XP Level Number</b> (X), <b>Minimap</b> (M) and <b>Nameplate Slot</b> (N).</p>'
                  + '<p>Below the line: <b>HUD Forge</b> templates (F) and <b>Hotbar Widgets</b>. The <b>?</b> at the bottom opens the User Guide.</p>' },
            { target: '#btn-add-minimap', title: 'Add a minimap',
              text: '<p>Let\'s add an element and look at its settings.</p>',
              action: { hint: 'Click the <b>Minimap</b> tool. (Already have one? Click it in Layers.)',
                        start() { this.n = countOf('#element-list > li'); },
                        // A HUD holds one minimap, so selecting the existing one counts too.
                        done() { return countOf('#element-list > li') > this.n || !!hudGroup('Minimap'); },
                        auto() {
                            click('#btn-add-minimap');
                            setTimeout(() => {
                                if (hudGroup('Minimap')) return;
                                const li = $$('#element-list > li').find(l => /minimap/i.test(txt(l)));
                                if (li) li.click();
                            }, 300);
                        } } },
            { target: () => hudGroup('General'), title: 'Properties: General',
              text: '<p>The selected element\'s settings are on the right. The card at the top shows its type.</p>'
                  + '<p><b>Name</b> is how it appears in Layers. <b>Group</b> decides which HUD it belongs to: one group is one HUD, and players can switch between groups.</p>' },
            { target: () => hudRow('Size'), title: 'Size',
              text: '<p>The minimap is always square. The map has 32 cells, so 64, 96 or 128 px give whole-pixel cells and look the sharpest.</p>' },
            { target: () => hudRow('Shape'), title: 'Shape',
              text: '<p><b>Square</b> or <b>Circle</b>.</p>' },
            { target: () => [hudRow('Area'), hudRow('Detail')], title: 'Area and Detail',
              text: '<p><b>Area</b> is how much of the world it covers around the player: 32, 64 or 128 blocks wide.</p>'
                  + '<p><b>Detail</b> is how many cells the server sends: 32 x 32 is the lightest, 48 x 48 the sharpest.</p>' },
            { target: () => [hudRow('Hide Coordinates'), hudRow('Background'), hudRow('Background Opacity')], title: 'Coordinates and background',
              text: '<p><b>Hide Coordinates</b> removes the X / Z line under the map. <b>Background</b> and its opacity fill the area behind the map.</p>' },
            { target: () => [hudRow('Frame'), hudRow('Frame Color'), hudRow('Frame Picture')], title: 'Frame',
              text: '<p>A border around the map: turn it on, pick its colour, or <b>Choose…</b> your own PNG frame.</p>'
                  + '<p>The minimap needs the KaizerCore plugin with <code>minimap.enabled: true</code>.</p>' },
            { target: () => hudGroup('Visibility Condition'), title: 'Visibility Condition',
              text: '<p>Optional. Show the element only when a PlaceholderAPI value matches: pick a <b>PAPI Placeholder</b>, an <b>Operator</b> and a <b>Compare Value</b>.</p>'
                  + '<p><b>Invert Result</b> flips it, <b>+ Add condition</b> adds more rules.</p>' },
            { target: () => hudGroup('Position'), title: 'Position',
              text: '<p><b>Anchor</b> is the screen corner or edge the element sticks to, and <b>Offset</b> moves it from there, so it stays in place on every screen size.</p>'
                  + '<p><b>Linked Position</b> makes it follow another element. <b>Lock Position</b> stops accidental dragging.</p>' },
            { target: () => [hudGroup('Display'), $('#btn-duplicate')], title: 'Display, Duplicate, Delete',
              text: '<p><b>Layer</b> decides what is drawn on top, <b>Alpha</b> makes the element see-through.</p>'
                  + '<p><b>Duplicate</b> copies the element, <b>Delete</b> removes it.</p>' },
            { target: '#pasteboard', title: 'Canvas',
              text: '<p>Drag elements to move them, drag the edges to resize. The mouse wheel zooms.</p>'
                  + '<p><b>Grid</b> (G) shows the 9 anchor areas. Drop an element into an area and it anchors there.</p>' },
            { target: '#dock-lower', title: 'Layers',
              text: '<p>Every element of the chosen group, top to bottom. Click to select, use the arrows to change the order.</p>'
                  + '<p>The drop-down picks the group, <b>+</b> adds a new group (a second HUD).</p>' },
            { target: '#dock-lower [data-pane="project"]', title: 'Project',
              text: '<p>Your saved HUD projects live here.</p>',
              action: { hint: 'Click the <b>Project</b> tab.',
                        done() { return $('#dock-lower [data-pane="project"]').classList.contains('active'); },
                        auto() { click('#dock-lower [data-pane="project"]'); } } },
            { target: '.dock-pane[data-pane="project"]', title: 'Project',
              text: '<p>Shows the current project and whether it has unsaved changes. <b>Save As…</b> stores it under a new name, <b>Open…</b> loads another one.</p>'
                  + '<p><b>File &gt; Auto Save</b> saves every change by itself.</p>' },
            { target: '#dock-lower [data-pane="widgets"]', title: 'Widgets',
              text: '<p>The hotbar texture.</p>',
              action: { hint: 'Click the <b>Widgets</b> tab.',
                        done() { return $('#dock-lower [data-pane="widgets"]').classList.contains('active'); },
                        auto() { click('#dock-lower [data-pane="widgets"]'); } } },
            { target: '.dock-pane[data-pane="widgets"]', title: 'Widgets',
              text: '<p>Replace the hotbar with the textures from a Java resource pack. Pick <b>Legacy</b> (up to 1.20.1, one <code>widgets.png</code>) or <b>Modern</b> (1.20.2 and newer, separate sprites), then upload.</p>',
              prepare() { /* leave the pane open while it is explained */ } },
            { target: '#btn-tool-forge', title: 'HUD Forge',
              text: '<p>The fastest way to a full HUD.</p>',
              prepare() { click('#dock-lower [data-pane="layers"]'); },
              action: { hint: 'Click <b>HUD Forge</b> (or press F).',
                        done() { return !!visibleModal('.kz-forge'); },
                        auto() { click('#btn-tool-forge'); } } },
            { target: ['.kz-forge .hf2-search', '.kz-forge .hf2-pills'], title: 'Find a style',
              text: '<p>Search by word (dragon, snow, neon…) or filter by theme. <b>New</b> shows the latest styles, <b>My templates</b> the ones you saved.</p>' },
            { target: '.kz-forge .hf2-scroll', title: 'Styles',
              text: '<p>Click a style to preview it. The number shows how many colour versions it has.</p>' },
            { target: ['#hf-preview', '.kz-forge .hf2-seg'], title: 'Live preview',
              text: '<p>The HUD as it will look in game. <b>Day</b>, <b>Night</b> and <b>Cave</b> change the background so you can check it is readable everywhere.</p>' },
            { target: () => [$('#hf2-dots') && $('#hf2-dots').closest('.hf2-row'), $('.kz-forge .hf2-quick') && $('.kz-forge .hf2-quick').closest('.hf2-row')], title: 'Colour and extras',
              text: '<p><b>Colour</b> switches between the style\'s colour versions. <b>Extras</b> adds money, time, coordinates, mana or the player name with one click.</p>'
                  + '<p>The line below counts the bars, images and texts the HUD will create.</p>' },
            { target: '.kz-forge details.hf2-acc.wide', title: 'Parts',
              text: '<p>Tick exactly which parts you want: health, food, armour, air, XP, mana, player head and name, level, money, time, coordinates and the hotbar texture.</p>' },
            { target: () => $$('.kz-forge details.hf2-acc:not(.wide)').filter(shown), title: 'Fine tuning',
              text: '<p><b>Bars</b>: length, thickness and end shape. <b>Details</b>: icons, numbers, slot numbers, background box. <b>Bar colours</b>: one colour per bar. <b>All colour themes</b>: every colour set in one list.</p>' },
            { target: '#hf-save-tpl', title: 'Save as my template',
              text: '<p>Keeps your choices under <b>My templates</b> so you can build the same HUD again later.</p>' },
            { target: '#hf-go', title: 'Create the HUD',
              text: '<p>The HUD is added as a new group, so it does not touch what you already have.</p>',
              action: { hint: 'Click <b>Create HUD</b>.',
                        done() { return !visibleModal('.kz-forge'); },
                        auto() { click('#hf-go'); } } },
            { target: '#pasteboard', title: 'Your HUD',
              text: '<p>Every part is a normal element now: click it to change its properties, or drag it somewhere else. <b>Layers</b> lists them under the new group.</p>' },
            { when: inApp, target: '.doc-tabs .view-switch', title: 'See the code',
              text: '<p>The editor writes Bedrock JSON UI for you.</p>',
              action: { hint: 'Click <b>Code</b>.',
                        done() { return shown($('#code-view')) && !shown($('#pasteboard')); },
                        auto() { click('.doc-tabs .view-switch [data-view="code"]'); } } },
            { when: inApp, target: '#code-tree', title: 'Generated files',
              text: '<p>Everything in the pack: <code>manifest.json</code>, <code>ui/hud_screen.json</code>, <code>ui/_ui_defs.json</code>, the textures, and the KaizerCore <code>hud.yml</code>. Click a file to read it.</p>' },
            { when: inApp, target: '.code-head', title: 'Edit by hand',
              text: '<p><b>Copy</b> copies the file. <b>Edit</b> lets you change it by hand and <b>Apply</b> (Ctrl+S) keeps it; <b>Reset</b> goes back to the generated code.</p>'
                  + '<p><b>Split</b> shows the canvas and the code side by side.</p>' },
            { when: inApp, target: '.doc-tabs .view-switch', title: 'Back to the canvas',
              text: '',
              action: { hint: 'Click <b>Canvas</b>.',
                        done() { return shown($('#pasteboard')); },
                        auto() { click('.doc-tabs .view-switch [data-view="canvas"]'); } } },
            { target: '#btn-export', title: 'Export',
              text: '<p>Let\'s look at the export window. Nothing is saved until you press its Export button.</p>',
              action: { hint: 'Click <b>Export</b> (or press Ctrl+E).',
                        done() { return shown($('#export-confirm-modal')); },
                        auto() { click('#btn-export'); } } },
            { target: ['#export-confirm-modal .kz-summary', '#export-files-list'], title: 'What you get',
              text: '<p>How many elements, whether a custom hotbar is included, and the zip name.</p>'
                  + '<p>The list shows where each file goes on your server: <code>hud.yml</code> for KaizerCore and the <code>.mcpack</code> for Geyser.</p>' },
            { target: '#export-geyser-box', title: 'Geyser server',
              text: '<p>Where Geyser runs: on the server itself (Spigot / Paper) or on a Velocity / BungeeCord proxy. The pack is placed in that Geyser\'s <code>packs</code> folder. GUI Studio uses the same choice.</p>' },
            { target: '#export-channel-box', title: 'Bedrock HUD transport',
              text: '<p>How KaizerCore sends live values (health, money…) to Bedrock: through a hidden title that never clashes with boss bars. <b>Debug text</b> shows the raw data for testing only.</p>' },
            { target: '#export-java-box', title: 'Java Edition (optional)',
              text: '<p>Also builds the same HUD for Java players with <b>BetterHud</b> or <b>MythicHUD</b>, packed for your pack plugin (ItemsAdder, Nexo, Oraxen, CraftEngine).</p>'
                  + '<p>Choose whether to include the hotbar, hide the vanilla bars, show the HUD to everyone, and which groups to export.</p>' },
            { target: ['#export-cancel-btn', '#export-confirm-btn'], title: 'Close the window',
              text: '<p><b>Export</b> saves the zip; drop its <code>plugins</code> folder onto your server. For now, cancel.</p>',
              action: { hint: 'Click <b>Cancel</b>.',
                        done() { return !shown($('#export-confirm-modal')); },
                        auto() { click('#export-cancel-btn'); } } },
            { target: () => [$('#btn-quick-save'), byText('#optionsbar', 'button', 'Live')], title: 'Save and Live',
              text: '<p><b>Save</b> (Ctrl+S) keeps the project. <b>Live</b> links the editor to your server so every change shows in game while you edit.</p>' },
            { target: '#menubar [data-menu="help"]', title: END.title,
              text: '<p><b>Help</b> has the User Guide (F1), keyboard shortcuts, AI (MCP) setup and this tour.</p>' + END.text }
        ]
    };

    /* ── GUI Studio ── */
    TOURS.gui = {
        exit() {
            const m = visibleModal('.gs-modal');
            if (m) click(byText(m, '.gs-window-foot button', 'Cancel'));
        },
        steps: [
            { title: 'Welcome to GUI Studio',
              text: '<p>Build menus players click in game: a hologram or real mouse cursor on Java, and a matching form on Bedrock. Menus run on <b>KaizerCore</b>.</p>'
                  + '<p>This tour is hands-on: you will add a button and open the template and export windows. <b>Ctrl+Z</b> undoes anything.</p>' },
            { target: '#gs-namespace', title: 'Namespace',
              text: '<p>The id of this GUI set. Its menus, textures and Bedrock pack are kept under it, so several sets can live on one server.</p>' },
            { target: '#gs-pages', title: 'Menu pages',
              text: '<p>Every page is one menu. Open it in game with <code>/kcore open &lt;id&gt;</code>.</p>'
                  + '<p>The buttons on top: <b>UI Flow</b> (which button opens which page), <b>+</b> new page (Ctrl+M), duplicate and delete.</p>' },
            { target: () => gsSection('Java players see'), title: 'Hologram or Real mouse',
              text: '<p>With nothing selected, the right side shows the page itself.</p>'
                  + '<p><b>Hologram</b>: the menu floats in front of the player, with animations and 3D models. <b>Real mouse</b>: a screen with a real cursor, best for shops and settings.</p>',
              prepare() { const a = $('#gs-page-list .active') || $('#gs-page-list li'); if (a) a.click(); } },
            { target: () => [gsField('Id'), gsField('Title'), gsField('Command (optional)')], title: 'Id, title and command',
              text: '<p><b>Id</b> is what <code>/kcore open</code> and other buttons use. <b>Title</b> is shown to players. <b>Command</b> gives the page its own command, e.g. <code>shop</code> = <code>/shop</code>.</p>' },
            { target: () => [gsField('Width'), gsField('Height'), gsField('Size preset')], title: 'Size',
              text: '<p>The page size in GUI pixels, or pick a preset.</p>' },
            { target: () => [gsField('Starting values', true), gsField('Text refresh (ticks)'), gsField('Open sound')], title: 'Values, refresh and sound',
              text: '<p><b>Starting values</b> sets variables like <code>page = 1</code> that buttons and texts can use as <code>{page}</code>.</p>'
                  + '<p><b>Text refresh</b> is how often placeholders update (20 ticks = 1 second). <b>Open sound</b> plays when the menu opens.</p>' },
            { target: () => gsSection('Navigation & Pagination'), title: 'Navigation',
              text: '<p>Which page the mouse wheel goes to (up = previous, down = next), and a button to add a next page for long lists.</p>' },
            { target: () => [gsSection('Full screen'), gsSection('Opening', true)], title: 'Backdrop and opening',
              text: '<p><b>Full screen</b> darkens the world behind the menu (optionally on Bedrock too). <b>Opening</b> animates the menu as it opens, all at once or one element after another; <b>Play</b> previews it.</p>' },
            { target: '#toolstrip', title: 'Elements',
              text: '<p><b>Panel</b> (frames, shapes, icons, your pictures), <b>Button</b>, <b>Text</b>, <b>Player Head</b>, <b>Player Model</b>, <b>Item / 3D Model</b>, <b>Input Box</b>, <b>Inline Control</b> (slider, switch, drop-down…), <b>Crate Roulette</b>, <b>Map</b>, <b>Scroll Area</b> and <b>Smart Block</b> (ready-made shop cards).</p>'
                  + '<p>Below: <b>Menu from Template</b> and <b>Cursor &amp; in-game settings</b>.</p>' },
            { target: '#toolstrip [data-cmd="add-button"]', title: 'Add a button',
              text: '',
              action: { hint: 'Click the <b>Button</b> tool (or press B).',
                        start() { this.n = countOf('#gs-layer-list > li[data-id]'); },
                        done() { return countOf('#gs-layer-list > li[data-id]') > this.n; },
                        auto() { click('#toolstrip [data-cmd="add-button"]'); } } },
            { target: () => [gsField('Name'), gsField('X'), gsField('H'), gsField('Lock on canvas', true)], title: 'Name and placement',
              text: '<p><b>Name</b> shows in Layers. <b>X</b>, <b>Y</b>, <b>W</b>, <b>H</b> are the exact position and size. <b>Lock on canvas</b> stops accidental dragging.</p>' },
            { target: () => gsSection('Look'), title: 'Look',
              text: '<p>How the button is drawn: a <b>Button</b> style, a <b>Shape</b>, an <b>Icon</b>, your own <b>Picture</b> (with a hover picture), or <b>None</b> for an invisible click area. Pick a style and colour below.</p>' },
            { target: () => gsSection('Toggle Switch', true), title: 'Toggle switch',
              text: '<p>Turns the button into an ON / OFF switch stored in a variable. It can read its state from a PlaceholderAPI value.</p>' },
            { target: () => gsSection('Label'), title: 'Label',
              text: '<p>The button text, its colour, size and shadow. Placeholders like <code>%player_name%</code> work here.</p>' },
            { target: () => $$('#gs-props .gs-prop-tab')[1], title: 'Actions',
              text: '<p>What happens when the button is clicked.</p>',
              action: { hint: 'Click the <b>Actions</b> tab.',
                        done() { const t = $$('#gs-props .gs-prop-tab')[1]; return !!t && t.classList.contains('active'); },
                        auto() { click($$('#gs-props .gs-prop-tab')[1]); } } },
            { target: () => gsSection('Quick Navigation'), title: 'Quick Navigation',
              text: '<p>One-click links: back, next page, previous page or close. <b>+ New page</b> creates a page and links to it, <b>+ Ask Confirm</b> adds a "Are you sure?" step.</p>' },
            { target: () => gsSection('Click / Submit Actions'), title: 'Click actions',
              text: '<p><b>+ Add Action…</b> adds steps that run in order: open a menu, run a command as the player or the console, send a message, play a sound, give an item, take money, check a placeholder condition and more.</p>'
                  + '<p><b>&lt;/&gt; Raw</b> edits them as text, <b>{ }</b> inserts placeholders. Tick <b>Close the menu after clicking</b> if needed.</p>' },
            { target: () => $$('#gs-props .gs-prop-tab')[2], title: 'Effects',
              text: '<p>How the button reacts to the cursor.</p>',
              action: { hint: 'Click the <b>Effects</b> tab.',
                        done() { const t = $$('#gs-props .gs-prop-tab')[2]; return !!t && t.classList.contains('active'); },
                        auto() { click($$('#gs-props .gs-prop-tab')[2]); } } },
            { target: '#gs-props', title: 'Effects',
              text: '<p><b>Detail in game</b> and <b>Animated picture</b> for the look, a <b>Hover sound</b>, and a <b>Tooltip</b> that pops up on hover (Java).</p>'
                  + '<p><b>PAPI Visibility</b> shows the element only when a placeholder matches. <b>Motion</b> animates it when it appears, in a loop, on hover or on click; <b>Play</b> or <b>Preview</b> shows it.</p>' },
            { target: '#gs-layers-panel', title: 'Layers',
              text: '<p>Every element on the page. Click to select, arrows to bring forward or send back, the eye to hide while editing.</p>' },
            { target: ['#gs-btn-grid', '#gs-btn-preview'], title: 'Snap and Preview',
              text: '<p><b>Snap</b> (G) keeps positions on a 4 px grid. <b>Preview</b> (P) lets you hover and click like a player, including actions and page links.</p>' },
            { target: '#gs-platform', title: 'Java and Bedrock',
              text: '<p>Switch to see the menu as each edition shows it: a hologram or cursor screen on Java, a server form on Bedrock.</p>' },
            { target: ['#gs-tabs', '#gs-tab-add'], title: 'GUI sets',
              text: '<p>Each tab is a separate GUI set with its own menus and namespace. <b>+</b> opens a new one.</p>' },
            { target: '#toolstrip [data-cmd="templates"]', title: 'Menu from Template',
              text: '<p>Let\'s look at the ready-made menus. Nothing is replaced unless you press Create.</p>',
              action: { hint: 'Click <b>Menu from Template</b> (or press M).',
                        done() { return !!visibleModal('.gs-modal'); },
                        auto() { click('#toolstrip [data-cmd="templates"]'); } } },
            { target: '.gs-modal .gs-tpl-tabs', title: 'Sets and single pages',
              text: '<p><b>Complete Sets</b> are several linked menus (hub, shop, warps, profile…). <b>Single Page &amp; Colour Kits</b> are one page at a time.</p>' },
            { target: '.gs-modal .gs-tpl-left', title: 'Template list',
              text: '<p>Each set shows its style, what it needs (some work with plugins like zAuctionHouse or AuraSkills) and how many pages it has.</p>' },
            { target: ['.gs-modal .gs-tpl-stage', '#gs-tpl-pages'], title: 'Preview',
              text: '<p>Move the mouse over the preview to see hover effects. The pills below are the pages in the set; click one to preview it.</p>' },
            { target: '.gs-modal .gs-tpl-opts', title: 'Options',
              text: '<p><b>Replace project menus</b> starts fresh, <b>Append</b> adds the pages and fixes their links. You can also turn on full screen and animations.</p>' },
            { target: '.gs-modal .gs-window-foot', title: 'Close the window',
              text: '<p><b>Create</b> builds the menus. For now, cancel.</p>',
              action: { hint: 'Click <b>Cancel</b>.',
                        done() { return !visibleModal('.gs-modal'); },
                        auto() { TOURS.gui.exit(); } } },
            { target: '#optionsbar [data-cmd="export"]', title: 'Export',
              text: '<p>Let\'s look at the export window. Nothing is saved until you press its Export button.</p>',
              action: { hint: 'Click <b>Export</b> (or press Ctrl+E).',
                        done() { return !!visibleModal('.gs-modal'); },
                        auto() { click('#optionsbar [data-cmd="export"]'); } } },
            { target: ['.gs-modal .gs-summary', '.gs-modal .gs-export-list'], title: 'What you get',
              text: '<p>Menus, elements and the Bedrock pack version, then where each file goes: menu files for KaizerCore, the <code>.mcpack</code> for Geyser and the Java pack for your pack plugin.</p>' },
            { target: () => { const m = visibleModal('.gs-modal'); return m ? $$('.gs-fieldset', m).filter(shown) : null; }, title: 'Export options',
              text: '<p><b>Bedrock form slot</b>: every GUI set needs its own slot (16 in all). <b>Geyser server</b>: where Geyser runs. <b>Java resource pack</b>: which pack plugin gets the menu textures, or a separate zip.</p>' },
            { target: '.gs-modal .gs-window-foot', title: 'Close the window',
              text: '<p><b>Export…</b> saves the zip; drop its <code>plugins</code> folder onto your server. For now, cancel.</p>',
              action: { hint: 'Click <b>Cancel</b>.',
                        done() { return !visibleModal('.gs-modal'); },
                        auto() { TOURS.gui.exit(); } } },
            { target: () => [byText('#optionsbar', 'button', 'Save'), $('#gs-btn-live')], title: 'Save and Live',
              text: '<p><b>Save</b> (Ctrl+S) keeps the project. <b>Live</b> sends each change to your server while you edit.</p>' },
            { target: '#menubar .menu:last-of-type', title: END.title,
              text: '<p><b>Help</b> has the GUI Studio Guide (F1), keyboard shortcuts, AI (MCP) setup and this tour.</p>' + END.text }
        ]
    };

    /* ── J2B Pack Converter ── */
    const J2B_TABS = [
        ['chestgui', 'Chest GUI', '<p>Custom chest and inventory backgrounds (the big pictures plugins put behind a chest). Line each one up so it sits right on Bedrock.</p>'],
        ['tooltip', 'Tooltip', '<p>Custom item tooltips (MMOItems and others): the art, text indents and row counts, with a preview.</p>'],
        ['emoji', 'Emoji / Fonts', '<p>Bitmap fonts and emoji from the pack, packed into Bedrock glyph sheets so they show in chat, titles and item names.</p>'],
        ['armor', 'Armor', '<p>Custom armour sets with their worn textures, converted to Bedrock attachables.</p>'],
        ['report', 'Report', '<p>Everything that could not be converted, with the reason. Check it before exporting.</p>']
    ];
    TOURS.j2b = {
        exit() {
            if (shown($('#j2b-zip-guide-modal'))) click('#btn-ok-zip-guide');
            click('#j2b-tabs [data-tab="items"]');
            click('#j2b-left-tabs [data-ltab="features"]');
        },
        steps: [
            { title: 'Welcome to J2B',
              text: '<p>J2B turns a Java resource pack into a Bedrock pack plus Geyser mappings, so Bedrock players see your custom items, armour, blocks, fonts, chest GUIs and 3D models.</p>'
                  + '<p>It reads ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine and BetterModel. This tour walks through every panel.</p>' },
            { target: ['#j2b-namespace', '#j2b-pack-name'], title: 'Namespace and pack name',
              text: '<p><b>Namespace</b> is used for the Bedrock item ids. <b>Pack</b> is the name Bedrock players see in their pack list.</p>' },
            { target: ['#j2b-mapping-ver', '#j2b-geyser-platform'], title: 'Geyser settings',
              text: '<p><b>Mappings</b>: V2 for current Geyser, V1 only for old builds. <b>Platform</b>: where Geyser runs (Spigot / Paper, Velocity, BungeeCord, standalone), so the files go in the right folders.</p>' },
            { target: '#j2b-dropzone', title: 'Sources',
              text: '<p>Add the pack as a <code>.zip</code>, or a folder. Add the plugin\'s config folder too: it tells J2B each item\'s real base item, name, armour and chest GUI offsets.</p>' },
            { target: '#btn-zip-guide', title: 'How to set up the zip',
              text: '<p>This window shows exactly what to put in the zip for each plugin.</p>',
              action: { hint: 'Click the <b>?</b> button.',
                        done() { return shown($('#j2b-zip-guide-modal')); },
                        auto() { click('#btn-zip-guide'); } } },
            { target: '#j2b-zip-guide-modal .j2b-modal-desc', title: 'Pack plus configs',
              text: '<p>The rule for every plugin: its <b>generated pack</b> plus its <b>config folder</b>, in one zip. Keep the plugin\'s own folder name so J2B knows which plugin it is.</p>' },
            { target: '#j2b-zip-guide-modal .j2b-guide-box:nth-child(1)', title: 'Nexo',
              text: '<p><code>pack.zip</code> from <code>plugins/Nexo/pack/</code> and the <code>Nexo/items/</code> folder.</p>' },
            { target: '#j2b-zip-guide-modal .j2b-guide-box:nth-child(2)', title: 'ItemsAdder',
              text: '<p><code>generated.zip</code> from <code>plugins/ItemsAdder/output/</code> and the whole <code>ItemsAdder/contents/</code> folder.</p>' },
            { target: '#j2b-zip-guide-modal .j2b-guide-box:nth-child(3)', title: 'Oraxen',
              text: '<p><code>pack.zip</code> from <code>plugins/Oraxen/pack/</code> and the <code>Oraxen/items/</code> folder.</p>' },
            { target: '#j2b-zip-guide-modal .j2b-guide-box:nth-child(4)', title: 'CraftEngine',
              text: '<p><code>resource_pack.zip</code> from <code>plugins/CraftEngine/generated/</code> and the <code>CraftEngine/resources/</code> folder.</p>' },
            { target: '#j2b-zip-guide-modal .j2b-guide-box:nth-child(5)', title: 'ModelEngine and BetterModel',
              text: '<p>For 3D mobs, add <code>ModelEngine/resource pack.zip</code> (or its folder), optional <code>blueprints/</code>, or <code>BetterModel/build/</code>. Works next to any plugin above.</p>' },
            { target: '#j2b-zip-guide-modal .j2b-guide-box:nth-child(6)', title: 'Custom tooltips',
              text: '<p>Add the whole <code>plugins/MMOItems/</code> folder so tooltip art and text positions are found.</p>' },
            { target: '#btn-ok-zip-guide', title: 'Close the guide',
              text: '',
              action: { hint: 'Click <b>Got it</b>.',
                        done() { return !shown($('#j2b-zip-guide-modal')); },
                        auto() { click('#btn-ok-zip-guide'); } } },
            { target: '#j2b-dropzone', title: 'Add your pack',
              text: '<p>Converting starts by itself as soon as a source is added.</p>',
              action: { hint: 'Click <b>+ Pack (.zip)</b> or <b>+ Folder</b> and pick your files.',
                        skip: 'No pack yet',
                        done() { return countOf('#j2b-source-list > li') > 0; } } },
            { when: () => countOf('#j2b-source-list > li') > 0, target: ['#j2b-source-list', '#j2b-eco-badges'], title: 'Loaded sources',
              text: '<p>Every source you added, and badges for the plugins J2B found inside. The bin button above clears them all.</p>' },
            { target: '.j2b-toggles', title: 'Features',
              text: '<p>What gets converted: animated textures, armour and elytra, custom blocks, bitmap fonts, sounds, MoreRows chests, Bedrock hex colours and small caps.</p>'
                  + '<p>Also: hide wings and backpacks in first person, auto-fit held items, and shorter texture paths for very deep packs.</p>',
              prepare() { click('#j2b-left-tabs [data-ltab="features"]'); } },
            { target: '#opt-icon-size', title: '3D icon size',
              text: '<p>The size of the rendered inventory icons for 3D items: 64 is the default, 128 is sharper, 256 the sharpest but makes the pack bigger. 2D items keep their own texture.</p>' },
            { target: '#j2b-left-tabs [data-ltab="packs"]', title: 'Packs',
              text: '',
              action: { hint: 'Click the <b>Packs</b> tab.',
                        done() { return $('#j2b-left-tabs [data-ltab="packs"]').classList.contains('active'); },
                        auto() { click('#j2b-left-tabs [data-ltab="packs"]'); } } },
            { target: '.j2b-ltab-pane[data-lpane="packs"]', title: 'Extra packs',
              text: '<p><b>Vanilla Default Assets</b>: found from your Minecraft install, or pick a client jar. <b>Merge Bedrock Packs</b>: Bedrock packs merged into the result on export. <b>ModelEngine / BBModel</b>: extra model folders or <code>.bbmodel</code> files.</p>' },
            { target: '#j2b-left-tabs [data-ltab="stats"]', title: 'Stats',
              text: '',
              action: { hint: 'Click the <b>Stats</b> tab.',
                        done() { return $('#j2b-left-tabs [data-ltab="stats"]').classList.contains('active'); },
                        auto() { click('#j2b-left-tabs [data-ltab="stats"]'); } } },
            { target: '#j2b-stats-grid', title: 'What was found',
              text: '<p>Items, 3D models, texture sheets, animated layers, armour, blocks, font glyphs and sounds in the converted pack.</p>' },
            { target: '#j2b-tabs [data-tab="items"]', title: 'Items',
              text: '<p>Every converted item as a grid of icons. Click one to inspect it.</p>',
              prepare() { click('#j2b-left-tabs [data-ltab="features"]'); click('#j2b-tabs [data-tab="items"]'); } },
            { target: '#j2b-item-filters', title: 'Search and filter',
              text: '<p>Find an item by name, id or model. The filter shows only 3D, 2D, animated, armour, ModelEngine bones, or the items you excluded.</p>' },
            { target: '#dock .j2b-preview-panel', title: '3D Preview',
              text: '<p>The selected item in 3D: drag to rotate, scroll to zoom. <b>Re-Render Icon</b> redraws its inventory icon, <b>Replace PNG…</b> uses your own picture instead.</p>' },
            { target: '#dock .j2b-prop-panel', title: 'Item properties',
              text: '<p>The selected item\'s Bedrock settings: id, display name, base item, how it is held and whether it is included. Changes apply at once.</p>' },
            ...J2B_TABS.map(([tab, title, text]) => ({
                target: () => [$('#j2b-tabs [data-tab="' + tab + '"]'), $('.j2b-pane[data-pane="' + tab + '"]')],
                title, text,
                prepare() { click('#j2b-tabs [data-tab="' + tab + '"]'); }
            })),
            { target: ['#btn-scan', '#btn-convert'], title: 'Re-Scan and Re-Convert',
              text: '<p><b>Re-Scan</b> reads the sources again (after you change files). <b>Re-Convert</b> (F5) applies changed options and redraws the 3D icons.</p>',
              prepare() { click('#j2b-tabs [data-tab="items"]'); } },
            { target: '#btn-export', title: 'Export',
              text: '<p>Saves one zip with the Bedrock <code>.mcpack</code> and the Geyser custom mappings. Copy its contents into your Geyser folder and restart Geyser.</p>' },
            { target: '#menubar .menu:last-of-type', title: END.title,
              text: '<p><b>Help</b> has the zip guide (F1) and this tour. On a server, the <b>KaizerConverter</b> plugin does all of this with <code>/kconvert</code>.</p>' + END.text }
        ]
    };

    /* ── Dialogue Studio ── */
    TOURS.dlg = {
        exit() {
            const m = visibleModal('.dlg-wmodal');
            if (m) click(byText(m, '.dlg-window-foot button', 'Cancel'));
            click('#dlg-insp-tabs [data-itab="page"]');
            click('#dlg-center-view [data-cview="preview"]');
        },
        steps: [
            { title: 'Welcome to Dialogue Studio',
              text: '<p>Write NPC dialogues with pages and player choices. Java shows them as an ActionBar HUD; Bedrock as a typewriter HUD or a choice form.</p>'
                  + '<p>This tour is hands-on: you will add a page and open the style, flow and export views. <b>Ctrl+Z</b> undoes anything.</p>' },
            { target: ['#dlg-id', '#dlg-ns'], title: 'Dialogue id and namespace',
              text: '<p><b>Dialogue</b> is the id used by <code>/kcore dlg start &lt;id&gt;</code>. <b>Namespace</b> keeps its textures apart from other packs.</p>' },
            { target: '#dlg-left-dock', title: 'Pages',
              text: '<p>A dialogue is a list of pages. The one marked <b>Start</b> opens first. The hint at the bottom shows the command to start it in game.</p>' },
            { target: '#dlg-left-dock [data-cmd="add-page"]', title: 'Add a page',
              text: '',
              action: { hint: 'Click <b>+</b> (New page).',
                        start() { this.n = countOf('#dlg-page-list > li'); },
                        done() { return countOf('#dlg-page-list > li') > this.n; },
                        auto() { click('#dlg-left-dock [data-cmd="add-page"]'); } } },
            { target: '#dlg-stage', title: 'Canvas',
              text: '<p>The page as players see it. Click any text to edit it right here; select part of a line to colour it.</p>' },
            { target: () => dlgField('NPC Speaker'), title: 'NPC Speaker',
              text: '<p>Who is talking on this page. Leave it empty to use the default NPC name from <b>Style</b>.</p>',
              prepare() { click('#dlg-insp-tabs [data-itab="page"]'); } },
            { target: () => [dlgField('What the NPC says'), $('#dlg-rich-bar'), $('#inp-page-lines')], title: 'What the NPC says',
              text: '<p>Up to 4 lines. Select text, then use the bar: a colour swatch or your own colour, a <b>Gradient</b> between two colours, <b>B</b>old, <b>I</b>talic, or <b>&lt;/&gt;</b> for raw codes.</p>'
                  + '<p>A warning appears when a line is too long for the box.</p>' },
            { target: '#dlg-flow-switch', title: 'After this page',
              text: '<p><b>Choices</b>: the player picks an answer. <b>Next Page</b>: continue to one page. <b>End</b>: the dialogue closes.</p>' },
            { target: () => $('#dlg-answers-editor .dlg-ans-card') || dlgSection('After this page'), title: 'Player choices',
              text: '<p>With <b>Choices</b> picked, <b>+ Add Choice</b> adds an answer card. In each card, <b>Choice text</b> is the answer. <b>When clicked</b>: go to another page, reply and close, or close. <b>Target page</b> is where it leads.</p>'
                  + '<p><b>Only show if</b> hides it unless a PlaceholderAPI condition matches. <b>Run actions on click</b> runs commands, gives items and so on.</p>' },
            { target: () => [dlgField('Page ID'), dlgField('Run when page opens'), dlgField('Run when page closes')], title: 'Page id and page actions',
              prepare() { const d = $('#dock [data-ipane="page"] details.dlg-adv'); if (d) d.open = true; },
              text: '<p><b>Page ID</b> is what choices link to. Actions can run when the page opens or closes.</p>' },
            { target: '#dlg-insp-tabs [data-itab="style"]', title: 'Style',
              text: '<p>How the whole dialogue looks and behaves.</p>',
              action: { hint: 'Click the <b>Style</b> tab.',
                        done() { return $('#dlg-insp-tabs [data-itab="style"]').classList.contains('active'); },
                        auto() { click('#dlg-insp-tabs [data-itab="style"]'); } } },
            { target: () => [dlgSection('Template'), dlgSection('Default NPC name')], title: 'Template and basics',
              text: '<p><b>Template</b> is the box design (<b>Change…</b> picks another). Then the default NPC name and what to show: nameplate, portrait, background fog, numbered choices, and whether the player can move.</p>' },
            { target: () => dlgSection('Text colors'), title: 'Text colours',
              text: '<p>Colours for the speaker name, the dialogue text, the choices and the selected choice.</p>' },
            { target: () => dlgSection('Custom PNGs'), title: 'Custom PNGs',
              text: '<p>Replace the dialogue frame, portrait frame, NPC avatar, nameplate and answer box with your own pictures.</p>' },
            { target: '#dock [data-ipane="style"] details.dlg-adv', title: 'Advanced settings and sounds',
              prepare() { const d = $('#dock [data-ipane="style"] details.dlg-adv'); if (d) d.open = true; },
              text: '<p><b>Typing ticks</b>: typewriter speed. <b>Auto-close range</b>: walk this far away and it closes. <b>Movement</b> and <b>Bedrock mode</b>, blocking sneak-to-exit or skipping, and sounds for typing, selecting and confirming.</p>' },
            { target: '#dlg-insp-tabs [data-itab="page"]', title: 'Back to the page',
              text: '',
              action: { hint: 'Click the <b>Page</b> tab.',
                        done() { return $('#dlg-insp-tabs [data-itab="page"]').classList.contains('active'); },
                        auto() { click('#dlg-insp-tabs [data-itab="page"]'); } } },
            { target: '#dlg-preview-modes', title: 'Preview per edition',
              text: '<p><b>Java</b>: the ActionBar HUD. <b>Bedrock HUD</b>: the typewriter HUD. <b>Bedrock Form</b>: the choice form at the bottom of the screen.</p>' },
            { target: '#btn-play-test', title: 'Play',
              text: '<p>Test the dialogue like a player: typewriter text and clickable choices. <b>Space</b> starts and stops it.</p>' },
            { target: '#dlg-center-view', title: 'Page Flow',
              text: '<p>See how the pages link together.</p>',
              action: { hint: 'Click <b>Flow</b>.',
                        done() { return shown($('#dlg-flow')); },
                        auto() { click('#dlg-center-view [data-cview="flow"]'); } } },
            { target: '#dlg-flow', title: 'Page Flow',
              text: '<p>Every page is a card and every link an arrow. Drag a <b>●</b> onto a page to link it, drop it on empty space to make a new page, click a line and press <b>Delete</b> to unlink. <b>Auto Layout</b> tidies the cards.</p>' },
            { target: '#dlg-center-view', title: 'Back to the canvas',
              text: '',
              action: { hint: 'Click <b>Canvas</b>.',
                        done() { return !shown($('#dlg-flow')); },
                        auto() { click('#dlg-center-view [data-cview="preview"]'); } } },
            { target: '#optionsbar [data-cmd="templates"]', title: 'Templates',
              text: '<p>Start from a ready-made RPG dialogue (M).</p>' },
            { target: '#optionsbar [data-cmd="export"]', title: 'Export',
              text: '<p>Let\'s look at the export window. Nothing is saved until you press its Export button.</p>',
              action: { hint: 'Click <b>Export</b> (or press Ctrl+E).',
                        done() { return !!visibleModal('.dlg-wmodal'); },
                        auto() { click('#optionsbar [data-cmd="export"]'); } } },
            { target: ['.dlg-wmodal .dlg-summary', '.dlg-wmodal .dlg-export-list'], title: 'What you get',
              text: '<p>Pages, choices and template, then where each file goes: the dialogue <code>.yml</code> for KaizerCore, the <code>.mcpack</code> for Geyser and the Java pack for your pack plugin.</p>' },
            { target: () => { const m = visibleModal('.dlg-wmodal'); return m ? $$('.dlg-fieldset', m).filter(shown) : null; }, title: 'Export options',
              text: '<p><b>Geyser server</b>: where Geyser runs. <b>Java resource pack</b>: which pack plugin gets the textures (and the command to reload it), or the zip only.</p>' },
            { target: '.dlg-wmodal .dlg-window-foot', title: 'Close the window',
              text: '<p><b>Export…</b> saves the zip. For now, cancel.</p>',
              action: { hint: 'Click <b>Cancel</b>.',
                        done() { return !visibleModal('.dlg-wmodal'); },
                        auto() { TOURS.dlg.exit(); } } },
            { target: () => [byText('#optionsbar', 'button', 'Save'), byText('#optionsbar', 'button', 'Import')], title: 'Save and Import',
              text: '<p><b>Save</b> (Ctrl+S) keeps the dialogue; <b>File &gt; Auto Save</b> saves every change. <b>Import</b> reads LuxDialogues <code>.yml</code> files.</p>' },
            { target: '#menubar .menu:last-of-type', ...END }
        ]
    };

    /* ───────────── engine ───────────── */

    function workspace() {
        const page = (location.pathname.split('/').pop() || 'index.html').toLowerCase();
        if (page.startsWith('gui')) return 'gui';
        if (page.startsWith('j2b')) return 'j2b';
        if (page.startsWith('dialogue')) return 'dlg';
        return 'hud';
    }

    function storeGet(k) { try { return localStorage.getItem(k); } catch (_) { return null; } }
    function storeSet(k, v) { try { localStorage.setItem(k, v); } catch (_) { /* private mode */ } }

    let state = null;

    function el(tag, cls, html) {
        const n = document.createElement(tag);
        if (cls) n.className = cls;
        if (html != null) n.innerHTML = html;
        return n;
    }

    /** The step's target as a list of elements (selector, list of selectors/elements, or a function). */
    function targets(t) {
        if (!t) return [];
        if (typeof t === 'function') {
            try { t = t(); } catch (_) { return []; }
        }
        const list = [].concat(t).flat();
        return list.map(x => (typeof x === 'string' ? $(x) : x)).filter(n => n && shown(n) && getComputedStyle(n).visibility !== 'hidden');
    }

    function boxOf(nodes) {
        if (!nodes.length) return null;
        const rs = nodes.map(n => n.getBoundingClientRect());
        return {
            left: Math.min(...rs.map(r => r.left)), top: Math.min(...rs.map(r => r.top)),
            right: Math.max(...rs.map(r => r.right)), bottom: Math.max(...rs.map(r => r.bottom))
        };
    }

    function closeMenus() {
        document.querySelectorAll('.menu.open').forEach(m => m.classList.remove('open'));
    }

    function start(ws) {
        const tour = TOURS[ws || workspace()];
        if (!tour || !tour.steps.length) return;
        if (state) finish(false);
        closeMenus();
        // Four panels around the outlined part plus one over it; the one over it is removed on "do" steps.
        const shades = ['top', 'left', 'right', 'bottom', 'hole'].map(k => el('div', 'kz-tour-shade kz-tour-shade-' + k));
        const spot = el('div', 'kz-tour-spot');
        const card = el('div', 'kz-tour-card');
        card.setAttribute('role', 'dialog');
        card.setAttribute('aria-live', 'polite');
        card.innerHTML =
            '<div class="kz-tour-head"><span class="kz-tour-title"></span><span class="kz-tour-count"></span></div>'
            + '<div class="kz-tour-body"></div>'
            + '<div class="kz-tour-do" hidden></div>'
            + '<div class="kz-tour-progress"><span></span></div>'
            + '<div class="kz-tour-foot">'
            + '<button type="button" class="kz-tour-btn link" data-tour="end">End tour</button>'
            + '<span class="kz-tour-fill"></span>'
            + '<button type="button" class="kz-tour-btn" data-tour="back">Back</button>'
            + '<button type="button" class="kz-tour-btn" data-tour="skip-step" hidden></button>'
            + '<button type="button" class="kz-tour-btn" data-tour="auto" hidden>Do it for me</button>'
            + '<button type="button" class="kz-tour-btn primary" data-tour="next">Next</button></div>';
        document.body.append(...shades, spot, card);
        state = { ws: ws || workspace(), tour, steps: tour.steps, i: 0, dir: 1, shades, spot, card, waiting: false, timer: 0 };
        card.addEventListener('click', e => {
            const b = e.target.closest('[data-tour]');
            if (!b) return;
            const k = b.dataset.tour;
            if (k === 'next' || k === 'skip-step') go(1);
            else if (k === 'back') go(-1);
            else if (k === 'auto') doItForMe();
            else finish(true);
        });
        window.addEventListener('keydown', onKey, true);
        window.addEventListener('resize', place);
        state.timer = setInterval(tick, 200);
        enter();
    }

    function go(delta) {
        if (!state) return;
        let next = state.i + delta;
        // Steps with when() are left out where they cannot work (e.g. the code view outside the desktop app).
        const usable = n => { const s = state.steps[n]; try { return !s.when || s.when(); } catch (_) { return false; } };
        while (next >= 0 && next < state.steps.length && !usable(next)) next += delta;
        if (next < 0) return;
        if (next >= state.steps.length) { finish(true); return; }
        state.i = next;
        state.dir = delta;
        enter();
    }

    function finish(markDone) {
        if (!state) return;
        const { tour } = state;
        if (markDone) storeSet(STORE_PREFIX + state.ws, 'done');
        clearInterval(state.timer);
        state.shades.forEach(s => s.remove());
        state.spot.remove();
        state.card.remove();
        window.removeEventListener('keydown', onKey, true);
        window.removeEventListener('resize', place);
        state = null;
        try { if (tour.exit) tour.exit(); } catch (_) { /* best effort */ }
    }

    function doItForMe() {
        const a = state && state.steps[state.i].action;
        if (!a || !a.auto) return;
        try { a.auto.call(a); } catch (_) { /* the poll below decides */ }
    }

    function onKey(e) {
        if (!state) return;
        const k = e.key;
        if (k === 'Escape') { finish(true); e.preventDefault(); e.stopPropagation(); return; }
        // On a "do" step the app keeps its keys (typing, shortcuts); the tour only listens for Esc.
        if (state.waiting) return;
        const focused = document.activeElement;
        if (k === 'Enter' && focused && focused.dataset && focused.dataset.tour && state.card.contains(focused)) focused.click();
        else if (k === 'ArrowRight' || k === 'Enter') go(1);
        else if (k === 'ArrowLeft') go(-1);
        // Every other key stays with the tour, so app shortcuts (F, M, Space...) do not fire behind it.
        if (k !== 'Tab') { e.preventDefault(); e.stopPropagation(); }
    }

    /** Runs when a step is shown: prepares the screen, scrolls the target into view, draws the card. */
    function enter() {
        const step = state.steps[state.i];
        const a = step.action;
        try { if (step.prepare) step.prepare(); } catch (_) { /* keep going */ }
        // Going back over a "do" step only explains it again; it was already done.
        state.waiting = !!a && state.dir > 0;
        if (state.waiting && a.start) { try { a.start.call(a); } catch (_) { /* ignore */ } }
        render();
        setTimeout(() => {
            if (!state) return;
            const nodes = targets(step.target);
            if (nodes[0]) nodes[0].scrollIntoView({ block: 'nearest', inline: 'nearest' });
            place();
        }, 60);
    }

    function render() {
        const { steps, i, card, waiting } = state;
        const step = steps[i];
        const a = step.action;
        card.querySelector('.kz-tour-title').textContent = step.title;
        card.querySelector('.kz-tour-count').textContent = (i + 1) + ' / ' + steps.length;
        card.querySelector('.kz-tour-body').innerHTML = step.text || '';
        card.querySelector('.kz-tour-body').hidden = !step.text;
        const doBox = card.querySelector('.kz-tour-do');
        doBox.hidden = !(a && waiting);
        if (a && waiting) doBox.innerHTML = '<span class="kz-tour-arrow">&#8594;</span> ' + a.hint;
        card.querySelector('.kz-tour-progress span').style.width = Math.round(((i + 1) / steps.length) * 100) + '%';
        card.querySelector('[data-tour="back"]').hidden = i === 0;
        const next = card.querySelector('[data-tour="next"]');
        next.hidden = !!(a && waiting);
        next.textContent = i === steps.length - 1 ? 'Finish' : 'Next';
        card.querySelector('[data-tour="auto"]').hidden = !(a && waiting && a.auto);
        const skip = card.querySelector('[data-tour="skip-step"]');
        skip.hidden = !(a && waiting && a.skip);
        if (a && a.skip) skip.textContent = a.skip;
        card.querySelector('[data-tour="end"]').hidden = i === steps.length - 1;
        state.shades[4].style.display = waiting ? 'none' : '';
        const focus = card.querySelector(waiting ? (a.auto ? '[data-tour="auto"]' : '[data-tour="end"]') : '[data-tour="next"]');
        if (focus && !focus.hidden) focus.focus();
    }

    function tick() {
        if (!state) return;
        place();
        const a = state.steps[state.i].action;
        if (state.waiting && a) {
            let done = false;
            try { done = !!a.done.call(a); } catch (_) { done = false; }
            if (done) {
                state.waiting = false;
                const at = state.i;
                setTimeout(() => { if (state && state.i === at) go(1); }, 350);
            }
        }
    }

    /** Puts the outline on the step's target and the card beside it (centred when there is none). */
    function place() {
        if (!state) return;
        const { steps, i, spot, card, shades } = state;
        const vw = window.innerWidth, vh = window.innerHeight;
        const cw = card.offsetWidth, ch = card.offsetHeight;
        const r = boxOf(targets(steps[i].target));
        const [top, left, right, bottom, hole] = shades;
        if (!r) {
            spot.style.display = 'none';
            setBox(top, 0, 0, vw, vh);
            [left, right, bottom, hole].forEach(s => setBox(s, 0, 0, 0, 0));
            top.classList.add('dim');
            card.style.left = Math.round((vw - cw) / 2) + 'px';
            card.style.top = Math.round((vh - ch) / 2) + 'px';
            return;
        }
        top.classList.remove('dim');
        spot.style.display = '';
        const box = {
            left: Math.max(2, r.left - PAD), top: Math.max(2, r.top - PAD),
            right: Math.min(vw - 2, r.right + PAD), bottom: Math.min(vh - 2, r.bottom + PAD)
        };
        setBox(spot, box.left, box.top, box.right - box.left, box.bottom - box.top);
        setBox(top, 0, 0, vw, box.top);
        setBox(bottom, 0, box.bottom, vw, vh - box.bottom);
        setBox(left, 0, box.top, box.left, box.bottom - box.top);
        setBox(right, box.right, box.top, vw - box.right, box.bottom - box.top);
        setBox(hole, box.left, box.top, box.right - box.left, box.bottom - box.top);

        const clampX = x => Math.min(Math.max(12, x), vw - cw - 12);
        const clampY = y => Math.min(Math.max(12, y), vh - ch - 12);
        const midX = (box.left + box.right) / 2 - cw / 2;
        const midY = (box.top + box.bottom) / 2 - ch / 2;
        const options = [
            { ok: vw - box.right >= cw + GAP + 12, x: box.right + GAP, y: clampY(midY) },
            { ok: box.left >= cw + GAP + 12, x: box.left - GAP - cw, y: clampY(midY) },
            { ok: vh - box.bottom >= ch + GAP + 12, x: clampX(midX), y: box.bottom + GAP },
            { ok: box.top >= ch + GAP + 12, x: clampX(midX), y: box.top - GAP - ch }
        ];
        // Wide targets (bars, dialogs) read better with the card above or below them.
        if (box.right - box.left > vw * 0.45) options.push(options.shift(), options.shift());
        const pick = options.find(o => o.ok) || { x: clampX(vw - cw - 24), y: clampY(vh - ch - 24) };
        card.style.left = Math.round(pick.x) + 'px';
        card.style.top = Math.round(pick.y) + 'px';
    }

    function setBox(n, x, y, w, h) {
        n.style.left = x + 'px';
        n.style.top = y + 'px';
        n.style.width = Math.max(0, w) + 'px';
        n.style.height = Math.max(0, h) + 'px';
    }

    function init() {
        document.addEventListener('click', e => {
            const b = e.target.closest('[data-tour-start]');
            if (!b) return;
            e.preventDefault();
            closeMenus();
            start(workspace());
        });
        const ws = workspace();
        if (storeGet(STORE_PREFIX + ws) !== 'done') {
            // Let the workspace finish building its panels first.
            setTimeout(() => { if (!state) start(ws); }, 1200);
        }
    }

    window.KzTour = {
        start,
        tours: TOURS,
        reset(ws) { storeSet(STORE_PREFIX + (ws || workspace()), ''); }
    };

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
