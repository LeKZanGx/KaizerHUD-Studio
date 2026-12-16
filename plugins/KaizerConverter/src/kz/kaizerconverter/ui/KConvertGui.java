package kz.kaizerconverter.ui;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import kz.kaizerconverter.KaizerConverterPlugin;
import kz.kaizerconverter.Sched;
import kz.kaizerconverter.util.ConfigUpgrade;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Built-in, zero-collision {@code /kconvert} Settings UI:
 * <ul>
 *   <li><b>Java Edition (Paper 1.21.6+):</b> Vanilla native Dialog screen (real mouse, zero Java resource pack,
 *       zero font glyphs, never conflicts with CraftEngine / Nexo / ItemsAdder / Oraxen / KaizerCore menus).</li>
 *   <li><b>Bedrock Edition (Floodgate / Geyser):</b> Native Cumulus {@code CustomForm} (green toggle switches,
 *       zero {@code .mcpack} UI templates or title markers).</li>
 * </ul>
 */
public final class KConvertGui {

    private static final boolean JAVA_DIALOG_AVAILABLE;
    static {
        boolean ok = false;
        try {
            Class.forName("io.papermc.paper.dialog.Dialog");
            ok = true;
        } catch (Throwable ignored) {}
        JAVA_DIALOG_AVAILABLE = ok;
    }

    private KConvertGui() {}

    public static void openMain(KaizerConverterPlugin plugin, Player player) {
        if (player == null || !player.isOnline()) return;
        if (BedrockFormHook.isBedrock(player.getUniqueId())) {
            BedrockFormHook.openMain(plugin, player);
            return;
        }
        if (JAVA_DIALOG_AVAILABLE) {
            try {
                JavaDialogImpl.openMain(plugin, player);
                return;
            } catch (Throwable ignored) {}
        }
        sendCliFallback(player);
    }

    public static void openAnimationNamespaces(KaizerConverterPlugin plugin, Player player) {
        if (player == null || !player.isOnline()) return;
        player.sendMessage(Component.text("[KaizerConverter] Scanning pack namespaces...", NamedTextColor.GRAY));
        Sched.async(plugin, () -> {
            var scan = plugin.createScanner().scan();
            List<KaizerConverterPlugin.NamespaceAnimInfo> namespaces = plugin.scanPackNamespaces(scan);
            Sched.global(plugin, () -> {
                if (!player.isOnline()) return;
                if (namespaces.isEmpty()) {
                    player.sendMessage(Component.text(
                            "[KaizerConverter] No Java resource pack namespaces found (CraftEngine / Nexo / ItemsAdder / Oraxen / input/*.zip).",
                            NamedTextColor.YELLOW));
                    openMain(plugin, player);
                    return;
                }
                if (BedrockFormHook.isBedrock(player.getUniqueId())) {
                    BedrockFormHook.openAnimNamespaces(plugin, player, namespaces);
                    return;
                }
                if (JAVA_DIALOG_AVAILABLE) {
                    try {
                        JavaDialogImpl.openAnimNamespaces(plugin, player, namespaces);
                        return;
                    } catch (Throwable ignored) {}
                }
                sendCliFallback(player);
            });
        });
    }

    private static void sendCliFallback(Player p) {
        p.sendMessage(Component.text(
                "[KaizerConverter] Native Dialog UI requires Minecraft 1.21.6+. Edit plugins/KaizerConverter/config.yml or use:",
                NamedTextColor.YELLOW));
        p.sendMessage(Component.text("  /kconvert auto | /kconvert status | /kconvert force | /kconvert reload", NamedTextColor.GRAY));
    }

