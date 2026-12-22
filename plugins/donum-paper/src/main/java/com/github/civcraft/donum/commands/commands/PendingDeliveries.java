package com.github.civcraft.donum.commands.commands;

import co.aikar.commands.BaseCommand;
import co.aikar.commands.annotation.CommandAlias;
import co.aikar.commands.annotation.CommandCompletion;
import co.aikar.commands.annotation.CommandPermission;
import co.aikar.commands.annotation.Description;
import co.aikar.commands.annotation.Syntax;
import com.github.civcraft.donum.Donum;
import com.github.civcraft.donum.inventories.DeliveryInventory;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.gui.DecorationStack;
import vg.civcraft.mc.civmodcore.inventory.gui.IClickable;
import vg.civcraft.mc.civmodcore.inventory.gui.MultiPageView;
import vg.civcraft.mc.namelayer.NameLayerAPI;

public class PendingDeliveries extends BaseCommand {

    @CommandAlias("pendingdeliveries|opendeliveries")
    @Description("Opens an inventory to show which items have been sent to the player's delivery inventory")
    @Syntax("<player>")
    @CommandCompletion("@players")
    @CommandPermission("donum.op")
    public void execute(Player player, String targetPlayer) {
        UUID delUUID = NameLayerAPI.getUUID(targetPlayer);
        if (delUUID == null) {
            player.sendMessage(ChatColor.RED + "This player has never logged into the server");
            return;
        }

        DeliveryInventory delInv = Donum.getManager().getDeliveryInventory(delUUID);
        if (delInv == null) {
            player.sendMessage(ChatColor.RED + "Player inventory isn't loaded yet, try again in a few seconds");
            return;
        }

        // Read-only view: the items shown are copies, so they must not be takeable
        List<IClickable> items = new ArrayList<>();
        for (ItemStack is : delInv.getInventory().getItemStackRepresentation()) {
            items.add(new DecorationStack(is));
        }
        new MultiPageView(player, items, NameLayerAPI.getCurrentName(delUUID), true).showScreen();
    }
}
