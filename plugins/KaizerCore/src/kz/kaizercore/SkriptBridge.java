package kz.kaizercore;

import ch.njol.skript.Skript;
import ch.njol.skript.classes.Changer;
import ch.njol.skript.lang.Condition;
import ch.njol.skript.lang.Effect;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.ExpressionType;
import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.SkriptEvent;
import ch.njol.skript.lang.SkriptParser;
import ch.njol.skript.lang.util.SimpleExpression;
import ch.njol.skript.registrations.EventValues;
import ch.njol.util.Kleenean;
import ch.njol.util.coll.CollectionUtils;
import kz.kaizercore.api.KaizerCore;
import kz.kaizercore.api.event.MenuActionEvent;
import kz.kaizercore.api.event.MenuClickEvent;
import kz.kaizercore.api.event.MenuCloseEvent;
import kz.kaizercore.api.event.MenuOpenEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;

/**
 * Isolated softdepend bridge for Skript (https://github.com/skriptlang/skript).
 * <p>
 * This class is ONLY loaded by the JVM when the {@code Skript} plugin is installed and enabled.
 * Servers without Skript incur zero classloading and zero runtime overhead.
 */
final class SkriptBridge {

    private static volatile boolean registered;

    private SkriptBridge() {}

    @SuppressWarnings("removal")
    static boolean tryRegister(KaizerCorePlugin plugin) {
        if (registered) return true;
        if (!Skript.isAcceptRegistrations()) {
            plugin.getLogger().warning("[Skript] Skript is not accepting new syntax registrations right now.");
            return false;
        }
        Skript.registerAddon(plugin);

        // Event values: expose 'player' in all 4 KaizerCore menu events
        EventValues.registerEventValue(MenuOpenEvent.class, Player.class, MenuOpenEvent::getPlayer, EventValues.TIME_NOW);
        EventValues.registerEventValue(MenuClickEvent.class, Player.class, MenuClickEvent::getPlayer, EventValues.TIME_NOW);
        EventValues.registerEventValue(MenuCloseEvent.class, Player.class, MenuCloseEvent::getPlayer, EventValues.TIME_NOW);
        EventValues.registerEventValue(MenuActionEvent.class, Player.class, MenuActionEvent::getPlayer, EventValues.TIME_NOW);

        // Events (optional filter string supported on every event)
        Skript.registerEvent("Kaizer Menu Open", EvtMenuOpen.class, MenuOpenEvent.class,
                "kaizer menu open [of %-string%]");
        Skript.registerEvent("Kaizer Menu Click", EvtMenuClick.class, MenuClickEvent.class,
                "kaizer menu click [of %-string%]");
        Skript.registerEvent("Kaizer Menu Close", EvtMenuClose.class, MenuCloseEvent.class,
                "kaizer menu close [of %-string%]");
        Skript.registerEvent("Kaizer Action", EvtMenuAction.class, MenuActionEvent.class,
                "kaizer action [%-string%]");

        // Effects
        Skript.registerEffect(EffOpenMenu.class,
                "open kaizer menu %string% (to|for) %player%");
        Skript.registerEffect(EffCloseMenu.class,
                "close kaizer menu (of|for) %player%");
        Skript.registerEffect(EffRefreshMenu.class,
                "refresh kaizer menu (of|for) %player%");
        Skript.registerEffect(EffClearVars.class,
                "clear kaizer (vars|placeholders) of %player%");
        Skript.registerEffect(EffSetText.class,
                "set kaizer text %string% of %player% to %string%");
        Skript.registerEffect(EffSetItem.class,
                "set kaizer item %string% of %player% to %itemstack%");
        Skript.registerEffect(EffSetTooltip.class,
                "set kaizer tooltip %string% of %player% to %string%");

        // Expressions (ExprKaizerVar supports get + set + delete/reset natively)
        Skript.registerExpression(ExprKaizerVar.class, String.class, ExpressionType.COMBINED,
                "[the] kaizer (var|placeholder) %string% of %player%");
        Skript.registerExpression(ExprCurrentMenu.class, String.class, ExpressionType.COMBINED,
                "[the] current kaizer menu of %player%");
        Skript.registerExpression(ExprEventMenu.class, String.class, ExpressionType.SIMPLE,
                "[the] event-kaizer-menu");
        Skript.registerExpression(ExprEventElement.class, String.class, ExpressionType.SIMPLE,
                "[the] event-kaizer-element");
        Skript.registerExpression(ExprEventAction.class, String.class, ExpressionType.SIMPLE,
                "[the] event-kaizer-action");
        Skript.registerExpression(ExprEventArg.class, String.class, ExpressionType.SIMPLE,
                "[the] event-kaizer-arg");

        // Conditions
        Skript.registerCondition(CondHasMenuOpen.class,
                "%player% has [a] kaizer menu open",
                "%player% does(n't| not) have [a] kaizer menu open");
        Skript.registerCondition(CondIsBedrock.class,
                "%player% is [a] bedrock player",
                "%player% is(n't| not) [a] bedrock player");

        registered = true;
        plugin.getLogger().info("[Skript] Registered KaizerCore Skript syntax (4 events, 7 effects, 6 expressions, 2 conditions).");
        return true;
    }

