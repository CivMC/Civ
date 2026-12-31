package net.civmc.zorweth.electricity;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricCapacitor;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricNetworkComponent;
import net.civmc.zorweth.electricity.data.ElectricPylon;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.HoverpackTransmitter;
import net.civmc.zorweth.electricity.data.InfinityGenerator;
import net.civmc.zorweth.electricity.data.RailCleaner;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.data.Directional;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.citadel.Citadel;
import vg.civcraft.mc.citadel.events.ReinforcementCreationEvent;
import vg.civcraft.mc.citadel.events.ReinforcementDestructionEvent;
import vg.civcraft.mc.citadel.events.ReinforcementGroupChangeEvent;
import vg.civcraft.mc.citadel.model.Reinforcement;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockDataObjectLoadStatus;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleDataObject;
import vg.civcraft.mc.namelayer.group.Group;

public final class ElectricBlockListener implements Listener {

    private static final Map<String, CreateNode> CUSTOM_ITEM_NODES = new HashMap<>();
    private static final Map<Class<? extends ElectricNetworkComponent>, String> NODES_CUSTOM_ITEM = new HashMap<>();

    static {
        CUSTOM_ITEM_NODES.put(ElectricPylon.CUSTOM_ITEM, () -> new ElectricPylon(UUID.randomUUID()));
        NODES_CUSTOM_ITEM.put(ElectricPylon.class, ElectricPylon.CUSTOM_ITEM);
        CUSTOM_ITEM_NODES.put(ElectricConnector.CUSTOM_ITEM, () -> new ElectricConnector(UUID.randomUUID()));
        NODES_CUSTOM_ITEM.put(ElectricConnector.class, ElectricConnector.CUSTOM_ITEM);
        CUSTOM_ITEM_NODES.put(ElectricCapacitor.CUSTOM_ITEM, () -> new ElectricCapacitor(UUID.randomUUID()));
        NODES_CUSTOM_ITEM.put(ElectricCapacitor.class, ElectricCapacitor.CUSTOM_ITEM);
        CUSTOM_ITEM_NODES.put(HoverpackTransmitter.CUSTOM_ITEM, () -> new HoverpackTransmitter(UUID.randomUUID()));
        NODES_CUSTOM_ITEM.put(HoverpackTransmitter.class, HoverpackTransmitter.CUSTOM_ITEM);
        CUSTOM_ITEM_NODES.put(RailCleaner.CUSTOM_ITEM, () -> new RailCleaner(UUID.randomUUID()));
        NODES_CUSTOM_ITEM.put(RailCleaner.class, RailCleaner.CUSTOM_ITEM);
        CUSTOM_ITEM_NODES.put(InfinityGenerator.CUSTOM_ITEM, () -> new InfinityGenerator(UUID.randomUUID()));
        NODES_CUSTOM_ITEM.put(InfinityGenerator.class, InfinityGenerator.CUSTOM_ITEM);
        // Fuel generators are factory components, not placeable items.
    }

    private interface CreateNode {
        ElectricNetworkComponent create();
    }

    private final ZorwethPlugin plugin;

    public ElectricBlockListener(final @NotNull ZorwethPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(final @NotNull BlockPlaceEvent event) {
        String key = CustomItem.getCustomItemKey(event.getItemInHand());
        if (key == null) {
            return;
        }
        CreateNode createNode = CUSTOM_ITEM_NODES.get(key);
        if (createNode == null) {
            return;
        }
        if (ElectricCapacitor.CUSTOM_ITEM.equals(key)
            && event.getBlockPlaced().getBlockData() instanceof Directional observer
            && observer.getFacing().getModY() != 0) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("Place the capacitor facing sideways.", NamedTextColor.RED));
            return;
        }
        final BlockDataObjectLoadStatus<SimpleDataObject> status =
            plugin.getChunkMetaView().getIfLoaded(event.getBlockPlaced());
        if (status == null) {
            return;
        }

