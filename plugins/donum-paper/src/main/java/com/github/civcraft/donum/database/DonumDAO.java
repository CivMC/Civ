package com.github.civcraft.donum.database;

import com.github.civcraft.donum.Donum;
import com.github.civcraft.donum.inventories.DeathInventory;
import com.github.civcraft.donum.misc.ItemMapBlobHandling;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.UUID;
import vg.civcraft.mc.civmodcore.dao.ManagedDatasource;
import vg.civcraft.mc.civmodcore.inventory.items.ItemMap;

public class DonumDAO {

    /**
     * How long to wait for another load/save of the same delivery inventory to finish before giving up.
     */
    private static final int LOCK_TIMEOUT_SECONDS = 30;

    private final ManagedDatasource db;

    public DonumDAO(ManagedDatasource db) {
        this.db = db;
    }

    /**
     * Registers the schema migrations and applies any that are missing.
     * <p>
     * Migration 1 is the schema Donum has always created. It uses "if not exists", so on an existing install it
     * changes nothing and just starts tracking the schema in CivModCore's managed_plugin_data table. The old
     * db_version table was never written to by Donum, so there is no version to carry over. The old
     * deliveryInventoryLocks table is no longer used (locking now uses database named locks) and is left untouched.
     *
     * @return Whether the database is ready to use
     */
    public boolean updateDatabase() {
        db.registerMigration(1, false,
            "create table if not exists deliveryInventories (uuid varchar(36), inventory blob not null, "
                + "lastUpdate datetime not null default now(), primary key (uuid));",
            "create table if not exists deliveryAdditions (deliveryId int not null auto_increment, uuid varchar(36) not null, "
                + "inventory blob not null, creationTime datetime not null default now(), index deliveryAdditionsUuidIndex (uuid), "
                + "primary key(deliveryId));",
            "create table if not exists logoutInventories (uuid varchar(36), inventory blob not null, hash int, "
                + "creationTime datetime not null default now(), index logOutInventoryCreationTimeIndex (creationTime), primary key(uuid, creationTime));",
            "create table if not exists loggedInconsistencies (id int not null auto_increment, uuid varchar(36) not null, inventory blob not null, state varchar(20) not null default 'NEW', "
                + "creationTime datetime not null default now(), lastUpdate datetime not null default now(), index loggedInconsistenciesUuidIndex (uuid),"
                + "index loggedInconsistenciesState (state), primary key(id));",
            "create table if not exists deathInventories (id int not null auto_increment, uuid varchar(36), inventory blob not null, returned boolean not null default false, "
                + "creationTime datetime not null default now(), primary key(id), index deathInventoriesUuidIndex (uuid));");
        // Records when a death inventory was (last) returned. Null for inventories returned before this existed
        db.registerMigration(2, false,
            "alter table deathInventories add column returnedTime datetime null;");
        return db.updateDatabase();
    }

    public void close() {
        db.close();
    }

    private static String lockName(UUID uuid) {
        return "donum_delivery_" + uuid;
    }