    private static void saveMainSettings(
            KaizerConverterPlugin plugin,
            boolean animTex,
            boolean armorElytra,
            boolean blocks,
            boolean fonts,
            boolean sounds,
            boolean moreRows,
            boolean bedrockHex,
            boolean hideBackFp,
            boolean tooltips,
            boolean modModels,
            boolean modDialogues,
            boolean modHud,
            int iconSize
    ) {
        FileConfiguration cfg = plugin.getConfig();
        cfg.set("j2b.animated-textures", animTex);
        cfg.set("j2b.armor-elytra", armorElytra);
        cfg.set("j2b.custom-blocks", blocks);
        cfg.set("j2b.bitmap-fonts", fonts);
        cfg.set("j2b.custom-sounds", sounds);
        cfg.set("j2b.more-rows-chests", moreRows);
        cfg.set("j2b.bedrock-hex", bedrockHex);
        cfg.set("j2b.hide-back-cosmetics-fp", hideBackFp);
        cfg.set("j2b.custom-tooltips", tooltips);
        cfg.set("modules.models", modModels);
        cfg.set("modules.dialogues", modDialogues);
        cfg.set("modules.hud", modHud);
        cfg.set("icon-size", iconSize);
        plugin.saveConfig();
    }

    private static void saveDisabledNamespaces(KaizerConverterPlugin plugin, List<String> disabled) {
        plugin.getConfig().set("j2b.disabled-animation-namespaces", disabled);
        plugin.saveConfig();
    }

    /* ───────────────────── Java Edition: Paper 1.21.6+ Native Dialog ───────────────────── */

    private static final class JavaDialogImpl {

        private static ClickCallback.Options clickOpts() {
            return ClickCallback.Options.builder()
                    .uses(1)
                    .lifetime(Duration.ofMinutes(15))
                    .build();
        }

        private static DialogInput boolInput(String key, String label, boolean initial) {
            return DialogInput.bool(key, Component.text(label, NamedTextColor.WHITE), initial, "true", "false");
        }

        private static boolean boolVal(DialogResponseView view, String key, boolean def) {
            Boolean b = view.getBoolean(key);
            return b != null ? b : def;
        }

        private static void applyFromDialog(KaizerConverterPlugin plugin, DialogResponseView view) {
            var cur = plugin.readJ2BOptions();
            var cfg = plugin.getConfig();
            int curIcon = plugin.iconSize();
            String iconSel = view.getText("icon_size");
            int nextIcon = switch (iconSel == null ? "" : iconSel) {
                case "128" -> 128;
                case "64" -> 64;
                case "32" -> 32;
                default -> curIcon;
            };
            saveMainSettings(
                    plugin,
                    boolVal(view, "anim_tex", cur.animatedTextures()),
                    boolVal(view, "armor_elytra", cur.armorElytra()),
                    boolVal(view, "blocks", cur.customBlocks()),
                    boolVal(view, "fonts", cur.bitmapFonts()),
                    boolVal(view, "sounds", cur.customSounds()),
                    boolVal(view, "more_rows", cur.moreRowsChests()),
                    boolVal(view, "bedrock_hex", cur.bedrockHex()),
                    boolVal(view, "hide_back_fp", cur.hideBackCosmeticsFp()),
                    boolVal(view, "tooltips", cur.customTooltips()),
                    boolVal(view, "mod_models", cfg.getBoolean("modules.models", true)),
                    boolVal(view, "mod_dialogues", cfg.getBoolean("modules.dialogues", true)),
                    boolVal(view, "mod_hud", cfg.getBoolean("modules.hud", true)),
                    nextIcon
            );
        }

