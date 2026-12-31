package net.civmc.zorweth.electricity;

import com.github.davidmoten.rtree2.Entry;
import com.github.davidmoten.rtree2.RTree;
import com.github.davidmoten.rtree2.geometry.Point;
import com.github.davidmoten.rtree2.geometry.internal.PointDouble;
import com.github.davidmoten.rtree2.geometry.internal.RectangleDouble;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.civmc.zorweth.electricity.data.ElectricCapacitor;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricPylon;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.FuelGenerator;
import net.civmc.zorweth.electricity.data.HoverpackTransmitter;
import net.civmc.zorweth.electricity.data.RailCleaner;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.world.locations.RTreeUtils;

public class ElectricityManager {

    private static final List<BlockFace> HORIZONTAL_FACES =
        List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    private final Map<UUID, RTree<ElectricityNode, Point>> nodes = new HashMap<>();

    private final Map<ElectricityNode, ElectricityNetwork> networks = new HashMap<>();
    private final Map<ElectricityNode, FuelGenerator> fuelGenerators = new HashMap<>();
    private final Set<ElectricityNode> capacitors = new HashSet<>();
    private final Map<UUID, ElectricityNode> capacitorOutputs = new HashMap<>();

    private RTree<ElectricityNode, Point> getTree(World world) {
        return nodes.computeIfAbsent(world.getUID(), _ -> RTree.star().create());
    }

    private RTree<ElectricityNode, Point> updateTree(World world, Function<RTree<ElectricityNode, Point>, RTree<ElectricityNode, Point>> updateFunction) {
        RTree<ElectricityNode, Point> tree = updateFunction.apply(getTree(world));
        nodes.put(world.getUID(), tree);
        return tree;
    }

    public boolean addNode(ElectricityNode node) {
        RTree<ElectricityNode, Point> updated = updateTree(node.getLocation().getWorld(), tree ->
            tree.add(node, PointDouble.create(node.getLocation().getBlockX(), node.getLocation().getBlockZ())));

        if (node.getComponent() instanceof FuelGenerator generator) {
            this.fuelGenerators.put(node, generator);
        }

        if (node.getComponent() instanceof ElectricCapacitor capacitor) {
            this.capacitors.add(node);
            final ElectricCapacitor.Link link = capacitor.getLink();
            if (link != null) {
                this.capacitorOutputs.put(link.output(), node);
            }
        } else if (node.getComponent() instanceof ElectricPylon) {
            connectFromPylon(node, updated);
        } else {
            connectToPylon(node, updated);
        }

        return true;
    }

    private void connectFromPylon(final @NotNull ElectricityNode node,
                                  final @NotNull RTree<ElectricityNode, Point> tree) {
        final Location location = node.getLocation();
        final ElectricityNetwork network = getOrCreateNetwork(node);
        final List<ElectricityNode> nearbyNonPylons = new ArrayList<>();

        for (final Entry<ElectricityNode, Point> entry : tree.search(RectangleDouble.create(
            location.getBlockX() - ElectricPylon.RANGE,
            location.getBlockZ() - ElectricPylon.RANGE,
            location.getBlockX() + ElectricPylon.RANGE,
            location.getBlockZ() + ElectricPylon.RANGE))) {
            final ElectricityNode nearbyNode = entry.value();
            if (!(nearbyNode != node
                && node.getGroup() != null
                && isPylonNearby(node.getLocation(), nearbyNode.getLocation())
                && Objects.equals(nearbyNode.getGroup(), node.getGroup()))) {
                continue;
            }

            if (nearbyNode.getComponent() instanceof ElectricPylon) {
                mergeNetworks(network, getOrCreateNetwork(nearbyNode));
            } else if (!(nearbyNode.getComponent() instanceof ElectricCapacitor)) {
                nearbyNonPylons.add(nearbyNode);
            }
        }

        final Set<ElectricityNetwork> changedNetworks = new HashSet<>();
        changedNetworks.add(network);
        for (final ElectricityNode nearbyNode : nearbyNonPylons) {
            final ElectricityNetwork source = networks.get(nearbyNode);
            if (source == network) {
                continue;
            }
            if (source == null) {
                network.addNode(nearbyNode);
            } else {
                network.merge(source.splitOff(Set.of(nearbyNode)));
                changedNetworks.add(source);
            }
            networks.put(nearbyNode, network);
        }
        changedNetworks.forEach(ElectricityNetwork::refreshReservations);
    }

    private ElectricityNetwork getOrCreateNetwork(ElectricityNode node) {
        return networks.computeIfAbsent(node, k -> {
            ElectricityNetwork n = new ElectricityNetwork(this::getCapacitorForOutput);
            n.addNode(k);
            return n;
        });
    }

