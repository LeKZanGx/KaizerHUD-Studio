// GUI Studio exporter regression test.
// Exports every template set (ui/templates/sets/*.json) to plugin YAML with the app's own code and compares it
// with the snapshots in tests/snapshots/. A change in the YAML fails the test until the snapshots are updated:
//   node tests/studio_export.test.mjs            check
//   node tests/studio_export.test.mjs --update   write new snapshots (after checking the change is intended)
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';
import { loadStudio } from '../mcp-server/studio_export.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '..');
const SETS = path.join(ROOT, 'ui', 'templates', 'sets');
const SNAP = path.join(HERE, 'snapshots');
const UPDATE = process.argv.includes('--update');

const studio = loadStudio();
assert.ok(studio, 'GUI Studio scripts could not be loaded');
const { GS } = studio;
const M = GS.Model;

let failures = 0, checked = 0, written = 0;
const fail = (msg) => { failures++; console.error('  FAIL ' + msg); };

function exportSet(file) {
  const raw = JSON.parse(fs.readFileSync(path.join(SETS, file), 'utf8'));
  const p = M.normalize(raw);
  const errors = M.validate(p).filter((x) => x.level === 'error');
  assert.equal(errors.length, 0, `${file}: validation errors\n${errors.map((e) => e.msg).join('\n')}`);
  return { p, out: GS.Export.buildLive(p) };
}

function firstDiff(a, b) {
  const la = a.split('\n'), lb = b.split('\n');
  for (let i = 0; i < Math.max(la.length, lb.length); i++) {
    if (la[i] !== lb[i]) return `line ${i + 1}\n      snapshot: ${lb[i] === undefined ? '(none)' : lb[i].slice(0, 160)}\n      now:      ${la[i] === undefined ? '(none)' : la[i].slice(0, 160)}`;
  }
  return '';
}

for (const file of fs.readdirSync(SETS).filter((f) => f.endsWith('.json')).sort()) {
  const set = file.replace(/\.json$/, '');
  console.log(set);
  const { p, out } = exportSet(file);

  // the same project exports the same way twice (glyph numbers, signature)
  const again = exportSet(file).out;
  if (again.signature !== out.signature) fail(`${set}: pack signature differs between two exports`);

  // Bedrock server_form.json + _ui_defs.json + menu UI schema & control budget check
  checked++;
  const br = GS.Export.inspectBedrockUi(p);
  if (!br.valid) fail(`${set}: Bedrock server_form validation errors: ${br.errors.map((e) => e.msg).join('; ')}`);
  if (br.totalControls <= 0) fail(`${set}: Bedrock server_form produced 0 controls`);

  const files = { 'studio.yml': out.studio };
  out.menus.forEach((m) => { files[`menus/${m.id}.yml`] = m.yml; });
  if (out.menus.length !== p.menus.length) fail(`${set}: ${p.menus.length} pages but ${out.menus.length} menu files`);

  for (const [name, text] of Object.entries(files)) {
    checked++;
    // nothing half-made in the output
    const bad = text.split('\n').find((l) => /\bundefined\b|\bNaN\b|\[object Object\]/.test(l));
    if (bad) fail(`${set}/${name}: suspicious value: ${bad.trim().slice(0, 140)}`);
    const snapFile = path.join(SNAP, set, name);
    if (UPDATE) {
      fs.mkdirSync(path.dirname(snapFile), { recursive: true });
      fs.writeFileSync(snapFile, text, 'utf8');
      written++;
      continue;
    }
    if (!fs.existsSync(snapFile)) { fail(`${set}/${name}: no snapshot (run with --update)`); continue; }
    const want = fs.readFileSync(snapFile, 'utf8').replace(/\r\n/g, '\n');
    if (want !== text) fail(`${set}/${name}: differs from snapshot at ${firstDiff(text, want)}`);
  }
  // snapshot files of pages that are gone
  const dir = path.join(SNAP, set, 'menus');
  if (!UPDATE && fs.existsSync(dir)) {
    for (const f of fs.readdirSync(dir)) if (!files[`menus/${f}`]) fail(`${set}/menus/${f}: snapshot of a page that is no longer exported`);
  }
}

