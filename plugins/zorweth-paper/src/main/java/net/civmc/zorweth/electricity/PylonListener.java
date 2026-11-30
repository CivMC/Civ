package net.civmc.zorweth.electricity;

import java.util.List;
import net.civmc.zorweth.electricity.data.ElectricPylon;
import net.civmc.zorweth.electricity.data.ElectricityNode;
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
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.gui.Clickable;
import vg.civcraft.mc.civmodcore.inventory.gui.ClickableInventory;
import vg.civcraft.mc.civmodcore.inventory.gui.DecorationStack;

public final class PylonListener implements Listener {

    private final ElectricityManager electricityManager;

    public PylonListener(final @NotNull ElectricityManager electricityManager) {
        this.electricityManager = electricityManager;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerInteract(final @NotNull PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        final Block block = event.getClickedBlock();
        if (block == null || block.getType() != ElectricPylon.TYPE) {
            return;
        }
        final ElectricityNode node = this.electricityManager.getNode(block.getLocation());
        if (node == null || !(node.getComponent() instanceof ElectricPylon)) {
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
        final ElectricityNetwork network = this.electricityManager.getNetwork(node);
        final ItemStack status = new ItemStack(Material.OAK_SIGN);
        status.editMeta(meta -> {
            meta.displayName(Component.text("Energy Usage", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
            if (network == null) {
                meta.lore(List.of(Component.text("Reinforce this pylon to connect it to a network.", NamedTextColor.RED)
                    .decoration(TextDecoration.ITALIC, false)));
                return;
            }
            meta.lore(List.of(
                Component.text("Stored energy: " + ElectricityFormatting.energy(network.getStoredEnergyJoules()), NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false),
                Component.text("Consumption (last 1 s): " + ElectricityFormatting.power(network.getConsumptionWatts()), NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false),
                Component.text("Capacity: " + ElectricityFormatting.power(network.getCapacityWatts()), NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)
            ));
        });
        final ClickableInventory inventory = new ClickableInventory(9, "Electricity Network");
        inventory.setSlot(new DecorationStack(status), 4);
        final ItemStack refresh = new ItemStack(Material.CLOCK);
        refresh.editMeta(meta -> meta.displayName(Component.text("Refresh", NamedTextColor.GREEN)
            .decoration(TextDecoration.ITALIC, false)));
        inventory.setSlot(new Clickable(refresh) {
            @Override
            public void clicked(final @NotNull Player clicker) {
                final ElectricityNode current = electricityManager.getNode(node.getLocation());
                if (current != null && current.getComponent() instanceof ElectricPylon) {
                    open(clicker, current);
                }
            }
        }, 5);
        inventory.showInventory(player);
    }
}
