package com.github.igotyou.FactoryMod.recipes;

import com.github.igotyou.FactoryMod.FactoryMod;
import com.github.igotyou.FactoryMod.factories.FurnCraftChestFactory;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.world.block.BlockState;
import isaac.bastion.Bastion;
import isaac.bastion.Permissions;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.GeneratorDefinition;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.OilGenerator;
import net.civmc.zorweth.oxygen.OxygenManager;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Particle.DustOptions;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Furnace;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.citadel.Citadel;
import vg.civcraft.mc.citadel.model.Reinforcement;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockDataObjectLoadStatus;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleDataObject;
import vg.civcraft.mc.namelayer.permission.PermissionType;

public class BuildGeneratorRecipe extends InputRecipe {

    private static final DustOptions RED_DUST = new DustOptions(Color.RED, 1.0f);

    private int timesRun = 0;
    private BukkitTask task;

    private final Clipboard clipboard;
    private final GeneratorDefinition generator;

    private final int width;
    private final int depth;
    private final int height;
    private final int levelIntervalTicks;

    public BuildGeneratorRecipe(final @NotNull String identifier, final @NotNull String name, final int productionTime,
                                final @NotNull ItemMap input, final int levelIntervalTicks, final @NotNull String generatorKey) {
        super(identifier, name, productionTime, input);
        this.generator = Objects.requireNonNull(ZorwethPlugin.getPlugin(ZorwethPlugin.class).getGeneratorDefinition(generatorKey),
            "Unknown generator: " + generatorKey);
        this.clipboard = this.generator.clipboard();
        this.width = clipboard.getDimensions().getX();
        this.depth = clipboard.getDimensions().getZ();
        this.height = clipboard.getDimensions().getY();
        this.levelIntervalTicks = levelIntervalTicks;
    }

    @Override
    public List<ItemStack> getInputRepresentation(final Inventory i, final FurnCraftChestFactory fccf) {
        if (i == null) {
            return input.getItemStackRepresentation();
        }
        return createLoredStacksForInfo(i);
    }

    @Override
    public List<ItemStack> getOutputRepresentation(final Inventory i, final FurnCraftChestFactory fccf) {
        return List.of(new ItemStack(OilGenerator.TYPE));
    }

    @Override
    public List<String> getTextualOutputRepresentation(final Inventory i, final FurnCraftChestFactory fccf) {
        return List.of("Builds a " + this.generator.name());
    }

    @Override
    public Material getRecipeRepresentationMaterial() {
        return Material.BLAST_FURNACE;
    }

    @Override
    public EffectFeasibility evaluateEffectFeasibility(Inventory inputInv, Inventory outputInv, FurnCraftChestFactory fccf) {
        Location generatorLocation = getGeneratorLocation(getNorthWestOrigin(fccf));
        if (!canRegisterGenerator(generatorLocation)) {
            return new EffectFeasibility(false, "generator already exists");
        }
        if (!isEmpty(fccf)) {
            drawArea(fccf);
            return new EffectFeasibility(false, "build requires clear area");
        }
        OxygenManager oxygenMan = JavaPlugin.getPlugin(ZorwethPlugin.class).getOxygenManager();
        if (oxygenMan != null && !oxygenMan.hasOxygen(generatorLocation.getBlock().getBiome())) {
            return new EffectFeasibility(false, "area has no oxygen");
        }

        return new EffectFeasibility(true, null);
    }

