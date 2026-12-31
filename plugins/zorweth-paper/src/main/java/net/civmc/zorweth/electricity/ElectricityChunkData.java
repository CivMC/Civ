package net.civmc.zorweth.electricity;

import net.civmc.zorweth.electricity.data.ElectricityNode;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleBlockChunkMeta;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleStorageEngine;

public class ElectricityChunkData extends SimpleBlockChunkMeta<ElectricityNode> {

    public ElectricityChunkData(boolean isNew, SimpleStorageEngine<ElectricityNode> storage) {
        super(isNew, storage);
    }
}
