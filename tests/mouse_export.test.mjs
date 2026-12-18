// Real mouse (Minecraft Dialog) export test.
// Verifies flattening, non-overlapping tiles, DlgTable invariants, YAML contract,
// font JSON generation, packSignature sensitivity, and zero leakage into hologram YAML.
//   node tests/mouse_export.test.mjs
import assert from 'node:assert/strict';
import { loadStudio } from '../mcp-server/studio_export.mjs';

const studio = loadStudio();
assert.ok(studio, 'GUI Studio scripts could not be loaded');
const { GS } = studio;
const M = GS.Model;
const X = GS.Export;

const FAKE_PNG_A = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==';
const FAKE_PNG_B = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==';
const FAKE_PNG_C = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==';

function makeProject(mode) {
  const p = M.newProject();
  p.namespace = 'mousetest';
  p.images = {
    bg_panel: { name: 'bg_panel.png', data: FAKE_PNG_A, w: 388, h: 243, res: 1 },
    btn_on: { name: 'btn_on.png', data: FAKE_PNG_B, w: 60, h: 27, res: 1 },
    btn_off: { name: 'btn_off.png', data: FAKE_PNG_C, w: 60, h: 27, res: 1 }
  };
  const m = M.newMenu('shop', 'Server Shop');
  m.javaMode = mode;
  m.width = 388;
  m.height = 243;
  m.mouseClose = 'Exit';
  m.mouseTitle = false;
  m.elements = [
    // 1. Big static panel (> 256 px)
    Object.assign(M.newElement('image', m), { id: 'bg', name: 'Background', x: 0, y: 0, w: 388, h: 243, image: 'bg_panel' }),
    // 2. Very short static strip at y=0 (tests ascent <= height clamping: 7 - 0 > 3)
    Object.assign(M.newElement('image', m), { id: 'thin_top', name: 'Top Line', x: 0, y: 0, w: 40, h: 3, image: 'btn_on' }),
    // 3. Static title text
    Object.assign(M.newElement('text', m), { id: 'title_txt', name: 'Title', x: 16, y: 9, w: 200, h: 12, text: 'Server Shop', color: '#ffd56a', align: 'left' }),
    // 4. Dynamic toggle button with OFF picture
    Object.assign(M.newElement('button', m), {
      id: 'pvp_toggle', name: 'PvP Toggle', x: 18, y: 36, w: 60, h: 27,
      image: 'btn_on', offImage: 'btn_off', label: 'PvP', toggleVar: 'pvp', toggleDefault: true,
      actions: ['message:&aToggled']
    }),
    // 5. Unsupported Map element (should be skipped in Real mouse layers & have no dlg)
    Object.assign(M.newElement('map', m), { id: 'minimap', name: 'Mini Map', x: 250, y: 36, w: 64, h: 64 }),
    // 6. Static button AFTER toggle (flattens into 2nd bg layer, stays clickable, no dlg on element)
    Object.assign(M.newElement('button', m), {
      id: 'close_btn', name: 'Close Button', x: 18, y: 81, w: 60, h: 27,
      image: 'btn_on', label: 'Close', actions: ['close']
    }),
    // 7. Static button face with LIVE label (face into bg, live label as dlg-text)
    Object.assign(M.newElement('button', m), {
      id: 'bal_btn', name: 'Balance Button', x: 90, y: 81, w: 80, h: 27,
      image: 'btn_on', label: '$%vault_eco_balance%', actions: ['message:bal']
    }),
    // 8. Live text element
    Object.assign(M.newElement('text', m), {
      id: 'live_bal', name: 'Balance Text', x: 18, y: 126, w: 200, h: 12,
      text: 'Coins: %vault_eco_balance%', color: '#55ff55', align: 'left'
    }),
    // 9. Player head element (Phase 4c: 8x8 pixel glyphs via kz_px)
    Object.assign(M.newElement('player_head', m), {
      id: 'viewer_head', name: 'Viewer Head', x: 200, y: 126, w: 24, h: 24,
      player: '%player_name%', hat: true
    }),
    // 10. Inline controls (Set A: slider, stepper, segmented, dropdown, switch, checkbox)
    Object.assign(M.newElement('control', m), {
      id: 'ctrl_slider', name: 'Density', controlKind: 'slider', varName: 'density', defaultValue: '70',
      min: 0, max: 100, step: 10, unit: '%', x: 18, y: 162, w: 136, h: 18
    }),
    Object.assign(M.newElement('control', m), {
      id: 'ctrl_dd', name: 'Range', controlKind: 'dropdown', varName: 'range', defaultValue: '32 Blocks',
      choices: ['16 Blocks', '32 Blocks', '64 Blocks'], x: 170, y: 162, w: 96, h: 18
    })
  ];
  p.menus = [m];
  return M.normalize(p);
}

