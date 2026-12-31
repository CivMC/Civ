package net.civmc.zorweth.electricity.data;

import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class RailCleaner implements ElectricNetworkComponent {

    public static final int RANGE = 16;
    public static final String CUSTOM_ITEM = "rail_cleaner";

    private final UUID id;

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
}
