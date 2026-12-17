package net.civmc.zorweth.electricity;

import java.util.Comparator;
import java.util.Iterator;
import java.util.Map;
import java.util.SequencedMap;
import java.util.TreeMap;
import java.util.function.Predicate;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import net.civmc.zorweth.electricity.data.ElectricGeneratorSource;
import net.civmc.zorweth.electricity.data.ElectricityConsumptionComponent;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.jetbrains.annotations.NotNull;

/**
 * A power reservation exists mainly to prevent new power consumers interrupting
 * current power consumers and preventing any work from being done.
 * It also exists to cap the output of generators
 */
public class PowerReservation {

    private final ElectricityNode node;
    private ReservationPointer pointer;
    private int powerPerTick;

    public PowerReservation(ElectricityNode node, ReservationPointer pointer, int powerPerTick) {
        this.node = node;
        this.pointer = pointer;
        this.powerPerTick = powerPerTick;
    }

    // it is intentional that this can consume partial power and still fail
    public boolean tryConsume(final int joules) {
        return pointer != null && pointer.reservation != null && consumeUpTo(joules) == joules;
    }

    public int consumeUpTo(final int joules) {
        return consumeUpTo(joules, generator -> true);
    }

    public int consumeFromSourcesUpTo(final int joules) {
        return consumeUpTo(joules, generator -> generator instanceof ElectricGeneratorSource);
    }

    private int consumeUpTo(final int joules, final @NotNull Predicate<ElectricGenerator> eligible) {
        if (joules <= 0 || pointer == null || pointer.reservation == null) {
            // reservation was invalidated (due to e.g. network split)
            return 0;
        }
        // Consume equally between power generators
        SequencedMap<ElectricGenerator, ElectricityNode> currentGenerators = new TreeMap<>(Comparator.comparingInt(ElectricGenerator::getElectricityAvailable).thenComparing(ElectricGenerator::getId));
        pointer.reservation.getGenerators().forEach((generator, node) -> {
            if (eligible.test(generator)) {
                currentGenerators.put(generator, node);
            }
        });
        int power = joules;
        boolean wasRemoved;
        while (true) {
            wasRemoved = false;

            int generatorCount = currentGenerators.size();
            if (generatorCount == 0) {
                return joules - power;
            }

            int originalPower = power;
            int moduloExcess = 0;

            for (Iterator<Map.Entry<ElectricGenerator, ElectricityNode>> iterator = currentGenerators.sequencedEntrySet().iterator(); iterator.hasNext(); ) {
                Map.Entry<ElectricGenerator, ElectricityNode> entry = iterator.next();
                ElectricGenerator generator = entry.getKey();
                int available = generator.getElectricityAvailable();
                int consumption = (originalPower + moduloExcess) / generatorCount;
                moduloExcess = (originalPower + moduloExcess) % generatorCount;

                if (consumption > available) {
                    if (available > 0 && !consume(entry, available)) {
                        return joules - power;
                    }
                    power -= available;
                    iterator.remove();
                    wasRemoved = true;
                }
            }

            if (!wasRemoved) {
                int moduloExcessConsume = 0;
                for (Map.Entry<ElectricGenerator, ElectricityNode> entry : currentGenerators.entrySet()) {
                    int consumption = (originalPower + moduloExcessConsume) / generatorCount;
                    moduloExcessConsume = (originalPower + moduloExcessConsume) % generatorCount;
                    if (consumption > 0 && !consume(entry, consumption)) {
                        return joules - power;
                    }
                    power -= consumption;
                }
                break;
            }
        }
        return joules - power;
    }

    private boolean consume(final @NotNull Map.Entry<ElectricGenerator, ElectricityNode> entry, final int joules) {
        final boolean consumed = entry.getKey().consumeElectricity(joules);
        entry.getValue().setDirty();
        if (consumed && this.node.getComponent() instanceof ElectricityConsumptionComponent consumer) {
            consumer.recordConsumption(joules);
        }
        return consumed;
    }

    /**
     * Idempotent.
     */
    public void release() {
        if (pointer != null) {
            if (pointer.reservation != null) {
                pointer.reservation.subtractReserved(node, powerPerTick);
            }
            pointer = null;
            powerPerTick = 0;
        }
    }
}
