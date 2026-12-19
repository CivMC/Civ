package net.civmc.zorweth.electricity.data;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

public interface FuelGenerator extends ElectricGeneratorSource {

    int MAX_FUEL_ITEMS = 2048;

    @NotNull String getFuelName();

    @NotNull ItemStack createFuelItem();

    boolean isFuel(final @NotNull ItemStack item);

    int getElectricityUnitsPerFuel();

    default int getIdleBurnWatts() {
        if (!isOn()) {
            return 0;
        }
        return isActive() ? 4 : 16;
    }

    /** Burns one second of idle fuel while switched on, including during warm-up. */
    boolean burnIdleFuel();

    default int getRemainingFuelCapacity() {
        final int unitsPerItem = getElectricityUnitsPerFuel();
        return (int) Math.max(0, (MAX_FUEL_ITEMS * (long) unitsPerItem - getStoredEnergyJoules()) / unitsPerItem);
    }

    /** Adds whole fuel items up to capacity and returns the number accepted. */
    int addFuel(final int fuel);

    /** Removes whole fuel items without requiring the generator to be active. */
    boolean removeFuel(final int fuel);

    long getTurnedOnAt();

    long getWarmupMillis();

    boolean isOn();

    boolean isActive();

    void turnOn();

    void turnOff();
}
