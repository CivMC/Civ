package com.programmerdan.minecraft.banstick.commands;

import com.programmerdan.minecraft.banstick.data.BSBan;
import com.programmerdan.minecraft.banstick.data.BSPlayer;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.NameLayerAPI;

public class BanStatusCommand implements CommandExecutor {

    public static String name = "banstatus";

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String cmdString, String[] arguments) {
        if (arguments.length < 1) {
            return false;
        }
        String toTap = arguments[0];

        UUID playerId = null;
        if (toTap.length() <= 16) {
            try {
                playerId = NameLayerAPI.getUUID(toTap);
            } catch (NoClassDefFoundError ncde) {
                // NameLayer not installed
            }
            if (playerId == null) {
                Player match = Bukkit.getPlayer(toTap);
                if (match != null) {
                    playerId = match.getUniqueId();
                }
            }
        } else if (toTap.length() == 36) {
            try {
                playerId = UUID.fromString(toTap);
            } catch (IllegalArgumentException iae) {
                sender.sendMessage(ChatColor.RED + "Unable to process uuid " + ChatColor.DARK_RED + toTap);
                return true;
            }
        }

        if (playerId == null) {
            sender.sendMessage(ChatColor.RED + "Unable to find " + ChatColor.DARK_RED + toTap);
            return true;
        }

        BSPlayer player = BSPlayer.byUUID(playerId);
        if (player == null) {
            sender.sendMessage("No Player records for " + toTap);
            return true;
        }

        BSBan ban = player.getBan();
        if (ban == null || ban.hasBanExpired()) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.GREEN + ": Player does not have an indefinite/permanent ban");
        } else if (!ban.isAdminBan()) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.GREEN + ": Player does not have an indefinite/permanent ban");
        }
        else if (ban.getMessage().contains("[Association]")) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.RED + ": Permanently banned - on Association list");
        }
        else if (ban.getBanEndTime() == null) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.RED + ": Banned, no expiration date");
        } else {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.GREEN + ": Player does not have an indefinite/permanent ban");
        }
        return true;
    }
}