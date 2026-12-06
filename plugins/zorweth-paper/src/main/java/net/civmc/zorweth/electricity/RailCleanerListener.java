package net.civmc.zorweth.electricity;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.RailCleaner;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class RailCleanerListener implements Listener {

    private static final int POWER_PER_TICK = 1; // TODO review this
    private static final int CLEANING_TICKS = 5 * 20;

    private final ElectricityManager electricityManager;
    private final Map<Block, Cleaning> cleaning = new HashMap<>();
    private final BukkitTask task;

    public RailCleanerListener(final @NotNull ZorwethPlugin plugin, final @NotNull ElectricityManager electricityManager) {
        this.electricityManager = electricityManager;
        this.task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    // Run after CopperRail's normal-priority wear so the same pass can start cleaning fresh oxidation.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleMove(final @NotNull VehicleMoveEvent event) {
        if (!(event.getVehicle() instanceof Minecart minecart)) {
            return;
        }
        final Location from = event.getFrom();
        final Location to = event.getTo();
        final World world = to.getWorld();
        Block previous = from.getBlock();
        if (!world.equals(from.getWorld()) || previous.equals(to.getBlock())
            || minecart.getPassengers().stream().noneMatch(Player.class::isInstance)) {
            return;
        }
        // CopperRail can oxidize the block the cart just left.
        startUnderRail(previous);
        final double dx = to.getX() - from.getX();
        final double dy = to.getY() - from.getY();
        final double dz = to.getZ() - from.getZ();
        final int steps = (int) Math.ceil(2 * Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))));
        for (int step = 1; step <= steps; step++) {
            final double progress = (double) step / steps;
            final Block crossed = world.getBlockAt(Location.locToBlock(from.getX() + dx * progress),
                Location.locToBlock(from.getY() + dy * progress), Location.locToBlock(from.getZ() + dz * progress));
            if (!crossed.equals(previous)) {
                startUnderRail(crossed);
                previous = crossed;
            }
        }
    }

    private void startUnderRail(final @NotNull Block crossed) {
        final Block rail = Tag.RAILS.isTagged(crossed.getType()) ? crossed : crossed.getRelative(BlockFace.DOWN);
        if (Tag.RAILS.isTagged(rail.getType())) {
            final Block below = rail.getRelative(BlockFace.DOWN);
            startCleaning(rail, below);
            startCleaning(rail, below.getRelative(BlockFace.DOWN));
        }
    }

    private void startCleaning(final @NotNull Block rail, final @NotNull Block copper) {
        if (previousStage(copper.getType()) == null || this.cleaning.containsKey(copper)) {
            return;
        }
        for (final ElectricityNode cleaner : this.electricityManager.getRailCleaners(copper.getLocation(), RailCleaner.RANGE)) {
            final ElectricityNetwork network = this.electricityManager.getNetwork(cleaner);
            if (network == null) {
                continue;
            }
            final PowerReservation reservation = network.tryReserve(cleaner, POWER_PER_TICK);
            if (reservation != null) {
                this.cleaning.put(copper, new Cleaning(rail, reservation));
                return;
            }
        }
    }

    private void tick() {
        final Iterator<Map.Entry<Block, Cleaning>> iterator = this.cleaning.entrySet().iterator();
        while (iterator.hasNext()) {
            final Map.Entry<Block, Cleaning> entry = iterator.next();
            final Block copper = entry.getKey();
            final Cleaning job = entry.getValue();
            final World world = copper.getWorld();
            final Material restored = world.isChunkLoaded(copper.getX() >> 4, copper.getZ() >> 4)
                && Tag.RAILS.isTagged(job.rail.getType()) ? previousStage(copper.getType()) : null;
            if (restored == null || !job.reservation.tryConsume(POWER_PER_TICK)) {
                job.reservation.release();
                iterator.remove();
            } else if (--job.remainingTicks == 0) {
                job.reservation.release();
                iterator.remove();
                copper.setType(restored);
                world.playEffect(copper.getLocation(), Effect.OXIDISED_COPPER_SCRAPE, 0);
            }
        }
    }

    public void disable() {
        this.task.cancel();
        for (final Cleaning job : this.cleaning.values()) {
            job.reservation.release();
        }
        this.cleaning.clear();
    }

    private static @Nullable Material previousStage(final @NotNull Material material) {
        return switch (material) {
            case OXIDIZED_COPPER -> Material.WEATHERED_COPPER;
            case WEATHERED_COPPER -> Material.EXPOSED_COPPER;
            case EXPOSED_COPPER -> Material.COPPER_BLOCK;
            case WAXED_OXIDIZED_COPPER -> Material.WAXED_WEATHERED_COPPER;
            case WAXED_WEATHERED_COPPER -> Material.WAXED_EXPOSED_COPPER;
            case WAXED_EXPOSED_COPPER -> Material.WAXED_COPPER_BLOCK;
            default -> null;
        };
    }

    private static final class Cleaning {

        private final Block rail;
        private final PowerReservation reservation;
        private int remainingTicks = CLEANING_TICKS;

        private Cleaning(final @NotNull Block rail, final @NotNull PowerReservation reservation) {
            this.rail = rail;
            this.reservation = reservation;
        }
    }
}
