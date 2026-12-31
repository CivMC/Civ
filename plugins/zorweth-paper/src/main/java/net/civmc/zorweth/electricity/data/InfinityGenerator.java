package net.civmc.zorweth.electricity.data;

import java.util.List;
import java.util.UUID;
import net.civmc.zorweth.electricity.ElectricityFormatting;
import net.civmc.zorweth.electricity.EnergyConsumption;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class InfinityGenerator implements ElectricGeneratorSource {

    public static final String CUSTOM_ITEM = "infinity_generator";
    private static final int POWER_WATTS = 100_000;

    private final UUID id;
    private final EnergyConsumption consumption = new EnergyConsumption();

    public InfinityGenerator(final @NotNull UUID id) {
        this.id = id;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(Material.SEA_LANTERN);
        item.editMeta(meta -> {
            meta.itemName(Component.text("Infinity Generator", NamedTextColor.AQUA));
            meta.lore(List.of(Component.text("Supplies " + ElectricityFormatting.power(POWER_WATTS)
                + " without fuel.", NamedTextColor.WHITE)));
        });
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public @NotNull UUID getId() {
        return this.id;
    }

    @Override
    public int getStoredEnergyJoules() {
        return 0;
    }

    @Override
    public long getConsumptionWatts() {
        return this.consumption.getWatts();
    }

    @Override
    public int getMaxPowerPerTick() {
        return POWER_WATTS / 20;
    }

    @Override
    public int getElectricityAvailable() {
        return POWER_WATTS * 20;
    }

    @Override
    public boolean consumeElectricity(final int joules) {
        if (joules < 0) {
            return false;
        }
        this.consumption.record(joules);
        return true;
    }
}
