package net.civmc.zorweth.mechanics;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.ToolComponent;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;
import java.util.List;

public final class LithiumPickaxe implements Listener {

    private static final String KEY = "lithium_pickaxe";

    public static void registerCustomItem() {
        final ItemStack pickaxe = new ItemStack(Material.GOLDEN_PICKAXE);
        final Damageable meta = (Damageable) pickaxe.getItemMeta();
        meta.itemName(Component.text("Lithium-Tipped Pickaxe", NamedTextColor.AQUA));
        meta.lore(List.of(
            Component.text("Breaks obsidian faster,", NamedTextColor.WHITE),
            Component.text("and otherwise equivalent to diamond", NamedTextColor.WHITE)));
        meta.setMaxDamage(600);
        configureMining(meta);
        meta.getPersistentDataContainer().set(new NamespacedKey("heliodor", "no_combine"), PersistentDataType.BOOLEAN, true);
        pickaxe.setItemMeta(meta);
        CustomItem.registerCustomItem(KEY, pickaxe);
    }

    private static void configureMining(final @NotNull ItemMeta meta) {
        meta.addEnchant(Enchantment.EFFICIENCY, 5, false);
        final ToolComponent tool = meta.getTool();
        tool.setRules(List.of());
        tool.setDamagePerBlock(1);
        tool.addRule(Material.OBSIDIAN, 16.0F, null);
        tool.addRule(Material.CRYING_OBSIDIAN, 16.0F, null);
        tool.addRule(Tag.INCORRECT_FOR_DIAMOND_TOOL, null, false);
        tool.addRule(Tag.MINEABLE_PICKAXE, 8.0F, true);
        meta.setTool(tool);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(final @NotNull BlockBreakEvent event) {
        final ItemStack item = event.getPlayer().getInventory().getItemInMainHand();
        if (item.getType() != Material.GOLDEN_PICKAXE || !item.hasData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE)
            || !CustomItem.isCustomItem(item, KEY)) {
            return;
        }
        item.editMeta(meta -> {
            configureMining(meta);
            meta.setEnchantmentGlintOverride(null);
        });
    }
}
