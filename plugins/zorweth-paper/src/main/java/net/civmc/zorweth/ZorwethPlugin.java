package net.civmc.zorweth;

import com.google.common.base.Strings;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.math.BlockVector3;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.civmc.zorweth.database.RocketTransferDao;
import net.civmc.zorweth.database.ZorwethDatabase;
import net.civmc.zorweth.electricity.FuelGeneratorListener;
import net.civmc.zorweth.electricity.PylonListener;
import net.civmc.zorweth.electricity.RailCleanerListener;
import net.civmc.zorweth.electricity.data.ElectricCapacitor;
import net.civmc.zorweth.electricity.data.ElectricConnector;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import net.civmc.zorweth.electricity.data.ElectricPylon;
import net.civmc.zorweth.electricity.CapacitorListener;
import net.civmc.zorweth.electricity.CapacitorTicker;
import net.civmc.zorweth.electricity.ElectricBlockListener;
import net.civmc.zorweth.electricity.ElectricityChunkData;
import net.civmc.zorweth.electricity.ElectricityCommand;
import net.civmc.zorweth.electricity.ElectricityDao;
import net.civmc.zorweth.electricity.ElectricityManager;
import net.civmc.zorweth.electricity.ElectricityPermissions;
import net.civmc.zorweth.electricity.GeneratorDefinition;
import net.civmc.zorweth.electricity.data.ElectricityNode;
import net.civmc.zorweth.electricity.data.FuelGenerator;
import net.civmc.zorweth.electricity.data.HoverpackTransmitter;
import net.civmc.zorweth.electricity.data.InfinityGenerator;
import net.civmc.zorweth.electricity.data.OilGenerator;
import net.civmc.zorweth.electricity.data.RailCleaner;
import net.civmc.zorweth.electricity.Hoverpack;
import net.civmc.zorweth.electricity.data.InfusedFuelGenerator;
import net.civmc.zorweth.flight.FlightComputerGui;
import net.civmc.zorweth.mechanics.Fuel;
import net.civmc.zorweth.mechanics.LithiumPickaxe;
import net.civmc.zorweth.mechanics.ManufacturingMaterials;
import net.civmc.zorweth.mechanics.OilMechanics;
import net.civmc.zorweth.oxygen.ActivityManager;
import net.civmc.zorweth.oxygen.OxygenBladder;
import net.civmc.zorweth.oxygen.OxygenCommand;
import net.civmc.zorweth.oxygen.OxygenDisplay;
import net.civmc.zorweth.oxygen.OxygenManager;
import net.civmc.zorweth.oxygen.OxygenTank;
import net.civmc.zorweth.oxygen.SpaceKelpListener;
import net.civmc.zorweth.repair.ArmourRepairKit;
import net.civmc.zorweth.repair.ArmourRepairKitListener;
import net.civmc.zorweth.research.ResearchCommand;
import net.civmc.zorweth.research.ResearchCurrency;
import net.civmc.zorweth.research.ResearchDisplay;
import net.civmc.zorweth.research.ResearchManager;
import net.civmc.zorweth.soul.SoulCommand;
import net.civmc.zorweth.soul.SoulDao;
import net.civmc.zorweth.soul.SoulManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import vg.civcraft.mc.citadel.BlockProtector;
import vg.civcraft.mc.civmodcore.CivModCorePlugin;
import vg.civcraft.mc.civmodcore.commands.CommandManager;
import vg.civcraft.mc.civmodcore.dao.DatabaseCredentials;
import vg.civcraft.mc.civmodcore.players.settings.PlayerSettingAPI;
import vg.civcraft.mc.civmodcore.players.settings.gui.MenuSection;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.api.BlockBasedChunkMetaView;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.api.ChunkMetaAPI;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.BlockDataObjectLoadStatus;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleDataObject;
import vg.civcraft.mc.civmodcore.world.locations.chunkmeta.block.simple.SimpleStorageEngine;

public final class ZorwethPlugin extends JavaPlugin {

