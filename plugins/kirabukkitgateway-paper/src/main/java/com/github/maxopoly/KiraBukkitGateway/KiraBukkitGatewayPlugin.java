package com.github.maxopoly.KiraBukkitGateway;

import com.github.maxopoly.KiraBukkitGateway.command.CreateDiscordGroupChatCommand;
import com.github.maxopoly.KiraBukkitGateway.command.DeleteDiscordGroupChatCommand;
import com.github.maxopoly.KiraBukkitGateway.command.ReloadKiraCommand;
import com.github.maxopoly.KiraBukkitGateway.command.SyncDiscordChannelAccessCommand;
import com.github.maxopoly.KiraBukkitGateway.impersonation.KiraLuckPermsWrapper;
import com.github.maxopoly.KiraBukkitGateway.listener.CivChatListener;
import com.github.maxopoly.KiraBukkitGateway.listener.JukeAlertListener;
import com.github.maxopoly.KiraBukkitGateway.listener.SkynetListener;
import com.github.maxopoly.KiraBukkitGateway.log.KiraLogAppender;
import com.github.maxopoly.KiraBukkitGateway.rabbit.RabbitCommands;
import com.github.maxopoly.KiraBukkitGateway.rabbit.RabbitHandler;
import com.github.maxopoly.KiraBukkitGateway.rabbit.in.GuildTagHandler;
import java.util.LinkedList;
import java.util.List;
import java.util.UUID;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import vg.civcraft.mc.civmodcore.ACivMod;
import vg.civcraft.mc.civmodcore.commands.CommandManager;
import vg.civcraft.mc.namelayer.GroupManager.PlayerType;
import vg.civcraft.mc.namelayer.permission.PermissionType;

public class KiraBukkitGatewayPlugin extends ACivMod {

    private static KiraBukkitGatewayPlugin instance;

    private RabbitHandler rabbit;
    private RabbitCommands rabbitCommands;
    private KiraLuckPermsWrapper permsWrapper;
    private ConfigParser config;
    private List<KiraLogAppender> logAppenders;
    private CommandManager commandManager;
    private BukkitTask statusTask;
    private final GuildTagHandler guildTags = new GuildTagHandler(this);

    public void onEnable() {
        super.onEnable();
        instance = this;
        reload();
        setupPermissions();
        this.permsWrapper = new KiraLuckPermsWrapper();
        getServer().getPluginManager().registerEvents(new CivChatListener(), this);
        getServer().getPluginManager().registerEvents(new JukeAlertListener(), this);
        getServer().getPluginManager().registerEvents(new SkynetListener(), this);
        getServer().getPluginManager().registerEvents(guildTags, this);
        getLogger().info("Successfully enabled " + getName());
        commandManager = new CommandManager(this);
        commandManager.init();
        registerCommands();
    }

    private void registerCommands() {
        commandManager.registerCommand(new CreateDiscordGroupChatCommand());
        commandManager.registerCommand(new DeleteDiscordGroupChatCommand());
        commandManager.registerCommand(new ReloadKiraCommand());
        commandManager.registerCommand(new SyncDiscordChannelAccessCommand());
    }

    public void reload() {
        if (statusTask != null) {
            statusTask.cancel();
            statusTask = null;
        }
        config = new ConfigParser(this);
        if (rabbit != null) {
            rabbit.shutdown();
        }
        rabbit = new RabbitHandler(config.getRabbitConfig(), config.getIncomingQueueName(),
            config.getOutgoingQueueName(), config.getServerName(), getLogger());
        if (!rabbit.setup()) {
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        rabbit.beginAsyncListen();
        rabbitCommands = new RabbitCommands(rabbit, config.getServerName());
        if ("main".equals(config.getServerName())) {
            statusTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                final int players = Bukkit.getOnlinePlayers().size();
                final int playerCap = Bukkit.getMaxPlayers();
                final RabbitCommands commands = rabbitCommands;
                Bukkit.getScheduler().runTaskAsynchronously(this,
                    () -> commands.sendServerStatus(players, playerCap));
            }, 20L, 600L);
        }
        Logger logger = (Logger) LogManager.getRootLogger();
        if (logAppenders != null) {
            for (KiraLogAppender appender : logAppenders) {
                logger.removeAppender(appender);
                appender.stop();
            }
            logAppenders.clear();
        }
        logAppenders = config.getConsoleProcessors();
        for (KiraLogAppender appender : config.getConsoleProcessors()) {
            appender.start();
            logger.addAppender(appender);
        }
    }

    private void setupPermissions() {
        List<PlayerType> owners = new LinkedList<>();
        owners.add(PlayerType.OWNER);
        PermissionType.registerPermission("KIRA_MANAGE_CHANNEL", owners);
    }

    @Override
    public void onDisable() {
        if (statusTask != null) {
            statusTask.cancel();
        }
        rabbit.shutdown();
    }

    public static KiraBukkitGatewayPlugin getInstance() {
        return instance;
    }

    public ConfigParser getConfigParser() {
        return config;
    }

    public RabbitCommands getRabbit() {
        return rabbitCommands;
    }

    public @NotNull GuildTagHandler getGuildTags() {
        return guildTags;
    }

    public boolean hasGuildTag(final @NotNull UUID uuid) {
        return guildTags.hasGuildTag(uuid);
    }

    public KiraLuckPermsWrapper getPermsWrapper() {
        return permsWrapper;
    }

}
