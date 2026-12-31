package net.civmc.zorweth.electricity;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;
import net.civmc.nameapi.Migrator;
import net.civmc.zorweth.ZorwethPlugin;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricNetworkComponent;
import net.civmc.zorweth.electricity.data.ElectricPylon;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.HoverpackTransmitter;
import net.civmc.zorweth.electricity.data.InfinityGenerator;
import net.civmc.zorweth.electricity.data.RailCleaner;
import net.civmc.zorweth.electricity.storage.CapacitorStorage;
import net.civmc.zorweth.electricity.storage.ComponentStorage;
import net.civmc.zorweth.electricity.storage.EmptyStorage;
import net.civmc.zorweth.electricity.storage.OilGeneratorStorage;
import net.civmc.zorweth.electricity.storage.RefinedGeneratorStorage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.SelectQuery;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.CacheState;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.ChunkCoord;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.XZWCoord;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockBasedChunkMeta;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleBlockChunkMeta;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleDataObject;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleStorageEngine;

public class ElectricityDao extends SimpleStorageEngine<ElectricityNode> {

    private static final Table<Record> NODES = DSL.table(DSL.name("electricity_nodes"));
    private static final Field<String> ID = DSL.field(DSL.name("electricity_nodes", "uuid"), String.class);
    private static final Field<String> SERVER_NAME = DSL.field(DSL.name("electricity_nodes", "server_name"), String.class);
    private static final Field<Integer> CHUNK_X = DSL.field(DSL.name("electricity_nodes", "chunk_x"), Integer.class);
    private static final Field<Integer> CHUNK_Z = DSL.field(DSL.name("electricity_nodes", "chunk_z"), Integer.class);
    private static final Field<Short> WORLD_ID = DSL.field(DSL.name("electricity_nodes", "world_id"), Short.class);
    private static final Field<Integer> X_OFFSET = DSL.field(DSL.name("electricity_nodes", "x_offset"), Integer.class);
    private static final Field<Integer> Y = DSL.field(DSL.name("electricity_nodes", "y"), Integer.class);
    private static final Field<Integer> Z_OFFSET = DSL.field(DSL.name("electricity_nodes", "z_offset"), Integer.class);
    private static final Field<String> COMPONENT_TYPE = DSL.field(DSL.name("electricity_nodes", "component_type"), String.class);
    private static final Field<String> GROUP = DSL.field(DSL.name("electricity_nodes", "group"), String.class);

    private final ElectricityManager manager;
    private final DataSource db;
    private final String serverName;
    private final List<ComponentStorage<?>> componentTypes;

    public ElectricityDao(final @NotNull Logger logger, final @NotNull DataSource source,
                          final @NotNull String serverName, final @NotNull ElectricityManager manager, final int electricityUnitsPerOil,
                          final int electricityUnitsPerRefinedFuel) {
        super(logger);

        this.db = source;
        this.serverName = serverName;
        this.manager = manager;
        this.componentTypes = List.of(
            new EmptyStorage<>("connector", ElectricConnector.class, ElectricConnector::new),
            new EmptyStorage<>("pylon", ElectricPylon.class, ElectricPylon::new),
            new EmptyStorage<>("hoverpack_transmitter", HoverpackTransmitter.class, HoverpackTransmitter::new),
            new EmptyStorage<>("rail_cleaner", RailCleaner.class, RailCleaner::new),
            new EmptyStorage<>("infinity_generator", InfinityGenerator.class, InfinityGenerator::new),
            new OilGeneratorStorage(electricityUnitsPerOil),
            new RefinedGeneratorStorage(electricityUnitsPerRefinedFuel),
            new CapacitorStorage());
    }

    @Override
    public @NotNull SimpleDataObject getForLocation(final int x, final int y, final int z,
                                                    final short worldID, final short pluginID) {
        throw new IllegalStateException("Chunk not loaded");
    }

