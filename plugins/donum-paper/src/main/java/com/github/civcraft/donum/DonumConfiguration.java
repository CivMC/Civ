package com.github.civcraft.donum;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import vg.civcraft.mc.civmodcore.dao.DatabaseCredentials;

public class DonumConfiguration {

    private String complaintURL;
    private DatabaseCredentials databaseCredentials;

    public void parse() {
        Donum plugin = Donum.getInstance();
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        FileConfiguration config = plugin.getConfig();
        this.complaintURL = config.getString("complaintURL", "");
        // Accepts both the existing plain section (host, port, database, user, password) and the
        // "==: vg.civcraft.mc.civmodcore.dao.DatabaseCredentials" form other Civ plugins use
        Object database = config.get("database");
        if (database instanceof DatabaseCredentials credentials) {
            this.databaseCredentials = credentials;
        } else if (database instanceof ConfigurationSection section) {
            this.databaseCredentials = DatabaseCredentials.deserialize(section.getValues(false));
        } else {
            this.databaseCredentials = null;
        }
    }

    /**
     * @return URL to open if players click the complain button in the GUI
     */
    public String getComplaintURL() {
        return complaintURL;
    }

    /**
     * @return Credentials for the database connection, or null if none are configured
     */
    public DatabaseCredentials getDatabaseCredentials() {
        return databaseCredentials;
    }
}
