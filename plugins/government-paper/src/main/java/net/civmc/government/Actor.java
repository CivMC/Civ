package net.civmc.government;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Who is acting: an in-game player, or a player using the website (whose request the plugin runs on their behalf).
 * Command code uses getUniqueId()/getName() for both; things that need a body in the world call ingame().
 */
final class Actor {

    private final CommandSender sender;
    private final UUID id;
    private final String name;

    private Actor(CommandSender sender, UUID id, String name) {
        this.sender = sender;
        this.id = id;
        this.name = name;
    }

    /** The actor behind a command sender, or null for the console. */
    static Actor of(CommandSender sender) {
        if (sender instanceof Player p) {
            return new Actor(sender, p.getUniqueId(), p.getName());
        }
        if (sender instanceof Web.WebSender w) {
            return new Actor(sender, w.player, w.playerName);
        }
        return null;
    }

    UUID getUniqueId() {
        return id;
    }

    String getName() {
        return name;
    }

    CommandSender sender() {
        return sender;
    }

    boolean onWeb() {
        return sender instanceof Web.WebSender;
    }

    /** The in-game player, if this actor is acting in game and online. */
    Player player() {
        return sender instanceof Player ? Bukkit.getPlayer(id) : null;
    }

    /** Returns the in-game player, or tells the actor this needs doing in game and returns null. */
    Player ingame() {
        Player p = player();
        if (p == null) {
            Msg.err(sender, "That has to be done in game.");
        }
        return p;
    }
}
