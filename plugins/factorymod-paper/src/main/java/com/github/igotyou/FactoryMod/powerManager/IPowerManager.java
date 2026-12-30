package com.github.igotyou.FactoryMod.powerManager;

/**
 * Manager to handle power availability and power consumption for a specific
 * factory
 */
public interface IPowerManager {

    default boolean consumePower(final int fuelCount) {
        final int fuelInterval = getPowerConsumptionInterval();
        final int ticks = fuelCount * fuelInterval;
        final int joules = fuelCount * ElectricityCost.JOULES_PER_FUEL;
        return consumePower(fuelCount, joules, ticks, ticks, fuelInterval, true, true);
    }

    /**
     * Draws {@code joules} or burns {@code fuelCount} units. Production and elapsed ticks
     * determine the power reservation independently of the amount drawn this update.
     */
    boolean consumePower(int fuelCount, int joules, int productionTicks, int elapsedTicks, int fuelInterval,
                         boolean allowElectricity, boolean allowBurning);

    default boolean powerAvailable(final int fuelCount, final boolean allowElectricity, final boolean allowBurning) {
        return powerAvailable(fuelCount, 1, 1, getPowerConsumptionInterval(), allowElectricity, allowBurning);
    }

    /**
     * @return Whether power for at least one further tick cycle is available
     */
    boolean powerAvailable(int fuelCount, int productionTicks, int elapsedTicks, int fuelInterval,
                           boolean allowElectricity, boolean allowBurning);

    /**
     * @return How often power should be consumed while the factory is running, in ticks
     */
    int getPowerConsumptionInterval();

    int getCharcoalAbsorption(int charcoalLevel);

    void deactivate();
}
