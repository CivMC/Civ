package com.github.civcraft.donum.listeners;

import com.github.civcraft.donum.Donum;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;

public class PlayerListener implements Listener {

    // MONITOR: record the drops other plugins settled on, e.g. Heliodor adds the ender chest at HIGHEST
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void playerWasStupid(PlayerDeathEvent e) {
        Donum.getManager().saveDeathInventory(e.getEntity().getUniqueId(), new ItemMap(e.getDrops()));
    }
}
