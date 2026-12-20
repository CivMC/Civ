package net.civmc.zorweth.electricity;

import java.text.DecimalFormat;
import java.util.ArrayList;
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

    private static final int RANGE = 40;
    private static final int MAX_FLIGHT_Y = 318;

    public static final String HOVERPACK = "hoverpack";
    private static final float FLY_SPEED = 0.033f;
    private static final float DEFAULT_FLY_SPEED = 0.1f;
    private final int TICK_PERIOD = 10;
    private static final int BATTERY_CAPACITY_JOULES = 10_000;

    private final Map<UUID, FlightState> activePlayers = new HashMap<>();
    private final List<PowerReservation> rechargeReservations = new ArrayList<>();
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
        releaseRechargeReservations();
        final int powerRequired = powerPerTick * TICK_PERIOD;
        final List<Player> rechargingPlayers = new ArrayList<>();

        for (final Player player : Bukkit.getOnlinePlayers()) {
            if (!canHover(player)) {
                stopHovering(player);
                continue;
            }

            FlightState flightState = this.activePlayers.get(player.getUniqueId());
            ElectricityManager electricityManager = plugin.getElectricityManager();
            List<ElectricityNode> transmitters = electricityManager.getTransmitters(player, RANGE);
            ElectricityNode transmitterNode = null;

            for (ElectricityNode iteratedNode : transmitters) {
                if (flightState != null && iteratedNode == flightState.node) {
                    transmitterNode = iteratedNode;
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

            if (player.isFlying()) {
                rechargingPlayers.add(player);
            }

            if (starting) {
                this.activePlayers.put(player.getUniqueId(), flightState);
                if (player.isFlying()) {
                    player.setFlySpeed(FLY_SPEED);
                }
                player.setAllowFlight(true);
            }
        }

        // Give every pilot a chance to reserve flight power before using spare capacity for charging.
        for (final Player player : rechargingPlayers) {
            rechargeBattery(player, powerRequired);
        }
    }

    private void rechargeBattery(final @NotNull Player player, final int powerRequired) {
        final int recharge = Math.min(powerRequired, BATTERY_CAPACITY_JOULES - getBattery(player));
        final FlightState state = this.activePlayers.get(player.getUniqueId());
        if (recharge <= 0 || state == null || state.node == null) {
            return;
        }
        final ElectricityNetwork network = this.plugin.getElectricityManager().getNetwork(state.node);
        if (network == null) {
            return;
        }
        final int charge = (int) Math.min(recharge, network.getSparePowerPerTick() * TICK_PERIOD);
        if (charge <= 0) {
            return;
        }
        final PowerReservation reservation = network.tryReserve(state.node, Math.ceilDiv(charge, TICK_PERIOD));
        if (reservation == null) {
            return;
        }
        final int charged = reservation.consumeUpTo(charge);
        if (charged > 0) {
            this.rechargeReservations.add(reservation);
            addBattery(player, charged);
        } else {
            reservation.release();
        }
    }

    private void releaseRechargeReservations() {
        this.rechargeReservations.forEach(PowerReservation::release);
        this.rechargeReservations.clear();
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
        releaseRechargeReservations();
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
