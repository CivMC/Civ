package net.civmc.zorweth.electricity.storage;

import java.util.UUID;
import net.civmc.nameapi.Migrator;
import net.civmc.zorweth.electricity.data.ElectricCapacitor;
import org.jetbrains.annotations.NotNull;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JoinType;
import org.jooq.Record;
import org.jooq.SelectQuery;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

public final class CapacitorStorage extends ComponentStorage<ElectricCapacitor> {

    private static final Table<Record> TABLE = DSL.table(DSL.name("electricity_capacitors"));
    private static final Field<String> ID = DSL.field(DSL.name("electricity_capacitors", "uuid"), String.class);
    private static final Field<Integer> CHARGE = DSL.field(DSL.name("electricity_capacitors", "charge"), Integer.class);
    private static final Field<Long> LIFETIME_CONSUMPTION =
        DSL.field(DSL.name("electricity_capacitors", "lifetime_consumption"), Long.class);
    private static final Field<String> INPUT = DSL.field(DSL.name("electricity_capacitors", "input_uuid"), String.class);
    private static final Field<String> OUTPUT = DSL.field(DSL.name("electricity_capacitors", "output_uuid"), String.class);

    public CapacitorStorage() {
        super("capacitor", ElectricCapacitor.class);
    }

    @Override
    public void registerMigrations(final @NotNull Migrator migrator) {
        migrator.registerMigration("electricity", 4, """
            CREATE TABLE IF NOT EXISTS electricity_capacitors (
                uuid CHAR(36) NOT NULL,
                charge INT NOT NULL,
                lifetime_consumption BIGINT NOT NULL DEFAULT 0,
                input_uuid CHAR(36),
                output_uuid CHAR(36),
                PRIMARY KEY (uuid),
                CONSTRAINT electricity_capacitor_node FOREIGN KEY (uuid)
                REFERENCES electricity_nodes (uuid) ON DELETE CASCADE
            ) ENGINE=InnoDB
            """);
    }

    @Override
    public void join(final @NotNull SelectQuery<Record> query, final @NotNull Field<String> nodeId) {
        query.addSelect(CHARGE, LIFETIME_CONSUMPTION, INPUT, OUTPUT);
        query.addJoin(TABLE, JoinType.LEFT_OUTER_JOIN, ID.eq(nodeId));
    }

    @Override
    public @NotNull ElectricCapacitor read(final @NotNull UUID id, final @NotNull Record record) {
        final Integer charge = record.get(CHARGE);
        final Long lifetimeConsumption = record.get(LIFETIME_CONSUMPTION);
        if (charge == null || lifetimeConsumption == null) {
            throw new DataAccessException("Missing capacitor data for " + id);
        }
        final String input = record.get(INPUT);
        final String output = record.get(OUTPUT);
        final ElectricCapacitor.Link link = input == null || output == null
            ? null : new ElectricCapacitor.Link(UUID.fromString(input), UUID.fromString(output));
        return new ElectricCapacitor(id, link, link == null ? 0 : charge, lifetimeConsumption);
    }

    @Override
    protected void insertComponent(final @NotNull DSLContext context, final @NotNull ElectricCapacitor component) {
        final ElectricCapacitor.Link link = component.getLink();
        context.insertInto(TABLE, ID, CHARGE, LIFETIME_CONSUMPTION, INPUT, OUTPUT)
            .values(component.getId().toString(), component.getStoredEnergyJoules(),
                component.getLifetimeConsumptionJoules(),
                link == null ? null : link.input().toString(), link == null ? null : link.output().toString())
            .execute();
    }

    @Override
    protected void updateComponent(final @NotNull DSLContext context, final @NotNull ElectricCapacitor component) {
        final ElectricCapacitor.Link link = component.getLink();
        context.update(TABLE)
            .set(CHARGE, component.getStoredEnergyJoules())
            .set(LIFETIME_CONSUMPTION, component.getLifetimeConsumptionJoules())
            .set(INPUT, link == null ? null : link.input().toString())
            .set(OUTPUT, link == null ? null : link.output().toString())
            .where(ID.eq(component.getId().toString()))
            .execute();
    }
}
