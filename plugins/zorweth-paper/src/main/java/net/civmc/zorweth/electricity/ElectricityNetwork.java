package net.civmc.zorweth.electricity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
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

    private final Map<ElectricityNode, ReservationPointer> pointers = new HashMap<>();

    private int reservedPerTick;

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
        // Existing reservations must no longer draw power after their node is removed.
        moveReservation(node, null);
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
        for (final ElectricityNode node : component) {
            moveReservation(node, split);
        }
        return split;
    }

    private void moveReservation(final @NotNull ElectricityNode node, ElectricityNetwork target) {
        final ReservationPointer pointer = this.pointers.remove(node);
        if (pointer != null) {
            this.reservedPerTick -= pointer.reservedPerTick;
            if (target != null && target.isAvailable(pointer.reservedPerTick)) {
                target.reservedPerTick += pointer.reservedPerTick;
                target.pointers.put(node, pointer);
                pointer.reservation = target;
            } else {
                pointer.reservation = null;
            }
        }
    }

    public PowerReservation tryReserve(ElectricityNode node, int powerPerTick) {
        if (!isAvailable(powerPerTick)) {
            return null;
        }
        return reserve(node, powerPerTick);
    }

    public @Nullable PowerReservation tryReserveFromSources(final @NotNull ElectricityNode node, final int powerPerTick) {
        return getSpareSourcePowerPerTick() >= powerPerTick ? reserve(node, powerPerTick) : null;
    }

    public long getSpareSourcePowerPerTick() {
        long available = -this.reservedPerTick;
        for (final ElectricGenerator generator : this.generators.keySet()) {
            if (generator instanceof ElectricGeneratorSource) {
                available += generator.getMaxPowerPerTick();
            }
        }
        return Math.max(0, available);
    }

    private @NotNull PowerReservation reserve(final @NotNull ElectricityNode node, final int powerPerTick) {
        reservedPerTick += powerPerTick;

        ReservationPointer pointer = pointers.computeIfAbsent(node, _ -> new ReservationPointer(this));
        pointer.increment();
        pointer.reservedPerTick += powerPerTick;

        return new PowerReservation(node, pointer, powerPerTick);
    }

    public void merge(ElectricityNetwork network) {
        this.reservedPerTick += network.reservedPerTick;
        for (Map.Entry<ElectricityNode, ReservationPointer> entry : network.pointers.entrySet()) {
            entry.getValue().reservation = this;
            this.pointers.put(entry.getKey(), entry.getValue());
        }
        this.generators.putAll(network.generators);
        this.nodes.addAll(network.nodes);
        this.connectors.addAll(network.connectors);
    }

    public boolean isAvailable(int powerPerTick) {
        int available = -this.reservedPerTick;

        for (ElectricGenerator generator : getGenerators().keySet()) {
            available += generator.getMaxPowerPerTick();
            if (available >= powerPerTick) {
                return true;
            }
        }

        return false;
    }

    public long getSparePowerPerTick() {
        return Math.max(0, getCapacityWatts() / 20 - this.reservedPerTick);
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

    protected void subtractReserved(ElectricityNode node, int reserved) {
        ReservationPointer pointer = this.pointers.get(node);
        pointer.decrement();
        pointer.reservedPerTick -= reserved;
        if (pointer.refCount == 0) {
            this.pointers.remove(node);
        }
        this.reservedPerTick -= reserved;
    }
}
