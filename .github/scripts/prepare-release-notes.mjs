#!/usr/bin/env node
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(HERE, '../..');
const CHANGELOG_PATH = path.join(REPO_ROOT, 'CHANGELOG.md');

const TAG = (process.env.RELEASE_TAG || '').trim() || 'v1.0.0';
const REPO = (process.env.GITHUB_REPOSITORY || 'tomzangsad/KaizerHUD-Studio').trim();
const OUT_FILE = process.env.OUT_FILE || 'release-body.md';

function escapeRegExp(s) {
  return String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function readChangelogSection(tag) {
  if (!tag || !fs.existsSync(CHANGELOG_PATH)) return '';
  const raw = fs.readFileSync(CHANGELOG_PATH, 'utf8').replace(/\r\n/g, '\n');
  const headingRe = new RegExp(`^##\\s+${escapeRegExp(tag)}(?:\\b|\\s|\\().*$`, 'im');
  const m = headingRe.exec(raw);
  if (!m) return '';
  const after = raw.slice(m.index + m[0].length);
  const next = /^##\s+/m.exec(after);
  return (next ? after.slice(0, next.index) : after).trim();
}

function git(args) {
  return execFileSync('git', args, { cwd: REPO_ROOT, encoding: 'utf8' }).trim();
}

function readPrevTag(currentTag) {
  try {
    const tags = git(['tag', '-l', 'v*', '--sort=-v:refname'])
      .split(/\r?\n/)
      .map(s => s.trim())
      .filter(Boolean);
    return tags.find(t => t !== currentTag) || '';
  } catch {
    return '';
  }
}

function readCommitSection(tag) {
  const prev = readPrevTag(tag);
  if (!prev) return '';
  try {
    const lines = git(['log', `${prev}..HEAD`, '--no-merges', '--pretty=format:%s'])
      .split(/\r?\n/)
      .map(s => s.trim())
      .filter(Boolean);
    const userFacing = lines.filter(l => !/^(ci|chore)(\([^)]*\))?:/i.test(l));
    const shown = (userFacing.length ? userFacing : lines).slice(0, 20);
    const parts = [];
    if (shown.length) {
      parts.push(shown.map(s => `- ${s}`).join('\n'));
    }
    parts.push(`**Full Changelog**: https://github.com/${REPO}/compare/${prev}...${tag}`);
    return parts.join('\n\n');
  } catch {
    return '';
  }
}

function readPomVersion(relPath, fallback) {
  try {
    const xml = fs.readFileSync(path.join(REPO_ROOT, relPath), 'utf8');
    const clean = xml.replace(/<parent>[\s\S]*?<\/parent>/gi, '').replace(/<dependencies>[\s\S]*?<\/dependencies>/gi, '');
    const m = /<version>\s*([^<\s]+)\s*<\/version>/i.exec(clean);
    return m ? m[1].trim() : fallback;
  } catch {
    return fallback;
  }
}

function hasPluginChanges(prevTag, watchPaths) {
  if (!prevTag) return true;
  try {
    const diff = git(['diff', '--name-only', `${prevTag}..HEAD`, '--', ...watchPaths]);
    if (diff.length > 0) return true;
    const dirty = git(['status', '--porcelain', '--', ...watchPaths]);
    return dirty.length > 0;
  } catch {
    return true;
  }
}

