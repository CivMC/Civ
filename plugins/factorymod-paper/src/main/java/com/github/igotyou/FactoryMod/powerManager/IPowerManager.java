package com.github.igotyou.FactoryMod.powerManager;

/**
 * Manager to handle power availability and power consumption for a specific
 * factory
 */
public interface IPowerManager {

    default boolean consumePower(final int fuelCount) {
        final int fuelInterval = getPowerConsumptionInterval();
        return consumePower(fuelCount, fuelCount * fuelInterval, fuelInterval, true, true);
    }

    /**
     * Pays for a production update. Electricity is charged for {@code elapsedTicks}
     * at a rate based on {@code fuelInterval}; burning consumes {@code fuelCount} units.
     */
    boolean consumePower(int fuelCount, int elapsedTicks, int fuelInterval, boolean allowElectricity, boolean allowBurning);

    default boolean powerAvailable(final int fuelCount, final boolean allowElectricity, final boolean allowBurning) {
        return powerAvailable(fuelCount, getPowerConsumptionInterval(), allowElectricity, allowBurning);
    }

    /**
     * @return Whether power for at least one further tick cycle is available
     */
    boolean powerAvailable(int fuelCount, int fuelInterval, boolean allowElectricity, boolean allowBurning);

    /**
     * @return How often power should be consumed while the factory is running, in ticks
     */
    int getPowerConsumptionInterval();

    int getCharcoalAbsorption(int charcoalLevel);

    void deactivate();
}
