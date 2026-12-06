package net.civmc.zorweth.electricity;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.jetbrains.annotations.NotNull;

public class ElectricityNetwork {

    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private final int id = NEXT_ID.incrementAndGet();
    private final SequencedMap<ElectricGenerator, ElectricityNode> generators = new TreeMap<>(Comparator.comparingInt(ElectricGenerator::getElectricityAvailable).thenComparing(ElectricGenerator::getId));
    private final Set<ElectricityNode> nodes = new HashSet<>();

    private final Map<ElectricityNode, ReservationPointer> pointers = new HashMap<>();

    private int reservedPerTick;

    public void addNode(ElectricityNode node) {
        this.nodes.add(node);
        if (node.getComponent() instanceof ElectricGenerator generator) {
            this.generators.put(generator, node);
        }
    }

    public boolean removeNode(final @NotNull ElectricityNode node) {
        final boolean removed = this.nodes.remove(node);
        if (node.getComponent() instanceof ElectricGenerator generator) {
            this.generators.remove(generator);
        }
        // Existing reservations must no longer draw power after their node is removed.
        moveReservation(node, null);
        return removed;
    }

    public @NotNull ElectricityNetwork splitOff(final @NotNull Set<ElectricityNode> component) {
        final ElectricityNetwork split = new ElectricityNetwork();
        for (final ElectricityNode node : component) {
            this.nodes.remove(node);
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
        int powerAvailable = 0;
        for (ElectricGenerator generator : generators.keySet()) {
            powerAvailable += generator.getMaxPowerPerTick();
        }
        if (powerAvailable < powerPerTick + reservedPerTick) {
            return null;
        }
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
    }

    public boolean isAvailable(int powerPerTick) {
        int available = -this.reservedPerTick;

        for (ElectricGenerator generator : generators.keySet()) {
            available += generator.getMaxPowerPerTick();
            if (available >= powerPerTick) {
                return true;
            }
        }

        return false;
    }

    public int getId() {
        return this.id;
    }

    public Set<ElectricityNode> getNodes() {
        return nodes;
    }

    public SequencedMap<ElectricGenerator, ElectricityNode> getGenerators() {
        return generators;
    }

    public long getStoredEnergyJoules() {
        long joules = 0;
        for (final ElectricGenerator generator : this.generators.keySet()) {
            joules += generator.getStoredEnergyJoules();
        }
        return joules;
    }

    public long getConsumptionWatts() {
        long watts = 0;
        for (final ElectricGenerator generator : this.generators.keySet()) {
            watts += generator.getConsumptionWatts();
        }
        return watts;
    }

    public long getCapacityWatts() {
        long powerPerTick = 0;
        for (final ElectricGenerator generator : this.generators.keySet()) {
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
