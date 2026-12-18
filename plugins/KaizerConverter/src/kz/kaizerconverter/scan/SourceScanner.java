package kz.kaizerconverter.scan;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Auto-detects installed resource pack plugins, 3D model plugins, dialogue plugins,
 * and HUD plugins inside the server's {@code plugins/} directory, and computes
 * deterministic streaming SHA-256 fingerprints per module for incremental caching.
 */
public final class SourceScanner {

    public record DetectedPack(String sourceName, Path path, boolean isZip) {}

    public record ScanResult(
            List<DetectedPack> resourcePacks,
            List<Path> betterModelDirs,
            List<Path> modelEngineDirs,
            int bbmodelCount,
            Path luxDialoguesDir,
            Path betterHudDir,
            String hudPluginName,
            Map<String, String> moduleHashes
    ) {
        public boolean hasResourcePacks() { return !resourcePacks.isEmpty(); }
        public boolean hasModels() { return bbmodelCount > 0; }
        public boolean hasLuxDialogues() { return luxDialoguesDir != null; }
        public boolean hasBetterHud() { return betterHudDir != null; }
        public boolean hasHud() { return betterHudDir != null; }
        public Path hudDir() { return betterHudDir; }
    }

    private final Path pluginsDir;
    private final Path inputDir;
    private final List<String> extraPacks;

    public SourceScanner(Path pluginsDir, Path inputDir, List<String> extraPacks) {
        this.pluginsDir = pluginsDir;
        this.inputDir = inputDir;
        this.extraPacks = extraPacks == null ? List.of() : List.copyOf(extraPacks);
    }

