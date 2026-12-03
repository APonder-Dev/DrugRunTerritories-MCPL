/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.territory.CaptureEvent;
import dev.aponder.fadedrun.territories.territory.CaptureListener;
import dev.aponder.fadedrun.territories.territory.Region;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

/**
 * Season recap ({@code /recap}): what each player did this season (money from dealers, Warden arrests, the most
 * Heat stars they reached, territory captures, player kills and lab jobs) with their place on the server for each,
 * and their faction's place. When the season ends ({@code /family season end confirm}) the totals are kept as last
 * season's recap ({@code /recap last}), the top three of each go on a Hall of Fame hologram, and the counts start over.
 */
public final class SeasonRecap implements Listener, BasicCommand, CaptureListener {

    /** What the recap counts. {@link #max} stats keep the highest value instead of adding up. */
    public enum Stat {
        EARNED("earned", false), ARRESTS("arrests", false), PEAK_HEAT("peak_heat", true), CAPTURES("captures", false),
        KILLS("kills", false), LAB_JOBS("lab_jobs", false);

        final String key;
        final boolean max;

        Stat(String key, boolean max) {
            this.key = key;
            this.max = max;
        }

        static Stat byKey(String key) {
            for (Stat s : values()) if (s.key.equals(key)) return s;
            return null;
        }
    }

    /** Settings from streets.yml {@code recap}. Hall of Fame world empty = no hologram. */
    public record Settings(boolean enabled, String hallWorld, double hallX, double hallY, double hallZ) {
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final ToIntFunction<String> factionRank;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final File dataFolder;
    private final Map<UUID, Map<Stat, Double>> values = new ConcurrentHashMap<>();
    private final Set<UUID> dirty = ConcurrentHashMap.newKeySet();
    private volatile boolean loaded;

    /** @param factionRank a faction's place on the server (1 = first), 0 when unranked */
    public SeasonRecap(DataStore store, Supplier<Settings> settings, FactionProvider factions, ToIntFunction<String> factionRank,
                       Supplier<EconomyGateway> economy, Messages messages, Executor mainThread, Logger logger, File dataFolder) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.factionRank = factionRank;
        this.economy = economy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        this.dataFolder = dataFolder;
    }

    // ------------------------------------------------------------------ counting

    public void add(UUID player, Stat stat, double amount) {
        if (player == null || amount <= 0 || !settings.get().enabled()) return;
        Map<Stat, Double> m = values.computeIfAbsent(player, k -> new EnumMap<>(Stat.class));
        synchronized (m) {
            if (stat.max) {
                if (m.getOrDefault(stat, 0D) >= amount) return;
                m.put(stat, amount);
            } else {
                m.merge(stat, amount, Double::sum);
            }
        }
        dirty.add(player);
    }

    double value(UUID player, Stat stat) {
        Map<Stat, Double> m = values.get(player);
        if (m == null) return 0;
        synchronized (m) {
            return m.getOrDefault(stat, 0D);
        }
    }

    /** 1 + how many players have more; 0 when the player has none of it. */
    int rank(UUID player, Stat stat) {
        double mine = value(player, stat);
        if (mine <= 0) return 0;
        int above = 0;
        for (UUID other : values.keySet()) if (value(other, stat) > mine) above++;
        return above + 1;
    }

