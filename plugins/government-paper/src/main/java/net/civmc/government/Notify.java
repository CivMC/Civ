package net.civmc.government;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import net.civmc.government.Nations.Nation;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Gets notices to people wherever they are: in game if online, as mail delivered on their next join if not, and
 * as a Discord direct message (through DiscordSRV, if they linked their account) for important notices. Public
 * announcements can also go to a nation's own Discord channel through a webhook.
 */
final class Notify implements Listener {

    private final GovernmentPlugin plugin;
    private final boolean discordSrv;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    Notify(GovernmentPlugin plugin) {
        this.plugin = plugin;
        this.discordSrv = Bukkit.getPluginManager().isPluginEnabled("DiscordSRV");
    }

    static String plain(String miniMessage) {
        return PlainTextComponentSerializer.plainText().serialize(Msg.mm(miniMessage));
    }

    /** A personal notice. Important ones also go to Discord DMs when the nation allows it. */
    void player(UUID player, Nation n, String miniMessage, boolean important) {
        String line = (n == null ? "" : "<gold>[" + Msg.esc(n.group) + "]</gold> ") + miniMessage;
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            Msg.send(online, line);
        } else {
            plugin.db().exec(c -> Db.update(c, "INSERT INTO gov_mail (player, body) VALUES (?, ?)", player, line));
        }
        if (important && discordSrv && (n == null || n.flag("notify_discord_dm"))) {
            String text = plain(line);
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> DiscordBridge.dm(player, text));
        }
    }

    /** Posts a public announcement to the nation's Discord webhook, if one is set. */
    void webhook(Nation n, String miniMessage) {
        String url = n.setting("discord_webhook");
        if (url == null || !url.startsWith("https://discord.com/api/webhooks/")) {
            return;
        }
        String json = "{\"username\":" + quote(n.group + " Government") + ",\"content\":" + quote(plain(miniMessage)) + "}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
        http.sendAsync(req, HttpResponse.BodyHandlers.discarding());
    }

    private static String quote(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String name = event.getPlayer().getName();
        plugin.db().exec(c -> Db.update(c, "REPLACE INTO gov_names (uuid, name) VALUES (?, ?)", id, name));
        plugin.db().query(null, c -> {
            var rows = Db.rows(c, "SELECT id, body FROM gov_mail WHERE player=? AND delivered=FALSE ORDER BY id LIMIT 30", id);
            if (!rows.isEmpty()) {
                Db.update(c, "UPDATE gov_mail SET delivered=TRUE WHERE player=? AND delivered=FALSE", id);
            }
            return rows;
        }, rows -> Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Player p = Bukkit.getPlayer(id);
            if (p == null || rows.isEmpty()) {
                return;
            }
            Msg.send(p, "<gold><bold>While you were away (" + rows.size() + "):</bold></gold>");
            for (Map<String, Object> r : rows) {
                Msg.send(p, Db.s(r, "body"));
            }
        }, 40L));
    }
}
