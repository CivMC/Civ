package net.civmc.zorweth.electricity.data;

import java.util.UUID;

import net.civmc.zorweth.electricity.ElectricityManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

/**
 * Connects an electricity network to a factory or capacitor
 */
public class ElectricConnector implements ElectricNetworkComponent {

    public static final Material TYPE = Material.TRIPWIRE_HOOK;
    public static final String CUSTOM_ITEM = "electricity_connector";

    private final UUID uuid;

    public ElectricConnector(UUID uuid) {
        this.uuid = uuid;
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(TYPE);
        item.editMeta(meta -> meta.itemName(Component.text("Electric Connector", NamedTextColor.AQUA)));
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Nullable
    public static ElectricityNode getConnected(ElectricityManager manager, Location location) {
        Block block = location.getBlock();
        for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
            Block relative = block.getRelative(face);
            if (relative.getType() == ElectricConnector.TYPE) {
                ElectricityNode node = manager.getNode(relative.getLocation());
                if (node != null && node.getComponent() instanceof ElectricConnector) {
                    return node;
                }
            }
        }

        return null;
    }

    @Override
    public UUID getId() {
        return this.uuid;
    }
}
