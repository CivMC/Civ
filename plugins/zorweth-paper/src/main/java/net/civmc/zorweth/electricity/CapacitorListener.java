package net.civmc.zorweth.electricity;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricCapacitor;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.gui.ClickableInventory;
import vg.civcraft.mc.civmodcore.inventory.gui.DecorationStack;

public final class CapacitorListener implements Listener {

    private final ZorwethPlugin plugin;
    private final ElectricityManager electricityManager;

    public CapacitorListener(final @NotNull ZorwethPlugin plugin, final @NotNull ElectricityManager electricityManager) {
        this.plugin = plugin;
        this.electricityManager = electricityManager;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerInteract(final @NotNull PlayerInteractEvent event) {
        final Player player = event.getPlayer();
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK
            || player.isSneaking() || !player.getInventory().getItemInMainHand().isEmpty()) {
            return;
        }
        final Block block = event.getClickedBlock();
        if (block == null || block.getType() != ElectricCapacitor.TYPE) {
            return;
        }
        final ElectricityNode node = this.electricityManager.getNode(block.getLocation());
        if (node == null || !(node.getComponent() instanceof ElectricCapacitor capacitor)) {
            return;
        }
        event.setCancelled(true);
        if (!ElectricityPermissions.canView(player, node)) {
            player.sendMessage(Component.text("You do not have permission to view this capacitor.", NamedTextColor.RED));
            return;
        }
        open(player, node, capacitor);
    }

    private void open(final @NotNull Player player, final @NotNull ElectricityNode node,
                      final @NotNull ElectricCapacitor capacitor) {
        final ClickableInventory inventory = new ClickableInventory(9, "Electric Capacitor");
        updateInventory(player, node, capacitor, inventory);
        final BukkitTask task = new BukkitRunnable() {
            @Override
            public void run() {
                if (!player.getOpenInventory().getTopInventory().equals(inventory.getInventory())) {
                    cancel();
                    return;
                }
                final Location location = node.getLocation();
                if (!location.isWorldLoaded() || !location.isChunkLoaded()
                    || location.getBlock().getType() != ElectricCapacitor.TYPE
                    || electricityManager.getNode(location) != node || !ElectricityPermissions.canView(player, node)) {
                    player.closeInventory();
                    cancel();
                    return;
                }
                updateInventory(player, node, capacitor, inventory);
            }
        }.runTaskTimer(this.plugin, 20L, 20L);
        inventory.setOnClose(task::cancel);
        inventory.showInventory(player);
    }

    private void updateInventory(final @NotNull Player player, final @NotNull ElectricityNode node,
                                 final @NotNull ElectricCapacitor capacitor, final @NotNull ClickableInventory inventory) {
        inventory.setSlot(createSideStatus(player, node, true, capacitor.getChargingWatts()), 2);
        inventory.setSlot(status(ElectricCapacitor.TYPE, "Electric Capacitor", List.of(
            stat("Transfer capacity: " + ElectricityFormatting.power(ElectricCapacitor.POWER_PER_TICK * 20L)),
            stat("Charge: " + capacitor.getStoredEnergyJoules() + " / " + capacitor.getStorageCapacityJoules() + " J"),
            stat("Lifetime consumption: " + ElectricityFormatting.energy(capacitor.getLifetimeConsumptionJoules())))), 4);
        inventory.setSlot(createSideStatus(player, node, false, capacitor.getConsumptionWatts()), 6);
    }

    private @NotNull DecorationStack createSideStatus(final @NotNull Player player, final @NotNull ElectricityNode node,
                                                     final boolean input, final long capacitorWatts) {
        final String title = input ? "Input" : "Output";
        final Material material = input ? Material.LIME_STAINED_GLASS_PANE : Material.RED_STAINED_GLASS_PANE;
        final ElectricityNode connector = this.electricityManager.getCapacitorPort(node, input);
        if (connector == null) {
            return status(material, title, List.of(stat("No Electric Connector mounted.")));
        }
        if (!ElectricityPermissions.canView(player, connector)) {
            return status(material, title, List.of(stat("You do not have permission to view this network.")));
        }
        final ElectricityNetwork network = this.electricityManager.getPortNetwork(connector);
        if (network == null) {
            return status(material, title, List.of(stat("Connector is not attached to a pylon network.")));
        }
        final String transfer = input ? "Capacitor charging draw: " : "Capacitor output draw: ";
        final List<Component> lore = new ArrayList<>(List.of(
            stat("Network draw: " + ElectricityFormatting.power(network.getConsumptionWatts())),
            stat("Available energy: " + ElectricityFormatting.energy(network.getAvailableEnergyJoules())),
            stat(transfer + ElectricityFormatting.power(capacitorWatts))));
        if (input && !Objects.equals(node.getGroup(), connector.getGroup())) {
            lore.add(Component.text("The capacitor must be on the input group.", NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
        }
        return status(material, title, lore);
    }

    private static @NotNull DecorationStack status(final @NotNull Material material, final @NotNull String title,
                                                   final @NotNull List<Component> lore) {
        final ItemStack item = new ItemStack(material);
        item.editMeta(meta -> {
            meta.displayName(Component.text(title, NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return new DecorationStack(item);
    }

    private static @NotNull Component stat(final @NotNull String text) {
        return Component.text(text, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }
}
