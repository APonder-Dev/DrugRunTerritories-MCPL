/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Lifetime milestones ({@code milestones.yml}, {@code /milestones}): reaching a value pays commands once, usually a
 * chat tag. Sources: {@code playtime-hours}, {@code statistic:<BUKKIT_STATISTIC>} (untyped statistics such as
 * PLAYER_KILLS) and {@code placeholder:<papi_placeholder>} (any numeric PlaceholderAPI value, for example
 * {@code fadedlab_stat_harvested}).
 */
public final class Milestones implements Listener, BasicCommand {

    public record Milestone(String id, String name, String source, double value, List<String> commands) {
    }

    public record Settings(boolean enabled, List<Milestone> milestones) {
        public static Settings from(ConfigurationSection c) {
            List<Milestone> list = new ArrayList<>();
            ConfigurationSection m = c.getConfigurationSection("milestones");
            if (m != null) {
                for (String id : m.getKeys(false)) {
                    ConfigurationSection x = m.getConfigurationSection(id);
                    if (x == null) continue;
                    list.add(new Milestone(id, x.getString("name", id), x.getString("source", ""), x.getDouble("value", 1),
                            List.copyOf(x.getStringList("commands"))));
                }
            }
            return new Settings(c.getBoolean("enabled", true) && !list.isEmpty(), List.copyOf(list));
        }
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final boolean papi;
    private final Map<UUID, Set<String>> done = new ConcurrentHashMap<>();

    public Milestones(DataStore store, Supplier<Settings> settings, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        this.papi = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
    }

    /** Current value of a source for an online player (NaN when unknown). */
    double value(Player p, String source) {
        if (source.equalsIgnoreCase("playtime-hours")) {
            return p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 72000D;
        }
        if (source.regionMatches(true, 0, "statistic:", 0, 10)) {
            try {
                return p.getStatistic(Statistic.valueOf(source.substring(10).toUpperCase(Locale.ROOT)));
            } catch (RuntimeException e) {
                return Double.NaN;
            }
        }
        if (source.regionMatches(true, 0, "placeholder:", 0, 12) && papi) {
            return parse(me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p, "%" + source.substring(12) + "%"));
        }
        return Double.NaN;
    }

    static double parse(String s) {
        if (s == null) return Double.NaN;
        String clean = s.replaceAll("[^0-9.\\-]", "");
        if (clean.isEmpty() || clean.equals("-") || clean.equals(".")) return Double.NaN;
        try {
            return Double.parseDouble(clean);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private void load(UUID id) {
        String t = store.table("milestones_done");
        store.query(c -> {
            Set<String> rows = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT milestone FROM " + t + " WHERE player = ?")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.add(rs.getString(1));
                }
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> {
            Set<String> set = ConcurrentHashMap.newKeySet();
            set.addAll(rows);
            done.put(id, set);
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load milestones for " + id, e);
            return null;
        });
    }

    public void loadOnline() {
        for (Player p : Bukkit.getOnlinePlayers()) load(p.getUniqueId());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        done.remove(event.getPlayer().getUniqueId());
    }

    /** Checks every online player. Call about once a minute on the main thread. */
    public void check() {
        Settings s = settings.get();
        if (!s.enabled()) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Set<String> mine = done.get(p.getUniqueId());
            if (mine == null) continue;
            for (Milestone m : s.milestones()) {
                if (mine.contains(m.id())) continue;
                double v = value(p, m.source());
                if (!Double.isNaN(v) && v >= m.value()) reach(p, m, mine);
            }
        }
    }

    private void reach(Player p, Milestone m, Set<String> mine) {
        if (!mine.add(m.id())) return;
        String t = store.table("milestones_done");
        UUID id = p.getUniqueId();
        store.transaction(c -> {
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (player, milestone, done_at) VALUES (?, ?, ?)")) {
                ins.setString(1, id.toString());
                ins.setString(2, m.id());
                ins.setLong(3, System.currentTimeMillis());
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not save milestone " + m.id() + " for " + p.getName(), e);
            return null;
        });
        Rewards.run(m.commands(), p.getName(), logger);
        messages.send(p, "milestone.reached", Messages.mini("milestone", m.name()));
        p.playSound(p.getLocation(), org.bukkit.Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.3f);
    }

    public int doneCount(UUID player) {
        Set<String> s = done.get(player);
        return s == null ? 0 : s.size();
    }

    public int total() {
        return settings.get().milestones().size();
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "milestone.disabled");
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "milestone.players-only");
            return;
        }
        Set<String> mine = done.getOrDefault(p.getUniqueId(), Set.of());
        messages.send(p, "milestone.header", Messages.text("done", mine.size()), Messages.text("total", s.milestones().size()));
        for (Milestone m : s.milestones()) {
            if (mine.contains(m.id())) {
                messages.send(p, "milestone.line-done", Messages.mini("milestone", m.name()));
            } else {
                double v = value(p, m.source());
                messages.send(p, "milestone.line", Messages.mini("milestone", m.name()),
                        Messages.text("progress", Double.isNaN(v) ? "?" : String.format(Locale.ROOT, "%,.0f", Math.floor(v))),
                        Messages.text("goal", String.format(Locale.ROOT, "%,.0f", m.value())));
            }
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return List.of();
    }
}
