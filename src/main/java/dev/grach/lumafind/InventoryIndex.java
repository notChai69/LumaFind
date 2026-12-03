package dev.grach.lumafind;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.inventory.AbstractContainerMenu;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class InventoryIndex {
    private static final Gson GSON = new Gson();
    private static final int OPEN_WINDOW = 100; // ticks between the click and the menu (laggy servers)
    private static final int VERIFY_RANGE = 24, VERIFY_DELAY = 60;

    record Address(String dimension, BlockPos position, String block, String entity) {
        String key() {
            return dimension + "|" + (entity != null ? entity : Long.toString(position.asLong()));
        }
    }

    record Chest(String dimension, Long position, String block, String entity, Map<String, Integer> counts, long seen) {}

    private record ChunkAddress(String dimension, long position) {
        static ChunkAddress of(Chest chest) {
            var pos = BlockPos.of(chest.position());
            return new ChunkAddress(chest.dimension(), ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
        }
    }

    private final Map<String, Chest> chests = new LinkedHashMap<>();
    private final Map<ChunkAddress, Map<String, Chest>> blocksByChunk = new HashMap<>();
    private final Map<Path, String> unsaved = new HashMap<>();
    private final Map<String, Integer> totals = new HashMap<>();
    private final Map<String, Long> suspects = new HashMap<>();
    private String world;
    private Path file;
    private Address candidate, active;
    private AbstractContainerScreen<?> screen;
    private long lastClick, tick, revision;
    private int lastState;
    private boolean synchronizedContents, dirty;

    long revision() { return revision; }

    List<Chest> nearby(String dimension, double x, double z, int range) {
        if (blocksByChunk.isEmpty()) return List.of();
        var result = new ArrayList<Chest>();
        int minX = (int) Math.floor(x - range) >> 4, maxX = (int) Math.floor(x + range) >> 4;
        int minZ = (int) Math.floor(z - range) >> 4, maxZ = (int) Math.floor(z + range) >> 4;
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cz = minZ; cz <= maxZ; cz++) {
                var bucket = blocksByChunk.get(new ChunkAddress(dimension, ChunkPos.pack(cx, cz)));
                if (bucket != null) result.addAll(bucket.values());
            }
        }
        return result;
    }

    int count(String item) { return totals.getOrDefault(item, 0); }

    /** Number of known storages that hold the item. */
    int places(String item) {
        int n = 0;
        for (var chest : chests.values()) if (chest.counts().containsKey(item)) n++;
        return n;
    }

    /** Every known storage in a dimension that holds the item. */
    List<Chest> holding(String dimension, String item) {
        var result = new ArrayList<Chest>();
        for (var chest : chests.values()) {
            if (chest.dimension().equals(dimension) && chest.counts().containsKey(item)) result.add(chest);
        }
        return result;
    }

    Map<String, Integer> totals() { return totals; }

    int size() { return chests.size(); }

    void forgetAll() {
        chests.clear();
        blocksByChunk.clear();
        totals.clear();
        suspects.clear();
        dirty = true;
        revision++;
        flush();
    }
    Chest moving(String dim, Entity entity) { return chests.get(dim + "|" + entity.getStringUUID()); }

    static String dimension(Minecraft mc) {
        return mc.level.dimension().identifier().toString();
    }

    void interact(Minecraft mc, BlockPos pos) {
        if (mc.level == null || mc.level.getBlockEntity(pos) == null) {
            candidate = null;
            return;
        }
        var state = mc.level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) == ChestType.RIGHT) {
            BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
            if (mc.level.hasChunkAt(other) && mc.level.getBlockState(other).is(state.getBlock())) pos = other;
        }
        candidate = new Address(dimension(mc), pos.immutable(), BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), null);
        lastClick = tick;
    }

    void interact(Minecraft mc, Entity entity) {
        if (mc.level == null || !(entity instanceof ContainerEntity || entity instanceof AbstractHorse)) {
            candidate = null;
            return;
        }
        candidate = new Address(dimension(mc), null, null, entity.getStringUUID());
        lastClick = tick;
    }

    void open(Minecraft mc, Screen next) {
        if (next == screen) return;
        if (screen != null) close(mc, screen);
        if (!(next instanceof AbstractContainerScreen<?> container) || next instanceof InventoryScreen
                || next instanceof CreativeModeInventoryScreen || mc.level == null || candidate == null
                || tick - lastClick > OPEN_WINDOW || !candidate.dimension().equals(dimension(mc))) return;
        active = candidate;
        candidate = null;
        screen = container;
        lastState = -1;
        synchronizedContents = false;
    }

    void close(Minecraft mc, Screen old) {
        if (old != screen || screen == null) return;
        snapshot(mc, true);
        active = null;
        screen = null;
        flush();
    }

    void tick(Minecraft mc) {
        ++tick;
        String key = worldKey(mc);
        if (!Objects.equals(world, key)) {
            flush();
            suspects.clear();
            revision++;
            world = key;
            active = candidate = null;
            screen = null;
            chests.clear();
            blocksByChunk.clear();
            totals.clear();
            file = key == null ? null : LumaFind.DIR.resolve("storage").resolve(digest(key) + ".json");
            read();
        }
        if (screen != null && mc.gui.screen() == screen) snapshot(mc, false);
        if (mc.level != null && mc.player != null && tick % 20 == 0) verify(mc);
        if (tick % 40 == 0) flush();
    }

    /**
     * Forget storages that were really broken or replaced. Only close to the player (so anti-xray or partially
     * received chunks cannot wipe notes) and only after the mismatch has lasted a few seconds.
     */
    private void verify(Minecraft mc) {
        String dim = dimension(mc);
        var seen = new java.util.HashSet<String>();
        for (var chest : nearby(dim, mc.player.getX(), mc.player.getZ(), VERIFY_RANGE)) {
            BlockPos pos = BlockPos.of(chest.position());
            if (pos.distToCenterSqr(mc.player.position()) > VERIFY_RANGE * VERIFY_RANGE || !mc.level.hasChunkAt(pos)) continue;
            String key = new Address(chest.dimension(), pos, chest.block(), null).key();
            if (sameBlock(mc, chest, pos)) continue;
            seen.add(key);
            long first = suspects.computeIfAbsent(key, k -> tick);
            if (tick - first >= VERIFY_DELAY) {
                suspects.remove(key);
                replace(key, null);
            }
        }
        suspects.keySet().retainAll(seen);
    }

    static boolean sameBlock(Minecraft mc, Chest chest, BlockPos pos) {
        return BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(pos).getBlock()).toString().equals(chest.block);
    }

    static boolean matches(Minecraft mc, Chest chest, BlockPos pos) {
        return mc.level.getBlockEntity(pos) != null
                && BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(pos).getBlock()).toString().equals(chest.block);
    }

    private void snapshot(Minecraft mc, boolean closing) {
        if (active == null || screen == null || mc.player == null || mc.level == null
                || !active.dimension.equals(dimension(mc)) || file == null) return;
        AbstractContainerMenu menu = screen.getMenu();
        int state = menu.getStateId();
        if (!synchronizedContents && state == 0) return; // leave existing notes intact until the first server contents packet
        if (!closing && state == lastState) return;
        synchronizedContents = true;
        lastState = state;
        Map<String, Integer> counts = new HashMap<>();
        for (var slot : menu.slots) {
            if (slot.container == mc.player.getInventory()) continue;
            var stack = slot.getItem();
            if (stack.isEmpty()) continue;
            count(counts, stack, 1, 0);
        }
        String key = active.key();
        Chest old = chests.get(key);
        if (old == null ? counts.isEmpty() : old.counts().equals(counts)) return;
        var next = counts.isEmpty() ? null : new Chest(active.dimension,
                active.position == null ? null : active.position.asLong(), active.block, active.entity,
                counts, System.currentTimeMillis());
        replace(key, next);
    }

    private static void count(Map<String, Integer> counts, net.minecraft.world.item.ItemStack stack, int times, int depth) {
        if (stack.isEmpty()) return;
        int amount = stack.getCount() * times;
        counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), amount, Integer::sum);
        for (var enchantment : EnchantedBooks.stored(stack).keySet()) {
            enchantment.unwrapKey().ifPresent(key -> counts.merge(EnchantedBooks.key(key.identifier()), amount, Integer::sum));
        }
        if (depth >= 2) return;
        var contents = stack.get(net.minecraft.core.component.DataComponents.CONTAINER);
        if (contents != null) for (var inner : contents.nonEmptyItems()) count(counts, inner.create(), amount, depth + 1);
        var bundle = stack.get(net.minecraft.core.component.DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) for (var inner : bundle.items()) count(counts, inner.create(), amount, depth + 1);
    }

    private void replace(String key, Chest next) {
        Chest old = chests.remove(key);
        if (old != null) {
            updateTotals(old, -1);
            if (old.position() != null) {
                var chunk = ChunkAddress.of(old);
                var bucket = blocksByChunk.get(chunk);
                bucket.remove(key);
                if (bucket.isEmpty()) blocksByChunk.remove(chunk);
            }
        }
        if (next != null) add(key, next);
        dirty = true;
        revision++;
    }

    private void add(String key, Chest chest) {
        chests.put(key, chest);
        updateTotals(chest, 1);
        if (chest.position() != null) {
            blocksByChunk.computeIfAbsent(ChunkAddress.of(chest), ignored -> new HashMap<>()).put(key, chest);
        }
    }

    private void updateTotals(Chest row, int delta) {
        row.counts.forEach((id, amount) -> totals.compute(id, (key, old) -> {
            int count = (old == null ? 0 : old) + delta * amount;
            return count <= 0 ? null : count;
        }));
    }

    private static String worldKey(Minecraft mc) {
        if (mc.level == null) return null;
        if (mc.getSingleplayerServer() != null) return "local:" + mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        if (mc.getCurrentServer() != null) return "server:" + mc.getCurrentServer().ip.strip().toLowerCase(java.util.Locale.ROOT);
        return null;
    }

    private static String digest(String key) {
        try {
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 12);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void read() {
        if (file == null) return;
        try {
            String contents = unsaved.get(file);
            if (contents == null) {
                if (!Files.isRegularFile(file)) return;
                contents = Files.readString(file);
            }
            Map<String, Chest> loaded = GSON.fromJson(contents, new TypeToken<LinkedHashMap<String, Chest>>() {}.getType());
            if (loaded == null) return;
            loaded.forEach((key, chest) -> {
                if (chest != null && chest.counts() != null && !chest.counts().isEmpty()) add(key, chest);
            });
        } catch (Exception e) {
            LumaFind.LOG.warn("Could not read LumaFind storage index", e);
        }
    }

    private void savePending() {
        if (dirty && file != null) {
            unsaved.put(file, GSON.toJson(chests));
            dirty = false;
        }
    }

    void flush() {
        savePending();
        unsaved.entrySet().removeIf(entry -> LocalFiles.write(entry.getKey(), entry.getValue()));
    }
}
