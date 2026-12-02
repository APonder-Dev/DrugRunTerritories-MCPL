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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * The faction Alembic: a shared lab upgrade (levels 1-5) that every member's alchemy stations benefit from, with a
 * chance to refine a job's output one quality tier and a faster processing time. Upgrades cost money plus Alembic
 * Fittings, a rare part that only comes from turf: vault raids, Turf Wars and raid/clash crates. So holding turf feeds
 * production. {@code /alembic} shows the level; {@code /alembic upgrade} (officers, {@code min-rank}) buys the next.
 */
public final class FactionAlembic implements BasicCommand {

    public record Level(int level, int fittings, double cost, double refineBonus, double speed) {
    }

    public record Settings(boolean enabled, FactionRank minRank, String item, String itemName, List<Level> levels) {
        public static Settings from(ConfigurationSection c) {
            List<Level> levels = new ArrayList<>();
            ConfigurationSection l = c.getConfigurationSection("levels");
            if (l != null) {
                for (int i = 1; l.isConfigurationSection(String.valueOf(i)); i++) {
                    ConfigurationSection x = l.getConfigurationSection(String.valueOf(i));
                    levels.add(new Level(i, Math.max(0, x.getInt("fittings", 0)), Math.max(0, x.getDouble("cost", 0)),
                            Math.max(0, Math.min(0.5, x.getDouble("refine-bonus", 0))), Math.max(1, Math.min(2, x.getDouble("speed", 1)))));
                }
            }
            FactionRank rank;
            try {
                rank = FactionRank.valueOf(c.getString("min-rank", "MODERATOR").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                rank = FactionRank.MODERATOR;
            }
            String item = c.getString("item", "alembic_fitting");
            if (item.contains(":")) item = item.substring(item.indexOf(':') + 1);
            return new Settings(c.getBoolean("enabled", true) && !levels.isEmpty(), rank, item,
                    c.getString("item-name", "Alembic Fitting"), List.copyOf(levels));
        }
    }

    private static volatile FactionAlembic instance;

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Supplier<EconomyGateway> economy;
    private final Function<ItemStack, String> itemId;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final Map<String, Integer> levels = new ConcurrentHashMap<>();

    /** @param itemId FadedLab item id of a stack (null when not a FadedLab item) */
    public FactionAlembic(DataStore store, Supplier<Settings> settings, FactionProvider factions, Supplier<EconomyGateway> economy,
                          Function<ItemStack, String> itemId, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.economy = economy;
        this.itemId = itemId;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        instance = this;
    }

    /** The Alembic level that applies to a player's stations (0 when none). Safe from any thread. */
    public static Optional<Level> levelFor(UUID player) {
        FactionAlembic a = instance;
        if (a == null || player == null || !a.settings.get().enabled()) return Optional.empty();
        try {
            Optional<FactionRef> f = a.factions.factionOf(player);
            if (f.isEmpty() || !f.get().normal()) return Optional.empty();
            int lv = a.levels.getOrDefault(f.get().id(), 0);
            List<Level> all = a.settings.get().levels();
            return lv <= 0 ? Optional.empty() : Optional.of(all.get(Math.min(lv, all.size()) - 1));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    public int level(String factionId) {
        return levels.getOrDefault(factionId, 0);
    }

    public void load() {
        String t = store.table("faction_alembic");
        store.query(c -> {
            Map<String, Integer> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT faction, level FROM " + t);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.put(rs.getString(1), rs.getInt(2));
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> levels.putAll(rows))).exceptionally(e -> {
            logger.log(java.util.logging.Level.WARNING, "Could not load faction Alembics", e);
            return null;
        });
    }

    private void save(String faction, int level) {
        String t = store.table("faction_alembic");
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE faction = ?")) {
                del.setString(1, faction);
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (faction, level, updated_at) VALUES (?, ?, ?)")) {
                ins.setString(1, faction);
                ins.setInt(2, level);
                ins.setLong(3, System.currentTimeMillis());
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(java.util.logging.Level.WARNING, "Could not save a faction Alembic", e);
            return null;
        });
    }

