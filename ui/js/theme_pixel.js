/* Pixel theme switch: View > Pixel Theme turns css/theme_pixel.css on or off.
   On by default; stored in localStorage ('default' disables it) and applies to every workspace.
   Loaded in <head> so the page never flashes the other theme first.

   The pixel font is only sharp when one of its pixels covers a whole number of screen pixels
   (its glyphs sit on an 8-per-em grid). So the two pixel text sizes are worked out here from
   the display scale: --kz-px-sm (buttons, tabs, switches) and --kz-px-lg (titles). */
(function () {
    'use strict';
    const KEY = 'kzTheme';
    const root = document.documentElement;

    function isOn() {
        try { return localStorage.getItem(KEY) !== 'default'; } catch (_) { return true; }
    }

    /** CSS size whose font pixel is a whole number of device pixels, closest to `target` CSS px. */
    function crisp(target, minScale) {
        const dpr = window.devicePixelRatio || 1;
        const k = Math.max(minScale, Math.round((target * dpr) / 8));
        return (8 * k) / dpr + 'px';
    }
    function sizeText() {
        root.style.setProperty('--kz-px-sm', crisp(10.5, 1));
        root.style.setProperty('--kz-px-lg', crisp(18, 2));
    }

    function apply(on) {
        root.classList.toggle('kz-pixel', on);
        if (on) sizeText();
        document.querySelectorAll('[data-theme-pixel]').forEach(b => b.classList.toggle('checked', on));
    }

    apply(isOn());
    // Moving the window to a screen with another scale changes devicePixelRatio.
    window.addEventListener('resize', () => { if (root.classList.contains('kz-pixel')) sizeText(); });

    document.addEventListener('DOMContentLoaded', () => {
        apply(isOn());
        document.addEventListener('click', e => {
            const b = e.target.closest('[data-theme-pixel]');
            if (!b) return;
            e.preventDefault();
            const on = !root.classList.contains('kz-pixel');
            try { localStorage.setItem(KEY, on ? 'pixel' : 'default'); } catch (_) { /* private mode */ }
            apply(on);
            document.querySelectorAll('.menu.open').forEach(m => m.classList.remove('open'));
        });
    });
})();
