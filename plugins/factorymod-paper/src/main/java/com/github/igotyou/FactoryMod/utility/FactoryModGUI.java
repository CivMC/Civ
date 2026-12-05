package com.github.igotyou.FactoryMod.utility;

import com.github.igotyou.FactoryMod.FactoryMod;
import com.github.igotyou.FactoryMod.FactoryModManager;
import com.github.igotyou.FactoryMod.eggs.FurnCraftChestEgg;
import com.github.igotyou.FactoryMod.eggs.IFactoryEgg;
import com.github.igotyou.FactoryMod.powerManager.ElectricityPowerManager;
import com.github.igotyou.FactoryMod.powerManager.PowerManagerFactory;
import com.github.igotyou.FactoryMod.recipes.IRecipe;
import com.github.igotyou.FactoryMod.recipes.InputRecipe;
import com.github.igotyou.FactoryMod.recipes.Upgraderecipe;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.stream.Collectors;
import net.civmc.zorweth.electricity.ElectricityFormatting;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.inventory.gui.DecorationStack;
import vg.civcraft.mc.civmodcore.inventory.gui.IClickable;
import vg.civcraft.mc.civmodcore.inventory.gui.LClickable;
import vg.civcraft.mc.civmodcore.inventory.gui.components.ComponableInventory;
import vg.civcraft.mc.civmodcore.inventory.gui.components.ComponableSection;
import vg.civcraft.mc.civmodcore.inventory.gui.components.ContentAligners;
import vg.civcraft.mc.civmodcore.inventory.gui.components.InventoryComponent;
import vg.civcraft.mc.civmodcore.inventory.gui.components.Scrollbar;
import vg.civcraft.mc.civmodcore.inventory.gui.components.SlotPredicates;
import vg.civcraft.mc.civmodcore.inventory.gui.components.StaticDisplaySection;
import vg.civcraft.mc.civmodcore.inventory.gui.history.HistoryItem;
import vg.civcraft.mc.civmodcore.inventory.gui.history.HistoryTracker;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;
import vg.civcraft.mc.civmodcore.inventory.items.ItemUtils;

public class FactoryModGUI {

    // target/result egg is key, parent is value
    private static Map<FurnCraftChestEgg, FurnCraftChestEgg> upgradeMapping;

    public static void initUpgradeMapping(FactoryModManager manager) {
        upgradeMapping = new HashMap<>();
        for (IFactoryEgg egg : manager.getAllFactoryEggs()) {
            if (!(egg instanceof FurnCraftChestEgg)) {
                continue;
            }
            FurnCraftChestEgg fccEgg = (FurnCraftChestEgg) egg;
            for (IRecipe rec : fccEgg.getRecipes()) {
                if (rec instanceof Upgraderecipe) {
                    Upgraderecipe uRec = (Upgraderecipe) rec;
                    upgradeMapping.put(uRec.getEgg(), fccEgg);
                }
            }
        }
    }

    private Player player;
    private InventoryComponent topHalfComponent;
    private ComponableInventory inventory;
    private FurnCraftChestEgg currentFactory;
    private HistoryTracker<FMCHistoryItem> history;

    public FactoryModGUI(Player player) {
        this.player = player;
        this.history = new HistoryTracker<>();
    }