        static void openMain(KaizerConverterPlugin plugin, Player player) {
            var opts = plugin.readJ2BOptions();
            var cfg = plugin.getConfig();
            int iconSize = plugin.iconSize();
            int disCount = opts.disabledAnimationNamespaces().size();

            Component bodyNote = Component.text("Bedrock J2B feature toggles & converter settings. ", NamedTextColor.GRAY)
                    .append(disCount > 0
                            ? Component.text("(" + disCount + " animation namespace(s) disabled)", NamedTextColor.GOLD)
                            : Component.text("(All animation namespaces enabled)", NamedTextColor.GREEN));

            List<DialogInput> inputs = List.of(
                    boolInput("anim_tex", "3D/2D Animated Textures (.mcmeta)", opts.animatedTextures()),
                    boolInput("armor_elytra", "Armor & Elytra Attachables", opts.armorElytra()),
                    boolInput("blocks", "Custom Blocks & Blockstates", opts.customBlocks()),
                    boolInput("fonts", "Bitmap Fonts (Emoji / Icons)", opts.bitmapFonts()),
                    boolInput("sounds", "Custom Sounds", opts.customSounds()),
                    boolInput("more_rows", "MoreRows Chests & Chest GUIs", opts.moreRowsChests()),
                    boolInput("bedrock_hex", "Bedrock Hex RGB & Small Caps", opts.bedrockHex()),
                    boolInput("hide_back_fp", "Hide Wings / Backpacks (1st-Person)", opts.hideBackCosmeticsFp()),
                    boolInput("tooltips", "Custom Tooltips", opts.customTooltips()),
                    boolInput("mod_models", "3D Entity Models (.bbmodel)", cfg.getBoolean("modules.models", true)),
                    boolInput("mod_dialogues", "Dialogues (LuxDialogues)", cfg.getBoolean("modules.dialogues", true)),
                    boolInput("mod_hud", "HUD (BetterHud / MythicHUD / HappyHUD)", cfg.getBoolean("modules.hud", true)),
                    DialogInput.singleOption(
                            "icon_size",
                            200,
                            List.of(
                                    SingleOptionDialogInput.OptionEntry.create("128", Component.text("128 px (Sharpest)"), iconSize >= 96),
                                    SingleOptionDialogInput.OptionEntry.create("64", Component.text("64 px (Balanced)"), iconSize >= 48 && iconSize < 96),
                                    SingleOptionDialogInput.OptionEntry.create("32", Component.text("32 px (Compact)"), iconSize < 48)
                            ),
                            Component.text("Icon Resolution", NamedTextColor.WHITE),
                            true
                    )
            );

            ActionButton saveConvertBtn = ActionButton.builder(Component.text("Save & Convert", NamedTextColor.GREEN, TextDecoration.BOLD))
                    .width(150)
                    .tooltip(Component.text("Save settings and run /kconvert (rebuilds changed packs)"))
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        applyFromDialog(plugin, view);
                        if (audience instanceof Player p && p.isOnline()) {
                            plugin.runConversion(p, "all", false, true);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton forceRebuildBtn = ActionButton.builder(Component.text("Force Rebuild All", NamedTextColor.GOLD))
                    .width(150)
                    .tooltip(Component.text("Save settings and rebuild everything (ignores SHA-256 cache)"))
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        applyFromDialog(plugin, view);
                        if (audience instanceof Player p && p.isOnline()) {
                            plugin.runConversion(p, "all", true, true);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton animNsBtn = ActionButton.builder(Component.text("Animation Namespaces...", NamedTextColor.AQUA))
                    .width(150)
                    .tooltip(Component.text("Choose which pack namespaces convert item animations"))
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        applyFromDialog(plugin, view);
                        if (audience instanceof Player p && p.isOnline()) {
                            openAnimationNamespaces(plugin, p);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton saveOnlyBtn = ActionButton.builder(Component.text("Save Settings Only", NamedTextColor.GRAY))
                    .width(150)
                    .tooltip(Component.text("Save settings to config.yml without converting now"))
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        applyFromDialog(plugin, view);
                        audience.sendMessage(Component.text(
                                "[KaizerConverter] Saved settings to config.yml.", NamedTextColor.GREEN));
                    }), clickOpts()))
                    .build();

            ActionButton cancelBtn = ActionButton.builder(Component.text("Cancel", NamedTextColor.RED))
                    .width(150)
                    .build();

            Dialog dialog = Dialog.create(f -> f.empty()
                    .base(DialogBase.builder(Component.text("KaizerConverter Settings", NamedTextColor.AQUA, TextDecoration.BOLD))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(List.of(DialogBody.plainMessage(bodyNote, 320)))
                            .inputs(inputs)
                            .build())
                    .type(DialogType.multiAction(
                            List.of(saveConvertBtn, forceRebuildBtn, animNsBtn, saveOnlyBtn),
                            cancelBtn,
                            2
                    )));

            player.showDialog(dialog);
        }

