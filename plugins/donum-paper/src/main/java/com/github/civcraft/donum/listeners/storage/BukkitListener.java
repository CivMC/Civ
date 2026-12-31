package com.github.civcraft.donum.listeners.storage;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import com.github.civcraft.donum.Donum;

public class BukkitListener implements Listener {

    @EventHandler
    public void playerJoin(PlayerJoinEvent e) {
        Donum.getManager().handleJoin(e.getPlayer());
    }

    @EventHandler
    public void playerQuit(PlayerQuitEvent e) {
        Donum.getManager().handleQuit(e.getPlayer());
    }
}
