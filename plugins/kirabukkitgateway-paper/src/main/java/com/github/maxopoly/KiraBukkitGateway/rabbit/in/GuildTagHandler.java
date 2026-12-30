package com.github.maxopoly.KiraBukkitGateway.rabbit.in;

import com.github.maxopoly.KiraBukkitGateway.KiraBukkitGatewayPlugin;
import com.github.maxopoly.KiraBukkitGateway.rabbit.RabbitCommands;
import com.github.maxopoly.KiraBukkitGateway.rabbit.RabbitInput;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;

public final class GuildTagHandler extends RabbitInput implements Listener {
    private final Cache<UUID, Boolean> results = CacheBuilder.newBuilder().expireAfterWrite(Duration.ofHours(6)).build();
    private final Cache<UUID, Boolean> pending = CacheBuilder.newBuilder().expireAfterWrite(Duration.ofMinutes(1)).build();
    private final KiraBukkitGatewayPlugin plugin;

    public GuildTagHandler(final @NotNull KiraBukkitGatewayPlugin plugin) {
        super("guildtag");
        this.plugin = plugin;
    }

    public boolean hasGuildTag(final @NotNull UUID uuid) {
        return Boolean.TRUE.equals(results.getIfPresent(uuid));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(final @NotNull PlayerJoinEvent event) {
        final UUID uuid = event.getPlayer().getUniqueId();
        if (results.getIfPresent(uuid) != null) {
            return;
        }
        if (pending.asMap().putIfAbsent(uuid, true) == null) {
            final RabbitCommands commands = plugin.getRabbit();
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> commands.checkGuildTag(uuid));
        }
    }

    @Override
    public void handle(final @NotNull JsonObject input) {
        final UUID uuid = UUID.fromString(input.get("uuid").getAsString());
        final JsonElement eligible = input.get("eligible");
        if (eligible != null && !eligible.isJsonNull()) {
            results.put(uuid, eligible.getAsBoolean());
        }
        pending.invalidate(uuid);
    }
}
