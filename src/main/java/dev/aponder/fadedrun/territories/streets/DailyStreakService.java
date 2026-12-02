/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Daily login streak. The first join of each server day pays that streak day's reward commands. Joining on
 * consecutive days raises the streak; missing a day starts over at day 1. After the last configured day the
 * rewards wrap around. No randomness: it replaces Season 4's daily spin wheel without gambling.
 */
public final class DailyStreakService implements Listener {

    private final DataStore store;
    private final Supplier<StreetsSettings> settings;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final java.util.Map<UUID, Integer> streaks = new java.util.concurrent.ConcurrentHashMap<>();
    /** Address hash -> "day:player" of the account that took today's reward from that connection. */
    private final java.util.Map<String, String> claimedFrom = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile AltWatch alts;

    /** With alt watch on, only one account per connection gets the daily reward each day. */
    public void altWatch(AltWatch alts) {
        this.alts = alts;
    }

    public DailyStreakService(DataStore store, Supplier<StreetsSettings> settings, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    /** The streak after logging in on {@code today}, given the last rewarded day and streak (0 = never). */
    static int nextStreak(long lastDay, int streak, long today) {
        if (lastDay == today) {
            return -1; // already rewarded today
        }
        return lastDay == today - 1 ? streak + 1 : 1;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        StreetsSettings s = settings.get();
        if (!s.dailyEnabled() || s.dailyRewards().isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        long today = LocalDate.now().toEpochDay();
        String table = store.table("daily_streaks");
        store.transaction(c -> {
            long lastDay = Long.MIN_VALUE;
            int streak = 0;
            try (PreparedStatement ps = c.prepareStatement("SELECT last_day, streak FROM " + table + " WHERE player = ?")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        lastDay = rs.getLong(1);
                        streak = rs.getInt(2);
                    }
                }
            }
            int next = nextStreak(lastDay, streak, today);
            if (next < 0) {
                streaks.put(id, streak);
                return -1;
            }
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + table + " WHERE player = ?")) {
                del.setString(1, id.toString());
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + table + " (player, last_day, streak) VALUES (?, ?, ?)")) {
                ins.setString(1, id.toString());
                ins.setLong(2, today);
                ins.setInt(3, next);
                ins.executeUpdate();
            }
            return next;
        }).thenAccept(streak -> {
            if (streak == null || streak < 0) {
                return;
            }
            streaks.put(id, streak);
            mainThread.execute(() -> reward(id, streak));
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not update the daily streak of " + player.getName(), t);
            return null;
        });
    }

    /** The player's current login streak (0 until their first join this session is processed). */
    public int streakOf(UUID player) {
        return streaks.getOrDefault(player, 0);
    }

    private void reward(UUID id, int streak) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) {
            return;
        }
        AltWatch watch = alts;
        String hash = watch == null ? null : watch.hashOf(player);
        if (hash != null) {
            String today = LocalDate.now().toEpochDay() + ":";
            String mine = today + id;
            String first = claimedFrom.putIfAbsent(hash, mine);
            if (first != null && !first.equals(mine)) {
                if (first.startsWith(today)) {
                    messages.send(player, "daily.shared-connection");
                    return;
                }
                claimedFrom.put(hash, mine);
            }
            if (claimedFrom.size() > 10_000) claimedFrom.clear();
        }
        List<List<String>> days = settings.get().dailyRewards();
        int day = (streak - 1) % days.size() + 1;
        for (String raw : days.get(day - 1)) {
            String cmd = raw.replace("%player%", player.getName());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Daily reward command failed: " + cmd, e);
            }
        }
        messages.send(player, "daily.reward", Messages.text("day", day), Messages.text("streak", streak),
                Messages.text("days", days.size()));
    }
}
