package dev.grach.lumafind;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionResult;
import org.slf4j.Logger;

import java.nio.file.Path;

public final class LumaFind implements ClientModInitializer {
    static final Logger LOG = LogUtils.getLogger();
    static final Path DIR = FabricLoader.getInstance().getConfigDir().resolve("lumafind");
    static final FinderSettings SETTINGS = FinderSettings.read(DIR.resolve("settings.json"));
    static final InventoryIndex STORAGE = new InventoryIndex();
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("lumafind", "controls"));
    static final KeyMapping OPEN = new KeyMapping("key.lumafind.open", InputConstants.KEY_BACKSLASH, CATEGORY);
    private static final KeyMapping CLEAR = new KeyMapping("key.lumafind.clear", InputConstants.UNKNOWN.getValue(), CATEGORY);

    @Override
    public void onInitializeClient() {
        KeyMappingHelper.registerKeyMapping(OPEN);
        KeyMappingHelper.registerKeyMapping(CLEAR);
        ClientTickEvents.END_CLIENT_TICK.register(mc -> tick());
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> STORAGE.flush());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> STORAGE.flush());
        LevelExtractionEvents.END_EXTRACTION.register(HighlightRenderer::extract);
        LevelRenderEvents.BEFORE_GIZMOS.register(HighlightRenderer::submit);
        HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR,
                Identifier.fromNamespaceAndPath("lumafind", "highlights"), ScreenOverlay::render);
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            var mc = Minecraft.getInstance();
            if (player == mc.player && level == mc.level) STORAGE.interact(mc, hit.getBlockPos());
            return InteractionResult.PASS;
        });
        UseEntityCallback.EVENT.register((player, level, hand, target, hit) -> {
            var mc = Minecraft.getInstance();
            if (player == mc.player && level == mc.level) STORAGE.interact(mc, target);
            return InteractionResult.PASS;
        });
        ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
            STORAGE.open(mc, screen);
            ScreenEvents.remove(screen).register(old -> STORAGE.close(mc, old));
        });
        LOG.info("LumaFind initialized");
    }

    static void save() {
        SETTINGS.write(DIR.resolve("settings.json"));
    }

    static String text(String ru, String en) {
        return Minecraft.getInstance().getLanguageManager().getSelected().startsWith("ru") ? ru : en;
    }

    static void setTarget(String key) {
        var mc = Minecraft.getInstance();
        SETTINGS.target = key;
        if (key != null) {
            SETTINGS.recent.remove(key);
            SETTINGS.recent.addFirst(key);
            while (SETTINGS.recent.size() > 6) SETTINGS.recent.removeLast();
        }
        save();
        if (mc.player == null) return;
        if (key == null) {
            mc.player.sendOverlayMessage(Component.literal(text("Поиск сброшен", "Search cleared")));
        } else {
            int places = STORAGE.places(key), traders = STORAGE.traders(key);
            String where = places == 0 && traders == 0 ? text("нет в сохранённых хранилищах", "not in known storage")
                    : (places > 0 ? text("хранилищ: ", "storages: ") + places : "")
                    + (places > 0 && traders > 0 ? " · " : "")
                    + (traders > 0 ? text("жителей: ", "villagers: ") + traders : "");
            mc.player.sendOverlayMessage(Component.literal(Names.of(key) + " · " + where));
        }
    }

    private static void tick() {
        var mc = Minecraft.getInstance();
        while (OPEN.consumeClick()) if (mc.gui.screen() == null && mc.level != null) mc.gui.setScreen(new SearchScreen());
        while (CLEAR.consumeClick()) if (SETTINGS.target != null) setTarget(null);
        STORAGE.tick(mc);
    }
}
