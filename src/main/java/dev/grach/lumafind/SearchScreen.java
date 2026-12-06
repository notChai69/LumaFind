package dev.grach.lumafind;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Spotlight-style item search: an input at the bottom, suggestions above it. */
final class SearchScreen extends Screen {
    private static final int ROW = 20, VISIBLE = 8, BAR = 24;
    private static final int INK = 0xfff4f4f8, SOFT = 0xffb6b6c2, MUTED = 0xff858591, ACCENT = 0xff74aaff;
    private static final int PANEL = 0xb0121218, PICK = 0xd02a3d57, BAR_BG = 0xe0141419, EDGE = 0xff373741;
    private static final String EN = "`qwertyuiop[]asdfghjkl;'zxcvbnm,.";
    private static final String RU = "ёйцукенгшщзхъфывапролджэячсмитьбю";

    private record Entry(String key, String name, String search, ItemStack icon) {}
    private record Row(Entry entry, boolean clear, int total, int places, int traders) {}

    private static List<Entry> catalogue = List.of();
    private static String cachedLanguage;
    private static Object cachedEnchantments;
    private static long cachedCustom = -1;

    private EditBox input;
    private List<Row> rows = List.of();
    private int selected, scroll;
    private int barX, barY, barW;
    private final long opened = System.nanoTime();
    private long listAt = opened, closingAt;
    private double frameAt, selY = Double.NaN;
    private boolean closing;

    SearchScreen() {
        super(Component.literal("LumaFind"));
    }

    @Override protected void init() {
        cache();
        barW = Math.min(440, width - 40);
        barX = (width - barW) / 2;
        barY = height - 64 - BAR;
        input = new EditBox(font, barX + 28, barY + 8, barW - 36, 12, Component.literal(t("Поиск предмета", "Find item")));
        input.setBordered(false);
        input.setTextColor(INK);
        input.setMaxLength(64);
        input.setHint(Component.literal(t("Что найти?  Enter — искать, Backspace — сбросить", "What to find?  Enter to search, Backspace to clear"))
                .withColor(MUTED & 0xffffff));
        input.setResponder(value -> filter());
        addRenderableWidget(input);
        setInitialFocus(input);
        filter();
    }

