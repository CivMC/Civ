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
    private int reservedPowerPerTick;

    public ElectricityPowerManager(Block furnace, ItemStack fuel, int fuelConsumptionInterval) {
        super(furnace, fuel, fuelConsumptionInterval);
    }

    @Override
    public boolean powerAvailable(final int fuelCount, final int productionTicks, final int elapsedTicks,
                                  final int fuelInterval, final boolean allowElectricity, final boolean allowBurning) {
        if (allowElectricity) {
            final int powerPerTick = ElectricityCost.requiredPower(productionTicks, elapsedTicks, fuelInterval);
            if (reservation != null && reservedPowerPerTick == powerPerTick) {
                return true;
            }
            ZorwethPlugin plugin = ZorwethPlugin.getPlugin(ZorwethPlugin.class);
            ElectricityManager electricityManager = plugin.getElectricityManager();
            ElectricityNode connected = ElectricConnector.getConnected(electricityManager, furnace.getLocation());
            if (connected != null) {
                ElectricityNetwork network = electricityManager.getNetwork(connected);
                if (network != null && network.isAvailable(powerPerTick)) {
                    return true;
                }
            }
        }

        return super.powerAvailable(fuelCount, productionTicks, elapsedTicks, fuelInterval, allowElectricity, allowBurning);
    }

    @Override
    public boolean consumePower(final int fuelCount, final int joules, final int productionTicks, final int elapsedTicks,
                                final int fuelInterval, final boolean allowElectricity, final boolean allowBurning) {
        if (allowElectricity) {
            if (joules == 0) {
                deactivate();
                return true;
            }
            final int powerPerTick = ElectricityCost.requiredPower(productionTicks, elapsedTicks, fuelInterval);
            if (tryConsumeElectricity(powerPerTick, joules)) {
                return true;
            }
        }
        deactivate();
        return super.consumePower(fuelCount, joules, productionTicks, elapsedTicks, fuelInterval, allowElectricity, allowBurning);
    }

    private boolean tryConsumeElectricity(final int powerPerTick, final int joules) {
        if (reservation != null && reservedPowerPerTick != powerPerTick) {
            deactivate();
        }
        if (reservation == null) {
            final ElectricityManager electricityManager = ZorwethPlugin.getPlugin(ZorwethPlugin.class).getElectricityManager();
            final ElectricityNode connected = ElectricConnector.getConnected(electricityManager, furnace.getLocation());
            final ElectricityNetwork network = connected == null ? null : electricityManager.getNetwork(connected);
            if (network != null) {
                reservation = network.tryReserve(connected, powerPerTick);
                if (reservation != null) {
                    reservedPowerPerTick = powerPerTick;
                }
            }
        }
        return reservation != null && reservation.tryConsume(joules);
    }

    @Override
    public void deactivate() {
        if (reservation != null) {
            reservation.release();
            reservation = null;
            reservedPowerPerTick = 0;
        }
    }

    @Override
    public int getCharcoalAbsorption(int charcoalLevel) {
        return super.getCharcoalAbsorption(charcoalLevel);
    }
}
