package net.civmc.zorweth.electricity.data;

import java.util.Objects;
import java.util.UUID;
import net.civmc.zorweth.electricity.EnergyConsumption;
import net.civmc.zorweth.mechanics.Fuel;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public class OilGenerator implements FuelGenerator {

    public static final Material TYPE = Material.BLAST_FURNACE;
    public static final String CUSTOM_ITEM = "oil_generator";

    // TODO make this higher on zorweth
    private static final int ELECTRICITY_UNITS_PER_OIL = 64 * 10 * 20;
    private static final int POWER_CAP = 64 * 8;
//    public static final long WARMUP_MILLIS = 15 * 60 * 1000L;
    public static final long WARMUP_MILLIS = 15 * 1000L; // For testing

    private final UUID id;
    private int oilUnits;
    private long turnedOnAt;
    private final EnergyConsumption consumption = new EnergyConsumption();

    public OilGenerator(final @NotNull UUID id) {
        this(id, 0);
    }

    public OilGenerator(final @NotNull UUID id, final int oilUnits) {
        this(id, oilUnits, 0);
    }

    public OilGenerator(final @NotNull UUID id, final int oilUnits, final long turnedOnAt) {
        this.id = id;
        this.oilUnits = oilUnits;
        this.turnedOnAt = turnedOnAt;
    }

    @Override
    public long getTurnedOnAt() {
        return this.turnedOnAt;
    }

    @Override
    public long getWarmupMillis() {
        return WARMUP_MILLIS;
    }

    @Override
    public boolean isOn() {
        return this.turnedOnAt != 0;
    }

    @Override
    public boolean isActive() {
        return isOn() && System.currentTimeMillis() - this.turnedOnAt >= WARMUP_MILLIS;
    }

    @Override
    public void turnOn() {
        // TODO requires oxygen in build generator recipe
        if (!isOn()) {
            this.turnedOnAt = System.currentTimeMillis();
        }
    }

    @Override
    public void turnOff() {
        this.turnedOnAt = 0;
    }

    public boolean removeOil(final int oil) {
        final int units = oil * ELECTRICITY_UNITS_PER_OIL;
        if (oil < 0 || this.oilUnits < units) {
            return false;
        }
        this.oilUnits -= units;
        if (this.oilUnits == 0) {
            turnOff();
        }
        return true;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> meta.itemName(Component.text("Oil Generator", NamedTextColor.AQUA)));
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public @NotNull String getFuelName() {
        return "crude oil";
    }

    @Override
    public @NotNull ItemStack createFuelItem() {
        return Fuel.createCrudeOil();
    }

    @Override
    public boolean isFuel(final @NotNull ItemStack item) {
        return Fuel.isCrudeOil(item);
    }

    @Override
    public int getStoredEnergyJoules() {
        return this.oilUnits;
    }

    @Override
    public int getElectricityUnitsPerFuel() {
        return ELECTRICITY_UNITS_PER_OIL;
    }

    @Override
    public int addFuel(final int fuel) {
        final int accepted = Math.min(Math.max(0, fuel), getRemainingFuelCapacity());
        this.oilUnits += accepted * ELECTRICITY_UNITS_PER_OIL;
        return accepted;
    }

    @Override
    public boolean removeFuel(final int fuel) {
        return removeOil(fuel);
    }

    @Override
    public @NotNull UUID getId() {
        return this.id;
    }

    @Override
    public int getElectricityAvailable() {
        return isActive() ? this.oilUnits : 0;
    }

    @Override
    public long getConsumptionWatts() {
        return this.consumption.getWatts();
    }

    @Override
    public int getMaxPowerPerTick() {
        return !isActive() || this.oilUnits == 0 ? 0 : POWER_CAP;
    }

    @Override
    public boolean consumeElectricity(int units) {
        if ((units > 0 && !isActive()) || this.oilUnits < units) {
            return false;
        }
        this.oilUnits -= units;
        this.consumption.record(units);
        if (this.oilUnits == 0) {
            turnOff();
        }
        return true;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof OilGenerator g && Objects.equals(g.id, this.id);
    }

    @Override
    public int hashCode() {
        return this.id.hashCode();
    }
}