    private void cache() {
        String language = minecraft.getLanguageManager().getSelected();
        Object enchantments = minecraft.level == null ? null
                : minecraft.level.registryAccess().lookup(Registries.ENCHANTMENT).orElse(null);
        if (language.equals(cachedLanguage) && cachedEnchantments == enchantments && cachedCustom == CustomItems.revision) return;
        cachedCustom = CustomItems.revision;
        cachedLanguage = language;
        cachedEnchantments = enchantments;
        var entries = new ArrayList<Entry>();
        for (var item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR) continue;
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            var stack = new ItemStack(item);
            String name = stack.getHoverName().getString();
            entries.add(new Entry(id, name, (name + " " + id).toLowerCase(Locale.ROOT), stack));
        }
        if (minecraft.level != null) minecraft.level.registryAccess().lookup(Registries.ENCHANTMENT).ifPresent(registry -> {
            for (var id : registry.keySet()) {
                String key = EnchantedBooks.key(id);
                String name = Names.of(key);
                entries.add(new Entry(key, name, (name + " " + id).toLowerCase(Locale.ROOT), new ItemStack(Items.ENCHANTED_BOOK)));
            }
        });
        for (var g : Groups.ALL) {
            String name = LumaFind.text(g.ru(), g.en());
            entries.add(new Entry(g.key(), name, (name + " " + g.words() + " раздел category").toLowerCase(Locale.ROOT),
                    new ItemStack(g.icon())));
        }
        for (String key : CustomItems.keys()) {
            var stack = CustomItems.stack(key);
            if (stack == null) continue;
            String name = Names.of(key);
            String base = new ItemStack(stack.getItem()).getHoverName().getString();
            entries.add(new Entry(key, name, (name + " " + base + " " + BuiltInRegistries.ITEM.getKey(stack.getItem())).toLowerCase(Locale.ROOT), stack));
        }
        catalogue = entries;
    }

    private void filter() {
        String query = input.getValue().strip().toLowerCase(Locale.ROOT);
        var store = LumaFind.STORAGE;
        var places = new HashMap<String, Integer>();
        var result = new ArrayList<Row>();
        String target = LumaFind.SETTINGS.target;
        if (query.isEmpty()) {
            if (target != null) result.add(new Row(entry(target), true, store.count(target), 0, 0));
            for (String key : LumaFind.SETTINGS.recent) {
                if (!key.equals(target)) result.add(row(entry(key), places));
            }
        } else {
            String swapped = swapLayout(query);
            var scored = new ArrayList<Map.Entry<Row, Integer>>();
            for (var e : catalogue) {
                int score = score(e, query);
                if (!swapped.equals(query)) {
                    int other = score(e, swapped);
                    if (other != Integer.MAX_VALUE) score = Math.min(score, other + 1);
                }
                if (score == Integer.MAX_VALUE) continue;
                var r = row(e, places);
                if (Groups.is(e.key)) score -= 1; // a matching category sits above the single items it covers
                if (r.total > 0) score -= 10; // what you actually own comes first
                else if (r.traders > 0) score -= 5; // then what a known villager sells
                scored.add(Map.entry(r, score));
            }
            scored.sort(Comparator.<Map.Entry<Row, Integer>>comparingInt(Map.Entry::getValue)
                    .thenComparing(e -> -e.getKey().total)
                    .thenComparing(e -> e.getKey().entry.name.length()));
            for (int i = 0; i < Math.min(60, scored.size()); i++) result.add(scored.get(i).getKey());
        }
        rows = result;
        selected = 0;
        scroll = 0;
        listAt = System.nanoTime();
        selY = Double.NaN;
    }

    private static int score(Entry e, String q) {
        String name = e.name.toLowerCase(Locale.ROOT);
        if (name.equals(q)) return 0;
        if (name.startsWith(q)) return 1;
        if (name.contains(" " + q)) return 2;
        if (name.contains(q)) return 3;
        if (e.search.contains(q)) return 4;
        return Integer.MAX_VALUE;
    }

    private static String swapLayout(String q) {
        var out = new StringBuilder(q.length());
        for (char c : q.toCharArray()) {
            int i = EN.indexOf(c), j = RU.indexOf(c);
            out.append(i >= 0 ? RU.charAt(i) : j >= 0 ? EN.charAt(j) : c);
        }
        return out.toString();
    }

    private Entry entry(String key) {
        for (var e : catalogue) if (e.key.equals(key)) return e;
        return new Entry(key, Names.of(key), key, Names.icon(key));
    }

    private Row row(Entry e, Map<String, Integer> cache) {
        int total = LumaFind.STORAGE.count(e.key);
        int where = total == 0 ? 0 : cache.computeIfAbsent(e.key, LumaFind.STORAGE::places);
        return new Row(e, false, total, where, LumaFind.STORAGE.traders(e.key));
    }

    @Override public boolean isPauseScreen() { return false; }

    private static float ease(float t) {
        t = Mth.clamp(t, 0, 1);
        float r = 1 - t;
        return 1 - r * r * r;
    }

    private static int fade(int argb, float k) {
        int a = Math.round((argb >>> 24) * Mth.clamp(k, 0, 1));
        return a << 24 | argb & 0xffffff;
    }

    /** 0..1 visibility of the whole overlay: eases in on open, out on close. */
    private float shown() {
        long now = System.nanoTime();
        if (closing) return 1 - ease((now - closingAt) / 110e6f);
        return ease((now - opened) / 200e6f);
    }

    @Override public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float partial) {
        float k = shown();
        int top = Math.max(0, height - 280);
        g.fillGradient(0, top, width, height, 0x00000000, fade(0x48000000, k));
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        long nanos = System.nanoTime();
        double now = nanos / 1e9, dt = frameAt == 0 ? .016 : Math.min(.07, now - frameAt);
        frameAt = now;
        float k = shown();
        if (closing && k <= 0) {
            minecraft.gui.setScreen(null);
            return;
        }
        float slide = (1 - k) * 12;
        g.pose().pushMatrix();
        g.pose().translate(0, slide);

        int shown = Math.min(VISIBLE, rows.size() - scroll);
        int listTop = barY - 6 - shown * ROW;
        float listFade = ease((nanos - listAt) / 120e6f);
        if (shown > 0) {
            float panel = Math.min(k, listFade);
            g.fill(barX, listTop - 3, barX + barW, barY - 3, fade(PANEL, panel));
            if (selected >= scroll && selected < scroll + shown) {
                double targetY = barY - 6 - (selected - scroll + 1) * ROW;
                selY = Double.isNaN(selY) ? targetY : selY + (targetY - selY) * (1 - Math.exp(-dt * 22));
                int sy = (int) Math.round(selY);
                g.fill(barX, sy, barX + barW, sy + ROW, fade(PICK, panel));
                g.fill(barX, sy, barX + 2, sy + ROW, fade(ACCENT, panel));
            }
            for (int i = 0; i < shown; i++) {
                int index = scroll + i;
                var row = rows.get(index);
                int y = barY - 6 - (i + 1) * ROW; // best match sits right above the input
                // Rows rise in one after another from the input upwards.
                float rk = Math.min(k, ease((nanos - Math.max(listAt, opened) - i * 18e6f) / 140e6f));
                if (rk <= .03f) continue;
                boolean hover = !closing && mx >= barX && mx < barX + barW && my >= y && my < y + ROW;
                if (hover && index != selected) g.fill(barX, y, barX + barW, y + ROW, fade(0x30ffffff, rk));
                int dy = Math.round((1 - rk) * 5);
                if (rk > .45f) g.item(row.entry.icon, barX + 6, y + 2 + dy);
                if (rk < .1f) continue; // nearly transparent text would be drawn opaque
                String name = (row.clear ? t("Сбросить: ", "Clear: ") + row.entry.name : row.entry.name)
                        + (Groups.is(row.entry.key) ? t(" · раздел", " · category") : "");
                String info = row.clear ? "Backspace" : row.total == 0 ? (row.traders > 0
                        ? t("житель", "villager") + (row.traders > 1 ? " ×" + row.traders : "") : t("нет", "none"))
                        : "×" + row.total + "  ·  " + row.places + " " + t("хран.", row.places == 1 ? "storage" : "storages")
                        + (row.traders > 0 ? "  ·  " + t("жит. ", "vil. ") + row.traders : "");
                int infoW = font.width(info);
                int nameColor = row.clear ? 0xffff9aa8 : row.total > 0 || row.traders > 0 || index == selected ? INK : SOFT;
                g.text(font, trim(name, barW - 40 - infoW), barX + 28, y + 6 + dy, fade(nameColor, rk), false);
                g.text(font, info, barX + barW - 8 - infoW, y + 6 + dy, fade(row.total > 0 || row.traders > 0 ? ACCENT : MUTED, rk), false);
            }
            if (rows.size() > VISIBLE) {
                int track = shown * ROW;
                int thumb = Math.max(8, track * VISIBLE / rows.size());
                int ty = barY - 6 - thumb - (track - thumb) * scroll / Math.max(1, rows.size() - VISIBLE);
                g.fill(barX + barW - 2, ty, barX + barW, ty + thumb, fade(0x80ffffff, panel));
            }
        }
        g.fill(barX - 1, barY - 1, barX + barW + 1, barY + BAR + 1, fade(EDGE, k));
        g.fill(barX, barY, barX + barW, barY + BAR, fade(BAR_BG, k));
        if (k > .4f) {
            String target = LumaFind.SETTINGS.target;
            g.item(target != null ? Names.icon(target) : new ItemStack(Items.SPYGLASS), barX + 5, barY + 4);
            super.extractRenderState(g, mx, my, partial);
        }
        g.pose().popMatrix();
    }

    @Override public void onClose() {
        if (closing) return;
        closing = true;
        closingAt = System.nanoTime();
        setFocused(null);
    }

    private String trim(String text, int width) {
        if (font.width(text) <= width) return text;
        return font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
    }

    private void choose(int index) {
        if (closing || index < 0 || index >= rows.size()) return;
        var row = rows.get(index);
        LumaFind.setTarget(row.clear ? null : row.entry.key);
        onClose();
    }

    private void move(int delta) {
        if (rows.isEmpty()) return;
        selected = Mth.clamp(selected + delta, 0, rows.size() - 1);
        if (selected < scroll) scroll = selected;
        if (selected >= scroll + VISIBLE) scroll = selected - VISIBLE + 1;
    }

    @Override public boolean keyPressed(KeyEvent event) {
        if (closing) return true;
        int key = event.key();
        // Suggestions grow upwards, so "up" walks away from the input.
        if (key == InputConstants.KEY_UP) { move(1); return true; }
        if (key == InputConstants.KEY_DOWN) { move(-1); return true; }
        if (key == InputConstants.KEY_PAGEUP) { move(VISIBLE); return true; }
        if (key == InputConstants.KEY_PAGEDOWN) { move(-VISIBLE); return true; }
        if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) { choose(selected); return true; }
        if (key == InputConstants.KEY_TAB && !rows.isEmpty() && !rows.get(selected).clear) {
            input.setValue(rows.get(selected).entry.name);
            return true;
        }
        if ((key == InputConstants.KEY_BACKSPACE || key == InputConstants.KEY_DELETE) && input.getValue().isEmpty()) {
            if (LumaFind.SETTINGS.target != null) {
                LumaFind.setTarget(null);
                filter();
            }
            return true;
        }
        if (input.getValue().isEmpty() && LumaFind.OPEN.matches(event)) { onClose(); return true; }
        return super.keyPressed(event);
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (closing) return true;
        int shown = Math.min(VISIBLE, rows.size() - scroll);
        int listTop = barY - 6 - shown * ROW;
        if (event.x() >= barX && event.x() < barX + barW && event.y() >= listTop && event.y() < listTop + shown * ROW) {
            choose(scroll + (int) ((barY - 6 - event.y()) / ROW));
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        scroll = Mth.clamp(scroll + (int) Math.signum(dy), 0, Math.max(0, rows.size() - VISIBLE));
        selected = Mth.clamp(selected, scroll, Math.min(rows.size() - 1, scroll + VISIBLE - 1));
        return true;
    }

    private static String t(String ru, String en) { return LumaFind.text(ru, en); }
}
