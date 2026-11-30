package com.github.igotyou.FactoryMod.powerManager;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public class PowerManagerFactory {
    public static IPowerManager getPowerManager(Block furnace, ItemStack fuel, int powerConsumptionInterval) {
        if (Bukkit.getPluginManager().isPluginEnabled("Zorweth") && fuel.getType() == Material.CHARCOAL) {
            return new ElectricityPowerManager(furnace, fuel, powerConsumptionInterval);
        } else {
            return new FurnacePowerManager(furnace, fuel, powerConsumptionInterval);
        }
    }
}