    private Clipboard rocketClipboard;
    private HikariDataSource dataSource;
    private StasisHandler stasisHandler;
    private RocketTransferDao rocketTransferDao;
    private CrossServerOttManager crossServerOttManager;
    private ResearchManager researchManager;
    private String serverName;
    private String destinationServer;
    private String sourceWorld;
    private String destinationWorld;
    private String transferFailureMessage;
    private long pioneerEndTimestampMillis;
    private int worldRadius;
    private int rocketCentreX;
    private int rocketCentreZ;
    private double deltaVMetersPerSecond;
    private boolean researchEnabled;
    private int researchPhaseOneRuns;
    private int researchPhaseTwoRuns;
    private long researchDisableProgressUntil;
    private ResearchDisplay researchDisplay;
    private String mechanicsWorld;
    private boolean mechanicsEnabled;
    private OxygenManager oxygenManager;
    private MenuSection settingsMenu;
    private Hoverpack hoverpack;
    private RailCleanerListener railCleanerListener;
    private CapacitorTicker capacitorTicker;
    private ArmourRepairKitListener armourRepairKitListener;

    private OilMechanics mechanics;
    private SoulManager soulManager;

    private BlockBasedChunkMetaView<ElectricityChunkData, SimpleDataObject, SimpleStorageEngine<ElectricityNode>> chunkMetaView;
    private ElectricityManager electricityManager;
    private final Map<String, GeneratorDefinition> generators = new HashMap<>();

