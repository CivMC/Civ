package net.civmc.zorweth.electricity.data;

import org.bukkit.Location;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleDataObject;

public class ElectricityNode extends SimpleDataObject {

    private final ElectricNetworkComponent component;
    private @Nullable String group;

    public ElectricityNode(final @NotNull Location location, final boolean isNew,
                           final @NotNull ElectricNetworkComponent component, final @Nullable String group) {
        super(location, isNew);
        this.component = component;
        this.group = group;
    }

    public @Nullable String getGroup() {
        return group;
    }

    public void setGroup(final @Nullable String group) {
        this.group = group;
        setDirty();
    }

    /** Call {@link #setDirty()} after changing the component's persisted state. */
    public @NotNull ElectricNetworkComponent getComponent() {
        return component;
    }
}