    public ScanResult scan() {
        List<DetectedPack> packs = new ArrayList<>();

        // 1. CraftEngine: mount resources/*/resourcepack base layers UNDER generated/resource_pack.zip
        Path ceRes = pluginsDir.resolve("CraftEngine").resolve("resources");
        if (Files.isDirectory(ceRes)) {
            try (Stream<Path> s = Files.list(ceRes)) {
                s.sorted().forEach(sub -> {
                    Path rp = sub.resolve("resourcepack");
                    if (Files.isDirectory(rp.resolve("assets"))) {
                        packs.add(new DetectedPack("CraftEngine:res:" + sub.getFileName(), rp, false));
                    }
                });
            } catch (IOException ignored) {}
        }
        Path ceGen = pluginsDir.resolve("CraftEngine").resolve("generated");
        Path ceZip = ceGen.resolve("resource_pack.zip");
        if (Files.isRegularFile(ceZip)) {
            packs.add(new DetectedPack("CraftEngine", ceZip, true));
        } else if (Files.isDirectory(ceGen)) {
            findNewestZip(ceGen).ifPresent(z -> packs.add(new DetectedPack("CraftEngine", z, true)));
        }

        // 2. ItemsAdder: mount contents/*/resourcepack base layers (raw armor layers & un-stripped textures!)
        //    UNDER output/generated.zip (overlays, atlases, merged fonts & items)
        Path iaContents = pluginsDir.resolve("ItemsAdder").resolve("contents");
        if (Files.isDirectory(iaContents)) {
            try (Stream<Path> s = Files.list(iaContents)) {
                s.sorted().forEach(sub -> {
                    Path rp = sub.resolve("resourcepack");
                    if (Files.isDirectory(rp.resolve("assets"))) {
                        packs.add(new DetectedPack("ItemsAdder:contents:" + sub.getFileName(), rp, false));
                    }
                });
            } catch (IOException ignored) {}
        }
        Path iaOut = pluginsDir.resolve("ItemsAdder").resolve("output");
        if (!addZipIfExists(packs, "ItemsAdder", iaOut.resolve("generated.zip"))) {
            if (Files.isDirectory(iaOut)) {
                findNewestZip(iaOut).ifPresent(z -> packs.add(new DetectedPack("ItemsAdder", z, true)));
            }
        }
        if (packs.stream().noneMatch(p -> p.sourceName().equals("ItemsAdder"))) {
            addZipIfExists(packs, "ItemsAdder", pluginsDir.resolve("ItemsAdder").resolve("storage").resolve("resource_pack.zip"));
        }

        // 3. Nexo: unzipped pack/assets + external_packs/*.zip UNDER pack/pack.zip
        Path nexoPack = pluginsDir.resolve("Nexo").resolve("pack");
        if (Files.isDirectory(nexoPack.resolve("assets"))) {
            packs.add(new DetectedPack("Nexo:dir", nexoPack, false));
        }
        Path nexoExt = nexoPack.resolve("external_packs");
        if (Files.isDirectory(nexoExt)) {
            try (Stream<Path> s = Files.list(nexoExt)) {
                s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                        .sorted().forEach(z -> packs.add(new DetectedPack("Nexo:ext:" + z.getFileName(), z, true)));
            } catch (IOException ignored) {}
        }
        if (!addZipIfExists(packs, "Nexo", nexoPack.resolve("pack.zip"))) {
            if (Files.isDirectory(nexoPack)) {
                findNewestZip(nexoPack).ifPresent(z -> packs.add(new DetectedPack("Nexo", z, true)));
            }
        }

        // 4. Oraxen: unzipped pack/assets UNDER pack/pack.zip
        Path oraxenPack = pluginsDir.resolve("Oraxen").resolve("pack");
        if (Files.isDirectory(oraxenPack.resolve("assets"))) {
            packs.add(new DetectedPack("Oraxen:dir", oraxenPack, false));
        }
        if (!addZipIfExists(packs, "Oraxen", oraxenPack.resolve("pack.zip"))) {
            if (Files.isDirectory(oraxenPack)) {
                findNewestZip(oraxenPack).ifPresent(z -> packs.add(new DetectedPack("Oraxen", z, true)));
            }
        }

        // 4B. ModelEngine 4 & BetterModel generated packs (if standalone and not merged into the RP)
        Path megDir = pluginsDir.resolve("ModelEngine");
        if (!addZipIfExists(packs, "ModelEngine:rp", megDir.resolve("resource pack.zip"))) {
            Path megRpDir = megDir.resolve("resource pack");
            if (Files.isDirectory(megRpDir.resolve("assets"))) {
                packs.add(new DetectedPack("ModelEngine:rp", megRpDir, false));
            }
        }
        Path bmDir = pluginsDir.resolve("BetterModel");
        if (!addZipIfExists(packs, "BetterModel:build", bmDir.resolve("build.zip"))) {
            Path bmBuild = bmDir.resolve("build");
            if (Files.isDirectory(bmBuild.resolve("assets"))) {
                packs.add(new DetectedPack("BetterModel:build", bmBuild, false));
            }
        }

        // 5. Drop-in input/*.zip
        if (Files.isDirectory(inputDir)) {
            try (Stream<Path> s = Files.list(inputDir)) {
                s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                        .sorted()
                        .forEach(p -> packs.add(new DetectedPack("input:" + p.getFileName(), p, true)));
            } catch (IOException ignored) {}
        }

        // 6. Configured extra-packs
        for (String raw : extraPacks) {
            if (raw == null || raw.isBlank()) continue;
            Path p = Path.of(raw.trim());
            if (!p.isAbsolute()) p = pluginsDir.resolve(p).normalize();
            if (Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                packs.add(new DetectedPack("extra:" + p.getFileName(), p, true));
            } else if (Files.isDirectory(p)) {
                packs.add(new DetectedPack("extra:" + p.getFileName(), p, false));
            }
        }

        // 7. 3D Entity Models (BetterModel / ModelEngine)
        List<Path> bmDirs = new ArrayList<>();
        List<Path> megDirs = new ArrayList<>();
        int bbCount = 0;
        Path bmModels = pluginsDir.resolve("BetterModel").resolve("models");
        if (Files.isDirectory(bmModels)) {
            int c = countExt(bmModels, ".bbmodel");
            if (c > 0) { bmDirs.add(bmModels); bbCount += c; }
        }
        Path megBlueprints = pluginsDir.resolve("ModelEngine").resolve("blueprints");
        if (Files.isDirectory(megBlueprints)) {
            int c = countExt(megBlueprints, ".bbmodel");
            if (c > 0) { megDirs.add(megBlueprints); bbCount += c; }
        }

        // 8. LuxDialogues (case-safe for Linux hosts: Dialogues/ or dialogues/)
        Path luxDir = pluginsDir.resolve("LuxDialogues");
        if (!Files.isDirectory(luxDir.resolve("Dialogues")) && !Files.isDirectory(luxDir.resolve("dialogues"))) {
            luxDir = null;
        }

        // 9. HUD Plugins (BetterHud, MythicHUD, HappyHUD — auto-detect whichever is installed)
        Path hudDir = null;
        String hudName = null;
        Path bhDir = pluginsDir.resolve("BetterHud");
        if (Files.isDirectory(bhDir.resolve("huds")) || Files.isDirectory(bhDir.resolve("layouts"))) {
            hudDir = bhDir;
            hudName = "BetterHud";
        }
        if (hudDir == null) {
            Path mhDir = pluginsDir.resolve("MythicHUD");
            if (Files.isDirectory(mhDir.resolve("layouts")) || Files.isDirectory(mhDir.resolve("layout"))
                    || Files.isDirectory(mhDir.resolve("hud_assets")) || Files.isDirectory(mhDir.resolve("assets"))) {
                hudDir = mhDir;
                hudName = "MythicHUD";
            }
        }
        if (hudDir == null) {
            Path hhDir = pluginsDir.resolve("HappyHUD");
            if (Files.isDirectory(hhDir.resolve("layout")) || Files.isDirectory(hhDir.resolve("layouts"))
                    || Files.isDirectory(hhDir.resolve("assets"))) {
                hudDir = hhDir;
                hudName = "HappyHUD";
            }
        }

        // Compute deterministic per-module hashes (streaming, zero huge memory buffers)
        Map<String, String> hashes = new LinkedHashMap<>();
        if (!packs.isEmpty()) {
            String packHash = hashPackList(packs);
            hashes.put("icons", packHash);
            hashes.put("j2b", packHash);
        }
        if (bbCount > 0) {
            List<Path> modelDirs = new ArrayList<>();
            modelDirs.addAll(bmDirs);
            modelDirs.addAll(megDirs);
            hashes.put("models", hashDirectories(modelDirs, ".bbmodel"));
        }
        if (luxDir != null) {
            hashes.put("dialogues", hashDirectories(List.of(luxDir), null));
        }
        if (hudDir != null) {
            hashes.put("hud", hashDirectories(List.of(hudDir), null));
        }

        return new ScanResult(
                List.copyOf(packs),
                List.copyOf(bmDirs),
                List.copyOf(megDirs),
                bbCount,
                luxDir,
                hudDir,
                hudName,
                Map.copyOf(hashes)
        );
    }

