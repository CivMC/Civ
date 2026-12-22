package com.github.civcraft.donum.listeners;

import com.github.civcraft.donum.Donum;
import com.github.civcraft.donum.DonumAPI;
import com.github.civcraft.donum.gui.AdminDeliveryGUI;
import java.util.UUID;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;
import vg.civcraft.mc.namelayer.NameLayerAPI;

public class AdminDeliveryListener implements Listener {

    @EventHandler
    public void closeInventory(InventoryCloseEvent e) {
        UUID beingViewed = AdminDeliveryGUI.closeDelivery(e.getPlayer().getUniqueId(), e.getInventory());
        if (beingViewed == null) {
            return;
        }
        ItemMap im = new ItemMap();
        for (ItemStack is : e.getInventory().getContents()) {
            if (is == null || is.getType() == Material.AIR) {
                continue;
            }
            im.addItemStack(is);
            Donum.getInstance().info(e.getPlayer().getName() + " added " + is + " to delivery inventory of " + NameLayerAPI.getCurrentName(beingViewed));
        }
        if (im.getTotalUniqueItemAmount() == 0) {
            e.getPlayer().sendMessage(ChatColor.YELLOW + "Nothing was added to the delivery inventory of " + NameLayerAPI.getCurrentName(beingViewed));
            return;
        }
        DonumAPI.deliverItem(beingViewed, im);
        e.getPlayer().sendMessage(ChatColor.GREEN + "Successfully added " + im.getTotalItemAmount() + " items to delivery inventory of " + NameLayerAPI.getCurrentName(beingViewed));
    }
}
