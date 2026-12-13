package kz.kaizerconverter.j2b;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Packs multiple Minecraft item/block/bbmodel textures into a single power-of-2 Bedrock atlas PNG
 * (or a sequence of synchronized animation frames {@code f0..fN} when animated strip textures are present).
 */
public final class TextureStitcher {

    public record SpriteRect(String key, int x, int y, int width, int height) {}

    public record StitchedAtlas(
            BufferedImage image,
            int width,
            int height,
            Map<String, SpriteRect> sprites,
            List<BufferedImage> frames,
            int frametimeTicks
    ) {
        public StitchedAtlas(BufferedImage image, int width, int height, Map<String, SpriteRect> sprites) {
            this(image, width, height, sprites, List.of(image), 2);
        }

        public int frameCount() {
            return frames == null || frames.isEmpty() ? 1 : frames.size();
        }

        public boolean isAnimated() {
            return frameCount() > 1;
        }

        public byte[] toPngBytes() throws IOException {
            return toPngBytes(image);
        }

        public byte[] framePngBytes(int idx) throws IOException {
            return toPngBytes(frames.get(idx));
        }

        private static byte[] toPngBytes(BufferedImage img) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "PNG", bos);
            return bos.toByteArray();
        }
    }

    private record InputTex(BufferedImage raw, int frameW, int frameH, int frameCount, int frametime) {
        BufferedImage frame(int idx) {
            if (frameCount <= 1) return raw;
            int f = idx % frameCount;
            return raw.getSubimage(0, f * frameH, frameW, frameH);
        }
    }

    private static final int MAX_ANIM_FRAMES = 10;
    private final Map<String, InputTex> inputs = new LinkedHashMap<>();

    public void add(String key, BufferedImage img) {
        add(key, img, 2);
    }

    public void add(String key, BufferedImage img, int frametimeTicks) {
        if (key == null || img == null) return;
        if (inputs.containsKey(key)) return;
        int w = Math.max(1, img.getWidth());
        int h = Math.max(1, img.getHeight());
        int count = (h > w && (h % w == 0)) ? (h / w) : 1;
        int fh = count > 1 ? w : h;
        inputs.put(key, new InputTex(img, w, fh, count, Math.max(1, frametimeTicks)));
    }

    public boolean isEmpty() { return inputs.isEmpty(); }
    public int size() { return inputs.size(); }

    public StitchedAtlas stitch() {
        return stitch(true);
    }

    public StitchedAtlas stitch(boolean keepAnimationFrames) {
        if (inputs.isEmpty()) {
            BufferedImage empty = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            return new StitchedAtlas(empty, 16, 16, Map.of());
        }

        int maxFrames = 1;
        int chosenFrametime = 2;
        if (keepAnimationFrames) {
            for (InputTex it : inputs.values()) {
                if (it.frameCount() > maxFrames) {
                    maxFrames = Math.min(MAX_ANIM_FRAMES, it.frameCount());
                    chosenFrametime = it.frametime();
                }
            }
        }

        if (inputs.size() == 1) {
            Map.Entry<String, InputTex> only = inputs.entrySet().iterator().next();
            InputTex it = only.getValue();
            List<BufferedImage> fList = new ArrayList<>(maxFrames);
            for (int f = 0; f < maxFrames; f++) fList.add(it.frame(f));
            return new StitchedAtlas(
                    fList.get(0),
                    it.frameW(),
                    it.frameH(),
                    Map.of(only.getKey(), new SpriteRect(only.getKey(), 0, 0, it.frameW(), it.frameH())),
                    fList,
                    chosenFrametime
            );
        }

        List<Map.Entry<String, InputTex>> sorted = new ArrayList<>(inputs.entrySet());
        sorted.sort(Comparator.comparingInt((Map.Entry<String, InputTex> e) -> e.getValue().frameH()).reversed()
                .thenComparingInt(e -> -e.getValue().frameW()));

        long totalArea = 0;
        int maxW = 16;
        for (var e : sorted) {
            int w = e.getValue().frameW();
            int h = e.getValue().frameH();
            totalArea += (long) w * h;
            if (w > maxW) maxW = w;
        }
        int atlasW = nextPow2(Math.max(maxW, (int) Math.ceil(Math.sqrt(totalArea * 1.35))));
        atlasW = Math.min(2048, Math.max(16, atlasW));

        Map<String, SpriteRect> placed = new LinkedHashMap<>();
        int curX = 0, curY = 0, shelfH = 0;
        for (var e : sorted) {
            int w = e.getValue().frameW();
            int h = e.getValue().frameH();
            if (curX + w > atlasW) {
                curX = 0;
                curY += shelfH;
                shelfH = 0;
            }
            if (w > atlasW) atlasW = nextPow2(w);
            placed.put(e.getKey(), new SpriteRect(e.getKey(), curX, curY, w, h));
            curX += w;
            if (h > shelfH) shelfH = h;
        }
        int atlasH = nextPow2(Math.max(16, curY + shelfH));

        List<BufferedImage> frames = new ArrayList<>(maxFrames);
        for (int f = 0; f < maxFrames; f++) {
            BufferedImage out = new BufferedImage(atlasW, atlasH, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            for (var e : placed.entrySet()) {
                SpriteRect r = e.getValue();
                g.drawImage(inputs.get(e.getKey()).frame(f), r.x(), r.y(), null);
            }
            g.dispose();
            frames.add(out);
        }
        return new StitchedAtlas(frames.get(0), atlasW, atlasH, placed, frames, chosenFrametime);
    }

    private static int nextPow2(int v) {
        int n = 1;
        while (n < v && n < 4096) n <<= 1;
        return n;
    }
}
