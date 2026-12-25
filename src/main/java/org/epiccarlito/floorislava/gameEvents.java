package org.epiccarlito.floorislava;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

public class gameEvents implements Listener {
    private final FloorIsLava plugin;
    private final gameLogic game;

    public gameEvents(FloorIsLava plugin) {
        this.plugin = plugin;
        game = plugin.gameLogic;
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        // Deaths during grace are respawned, not eliminated
        if (game.getPhase() == gameLogic.Phase.RISING) game.eliminate(event.getEntity());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        gameLogic.Phase phase = game.getPhase();

        if (phase == gameLogic.Phase.GRACE || phase == gameLogic.Phase.RISING || phase == gameLogic.Phase.ENDING) {
            event.setRespawnLocation(game.getSpawn());
            if (!game.isAlive(player)) {
                Bukkit.getScheduler().runTask(plugin, () -> player.setGameMode(GameMode.SPECTATOR));
            }
        } else if (game.isGameWorld(player.getWorld()) && game.getLobby() != null) {
            event.setRespawnLocation(game.getLobby().getSpawnLocation());
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        gameLogic.Phase phase = game.getPhase();

        if (phase == gameLogic.Phase.GRACE || phase == gameLogic.Phase.RISING || phase == gameLogic.Phase.ENDING) {
            game.addViewer(player);
            game.markInMatch(player);
            if (!game.isAlive(player)) {
                player.setGameMode(GameMode.SPECTATOR);
                player.teleport(game.getSpawn());
            } else if (!player.getWorld().equals(game.getSpawn().getWorld())) {
                player.teleport(game.getSpawn());
            }
        } else if (phase == gameLogic.Phase.IDLE && (game.isGameWorld(player.getWorld())
                || game.wasInMatch(player) && !plugin.saveFile.exists())) {
            // Missed the end of a match. A saved match is left alone so it can be resumed
            game.sendToLobby(player);
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (game.getPhase() == gameLogic.Phase.RISING) game.eliminate(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Firework firework && firework.hasMetadata("winnerFirework")) {
            event.setCancelled(true);
            return;
        }
        if (!(event.getEntity() instanceof Player victim) || !game.isGameWorld(victim.getWorld())) return;
        if (game.getPhase() == gameLogic.Phase.RISING) return;

        boolean fromPlayer = event.getDamager() instanceof Player
                || event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player
                || event.getDamager() instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player
                || event.getDamager() instanceof TNTPrimed tnt && tnt.getSource() instanceof Player;
        if (fromPlayer) event.setCancelled(true);
    }

    // Nobody can die while the winner is celebrating
    @EventHandler(ignoreCancelled = true)
    public void onAnyDamage(EntityDamageEvent event) {
        if (game.getPhase() == gameLogic.Phase.ENDING && event.getEntity() instanceof Player player
                && game.isGameWorld(player.getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPortal(PlayerPortalEvent event) {
        if (game.isGameWorld(event.getFrom().getWorld())) event.setCancelled(true);
    }
}
