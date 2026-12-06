package dev.grach.lumafind;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Items that differ from the plain one by name, entity data, model and so on (invisible item frames, renamed tools,
 * player heads) get their own search entry. The exact stack is remembered so it can be named and drawn later.
 */
final class CustomItems {
    static final String PREFIX = "custom/";
    private static final Gson GSON = new Gson();
    private static final List<DataComponentType<?>> MARKERS = List.of(DataComponents.CUSTOM_NAME, DataComponents.ENTITY_DATA,
            DataComponents.CUSTOM_DATA, DataComponents.CUSTOM_MODEL_DATA, DataComponents.ITEM_MODEL, DataComponents.LORE,
            DataComponents.PROFILE);

    private static final Map<String, String> known = new LinkedHashMap<>();
    private static final Map<String, ItemStack> decoded = new HashMap<>();
    private static Path file;
    private static boolean loaded, dirty;
    static long revision;

    private CustomItems() {}

    static boolean is(String key) { return key.startsWith(PREFIX); }

    static Set<String> keys() {
        load();
        return known.keySet();
    }

    /** Search key of a custom stack, or null when the stack is an ordinary item. */
    static String key(ItemStack stack) {
        var added = stack.getComponentsPatch().split().added();
        boolean custom = false;
        for (var type : MARKERS) {
            if (added.has(type)) {
                custom = true;
                break;
            }
        }
        var mc = Minecraft.getInstance();
        if (!custom || mc.level == null) return null;
        var copy = stack.copyWithCount(1);
        copy.remove(DataComponents.DAMAGE);
        copy.remove(DataComponents.REPAIR_COST);
        JsonElement json = ItemStack.CODEC.encodeStart(mc.level.registryAccess().createSerializationContext(JsonOps.INSTANCE), copy)
                .result().orElse(null);
        if (json == null) return null;
        String text = json.toString();
        String key = PREFIX + digest(text);
        load();
        if (!text.equals(known.put(key, text))) {
            decoded.remove(key);
            dirty = true;
            revision++;
        }
        return key;
    }

    static ItemStack stack(String key) {
        load();
        var cached = decoded.get(key);
        if (cached != null) return cached;
        String text = known.get(key);
        var mc = Minecraft.getInstance();
        if (text == null || mc.level == null) return null;
        try {
            var stack = ItemStack.CODEC.parse(mc.level.registryAccess().createSerializationContext(JsonOps.INSTANCE),
                    JsonParser.parseString(text)).result().orElse(null);
            if (stack != null) decoded.put(key, stack);
            return stack;
        } catch (Exception e) {
            return null;
        }
    }

    static String name(String key) {
        var stack = stack(key);
        if (stack == null) return LumaFind.text("Особый предмет", "Custom item");
        String name = stack.getHoverName().getString();
        if (stack.getComponentsPatch().split().added().has(DataComponents.CUSTOM_NAME)) return name;
        String text = known.getOrDefault(key, "");
        if (text.contains("\"Invisible\":1") || text.contains("\"Invisible\":true"))
            return name + LumaFind.text(" (невидимая)", " (invisible)");
        return name + LumaFind.text(" (особый)", " (custom)");
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        file = LumaFind.DIR.resolve("custom-items.json");
        try {
            if (!Files.isRegularFile(file)) return;
            Map<String, String> data = GSON.fromJson(Files.readString(file), new TypeToken<LinkedHashMap<String, String>>() {}.getType());
            if (data != null) known.putAll(data);
        } catch (Exception e) {
            LumaFind.LOG.warn("Could not read LumaFind custom items", e);
        }
    }

    static void flush() {
        if (!dirty || file == null) return;
        if (LocalFiles.write(file, GSON.toJson(known))) dirty = false;
    }

    private static String digest(String text) {
        try {
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
