package org.epiccarlito.floorislava;

import org.bukkit.ChatColor;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;

public final class FloorIsLava extends JavaPlugin {
    public final saveFile saveFile = new saveFile(this);
    public gameLogic gameLogic;
    public String PLUGIN_NAME = ChatColor.GOLD + "[FloorIsLava] " + ChatColor.WHITE;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        gameLogic = new gameLogic(this);
        Objects.requireNonNull(getCommand("floorislava")).setExecutor(new commands(this));
        getServer().getPluginManager().registerEvents(new gameEvents(this), this);
        getLogger().info("Plugin Enabled");
    }

    @Override
    public void onDisable() {
        if (gameLogic != null) gameLogic.shutdown();
        getLogger().info("Plugin Disabled");
    }
}
