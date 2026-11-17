package net.civmc.zorweth.electricity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.civmc.zorweth.ZorwethPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.inventory.CustomItem;

public final class Hoverpack implements Listener {

    public static final String HOVERPACK = "hoverpack";
    private static final float FLY_SPEED = 0.033f;

    private final Map<UUID, FlightState> activePlayers = new HashMap<>();
    private final BukkitTask task;

    public Hoverpack(final @NotNull ZorwethPlugin plugin) {
        this.task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, 1L);
    }

    public static void registerCustomItem() {
        final ItemStack item = new ItemStack(Material.IRON_CHESTPLATE);
        item.editMeta(meta -> {
            meta.itemName(Component.text("Hoverpack", NamedTextColor.AQUA));
            meta.setUnbreakable(true);
            meta.getPersistentDataContainer().set(new NamespacedKey("heliodor", "no_combine"),
                PersistentDataType.BOOLEAN, true);
        });
        CustomItem.registerCustomItem(HOVERPACK, item);
    }

    private void tick() {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            if (!canHover(player)) {
                stopHovering(player);
                continue;
            }

            // TODO fix not taking fall damage?
            if (!this.activePlayers.containsKey(player.getUniqueId())) {
                this.activePlayers.put(player.getUniqueId(),
                    new FlightState(player.getAllowFlight(), player.isFlying(), player.getFlySpeed()));
                player.setFlySpeed(FLY_SPEED);
                player.setAllowFlight(true);
            }
        }
    }

    private boolean canHover(final @NotNull Player player) {
        return !player.isDead()
            && player.getGameMode() != GameMode.CREATIVE
            && player.getGameMode() != GameMode.SPECTATOR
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
        player.setFlySpeed(state.flySpeed());
        if (player.getGameMode() != GameMode.CREATIVE && player.getGameMode() != GameMode.SPECTATOR) {
            player.setFlying(state.flying());
            player.setAllowFlight(state.allowFlight());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleFlight(final @NotNull PlayerToggleFlightEvent event) {
        final Player player = event.getPlayer();
        if (this.activePlayers.containsKey(player.getUniqueId()) && canHover(player)) {
            player.sendActionBar(Component.text(event.isFlying() ? "Hoverpack enabled" : "Hoverpack disabled",
                event.isFlying() ? NamedTextColor.AQUA : NamedTextColor.GRAY));
        }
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

    private record FlightState(boolean allowFlight, boolean flying, float flySpeed) {
    }
}