    /* ───────────────────── Events ───────────────────── */

    public static abstract class AbstractFilterEvent extends SkriptEvent {
        protected String filter;

        @Override
        public boolean init(Literal<?>[] args, int matchedPattern, SkriptParser.ParseResult parseResult) {
            if (args.length > 0 && args[0] != null) {
                Object v = args[0].getSingle();
                filter = v == null ? null : v.toString().trim();
                if (filter != null && filter.isEmpty()) filter = null;
            }
            return true;
        }

        protected boolean matches(String value) {
            return filter == null || (value != null && filter.equalsIgnoreCase(value));
        }

        @Override
        public String toString(Event e, boolean debug) {
            return getClass().getSimpleName() + (filter == null ? "" : " (" + filter + ")");
        }
    }

    public static final class EvtMenuOpen extends AbstractFilterEvent {
        public EvtMenuOpen() {}
        @Override public boolean check(Event e) {
            return e instanceof MenuOpenEvent ev && matches(ev.getMenuId());
        }
    }

    public static final class EvtMenuClick extends AbstractFilterEvent {
        public EvtMenuClick() {}
        @Override public boolean check(Event e) {
            return e instanceof MenuClickEvent ev && matches(ev.getMenuId());
        }
    }

    public static final class EvtMenuClose extends AbstractFilterEvent {
        public EvtMenuClose() {}
        @Override public boolean check(Event e) {
            return e instanceof MenuCloseEvent ev && matches(ev.getMenuId());
        }
    }

    public static final class EvtMenuAction extends AbstractFilterEvent {
        public EvtMenuAction() {}
        @Override public boolean check(Event e) {
            return e instanceof MenuActionEvent ev && matches(ev.getActionName());
        }
    }

    /* ───────────────────── Effects ───────────────────── */

    public static final class EffOpenMenu extends Effect {
        private Expression<String> menuExpr;
        private Expression<Player> playerExpr;

