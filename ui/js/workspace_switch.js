/* ========================================
   HUD ⇄ GUI workspace switch for the HUD editor (index.html).
   GUI Studio lives in gui.html with its own code and projects; this file only
   adds the switch to the title bar and the "Switch to GUI Studio" menu item.
   ======================================== */
(function () {
    'use strict';

    function css() {
        if (document.getElementById('ws-switch-style')) return;
        const st = document.createElement('style');
        st.id = 'ws-switch-style';
        st.textContent =
            '.ws-switch{display:flex;margin-left:12px;padding:2px;gap:2px;background:var(--s-0,#141414);border:1px solid var(--line-soft,#3a3a3a);border-radius:5px;height:22px;align-self:center}' +
            '.ws-switch button{border:none;background:transparent;color:var(--ink-dim,#a3a3a3);font-size:11px;font-weight:600;padding:0 10px;border-radius:3px;cursor:pointer;letter-spacing:.3px}' +
            '.ws-switch button:hover{color:#fff;background:var(--s-5,#3b3b3b)}' +
            '.ws-switch button.active{background:var(--blue,#3a8ee6);color:#fff}';
        document.head.appendChild(st);
    }

    async function goWorkspace(target, label) {
        const dirty = document.body.classList.contains('is-dirty');
        if (dirty) {
            const ask = window.kzConfirm || (m => Promise.resolve(window.confirm(m)));
            if (!(await ask(`You have unsaved HUD changes.\n\nSwitch to ${label} anyway? (Save first with Ctrl+S to keep them.)`))) return;
        }
        window.location.href = target;
    }

    function init() {
        const left = document.querySelector('#titlebar .tb-left');
        if (!left || document.getElementById('ws-switch')) return;
        css();
        const sw = document.createElement('div');
        sw.className = 'ws-switch';
        sw.id = 'ws-switch';
        sw.title = 'Workspace';
        sw.innerHTML = '<button data-ws="hud" class="active" title="HUD editor">HUD</button><button data-ws="gui" title="GUI Studio — cursor menus for Java + Bedrock">GUI</button><button data-ws="j2b" title="J2B Pack Converter — Java to Bedrock resource packs & Geyser mappings">J2B</button><button data-ws="dlg" title="Dialogue Studio — Interactive RPG Dialogues for Java + Bedrock">DLG</button>';
        sw.addEventListener('mousedown', e => e.stopPropagation());
        sw.addEventListener('click', e => {
            const b = e.target.closest('[data-ws]');
            if (!b) return;
            if (b.dataset.ws === 'gui') goWorkspace('gui.html', 'GUI Studio');
            else if (b.dataset.ws === 'j2b') goWorkspace('j2b.html', 'J2B Pack Converter');
            else if (b.dataset.ws === 'dlg') goWorkspace('dialogue.html', 'Dialogue Studio');
        });
        left.appendChild(sw);

        // File menu: "Switch to GUI Studio" & "Switch to J2B Converter"
        const exitBtn = document.querySelector('.menu[data-menu="file"] [data-cmd="exit"]');
        if (exitBtn && !document.querySelector('[data-ws-item]')) {
            const item = document.createElement('button');
            item.setAttribute('data-ws-item', '');
            item.innerHTML = '<span>Switch to GUI Studio</span><kbd></kbd>';
            item.addEventListener('click', () => {
                document.querySelectorAll('.menu.open').forEach(m => m.classList.remove('open'));
                goWorkspace('gui.html', 'GUI Studio');
            });
            exitBtn.parentNode.insertBefore(item, exitBtn);

            const j2bItem = document.createElement('button');
            j2bItem.setAttribute('data-ws-item-j2b', '');
            j2bItem.innerHTML = '<span>Switch to J2B Pack Converter</span><kbd></kbd>';
            j2bItem.addEventListener('click', () => {
                document.querySelectorAll('.menu.open').forEach(m => m.classList.remove('open'));
                goWorkspace('j2b.html', 'J2B Pack Converter');
            });
            exitBtn.parentNode.insertBefore(j2bItem, exitBtn);

            const dlgItem = document.createElement('button');
            dlgItem.setAttribute('data-ws-item-dlg', '');
            dlgItem.innerHTML = '<span>Switch to Dialogue Studio</span><kbd></kbd>';
            dlgItem.addEventListener('click', () => {
                document.querySelectorAll('.menu.open').forEach(m => m.classList.remove('open'));
                goWorkspace('dialogue.html', 'Dialogue Studio');
            });
            exitBtn.parentNode.insertBefore(dlgItem, exitBtn);
        }
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
