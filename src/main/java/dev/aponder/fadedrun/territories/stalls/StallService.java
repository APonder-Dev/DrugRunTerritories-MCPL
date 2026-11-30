/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.stalls;

import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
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
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Rentable shop stalls ({@code /stall}). A stall is a WorldGuard region that denies build, interact and chest access to
 * non-members; renting it makes the player its only member until the paid time runs out. Rent is paid up front, one
 * period at a time, and can be extended ahead of time. When a rental ends, the items in the stall's containers are
 * kept for the former renter ({@code /stall claim}) and the containers are removed, so the next renter starts clean.
 */
public final class StallService implements Listener, BasicCommand {

    record Rental(UUID renter, long paidUntil) {
    }

    private final DataStore store;
    private final Supplier<StallSettings> settings;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final StallRegions regions = new StallRegions();
    private final Map<String, Rental> rentals = new ConcurrentHashMap<>();
    private volatile boolean loaded;

    public StallService(DataStore store, Supplier<StallSettings> settings, Supplier<EconomyGateway> economy, Messages messages,
                        Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.economy = economy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    // ------------------------------------------------------------------ storage

    public void load() {
        String t = store.table("stalls");
        store.query(c -> {
            Map<String, Rental> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT region, renter, paid_until FROM " + t); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.put(rs.getString(1), new Rental(UUID.fromString(rs.getString(2)), rs.getLong(3)));
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> {
            rentals.putAll(rows);
            loaded = true;
            sync();
            tick();
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load stall rentals", e);
            return null;
        });
    }

    private void save(String region, Rental r) {
        String t = store.table("stalls");
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE region = ?")) {
                del.setString(1, region);
                del.executeUpdate();
            }
            if (r != null) {
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (region, renter, paid_until) VALUES (?, ?, ?)")) {
                    ins.setString(1, region);
                    ins.setString(2, r.renter().toString());
                    ins.setLong(3, r.paidUntil());
                    ins.executeUpdate();
                }
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not save stall " + region, e);
            return null;
        });
    }

    /** Makes WorldGuard membership match the rentals (self-heals after edits or restarts). */
    private void sync() {
        StallSettings s = settings.get();
        World w = Bukkit.getWorld(s.world());
        if (w == null) {
            logger.warning("stalls.yml world '" + s.world() + "' is not loaded");
            return;
        }
        for (String id : s.stalls().keySet()) {
            if (!regions.exists(w, id)) {
                logger.warning("stalls.yml: region '" + id + "' does not exist in " + s.world());
                continue;
            }
            Rental r = rentals.get(id);
            regions.setRenter(w, id, r == null ? null : r.renter());
        }
    }

    // ------------------------------------------------------------------ expiry

    /** Call every minute: ends rentals whose paid time ran out. */
    public void tick() {
        if (!loaded) return;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Rental> e : new ArrayList<>(rentals.entrySet())) {
            if (e.getValue().paidUntil() <= now) end(e.getKey(), e.getValue(), "stall.expired");
        }
    }

    private void end(String id, Rental r, String messageKey) {
        StallSettings s = settings.get();
        World w = Bukkit.getWorld(s.world());
        rentals.remove(id);
        save(id, null);
        if (w == null) return;
        regions.setRenter(w, id, null);
        List<ItemStack> kept = new ArrayList<>();
        for (Block b : regions.containers(w, id)) {
            if (b.getState() instanceof Container container) {
                for (ItemStack it : container.getInventory().getContents()) {
                    if (it != null && it.getType() != Material.AIR) kept.add(it.clone());
                }
                container.getInventory().clear();
            }
            b.setType(Material.AIR, false);
        }
        if (!kept.isEmpty()) storeReturn(r.renter(), kept);
        Player p = Bukkit.getPlayer(r.renter());
        if (p != null) messages.send(p, messageKey, Messages.text("stall", id), Messages.text("items", kept.size()));
        logger.info("Stall " + id + " rental ended (" + kept.size() + " stack(s) kept for the renter)");
    }

    private void storeReturn(UUID player, List<ItemStack> items) {
        String data = Base64.getEncoder().encodeToString(ItemStack.serializeItemsAsBytes(items));
        String t = store.table("stall_returns");
        long at = System.currentTimeMillis();
        store.transaction(c -> {
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (player, created_at, data) VALUES (?, ?, ?)")) {
                ins.setString(1, player.toString());
                ins.setLong(2, at);
                ins.setString(3, data);
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.SEVERE, "Could not keep " + items.size() + " stall item stack(s) for " + player + ": " + data, e);
            return null;
        });
    }

    private void claim(Player p) {
        String t = store.table("stall_returns");
        UUID id = p.getUniqueId();
        store.transaction(c -> {
            List<String> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT data FROM " + t + " WHERE player = ?")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.add(rs.getString(1));
                }
            }
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + t + " WHERE player = ?")) {
                del.setString(1, id.toString());
                del.executeUpdate();
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> {
            if (rows.isEmpty()) {
                messages.send(p, "stall.nothing-to-claim");
                return;
            }
            int n = 0;
            for (String row : rows) {
                for (ItemStack it : ItemStack.deserializeItemsFromBytes(Base64.getDecoder().decode(row))) {
                    if (it == null) continue;
                    n++;
                    for (ItemStack left : p.getInventory().addItem(it).values()) p.getWorld().dropItemNaturally(p.getLocation(), left);
                }
            }
            messages.send(p, "stall.claimed", Messages.text("items", n));
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not return stall items to " + p.getName(), e);
            return null;
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        long soon = System.currentTimeMillis() + 86_400_000L;
        rentals.forEach((id, r) -> {
            if (r.renter().equals(p.getUniqueId()) && r.paidUntil() < soon) {
                messages.send(p, "stall.expiring", Messages.text("stall", id), Messages.text("time", left(r.paidUntil())));
            }
        });
    }

    // ------------------------------------------------------------------ command

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        StallSettings s = settings.get();
        if (!s.enabled() || !loaded) {
            messages.send(sender, "stall.disabled");
            return;
        }
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            list(sender);
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "stall.players-only");
            return;
        }
        switch (sub) {
            case "rent" -> rent(p, target(p, args));
            case "extend" -> extend(p, target(p, args).or(() -> mine(p)));
            case "leave" -> mine(p).ifPresentOrElse(id -> end(id, rentals.get(id), "stall.left"),
                    () -> messages.send(p, "stall.none-rented"));
            case "claim" -> claim(p);
            default -> info(p, target(p, args));
        }
    }

    private Optional<String> target(Player p, String[] args) {
        StallSettings s = settings.get();
        if (args.length >= 2) {
            String id = args[1].toLowerCase(Locale.ROOT);
            return s.stalls().containsKey(id) ? Optional.of(id) : Optional.empty();
        }
        if (!p.getWorld().getName().equals(s.world())) return Optional.empty();
        return regions.at(p.getLocation(), s.stalls().keySet());
    }

    /** The stall this player rents, if any. */
    public Optional<String> rentedBy(UUID player) {
        return rentals.entrySet().stream().filter(e -> e.getValue().renter().equals(player)).map(Map.Entry::getKey).findFirst();
    }

    /** Who rents this stall, if anyone. */
    public Optional<UUID> renterOf(String region) {
        Rental r = rentals.get(region);
        return r == null ? Optional.empty() : Optional.of(r.renter());
    }

    private Optional<String> mine(Player p) {
        return rentals.entrySet().stream().filter(e -> e.getValue().renter().equals(p.getUniqueId())).map(Map.Entry::getKey).findFirst();
    }

    private void rent(Player p, Optional<String> target) {
        StallSettings s = settings.get();
        if (target.isEmpty()) {
            messages.send(p, "stall.which");
            return;
        }
        String id = target.get();
        StallSettings.Stall stall = s.stalls().get(id);
        if (rentals.containsKey(id)) {
            messages.send(p, rentals.get(id).renter().equals(p.getUniqueId()) ? "stall.yours" : "stall.taken", Messages.text("stall", id));
            return;
        }
        if (!stall.permission().isEmpty() && !p.hasPermission(stall.permission())) {
            messages.send(p, "stall.no-permission", Messages.text("stall", id));
            return;
        }
        long mineCount = rentals.values().stream().filter(r -> r.renter().equals(p.getUniqueId())).count();
        if (mineCount >= s.maxPerPlayer()) {
            messages.send(p, "stall.limit", Messages.text("max", s.maxPerPlayer()));
            return;
        }
        EconomyGateway eco = economy.get();
        if (!eco.has(p.getUniqueId(), stall.rent()) || !eco.withdraw(p.getUniqueId(), stall.rent())) {
            messages.send(p, "stall.no-money", Messages.text("price", eco.format(stall.rent())));
            return;
        }
        Rental r = new Rental(p.getUniqueId(), System.currentTimeMillis() + s.periodMillis());
        rentals.put(id, r);
        save(id, r);
        World w = Bukkit.getWorld(s.world());
        if (w != null) regions.setRenter(w, id, p.getUniqueId());
        messages.send(p, "stall.rented", Messages.text("stall", id), Messages.text("price", eco.format(stall.rent())),
                Messages.text("time", left(r.paidUntil())));
    }

    private void extend(Player p, Optional<String> target) {
        StallSettings s = settings.get();
        if (target.isEmpty() || !rentals.containsKey(target.get()) || !rentals.get(target.get()).renter().equals(p.getUniqueId())) {
            messages.send(p, "stall.none-rented");
            return;
        }
        String id = target.get();
        Rental r = rentals.get(id);
        long now = System.currentTimeMillis();
        long next = r.paidUntil() + s.periodMillis();
        if (next - now > s.periodMillis() * s.maxPrepaidPeriods()) {
            messages.send(p, "stall.prepaid-limit", Messages.text("max", s.maxPrepaidPeriods()));
            return;
        }
        double rent = s.stalls().get(id).rent();
        EconomyGateway eco = economy.get();
        if (!eco.has(p.getUniqueId(), rent) || !eco.withdraw(p.getUniqueId(), rent)) {
            messages.send(p, "stall.no-money", Messages.text("price", eco.format(rent)));
            return;
        }
        Rental updated = new Rental(r.renter(), next);
        rentals.put(id, updated);
        save(id, updated);
        messages.send(p, "stall.extended", Messages.text("stall", id), Messages.text("time", left(next)));
    }

    private void info(Player p, Optional<String> target) {
        Optional<String> mine = mine(p);
        mine.ifPresent(id -> messages.send(p, "stall.your-stall", Messages.text("stall", id), Messages.text("time", left(rentals.get(id).paidUntil()))));
        if (target.isPresent() && !target.equals(mine)) {
            String id = target.get();
            Rental r = rentals.get(id);
            StallSettings.Stall stall = settings.get().stalls().get(id);
            if (r == null) {
                messages.send(p, "stall.free", Messages.text("stall", id), Messages.text("price", economy.get().format(stall.rent())));
            } else {
                messages.send(p, "stall.rented-by", Messages.text("stall", id), Messages.text("player", name(r.renter())));
            }
        }
        if (mine.isEmpty() && target.isEmpty()) messages.send(p, "stall.help");
    }

    private void list(CommandSender sender) {
        StallSettings s = settings.get();
        Map<String, int[]> counts = new java.util.LinkedHashMap<>();
        Map<String, Double> prices = new HashMap<>();
        for (StallSettings.Stall st : s.stalls().values()) {
            int[] c = counts.computeIfAbsent(st.group(), k -> new int[2]);
            c[0]++;
            if (!rentals.containsKey(st.region())) c[1]++;
            prices.put(st.group(), st.rent());
        }
        messages.send(sender, "stall.list-header");
        counts.forEach((g, c) -> messages.send(sender, "stall.list-line", Messages.text("group", g), Messages.text("free", c[1]),
                Messages.text("total", c[0]), Messages.text("price", economy.get().format(prices.get(g)))));
        List<String> free = new ArrayList<>();
        for (String id : s.stalls().keySet()) if (!rentals.containsKey(id)) free.add(id);
        if (!free.isEmpty()) messages.send(sender, "stall.list-free", Messages.text("stalls", String.join(", ", free.subList(0, Math.min(12, free.size())))));
    }

    private static String name(UUID id) {
        OfflinePlayer p = Bukkit.getOfflinePlayer(id);
        return p.getName() == null ? "?" : p.getName();
    }

    static String left(long until) {
        long ms = Math.max(0, until - System.currentTimeMillis());
        long days = ms / 86_400_000L;
        long hours = (ms % 86_400_000L) / 3_600_000L;
        return days > 0 ? days + "d " + hours + "h" : hours + "h " + (ms % 3_600_000L) / 60_000L + "m";
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) return List.of("info", "list", "rent", "extend", "leave", "claim");
        if (args.length == 2 && (args[0].equalsIgnoreCase("rent") || args[0].equalsIgnoreCase("info"))) {
            List<String> free = new ArrayList<>();
            for (String id : settings.get().stalls().keySet()) if (!rentals.containsKey(id)) free.add(id);
            return free;
        }
        return List.of();
    }
}
