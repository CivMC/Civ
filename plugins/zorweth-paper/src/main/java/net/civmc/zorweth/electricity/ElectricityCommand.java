package net.civmc.zorweth.electricity;

import co.aikar.commands.BaseCommand;
import co.aikar.commands.annotation.CommandAlias;
import co.aikar.commands.annotation.CommandPermission;
import co.aikar.commands.annotation.Default;
import co.aikar.commands.annotation.Description;
import co.aikar.commands.annotation.Subcommand;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

@CommandAlias("electricity")
@CommandPermission("zorweth.admin")
public final class ElectricityCommand extends BaseCommand {

    private final ElectricityManager electricityManager;

    public ElectricityCommand(final @NotNull ElectricityManager electricityManager) {
        this.electricityManager = electricityManager;
    }

    @Default
    public void usage(final @NotNull CommandSender sender) {
        sender.sendMessage(Component.text("Usage: /electricity dump", NamedTextColor.RED));
    }

    @Subcommand("dump")
    @Description("Dump tracked electricity networks and their connected components")
    public void dump(final @NotNull CommandSender sender) {
        final Set<ElectricityNetwork> networks = this.electricityManager.getNetworks();
        sender.sendMessage(Component.text("Electricity networks currently tracked: " + networks.size(), NamedTextColor.AQUA));
        int index = 0;
        for (final ElectricityNetwork network : networks) {
            sender.sendMessage(Component.text("Network " + ++index + ": " + network.getNodes().size()
                + " components, " + network.getGenerators().size() + " generators", NamedTextColor.AQUA));
            dumpNodes(sender, network.getNodes());
        }

        final List<ElectricityNode> unconnected = this.electricityManager.getUnconnectedNodes();
        sender.sendMessage(Component.text("Nodes without a network: " + unconnected.size(), NamedTextColor.AQUA));
        dumpNodes(sender, unconnected);
    }

    private void dumpNodes(final @NotNull CommandSender sender, final @NotNull Collection<ElectricityNode> nodes) {
        final List<ElectricityNode> sorted = new ArrayList<>(nodes);
        sorted.sort(Comparator.comparing((ElectricityNode node) -> node.getLocation().getWorld().getName())
            .thenComparingInt(node -> node.getLocation().getBlockX())
            .thenComparingInt(node -> node.getLocation().getBlockY())
            .thenComparingInt(node -> node.getLocation().getBlockZ()));
        for (final ElectricityNode node : sorted) {
            final Location location = node.getLocation();
            sender.sendMessage(Component.text("  " + node.getComponent().getClass().getSimpleName()
                + " at " + location.getWorld().getName() + " " + location.getBlockX() + " "
                + location.getBlockY() + " " + location.getBlockZ() + " | group: "
                + (node.getGroup() == null ? "<none>" : node.getGroup()), NamedTextColor.GRAY));
        }
    }
}
