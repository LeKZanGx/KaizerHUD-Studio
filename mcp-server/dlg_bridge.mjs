// Dialogue Studio bridge helpers for the MCP server: project shape, validation,
// and offline manipulation of dlg_projects/*.json. Mirrors the editor logic in
// ui/js/dialogue_app.js so offline edits behave exactly like live ones.
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const APP_ID = 'xyz.kaizermc.hudmaker';

/** Dialogue Studio projects folder (`dlg_projects/`), matching Tauri's `app_data_dir`. */
export function resolveDlgProjectsDir() {
  if (process.env.KAIZER_DLG_PROJECTS_DIR) {
    return path.resolve(process.env.KAIZER_DLG_PROJECTS_DIR);
  }
  const home = os.homedir();
  if (process.platform === 'win32') {
    const appData = process.env.APPDATA || path.join(home, 'AppData', 'Roaming');
    return path.join(appData, APP_ID, 'dlg_projects');
  }
  if (process.platform === 'darwin') {
    return path.join(home, 'Library', 'Application Support', APP_ID, 'dlg_projects');
  }
  const xdg = process.env.XDG_DATA_HOME || path.join(home, '.local', 'share');
  return path.join(xdg, APP_ID, 'dlg_projects');
}

export const DLG_THEMES = [
  'royal_kingdom', 'warm_parchment', 'emerald_grove', 'cyber_neon', 'void_arcane', 'frost_citadel',
];

export function newDlgProjectData() {
  return {
    id: 'my_dialogue',
    namespace: 'kzdlg',
    geyserPlatform: 'spigot',
    theme: 'royal_kingdom',
    speaker: 'NPC',
    avatarId: 'royal_kingdom',
    settings: {
      typingSpeed: 1,
      range: 5,
      effect: 'freeze',
      answerNumbers: true,
      preventExit: false,
      preventSkip: false,
      showName: true,
      showPortrait: true,
      backgroundFog: true,
      bedrockMode: 'hybrid',
    },
    sounds: {
      typing: 'block.note_block.hat;0.45;1.5',
      selection: 'ui.button.click;0.6;1.3',
      confirm: 'entity.experience_orb.pickup;0.7;1.2',
    },
    colors: {
      name: '#ffea9f',
      dialogue: '#fff5d6',
      answer: '#fff5d6',
      selected: '#f5c542',
    },
    customTextures: { dialogueBg: '', portraitFrame: '', avatar: '', nameplate: '', answerBg: '' },
    pages: [
      {
        id: 'intro',
        speaker: '',
        lines: ['Hello, traveler!'],
        goto: '',
        preActions: [],
        postActions: [],
        exitActions: [],
        answers: [],
      },
    ],
  };
}

/** Shape a project record read from disk into a complete project (fills missing keys). */
export function normalizeDlgProject(data) {
  const base = newDlgProjectData();
  const p = { ...base, ...(data || {}) };
  p.settings = { ...base.settings, ...(data?.settings || {}) };
  p.sounds = { ...base.sounds, ...(data?.sounds || {}) };
  p.colors = { ...base.colors, ...(data?.colors || {}) };
  p.customTextures = { ...base.customTextures, ...(data?.customTextures || {}) };
  p.pages = (Array.isArray(data?.pages) && data.pages.length ? data.pages : base.pages).map((pg, i) => ({
    id: String(pg.id || `page_${i + 1}`),
    speaker: String(pg.speaker || ''),
    lines: normText(pg.lines).length ? normText(pg.lines) : ['...'],
    goto: String(pg.goto || ''),
    preActions: normText(pg.preActions),
    postActions: normText(pg.postActions),
    exitActions: normText(pg.exitActions),
    answers: (Array.isArray(pg.answers) ? pg.answers : []).map((a, ai) => normAnswer(a, ai)),
  }));
  return p;
}

export function normText(v) {
  if (Array.isArray(v)) return v.map(String);
  if (typeof v === 'string') return v.split(/\r?\n/);
  return [];
}

export function normAnswer(a, i) {
  return {
    id: String(a.id != null ? a.id : i + 1),
    text: String(a.text != null ? a.text : `Choice ${i + 1}`),
    goto: String(a.goto || ''),
    condition: String(a.condition || ''),
    reply: normText(a.reply),
    sound: String(a.sound || 'ui.button.click;0.6;1.2'),
    actions: normText(a.actions),
  };
}

