package net.civmc.government;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.dependencies.jda.api.entities.User;
import github.scarsz.discordsrv.util.DiscordUtil;
import java.util.UUID;

/**
 * Direct messages through DiscordSRV, for players who have linked their Discord account. Only loaded when DiscordSRV
 * is installed, so the plugin works without it.
 */
final class DiscordBridge {

    private DiscordBridge() {
    }

    static boolean dm(UUID player, String text) {
        try {
            String discordId = DiscordSRV.getPlugin().getAccountLinkManager().getDiscordId(player);
            if (discordId == null) {
                return false;
            }
            User user = DiscordUtil.getUserById(discordId);
            if (user == null) {
                return false;
            }
            DiscordUtil.privateMessage(user, text);
            return true;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
