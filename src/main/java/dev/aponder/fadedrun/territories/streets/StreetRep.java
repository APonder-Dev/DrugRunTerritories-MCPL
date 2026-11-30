/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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
 * Street Rep: a personal reputation earned by playing the street game (dealer sales, station jobs, territory captures
 * and defences, vault raids, PvP kills) and lost to police seizures and deaths. Rep fades a little every week, so it
 * reflects recent play. Each tier pays a one-time reward the first time it is reached and raises what dealers pay.
 */
public final class StreetRep implements Listener, BasicCommand, CaptureListener {

    /** One rep tier. {@code sellBonus} 0.05 = dealers pay 5% more. */
    public record Tier(String id, String name, double rep, double sellBonus, boolean broadcast, List<String> commands) {
    }

    /** Settings from the {@code reputation} section of streets.yml. */
    public record Settings(boolean enabled, double weeklyDecay, double per1000Sold, double perStationJob, double capture,
                           double defense, double vaultRaid, double kill, long sameVictimSeconds, List<String> killWorlds,
                           double seized, double death, List<Tier> tiers) {

        public static Settings from(ConfigurationSection root) {
            ConfigurationSection c = root.getConfigurationSection("reputation");
            if (c == null) {
                return new Settings(false, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), 0, 0, List.of());
            }
            List<Tier> tiers = new ArrayList<>();
            ConfigurationSection t = c.getConfigurationSection("tiers");
            if (t != null) {
                for (String id : t.getKeys(false)) {
                    ConfigurationSection x = t.getConfigurationSection(id);
                    if (x == null) continue;
                    tiers.add(new Tier(id, x.getString("name", id), Math.max(0, x.getDouble("rep")),
                            Math.max(0, Math.min(1, x.getDouble("sell-bonus"))), x.getBoolean("broadcast", false),
                            List.copyOf(x.getStringList("commands"))));
                }
            }
            tiers.sort((a, b) -> Double.compare(a.rep(), b.rep()));
            return new Settings(c.getBoolean("enabled", true) && !tiers.isEmpty(),
                    Math.max(0, Math.min(1, c.getDouble("weekly-decay", 0.05))),
                    c.getDouble("gains.per-1000-sold", 1), c.getDouble("gains.per-station-job", 0.25),
                    c.getDouble("gains.capture", 15), c.getDouble("gains.defense", 8), c.getDouble("gains.vault-raid", 25),
                    c.getDouble("gains.kill", 2), Math.max(0, c.getLong("gains.same-victim-seconds", 600)),
                    List.copyOf(c.getStringList("gains.kill-worlds")),
                    Math.max(0, c.getDouble("losses.seized", 10)), Math.max(0, c.getDouble("losses.death", 1)),
                    List.copyOf(tiers));
        }
    }

    private static final class Entry {
        volatile double rep;
        volatile int best; // highest tier index ever rewarded
        volatile boolean dirty;

        Entry(double rep, int best) {
            this.rep = rep;
            this.best = best;
        }
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final Map<UUID, Entry> online = new ConcurrentHashMap<>();
    private final Map<String, Long> lastKill = new ConcurrentHashMap<>();

    public StreetRep(DataStore store, Supplier<Settings> settings, FactionProvider factions, Messages messages, Executor mainThread,
                     Logger logger) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    /** Week number (weeks start on Monday). */
    static long week(LocalDate day) {
        return Math.floorDiv(day.toEpochDay() + 3, 7);
    }

    /** Rep after {@code weeks} weekly decays. */
    static double decay(double rep, double rate, long weeks) {
        if (weeks <= 0 || rate <= 0) return rep;
        return rep * Math.pow(1 - rate, Math.min(weeks, 520));
    }

    /** Index of the tier for this much rep (-1 when below every tier). */
    static int tierIndex(List<Tier> tiers, double rep) {
        int idx = -1;
        for (int i = 0; i < tiers.size(); i++) if (rep >= tiers.get(i).rep()) idx = i;
        return idx;
    }

    // ------------------------------------------------------------------ loading and saving

    private void load(UUID id) {
        String t = store.table("street_rep");
        long now = week(LocalDate.now());
        double rate = settings.get().weeklyDecay();
        store.query(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT rep, best_tier, week FROM " + t + " WHERE player = ?")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return new double[] {decay(rs.getDouble(1), rate, now - rs.getLong(3)), rs.getInt(2), now - rs.getLong(3)};
                    }
                }
            }
            return new double[] {0, -1, 0};
        }).thenAccept(r -> mainThread.execute(() -> {
            Entry e = new Entry(r[0], (int) r[1]);
            e.dirty = r[2] > 0;
            online.put(id, e);
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load Street Rep for " + id, e);
            return null;
        });
    }

    private void save(UUID id, Entry e) {
        if (!e.dirty) return;
        e.dirty = false;
        String t = store.table("street_rep");
        double rep = e.rep;
        int best = e.best;
        long wk = week(LocalDate.now());
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE player = ?")) {
                del.setString(1, id.toString());
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (player, rep, best_tier, week) VALUES (?, ?, ?, ?)")) {
                ins.setString(1, id.toString());
                ins.setDouble(2, rep);
                ins.setInt(3, best);
                ins.setLong(4, wk);
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(ex -> {
            e.dirty = true;
            logger.log(Level.WARNING, "Could not save Street Rep for " + id, ex);
            return null;
        });
    }

    /** Saves changed entries. Call every minute and on shutdown. */
    public void flush() {
        online.forEach(this::save);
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
        Entry e = online.remove(event.getPlayer().getUniqueId());
        if (e != null) save(event.getPlayer().getUniqueId(), e);
    }

    // ------------------------------------------------------------------ gains and losses

    /** Changes an online player's rep (offline players are ignored). Pays a tier's reward the first time it is reached. */
    public void add(UUID id, double amount) {
        Settings s = settings.get();
        Entry e = online.get(id);
        if (!s.enabled() || e == null || amount == 0 || Double.isNaN(amount) || Double.isInfinite(amount)) return;
        int before = tierIndex(s.tiers(), e.rep);
        e.rep = Math.max(0, e.rep + amount);
        e.dirty = true;
        int after = tierIndex(s.tiers(), e.rep);
        if (after > before && after > e.best) {
            e.best = after;
            Tier tier = s.tiers().get(after);
            mainThread.execute(() -> reached(id, tier));
        }
    }

    private void reached(UUID id, Tier tier) {
        Player p = Bukkit.getPlayer(id);
        if (p == null) return;
        for (String raw : tier.commands()) {
            String cmd = raw.replace("%player%", p.getName());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Street Rep reward command failed: " + cmd, ex);
            }
        }
        messages.send(p, "rep.tier-up", Messages.mini("tier", tier.name()),
                Messages.text("bonus", Math.round(tier.sellBonus() * 100)));
        if (tier.broadcast()) {
            Bukkit.getServer().sendMessage(messages.get("rep.tier-broadcast", Messages.text("player", p.getName()),
                    Messages.mini("tier", tier.name())));
        }
        p.playSound(p.getLocation(), org.bukkit.Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.2f);
    }

    public void onSale(UUID player, double price) {
        add(player, price / 1000D * settings.get().per1000Sold());
    }

    public void onStationJob(UUID player) {
        add(player, settings.get().perStationJob());
    }

    public void onSeized(UUID suspect) {
        add(suspect, -settings.get().seized());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Settings s = settings.get();
        if (!s.enabled()) return;
        Player victim = event.getEntity();
        add(victim.getUniqueId(), -s.death());
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        if (!s.killWorlds().isEmpty() && !s.killWorlds().contains(victim.getWorld().getName())) return;
        String key = killer.getUniqueId() + ">" + victim.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastKill.get(key);
        if (last != null && now - last < s.sameVictimSeconds() * 1000L) return;
        lastKill.put(key, now);
        if (lastKill.size() > 5000) lastKill.entrySet().removeIf(x -> now - x.getValue() > s.sameVictimSeconds() * 1000L);
        add(killer.getUniqueId(), s.kill());
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        Settings s = settings.get();
        if (!s.enabled()) return;
        switch (event) {
            case CaptureEvent.Completed c -> giveFaction(c.factionId(), (territory.type() == TerritoryType.VAULT ? s.vaultRaid() : s.capture())
                    * dev.aponder.fadedrun.territories.season.TurfWars.captureMultiplier());
            case CaptureEvent.Defended d -> giveFaction(d.ownerFactionId(), s.defense() * dev.aponder.fadedrun.territories.season.TurfWars.captureMultiplier());
            default -> {
            }
        }
    }

    /** Every online member of the faction gets the full amount. */
    private void giveFaction(String factionId, double amount) {
        Optional<FactionRef> faction = factions.byId(factionId);
        if (faction.isEmpty()) return;
        for (Player p : factions.onlineMembers(faction.get())) add(p.getUniqueId(), amount);
    }

    // ------------------------------------------------------------------ queries

    /** Rep of an online player (0 when offline or not loaded yet). */
    public double rep(UUID player) {
        Entry e = online.get(player);
        return e == null ? 0 : e.rep;
    }

    /** Current tier of an online player, or {@code null} below the first tier. */
    public Tier tier(UUID player) {
        List<Tier> tiers = settings.get().tiers();
        int i = tierIndex(tiers, rep(player));
        return i < 0 ? null : tiers.get(i);
    }

    /** Next tier above the player's, or {@code null} at the top. */
    public Tier next(UUID player) {
        List<Tier> tiers = settings.get().tiers();
        int i = tierIndex(tiers, rep(player));
        return i + 1 < tiers.size() ? tiers.get(i + 1) : null;
    }

    /** Dealer price multiplier from the player's tier (1.0 for none). */
    public double sellMultiplier(UUID player) {
        if (!settings.get().enabled()) return 1;
        Tier t = tier(player);
        return t == null ? 1 : 1 + t.sellBonus();
    }

    // ------------------------------------------------------------------ /rep

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "rep.disabled");
            return;
        }
        Player target = sender instanceof Player p ? p : null;
        if (args.length >= 1) {
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                messages.send(sender, "rep.not-online", Messages.text("player", args[0]));
                return;
            }
        }
        if (target == null) {
            messages.send(sender, "rep.usage");
            return;
        }
        UUID id = target.getUniqueId();
        Tier t = tier(id);
        Tier n = next(id);
        messages.send(sender, "rep.status", Messages.text("player", target.getName()),
                Messages.text("rep", String.format(Locale.ROOT, "%,.0f", rep(id))),
                Messages.mini("tier", t == null ? "<gray>Unknown</gray>" : t.name()),
                Messages.text("bonus", t == null ? 0 : Math.round(t.sellBonus() * 100)));
        if (n != null) {
            messages.send(sender, "rep.next", Messages.mini("tier", n.name()),
                    Messages.text("needed", String.format(Locale.ROOT, "%,.0f", Math.max(0, n.rep() - rep(id)))));
        }
        if (sender.equals(target)) {
            messages.send(sender, "rep.how", Messages.text("decay", Math.round(s.weeklyDecay() * 100)));
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
        }
        return List.of();
    }
}
