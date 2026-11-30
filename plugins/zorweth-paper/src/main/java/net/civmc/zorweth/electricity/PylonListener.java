package net.civmc.zorweth.electricity;

import java.util.ArrayList;
import java.util.List;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricPylon;
import net.civmc.zorweth.electricity.data.ElectricityConsumptionComponent;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.HoverpackTransmitter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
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

public final class PylonListener implements Listener {

    private final ZorwethPlugin plugin;
    private final ElectricityManager electricityManager;

    public PylonListener(final @NotNull ZorwethPlugin plugin, final @NotNull ElectricityManager electricityManager) {
        this.plugin = plugin;
        this.electricityManager = electricityManager;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerInteract(final @NotNull PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        final Block block = event.getClickedBlock();
        if (block == null || (block.getType() != ElectricPylon.TYPE && block.getType() != HoverpackTransmitter.TYPE)) {
            return;
        }
        final ElectricityNode node = this.electricityManager.getNode(block.getLocation());
        if (node == null || !(node.getComponent() instanceof ElectricPylon
            || node.getComponent() instanceof HoverpackTransmitter)) {
            return;
        }

        event.setCancelled(true);
        open(event.getPlayer(), node);
    }

    private void open(final @NotNull Player player, final @NotNull ElectricityNode node) {
        if (!ElectricityPermissions.canView(player, node)) {
            player.sendMessage(Component.text("You do not have permission to view this electricity network.", NamedTextColor.RED));
            return;
        }
        final ClickableInventory inventory = new ClickableInventory(9, "Electricity Network");
        inventory.setSlot(new DecorationStack(createStatus(node)), 4);
        final BukkitTask task = new BukkitRunnable() {
            @Override
            public void run() {
                if (!refresh(player, node, inventory)) {
                    cancel();
                }
            }
        }.runTaskTimer(this.plugin, 20L, 20L);
        inventory.setOnClose(task::cancel);
        inventory.showInventory(player);
    }

    private boolean refresh(final @NotNull Player player, final @NotNull ElectricityNode node,
                            final @NotNull ClickableInventory inventory) {
        if (!player.getOpenInventory().getTopInventory().equals(inventory.getInventory())) {
            return false;
        }
        if (this.electricityManager.getNode(node.getLocation()) != node || !ElectricityPermissions.canView(player, node)) {
            player.closeInventory();
            return false;
        }
        inventory.setSlot(new DecorationStack(createStatus(node)), 4);
        return true;
    }

    private @NotNull ItemStack createStatus(final @NotNull ElectricityNode node) {
        final ElectricityNetwork network = this.electricityManager.getNetwork(node);
        final List<Component> lore = new ArrayList<>();
        if (network == null) {
            final String message = node.getComponent() instanceof HoverpackTransmitter
                ? "Reinforce this transmitter and connect it to a pylon."
                : "Reinforce this pylon to connect it to a network.";
            lore.add(Component.text(message, NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
        } else {
            lore.add(Component.text("Stored energy: " + ElectricityFormatting.energy(network.getStoredEnergyJoules()), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Consumption: " + ElectricityFormatting.power(network.getConsumptionWatts()), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("Capacity: " + ElectricityFormatting.power(network.getCapacityWatts()), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        }
        if (node.getComponent() instanceof ElectricityConsumptionComponent consumer) {
            lore.add(Component.empty());
            lore.add(Component.text("Transmitter consumption: "
                + ElectricityFormatting.power(consumer.getConsumptionWatts()), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        }
        final ItemStack status = new ItemStack(Material.OAK_SIGN);
        status.editMeta(meta -> {
            meta.displayName(Component.text("Energy Usage", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
        });
        return status;
    }
}
