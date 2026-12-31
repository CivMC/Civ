package com.github.igotyou.FactoryMod.powerManager;

import com.github.igotyou.FactoryMod.utility.IIOFInventoryProvider;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Furnace;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;

/**
 * Power manager for a FurnCraftChest factory, which uses a specific item in the
 * furnace of the factory as fuel
 */
public class FurnacePowerManager implements IPowerManager {

    private final ItemStack fuel;
    protected final int powerConsumptionInterval;
    protected final Block furnace;

    private IIOFInventoryProvider iofProvider;

    public FurnacePowerManager(Block furnace, ItemStack fuel, final int powerConsumptionInterval) {
        this.fuel = fuel;
        this.powerConsumptionInterval = powerConsumptionInterval;
        this.furnace = furnace;
    }

    public void setIofProvider(IIOFInventoryProvider iofProvider) {
        this.iofProvider = iofProvider;
    }

    @Override
    public boolean powerAvailable(int fuelCount, final int productionTicks, final int elapsedTicks,
                                  final int fuelInterval, final boolean allowElectricity, final boolean allowBurning) {
        if (!allowBurning) {
            return false;
        }

        if (iofProvider != null) {
            Inventory fuelInv = iofProvider.getFuelInventory();
            if (fuelInv != null) {
                ItemMap im = new ItemMap(fuelInv);
                return im.getAmount(fuel) >= fuelCount;
            }
        }

        if (furnace.getType() != Material.FURNACE) {
            return false;
        }

        if (fuelCount == 0) fuelCount = 1;

        FurnaceInventory fi = ((Furnace) furnace.getState(false)).getInventory();
        ItemMap im = new ItemMap();
        im.addItemStack(fi.getFuel());
        im.addItemStack(fi.getSmelting());
        return im.getAmount(fuel) >= fuelCount;
    }

    @Override
    public int getPowerConsumptionInterval() {
        return powerConsumptionInterval;
    }

    @Override
    public int getCharcoalAbsorption(int charcoalLevel) {
        return fuel.getType() != Material.CHARCOAL ? 1 : switch (charcoalLevel) {
            case 0 -> 1;
            case 1 -> 4;
            case 2 -> 8;
            case 3 -> 12;
            case 4 -> 16;
            default -> throw new IllegalStateException("charcoalLevel " + charcoalLevel);
        };
    }

    @Override
    public void deactivate() {

    }

    @Override
    public boolean consumePower(final int fuelCount, final int joules, final int productionTicks, final int elapsedTicks,
                                final int fuelInterval, final boolean allowElectricity, final boolean allowBurning) {
        if (!allowBurning) {
            return false;
        }
        if (fuelCount == 0) {
            return true;
        }

        Inventory fuelInventory = iofProvider == null ? null : iofProvider.getFuelInventory();
        if (fuelInventory == null) {
            fuelInventory = ((Furnace) furnace.getState(false)).getInventory();
        }
        for (int i = 0; i < fuelCount; i++) {
            if (!fuelInventory.removeItem(fuel.clone()).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public ItemStack getFuel() {
        return fuel;
    }

}
