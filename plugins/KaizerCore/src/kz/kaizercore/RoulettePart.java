package kz.kaizercore;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Weighted crate roulette renderer supporting multiple spin styles:
 * {@code csgo}, {@code tease}, {@code slot_v}, {@code wheel}, {@code flash}, and {@code flip}.
 */
final class RoulettePart {

    private final JavaSession session;
    final MenuDef.Element el;
    private final double depth;
    private final List<DisplayHandle> ownVisuals = new ArrayList<>();
    private final List<SlotView> pool = new ArrayList<>();

    private DisplayHandle bgDisplay;
    private DisplayHandle needleDisplay;
    private ScheduledTask spinTask;
    private boolean spinning;

    /** true while the reel turns (Live Sync waits instead of rebuilding the menu under it) */
    boolean isSpinning() { return spinning; }
    private final List<MenuDef.Reward> idleStrip = new ArrayList<>();
    private List<MenuDef.Reward> activeStrip;
    private MenuDef.Reward pendingWinner;
    private boolean pendingWin = true;
    private int lastCenterIdx = -1;

    static final MenuDef.Reward MISS_CARD = new MenuDef.Reward(
            "miss", "&c&lMISS!", "minecraft:barrier", "#ef4444", 1, List.of());

    private static final Transformation ZERO_TF = new Transformation(
            new Vector3f(), new AxisAngle4f(), new Vector3f(0.0001f, 0.0001f, 0.0001f), new AxisAngle4f());
    private static final Color CLEAR_BG = Color.fromARGB(0, 0, 0, 0);
    private static final Component MYSTERY_LIT = Texts.component("&l?", "#fde047");
    private static final Component MYSTERY_DIM = Texts.component("&l?", "#f6c453");
    private static final Map<String, Integer> RGB_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private final Map<MenuDef.Reward, ItemStack> rewardItems = new IdentityHashMap<>();
    private final Map<MenuDef.Reward, Component> rewardLabels = new IdentityHashMap<>();

    private static final class SlotView {
        final DisplayHandle cardBg, item, label;
        MenuDef.Reward lastReward;
        int mysteryState; // 0 = card, 1 = dim mystery, 2 = lit mystery
        boolean hidden;
        SlotView(DisplayHandle cardBg, DisplayHandle item, DisplayHandle label) {
            this.cardBg = cardBg;
            this.item = item;
            this.label = label;
        }
    }

    RoulettePart(JavaSession session, MenuDef.Element el, double depth) {
        this.session = session;
        this.el = el;
        this.depth = depth;
        buildIdle();
    }

    private String style() {
        String st = el.spinStyle;
        if (st == null || st.isBlank()) return "csgo";
        return switch (st) {
            case "tease", "slot_v", "flash", "flip" -> st;
            default -> "csgo";
        };
    }

    private void buildIdle() {
        double s = session.guiScaleAt(depth);
        double sNeedle = session.guiScaleAt(depth + 0.00048);
        double boxW = Math.max(16, el.w) * s;
        double boxH = Math.max(16, el.h) * s;
        double TEXT_PX = 0.025;
        String style = style();

        PacketDisplays.beginBatch(session.player);
        try {
            // Frame backdrop
            float bgSx = (float) (boxW / (5 * TEXT_PX)), bgSy = (float) (boxH / (11 * TEXT_PX));
            Vector bgPos = session.worldCenter(el.x + el.w / 2.0, el.y + el.h / 2.0, depth)
                    .subtract(session.rightVec().multiply(0.5 * TEXT_PX * bgSx))
                    .subtract(session.upVec().multiply(5.5 * TEXT_PX * bgSy));
            bgDisplay = PacketDisplays.spawnText(
                    session.plugin, session.player, session.facingLoc(bgPos), Component.text(" "),
                    new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(bgSx, bgSy, 1f), new AxisAngle4f()),
                    (byte) -1, parseArgb(el.bgColor, 235), false, TextDisplay.TextAlignment.CENTER, 200, 0, true);
            ownVisuals.add(bgDisplay);

            // Pointer needle (vertical for horizontal modes, horizontal for slot_v, hidden for flash/flip)
            if (!"flash".equals(style) && !"flip".equals(style)) {
                boolean vert = "slot_v".equals(style);
                float nSx = (float) ((vert ? Math.max(16, el.w) : 2.0) * sNeedle / (5 * TEXT_PX));
                float nSy = (float) ((vert ? 2.0 : Math.max(16, el.h)) * sNeedle / (11 * TEXT_PX));
                Vector nPos = session.worldCenter(el.x + el.w / 2.0, el.y + el.h / 2.0, depth + 0.00048)
                        .subtract(session.rightVec().multiply(0.5 * TEXT_PX * nSx))
                        .subtract(session.upVec().multiply(5.5 * TEXT_PX * nSy));
                needleDisplay = PacketDisplays.spawnText(
                        session.plugin, session.player, session.facingLoc(nPos), Component.text(" "),
                        new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(nSx, nSy, 1f), new AxisAngle4f()),
                        (byte) -1, parseArgb(el.pointerColor, 255), false, TextDisplay.TextAlignment.CENTER, 200, 0, true);
                ownVisuals.add(needleDisplay);
            }

