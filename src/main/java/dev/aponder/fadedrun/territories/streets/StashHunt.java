/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Hidden stashes ({@code stashes.yml}): fixed points across the maps. Walking up to one claims it once per player.
 * A faint sparkle shows only to players close by who haven't found it yet. Each find pays {@code per-find} commands,
 * every {@code milestone-every} finds pays {@code milestone} commands, and finding all of them pays {@code complete}.
 */
public final class StashHunt implements Listener, BasicCommand {

    /** One stash point. */
    public record Stash(String id, String area, String world, double x, double y, double z) {
    }

    /** Settings from stashes.yml. */
    public record Settings(boolean enabled, double radius, double hintRadius, int milestoneEvery, List<String> perFind,
                           List<String> milestone, List<String> complete, Map<String, Stash> stashes) {

        public static Settings from(ConfigurationSection c) {
            Map<String, Stash> map = new LinkedHashMap<>();
            ConfigurationSection s = c.getConfigurationSection("stashes");
            if (s != null) {
                for (String id : s.getKeys(false)) {
                    ConfigurationSection p = s.getConfigurationSection(id);
                    if (p == null) continue;
                    map.put(id, new Stash(id, p.getString("area", "?"), p.getString("world", "world"), p.getDouble("x"),
                            p.getDouble("y"), p.getDouble("z")));
                }
            }
            return new Settings(c.getBoolean("enabled", true) && !map.isEmpty(), Math.max(1, c.getDouble("radius", 2)),
                    Math.max(0, c.getDouble("hint-radius", 6)), Math.max(1, c.getInt("milestone-every", 10)),
                    c.getStringList("rewards.per-find"), c.getStringList("rewards.milestone"), c.getStringList("rewards.complete"),
                    java.util.Collections.unmodifiableMap(map));
        }
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final Map<UUID, Set<String>> found = new ConcurrentHashMap<>();
    /** Called with the finder on every new find (weekly contracts). */
    private volatile java.util.function.Consumer<UUID> onFind = id -> { };

    public void onFind(java.util.function.Consumer<UUID> listener) {
        onFind = listener == null ? id -> { } : listener;
    }

    public StashHunt(DataStore store, Supplier<Settings> settings, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    public int foundBy(UUID player) {
        Set<String> s = found.get(player);
        return s == null ? 0 : s.size();
    }

    public int total() {
        return settings.get().stashes().size();
    }

    private void load(UUID id) {
        String t = store.table("stash_finds");
        store.query(c -> {
            Set<String> rows = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT stash FROM " + t + " WHERE player = ?")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.add(rs.getString(1));
                }
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> {
            Set<String> set = ConcurrentHashMap.newKeySet();
            set.addAll(rows);
            found.put(id, set);
        }))
                .exceptionally(e -> {
                    logger.log(Level.WARNING, "Could not load stash finds for " + id, e);
                    return null;
                });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        found.remove(event.getPlayer().getUniqueId());
    }

    /** Loads everyone online (after a reload). */
    public void loadOnline() {
        for (Player p : Bukkit.getOnlinePlayers()) load(p.getUniqueId());
    }

    /** Call every second: claims stashes players stand at and shows hints. */
    public void tick() {
        Settings s = settings.get();
        if (!s.enabled()) return;
        double r2 = s.radius() * s.radius();
        double h2 = s.hintRadius() * s.hintRadius();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Set<String> mine = found.get(p.getUniqueId());
            if (mine == null) continue;
            Location l = p.getLocation();
            String world = l.getWorld().getName();
            for (Stash st : s.stashes().values()) {
                if (!st.world().equals(world) || mine.contains(st.id())) continue;
                double dx = l.getX() - st.x(), dy = l.getY() - st.y(), dz = l.getZ() - st.z();
                double d2 = dx * dx + dy * dy + dz * dz;
                if (d2 <= r2) {
                    claim(p, st, mine, s);
                } else if (d2 <= h2) {
                    p.spawnParticle(Particle.END_ROD, st.x(), st.y() + 0.6, st.z(), 2, 0.15, 0.2, 0.15, 0.0);
                }
            }
        }
    }

    private void claim(Player p, Stash st, Set<String> mine, Settings s) {
        if (!mine.add(st.id())) return;
        int n = mine.size(), total = s.stashes().size();
        String t = store.table("stash_finds");
        UUID id = p.getUniqueId();
        store.transaction(c -> {
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (player, stash, found_at) VALUES (?, ?, ?)")) {
                ins.setString(1, id.toString());
                ins.setString(2, st.id());
                ins.setLong(3, System.currentTimeMillis());
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not save stash " + st.id() + " for " + p.getName(), e);
            return null;
        });
        run(s.perFind(), p);
        onFind.accept(id);
        messages.send(p, "stash.found", Messages.text("area", st.area()), Messages.text("found", n), Messages.text("total", total));
        p.playSound(p.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.4f);
        if (n == total) {
            run(s.complete(), p);
            Bukkit.getServer().sendMessage(messages.get("stash.complete", Messages.text("player", p.getName()), Messages.text("total", total)));
        } else if (n % s.milestoneEvery() == 0) {
            run(s.milestone(), p);
            messages.send(p, "stash.milestone", Messages.text("found", n));
        }
    }

    private void run(List<String> commands, Player p) {
        for (String raw : commands) {
            String cmd = raw.replace("%player%", p.getName());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Stash reward command failed: " + cmd, e);
            }
        }
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "stash.disabled");
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "stash.status", Messages.text("found", 0), Messages.text("total", s.stashes().size()));
            return;
        }
        Set<String> mine = found.getOrDefault(p.getUniqueId(), Set.of());
        messages.send(p, "stash.status", Messages.text("found", mine.size()), Messages.text("total", s.stashes().size()));
        Map<String, int[]> areas = new LinkedHashMap<>();
        for (Stash st : s.stashes().values()) {
            int[] c = areas.computeIfAbsent(st.area(), k -> new int[2]);
            c[1]++;
            if (mine.contains(st.id())) c[0]++;
        }
        areas.forEach((area, c) -> messages.send(p, "stash.area", Messages.text("area", area), Messages.text("found", c[0]),
                Messages.text("total", c[1])));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return List.of();
    }
}
