/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.territory.CaptureEvent;
import dev.aponder.fadedrun.territories.territory.CaptureListener;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.territory.TerritoryType;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Weekly contracts ({@code contracts.yml}, {@code /contracts}): every Monday the same few goals are drawn for everyone
 * from a pool. Progress is personal; finishing a contract pays its commands once, and finishing all of them pays the
 * weekly bonus. Only online play counts.
 */
public final class Contracts implements Listener, BasicCommand, CaptureListener {

    /** What a contract counts. */
    public enum Type { SELL_MONEY, STATION_JOBS, HARVEST, KILLS, CAPTURES, VAULT_RAIDS, STASHES, PLAYTIME_MINUTES,
        /** Warden arrests (FadedLab searches that seize contraband) and bounty claims. */
        ARRESTS,
        /** Cooling off from a chase of at least heat.escape-min-stars (streets.yml) without being arrested. */
        HEAT_ESCAPES }

    public record Contract(String id, String name, Type type, double goal, List<String> worlds, List<String> commands) {
    }

    public record Settings(boolean enabled, int perWeek, List<Contract> pool, List<String> allDone) {
        public static Settings from(ConfigurationSection c) {
            List<Contract> pool = new ArrayList<>();
            ConfigurationSection p = c.getConfigurationSection("pool");
            if (p != null) {
                for (String id : p.getKeys(false)) {
                    ConfigurationSection x = p.getConfigurationSection(id);
                    if (x == null) continue;
                    Type type;
                    try {
                        type = Type.valueOf(x.getString("type", "").toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        continue;
                    }
                    pool.add(new Contract(id, x.getString("name", id), type, Math.max(1, x.getDouble("goal", 1)),
                            List.copyOf(x.getStringList("worlds")), List.copyOf(x.getStringList("commands"))));
                }
            }
            return new Settings(c.getBoolean("enabled", true) && !pool.isEmpty(), Math.max(1, c.getInt("per-week", 3)),
                    List.copyOf(pool), List.copyOf(c.getStringList("all-done")));
        }
    }

    private static final class Progress {
        final Map<String, Double> values = new ConcurrentHashMap<>();
        final java.util.Set<String> done = ConcurrentHashMap.newKeySet();
        volatile boolean dirty;
        volatile boolean bonusPaid;
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final Map<UUID, Progress> online = new ConcurrentHashMap<>();
    private final Map<String, Long> lastKill = new HashMap<>();
    private volatile long loadedWeek = Long.MIN_VALUE;

    public Contracts(DataStore store, Supplier<Settings> settings, FactionProvider factions, Messages messages, Executor mainThread,
                     Logger logger) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    static long week(LocalDate day) {
        return Math.floorDiv(day.toEpochDay() + 3, 7);
    }

    /** This week's contracts: the same for everyone, drawn from the pool with the week number as the seed. */
    static List<Contract> draw(List<Contract> pool, int count, long week) {
        List<Contract> copy = new ArrayList<>(pool);
        Collections.shuffle(copy, new Random(week * 7919L + 17));
        return List.copyOf(copy.subList(0, Math.min(count, copy.size())));
    }

    public List<Contract> current() {
        Settings s = settings.get();
        return draw(s.pool(), s.perWeek(), week(LocalDate.now()));
    }

    // ------------------------------------------------------------------ storage

    private void load(UUID id) {
        long wk = week(LocalDate.now());
        String t = store.table("contract_progress");
        store.query(c -> {
            Progress p = new Progress();
            try (PreparedStatement ps = c.prepareStatement("SELECT contract, progress, done FROM " + t + " WHERE player = ? AND week = ?")) {
                ps.setString(1, id.toString());
                ps.setLong(2, wk);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        p.values.put(rs.getString(1), rs.getDouble(2));
                        if (rs.getInt(3) != 0) p.done.add(rs.getString(1));
                    }
                }
            }
            return p;
        }).thenAccept(p -> mainThread.execute(() -> {
            p.bonusPaid = p.done.contains("*all*");
            online.put(id, p);
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load contracts for " + id, e);
            return null;
        });
    }

