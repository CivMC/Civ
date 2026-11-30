package net.civmc.zorweth.electricity.data;

import java.util.UUID;
import net.civmc.zorweth.electricity.EnergyConsumption;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class RailCleaner implements ElectricityConsumptionComponent {

    public static final String CUSTOM_ITEM = "rail_cleaner";

    private final UUID id;
    private final EnergyConsumption consumption = new EnergyConsumption();

    public RailCleaner(final @NotNull UUID id) {
        this.id = id;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(Material.WAXED_COPPER_BULB);
        item.editMeta(meta -> meta.itemName(Component.text("Rail Cleaner", NamedTextColor.YELLOW)));
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public @NotNull UUID getId() {
        return this.id;
    }

    @Override
    public void recordConsumption(final int joules) {
        this.consumption.record(joules);
    }

    @Override
    public long getConsumptionWatts() {
        return this.consumption.getWatts();
    }
}