    private void mergeNetworks(ElectricityNetwork target, ElectricityNetwork source) {
        if (source == target) {
            return;
        }
        for (ElectricityNode node : source.getNodes()) {
            networks.put(node, target);
        }
        target.merge(source);
    }

    private boolean isPylonNearby(Location location, Location pylon) {
        int xd = Math.abs(location.getBlockX() - pylon.getBlockX());
        int yd = Math.abs(location.getBlockY() - pylon.getBlockY());
        int zd = Math.abs(location.getBlockZ() - pylon.getBlockZ());
        return xd <= ElectricPylon.RANGE && yd <= ElectricPylon.RANGE && zd <= ElectricPylon.RANGE;
    }

    private void connectToPylon(ElectricityNode node, RTree<ElectricityNode, Point> tree) {
        Location location = node.getLocation();
        for (Entry<ElectricityNode, Point> entry : tree.search(RectangleDouble.create(
            location.x() - ElectricPylon.RANGE,
            location.z() - ElectricPylon.RANGE,
            location.x() + ElectricPylon.RANGE,
            location.z() + ElectricPylon.RANGE))) {
            ElectricityNode nearbyNode = entry.value();
            if (nearbyNode != node
                && node.getGroup() != null
                && isPylonNearby(node.getLocation(), nearbyNode.getLocation())
                && Objects.equals(nearbyNode.getGroup(), node.getGroup())
                && nearbyNode.getComponent() instanceof ElectricPylon) {
                ElectricityNetwork network = getOrCreateNetwork(nearbyNode);
                networks.put(node, network);
                network.addNode(node);
                break;
            }
        }
    }

    public void removeNode(final @NotNull ElectricityNode node) {
        this.fuelGenerators.remove(node);
        if (node.getComponent() instanceof ElectricCapacitor capacitor) {
            this.capacitors.remove(node);
            final ElectricCapacitor.Link link = capacitor.getLink();
            if (link != null) {
                this.capacitorOutputs.remove(link.output(), node);
            }
        }
        final Location location = node.getLocation();
        final RTree<ElectricityNode, Point> tree = updateTree(location.getWorld(), current ->
            current.delete(node, PointDouble.create(location.getBlockX(), location.getBlockZ())));

        final ElectricityNetwork network = networks.remove(node);
        if (network == null) {
            return;
        }
        network.removeNode(node);
        if (!(node.getComponent() instanceof ElectricPylon)) {
            network.refreshReservations();
            return;
        }

        final List<ElectricityNetwork> splits = new ArrayList<>();
        final Set<ElectricityNode> remaining = new HashSet<>(network.getNodes());
        for (final ElectricityNode seed : new ArrayList<>(remaining)) {
            if (!(seed.getComponent() instanceof ElectricPylon) || !remaining.remove(seed)) {
                continue;
            }
            final Set<ElectricityNode> component = new HashSet<>();
            final ArrayDeque<ElectricityNode> pending = new ArrayDeque<>();
            component.add(seed);
            pending.add(seed);
            while (!pending.isEmpty()) {
                final ElectricityNode pylon = pending.removeFirst();
                final Location pylonLocation = pylon.getLocation();
                for (final Entry<ElectricityNode, Point> entry : tree.search(RectangleDouble.create(
                    pylonLocation.getBlockX() - ElectricPylon.RANGE,
                    pylonLocation.getBlockZ() - ElectricPylon.RANGE,
                    pylonLocation.getBlockX() + ElectricPylon.RANGE,
                    pylonLocation.getBlockZ() + ElectricPylon.RANGE))) {
                    final ElectricityNode nearby = entry.value();
                    if (!remaining.contains(nearby)
                        || pylon.getGroup() == null
                        || !Objects.equals(pylon.getGroup(), nearby.getGroup())
                        || !isPylonNearby(pylonLocation, nearby.getLocation())) {
                        continue;
                    }
                    remaining.remove(nearby);
                    component.add(nearby);
                    // Consumers attach to one component, but never connect pylons themselves.
                    if (nearby.getComponent() instanceof ElectricPylon) {
                        pending.addLast(nearby);
                    }
                }
            }
            final ElectricityNetwork split = network.splitOff(component);
            splits.add(split);
            for (final ElectricityNode member : component) {
                networks.put(member, split);
            }
        }
        // Nodes outside every remaining pylon's range are isolated from one another.
        for (final ElectricityNode isolated : remaining) {
            final ElectricityNetwork split = network.splitOff(Set.of(isolated));
            networks.put(isolated, split);
            splits.add(split);
        }
        // Resolve capacitor connections only after both of their ports have their final networks.
        splits.forEach(ElectricityNetwork::refreshReservations);
    }

