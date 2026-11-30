package net.civmc.zorweth.electricity.data;

import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public class HoverpackTransmitter implements ElectricNetworkComponent {

    public static final Material TYPE = Material.HEAVY_CORE;
    public static final String CUSTOM_ITEM = "hoverpack_transmitter";

    private final UUID uuid;

    public HoverpackTransmitter(UUID uuid) {
        this.uuid = uuid;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> meta.itemName(Component.text("Hoverpack Transmitter", NamedTextColor.YELLOW)));
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public UUID getId() {
        return this.uuid;
    }
}
