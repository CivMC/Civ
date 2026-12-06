package net.civmc.zorweth.electricity.storage;

import java.util.UUID;
import net.civmc.nameapi.Migrator;
import net.civmc.zorweth.electricity.data.RefinedFuelGenerator;
import org.jetbrains.annotations.NotNull;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JoinType;
import org.jooq.Record;
import org.jooq.SelectQuery;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

public final class RefinedGeneratorStorage extends ComponentStorage<RefinedFuelGenerator> {

    private static final Table<Record> TABLE = DSL.table(DSL.name("electricity_refined_generators"));
    private static final Field<String> ID = DSL.field(DSL.name("electricity_refined_generators", "uuid"), String.class);
    private static final Field<Integer> FUEL = DSL.field(DSL.name("electricity_refined_generators", "fuel"), Integer.class);
    private static final Field<Long> TURNED_ON_AT = DSL.field(DSL.name("electricity_refined_generators", "turned_on_at"), Long.class);

    private final int electricityUnitsPerFuel;

    public RefinedGeneratorStorage(final int electricityUnitsPerFuel) {
        super("refined_generator", RefinedFuelGenerator.class);
        this.electricityUnitsPerFuel = electricityUnitsPerFuel;
    }

    @Override
    public void registerMigrations(final @NotNull Migrator migrator) {
        migrator.registerMigration("electricity", 2, """
            CREATE TABLE IF NOT EXISTS electricity_refined_generators (
                uuid CHAR(36) NOT NULL,
                fuel INT NOT NULL,
                turned_on_at BIGINT NOT NULL DEFAULT 0,
                PRIMARY KEY (uuid),
                CONSTRAINT electricity_refined_generator_node FOREIGN KEY (uuid)
                    REFERENCES electricity_nodes (uuid) ON DELETE CASCADE
            ) ENGINE=InnoDB
            """);
    }

    @Override
    public void join(final @NotNull SelectQuery<Record> query, final @NotNull Field<String> nodeId) {
        query.addSelect(FUEL);
        query.addSelect(TURNED_ON_AT);
        query.addJoin(TABLE, JoinType.LEFT_OUTER_JOIN, ID.eq(nodeId));
    }

    @Override
    public @NotNull RefinedFuelGenerator read(final @NotNull UUID id, final @NotNull Record record) {
        final Integer fuel = record.get(FUEL);
        if (fuel == null) {
            throw new DataAccessException("Missing oil generator data for " + id);
        }
        final Long turnedOnAt = record.get(TURNED_ON_AT);
        if (turnedOnAt == null) {
            throw new DataAccessException("Missing oil generator switch state for " + id);
        }
        return new RefinedFuelGenerator(id, fuel, turnedOnAt, this.electricityUnitsPerFuel);
    }

    @Override
    protected void insertComponent(final @NotNull DSLContext context, final @NotNull RefinedFuelGenerator component) {
        context.insertInto(TABLE)
            .set(ID, component.getId().toString())
            .set(FUEL, component.getStoredEnergyJoules())
            .set(TURNED_ON_AT, component.getTurnedOnAt())
            .execute();
    }

    @Override
    protected void updateComponent(final @NotNull DSLContext context, final @NotNull RefinedFuelGenerator component) {
        context.update(TABLE)
            .set(FUEL, component.getStoredEnergyJoules())
            .set(TURNED_ON_AT, component.getTurnedOnAt())
            .where(ID.eq(component.getId().toString()))
            .execute();
    }
}
