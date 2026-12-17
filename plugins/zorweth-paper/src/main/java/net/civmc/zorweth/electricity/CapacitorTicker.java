package net.civmc.zorweth.electricity;

import java.util.ArrayList;
import java.util.List;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricCapacitor;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

public final class CapacitorTicker {

    private static final int TICK_PERIOD = 20;

    private final ElectricityManager electricityManager;
    private final List<PowerReservation> reservations = new ArrayList<>();
    private final BukkitTask task;

    public CapacitorTicker(final @NotNull ZorwethPlugin plugin, final @NotNull ElectricityManager electricityManager) {
        this.electricityManager = electricityManager;
        this.task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, TICK_PERIOD, TICK_PERIOD);
    }

    private void tick() {
        releaseReservations();
        for (final ElectricityNode node : this.electricityManager.getCapacitors()) {
            if (!(node.getComponent() instanceof ElectricCapacitor capacitor)) {
                continue;
            }
            final ElectricityNode input = this.electricityManager.refreshCapacitorChargingPort(node, capacitor);
            final int request = capacitor.getChargeRequest();
            if (input == null || request <= 0) {
                continue;
            }
            final ElectricityNetwork source = this.electricityManager.getPortNetwork(input);
            if (source == null) {
                continue;
            }
            final int charge = (int) Math.min(request, source.getSpareSourcePowerPerTick() * TICK_PERIOD);
            if (charge <= 0) {
                continue;
            }
            final PowerReservation reservation = source.tryReserveFromSources(input, Math.ceilDiv(charge, TICK_PERIOD));
            if (reservation == null) {
                continue;
            }
            final int charged = reservation.consumeFromSourcesUpTo(charge);
            if (charged > 0) {
                // Hold grid capacity until the next charging update.
                this.reservations.add(reservation);
                capacitor.charge(charged);
                node.setDirty();
            } else {
                reservation.release();
            }
        }
    }

    public void disable() {
        this.task.cancel();
        releaseReservations();
    }

    private void releaseReservations() {
        this.reservations.forEach(PowerReservation::release);
        this.reservations.clear();
    }
}
