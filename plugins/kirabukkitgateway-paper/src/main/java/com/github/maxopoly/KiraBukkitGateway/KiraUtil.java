package com.github.maxopoly.KiraBukkitGateway;

import com.programmerdan.minecraft.banstick.data.BSBan;
import com.programmerdan.minecraft.banstick.data.BSPlayer;
import java.util.UUID;
import org.bukkit.ChatColor;

public class KiraUtil {

    public static boolean isBanned(UUID uuid) {
        BSPlayer player = BSPlayer.byUUID(uuid);
        BSBan ban = player == null ? null : player.getBan();
        if (ban == null || ban.hasBanExpired()) {
            return false;
        }
        ConfigParser config = KiraBukkitGatewayPlugin.getInstance().getConfigParser();
        if (config.isIgnoreAutomatedBans() && !ban.isAdminBan()) {
            return false;
        }
        return !config.isIgnoreTemporaryBans() || ban.getBanEndTime() == null;
    }

    public static String cleanUp(String s) {
        return ChatColor.stripColor(s).replaceAll("[^\\p{InBasic_Latin}\\p{InLatin-1Supplement}]", "");
    }

}