    @Override
    public void onLoad() {
        Fuel.registerCustomItems();
        ManufacturingMaterials.registerCustomItems();
        LithiumPickaxe.registerCustomItem();
        OxygenBladder.registerCustomItems();
        OxygenTank.registerCustomItems();
        ArmourRepairKit.createArmourRepairKit();
        RainbowArmour.registerCustomItems();
        Hoverpack.registerCustomItem();
        ElectricPylon.registerCustomItem();
        ElectricConnector.registerCustomItem();
        ElectricCapacitor.registerCustomItem();
        OilGenerator.registerCustomItem();
        InfinityGenerator.registerCustomItem();
        HoverpackTransmitter.registerCustomItem();
        RailCleaner.registerCustomItem();
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadConfiguration();
        if (!initDatabase()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
        this.rocketClipboard = loadRocketClipboard();
        this.stasisHandler = new StasisHandler();
        this.crossServerOttManager = new CrossServerOttManager(this);
        this.researchManager = new ResearchManager(this, this.researchEnabled, this.researchPhaseOneRuns,
            this.researchPhaseTwoRuns, this.researchDisableProgressUntil);
        if (this.researchManager.isEnabled()) {
            this.researchDisplay = new ResearchDisplay(this, this.researchManager);
            getServer().getPluginManager().registerEvents(this.researchDisplay, this);
        }
        getServer().getPluginManager().registerEvents(this.stasisHandler, this);
        getServer().getPluginManager().registerEvents(new LithiumPickaxe(), this);
        if (getServer().getPluginManager().isPluginEnabled("CombatTagPlus")) {
            getServer().getPluginManager().registerEvents(new RocketCombatLogListener(), this);
        }
        getServer().getPluginManager().registerEvents(new FlightComputerGui(this), this);
        final ArmourRepairKitListener repairKitListener = new ArmourRepairKitListener(this);
        repairKitListener.registerRecipe(this);
        this.armourRepairKitListener = repairKitListener;
        getServer().getPluginManager().registerEvents(repairKitListener, this);
        getServer().getPluginManager().registerEvents(new PhantomMembraneLoreListener(), this);
        getServer().getPluginManager().registerEvents(new DestinationTransferListener(this), this);
        getServer().getPluginManager().registerEvents(new CrossServerOttArrivalListener(this, this.crossServerOttManager), this);
        getCommand("pioneer").setExecutor(new PioneerCommand(this));
        final ResearchCommand researchCommand = new ResearchCommand(this, new ResearchCurrency(this),
            getConfig().getBoolean("research.shop-enabled", true));
        getCommand("research").setExecutor(researchCommand);

        if (mechanicsEnabled) {
            this.mechanics = new OilMechanics(this, mechanicsWorld);
        }

        RainbowArmour.startTask(this);
        this.hoverpack = new Hoverpack(this, loadHoverpackPowerPerTick());
        getServer().getPluginManager().registerEvents(this.hoverpack, this);

        double gravity = getConfig().getDouble("gravity");
        if (gravity != 0) {
            getServer().getPluginManager().registerEvents(new GravityListener(gravity), this);
        }

        ElectricityPermissions.register();
        this.electricityManager = new ElectricityManager();
        loadOxygen();
        getServer().getPluginManager().registerEvents(new OxygenTank(this.oxygenManager), this);
        final CommandManager commandManager = new CommandManager(this);
        commandManager.init();
        commandManager.registerCommand(new ElectricityCommand(this.electricityManager));
        this.soulManager = new SoulManager(this, new SoulDao(this.dataSource));
        getServer().getPluginManager().registerEvents(this.soulManager, this);
        commandManager.registerCommand(new SoulCommand(this.soulManager));
        final double powerMultiplier = loadPowerMultiplier();
        final int electricityUnitsPerOil = (int) Math.round(OilGenerator.BASE_ELECTRICITY_UNITS_PER_OIL * powerMultiplier);
        final int electricityUnitsPerRefinedFuel = (int) Math.round(InfusedFuelGenerator.BASE_ELECTRICITY_UNITS_PER_FUEL * powerMultiplier);
        ElectricityDao dao = new ElectricityDao(getLogger(), dataSource, this.serverName, electricityManager,
            electricityUnitsPerOil, electricityUnitsPerRefinedFuel);
        dao.updateDatabase();
        this.chunkMetaView = ChunkMetaAPI.registerBlockBasedPlugin(this, () -> new ElectricityChunkData(false, dao), dao, false);
        final BlockProtector protector = new BlockProtector();
        protector.addPredicate(location -> {
            BlockDataObjectLoadStatus<SimpleDataObject> meta = this.chunkMetaView.getIfLoaded(location);
            return meta != null && meta.data != null;
        });
        getServer().getPluginManager().registerEvents(protector, this);
        getServer().getPluginManager().registerEvents(new ElectricBlockListener(this), this);
        getServer().getPluginManager().registerEvents(new CapacitorListener(this, this.electricityManager), this);
        getServer().getPluginManager().registerEvents(new PylonListener(this, this.electricityManager), this);
        this.railCleanerListener = new RailCleanerListener(this, this.electricityManager);
        getServer().getPluginManager().registerEvents(this.railCleanerListener, this);
        loadGenerators(electricityUnitsPerOil, electricityUnitsPerRefinedFuel);

        getServer().getPluginManager().registerEvents(new FuelGeneratorListener(Objects.requireNonNull(this.getGeneratorDefinition("crude_oil")), OilGenerator.class, electricityManager), this);
        getServer().getPluginManager().registerEvents(new FuelGeneratorListener(Objects.requireNonNull(this.getGeneratorDefinition("refined_fuel")), InfusedFuelGenerator.class, electricityManager), this);
        getServer().getScheduler().runTaskTimer(this, this.electricityManager::tickIdleFuel, 20L, 20L);
        this.capacitorTicker = new CapacitorTicker(this, this.electricityManager);
    }

    private void loadGenerators(final int electricityUnitsPerOil, final int electricityUnitsPerRefinedFuel) {
        final ConfigurationSection section = getConfig().getConfigurationSection("generators");
        if (section == null) {
            return;
        }
        for (final String key : section.getKeys(false)) {
            final ConfigurationSection generator = section.getConfigurationSection(key);
            final String name = generator.getString("name");
            final String fileName = generator.getString("file");
            final List<Integer> offset = generator.getIntegerList("offset");
            if (name == null || fileName == null || offset.size() != 3) {
                getLogger().warning("Generator " + key + " requires a name, file and three-coordinate offset");
                continue;
            }
            final File file = new File(getDataFolder(), fileName);
            final ClipboardFormat format = ClipboardFormats.findByFile(file);
            if (format == null) {
                getLogger().warning("Could not find clipboard format for " + file.getPath());
                continue;
            }
            try (final FileInputStream stream = new FileInputStream(file);
                 final ClipboardReader reader = format.getReader(stream)) {
                final Clipboard clipboard = reader.read();
                final BlockVector3 relativePosition = BlockVector3.at(offset.get(0), offset.get(1), offset.get(2));
                if (!clipboard.getRegion().contains(clipboard.getRegion().getMinimumPoint().add(relativePosition))) {
                    getLogger().warning("Generator offset is outside the schematic for " + key);
                    continue;
                }

                Supplier<? extends ElectricGenerator> supplier;
                if (key.equals("crude_oil")) {
                    supplier = () -> new OilGenerator(UUID.randomUUID(), 0, 0, electricityUnitsPerOil);
                } else if (key.equals("refined_fuel")) {
                    supplier = () -> new InfusedFuelGenerator(UUID.randomUUID(), 0, 0, electricityUnitsPerRefinedFuel);
                } else {
                    throw new IllegalArgumentException("Unknown generator: " + key);
                }
                final GeneratorDefinition definition = new GeneratorDefinition(name, clipboard, relativePosition, supplier);
                this.generators.put(key, definition);
            } catch (final IOException exception) {
                getLogger().log(Level.SEVERE, "Failed to load generator " + key + " from " + file.getPath(), exception);
            }
        }
    }

    public @Nullable GeneratorDefinition getGeneratorDefinition(final @NotNull String key) {
        return this.generators.get(key);
    }

    private void loadOxygen() {
        ConfigurationSection oxygenSection = getConfig().getConfigurationSection("oxygen");
        if (oxygenSection == null || !oxygenSection.getBoolean("enabled")) {
            return;
        }

        ActivityManager activityManager = new ActivityManager();
        getServer().getPluginManager().registerEvents(activityManager, this);

        this.oxygenManager = OxygenManager.deserialize(this, activityManager, oxygenSection);
        getServer().getPluginManager().registerEvents(this.oxygenManager, this);
        getServer().getPluginManager().registerEvents(new SpaceKelpListener(), this);
        getCommand("oxygen").setExecutor(new OxygenCommand(this.oxygenManager));

        getServer().getPluginManager().registerEvents(new OxygenDisplay(this, this.oxygenManager), this);
    }

    public OxygenManager getOxygenManager() {
        return this.oxygenManager;
    }

    public MenuSection getSettingsMenu() {
        if (this.settingsMenu == null) {
            this.settingsMenu = PlayerSettingAPI.getMainMenu().createMenuSection("Zorweth",
                "Zorweth mechanics and progression.", new ItemStack(Material.GLASS_BOTTLE));
        }
        return this.settingsMenu;
    }

    public @NotNull SoulManager getSoulManager() {
        return soulManager;
    }

    public OilMechanics getMechanics() {
        return mechanics;
    }

    @Override
    public void onDisable() {
        if (this.oxygenManager != null) {
            this.oxygenManager.disable();
            this.oxygenManager = null;
        }
        if (this.capacitorTicker != null) {
            this.capacitorTicker.disable();
            this.capacitorTicker = null;
        }
        if (this.armourRepairKitListener != null) {
            this.armourRepairKitListener.unregisterRecipe(this);
            this.armourRepairKitListener = null;
        }
        if (this.hoverpack != null) {
            this.hoverpack.disable();
            this.hoverpack = null;
        }
        if (this.railCleanerListener != null) {
            this.railCleanerListener.disable();
            this.railCleanerListener = null;
        }
        if (this.researchDisplay != null) {
            this.researchDisplay.disable();
            this.researchDisplay = null;
        }
    }

    public Clipboard getRocketClipboard() {
        return this.rocketClipboard;
    }

    public RocketTransferDao getRocketTransferDao() {
        return this.rocketTransferDao;
    }

    public ResearchManager getResearchManager() {
        return this.researchManager;
    }

    public String getServerName() {
        return this.serverName;
    }

    public String getDestinationServer() {
        return this.destinationServer;
    }

    public String getSourceWorld() {
        return this.sourceWorld;
    }

    public String getDestinationWorld() {
        return this.destinationWorld;
    }

    public String getTransferFailureMessage() {
        return this.transferFailureMessage;
    }

    public long getPioneerEndTimestampMillis() {
        return this.pioneerEndTimestampMillis;
    }

    public int getWorldRadius() {
        return this.worldRadius;
    }

    public int getRocketCentreX() {
        return rocketCentreX;
    }

    public int getRocketCentreZ() {
        return rocketCentreZ;
    }

    public double getDeltaVMetersPerSecond() {
        return this.deltaVMetersPerSecond;
    }

    private void loadConfiguration() {
        this.serverName = getConfig().getString("server-name", "zorweth");
        this.destinationServer = getConfig().getString("destination-server", this.serverName);
        this.sourceWorld = getConfig().getString("source-world", "world");
        this.destinationWorld = getConfig().getString("destination-world", "world");
        this.transferFailureMessage = getConfig().getString("transfer-failure-message",
            "Unable to complete rocket transfer. Please reconnect and try again.");
        this.pioneerEndTimestampMillis = getConfig().getLong("pioneer-end-timestamp", 0L);
        this.worldRadius = getConfig().getInt("world-radius", 0);
        this.rocketCentreX = getConfig().getInt("rocket-centre-x", 0);
        this.rocketCentreZ = getConfig().getInt("rocket-centre-z", 0);
        this.deltaVMetersPerSecond = getConfig().getDouble("delta-v-meters-per-second", 10_000.0);
        this.researchEnabled = getConfig().getBoolean("research.enabled", true);
        this.researchPhaseOneRuns = loadPositiveInt("research.phase-one-runs", 1);
        this.researchPhaseTwoRuns = loadPositiveInt("research.phase-two-runs", 1);
        this.researchDisableProgressUntil = getConfig().getLong("research.disable-progress-until", 0L);
        this.mechanicsEnabled = getConfig().getBoolean("mechanics.enabled", false);
        this.mechanicsWorld = getConfig().getString("mechanics.world");
    }

    private int loadHoverpackPowerPerTick() {
        final int defaultWatts = 3000;
        final int watts = getConfig().getInt("hoverpack.power-watts", defaultWatts);
        if (watts <= 0 || watts % 20 != 0) {
            getLogger().warning("Invalid hoverpack.power-watts, using " + defaultWatts + " W");
            return defaultWatts / 20;
        }
        return watts / 20;
    }

    private double loadPowerMultiplier() {
        final double multiplier = getConfig().getDouble("power-multiplier", 1.0);
        final long oilUnits = Math.round(OilGenerator.BASE_ELECTRICITY_UNITS_PER_OIL * multiplier);
        final long refinedFuelUnits = Math.round(InfusedFuelGenerator.BASE_ELECTRICITY_UNITS_PER_FUEL * multiplier);
        if (oilUnits < 1 || refinedFuelUnits > Integer.MAX_VALUE / FuelGenerator.MAX_FUEL_ITEMS) {
            getLogger().warning("Invalid power-multiplier, using 1.0");
            return 1.0;
        }
        return multiplier;
    }

    private int loadPositiveInt(final String path, final int defaultValue) {
        final int value = getConfig().getInt(path, defaultValue);
        if (value < 1) {
            getLogger().warning(path + " must be at least 1, using " + defaultValue);
            return defaultValue;
        }
        return value;
    }

    private boolean initDatabase() {
        final DatabaseCredentials credentials = (DatabaseCredentials) getConfig().get("database");
        if (credentials == null) {
            getLogger().severe("Database credentials are missing from config.yml");
            return false;
        }

        this.dataSource = createDataSource(credentials);

        CivModCorePlugin.getInstance().addOnDisable(() -> {
            if (this.dataSource != null) {
                this.dataSource.close();
                this.dataSource = null;
            }
        });

        try {
            ZorwethDatabase.migrate(this.dataSource);
            this.rocketTransferDao = new RocketTransferDao(this.dataSource);
            return true;
        } catch (final SQLException exception) {
            getLogger().log(Level.SEVERE, "Unable to migrate the Zorweth database", exception);
            return false;
        }
    }

    private HikariDataSource createDataSource(final DatabaseCredentials credentials) {
        final HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:" + credentials.driver() + "://" + credentials.host() + ":" +
            credentials.port() + "/" + credentials.database());
        config.setConnectionTimeout(credentials.connectionTimeout());
        config.setIdleTimeout(credentials.idleTimeout());
        config.setMaxLifetime(credentials.maxLifetime());
        config.setMaximumPoolSize(credentials.poolSize());
        config.setUsername(credentials.username());
        if (!Strings.isNullOrEmpty(credentials.password())) {
            config.setPassword(credentials.password());
        }
        return new HikariDataSource(config);
    }

    private Clipboard loadRocketClipboard() {
        final File file = new File(getDataFolder(), "rocket.schem");
        final ClipboardFormat format = ClipboardFormats.findByFile(file);
        if (format == null) {
            throw new IllegalStateException("Could not find clipboard format for " + file.getPath());
        }

        try (FileInputStream stream = new FileInputStream(file);
             ClipboardReader reader = format.getReader(stream)) {
            return reader.read();
        } catch (final IOException exception) {
            throw new IllegalStateException("Failed to load " + file.getPath(), exception);
        }
    }

    public StasisHandler getStasisHandler() {
        return stasisHandler;
    }

    public CrossServerOttManager getCrossServerOttManager() {
        return this.crossServerOttManager;
    }

    public BlockBasedChunkMetaView<ElectricityChunkData, SimpleDataObject, SimpleStorageEngine<ElectricityNode>> getChunkMetaView() {
        return chunkMetaView;
    }

    public ElectricityManager getElectricityManager() {
        return electricityManager;
    }
}
