package dev.grach.lumafind;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class Names {
    private Names() {}

    static String of(String key) {
        var enchantment = EnchantedBooks.enchantmentId(key);
        if (enchantment != null) {
            var mc = Minecraft.getInstance();
            String name = mc.level == null ? enchantment.toString() : mc.level.registryAccess().lookup(Registries.ENCHANTMENT)
                    .map(registry -> EnchantedBooks.name(registry, enchantment)).orElse(enchantment.toString());
            return Items.ENCHANTED_BOOK.getDefaultInstance().getHoverName().getString() + ": " + name;
        }
        return icon(key).getHoverName().getString();
    }

    static ItemStack icon(String key) {
        if (EnchantedBooks.enchantmentId(key) != null) return new ItemStack(Items.ENCHANTED_BOOK);
        var id = Identifier.tryParse(key);
        if (id == null) return new ItemStack(Items.BARRIER);
        return BuiltInRegistries.ITEM.getOptional(id).map(ItemStack::new).orElseGet(() -> new ItemStack(Items.BARRIER));
    }
}
