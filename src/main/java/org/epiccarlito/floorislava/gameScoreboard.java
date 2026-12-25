package org.epiccarlito.floorislava;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Sidebar with the stopwatch, players alive, lava height and phase. */
public class gameScoreboard {
    private static final String[] LABELS = {"Time: ", "Alive: ", "Lava Y: ", "Phase: "};

    private final Map<UUID, Scoreboard> boards = new HashMap<>();

    public void show(Player player, String time, int alive, int lavaY, String phase) {
        Scoreboard board = boards.computeIfAbsent(player.getUniqueId(), id -> create());
        String[] values = {time, String.valueOf(alive), String.valueOf(lavaY), phase};

        for (int i = 0; i < values.length; i++) {
            // Only the suffix changes, so the sidebar does not flicker
            Objects.requireNonNull(board.getTeam("line" + i)).setSuffix(ChatColor.YELLOW + values[i]);
        }
        if (player.getScoreboard() != board) player.setScoreboard(board);
    }

    public void hide(Player player) {
        if (boards.remove(player.getUniqueId()) != null) {
            player.setScoreboard(Objects.requireNonNull(Bukkit.getScoreboardManager()).getMainScoreboard());
        }
    }

    private Scoreboard create() {
        Scoreboard board = Objects.requireNonNull(Bukkit.getScoreboardManager()).getNewScoreboard();
        Objective objective = board.registerNewObjective("floorislava", Criteria.DUMMY,
                ChatColor.GOLD + "" + ChatColor.BOLD + "FLOOR IS LAVA");
        objective.setDisplaySlot(DisplaySlot.SIDEBAR);

        for (int i = 0; i < LABELS.length; i++) {
            String entry = ChatColor.WHITE + LABELS[i];
            Team team = board.registerNewTeam("line" + i);
            team.addEntry(entry);
            objective.getScore(entry).setScore(LABELS.length - i);
        }
        return board;
    }
}
