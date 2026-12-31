package net.civmc.zorweth.electricity.data;

public interface ElectricityConsumptionComponent extends ElectricNetworkComponent {

    void recordConsumption(int joules);

    /** Actual consumption over the last second, in W. */
    long getConsumptionWatts();
}
