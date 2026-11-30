package net.civmc.zorweth.mechanics;

import java.util.List;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public class Fuel {

    public static final double CRUDE_OIL_ITEM_MASS_KG = 0.5;

    public static void registerCustomItems() {
        createCrudeOil();
        createRocketFuel();
        createInfusedFuel();
        createAluminiumIngot();
    }

    public static ItemStack createCrudeOil() {
        ItemStack item = new ItemStack(Material.RECOVERY_COMPASS);
        item.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("minecraft", "charcoal"));
        ItemMeta meta = item.getItemMeta();
        meta.itemName(Component.text("Crude Oil", TextColor.color(64, 52, 40)));
        meta.lore(List.of(Component.text("It smells pretty noxious.", NamedTextColor.WHITE),
            Component.text("Can be refined to rocket fuel.", NamedTextColor.WHITE)));
        meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        CustomItem.registerCustomItem("crude_oil", item);

        return item;
    }

    public static ItemStack createRocketFuel() {
        ItemStack item = new ItemStack(Material.RECOVERY_COMPASS);
        item.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("minecraft", "resin_brick"));
        ItemMeta meta = item.getItemMeta();
        meta.itemName(Component.text("Rocket Fuel", TextColor.color(162, 113, 52)));
        meta.lore(List.of(Component.text("Used to refuel rockets.", NamedTextColor.WHITE),
            Component.text("Each item represents 4 kg of fuel.", NamedTextColor.WHITE)));
        meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        CustomItem.registerCustomItem("rocket_fuel", item);

        return item;
    }

    public static @NotNull ItemStack createInfusedFuel() {
        final ItemStack item = new ItemStack(Material.RECOVERY_COMPASS);
        item.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("minecraft", "prismarine_crystals"));
        item.editMeta(meta -> {
            meta.itemName(Component.text("Infused Fuel", NamedTextColor.AQUA));
            meta.lore(List.of(Component.text("Used to fuel refined fuel generators.", NamedTextColor.WHITE)));
            meta.setEnchantmentGlintOverride(true);
        });
        CustomItem.registerCustomItem("infused_fuel", item);
        return item;
    }

    public static boolean isInfusedFuel(final @Nullable ItemStack item) {
        return CustomItem.isCustomItem(item, "infused_fuel");
    }

    public static ItemStack createAluminiumIngot() {
        ItemStack item = new ItemStack(Material.RECOVERY_COMPASS);
        item.setData(DataComponentTypes.ITEM_MODEL, new NamespacedKey("minecraft", "iron_ingot"));
        ItemMeta meta = item.getItemMeta();
        meta.itemName(Component.text("Aluminium Ingot", TextColor.color(211, 131, 59)));
        meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        CustomItem.registerCustomItem("aluminium_ingot", item);

        return item;
    }

    public static boolean isRocketFuel(final ItemStack item) {
        return CustomItem.isCustomItem(item, "rocket_fuel");
    }

    public static boolean isCrudeOil(final ItemStack item) {
        return CustomItem.isCustomItem(item, "crude_oil");
    }
}
