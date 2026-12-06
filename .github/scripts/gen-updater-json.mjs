#!/usr/bin/env node
// Generates Tauri updater manifest (latest.json) for macOS (Apple Silicon) only.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const CHANGELOG_PATH = path.resolve(HERE, '../../CHANGELOG.md');
const DIST_DIR = path.resolve(process.env.DIST_DIR || 'dist');
const OUT_FILE = path.resolve(process.env.OUT_FILE || path.join(DIST_DIR, 'latest.json'));
const TAG = (process.env.RELEASE_TAG || '').trim();
const REPO = (process.env.GITHUB_REPOSITORY || 'LeKZanGx/KaizerHUD-Studio').trim();

const esc = s => String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

function readNotes(tag) {
  if (!tag || !fs.existsSync(CHANGELOG_PATH)) return `Release ${tag}`;
  const raw = fs.readFileSync(CHANGELOG_PATH, 'utf8').replace(/\r\n/g, '\n');
  const m = new RegExp(`^##\\s+${esc(tag)}(?:\\b|\\s|\\().*$`, 'im').exec(raw);
  if (!m) return `Release ${tag}`;
  const after = raw.slice(m.index + m[0].length);
  const next = /^##\s+/m.exec(after);
  const section = (next ? after.slice(0, next.index) : after).trim();
  const en = /^###\s+English\b/im.exec(section);
  if (!en) return section || `Release ${tag}`;
  const rest = section.slice(en.index + en[0].length);
  const sub = /^###\s+/m.exec(rest);
  return (sub ? rest.slice(0, sub.index) : rest).trim() || `Release ${tag}`;
}

function walk(dir) {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap(e => {
    const p = path.join(dir, e.name);
    return e.isDirectory() ? walk(p) : [p];
  });
}

if (!TAG) { console.log('RELEASE_TAG not set — skipping.'); process.exit(0); }
if (!fs.existsSync(DIST_DIR)) { console.log('DIST_DIR not found — skipping.'); process.exit(0); }

const files = walk(DIST_DIR);
const bundle = files.find(f => /\.app\.tar\.gz$/i.test(f) && fs.existsSync(`${f}.sig`));
if (!bundle) {
  console.error('No signed .app.tar.gz (+ .sig) found — is TAURI_SIGNING_PRIVATE_KEY set?');
  process.exit(1);
}

const dl = `https://github.com/${REPO}/releases/download/${encodeURIComponent(TAG)}`;
const entry = {
  signature: fs.readFileSync(`${bundle}.sig`, 'utf8').trim(),
  url: `${dl}/${encodeURIComponent(path.basename(bundle))}`,
};

const manifest = {
  version: TAG.replace(/^v/, ''),
  notes: readNotes(TAG),
  pub_date: new Date().toISOString(),
  platforms: {
    'darwin-aarch64': entry,
    'darwin-aarch64-app': entry,
  },
};

fs.mkdirSync(path.dirname(OUT_FILE), { recursive: true });
fs.writeFileSync(OUT_FILE, JSON.stringify(manifest, null, 2) + '\n', 'utf8');
console.log(`Generated ${OUT_FILE} (version=${manifest.version}, platform=darwin-aarch64)`);
