package net.civmc.zorweth.electricity;

import java.util.ArrayDeque;

/** Tracks energy consumed over the last second, expressed as power in W. */
public final class EnergyConsumption {

    private static final long WINDOW_NANOS = 1_000_000_000L;

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long joules;

    public void record(final int consumedJoules) {
        final long now = System.nanoTime();
        expire(now);
        if (consumedJoules > 0) {
            this.samples.addLast(new Sample(now, consumedJoules));
            this.joules += consumedJoules;
        }
    }

    public long getWatts() {
        expire(System.nanoTime());
        return this.joules;
    }

    private void expire(final long now) {
        while (!this.samples.isEmpty() && now - this.samples.getFirst().timeNanos() >= WINDOW_NANOS) {
            this.joules -= this.samples.removeFirst().joules();
        }
    }

    private record Sample(long timeNanos, int joules) {
    }
}