        static void openAnimNamespaces(
                KaizerConverterPlugin plugin,
                Player player,
                List<KaizerConverterPlugin.NamespaceAnimInfo> namespaces
        ) {
            var opts = plugin.readJ2BOptions();
            Set<String> disabled = opts.disabledAnimationNamespaces();
            boolean masterOn = opts.animatedTextures();

            Component bodyMsg = Component.text("Master Animated Textures: ", NamedTextColor.GRAY)
                    .append(Component.text(masterOn ? "ON" : "OFF", masterOn ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .append(Component.text(" — Toggle item animations per pack namespace:", NamedTextColor.GRAY));

            List<DialogInput> inputs = new ArrayList<>(namespaces.size());
            for (int i = 0; i < namespaces.size(); i++) {
                var info = namespaces.get(i);
                String lbl = info.animatedCount() > 0
                        ? (info.namespace() + " (" + info.animatedCount() + " anim)")
                        : (info.namespace() + " (0 anim)");
                inputs.add(boolInput("ns_" + i, lbl, !disabled.contains(info.namespace())));
            }

            Consumer<DialogResponseView> applyNs = view -> {
                List<String> nextDisabled = new ArrayList<>();
                for (int i = 0; i < namespaces.size(); i++) {
                    String ns = namespaces.get(i).namespace();
                    boolean keepEnabled = boolVal(view, "ns_" + i, !disabled.contains(ns));
                    if (!keepEnabled) {
                        nextDisabled.add(ns);
                    }
                }
                saveDisabledNamespaces(plugin, nextDisabled);
            };

            ActionButton saveBackBtn = ActionButton.builder(Component.text("Save & Back", NamedTextColor.AQUA, TextDecoration.BOLD))
                    .width(150)
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        applyNs.accept(view);
                        if (audience instanceof Player p && p.isOnline()) {
                            openMain(plugin, p);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton saveConvertBtn = ActionButton.builder(Component.text("Save & Convert", NamedTextColor.GREEN, TextDecoration.BOLD))
                    .width(150)
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        applyNs.accept(view);
                        if (audience instanceof Player p && p.isOnline()) {
                            plugin.runConversion(p, "all", false, true);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton enableAllBtn = ActionButton.builder(Component.text("Enable All", NamedTextColor.GREEN))
                    .width(150)
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        saveDisabledNamespaces(plugin, List.of());
                        if (audience instanceof Player p && p.isOnline()) {
                            openAnimNamespaces(plugin, p, namespaces);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton disableAllBtn = ActionButton.builder(Component.text("Disable All", NamedTextColor.RED))
                    .width(150)
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        List<String> allNs = new ArrayList<>(namespaces.size());
                        for (var n : namespaces) allNs.add(n.namespace());
                        saveDisabledNamespaces(plugin, allNs);
                        if (audience instanceof Player p && p.isOnline()) {
                            openAnimNamespaces(plugin, p, namespaces);
                        }
                    }), clickOpts()))
                    .build();

            ActionButton backExitBtn = ActionButton.builder(Component.text("Back (Discard)", NamedTextColor.GRAY))
                    .width(150)
                    .action(DialogAction.customClick((view, audience) -> Sched.global(plugin, () -> {
                        if (audience instanceof Player p && p.isOnline()) {
                            openMain(plugin, p);
                        }
                    }), clickOpts()))
                    .build();

            Dialog dialog = Dialog.create(f -> f.empty()
                    .base(DialogBase.builder(Component.text("Animation Namespaces (" + namespaces.size() + ")", NamedTextColor.AQUA, TextDecoration.BOLD))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(List.of(DialogBody.plainMessage(bodyMsg, 320)))
                            .inputs(inputs)
                            .build())
                    .type(DialogType.multiAction(
                            List.of(saveBackBtn, saveConvertBtn, enableAllBtn, disableAllBtn),
                            backExitBtn,
                            2
                    )));

            player.showDialog(dialog);
        }
    }

    /* ───────────────────── Bedrock Edition: Native Cumulus CustomForm ───────────────────── */

    private static final class BedrockFormHook {