        public EffOpenMenu() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            menuExpr = (Expression<String>) exprs[0];
            playerExpr = (Expression<Player>) exprs[1];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            String id = menuExpr.getSingle(e);
            Player p = playerExpr.getSingle(e);
            if (id != null && p != null) KaizerCore.get().open(p, id);
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "open kaizer menu " + menuExpr.toString(e, debug) + " to " + playerExpr.toString(e, debug);
        }
    }

    public static final class EffCloseMenu extends Effect {
        private Expression<Player> playerExpr;

        public EffCloseMenu() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            playerExpr = (Expression<Player>) exprs[0];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            Player p = playerExpr.getSingle(e);
            if (p != null) KaizerCore.get().close(p);
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "close kaizer menu of " + playerExpr.toString(e, debug);
        }
    }

    public static final class EffRefreshMenu extends Effect {
        private Expression<Player> playerExpr;

        public EffRefreshMenu() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            playerExpr = (Expression<Player>) exprs[0];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            Player p = playerExpr.getSingle(e);
            if (p != null) KaizerCore.get().refresh(p);
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "refresh kaizer menu of " + playerExpr.toString(e, debug);
        }
    }

    public static final class EffClearVars extends Effect {
        private Expression<Player> playerExpr;

        public EffClearVars() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            playerExpr = (Expression<Player>) exprs[0];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            Player p = playerExpr.getSingle(e);
            if (p != null) KaizerCore.get().clearPlaceholders(p);
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "clear kaizer vars of " + playerExpr.toString(e, debug);
        }
    }

    public static final class EffSetText extends Effect {
        private Expression<String> idExpr;
        private Expression<Player> playerExpr;
        private Expression<String> textExpr;

        public EffSetText() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            idExpr = (Expression<String>) exprs[0];
            playerExpr = (Expression<Player>) exprs[1];
            textExpr = (Expression<String>) exprs[2];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            String id = idExpr.getSingle(e);
            Player p = playerExpr.getSingle(e);
            if (id != null && p != null) KaizerCore.get().setDynamicText(p, id, textExpr.getSingle(e));
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "set kaizer text " + idExpr.toString(e, debug) + " of " + playerExpr.toString(e, debug);
        }
    }

    public static final class EffSetItem extends Effect {
        private Expression<String> idExpr;
        private Expression<Player> playerExpr;
        private Expression<ItemStack> itemExpr;

        public EffSetItem() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            idExpr = (Expression<String>) exprs[0];
            playerExpr = (Expression<Player>) exprs[1];
            itemExpr = (Expression<ItemStack>) exprs[2];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            String id = idExpr.getSingle(e);
            Player p = playerExpr.getSingle(e);
            if (id != null && p != null) KaizerCore.get().setDynamicItem(p, id, itemExpr.getSingle(e));
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "set kaizer item " + idExpr.toString(e, debug) + " of " + playerExpr.toString(e, debug);
        }
    }

    public static final class EffSetTooltip extends Effect {
        private Expression<String> idExpr;
        private Expression<Player> playerExpr;
        private Expression<String> tipExpr;

        public EffSetTooltip() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            idExpr = (Expression<String>) exprs[0];
            playerExpr = (Expression<Player>) exprs[1];
            tipExpr = (Expression<String>) exprs[2];
            return true;
        }

        @Override
        protected void execute(Event e) {
            if (!KaizerCore.isAvailable()) return;
            String id = idExpr.getSingle(e);
            Player p = playerExpr.getSingle(e);
            if (id != null && p != null) KaizerCore.get().setDynamicTooltip(p, id, tipExpr.getSingle(e));
        }

        @Override
        public String toString(Event e, boolean debug) {
            return "set kaizer tooltip " + idExpr.toString(e, debug) + " of " + playerExpr.toString(e, debug);
        }
    }

    /* ───────────────────── Expressions ───────────────────── */

    public static final class ExprKaizerVar extends SimpleExpression<String> {
        private Expression<String> keyExpr;
        private Expression<Player> playerExpr;

        public ExprKaizerVar() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            keyExpr = (Expression<String>) exprs[0];
            playerExpr = (Expression<Player>) exprs[1];
            return true;
        }

        @Override
        protected String[] get(Event e) {
            if (!KaizerCore.isAvailable()) return new String[0];
            String key = keyExpr.getSingle(e);
            Player p = playerExpr.getSingle(e);
            if (key == null || p == null) return new String[0];
            String val = KaizerCore.get().getPlaceholder(p, key);
            return val == null ? new String[0] : new String[]{val};
        }

        @Override
        public Class<?>[] acceptChange(Changer.ChangeMode mode) {
            if (mode == Changer.ChangeMode.SET || mode == Changer.ChangeMode.DELETE || mode == Changer.ChangeMode.RESET) {
                return CollectionUtils.array(String.class);
            }
            return null;
        }

        @Override
        public void change(Event e, Object[] delta, Changer.ChangeMode mode) {
            if (!KaizerCore.isAvailable()) return;
            String key = keyExpr.getSingle(e);
            Player p = playerExpr.getSingle(e);
            if (key == null || p == null) return;
            if (mode == Changer.ChangeMode.DELETE || mode == Changer.ChangeMode.RESET) {
                KaizerCore.get().setPlaceholder(p, key, null);
            } else if (mode == Changer.ChangeMode.SET && delta != null && delta.length > 0 && delta[0] != null) {
                KaizerCore.get().setPlaceholder(p, key, delta[0].toString());
            }
        }

        @Override public boolean isSingle() { return true; }
        @Override public Class<? extends String> getReturnType() { return String.class; }
        @Override public String toString(Event e, boolean debug) {
            return "kaizer var " + keyExpr.toString(e, debug) + " of " + playerExpr.toString(e, debug);
        }
    }

    public static final class ExprCurrentMenu extends SimpleExpression<String> {
        private Expression<Player> playerExpr;

        public ExprCurrentMenu() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            playerExpr = (Expression<Player>) exprs[0];
            return true;
        }

        @Override
        protected String[] get(Event e) {
            if (!KaizerCore.isAvailable()) return new String[0];
            Player p = playerExpr.getSingle(e);
            if (p == null) return new String[0];
            String id = KaizerCore.get().currentMenuId(p);
            return id == null ? new String[0] : new String[]{id};
        }

        @Override public boolean isSingle() { return true; }
        @Override public Class<? extends String> getReturnType() { return String.class; }
        @Override public String toString(Event e, boolean debug) {
            return "current kaizer menu of " + playerExpr.toString(e, debug);
        }
    }

    public static final class ExprEventMenu extends SimpleExpression<String> {
        public ExprEventMenu() {}
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            return true;
        }
        @Override
        protected String[] get(Event e) {
            if (e instanceof MenuOpenEvent ev) return new String[]{ev.getMenuId()};
            if (e instanceof MenuClickEvent ev) return new String[]{ev.getMenuId()};
            if (e instanceof MenuCloseEvent ev) return new String[]{ev.getMenuId()};
            if (e instanceof MenuActionEvent ev) return new String[]{ev.getMenuId()};
            return new String[0];
        }
        @Override public boolean isSingle() { return true; }
        @Override public Class<? extends String> getReturnType() { return String.class; }
        @Override public String toString(Event e, boolean debug) { return "event-kaizer-menu"; }
    }

    public static final class ExprEventElement extends SimpleExpression<String> {
        public ExprEventElement() {}
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            return true;
        }
        @Override
        protected String[] get(Event e) {
            if (e instanceof MenuClickEvent ev) return new String[]{ev.getElementId()};
            if (e instanceof MenuActionEvent ev) return new String[]{ev.getElementId()};
            return new String[0];
        }
        @Override public boolean isSingle() { return true; }
        @Override public Class<? extends String> getReturnType() { return String.class; }
        @Override public String toString(Event e, boolean debug) { return "event-kaizer-element"; }
    }

    public static final class ExprEventAction extends SimpleExpression<String> {
        public ExprEventAction() {}
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            return true;
        }
        @Override
        protected String[] get(Event e) {
            if (e instanceof MenuActionEvent ev) return new String[]{ev.getActionName()};
            return new String[0];
        }
        @Override public boolean isSingle() { return true; }
        @Override public Class<? extends String> getReturnType() { return String.class; }
        @Override public String toString(Event e, boolean debug) { return "event-kaizer-action"; }
    }

    public static final class ExprEventArg extends SimpleExpression<String> {
        public ExprEventArg() {}
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            return true;
        }
        @Override
        protected String[] get(Event e) {
            if (e instanceof MenuActionEvent ev) return new String[]{ev.getArg()};
            return new String[0];
        }
        @Override public boolean isSingle() { return true; }
        @Override public Class<? extends String> getReturnType() { return String.class; }
        @Override public String toString(Event e, boolean debug) { return "event-kaizer-arg"; }
    }

    /* ───────────────────── Conditions ───────────────────── */

    public static final class CondHasMenuOpen extends Condition {
        private Expression<Player> playerExpr;

        public CondHasMenuOpen() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            playerExpr = (Expression<Player>) exprs[0];
            setNegated(matchedPattern == 1);
            return true;
        }

        @Override
        public boolean check(Event e) {
            Player p = playerExpr.getSingle(e);
            boolean has = p != null && KaizerCore.isAvailable() && KaizerCore.get().isOpen(p);
            return isNegated() ? !has : has;
        }

        @Override
        public String toString(Event e, boolean debug) {
            return playerExpr.toString(e, debug) + (isNegated() ? " does not have a kaizer menu open" : " has a kaizer menu open");
        }
    }

    public static final class CondIsBedrock extends Condition {
        private Expression<Player> playerExpr;

        public CondIsBedrock() {}

        @SuppressWarnings("unchecked")
        @Override
        public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, SkriptParser.ParseResult parseResult) {
            playerExpr = (Expression<Player>) exprs[0];
            setNegated(matchedPattern == 1);
            return true;
        }

        @Override
        public boolean check(Event e) {
            Player p = playerExpr.getSingle(e);
            boolean br = p != null && KaizerCore.isAvailable() && KaizerCore.get().isBedrock(p);
            return isNegated() ? !br : br;
        }

        @Override
        public String toString(Event e, boolean debug) {
            return playerExpr.toString(e, debug) + (isNegated() ? " is not a bedrock player" : " is a bedrock player");
        }
    }
}