function buildBody() {
  const verMatch = /^v?(\d+\.\d+\.\d+)/.exec(TAG);
  const ver = verMatch ? verMatch[1] : '*';
  const prev = readPrevTag(TAG);
  const coreVer = readPomVersion('plugins/KaizerCore/pom.xml', '1.0.0');
  const coreChanged = hasPluginChanges(prev, ['plugins/KaizerCore/src', 'plugins/KaizerCore/resources', 'plugins/KaizerCore/pom.xml']);
  const convVer = readPomVersion('plugins/KaizerConverter/pom.xml', '1.0.0');
  const convChanged = hasPluginChanges(prev, ['plugins/KaizerConverter/src', 'plugins/KaizerConverter/resources', 'plugins/KaizerConverter/pom.xml']);
  const proxyVer = readPomVersion('plugins/KaizerProxy/pom.xml', '1.0.0');
  const proxyChanged = hasPluginChanges(prev, ['plugins/KaizerProxy/src', 'plugins/KaizerProxy/pom.xml']);
  const extVer = readPomVersion('plugins/KaizerExtension/pom.xml', '1.0.0');
  const extChanged = hasPluginChanges(prev, ['plugins/KaizerExtension/src', 'plugins/KaizerExtension/resources', 'plugins/KaizerExtension/pom.xml']);
  const dlBase = `https://github.com/${REPO}/releases/download/${encodeURIComponent(TAG)}`;

  const setupFile = `KaizerHUD-Studio_${ver}_x64-setup.exe`;
  const coreFile = `KaizerCore-${coreVer}.jar`;
  const convFile = `KaizerConverter-${convVer}.jar`;
  const proxyFile = `KaizerProxy-${proxyVer}.jar`;
  const extFile = `KaizerExtension-${extVer}.jar`;
  const appImageFile = `KaizerHUD-Studio_${ver}_amd64.AppImage`;
  const debFile = `KaizerHUD-Studio_${ver}_amd64.deb`;

  const updatedPluginsEn = [];
  const updatedPluginsTh = [];
  if (coreChanged) {
    updatedPluginsEn.push(`**\`${coreFile}\`**`);
    updatedPluginsTh.push(`**\`${coreFile}\`**`);
  }
  if (convChanged) {
    updatedPluginsEn.push(`**\`${convFile}\`** *(Plugins-Only Set)*`);
    updatedPluginsTh.push(`**\`${convFile}\`** *(ชุดปลั๊กอินล้วน)*`);
  }
  if (proxyChanged) {
    updatedPluginsEn.push(`**\`${proxyFile}\`** *(Velocity)*`);
    updatedPluginsTh.push(`**\`${proxyFile}\`** *(ฝั่ง Velocity)*`);
  }
  if (extChanged) {
    updatedPluginsEn.push(`**\`${extFile}\`** *(Geyser extension)*`);
    updatedPluginsTh.push(`**\`${extFile}\`** *(Geyser extension)*`);
  }

  const pluginNoteEn = updatedPluginsEn.length
    ? `Updated plugins in ${TAG}: ${updatedPluginsEn.join(', ')}.`
    : 'No server plugin updates required in this release.';
  const pluginNoteTh = updatedPluginsTh.length
    ? `ปลั๊กอินที่อัปเดตใน ${TAG}: ${updatedPluginsTh.join(', ')}`
    : 'รอบนี้ไม่มีการแก้ไขปลั๊กอินเซิร์ฟเวอร์ (ใช้ไฟล์เดิมต่อได้เลย)';

  const coreDescEn = coreChanged
    ? `**Updated in ${TAG}!** — Paper/Purpur runtime plugin (HUD, GUI, Dialogue, BedrockHex, Tooltip, Display, Elytra, ModelEngine/BetterModel)`
    : `Paper/Purpur runtime plugin *(No changes since ${prev} — keep existing)*`;
  const coreDescTh = coreChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — ปลั๊กอินหลักฝั่ง Paper/Purpur (HUD, GUI, Dialogue, BedrockHex, Tooltip, Display, Elytra, Model)`
    : `ปลั๊กอินหลักฝั่ง Paper/Purpur *(ไม่มีการแก้ไขจาก ${prev} — ไม่ต้องลงทับ)*`;

  const convDescEn = convChanged
    ? `**Updated in ${TAG}!** — Zero-PC in-server converter (\`/kconvert\`): converts ItemsAdder / CraftEngine / Oraxen / Nexo, BetterModel / ModelEngine, BetterHud / MythicHUD / HappyHUD, LuxDialogues, zMenu / DeluxeMenus + OKLab BedrockHex directly on Paper`
    : `Zero-PC in-server converter (\`/kconvert\`) *(No changes since ${prev} — keep existing)*`;
  const convDescTh = convChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — ตัวแปลงบนเซิร์ฟตรงๆ ไม่ง้อคอม (\`/kconvert\`): แปลง ItemsAdder / CraftEngine / Oraxen / Nexo, Model, HUD, Dialogue, GUI + BedrockHex บน Paper ได้เลย`
    : `ตัวแปลงบนเซิร์ฟตรงๆ ไม่ง้อคอม (\`/kconvert\`) *(ไม่มีการแก้ไขจาก ${prev} — ไม่ต้องลงทับ)*`;

  const proxyDescEn = proxyChanged
    ? `**Updated in ${TAG}!** — Velocity proxy plugin *(only if Geyser runs on Velocity — streams packs & bridges KaizerCore/KaizerConverter)*`
    : `Velocity proxy plugin *(only if Geyser runs on Velocity — no changes since ${prev})*`;
  const proxyDescTh = proxyChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — ปลั๊กอินฝั่ง Velocity *(ลงเฉพาะกรณีรัน Geyser บน Velocity — ใช้ส่งแพ็ก/mapping ข้าม proxy อัตโนมัติ)*`
    : `ปลั๊กอินฝั่ง Velocity *(ลงเฉพาะกรณีรัน Geyser บน Velocity — ไม่มีการแก้ไขจาก ${prev})*`;

  const extDescEn = extChanged
    ? `**Updated in ${TAG}!** — Geyser Extension *(place in Geyser's \`extensions/\` folder)* for 3D Display Entities, Elytras & 3D Models`
    : `Geyser Extension *(place in Geyser's \`extensions/\` — no changes since ${prev})*`;
  const extDescTh = extChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — Geyser Extension *(วางในโฟลเดอร์ \`extensions/\` ของ Geyser)* สำหรับ 3D Display, Elytra และ 3D Model`
    : `Geyser Extension *(วางในโฟลเดอร์ \`extensions/\` ของ Geyser — ไม่มีการแก้ไขจาก ${prev})*`;

  const table = [
    '> [!IMPORTANT]',
    '> **Choose ONE setup set below — do not mix both converters!** ' + pluginNoteEn,
    '> **เลือกโหลดเพียง 1 ชุดด้านล่างตามการใช้งาน (ไม่ต้องลงซ้ำซ้อน):** ' + pluginNoteTh,
    '',
    '## Downloads / ลำดับไฟล์ดาวน์โหลด',
    '',
    '### Set 1: Desktop App + Server Plugins (Have a PC / Design Custom HUD, GUI, Dialogue & Convert Packs)',
    '### ชุดที่ 1: โปรแกรมบนคอม (.exe / Linux) + ปลั๊กอินเซิร์ฟเวอร์ *(เหมาะกับคนมีคอม ออกแบบ HUD / GUI / Dialogue เอง + แปลงแพ็กผ่านแอป — **ไม่ต้องลง `KaizerConverter`**)*',
    '',
    '| # | File | Where to Install | English | ภาษาไทย |',
    '|---|---|---|---|---|',
    `| 1 | [\`${setupFile}\`](${dlBase}/${encodeURIComponent(setupFile)}) | Your PC (Windows) | **Windows Installer** *(Recommended — In-App Auto-Updater)* | **ตัวติดตั้ง Windows** *(แนะนำ — อัปเดตอัตโนมัติในแอป)* |`,
    `| 2 | [\`${appImageFile}\`](${dlBase}/${encodeURIComponent(appImageFile)}) | Your PC (Linux) | **Linux AppImage** *(Recommended for Linux — Auto-Updater)* | **Linux AppImage** *(แนะนำสำหรับ Linux — อัปเดตในแอปได้)* |`,
    `| 3 | [\`${debFile}\`](${dlBase}/${encodeURIComponent(debFile)}) | Your PC (Debian/Ubuntu) | **Linux \`.deb\` package** *(Alternative to AppImage)* | **แพ็กเกจ \`.deb\`** *(ทางเลือกสำหรับ Debian/Ubuntu)* |`,
    `| 4 | [\`${coreFile}\`](${dlBase}/${encodeURIComponent(coreFile)}) | Paper / Purpur \`plugins/\` | ${coreDescEn} | ${coreDescTh} |`,
    `| 5 | [\`${extFile}\`](${dlBase}/${encodeURIComponent(extFile)}) | Geyser \`extensions/\` | ${extDescEn} | ${extDescTh} |`,
    `| 6 | [\`${proxyFile}\`](${dlBase}/${encodeURIComponent(proxyFile)}) | Velocity \`plugins/\` *(Optional)* | ${proxyDescEn} | ${proxyDescTh} |`,
    '',
    '> **Not needed in Set 1:** Do **NOT** install `' + convFile + '` if you already convert packs with the Desktop App.',
    '> **ไม่ต้องลงในชุดที่ 1:** ไม่ต้องลง `' + convFile + '` เพราะตัวโปรแกรมบนคอมแปลงแพ็กให้ครบแล้ว',
    '',
    '---',
    '',
    '### Set 2: Plugins Only — Zero-PC Mode (No PC Required / Convert Directly on Server with `/kconvert`)',
    '### ชุดที่ 2: ปลั๊กอินล้วน — ไม่ง้อคอม *(แปลงแพ็กที่มีในเซิร์ฟด้วยคำสั่ง `/kconvert` โดยตรง — **ไม่ต้องโหลด `.exe` / AppImage / `.deb`**)*',
    '',
    '| # | File | Where to Install | English | ภาษาไทย |',
    '|---|---|---|---|---|',
    `| 1 | [\`${convFile}\`](${dlBase}/${encodeURIComponent(convFile)}) | Paper / Purpur \`plugins/\` | ${convDescEn} | ${convDescTh} |`,
    `| 2 | [\`${coreFile}\`](${dlBase}/${encodeURIComponent(coreFile)}) | Paper / Purpur \`plugins/\` | ${coreDescEn} | ${coreDescTh} |`,
    `| 3 | [\`${extFile}\`](${dlBase}/${encodeURIComponent(extFile)}) | Geyser \`extensions/\` | ${extDescEn} | ${extDescTh} |`,
    `| 4 | [\`${proxyFile}\`](${dlBase}/${encodeURIComponent(proxyFile)}) | Velocity \`plugins/\` *(Velocity only)* | ${proxyDescEn} | ${proxyDescTh} |`,
    '',
    '> **Not needed in Set 2:** Do **NOT** download `.exe`, `.AppImage`, or `.deb` — everything runs on your server via `/kconvert`.',
    '> **Requirements (Set 2):** Requires **Geyser** + **Floodgate** (+ `PacketEvents`). On **Velocity**, set `send-floodgate-data: true` in `plugins/Geyser-Velocity/config.yml` and copy `plugins/floodgate/key.pem` from Velocity to backend `plugins/floodgate/`. See [KaizerConverter Wiki](https://github.com/' + REPO + '/wiki/Plugin-KaizerConverter).',
    '> **สิ่งที่ต้องมี (ชุดที่ 2):** ต้องมี **Geyser** + **Floodgate** (+ `PacketEvents`) และถ้าใช้ **Velocity** ต้องตั้ง `send-floodgate-data: true` ใน `plugins/Geyser-Velocity/config.yml` พร้อมก๊อปปี้ `plugins/floodgate/key.pem` ไปยังเซิร์ฟหลังบ้านด้วยครับ ดูคู่มือ: [KaizerConverter Wiki](https://github.com/' + REPO + '/wiki/Plugin-KaizerConverter)',
    '',
    '---',
    '',
    '> **Linux Quick Run (Set 1):** `chmod +x ' + appImageFile + ' && ./' + appImageFile + '` (if Ubuntu/Debian lacks FUSE2, install `libfuse2` or run with `--appimage-extract-and-run`).',
    '> **Other files (`latest.json`, `Source code`):** `latest.json` is used automatically by the In-App Auto-Updater, and `Source code (zip/tar.gz)` are for developers ([docs/DEVELOPMENT.md](https://github.com/' + REPO + '/blob/main/docs/DEVELOPMENT.md)).',
    '> **Docs / คู่มือ:** [Wiki Home](https://github.com/' + REPO + '/wiki) · [KaizerConverter Guide](https://github.com/' + REPO + '/wiki/Plugin-KaizerConverter) · [User Guide (EN / TH)](https://github.com/' + REPO + '/blob/main/docs/USER_GUIDE.md) · [Plugin Setup (EN / TH)](https://github.com/' + REPO + '/blob/main/plugins/README.md) · [CHANGELOG](https://github.com/' + REPO + '/blob/main/CHANGELOG.md)',
    '',
    '---',
  ].join('\n');

  const fromChangelog = readChangelogSection(TAG);
  const changesText = fromChangelog || readCommitSection(TAG);

  if (!changesText) return table + '\n';

  const compareFooter =
    fromChangelog && prev && !/\/compare\//i.test(fromChangelog)
      ? `\n\n**Full Changelog**: https://github.com/${REPO}/compare/${prev}...${TAG}`
      : '';

  return `${table}\n\n## What's Changed\n\n${changesText}${compareFooter}\n`;
}

const body = buildBody();
fs.writeFileSync(OUT_FILE, body, 'utf8');
console.log(`Prepared release notes for ${TAG} -> ${OUT_FILE} (${body.length} bytes)`);
