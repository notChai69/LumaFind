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
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.entity.npc.villager.Villager;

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
    private static final int VERIFY_RANGE = 24, VERIFY_DELAY = 60, TRADER_GONE_DELAY = 20 * 60;
    static final String TRADER = "villager";

    static boolean trader(Chest chest) { return TRADER.equals(chest.block()); }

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
    private final Map<String, Integer> traderTotals = new HashMap<>();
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

    int count(String item) {
        if (!Groups.is(item)) return totals.getOrDefault(item, 0);
        int sum = 0;
        for (var id : Groups.members(item)) sum += totals.getOrDefault(id, 0);
        return sum;
    }

    /** Does the storage hold the item (or, for a category, anything in it)? */
    static boolean has(Chest chest, String key) {
        if (!Groups.is(key)) return chest.counts().containsKey(key);
        var members = Groups.members(key);
        for (var id : chest.counts().keySet()) if (members.contains(id)) return true;
        return false;
    }

    static int amount(Chest chest, String key) {
        if (!Groups.is(key)) return chest.counts().getOrDefault(key, 0);
        var members = Groups.members(key);
        int sum = 0;
        for (var e : chest.counts().entrySet()) if (members.contains(e.getKey())) sum += e.getValue();
        return sum;
    }

    /** Number of known storages that hold the item. */
    int places(String item) {
        int n = 0;
        for (var chest : chests.values()) if (!trader(chest) && has(chest, item)) n++;
        return n;
    }

    /** Number of known villagers that sell the item. */
    int traders(String item) {
        if (!Groups.is(item)) return traderTotals.getOrDefault(item, 0);
        int n = 0;
        for (var chest : chests.values()) if (trader(chest) && has(chest, item)) n++;
        return n;
    }

    /** Every known storage in a dimension that holds the item. */
    List<Chest> holding(String dimension, String item) {
        var result = new ArrayList<Chest>();
        for (var chest : chests.values()) {
            if (chest.dimension().equals(dimension) && has(chest, item)) result.add(chest);
        }
        return result;
    }

    Map<String, Integer> totals() { return totals; }

    int size() { return chests.size(); }

    void forgetAll() {
        chests.clear();
        blocksByChunk.clear();
        totals.clear();
        traderTotals.clear();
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
        if (mc.level == null || !(entity instanceof ContainerEntity || entity instanceof AbstractHorse || entity instanceof Villager)) {
            candidate = null;
            return;
        }
        // Villagers (never wandering traders) remember where they were last seen, so they show up from afar too.
        candidate = entity instanceof Villager
                ? new Address(dimension(mc), entity.blockPosition().immutable(), TRADER, entity.getStringUUID())
                : new Address(dimension(mc), null, null, entity.getStringUUID());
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
            traderTotals.clear();
            file = key == null ? null : LumaFind.DIR.resolve("storage").resolve(digest(key) + ".json");
            read();
        }
        if (screen != null && mc.gui.screen() == screen) snapshot(mc, false);
        if (mc.level != null && mc.player != null && tick % 20 == 0) {
            verify(mc);
            followVillagers(mc);
        }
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
        suspects.keySet().removeIf(key -> !key.startsWith("trader:") && !seen.contains(key));
    }

    /**
     * Keep villagers' last known positions fresh. A villager is forgotten only when it is seen dying, or when its spot
     * has been close, loaded and empty for a whole minute in a row (entities can arrive late or be hidden by the server).
     */
    private void followVillagers(Minecraft mc) {
        String dim = dimension(mc);
        var present = new java.util.HashSet<String>();
        var gone = new java.util.ArrayList<String>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof Villager villager)) continue;
            String key = dim + "|" + entity.getStringUUID();
            Chest chest = chests.get(key);
            if (chest == null) continue;
            if (villager.isDeadOrDying()) {
                gone.add(key);
                continue;
            }
            present.add(key);
            if (chest.position() == null) continue;
            BlockPos now = entity.blockPosition();
            if (BlockPos.of(chest.position()).distSqr(now) > 9) {
                replace(key, new Chest(chest.dimension(), now.asLong(), chest.block(), chest.entity(), chest.counts(), chest.seen()));
            }
        }
        var checked = new java.util.HashSet<String>();
        for (var entry : chests.entrySet()) {
            Chest chest = entry.getValue();
            if (!trader(chest) || !chest.dimension().equals(dim) || present.contains(entry.getKey()) || chest.position() == null) continue;
            BlockPos pos = BlockPos.of(chest.position());
            if (pos.distToCenterSqr(mc.player.position()) > 12 * 12 || !mc.level.hasChunkAt(pos)) continue;
            String key = "trader:" + entry.getKey();
            checked.add(key);
            long first = suspects.computeIfAbsent(key, k -> tick);
            if (tick - first >= TRADER_GONE_DELAY) {
                suspects.remove(key);
                gone.add(entry.getKey());
            }
        }
        for (var key : gone) replace(key, null);
        // A suspicion only counts while it is being watched without a break; walking away resets it.
        suspects.keySet().removeIf(key -> key.startsWith("trader:") && !checked.contains(key));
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
        if (menu instanceof MerchantMenu merchant) {
            trades(merchant);
            return;
        }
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

    /** What a villager sells. Offers arrive a moment after the screen opens, so this runs every tick it is open. */
    private void trades(MerchantMenu menu) {
        if (!TRADER.equals(active.block)) return;
        Map<String, Integer> counts = new HashMap<>();
        for (var offer : menu.getOffers()) count(counts, offer.getResult(), 1, 0);
        if (counts.isEmpty()) return;
        String key = active.key();
        Chest old = chests.get(key);
        if (old != null && old.counts().equals(counts)) return;
        long position = old != null && old.position() != null ? old.position() : active.position.asLong();
        replace(key, new Chest(active.dimension, position, TRADER, active.entity, counts, System.currentTimeMillis()));
    }

    private static void count(Map<String, Integer> counts, net.minecraft.world.item.ItemStack stack, int times, int depth) {
        if (stack.isEmpty()) return;
        int amount = stack.getCount() * times;
        counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), amount, Integer::sum);
        String custom = CustomItems.key(stack);
        if (custom != null) counts.merge(custom, amount, Integer::sum);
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
            if (old.position() != null && old.entity() == null) {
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
        if (chest.position() != null && chest.entity() == null) {
            blocksByChunk.computeIfAbsent(ChunkAddress.of(chest), ignored -> new HashMap<>()).put(key, chest);
        }
    }

    private void updateTotals(Chest row, int delta) {
        if (trader(row)) {
            row.counts.forEach((id, amount) -> traderTotals.compute(id, (key, old) -> {
                int count = (old == null ? 0 : old) + delta;
                return count <= 0 ? null : count;
            }));
            return;
        }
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
        CustomItems.flush();
        savePending();
        unsaved.entrySet().removeIf(entry -> LocalFiles.write(entry.getKey(), entry.getValue()));
    }
}
