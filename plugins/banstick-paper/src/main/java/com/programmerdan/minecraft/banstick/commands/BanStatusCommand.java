package com.programmerdan.minecraft.banstick.commands;

import com.programmerdan.minecraft.banstick.data.BSBan;
import com.programmerdan.minecraft.banstick.data.BSPlayer;

import com.programmerdan.minecraft.banstick.BanStick;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.NameLayerAPI;

public class BanStatusCommand implements CommandExecutor {

    public static String name = "banstatus";

    private final Map<UUID, Integer> uses = new HashMap<>();
    private LocalDate usageDay = LocalDate.now(ZoneOffset.UTC);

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

        if (!tryUse(sender)) {
            sender.sendMessage(ChatColor.RED + "You have reached your daily limit for this command.");
            return true;
        }

        BSPlayer player = BSPlayer.byUUID(playerId);
        if (player == null) {
            sender.sendMessage("No Player records for " + toTap);
            return true;
        }

        /*
        Bans are split into 4 distinct 'buckets'
        1) No Information - This applies to automatic vpn/multi bans, any ban length below 'extended' days, and anyone not banned
        2) Indefinitely banned - this applies to anyone with a ban length above the 'extended' days, if a value is set.
        Otherwise no bans will fall into this bucket
        3) Permanently banned - this applies to anyone without a ban length set, such as those whos bans are permanent pending appeal or are unset
        4) Association banned - this applies to anyone on the association ban list, or technically speaking anyone whos ban message includes [association] brackets included

        As you can see, the 2nd indefinite bucket is based on the hidden config option, so may not always be present.
        */
        BSBan ban = player.getBan();
        if (ban == null || ban.hasBanExpired()) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.GREEN + ": No ban information available");
        } else if (!ban.isAdminBan()) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.GREEN + ": No ban information available");
        }
        else if (ban.getMessage() != null && ban.getMessage().toLowerCase().contains("[association]")) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.RED + ": Permanently banned - on Association list");
        }
        else if (ban.getMessage() != null && ban.getMessage().toLowerCase().contains("[alt-association]")) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.RED + ": Permanently banned - on alt list");
        }
        else if (ban.getBanEndTime() == null) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.RED + ": Player is permanently banned");
        }
        else if (isExtendedBan(ban, sender)) {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.RED + ": Player is indefinitely banned");
        }
         else {
            sender.sendMessage(ChatColor.WHITE + player.getName() + ChatColor.GREEN + ": No ban information available");
        }
        return true;
    }

        private boolean isExtendedBan(BSBan ban, CommandSender sender) {
        int days = BanStick.getPlugin().getConfig().getInt("banstatus.extendedBanDays");
        long length = ban.getBanEndTime().getTime() - System.currentTimeMillis();

        return days >= 0 && length > TimeUnit.DAYS.toMillis(days);
    }

    private boolean tryUse(CommandSender sender) {
        if (!(sender instanceof Player user) || sender.hasPermission("banstick.status.unlimited")) {
            return true; // console and exempt staff
        }

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (!today.equals(usageDay)) {
            uses.clear();
            usageDay = today;
        }

        int limit = BanStick.getPlugin().getConfig().getInt("banstatus.dailyLimit", 3);
        int used = uses.getOrDefault(user.getUniqueId(), 0);
        if (limit >= 0 && used >= limit) {
            return false;
        }

        uses.put(user.getUniqueId(), used + 1);
        return true;
    }
}
