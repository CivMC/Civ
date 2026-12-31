package vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple;

import org.bukkit.Location;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.CacheState;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockDataObject;

public class SimpleDataObject extends BlockDataObject<SimpleDataObject> {

    public SimpleDataObject(Location location, boolean isNew) {
        super(location, isNew);
    }

    public void setDirty() {
        setCacheState(CacheState.MODIFIED);
    }

    @SuppressWarnings("unchecked")
    @Override
    public void setCacheState(CacheState newState) {
        CacheState oldState = this.state;
        super.setCacheState(newState);
        if (this.state != CacheState.NORMAL && this.state != oldState && getOwningCache() != null) {
            ((SimpleBlockChunkMeta<SimpleDataObject>) getOwningCache()).reportChange(this);
        }
    }

}
