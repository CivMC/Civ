package net.civmc.zorweth.electricity;

import java.util.List;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.namelayer.GroupManager.PlayerType;
import vg.civcraft.mc.namelayer.NameLayerAPI;
import vg.civcraft.mc.namelayer.permission.PermissionType;

public final class ElectricityPermissions {

    private ElectricityPermissions() {
    }

    public static void register() {
        PermissionType.registerPermission("USE_HOVERPACK",
            List.of(PlayerType.MEMBERS, PlayerType.MODS, PlayerType.ADMINS, PlayerType.OWNER),
            "Allows using hoverpack transmitters on this group.");
        PermissionType.registerPermission("VIEW_ELECTRICITY",
            List.of(PlayerType.MEMBERS, PlayerType.MODS, PlayerType.ADMINS, PlayerType.OWNER),
            "Allows viewing electricity networks and generators reinforced under this group.");
        PermissionType.registerPermission("UPDATE_ELECTRICITY",
            List.of(PlayerType.MODS, PlayerType.ADMINS, PlayerType.OWNER),
            "Allows toggling generators and depositing or withdrawing fuel under this group.");
    }

    public static boolean canUseHoverpack(final @NotNull Player player, final @NotNull ElectricityNode node) {
        return hasAccess(player, node, "USE_HOVERPACK");
    }

    public static boolean canView(final @NotNull Player player, final @NotNull ElectricityNode node) {
        return hasAccess(player, node, "VIEW_ELECTRICITY");
    }

    public static boolean canUpdate(final @NotNull Player player, final @NotNull ElectricityNode node) {
        return hasAccess(player, node, "UPDATE_ELECTRICITY");
    }

    private static boolean hasAccess(final @NotNull Player player, final @NotNull ElectricityNode node,
                                     final @NotNull String permission) {
        final String group = node.getGroup();
        return group == null || NameLayerAPI.getGroupManager().hasAccess(group, player.getUniqueId(),
            PermissionType.getPermission(permission));
    }
}
