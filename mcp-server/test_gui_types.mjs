// Regression tests for the GUI element-type drift between
// ui/js/guistudio/gs_model.js and mcp-server/studio_bridge.mjs.
// Bug fixed: 'control' and 'map' were missing from the bridge TYPES list, so
// normalizeProject() silently dropped them and newElement() coerced them to 'image'.
// Run: node mcp-server/test_gui_types.mjs   (no external dependencies)

import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { TYPES, newElement, newProject, newMenu, normalizeProject, validateProject } from './studio_bridge.mjs';
import { ProjectStorage } from './storage.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));

// 1. 'control' and 'map' are valid element types in the bridge ----------------
assert.ok(TYPES.includes('control'), 'TYPES must include control');
assert.ok(TYPES.includes('map'), 'TYPES must include map');

// Drift guard: the bridge list must stay identical (same order) to gs_model.js
const uiModelPath = path.join(HERE, '..', 'ui', 'js', 'guistudio', 'gs_model.js');
if (fs.existsSync(uiModelPath)) {
  const src = fs.readFileSync(uiModelPath, 'utf8');
  const m = /const TYPES = \[([^\]]+)\]/.exec(src);
  assert.ok(m, 'could not find TYPES in gs_model.js');
  const uiTypes = m[1].split(',').map((s) => s.trim().replace(/^['"]|['"]$/g, ''));
  assert.deepEqual(TYPES, uiTypes, 'studio_bridge.mjs TYPES drifted from gs_model.js TYPES');
} else {
  console.warn('note: ui/js/guistudio/gs_model.js not found, skipping TYPES drift check');
}

// 2. newElement keeps the requested type -------------------------------------
const control = newElement('control');
assert.equal(control.type, 'control', 'newElement("control") must not coerce to image');
assert.equal(control.controlKind, 'slider');
assert.equal(control.varName, 'density');
assert.ok(Array.isArray(control.choices) && control.choices.length > 0);

const map = newElement('map');
assert.equal(map.type, 'map', 'newElement("map") must not coerce to image');
assert.equal(map.mapMode, 'area');
assert.equal(map.mapViewCells, 24);

// unknown types still fall back to 'image' (existing behaviour preserved)
assert.equal(newElement('bogus').type, 'image');
assert.equal(newElement('image').type, 'image');

// 3. normalizeProject keeps control/map elements and fixes their fields ------
const project = newProject('typetest');
project.menus[0].elements = [
  { id: 'c1', type: 'control', x: 10, y: 10, w: 136, h: 18, controlKind: 'dropdown', varName: 'range', defaultValue: '32 Blocks', choices: '16 Blocks\n32 Blocks\n64 Blocks', min: 0, max: 100, step: 1 },
  { id: 'm1', type: 'map', x: 200, y: 20, w: 128, h: 128, mapMode: 'world', mapCenter: 'point', mapWorld: 'world', mapX: 100, mapZ: -50, mapBlocksPerCell: 4, mapShape: 'circle' },
  { id: 'x1', type: 'not_a_real_type', x: 0, y: 0 },
];

const norm = normalizeProject(project);
const els = norm.menus[0].elements;
assert.equal(els.length, 2, `control/map must survive normalize, got ${els.map((e) => e.type)}`);
assert.equal(els[0].type, 'control');
assert.equal(els[1].type, 'map');

// control fields normalized like the app does
const nc = els[0];
assert.equal(nc.controlKind, 'dropdown');
assert.deepEqual(nc.choices, ['16 Blocks', '32 Blocks', '64 Blocks'], 'choices string must split into an array');
assert.equal(nc.unit, '', 'unit only applies to slider/stepper');
assert.equal(nc.skin, 'smooth');
assert.equal(nc.remember, false);
assert.ok(Array.isArray(nc.onActions) && Array.isArray(nc.offActions) && Array.isArray(nc.actions));

// map fields normalized like the app does
const nm = els[1];
assert.equal(nm.mapMode, 'world');
assert.equal(nm.mapCenter, 'point');
assert.equal(nm.mapWorld, 'world');
assert.equal(nm.mapBlocksPerCell, 4);
assert.equal(nm.mapShape, 'circle');
assert.equal(nm.mapViewCells, 24, 'mapViewCells is fixed at 24 (Bedrock big map)');

// a control with a bad kind falls back to slider
const badKind = normalizeProject(Object.assign(newProject('t2'), {
  menus: [Object.assign(newMenu('m', 'M'), { elements: [{ id: 'c2', type: 'control', controlKind: 'weird' }] })],
})).menus[0].elements[0];
assert.equal(badKind.controlKind, 'slider');
assert.equal(badKind.unit, '%', 'slider keeps its default unit');

// roulette spin time keeps the app's 1..60 s range (the bridge used to cut it to 15 s)
const roul = normalizeProject(Object.assign(newProject('t3'), {
  menus: [Object.assign(newMenu('m', 'M'), { elements: [{ id: 'r1', type: 'roulette', durationSec: 30 }, { id: 'r2', type: 'roulette', durationSec: 90 }] })],
})).menus[0].elements;
assert.equal(roul[0].durationSec, 30, 'a 30 s roulette must stay 30 s');
assert.equal(roul[1].durationSec, 60, 'roulette durationSec is capped at 60 like the app');

// validation does not reject elements for their type
const problems = validateProject(norm).filter((v) => /type/i.test(v.msg));
assert.equal(problems.length, 0, `validateProject must not flag control/map by type: ${JSON.stringify(problems)}`);

// 4. Offline path: raw project file -> load -> normalize -> save -------------
// This is the exact sequence index.mjs runs for offline ops (loadGuiNormalized
// + guiStorage.updateProject) that used to delete control/map elements.
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'kaizer-gui-types-test-'));
try {
  const storage = new ProjectStorage(tmp);
  const raw = newProject('roundtrip');
  raw.menus[0].elements = [
    { id: 'c1', type: 'control', x: 10, y: 10, w: 136, h: 18, controlKind: 'switch', varName: 'enabled', defaultValue: 'on', remember: true, applyOnJoin: true },
    { id: 'm1', type: 'map', x: 200, y: 20, w: 128, h: 128 },
  ];
  const rec = storage.createProject('Type RT', raw);

  const loaded = storage.getProject(rec._id);
  const data = normalizeProject(loaded.data);          // loadGuiNormalized equivalent
  storage.updateProject(rec._id, rec.name, data);      // save back

  const saved = storage.readRaw(rec._id);
  const savedTypes = saved.data.menus[0].elements.map((e) => e.type);
  assert.deepEqual(savedTypes, ['control', 'map'], `offline load+save must keep control/map, got ${savedTypes}`);
  const sc = saved.data.menus[0].elements[0];
  assert.equal(sc.controlKind, 'switch');
  assert.equal(sc.remember, true);
  assert.equal(sc.applyOnJoin, true);
} finally {
  fs.rmSync(tmp, { recursive: true, force: true });
}

console.log('GUI element-type regression tests passed: control/map survive newElement + normalize + offline save.');
