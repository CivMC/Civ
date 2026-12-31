package vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple;

import java.util.function.Consumer;
import java.util.logging.Logger;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.CacheState;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.XZWCoord;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockBasedChunkMeta;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockBasedStorageEngine;

public abstract class SimpleStorageEngine<D extends SimpleDataObject>
    implements BlockBasedStorageEngine<SimpleDataObject> {

    protected Logger logger;

    public SimpleStorageEngine(Logger logger) {
        this.logger = logger;
    }

    public abstract void insert(D data, XZWCoord coord);

    public abstract void update(D data, XZWCoord coord);

    public abstract void delete(D data, XZWCoord coord);

    public abstract void fill(SimpleBlockChunkMeta<D> chunkData, Consumer<D> insertFunction);

    @SuppressWarnings("unchecked")
    @Override
    public void persist(SimpleDataObject data, short worldID, short pluginID) {
        if (data.getCacheState() == CacheState.NORMAL) {
            return;
        }
        int chunkX = BlockBasedChunkMeta.modulo(data.getLocation().getBlockX());
        int chunkZ = BlockBasedChunkMeta.modulo(data.getLocation().getBlockZ());
        XZWCoord coord = new XZWCoord(chunkX, chunkZ, worldID);
        switch (data.getCacheState()) {
            case DELETED:
                delete((D) data, coord);
                break;
            case MODIFIED:
                update((D) data, coord);
                break;
            case NEW:
                insert((D) data, coord);
                break;
        }
    }

}
