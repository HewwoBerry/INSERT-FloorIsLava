package org.epiccarlito.floorislava;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.function.Consumer;

public class saveFile {
    private final FloorIsLava plugin;
    private final File filePath;

    public saveFile(FloorIsLava plugin) {
        this.plugin = plugin;
        filePath = new File(plugin.getDataFolder(), "save.yml");
    }

    public boolean exists() {
        return filePath.exists() && filePath.length() > 0;
    }

    /** Returns null when there is no saved match. */
    public FileConfiguration load() {
        return exists() ? YamlConfiguration.loadConfiguration(filePath) : null;
    }

    public void save(Consumer<FileConfiguration> writer) {
        YamlConfiguration data = new YamlConfiguration();
        writer.accept(data);
        try {
            data.save(filePath);
            plugin.getLogger().info("Saved game data");
        } catch (IOException e) {
            plugin.getLogger().warning("Unable to save game data: " + e.getMessage());
        }
    }

    public void deleteFile() {
        if (filePath.exists() && !filePath.delete()) {
            plugin.getLogger().warning("Failed to delete save.yml");
        }
    }
}