        static boolean isBedrock(UUID uuid) {
            if (uuid == null) return false;
            try {
                if (Bukkit.getPluginManager().isPluginEnabled("floodgate")) {
                    Object api = Class.forName("org.geysermc.floodgate.api.FloodgateApi")
                            .getMethod("getInstance").invoke(null);
                    Object r = api.getClass().getMethod("isFloodgatePlayer", UUID.class).invoke(api, uuid);
                    if (Boolean.TRUE.equals(r)) return true;
                }
            } catch (Throwable ignored) {}
            try {
                if (Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")) {
                    Object api = Class.forName("org.geysermc.geyser.api.GeyserApi")
                            .getMethod("api").invoke(null);
                    Object r = api.getClass().getMethod("isBedrockPlayer", UUID.class).invoke(api, uuid);
                    if (Boolean.TRUE.equals(r)) return true;
                }
            } catch (Throwable ignored) {}
            return false;
        }

        private static boolean sendForm(UUID uuid, Object form) {
            try {
                Class<?> formCls = Class.forName("org.geysermc.cumulus.form.Form");
                if (Bukkit.getPluginManager().isPluginEnabled("floodgate")) {
                    Object api = Class.forName("org.geysermc.floodgate.api.FloodgateApi")
                            .getMethod("getInstance").invoke(null);
                    Object ok = Class.forName("org.geysermc.floodgate.api.FloodgateApi")
                            .getMethod("sendForm", UUID.class, formCls).invoke(api, uuid, form);
                    return Boolean.TRUE.equals(ok);
                }
                if (Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")) {
                    Object api = Class.forName("org.geysermc.geyser.api.GeyserApi")
                            .getMethod("api").invoke(null);
                    Object ok = Class.forName("org.geysermc.geyser.api.GeyserApi")
                            .getMethod("sendForm", UUID.class, formCls).invoke(api, uuid, form);
                    return Boolean.TRUE.equals(ok);
                }
            } catch (Throwable ignored) {}
            return false;
        }

