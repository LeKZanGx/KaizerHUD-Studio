#!/usr/bin/env node
// Builds release-body.md for the macOS-only release.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const CHANGELOG_PATH = path.resolve(HERE, '../../CHANGELOG.md');
const TAG = (process.env.RELEASE_TAG || '').trim();
const REPO = (process.env.GITHUB_REPOSITORY || 'LeKZanGx/KaizerHUD-Studio').trim();
const OUT_FILE = path.resolve(process.env.OUT_FILE || 'release-body.md');

const esc = s => String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

function readSection(tag) {
  if (!fs.existsSync(CHANGELOG_PATH)) return '';
  const raw = fs.readFileSync(CHANGELOG_PATH, 'utf8').replace(/\r\n/g, '\n');
  const m = new RegExp(`^##\\s+${esc(tag)}(?:\\b|\\s|\\().*$`, 'im').exec(raw);
  if (!m) return '';
  const after = raw.slice(m.index + m[0].length);
  const next = /^##\s+/m.exec(after);
  return (next ? after.slice(0, next.index) : after).trim();
}

const ver = TAG.replace(/^v/, '');
const dmg = `KaizerHUD-Studio_${ver}_aarch64.dmg`;
const dl = `https://github.com/${REPO}/releases/download/${encodeURIComponent(TAG)}`;

const body = [
  readSection(TAG) || `Release ${TAG}`,
  '',
  '---',
  '',
  '### Download (macOS, Apple Silicon)',
  '',
  `| File | Description |`,
  `|---|---|`,
  `| [\`${dmg}\`](${dl}/${encodeURIComponent(dmg)}) | macOS installer (.dmg) — supports the in-app auto-updater |`,
  '',
  '> If macOS says the app is "damaged" or from an unidentified developer, run: `xattr -cr "/Applications/KaizerHUD Studio.app"` or right-click → Open.',
  '',
  `[CHANGELOG](https://github.com/${REPO}/blob/main/CHANGELOG.md)`,
  '',
].join('\n');

fs.writeFileSync(OUT_FILE, body, 'utf8');
console.log(`Wrote ${OUT_FILE}`);
