package dev.grach.lumafind;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Search categories ("wood", "food", ...): one entry that finds every matching item at once. */
final class Groups {
    static final String PREFIX = "group/";

    record Group(String id, String ru, String en, String words, Item icon, Predicate<ItemStack> test) {
        String key() { return PREFIX + id; }
    }

    private static Predicate<ItemStack> tags(List<TagKey<Item>> tags) {
        return stack -> {
            for (var tag : tags) if (stack.is(tag)) return true;
            return false;
        };
    }

    private static Predicate<ItemStack> ids(String... ids) {
        var set = Set.of(ids);
        return stack -> set.contains(path(stack));
    }

    private static Item item(String id) {
        return BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace(id));
    }

    private static String path(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
    }

    private static Predicate<ItemStack> suffix(String... endings) {
        return stack -> {
            String p = path(stack);
            for (var e : endings) if (p.endsWith(e)) return true;
            return false;
        };
    }

    static final List<Group> ALL = List.of(
            new Group("wood", "Древесина", "Wood", "дерево брёвна бревна доски палки wood logs planks", Items.OAK_LOG,
                    tags(List.of(ItemTags.LOGS, ItemTags.PLANKS, ItemTags.WOODEN_SLABS, ItemTags.WOODEN_STAIRS,
                            ItemTags.WOODEN_FENCES, ItemTags.BAMBOO_BLOCKS)).or(ids("stick", "bamboo"))),
            new Group("food", "Еда", "Food", "еда пища food", Items.BREAD,
                    stack -> stack.has(DataComponents.FOOD)),
            new Group("ores", "Руды", "Ores", "руда руды сырьё сырая ore ores raw", Items.IRON_ORE,
                    tags(List.of(ItemTags.COAL_ORES, ItemTags.IRON_ORES, ItemTags.COPPER_ORES, ItemTags.GOLD_ORES,
                            ItemTags.REDSTONE_ORES, ItemTags.LAPIS_ORES, ItemTags.DIAMOND_ORES, ItemTags.EMERALD_ORES))
                            .or(stack -> path(stack).startsWith("raw_")).or(suffix("_ore")).or(ids("ancient_debris"))),
            new Group("valuables", "Слитки и самоцветы", "Ingots and gems", "слитки самоцветы металлы алмазы ingots gems metals",
                    Items.IRON_INGOT, tags(List.of(ItemTags.METAL_NUGGETS, ItemTags.COALS)).or(suffix("_ingot"))
                    .or(ids("diamond", "emerald", "lapis_lazuli", "quartz", "amethyst_shard", "redstone", "netherite_scrap",
                            "iron_block", "gold_block", "copper_block", "diamond_block", "emerald_block", "lapis_block",
                            "redstone_block", "netherite_block", "coal_block", "raw_iron_block", "raw_gold_block", "raw_copper_block"))),
            new Group("stone", "Камень", "Stone", "камень булыжник stone cobblestone", Items.COBBLESTONE,
                    tags(List.of(ItemTags.STONE_CRAFTING_MATERIALS, ItemTags.STONE_TOOL_MATERIALS, ItemTags.STONE_BRICKS))
                    .or(ids("stone", "smooth_stone", "andesite", "diorite", "granite", "tuff", "calcite", "deepslate",
                            "cobbled_deepslate", "blackstone", "basalt", "netherrack", "end_stone", "sandstone", "red_sandstone",
                            "polished_andesite", "polished_diorite", "polished_granite", "polished_deepslate", "obsidian"))),
            new Group("earth", "Земля и песок", "Dirt and sand", "земля песок гравий глина dirt sand gravel clay", Items.DIRT,
                    tags(List.of(ItemTags.DIRT, ItemTags.SAND, ItemTags.MUD)).or(ids("gravel", "clay", "clay_ball", "soul_sand", "soul_soil"))),
            new Group("wool", "Шерсть и ковры", "Wool and carpets", "шерсть ковры wool carpets", item("white_wool"),
                    tags(List.of(ItemTags.WOOL, ItemTags.WOOL_CARPETS)).or(ids("string"))),
            new Group("glass", "Стекло", "Glass", "стекло glass", Items.GLASS,
                    stack -> path(stack).contains("glass") && !path(stack).equals("glass_bottle") && !path(stack).equals("spyglass")),
            new Group("plants", "Растения", "Plants", "растения саженцы семена листва цветы plants saplings seeds leaves flowers",
                    Items.OAK_SAPLING, tags(List.of(ItemTags.SAPLINGS, ItemTags.LEAVES, ItemTags.MUSHROOMS, ItemTags.VILLAGER_PLANTABLE_SEEDS))
                    .or(suffix("_seeds", "_tulip", "_orchid")).or(ids("sugar_cane", "cactus", "kelp", "vine", "dandelion", "poppy",
                            "allium", "azure_bluet", "oxeye_daisy", "cornflower", "lily_of_the_valley", "sunflower", "lilac",
                            "rose_bush", "peony", "lily_pad", "moss_block", "short_grass", "tall_grass", "fern", "nether_wart"))),
            new Group("tools", "Инструменты", "Tools", "инструменты кирки топоры лопаты мотыги tools pickaxe axe shovel hoe",
                    Items.IRON_PICKAXE, tags(List.of(ItemTags.PICKAXES, ItemTags.AXES, ItemTags.SHOVELS, ItemTags.HOES))
                    .or(ids("shears", "fishing_rod", "flint_and_steel", "brush", "spyglass", "compass", "clock", "lead"))),
            new Group("weapons", "Оружие", "Weapons", "оружие мечи луки стрелы weapons swords bows arrows", Items.IRON_SWORD,
                    tags(List.of(ItemTags.SWORDS, ItemTags.SPEARS, ItemTags.ARROWS)).or(ids("bow", "crossbow", "trident", "mace"))),
            new Group("armor", "Броня", "Armor", "броня шлем нагрудник поножи ботинки armor armour helmet", Items.IRON_CHESTPLATE,
                    tags(List.of(ItemTags.HEAD_ARMOR, ItemTags.CHEST_ARMOR, ItemTags.LEG_ARMOR, ItemTags.FOOT_ARMOR))
                    .or(ids("shield", "elytra", "turtle_helmet"))),
            new Group("potions", "Зелья", "Potions", "зелья зелье potions potion", Items.POTION,
                    ids("potion", "splash_potion", "lingering_potion", "tipped_arrow", "ominous_bottle")),
            new Group("books", "Книги", "Books", "книги books", Items.BOOK,
                    ids("book", "enchanted_book", "writable_book", "written_book", "knowledge_book")),
            new Group("dyes", "Красители", "Dyes", "красители краски dyes", item("red_dye"), tags(List.of(ItemTags.DYES))),
            new Group("redstone", "Редстоун", "Redstone", "редстоун механизмы redstone", Items.REDSTONE,
                    suffix("_button", "_pressure_plate", "rail").or(ids("redstone", "redstone_torch", "repeater", "comparator",
                            "piston", "sticky_piston", "observer", "hopper", "dropper", "dispenser", "lever", "daylight_detector",
                            "target", "tripwire_hook", "note_block", "redstone_lamp", "crafter", "redstone_block", "tnt", "slime_block",
                            "honey_block", "sculk_sensor", "calibrated_sculk_sensor", "lightning_rod"))),
            new Group("mob_drops", "Добыча с мобов", "Mob drops", "мобы добыча дроп mob drops loot", Items.BONE,
                    ids("rotten_flesh", "bone", "bone_meal", "string", "spider_eye", "gunpowder", "ender_pearl", "blaze_rod",
                            "blaze_powder", "slime_ball", "phantom_membrane", "leather", "feather", "ink_sac", "glow_ink_sac",
                            "ghast_tear", "magma_cream", "rabbit_hide", "rabbit_foot", "prismarine_shard", "prismarine_crystals",
                            "shulker_shell", "breeze_rod", "armadillo_scute", "turtle_scute", "nautilus_shell", "egg")),
            new Group("storage", "Хранилища", "Storage", "шалкеры сундуки мешки хранилища shulker chests bundles storage",
                    Items.SHULKER_BOX, tags(List.of(ItemTags.SHULKER_BOXES, ItemTags.BUNDLES)).or(ids("chest", "barrel", "trapped_chest", "ender_chest")))
    );

    private static final Map<String, Group> BY_KEY = new HashMap<>();
    static {
        for (var g : ALL) BY_KEY.put(g.key(), g);
    }

    private static final Map<String, Set<String>> members = new HashMap<>();
    private static Object membersFor;

    static boolean is(String key) { return key != null && key.startsWith(PREFIX); }

    static Group get(String key) { return BY_KEY.get(key); }

    static String name(String key) {
        var g = get(key);
        return g == null ? key : LumaFind.text(g.ru(), g.en());
    }

    /** Item ids that belong to the group. Rebuilt when the world (and so its tags) changes. */
    static Set<String> members(String key) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        Object world = mc.level == null ? null : mc.level.registryAccess();
        if (world != membersFor) {
            members.clear();
            membersFor = world;
        }
        return members.computeIfAbsent(key, k -> {
            var g = get(k);
            var out = new HashSet<String>();
            if (g == null) return out;
            for (var item : BuiltInRegistries.ITEM) {
                if (item == Items.AIR) continue;
                var stack = new ItemStack(item);
                try {
                    if (g.test().test(stack)) out.add(BuiltInRegistries.ITEM.getKey(item).toString());
                } catch (RuntimeException ignored) {
                    // tags not bound yet
                }
            }
            return out;
        });
    }
}
