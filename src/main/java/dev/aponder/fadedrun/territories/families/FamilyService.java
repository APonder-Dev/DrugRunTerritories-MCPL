/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.families;

import dev.aponder.fadedrun.territories.api.KillDecision;
import dev.aponder.fadedrun.territories.api.LootKeyFactionPolicy;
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
import java.util.Comparator;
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
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Family Wars: every player joins one of the story families for the season. Dealing, station work, territory captures,
 * defenses, vault raids and kills on rival families score points for the family. Each week (Monday to Sunday) the top
 * family's active members are rewarded; season standings are the sum of every week.
 *
 * <p>State lives in memory and is written to the database in the background ({@link #flush()} every minute).
 * Weekly rewards are queued per player and paid on their next join if they are offline.</p>
 */
public final class FamilyService implements Listener, BasicCommand, CaptureListener {

    /** A player's membership. Points are what they earned for their current family. */
    static final class Member {
        String family;
        long joinedAt;
        double week;
        double season;
        String pending; // "winner" / "runner" reward waiting for their next join

        Member(String family, long joinedAt, double week, double season, String pending) {
            this.family = family;
            this.joinedAt = joinedAt;
            this.week = week;
            this.season = season;
            this.pending = pending;
        }
    }

    private final DataStore store;
    private final Supplier<FamilySettings> settings;
    private final FactionProvider factions;
    private final LootKeyFactionPolicy policy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;

    private final Map<UUID, Member> members = new ConcurrentHashMap<>();
    private final Map<String, Double> weekPoints = new ConcurrentHashMap<>();
    private final Map<String, Double> seasonPoints = new ConcurrentHashMap<>();
    private final Set<UUID> dirty = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastKill = new ConcurrentHashMap<>();
    private volatile long week = weekOf(LocalDate.now());
    private volatile boolean loaded;
    private volatile java.util.function.ToDoubleFunction<UUID> balances = id -> 0;
    private volatile Map<String, Double> netWorth = Map.of();

    private volatile java.util.function.ToDoubleFunction<org.bukkit.Location> killMultiplier = l -> 1.0;

    /** A multiplier for rival-kill points by where the kill happened (event worlds score double). */
    public void setKillMultiplier(java.util.function.ToDoubleFunction<org.bukkit.Location> multiplier) {
        this.killMultiplier = multiplier == null ? l -> 1.0 : multiplier;
    }

    /** Where member balances come from (for family net worth). */
    public void setBalances(java.util.function.ToDoubleFunction<UUID> lookup) {
        this.balances = lookup;
    }

    /** Recomputes each family's net worth: the sum of its members' balances. Call every few minutes. */
    public void refreshNetWorth() {
        Map<String, Double> out = new HashMap<>();
        for (Map.Entry<UUID, Member> e : members.entrySet()) {
            out.merge(e.getValue().family, balances.applyAsDouble(e.getKey()), Double::sum);
        }
        netWorth = out;
    }

    /** Families by net worth, highest first. */
    public List<Map.Entry<String, Double>> netWorthRanking() {
        return ranking(netWorth);
    }

    /** Families by season points, highest first. */
    public List<Map.Entry<String, Double>> seasonRanking() {
        return ranking(seasonPoints);
    }

    public FamilyService(DataStore store, Supplier<FamilySettings> settings, FactionProvider factions, LootKeyFactionPolicy policy,
                         Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.policy = policy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    /** Monday-based week number. */
    static long weekOf(LocalDate date) {
        return Math.floorDiv(date.toEpochDay() + 3, 7);
    }

    // ------------------------------------------------------------------ storage

    /** Loads members and points; settles any week that ended while the server was down. */
    public void load() {
        String m = store.table("family_members");
        String p = store.table("family_points");
        String meta = store.table("family_meta");
        store.query(c -> {
            Map<UUID, Member> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT player, family, joined_at, week_points, season_points, pending FROM " + m);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.put(UUID.fromString(rs.getString(1)), new Member(rs.getString(2), rs.getLong(3), rs.getDouble(4),
                            rs.getDouble(5), rs.getString(6)));
                }
            }
            Map<String, Map<Long, Double>> points = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT family, week, points FROM " + p); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    points.computeIfAbsent(rs.getString(1), k -> new HashMap<>()).put(rs.getLong(2), rs.getDouble(3));
                }
            }
            long storedWeek = -1;
            try (PreparedStatement ps = c.prepareStatement("SELECT meta_value FROM " + meta + " WHERE meta_key = 'week'");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) storedWeek = Long.parseLong(rs.getString(1));
            }
            return new Object[] {rows, points, storedWeek};
        }).thenAccept(result -> mainThread.execute(() -> {
            @SuppressWarnings("unchecked")
            Map<UUID, Member> rows = (Map<UUID, Member>) result[0];
            @SuppressWarnings("unchecked")
            Map<String, Map<Long, Double>> points = (Map<String, Map<Long, Double>>) result[1];
            long storedWeek = (Long) result[2];
            members.putAll(rows);
            long now = weekOf(LocalDate.now());
            long current = storedWeek < 0 ? now : storedWeek;
            points.forEach((fam, weeks) -> {
                weekPoints.put(fam, weeks.getOrDefault(current, 0D));
                seasonPoints.put(fam, weeks.values().stream().mapToDouble(Double::doubleValue).sum());
            });
            week = current;
            loaded = true;
            if (current != now) settle(now);
            saveWeek();
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not load Family Wars data", t);
            return null;
        });
    }

    /** Writes changed members and this week's family points. Call every minute and on shutdown. */
    public void flush() {
        if (!loaded) return;
        List<UUID> changed = new ArrayList<>(dirty);
        dirty.removeAll(changed);
        Map<UUID, Member> snapshot = new HashMap<>();
        for (UUID id : changed) {
            Member mem = members.get(id);
            snapshot.put(id, mem == null ? null : new Member(mem.family, mem.joinedAt, mem.week, mem.season, mem.pending));
        }
        Map<String, Double> famWeek = new HashMap<>(weekPoints);
        long w = week;
        String m = store.table("family_members");
        String p = store.table("family_points");
        store.transaction(c -> {
            for (Map.Entry<UUID, Member> e : snapshot.entrySet()) {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM " + m + " WHERE player = ?")) {
                    del.setString(1, e.getKey().toString());
                    del.executeUpdate();
                }
                Member mem = e.getValue();
                if (mem == null) continue;
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + m
                        + " (player, family, joined_at, week_points, season_points, pending) VALUES (?, ?, ?, ?, ?, ?)")) {
                    ins.setString(1, e.getKey().toString());
                    ins.setString(2, mem.family);
                    ins.setLong(3, mem.joinedAt);
                    ins.setDouble(4, mem.week);
                    ins.setDouble(5, mem.season);
                    ins.setString(6, mem.pending);
                    ins.executeUpdate();
                }
            }
            for (Map.Entry<String, Double> e : famWeek.entrySet()) {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM " + p + " WHERE family = ? AND week = ?")) {
                    del.setString(1, e.getKey());
                    del.setLong(2, w);
                    del.executeUpdate();
                }
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + p + " (family, week, points) VALUES (?, ?, ?)")) {
                    ins.setString(1, e.getKey());
                    ins.setLong(2, w);
                    ins.setDouble(3, e.getValue());
                    ins.executeUpdate();
                }
            }
            return null;
        }).exceptionally(t -> {
            dirty.addAll(changed);
            logger.log(Level.WARNING, "Could not save Family Wars data", t);
            return null;
        });
    }

    private void saveWeek() {
        String meta = store.table("family_meta");
        long w = week;
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + meta + " WHERE meta_key = 'week'")) {
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + meta + " (meta_key, meta_value) VALUES ('week', ?)")) {
                ins.setString(1, Long.toString(w));
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not save the Family Wars week", t);
            return null;
        });
    }

    // ------------------------------------------------------------------ week rollover

    /** Call every minute: settles the week when Monday starts. */
    public void tick() {
        if (!loaded) return;
        long now = weekOf(LocalDate.now());
        if (now != week) settle(now);
    }

    /** Ends the current week: rewards the winner and runner-up, resets weekly points. */
    void settle(long nextWeek) {
        flush();
        FamilySettings s = settings.get();
        List<Map.Entry<String, Double>> ranking = weekRanking();
        if (!ranking.isEmpty() && ranking.get(0).getValue() > 0) {
            String winner = ranking.get(0).getKey();
            String runner = ranking.size() > 1 && ranking.get(1).getValue() > 0 ? ranking.get(1).getKey() : null;
            Bukkit.getServer().sendMessage(messages.get("family.week-won", Messages.mini("family", name(winner)),
                    Messages.text("points", fmt(ranking.get(0).getValue()))));
            for (Map.Entry<UUID, Member> e : members.entrySet()) {
                Member mem = e.getValue();
                if (mem.week < s.minContribution()) continue;
                if (mem.family.equals(winner)) mem.pending = "winner";
                else if (mem.family.equals(runner)) mem.pending = "runner";
                else continue;
                dirty.add(e.getKey());
            }
        }
        for (Member mem : members.values()) mem.week = 0;
        dirty.addAll(members.keySet());
        weekPoints.clear();
        week = nextWeek;
        saveWeek();
        flush();
        for (Player p : Bukkit.getOnlinePlayers()) payPending(p);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(Bukkit.getPluginManager().getPlugin("FadedTerritories"), () -> {
            if (p.isOnline()) {
                payPending(p);
                if (settings.get().enabled() && !members.containsKey(p.getUniqueId())) messages.send(p, "family.join-hint");
            }
        }, 100L);
    }

    private void payPending(Player p) {
        Member mem = members.get(p.getUniqueId());
        if (mem == null || mem.pending == null) return;
        FamilySettings s = settings.get();
        List<String> cmds = switch (mem.pending) {
            case "winner" -> s.weeklyRewards();
            case "season_winner" -> s.season().winnerRewards();
            case "season_runner" -> s.season().runnerUpRewards();
            default -> s.runnerUpRewards();
        };
        String kind = mem.pending;
        mem.pending = null;
        dirty.add(p.getUniqueId());
        for (String raw : cmds) {
            String cmd = raw.replace("%player%", p.getName()).replace("%family%", Messages.plain(name(mem.family)));
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Family reward command failed: " + cmd, e);
            }
        }
        messages.send(p, switch (kind) {
            case "winner" -> "family.reward-winner";
            case "season_winner" -> "family.season-reward-winner";
            case "season_runner" -> "family.season-reward-runner";
            default -> "family.reward-runner";
        });
    }

    // ------------------------------------------------------------------ scoring

    /** Adds points for the player's family (no-op when they have none). */
    public void score(UUID player, double points) {
        if (!loaded || !(points > 0) || !settings.get().enabled()) return;
        Member mem = members.get(player);
        if (mem == null || !settings.get().families().containsKey(mem.family)) return;
        mem.week += points;
        mem.season += points;
        weekPoints.merge(mem.family, points, Double::sum);
        seasonPoints.merge(mem.family, points, Double::sum);
        dirty.add(player);
    }

    /** Dealer sale (called by the FadedLab hook). */
    public void onSale(UUID player, double price) {
        score(player, price / 1000D * settings.get().pointsPer1000Sold());
    }

    /** Collected station job (called by the FadedLab hook). */
    public void onStationJob(UUID player) {
        score(player, settings.get().pointsPerProcess());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        Member k = members.get(killer.getUniqueId());
        Member v = members.get(victim.getUniqueId());
        if (k == null || v == null || k.family.equals(v.family)) return;
        KillDecision decision = policy.evaluate(killer.getUniqueId(), victim.getUniqueId(), victim.getLocation());
        if (!decision.allowed()) return;
        String key = killer.getUniqueId() + ">" + victim.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastKill.get(key);
        if (last != null && now - last < settings.get().killRepeatSeconds() * 1000L) return;
        lastKill.put(key, now);
        score(killer.getUniqueId(), settings.get().pointsKill() * Math.max(0, killMultiplier.applyAsDouble(victim.getLocation())));
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        FamilySettings s = settings.get();
        if (!s.enabled()) return;
        switch (event) {
            case CaptureEvent.Completed c -> split(c.factionId(), (territory.type() == TerritoryType.VAULT ? s.pointsVault() : s.pointsCapture())
                    * dev.aponder.fadedrun.territories.season.TurfWars.captureMultiplier());
            case CaptureEvent.Defended d -> split(d.ownerFactionId(), s.pointsDefense() * dev.aponder.fadedrun.territories.season.TurfWars.captureMultiplier());
            default -> {
            }
        }
    }

    /** Shares points between the online members of a faction (each member's share goes to their own family). */
    private void split(String factionId, double points) {
        Optional<FactionRef> faction = factions.byId(factionId);
        if (faction.isEmpty()) return;
        List<Player> online = new ArrayList<>();
        for (Player p : factions.onlineMembers(faction.get())) {
            if (members.containsKey(p.getUniqueId())) online.add(p);
        }
        if (online.isEmpty()) return;
        double each = points / online.size();
        for (Player p : online) score(p.getUniqueId(), each);
    }

    // ------------------------------------------------------------------ queries

    public Optional<String> familyOf(UUID player) {
        Member m = members.get(player);
        return m == null ? Optional.empty() : Optional.of(m.family);
    }

    public String name(String family) {
        FamilySettings.Family f = settings.get().families().get(family);
        return f == null ? family : f.name();
    }

    public double weekPoints(String family) {
        return weekPoints.getOrDefault(family, 0D);
    }

    public double seasonPoints(String family) {
        return seasonPoints.getOrDefault(family, 0D);
    }

    public double contribution(UUID player) {
        Member m = members.get(player);
        return m == null ? 0 : m.week;
    }

    /** 1-based rank of the family this week. */
    public int rank(String family) {
        List<Map.Entry<String, Double>> r = weekRanking();
        for (int i = 0; i < r.size(); i++) if (r.get(i).getKey().equals(family)) return i + 1;
        return 0;
    }

    /** Families ordered by this week's points, best first. */
    public List<Map.Entry<String, Double>> weekRanking() {
        return ranking(weekPoints);
    }

    private List<Map.Entry<String, Double>> ranking(Map<String, Double> source) {
        List<Map.Entry<String, Double>> out = new ArrayList<>();
        for (FamilySettings.Family f : settings.get().ordered()) out.add(Map.entry(f.id(), source.getOrDefault(f.id(), 0D)));
        out.sort(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()));
        return out;
    }

    private int memberCount(String family) {
        int n = 0;
        for (Member m : members.values()) if (m.family.equals(family)) n++;
        return n;
    }

    static String fmt(double v) {
        return String.format(Locale.ROOT, "%,.0f", v);
    }

    // ------------------------------------------------------------------ season end

    /**
     * Ends the season: final standings by season points, season rewards for the winning and runner-up families'
     * members with at least the minimum contribution (paid now, or on their next join), a hall-of-fame entry, the
     * winners' monument hologram and the configured season commands. Then every family's points start over.
     */
    private volatile java.util.function.Consumer<String> seasonEndHook = s -> { };

    /** Runs with the season's name when the season ends (the season recap). */
    public void onSeasonEnd(java.util.function.Consumer<String> hook) {
        seasonEndHook = hook == null ? s -> { } : hook;
    }

    void endSeason(CommandSender by) {
        settle(weekOf(LocalDate.now()) == week ? week + 1 : weekOf(LocalDate.now()));
        FamilySettings.Season se = settings.get().season();
        List<Map.Entry<String, Double>> ranking = seasonRanking();
        if (ranking.isEmpty() || ranking.get(0).getValue() <= 0) {
            messages.send(by, "family.season-empty");
            return;
        }
        String winner = ranking.get(0).getKey();
        String runner = ranking.size() > 1 && ranking.get(1).getValue() > 0 ? ranking.get(1).getKey() : null;
        UUID mvp = null;
        double best = -1;
        for (Map.Entry<UUID, Member> e : members.entrySet()) {
            Member m = e.getValue();
            if (m.family.equals(winner) && m.season > best) {
                best = m.season;
                mvp = e.getKey();
            }
            if (m.season < se.minContribution()) continue;
            if (m.family.equals(winner)) m.pending = "season_winner";
            else if (m.family.equals(runner)) m.pending = "season_runner";
            else continue;
            dirty.add(e.getKey());
        }
        String mvpName = mvp == null ? "-" : java.util.Objects.requireNonNullElse(Bukkit.getOfflinePlayer(mvp).getName(), "-");
        String winnerName = Messages.plain(name(winner));
        String points = fmt(ranking.get(0).getValue());
        writeHallOfFame(se, ranking, mvpName);
        writeMonument(se, ranking, mvpName);
        try {
            seasonEndHook.accept(se.name());
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Season end hook failed", e);
        }
        Bukkit.getServer().sendMessage(messages.get("family.season-won", Messages.mini("family", name(winner)),
                Messages.text("points", points), Messages.text("mvp", mvpName), Messages.text("season", se.name())));
        for (String raw : se.commands()) {
            String cmd = raw.replace("%family%", winnerName).replace("%points%", points).replace("%mvp%", mvpName)
                    .replace("%season%", se.name());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Season command failed: " + cmd, e);
            }
        }
        // a fresh season: points start over, memberships stay
        for (Member m : members.values()) {
            m.season = 0;
            m.week = 0;
        }
        dirty.addAll(members.keySet());
        seasonPoints.clear();
        weekPoints.clear();
        String p = store.table("family_points");
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + p)) {
                del.executeUpdate();
            }
            return null;
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not clear family points for the new season", t);
            return null;
        });
        flush();
        for (Player pl : Bukkit.getOnlinePlayers()) payPending(pl);
        messages.send(by, "family.season-ended", Messages.text("season", se.name()));
    }

    private java.io.File dataFolder() {
        return Bukkit.getPluginManager().getPlugin("FadedTerritories").getDataFolder();
    }

    private void writeHallOfFame(FamilySettings.Season se, List<Map.Entry<String, Double>> ranking, String mvp) {
        java.io.File f = new java.io.File(dataFolder(), "hall-of-fame.yml");
        org.bukkit.configuration.file.YamlConfiguration y = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(f);
        String key = "seasons." + se.name().replaceAll("[^A-Za-z0-9_-]", "_") + "_" + LocalDate.now();
        y.set(key + ".ended", LocalDate.now().toString());
        y.set(key + ".mvp", mvp);
        for (int i = 0; i < ranking.size(); i++) {
            y.set(key + ".standings." + (i + 1) + ".family", Messages.plain(name(ranking.get(i).getKey())));
            y.set(key + ".standings." + (i + 1) + ".points", Math.round(ranking.get(i).getValue()));
        }
        try {
            y.save(f);
        } catch (java.io.IOException e) {
            logger.log(Level.WARNING, "Could not write hall-of-fame.yml", e);
        }
    }

    /** The winners' monument: a DecentHolograms hologram file, then {@code dh reload}. */
    private void writeMonument(FamilySettings.Season se, List<Map.Entry<String, Double>> ranking, String mvp) {
        if (se.monumentWorld() == null || se.monumentWorld().isBlank()) return;
        java.io.File dir = new java.io.File(dataFolder().getParentFile(), "DecentHolograms/holograms");
        if (!dir.isDirectory()) return;
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "location: %s:%.2f:%.2f:%.2f%n", se.monumentWorld(), se.monumentX(), se.monumentY(), se.monumentZ()));
        b.append("enabled: true\ndisplay-range: 48\nupdate-range: 48\nupdate-interval: 20\nfacing: 0.0\ndown-origin: false\npages:\n- lines:\n");
        java.util.function.Consumer<String> line = s -> b.append("  - content: '").append(s.replace("'", "''")).append("'\n    height: 0.3\n");
        line.accept("&6&l" + se.name().toUpperCase(Locale.ROOT) + " CHAMPIONS");
        line.accept("&f" + Messages.plain(name(ranking.get(0).getKey())) + " &7- &e" + fmt(ranking.get(0).getValue()) + " &7pts");
        line.accept("&7Season MVP: &f" + mvp);
        for (int i = 1; i < Math.min(4, ranking.size()); i++) {
            line.accept("&7" + (i + 1) + ". " + Messages.plain(name(ranking.get(i).getKey())) + " &8- &7" + fmt(ranking.get(i).getValue()));
        }
        b.append("  actions: {}\n");
        try {
            java.nio.file.Files.writeString(new java.io.File(dir, "family_monument.yml").toPath(), b.toString());
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "dh reload");
        } catch (java.io.IOException | RuntimeException e) {
            logger.log(Level.WARNING, "Could not build the season monument", e);
        }
    }

    // ------------------------------------------------------------------ command

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        FamilySettings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "family.disabled");
            return;
        }
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "join" -> join(sender, args);
            case "top", "standings", "list" -> standings(sender);
            case "season" -> {
                if (!sender.hasPermission("fadedrun.family.admin")) {
                    messages.send(sender, "family.no-permission");
                    return;
                }
                if (args.length < 3 || !args[1].equalsIgnoreCase("end") || !args[2].equalsIgnoreCase("confirm")) {
                    messages.send(sender, "family.season-usage");
                    return;
                }
                endSeason(sender);
            }
            case "settle" -> {
                if (!sender.hasPermission("fadedrun.family.admin")) {
                    messages.send(sender, "family.no-permission");
                    return;
                }
                settle(weekOf(LocalDate.now()) == week ? week + 1 : weekOf(LocalDate.now()));
            }
            default -> info(sender);
        }
    }

    private void info(CommandSender sender) {
        if (sender instanceof Player p && members.containsKey(p.getUniqueId())) {
            Member m = members.get(p.getUniqueId());
            messages.send(sender, "family.info", Messages.mini("family", name(m.family)), Messages.text("rank", rank(m.family)),
                    Messages.text("points", fmt(weekPoints(m.family))), Messages.text("contribution", fmt(m.week)),
                    Messages.text("season", fmt(m.season)));
        } else {
            messages.send(sender, "family.none");
        }
        standings(sender);
    }

    private void standings(CommandSender sender) {
        messages.send(sender, "family.header");
        List<Map.Entry<String, Double>> r = weekRanking();
        for (int i = 0; i < r.size(); i++) {
            String id = r.get(i).getKey();
            FamilySettings.Family f = settings.get().families().get(id);
            messages.send(sender, "family.line", Messages.text("rank", i + 1), Messages.mini("family", name(id)),
                    Messages.text("points", fmt(r.get(i).getValue())), Messages.text("season", fmt(seasonPoints(id))),
                    Messages.text("members", memberCount(id)), Messages.text("id", id),
                    Messages.text("motto", f == null ? "" : f.motto()));
        }
    }

    private void join(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            messages.send(sender, "family.players-only");
            return;
        }
        FamilySettings s = settings.get();
        if (args.length < 2 || !s.families().containsKey(args[1].toLowerCase(Locale.ROOT))) {
            messages.send(sender, "family.usage", Messages.text("ids", String.join(", ", s.families().keySet())));
            return;
        }
        String id = args[1].toLowerCase(Locale.ROOT);
        Member current = members.get(p.getUniqueId());
        if (current != null && current.family.equals(id)) {
            messages.send(sender, "family.already", Messages.mini("family", name(id)));
            return;
        }
        long now = System.currentTimeMillis();
        if (current != null && now - current.joinedAt < s.switchCooldownDays() * 86_400_000L) {
            long days = (s.switchCooldownDays() * 86_400_000L - (now - current.joinedAt)) / 86_400_000L + 1;
            messages.send(sender, "family.cooldown", Messages.text("days", days));
            return;
        }
        if (s.balanceMargin() > 0) {
            int smallest = Integer.MAX_VALUE;
            for (String f : s.families().keySet()) {
                int n = memberCount(f) - (current != null && current.family.equals(f) ? 1 : 0);
                smallest = Math.min(smallest, n);
            }
            if (memberCount(id) - smallest >= s.balanceMargin()) {
                messages.send(sender, "family.full", Messages.mini("family", name(id)));
                return;
            }
        }
        members.put(p.getUniqueId(), new Member(id, now, 0, 0, null));
        dirty.add(p.getUniqueId());
        Bukkit.getServer().sendMessage(messages.get("family.joined", Messages.text("player", p.getName()),
                Messages.mini("family", name(id))));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) return List.of("info", "join", "top");
        if (args.length == 2 && args[0].equalsIgnoreCase("join")) return new ArrayList<>(settings.get().families().keySet());
        return List.of();
    }

    /** For tests: the names of players in a family. */
    Set<UUID> membersOf(String family) {
        Set<UUID> out = new HashSet<>();
        members.forEach((k, v) -> {
            if (v.family.equals(family)) out.add(k);
        });
        return out;
    }
}
