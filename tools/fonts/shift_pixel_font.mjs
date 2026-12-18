#!/usr/bin/env node
/*
 * Builds ui/fonts/KzPixel.ttf from ui/fonts/Minecraftia-Regular.ttf for the Pixel Theme.
 *
 * Minecraftia draws every glyph 0.625em above the baseline (capitals span 0.625-1.5em),
 * so next to any other font its text floats and its fallback symbols (−, ✕, ▾…) sink.
 * This moves every outline down by that amount and gives the font plain metrics:
 * ascent 1em, descent 0.125em, capitals 0.875em, i.e. the Minecraft 8 px grid
 * (7 px capitals, 1 px descender). Nothing else changes.
 *
 *   node tools/fonts/shift_pixel_font.mjs ui/fonts/Minecraftia-Regular.ttf ui/fonts/KzPixel.ttf
 */
import fs from 'node:fs';

const [src, dst] = process.argv.slice(2);
if (!src || !dst) {
    console.error('usage: shift_pixel_font.mjs <in.ttf> <out.ttf>');
    process.exit(1);
}
const font = fs.readFileSync(src);

const tables = new Map();
for (let i = 0, n = font.readUInt16BE(4); i < n; i++) {
    const o = 12 + i * 16;
    tables.set(font.toString('ascii', o, o + 4), {
        off: font.readUInt32BE(o + 8),
        len: font.readUInt32BE(o + 12)
    });
}
const tableBytes = tag => Buffer.from(font.subarray(tables.get(tag).off, tables.get(tag).off + tables.get(tag).len));

const head = tableBytes('head');
const upm = head.readUInt16BE(18);
const SHIFT = Math.round(upm * 0.625);          // 960 for upm 1536
const ASC = upm;                                // 1em
const DESC = Math.round(upm * 0.125);           // 0.125em
const numGlyphs = tableBytes('maxp').readUInt16BE(4);
const longLoca = head.readInt16BE(50) === 1;
const loca = tableBytes('loca');
const glyf = tableBytes('glyf');
const locaAt = i => (longLoca ? loca.readUInt32BE(i * 4) : loca.readUInt16BE(i * 2) * 2);

/* ---- glyf: move each simple glyph's points and every bounding box down ---- */
const glyphs = [];
let fontYMin = 0x7fff, fontYMax = -0x8000;
for (let g = 0; g < numGlyphs; g++) {
    const start = locaAt(g), end = locaAt(g + 1);
    if (end <= start) { glyphs.push(Buffer.alloc(0)); continue; }
    const gl = Buffer.from(glyf.subarray(start, end));
    const contours = gl.readInt16BE(0);
    const yMin = gl.readInt16BE(4) - SHIFT, yMax = gl.readInt16BE(8) - SHIFT;
    fontYMin = Math.min(fontYMin, yMin);
    fontYMax = Math.max(fontYMax, yMax);
    if (contours < 0) {
        // Composite: its parts are moved already; only the box changes.
        gl.writeInt16BE(yMin, 4);
        gl.writeInt16BE(yMax, 8);
        glyphs.push(gl);
        continue;
    }
    let p = 10;
    const endPts = [];
    for (let c = 0; c < contours; c++) { endPts.push(gl.readUInt16BE(p)); p += 2; }
    const nPts = contours ? endPts[contours - 1] + 1 : 0;
    const insLen = gl.readUInt16BE(p);
    const ins = gl.subarray(p + 2, p + 2 + insLen);
    p += 2 + insLen;
    const flags = [];
    while (flags.length < nPts) {
        const f = gl[p++];
        flags.push(f);
        if (f & 8) { const r = gl[p++]; for (let k = 0; k < r; k++) flags.push(f); }
    }
    const readCoords = (shortBit, sameBit) => {
        const out = [];
        let v = 0;
        for (const f of flags) {
            if (f & shortBit) { const d = gl[p++]; v += (f & sameBit) ? d : -d; }
            else if (!(f & sameBit)) { v += gl.readInt16BE(p); p += 2; }
            out.push(v);
        }
        return out;
    };
    const xs = readCoords(2, 16);
    const ys = readCoords(4, 32).map(y => y - SHIFT);

    // Re-encode: on-curve bit kept, every delta written fresh (no flag repeats).
    const outFlags = [], xBytes = [], yBytes = [];
    let px = 0, py = 0;
    for (let k = 0; k < nPts; k++) {
        let f = flags[k] & 1;
        const dx = xs[k] - px, dy = ys[k] - py;
        px = xs[k]; py = ys[k];
        if (dx === 0) f |= 16;
        else if (Math.abs(dx) < 256) { f |= 2; if (dx > 0) f |= 16; xBytes.push(Math.abs(dx)); }
        else { const t = Buffer.alloc(2); t.writeInt16BE(dx); xBytes.push(...t); }
        if (dy === 0) f |= 32;
        else if (Math.abs(dy) < 256) { f |= 4; if (dy > 0) f |= 32; yBytes.push(Math.abs(dy)); }
        else { const t = Buffer.alloc(2); t.writeInt16BE(dy); yBytes.push(...t); }
        outFlags.push(f);
    }
    const hdr = Buffer.from(gl.subarray(0, 10));
    hdr.writeInt16BE(yMin, 4);
    hdr.writeInt16BE(yMax, 8);
    const ends = Buffer.alloc(contours * 2);
    endPts.forEach((e, k) => ends.writeUInt16BE(e, k * 2));
    const insHdr = Buffer.alloc(2);
    insHdr.writeUInt16BE(insLen);
    glyphs.push(Buffer.concat([hdr, ends, insHdr, ins, Buffer.from(outFlags), Buffer.from(xBytes), Buffer.from(yBytes)]));
}

