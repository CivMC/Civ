package net.civmc.zorweth.soul;

import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record SoulItem(@NotNull UUID owner, @NotNull UUID id) {

    private static final NamespacedKey OWNER = new NamespacedKey("zorweth", "soul_owner");
    private static final NamespacedKey ID = new NamespacedKey("zorweth", "soul_id");
    private static final NamespacedKey NAME = new NamespacedKey("zorweth", "soul_name");

    public static @Nullable SoulItem read(final @Nullable ItemStack item) {
        if (item == null || item.getType() != Material.RECOVERY_COMPASS) {
            return null;
        }
        final String owner = item.getPersistentDataContainer().get(OWNER, PersistentDataType.STRING);
        final String id = item.getPersistentDataContainer().get(ID, PersistentDataType.STRING);
        return owner == null || id == null ? null : new SoulItem(UUID.fromString(owner), UUID.fromString(id));
    }

    public @NotNull ItemStack create(final @NotNull Player player, final int radius, final @NotNull String timeout) {
        final ItemStack item = ItemStack.of(Material.RECOVERY_COMPASS);
        item.editMeta(meta -> {
            meta.setItemModel(Material.HEART_OF_THE_SEA.getKey());
            meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, owner.toString());
            meta.getPersistentDataContainer().set(ID, PersistentDataType.STRING, id.toString());
            meta.getPersistentDataContainer().set(NAME, PersistentDataType.STRING, player.getName());
            meta.setMaxStackSize(1);
        });
        updateAppearance(item, true, radius, timeout);
        return item;
    }

    // A different server may not have seen the latest recall yet. Keep the identity intact.
    public static void updateAppearance(final @NotNull ItemStack item, final boolean valid, final int radius,
                                        final @NotNull String timeout) {
        item.editMeta(meta -> {
            final String name = meta.getPersistentDataContainer().get(NAME, PersistentDataType.STRING);
            meta.setEnchantmentGlintOverride(valid);
            if (!valid) {
                meta.itemName(Component.text("Faded Soul of " + name, NamedTextColor.DARK_GRAY));
                meta.lore(List.of(Component.text("This soul is no longer valid.", NamedTextColor.GRAY)));
                return;
            }
            meta.itemName(Component.text("Soul of " + name, NamedTextColor.AQUA));
            meta.lore(List.of(
                Component.text("Used in some factories to power production.", NamedTextColor.GRAY),
                Component.text("Range: " + radius + " blocks", NamedTextColor.GRAY),
                Component.text("Dormant after " + timeout + " offline", NamedTextColor.GRAY)
            ));
        });
    }
}
