package net.civmc.zorweth.electricity.data;

import java.util.List;
import java.util.UUID;
import net.civmc.zorweth.electricity.EnergyConsumption;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public class HoverpackTransmitter implements ElectricityConsumptionComponent {

    public static final Material TYPE = Material.HEAVY_CORE;
    public static final String CUSTOM_ITEM = "hoverpack_transmitter";

    private final UUID uuid;
    private final EnergyConsumption consumption = new EnergyConsumption();

    public HoverpackTransmitter(UUID uuid) {
        this.uuid = uuid;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> {
            meta.itemName(Component.text("Hoverpack Transmitter", NamedTextColor.YELLOW));
            meta.lore(List.of(Component.text("Provides electricity to nearby players with hoverpacks", NamedTextColor.WHITE)));
        });
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public UUID getId() {
        return this.uuid;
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
