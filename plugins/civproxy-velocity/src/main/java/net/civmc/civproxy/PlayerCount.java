package net.civmc.civproxy;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.jetbrains.annotations.NotNull;

public class PlayerCount {

    private static final MinecraftChannelIdentifier PLAYER_COUNT_ID = MinecraftChannelIdentifier.create("civproxy", "player_count");

    private final CivProxyPlugin plugin;
    private final ProxyServer server;

    public PlayerCount(CivProxyPlugin plugin, ProxyServer server) {
        this.plugin = plugin;
        this.server = server;
    }

    @Subscribe
    public void onPluginMessage(final @NotNull PluginMessageEvent event) {
        if (PLAYER_COUNT_ID.equals(event.getIdentifier())) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
        }
    }

    public void start() {
        server.getEventManager().register(plugin, this);
        server.getChannelRegistrar().register(PLAYER_COUNT_ID);
        server.getScheduler().buildTask(plugin, () -> {
            try {
                Map<String, Integer> count = new HashMap<>();
                for (RegisteredServer server : server.getAllServers()) {
                    count.put(server.getServerInfo().getName(), server.getPlayersConnected().size());
                }

                for (RegisteredServer server : server.getAllServers()) {
                    server.sendPluginMessage(PLAYER_COUNT_ID, out -> {
                        out.writeInt(count.size() - 1);
                        for (Map.Entry<String, Integer> entry : count.entrySet()) {
                            if (!entry.getKey().equals(server.getServerInfo().getName())) {
                                out.writeUTF(entry.getKey());
                                out.writeInt(entry.getValue());
                            }
                        }
                    });
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warn("Ticking player counts", ex);
            }
        }).delay(Duration.ZERO).repeat(Duration.ofSeconds(2)).schedule();
    }
}
