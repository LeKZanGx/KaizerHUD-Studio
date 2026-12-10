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
  const proxyVer = readPomVersion('plugins/KaizerProxy/pom.xml', '1.0.0');
  const proxyChanged = hasPluginChanges(prev, ['plugins/KaizerProxy/src', 'plugins/KaizerProxy/pom.xml']);
  const extVer = readPomVersion('plugins/KaizerExtension/pom.xml', '1.0.0');
  const extChanged = hasPluginChanges(prev, ['plugins/KaizerExtension/src', 'plugins/KaizerExtension/resources', 'plugins/KaizerExtension/pom.xml']);
  const dlBase = `https://github.com/${REPO}/releases/download/${encodeURIComponent(TAG)}`;

  const setupFile = `KaizerHUD-Studio_${ver}_x64-setup.exe`;
  const coreFile = `KaizerCore-${coreVer}.jar`;
  const proxyFile = `KaizerProxy-${proxyVer}.jar`;
  const extFile = `KaizerExtension-${extVer}.jar`;
  const appImageFile = `KaizerHUD-Studio_${ver}_amd64.AppImage`;
  const debFile = `KaizerHUD-Studio_${ver}_amd64.deb`;

  const updatedPluginsEn = [];
  const updatedPluginsTh = [];
  if (coreChanged) {
    updatedPluginsEn.push(`server plugin **\`${coreFile}\`**`);
    updatedPluginsTh.push(`ปลั๊กอินเซิร์ฟเวอร์ **\`${coreFile}\`**`);
  }
  if (proxyChanged) {
    updatedPluginsEn.push(`Velocity proxy plugin **\`${proxyFile}\`** (if Geyser runs on Velocity)`);
    updatedPluginsTh.push(`ปลั๊กอิน Velocity **\`${proxyFile}\`** (กรณีรัน Geyser บน Velocity)`);
  }
  if (extChanged) {
    updatedPluginsEn.push(`Geyser extension **\`${extFile}\`**`);
    updatedPluginsTh.push(`Geyser extension **\`${extFile}\`**`);
  }

  const pluginNoteEn = updatedPluginsEn.length
    ? `Update ${updatedPluginsEn.join(', ')} to stay in sync.`
    : 'No server plugin updates required in this release.';
  const pluginNoteTh = updatedPluginsTh.length
    ? `และอัปเดต ${updatedPluginsTh.join(', ')} ให้ตรงกันครับ`
    : 'รอบนี้ไม่มีการแก้ไขปลั๊กอินเซิร์ฟเวอร์ (ใช้ไฟล์เดิมต่อได้เลย)';

  const coreDescEn = coreChanged
    ? `**Updated in ${TAG}!** — unified server plugin for HUD Studio + GUI Studio + Dialogue + BedrockHex + Bedrock Tooltip / Display / Elytra / BetterModel & ModelEngine Bridges`
    : `Unified server plugin for HUD Studio + GUI Studio + Bedrock Bridges *(No changes since ${prev} — keep existing)*`;
  const coreDescTh = coreChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — ปลั๊กอินเซิร์ฟเวอร์หลักของ HUD Studio + GUI Studio + Dialogue + BedrockHex + Tooltip / Display / Elytra / BetterModel & ModelEngine`
    : `ปลั๊กอินเซิร์ฟเวอร์หลักของ HUD Studio + GUI Studio *(ไม่มีการแก้ไขจาก ${prev} — ไม่ต้องลงทับ)*`;

  const proxyDescEn = proxyChanged
    ? `**Updated in ${TAG}!** — Velocity proxy plugin (place next to \`Geyser-Velocity\` on your Velocity proxy so backend KaizerCore Bedrock features work through the proxy)`
    : `Velocity proxy plugin for networks running Geyser on Velocity *(No changes since ${prev} — keep existing)*`;
  const proxyDescTh = proxyChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — ปลั๊กอินฝั่ง Velocity (วางคู่กับ \`Geyser-Velocity\` บน Velocity เพื่อให้ฟีเจอร์ Bedrock ของ KaizerCore ทำงานผ่าน proxy ได้)`
    : `ปลั๊กอินฝั่ง Velocity สำหรับเครือข่ายที่รัน Geyser บน proxy *(ไม่มีการแก้ไขจาก ${prev} — ไม่ต้องลงทับ)*`;

  const extDescEn = extChanged
    ? `**Updated in ${TAG}!** — Universal Geyser Extension (place in Geyser's \`extensions/\` folder) for 3D Display Entities, Elytras & ModelEngine/BetterModel`
    : `Universal Geyser Extension *(No changes since ${prev} — keep existing)*`;
  const extDescTh = extChanged
    ? `**อัปเดตใหม่ใน ${TAG}!** — Universal Geyser Extension (วางในโฟลเดอร์ \`extensions/\` ของ Geyser) สำหรับ 3D Display Entity, Elytra และ ModelEngine/BetterModel`
    : `Universal Geyser Extension *(ไม่มีการแก้ไขจาก ${prev} — ไม่ต้องลงทับ)*`;

  const table = [
    '> [!IMPORTANT]',
    '> **Recommended Update (' + TAG + '):** Install via **`' + setupFile + '`** (Windows) or **`' + appImageFile + '`** (Linux AppImage) so future versions update automatically via the **In-App Auto-Updater**. ' + pluginNoteEn,
    '> **แนะนำให้อัปเดตเป็นเวอร์ชันนี้ (' + TAG + '):** ติดตั้งผ่าน **`' + setupFile + '`** (Windows) หรือ **`' + appImageFile + '`** (Linux) เพื่อให้เวอร์ชันถัดไปกดอัปเดตในตัวโปรแกรมได้ทันที ' + pluginNoteTh,
    '',
    '## Downloads / ลำดับไฟล์ดาวน์โหลด',
    '',
    '| # | File | English | ภาษาไทย |',
    '|---|---|---|---|',
    `| 1 | [\`${setupFile}\`](${dlBase}/${encodeURIComponent(setupFile)}) | **Windows Installer** *(Recommended — In-App Auto-Updater)* | **ตัวติดตั้ง Windows** *(แนะนำ — รองรับอัปเดตอัตโนมัติในแอป)* |`,
    `| 2 | [\`${coreFile}\`](${dlBase}/${encodeURIComponent(coreFile)}) | ${coreDescEn} | ${coreDescTh} |`,
    `| 3 | [\`${proxyFile}\`](${dlBase}/${encodeURIComponent(proxyFile)}) | ${proxyDescEn} | ${proxyDescTh} |`,
    `| 4 | [\`${extFile}\`](${dlBase}/${encodeURIComponent(extFile)}) | ${extDescEn} | ${extDescTh} |`,
    `| 5 | [\`${appImageFile}\`](${dlBase}/${encodeURIComponent(appImageFile)}) | **Linux AppImage** *(Recommended for Linux — In-App Auto-Updater)* | **Linux AppImage** *(แนะนำสำหรับ Linux — อัปเดตในแอปได้)* |`,
    `| 6 | [\`${debFile}\`](${dlBase}/${encodeURIComponent(debFile)}) | **Linux Debian/Ubuntu** *(\`.deb\` package)* | **ตัวติดตั้ง Debian/Ubuntu** *(แพ็กเกจ \`.deb\`)* |`,
    '',
    '> **Linux Quick Run:** `chmod +x ' + appImageFile + ' && ./' + appImageFile + '` (if Ubuntu/Debian lacks FUSE2, install `libfuse2` or run with `--appimage-extract-and-run`).',
    '> **Other files (`latest.json`, `Source code`):** `latest.json` is used automatically by the In-App Auto-Updater, and `Source code (zip/tar.gz)` are for developers ([docs/DEVELOPMENT.md](https://github.com/' + REPO + '/blob/main/docs/DEVELOPMENT.md)).',
    '> **Docs / คู่มือ:** [User Guide (EN / TH)](https://github.com/' + REPO + '/blob/main/docs/USER_GUIDE.md) · [Plugin Setup (EN / TH)](https://github.com/' + REPO + '/blob/main/plugins/README.md) · [CHANGELOG](https://github.com/' + REPO + '/blob/main/CHANGELOG.md)',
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
