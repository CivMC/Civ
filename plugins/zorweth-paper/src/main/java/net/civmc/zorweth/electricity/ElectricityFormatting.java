package net.civmc.zorweth.electricity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.jetbrains.annotations.NotNull;

public final class ElectricityFormatting {

    private ElectricityFormatting() {
    }

    public static @NotNull String energy(final long joules) {
        return format(joules, "J");
    }

    public static @NotNull String power(final long watts) {
        return format(watts, "W");
    }

    private static @NotNull String format(final long value, final @NotNull String unit) {
        if (value >= -10_000 && value <= 10_000) {
            return value + " " + unit;
        }
        return BigDecimal.valueOf(value, 3).setScale(2, RoundingMode.HALF_UP)
            .stripTrailingZeros().toPlainString() + " k" + unit;
    }
}
