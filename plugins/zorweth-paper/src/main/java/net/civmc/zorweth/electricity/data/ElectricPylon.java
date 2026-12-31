package net.civmc.zorweth.electricity.data;

import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

/**
 * Connects an electricity network to a factory
 */
public class ElectricPylon implements ElectricNetworkComponent {

    public static final int RANGE = 12;
    public static final Material TYPE = Material.WAXED_LIGHTNING_ROD;
    public static final String CUSTOM_ITEM = "electricity_pylon";

    private final UUID uuid;

    public ElectricPylon(UUID uuid) {
        this.uuid = uuid;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> meta.itemName(Component.text("Electricity Pylon", NamedTextColor.AQUA)));
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Override
    public UUID getId() {
        return this.uuid;
    }
}
