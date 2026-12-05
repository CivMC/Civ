package com.github.igotyou.FactoryMod.powerManager;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

public class PowerManagerFactory {
    public static IPowerManager getPowerManager(Block furnace, ItemStack fuel, int powerConsumptionInterval) {
        if (supportsElectricity(fuel)) {
            return new ElectricityPowerManager(furnace, fuel, powerConsumptionInterval);
        } else {
            return new FurnacePowerManager(furnace, fuel, powerConsumptionInterval);
        }
    }

    public static boolean supportsElectricity(final @NotNull ItemStack fuel) {
        return Bukkit.getPluginManager().isPluginEnabled("Zorweth") && fuel.getType() == Material.CHARCOAL;
    }
}