    @Override
    public @NotNull Collection<XZWCoord> getAllDataChunks() {
        try (final Connection connection = db.getConnection()) {
            return DSL.using(connection, SQLDialect.MARIADB)
                .selectDistinct(CHUNK_X, CHUNK_Z, WORLD_ID)
                .from(NODES)
                .where(SERVER_NAME.eq(this.serverName))
                .fetch(record -> new XZWCoord(record.get(CHUNK_X), record.get(CHUNK_Z), record.get(WORLD_ID)));
        } catch (final SQLException | DataAccessException exception) {
            throw failure("Failed to select electricity chunks", exception);
        }
    }

    @Override
    public boolean stayLoaded() {
        return true;
    }

    public void updateDatabase() {
        Migrator migrator = new Migrator();
        migrator.registerMigration("electricity", 1, """
            CREATE TABLE IF NOT EXISTS electricity_nodes (
                uuid CHAR(36) NOT NULL,
                server_name VARCHAR(64) NOT NULL,
                chunk_x INT NOT NULL, chunk_z INT NOT NULL,
                world_id SMALLINT UNSIGNED NOT NULL,
                x_offset TINYINT UNSIGNED NOT NULL, y SMALLINT NOT NULL, z_offset TINYINT UNSIGNED NOT NULL,
                component_type VARCHAR(32) NOT NULL,
                `group` VARCHAR(255),
                PRIMARY KEY (uuid),
                CONSTRAINT electricity_node_server_location UNIQUE
                    (server_name, world_id, chunk_x, chunk_z, x_offset, y, z_offset)
            ) ENGINE=InnoDB
            """);
        for (final ComponentStorage<?> storage : this.componentTypes) {
            storage.registerMigrations(migrator);
        }
        try (final Connection connection = db.getConnection()) {
            migrator.migrate(connection);
        } catch (SQLException ex) {
            logger.log(Level.SEVERE, "Failed to migrate databases", ex);
        }
    }

    @Override
    public void insert(final @NotNull ElectricityNode node, final @NotNull XZWCoord coord) {
        final ElectricNetworkComponent component = node.getComponent();
        final ComponentStorage<?> storage = componentStorage(component);
        final String id = component.getId().toString();
        final Location location = node.getLocation();
        try (final Connection connection = db.getConnection()) {
            DSL.using(connection, SQLDialect.MARIADB).transaction(configuration -> {
                final DSLContext context = DSL.using(configuration);
                context.insertInto(NODES)
                    .set(ID, id)
                    .set(SERVER_NAME, this.serverName)
                    .set(CHUNK_X, coord.getX())
                    .set(CHUNK_Z, coord.getZ())
                    .set(WORLD_ID, coord.getWorldID())
                    .set(X_OFFSET, BlockBasedChunkMeta.modulo(location.getBlockX()))
                    .set(Y, location.getBlockY())
                    .set(Z_OFFSET, BlockBasedChunkMeta.modulo(location.getBlockZ()))
                    .set(COMPONENT_TYPE, storage.getType())
                    .set(GROUP, node.getGroup())
                    .execute();
                storage.insert(context, component);
            });
        } catch (final SQLException | DataAccessException exception) {
            throw failure("Failed to insert electricity node " + id, exception);
        }
    }

    @Override
    public void update(final @NotNull ElectricityNode node, final @NotNull XZWCoord coord) {
        final ElectricNetworkComponent component = node.getComponent();
        final ComponentStorage<?> storage = componentStorage(component);
        final String id = component.getId().toString();
        final Location location = node.getLocation();
        try (final Connection connection = db.getConnection()) {
            DSL.using(connection, SQLDialect.MARIADB).transaction(configuration -> {
                final DSLContext context = DSL.using(configuration);
                context.update(NODES)
                    .set(GROUP, node.getGroup())
                    .set(CHUNK_X, coord.getX())
                    .set(CHUNK_Z, coord.getZ())
                    .set(WORLD_ID, coord.getWorldID())
                    .set(X_OFFSET, BlockBasedChunkMeta.modulo(location.getBlockX()))
                    .set(Y, location.getBlockY())
                    .set(Z_OFFSET, BlockBasedChunkMeta.modulo(location.getBlockZ()))
                    .where(ID.eq(id).and(SERVER_NAME.eq(this.serverName)))
                    .execute();
                storage.update(context, component);
            });
        } catch (final SQLException | DataAccessException exception) {
            throw failure("Failed to update electricity node " + id, exception);
        }
    }

