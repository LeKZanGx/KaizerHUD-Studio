package kz.kaizerconverter.deliver;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import kz.kaizerconverter.util.ReportWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Manages automatic backups, stale-pack cleanup, and 1-command rollbacks for all files
 * generated and delivered by {@code KaizerConverter}.
 * <p>
 * Strictly touches ONLY KaizerConverter-managed filenames ({@code kaizerj2b.mcpack},
 * {@code custom_hud.mcpack}, {@code KaizerDialogue_kzdlg.mcpack}, {@code KaizerConverter_icons.mcpack},
 * {@code geyser_item_mappings.json}, {@code geyser_block_mappings.json}, and {@code KaizerCore/hud/hud.yml}).
 * Never touches user packs such as {@code KaizerUI_*.mcpack} or {@code KaizerVanillaIcons.mcpack}.
 */
public final class BackupManager {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault());

    public static final List<String> MANAGED_PACKS = List.of(
            "kaizerj2b.mcpack",
            "KaizerConverter_icons.mcpack",
            "KaizerDialogue_kzdlg.mcpack",
            "custom_hud.mcpack"
    );

    public static final List<String> MANAGED_MAPPINGS = List.of(
            "geyser_item_mappings.json",
            "geyser_block_mappings.json"
    );

    public record BackupInfo(String name, Path dir, long totalBytes, int fileCount, long lastModifiedMs) {}

    public record RestoreResult(boolean ok, String message, List<Path> restoredMcpacks, List<Path> restoredMappings,
                                boolean restoredHud, boolean restartRecommended) {}

    private final Path pluginsDir;
    private final Path outputDir;
    private final Path backupsDir;

    public BackupManager(Path pluginsDir, Path dataDir, Path outputDir) {
        this.pluginsDir = pluginsDir;
        this.outputDir = outputDir;
        this.backupsDir = dataDir.resolve("backups");
    }

    public Path backupsDir() {
        return backupsDir;
    }

    /**
     * Lists human-readable names of existing KaizerConverter-managed outputs that would be replaced
     * by running {@code moduleFilter} ({@code "all"}, {@code "j2b"}, {@code "dialogues"}, {@code "hud"}, {@code "icons"}).
     */
    public List<String> listExistingOutputs(String moduleFilter) {
        Set<String> found = new LinkedHashSet<>();
        String mod = moduleFilter == null ? "all" : moduleFilter.toLowerCase(Locale.ROOT);
        boolean chkJ2b = "all".equals(mod) || "j2b".equals(mod);
        boolean chkIcons = "all".equals(mod) || "icons".equals(mod);
        boolean chkDlg = "all".equals(mod) || "dialogues".equals(mod) || "dialogue".equals(mod);
        boolean chkHud = "all".equals(mod) || "hud".equals(mod);

        if (chkJ2b) {
            if (existsInAnyTargetPack("kaizerj2b.mcpack")) found.add("kaizerj2b.mcpack");
            if (existsInAnyTargetMapping("geyser_item_mappings.json")) found.add("geyser_item_mappings.json");
            if (existsInAnyTargetMapping("geyser_block_mappings.json")) found.add("geyser_block_mappings.json");
        }
        if (chkIcons && existsInAnyTargetPack("KaizerConverter_icons.mcpack")) {
            found.add("KaizerConverter_icons.mcpack");
        }
        if (chkDlg && existsInAnyTargetPack("KaizerDialogue_kzdlg.mcpack")) {
            found.add("KaizerDialogue_kzdlg.mcpack");
        }
        if (chkHud) {
            if (existsInAnyTargetPack("custom_hud.mcpack")) found.add("custom_hud.mcpack");
            Path hudYml = pluginsDir.resolve("KaizerCore").resolve("hud").resolve("hud.yml");
            if (Files.isRegularFile(hudYml)) found.add("KaizerCore/hud/hud.yml");
        }
        return new ArrayList<>(found);
    }

    /**
     * Snapshots all currently existing KaizerConverter-managed files into a timestamped backup directory
     * under {@code plugins/KaizerConverter/backups/backup-YYYYMMDD-HHmmss/} and prunes old backups beyond {@code maxBackups}.
     * Returns the created backup directory, or {@code null} if nothing existed to back up.
     */
    public Path createBackup(int maxBackups, ReportWriter report) {
        List<Path> toCopy = collectExistingManagedFiles();
        if (toCopy.isEmpty()) return null;

        String name = "backup-" + TS_FMT.format(Instant.now());
        Path dir = backupsDir.resolve(name);
        int suffix = 1;
        while (Files.exists(dir)) {
            dir = backupsDir.resolve(name + "-" + (++suffix));
        }

        try {
            Files.createDirectories(dir);
            JsonArray fileList = new JsonArray();
            int copied = 0;
            for (Path src : toCopy) {
                Path rel = pluginsDir.relativize(src);
                Path dst = dir.resolve(rel);
                if (dst.getParent() != null) Files.createDirectories(dst.getParent());
                Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                fileList.add(rel.toString().replace('\\', '/'));
                copied++;
            }
            JsonObject manifest = new JsonObject();
            manifest.addProperty("createdAt", Instant.now().toString());
            manifest.addProperty("fileCount", copied);
            manifest.add("files", fileList);
            Files.writeString(dir.resolve("manifest.json"), GSON.toJson(manifest), StandardCharsets.UTF_8);

            if (report != null) {
                report.info("Auto-backup created: plugins/KaizerConverter/backups/" + dir.getFileName()
                        + " (" + copied + " file(s))");
            }
            pruneOldBackups(Math.max(1, maxBackups));
            return dir;
        } catch (IOException e) {
            if (report != null) report.warn("Could not create backup " + dir.getFileName() + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Removes a stale managed pack from {@code output/}, {@code KaizerCore/packs/}, and {@code Geyser-Spigot/packs/}
     * after a backup has already been created (e.g. when a plugin like BetterHud was removed).
     */
    public boolean removeStalePack(String packFileName) {
        if (!MANAGED_PACKS.contains(packFileName)) return false;
        boolean removed = false;
        for (Path p : List.of(
                outputDir.resolve(packFileName),
                pluginsDir.resolve("KaizerCore").resolve("packs").resolve(packFileName),
                pluginsDir.resolve("Geyser-Spigot").resolve("packs").resolve(packFileName))) {
            try {
                if (Files.deleteIfExists(p)) removed = true;
            } catch (IOException ignored) {}
        }
        return removed;
    }

    /** Lists all backups sorted newest-first. */
    public List<BackupInfo> listBackups() {
        List<BackupInfo> out = new ArrayList<>();
        if (!Files.isDirectory(backupsDir)) return out;
        try (Stream<Path> s = Files.list(backupsDir)) {
            for (Path d : s.filter(Files::isDirectory).toList()) {
                long total = 0;
                int cnt = 0;
                long mtime = Files.getLastModifiedTime(d).toMillis();
                try (Stream<Path> walk = Files.walk(d)) {
                    for (Path f : walk.filter(Files::isRegularFile).toList()) {
                        if ("manifest.json".equals(f.getFileName().toString())) continue;
                        total += Files.size(f);
                        cnt++;
                    }
                } catch (IOException ignored) {}
                out.add(new BackupInfo(d.getFileName().toString(), d, total, cnt, mtime));
            }
        } catch (IOException ignored) {}
        out.sort(Comparator.comparingLong(BackupInfo::lastModifiedMs).reversed()
                .thenComparing(BackupInfo::name, Comparator.reverseOrder()));
        return out;
    }

    /**
     * Restores a backup ({@code "latest"} or exact directory name) back into {@code plugins/}.
     * Also returns the restored {@code output/*.mcpack} and mapping files so the caller can re-stream
     * them to {@code KaizerProxy} if Velocity mode is active.
     */
    public RestoreResult restoreBackup(String targetName, DeliveryManager delivery) {
        List<BackupInfo> backups = listBackups();
        if (backups.isEmpty()) {
            return new RestoreResult(false, "No backups found in plugins/KaizerConverter/backups/.",
                    List.of(), List.of(), false, false);
        }
        BackupInfo chosen = null;
        if (targetName == null || targetName.isEmpty() || "latest".equalsIgnoreCase(targetName)) {
            chosen = backups.get(0);
        } else {
            for (BackupInfo b : backups) {
                if (b.name().equalsIgnoreCase(targetName)) {
                    chosen = b;
                    break;
                }
            }
        }
        if (chosen == null) {
            return new RestoreResult(false, "Backup not found: " + targetName + " (run /kconvert backups to list).",
                    List.of(), List.of(), false, false);
        }

        List<Path> restoredPacks = new ArrayList<>();
        List<Path> restoredMappings = new ArrayList<>();
        boolean restoredHud = false;
        boolean restartNeeded = false;
        int restoredCount = 0;

        try (Stream<Path> walk = Files.walk(chosen.dir())) {
            for (Path src : walk.filter(Files::isRegularFile).toList()) {
                if ("manifest.json".equals(src.getFileName().toString())) continue;
                Path rel = chosen.dir().relativize(src);
                Path dst = pluginsDir.resolve(rel).normalize();
                if (!dst.startsWith(pluginsDir.normalize())) continue;
                if (dst.getParent() != null) Files.createDirectories(dst.getParent());
                Path tmp = dst.resolveSibling(dst.getFileName() + ".tmp");
                Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
                restoredCount++;

                String relSlash = rel.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                String fn = dst.getFileName().toString();
                if (relSlash.startsWith("geyser-spigot/")) restartNeeded = true;
                if (relSlash.endsWith("kaizercore/hud/hud.yml")) restoredHud = true;
                if (relSlash.startsWith("kaizerconverter/output/")) {
                    if (fn.endsWith(".mcpack")) restoredPacks.add(dst);
                    else if (fn.endsWith(".json")) restoredMappings.add(dst);
                }
            }
        } catch (IOException e) {
            return new RestoreResult(false, "Restore failed: " + e.getMessage(),
                    List.of(), List.of(), false, false);
        }

        // Re-deliver restored output files (handles Velocity KaizerProxy streaming + standalone Geyser sync)
        if (delivery != null) {
            for (Path p : restoredPacks) {
                String fn = p.getFileName().toString();
                String key = fn.equals("kaizerj2b.mcpack") ? "geyserpack:kaizerj2b"
                        : fn.equals("custom_hud.mcpack") ? "geyserpack:custom_hud"
                        : fn.equals("KaizerDialogue_kzdlg.mcpack") ? "geyserpack:KaizerDialogue_kzdlg"
                        : "kaizerconverter_icons";
                DeliveryManager.DeliveryReport dr = delivery.deliverMcpack(key, p, null);
                restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
            }
            for (Path m : restoredMappings) {
                delivery.deliverMapping(m, null);
            }
            delivery.reloadKaizerCoreIfConfigured();
        }

        return new RestoreResult(true,
                "Restored " + restoredCount + " file(s) from " + chosen.name() + ".",
                restoredPacks, restoredMappings, restoredHud, restartNeeded);
    }

    private List<Path> collectExistingManagedFiles() {
        List<Path> files = new ArrayList<>();
        Path kcPacks = pluginsDir.resolve("KaizerCore").resolve("packs");
        Path gsPacks = pluginsDir.resolve("Geyser-Spigot").resolve("packs");
        Path gsMap = pluginsDir.resolve("Geyser-Spigot").resolve("custom_mappings");

        for (String p : MANAGED_PACKS) {
            addIfRegular(files, outputDir.resolve(p));
            addIfRegular(files, kcPacks.resolve(p));
            addIfRegular(files, gsPacks.resolve(p));
        }
        for (String m : MANAGED_MAPPINGS) {
            addIfRegular(files, outputDir.resolve(m));
            addIfRegular(files, kcPacks.resolve(m));
            addIfRegular(files, gsMap.resolve(m));
        }
        addIfRegular(files, pluginsDir.resolve("KaizerCore").resolve("hud").resolve("hud.yml"));
        return files;
    }

    private boolean existsInAnyTargetPack(String fileName) {
        return Files.isRegularFile(outputDir.resolve(fileName))
                || Files.isRegularFile(pluginsDir.resolve("KaizerCore").resolve("packs").resolve(fileName))
                || Files.isRegularFile(pluginsDir.resolve("Geyser-Spigot").resolve("packs").resolve(fileName));
    }

    private boolean existsInAnyTargetMapping(String fileName) {
        return Files.isRegularFile(outputDir.resolve(fileName))
                || Files.isRegularFile(pluginsDir.resolve("KaizerCore").resolve("packs").resolve(fileName))
                || Files.isRegularFile(pluginsDir.resolve("Geyser-Spigot").resolve("custom_mappings").resolve(fileName));
    }

    private static void addIfRegular(List<Path> list, Path p) {
        if (Files.isRegularFile(p)) list.add(p);
    }

    /** Deletes older backups beyond {@code maxBackups} (keeping newest-first) and returns the deleted count. */
    public int pruneOldBackups(int maxBackups) {
        int keep = Math.max(1, maxBackups);
        List<BackupInfo> all = listBackups();
        if (all.size() <= keep) return 0;
        int deleted = 0;
        for (int i = keep; i < all.size(); i++) {
            deleteDirQuietly(all.get(i).dir());
            if (!Files.exists(all.get(i).dir())) deleted++;
        }
        return deleted;
    }

    private static void deleteDirQuietly(Path dir) {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}
