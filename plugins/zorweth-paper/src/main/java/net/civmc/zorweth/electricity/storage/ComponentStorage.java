package net.civmc.zorweth.electricity.storage;

import java.util.UUID;
import net.civmc.nameapi.Migrator;
import net.civmc.zorweth.electricity.data.ElectricNetworkComponent;
import org.jetbrains.annotations.NotNull;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SelectQuery;

/** Defines one component type's migrations, detail-table join, mapping, and writes. */
public abstract class ComponentStorage<T extends ElectricNetworkComponent> {

    private final String type;
    private final Class<T> componentClass;

    protected ComponentStorage(final @NotNull String type, final @NotNull Class<T> componentClass) {
        this.type = type;
        this.componentClass = componentClass;
    }

    public final @NotNull String getType() {
        return type;
    }

    public final @NotNull Class<T> getComponentClass() {
        return componentClass;
    }

    /** Migration numbers must be unique across all component types and the base node schema. */
    public void registerMigrations(final @NotNull Migrator migrator) {
    }

    /** Adds the detail table's LEFT JOIN and selected fields; types without extra data need no join. */
    public void join(final @NotNull SelectQuery<Record> query, final @NotNull Field<String> nodeId) {
    }

    public abstract @NotNull T read(@NotNull UUID id, @NotNull Record record);

    public final void insert(final @NotNull DSLContext context, final @NotNull ElectricNetworkComponent component) {
        insertComponent(context, componentClass.cast(component));
    }

    public final void update(final @NotNull DSLContext context, final @NotNull ElectricNetworkComponent component) {
        updateComponent(context, componentClass.cast(component));
    }

    protected void insertComponent(final @NotNull DSLContext context, final @NotNull T component) {
    }

    protected void updateComponent(final @NotNull DSLContext context, final @NotNull T component) {
    }
}
