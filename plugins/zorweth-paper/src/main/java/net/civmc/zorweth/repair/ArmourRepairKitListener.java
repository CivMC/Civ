package net.civmc.zorweth.repair;

import java.util.Arrays;
import java.util.Objects;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class ArmourRepairKitListener implements Listener {

    private static final int[] REPAIR_AMOUNTS = {100, 75, 50, 25};

    private final NamespacedKey recipeKey;
    private final NamespacedKey repairKitUsesKey;

    public ArmourRepairKitListener(final Plugin plugin) {
        Objects.requireNonNull(plugin);
        this.recipeKey = new NamespacedKey(plugin, "apply_armour_repair_kit");
        this.repairKitUsesKey = new NamespacedKey(plugin, "armour_repair_kit_uses");
    }

    public void registerRecipe(final @NotNull Plugin plugin) {
        final ItemStack kit = Objects.requireNonNull(CustomItem.getCustomItem(ArmourRepairKit.ARMOUR_REPAIR_KIT));
        // A registered recipe makes Paper consume the ingredients. The preview supplies the actual result.
        final ShapelessRecipe recipe = new ShapelessRecipe(this.recipeKey, ItemStack.of(Material.RECOVERY_COMPASS))
            .addIngredient(new RecipeChoice.ExactChoice(kit))
            .addIngredient(new RecipeChoice.MaterialChoice(Arrays.stream(Material.values())
                .filter(material -> !material.isLegacy() && material.isItem()
                    && material.getMaxDurability() > 0 && isArmour(material))
                .toList()));
        if (!plugin.getServer().addRecipe(recipe)) {
            throw new IllegalStateException("Could not register recipe " + this.recipeKey);
        }
    }

    public void unregisterRecipe(final @NotNull Plugin plugin) {
        plugin.getServer().removeRecipe(this.recipeKey);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onPrepareItemCraft(final PrepareItemCraftEvent event) {
        final CraftingInventory inventory = event.getInventory();
        ItemStack armour = null;
        int repairKits = 0;
        int otherItems = 0;

        for (final ItemStack item : inventory.getMatrix()) {
            if (item == null || item.isEmpty()) {
                continue;
            }
            if (CustomItem.isCustomItem(item, ArmourRepairKit.ARMOUR_REPAIR_KIT)) {
                repairKits++;
            } else {
                otherItems++;
                armour = item;
            }
        }

        if (repairKits == 0) {
            return;
        }
        if (repairKits != 1 || otherItems != 1 || !isRepairableArmour(armour)
            || !(event.getRecipe() instanceof final Keyed recipe) || !this.recipeKey.equals(recipe.getKey())) {
            inventory.setResult(null);
            return;
        }

        final ItemStack result = inventory.getResult();
        if (result != null && !result.isEmpty()) {
            inventory.setResult(repair(armour));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterCraft(final @NotNull CrafterCraftEvent event) {
        if (this.recipeKey.equals(event.getRecipe().getKey())) {
            event.setCancelled(true);
        }
    }

    private ItemStack repair(final ItemStack armour) {
        final ItemStack result = armour.clone();
        result.editMeta(Damageable.class, meta -> {
            final PersistentDataContainer container = meta.getPersistentDataContainer();
            final int uses = container.getOrDefault(this.repairKitUsesKey, PersistentDataType.INTEGER, 0);
            final int repairAmount = REPAIR_AMOUNTS[uses];
            meta.setDamage(Math.max(0, meta.getDamage() - repairAmount));
            container.set(this.repairKitUsesKey, PersistentDataType.INTEGER, uses + 1);
        });
        return result;
    }

    private boolean isRepairableArmour(final ItemStack item) {
        if (item.getAmount() != 1 || item.getType().getMaxDurability() <= 0 || !isArmour(item.getType())) {
            return false;
        }
        final ItemMeta meta = item.getItemMeta();
        if (!(meta instanceof final Damageable damageable) || damageable.getDamage() <= 0) {
            return false;
        }
        final PersistentDataContainer container = meta.getPersistentDataContainer();
        return container.getOrDefault(this.repairKitUsesKey, PersistentDataType.INTEGER, 0) < REPAIR_AMOUNTS.length;
    }

    private static boolean isArmour(final Material material) {
        return material.name().endsWith("_HELMET")
            || material.name().endsWith("_CHESTPLATE")
            || material.name().endsWith("_LEGGINGS")
            || material.name().endsWith("_BOOTS");
    }
}