/* groups: the group's conditions reach every member, the project itself is untouched */
{
  const p = M.newProject();
  const m = p.menus[0];
  const a = M.newElement('button', m); a.visibility = [{ papi: '%own%', op: '==', value: '1', invert: false }];
  const b = M.newElement('text', m);
  m.elements.push(a, b);
  M.groupOp(m, { action: 'create', element_ids: [a.id, b.id], visibility: [{ papi: '%vault_rank%', op: '==', value: 'VIP' }] });
  const yml = GS.Export.buildLive(M.normalize(p)).menus[0].yml;
  const vis = yml.split('\n').filter((l) => l.includes('visibility:'));
  checked++;
  if (vis.length !== 2 || !vis.every((l) => l.includes('%vault_rank%'))) fail('groups: both members should carry the group condition');
  if (!vis.some((l) => l.indexOf('%vault_rank%') < l.indexOf('%own%'))) fail('groups: the group condition should come before the element one');
  if (a.visibility.length !== 1) fail('groups: export changed the project');
}

/* repeated group: each copy is its own element, {i} filled in, laid out by step */
{
  const p = M.newProject();
  const m = p.menus[0];
  const t = M.newElement('text', m); Object.assign(t, { id: 'row', x: 10, y: 20, w: 100, h: 12, text: 'Top {i}: %lb_{i}_name%' });
  const b = M.newElement('button', m); Object.assign(b, { id: 'rowbtn', x: 120, y: 20, w: 40, h: 12, label: '#{i}', actions: ['open:profile?rank={i}'] });
  m.elements.push(t, b);
  const g = M.groupOp(m, { action: 'create', element_ids: ['row', 'rowbtn'], visibility: [{ papi: '%lb_{i}_name%', op: '!empty', value: '' }] });
  M.groupOp(m, { action: 'update', group_id: g.group_id, repeat: { count: 3, cols: 1, dy: 16, start: 1 } });
  const yml = GS.Export.buildLive(M.normalize(p)).menus[0].yml;
  checked++;
  const ids = [...yml.matchAll(/^  - id: "?([^"\n]+)"?$/gm)].map((x) => x[1]);
  const want = ['row', 'rowbtn', 'row_r2', 'rowbtn_r2', 'row_r3', 'rowbtn_r3'];
  if (JSON.stringify(ids) !== JSON.stringify(want)) fail(`repeat: element ids ${JSON.stringify(ids)}`);
  for (const k of [1, 2, 3]) {
    if (!yml.includes(`Top ${k}: %lb_${k}_name%`)) fail(`repeat: no text for copy ${k}`);
    if (!yml.includes(`open:profile?rank=${k}`)) fail(`repeat: no action for copy ${k}`);
    if (!yml.includes(`"papi":"%lb_${k}_name%"`)) fail(`repeat: group condition not filled for copy ${k}`);
  }
  if (/\{i\}/.test(yml)) fail('repeat: an unfilled {i} is left');
  if (!/y: 52\b/.test(yml)) fail('repeat: third copy should sit at y 52');
  if (m.elements.length !== 2) fail('repeat: export changed the project');
}

/* components: edit one use, the others follow (keeping their own place) */
{
  const p = M.newProject();
  const a = p.menus[0];
  const b = M.newMenu('shop', 'Shop'); p.menus.push(b);
  const t = M.newElement('text', a); Object.assign(t, { x: 10, y: 10, w: 80, h: 12, text: 'Header' });
  const k = M.newElement('button', a); Object.assign(k, { x: 100, y: 10, w: 30, h: 12, label: 'X', actions: ['close'] });
  a.elements.push(t, k);
  const g = M.groupOp(a, { action: 'create', element_ids: [t.id, k.id] });
  const comp = M.makeComponent(p, a, a.groups.find((x) => x.id === g.group_id));
  const use = M.insertComponent(p, b, comp.id);
  use.elements.forEach((e) => { e.y += 100; });          // the second use sits lower
  M.syncComponents(p, b);                                 // moving a whole use is not an edit
  checked++;
  if (t.text !== 'Header' || use.elements[0].y !== 110) fail('components: moving a use changed something');
  t.text = 'New header'; t.color = '#ff0000';            // edit the first use
  M.syncComponents(p, a);
  const t2 = b.elements.find((e) => e.cid === t.cid);
  if (!t2 || t2.text !== 'New header' || t2.color !== '#ff0000') fail('components: the edit did not reach the other use');
  if (t2 && t2.y !== 110) fail('components: the other use lost its place');
  const extra = M.newElement('text', a); Object.assign(extra, { x: 10, y: 24, w: 60, h: 10, text: 'Sub', group: g.group_id });
  a.elements.push(extra);
  M.syncComponents(p, a);
  if (b.elements.filter((e) => e.group === use.group.id).length !== 3) fail('components: a member added to one use is missing in the other');
  a.elements = a.elements.filter((e) => e !== k);
  M.syncComponents(p, a);
  if (b.elements.some((e) => e.cid === k.cid)) fail('components: a member removed from one use is still in the other');
}