    private void updateCapacitorLink(final @NotNull ElectricityNode node, final @NotNull ElectricCapacitor capacitor,
                                     final @NotNull ElectricCapacitor.Link link) {
        final ElectricCapacitor.Link previous = capacitor.getLink();
        if (capacitor.setLink(link)) {
            if (previous != null) {
                this.capacitorOutputs.remove(previous.output(), node);
            }
            this.capacitorOutputs.put(link.output(), node);
            node.setDirty();
        }
    }

    public boolean hasMountedConnector(final @NotNull Block block) {
        final Location location = block.getLocation();
        for (final BlockFace face : HORIZONTAL_FACES) {
            if (getCapacitorConnector(location, face) != null) {
                return true;
            }
        }
        return false;
    }

    public void invalidateCapacitorLinks(final @NotNull ElectricityNode changed) {
        if (changed.getComponent() instanceof ElectricConnector connector) {
            final UUID id = connector.getId();
            for (final ElectricityNode node : this.capacitors) {
                if (node.getComponent() instanceof ElectricCapacitor capacitor) {
                    final ElectricCapacitor.Link link = capacitor.getLink();
                    if (link != null && (id.equals(link.input()) || id.equals(link.output()))) {
                        unlinkCapacitor(node, capacitor);
                    }
                }
            }
        }
    }

    private void unlinkCapacitor(final @NotNull ElectricityNode node, final @NotNull ElectricCapacitor capacitor) {
        final ElectricCapacitor.Link link = capacitor.getLink();
        if (link != null) {
            this.capacitorOutputs.remove(link.output(), node);
            capacitor.setLink(null);
            node.setDirty();
        }
    }

    private @Nullable ElectricityNode getCapacitorForOutput(final @NotNull ElectricityNode output) {
        final ElectricityNode node = this.capacitorOutputs.get(output.getComponent().getId());
        if (node == null || !(node.getComponent() instanceof ElectricCapacitor capacitor)) {
            return null;
        }
        final Ports ports = getLinkedPorts(node, capacitor);
        return ports != null && ports.output() == output && getPortNetwork(ports.input()) != null ? node : null;
    }

    private @Nullable Ports getLinkedPorts(final @NotNull ElectricityNode node,
                                            final @NotNull ElectricCapacitor capacitor) {
        final ElectricCapacitor.Link link = capacitor.getLink();
        if (link == null) {
            return null;
        }
        final Ports ports = getCapacitorPorts(node);
        return ports != null && link.equals(ports.toLink()) ? ports : null;
    }

    public @Nullable ElectricityNetwork getPortNetwork(final @NotNull ElectricityNode connector) {
        final ElectricityNetwork network = getNetwork(connector);
        return network != null && network.getNodes().size() > 1 ? network : null;
    }

    public @Nullable ElectricityNode getCapacitorPort(final @NotNull ElectricityNode node, final boolean input) {
        final Location location = node.getLocation();
        final BlockFace front = getCapacitorFacing(location);
        return front == null ? null : getCapacitorConnector(location, input ? front : front.getOppositeFace());
    }

    private @Nullable Ports getCapacitorPorts(final @NotNull ElectricityNode node) {
        final Location location = node.getLocation();
        final BlockFace front = getCapacitorFacing(location);
        if (front == null) {
            return null;
        }
        final ElectricityNode input = getCapacitorConnector(location, front);
        final ElectricityNode output = getCapacitorConnector(location, front.getOppositeFace());
        if (input == null || output == null) {
            return null;
        }
        final String inputGroup = input.getGroup();
        final String outputGroup = output.getGroup();
        if (inputGroup == null || !inputGroup.equals(node.getGroup())
            || outputGroup == null || inputGroup.equals(outputGroup)) {
            return null;
        }
        return new Ports(input, output);
    }

    private @Nullable BlockFace getCapacitorFacing(final @NotNull Location location) {
        if (!location.isWorldLoaded() || !location.isChunkLoaded()) {
            return null;
        }
        final Block block = location.getBlock();
        return block.getType() == ElectricCapacitor.TYPE && block.getBlockData() instanceof Directional observer
            ? observer.getFacing() : null;
    }

    private @Nullable ElectricityNode getCapacitorConnector(final @NotNull Location capacitor,
                                                             final @NotNull BlockFace side) {
        final Location location = capacitor.clone().add(side.getModX(), side.getModY(), side.getModZ());
        if (!location.isChunkLoaded()) {
            return null;
        }
        final ElectricityNode node = getNode(location);
        if (node == null || !(node.getComponent() instanceof ElectricConnector)) {
            return null;
        }
        final Block block = location.getBlock();
        return block.getType() == ElectricConnector.TYPE && block.getBlockData() instanceof Directional hook
            && hook.getFacing() == side ? node : null;
    }

