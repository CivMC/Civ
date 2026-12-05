package com.programmerdan.minecraft.simpleadminhacks.hacks.basic;

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import com.programmerdan.minecraft.simpleadminhacks.SimpleAdminHacks;
import com.programmerdan.minecraft.simpleadminhacks.framework.BasicHack;
import com.programmerdan.minecraft.simpleadminhacks.framework.BasicHackConfig;
import com.programmerdan.minecraft.simpleadminhacks.framework.autoload.AutoLoad;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Crafter;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import vg.civcraft.mc.civmodcore.inventory.items.MetaUtils;

public class ArmourBound extends BasicHack {

    private static final NamespacedKey ARMOUR_REPAIR_KIT_RECIPE = new NamespacedKey("zorweth", "apply_armour_repair_kit");

    private SimpleAdminHacks plugin;
    private NamespacedKey key;
    private NamespacedKey noBindKey;
    @AutoLoad
    private List<String> whitelist;

    public ArmourBound(SimpleAdminHacks plugin, BasicHackConfig config) {
        super(plugin, config);
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "SAH_ArmourBound");
        this.noBindKey = new NamespacedKey(plugin, "no_bind");
    }

    @EventHandler
    public void onArmourEquip(PlayerArmorChangeEvent event) {
        Player player = event.getPlayer();
        ItemStack newItem = event.getNewItem();
        if (newItem == null) {
            return;
        }
        if (newItem.getType() == Material.AIR) {
            return;
        }
        EquipmentSlot realSlot = getRealSlot(event.getSlotType());
        if (realSlot == null) {
            return;
        }
        //From here, we take over from the copy, get the actual itemstack ourselves
        newItem = player.getInventory().getItem(realSlot);
        if (!whitelist.contains(newItem.getType().toString()) || newItem.getPersistentDataContainer().has(noBindKey)) {
            return;
        }
        ItemMeta meta = newItem.getItemMeta();
        PersistentDataContainer itemContainer = meta.getPersistentDataContainer();
        if (itemContainer.get(this.key, PersistentDataType.STRING) == null) {
            itemContainer.set(this.key, PersistentDataType.STRING, player.getUniqueId().toString());
            Component boundComponent = Component.text("This armor is bound to: ").decoration(TextDecoration.ITALIC, false).color(NamedTextColor.WHITE).append(Component.text(player.getName()).color(NamedTextColor.GOLD));
            MetaUtils.addComponentLore(meta, boundComponent);
            newItem.setItemMeta(meta);
            return;
        }
        UUID boundUUID = UUID.fromString(itemContainer.get(this.key, PersistentDataType.STRING));
        if (!boundUUID.equals(player.getUniqueId()) && !player.hasMetadata("NPC")) {
            player.closeInventory();
            ItemStack toDrop = newItem.clone();
            newItem.setAmount(0);
            player.getWorld().dropItemNaturally(player.getLocation(), toDrop);
            player.sendMessage(Component.text("This armor is not bound to you!").color(NamedTextColor.RED));
        }
    }

    @EventHandler
    public void onItemCraft(PrepareItemCraftEvent event) {
        if (event.getRecipe() == null) {
            return;
        }
        // This recipe repairs a copy of the original armour, preserving its binding.
        if (event.getRecipe() instanceof final Keyed recipe && ARMOUR_REPAIR_KIT_RECIPE.equals(recipe.getKey())) {
            return;
        }
        CraftingInventory inventory = event.getInventory();
        if (hasBoundArmour(inventory.getMatrix())) {
            inventory.setResult(null);
            for (HumanEntity viewer : inventory.getViewers()) {
                if (viewer instanceof final Player playerViewer) {
                    playerViewer.updateInventory();
                }
            }
        }
    }

    private boolean hasBoundArmour(ItemStack[] matrix) {
        ItemStack boundItem = null;
        PersistentDataContainer container;
        ItemMeta meta;
        for (ItemStack item : matrix) {
            if (item == null) {
                continue;
            }
            if (!whitelist.contains(item.getType().toString()) || item.getPersistentDataContainer().has(noBindKey)) {
                continue;
            }
            meta = item.getItemMeta();
            if (meta == null) {
                continue;
            }
            container = meta.getPersistentDataContainer();
            if (!container.has(this.key, PersistentDataType.STRING)) {
                continue;
            }
            boundItem = item;
            break;
        }
        return boundItem != null;
    }

    @EventHandler
    public void onItemCraft(CrafterCraftEvent event) {
        if (hasBoundArmour(((Crafter) event.getBlock().getState(false)).getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onAnvilRepair(PrepareAnvilEvent event) {
        AnvilInventory inventory = event.getInventory();
        ItemStack first = inventory.getFirstItem();
        if (first == null || first.getType() == Material.AIR) {
            return;
        }
        ItemStack second = inventory.getSecondItem();
        ItemStack result = event.getResult();
        if (second == null || second.getType() == Material.AIR) {
            return;
        }
        if (result == null || result.getType() == Material.AIR) {
            return;
        }
        if (!first.hasItemMeta()) {
            return;
        }
        if (!second.hasItemMeta()) {
            return;
        }
        PersistentDataContainer firstContainer = first.getItemMeta().getPersistentDataContainer();
        PersistentDataContainer secondContainer = second.getItemMeta().getPersistentDataContainer();
        if (!firstContainer.has(this.key, PersistentDataType.STRING)) {
            if (secondContainer.has(this.key, PersistentDataType.STRING)) {
                result.setItemMeta(second.getItemMeta());
                result.editMeta(meta -> {
                    if (meta instanceof Damageable damageable) {
                        damageable.setDamage(((Damageable) event.getResult().getItemMeta()).getDamage());
                    }
                });
                event.setResult(result);
            }
            return;
        }
        UUID firstUUID = UUID.fromString(firstContainer.get(this.key, PersistentDataType.STRING));
        if (!secondContainer.has(this.key, PersistentDataType.STRING)) {
            return;
        }
        UUID secondUUID = UUID.fromString(secondContainer.get(this.key, PersistentDataType.STRING));
        if (firstUUID.equals(secondUUID)) {
            //We dont want to do anything if these both match, otherwise set the result to null
            return;
        }
        event.setResult(null);
        for (HumanEntity entity : inventory.getViewers()) {
            ((Player) entity).updateInventory();
        }
    }

    private EquipmentSlot getRealSlot(PlayerArmorChangeEvent.SlotType slotType) {
        switch (slotType) {
            case HEAD:
                return EquipmentSlot.HEAD;
            case CHEST:
                return EquipmentSlot.CHEST;
            case LEGS:
                return EquipmentSlot.LEGS;
            case FEET:
                return EquipmentSlot.FEET;
            default:
                return null;
        }
    }
}