/* Studio preview conditions answer like the plugin's ConditionEval */
{
  const vals = { '%rank%': 'VIP', '%lvl%': '12', '%bal%': '$1,250', '%empty%': '' };
  const resolve = (t) => String(t).replace(/%[^%\s]+%/g, (k) => (k in vals ? vals[k] : k));
  const perm = (n) => n === 'kz.vip';
  const cases = [
    [{ papi: '%rank%', op: '==', value: 'vip' }, true],
    [{ papi: '%rank%', op: '!=', value: 'VIP' }, false],
    [{ papi: '%lvl%', op: '>=', value: '12' }, true],
    [{ papi: '%lvl%', op: '>', value: '12' }, false],
    [{ papi: '%bal%', op: '>=', value: '1000' }, true],
    [{ papi: '%lvl%', op: '==', value: '12.0' }, true],
    [{ papi: '%rank%', op: '<', value: '5' }, false],
    [{ papi: '%rank%', op: 'contains', value: 'ip' }, true],
    [{ papi: '%rank%', op: '!contains', value: 'ip' }, false],
    [{ papi: '%empty%', op: 'empty', value: '' }, true],
    [{ papi: '%rank%', op: '!empty', value: '' }, true],
    [{ papi: 'kz.vip', op: 'perm', value: '' }, true],
    [{ papi: 'kz.mvp', op: 'perm', value: '' }, false],
    [{ papi: '%lvl%', op: '>=', value: '20', invert: true }, true],
    [{ papi: '', op: '==', value: 'x' }, true],
  ];
  cases.forEach(([c, want], i) => {
    checked++;
    if (M.evalCondition(c, resolve, perm) !== want) fail(`condition #${i + 1} ${JSON.stringify(c)} should be ${want}`);
  });
}

/* {bar:} / {countdown:} — the plugin's TextTokens answers the same (checked against the Java code) */
{
  const now = Date.UTC(2026, 10, 29, 7, 7, 33);
  const cases = [
    ['{bar:75/100}', '&a■■■■■■■■&8■■'],
    ['{bar:1,250/2,000:20}', '&a■■■■■■■■■■■■■&8■■■■■■■'],
    ['{bar:5/0:8}', '&8■■■■■■■■'],
    ['{bar:12/10:5:&b|:&7|}', '&b|||||'],
    ['{bar:3/12:12:&#ff8800▮:&8▯}', '&#ff8800▮▮▮&8▯▯▯▯▯▯▯▯▯'],
    ['HP {bar:x/10:4}', 'HP &8■■■■'],
    [`{countdown:${Math.floor(now / 1000) + 3 * 86400 + 5 * 3600}|done}`, '3d 5h'],
    [`{countdown:${Math.floor(now / 1000) + 125}}`, '2m 5s'],
    [`{countdown:${Math.floor(now / 1000) - 5}|Started!}`, 'Started!'],
    ['{countdown:nonsense}', '{countdown:nonsense}'],
  ];
  cases.forEach(([inp, want]) => {
    checked++;
    const got = M.applyTextTokens(inp, now);
    if (got !== want) fail(`text token ${inp}: got "${got}", want "${want}"`);
  });
}

