package dev.grach.lumafind;

import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;

final class EnchantedBooks {
    private static final String PREFIX = "enchanted_book/";

    private EnchantedBooks() {}

    static String key(Identifier enchantment) {
        return PREFIX + enchantment;
    }

    static Identifier enchantmentId(String key) {
        return key.startsWith(PREFIX) ? Identifier.tryParse(key.substring(PREFIX.length())) : null;
    }

    static ItemEnchantments stored(ItemStack stack) {
        return stack.is(Items.ENCHANTED_BOOK)
                ? stack.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY)
                : ItemEnchantments.EMPTY;
    }

    static String name(Registry<Enchantment> registry, Identifier id) {
        var enchantment = registry.getValue(id);
        return enchantment == null ? id.toString() : enchantment.description().getString();
    }
}