    private static boolean addZipIfExists(List<DetectedPack> out, String name, Path zip) {
        if (Files.isRegularFile(zip)) {
            out.add(new DetectedPack(name, zip, true));
            return true;
        }
        return false;
    }

    private static java.util.Optional<Path> findNewestZip(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                    .max(Comparator.comparingLong(p -> {
                        try { return Files.getLastModifiedTime(p).toMillis(); }
                        catch (IOException e) { return 0L; }
                    }));
        } catch (IOException e) {
            return java.util.Optional.empty();
        }
    }

    private static int countExt(Path root, String suffix) {
        try (Stream<Path> s = Files.walk(root)) {
            return (int) s.filter(p -> Files.isRegularFile(p)
                    && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix)).count();
        } catch (IOException e) {
            return 0;
        }
    }

    private static String hashPackList(List<DetectedPack> packs) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            for (DetectedPack dp : packs) {
                md.update(dp.sourceName().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if (dp.isZip()) {
                    streamFileIntoDigest(dp.path(), md, buf);
                } else {
                    hashDirIntoDigest(dp.path(), null, md, buf);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            return "err-" + System.currentTimeMillis();
        }
    }

    private static String hashDirectories(List<Path> dirs, String extFilter) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            for (Path d : dirs) {
                hashDirIntoDigest(d, extFilter, md, buf);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            return "err-" + System.currentTimeMillis();
        }
    }

    private static void hashDirIntoDigest(Path root, String extFilter, MessageDigest md, byte[] buf) throws IOException {
        if (!Files.isDirectory(root)) return;
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(Files::isRegularFile)
                    .filter(p -> extFilter == null || p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(extFilter))
                    .sorted()
                    .toList();
        }
        for (Path f : files) {
            String rel = root.relativize(f).toString().replace('\\', '/');
            md.update(rel.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            md.update((byte) 0);
            streamFileIntoDigest(f, md, buf);
        }
    }

    private static void streamFileIntoDigest(Path file, MessageDigest md, byte[] buf) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
    }
}
