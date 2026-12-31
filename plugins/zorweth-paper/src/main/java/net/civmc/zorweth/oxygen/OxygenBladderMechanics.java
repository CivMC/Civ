package net.civmc.zorweth.oxygen;

import com.dre.brewery.Brew;
import com.dre.brewery.recipe.BRecipe;
import java.util.concurrent.ThreadLocalRandom;
import net.civmc.zorweth.ZorwethPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class OxygenBladderMechanics {

    public static final double CONSUME_ITEM_PLAYER_OXYGEN_THRESHOLD = 1;
    private final double tankBreakChance;

    public OxygenBladderMechanics(final double tankBreakChance) {
        this.tankBreakChance = tankBreakChance;
    }

    public double getOxygenDrain(final Player player, double amount, ActivityManager.Activity activity) {
        ItemStack bladder = OxygenBladder.getOxygenBladder(player);
        if (!OxygenBladder.supportsActivity(bladder, activity)) {
            amount *= 2;
        }
        return amount;
    }

    public double refillPlayerOxygen(final Player player, final double oxygenPerItem,
                                      final double playerOxygen) {
        if (playerOxygen > CONSUME_ITEM_PLAYER_OXYGEN_THRESHOLD) {
            return 0;
        }
        if (OxygenBladder.getOxygenBladder(player) == null) {
            return 0;
        }
        return consumeOneOxygenItem(player, oxygenPerItem, playerOxygen);
    }

    private double consumeOneOxygenItem(final Player player, final double oxygenPerItem, final double playerOxygen) {
        @Nullable ItemStack @NotNull [] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            final double bottledOxygen = OxygenBottle.isCrudeOxygen(item) ? oxygenPerItem : getOxygenBrewAmount(item);
            if (bottledOxygen > 0) {
                final double cap = OxygenBladder.getPassiveLimit(OxygenBladder.getMaxOxygen(player));
                if (playerOxygen >= cap) {
                    continue;
                }
                consumeItem(player, item);
                item.subtract(1);
                return Math.min(bottledOxygen, cap - playerOxygen);
            }
            final boolean advanced = OxygenTank.isFilledAdvancedOxygenTank(item);
            if (advanced || OxygenTank.isFilledBasicOxygenTank(item)) {
                consumeItem(player, item);
                player.getInventory().setItem(i, getConsumedTankResult(player, advanced));
                return advanced ? OxygenTank.ADVANCED_OXYGEN_TANK_AMOUNT : OxygenTank.BASIC_OXYGEN_TANK_AMOUNT;
            }
        }
        return 0;
    }

    public @NotNull ItemStack getConsumedTankResult(final @NotNull Player player, final boolean advanced) {
        if (ThreadLocalRandom.current().nextDouble() < this.tankBreakChance) {
            Bukkit.getScheduler().runTaskLater(JavaPlugin.getPlugin(ZorwethPlugin.class), () -> {
                player.playSound(player, Sound.BLOCK_GLASS_BREAK, 1, 1);
            }, 8);
            return advanced ? OxygenTank.createBrokenAdvancedOxygenTank() : OxygenTank.createBrokenBasicOxygenTank();
        }
        return advanced ? OxygenTank.createEmptyAdvancedOxygenTank() : OxygenTank.createEmptyBasicOxygenTank();
    }

    private double getOxygenBrewAmount(final ItemStack item) {
        if (item == null || item.isEmpty()) {
            return 0;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("BreweryX")) {
            return 0;
        }
        final Brew brew = Brew.get(item);
        if (brew == null) {
            return 0;
        }
        final BRecipe recipe = brew.getCurrentRecipe();
        if (recipe == null || !OxygenManager.OXYGEN_BREW_RECIPE_NAME.equals(recipe.getRecipeName())) {
            return 0;
        }
        return OxygenManager.OXYGEN_BREW_AMOUNT * (brew.getQuality() / 10D);
    }

    private void consumeItem(final Player player, final ItemStack item) {
        final Component itemName = item.effectiveName();
        player.playSound(player, Sound.BLOCK_BREWING_STAND_BREW, 1, 1);
        player.sendMessage(Component.text("Oxygen bladder consumed ", NamedTextColor.GRAY)
            .append(itemName)
            .decorate(TextDecoration.ITALIC));
    }
}
