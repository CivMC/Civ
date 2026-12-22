package com.github.civcraft.donum;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import com.github.civcraft.donum.commands.DonumCommandHandler;
import com.github.civcraft.donum.database.DonumDAO;
import com.github.civcraft.donum.listeners.AdminDeliveryListener;
import com.github.civcraft.donum.listeners.PlayerListener;
import com.github.civcraft.donum.listeners.storage.BukkitListener;

import vg.civcraft.mc.civmodcore.ACivMod;
import vg.civcraft.mc.civmodcore.dao.ManagedDatasource;

public class Donum extends ACivMod {

    private static Donum instance;
    private DonumManager manager;
    private DonumConfiguration config;
    private DonumCommandHandler handle;

    public void onEnable() {
        super.onEnable();
        instance = this;
        config = new DonumConfiguration();
        config.parse();
        ManagedDatasource datasource = ManagedDatasource.construct(this, config.getDatabaseCredentials());
        if (datasource == null) {
            severe("Could not establish database connection, shutting down");
            disable();
            return;
        }
        DonumDAO dao = new DonumDAO(datasource);
        if (!dao.updateDatabase()) {
            severe("Could not update database schema, shutting down");
            dao.close();
            disable();
            return;
        }
        manager = new DonumManager(dao);
        handle = new DonumCommandHandler(this);
        handle.registerCommands();
        registerListeners();
        // Players already online, for example after a reload
        for (Player p : Bukkit.getOnlinePlayers()) {
            manager.handleJoin(p);
        }
    }

    public void onDisable() {
        if (manager != null) {
            manager.shutdown();
            manager = null;
        }
        super.onDisable();
    }

    private void registerListeners() {
        Bukkit.getPluginManager().registerEvents(new PlayerListener(), this);
        Bukkit.getPluginManager().registerEvents(new AdminDeliveryListener(), this);
        Bukkit.getPluginManager().registerEvents(new BukkitListener(), this);
    }

    public static Donum getInstance() {
        return instance;
    }

    public static DonumManager getManager() {
        return getInstance().manager;
    }

    public static DonumConfiguration getConfiguration() {
        return getInstance().config;
    }

}
