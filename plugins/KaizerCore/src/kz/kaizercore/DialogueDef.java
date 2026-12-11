package kz.kaizercore;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loaded RPG Dialogue definition from {@code plugins/KaizerCore/dialogues/*.yml}.
 * Supports both KaizerHUD Studio Dialogue YAML and LuxDialogues-compatible YAML keys.
 */
final class DialogueDef {

    static final List<String> BUILTIN_THEMES = List.of(
            "royal_kingdom", "warm_parchment",
            "emerald_grove", "cyber_neon", "void_arcane", "frost_citadel"
    );

    final String id;
    final String namespace;
    final String theme;
    final int themeIndex;
    final String speaker;
    final String avatar;
    /** Bedrock box / avatar index in the dialogue pack (built-in theme, or 60 + skin slot for own pictures) */
    int bedrockThemeIndex, bedrockAvatarIndex;
    /** Java font of the dialogue's own pictures ("ns:skin_&lt;id&gt;", glyphs from U+E200), or "" for the theme */
    String javaSkinFont = "";
    final int typingSpeed;
    final double range;
    final String effect;          // slowness | freeze | none
    final boolean answerNumbers;
    final boolean preventExit;
    final boolean preventSkip;
    final boolean showName;
    final boolean showPortrait;
    final boolean backgroundFog;
    final String bedrockMode;     // hybrid | hud | form
    final String soundTyping;
    final String soundSelection;
    final String soundConfirm;
    final String colorName;
    final String colorDialogue;
    final String colorAnswer;
    final String colorSelected;
    final LinkedHashMap<String, Page> pages = new LinkedHashMap<>();

    static final class Page {
        final String id;
        final String speaker;
        final List<String> lines;
        final String gotoPage;
        final List<String> preActions;
        final List<String> postActions;
        final List<String> exitActions;
        final List<Answer> answers;

        Page(String id, String speaker, List<String> lines, String gotoPage,
             List<String> preActions, List<String> postActions, List<String> exitActions,
             List<Answer> answers) {
            this.id = id;
            this.speaker = speaker;
            this.lines = lines;
            this.gotoPage = gotoPage;
            this.preActions = preActions;
            this.postActions = postActions;
            this.exitActions = exitActions;
            this.answers = answers;
        }
    }

    static final class Answer {
        final String id;
        final String text;
        final String gotoPage;
        final String condition;
        final List<String> reply;
        final String sound;
        final List<String> actions;

        Answer(String id, String text, String gotoPage, String condition,
               List<String> reply, String sound, List<String> actions) {
            this.id = id;
            this.text = text;
            this.gotoPage = gotoPage;
            this.condition = condition;
            this.reply = reply;
            this.sound = sound;
            this.actions = actions;
        }
    }

    private DialogueDef(
            String id, String namespace, String theme, int themeIndex, String speaker, String avatar,
            int typingSpeed, double range, String effect, boolean answerNumbers, boolean preventExit,
            boolean preventSkip, boolean showName, boolean showPortrait, boolean backgroundFog,
            String bedrockMode, String soundTyping, String soundSelection, String soundConfirm,
            String colorName, String colorDialogue, String colorAnswer, String colorSelected
    ) {
        this.id = id;
        this.namespace = namespace;
        this.theme = theme;
        this.themeIndex = themeIndex;
        this.speaker = speaker;
        this.avatar = avatar;
        this.typingSpeed = typingSpeed;
        this.range = range;
        this.effect = effect;
        this.answerNumbers = answerNumbers;
        this.preventExit = preventExit;
        this.preventSkip = preventSkip;
        this.showName = showName;
        this.showPortrait = showPortrait;
        this.backgroundFog = backgroundFog;
        this.bedrockMode = bedrockMode;
        this.soundTyping = soundTyping;
        this.soundSelection = soundSelection;
        this.soundConfirm = soundConfirm;
        this.colorName = colorName;
        this.colorDialogue = colorDialogue;
        this.colorAnswer = colorAnswer;
        this.colorSelected = colorSelected;
    }

    Page firstPage() {
        return pages.isEmpty() ? null : pages.values().iterator().next();
    }

    Page page(String pageId) {
        if (pageId == null || pageId.isBlank()) return firstPage();
        return pages.get(pageId);
    }

    static DialogueDef load(File file) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String stem = file.getName();
        int dot = stem.lastIndexOf('.');
        if (dot > 0) stem = stem.substring(0, dot);

        String id = y.getString("id", stem).trim().toLowerCase(Locale.ROOT);
        String ns = y.getString("namespace", "kzdlg").trim().toLowerCase(Locale.ROOT);
        String theme = y.getString("theme", "royal_kingdom").trim().toLowerCase(Locale.ROOT);
        int themeIdx = y.contains("theme-index")
                ? y.getInt("theme-index", 0)
                : Math.max(0, BUILTIN_THEMES.indexOf(theme));

        ConfigurationSection charSec = sec(y, "Character", "character");
        String speaker = y.getString("speaker",
                charSec != null ? charSec.getString("name", "NPC") : "NPC");
        String avatar = y.getString("avatar", theme);

        ConfigurationSection set = sec(y, "settings", "Settings");
        int typingSpeed = Math.max(1, set != null ? set.getInt("typing-speed", 1) : 1);
        double range = set != null ? set.getDouble("range", 5.0) : 5.0;
        String effect = (set != null ? set.getString("effect", "slowness") : "slowness").toLowerCase(Locale.ROOT);
        boolean answerNumbers = set == null || set.getBoolean("answer-numbers", true);
        boolean preventExit = set != null && set.getBoolean("prevent-exit", false);
        boolean preventSkip = set != null && set.getBoolean("prevent-skip", false);
        boolean showName = set == null || set.getBoolean("character-name", true);
        boolean showPortrait = set == null || set.getBoolean("character-image", true);
        boolean bgFog = set == null || set.getBoolean("background-fog", true);
        String bedrockMode = (set != null ? set.getString("bedrock-mode", "hybrid") : "hybrid").toLowerCase(Locale.ROOT);

        ConfigurationSection snd = sec(y, "sounds", "Sounds");
        String sndTyping = readSound(snd, "typing", "block.note_block.hat;0.45;1.5");
        String sndSelection = readSound(snd, "selection", "ui.button.click;0.6;1.3");
        String sndConfirm = readSound(snd, "confirm", "entity.experience_orb.pickup;0.7;1.2");

        ConfigurationSection col = sec(y, "colors", "Colors");
        String cName = col != null ? col.getString("name", "#ffea9f") : "#ffea9f";
        String cDlg = col != null ? col.getString("dialogue", "#fff5d6") : "#fff5d6";
        String cAns = col != null ? col.getString("answer", "#fff5d6") : "#fff5d6";
        String cSel = col != null ? col.getString("selected", "#f5c542") : "#f5c542";

        DialogueDef def = new DialogueDef(
                id, ns, theme, themeIdx, speaker, avatar,
                typingSpeed, range, effect, answerNumbers, preventExit, preventSkip,
                showName, showPortrait, bgFog, bedrockMode,
                sndTyping, sndSelection, sndConfirm,
                cName, cDlg, cAns, cSel
        );
        // packs from KaizerHUD Studio 1.1.9+ say which Bedrock box / avatar and Java font to use
        def.bedrockThemeIndex = y.getInt("bedrock-theme-index", themeIdx);
        int builtinAvatar = BUILTIN_THEMES.indexOf(avatar);
        def.bedrockAvatarIndex = y.getInt("bedrock-avatar-index", builtinAvatar >= 0 ? builtinAvatar : themeIdx);
        def.javaSkinFont = y.getString("java-skin-font", "").trim().toLowerCase(Locale.ROOT);

        ConfigurationSection pagesSec = sec(y, "pages", "Pages");
        if (pagesSec != null) {
            for (String pid : pagesSec.getKeys(false)) {
                ConfigurationSection ps = pagesSec.getConfigurationSection(pid);
                if (ps == null) continue;
                String pSpeaker = ps.getString("speaker", "");
                List<String> lines = ps.getStringList("lines");
                String gotoPage = ps.getString("goto", "");
                List<String> pre = normalizeActions(ps.getStringList("pre-actions"));
                List<String> post = normalizeActions(ps.getStringList("post-actions"));
                List<String> exit = normalizeActions(ps.getStringList("exit-actions"));
                List<Answer> answers = new ArrayList<>();
                ConfigurationSection ansSec = ps.getConfigurationSection("answers");
                if (ansSec != null) {
                    for (String aid : ansSec.getKeys(false)) {
                        ConfigurationSection as = ansSec.getConfigurationSection(aid);
                        if (as == null) continue;
                        String text = as.getString("text", "Continue");
                        String agoto = as.getString("goto", "");
                        String cond = as.getString("condition", "");
                        List<String> reply = as.getStringList("reply");
                        String asound = readSound(as, "sound", "");
                        List<String> aacts = normalizeActions(as.getStringList("actions"));
                        answers.add(new Answer(aid, text, agoto, cond, reply, asound, aacts));
                    }
                }
                def.pages.put(pid, new Page(pid, pSpeaker, lines, gotoPage, pre, post, exit, answers));
            }
        }
        return def;
    }

    private static ConfigurationSection sec(YamlConfiguration y, String a, String b) {
        ConfigurationSection s = y.getConfigurationSection(a);
        return s != null ? s : y.getConfigurationSection(b);
    }

    private static String readSound(ConfigurationSection sec, String key, String fallback) {
        if (sec == null || !sec.contains(key)) return fallback;
        if (sec.isString(key)) {
            String v = sec.getString(key, "");
            return v.isBlank() ? fallback : v;
        }
        ConfigurationSection sub = sec.getConfigurationSection(key);
        if (sub != null) {
            String id = sub.getString("id", "");
            if (id.isBlank()) return fallback;
            double vol = sub.getDouble("volume", 1.0);
            double pitch = sub.getDouble("pitch", 1.0);
            return id + ";" + vol + ";" + pitch;
        }
        return fallback;
    }

    private static List<String> normalizeActions(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        List<String> out = new ArrayList<>(raw.size());
        for (String line : raw) {
            if (line == null || line.isBlank()) continue;
            String s = line.trim();
            boolean console = false;
            if (s.contains("@console")) {
                console = true;
                s = s.replace("@console", "").trim();
            }
            int dIdx = s.indexOf("@delay.");
            if (dIdx >= 0) s = s.substring(0, dIdx).trim();
            if (s.contains(":")) out.add(s);
            else out.add((console ? "console:" : "player:") + s);
        }
        return out;
    }

    static Map<String, DialogueDef> loadAll(File dir) {
        Map<String, DialogueDef> map = new LinkedHashMap<>();
        if (!dir.isDirectory()) return map;
        File[] files = dir.listFiles((d, name) -> name.endsWith(".yml") || name.endsWith(".yaml"));
        if (files == null) return map;
        java.util.Arrays.sort(files);
        for (File f : files) {
            try {
                DialogueDef def = load(f);
                if (!def.pages.isEmpty()) map.put(def.id, def);
            } catch (Throwable ignored) {}
        }
        return map;
    }
}
