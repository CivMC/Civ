package net.civmc.zorweth.electricity;

import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.math.BlockVector3;
import java.util.ArrayList;
import java.util.List;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.FuelGenerator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.inventory.gui.Clickable;
import vg.civcraft.mc.civmodcore.inventory.gui.DecorationStack;
import vg.civcraft.mc.civmodcore.inventory.gui.IClickable;
import vg.civcraft.mc.civmodcore.inventory.gui.components.ComponableInventory;
import vg.civcraft.mc.civmodcore.inventory.gui.components.Scrollbar;
import vg.civcraft.mc.civmodcore.inventory.gui.components.SlotPredicates;
import vg.civcraft.mc.civmodcore.inventory.gui.components.StaticDisplaySection;

public final class FuelGeneratorListener implements Listener {

    private final GeneratorDefinition definition;
    private final Class<? extends ElectricGenerator> generatorType;
    private final ElectricityManager electricityManager;

    /**
     * The generator position is relative to the clipboard region's minimum corner.
     */
    public FuelGeneratorListener(final @NotNull GeneratorDefinition definition,
                                 final @NotNull Class<? extends ElectricGenerator> generatorType,
                                 final @NotNull ElectricityManager electricityManager) {
        this.definition = definition;
        this.generatorType = generatorType;
        this.electricityManager = electricityManager;
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onPlayerInteract(final @NotNull PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        final Block block = event.getClickedBlock();
        if (block == null) {
            return;
        }
        final ElectricityNode node = this.electricityManager.getNode(block.getLocation());
        if (node == null || !this.generatorType.isInstance(node.getComponent())) {
            return;
        }
        event.setCancelled(true);
        open(event.getPlayer(), block);
    }

    private void open(final @NotNull Player player, final @NotNull Block generator) {
        final ElectricityNode node = this.electricityManager.getNode(generator.getLocation());
        if (node == null || !this.generatorType.isInstance(node.getComponent())) {
            return;
        }
        if (!ElectricityPermissions.canView(player, node)) {
            player.sendMessage(Component.text("You do not have permission to view this generator.", NamedTextColor.RED));
            return;
        }
        final Clipboard clipboard = this.definition.clipboard();
        final BlockVector3 offset = this.definition.offset();
        final Block origin = generator.getRelative(-offset.getX(), -offset.getY(), -offset.getZ());
        final BlockVector3 minimum = clipboard.getRegion().getMinimumPoint();
        int matching = 0;
        int total = 0;
        final List<IClickable> mismatches = new ArrayList<>();
        for (final BlockVector3 position : clipboard.getRegion()) {
            final BlockVector3 relative = position.subtract(minimum);
            final Material expected = Bukkit.createBlockData(clipboard.getBlock(position).getAsString()).getMaterial();
            final Block actualBlock = origin.getRelative(relative.getX(), relative.getY(), relative.getZ());
            final Material actual = actualBlock.getType();
            total++;
            if (actual == expected) {
                matching++;
            } else {
                mismatches.add(new DecorationStack(createMismatchItem(actualBlock.getLocation(), expected, actual)));
            }
        }

        final ComponableInventory inventory = new ComponableInventory(this.definition.name(), 2, player);
        inventory.addComponent(new Scrollbar(mismatches, 9), SlotPredicates.rows(1));
        final StaticDisplaySection summary = new StaticDisplaySection(9);
        if (node.getComponent() instanceof FuelGenerator fuelGenerator) {
            summary.set(createToggleButton(generator, fuelGenerator), 8);
            summary.set(createDepositButton(generator, fuelGenerator), 1);
            summary.set(createWithdrawButton(generator, fuelGenerator), 2);
            final ItemStack fuel = new ItemStack(Material.OAK_SIGN);
            fuel.editMeta(meta -> {
                meta.displayName(Component.text("Energy Usage", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
                meta.lore(List.of(
                    Component.text("Stored " + fuelGenerator.getFuelName() + ": " + fuelGenerator.getStoredEnergyJoules()
                            / fuelGenerator.getElectricityUnitsPerFuel() + "/" + FuelGenerator.MAX_FUEL_ITEMS, NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                    Component.text("Stored energy: " + ElectricityFormatting.energy(fuelGenerator.getStoredEnergyJoules()), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                    Component.text("Consumption: " + ElectricityFormatting.power(fuelGenerator.getConsumptionWatts()), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                    Component.text("Idle fuel burn: " + ElectricityFormatting.power(fuelGenerator.getIdleBurnWatts()), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                    Component.text("Capacity: " + ElectricityFormatting.power(fuelGenerator.getMaxPowerPerTick() * 20L), NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)
                ));
            });
            summary.set(new DecorationStack(fuel), 3);
        }
        summary.set(new DecorationStack(createSummaryItem(matching, total)), 5);
        summary.set(new DecorationStack(createConnectionItem(generator)), 6);
        inventory.addComponent(summary, SlotPredicates.rows(1));
        inventory.show();
    }

    private @NotNull IClickable createToggleButton(final @NotNull Block block, final @NotNull FuelGenerator generator) {
        final boolean on = generator.isOn();
        final long secondsRemaining = Math.max(0,
            (generator.getTurnedOnAt() + generator.getWarmupMillis() - System.currentTimeMillis() + 999) / 1000);
        final ItemStack item = new ItemStack(on ? (generator.isActive() ? Material.LIME_CONCRETE : Material.ORANGE_CONCRETE) : Material.RED_CONCRETE);

        item.editMeta(meta -> {
            meta.displayName(Component.text(on ? "Turn Off" : "Turn On", on ? NamedTextColor.GREEN : NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                Component.text(!on ? "Generator is off." : generator.isActive() ? "Generator is active."
                                                           : "Warming up: " + secondsRemaining + " seconds remaining.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false),
                Component.text("Warm-up takes 15 minutes after switching on.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)
            ));
        });
        return new Clickable(item) {
            @Override
            public void clicked(final @NotNull Player clicker) {
                toggle(clicker, block);
                open(clicker, block);
            }
        };
    }

    private @NotNull IClickable createDepositButton(final @NotNull Block block, final @NotNull FuelGenerator generator) {
        final ItemStack item = generator.createFuelItem();
        final String fuelName = generator.getFuelName();
        item.editMeta(meta -> {
            meta.displayName(Component.text("Deposit Fuel", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                Component.text("Deposits " + fuelName + " from your main hand.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)));
        });
        return new Clickable(item) {
            @Override
            public void clicked(final @NotNull Player clicker) {
                depositFuel(clicker, block);
                open(clicker, block);
            }
        };
    }

    private @NotNull IClickable createWithdrawButton(final @NotNull Block block, final @NotNull FuelGenerator generator) {
        final ItemStack item = new ItemStack(Material.HOPPER);
        final String fuelName = generator.getFuelName();
        item.editMeta(meta -> {
            meta.displayName(Component.text("Withdraw Fuel", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(Component.text("Withdraws " + fuelName + " into your main hand, up to one stack.", NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)));
        });
        return new Clickable(item) {
            @Override
            public void clicked(final @NotNull Player clicker) {
                withdrawFuel(clicker, block);
                open(clicker, block);
            }
        };
    }

    private @Nullable ElectricityNode getGeneratorNode(final @NotNull Player player, final @NotNull Block block) {
        final ElectricityNode node = this.electricityManager.getNode(block.getLocation());
        if (node == null || !this.generatorType.isInstance(node.getComponent())
            || !(node.getComponent() instanceof FuelGenerator)) {
            player.sendMessage(Component.text("This generator no longer exists.", NamedTextColor.RED));
            return null;
        }
        if (!ElectricityPermissions.canUpdate(player, node)) {
            player.sendMessage(Component.text("You do not have permission to update this generator.", NamedTextColor.RED));
            return null;
        }
        return node;
    }

    private boolean isStructurallyIntact(final @NotNull Block generator) {
        final Clipboard clipboard = this.definition.clipboard();
        final BlockVector3 offset = this.definition.offset();
        final Block origin = generator.getRelative(-offset.getX(), -offset.getY(), -offset.getZ());
        final BlockVector3 minimum = clipboard.getRegion().getMinimumPoint();
        for (final BlockVector3 position : clipboard.getRegion()) {
            final BlockVector3 relative = position.subtract(minimum);
            final Material expected = Bukkit.createBlockData(clipboard.getBlock(position).getAsString()).getMaterial();
            if (origin.getRelative(relative.getX(), relative.getY(), relative.getZ()).getType() != expected) {
                return false;
            }
        }
        return true;
    }

    private void toggle(final @NotNull Player player, final @NotNull Block block) {
        final ElectricityNode node = getGeneratorNode(player, block);
        if (node == null) {
            return;
        }
        final FuelGenerator generator = (FuelGenerator) node.getComponent();
        if (generator.isOn()) {
            generator.turnOff();
            this.electricityManager.refreshNetworkReservations(node);
            player.sendMessage(Component.text("Generator switched off.", NamedTextColor.YELLOW));
        } else {
            if (!isStructurallyIntact(block)) {
                player.sendMessage(Component.text("The generator must be structurally intact to turn on.", NamedTextColor.RED));
                return;
            }
            if (node.getGroup() == null || this.electricityManager.getNetwork(node) == null) {
                player.sendMessage(Component.text("The generator must be reinforced and connected to an electricity network to turn on.",
                    NamedTextColor.RED));
                return;
            }
            generator.turnOn();
            player.sendMessage(Component.text("Generator switched on. It will be active in 15 minutes.", NamedTextColor.GREEN));
        }
        node.setDirty();
    }

    private void depositFuel(final @NotNull Player player, final @NotNull Block block) {
        final ElectricityNode node = getGeneratorNode(player, block);
        if (node == null) {
            return;
        }
        if (!isStructurallyIntact(block)) {
            player.sendMessage(Component.text("The generator must be structurally intact to deposit fuel.", NamedTextColor.RED));
            return;
        }
        final ItemStack hand = player.getInventory().getItemInMainHand();
        final FuelGenerator generator = (FuelGenerator) node.getComponent();
        final String fuelName = generator.getFuelName();
        if (!generator.isFuel(hand)) {
            player.sendMessage(Component.text("Hold " + fuelName + " in your main hand to deposit fuel.", NamedTextColor.RED));
            return;
        }
        final int amount = generator.addFuel(hand.getAmount());
        if (amount == 0) {
            player.sendMessage(Component.text("This generator cannot store more than " + FuelGenerator.MAX_FUEL_ITEMS
                + " fuel items.", NamedTextColor.RED));
            return;
        }
        node.setDirty();
        if (amount == hand.getAmount()) {
            player.getInventory().setItemInMainHand(null);
        } else {
            hand.setAmount(hand.getAmount() - amount);
        }
        player.sendMessage(Component.text("Deposited " + amount + " " + fuelName + ".", NamedTextColor.GREEN));
    }

    private void withdrawFuel(final @NotNull Player player, final @NotNull Block block) {
        final ElectricityNode node = getGeneratorNode(player, block);
        if (node == null) {
            return;
        }
        final FuelGenerator generator = (FuelGenerator) node.getComponent();
        final String fuelName = generator.getFuelName();
        final int stored = generator.getStoredEnergyJoules() / generator.getElectricityUnitsPerFuel();
        if (stored <= 0) {
            player.sendMessage(Component.text("This generator has no whole fuel items to withdraw.", NamedTextColor.RED));
            return;
        }
        final ItemStack hand = player.getInventory().getItemInMainHand();
        if (!hand.getType().isAir() && !generator.isFuel(hand)) {
            player.sendMessage(Component.text("Empty your main hand or hold " + fuelName + " to withdraw fuel.", NamedTextColor.RED));
            return;
        }
        final ItemStack fuel = generator.createFuelItem();
        final int space = hand.getType().isAir() ? fuel.getMaxStackSize() : hand.getMaxStackSize() - hand.getAmount();
        if (space <= 0) {
            player.sendMessage(Component.text("Your main hand cannot hold more fuel.", NamedTextColor.RED));
            return;
        }
        final int amount = Math.min(stored, space);
        if (!generator.removeFuel(amount)) {
            return;
        }
        if (!generator.isOn()) {
            this.electricityManager.refreshNetworkReservations(node);
        }
        node.setDirty();
        if (hand.getType().isAir()) {
            fuel.setAmount(amount);
            player.getInventory().setItemInMainHand(fuel);
        } else {
            hand.setAmount(hand.getAmount() + amount);
        }
        player.sendMessage(Component.text("Withdrew " + amount + " " + fuelName + ".", NamedTextColor.GREEN));
    }

    private @NotNull ItemStack createSummaryItem(final int matching, final int total) {
        final boolean complete = matching == total;
        final ItemStack item = new ItemStack(complete ? Material.LIME_CONCRETE : Material.RED_CONCRETE);
        item.editMeta(meta -> {
            meta.displayName(Component.text("Generator Structure", complete ? NamedTextColor.GREEN : NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                Component.text("Matching blocks: " + matching + "/" + total, NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false),
                Component.text(complete ? "Generator is structurally intact." : "Generator has structural integrity violations.",
                    NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)
            ));
        });
        return item;
    }

    private @NotNull ItemStack createConnectionItem(final @NotNull Block generator) {
        final ElectricityNode node = this.electricityManager.getNode(generator.getLocation());
        final boolean reinforced = node != null && node.getGroup() != null;
        final boolean connected = reinforced && this.electricityManager.getNetwork(node) != null;
        final ItemStack item = new ItemStack(connected ? Material.LIME_DYE : Material.RED_DYE);
        item.editMeta(meta -> {
            meta.displayName(Component.text("Electricity Connection", connected ? NamedTextColor.GREEN : NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(Component.text(!reinforced ? "Reinforce the generator to connect it."
                    : connected ? "Connected to an electricity network." : "No electricity network in range.",
                NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        });
        return item;
    }

    private @NotNull ItemStack createMismatchItem(final @NotNull Location location, final @NotNull Material expected,
                                                  final @NotNull Material actual) {
        final Material display = expected.isAir() ? actual : expected;
        final ItemStack item = new ItemStack(display.isAir() || !display.isItem() ? Material.BARRIER : display);
        item.editMeta(meta -> {
            meta.displayName(Component.text("At " + location.getBlockX() + ", " + location.getBlockY() + ", "
                + location.getBlockZ(), NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                Component.text("Expected: ").append(Component.translatable(expected.translationKey()))
                    .color(NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                Component.text("Actual: ").append(Component.translatable(actual.translationKey()))
                    .color(NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)
            ));
        });
        return item;
    }
}