            // Pool visible slots inside viewport
            int visibleCount;
            if ("slot_v".equals(style)) {
                int reels = Math.max(1, Math.min(5, el.reels));
                int cardH = Math.max(14, Math.min(el.slotSize, (int) Math.floor((el.h - 8) * 0.52)));
                int stepV = cardH + Math.max(0, el.slotGap);
                int perReel = Math.max(3, Math.min(5, (int) Math.ceil((double) el.h / stepV) + 2));
                visibleCount = Math.min(25, reels * perReel);
            } else if ("flash".equals(style) || "flip".equals(style)) {
                visibleCount = Math.max(3, Math.min(9, el.cardCount));
            } else {
                int step = Math.max(16, el.slotSize) + Math.max(0, el.slotGap);
                visibleCount = Math.max(4, Math.min(11, (int) Math.ceil((double) el.w / step) + 3));
            }
            Color transparentBg = Color.fromARGB(0, 0, 0, 0);
            for (int i = 0; i < visibleCount; i++) {
                DisplayHandle cBg = PacketDisplays.spawnText(
                        session.plugin, session.player, session.facingLoc(bgPos), Component.text(" "),
                        DisplayHandle.IDENTITY_TF, (byte) -1, transparentBg, false, TextDisplay.TextAlignment.CENTER, 200, 1, true);
                DisplayHandle itemD = PacketDisplays.spawnItem(
                        session.plugin, session.player, session.itemFacingLoc(bgPos), null,
                        ItemDisplay.ItemDisplayTransform.GUI, DisplayHandle.IDENTITY_TF, 1, true);
                DisplayHandle labD = PacketDisplays.spawnText(
                        session.plugin, session.player, session.facingLoc(bgPos), Component.empty(),
                        DisplayHandle.IDENTITY_TF, (byte) -1, transparentBg, true, TextDisplay.TextAlignment.CENTER, 120, 1, true);
                ownVisuals.add(cBg);
                ownVisuals.add(itemD);
                ownVisuals.add(labD);
                pool.add(new SlotView(cBg, itemD, labD));
            }

