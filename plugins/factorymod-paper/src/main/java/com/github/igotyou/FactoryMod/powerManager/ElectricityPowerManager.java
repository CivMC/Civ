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
    private boolean canConnect = false;

    public ElectricityPowerManager(Block furnace, ItemStack fuel, int fuelConsumptionInterval) {
        super(furnace, fuel, fuelConsumptionInterval);
    }

    @Override
    public boolean powerAvailable(int fuelCount, boolean allowElectricity, boolean allowBurning) {
        if (allowElectricity) {
            ZorwethPlugin plugin = ZorwethPlugin.getPlugin(ZorwethPlugin.class);
            ElectricityManager electricityManager = plugin.getElectricityManager();
            ElectricityNode connected = ElectricConnector.getConnected(electricityManager, furnace.getLocation());
            canConnect = connected != null;
            if (connected != null) {
                ElectricityNetwork network = electricityManager.getNetwork(connected);
                if (network.isAvailable(Math.divideExact(64 * 20 * 20, this.powerConsumptionInterval))) {
                    return true;
                }
            }
        }

        return super.powerAvailable(fuelCount, allowElectricity, allowBurning);
    }

    @Override
    public boolean consumePower(int fuelCount) {
        if (reservation == null && canConnect) {
            ZorwethPlugin plugin = ZorwethPlugin.getPlugin(ZorwethPlugin.class);
            ElectricityManager electricityManager = plugin.getElectricityManager();
            ElectricityNode connected = ElectricConnector.getConnected(electricityManager, furnace.getLocation());
            if (connected != null) {
                reservation = electricityManager.getNetwork(connected).tryReserve(connected, Math.divideExact(64 * 20 * 20, this.powerConsumptionInterval));
            }
        }

        if (reservation != null) {
            if (reservation.tryConsume(fuelCount * Math.divideExact(64 * 20 * 20, this.powerConsumptionInterval))) {
                return true;
            } else {
                reservation.release();
                reservation = null;
            }
        }
        return super.consumePower(fuelCount);
    }

    @Override
    public void deactivate() {
        reservation.release();
        reservation = null;
    }

    @Override
    public int getCharcoalAbsorption(int charcoalLevel) {
        return super.getCharcoalAbsorption(charcoalLevel);
    }
}