let checks = 0;
function check(cond, msg) {
  checks++;
  assert.ok(cond, msg);
}

// 1. Export Real mouse project
const mp = makeProject('mouse');
const mf = X.pluginFiles(mp);
const shopYml = mf.menus[0].yml;
const mi = mf.mouseMenus.get('shop');

check(mf.hasMouse === true, 'hasMouse should be true');
check(shopYml.includes('\njava-mode: mouse\n'), 'YAML must contain java-mode: mouse');
check(shopYml.includes('\nmouse:\n  width: 388\n  lines: 27\n  close-label: "Exit"\n  title: false\n'), 'mouse block header mismatch');
check(mf.studio.includes('dialog-font: "mousetest:dlg"'), 'studio.yml missing dialog-font');
check(mf.studio.includes('dialog-space-font: "mousetest:dlg_sp"'), 'studio.yml missing dialog-space-font');
check(mf.studio.includes('dialog-text-font: "mousetest:dlg_t"'), 'studio.yml missing dialog-text-font');

// 2. Layer order: bg -> pvp_toggle -> bg (close_btn + bal_btn face) -> bal_btn -> live_bal -> viewer_head -> ctrl_slider -> ctrl_dd
const layerSig = Array.from(mi.layers, l => l.kind === 'bg' ? 'bg' : `el:${l.id}`);
assert.deepEqual(layerSig, ['bg', 'el:pvp_toggle', 'bg', 'el:bal_btn', 'el:live_bal', 'el:viewer_head', 'el:ctrl_slider', 'el:ctrl_dd'], 'Unexpected layer order: ' + JSON.stringify(layerSig));
checks++;

// 3. Per-element YAML sections
function elementBlock(yml, id) {
  const parts = yml.split(/\n  - id: /);
  const found = parts.find(s => s.startsWith(`"${id}"`));
  assert.ok(found, `Element block "${id}" not found in YAML`);
  return found;
}

const toggleBlk = elementBlock(shopYml, 'pvp_toggle');
check(toggleBlk.includes('\n    dlg: ['), 'toggle must have dlg');
check(toggleBlk.includes('\n    dlg-off: ['), 'toggle must have dlg-off');
check(!toggleBlk.includes('\n    dlg-text:'), 'static-label toggle must not have dlg-text');

const liveBlk = elementBlock(shopYml, 'live_bal');
check(!liveBlk.includes('\n    dlg:'), 'live text must not have dlg');
check(liveBlk.includes('\n    dlg-text: {'), 'live text must have dlg-text');

const balBtnBlk = elementBlock(shopYml, 'bal_btn');
check(!balBtnBlk.includes('\n    dlg:'), 'static-face live-label button must not have dlg');
check(balBtnBlk.includes('\n    dlg-text: {'), 'static-face live-label button must have dlg-text');

const staticBtnBlk = elementBlock(shopYml, 'close_btn');
check(!staticBtnBlk.includes('dlg:'), 'static button must not have dlg');
check(!staticBtnBlk.includes('dlg-off:'), 'static button must not have dlg-off');
check(!staticBtnBlk.includes('dlg-text:'), 'static button must not have dlg-text');

const mapBlk = elementBlock(shopYml, 'minimap');
check(!mapBlk.includes('dlg'), 'unsupported map element must not have dlg fields');

