package com.github.civcraft.donum;

import com.github.civcraft.donum.database.DonumDAO;
import com.github.civcraft.donum.inventories.DeathInventory;
import com.github.civcraft.donum.inventories.DeliveryInventory;
import com.github.civcraft.donum.misc.ItemMapBlobHandling;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;

/**
 * Keeps track of loaded delivery inventories and runs all database work for them.
 * <p>
 * All public methods must be called on the main thread. Database work for a player always runs on the same worker
 * thread, in the order it was submitted, so for example a save on logout always finishes before the load on the next
 * login starts.
 */
public class DonumManager {

    private static final int WORKER_COUNT = 4;
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 60;

    private final DonumDAO database;
    private final ExecutorService[] workers;
    private final Map<UUID, Session> sessions = new HashMap<>();

    /**
     * State of one online player. A new session is created on every login, so work that finishes after the player
     * left (or after they left and came back) can tell that it is out of date.
     */
    private static final class Session {

        /**
         * Null until loading finished.
         */
        private DeliveryInventory inventory;
        private boolean loadFailed;
        /**
         * Deliveries made before the inventory was loaded. Merged in once it is, or staged on logout.
         */
        private final ItemMap pendingAdditions = new ItemMap();
    }

    public DonumManager(DonumDAO database) {
        this.database = database;
        this.workers = new ExecutorService[WORKER_COUNT];
        for (int i = 0; i < WORKER_COUNT; i++) {
            String name = "Donum-DB-" + i;
            this.workers[i] = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, name);
                thread.setDaemon(true);
                return thread;
            });
        }
    }

    /**
     * Runs database work for the given player, after any work submitted for them earlier.
     */
    private void submit(UUID uuid, Runnable task) {
        workers[Math.floorMod(uuid.hashCode(), WORKER_COUNT)].execute(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                Donum.getInstance().getLogger().log(Level.SEVERE, "Unexpected error in database task for " + uuid, t);
            }
        });
    }

    private static void runOnMainThread(Runnable task) {
        Donum plugin = Donum.getInstance();
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /**
     * @return The player's delivery inventory, or null if they are offline or it is not loaded (yet)
     */
    public DeliveryInventory getDeliveryInventory(UUID player) {
        Session session = sessions.get(player);
        return session == null ? null : session.inventory;
    }

    /**
     * @return Whether loading the online player's delivery inventory failed
     */
    public boolean hasLoadFailed(UUID player) {
        Session session = sessions.get(player);
        return session != null && session.loadFailed;
    }

    /**
     * Starts loading the player's delivery inventory and checks their inventory against the one they logged out
     * with. Should only be called by the login listener in this plugin, or on enable for players already online.
     */
    public void handleJoin(Player player) {
        UUID uuid = player.getUniqueId();
        Donum.getInstance().debug("Loading data for " + uuid);
        Session session = new Session();
        sessions.put(uuid, session);

        ItemMap currentInv = ItemMapBlobHandling.constructItemMapFromInventory(player.getInventory());
        int hash = currentInv.hashCode();
        submit(uuid, () -> {
            ItemMap oldInv = database.checkForInventoryInconsistency(uuid, hash);
            if (oldInv != null) {
                Donum.getInstance().info("Found inventory inconsistency for " + uuid);
                handleInventoryInconsistency(uuid, oldInv, currentInv);
            }
        });

        submit(uuid, () -> {
            ItemMap loaded;
            try {
                loaded = database.loadDeliveryInventory(uuid);
            } catch (Exception e) {
                Donum.getInstance().severe("Failed to load delivery inventory of " + uuid, e);
                runOnMainThread(() -> onLoadFailed(uuid, session));
                return;
            }
            runOnMainThread(() -> onLoaded(uuid, session, loaded));
        });
    }

    private void onLoaded(UUID uuid, Session session, ItemMap loaded) {
        if (sessions.get(uuid) != session) {
            // The player left before loading finished. The database already holds exactly what was loaded, and
            // anything delivered in the meantime was staged on logout, so there is nothing to keep.
            Donum.getInstance().debug("Discarding late delivery inventory load for " + uuid);
            return;
        }
        DeliveryInventory inventory = new DeliveryInventory(uuid, loaded);
        if (session.pendingAdditions.getTotalUniqueItemAmount() > 0) {
            inventory.getInventory().merge(session.pendingAdditions);
            inventory.setDirty(true);
            Donum.getInstance().info("Delivered held " + session.pendingAdditions + " to the delivery inventory of "
                + uuid);
        }
        session.inventory = inventory;
        Donum.getInstance().debug("Loaded " + inventory.getInventory() + " for " + uuid);
        int amount = inventory.getInventory().getTotalItemAmount();
        Player player = Bukkit.getPlayer(uuid);
        if (amount != 0 && player != null) {
            player.sendMessage(ChatColor.GOLD + "You have " + amount
                + " items available to claim! Run /present to open your delivery inventory");
        }
    }

    private void onLoadFailed(UUID uuid, Session session) {
        if (sessions.get(uuid) != session) {
            return;
        }
        session.loadFailed = true;
        Player player = Bukkit.getPlayer(uuid);
        if (player != null) {
            player.sendMessage(ChatColor.RED + "Your delivery inventory could not be loaded. Please relog, and "
                + "contact an admin if this keeps happening. No items have been lost.");
        }
    }

    /**
     * Saves the player's delivery inventory and logout inventory. Should only be called by the logout listener in
     * this plugin, or on disable.
     */
    public void handleQuit(Player player) {
        UUID uuid = player.getUniqueId();
        Donum.getInstance().debug("Saving data for " + uuid);
        // Take the snapshot now, on the main thread, not later from the database thread
        ItemMap logoutInventory = ItemMapBlobHandling.constructItemMapFromInventory(player.getInventory());
        submit(uuid, () -> database.insertLogoutInventory(uuid, logoutInventory));

        Session session = sessions.remove(uuid);
        if (session == null) {
            Donum.getInstance().debug("No delivery session for " + uuid + " on logout");
            return;
        }
        persist(uuid, session);
    }

    /**
     * Queues saving a closed session: the inventory if it changed, and any deliveries that were never merged in.
     */
    private void persist(UUID uuid, Session session) {
        if (session.inventory != null && session.inventory.isDirty()) {
            ItemMap toSave = session.inventory.getInventory().clone();
            submit(uuid, () -> {
                try {
                    database.saveDeliveryInventory(uuid, toSave);
                } catch (SQLException e) {
                    Donum.getInstance().severe("Failed to save delivery inventory of " + uuid
                        + ". Inventory that should have been saved: " + toSave, e);
                }
            });
        }
        if (session.pendingAdditions.getTotalUniqueItemAmount() > 0) {
            stage(uuid, session.pendingAdditions.clone());
        }
    }

    /**
     * Adds items to the player's delivery inventory, wherever they are. Online players with a loaded inventory get
     * them right away, everyone else when their inventory is next loaded.
     */
    public void addToDeliveryInventory(UUID uuid, ItemMap items) {
        Session session = sessions.get(uuid);
        if (session == null) {
            stage(uuid, items.clone());
        } else if (session.inventory != null) {
            session.inventory.getInventory().merge(items);
            session.inventory.setDirty(true);
            Donum.getInstance().info("Delivered " + items + " to the loaded delivery inventory of " + uuid);
        } else {
            // Still loading, or loading failed: hold on to it until loading finishes or the player leaves
            session.pendingAdditions.merge(items);
            Donum.getInstance().info("Holding delivery of " + items + " for " + uuid + " until their delivery "
                + "inventory has loaded");
        }
    }

    private void stage(UUID uuid, ItemMap items) {
        submit(uuid, () -> {
            try {
                database.stageDeliveryAddition(uuid, items);
                Donum.getInstance().info("Stored delivery of " + items + " for " + uuid + ", to be added on their "
                    + "next login");
            } catch (SQLException e) {
                Donum.getInstance().severe("Failed to stage delivery for " + uuid
                    + ". Items that should have been delivered: " + items, e);
            }
        });
    }

    public void saveDeathInventory(UUID uuid, ItemMap inventory) {
        Donum.getInstance().debug("Saving death inventory for " + uuid);
        submit(uuid, () -> database.insertDeathInventory(uuid, inventory));
    }

    private void handleInventoryInconsistency(UUID player, ItemMap oldInventory, ItemMap newInventory) {
        Donum.getInstance().info("Creating diff of lost items for " + player);
        Donum.getInstance().debug("Old inventory: " + oldInventory.toString());
        Donum.getInstance().debug("New inventory: " + newInventory.toString());
        ItemMap diff = new ItemMap();
        for (Entry<ItemStack, Integer> entry : oldInventory.getAllItems().entrySet()) {
            ItemStack is = entry.getKey();
            int oldAmount = entry.getValue();
            int newAmount = newInventory.getAmount(is);
            if (newAmount > oldAmount) {
                Donum.getInstance().warning(
                    "[DUPEALERT]" + player + " had " + oldAmount + " of " + is.toString()
                        + " when logging off and now has " + newAmount);
                continue;
            }
            if (newAmount < oldAmount) {
                diff.addItemAmount(is, oldAmount - newAmount);
            }
        }
        if (diff.getTotalUniqueItemAmount() == 0) {
            // Nothing is missing, only gained (warned about above)
            return;
        }
        database.insertInconsistency(player, diff);
    }

    /**
     * Returns a death inventory to its owner's delivery inventory, unless it was already returned.
     *
     * @param inv            Death inventory to return
     * @param evenIfReturned Whether to return it even if it was already returned before
     * @param onDone         Called on the main thread with whether the items were returned
     */
    public void returnDeathInventory(DeathInventory inv, boolean evenIfReturned, Consumer<Boolean> onDone) {
        submit(inv.getOwner(), () -> {
            // Mark first and only hand out items if that worked, so they can't be handed out twice
            boolean marked = database.markDeathInventoryReturned(inv.getID(), evenIfReturned);
            Bukkit.getScheduler().runTask(Donum.getInstance(), () -> {
                if (marked) {
                    inv.setReturned(true);
                    DonumAPI.deliverItem(inv.getOwner(), inv.getInventory());
                }
                onDone.accept(marked);
            });
        });
    }

    /**
     * Loads the player's most recent death inventories off the main thread, then passes them to the callback on the
     * main thread.
     */
    public void loadDeathInventories(UUID player, int limit, Consumer<List<DeathInventory>> onLoaded) {
        submit(player, () -> {
            List<DeathInventory> inventories = database.getLastDeathInventories(player, limit);
            Bukkit.getScheduler().runTask(Donum.getInstance(), () -> onLoaded.accept(inventories));
        });
    }

    /**
     * Saves everything for players still online, waits for all queued database work to finish and closes the
     * database. Called on disable.
     */
    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            handleQuit(player);
        }
        // Sessions of players that went offline without a quit event (should not happen) still need saving
        for (UUID uuid : List.copyOf(sessions.keySet())) {
            Donum.getInstance().warning("Delivery session of offline player " + uuid + " was still open on disable");
            persist(uuid, sessions.remove(uuid));
        }
        for (ExecutorService worker : workers) {
            worker.shutdown();
        }
        for (ExecutorService worker : workers) {
            try {
                if (!worker.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    Donum.getInstance().severe("Timed out waiting for database work to finish, some data may be lost");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        database.close();
    }
}
