package com.github.civcraft.donum.commands.commands;

import co.aikar.commands.BaseCommand;
import co.aikar.commands.annotation.CommandAlias;
import co.aikar.commands.annotation.CommandCompletion;
import co.aikar.commands.annotation.CommandPermission;
import co.aikar.commands.annotation.Description;
import co.aikar.commands.annotation.Optional;
import co.aikar.commands.annotation.Syntax;
import com.github.civcraft.donum.Donum;
import com.github.civcraft.donum.gui.DeathInventoryGUI;
import java.util.UUID;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.entity.Player;
import vg.civcraft.mc.namelayer.NameLayerAPI;

public class DeliverDeath extends BaseCommand {

    // Each one is a full inventory loaded from the database, so keep it to what the GUI can reasonably page through
    private static final int MAX_INVENTORIES = 200;

    @CommandAlias("deliverdeath")
    @Syntax("<player> [inventoriesToGet]")
    @Description("Shows death inventories for a player, by default the last 25")
    @CommandCompletion("@players")
    @CommandPermission("donum.op")
    public void execute(Player player, String targetPlayer, @Optional String inventoriesToGet) {
        UUID delUUID = NameLayerAPI.getUUID(targetPlayer);
        if (delUUID == null) {
            player.sendMessage(ChatColor.RED + "This player has never logged into civcraft");
            return;
        }
        int amountToRetrieve;
        if (inventoriesToGet != null) {
            try {
                amountToRetrieve = Integer.parseInt(inventoriesToGet);
            } catch (NumberFormatException e) {
                player.sendMessage(ChatColor.RED + inventoriesToGet + " is not a valid number");
                return;
            }
        } else {
            amountToRetrieve = 25;
        }
        if (amountToRetrieve < 1 || amountToRetrieve > MAX_INVENTORIES) {
            player.sendMessage(ChatColor.RED + "Please choose between 1 and " + MAX_INVENTORIES + " inventories");
            return;
        }
        UUID viewer = player.getUniqueId();
        Donum.getManager().loadDeathInventories(delUUID, amountToRetrieve, inventories -> {
            // showScreen() does nothing if the viewer went offline meanwhile
            new DeathInventoryGUI(viewer, inventories).showScreen();
        });
    }
}
