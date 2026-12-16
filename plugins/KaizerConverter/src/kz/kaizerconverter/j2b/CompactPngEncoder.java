package kz.kaizerconverter.j2b;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Lossless compact PNG encoder:
 * <ul>
 *   <li>Zeroes RGB of fully-transparent ({@code alpha == 0}) pixels so blank gutters compress near zero.</li>
 *   <li>Images with &le; 256 distinct normalized ARGB colors are encoded as minimal-bit-depth indexed
 *       PNGs ({@code 1/2/4/8-bit PLTE + tRNS}, translucent palette entries first).</li>
 *   <li>Larger-palette images use {@code 24-bit RGB} (when opaque) or {@code 32-bit RGBA} with adaptive
 *       per-scanline filtering and {@link Deflater#BEST_COMPRESSION}.</li>
 *   <li>For small/medium indexed images (&le; 131,072 px), compares indexed vs truecolor and picks the smaller byte array.</li>
 * </ul>
 */
public final class CompactPngEncoder {

    private static final byte[] PNG_SIG = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final int HASH_SLOTS = 1024;
    private static final int HASH_MASK = HASH_SLOTS - 1;

    private CompactPngEncoder() {}

    public static byte[] encode(BufferedImage img) throws IOException {
        if (img == null) return new byte[0];
        int w = img.getWidth();
        int h = img.getHeight();
        if (w <= 0 || h <= 0) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "PNG", bos);
            return bos.toByteArray();
        }

        try {
            int n = Math.multiplyExact(w, h);
            int[] argb = img.getRGB(0, 0, w, h, null, 0, w);

            boolean allOpaque = true;
            boolean indexedEligible = true;
            int[] tableKey = new int[HASH_SLOTS];
            short[] tableIdx = new short[HASH_SLOTS]; // 0 = empty, else paletteIndex + 1
            int[] palette = new int[256];
            int paletteSize = 0;
            byte[] indices = new byte[n];
            int lastKey = 0;
            byte lastIdx = 0;
            boolean hasLast = false;

            for (int i = 0; i < n; i++) {
                int p = argb[i];
                int a = (p >>> 24) & 0xFF;
                if (a == 0) {
                    p = 0;
                    argb[i] = 0;
                    allOpaque = false;
                } else if (a < 255) {
                    allOpaque = false;
                }

                if (!indexedEligible) continue;

                if (hasLast && p == lastKey) {
                    indices[i] = lastIdx;
                    continue;
                }

                int slot = ((p * 0x9E3779B1) >>> 22) & HASH_MASK;
                byte foundIdx = 0;
                boolean matched = false;
                while (true) {
                    short e = tableIdx[slot];
                    if (e == 0) {
                        if (paletteSize == 256) {
                            indexedEligible = false;
                            break;
                        }
                        int idx = paletteSize++;
                        palette[idx] = p;
                        tableKey[slot] = p;
                        tableIdx[slot] = (short) (idx + 1);
                        foundIdx = (byte) idx;
                        matched = true;
                        break;
                    }
                    if (tableKey[slot] == p) {
                        foundIdx = (byte) (e - 1);
                        matched = true;
                        break;
                    }
                    slot = (slot + 1) & HASH_MASK;
                }
                if (matched) {
                    lastKey = p;
                    lastIdx = foundIdx;
                    hasLast = true;
                    indices[i] = foundIdx;
                }
            }

            byte[] indexed = (indexedEligible && paletteSize > 0)
                    ? encodeIndexed(w, h, palette, paletteSize, indices)
                    : null;

            if (indexed != null && !(n <= 4096 && paletteSize > 64)) {
                return indexed;
            }

            byte[] truecolor = encodeTruecolor(w, h, argb, allOpaque);
            if (indexed != null && indexed.length < truecolor.length) {
                return indexed;
            }
            return truecolor;
        } catch (Throwable ignored) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "PNG", bos);
            return bos.toByteArray();
        }
    }

    private static byte[] encodeIndexed(int w, int h, int[] palette, int paletteSize, byte[] indices)
            throws IOException {
        // Order translucent/transparent entries first so tRNS chunk stays as short as possible
        Integer[] order = new Integer[paletteSize];
        for (int i = 0; i < paletteSize; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> {
            int aa = (palette[a] >>> 24) & 0xFF;
            int ab = (palette[b] >>> 24) & 0xFF;
            int oa = aa == 255 ? 1 : 0;
            int ob = ab == 255 ? 1 : 0;
            if (oa != ob) return Integer.compare(oa, ob);
            return Integer.compare(a, b);
        });

        int[] remap = new int[paletteSize];
        byte[] plte = new byte[paletteSize * 3];
        int trnsCount = 0;
        for (int newIdx = 0; newIdx < paletteSize; newIdx++) {
            int oldIdx = order[newIdx];
            remap[oldIdx] = newIdx;
            int argb = palette[oldIdx];
            plte[newIdx * 3] = (byte) ((argb >>> 16) & 0xFF);
            plte[newIdx * 3 + 1] = (byte) ((argb >>> 8) & 0xFF);
            plte[newIdx * 3 + 2] = (byte) (argb & 0xFF);
            if (((argb >>> 24) & 0xFF) < 255) {
                trnsCount = newIdx + 1;
            }
        }
        byte[] trns = trnsCount > 0 ? new byte[trnsCount] : null;
        if (trns != null) {
            for (int i = 0; i < trnsCount; i++) {
                trns[i] = (byte) ((palette[order[i]] >>> 24) & 0xFF);
            }
        }

        int bitDepth = paletteSize <= 2 ? 1
                : paletteSize <= 4 ? 2
                : paletteSize <= 16 ? 4 : 8;
        int perByte = 8 / bitDepth;
        int rowBytes = (w + perByte - 1) / perByte;
        byte[] raw = new byte[h * (1 + rowBytes)];

        if (bitDepth == 8) {
            int src = 0;
            for (int y = 0; y < h; y++) {
                int rowStart = y * (1 + rowBytes);
                raw[rowStart] = 0; // filter None for indexed data
                int dst = rowStart + 1;
                for (int x = 0; x < w; x++) {
                    raw[dst++] = (byte) remap[indices[src++] & 0xFF];
                }
            }
        } else {
            int src = 0;
            for (int y = 0; y < h; y++) {
                int rowStart = y * (1 + rowBytes);
                raw[rowStart] = 0;
                int dstBase = rowStart + 1;
                for (int x = 0; x < w; x++) {
                    int val = remap[indices[src++] & 0xFF];
                    int byteOff = x / perByte;
                    int shift = 8 - bitDepth * ((x % perByte) + 1);
                    raw[dstBase + byteOff] |= (byte) (val << shift);
                }
            }
        }

        byte[] idat = zlibCompress(raw);
        return assemblePng(w, h, bitDepth, 3, plte, trns, idat);
    }

    private static byte[] encodeTruecolor(int w, int h, int[] argb, boolean allOpaque) throws IOException {
        int bpp = allOpaque ? 3 : 4;
        int colorType = allOpaque ? 2 : 6;
        int stride = w * bpp;
        byte[] raw = new byte[h * (1 + stride)];

        byte[] cur = new byte[stride];
        byte[] prev = new byte[stride];
        byte[] fSub = new byte[stride];
        byte[] fUp = new byte[stride];
        byte[] fAvg = new byte[stride];
        byte[] fPaeth = new byte[stride];

        int src = 0;
        for (int y = 0; y < h; y++) {
            if (allOpaque) {
                for (int x = 0, p = 0; x < w; x++, p += 3) {
                    int px = argb[src++];
                    cur[p] = (byte) ((px >>> 16) & 0xFF);
                    cur[p + 1] = (byte) ((px >>> 8) & 0xFF);
                    cur[p + 2] = (byte) (px & 0xFF);
                }
            } else {
                for (int x = 0, p = 0; x < w; x++, p += 4) {
                    int px = argb[src++];
                    cur[p] = (byte) ((px >>> 16) & 0xFF);
                    cur[p + 1] = (byte) ((px >>> 8) & 0xFF);
                    cur[p + 2] = (byte) (px & 0xFF);
                    cur[p + 3] = (byte) ((px >>> 24) & 0xFF);
                }
            }

            long scoreNone = 0, scoreSub = 0, scoreUp = 0, scoreAvg = 0, scorePaeth = 0;
            for (int i = 0; i < stride; i++) {
                int c = cur[i] & 0xFF;
                int a = i >= bpp ? (cur[i - bpp] & 0xFF) : 0;
                int b = prev[i] & 0xFF;
                int upLeft = i >= bpp ? (prev[i - bpp] & 0xFF) : 0;

                byte vSub = (byte) (c - a);
                byte vUp = (byte) (c - b);
                byte vAvg = (byte) (c - ((a + b) >>> 1));
                byte vPaeth = (byte) (c - paethPredictor(a, b, upLeft));

                fSub[i] = vSub;
                fUp[i] = vUp;
                fAvg[i] = vAvg;
                fPaeth[i] = vPaeth;

                scoreNone += Math.abs((byte) c);
                scoreSub += Math.abs(vSub);
                scoreUp += Math.abs(vUp);
                scoreAvg += Math.abs(vAvg);
                scorePaeth += Math.abs(vPaeth);
            }

            byte bestType = 0;
            long bestScore = scoreNone;
            byte[] bestArr = cur;
            if (scoreSub < bestScore) { bestScore = scoreSub; bestType = 1; bestArr = fSub; }
            if (scoreUp < bestScore) { bestScore = scoreUp; bestType = 2; bestArr = fUp; }
            if (scoreAvg < bestScore) { bestScore = scoreAvg; bestType = 3; bestArr = fAvg; }
            if (scorePaeth < bestScore) { bestType = 4; bestArr = fPaeth; }

            int rowStart = y * (1 + stride);
            raw[rowStart] = bestType;
            System.arraycopy(bestArr, 0, raw, rowStart + 1, stride);
            System.arraycopy(cur, 0, prev, 0, stride);
        }

        byte[] idat = zlibCompress(raw);
        return assemblePng(w, h, 8, colorType, null, null, idat);
    }

    private static int paethPredictor(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a);
        int pb = Math.abs(p - b);
        int pc = Math.abs(p - c);
        if (pa <= pb && pa <= pc) return a;
        if (pb <= pc) return b;
        return c;
    }

    private static byte[] zlibCompress(byte[] input) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(256, input.length / 4));
            byte[] buf = new byte[8192];
            while (!deflater.finished()) {
                int len = deflater.deflate(buf);
                if (len > 0) bos.write(buf, 0, len);
            }
            return bos.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] assemblePng(
            int w, int h, int bitDepth, int colorType,
            byte[] plte, byte[] trns, byte[] idat
    ) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 + idat.length
                + (plte != null ? plte.length + 12 : 0)
                + (trns != null ? trns.length + 12 : 0));
        out.write(PNG_SIG);

        byte[] ihdr = new byte[13];
        writeIntBe(ihdr, 0, w);
        writeIntBe(ihdr, 4, h);
        ihdr[8] = (byte) bitDepth;
        ihdr[9] = (byte) colorType;
        ihdr[10] = 0; // deflate
        ihdr[11] = 0; // adaptive filtering
        ihdr[12] = 0; // non-interlaced
        writeChunk(out, "IHDR", ihdr);
        if (plte != null) writeChunk(out, "PLTE", plte);
        if (trns != null) writeChunk(out, "tRNS", trns);
        writeChunk(out, "IDAT", idat);
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        byte[] lenBytes = new byte[4];
        writeIntBe(lenBytes, 0, data.length);
        out.write(lenBytes);
        out.write(typeBytes);
        if (data.length > 0) out.write(data);

        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        if (data.length > 0) crc.update(data);
        byte[] crcBytes = new byte[4];
        writeIntBe(crcBytes, 0, (int) crc.getValue());
        out.write(crcBytes);
    }

    private static void writeIntBe(byte[] dst, int offset, int v) {
        dst[offset] = (byte) (v >>> 24);
        dst[offset + 1] = (byte) (v >>> 16);
        dst[offset + 2] = (byte) (v >>> 8);
        dst[offset + 3] = (byte) v;
    }
}