    /** The top {@code n} players for a stat, best first. */
    List<Map.Entry<UUID, Double>> top(Stat stat, int n) {
        List<Map.Entry<UUID, Double>> all = new ArrayList<>();
        for (UUID id : values.keySet()) {
            double v = value(id, stat);
            if (v > 0) all.add(Map.entry(id, v));
        }
        all.sort(Map.Entry.<UUID, Double>comparingByValue().reversed());
        return all.size() > n ? all.subList(0, n) : all;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKill(PlayerDeathEvent event) {
        Player killer = event.getEntity().getKiller();
        if (killer != null && !killer.equals(event.getEntity())) add(killer.getUniqueId(), Stat.KILLS, 1);
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        if (!(event instanceof CaptureEvent.Completed c)) return;
        Optional<FactionRef> faction = factions.byId(c.factionId());
        if (faction.isEmpty()) return;
        Region region = territory.region();
        for (Player p : factions.onlineMembers(faction.get())) {
            Location l = p.getLocation();
            if (region != null && !region.contains(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ())) continue;
            add(p.getUniqueId(), Stat.CAPTURES, 1);
        }
    }

    // ------------------------------------------------------------------ storage

    public void load() {
        String t = store.table("season_stats");
        store.query(c -> {
            Map<UUID, Map<Stat, Double>> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT player, stat, amount FROM " + t);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Stat s = Stat.byKey(rs.getString(2));
                    if (s == null) continue;
                    rows.computeIfAbsent(UUID.fromString(rs.getString(1)), k -> new EnumMap<>(Stat.class)).put(s, rs.getDouble(3));
                }
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> {
            // anything counted before the load finished is added on top
            for (Map.Entry<UUID, Map<Stat, Double>> e : rows.entrySet()) {
                for (Map.Entry<Stat, Double> v : e.getValue().entrySet()) {
                    Map<Stat, Double> m = values.computeIfAbsent(e.getKey(), k -> new EnumMap<>(Stat.class));
                    synchronized (m) {
                        if (v.getKey().max) m.merge(v.getKey(), v.getValue(), Math::max);
                        else m.merge(v.getKey(), v.getValue(), Double::sum);
                    }
                }
            }
            loaded = true;
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load season recap stats; counting goes on but is not saved until a reload", e);
            return null;
        });
    }

    /** Writes changed players. Runs every minute and on shutdown. */
    public void flush() {
        if (!loaded || dirty.isEmpty()) return;
        Map<UUID, Map<Stat, Double>> snapshot = new HashMap<>();
        for (UUID id : new ArrayList<>(dirty)) {
            dirty.remove(id);
            Map<Stat, Double> m = values.get(id);
            if (m == null) continue;
            synchronized (m) {
                snapshot.put(id, new EnumMap<>(m));
            }
        }
        String t = store.table("season_stats");
        store.transaction(c -> {
            for (Map.Entry<UUID, Map<Stat, Double>> e : snapshot.entrySet()) {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE player = ?")) {
                    del.setString(1, e.getKey().toString());
                    del.executeUpdate();
                }
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (player, stat, amount) VALUES (?, ?, ?)")) {
                    for (Map.Entry<Stat, Double> v : e.getValue().entrySet()) {
                        ins.setString(1, e.getKey().toString());
                        ins.setString(2, v.getKey().key);
                        ins.setDouble(3, v.getValue());
                        ins.addBatch();
                    }
                    ins.executeBatch();
                }
            }
            return null;
        }).exceptionally(e -> {
            dirty.addAll(snapshot.keySet());
            logger.log(Level.WARNING, "Could not save season recap stats; retrying next minute", e);
            return null;
        });
    }

    // ------------------------------------------------------------------ season end

    /**
     * The season is over: keeps everyone's totals as this season's recap, builds the Hall of Fame hologram, tells the
     * server and starts the counts over. Called by Family Wars' season end.
     */
    public void endSeason(String season) {
        if (!settings.get().enabled()) return;
        Map<UUID, Map<Stat, Double>> all = new HashMap<>();
        for (Map.Entry<UUID, Map<Stat, Double>> e : values.entrySet()) {
            synchronized (e.getValue()) {
                all.put(e.getKey(), new EnumMap<>(e.getValue()));
            }
        }
        writeHallOfFame(season);
        values.clear();
        dirty.clear();
        String stats = store.table("season_stats");
        String recaps = store.table("season_recaps");
        long now = System.currentTimeMillis();
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + recaps + " WHERE season = ?")) {
                del.setString(1, season);
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + recaps
                    + " (season, player, stat, amount, ended_at) VALUES (?, ?, ?, ?, ?)")) {
                for (Map.Entry<UUID, Map<Stat, Double>> e : all.entrySet()) {
                    for (Map.Entry<Stat, Double> v : e.getValue().entrySet()) {
                        ins.setString(1, season);
                        ins.setString(2, e.getKey().toString());
                        ins.setString(3, v.getKey().key);
                        ins.setDouble(4, v.getValue());
                        ins.setLong(5, now);
                        ins.addBatch();
                    }
                }
                ins.executeBatch();
            }
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + stats)) {
                del.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.SEVERE, "Could not save the " + season + " recap", e);
            return null;
        });
        Bukkit.getServer().sendMessage(messages.get("recap.season-over", Messages.text("season", season)));
    }

    private String name(UUID id) {
        OfflinePlayer p = Bukkit.getOfflinePlayer(id);
        return p.getName() == null ? id.toString().substring(0, 8) : p.getName();
    }

    private void writeHallOfFame(String season) {
        Settings s = settings.get();
        if (s.hallWorld() == null || s.hallWorld().isBlank()) return;
        File dir = new File(dataFolder.getParentFile(), "DecentHolograms/holograms");
        if (!dir.isDirectory()) return;
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "location: %s:%.2f:%.2f:%.2f%n", s.hallWorld(), s.hallX(), s.hallY(), s.hallZ()));
        b.append("enabled: true\ndisplay-range: 48\nupdate-range: 48\nupdate-interval: 20\nfacing: 0.0\ndown-origin: false\npages:\n- lines:\n");
        java.util.function.Consumer<String> line = x -> b.append("  - content: '").append(x.replace("'", "''")).append("'\n    height: 0.3\n");
        line.accept("&6&l" + season.toUpperCase(Locale.ROOT) + " HALL OF FAME");
        String[][] boards = {{"EARNED", "&aTop Earners"}, {"ARRESTS", "&9Top Wardens"}, {"PEAK_HEAT", "&cMost Wanted"},
                {"CAPTURES", "&eTurf Takers"}};
        EconomyGateway eco = economy.get();
        for (String[] board : boards) {
            Stat stat = Stat.valueOf(board[0]);
            List<Map.Entry<UUID, Double>> top = top(stat, 3);
            if (top.isEmpty()) continue;
            line.accept(board[1]);
            for (int i = 0; i < top.size(); i++) {
                line.accept("&7" + (i + 1) + ". &f" + name(top.get(i).getKey()) + " &8- &7" + shown(stat, top.get(i).getValue(), eco));
            }
        }
        b.append("  actions: {}\n");
        try {
            Files.writeString(new File(dir, "season_hall_of_fame.yml").toPath(), b.toString());
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "dh reload");
        } catch (IOException | RuntimeException e) {
            logger.log(Level.WARNING, "Could not build the Hall of Fame hologram", e);
        }
    }

    private static String shown(Stat stat, double v, EconomyGateway eco) {
        if (stat == Stat.EARNED) return eco != null && eco.available() ? eco.format(v) : String.format(Locale.ROOT, "%,.0f", v);
        if (stat == Stat.PEAK_HEAT) return "★".repeat((int) Math.max(1, Math.min(10, v)));
        return String.format(Locale.ROOT, "%,.0f", v);
    }

    // ------------------------------------------------------------------ /recap

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (!settings.get().enabled()) {
            messages.send(sender, "recap.disabled");
            return;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("last")) {
            UUID id = args.length >= 2 ? lookup(sender, args[1]) : sender instanceof Player p ? p.getUniqueId() : null;
            if (id == null) {
                if (args.length < 2) messages.send(sender, "recap.players-only");
                return;
            }
            last(sender, id, args.length >= 2 ? args[1] : sender.getName());
            return;
        }
        UUID id;
        String who;
        if (args.length >= 1) {
            id = lookup(sender, args[0]);
            if (id == null) return;
            who = args[0];
        } else if (sender instanceof Player p) {
            id = p.getUniqueId();
            who = p.getName();
        } else {
            messages.send(sender, "recap.players-only");
            return;
        }
        show(sender, id, who);
    }

    private UUID lookup(CommandSender sender, String name) {
        @SuppressWarnings("deprecation")
        OfflinePlayer p = Bukkit.getOfflinePlayerIfCached(name);
        if (p == null) {
            messages.send(sender, "recap.unknown", Messages.text("player", name));
            return null;
        }
        return p.getUniqueId();
    }

    private void show(CommandSender sender, UUID id, String who) {
        EconomyGateway eco = economy.get();
        messages.send(sender, "recap.header", Messages.text("player", who));
        for (Stat s : Stat.values()) {
            double v = value(id, s);
            int r = rank(id, s);
            messages.send(sender, "recap." + s.key, Messages.text("value", shown(s, v, eco)),
                    Messages.text("rank", r == 0 ? "-" : "#" + r));
        }
        Optional<FactionRef> f = Optional.empty();
        try {
            f = factions.available() ? factions.factionOf(id) : Optional.empty();
        } catch (RuntimeException ignored) {
            // the faction plugin can't answer: leave the faction line out
        }
        if (f.isPresent() && f.get().normal()) {
            int fr = factionRank.applyAsInt(f.get().id());
            messages.send(sender, "recap.faction", Messages.text("faction", f.get().name()), Messages.text("rank", fr <= 0 ? "-" : "#" + fr));
        }
    }

    private void last(CommandSender sender, UUID id, String who) {
        String t = store.table("season_recaps");
        store.query(c -> {
            String season = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT season FROM " + t + " ORDER BY ended_at DESC LIMIT 1");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) season = rs.getString(1);
            }
            Map<Stat, Double> mine = new EnumMap<>(Stat.class);
            Map<Stat, Integer> ranks = new EnumMap<>(Stat.class);
            if (season != null) {
                try (PreparedStatement ps = c.prepareStatement("SELECT stat, amount FROM " + t + " WHERE season = ? AND player = ?")) {
                    ps.setString(1, season);
                    ps.setString(2, id.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Stat s = Stat.byKey(rs.getString(1));
                            if (s != null) mine.put(s, rs.getDouble(2));
                        }
                    }
                }
                for (Map.Entry<Stat, Double> e : mine.entrySet()) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + t
                            + " WHERE season = ? AND stat = ? AND amount > ?")) {
                        ps.setString(1, season);
                        ps.setString(2, e.getKey().key);
                        ps.setDouble(3, e.getValue());
                        try (ResultSet rs = ps.executeQuery()) {
                            ranks.put(e.getKey(), rs.next() ? rs.getInt(1) + 1 : 0);
                        }
                    }
                }
            }
            return new Object[] {season, mine, ranks};
        }).thenAccept(r -> mainThread.execute(() -> {
            String season = (String) r[0];
            if (season == null) {
                messages.send(sender, "recap.no-last");
                return;
            }
            @SuppressWarnings("unchecked") Map<Stat, Double> mine = (Map<Stat, Double>) r[1];
            @SuppressWarnings("unchecked") Map<Stat, Integer> ranks = (Map<Stat, Integer>) r[2];
            EconomyGateway eco = economy.get();
            messages.send(sender, "recap.header-last", Messages.text("player", who), Messages.text("season", season));
            for (Stat s : Stat.values()) {
                double v = mine.getOrDefault(s, 0D);
                int rank = v > 0 ? ranks.getOrDefault(s, 0) : 0;
                messages.send(sender, "recap." + s.key, Messages.text("value", shown(s, v, eco)),
                        Messages.text("rank", rank == 0 ? "-" : "#" + rank));
            }
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not read last season's recap", e);
            return null;
        });
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            List<String> out = new ArrayList<>(List.of("last"));
            Set<String> names = new HashSet<>();
            Bukkit.getOnlinePlayers().forEach(p -> names.add(p.getName()));
            out.addAll(names);
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("last")) return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return List.of();
    }
}