const headBlk = elementBlock(shopYml, 'viewer_head');
check(!headBlk.includes('\n    dlg:'), 'player_head must not have dlg tiles');
check(!headBlk.includes('\n    dlg-text:'), 'player_head must not have dlg-text');
check(headBlk.includes('\n    dlg-head: { x: 200, k: 3, rows: ['), 'player_head must emit dlg-head with x=200, k=3');
const headGlyphs = mf.dlgTable.all().filter(g => g.file === 'kz_px');
check(headGlyphs.length === 8, `expected 8 kz_px row glyphs for player_head, got ${headGlyphs.length}`);

const sliderBlk = elementBlock(shopYml, 'ctrl_slider');
check(sliderBlk.includes('\n    control-kind: "slider"'), 'slider must emit control-kind');
check(sliderBlk.includes('\n    dlg-control:'), 'slider must emit dlg-control');
check(sliderBlk.includes('op: "prev"') && sliderBlk.includes('op: "next"') && sliderBlk.includes('op: "set", val: "70"'), 'slider must emit prev, next and step click zones');

const ddBlk = elementBlock(shopYml, 'ctrl_dd');
check(ddBlk.includes('\n    control-kind: "dropdown"'), 'dropdown must emit control-kind');
check(ddBlk.includes('op: "dropdown"'), 'dropdown must emit dropdown click zone');
check(ddBlk.includes('\n      popup:'), 'dropdown must emit popup overlay');
check(ddBlk.includes('value: "32 Blocks"'), 'dropdown popup must include choices');

// 4. Non-overlapping tiles covering exact bounding box, <= 64x64 each
function verifyTiles(box, tiles, label) {
  check(tiles.length > 0, `${label}: expected tiles`);
  let area = 0;
  for (let i = 0; i < tiles.length; i++) {
    const a = tiles[i];
    check(a.w > 0 && a.w <= 64 && a.h > 0 && a.h <= 64, `${label}: tile ${i} exceeds 64x64 (${a.w}x${a.h})`);
    check(a.x >= box.x && a.y >= box.y && a.x + a.w <= box.x + box.w && a.y + a.h <= box.y + box.h, `${label}: tile ${i} outside box`);
    area += a.w * a.h;
    for (let j = i + 1; j < tiles.length; j++) {
      const b = tiles[j];
      const overlap = a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y;
      check(!overlap, `${label}: tiles ${i} and ${j} overlap`);
    }
  }
  check(area === box.w * box.h, `${label}: tile area ${area} != box area ${box.w * box.h}`);
}

mi.layers.forEach((ly, i) => {
  if (ly.kind === 'bg') verifyTiles(ly.box, ly.tiles, `bg[${i}]`);
  else {
    if (ly.on) verifyTiles(ly.on.box, ly.on.tiles, `el:${ly.id}.on`);
    if (ly.off) verifyTiles(ly.off.box, ly.off.tiles, `el:${ly.id}.off`);
    if (ly.extraSpecs) ly.extraSpecs.forEach((sp, si) => verifyTiles(sp.box, sp.tiles, `el:${ly.id}.extra[${si}]`));
  }
});

// 5. DlgTable invariants: ascent <= height everywhere (including short 3px element at y=0), unique code points
const testTable = new X.DlgTable('mousetest');
const shortGlyph = testTable.add('thin_0', 0, 3);
check(shortGlyph.ascent <= shortGlyph.height, `short glyph ascent ${shortGlyph.ascent} > height ${shortGlyph.height}`);

const seenCps = new Set();
for (const g of mf.dlgTable.all()) {
  check(g.ascent <= g.height, `glyph ${g.file}: ascent ${g.ascent} > height ${g.height}`);
  check(!seenCps.has(g.cp), `duplicate code point U+${g.cp.toString(16)}`);
  seenCps.add(g.cp);
}

// 6. Font JSON helpers
const spJson = JSON.parse(X.dlgSpaceFontJson('mousetest'));
check(spJson.providers.length === 2, 'dlg_sp.json must have 2 providers');
check(spJson.providers[0].advances['\uE100'] === 1 && spJson.providers[0].advances['\uE119'] === -512 && spJson.providers[0].advances['\uE120'] === 0.5, 'space advances mismatch');
check(spJson.providers[1].chars[0] === '\uE130' && spJson.providers[1].ascent === 7 && spJson.providers[1].height === 9, 'mark provider mismatch');

