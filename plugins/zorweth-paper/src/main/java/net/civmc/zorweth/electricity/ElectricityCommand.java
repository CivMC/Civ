package net.civmc.zorweth.electricity;

import co.aikar.commands.BaseCommand;
import co.aikar.commands.annotation.CommandAlias;
import co.aikar.commands.annotation.CommandPermission;
import co.aikar.commands.annotation.Default;
import co.aikar.commands.annotation.Description;
import co.aikar.commands.annotation.Optional;
import co.aikar.commands.annotation.Subcommand;
import co.aikar.commands.annotation.Syntax;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@CommandAlias("electricity")
@CommandPermission("zorweth.admin")
public final class ElectricityCommand extends BaseCommand {

    private static final Comparator<ElectricityNode> NODE_ORDER =
        Comparator.comparing((ElectricityNode node) -> node.getLocation().getWorld().getName())
            .thenComparingInt(node -> node.getLocation().getBlockX())
            .thenComparingInt(node -> node.getLocation().getBlockY())
            .thenComparingInt(node -> node.getLocation().getBlockZ());

    private final ElectricityManager electricityManager;

    public ElectricityCommand(final @NotNull ElectricityManager electricityManager) {
        this.electricityManager = electricityManager;
    }

    @Default
    public void usage(final @NotNull CommandSender sender) {
        sender.sendMessage(Component.text("Usage: /electricity list or /electricity dump [id]", NamedTextColor.RED));
    }

    @Subcommand("list")
    @Description("List tracked electricity network IDs and one location per network")
    public void list(final @NotNull CommandSender sender) {
        final List<ElectricityNetwork> networks = getSortedNetworks();
        if (networks.isEmpty()) {
            sender.sendMessage(Component.text("No electricity networks are currently tracked.", NamedTextColor.AQUA));
            return;
        }
        for (final ElectricityNetwork network : networks) {
            final ElectricityNode node = network.getNodes().stream().min(NODE_ORDER).orElseThrow();
            sender.sendMessage(Component.text("Network " + network.getId()
                + ": " + formatLocation(node.getLocation()), NamedTextColor.AQUA));
        }
    }

    @Subcommand("dump")
    @Syntax("[id]")
    @Description("Dump all electricity networks or one network by ID")
    public void dump(final @NotNull CommandSender sender, @Optional final @Nullable Integer id) {
        if (id == null) {
            final List<ElectricityNetwork> networks = getSortedNetworks();
            sender.sendMessage(Component.text("Electricity networks currently tracked: " + networks.size(), NamedTextColor.AQUA));
            for (final ElectricityNetwork network : networks) {
                dumpNetwork(sender, network);
            }
            final List<ElectricityNode> unconnected = this.electricityManager.getUnconnectedNodes();
            sender.sendMessage(Component.text("Nodes without a network: " + unconnected.size(), NamedTextColor.AQUA));
            dumpNodes(sender, unconnected);
            return;
        }
        for (final ElectricityNetwork network : this.electricityManager.getNetworks()) {
            if (network.getId() != id) {
                continue;
            }
            dumpNetwork(sender, network);
            return;
        }
        sender.sendMessage(Component.text("No electricity network with ID " + id
            + ". Use /electricity list to see current IDs.", NamedTextColor.RED));
    }

    private @NotNull List<ElectricityNetwork> getSortedNetworks() {
        final List<ElectricityNetwork> networks = new ArrayList<>(this.electricityManager.getNetworks());
        networks.sort(Comparator.comparingInt(ElectricityNetwork::getId));
        return networks;
    }

    private void dumpNetwork(final @NotNull CommandSender sender, final @NotNull ElectricityNetwork network) {
        sender.sendMessage(Component.text("Network " + network.getId() + ": " + network.getNodes().size()
            + " components, " + network.getGenerators().size() + " generators", NamedTextColor.AQUA));
        dumpNodes(sender, network.getNodes());
    }

    private void dumpNodes(final @NotNull CommandSender sender, final @NotNull Collection<ElectricityNode> nodes) {
        final List<ElectricityNode> sorted = new ArrayList<>(nodes);
        sorted.sort(NODE_ORDER);
        for (final ElectricityNode node : sorted) {
            sender.sendMessage(Component.text("  " + node.getComponent().getClass().getSimpleName()
                + " at " + formatLocation(node.getLocation()) + " | group: "
                + (node.getGroup() == null ? "<none>" : node.getGroup()), NamedTextColor.GRAY));
        }
    }

    private static @NotNull String formatLocation(final @NotNull Location location) {
        return location.getWorld().getName() + " " + location.getBlockX() + " "
            + location.getBlockY() + " " + location.getBlockZ();
    }
}
