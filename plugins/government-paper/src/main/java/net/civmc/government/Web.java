package net.civmc.government;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The bridge to the website. The website never changes game state itself: it queues the command a logged-in player
 * asked for, and the plugin runs it as that player with every normal rule and permission check, then stores the
 * reply for the website to show. Login is a six-digit code a player gets in game with /gov web.
 */
final class Web {

    /** Commands the website may run. In-game-only actions inside them still refuse with a message. */
    static final Set<String> ALLOWED = Set.of("nation", "role", "bill", "law", "leg", "warrant", "case", "suit", "habeas", "prison",
        "election", "treaty", "extradite", "fine", "treasury", "salary", "payroll", "tax", "plot", "business", "dept", "license", "immigration", "rule", "war", "ticket", "petition", "civic", "incident", "supreme", "review");

    private final GovernmentPlugin plugin;
    private final SecureRandom random = new SecureRandom();

    Web(GovernmentPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::poll, 20L, 10L);
    }

    private boolean polling;

    private void poll() {
        if (polling) {
            return;
        }
        polling = true;
        plugin.db().query(null, c -> {
            List<Map<String, Object>> rows = Db.rows(c, "SELECT * FROM gov_web_requests WHERE status='pending' ORDER BY id LIMIT 10");
            for (Map<String, Object> r : rows) {
                Db.update(c, "UPDATE gov_web_requests SET status='running',command=IF(LOWER(TRIM(LEADING '/' FROM command)) LIKE 'election webvote %','Private ballot',command) WHERE id=?", Db.l(r, "id"));
            }
            return rows;
        }, rows -> {
            polling = false;
            for (Map<String, Object> r : rows) {
                run(Db.l(r, "id"), Db.u(r, "player"), Db.s(r, "name"), Db.s(r, "command"), Db.u(r, "as_player"));
            }
        });
    }

    private void run(long requestId, UUID player, String name, String command, UUID asPlayer) {
        WebSender sender = new WebSender(player, name);
        if (asPlayer != null) {
            // The operator of a demo nation acting as one of its citizens: allowed only for that nation's personas, and fenced to it.
            int nation = plugin.demo().personaNation(player, asPlayer);
            if (nation == 0) {
                Msg.err(sender, "You can only act as citizens of a demo nation you operate.");
                command = "";
            } else {
                sender = new WebSender(asPlayer, plugin.demo().name(asPlayer), nation);
            }
        }
        if (command.isBlank()) {
            String text = String.join("\n", sender.lines);
            plugin.db().exec(c -> Db.update(c, "UPDATE gov_web_requests SET status='done', response=?, ok=FALSE WHERE id=?", text, requestId));
            return;
        }
        WebSender finalSender = sender;
        String[] parts = command.trim().replaceFirst("^/", "").split("\\s+");
        String label = parts[0].toLowerCase();
        String[] args = new String[parts.length - 1];
        System.arraycopy(parts, 1, args, 0, args.length);
        if (!ALLOWED.contains(label)) {
            Msg.err(sender, "The website cannot run /" + label + ".");
        } else {
            try {
                plugin.dispatch(sender, label, args);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Web command failed: " + command + " " + e);
                Msg.err(sender, "That command failed: " + e.getMessage());
            }
        }
        // Most replies arrive after a database round trip: save once they stop coming, or after a second and a half of silence.
        new org.bukkit.scheduler.BukkitRunnable() {
            private int waited;
            private int seen;
            private int quiet;

            @Override
            public void run() {
                waited += 4;
                quiet = finalSender.lines.size() == seen ? quiet + 4 : 0;
                seen = finalSender.lines.size();
                if (seen == 0 ? waited < 30 : quiet < 8 && waited < 60) {
                    return;
                }
                cancel();
                String text = String.join("\n", finalSender.lines);
                boolean ok = !finalSender.failed;
                plugin.db().exec(c -> Db.update(c, "UPDATE gov_web_requests SET status='done', response=?, ok=? WHERE id=?",
                    text.isEmpty() ? "Done." : text, ok, requestId));
            }
        }.runTaskTimer(plugin, 4L, 4L);
    }

    /** /gov web: a one-time login code for the website. */
    void code(Player p) {
        String code = String.format("%06d", random.nextInt(1_000_000));
        Timestamp expires = new Timestamp(System.currentTimeMillis() + 10 * 60_000L);
        plugin.db().query(p, c -> {
            Db.update(c, "DELETE FROM gov_web_codes WHERE player=? OR expires < CURRENT_TIMESTAMP", p.getUniqueId());
            Db.update(c, "INSERT INTO gov_web_codes (code, player, name, expires) VALUES (?, ?, ?, ?)", code, p.getUniqueId(), p.getName(), expires);
            return code;
        }, x -> Msg.send(p, "<gold>Website login code:</gold> <white><bold>" + code + "</bold></white> <gray>(valid 10 minutes). Open "
            + "<click:open_url:'" + plugin.webUrl() + "'><aqua><u>" + plugin.webUrl() + "</u></aqua></click> and sign in as " + p.getName() + "."));
    }

    /** A command sender standing in for a player who is acting through the website. */
    static final class WebSender implements CommandSender {
        final UUID player;
        final String playerName;
        final List<String> lines = new ArrayList<>();
        /** The first reply was an error: every refusal in this plugin starts in red. */
        boolean failed;
        /** For a demo persona: the only nation it may act in (0 for real players). */
        final int fence;
        private final PermissibleBase perms = new PermissibleBase(this);

        WebSender(UUID player, String playerName) {
            this(player, playerName, 0);
        }

        WebSender(UUID player, String playerName, int fence) {
            this.player = player;
            this.playerName = playerName;
            this.fence = fence;
        }

        @Override
        public void sendMessage(@NotNull Component message) {
            if (lines.isEmpty()) {
                failed = NamedTextColor.RED.equals(firstColor(message, null));
            }
            lines.add(PlainTextComponentSerializer.plainText().serialize(message));
        }

        /** The colour of a message's first visible text. */
        static TextColor firstColor(Component c, TextColor inherited) {
            TextColor color = c.color() == null ? inherited : c.color();
            if (c instanceof TextComponent t && !t.content().isBlank()) {
                return color == null ? NamedTextColor.WHITE : color;
            }
            for (Component child : c.children()) {
                TextColor found = firstColor(child, color);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }

        @Override
        public void sendMessage(@NotNull String message) {
            lines.add(message);
        }

        @Override
        public void sendMessage(@NotNull String... messages) {
            lines.addAll(List.of(messages));
        }

        @Override
        public void sendMessage(@Nullable UUID sender, @NotNull String message) {
            lines.add(message);
        }

        @Override
        public void sendMessage(@Nullable UUID sender, @NotNull String... messages) {
            lines.addAll(List.of(messages));
        }

        @Override
        public @NotNull Server getServer() {
            return Bukkit.getServer();
        }

        @Override
        public @NotNull String getName() {
            return playerName;
        }

        @Override
        public @NotNull Spigot spigot() {
            return new Spigot();
        }

        @Override
        public @NotNull Component name() {
            return Component.text(playerName);
        }

        @Override
        public boolean isPermissionSet(@NotNull String name) {
            return false;
        }

        @Override
        public boolean isPermissionSet(@NotNull Permission perm) {
            return false;
        }

        @Override
        public boolean hasPermission(@NotNull String name) {
            return false;
        }

        @Override
        public boolean hasPermission(@NotNull Permission perm) {
            return false;
        }

        @Override
        public @NotNull PermissionAttachment addAttachment(@NotNull Plugin plugin, @NotNull String name, boolean value) {
            return perms.addAttachment(plugin, name, value);
        }

        @Override
        public @NotNull PermissionAttachment addAttachment(@NotNull Plugin plugin) {
            return perms.addAttachment(plugin);
        }

        @Override
        public @Nullable PermissionAttachment addAttachment(@NotNull Plugin plugin, @NotNull String name, boolean value, int ticks) {
            return perms.addAttachment(plugin, name, value, ticks);
        }

        @Override
        public @Nullable PermissionAttachment addAttachment(@NotNull Plugin plugin, int ticks) {
            return perms.addAttachment(plugin, ticks);
        }

        @Override
        public void removeAttachment(@NotNull PermissionAttachment attachment) {
            perms.removeAttachment(attachment);
        }

        @Override
        public void recalculatePermissions() {
        }

        @Override
        public @NotNull Set<PermissionAttachmentInfo> getEffectivePermissions() {
            return Set.of();
        }

        @Override
        public boolean isOp() {
            return false;
        }

        @Override
        public void setOp(boolean value) {
        }
    }
}
