package net.civmc.zorweth.electricity.data;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import net.civmc.zorweth.electricity.ElectricityManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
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
        item.editMeta(meta -> {
            meta.itemName(Component.text("Electric Connector", NamedTextColor.AQUA));
            meta.lore(List.of(
                Component.text("Place on the side of a factory furnace or oxygen bastion", NamedTextColor.WHITE),
                Component.text("to connect it to an electricity network", NamedTextColor.WHITE)
            ));
        });
        CustomItem.registerCustomItem(CUSTOM_ITEM, item);
    }

    @Nullable
    public static ElectricityNode getConnected(ElectricityManager manager, Location location) {
        return getConnected(manager, location, node -> true);
    }

    public static @Nullable ElectricityNode getConnected(final @NotNull ElectricityManager manager,
                                                          final @NotNull Location location,
                                                          final @NotNull Predicate<ElectricityNode> filter) {
        Block block = location.getBlock();
        for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
            final Block relative = block.getRelative(face);
            final Location relativeLocation = relative.getLocation();
            if (relativeLocation.isChunkLoaded() && relative.getType() == ElectricConnector.TYPE) {
                final ElectricityNode node = manager.getNode(relativeLocation);
                if (node != null && node.getComponent() instanceof ElectricConnector && filter.test(node)) {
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
