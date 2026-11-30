package com.github.igotyou.FactoryMod.powerManager;

import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.ElectricityManager;
import net.civmc.zorweth.electricity.ElectricityNetwork;
import net.civmc.zorweth.electricity.PowerReservation;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public class ElectricityPowerManager extends FurnacePowerManager {

    private PowerReservation reservation;

    public ElectricityPowerManager(Block furnace, ItemStack fuel, int fuelConsumptionInterval) {
        super(furnace, fuel, fuelConsumptionInterval);
    }

    @Override
    public boolean powerAvailable(int fuelCount, boolean allowElectricity, boolean allowBurning) {
        if (allowElectricity) {
            if (reservation != null) {
                return true;
            }
            ZorwethPlugin plugin = ZorwethPlugin.getPlugin(ZorwethPlugin.class);
            ElectricityManager electricityManager = plugin.getElectricityManager();
            ElectricityNode connected = ElectricConnector.getConnected(electricityManager, furnace.getLocation());
            if (connected != null) {
                ElectricityNetwork network = electricityManager.getNetwork(connected);
                if (network != null && network.isAvailable(getPowerPerTick())) {
                    return true;
                }
            }
        }

        return super.powerAvailable(fuelCount, allowElectricity, allowBurning);
    }

    @Override
    public boolean consumePower(final int fuelCount, final int elapsedTicks, final boolean allowElectricity,
                                final boolean allowBurning) {
        if (allowElectricity) {
            final int powerPerTick = getPowerPerTick();
            if (tryConsumeElectricity(powerPerTick, elapsedTicks * powerPerTick)) {
                return true;
            }
        }
        deactivate();
        return super.consumePower(fuelCount, elapsedTicks, allowElectricity, allowBurning);
    }

    private int getPowerPerTick() {
        return Math.divideExact(64 * 20 * 20, this.powerConsumptionInterval);
    }

    private boolean tryConsumeElectricity(final int powerPerTick, final int joules) {
        if (reservation == null) {
            final ElectricityManager electricityManager = ZorwethPlugin.getPlugin(ZorwethPlugin.class).getElectricityManager();
            final ElectricityNode connected = ElectricConnector.getConnected(electricityManager, furnace.getLocation());
            final ElectricityNetwork network = connected == null ? null : electricityManager.getNetwork(connected);
            if (network != null) {
                reservation = network.tryReserve(connected, powerPerTick);
            }
        }
        return reservation != null && reservation.tryConsume(joules);
    }

    @Override
    public void deactivate() {
        if (reservation != null) {
            reservation.release();
            reservation = null;
        }
    }

    @Override
    public int getCharcoalAbsorption(int charcoalLevel) {
        return super.getCharcoalAbsorption(charcoalLevel);
    }
}