    private void save(UUID id, Progress p) {
        if (!p.dirty) return;
        p.dirty = false;
        long wk = week(LocalDate.now());
        String t = store.table("contract_progress");
        Map<String, Double> values = new HashMap<>(p.values);
        java.util.Set<String> done = new java.util.HashSet<>(p.done);
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE player = ? AND week = ?")) {
                del.setString(1, id.toString());
                del.setLong(2, wk);
                del.executeUpdate();
            }
            java.util.Set<String> keys = new java.util.HashSet<>(values.keySet());
            keys.addAll(done);
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (player, week, contract, progress, done) VALUES (?, ?, ?, ?, ?)")) {
                for (String k : keys) {
                    ins.setString(1, id.toString());
                    ins.setLong(2, wk);
                    ins.setString(3, k);
                    ins.setDouble(4, values.getOrDefault(k, 0D));
                    ins.setInt(5, done.contains(k) ? 1 : 0);
                    ins.addBatch();
                }
                ins.executeBatch();
            }
            return null;
        }).exceptionally(e -> {
            p.dirty = true;
            logger.log(Level.WARNING, "Could not save contracts for " + id, e);
            return null;
        });
    }

    /** Saves progress; starts a fresh week when Monday comes. Call every minute. */
    public void flush() {
        long wk = week(LocalDate.now());
        if (loadedWeek != Long.MIN_VALUE && wk != loadedWeek) {
            online.forEach(this::save);
            online.clear();
            for (Player p : Bukkit.getOnlinePlayers()) load(p.getUniqueId());
            Bukkit.getServer().sendMessage(messages.get("contract.new-week"));
        } else {
            online.forEach(this::save);
        }
        loadedWeek = wk;
    }

    public void loadOnline() {
        loadedWeek = week(LocalDate.now());
        for (Player p : Bukkit.getOnlinePlayers()) load(p.getUniqueId());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        load(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Progress p = online.remove(event.getPlayer().getUniqueId());
        if (p != null) save(event.getPlayer().getUniqueId(), p);
    }

    // ------------------------------------------------------------------ progress

    /** Records progress for an online player; {@code world} may be null for types that ignore worlds. */
    public void record(UUID player, Type type, double amount, String world) {
        Settings s = settings.get();
        Progress p = online.get(player);
        if (!s.enabled() || p == null || !(amount > 0)) return;
        for (Contract c : current()) {
            if (c.type() != type || p.done.contains(c.id())) continue;
            if (!c.worlds().isEmpty() && (world == null || !c.worlds().contains(world))) continue;
            double v = p.values.merge(c.id(), amount, Double::sum);
            p.dirty = true;
            if (v >= c.goal()) {
                p.done.add(c.id());
                mainThread.execute(() -> complete(player, c, p));
            }
        }
    }

    private void complete(UUID id, Contract c, Progress p) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) return;
        Rewards.run(c.commands(), player.getName(), logger);
        messages.send(player, "contract.done", Messages.mini("contract", c.name()));
        player.playSound(player.getLocation(), org.bukkit.Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1f);
        Settings s = settings.get();
        boolean all = current().stream().allMatch(x -> p.done.contains(x.id()));
        if (all && !p.bonusPaid) {
            p.bonusPaid = true;
            p.done.add("*all*");
            p.dirty = true;
            Rewards.run(s.allDone(), player.getName(), logger);
            messages.send(player, "contract.all-done");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        String key = killer.getUniqueId() + ">" + victim.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastKill.get(key);
        if (last != null && now - last < 600_000L) return;
        lastKill.put(key, now);
        if (lastKill.size() > 5000) lastKill.entrySet().removeIf(e -> now - e.getValue() > 600_000L);
        record(killer.getUniqueId(), Type.KILLS, 1, victim.getWorld().getName());
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        if (!(event instanceof CaptureEvent.Completed c)) return;
        Optional<FactionRef> f = factions.byId(c.factionId());
        if (f.isEmpty()) return;
        Type type = territory.type() == TerritoryType.VAULT ? Type.VAULT_RAIDS : Type.CAPTURES;
        for (Player p : factions.onlineMembers(f.get())) record(p.getUniqueId(), type, 1, p.getWorld().getName());
    }

    /** Call every minute. */
    public void tickPlaytime() {
        for (Player p : Bukkit.getOnlinePlayers()) record(p.getUniqueId(), Type.PLAYTIME_MINUTES, 1, p.getWorld().getName());
    }

    // ------------------------------------------------------------------ queries and /contracts

    /** "done/total" for an online player. */
    public String summary(UUID player) {
        Progress p = online.get(player);
        List<Contract> cur = current();
        long d = p == null ? 0 : cur.stream().filter(c -> p.done.contains(c.id())).count();
        return d + "/" + cur.size();
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "contract.disabled");
            return;
        }
        Progress p = sender instanceof Player pl ? online.get(pl.getUniqueId()) : null;
        LocalDate next = LocalDate.now().plusDays(1);
        while (next.getDayOfWeek() != java.time.DayOfWeek.MONDAY) next = next.plusDays(1);
        messages.send(sender, "contract.header", Messages.text("days", java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), next)));
        for (Contract c : current()) {
            double v = p == null ? 0 : p.values.getOrDefault(c.id(), 0D);
            boolean done = p != null && p.done.contains(c.id());
            messages.send(sender, done ? "contract.line-done" : "contract.line", Messages.mini("contract", c.name()),
                    Messages.text("progress", num(Math.min(v, c.goal()))), Messages.text("goal", num(c.goal())));
        }
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, v >= 1000 ? "%,.0f" : (v == Math.rint(v) ? "%.0f" : "%.1f"), v);
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return List.of();
    }

    /** For tests: the contract ids this week. */
    Map<String, Double> snapshot(UUID player) {
        Progress p = online.get(player);
        return p == null ? Map.of() : new LinkedHashMap<>(p.values);
    }
}
