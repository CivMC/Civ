package net.civmc.zorweth.electricity.storage;

import java.util.UUID;
import java.util.function.Function;
import net.civmc.zorweth.electricity.data.ElectricNetworkComponent;
import org.jetbrains.annotations.NotNull;
import org.jooq.Record;

public final class EmptyStorage<T extends ElectricNetworkComponent> extends ComponentStorage<T> {

    private final Function<UUID, T> constructor;

    public EmptyStorage(String type, Class<T> componentClass, Function<UUID, T> constructor) {
        super(type, componentClass);
        this.constructor = constructor;
    }

    @Override
    public @NotNull T read(final @NotNull UUID id, final @NotNull Record record) {
        return constructor.apply(id);
    }
}
