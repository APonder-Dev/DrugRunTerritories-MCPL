/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRank;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * Faction boosters ({@code boosts.yml}, {@code /fboost}): a faction officer pays in-game money for a faction-wide
 * boost (faster growth, faster processing or better dealer prices) for a while. Buying again while active extends it,
 * up to {@code max-minutes}. A money sink; boosts are never sold for real money.
 */
public final class FactionBoosts implements BasicCommand {

    public enum Kind { GROW, PROCESS, SELL,
        /** FadedLab Heat cools off faster on the faction's land (on top of heat.decay.safehouse-multiplier). */
        SAFEHOUSE }

    public record Boost(Kind kind, String name, double multiplier, int minutes, double cost) {
    }

    public record Settings(boolean enabled, FactionRank minRank, int maxMinutes, Map<Kind, Boost> boosts) {
        public static Settings from(ConfigurationSection c) {
            Map<Kind, Boost> map = new LinkedHashMap<>();
            ConfigurationSection b = c.getConfigurationSection("boosts");
            if (b != null) {
                for (String id : b.getKeys(false)) {
                    ConfigurationSection x = b.getConfigurationSection(id);
                    if (x == null) continue;
                    try {
                        Kind k = Kind.valueOf(id.toUpperCase(Locale.ROOT));
                        map.put(k, new Boost(k, x.getString("name", id), Math.max(1, Math.min(3, x.getDouble("multiplier", 1.25))),
                                Math.max(1, x.getInt("minutes", 60)), Math.max(0, x.getDouble("cost", 50000))));
                    } catch (IllegalArgumentException ignored) {
                        // unknown kind: skipped
                    }
                }
            }
            FactionRank rank;
            try {
                rank = FactionRank.valueOf(c.getString("min-rank", "MODERATOR").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                rank = FactionRank.MODERATOR;
            }
            return new Settings(c.getBoolean("enabled", true) && !map.isEmpty(), rank, Math.max(30, c.getInt("max-minutes", 180)),
                    java.util.Collections.unmodifiableMap(map));
        }
    }

    private static volatile FactionBoosts instance;

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    /** faction id -> kind -> expiry millis */
    private final Map<String, Map<Kind, Long>> active = new ConcurrentHashMap<>();

    public FactionBoosts(DataStore store, Supplier<Settings> settings, FactionProvider factions, Supplier<EconomyGateway> economy,
                         Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.economy = economy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        instance = this;
    }

    /** Multiplier for a player's faction (1 when none). Safe from any thread. */
    public static double multiplierFor(UUID player, Kind kind) {
        FactionBoosts b = instance;
        if (b == null || player == null || !b.settings.get().enabled()) return 1;
        try {
            Optional<FactionRef> f = b.factions.factionOf(player);
            return f.map(x -> b.multiplier(x.id(), kind)).orElse(1D);
        } catch (RuntimeException e) {
            return 1;
        }
    }

    public double multiplier(String factionId, Kind kind) {
        Map<Kind, Long> m = active.get(factionId);
        Long until = m == null ? null : m.get(kind);
        Boost b = settings.get().boosts().get(kind);
        return until != null && b != null && until > System.currentTimeMillis() ? b.multiplier() : 1;
    }

    public long remainingMs(String factionId, Kind kind) {
        Map<Kind, Long> m = active.get(factionId);
        Long until = m == null ? null : m.get(kind);
        return until == null ? 0 : Math.max(0, until - System.currentTimeMillis());
    }

    public void load() {
        String t = store.table("faction_boosts");
        long now = System.currentTimeMillis();
        store.query(c -> {
            Map<String, Map<Kind, Long>> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT faction, kind, expires_at FROM " + t + " WHERE expires_at > ?")) {
                ps.setLong(1, now);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        try {
                            rows.computeIfAbsent(rs.getString(1), k -> new ConcurrentHashMap<>())
                                    .put(Kind.valueOf(rs.getString(2)), rs.getLong(3));
                        } catch (IllegalArgumentException ignored) {
                            // removed kind
                        }
                    }
                }
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> active.putAll(rows))).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load faction boosts", e);
            return null;
        });
    }

    private void save(String faction, Kind kind, long until) {
        String t = store.table("faction_boosts");
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE faction = ? AND kind = ?")) {
                del.setString(1, faction);
                del.setString(2, kind.name());
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (faction, kind, expires_at) VALUES (?, ?, ?)")) {
                ins.setString(1, faction);
                ins.setString(2, kind.name());
                ins.setLong(3, until);
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not save a faction boost", e);
            return null;
        });
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "fboost.disabled");
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "fboost.players-only");
            return;
        }
        Optional<FactionRef> faction = factions.factionOf(p.getUniqueId());
        if (faction.isEmpty() || !faction.get().normal()) {
            messages.send(p, "fboost.no-faction");
            return;
        }
        String fid = faction.get().id();
        if (args.length >= 2 && args[0].equalsIgnoreCase("buy")) {
            Kind kind;
            try {
                kind = Kind.valueOf(args[1].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                messages.send(p, "fboost.unknown", Messages.text("boost", args[1]));
                return;
            }
            Boost b = s.boosts().get(kind);
            if (b == null) {
                messages.send(p, "fboost.unknown", Messages.text("boost", args[1]));
                return;
            }
            Optional<FactionRank> rank = factions.rankOf(p.getUniqueId());
            if (rank.isEmpty() || !rank.get().atLeast(s.minRank())) {
                messages.send(p, "fboost.rank", Messages.text("rank", s.minRank().name().toLowerCase(Locale.ROOT)));
                return;
            }
            long now = System.currentTimeMillis();
            long current = Math.max(now, active.getOrDefault(fid, Map.of()).getOrDefault(kind, 0L));
            long until = current + b.minutes() * 60_000L;
            if (until - now > s.maxMinutes() * 60_000L) {
                messages.send(p, "fboost.max", Messages.text("minutes", s.maxMinutes()));
                return;
            }
            EconomyGateway eco = economy.get();
            if (!eco.has(p.getUniqueId(), b.cost()) || !eco.withdraw(p.getUniqueId(), b.cost())) {
                messages.send(p, "fboost.no-money", Messages.text("price", eco.format(b.cost())));
                return;
            }
            active.computeIfAbsent(fid, k -> new ConcurrentHashMap<>()).put(kind, until);
            save(fid, kind, until);
            for (Player m : factions.onlineMembers(faction.get())) {
                messages.send(m, "fboost.bought", Messages.text("player", p.getName()), Messages.mini("boost", b.name()),
                        Messages.text("minutes", (until - now) / 60_000L));
            }
            return;
        }
        messages.send(p, "fboost.header", Messages.text("faction", faction.get().name()));
        for (Boost b : s.boosts().values()) {
            long left = remainingMs(fid, b.kind());
            messages.send(p, left > 0 ? "fboost.line-active" : "fboost.line", Messages.mini("boost", b.name()),
                    Messages.text("id", b.kind().name().toLowerCase(Locale.ROOT)),
                    Messages.text("percent", Math.round((b.multiplier() - 1) * 100)), Messages.text("minutes", b.minutes()),
                    Messages.text("price", economy.get().format(b.cost())), Messages.text("left", left / 60_000L));
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) return List.of("buy");
        if (args.length == 2 && args[0].equalsIgnoreCase("buy")) {
            List<String> out = new ArrayList<>();
            for (Kind k : settings.get().boosts().keySet()) out.add(k.name().toLowerCase(Locale.ROOT));
            return out;
        }
        return List.of();
    }
}