const padded = glyphs.map(gl => (gl.length % 4 ? Buffer.concat([gl, Buffer.alloc(4 - (gl.length % 4))]) : gl));
const newGlyf = Buffer.concat(padded);
const newLoca = Buffer.alloc((numGlyphs + 1) * 4);
let acc = 0;
padded.forEach((gl, k) => { newLoca.writeUInt32BE(acc, k * 4); acc += gl.length; });
newLoca.writeUInt32BE(acc, numGlyphs * 4);

/* ---- metrics ---- */
head.writeInt16BE(1, 50);                       // long loca
head.writeInt16BE(fontYMin, 38);
head.writeInt16BE(fontYMax, 42);
head.writeUInt32BE(0, 8);                       // checkSumAdjustment, set at the end

const hhea = tableBytes('hhea');
hhea.writeInt16BE(ASC, 4);
hhea.writeInt16BE(-DESC, 6);
hhea.writeInt16BE(0, 8);

const os2 = tableBytes('OS/2');
os2.writeInt16BE(ASC, 68);                      // sTypoAscender
os2.writeInt16BE(-DESC, 70);                    // sTypoDescender
os2.writeInt16BE(0, 72);                        // sTypoLineGap
os2.writeUInt16BE(ASC, 74);                     // usWinAscent
os2.writeUInt16BE(DESC, 76);                    // usWinDescent
if (os2.length >= 90) {
    os2.writeInt16BE(os2.readInt16BE(86) - SHIFT, 86);   // sxHeight
    os2.writeInt16BE(os2.readInt16BE(88) - SHIFT, 88);   // sCapHeight
}
os2.writeUInt16BE(os2.readUInt16BE(62) | 0x80, 62);       // fsSelection: USE_TYPO_METRICS

/* ---- write the font (DSIG dropped: the signature no longer matches) ---- */
const out = new Map();
for (const tag of tables.keys()) if (tag !== 'DSIG') out.set(tag, tableBytes(tag));
out.set('head', head);
out.set('hhea', hhea);
out.set('OS/2', os2);
out.set('glyf', newGlyf);
out.set('loca', newLoca);

const tags = [...out.keys()].sort();
const numTables = tags.length;
const entrySelector = Math.floor(Math.log2(numTables));
const searchRange = 2 ** entrySelector * 16;
const dir = Buffer.alloc(12 + numTables * 16);
dir.writeUInt32BE(0x00010000, 0);
dir.writeUInt16BE(numTables, 4);
dir.writeUInt16BE(searchRange, 6);
dir.writeUInt16BE(entrySelector, 8);
dir.writeUInt16BE(numTables * 16 - searchRange, 10);

const checksum = buf => {
    const p = buf.length % 4 ? Buffer.concat([buf, Buffer.alloc(4 - (buf.length % 4))]) : buf;
    let s = 0;
    for (let i = 0; i < p.length; i += 4) s = (s + p.readUInt32BE(i)) >>> 0;
    return s;
};
let offset = dir.length;
const bodies = [];
tags.forEach((tag, i) => {
    const data = out.get(tag);
    const o = 12 + i * 16;
    dir.write(tag, o, 4, 'ascii');
    dir.writeUInt32BE(checksum(data), o + 4);
    dir.writeUInt32BE(offset, o + 8);
    dir.writeUInt32BE(data.length, o + 12);
    const pad = data.length % 4 ? Buffer.alloc(4 - (data.length % 4)) : Buffer.alloc(0);
    bodies.push(data, pad);
    offset += data.length + pad.length;
});
const file = Buffer.concat([dir, ...bodies]);
const headOff = dir.readUInt32BE(12 + tags.indexOf('head') * 16 + 8);
file.writeUInt32BE((0xB1B0AFBA - checksum(file)) >>> 0, headOff + 8);
fs.writeFileSync(dst, file);
console.log(`${dst}: ${numGlyphs} glyphs moved down ${SHIFT}/${upm} em, ascent ${ASC}, descent ${DESC}, ${file.length} bytes`);
