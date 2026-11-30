package com.github.igotyou.FactoryMod.powerManager;

/**
 * Manager to handle power availability and power consumption for a specific
 * factory
 */
public interface IPowerManager {

    default boolean consumePower(final int fuelCount) {
        return consumePower(fuelCount, fuelCount * getPowerConsumptionInterval(), true, true);
    }

    /**
     * Pays for a production update. Electricity is charged for {@code elapsedTicks};
     * burning consumes {@code fuelCount} units, which can be zero between payments.
     */
    boolean consumePower(int fuelCount, int elapsedTicks, boolean allowElectricity, boolean allowBurning);

    /**
     * @return Whether power for at least one further tick cycle is available
     */
    boolean powerAvailable(int fuelCount, boolean allowElectricity, boolean allowBurning);

    /**
     * @return How often power should be consumed while the factory is running, in ticks
     */
    int getPowerConsumptionInterval();

    int getCharcoalAbsorption(int charcoalLevel);

    void deactivate();
}
