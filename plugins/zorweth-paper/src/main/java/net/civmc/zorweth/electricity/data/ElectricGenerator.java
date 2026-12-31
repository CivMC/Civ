package net.civmc.zorweth.electricity.data;

public interface ElectricGenerator extends ElectricNetworkComponent {

    /** Stored energy in J, including energy unavailable while switched off or warming up. */
    int getStoredEnergyJoules();

    /** Actual consumption over the last second, in W. */
    long getConsumptionWatts();

    /** Currently available output in joules per tick. */
    int getMaxPowerPerTick();
    int getElectricityAvailable();
    boolean consumeElectricity(int units);
}