            List<MenuDef.Reward> src = el.rewards;
            if (src.isEmpty()) src = List.of(new MenuDef.Reward("r1", "Prize", "minecraft:diamond", "#3b82f6", 10, List.of()));
            for (int i = 0; i < 24; i++) idleStrip.add(src.get(i % src.size()));
            renderIdle();
        } finally {
            PacketDisplays.endBatch(session.player);
        }
    }

    private void renderIdle() {
        String style = style();
        List<MenuDef.Reward> src = el.rewards.isEmpty() ? idleStrip.subList(0, 1) : el.rewards;
        if ("flash".equals(style)) {
            int count = Math.max(3, Math.min(9, el.cardCount));
            List<MenuDef.Reward> board = new ArrayList<>(count);
            for (int i = 0; i < count; i++) board.add(src.get(i % src.size()));
            renderFlash(board, 0, false);
        } else if ("flip".equals(style)) {
            int count = Math.max(3, Math.min(9, el.cardCount));
            List<MenuDef.Reward> board = new ArrayList<>(count);
            for (int i = 0; i < count; i++) board.add(src.get(i % src.size()));
            renderFlipGrid(board, -1, false, 1.0, false, false);
        } else if ("slot_v".equals(style)) {
            int reels = Math.max(1, Math.min(5, el.reels));
            int cardH = Math.max(14, Math.min(el.slotSize, (int) Math.floor((el.h - 8) * 0.52)));
            int stepV = cardH + Math.max(0, el.slotGap);
            double offY = (el.h - cardH) / 2.0 - 2 * stepV;
            List<List<MenuDef.Reward>> strips = new ArrayList<>(reels);
            double[] offsets = new double[reels];
            for (int r = 0; r < reels; r++) {
                List<MenuDef.Reward> rs = new ArrayList<>(24);
                for (int i = 0; i < 24; i++) rs.add(src.get((i + r) % src.size()));
                strips.add(rs);
                offsets[r] = offY;
            }
            renderVerticalReels(strips, offsets);
        } else {
            int step = Math.max(16, el.slotSize) + Math.max(0, el.slotGap);
            int startOff = Math.round((el.w - el.slotSize) / 2.0f - 3 * step);
            renderHorizontalStrip(idleStrip, startOff);
        }
    }

    boolean startSpin() {
        if (spinning || el.rewards.isEmpty()) return false;
        spinning = true;
        pendingWin = rollIsWin(el);
        pendingWinner = rollWinner(el.rewards);
        MenuDef.Reward outcome = pendingWin ? pendingWinner : MISS_CARD;
        MenuDef.Reward rareBait = rarestReward(el.rewards, outcome);
        MenuDef.Reward secondBait = rarestReward(el.rewards, rareBait);
        String style = style();
        int totalTicks = Math.max(20, (int) Math.round(el.durationSec * 20.0));
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        lastCenterIdx = -1;

        if ("flash".equals(style)) {
            int count = Math.max(3, Math.min(9, el.cardCount));
            int pickSlot = rng.nextInt(count);
            int baitSlot = (pickSlot - 1 + count) % count;
            int hops = Math.max(20, (int) Math.round(el.durationSec * 8.0));
            final int startOff = ((pickSlot - hops) % count + count) % count;
            List<MenuDef.Reward> board = new ArrayList<>(count);
            for (int i = 0; i < count; i++) board.add(el.rewards.get(rng.nextInt(el.rewards.size())));
            final int[] lastHop = {-1};
            final int[] tick = {0};
            spinTask = Sched.entityRepeat(session.plugin, session.player, 1, () -> {
                if (session.closed || !spinning) { stopTask(); return; }
                tick[0]++;
                double p = Math.min(1.0, (double) tick[0] / totalTicks);
                int hop = Math.min(hops, (int) Math.floor((1.0 - Math.pow(1.0 - p, 3.5)) * (hops + 0.99)));
                if (hop != lastHop[0] || p >= 1.0) {
                    lastHop[0] = hop;
                    for (int i = 0; i < count; i++) board.set(i, el.rewards.get(rng.nextInt(el.rewards.size())));
                    board.set(baitSlot, rareBait);
                    boolean atEnd = hop >= hops || p >= 1.0;
                    int active = atEnd ? pickSlot : (startOff + hop) % count;
                    if (atEnd) board.set(pickSlot, outcome);
                    lastCenterIdx = active;
                    if (!atEnd) Actions.playSoundPitch(session.player, el.tickSound, (float) (0.82 + 0.65 * p));
                }
                renderFlash(board, lastCenterIdx, true);
                if (tick[0] >= totalTicks) finishSpin();
            });
            return true;
        }

        if ("flip".equals(style)) {
            int count = Math.max(3, Math.min(9, el.cardCount));
            int pickSlot = rng.nextInt(count);
            int hops = Math.max(14, (int) Math.round(el.durationSec * 6.0));
            final int startOff = ((pickSlot - hops) % count + count) % count;
            List<MenuDef.Reward> finalBoard = new ArrayList<>(count);
            int rareDecoy = (pickSlot + 1) % count;
            for (int i = 0; i < count; i++) {
                if (i == pickSlot) finalBoard.add(outcome);
                else if (i == rareDecoy) finalBoard.add(rareBait);
                else finalBoard.add(el.rewards.get(rng.nextInt(el.rewards.size())));
            }
            final int[] tick = {0};
            final boolean[] cue = {false, false};
            final double reveal = Math.min(0.5, 2.5 / el.durationSec);
            final double pShuffle = 1.0 - reveal, pFlip = pShuffle + reveal * 0.44, pBeat = pFlip + reveal * 0.20;
            spinTask = Sched.entityRepeat(session.plugin, session.player, 1, () -> {
                if (session.closed || !spinning) { stopTask(); return; }
                tick[0]++;
                double p = Math.min(1.0, (double) tick[0] / totalTicks);
                if (p < pShuffle) {
                    double sp = p / pShuffle;
                    int hop = Math.min(hops, (int) Math.floor((1.0 - Math.pow(1.0 - sp, 2.8)) * (hops + 0.99)));
                    int active = hop >= hops ? pickSlot : (startOff + hop) % count;
                    if (active != lastCenterIdx) {
                        lastCenterIdx = active;
                        Actions.playSoundPitch(session.player, el.tickSound, (float) (0.85 + 0.60 * sp));
                    }
                    renderFlipGrid(finalBoard, active, false, 1.0, false, false);
                } else if (p < pFlip) {
                    if (!cue[0]) {
                        cue[0] = true;
                        Actions.playSound(session.player, "minecraft:item.book.page_turn;1.0;1.15");
                    }
                    double fp = (p - pShuffle) / (pFlip - pShuffle);
                    double sx = Math.max(0.1, Math.abs(Math.cos(fp * Math.PI)));
                    renderFlipGrid(finalBoard, pickSlot, false, sx, fp >= 0.5, true);
                } else if (p < pBeat) {
                    if (!cue[1]) {
                        cue[1] = true;
                        Actions.playSound(session.player, "minecraft:block.note_block.bass;0.9;0.9");
                    }
                    double beat = Math.sin((p - pFlip) / (pBeat - pFlip) * Math.PI);
                    renderFlipGrid(finalBoard, pickSlot, false, 1.0 + 0.08 * beat, true, false);
                } else {
                    double fp2 = Math.min(1.0, (p - pBeat) / (1.0 - pBeat));
                    double sx2 = Math.max(0.1, Math.abs(Math.cos(fp2 * Math.PI)));
                    renderFlipGrid(finalBoard, pickSlot, fp2 >= 0.5, p >= 1.0 ? 1.0 : sx2, true, false);
                }
                if (tick[0] >= totalTicks) finishSpin();
            });
            return true;
        }

        int WIN_SLOT = winSlot(el.durationSec);
        int STRIP = WIN_SLOT + 8;

        if ("slot_v".equals(style)) {
            int reels = Math.max(1, Math.min(5, el.reels));
            MenuDef.Reward[] reelTargets = new MenuDef.Reward[reels];
            MenuDef.Reward slotBait = rng.nextDouble() < 0.65 ? rarestReward(el.rewards, null) : pendingWinner;
            if (pendingWin) {
                for (int r = 0; r < reels; r++) reelTargets[r] = pendingWinner;
            } else if (reels >= 2) {
                boolean nearMiss = rng.nextDouble() < 0.75;
                if (nearMiss) {
                    for (int r = 0; r < reels - 1; r++) reelTargets[r] = slotBait;
                    reelTargets[reels - 1] = pickDifferent(el.rewards, slotBait, rng);
                } else {
                    for (int r = 0; r < reels; r++) reelTargets[r] = el.rewards.get(rng.nextInt(el.rewards.size()));
                    boolean allSame = true;
                    for (int r = 1; r < reels; r++) {
                        if (!sameRewardItem(reelTargets[r], reelTargets[0])) { allSame = false; break; }
                    }
                    if (allSame) reelTargets[reels - 1] = pickDifferent(el.rewards, reelTargets[0], rng);
                }
            } else {
                reelTargets[0] = MISS_CARD;
            }

            List<List<MenuDef.Reward>> strips = new ArrayList<>(reels);
            for (int r = 0; r < reels; r++) {
                List<MenuDef.Reward> rs = new ArrayList<>(STRIP);
                MenuDef.Reward target = reelTargets[r];
                MenuDef.Reward neighbor = (!pendingWin && r == reels - 1 && reels >= 2) ? slotBait : rarestReward(el.rewards, target);
                int nSlot = rng.nextBoolean() ? WIN_SLOT - 1 : WIN_SLOT + 1;
                for (int i = 0; i < STRIP; i++) {
                    if (i == WIN_SLOT) rs.add(target);
                    else if (i == nSlot) rs.add(neighbor);
                    else rs.add(el.rewards.get(rng.nextInt(el.rewards.size())));
                }
                strips.add(rs);
            }
            int cardH = Math.max(14, Math.min(el.slotSize, (int) Math.floor((el.h - 8) * 0.52)));
            int stepV = cardH + Math.max(0, el.slotGap);
            double startY = (el.h - cardH) / 2.0 - 2 * stepV;
            double targetY = (el.h - cardH) / 2.0 - WIN_SLOT * stepV;
            final int[] tick = {0};
            final boolean[] reelLocked = new boolean[reels];
            spinTask = Sched.entityRepeat(session.plugin, session.player, 1, () -> {
                if (session.closed || !spinning) { stopTask(); return; }
                tick[0]++;
                double p = Math.min(1.0, (double) tick[0] / totalTicks);
                double[] offsets = new double[reels];
                for (int r = 0; r < reels; r++) {
                    double endP = reels == 1 ? 1.0 : (0.38 + 0.62 * Math.pow((double) r / (reels - 1), 1.35));
                    double rp = Math.min(1.0, p / endP);
                    double ease = 1.0 - Math.pow(1.0 - rp, 4.6);
                    offsets[r] = startY + (targetY - startY) * ease;
                    if (rp >= 1.0 && !reelLocked[r]) {
                        reelLocked[r] = true;
                        if (r < reels - 1) {
                            Actions.playSoundPitch(session.player, "minecraft:block.note_block.pling;0.9;1.0", (float) (1.0 + 0.28 * r));
                        }
                    }
                }
                renderVerticalReels(strips, offsets);
                int centerTile = (int) Math.round(((el.h / 2.0) - offsets[reels - 1] - cardH / 2.0) / stepV);
                if (centerTile != lastCenterIdx) {
                    lastCenterIdx = centerTile;
                    Actions.playSoundPitch(session.player, el.tickSound, (float) (0.82 + 0.55 * p));
                }
                if (tick[0] >= totalTicks) finishSpin();
            });
            return true;
        }

        // 'csgo' or 'tease'
        boolean teaseMode = "tease".equals(style);
        activeStrip = new ArrayList<>(STRIP);
        int edgeDir = rng.nextBoolean() ? 1 : -1;
        for (int i = 0; i < STRIP; i++) {
            if (i == WIN_SLOT) activeStrip.add(outcome);
            else if (teaseMode && i == WIN_SLOT + 1) activeStrip.add(rareBait);
            else if (teaseMode && i == WIN_SLOT - 1) activeStrip.add(secondBait);
            else if (!teaseMode && i == WIN_SLOT + edgeDir) activeStrip.add(rareBait);
            else if (!teaseMode && i == WIN_SLOT - edgeDir) activeStrip.add(secondBait);
            else activeStrip.add(el.rewards.get(rng.nextInt(el.rewards.size())));
        }
        int step = Math.max(16, el.slotSize) + Math.max(0, el.slotGap);
        double startX = (el.w - el.slotSize) / 2.0 - 2 * step;
        double jitter = teaseMode
                ? (rng.nextDouble() - 0.5) * el.slotSize * 0.24
                : edgeDir * (0.28 + rng.nextDouble() * 0.16) * el.slotSize;
        double targetX = (el.w - el.slotSize) / 2.0 - WIN_SLOT * step + jitter;
        double overshootX = targetX - step * 0.92;
        final int[] tick = {0};
        final boolean[] teaseCue = {false};
        final double tail = Math.min(0.28, 2.0 / el.durationSec);
        final double pRun = 1.0 - tail, pHold = pRun + tail * (0.12 / 0.28);
        spinTask = Sched.entityRepeat(session.plugin, session.player, 1, () -> {
            if (session.closed || !spinning) { stopTask(); return; }
            tick[0]++;
            double p = Math.min(1.0, (double) tick[0] / totalTicks);
            double offsetPx;
            if (teaseMode) {
                if (p <= pRun) {
                    double q = p / pRun;
                    double ease = 1.0 - Math.pow(1.0 - q, 3.6);
                    offsetPx = startX + (overshootX - startX) * ease;
                } else if (p <= pHold) {
                    double q = (p - pRun) / (pHold - pRun);
                    offsetPx = overshootX + step * 0.08 * q;
                    if (!teaseCue[0] && q >= 0.35) {
                        teaseCue[0] = true;
                        Actions.playSoundPitch(session.player, el.tickSound, 1.45f);
                    }
                } else {
                    double q = (p - pHold) / (1.0 - pHold);
                    double smooth = q < 0.5 ? 4 * q * q * q : 1 - Math.pow(-2 * q + 2, 3) / 2;
                    double holdEnd = overshootX + step * 0.08;
                    offsetPx = holdEnd + (targetX - holdEnd) * smooth;
                }
            } else {
                double ease = 1.0 - Math.pow(1.0 - p, 4.5);
                offsetPx = startX + (targetX - startX) * ease;
            }
            renderHorizontalStrip(activeStrip, offsetPx);
            int centerTile = (int) Math.round(((el.w / 2.0) - offsetPx - el.slotSize / 2.0) / step);
            if (centerTile != lastCenterIdx) {
                lastCenterIdx = centerTile;
                Actions.playSoundPitch(session.player, el.tickSound, (float) (0.82 + 0.58 * p));
            }
            if (tick[0] >= totalTicks) finishSpin();
        });
        return true;
    }

    /** Where the winning card sits on the tape: 34 at the default 4.2 s, further out for longer spins */
    static int winSlot(double durationSec) {
        return Math.max(34, Math.min(320, (int) Math.round(durationSec * 8.0)));
    }

    private void stopTask() {
        if (spinTask != null) { spinTask.cancel(); spinTask = null; }
    }

    private void finishSpin() {
        stopTask();
        spinning = false;
        MenuDef.Reward win = pendingWinner;
        if (pendingWin && win != null) {
            session.plugin.setSessionVar(session.player.getUniqueId(), "reward_id", win.id());
            session.plugin.setSessionVar(session.player.getUniqueId(), "reward_name", win.name());
            session.plugin.setSessionVar(session.player.getUniqueId(), "reward_item", win.item());
            Actions.playSound(session.player, el.winSound);
            Actions.runList(session.plugin, session.player, session.menu, win.actions(), false);
            session.refreshNow();
        } else {
            session.plugin.setSessionVar(session.player.getUniqueId(), "reward_id", "miss");
            session.plugin.setSessionVar(session.player.getUniqueId(), "reward_name", "MISS");
            session.plugin.setSessionVar(session.player.getUniqueId(), "reward_item", "");
            Actions.playSound(session.player, el.loseSound);
            if (el.loseMessage != null && !el.loseMessage.isBlank()) {
                session.player.sendMessage(Texts.component(session.plugin.resolveText(session.player, el.loseMessage)));
            }
            session.refreshNow();
        }
    }

    private ItemStack cachedRewardItem(MenuDef.Reward rw) {
        if (Items.dynamic(rw.item())) return Items.resolve(session.plugin, session.player, rw.item(), false);
        if (rewardItems.containsKey(rw)) return rewardItems.get(rw);
        ItemStack st = Items.resolve(session.plugin, session.player, rw.item(), false);
        rewardItems.put(rw, st);
        return st;
    }

    private Component cachedRewardLabel(MenuDef.Reward rw) {
        return rewardLabels.computeIfAbsent(rw, r -> Texts.component(r.name(), "#f1f5f9"));
    }

    private void drawCard(SlotView sv, MenuDef.Reward rw, double cx, double cy, double cardW, double cardH, int alpha, double labelScaleMul) {
        sv.hidden = false;
        double dCard = depth + 0.00012;
        double dItem = depth + 0.00024;
        double dLab = depth + 0.00036;
        double sCard = session.guiScaleAt(dCard);
        double sItem = session.guiScaleAt(dItem);
        double sLab = session.guiScaleAt(dLab);
        double TEXT_PX = 0.025;

        double bgW = cardW * sCard, bgH = cardH * sCard;
        float cSx = (float) (bgW / (5 * TEXT_PX)), cSy = (float) (bgH / (11 * TEXT_PX));
        Vector cPos = session.worldCenter(cx, cy, dCard)
                .subtract(session.rightVec().multiply(0.5 * TEXT_PX * cSx))
                .subtract(session.upVec().multiply(5.5 * TEXT_PX * cSy));
        sv.cardBg.setBackgroundColor(parseArgb(rw.color(), alpha));
        sv.cardBg.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(cSx, cSy, 1f), new AxisAngle4f()));
        Location cLoc = session.facingLoc(cPos);
        sv.cardBg.teleport(cLoc.getX(), cLoc.getY(), cLoc.getZ(), cLoc.getYaw(), cLoc.getPitch());

        float itemScale = (float) (Math.min(cardW, cardH) * 0.56 * sItem);
        Vector iPos = session.worldCenter(cx, cy - Math.max(1.5, cardH * 0.07), dItem);
        boolean switched = sv.lastReward != rw || sv.mysteryState != 0;
        if (switched) {
            sv.item.setItemStack(cachedRewardItem(rw));
            sv.label.setText(cachedRewardLabel(rw));
            sv.lastReward = rw;
            sv.mysteryState = 0;
        }
        sv.item.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(itemScale, itemScale, Math.max(0.005f, itemScale * 0.05f)), new AxisAngle4f()));
        Location iLoc = session.itemFacingLoc(iPos);
        sv.item.teleport(iLoc.getX(), iLoc.getY(), iLoc.getZ(), iLoc.getYaw(), iLoc.getPitch());

        double kLab = 0.52 * labelScaleMul;
        float lScale = (float) (sLab * kLab / TEXT_PX);
        Vector lPos = session.worldCenter(cx, cy + cardH * 0.34 + 4.5 * kLab, dLab);
        sv.label.setTextOpacity(alpha < 100 ? (byte) 140 : (byte) -1);
        sv.label.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(lScale, lScale, lScale), new AxisAngle4f()));
        Location lLoc = session.facingLoc(lPos);
        sv.label.teleport(lLoc.getX(), lLoc.getY(), lLoc.getZ(), lLoc.getYaw(), lLoc.getPitch());
    }

    private void drawMysteryCard(SlotView sv, double cx, double cy, double cardW, double cardH, int alpha, boolean lit) {
        sv.hidden = false;
        double dCard = depth + 0.00012;
        double dLab = depth + 0.00036;
        double sCard = session.guiScaleAt(dCard);
        double sLab = session.guiScaleAt(dLab);
        double TEXT_PX = 0.025;

        double bgW = cardW * sCard, bgH = cardH * sCard;
        float cSx = (float) (bgW / (5 * TEXT_PX)), cSy = (float) (bgH / (11 * TEXT_PX));
        Vector cPos = session.worldCenter(cx, cy, dCard)
                .subtract(session.rightVec().multiply(0.5 * TEXT_PX * cSx))
                .subtract(session.upVec().multiply(5.5 * TEXT_PX * cSy));
        sv.cardBg.setBackgroundColor(parseArgb(lit ? "#d97706" : "#252f4a", alpha));
        sv.cardBg.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(cSx, cSy, 1f), new AxisAngle4f()));
        Location cLoc = session.facingLoc(cPos);
        sv.cardBg.teleport(cLoc.getX(), cLoc.getY(), cLoc.getZ(), cLoc.getYaw(), cLoc.getPitch());

        sv.item.setTransformation(ZERO_TF);

        double kQ = 1.45 * Math.min(1.0, cardW / 40.0);
        float qScale = (float) (sLab * kQ / TEXT_PX);
        Vector qPos = session.worldCenter(cx, cy + 5.0 * kQ, dLab);
        int wantState = lit ? 2 : 1;
        if (sv.mysteryState != wantState) {
            sv.label.setText(lit ? MYSTERY_LIT : MYSTERY_DIM);
            sv.mysteryState = wantState;
            sv.lastReward = null;
        }
        sv.label.setTextOpacity(alpha < 100 ? (byte) 150 : (byte) -1);
        sv.label.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(qScale, qScale, qScale), new AxisAngle4f()));
        Location qLoc = session.facingLoc(qPos);
        sv.label.teleport(qLoc.getX(), qLoc.getY(), qLoc.getZ(), qLoc.getYaw(), qLoc.getPitch());
    }

    private void renderHorizontalStrip(List<MenuDef.Reward> strip, double offsetPx) {
        int step = Math.max(16, el.slotSize) + Math.max(0, el.slotGap);
        int baseCardH = Math.max(14, Math.min(el.h - 6, el.slotSize));
        double baseCy = el.y + el.h / 2.0;

        PacketDisplays.beginBatch(session.player);
        try {
            int firstVisible = Math.max(0, (int) Math.floor((-offsetPx - step) / step));
            for (int pIdx = 0; pIdx < pool.size(); pIdx++) {
                SlotView sv = pool.get(pIdx);
                int sIdx = firstVisible + pIdx;
                if (sIdx < 0 || sIdx >= strip.size()) { hideSlot(sv); continue; }
                double cx = el.x + offsetPx + sIdx * step + el.slotSize / 2.0;
                if (cx < el.x + el.slotSize * 0.35 || cx > el.x + el.w - el.slotSize * 0.35) { hideSlot(sv); continue; }
                drawCard(sv, strip.get(sIdx), cx, baseCy, el.slotSize, baseCardH, 145, 1.0);
            }
        } finally {
            PacketDisplays.endBatch(session.player);
        }
    }

    private void renderVerticalReels(List<List<MenuDef.Reward>> strips, double[] offsetsPy) {
        int reels = Math.max(1, Math.min(strips.size(), offsetsPy.length));
        int gap = Math.max(0, el.slotGap);
        double availW = Math.max(20, el.w - 12 - (reels - 1) * gap);
        double colW = availW / reels;
        int cardW = Math.max(14, Math.min(el.slotSize, (int) Math.floor(colW)));
        int cardH = Math.max(14, Math.min(el.slotSize, (int) Math.floor((el.h - 8) * 0.52)));
        int stepV = cardH + gap;
        double totalW = reels * cardW + (reels - 1) * gap;
        double startX = el.x + (el.w - totalW) * 0.5;

        PacketDisplays.beginBatch(session.player);
        try {
            int pIdx = 0;
            for (int r = 0; r < reels && pIdx < pool.size(); r++) {
                List<MenuDef.Reward> strip = strips.get(r);
                double offsetPy = offsetsPy[r];
                double cx = startX + r * (cardW + gap) + cardW / 2.0;
                int firstVisible = Math.max(0, (int) Math.floor((-offsetPy - stepV) / stepV));
                for (int k = 0; k < 5 && pIdx < pool.size(); k++) {
                    int sIdx = firstVisible + k;
                    if (sIdx < 0 || sIdx >= strip.size()) continue;
                    double cy = el.y + offsetPy + sIdx * stepV + cardH / 2.0;
                    if (cy < el.y + cardH * 0.35 || cy > el.y + el.h - cardH * 0.35) continue;
                    drawCard(pool.get(pIdx++), strip.get(sIdx), cx, cy, cardW, cardH, 160, 0.95);
                }
            }
            while (pIdx < pool.size()) hideSlot(pool.get(pIdx++));
        } finally {
            PacketDisplays.endBatch(session.player);
        }
    }

    private double[] gridCardLayout(int count) {
        int rows = count >= 6 ? 2 : 1;
        int colsTop = (int) Math.ceil((double) count / rows);
        int gap = Math.max(0, el.slotGap);
        double availW = Math.max(24, el.w - 16);
        double availH = Math.max(24, el.h - 14);
        double maxW = Math.floor((availW - (colsTop - 1) * gap) / colsTop);
        double maxH = Math.floor((availH - (rows - 1) * gap) / rows);
        double size = Math.max(14, Math.min(el.slotSize, Math.min(maxW, maxH)));
        return new double[]{rows, colsTop, gap, size};
    }

    private void renderFlash(List<MenuDef.Reward> board, int activeIdx, boolean activeHighlight) {
        int count = Math.min(pool.size(), Math.max(1, board.size()));
        double[] g = gridCardLayout(count);
        int rows = (int) g[0], colsTop = (int) g[1];
        double gap = g[2], size = g[3];
        double totalH = rows * size + (rows - 1) * gap;
        double startY = el.y + (el.h - totalH) * 0.5;
        PacketDisplays.beginBatch(session.player);
        try {
            for (int pIdx = 0; pIdx < pool.size(); pIdx++) {
                SlotView sv = pool.get(pIdx);
                if (pIdx >= count) { hideSlot(sv); continue; }
                int row = pIdx < colsTop ? 0 : 1;
                int rowCols = row == 0 ? colsTop : (count - colsTop);
                int col = row == 0 ? pIdx : (pIdx - colsTop);
                double rowW = rowCols * size + (rowCols - 1) * gap;
                double startX = el.x + (el.w - rowW) * 0.5;
                double cx = startX + col * (size + gap) + size * 0.5;
                double cy = startY + row * (size + gap) + size * 0.5;
                boolean lit = activeHighlight && pIdx == activeIdx;
                double mul = lit ? 1.12 : 0.94;
                drawCard(sv, board.get(pIdx), cx, cy, size * mul, size * mul, lit ? 230 : 85, lit ? 1.05 : 0.9);
            }
        } finally {
            PacketDisplays.endBatch(session.player);
        }
    }

    private void renderFlipGrid(List<MenuDef.Reward> board, int focusIdx, boolean focusRevealed, double widthPulse, boolean othersRevealed, boolean othersFlipping) {
        int count = Math.min(pool.size(), Math.max(1, board.size()));
        double[] g = gridCardLayout(count);
        int rows = (int) g[0], colsTop = (int) g[1];
        double gap = g[2], size = g[3];
        double totalH = rows * size + (rows - 1) * gap;
        double startY = el.y + (el.h - totalH) * 0.5;
        PacketDisplays.beginBatch(session.player);
        try {
            for (int pIdx = 0; pIdx < pool.size(); pIdx++) {
                SlotView sv = pool.get(pIdx);
                if (pIdx >= count) { hideSlot(sv); continue; }
                int row = pIdx < colsTop ? 0 : 1;
                int rowCols = row == 0 ? colsTop : (count - colsTop);
                int col = row == 0 ? pIdx : (pIdx - colsTop);
                double rowW = rowCols * size + (rowCols - 1) * gap;
                double startX = el.x + (el.w - rowW) * 0.5;
                double cx = startX + col * (size + gap) + size * 0.5;
                double cy = startY + row * (size + gap) + size * 0.5;
                boolean isFocus = pIdx == focusIdx;
                if (isFocus) {
                    double sx = othersFlipping ? 1.0 : widthPulse;
                    if (focusRevealed) {
                        drawCard(sv, board.get(pIdx), cx, cy, size * 1.10 * sx, size * 1.10, 230, 1.05);
                    } else {
                        drawMysteryCard(sv, cx, cy, size * sx, size, 225, true);
                    }
                } else {
                    boolean dim = focusIdx >= 0;
                    double sx = othersFlipping ? widthPulse : 1.0;
                    if (othersRevealed) {
                        drawCard(sv, board.get(pIdx), cx, cy, size * sx, size, 85, 0.9);
                    } else {
                        drawMysteryCard(sv, cx, cy, size * sx, size, dim ? 105 : 185, false);
                    }
                }
            }
        } finally {
            PacketDisplays.endBatch(session.player);
        }
    }

    private void hideSlot(SlotView sv) {
        if (sv.hidden) return;
        sv.hidden = true;
        sv.cardBg.setBackgroundColor(CLEAR_BG);
        sv.cardBg.setTransformation(ZERO_TF);
        sv.item.setTransformation(ZERO_TF);
        sv.label.setTextOpacity((byte) 8);
    }

    static boolean rollIsWin(MenuDef.Element el) {
        return el.winChance >= 100.0 || ThreadLocalRandom.current().nextDouble() * 100.0 < el.winChance;
    }

    static MenuDef.Reward rollWinner(List<MenuDef.Reward> rewards) {
        double total = 0;
        for (MenuDef.Reward r : rewards) total += Math.max(0.01, r.weight());
        double roll = ThreadLocalRandom.current().nextDouble() * total;
        for (MenuDef.Reward r : rewards) {
            roll -= Math.max(0.01, r.weight());
            if (roll <= 0) return r;
        }
        return rewards.get(0);
    }

    static MenuDef.Reward rarestReward(List<MenuDef.Reward> rewards, MenuDef.Reward exclude) {
        MenuDef.Reward best = null;
        for (MenuDef.Reward r : rewards) {
            if (exclude != null && sameRewardItem(r, exclude)) continue;
            if (best == null || r.weight() < best.weight()) best = r;
        }
        return best != null ? best : rewards.get(0);
    }

    static MenuDef.Reward pickDifferent(List<MenuDef.Reward> rewards, MenuDef.Reward exclude, ThreadLocalRandom rng) {
        List<MenuDef.Reward> diff = new ArrayList<>();
        for (MenuDef.Reward r : rewards) {
            if (!sameRewardItem(r, exclude)) diff.add(r);
        }
        return diff.isEmpty() ? MISS_CARD : diff.get(rng.nextInt(diff.size()));
    }

    private static boolean sameRewardItem(MenuDef.Reward a, MenuDef.Reward b) {
        if (a == null || b == null) return false;
        return a.id().equals(b.id()) || a.item().equalsIgnoreCase(b.item());
    }

    void collectAndDestroy(List<Integer> packetIds) {
        spinning = false;
        stopTask();
        for (DisplayHandle h : ownVisuals) {
            if (h.isPacket()) {
                if (h.isSpawned()) packetIds.add(h.entityId());
                h.markDestroyedQuietly();
            } else {
                h.destroy();
            }
        }
        ownVisuals.clear();
        pool.clear();
    }

    void destroy() {
        List<Integer> packetIds = new ArrayList<>();
        collectAndDestroy(packetIds);
        PacketDisplays.destroyBatch(session.player, packetIds);
    }

    private static Color parseArgb(String hex, int alpha) {
        String key = hex == null ? "" : hex;
        int rgb = RGB_CACHE.computeIfAbsent(key, k -> {
            try {
                return Integer.parseInt(k.replace("#", "").trim(), 16);
            } catch (NumberFormatException ex) {
                return (16 << 16) | (20 << 8) | 32;
            }
        });
        return Color.fromARGB(alpha, (rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255);
    }
}
