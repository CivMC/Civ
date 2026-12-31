package com.github.civcraft.donum.gui;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;

import vg.civcraft.mc.namelayer.NameLayerAPI;

public class AdminDeliveryGUI {

    /**
     * An open /deliver window: the inventory the admin puts items into, and who they go to.
     */
    private record OpenDelivery(Inventory inventory, UUID target) {
    }

    // admin uuid is key
    private static final Map<UUID, OpenDelivery> openDeliveries = new HashMap<>();

    public static void showInventory(Player admin, UUID target) {
        Inventory inventory = Bukkit.createInventory(null, 54, NameLayerAPI.getCurrentName(target));
        // Opening a new window first closes the admin's current one. That close is handled with the current
        // window's own target, so the new target must only be registered once this window is open.
        InventoryView view = admin.openInventory(inventory);
        if (view != null) {
            openDeliveries.put(admin.getUniqueId(), new OpenDelivery(inventory, target));
        }
    }

    /**
     * Ends the given admin's /deliver window if the given inventory is that window.
     *
     * @return Who the items in the inventory go to, or null if it is not an open /deliver window of this admin
     */
    public static UUID closeDelivery(UUID admin, Inventory inventory) {
        OpenDelivery open = openDeliveries.get(admin);
        if (open == null || open.inventory() != inventory) {
            return null;
        }
        openDeliveries.remove(admin);
        return open.target();
    }
}
