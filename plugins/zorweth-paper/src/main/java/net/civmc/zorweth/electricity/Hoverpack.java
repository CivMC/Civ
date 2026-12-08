package net.civmc.zorweth.electricity;

import java.text.DecimalFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class Hoverpack implements Listener {

    private static final int RANGE = 16;
    private static final int MAX_FLIGHT_Y = 318;

    public static final String HOVERPACK = "hoverpack";
    private static final float FLY_SPEED = 0.033f;
    private static final float DEFAULT_FLY_SPEED = 0.1f;
    private final int TICK_PERIOD = 10;
    private static final int BATTERY_CAPACITY_JOULES = 10_000;

    private final Map<UUID, FlightState> activePlayers = new HashMap<>();
    private final ZorwethPlugin plugin;
    private final BukkitTask task;
    private final int powerPerTick;

    public Hoverpack(final @NotNull ZorwethPlugin plugin, final int powerPerTick) {
        this.plugin = plugin;
        this.powerPerTick = powerPerTick;
        this.task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, TICK_PERIOD);
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(Material.LEATHER_CHESTPLATE);
        item.editMeta(LeatherArmorMeta.class, meta -> {
            meta.itemName(Component.text("Hoverpack", NamedTextColor.AQUA));
            meta.lore(List.of(Component.text("Allows flight near a hoverpack transmitter at 33% speed", NamedTextColor.WHITE)));
            meta.setColor(Color.fromRGB(0x56999C));
            meta.setEnchantmentGlintOverride(true);
            meta.setUnbreakable(true);
            meta.getPersistentDataContainer().set(new NamespacedKey("heliodor", "no_combine"),
                PersistentDataType.BOOLEAN, true);
        });
        CustomItem.registerCustomItem(HOVERPACK, item);
    }

    private void tick() {
        int powerRequired = powerPerTick * TICK_PERIOD;

        for (final Player player : Bukkit.getOnlinePlayers()) {
            if (!canHover(player)) {
                stopHovering(player);
                continue;
            }

            FlightState flightState = this.activePlayers.get(player.getUniqueId());
            ElectricityManager electricityManager = plugin.getElectricityManager();
            List<ElectricityNode> transmitters = electricityManager.getTransmitters(player, RANGE);
            ElectricityNode transmitterNode = null;
            ElectricityNetwork network = null;

            for (ElectricityNode iteratedNode : transmitters) {
                if (flightState != null && iteratedNode == flightState.node) {
                    transmitterNode = iteratedNode;
                    network = electricityManager.getNetwork(iteratedNode);
                }
            }

            boolean starting = false;
            if (flightState == null) {
                flightState = new FlightState();
                starting = true;
            }

            if (transmitterNode == null || !flightState.consumeIfFlying(player, powerRequired)) {
                flightState.releaseReservation();
                for (ElectricityNode node : transmitters) {
                    if (node == transmitterNode) {
                        continue;
                    }

                    ElectricityNetwork transmitterNetwork = electricityManager.getNetwork(node);
                    if (!transmitterNetwork.isAvailable(powerPerTick)) {
                        continue;
                    }

                    PowerReservation reservation = transmitterNetwork.tryReserve(node, powerPerTick);
                    if (reservation != null) {
                        if (!player.isFlying() || reservation.tryConsume(powerRequired)) {
                            flightState.reservation = reservation;
                            flightState.node = node;
                            network = transmitterNetwork;
                            break;
                        } else {
                            reservation.release();
                        }
                    }
                }
            }
            if (flightState.reservation == null) {
                if (!starting && player.isFlying() && consumeBattery(player, powerRequired)) {
                    continue;
                }
                stopHovering(player);
                continue;
            }

            final int recharge = Math.min(powerRequired, BATTERY_CAPACITY_JOULES - getBattery(player));
            if (recharge > 0 && player.isFlying()) {
                // Draw spare power to recharge at up to the flight draw.
                final PowerReservation reservation = network.tryReserve(flightState.node, Math.ceilDiv(recharge, TICK_PERIOD));
                if (reservation != null) {
                    if (reservation.tryConsume(recharge)) {
                        addBattery(player, recharge);
                    }
                    reservation.release();
                }
            }

            if (starting) {
                this.activePlayers.put(player.getUniqueId(), flightState);
                if (player.isFlying()) {
                    player.setFlySpeed(FLY_SPEED);
                }
                player.setAllowFlight(true);
            }
        }
    }

    private int getBattery(Player player) {
        ItemStack chestplate = player.getInventory().getChestplate();
        if (chestplate == null) {
            return 0;
        }

        return chestplate.getPersistentDataContainer().getOrDefault(new NamespacedKey(plugin, "battery"), PersistentDataType.INTEGER, 0);
    }

    private boolean consumeBattery(Player player, int battery) {
        ItemStack chestplate = player.getInventory().getChestplate();
        if (chestplate == null) {
            return false;
        }

        int currentBattery = getBattery(player);

        chestplate.editMeta(meta -> meta.getPersistentDataContainer()
            .set(new NamespacedKey(plugin, "battery"), PersistentDataType.INTEGER, Math.max(0, currentBattery - battery)));

        if (player.isFlying()) {
            if (currentBattery >= battery) {
                double seconds = currentBattery / (double) powerPerTick / 20;
                DecimalFormat format = new DecimalFormat("0.00");
                player.showTitle(Title.title(
                    Component.text("Battery activated", NamedTextColor.GRAY, TextDecoration.BOLD),
                    Component.text(format.format(seconds) + "s remaining ", NamedTextColor.RED),
                    0,
                    40,
                    10
                ));
            } else {
                player.showTitle(Title.title(
                    Component.text("Hoverpack deactivated", NamedTextColor.GRAY, TextDecoration.BOLD),
                    Component.text("No battery", NamedTextColor.RED),
                    0,
                    40,
                    10
                ));
            }
        }
        return currentBattery >= battery;
    }

    private void addBattery(Player player, int battery) {
        ItemStack chestplate = player.getInventory().getChestplate();
        if (chestplate == null) {
            return;
        }

        int currentBattery = getBattery(player);
        chestplate.editMeta(meta -> meta.getPersistentDataContainer()
            .set(new NamespacedKey(plugin, "battery"), PersistentDataType.INTEGER, currentBattery + battery));
    }

    private boolean canHover(final @NotNull Player player) {
        return !player.isDead()
            && player.getGameMode() != GameMode.CREATIVE
            && player.getGameMode() != GameMode.SPECTATOR
            && player.getLocation().getY() <= MAX_FLIGHT_Y
            && !player.isInsideVehicle()
            && !player.isGliding()
            && !player.isInWater()
            && CustomItem.isCustomItem(player.getInventory().getChestplate(), HOVERPACK);
    }

    private void stopHovering(final @NotNull Player player) {
        final FlightState state = this.activePlayers.remove(player.getUniqueId());
        if (state == null) {
            return;
        }
        state.releaseReservation();
        player.setFlySpeed(DEFAULT_FLY_SPEED);
        if (player.getGameMode() != GameMode.CREATIVE && player.getGameMode() != GameMode.SPECTATOR) {
            player.setFlying(false);
            player.setAllowFlight(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(final @NotNull PlayerMoveEvent event) {
        final Location destination = event.getTo();
        if (destination.getY() <= MAX_FLIGHT_Y || event.getFrom().getY() > MAX_FLIGHT_Y) {
            return;
        }
        final Player player = event.getPlayer();
        if (player.isFlying() && this.activePlayers.containsKey(player.getUniqueId()) && canHover(player)) {
            destination.setY(MAX_FLIGHT_Y);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleFlight(final @NotNull PlayerToggleFlightEvent event) {
        final Player player = event.getPlayer();
        final FlightState state = this.activePlayers.get(player.getUniqueId());
        if (state == null || !canHover(player)) {
            return;
        }
        final boolean flying = event.isFlying();
        // Setting fly speed sends an abilities packet. Wait until Paper applies the new flight state.
        Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (this.activePlayers.get(player.getUniqueId()) != state || !canHover(player) || player.isFlying() != flying) {
                return;
            }
            player.setFlySpeed(flying ? FLY_SPEED : DEFAULT_FLY_SPEED);
            player.sendActionBar(Component.text(flying ? "Hoverpack enabled" : "Hoverpack disabled",
                flying ? NamedTextColor.AQUA : NamedTextColor.GRAY));
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(final @NotNull PlayerQuitEvent event) {
        stopHovering(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(final @NotNull PlayerDeathEvent event) {
        stopHovering(event.getEntity());
    }

    public void disable() {
        this.task.cancel();
        for (final Player player : Bukkit.getOnlinePlayers()) {
            stopHovering(player);
        }
    }

    private static final class FlightState {

        private ElectricityNode node;
        private PowerReservation reservation;

        private void releaseReservation() {
            if (reservation != null) {
                reservation.release();
            }
            reservation = null;
            node = null;
        }

        private boolean consumeIfFlying(Player player, int power) {
            if (player.isFlying()) {
                return reservation.tryConsume(power);
            } else {
                return true;
            }
        }
    }
}
