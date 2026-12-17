package net.civmc.zorweth.oxygen;

import isaac.bastion.Bastion;
import isaac.bastion.BastionBlock;
import java.util.ArrayList;
import java.util.List;
import net.civmc.zorweth.electricity.ElectricityManager;
import net.civmc.zorweth.electricity.ElectricityNetwork;
import net.civmc.zorweth.electricity.PowerReservation;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.jetbrains.annotations.NotNull;

public final class OxygenBastion {

    private final ElectricityManager electricityManager;
    private final int joulesPerOxygen;
    private final List<PowerReservation> reservations = new ArrayList<>();

    public OxygenBastion(final @NotNull ElectricityManager electricityManager, final int joulesPerOxygen) {
        this.electricityManager = electricityManager;
        this.joulesPerOxygen = joulesPerOxygen;
    }

    public void releaseReservations() {
        this.reservations.forEach(PowerReservation::release);
        this.reservations.clear();
    }

    public boolean trySupply(final @NotNull Location playerLocation, final double oxygen) {
        if (oxygen <= 0D) {
            return false;
        }
        // Oxygen is stored in thousands of the units displayed to players.
        final long cost = Math.max(1L, Math.round(oxygen * 1_000 * this.joulesPerOxygen));
        if (cost > Integer.MAX_VALUE) {
            return false;
        }
        final int joules = (int) cost;
        final int powerPerTick = Math.ceilDiv(joules, 20);
        for (final BastionBlock bastion : Bastion.getBastionManager().getBlockingBastions(playerLocation,
            candidate -> candidate.getType().getName().equals("oxygen") && candidate.isMature())) {
            final Location location = bastion.getLocation();
            if (!location.isChunkLoaded() || location.getBlock().getType() != Material.WET_SPONGE) {
                continue;
            }
            final ElectricityNode connector = ElectricConnector.getConnected(this.electricityManager, location, node -> {
                final ElectricityNetwork network = this.electricityManager.getNetwork(node);
                return network != null && network.isAvailable(powerPerTick);
            });
            if (connector == null) {
                continue;
            }
            final ElectricityNetwork network = this.electricityManager.getNetwork(connector);
            final PowerReservation reservation = network.tryReserve(connector, powerPerTick);
            if (reservation == null) {
                continue;
            }
            if (reservation.tryConsume(joules)) {
                this.reservations.add(reservation);
                return true;
            }
            reservation.release();
        }
        return false;
    }
}
