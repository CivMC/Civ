package net.civmc.zorweth.soul;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import net.civmc.nameapi.Migrator;
import org.jetbrains.annotations.NotNull;

public final class SoulDao {

    public record Registry(@NotNull Map<UUID, UUID> souls, @NotNull Map<UUID, String> routes) {}

    private final DataSource source;

    public SoulDao(final @NotNull DataSource source) {
        this.source = source;
    }

    public @NotNull Registry load(final boolean initialise) throws SQLException {
        try (final Connection connection = source.getConnection()) {
            // Run the soul schema setup on the same async task as the initial load.
            if (initialise) {
                final Migrator migrator = new Migrator();
                migrator.registerMigration("zorweth_souls", 0, """
                    CREATE TABLE IF NOT EXISTS souls (
                        player_uuid CHAR(36) PRIMARY KEY,
                        soul_uuid CHAR(36) NOT NULL UNIQUE
                    )
                    """);
                migrator.migrate(connection);
            }
            final Map<UUID, UUID> souls = new HashMap<>();
            final ResultSet items = connection.createStatement().executeQuery("SELECT player_uuid, soul_uuid FROM souls");
            while (items.next()) {
                souls.put(UUID.fromString(items.getString(1)), UUID.fromString(items.getString(2)));
            }
            final Map<UUID, String> routes = new HashMap<>();
            final ResultSet players = connection.createStatement().executeQuery(
                "SELECT player_uuid, expected_server FROM rocket_player_routes");
            while (players.next()) {
                routes.put(UUID.fromString(players.getString(1)), players.getString(2));
            }
            return new Registry(souls, routes);
        }
    }

    public void recall(final @NotNull UUID owner, final @NotNull UUID soul) throws SQLException {
        try (final Connection connection = source.getConnection()) {
            final PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO souls (player_uuid, soul_uuid) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE soul_uuid = VALUES(soul_uuid)
                """);
            statement.setString(1, owner.toString());
            statement.setString(2, soul.toString());
            statement.executeUpdate();
        }
    }
}