        static void openMain(KaizerConverterPlugin plugin, Player player) {
            try {
                Class<?> cfCls = Class.forName("org.geysermc.cumulus.form.CustomForm");
                Class<?> cfBuilderCls = Class.forName("org.geysermc.cumulus.form.CustomForm$Builder");
                Class<?> formBuilderCls = Class.forName("org.geysermc.cumulus.form.util.FormBuilder");
                Class<?> respCls = Class.forName("org.geysermc.cumulus.response.CustomFormResponse");

                Object b = cfCls.getMethod("builder").invoke(null);
                Method mTitle = formBuilderCls.getMethod("title", String.class);
                Method mLabel = cfBuilderCls.getMethod("label", String.class);
                Method mToggle = cfBuilderCls.getMethod("toggle", String.class, boolean.class);
                Method mDropdown = cfBuilderCls.getMethod("dropdown", String.class, List.class, int.class);
                Method mValid = formBuilderCls.getMethod("validResultHandler", Consumer.class);
                Method mBuild = formBuilderCls.getMethod("build");

                Method mAsToggle = respCls.getMethod("asToggle", int.class);
                Method mAsDropdown = respCls.getMethod("asDropdown", int.class);

                var opts = plugin.readJ2BOptions();
                var cfg = plugin.getConfig();
                int iconSize = plugin.iconSize();
                int disCount = opts.disabledAnimationNamespaces().size();

                mTitle.invoke(b, "KaizerConverter Settings");

                int idx = 0;
                mLabel.invoke(b, "§7Bedrock J2B conversion toggles (§f"
                        + (disCount > 0 ? disCount + " anim ns disabled" : "all anim ns on") + "§7):");
                idx++; // label occupies response index 0

                final int iAnim = idx++; mToggle.invoke(b, "3D/2D Animated Textures (.mcmeta)", opts.animatedTextures());
                final int iArmor = idx++; mToggle.invoke(b, "Armor & Elytra Attachables", opts.armorElytra());
                final int iBlocks = idx++; mToggle.invoke(b, "Custom Blocks & Blockstates", opts.customBlocks());
                final int iFonts = idx++; mToggle.invoke(b, "Bitmap Fonts (Emoji / Icons)", opts.bitmapFonts());
                final int iSounds = idx++; mToggle.invoke(b, "Custom Sounds", opts.customSounds());
                final int iChest = idx++; mToggle.invoke(b, "MoreRows Chests & Chest GUIs", opts.moreRowsChests());
                final int iHex = idx++; mToggle.invoke(b, "Bedrock Hex RGB & Small Caps", opts.bedrockHex());
                final int iHide = idx++; mToggle.invoke(b, "Hide Wings / Backpacks (1st-Person)", opts.hideBackCosmeticsFp());
                final int iTt = idx++; mToggle.invoke(b, "Custom Tooltips", opts.customTooltips());
                final int iModels = idx++; mToggle.invoke(b, "3D Entity Models (.bbmodel)", cfg.getBoolean("modules.models", true));
                final int iDlg = idx++; mToggle.invoke(b, "Dialogues (LuxDialogues)", cfg.getBoolean("modules.dialogues", true));
                final int iHud = idx++; mToggle.invoke(b, "HUD (BetterHud / MythicHUD / HappyHUD)", cfg.getBoolean("modules.hud", true));

                int iconDef = iconSize >= 96 ? 0 : (iconSize >= 48 ? 1 : 2);
                final int iIcon = idx++;
                mDropdown.invoke(b, "Icon Resolution", List.of("128 px (Sharpest)", "64 px (Balanced)", "32 px (Compact)"), iconDef);

                final int iAction = idx++;
                mDropdown.invoke(b, "Action", List.of(
                        "Save & Convert (Changed Only)",
                        "Save & Force Rebuild All",
                        "Animation Namespaces...",
                        "Save Settings Only"
                ), 0);

                Consumer<Object> onValid = resp -> {
                    try {
                        boolean animTex = (Boolean) mAsToggle.invoke(resp, iAnim);
                        boolean armor = (Boolean) mAsToggle.invoke(resp, iArmor);
                        boolean blocks = (Boolean) mAsToggle.invoke(resp, iBlocks);
                        boolean fonts = (Boolean) mAsToggle.invoke(resp, iFonts);
                        boolean sounds = (Boolean) mAsToggle.invoke(resp, iSounds);
                        boolean chest = (Boolean) mAsToggle.invoke(resp, iChest);
                        boolean hex = (Boolean) mAsToggle.invoke(resp, iHex);
                        boolean hide = (Boolean) mAsToggle.invoke(resp, iHide);
                        boolean tt = (Boolean) mAsToggle.invoke(resp, iTt);
                        boolean models = (Boolean) mAsToggle.invoke(resp, iModels);
                        boolean dlg = (Boolean) mAsToggle.invoke(resp, iDlg);
                        boolean hud = (Boolean) mAsToggle.invoke(resp, iHud);
                        int iconPick = (Integer) mAsDropdown.invoke(resp, iIcon);
                        int actionPick = (Integer) mAsDropdown.invoke(resp, iAction);
                        int nextIcon = iconPick == 1 ? 64 : (iconPick == 2 ? 32 : 128);

                        Sched.global(plugin, () -> {
                            saveMainSettings(plugin, animTex, armor, blocks, fonts, sounds, chest, hex, hide, tt, models, dlg, hud, nextIcon);
                            if (!player.isOnline()) return;
                            switch (actionPick) {
                                case 0 -> plugin.runConversion(player, "all", false, true);
                                case 1 -> plugin.runConversion(player, "all", true, true);
                                case 2 -> openAnimationNamespaces(plugin, player);
                                default -> player.sendMessage(Component.text(
                                        "[KaizerConverter] Saved settings to config.yml.", NamedTextColor.GREEN));
                            }
                        });
                    } catch (Throwable ignored) {}
                };
                mValid.invoke(b, onValid);
                Object form = mBuild.invoke(b);
                if (!sendForm(player.getUniqueId(), form)) {
                    sendCliFallback(player);
                }
            } catch (Throwable t) {
                sendCliFallback(player);
            }
        }