        if (!status.isLoaded) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("Electricity data is not ready here. Try again shortly.", NamedTextColor.RED));
            return;
        }
        if (status.data != null) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Component.text("An electricity component already exists here.", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlaced(final @NotNull BlockPlaceEvent event) {
        if (!event.canBuild()) {
            return;
        }
        String key = CustomItem.getCustomItemKey(event.getItemInHand());
        if (key == null) {
            return;
        }
        CreateNode createNode = CUSTOM_ITEM_NODES.get(key);
        if (createNode == null) {
            return;
        }
        final Location location = event.getBlockPlaced().getLocation();
        final Reinforcement reinforcement = Citadel.getInstance().getReinforcementManager()
            .getReinforcementIfLoaded(location);
        final Group group = reinforcement == null ? null : reinforcement.getGroup();
        final ElectricityNode node = new ElectricityNode(location, true, createNode.create(), group == null ? null : group.getName());
        plugin.getChunkMetaView().put(node);
        plugin.getElectricityManager().addNode(node);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onReinforced(final @NotNull ReinforcementCreationEvent event) {
        final Location location = event.getReinforcement().getLocation();
        final Group group = event.getReinforcement().getGroup();
        final String groupName = group == null ? null : group.getName();
        // Placement may not have created the electricity node yet.
        Bukkit.getScheduler().runTask(this.plugin, () -> updateGroup(location, groupName));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGroupChanged(final @NotNull ReinforcementGroupChangeEvent event) {
        updateGroup(event.getReinforcement().getLocation(), event.getNewGroup().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onReinforcementDestroyed(final @NotNull ReinforcementDestructionEvent event) {
        updateGroup(event.getReinforcement().getLocation(), null);
    }

    private void updateGroup(final @NotNull Location location, final @Nullable String group) {
        final ElectricityManager manager = plugin.getElectricityManager();
        final ElectricityNode loadedNode = getNode(location);
        final ElectricityNode node = loadedNode != null ? loadedNode : manager.getNode(location);
        if (node == null || Objects.equals(node.getGroup(), group)) {
            return;
        }
        manager.invalidateCapacitorLinks(node);
        manager.removeNode(node);
        node.setGroup(group);
        manager.addNode(node);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(final @NotNull BlockBreakEvent event) {
        final Block block = event.getBlock();
        final ElectricityNode node = getNode(block.getLocation());
        if (node != null) {
            if (node.getComponent() instanceof ElectricCapacitor
                && plugin.getElectricityManager().hasMountedConnector(block)) {
                event.setCancelled(true);
                event.getPlayer().sendMessage(Component.text("Remove the Electric Connectors first.", NamedTextColor.RED));
                return;
            }
            event.setDropItems(false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBroken(final @NotNull BlockBreakEvent event) {
        final ElectricityNode node = getNode(event.getBlock().getLocation());
        if (node == null) {
            return;
        }
        ElectricNetworkComponent component = node.getComponent();
        plugin.getElectricityManager().invalidateCapacitorLinks(node);
        plugin.getChunkMetaView().remove(node);
        plugin.getElectricityManager().removeNode(node);
        String item = NODES_CUSTOM_ITEM.get(component.getClass());
        if (item == null) {
            return;
        }
        if (event.getPlayer().getGameMode() != GameMode.CREATIVE) {
            event.getBlock().getWorld().dropItemNaturally(event.getBlock().getLocation().add(0.5, 0.5, 0.5),
                CustomItem.getCustomItem(item));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCapacitorRedstone(final @NotNull BlockRedstoneEvent event) {
        if (event.getNewCurrent() > 0 && event.getBlock().getType() == ElectricCapacitor.TYPE) {
            final ElectricityNode node = getNode(event.getBlock().getLocation());
            if (node != null && node.getComponent() instanceof ElectricCapacitor) {
                event.setNewCurrent(0);
            }
        }
    }

    private @Nullable ElectricityNode getNode(final @NotNull Location location) {
        BlockDataObjectLoadStatus<SimpleDataObject> ifLoaded = plugin.getChunkMetaView().getIfLoaded(location);
        if (ifLoaded == null) {
            return null;
        }
        final SimpleDataObject data = ifLoaded.data;
        if (data instanceof ElectricityNode node) {
            return node;
        }
        return null;
    }
}
