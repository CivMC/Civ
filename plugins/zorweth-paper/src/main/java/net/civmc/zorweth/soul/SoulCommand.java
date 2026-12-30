package net.civmc.zorweth.soul;

import co.aikar.commands.BaseCommand;
import co.aikar.commands.annotation.CommandAlias;
import co.aikar.commands.annotation.Default;
import co.aikar.commands.annotation.Description;
import co.aikar.commands.annotation.Subcommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

@CommandAlias("soul")
public final class SoulCommand extends BaseCommand {
    private final SoulManager souls;

    public SoulCommand(final @NotNull SoulManager souls) {
        this.souls = souls;
    }

    @Default
    public void onDefault(final @NotNull Player player) {
        player.sendMessage(Component.text("Use ", TextColor.color(55, 159, 163))
            .append(Component.text("/soul recall", NamedTextColor.AQUA))
            .append(Component.text(" to receive your soul as an item. This invalidates your previous soul item.")));
    }

    @Subcommand("recall")
    @Description("Receive your soul and invalidate your previous one")
    public void recall(final @NotNull Player player) {
        souls.recall(player);
    }
}