export function applyPageFields(page, fields) {
  if (fields.speaker !== undefined) page.speaker = String(fields.speaker);
  if (fields.lines !== undefined) page.lines = normText(fields.lines);
  if (fields.goto !== undefined) page.goto = String(fields.goto || '');
  if (fields.preActions !== undefined) page.preActions = normText(fields.preActions);
  if (fields.postActions !== undefined) page.postActions = normText(fields.postActions);
  if (fields.exitActions !== undefined) page.exitActions = normText(fields.exitActions);
  if (Array.isArray(fields.answers)) page.answers = fields.answers.map((a, i) => normAnswer(a, i));
}

export function findDlgPage(proj, pageId) {
  const p = (proj.pages || []).find((x) => x.id === pageId);
  if (!p) throw new Error(`Page not found: ${pageId}`);
  return p;
}

export function fixRenamedRefs(proj, oldId, newId) {
  for (const pg of proj.pages || []) {
    if (pg.goto === oldId) pg.goto = newId;
    for (const a of pg.answers || []) {
      if (a.goto === oldId) a.goto = newId;
    }
  }
}

/* ── Validation (same rules as the Studio's export dialog) ── */

function stripColorTags(s) {
  return String(s || '')
    .replace(/&#[0-9a-fA-F]{6}/g, '')
    .replace(/<#[0-9a-fA-F]{6}>/g, '')
    .replace(/#[0-9a-fA-F]{6}/g, '')
    .replace(/&x(&[0-9a-fA-F]){6}/gi, '')
    .replace(/[§&][0-9a-fk-orA-FK-OR]/g, '');
}

export function validateDlgProject(data) {
  const proj = normalizeDlgProject(data);
  const errors = [];
  const warnings = [];
  if (!String(proj.id || '').trim()) errors.push('The dialogue has no ID.');
  const ids = proj.pages.map((p) => p.id);
  const dupes = ids.filter((id, i) => id && ids.indexOf(id) !== i);
  for (const d of new Set(dupes)) errors.push(`Page ID "${d}" is used more than once.`);
  const idSet = new Set(ids);
  const reachable = new Set([ids[0]]);
  proj.pages.forEach((p, i) => {
    const name = p.id || `page ${i + 1}`;
    const targets = [];
    if (p.goto) targets.push(p.goto);
    for (const a of p.answers || []) { if (a.goto) targets.push(a.goto); }
    let broken = false;
    for (const t of targets) {
      if (idSet.has(t)) reachable.add(t);
      else broken = true;
    }
    if (broken) warnings.push(`"${name}" links to a page that does not exist.`);
    if (!(p.lines || []).some((l) => stripColorTags(l).trim())) warnings.push(`"${name}" has no text.`);
    (p.answers || []).forEach((a, ai) => {
      if (!stripColorTags(a.text).trim()) warnings.push(`"${name}" choice ${ai + 1} has no text.`);
    });
    if ((p.answers || []).length && p.goto) warnings.push(`"${name}" has both choices and a goto (the goto is ignored in game).`);
  });
  proj.pages.forEach((p, i) => {
    if (i > 0 && !reachable.has(p.id)) warnings.push(`"${p.id}" is not linked from any page (players can never reach it).`);
  });
  return {
    errors,
    warnings,
    pages: proj.pages.length,
    choices: proj.pages.reduce((n, p) => n + (p.answers || []).length, 0),
    ok: errors.length === 0,
  };
}

/* ── Example dialogues (ui/js/dialogue_examples.js run in Node) ── */

function examplesScriptPath() {
  const candidates = [
    process.env.KAIZER_DLG_EXAMPLES_FILE,
    path.join(HERE, 'studio_js', 'dialogue_examples.js'),
    path.join(HERE, '..', 'ui', 'js', 'dialogue_examples.js'),
  ].filter(Boolean);
  for (const f of candidates) {
    if (fs.existsSync(f)) return f;
  }
  return null;
}

let cachedExamples = null;

/** The bundled example dialogue projects, or [] when the script can't be found. */
export function loadDlgExamples() {
  if (cachedExamples) return cachedExamples;
  const file = examplesScriptPath();
  if (!file) return [];
  const sandbox = { console };
  sandbox.window = sandbox;
  const ctx = vm.createContext(sandbox);
  try {
    vm.runInContext(fs.readFileSync(file, 'utf8'), ctx, { filename: 'dialogue_examples.js' });
  } catch {
    return [];
  }
  const list = Array.isArray(sandbox.DLG_EXAMPLES) ? sandbox.DLG_EXAMPLES : [];
  cachedExamples = list;
  return list;
}