    /**
     * Takes a database named lock for the given player's delivery inventory. Named locks belong to the database
     * session, so unlike the old lock table they are released automatically if the server crashes or the connection
     * drops, and can never be left stuck.
     */
    private static void acquireLock(Connection connection, UUID uuid) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("select get_lock(?, ?);")) {
            ps.setString(1, lockName(uuid));
            ps.setInt(2, LOCK_TIMEOUT_SECONDS);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(1) != 1) {
                    throw new SQLException("Timed out waiting for the delivery inventory lock of " + uuid);
                }
            }
        }
    }

    private static void releaseLock(Connection connection, UUID uuid) {
        try (PreparedStatement ps = connection.prepareStatement("select release_lock(?);")) {
            ps.setString(1, lockName(uuid));
            ps.execute();
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to release delivery inventory lock of " + uuid + ": " + e);
        }
    }

    /**
     * Loads the given player's delivery inventory and merges any staged additions into it.
     * <p>
     * Everything happens in one transaction: if staged additions were merged in, the merged inventory is written
     * back and the staged rows deleted together, so they can never be lost or applied twice, even if the player
     * leaves before the load finishes. Staged additions that cannot be read are left in place and logged.
     *
     * @param uuid UUID of the player of which we want the delivery inventory
     * @return ItemMap representing the players delivery inventory, empty if they have none
     * @throws SQLException If the database could not be reached or the lock could not be taken
     * @throws IOException  If the stored delivery inventory could not be read. It is left untouched in that case.
     */
    public ItemMap loadDeliveryInventory(UUID uuid) throws SQLException, IOException {
        try (Connection connection = db.getConnection()) {
            acquireLock(connection, uuid);
            try {
                connection.setAutoCommit(false);
                try {
                    ItemMap inventory;
                    try (PreparedStatement ps = connection
                        .prepareStatement("select inventory from deliveryInventories where uuid=? for update;")) {
                        ps.setString(1, uuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            inventory = rs.next()
                                ? ItemMapBlobHandling.turnBlobIntoItemMapStrict(rs.getBytes(1))
                                : new ItemMap();
                        }
                    }
                    List<Integer> mergedIds = new ArrayList<>();
                    List<ItemMap> merged = new ArrayList<>();
                    try (PreparedStatement ps = connection.prepareStatement(
                        "select deliveryId, inventory from deliveryAdditions where uuid=? order by deliveryId for update;")) {
                        ps.setString(1, uuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                int id = rs.getInt(1);
                                try {
                                    merged.add(ItemMapBlobHandling.turnBlobIntoItemMapStrict(rs.getBytes(2)));
                                    mergedIds.add(id);
                                } catch (IOException e) {
                                    Donum.getInstance().severe("Could not read staged delivery " + id + " for " + uuid
                                        + ", leaving it in the database", e);
                                }
                            }
                        }
                    }
                    for (ItemMap addition : merged) {
                        inventory.merge(addition);
                    }
                    if (!mergedIds.isEmpty()) {
                        writeDeliveryInventory(connection, uuid, inventory);
                        try (PreparedStatement ps = connection
                            .prepareStatement("delete from deliveryAdditions where deliveryId=?;")) {
                            for (int id : mergedIds) {
                                ps.setInt(1, id);
                                ps.addBatch();
                            }
                            ps.executeBatch();
                        }
                    }
                    connection.commit();
                    for (ItemMap addition : merged) {
                        Donum.getInstance().info("Added " + addition + " to delivery inventory for " + uuid);
                    }
                    return inventory;
                } catch (SQLException | IOException | RuntimeException e) {
                    connection.rollback();
                    throw e;
                } finally {
                    connection.setAutoCommit(true);
                }
            } finally {
                releaseLock(connection, uuid);
            }
        }
    }

    /**
     * Overwrites the given player's delivery inventory with the given ItemMap.
     *
     * @param uuid Player for which the delivery inventory should be saved
     * @param im   DeliveryInventory to save
     * @throws SQLException If the inventory could not be saved
     */
    public void saveDeliveryInventory(UUID uuid, ItemMap im) throws SQLException {
        try (Connection connection = db.getConnection()) {
            acquireLock(connection, uuid);
            try {
                Donum.getInstance().debug("Inserting inventory " + im + " for " + uuid + " into db");
                writeDeliveryInventory(connection, uuid, im);
            } finally {
                releaseLock(connection, uuid);
            }
        }
    }

    private static void writeDeliveryInventory(Connection connection, UUID uuid, ItemMap im) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
            "insert into deliveryInventories (uuid,inventory) values(?,?) "
                + "on duplicate key update inventory=values(inventory);")) {
            ps.setString(1, uuid.toString());
            ps.setBytes(2, ItemMapBlobHandling.turnItemMapIntoBlob(im));
            ps.executeUpdate();
        }
    }

    /**
     * Stages items to be added to a player's delivery inventory the next time it is loaded.
     *
     * @throws SQLException If the items could not be staged
     */
    public void stageDeliveryAddition(UUID uuid, ItemMap addition) throws SQLException {
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection
                 .prepareStatement("insert into deliveryAdditions (uuid,inventory) values(?,?);")) {
            ps.setString(1, uuid.toString());
            ps.setBytes(2, ItemMapBlobHandling.turnItemMapIntoBlob(addition));
            ps.executeUpdate();
        }
    }

    /**
     * Checks whether the stored hash of the item map representing the players inventory when he logged out equals
     * that of his inventory on logging in. If it does, null will be returned and if it doesn't, the ItemMap of the
     * players inventory on logout will be returned for further handling. If no record of the players inventory is
     * found null will also be returned, as no further handling is possible
     *
     * @param uuid UUID of the player to check for
     * @param hash Hashcode of the itemmap representing the players inventory on login
     * @return Null if the hashs equal or no record was found, an ItemMap if they dont and there was an issue
     */
    public ItemMap checkForInventoryInconsistency(UUID uuid, int hash) {
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                 "select l.inventory, exists(select 1 from deathInventories d where d.uuid=l.uuid "
                     + "and d.creationTime>=l.creationTime) from logoutInventories l where l.uuid=? "
                     + "order by l.creationTime desc limit 1;")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    Donum.getInstance().debug("Found no logout inventory for " + uuid + ", login hash: " + hash);
                    return null;
                }
                if (rs.getBoolean(2)) {
                    // Died since logging out, for example their combat log NPC was killed, so the inventory is
                    // expected to differ
                    Donum.getInstance().debug("Skipping inventory check for " + uuid + ", died since logging out");
                    return null;
                }
                ItemMap im = ItemMapBlobHandling.turnBlobIntoItemMap(rs.getBytes(1));
                if (im.hashCode() != hash) {
                    return im;
                }
                return null;
            }
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to check logout inventory for player " + uuid + " ; " + e);
            return null;
        }
    }

    public void insertInconsistency(UUID uuid, ItemMap diff) {
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection
                 .prepareStatement("insert into loggedInconsistencies (uuid,inventory) values(?,?);")) {
            ps.setString(1, uuid.toString());
            ps.setBytes(2, ItemMapBlobHandling.turnItemMapIntoBlob(diff));
            ps.executeUpdate();
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to insert diff inconsistency inventory for player " + uuid + " ; " + e);
        }
    }

    /**
     * Saves the given ItemMap for the given UUID as inventory the player logged out with
     *
     * @param uuid  UUID of the player
     * @param items ItemMap representing the players logout inventory
     */
    public void insertLogoutInventory(UUID uuid, ItemMap items) {
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection
                 .prepareStatement("insert into logoutInventories (uuid,inventory,hash) values(?,?,?) "
                     // Two logouts in the same second share a key: keep the later one, which the next login
                     // is compared against
                     + "on duplicate key update inventory=values(inventory), hash=values(hash);")) {
            ps.setString(1, uuid.toString());
            ps.setBytes(2, ItemMapBlobHandling.turnItemMapIntoBlob(items));
            ps.setInt(3, items.hashCode());
            ps.executeUpdate();
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to insert logout inventory for player " + uuid + " ; " + e);
        }
    }

    /**
     * Saves the given ItemMap for the given UUID as death inventory
     *
     * @param uuid      UUID of the player
     * @param inventory ItemMap representing the players inventory when dying
     */
    public void insertDeathInventory(UUID uuid, ItemMap inventory) {
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection
                 .prepareStatement("insert into deathInventories (uuid,inventory) values(?,?);")) {
            ps.setString(1, uuid.toString());
            ps.setBytes(2, ItemMapBlobHandling.turnItemMapIntoBlob(inventory));
            ps.executeUpdate();
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to insert death inventory for player " + uuid + " ; " + e);
        }
    }

    /**
     * Loads death inventories saved for the given players, sorted from newest to oldest
     *
     * @param uuid  UUID of the player of which we want the death inventories
     * @param limit How many inventories to load
     * @return Deathinventories of the player
     */
    public List<DeathInventory> getLastDeathInventories(UUID uuid, int limit) {
        List<DeathInventory> inventories = new LinkedList<>();
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                 "select id, inventory, creationTime, returned, returnedTime from deathInventories where uuid=? "
                     + "order by creationTime desc limit ?;")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int id = rs.getInt(1);
                    ItemMap im = ItemMapBlobHandling.turnBlobIntoItemMap(rs.getBytes(2));
                    // getTimestamp, not getDate: getDate drops the time of day
                    Date date = rs.getTimestamp(3);
                    boolean returned = rs.getBoolean(4);
                    Date returnedTime = rs.getTimestamp(5);
                    inventories.add(new DeathInventory(id, uuid, im, returned, date, returnedTime));
                }
            }
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to load death inventories for player " + uuid + " ; " + e);
        }
        return inventories;
    }

    /**
     * Marks a death inventory as returned, in one step, so the same inventory can't be returned twice by accident
     * (two admins at once, or an outdated screen).
     *
     * @param id             ID of the death inventory
     * @param evenIfReturned Whether to mark it even if it was already returned, for deliberately returning it again
     * @return Whether it was marked, which is when its items should be handed out
     */
    public boolean markDeathInventoryReturned(int id, boolean evenIfReturned) {
        String sql = evenIfReturned
            ? "update deathInventories set returned=true, returnedTime=now() where id=?;"
            : "update deathInventories set returned=true, returnedTime=now() where id=? and returned=false;";
        try (Connection connection = db.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            Donum.getInstance().warning("Failed to update death inventory with id " + id + " ; " + e);
            return false;
        }
    }
}
