package net.civmc.zorweth.soul;

import com.devotedmc.ExilePearl.ExilePearlPlugin;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.civmc.zorweth.ZorwethPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.config.ConfigHelper;

public final class SoulManager implements Listener {

    private record OfflineOwner(@NotNull UUID world, double x, double z, long lastSeen) {}

    private final ZorwethPlugin plugin;
    private final SoulDao dao;
    private final int radius;
    private final String timeout;
    private final long timeoutMillis;
    private final Map<UUID, OfflineOwner> offline = new HashMap<>();
    private final Set<UUID> recalling = new HashSet<>();
    private final Map<UUID, UUID> recalledDuringRefresh = new HashMap<>();
    private SoulDao.@Nullable Registry registry;
    private boolean refreshing;

    public SoulManager(final @NotNull ZorwethPlugin plugin, final @NotNull SoulDao dao) {
        this.plugin = plugin;
        this.dao = dao;
        radius = plugin.getConfig().getInt("souls.radius", 1000);
        timeout = plugin.getConfig().getString("souls.inactivity-timeout", "48h");
        timeoutMillis = ConfigHelper.parseTime(timeout);
        final long interval = ConfigHelper.parseTime(plugin.getConfig().getString("souls.cache-refresh-interval", "15m"));
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 0L, interval / 50L);
    }

    private void refresh() {
        if (refreshing) {
            return;
        }
        refreshing = true;
        final boolean initialise = registry == null;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                final SoulDao.Registry snapshot = dao.load(initialise);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    snapshot.souls().putAll(recalledDuringRefresh);
                    registry = snapshot;
                    finishRefresh();
                });
            } catch (final SQLException | RuntimeException exception) {
                plugin.getLogger().log(Level.SEVERE, "Could not refresh the soul registry", exception);
                Bukkit.getScheduler().runTask(plugin, this::finishRefresh);
            }
        });
    }

    private void finishRefresh() {
        refreshing = false;
        recalledDuringRefresh.clear();
    }

    public void recall(final @NotNull Player player) {
        final UUID owner = player.getUniqueId();
        if (registry == null) {
            player.sendMessage(Component.text("The soul registry is still loading.", NamedTextColor.RED));
            return;
        }
        for (final ItemStack item : player.getInventory().getContents()) {
            final SoulItem soul = SoulItem.read(item);
            if (soul != null && owner.equals(soul.owner()) && valid(soul)) {
                player.sendMessage(Component.text("Your soul is already in your inventory.", NamedTextColor.YELLOW));
                return;
            }
        }
        if (player.getInventory().firstEmpty() == -1) {
            player.sendMessage(Component.text("Make room in your inventory first.", NamedTextColor.RED));
            return;
        }
        if (!recalling.add(owner)) {
            player.sendMessage(Component.text("Your soul is already being recalled.", NamedTextColor.YELLOW));
            return;
        }
        final SoulItem soul = new SoulItem(owner, UUID.randomUUID());
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                dao.recall(owner, soul.id());
            } catch (final SQLException exception) {
                plugin.getLogger().log(Level.SEVERE, "Could not recall soul for " + owner, exception);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    recalling.remove(owner);
                    player.sendMessage(Component.text("Could not recall your soul. Try again later.", NamedTextColor.RED));
                });
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                recalling.remove(owner);
                registry.souls().put(owner, soul.id());
                if (refreshing) {
                    recalledDuringRefresh.put(owner, soul.id());
                }
                if (player.isOnline()) {
                    player.getInventory().addItem(soul.create(player, radius, timeout)).values()
                        .forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
                    player.sendMessage(Component.text("You recalled your soul.", NamedTextColor.AQUA));
                }
            });
        });
    }

    private boolean valid(final @NotNull SoulItem soul) {
        return soul.id().equals(registry.souls().get(soul.owner()));
    }

    private void updateItem(final @Nullable ItemStack item) {
        final SoulItem soul = SoulItem.read(item);
        if (registry != null && soul != null) {
            SoulItem.updateAppearance(item, valid(soul), radius, timeout);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onClick(final @NotNull InventoryClickEvent event) {
        updateItem(event.getCurrentItem());
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onInteract(final @NotNull PlayerInteractEvent event) {
        if (event.getAction().isRightClick()) {
            updateItem(event.getItem());
        }
    }

    public @Nullable SoulItem findSoul(final @NotNull Inventory inventory, final @Nullable UUID expected) {
        for (final ItemStack item : inventory.getContents()) {
            final SoulItem soul = SoulItem.read(item);
            if (soul == null) {
                continue;
            }
            if (registry != null && !valid(soul)) {
                SoulItem.updateAppearance(item, false, radius, timeout);
                continue;
            }
            if (expected == null || expected.equals(soul.id())) {
                return soul;
            }
        }
        return null;
    }

    public boolean canWork(final @NotNull SoulItem soul, final @NotNull Location factory) {
        final UUID owner = soul.owner();
        if (registry == null || !valid(soul)
            || !plugin.getServerName().equals(registry.routes().getOrDefault(owner, "main"))) {
            return false;
        }
        if (Bukkit.getPluginManager().isPluginEnabled("ExilePearl")
            && ExilePearlPlugin.getApi().getPearlManager().isPlayerExiled(owner)) {
            return false;
        }
        final Player player = Bukkit.getPlayer(owner);
        if (player != null) {
            final Location location = player.getLocation();
            return factory.getWorld().equals(location.getWorld()) && nearby(factory, location.getX(), location.getZ());
        }
        final OfflineOwner state = offline.computeIfAbsent(owner, this::loadOwner);
        return state != null && System.currentTimeMillis() - state.lastSeen() < timeoutMillis
            && factory.getWorld().getUID().equals(state.world()) && nearby(factory, state.x(), state.z());
    }

    private boolean nearby(final @NotNull Location factory, final double x, final double z) {
        final double dx = factory.getX() - x;
        final double dz = factory.getZ() - z;
        return dx * dx + dz * dz <= (double) radius * radius;
    }

    private @Nullable OfflineOwner loadOwner(final @NotNull UUID owner) {
        final OfflinePlayer player = Bukkit.getOfflinePlayer(owner);
        final Location location = player.getLocation();
        if (location == null || location.getWorld() == null) {
            return null;
        }
        return new OfflineOwner(location.getWorld().getUID(), location.getX(), location.getZ(), player.getLastSeen());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(final @NotNull PlayerJoinEvent event) {
        offline.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(final @NotNull PlayerQuitEvent event) {
        final Player player = event.getPlayer();
        final Location location = player.getLocation();
        offline.put(player.getUniqueId(), new OfflineOwner(player.getWorld().getUID(),
            location.getX(), location.getZ(), System.currentTimeMillis()));
    }
}