    public @NotNull Set<ElectricityNode> getCapacitors() {
        return Collections.unmodifiableSet(this.capacitors);
    }

    /**
     * Refreshes the capacitor's link and returns its input port if the output is attached to a network.
     */
    public @Nullable ElectricityNode refreshCapacitorChargingPort(final @NotNull ElectricityNode node,
                                                                   final @NotNull ElectricCapacitor capacitor) {
        final Ports ports = getCapacitorPorts(node);
        if (ports == null) {
            return null;
        }
        updateCapacitorLink(node, capacitor, ports.toLink());
        return getPortNetwork(ports.output()) == null ? null : ports.input();
    }

    private record Ports(@NotNull ElectricityNode input, @NotNull ElectricityNode output) {

        private @NotNull ElectricCapacitor.Link toLink() {
            return new ElectricCapacitor.Link(input.getComponent().getId(), output.getComponent().getId());
        }
    }

    public void tickIdleFuel() {
        for (final Map.Entry<ElectricityNode, FuelGenerator> entry : this.fuelGenerators.entrySet()) {
            final FuelGenerator generator = entry.getValue();
            if (!generator.isOn()) {
                continue;
            }
            final ElectricityNode node = entry.getKey();
            final Location location = node.getLocation();
            if (location.isWorldLoaded() && location.isChunkLoaded() && generator.burnIdleFuel()) {
                node.setDirty();
                if (!generator.isOn()) {
                    refreshNetworkReservations(node);
                }
            }
        }
    }

    public void refreshNetworkReservations(final @NotNull ElectricityNode node) {
        final ElectricityNetwork network = getNetwork(node);
        if (network != null) {
            network.refreshReservations();
        }
    }

    public @NotNull Set<ElectricityNetwork> getNetworks() {
        return Set.copyOf(networks.values());
    }

    public @NotNull List<ElectricityNode> getUnconnectedNodes() {
        final List<ElectricityNode> unconnected = new ArrayList<>();
        for (final RTree<ElectricityNode, Point> tree : nodes.values()) {
            for (final Entry<ElectricityNode, Point> entry : tree.entries()) {
                if (!networks.containsKey(entry.value())) {
                    unconnected.add(entry.value());
                }
            }
        }
        return unconnected;
    }

    public ElectricityNetwork getNetwork(ElectricityNode node) {
        if (node.getGroup() == null) {
            return null;
        }
        return networks.get(node);
    }

    public ElectricityNode getNode(Location location) {
        RTree<ElectricityNode, Point> tree = getTree(location.getWorld());
        List<ElectricityNode> results = new ArrayList<>();
        RTreeUtils.searchPoint(tree, location.getBlockX(), location.getBlockZ(), results);
        for (ElectricityNode node : results) {
            if (node.getLocation().equals(location)) {
                return node;
            }
        }

        return null;
    }

    public List<ElectricityNode> getTransmitters(Player player, int range) {
        List<ElectricityNode> transmitters = new ArrayList<>();

        Location location = player.getLocation();
        RTree<ElectricityNode, Point> tree = getTree(location.getWorld());
        for (Entry<ElectricityNode, Point> entry : tree.search(RectangleDouble.create(
            location.x() - range,
            location.z() - range,
            location.x() + range,
            location.z() + range))) {
            ElectricityNode node = entry.value();
            if (node.getComponent() instanceof HoverpackTransmitter
                && node.getLocation().getBlockY() - location.getBlockY() <= range
                && location.getBlockY() - node.getLocation().getBlockY() <= range * 8
                && ElectricityPermissions.canUseHoverpack(player, node)
                && getNetwork(node) != null) {
                transmitters.add(node);
            }
        }

        return transmitters;
    }

    public @NotNull List<ElectricityNode> getRailCleaners(final @NotNull Location location, final int range) {
        final List<ElectricityNode> cleaners = new ArrayList<>();
        final RTree<ElectricityNode, Point> tree = getTree(location.getWorld());
        for (final Entry<ElectricityNode, Point> entry : tree.search(RectangleDouble.create(
            location.getBlockX() - range, location.getBlockZ() - range,
            location.getBlockX() + range, location.getBlockZ() + range))) {
            final ElectricityNode node = entry.value();
            if (node.getComponent() instanceof RailCleaner
                && Math.abs(node.getLocation().getBlockY() - location.getBlockY()) <= range) {
                cleaners.add(node);
            }
        }
        return cleaners;
    }
}
