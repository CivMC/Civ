package com.github.igotyou.FactoryMod.powerManager;

public final class ElectricityCost {

    public static final int JOULES_PER_FUEL = 64 * 20;

    private ElectricityCost() {
    }

    public static long recipeEnergy(final int productionTime, final int updateTime, final int fuelInterval) {
        return energy(chargeableTicks(productionTime, updateTime, fuelInterval, 0), fuelInterval);
    }

    public static int updateEnergy(final int remainingTime, final int updateTime, final int fuelInterval,
                                   final int powerCounter) {
        final long end = chargeableTicks(remainingTime, updateTime, fuelInterval, powerCounter);
        if (end <= powerCounter) {
            return 0;
        }
        // Subtract cumulative totals so rounding never loses joules between updates.
        final long next = Math.min(end, (long) powerCounter + updateTime);
        return Math.toIntExact(energy(next, fuelInterval) - energy(powerCounter, fuelInterval));
    }

    private static long chargeableTicks(final int remainingTime, final int updateTime, final int fuelInterval,
                                        final int powerCounter) {
        // Production advances in whole updates, but only complete fuel intervals cost energy.
        final long ticks = powerCounter + (long) Math.ceilDiv(remainingTime, updateTime) * updateTime;
        return ticks - ticks % fuelInterval;
    }

    private static long energy(final long ticks, final int fuelInterval) {
        return ticks * JOULES_PER_FUEL / fuelInterval;
    }

    public static int requiredPower(final int productionTicks, final int elapsedTicks, final int fuelInterval) {
        return Math.toIntExact(Math.ceilDiv((long) productionTicks * JOULES_PER_FUEL, (long) elapsedTicks * fuelInterval));
    }
}
