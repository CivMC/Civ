package vg.civcraft.mc.civmodcore.world.locations.chunkmeta;

import org.apache.logging.log4j.LogManager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import vg.civcraft.mc.civmodcore.CivModCorePlugin;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.api.ChunkMetaViewTracker;
import vg.civcraft.mc.civmodcore.world.locations.global.WorldIDManager;

public class ChunkMetaListener implements Listener {

    private static final org.apache.logging.log4j.Logger CHUNK_META_LOGGER = LogManager.getLogger("Chunk meta");

    private final GlobalChunkMetaManager manager;
    private final ChunkMetaViewTracker viewTracker;

    public ChunkMetaListener(GlobalChunkMetaManager manager, ChunkMetaViewTracker viewTracker) {
        this.manager = manager;
        this.viewTracker = viewTracker;
    }

    // LOWEST = we go first
    @EventHandler(priority = EventPriority.LOWEST)
    public void chunkLoad(ChunkLoadEvent e) {
        manager.loadChunkData(e.getChunk());
        viewTracker.applyToAllSingleBlockViews(s -> s.handleChunkLoad(e.getChunk()));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void chunkUnload(ChunkUnloadEvent e) {
        CHUNK_META_LOGGER.debug("World " + CivModCorePlugin.getInstance().getWorldIdManager().getInternalWorldId(e.getWorld()) + ": Unloading " + e.getChunk());
        manager.unloadChunkData(e.getChunk());
        viewTracker.applyToAllSingleBlockViews(s -> s.handleChunkUnload(e.getChunk()));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void worldLoad(WorldLoadEvent e) {
        WorldIDManager idManager = CivModCorePlugin.getInstance().getWorldIdManager();
        if (!idManager.registerWorld(e.getWorld())) {
            CivModCorePlugin.getInstance().getLogger().severe("Failed to initialize world tracking");
            return;
        }
        CivModCorePlugin.getInstance().getChunkMetaManager().registerWorld(idManager.getInternalWorldId(e.getWorld()),
            e.getWorld());
    }

}
