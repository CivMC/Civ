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
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public class RefinedFuelGenerator implements FuelGenerator {

    public static final Material TYPE = Material.BLAST_FURNACE;
    public static final String CUSTOM_ITEM = "refined_fuel_generator";

    public static final int BASE_ELECTRICITY_UNITS_PER_FUEL = 64 * 5 * 10 * 20;
    private static final int POWER_CAP = 256 * 8;
    private static final int IDLE_BURN_WATTS = 128; // Placeholder balance value
    //public static final long WARMUP_MILLIS = 15 * 60 * 1000L;
    public static final long WARMUP_MILLIS = 15 * 1000L; // For testing

    private final UUID id;
    private final int electricityUnitsPerFuel;
    private int fuelUnits;
    private long turnedOnAt;
    private final EnergyConsumption consumption = new EnergyConsumption();

    public RefinedFuelGenerator(final @NotNull UUID id, final int fuelUnits, final long turnedOnAt, final int electricityUnitsPerFuel) {
        this.id = id;
        this.fuelUnits = fuelUnits;
        this.turnedOnAt = turnedOnAt;
        this.electricityUnitsPerFuel = electricityUnitsPerFuel;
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
        if (!isOn()) {
            this.turnedOnAt = System.currentTimeMillis();
        }
    }

    @Override
    public void turnOff() {
        this.turnedOnAt = 0;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> meta.itemName(Component.text("Infused Fuel Generator", NamedTextColor.AQUA)));
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public @NotNull String getFuelName() {
        return "infused fuel";
    }

    @Override
    public @NotNull ItemStack createFuelItem() {
        return Fuel.createInfusedFuel();
    }

    @Override
    public boolean isFuel(final @NotNull ItemStack item) {
        return Fuel.isInfusedFuel(item);
    }

    @Override
    public int getElectricityUnitsPerFuel() {
        return this.electricityUnitsPerFuel;
    }

    @Override
    public int getIdleBurnWatts() {
        return IDLE_BURN_WATTS;
    }

    @Override
    public boolean burnIdleFuel() {
        final int joules = Math.min(this.fuelUnits, IDLE_BURN_WATTS);
        if (joules <= 0 || !isOn()) {
            return false;
        }
        drainEnergy(joules);
        return true;
    }

    @Override
    public int addFuel(final int fuel) {
        final int accepted = Math.min(Math.max(0, fuel), getRemainingFuelCapacity());
        this.fuelUnits += accepted * this.electricityUnitsPerFuel;
        return accepted;
    }

    @Override
    public int getStoredEnergyJoules() {
        return this.fuelUnits;
    }

    @Override
    public boolean removeFuel(final int fuel) {
        if (fuel < 0 || fuel > this.fuelUnits / this.electricityUnitsPerFuel) {
            return false;
        }
        this.fuelUnits -= fuel * this.electricityUnitsPerFuel;
        if (this.fuelUnits == 0) {
            turnOff();
        }
        return true;
    }

    @Override
    public @NotNull UUID getId() {
        return this.id;
    }

    @Override
    public int getElectricityAvailable() {
        return isActive() ? this.fuelUnits : 0;
    }

    @Override
    public long getConsumptionWatts() {
        return this.consumption.getWatts();
    }

    @Override
    public int getMaxPowerPerTick() {
        return !isActive() || this.fuelUnits == 0 ? 0 : POWER_CAP;
    }

    @Override
    public boolean consumeElectricity(final int units) {
        if ((units > 0 && !isActive()) || this.fuelUnits < units) {
            return false;
        }
        drainEnergy(units);
        this.consumption.record(units);
        return true;
    }

    private void drainEnergy(final int joules) {
        this.fuelUnits -= joules;
        if (this.fuelUnits == 0) {
            turnOff();
        }
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        return obj instanceof RefinedFuelGenerator generator && Objects.equals(generator.id, this.id);
    }

    @Override
    public int hashCode() {
        return this.id.hashCode();
    }
}
