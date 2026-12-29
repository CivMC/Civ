package net.civmc.zorweth.mechanics;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class ManufacturingMaterials {

    private ManufacturingMaterials() {
    }

    public static void registerCustomItems() {
        register("electrode", "Electrode", "nether_brick");
        register("lithium_ingot", "Lithium Ingot", "resin_brick");
        register("basic_frame", "Basic Frame", "iron_bars");
        register("advanced_frame", "Advanced Frame", "heavy_core");
        register("generator_chassis", "Generator Chassis", "blast_furnace");
        register("purified_aluminium", "Purified Aluminium", "iron_nautilus_armor");
        register("argon_gas_canister", "Argon Gas Canister", "glass_bottle");
    }

    private static void register(final @NotNull String key, final @NotNull String name, final @NotNull String model) {
        final ItemStack item = new ItemStack(Material.RECOVERY_COMPASS);
        item.setData(DataComponentTypes.ITEM_MODEL, NamespacedKey.minecraft(model));
        item.editMeta(meta -> {
            meta.itemName(Component.text(name, NamedTextColor.AQUA));
            meta.setEnchantmentGlintOverride(true);
        });
        CustomItem.registerCustomItem(key, item);
    }
}
