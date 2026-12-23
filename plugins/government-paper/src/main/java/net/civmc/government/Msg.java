package net.civmc.government;

import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.NameLayerAPI;

/** Chat formatting and argument parsing shared by every part of the plugin. */
final class Msg {

    static final MiniMessage MM = MiniMessage.miniMessage();

    private Msg() {
    }

    /**
     * Minecraft treats the section sign as a legacy colour code (and clients cannot type it), so in game a law's
     * "§41.41.5" is shown as "Sec. 41.41.5". The website shows the real symbol.
     */
    static Component mm(String miniMessage) {
        return MM.deserialize(miniMessage.replace("§", "Sec. "));
    }

    static void send(CommandSender sender, String miniMessage) {
        if (sender != null) {
            sender.sendMessage(mm(miniMessage));
        }
    }

    static void send(UUID player, String miniMessage) {
        Player p = Bukkit.getPlayer(player);
        if (p != null) {
            send(p, miniMessage);
        }
    }

    /** Sends plain text as an error. The text is escaped, so player input is safe here. */
    static void err(CommandSender sender, String text) {
        send(sender, "<red>" + esc(text));
    }

    static void ok(CommandSender sender, String text) {
        send(sender, "<green>" + esc(text));
    }

    static String esc(Object text) {
        return MM.escapeTags(text == null ? "" : text.toString());
    }

    static String name(UUID uuid) {
        if (uuid == null) {
            return "nobody";
        }
        String name = NameLayerAPI.getCurrentName(uuid);
        return name != null ? name : uuid.toString().substring(0, 8);
    }

    static String name(String uuid) {
        return uuid == null ? "nobody" : name(UUID.fromString(uuid));
    }

    static UUID uuid(String playerName) {
        return playerName == null ? null : NameLayerAPI.getUUID(playerName);
    }

    static String arg(String[] args, int index) {
        return index < args.length ? args[index] : null;
    }

    static String rest(String[] args, int from) {
        return from >= args.length ? "" : String.join(" ", Arrays.copyOfRange(args, from, args.length)).trim();
    }

    static Integer num(String[] args, int index) {
        try {
            return index < args.length ? Integer.parseInt(args[index].replace("#", "")) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses durations like 90m, 12h, 3d or 1d12h into seconds, or -1 if invalid. */
    static long duration(String text) {
        if (text == null || !text.matches("(\\d+[dhm])+")) {
            return -1;
        }
        long total = 0;
        for (String part : text.split("(?<=[dhm])")) {
            long n = Long.parseLong(part.substring(0, part.length() - 1));
            total += switch (part.charAt(part.length() - 1)) {
                case 'd' -> n * 86_400;
                case 'h' -> n * 3_600;
                default -> n * 60;
            };
        }
        return total;
    }

    static String dur(long seconds) {
        seconds = Math.max(0, seconds);
        long d = seconds / 86_400;
        long h = seconds % 86_400 / 3_600;
        long m = seconds % 3_600 / 60;
        return (d > 0 ? d + "d " : "") + (h > 0 || d > 0 ? h + "h " : "") + m + "m";
    }

    static String date(Timestamp timestamp) {
        return timestamp == null ? "-" : new SimpleDateFormat("yyyy-MM-dd HH:mm").format(timestamp);
    }

    static void usage(CommandSender sender, String... lines) {
        StringBuilder out = new StringBuilder("<red>Usage:");
        for (String line : lines) {
            out.append("\n<gray>").append(esc(line));
        }
        send(sender, out.toString());
    }
}