    /** How many fittings the inventory holds. */
    int countFittings(PlayerInventory inv, String item) {
        int n = 0;
        for (ItemStack s : inv.getStorageContents()) {
            if (s != null && item.equalsIgnoreCase(itemId.apply(s))) n += s.getAmount();
        }
        return n;
    }

    private void takeFittings(PlayerInventory inv, String item, int amount) {
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && amount > 0; i++) {
            ItemStack s = contents[i];
            if (s == null || !item.equalsIgnoreCase(itemId.apply(s))) continue;
            int take = Math.min(amount, s.getAmount());
            s.setAmount(s.getAmount() - take);
            amount -= take;
            if (s.getAmount() <= 0) contents[i] = null;
        }
        inv.setStorageContents(contents);
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "alembic.disabled");
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "alembic.players-only");
            return;
        }
        Optional<FactionRef> faction = factions.factionOf(p.getUniqueId());
        if (faction.isEmpty() || !faction.get().normal()) {
            messages.send(p, "alembic.no-faction");
            return;
        }
        String fid = faction.get().id();
        int current = level(fid);
        List<Level> all = s.levels();
        if (args.length >= 1 && args[0].equalsIgnoreCase("upgrade")) {
            if (current >= all.size()) {
                messages.send(p, "alembic.maxed");
                return;
            }
            Optional<FactionRank> rank = factions.rankOf(p.getUniqueId());
            if (rank.isEmpty() || !rank.get().atLeast(s.minRank())) {
                messages.send(p, "alembic.rank", Messages.text("rank", s.minRank().name().toLowerCase(Locale.ROOT)));
                return;
            }
            Level next = all.get(current);
            int have = countFittings(p.getInventory(), s.item());
            if (have < next.fittings()) {
                messages.send(p, "alembic.no-fittings", Messages.text("need", next.fittings()), Messages.text("have", have),
                        Messages.text("item", s.itemName()));
                return;
            }
            EconomyGateway eco = economy.get();
            if (next.cost() > 0 && (!eco.has(p.getUniqueId(), next.cost()) || !eco.withdraw(p.getUniqueId(), next.cost()))) {
                messages.send(p, "alembic.no-money", Messages.text("price", eco.format(next.cost())));
                return;
            }
            takeFittings(p.getInventory(), s.item(), next.fittings());
            levels.put(fid, next.level());
            save(fid, next.level());
            for (Player m : factions.onlineMembers(faction.get())) {
                messages.send(m, "alembic.upgraded", Messages.text("player", p.getName()), Messages.text("level", next.level()),
                        Messages.text("refine", Math.round(next.refineBonus() * 100)), Messages.text("speed", Math.round((next.speed() - 1) * 100)));
            }
            return;
        }
        messages.send(p, "alembic.header", Messages.text("faction", faction.get().name()), Messages.text("level", current),
                Messages.text("max", all.size()));
        if (current > 0) {
            Level now = all.get(current - 1);
            messages.send(p, "alembic.current", Messages.text("refine", Math.round(now.refineBonus() * 100)),
                    Messages.text("speed", Math.round((now.speed() - 1) * 100)));
        }
        if (current < all.size()) {
            Level next = all.get(current);
            messages.send(p, "alembic.next", Messages.text("level", next.level()), Messages.text("need", next.fittings()),
                    Messages.text("item", s.itemName()), Messages.text("price", economy.get().format(next.cost())),
                    Messages.text("refine", Math.round(next.refineBonus() * 100)), Messages.text("speed", Math.round((next.speed() - 1) * 100)),
                    Messages.text("have", countFittings(p.getInventory(), s.item())));
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return args.length <= 1 ? List.of("upgrade") : List.of();
    }
}
