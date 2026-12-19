package net.civmc.zorweth.electricity.data;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.civmc.zorweth.electricity.EnergyConsumption;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class ElectricCapacitor implements ElectricGenerator {

    public static final Material TYPE = Material.OBSERVER;
    public static final String CUSTOM_ITEM = "electricity_capacitor";
    public static final int POWER_PER_TICK = 128;
    private static final int CAPACITY_JOULES = POWER_PER_TICK * 20 * 5;

    private final UUID id;
    private final EnergyConsumption charging = new EnergyConsumption();
    private final EnergyConsumption consumption = new EnergyConsumption();
    private @Nullable Link link;
    private int storedJoules;
    private long lifetimeConsumptionJoules;

    public ElectricCapacitor(final @NotNull UUID id) {
        this(id, null, 0, 0);
    }

    public ElectricCapacitor(final @NotNull UUID id, final @Nullable Link link, final int storedJoules,
                             final long lifetimeConsumptionJoules) {
        this.id = id;
        this.link = link;
        this.storedJoules = storedJoules;
        this.lifetimeConsumptionJoules = lifetimeConsumptionJoules;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> {
            meta.itemName(Component.text("Electric Capacitor", NamedTextColor.AQUA));
            meta.lore(List.of(
                Component.text("Input: observer face. Output: red dot.", NamedTextColor.WHITE),
                Component.text("Reinforce the capacitor and input connector to the same group.", NamedTextColor.WHITE),
                Component.text("Reinforce the output connector to a different group.", NamedTextColor.WHITE),
                Component.text("Right-click with an empty hand to view power stats.", NamedTextColor.WHITE)));
        });
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public @NotNull UUID getId() {
        return this.id;
    }

    public @Nullable Link getLink() {
        return this.link;
    }

    public boolean setLink(final @Nullable Link link) {
        if (Objects.equals(this.link, link)) {
            return false;
        }
        this.link = link;
        this.storedJoules = 0;
        return true;
    }

    public int getChargeRequest() {
        return Math.min(CAPACITY_JOULES - this.storedJoules, POWER_PER_TICK * 20);
    }

    public void charge(final int joules) {
        this.storedJoules += joules;
        this.lifetimeConsumptionJoules += joules;
        this.charging.record(joules);
    }

    public long getLifetimeConsumptionJoules() {
        return this.lifetimeConsumptionJoules;
    }

    public long getChargingWatts() {
        return this.charging.getWatts();
    }

    public int getStorageCapacityJoules() {
        return CAPACITY_JOULES;
    }

    @Override
    public int getStoredEnergyJoules() {
        return this.storedJoules;
    }

    @Override
    public long getConsumptionWatts() {
        return this.consumption.getWatts();
    }

    @Override
    public int getMaxPowerPerTick() {
        return this.storedJoules == 0 ? 0 : POWER_PER_TICK;
    }

    @Override
    public int getElectricityAvailable() {
        return this.storedJoules;
    }

    @Override
    public boolean consumeElectricity(final int joules) {
        if (joules < 0 || joules > this.storedJoules) {
            return false;
        }
        this.storedJoules -= joules;
        this.consumption.record(joules);
        return true;
    }

    public record Link(@NotNull UUID input, @NotNull UUID output) {
    }
}