    @Override
    public void delete(final @NotNull ElectricityNode node, final @NotNull XZWCoord coord) {
        try (final Connection connection = db.getConnection()) {
            DSL.using(connection, SQLDialect.MARIADB).deleteFrom(NODES)
                .where(ID.eq(node.getComponent().getId().toString()).and(SERVER_NAME.eq(this.serverName)))
                .execute();
        } catch (final SQLException | DataAccessException exception) {
            throw failure("Failed to delete electricity node", exception);
        }
    }

    @Override
    public void fill(final @NotNull SimpleBlockChunkMeta<ElectricityNode> chunkData,
                     final @NotNull Consumer<ElectricityNode> insertFunction) {
        final ChunkCoord coord = chunkData.getChunkCoord();
        final List<ElectricityNode> nodes = new ArrayList<>();
        try (final Connection connection = db.getConnection()) {
            final SelectQuery<Record> query = DSL.using(connection, SQLDialect.MARIADB).selectQuery();
            query.addSelect(ID, X_OFFSET, Y, Z_OFFSET, COMPONENT_TYPE, GROUP);
            query.addFrom(NODES);
            query.addConditions(SERVER_NAME.eq(this.serverName).and(WORLD_ID.eq(coord.getWorldID()))
                .and(CHUNK_X.eq(coord.getX())).and(CHUNK_Z.eq(coord.getZ())));
            for (final ComponentStorage<?> storage : this.componentTypes) {
                storage.join(query, ID);
            }
            for (final Record record : query.fetch()) {
                final UUID id = UUID.fromString(record.get(ID));
                final ComponentStorage<?> storage = componentStorage(record.get(COMPONENT_TYPE));
                final String group = record.get(GROUP);
                final ElectricNetworkComponent component = storage.read(id, record);
                final Location location = new Location(coord.getWorld(), coord.getX() * 16 + record.get(X_OFFSET),
                    record.get(Y), coord.getZ() * 16 + record.get(Z_OFFSET));
                nodes.add(new ElectricityNode(location, false, component, group));
            }
        } catch (final SQLException | DataAccessException exception) {
            throw failure("Failed to load electricity nodes for " + coord, exception);
        }
        nodes.forEach(insertFunction);

        Bukkit.getScheduler().runTask(JavaPlugin.getPlugin(ZorwethPlugin.class), () -> {
            for (ElectricityNode node : nodes) {
                if (node.getCacheState() == CacheState.DELETED) {
                    continue;
                }
                if (!this.manager.addNode(node)) {
                    JavaPlugin.getPlugin(ZorwethPlugin.class).getChunkMetaView().remove(node.getLocation());
                }
            }
        });
    }

    private @NotNull ComponentStorage<?> componentStorage(final @NotNull ElectricNetworkComponent component) {
        for (final ComponentStorage<?> storage : this.componentTypes) {
            if (storage.getComponentClass().isInstance(component)) {
                return storage;
            }
        }
        throw new IllegalArgumentException("Unsupported electricity component: " + component.getClass().getName());
    }

    private @NotNull ComponentStorage<?> componentStorage(final @NotNull String type) {
        for (final ComponentStorage<?> storage : this.componentTypes) {
            if (storage.getType().equals(type)) {
                return storage;
            }
        }
        throw new DataAccessException("Unknown electricity component type: " + type);
    }

    private @NotNull DataAccessException failure(final @NotNull String message, final @NotNull Exception exception) {
        logger.log(Level.SEVERE, message, exception);
        return new DataAccessException(message, exception);
    }
}