/* Bedrock item pictures: beds use the item icon, and a slot item (shown by a condition) tells the plugin
   which picture was packed for it (the plugin used to guess textures/blocks/red_bed: missing texture) */
{
  // the item picture code only runs in the app (it is not part of the MCP exporter): load it next to it here
  const itemsSrc = fs.readFileSync(path.join(ROOT, 'ui', 'js', 'guistudio', 'gs_items.js'), 'utf8');
  vm.runInNewContext(itemsSrc, { window: { GS }, console, localStorage: { getItem: () => null, setItem: () => {} },
    document: { createElement: () => ({ getContext: () => null, style: {} }), querySelector: () => null, addEventListener: () => {} } });
  assert.ok(GS.Items, 'gs_items.js did not load');
  const tex = (item) => GS.Items.bedrockTexture({ item });
  [['minecraft:red_bed', 'textures/items/bed_red'], ['light_gray_bed', 'textures/items/bed_silver'],
   ['minecraft:golden_apple', 'textures/items/apple_golden']].forEach(([item, want]) => {
    checked++;
    if (tex(item) !== want) fail(`Bedrock texture of ${item}: got ${tex(item)}, want ${want}`);
  });
  const vis = (n) => [{ papi: '%essentials_homes_set%', op: '>=', value: String(n) }];
  const p = M.normalize({ name: 't', namespace: 'kzt', menus: [{ id: 'homes', title: 'Homes', elements: [
    { type: 'item', id: 'icon_a', x: 10, y: 10, w: 24, h: 24, item: 'minecraft:red_bed', bedrockTexture: 'textures/kaizerui/vanilla/red_bed', visibility: vis(1) },
    { type: 'item', id: 'icon_b', x: 40, y: 10, w: 24, h: 24, item: 'minecraft:blue_bed', visibility: vis(2) }] }] });
  const yml = GS.Export.buildLive(p).menus[0].yml;
  const block = (id) => { const i = yml.indexOf(id); if (i < 0) return ''; const j = yml.indexOf('\n  - ', i); return yml.slice(i, j < 0 ? undefined : j); };
  checked++;
  if (!/bedrock-slot: \d+\n\s*bedrock-texture: "?textures\/kaizerui\/vanilla\/red_bed"?/.test(block('icon_a'))) fail('slot item with a packed picture has no bedrock-texture in its menu file:\n' + block('icon_a'));
  checked++;
  if (!/bedrock-slot:/.test(block('icon_b')) || /bedrock-texture/.test(block('icon_b'))) fail('slot item without a packed picture should have a slot and leave the picture to the plugin:\n' + block('icon_b'));
}

/* Bedrock server_form validator catches schema bugs, broken refs, unbalanced bindings, and budget limits */
{
  const badUi = {
    defsJson: JSON.stringify({ ui_defs: ['ui/t/common.json', 'ui/t/missing.json'] }),
    serverFormJson: JSON.stringify({
      namespace: 'server_form',
      main_screen_content: {
        type: 'panel',
        controls: [{ server_form_factory: { type: 'factory', control_ids: { long_form: '@server_form.t_long_form', custom_form: '@server_form.broken_custom' } } }]
      },
      t_long_form: {
        type: 'panel',
        controls: [{ 'bad@kz_t_common.does_not_exist': { type: 'not_a_type', anchor_from: 'nowhere', bindings: [{ binding_type: 'view', source_property_name: '((#title_text = 1)', target_property_name: '#visible' }] } }]
      }
    }),
    files: [{ path: 'ui/t/common.json', text: JSON.stringify({ namespace: 'kz_t_common', solid: { type: 'image' } }) }]
  };
  const r = GS.Export.validateBedrockUi(badUi, { ns: 't' });
  const msgs = r.errors.map((e) => e.msg).join('\n');
  checked++;
  if (r.valid) fail('validateBedrockUi should fail on broken server_form');
  if (!msgs.includes('missing.json')) fail('validateBedrockUi should catch missing _ui_defs entry');
  if (!msgs.includes('custom_form')) fail('validateBedrockUi should catch overwritten custom_form');
  if (!msgs.includes('does_not_exist')) fail('validateBedrockUi should catch undefined @ns.control reference');
  if (!msgs.includes('not_a_type')) fail('validateBedrockUi should catch invalid control type');
  if (!msgs.includes('nowhere')) fail('validateBedrockUi should catch invalid anchor_from');
  if (!msgs.includes('unbalanced parentheses')) fail('validateBedrockUi should catch unbalanced binding parens');
}

