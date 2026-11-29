// GUI Studio exporter regression test.
// Exports every template set (ui/templates/sets/*.json) to plugin YAML with the app's own code and compares it
// with the snapshots in tests/snapshots/. A change in the YAML fails the test until the snapshots are updated:
//   node tests/studio_export.test.mjs            check
//   node tests/studio_export.test.mjs --update   write new snapshots (after checking the change is intended)
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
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

if (UPDATE) console.log(`\nwrote ${written} snapshot file(s)`);
console.log(`\n${checked} checks, ${failures} failure(s)`);
process.exit(failures ? 1 : 0);