        static void openAnimNamespaces(
                KaizerConverterPlugin plugin,
                Player player,
                List<KaizerConverterPlugin.NamespaceAnimInfo> namespaces
        ) {
            try {
                Class<?> cfCls = Class.forName("org.geysermc.cumulus.form.CustomForm");
                Class<?> cfBuilderCls = Class.forName("org.geysermc.cumulus.form.CustomForm$Builder");
                Class<?> formBuilderCls = Class.forName("org.geysermc.cumulus.form.util.FormBuilder");
                Class<?> respCls = Class.forName("org.geysermc.cumulus.response.CustomFormResponse");

                Object b = cfCls.getMethod("builder").invoke(null);
                Method mTitle = formBuilderCls.getMethod("title", String.class);
                Method mLabel = cfBuilderCls.getMethod("label", String.class);
                Method mToggle = cfBuilderCls.getMethod("toggle", String.class, boolean.class);
                Method mDropdown = cfBuilderCls.getMethod("dropdown", String.class, List.class, int.class);
                Method mValid = formBuilderCls.getMethod("validResultHandler", Consumer.class);
                Method mBuild = formBuilderCls.getMethod("build");

                Method mAsToggle = respCls.getMethod("asToggle", int.class);
                Method mAsDropdown = respCls.getMethod("asDropdown", int.class);

                var opts = plugin.readJ2BOptions();
                Set<String> disabled = opts.disabledAnimationNamespaces();

                mTitle.invoke(b, "Animation Namespaces (" + namespaces.size() + ")");

                int idx = 0;
                mLabel.invoke(b, "Master Animated Textures: "
                        + (opts.animatedTextures() ? "§aON" : "§cOFF")
                        + " §7— toggle per namespace:");
                idx++;

                int[] toggleIdx = new int[namespaces.size()];
                for (int i = 0; i < namespaces.size(); i++) {
                    var info = namespaces.get(i);
                    String lbl = info.animatedCount() > 0
                            ? (info.namespace() + " §7(" + info.animatedCount() + " anim)")
                            : (info.namespace() + " §8(0 anim)");
                    toggleIdx[i] = idx++;
                    mToggle.invoke(b, lbl, !disabled.contains(info.namespace()));
                }

                final int iAction = idx++;
                mDropdown.invoke(b, "Action", List.of(
                        "Save & Back to Settings",
                        "Save & Convert Now",
                        "Enable All Namespaces",
                        "Disable All Namespaces",
                        "Save Only"
                ), 0);

                Consumer<Object> onValid = resp -> {
                    try {
                        int actionPick = (Integer) mAsDropdown.invoke(resp, iAction);
                        List<String> nextDisabled = new ArrayList<>();
                        if (actionPick == 2) {
                            // Enable all -> empty disabled list
                        } else if (actionPick == 3) {
                            for (var n : namespaces) nextDisabled.add(n.namespace());
                        } else {
                            for (int i = 0; i < namespaces.size(); i++) {
                                boolean keepOn = (Boolean) mAsToggle.invoke(resp, toggleIdx[i]);
                                if (!keepOn) nextDisabled.add(namespaces.get(i).namespace());
                            }
                        }

                        Sched.global(plugin, () -> {
                            saveDisabledNamespaces(plugin, nextDisabled);
                            if (!player.isOnline()) return;
                            switch (actionPick) {
                                case 0 -> openMain(plugin, player);
                                case 1 -> plugin.runConversion(player, "all", false, true);
                                case 2, 3 -> openAnimNamespaces(plugin, player, namespaces);
                                default -> player.sendMessage(Component.text(
                                        "[KaizerConverter] Saved animation namespace settings.", NamedTextColor.GREEN));
                            }
                        });
                    } catch (Throwable ignored) {}
                };
                mValid.invoke(b, onValid);
                Object form = mBuild.invoke(b);
                if (!sendForm(player.getUniqueId(), form)) {
                    sendCliFallback(player);
                }
            } catch (Throwable t) {
                sendCliFallback(player);
            }
        }
    }
}
