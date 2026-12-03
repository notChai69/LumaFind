package dev.grach.lumafind;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** LumaFind settings, opened from Mod Menu. */
public final class ConfigScreen extends Screen {
    private static final int[] RANGES = {32, 64, 128, 256, 512, 1024, FinderSettings.UNLIMITED};
    private final Screen parent;
    private final FinderSettings s = LumaFind.SETTINGS;
    private boolean confirmForget;
    private int swatchX, swatchY;

    public ConfigScreen(Screen parent) {
        super(Component.literal("LumaFind"));
        this.parent = parent;
    }

    @Override protected void init() {
        int w = 150, gap = 6, left = width / 2 - w - gap / 2, right = width / 2 + gap / 2, y = height / 6;
        addRenderableWidget(Button.builder(Component.literal(t("Цвет", "Colour")), b -> {
            int i = 0;
            while (i < FinderSettings.COLORS.length && FinderSettings.COLORS[i] != s.color) i++;
            s.color = FinderSettings.COLORS[(i + 1) % FinderSettings.COLORS.length];
        }).bounds(left, y, w, 20).build());
        swatchX = left + w - 18;
        swatchY = y + 6;
        addRenderableWidget(cycle(right, y, w, () -> t("Вид: ", "Style: ") + switch (s.treatment) {
            case OUTLINE -> t("рамка", "outline");
            case FILL -> t("заливка", "fill");
            case BOTH -> t("рамка + заливка", "outline + fill");
        }, () -> s.treatment = FinderSettings.Treatment.values()[(s.treatment.ordinal() + 1) % 3]));
        y += 24;
        addRenderableWidget(slider(left, y, w, 20, 100, s.opacity, v -> s.opacity = v, v -> t("Яркость: ", "Opacity: ") + v + "%"));
        addRenderableWidget(slider(right, y, w, 1, 4, s.weight, v -> s.weight = v, v -> t("Толщина: ", "Thickness: ") + v));
        y += 24;
        addRenderableWidget(cycle(left, y, w, () -> t("Линии к цели: ", "Tracers: ") + onOff(s.tracers), () -> s.tracers = !s.tracers));
        addRenderableWidget(cycle(right, y, w, () -> t("Подписи: ", "Labels: ") + onOff(s.labels), () -> s.labels = !s.labels));
        y += 24;
        int rangeIndex = 0;
        while (rangeIndex < RANGES.length - 1 && RANGES[rangeIndex] != s.maxDistance) rangeIndex++;
        addRenderableWidget(slider(left, y, w * 2 + gap, 0, RANGES.length - 1, rangeIndex, v -> s.maxDistance = RANGES[v],
                v -> t("Дальность: ", "Distance: ") + (RANGES[v] == FinderSettings.UNLIMITED ? t("без ограничений", "unlimited") : RANGES[v] + t(" блоков", " blocks"))));
        y += 36;
        addRenderableWidget(cycle(left, y, w * 2 + gap, () -> confirmForget
                ? t("Точно забыть хранилища этого мира? (" + LumaFind.STORAGE.size() + ")", "Really forget this world's storages? (" + LumaFind.STORAGE.size() + ")")
                : t("Забыть хранилища этого мира", "Forget this world's storages"), () -> {
            if (confirmForget) LumaFind.STORAGE.forgetAll();
            confirmForget = !confirmForget;
        }));
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(width / 2 - 100, height - 28, 200, 20).build());
    }

    private Button cycle(int x, int y, int w, java.util.function.Supplier<String> label, Runnable action) {
        return Button.builder(Component.literal(label.get()), b -> {
            action.run();
            b.setMessage(Component.literal(label.get()));
        }).bounds(x, y, w, 20).build();
    }

    private static AbstractSliderButton slider(int x, int y, int w, int min, int max, int value, IntConsumer set, IntFunction<String> label) {
        return new AbstractSliderButton(x, y, w, 20, Component.literal(label.apply(value)), (double) (value - min) / (max - min)) {
            private int current() { return min + (int) Math.round(this.value * (max - min)); }
            @Override protected void updateMessage() { setMessage(Component.literal(label.apply(current()))); }
            @Override protected void applyValue() { set.accept(Mth.clamp(current(), min, max)); }
        };
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
        super.extractRenderState(g, mx, my, partial);
        g.centeredText(font, title, width / 2, 15, 0xffffffff);
        g.fill(swatchX - 1, swatchY - 1, swatchX + 9, swatchY + 9, 0xff000000);
        g.fill(swatchX, swatchY, swatchX + 8, swatchY + 8, 0xff000000 | s.color);
        String hint = t("Клавиша поиска — в Настройки → Управление → LumaFind", "Search key: Options → Controls → LumaFind");
        g.centeredText(font, Component.literal(hint), width / 2, height - 44, 0xff858591);
    }

    @Override public void onClose() {
        s.validate();
        LumaFind.save();
        minecraft.gui.setScreen(parent);
    }

    private static String onOff(boolean on) { return on ? t("вкл", "on") : t("выкл", "off"); }
    private static String t(String ru, String en) { return LumaFind.text(ru, en); }
}
