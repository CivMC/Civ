package net.civmc.zorweth.electricity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import net.civmc.zorweth.electricity.PowerReservation.PowerShare;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import net.civmc.zorweth.electricity.data.ElectricGeneratorSource;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class ElectricityNetwork {

    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private final int id = NEXT_ID.incrementAndGet();
    private final SequencedMap<ElectricGenerator, ElectricityNode> generators = new LinkedHashMap<>();
    private final Set<ElectricityNode> nodes = new HashSet<>();
    private final Set<ElectricityNode> connectors = new HashSet<>();
    private final Function<ElectricityNode, @Nullable ElectricityNode> capacitorForOutput;

    private final Set<PowerReservation> reservations = new HashSet<>();
    private final Map<ElectricGenerator, Integer> reservedPower = new HashMap<>();
    private boolean needsReallocation;

    public ElectricityNetwork(final @NotNull Function<ElectricityNode, @Nullable ElectricityNode> capacitorForOutput) {
        this.capacitorForOutput = capacitorForOutput;
    }

    public void addNode(ElectricityNode node) {
        this.nodes.add(node);
        if (node.getComponent() instanceof ElectricGenerator generator) {
            this.generators.put(generator, node);
        }
        if (node.getComponent() instanceof ElectricConnector) {
            this.connectors.add(node);
        }
    }

    public boolean removeNode(final @NotNull ElectricityNode node) {
        final boolean removed = this.nodes.remove(node);
        this.connectors.remove(node);
        if (node.getComponent() instanceof ElectricGenerator generator) {
            this.generators.remove(generator);
        }
        for (final PowerReservation reservation : List.copyOf(this.reservations)) {
            if (reservation.getNode() == node) {
                reservation.release();
            }
        }
        return removed;
    }

    public @NotNull ElectricityNetwork splitOff(final @NotNull Set<ElectricityNode> component) {
        final ElectricityNetwork split = new ElectricityNetwork(this.capacitorForOutput);
        for (final ElectricityNode node : component) {
            this.nodes.remove(node);
            this.connectors.remove(node);
            split.addNode(node);
            if (node.getComponent() instanceof ElectricGenerator generator) {
                this.generators.remove(generator);
            }
        }
        transferReservations(split, component);
        return split;
    }

    private void transferReservations(final @NotNull ElectricityNetwork target, final @NotNull Set<ElectricityNode> component) {
        final Iterator<PowerReservation> iterator = this.reservations.iterator();
        while (iterator.hasNext()) {
            final PowerReservation reservation = iterator.next();
            if (component.contains(reservation.getNode())) {
                iterator.remove();
                removeShares(reservation);
                reservation.allocate(target, List.of());
                target.reservations.add(reservation);
                target.needsReallocation = true;
            }
        }
    }

    public @Nullable PowerReservation tryReserve(final @NotNull ElectricityNode node, final int powerPerTick) {
        return tryReserve(node, powerPerTick, false);
    }

    public @Nullable PowerReservation tryReserveFromSources(final @NotNull ElectricityNode node, final int powerPerTick) {
        return tryReserve(node, powerPerTick, true);
    }

    private @Nullable PowerReservation tryReserve(final @NotNull ElectricityNode node, final int powerPerTick,
                                                  final boolean sourcesOnly) {
        if (powerPerTick <= 0 || !this.nodes.contains(node)) {
            return null;
        }
        final SequencedMap<ElectricGenerator, ElectricityNode> available = getGenerators();
        refreshReservations(available);
        final PowerReservation reservation = new PowerReservation(node, powerPerTick, sourcesOnly);
        if (!allocate(reservation, available)) {
            return null;
        }
        this.reservations.add(reservation);
        return reservation;
    }

    private boolean allocate(final @NotNull PowerReservation reservation,
                             final @NotNull SequencedMap<ElectricGenerator, ElectricityNode> available) {
        int remaining = reservation.getPowerPerTick();
        final List<PowerShare> shares = new ArrayList<>();

        // Use capacitor output first for ordinary loads, leaving source capacity for charging.
        for (final Map.Entry<ElectricGenerator, ElectricityNode> entry : available.reversed().entrySet()) {
            final ElectricGenerator generator = entry.getKey();
            if (reservation.isSourcesOnly() && !(generator instanceof ElectricGeneratorSource)) {
                continue;
            }
            final int share = Math.min(remaining, getSparePowerPerTick(generator));
            if (share > 0) {
                shares.add(new PowerShare(generator, entry.getValue(), share));
                remaining -= share;
                if (remaining == 0) {
                    for (final PowerShare allocation : shares) {
                        this.reservedPower.merge(allocation.generator(), allocation.powerPerTick(), Integer::sum);
                    }
                    reservation.allocate(this, shares);
                    return true;
                }
            }
        }
        return false;
    }

    public void refreshReservations() {
        if (!this.reservations.isEmpty()) {
            refreshReservations(getGenerators());
        }
    }

    private void refreshReservations(final @NotNull SequencedMap<ElectricGenerator, ElectricityNode> available) {
        boolean reallocate = this.needsReallocation;
        for (final Map.Entry<ElectricGenerator, Integer> entry : this.reservedPower.entrySet()) {
            final ElectricGenerator generator = entry.getKey();
            if (!available.containsKey(generator) || entry.getValue() > generator.getMaxPowerPerTick()) {
                reallocate = true;
                break;
            }
        }
        if (!reallocate) {
            return;
        }
        this.needsReallocation = false;
        this.reservedPower.clear();
        // Reassign source-only reservations first: they cannot fall back to a capacitor.
        reallocateReservations(available, true);
        reallocateReservations(available, false);
    }

    private void reallocateReservations(final @NotNull SequencedMap<ElectricGenerator, ElectricityNode> available,
                                        final boolean sourcesOnly) {
        final Iterator<PowerReservation> iterator = this.reservations.iterator();
        while (iterator.hasNext()) {
            final PowerReservation reservation = iterator.next();
            if (reservation.isSourcesOnly() == sourcesOnly && !allocate(reservation, available)) {
                iterator.remove();
                reservation.allocate(null, List.of());
            }
        }
    }

    private void removeShares(final @NotNull PowerReservation reservation) {
        for (final PowerShare share : reservation.getShares()) {
            this.reservedPower.computeIfPresent(share.generator(), (generator, reserved) ->
                reserved == share.powerPerTick() ? null : reserved - share.powerPerTick());
        }
    }

    protected void release(final @NotNull PowerReservation reservation) {
        if (this.reservations.remove(reservation)) {
            removeShares(reservation);
            reservation.allocate(null, List.of());
        }
    }

    public void merge(final @NotNull ElectricityNetwork network) {
        this.generators.putAll(network.generators);
        this.nodes.addAll(network.nodes);
        this.connectors.addAll(network.connectors);
        network.transferReservations(this, network.nodes);
    }

    public boolean isAvailable(final int powerPerTick) {
        return getSparePowerPerTick() >= powerPerTick;
    }

    private int getSparePowerPerTick(final @NotNull ElectricGenerator generator) {
        return Math.max(0, generator.getMaxPowerPerTick() - this.reservedPower.getOrDefault(generator, 0));
    }

    public long getSparePowerPerTick() {
        final SequencedMap<ElectricGenerator, ElectricityNode> available = getGenerators();
        refreshReservations(available);
        long spare = 0;
        for (final ElectricGenerator generator : available.keySet()) {
            spare += getSparePowerPerTick(generator);
        }
        return spare;
    }

    public long getSpareSourcePowerPerTick() {
        refreshReservations();
        long spare = 0;
        for (final ElectricGenerator generator : this.generators.keySet()) {
            if (generator instanceof ElectricGeneratorSource) {
                spare += getSparePowerPerTick(generator);
            }
        }
        return spare;
    }

    public int getId() {
        return this.id;
    }

    public Set<ElectricityNode> getNodes() {
        return nodes;
    }

    public SequencedMap<ElectricGenerator, ElectricityNode> getGenerators() {
        // A connector left on its own after a split is not attached to a pylon.
        if (this.nodes.size() <= 1 || this.connectors.isEmpty()) {
            return this.generators;
        }
        SequencedMap<ElectricGenerator, ElectricityNode> result = null;
        for (final ElectricityNode connector : this.connectors) {
            final ElectricityNode capacitor = this.capacitorForOutput.apply(connector);
            if (capacitor != null && capacitor.getComponent() instanceof ElectricGenerator generator) {
                if (result == null) {
                    result = new LinkedHashMap<>(this.generators);
                }
                result.put(generator, capacitor);
            }
        }
        return result == null ? this.generators : result;
    }

    public long getStoredEnergyJoules() {
        long joules = 0;
        for (final ElectricGenerator generator : getGenerators().keySet()) {
            joules += generator.getStoredEnergyJoules();
        }
        return joules;
    }

    public long getAvailableEnergyJoules() {
        long joules = 0;
        for (final ElectricGenerator generator : getGenerators().keySet()) {
            joules += generator.getElectricityAvailable();
        }
        return joules;
    }

    public long getConsumptionWatts() {
        long watts = 0;
        for (final ElectricGenerator generator : getGenerators().keySet()) {
            watts += generator.getConsumptionWatts();
        }
        return watts;
    }

    public long getCapacityWatts() {
        long powerPerTick = 0;
        for (final ElectricGenerator generator : getGenerators().keySet()) {
            powerPerTick += generator.getMaxPowerPerTick();
        }
        return powerPerTick * 20L;
    }

}
