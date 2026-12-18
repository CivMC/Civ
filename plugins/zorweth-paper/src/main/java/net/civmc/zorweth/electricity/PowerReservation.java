package net.civmc.zorweth.electricity;

import java.util.List;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import net.civmc.zorweth.electricity.data.ElectricityConsumptionComponent;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A power reservation exists mainly to prevent new power consumers interrupting
 * current power consumers and preventing any work from being done.
 * Each generator backs a share of the reserved rate. Individual draws may exceed that rate.
 */
public class PowerReservation {

    private final ElectricityNode node;
    private final int powerPerTick;
    private final boolean sourcesOnly;
    private @Nullable ElectricityNetwork network;
    private List<PowerShare> shares = List.of();
    private int roundingOffset;

    protected PowerReservation(final @NotNull ElectricityNode node, final int powerPerTick, final boolean sourcesOnly) {
        this.node = node;
        this.powerPerTick = powerPerTick;
        this.sourcesOnly = sourcesOnly;
    }

    protected @NotNull ElectricityNode getNode() {
        return this.node;
    }

    protected int getPowerPerTick() {
        return this.powerPerTick;
    }

    protected boolean isSourcesOnly() {
        return this.sourcesOnly;
    }

    protected @NotNull List<PowerShare> getShares() {
        return this.shares;
    }

    protected void allocate(final @Nullable ElectricityNetwork network, final @NotNull List<PowerShare> shares) {
        this.network = network;
        this.shares = shares;
    }

    // A draw can intentionally consume partial power and still fail.
    public boolean tryConsume(final int joules) {
        return this.network != null && consumeUpTo(joules) == joules;
    }

    public int consumeUpTo(final int joules) {
        final ElectricityNetwork currentNetwork = this.network;
        if (joules <= 0 || currentNetwork == null) {
            return 0;
        }
        currentNetwork.refreshReservations();
        int remaining = joules;
        while (remaining > 0 && this.network != null) {
            final List<PowerShare> allocation = this.shares;
            final int request = remaining;
            int cumulativeShare = 0;
            int assigned = 0;
            boolean capacityDropped = false;
            for (final PowerShare share : allocation) {
                cumulativeShare += share.powerPerTick();
                final int assignedThroughHere = (int) (((long) request * cumulativeShare + this.roundingOffset) / this.powerPerTick);
                final int draw = assignedThroughHere - assigned;
                assigned = assignedThroughHere;
                final ElectricGenerator generator = share.generator();
                final int available = Math.min(draw, generator.getElectricityAvailable());
                if (available > 0) {
                    final int capacity = generator.getMaxPowerPerTick();
                    if (consume(share, available)) {
                        remaining -= available;
                    }
                    capacityDropped |= generator.getMaxPowerPerTick() < capacity;
                }
            }
            // Rotate fractional shares instead of always rounding toward the last generator.
            this.roundingOffset = (int) (((long) this.roundingOffset + request) % this.powerPerTick);
            if (capacityDropped) {
                currentNetwork.refreshReservations();
            }
            if (this.shares == allocation) {
                break;
            }
        }
        return joules - remaining;
    }

    private boolean consume(final @NotNull PowerShare share, final int joules) {
        final boolean consumed = share.generator().consumeElectricity(joules);
        share.node().setDirty();
        if (consumed && this.node.getComponent() instanceof ElectricityConsumptionComponent consumer) {
            consumer.recordConsumption(joules);
        }
        return consumed;
    }

    /**
     * Idempotent.
     */
    public void release() {
        if (this.network != null) {
            this.network.release(this);
        }
    }

    protected record PowerShare(@NotNull ElectricGenerator generator, @NotNull ElectricityNode node, int powerPerTick) {
    }
}