    public void showFactoryOverview(boolean addToHistory) {
        if (inventory == null) {
            inventory = new ComponableInventory(ChatColor.DARK_GREEN + "" + ChatColor.BOLD + "Factories", 6, player);
        } else {
            inventory.clear();
            topHalfComponent = null;
        }
        if (addToHistory) {
            history.add(new FMCHistoryItem() {

                @Override
                public void setStateTo() {
                    showFactoryOverview(false);
                }

                @Override
                String toText() {
                    return "Factory overview";
                }
            });
        }
        List<IClickable> clicks = new ArrayList<>();
        List<IFactoryEgg> eggList = new ArrayList<>(FactoryMod.getInstance().getManager().getAllFactoryEggs());
        Collections.sort(eggList, (o1, o2) -> o1.getName().compareTo(o2.getName()));
        for (IFactoryEgg egg : eggList) {
            if (!(egg instanceof FurnCraftChestEgg)) {
                continue;
            }
            FurnCraftChestEgg fccEgg = (FurnCraftChestEgg) egg;
            InputRecipe firstRec = (InputRecipe) fccEgg.getRecipes().get(0);
            ItemStack is = firstRec.getRecipeRepresentationType();
            ItemUtils.setDisplayName(is, ChatColor.DARK_GREEN + fccEgg.getName());
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.DARK_AQUA + "Fuel: " + ChatColor.GRAY + ItemUtils.getItemName(fccEgg.getFuel().getType()));
            lore.add("");
            lore.add(ChatColor.GOLD + String.valueOf(fccEgg.getRecipes().size() + " recipes:"));
            lore.addAll(buildTruncatedList(fccEgg.getRecipes(), 15));
            ItemUtils.addLore(is, lore);
            clicks.add(new LClickable(is, p -> {
                showForFactory(fccEgg);
            }));
        }
        Scrollbar middleBar = new Scrollbar(clicks, 45, 5, ContentAligners.getCenteredInOrder(clicks.size(), 45, 9));
        inventory.addComponent(middleBar, SlotPredicates.rows(5));
        StaticDisplaySection bottomLine = new StaticDisplaySection(9);
        if (history.hasPrevious()) {
            bottomLine.set(getBackClick(), 4);
        }
        inventory.addComponent(bottomLine, SlotPredicates.rows(1));
        inventory.show();
    }

    public void showForFactory(FurnCraftChestEgg factory) {
        showRecipeFor(factory, null, true);
    }

    public void showForFactory(FurnCraftChestEgg factory, InputRecipe recipe) {
        if (this.currentFactory == null) {
            this.currentFactory = factory;
        }
        showRecipeFor(factory, recipe, true);
    }

    private IClickable produceRecipeClickable(InputRecipe rec) {
        ItemStack is = rec.getRecipeRepresentation();
        return new LClickable(is, p -> showRecipeFor(currentFactory, rec, true));
    }

    private IClickable getSetupClick(FurnCraftChestEgg factory) {
        ItemStack is = new ItemStack(Material.CRAFTING_TABLE);
        ItemUtils.setDisplayName(is, ChatColor.GOLD + "Show creation cost");
        if (factory.getSetupCost() != null) {
            ItemUtils.addLore(is, ChatColor.GREEN + factory.getName() + " can be created directly");
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GOLD + "Required materials:");
            for (Entry<ItemStack, Integer> entry : factory.getSetupCost().getAllItems().entrySet()) {
                lore.add(ChatColor.GRAY + " - " + ChatColor.AQUA + entry.getValue() + " "
                    + ItemUtils.getItemName(entry.getKey()));
            }
            ItemUtils.addLore(is, lore);
        } else {
            FurnCraftChestEgg parent = getParent(factory);
            if (parent != null) {
                ItemUtils.addLore(is, ChatColor.GREEN + factory.getName() + " is an upgrade of " + parent.getName());
                Upgraderecipe upRec = getUpgradeRecipe(factory, parent);
                if (upRec != null) {
                    List<String> lore = new ArrayList<>();
                    lore.add(ChatColor.GOLD + "Required materials for the upgrade:");
                    for (Entry<ItemStack, Integer> entry : upRec.getInput().getAllItems().entrySet()) {
                        lore.add(ChatColor.GRAY + " - " + ChatColor.AQUA + entry.getValue() + " "
                            + ItemUtils.getItemName(entry.getKey()));
                    }
                    ItemUtils.addLore(is, lore);
                    return new LClickable(is, p -> showRecipeFor(factory, upRec, true));
                }
            }
        }
        return new LClickable(is, p -> showFactoryCreation(factory, true));
    }

    private DecorationStack getFuelClick(final @NotNull FurnCraftChestEgg factory, final @Nullable InputRecipe recipe) {
        final ItemStack icon = factory.getFuel().clone();
        final List<Component> lore = new ArrayList<>();
        if (recipe == null) {
            lore.add(Component.text("No fuel setup cost", NamedTextColor.AQUA));
        } else {
            if (recipe.allowBurning()) {
                lore.add(Component.text("- " + recipe.getTotalFuelConsumed() + " ", NamedTextColor.AQUA)
                    .append(Component.translatable(icon.getType())));
            }
            if (recipe.allowElectricity() && PowerManagerFactory.supportsElectricity(icon)) {
                final int recipeInterval = recipe.getFuelConsumptionIntervall();
                final int fuelInterval = recipeInterval > 0 ? recipeInterval : factory.getFuelConsumptionInterval();
                final int updateTime = factory.getUpdateTime();
                final long chargedTicks = (long) Math.ceilDiv(recipe.getProductionTime(), updateTime) * updateTime;
                final long joules = chargedTicks * ElectricityPowerManager.getPowerPerTick(fuelInterval);
                lore.add(Component.text("- Electricity: " + ElectricityFormatting.energy(joules), NamedTextColor.AQUA));
            }
        }
        icon.editMeta(meta -> {
            meta.displayName(Component.text(recipe == null ? "Fuel setup cost for this factory" : "Fuel cost for recipe",
                NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        });
        return new DecorationStack(icon);
    }

    private IClickable getBackClick() {
        if (!history.hasPrevious()) {
            return null;
        }
        FMCHistoryItem previous = history.peekPrevious();
        LClickable click = new LClickable(Material.SPECTRAL_ARROW, ChatColor.GOLD + "Show previous page", p -> {
            FMCHistoryItem actualPrevious = history.goBack();
            actualPrevious.setStateTo();
        });
        ItemUtils.addLore(click.getItemStack(), ChatColor.GREEN + previous.toText());
        return click;
    }

    private Upgraderecipe getUpgradeRecipe(FurnCraftChestEgg child, FurnCraftChestEgg parent) {
        if (child == null || parent == null) {
            return null;
        }
        for (IRecipe rec : parent.getRecipes()) {
            if (rec instanceof Upgraderecipe) {
                Upgraderecipe uRec = (Upgraderecipe) rec;
                if (uRec.getEgg() == child) {
                    return uRec;
                }
            }
        }
        return null;
    }

    private void showFactoryCreation(FurnCraftChestEgg factory, boolean addToHistory) {
        showRecipeFor(factory, null, addToHistory);
    }

    private void showRecipeFor(FurnCraftChestEgg factory, InputRecipe recipe, boolean addToHistory) {
        if (inventory == null) {
            inventory = new ComponableInventory(ChatColor.DARK_GREEN + "Factories", 6, player);
        }
        if (addToHistory) {
            if (recipe == null) {
                history.add(new FMCHistoryItem() {

                    @Override
                    public void setStateTo() {
                        showFactoryCreation(factory, false);
                    }

                    @Override
                    String toText() {
                        return ChatColor.GREEN + "Setup for " + factory.getName();
                    }
                });
            } else {
                history.add(new FMCHistoryItem() {

                    @Override
                    public void setStateTo() {
                        showRecipeFor(factory, recipe, false);
                    }

                    @Override
                    String toText() {
                        return ChatColor.GREEN + "Recipe " + recipe.getName();
                    }
                });
            }
        }
        InventoryComponent updatedTopHalf;
        int rows;
        this.currentFactory = factory;
        if (recipe == null) {
            updatedTopHalf = constructFactoryCreationComponent(factory);
            rows = 6;
        } else {
            updatedTopHalf = constructDetailedRecipeComponent(recipe);
            rows = 5;
        }
        if (this.topHalfComponent != null && this.topHalfComponent.getSize() == updatedTopHalf.getSize()) {
            // recipe before already, so keep recipe selector at bottom in current state
            inventory.removeComponent(this.topHalfComponent);
        } else {
            inventory.clear();
            if (recipe != null) {
                Scrollbar recipeScroll = constructRecipeScrollbar(factory);
                inventory.addComponent(recipeScroll, SlotPredicates.offsetRectangle(1, 9, 5, 0));
            }
        }
        this.topHalfComponent = updatedTopHalf;
        inventory.addComponent(updatedTopHalf, SlotPredicates.rows(rows));
        inventory.update();
        inventory.updatePlayerView();
    }

    private InventoryComponent constructFactoryCreationComponent(FurnCraftChestEgg factory) {
        ComponableSection section = new ComponableSection(54);

        ItemMap costs = null;
        if (factory.getSetupCost() != null) {
            costs = factory.getSetupCost();
        } else {
            FurnCraftChestEgg parent = getParent(factory);
            if (parent != null) {
                InputRecipe upgradeRecipe = getUpgradeRecipe(factory, parent);
                if (upgradeRecipe != null) {
                    costs = upgradeRecipe.getInput();
                }
            }
        }
        List<IClickable> setupClicks = null;
        if (costs != null) {
            setupClicks = costs.getItemStackRepresentation().stream().map(DecorationStack::new)
                .collect(Collectors.toList());
        }
        int size = setupClicks == null ? 0 : setupClicks.size();
        Scrollbar inputSection = new Scrollbar(setupClicks, 24, 8, ContentAligners.getCenteredInOrder(size, 24, 4));
        // top right corner
        inputSection.setBackwardsClickSlot(3);
        section.addComponent(inputSection, SlotPredicates.rectangle(6, 4));

        final FurnCraftChestEgg parent = getParent(factory);
        IClickable fuelClick = getFuelClick(parent == null ? factory : parent, getUpgradeRecipe(factory, parent));
        IClickable setupClick = getSetupClick(factory);
        IClickable backClick = getBackClick();
        IClickable mainMenuClick = getMainMenuClick();
        StaticDisplaySection middleLine = new StaticDisplaySection(null, fuelClick, setupClick, mainMenuClick, backClick);
        section.addComponent(middleLine, SlotPredicates.offsetRectangle(6, 1, 0, 4));

        List<IClickable> recipeClicks = factory.getRecipes().stream().map(i -> (InputRecipe) i)
            .map(this::produceRecipeClickable).collect(Collectors.toList());
        Scrollbar outputSection = new Scrollbar(recipeClicks, 24, 8,
            ContentAligners.getCenteredInOrder(recipeClicks.size(), 24, 4));
        outputSection.setBackwardsClickSlot(3);
        section.addComponent(outputSection, SlotPredicates.offsetRectangle(6, 4, 0, 5));

        return section;
    }

    private IClickable getMainMenuClick() {
        return new LClickable(Material.BOOK, ChatColor.GREEN + "Return to factory overview", p -> {
            showFactoryOverview(true);
        });
    }

    private InventoryComponent constructDetailedRecipeComponent(InputRecipe recipe) {
        ComponableSection section = new ComponableSection(45);

        List<IClickable> inputClicks = recipe.getInputRepresentation(null, null).stream().map(DecorationStack::new)
            .collect(Collectors.toList());
        Scrollbar inputSection = new Scrollbar(inputClicks, 20, 8,
            ContentAligners.getCenteredInOrder(inputClicks.size(), 20, 4));
        // top right corner
        inputSection.setBackwardsClickSlot(3);
        section.addComponent(inputSection, SlotPredicates.rectangle(5, 4));
        final FurnCraftChestEgg parent = getParent(this.currentFactory);
        final FurnCraftChestEgg fuelFactory = parent != null && recipe == getUpgradeRecipe(this.currentFactory, parent)
            ? parent : this.currentFactory;
        IClickable fuelClick = getFuelClick(fuelFactory, recipe);
        IClickable setupClick = getSetupClick(this.currentFactory);
        IClickable backClick = getBackClick();
        IClickable recSumSup = new DecorationStack(recipe.getRecipeRepresentation());
        IClickable mainMenuClick = getMainMenuClick();
        StaticDisplaySection middleLine = new StaticDisplaySection(setupClick, fuelClick, recSumSup, mainMenuClick,
            backClick);
        section.addComponent(middleLine, SlotPredicates.offsetRectangle(5, 1, 0, 4));

        List<IClickable> outputClicks;
        if (recipe instanceof Upgraderecipe) {
            outputClicks = recipe.getOutputRepresentation(null, null).stream().map(i -> new LClickable(i, (p) -> {
                showFactoryCreation(((Upgraderecipe) recipe).getEgg(), true);
            })).collect(Collectors.toList());
        } else {
            outputClicks = recipe.getOutputRepresentation(null, null).stream().map(DecorationStack::new)
                .collect(Collectors.toList());
        }
        Scrollbar outputSection = new Scrollbar(outputClicks, 20, 8,
            ContentAligners.getCenteredInOrder(outputClicks.size(), 20, 4));
        outputSection.setBackwardsClickSlot(3);
        section.addComponent(outputSection, SlotPredicates.offsetRectangle(5, 4, 0, 5));

        return section;
    }

    private Scrollbar constructRecipeScrollbar(FurnCraftChestEgg factory) {
        List<IClickable> recipeClicks = factory.getRecipes().stream().map(i -> (InputRecipe) i)
            .map(this::produceRecipeClickable).collect(Collectors.toList());
        return new Scrollbar(recipeClicks, 9);
    }

    private FurnCraftChestEgg getParent(FurnCraftChestEgg factory) {
        return upgradeMapping.get(factory);
    }

    private List<String> buildTruncatedList(List<IRecipe> input, int maxSize) {
        int totalElements = input.size();
        List<String> loreList = new ArrayList<>();
        List<IRecipe> toDisplayList;
        boolean truncated = false;

        if (totalElements <= maxSize) {
            toDisplayList = input;
        } else {
            toDisplayList = input.subList(0, maxSize);
            truncated = true;
        }

        for (IRecipe item : toDisplayList) {
            if (item instanceof Upgraderecipe) {
                loreList.add(ChatColor.GRAY + " - " + ChatColor.GREEN + item.getName());
            } else {
                loreList.add(ChatColor.GRAY + " - " + ChatColor.AQUA + item.getName());
            }
        }

        if (truncated) {
            int remainingCount = totalElements - maxSize;
            loreList.add(ChatColor.GRAY + "... click for " + remainingCount + " other recipes");
        }
        return loreList;
    }

    private abstract class FMCHistoryItem implements HistoryItem {

        abstract String toText();
    }

}
