// Runs GUI Studio's own exporter (ui/js/guistudio/gs_motion.js, gs_model.js, gs_export.js) in Node, so the
// MCP server writes exactly the plugin YAML the app writes (visibility, groups, roulettes, toggles, motion…).
// Only the YAML part is used here: no pictures are drawn, so no canvas is needed.
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const FILES = ['gs_motion.js', 'gs_model.js', 'gs_mouse.js', 'gs_controls.js', 'gs_export.js'];

/** Where the Studio scripts are: next to this file when bundled with the app, ui/js/guistudio in the repo */
function scriptDir() {
  const candidates = [
    process.env.KAIZER_STUDIO_JS_DIR,
    path.join(HERE, 'studio_js'),
    path.join(HERE, '..', 'ui', 'js', 'guistudio'),
  ].filter(Boolean);
  for (const dir of candidates) {
    if (FILES.every((f) => fs.existsSync(path.join(dir, f)))) return dir;
  }
  return null;
}

let cached = null;

/** GS (Model + Export) from the Studio scripts, or null when they can't be found */
export function loadStudio() {
  if (cached) return cached;
  const dir = scriptDir();
  if (!dir) return null;
  const noop = () => {};
  const fakeEl = () => ({ getContext: () => null, style: {}, appendChild: noop, setAttribute: noop, addEventListener: noop });
  const sandbox = {
    console,
    setTimeout, clearTimeout,
    TextEncoder, TextDecoder,
    btoa: (s) => Buffer.from(String(s), 'binary').toString('base64'),
    atob: (s) => Buffer.from(String(s), 'base64').toString('binary'),
    crypto: globalThis.crypto,
    document: { createElement: fakeEl, querySelector: () => null, querySelectorAll: () => [], addEventListener: noop, body: fakeEl() },
    navigator: { userAgent: 'node' },
    localStorage: { getItem: () => null, setItem: noop, removeItem: noop },
    Image: function Image() {},
  };
  sandbox.window = sandbox;
  sandbox.self = sandbox;
  sandbox.globalThis = sandbox;
  const ctx = vm.createContext(sandbox);
  for (const f of FILES) {
    vm.runInContext(fs.readFileSync(path.join(dir, f), 'utf8'), ctx, { filename: f });
  }
  const GS = sandbox.GS;
  if (!GS || !GS.Model || !GS.Export || !GS.Export.buildLive) return null;
  cached = { GS, dir };
  return cached;
}

/**
 * The plugin files for a GUI project: { menus: [{ id, yml }], studio, signature, problems }.
 * Throws the Studio's own validation errors.
 */
export function studioPluginYaml(project) {
  const s = loadStudio();
  if (!s) return null;
  const p = s.GS.Model.normalize(JSON.parse(JSON.stringify(project)));
  const problems = s.GS.Model.validate(p);
  const out = s.GS.Export.buildLive(p);
  return { menus: out.menus, studio: out.studio, signature: out.signature, problems };
}
