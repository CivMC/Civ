package net.civmc.zorweth.electricity.storage;

import java.util.UUID;
import net.civmc.nameapi.Migrator;
import net.civmc.zorweth.electricity.data.OilGenerator;
import org.jetbrains.annotations.NotNull;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JoinType;
import org.jooq.Record;
import org.jooq.SelectQuery;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

public final class OilGeneratorStorage extends ComponentStorage<OilGenerator> {

    private static final Table<Record> TABLE = DSL.table(DSL.name("electricity_oil_generators"));
    private static final Field<String> ID = DSL.field(DSL.name("electricity_oil_generators", "uuid"), String.class);
    private static final Field<Integer> OIL = DSL.field(DSL.name("electricity_oil_generators", "oil"), Integer.class);
    private static final Field<Long> TURNED_ON_AT = DSL.field(DSL.name("electricity_oil_generators", "turned_on_at"), Long.class);

    private final int electricityUnitsPerOil;

    public OilGeneratorStorage(final int electricityUnitsPerOil) {
        super("oil_generator", OilGenerator.class);
        this.electricityUnitsPerOil = electricityUnitsPerOil;
    }

    @Override
    public void registerMigrations(final @NotNull Migrator migrator) {
        migrator.registerMigration("electricity", 3, """
            CREATE TABLE IF NOT EXISTS electricity_oil_generators (
                uuid CHAR(36) NOT NULL,
                oil INT NOT NULL,
                turned_on_at BIGINT NOT NULL DEFAULT 0,
                PRIMARY KEY (uuid),
                CONSTRAINT electricity_oil_generator_node FOREIGN KEY (uuid)
                    REFERENCES electricity_nodes (uuid) ON DELETE CASCADE
            ) ENGINE=InnoDB
            """);
    }

    @Override
    public void join(final @NotNull SelectQuery<Record> query, final @NotNull Field<String> nodeId) {
        query.addSelect(OIL);
        query.addSelect(TURNED_ON_AT);
        query.addJoin(TABLE, JoinType.LEFT_OUTER_JOIN, ID.eq(nodeId));
    }

    @Override
    public @NotNull OilGenerator read(final @NotNull UUID id, final @NotNull Record record) {
        final Integer oil = record.get(OIL);
        if (oil == null) {
            throw new DataAccessException("Missing oil generator data for " + id);
        }
        final Long turnedOnAt = record.get(TURNED_ON_AT);
        if (turnedOnAt == null) {
            throw new DataAccessException("Missing oil generator switch state for " + id);
        }
        return new OilGenerator(id, oil, turnedOnAt, this.electricityUnitsPerOil);
    }

    @Override
    protected void insertComponent(final @NotNull DSLContext context, final @NotNull OilGenerator component) {
        context.insertInto(TABLE)
            .set(ID, component.getId().toString())
            .set(OIL, component.getStoredEnergyJoules())
            .set(TURNED_ON_AT, component.getTurnedOnAt())
            .execute();
    }

    @Override
    protected void updateComponent(final @NotNull DSLContext context, final @NotNull OilGenerator component) {
        context.update(TABLE)
            .set(OIL, component.getStoredEnergyJoules())
            .set(TURNED_ON_AT, component.getTurnedOnAt())
            .where(ID.eq(component.getId().toString()))
            .execute();
    }
}
