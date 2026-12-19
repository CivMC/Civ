package net.civmc.heliodor;

import com.destroystokyo.paper.event.inventory.PrepareResultEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

public class AnvilRepairListener implements Listener {

    private static final NamespacedKey NO_COMBINE = new NamespacedKey(JavaPlugin.getPlugin(HeliodorPlugin.class), "no_combine");
    private static final NamespacedKey REPAIR_RECIPE = NamespacedKey.minecraft("repair_item");

    @EventHandler
    public void on(PrepareResultEvent event) {
        if (!(event.getInventory() instanceof AnvilInventory inventory)) {
            return;
        }

        ItemStack firstItem = inventory.getFirstItem();
        ItemStack secondItem = inventory.getSecondItem();
        if (firstItem != null && firstItem.getPersistentDataContainer().has(NO_COMBINE)) {
            if (secondItem != null && !secondItem.isEmpty()) {
                event.setResult(null);
            }
        } else if (secondItem != null && secondItem.getPersistentDataContainer().has(NO_COMBINE)) {
            event.setResult(null);
        }
    }

    @EventHandler
    public void on(PrepareItemEnchantEvent event) {
        ItemStack item = event.getItem();
        if (item.getPersistentDataContainer().has(NO_COMBINE)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPrepareCraftRepair(final @NotNull PrepareItemCraftEvent event) {
        if (event.isRepair() && hasNoCombineItem(event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterRepair(final @NotNull CrafterCraftEvent event) {
        if (REPAIR_RECIPE.equals(event.getRecipe().getKey())
            && event.getBlock().getState(false) instanceof Crafter crafter
            && hasNoCombineItem(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    private static boolean hasNoCombineItem(final @NotNull ItemStack[] items) {
        for (final ItemStack item : items) {
            if (item != null && !item.isEmpty() && item.getPersistentDataContainer().has(NO_COMBINE)) {
                return true;
            }
        }
        return false;
    }

    public static void setNoCombine(ItemMeta meta) {
        meta.getPersistentDataContainer().set(NO_COMBINE, PersistentDataType.BOOLEAN, true);
    }
}