    private boolean isEmpty(FurnCraftChestFactory fccf) {
        final Block northWestOrigin = getNorthWestOrigin(fccf);

        for (int width = 0; width < this.width; width++) {
            for (int height = 0; height < this.height; height++) {
                for (int depth = 0; depth < this.depth; depth++) {
                    final Location location = northWestOrigin.getLocation().add(width, height, depth);
                    if (!location.getBlock().isEmpty()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean canBuild(final @NotNull Block origin, final @NotNull UUID activator) {
        final Region region = this.clipboard.getRegion();
        final BlockVector3 minimum = region.getMinimumPoint();
        final PermissionType permission = PermissionType.getPermission(Permissions.BASTION_PLACE);
        for (final BlockVector3 position : region) {
            if (this.clipboard.getBlock(position).getBlockType().getMaterial().isAir()) {
                continue;
            }
            final BlockVector3 relative = position.subtract(minimum);
            final Location target = origin.getRelative(relative.getX(), relative.getY(), relative.getZ()).getLocation();
            if (Bastion.getBastionManager().getBlockingBastionsWithoutPermission(target, activator, permission).stream()
                .anyMatch(bastion -> !bastion.getType().isOnlyDirectDestruction())) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean applyEffect(final Inventory inputInv, final Inventory outputInv, final FurnCraftChestFactory fccf) {
        final UUID activator = fccf.getActivator();
        if (activator == null || !input.isContainedIn(inputInv)) {
            return false;
        } else if (!isEmpty(fccf)) {
            return false;
        }

        final Block northWestOrigin = getNorthWestOrigin(fccf);
        final Location generatorLocation = getGeneratorLocation(northWestOrigin);
        if (!canRegisterGenerator(generatorLocation) || !canBuild(northWestOrigin, activator)) {
            return false;
        }
        final Reinforcement reinforcement = Citadel.getInstance().getReinforcementManager()
            .getReinforcementIfLoaded(fccf.getFurnace().getLocation());
        final String group = reinforcement == null || reinforcement.getGroup() == null
            ? null : reinforcement.getGroup().getName();
        final Region region = clipboard.getRegion();
        final BlockVector3 schematicNorthWestCorner = region.getMinimumPoint();

        final int maxLayer = region.getMaximumPoint().getY() - schematicNorthWestCorner.getY();
        final int[] currentLayer = {0};
        Bukkit.getScheduler().runTaskTimer(FactoryMod.getInstance(), task -> {
            if (currentLayer[0] > maxLayer) {
                registerGenerator(generatorLocation, group);
                task.cancel();
                return;
            }

            Location furnace = fccf.getFurnace().getLocation();
            World world = furnace.getWorld();

            for (BlockVector3 position : region) {
                final BlockVector3 relative = position.subtract(schematicNorthWestCorner);
                if (relative.getY() != currentLayer[0]) {
                    continue;
                }
                final BlockState block = clipboard.getBlock(position);
                if (block.getBlockType().getMaterial().isAir()) {
                    continue;
                }
                final Block target = northWestOrigin.getRelative(relative.getX(), relative.getY(), relative.getZ());

                if (!target.getType().isAir()) {
                    continue;
                }

                final BlockData data = Bukkit.createBlockData(block.getAsString());
                target.setBlockData(data, false);
                target.getWorld().spawnParticle(Particle.BLOCK, target.getLocation().add(0.5, 0.5, 0.5), 16,
                    0.25, 0.25, 0.25, 0.0, data);
                world.playSound(target.getLocation(), Sound.BLOCK_STONE_PLACE, .8f, 1);
            }
            currentLayer[0]++;
        }, 0, levelIntervalTicks);
        input.removeSafelyFrom(inputInv);
        return true;
    }

    private @NotNull Location getGeneratorLocation(final @NotNull Block origin) {
        final BlockVector3 offset = this.generator.offset();
        return origin.getRelative(offset.getX(), offset.getY(), offset.getZ()).getLocation();
    }

    private boolean canRegisterGenerator(final @NotNull Location location) {
        final ZorwethPlugin plugin = ZorwethPlugin.getPlugin(ZorwethPlugin.class);
        final BlockDataObjectLoadStatus<SimpleDataObject> status = plugin.getChunkMetaView().getIfLoaded(location);
        return status == null || (status.isLoaded && status.data == null);
    }

    private void registerGenerator(final @NotNull Location location, final @Nullable String group) {
        if (!canRegisterGenerator(location)) {
            FactoryMod.getInstance().warning("Could not register built generator at " + location);
            return;
        }
        final ZorwethPlugin plugin = ZorwethPlugin.getPlugin(ZorwethPlugin.class);
        final ElectricityNode node = new ElectricityNode(location, true, this.generator.supplier().get(), group);
        plugin.getChunkMetaView().put(node);
        plugin.getElectricityManager().addNode(node);
    }

    private Block getNorthWestOrigin(final FurnCraftChestFactory fccf) {
        final Block origin = getOrigin(fccf);
        final BuildDirection direction = getDirection(fccf);

        int x = 0;
        int z = 0;

        if (direction.widthFace().getModX() < 0) {
            x = -(width - 1);
        }
        if (direction.widthFace().getModZ() < 0) {
            z = -(depth - 1);
        }
        if (direction.depthFace().getModX() < 0) {
            x = -(width - 1);
        }
        if (direction.depthFace().getModZ() < 0) {
            z = -(depth - 1);
        }
        return origin.getRelative(x, 0, z);
    }

    private Block getOrigin(FurnCraftChestFactory fccf) {
        final Block furnace = fccf.getFurnace();
        final BlockFace furnaceFace = ((Furnace) furnace.
            getState().getBlockData()).getFacing();
        return furnace.getRelative(furnaceFace.getOppositeFace());
    }

    private BuildDirection getDirection(FurnCraftChestFactory fccf) {
        final Block furnace = fccf.getFurnace();
        final BlockFace furnaceFace = ((Furnace) furnace.
            getState().getBlockData()).getFacing();

        final BlockFace depthFace = furnaceFace.getOppositeFace();
        final BlockFace widthFace = getRightFace(depthFace);
        return new BuildDirection(widthFace, depthFace);
    }

    private void drawArea(final FurnCraftChestFactory fccf) {
        this.timesRun = 0;
        if (this.task != null) {
            return;
        }
        final Block northWestOrigin = getNorthWestOrigin(fccf);
        this.task = Bukkit.getScheduler().runTaskTimer(FactoryMod.getInstance(), () -> {
            this.timesRun++;
            if (timesRun == 40) {
                task.cancel();
                task = null;
            }
            final World world = northWestOrigin.getWorld();
            for (int width = 0; width < this.width; width++) {
                for (int height = 0; height < this.height; height++) {
                    for (int depth = 0; depth < this.depth; depth++) {
                        if (!isEdge(width, height, depth)) {
                            continue;
                        }
                        final Location location = northWestOrigin.getLocation().add(
                            getBoundaryOffset(width, this.width - 1),
                            getBoundaryOffset(height, this.height - 1),
                            getBoundaryOffset(depth, this.depth - 1)
                        );
                        world.spawnParticle(Particle.DUST, location, 1, RED_DUST);
                    }
                }
            }
        }, 0, 5);
    }

    private boolean isEdge(final int width, final int height, final int depth) {
        int boundaryCount = 0;
        if (width == 0 || width == this.width - 1) {
            boundaryCount++;
        }
        if (height == 0 || height == this.height - 1) {
            boundaryCount++;
        }
        if (depth == 0 || depth == this.depth - 1) {
            boundaryCount++;
        }
        return boundaryCount >= 2;
    }

    private int getBoundaryOffset(final int position, final int maxPosition) {
        if (position == maxPosition) {
            return position + 1;
        }
        return position;
    }

    private BlockFace getRightFace(final BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            case WEST -> BlockFace.NORTH;
            default -> throw new IllegalArgumentException("Direction must be horizontal");
        };
    }

    private record BuildDirection(BlockFace widthFace, BlockFace depthFace) {
    }

    @Override
    public String getTypeIdentifier() {
        return "BUILD_GENERATOR";
    }
}
