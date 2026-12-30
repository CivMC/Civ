package com.github.maxopoly.essenceglue;

import com.github.maxopoly.KiraBukkitGateway.KiraBukkitGatewayPlugin;
import com.github.maxopoly.essenceglue.reward.Rewarder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

public class RewardManager {

    private final Rewarder rewarder;
    private final int dailyReward;
    private final int voteReward;

    public RewardManager(Rewarder rewarder, int dailyReward, int voteReward) {
        this.rewarder = rewarder;
        this.dailyReward = dailyReward;
        this.voteReward = voteReward;
    }

    public void giveLoginReward(final @NotNull Player player, final int streak) {
        final boolean guildTag = Bukkit.getPluginManager().isPluginEnabled("KiraBukkitGateway")
            && KiraBukkitGatewayPlugin.getInstance().hasGuildTag(player.getUniqueId());
        player.sendMessage(Component.text("You've received your daily login reward", NamedTextColor.GREEN));
        if (guildTag) {
            player.sendMessage(Component.text("+1 essence for displaying the CivMC Discord tag!", NamedTextColor.AQUA));
        }
        rewarder.reward(player, dailyReward * streak + (guildTag ? 1 : 0));
    }

    public void giveVoteReward(Player p, String page) {
        p.sendMessage(ChatColor.GREEN + "You received a reward for voting on " + page);
        rewarder.reward(p, voteReward);
    }

}
