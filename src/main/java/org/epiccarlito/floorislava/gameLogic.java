package org.epiccarlito.floorislava;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public class gameLogic {
    public enum Phase { IDLE, LOADING, COUNTDOWN, GRACE, RISING, ENDING }

    private enum ShrinkMode { NONE, LAVA_PEAK, TIME, PLAYERS }

    private static final String WORLD_PREFIX = "floorislava_";

    private final FloorIsLava plugin;
    private final gameScoreboard scoreboard = new gameScoreboard();
    private final Set<UUID> alive = new LinkedHashSet<>();

    private Phase phase = Phase.IDLE;
    private World world;
    private Location spawn;
    private BossBar bossBar;
    private BukkitTask setupTask;
    private BukkitTask gameTask;
    private BukkitTask fillTask;
    private BukkitTask endTask;

    // Settings, read from config.yml every time a match starts
    private Material risingBlock;
    private boolean clearActionBar;
    private boolean forceClear;
    private int startingHeight;
    private int heightIncrease;
    private int delayTicks;
    private int graceTotalTicks;
    private int borderSize;
    private int finalBorderSize;
    private ShrinkMode shrinkMode;
    private int shrinkAfterSeconds;
    private int shrinkPlayersLeft;
    private int shrinkDurationSeconds;
    private double belowDamage;
    private int belowInterval;

    // Match state
    private int yLevel; // next layer to fill
    private int graceTicks;
    private long elapsedTicks;
    private int riseTicks;
    private boolean solo;
    private boolean shrinkStarted;

    public gameLogic(FloorIsLava plugin) {
        this.plugin = plugin;
    }

    public Phase getPhase() {
        return phase;
    }

    public boolean isRunning() {
        return phase != Phase.IDLE;
    }

    public boolean isAlive(Player player) {
        return alive.contains(player.getUniqueId());
    }

    public Location getSpawn() {
        return spawn;
    }

    public boolean isGameWorld(World other) {
        return other.getName().startsWith(WORLD_PREFIX);
    }

    public World getLobby() {
        return Bukkit.getWorld(plugin.getConfig().getString("lobbyWorld", "world"));
    }

    // ---------------------------------------------------------------- setup

    private boolean readSettings(Player player) {
        plugin.reloadConfig();
        FileConfiguration config = plugin.getConfig();

        risingBlock = Material.getMaterial(config.getString("risingBlock", "LAVA"));
        clearActionBar = config.getBoolean("clearActionBar");
        forceClear = config.getBoolean("forceClear");
        startingHeight = config.getInt("startingHeight");
        heightIncrease = config.getInt("heightIncrease");
        delayTicks = config.getInt("heightDelay") * 20;
        graceTotalTicks = config.getInt("gracePeriod") * 20;
        borderSize = config.getInt("borderSize");
        finalBorderSize = config.getInt("finalBorderSize");
        shrinkAfterSeconds = config.getInt("borderShrink.afterSeconds");
        shrinkPlayersLeft = config.getInt("borderShrink.playersLeft");
        shrinkDurationSeconds = config.getInt("borderShrink.durationSeconds");
        belowDamage = config.getDouble("belowLava.damage");
        belowInterval = config.getInt("belowLava.intervalTicks");

        String error = null;
        try {
            shrinkMode = ShrinkMode.valueOf(config.getString("borderShrink.mode", "NONE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            error = "borderShrink.mode";
        }

        if (risingBlock != Material.LAVA && risingBlock != Material.WATER) error = "risingBlock";
        else if (heightIncrease < 1 || heightIncrease > 10) error = "heightIncrease";
        else if (delayTicks < 20) error = "heightDelay";
        else if (graceTotalTicks < 0 || graceTotalTicks > 1800 * 20) error = "gracePeriod";
        else if (borderSize < 1 || borderSize > 500) error = "borderSize";
        else if (finalBorderSize < 1 || finalBorderSize > borderSize) error = "finalBorderSize";
        else if (belowDamage < 0 || belowInterval < 1) error = "belowLava";

        if (error != null) {
            player.sendMessage(plugin.PLUGIN_NAME + "Invalid " + error + " in configuration!");
            return false;
        }
        if (getLobby() == null) {
            player.sendMessage(plugin.PLUGIN_NAME + "Lobby world not found, check lobbyWorld in configuration!");
            return false;
        }
        return true;
    }

    public void startGame(Player player) {
        if (isRunning()) {
            player.sendMessage(plugin.PLUGIN_NAME + "There is a match in session!");
            return;
        }
        if (plugin.saveFile.exists()) {
            player.sendMessage(plugin.PLUGIN_NAME + "There is a saved match. Use /fl load or /fl end first.");
            return;
        }
        if (!readSettings(player)) return;

        alive.clear();
        for (Player online : Bukkit.getOnlinePlayers()) {
            // Staff in spectator mode are not entered into the match
            if (online.getGameMode() != GameMode.SPECTATOR) alive.add(online.getUniqueId());
        }
        if (alive.isEmpty()) {
            player.sendMessage(plugin.PLUGIN_NAME + "No players to start with!");
            return;
        }

        solo = alive.size() == 1;
        graceTicks = 0;
        elapsedTicks = 0;
        riseTicks = 0;
        shrinkStarted = false;
        yLevel = startingHeight;
        phase = Phase.LOADING;
        showLoading();

        // Short delay so the action bar reaches clients before the server stalls on world creation
        setupTask = Bukkit.getScheduler().runTaskLater(plugin, this::createArena, 10L);
    }

    private void showLoading() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            actionBar(player, ChatColor.YELLOW + "Loading..");
        }
    }

    private void createArena() {
        world = new WorldCreator(WORLD_PREFIX + System.currentTimeMillis()).createWorld();
        if (world == null) {
            Bukkit.broadcastMessage(plugin.PLUGIN_NAME + "Could not create the match world!");
            reset();
            return;
        }

        int x = plugin.getConfig().getInt("startPosition.x");
        int z = plugin.getConfig().getInt("startPosition.z");
        int radius = Math.min(8, (int) Math.ceil(borderSize / 32.0));

        Deque<int[]> chunks = new ArrayDeque<>();
        for (int cx = -radius; cx <= radius; cx++) {
            for (int cz = -radius; cz <= radius; cz++) {
                chunks.add(new int[]{(x >> 4) + cx, (z >> 4) + cz});
            }
        }

        setupTask = new BukkitRunnable() {
            private int ticks = 0;

            @Override
            public void run() {
                if (ticks++ % 20 == 0) showLoading();

                for (int i = 0; i < 4 && !chunks.isEmpty(); i++) {
                    int[] chunk = chunks.poll();
                    world.addPluginChunkTicket(chunk[0], chunk[1], plugin);
                }

                if (!chunks.isEmpty()) return;

                cancel();
                spawn = new Location(world, x + 0.5, world.getHighestBlockYAt(x, z) + 1, z + 0.5);
                if (yLevel < world.getMinHeight() || yLevel > lavaTop()) {
                    Bukkit.broadcastMessage(plugin.PLUGIN_NAME + "Invalid startingHeight in configuration!");
                    endGame();
                    return;
                }

                world.setSpawnLocation(spawn);
                world.setTime(1000);
                world.setPVP(true); // PvP during grace is blocked by the damage listener
                world.getWorldBorder().setCenter(spawn);
                world.getWorldBorder().setSize(borderSize);
                countdown(plugin.getConfig().getInt("countdownSeconds"), () -> beginMatch(false));
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private void countdown(int seconds, Runnable then) {
        phase = Phase.COUNTDOWN;
        setupTask = new BukkitRunnable() {
            private int left = seconds;

            @Override
            public void run() {
                if (left <= 0) {
                    cancel();
                    then.run();
                    return;
                }
                ChatColor colour = left > 2 ? ChatColor.RED : left == 2 ? ChatColor.YELLOW : ChatColor.GREEN;
                for (Player player : Bukkit.getOnlinePlayers()) {
                    player.sendTitle(colour + String.valueOf(left), "", 0, 25, 0);
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, 1.0f);
                }
                left--;
            }
        }.runTaskTimer(plugin, 0L, 20L);
    }

    private void beginMatch(boolean resumed) {
        bossBar = Bukkit.createBossBar("", BarColor.GREEN, BarStyle.SOLID);
        // A resumed match may already have lava above the original spawn
        Location arrival = resumed && yLevel > startingHeight ? safeSpawn() : spawn;

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.isDead()) player.spigot().respawn();
            player.teleport(arrival);
            markInMatch(player);
            bossBar.addPlayer(player);

            if (!isAlive(player)) {
                player.setGameMode(GameMode.SPECTATOR);
                continue;
            }
            if (!resumed) {
                if (forceClear) player.getInventory().clear();
                heal(player);
            }
            player.setGameMode(GameMode.SURVIVAL);
        }
        // Drop anyone who left while the match was loading
        alive.removeIf(id -> Bukkit.getPlayer(id) == null);
        // Chunk tickets are kept until the match ends, so filling never has to load chunks mid-game

        if (graceTicks < graceTotalTicks) {
            phase = Phase.GRACE;
            announce(ChatColor.GREEN + "PVP IS OFF", "During Grace Period");
        } else {
            beginRising();
        }

        gameTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 0L, 1L);
    }

    private void beginRising() {
        phase = Phase.RISING;
        // Disconnected players are only allowed to come back during grace
        alive.removeIf(id -> Bukkit.getPlayer(id) == null);
        bossBar.setColor(BarColor.RED);
        announce(ChatColor.RED + "PVP IS ON", "Death is permanent");
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.playSound(player.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0f, 1.0f);
        }
    }

    // ---------------------------------------------------------------- running match

    private int lavaTop() {
        // getMaxHeight() is exclusive (320), so this leaves the last buildable layer (319) free
        return world.getMaxHeight() - 2;
    }

    private void tick() {
        elapsedTicks++;

        if (phase == Phase.GRACE) {
            graceTicks++;
            bossBar.setTitle("Grace Period");
            bossBar.setProgress(clamp(1.0 - (double) graceTicks / graceTotalTicks));
            if (graceTicks >= graceTotalTicks) beginRising();
        } else if (phase == Phase.RISING) {
            rise();
            damageBelowLava();
            updateBorder();
            checkWinner();
        }

        if (isRunning() && phase != Phase.ENDING && elapsedTicks % 10 == 1) updateDisplays();
    }

    private void rise() {
        if (yLevel > lavaTop()) {
            bossBar.setTitle("Max Height");
            bossBar.setProgress(1.0);
            return;
        }

        bossBar.setTitle(risingBlock == Material.LAVA ? "Rising Lava" : "Rising Water");
        bossBar.setProgress(clamp(1.0 - (double) riseTicks / delayTicks));

        if (++riseTicks >= delayTicks && fillTask == null) {
            riseTicks = 0;
            fillLayers();
        }
    }

    private void fillLayers() {
        double half = world.getWorldBorder().getSize() / 2;
        int startX = (int) Math.floor(spawn.getX() - half);
        int endX = (int) Math.floor(spawn.getX() + half);
        int startZ = (int) Math.floor(spawn.getZ() - half);
        int endZ = (int) Math.floor(spawn.getZ() + half);
        int fromY = yLevel;
        int toY = Math.min(fromY + heightIncrease - 1, lavaTop());

        int width = endZ - startZ + 1;
        int total = (endX - startX + 1) * width;
        // Finish within 80% of the delay so the next rise is never skipped
        int perTick = (int) Math.ceil(total / (delayTicks * 0.8));

        fillTask = new BukkitRunnable() {
            private int column = 0;

            @Override
            public void run() {
                for (int i = 0; i < perTick && column < total; i++, column++) {
                    int x = startX + column / width;
                    int z = startZ + column % width;
                    for (int y = fromY; y <= toY; y++) {
                        Block block = world.getBlockAt(x, y, z);
                        // isPassable also covers water, grass and flowers, so no holes are left
                        if (block.getType() != risingBlock && block.isPassable()) {
                            block.setType(risingBlock, false);
                        }
                    }
                }
                if (column >= total) {
                    yLevel = toY + 1;
                    fillTask = null;
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void damageBelowLava() {
        if (yLevel <= startingHeight || elapsedTicks % belowInterval != 0 || belowDamage <= 0) return;

        for (UUID id : new ArrayList<>(alive)) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || player.isDead() || !player.getWorld().equals(world)) continue;
            if (player.getLocation().getY() < yLevel) player.damage(belowDamage);
        }
    }

    private void updateBorder() {
        if (shrinkStarted) return;

        boolean due = switch (shrinkMode) {
            case NONE -> false;
            case LAVA_PEAK -> yLevel > lavaTop();
            case TIME -> elapsedTicks >= shrinkAfterSeconds * 20L;
            case PLAYERS -> alive.size() <= shrinkPlayersLeft;
        };
        if (!due) return;

        shrinkStarted = true;
        world.getWorldBorder().setSize(finalBorderSize, shrinkDurationSeconds);
        Bukkit.broadcastMessage(plugin.PLUGIN_NAME + "The border is shrinking!");
    }

    private void updateDisplays() {
        long seconds = elapsedTicks / 20;
        String time = String.format("%02d:%02d", seconds / 60, seconds % 60);
        int lavaY = Math.max(startingHeight, yLevel - 1);

        for (Player player : Bukkit.getOnlinePlayers()) {
            scoreboard.show(player, time, alive.size(), lavaY, phase == Phase.GRACE ? "Grace" : "PvP");
            if (!clearActionBar) actionBar(player, "Y-Level: " + ChatColor.BOLD + lavaY);
        }
    }

    public void eliminate(Player player) {
        if (!alive.remove(player.getUniqueId())) return;

        player.getWorld().strikeLightningEffect(player.getLocation()).setSilent(true);
        for (Player online : Bukkit.getOnlinePlayers()) {
            online.playSound(online.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 1.0f, 1.0f);
        }
        Bukkit.broadcastMessage(plugin.PLUGIN_NAME + player.getName() + " has been eliminated!");
        player.setGameMode(GameMode.SPECTATOR);
        // The winner check runs on the next tick, so simultaneous deaths are all counted
    }

    public void addViewer(Player player) {
        if (bossBar != null) bossBar.addPlayer(player);
    }

    private void checkWinner() {
        boolean over = solo ? alive.isEmpty() || yLevel > lavaTop() : alive.size() <= 1;
        if (!over) return;

        phase = Phase.ENDING;
        stopTasks();

        Player winner = alive.isEmpty() ? null : Bukkit.getPlayer(alive.iterator().next());
        if (winner == null) {
            announce(ChatColor.RED + "GAME OVER", "");
        } else {
            announce(ChatColor.GREEN + winner.getName() + " wins!", "");
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            }
            launchFireworks(winner);
        }

        long delay = Math.max(0, plugin.getConfig().getInt("endDelaySeconds")) * 20L;
        endTask = Bukkit.getScheduler().runTaskLater(plugin, this::endGame, delay);
    }

    private void launchFireworks(Player winner) {
        new BukkitRunnable() {
            private int shots = 0;

            @Override
            public void run() {
                if (shots++ >= 16 || !winner.isOnline() || !winner.getWorld().equals(world)) {
                    cancel();
                    return;
                }
                Firework firework = winner.getWorld().spawn(winner.getLocation(), Firework.class);
                FireworkMeta meta = firework.getFireworkMeta();
                meta.addEffect(FireworkEffect.builder()
                        .with(FireworkEffect.Type.BALL_LARGE)
                        .withColor(Color.RED, Color.WHITE, Color.BLUE)
                        .withTrail()
                        .build());
                meta.setPower(1);
                firework.setFireworkMeta(meta);
                firework.setMetadata("winnerFirework", new FixedMetadataValue(plugin, true));
            }
        }.runTaskTimer(plugin, 0L, 10L);
    }

    // ---------------------------------------------------------------- ending

    /** Ends the match (or discards a saved one) and sends everyone to the lobby. */
    public void endGame() {
        if (!isRunning()) {
            if (plugin.saveFile.exists()) {
                String saved = plugin.saveFile.load().getString("world");
                if (saved != null) deleteWorldFolder(new File(Bukkit.getWorldContainer(), saved));
                plugin.saveFile.deleteFile();
                Bukkit.broadcastMessage(plugin.PLUGIN_NAME + "Saved match discarded.");
            } else {
                Bukkit.broadcastMessage(plugin.PLUGIN_NAME + "There is no current match to end!");
            }
            return;
        }

        plugin.saveFile.deleteFile();
        World finished = world;
        reset();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (finished != null && player.getWorld().equals(finished)) sendToLobby(player);
            else unmarkInMatch(player);

            TextComponent playAgain = new TextComponent(plugin.PLUGIN_NAME + ChatColor.AQUA + "Click to play again!");
            playAgain.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/floorislava start"));
            if (player.hasPermission("floorislava.commands")) player.spigot().sendMessage(playAgain);
        }

        if (finished != null) {
            finished.removePluginChunkTickets(plugin);
            File folder = finished.getWorldFolder();
            if (!Bukkit.unloadWorld(finished, false)) {
                plugin.getLogger().warning("Could not unload " + finished.getName());
            } else {
                deleteWorldFolder(folder);
            }
        }
    }

    public void sendToLobby(Player player) {
        World lobby = getLobby();
        if (lobby == null) return;

        if (player.isDead()) player.spigot().respawn();
        // Read from config, since no match may have run since the last restart
        if (plugin.getConfig().getBoolean("forceClear")) player.getInventory().clear();
        player.teleport(lobby.getSpawnLocation());
        player.setGameMode(GameMode.SURVIVAL);
        heal(player);
        unmarkInMatch(player);
    }

    // A tag stored on the player, so anyone who missed the end of a match is still reset on rejoin
    public void markInMatch(Player player) {
        player.getPersistentDataContainer().set(new NamespacedKey(plugin, "in_match"), PersistentDataType.BYTE, (byte) 1);
    }

    private void unmarkInMatch(Player player) {
        player.getPersistentDataContainer().remove(new NamespacedKey(plugin, "in_match"));
    }

    public boolean wasInMatch(Player player) {
        return player.getPersistentDataContainer().has(new NamespacedKey(plugin, "in_match"), PersistentDataType.BYTE);
    }

    private void deleteWorldFolder(File folder) {
        if (!folder.getName().startsWith(WORLD_PREFIX) || !folder.isDirectory()) return;
        if (!plugin.getConfig().getBoolean("deleteFinishedWorlds", true)) return;

        try (Stream<Path> paths = Files.walk(folder.toPath())) {
            // Deepest paths first, so folders are empty when they are removed
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not delete " + folder.getName() + ": " + e.getMessage());
        }
    }

    private void stopTasks() {
        if (setupTask != null) setupTask.cancel();
        if (gameTask != null) gameTask.cancel();
        if (fillTask != null) fillTask.cancel();
        if (endTask != null) endTask.cancel();
        setupTask = gameTask = fillTask = endTask = null;
    }

    private void reset() {
        stopTasks();
        if (bossBar != null) bossBar.removeAll();
        bossBar = null;
        for (Player player : Bukkit.getOnlinePlayers()) scoreboard.hide(player);
        alive.clear();
        world = null;
        spawn = null;
        phase = Phase.IDLE;
    }

    // ---------------------------------------------------------------- save / load

    public void shutdown() {
        if (phase == Phase.GRACE || phase == Phase.RISING) {
            plugin.saveFile.save(data -> {
                data.set("world", world.getName());
                data.set("spawn.x", spawn.getX());
                data.set("spawn.y", spawn.getY());
                data.set("spawn.z", spawn.getZ());
                data.set("yLevel", yLevel);
                data.set("graceTicks", graceTicks);
                data.set("elapsedTicks", elapsedTicks);
                data.set("solo", solo);
                data.set("shrinkStarted", shrinkStarted);
                data.set("border", world.getWorldBorder().getSize());
                data.set("alive", alive.stream().map(UUID::toString).toList());
            });
        }
        reset();
    }

    public void loadGame(Player player) {
        if (isRunning()) {
            player.sendMessage(plugin.PLUGIN_NAME + "There is a match in session!");
            return;
        }
        FileConfiguration data = plugin.saveFile.load();
        if (data == null || data.getString("world") == null) {
            player.sendMessage(plugin.PLUGIN_NAME + "Match file not found!");
            return;
        }
        if (!readSettings(player)) return;

        alive.clear();
        for (String id : data.getStringList("alive")) {
            UUID uuid = UUID.fromString(id);
            if (Bukkit.getPlayer(uuid) != null) alive.add(uuid);
        }
        solo = data.getBoolean("solo");
        if (alive.size() < (solo ? 1 : 2)) {
            player.sendMessage(plugin.PLUGIN_NAME + "Wait for the match players to rejoin, then /fl load again.");
            alive.clear();
            return;
        }

        String name = data.getString("world");
        world = new WorldCreator(name).createWorld();
        if (world == null) {
            player.sendMessage(plugin.PLUGIN_NAME + "Could not load the match world!");
            alive.clear();
            return;
        }

        spawn = new Location(world, data.getDouble("spawn.x"), data.getDouble("spawn.y"), data.getDouble("spawn.z"));
        yLevel = data.getInt("yLevel");
        graceTicks = data.getInt("graceTicks");
        elapsedTicks = data.getLong("elapsedTicks");
        riseTicks = 0;
        shrinkStarted = data.getBoolean("shrinkStarted");

        world.getWorldBorder().setCenter(spawn);
        world.getWorldBorder().setSize(data.getDouble("border", borderSize));
        if (shrinkStarted) world.getWorldBorder().setSize(finalBorderSize, shrinkDurationSeconds);

        countdown(3, () -> beginMatch(true));
    }

    // ---------------------------------------------------------------- helpers

    /** A spot above the lava at the spawn column, with a small glass platform if there is nothing to stand on. */
    private Location safeSpawn() {
        int x = spawn.getBlockX();
        int z = spawn.getBlockZ();
        int feet = Math.max(world.getHighestBlockYAt(x, z) + 1, yLevel + 1);

        if (!world.getBlockAt(x, feet - 1, z).getType().isSolid()) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    world.getBlockAt(x + dx, feet - 1, z + dz).setType(Material.GLASS, false);
                }
            }
        }
        return new Location(world, x + 0.5, feet, z + 0.5);
    }

    private static void heal(Player player) {
        for (PotionEffect effect : player.getActivePotionEffects()) player.removePotionEffect(effect.getType());
        player.setHealth(player.getMaxHealth());
        player.setFoodLevel(20);
        player.setFireTicks(0);
        player.setFallDistance(0);
    }

    private static void announce(String title, String subtitle) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendTitle(title, subtitle, 10, 70, 20);
        }
    }

    private static void actionBar(Player player, String text) {
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(text));
    }

    private static double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }
}