/* Shared Bedrock form router: the GUI pack must write exactly what the Dialogue Studio pack writes
   (src-tauri/src/kz_form_router.json, used by dialogue.rs), so GUI + DLG packs work on one server */
{
  const want = JSON.parse(fs.readFileSync(path.join(ROOT, 'src-tauri', 'src', 'kz_form_router.json'), 'utf8'));
  checked++;
  if (JSON.stringify(GS.Export.sharedFormRouter()) !== JSON.stringify(want)) {
    fail('GS.Export.sharedFormRouter() differs from src-tauri/src/kz_form_router.json (Dialogue Studio pack) — GUI + DLG packs would conflict');
  }
  // an old-style pack router (its own long_form) is reported
  const oldUi = {
    defsJson: JSON.stringify({ ui_defs: [] }),
    serverFormJson: JSON.stringify({
      namespace: 'server_form',
      main_screen_content: { type: 'panel', size: ['100%', '100%'], controls: [{ server_form_factory: { type: 'factory', control_ids: { long_form: '@server_form.t_long_form', custom_form: '@server_form.custom_form' } } }] },
      t_long_form: { type: 'panel', size: ['100%', '100%'], controls: [{ v: { type: 'panel', controls: [{ 'long_form@server_form.long_form': {} }] } }] }
    }),
    files: []
  };
  checked++;
  if (!GS.Export.validateBedrockUi(oldUi, { ns: 't' }).errors.some((e) => e.msg.includes('shared KaizerHUD form router'))) {
    fail('validateBedrockUi should report a server_form.json that does not use the shared form router');
  }
}

/* Several GUI sets: each fills only its own router slot (kz_gui_forms, kz_gui_forms_1 …) and stubs the rest,
   so separately installed GUI packs never hide each other; the bundle check catches shared namespace / slot */
{
  const X = GS.Export;
  const mk = (ns, slot) => { const p = M.normalize(M.newProject()); p.namespace = ns; p.settings.bedrockFormSlot = slot; return p; };
  const a = mk('set_a', 0), b = mk('set_b', 5);
  const sf = (p) => JSON.parse(X.bedrockUiFiles(p, (id) => `textures/${p.namespace}_gui/${id}`, () => null, {}).serverFormJson);
  const sa = sf(a), sb = sf(b);
  const branches = Array.from({ length: X.GUI_FORM_SLOTS }, (_, i) => X.guiFormBranch(i));
  checked++;
  if (branches.some((k) => !sa[k] || !sb[k])) fail('every GUI pack must define all 16 router slots');
  checked++;
  if (!Array.isArray(sa.kz_gui_forms.controls) || sa.kz_gui_forms_5.controls) fail('set_a (slot 0) must fill only kz_gui_forms');
  checked++;
  if (!Array.isArray(sb.kz_gui_forms_5.controls) || sb.kz_gui_forms.controls) fail('set_b (slot 5) must fill only kz_gui_forms_5');
  checked++;
  if (JSON.stringify(sa.kz_form_router) !== JSON.stringify(sb.kz_form_router)) fail('the router must be identical in every GUI pack');
  checked++;
  if (X.bundleProblems([a, b]).length) fail('two sets with their own namespace + slot must bundle without problems');
  checked++;
  if (!X.bundleProblems([a, mk('set_a', 3)]).some((e) => e.msg.includes('namespace'))) fail('bundleProblems must catch a shared namespace');
  checked++;
  if (!X.bundleProblems([a, mk('set_c', 0)]).some((e) => e.msg.includes('slot'))) fail('bundleProblems must catch a shared form slot');
  checked++;
  const auto = M.normalize(M.newProject());
  delete auto.settings.bedrockFormSlot;
  const s = X.formSlotOf(auto);
  if (!(Number.isInteger(s) && s >= 0 && s < X.GUI_FORM_SLOTS) || s !== X.formSlotOf(auto)) fail('formSlotOf must pick a stable slot from the namespace');
}

if (UPDATE) console.log(`\nwrote ${written} snapshot file(s)`);
console.log(`\n${checked} checks, ${failures} failure(s)`);
process.exit(failures ? 1 : 0);
