package net.civmc.zorweth.mechanics;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.components.ToolComponent;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;
import java.util.List;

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
        registerLithiumPickaxe();
    }

    private static void registerLithiumPickaxe() {
        final ItemStack pickaxe = new ItemStack(Material.GOLDEN_PICKAXE);
        final Damageable meta = (Damageable) pickaxe.getItemMeta();
        meta.itemName(Component.text("Lithium-Tipped Pickaxe", NamedTextColor.AQUA));
        meta.lore(List.of(
            Component.text("Breaks obsidian faster,", NamedTextColor.WHITE),
            Component.text("and otherwise equivalent to diamond", NamedTextColor.WHITE)));
        meta.setMaxDamage(600);

        final ToolComponent tool = meta.getTool();
        tool.setDamagePerBlock(1);
        // Obsidian has hardness 50: ceil(50 * 30 / s) = 36 ticks.
        tool.addRule(Material.OBSIDIAN, 42.0F, null);
        tool.addRule(Material.CRYING_OBSIDIAN, 42.0F, null);
        tool.addRule(Tag.INCORRECT_FOR_DIAMOND_TOOL, null, false);
        tool.addRule(Tag.MINEABLE_PICKAXE, 8.0F, true);
        meta.setTool(tool);
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(new NamespacedKey("heliodor", "no_combine"), PersistentDataType.BOOLEAN, true);
        pickaxe.setItemMeta(meta);
        CustomItem.registerCustomItem("lithium_pickaxe", pickaxe);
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