for (let s = 0; s <= 8; s++) {
  const tj = JSON.parse(X.dlgTextFontJson(s));
  check(tj.providers[1].ascent === 7 - s, `dlg_t${s}.json ascent mismatch`);
  check(tj.providers[1].chars.length === 16 && tj.providers[1].chars.every(r => r.length === 16), `dlg_t${s}.json chars grid must be 16x16`);
}

// 7. packSignature changes when static text changes in Real mouse
const mp2 = makeProject('mouse');
mp2.menus[0].elements.find(e => e.id === 'title_txt').text = 'Changed Title';
const mf2 = X.pluginFiles(mp2);
check(mf2.signature !== mf.signature, 'packSignature must change when static text on a Real mouse page changes');

// 8. Hologram mode: zero mouse/dlg leakage, 100% byte-identical to default project
const hp = makeProject('hologram');
const hf = X.pluginFiles(hp);
check(hf.hasMouse === false, 'hologram project must have hasMouse === false');
check(!hf.studio.includes('dialog-font') && !hf.studio.includes('dlg'), 'hologram studio.yml must not mention dialog fonts');
check(!hf.menus[0].yml.includes('java-mode') && !hf.menus[0].yml.includes('\nmouse:') && !hf.menus[0].yml.includes('dlg'), 'hologram menu YAML must not mention mouse or dlg');

const hpClean = makeProject('hologram');
delete hpClean.menus[0].javaMode;
delete hpClean.menus[0].mouseClose;
delete hpClean.menus[0].mouseTitle;
const hfClean = X.pluginFiles(M.normalize(hpClean));
assert.equal(hf.menus[0].yml, hfClean.menus[0].yml, 'hologram YAML must be byte-identical');
assert.equal(hf.studio, hfClean.studio, 'hologram studio.yml must be byte-identical');
checks += 2;

// 9. Validation warnings on Real mouse page
const warns = M.validate(mp).filter(w => w.level === 'warn');
check(warns.some(w => w.element === 'minimap'), 'validate() must warn about unsupported map on Real mouse page');
mp.menus[0].width = 480;
check(M.validate(mp).some(w => w.msg.includes('wider than 388')), 'validate() must warn when Real mouse width > 388');

// 10. Bedrock Dynamic HUD export (ui/hud_screen.json + ui/kz_bhud.json + bedrock-image YAML; 0 hologram leakage)
check(shopYml.includes('bedrock-image: "textures/mousetest_gui/bg_panel"'), 'Real mouse image must emit bedrock-image');
check(toggleBlk.includes('bedrock-off-image: "textures/mousetest_gui/btn_off"'), 'Real mouse toggle must emit bedrock-off-image');
check(!hf.menus[0].yml.includes('bedrock-image:'), 'Hologram page must never emit bedrock-image');
const uiMouse = X.bedrockUiFiles(mp, id => `textures/mousetest_gui/${id}`, null, {});
check(!!uiMouse.hudScreenJson, 'Real mouse project must emit ui/hud_screen.json');
check(uiMouse.files.some(f => f.path === 'ui/kz_bhud.json'), 'Real mouse project must emit ui/kz_bhud.json');
const sfMouse = JSON.parse(uiMouse.serverFormJson);
check(sfMouse.third_party_server_screen && sfMouse.third_party_server_screen.force_render_below === true, 'server_form must enable force_render_below for Dynamic HUD');
const valMouse = X.validateBedrockUi(uiMouse, { ns: mp.namespace });
check(valMouse.errors.length === 0, 'validateBedrockUi must pass with 0 errors: ' + valMouse.errors.map(e => e.msg).join('; '));
const uiHolo = X.bedrockUiFiles(hp, id => `textures/mousetest_gui/${id}`, null, {});
check(!uiHolo.hudScreenJson, 'Hologram project must not emit ui/hud_screen.json');

console.log(`mouse_export.test: ${checks} checks, 0 failure(s)`);
