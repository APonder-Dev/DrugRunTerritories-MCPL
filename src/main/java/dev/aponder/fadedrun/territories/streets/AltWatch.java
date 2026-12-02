/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Alt watch: remembers which accounts connect from the same address, as a salted hash (the address itself is never
 * stored). When a player joins from an address another account used in the last {@code days} days, staff with
 * {@code fadedrun.altwatch} are told (and whether they share a faction). {@code /alts <player>} lists linked
 * accounts. Referrals use {@link #linked} to refuse self-referrals.
 */
public final class AltWatch implements Listener, BasicCommand {

    /** Settings from streets.yml {@code alt-watch}. */
    public record Settings(boolean enabled, int days, boolean alertStaff) {
    }

    private static final long DAY = 86_400_000L;

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final byte[] salt;

    public AltWatch(DataStore store, Supplier<Settings> settings, FactionProvider factions, Messages messages,
                    Executor mainThread, Logger logger, Path dataFolder) {
        this.store = store;
        this.settings = settings;
        this.factions = factions;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        this.salt = loadSalt(dataFolder.resolve("altwatch.salt"), logger);
    }

    private static byte[] loadSalt(Path file, Logger logger) {
        try {
            if (Files.exists(file)) return HexFormat.of().parseHex(Files.readString(file).trim());
            byte[] s = new byte[32];
            new SecureRandom().nextBytes(s);
            Files.createDirectories(file.getParent());
            Files.writeString(file, HexFormat.of().formatHex(s));
            return s;
        } catch (Exception e) {
            logger.log(Level.WARNING, "Could not read or create altwatch.salt; alt watch uses a per-run salt", e);
            byte[] s = new byte[32];
            new SecureRandom().nextBytes(s);
            return s;
        }
    }

    /** Salted hash of the player's current address, or null when unknown. */
    public String hashOf(Player player) {
        InetSocketAddress a = player.getAddress();
        if (a == null || a.getAddress() == null) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            md.update(a.getAddress().getHostAddress().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Settings s = settings.get();
        if (!s.enabled()) return;
        Player player = event.getPlayer();
        String hash = hashOf(player);
        if (hash == null) return;
        UUID id = player.getUniqueId();
        String name = player.getName();
        String table = store.table("player_addresses");
        long now = System.currentTimeMillis();
        long since = now - s.days() * DAY;
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + table + " WHERE player = ? AND address_hash = ?")) {
                del.setString(1, id.toString());
                del.setString(2, hash);
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + table + " (player, address_hash, last_seen) VALUES (?, ?, ?)")) {
                ins.setString(1, id.toString());
                ins.setString(2, hash);
                ins.setLong(3, now);
                ins.executeUpdate();
            }
            List<UUID> others = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT player FROM " + table + " WHERE address_hash = ? AND player <> ? AND last_seen >= ?")) {
                ps.setString(1, hash);
                ps.setString(2, id.toString());
                ps.setLong(3, since);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) others.add(UUID.fromString(rs.getString(1)));
                }
            }
            return others;
        }).thenAccept(others -> {
            if (others.isEmpty() || !s.alertStaff()) return;
            mainThread.execute(() -> alert(id, name, others));
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Alt watch could not record " + name, t);
            return null;
        });
    }

    private void alert(UUID id, String name, List<UUID> others) {
        List<String> names = new ArrayList<>();
        boolean sameFaction = false;
        Optional<FactionRef> own = safeFaction(id);
        for (UUID o : others) {
            OfflinePlayer p = Bukkit.getOfflinePlayer(o);
            names.add(p.getName() == null ? o.toString().substring(0, 8) : p.getName());
            Optional<FactionRef> f = safeFaction(o);
            if (own.isPresent() && f.isPresent() && own.get().normal() && own.get().id().equals(f.get().id())) sameFaction = true;
        }
        String list = String.join(", ", names);
        logger.info("[AltWatch] " + name + " shares a connection with " + list + (sameFaction ? " (same faction)" : ""));
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission("fadedrun.altwatch")) {
                messages.send(staff, sameFaction ? "altwatch.alert-faction" : "altwatch.alert",
                        Messages.text("player", name), Messages.text("others", list));
            }
        }
    }

    private Optional<FactionRef> safeFaction(UUID id) {
        try {
            return factions.available() ? factions.factionOf(id) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Whether the two accounts have connected from the same address within the window. */
    public CompletableFuture<Boolean> linked(UUID a, UUID b) {
        Settings s = settings.get();
        if (!s.enabled()) return CompletableFuture.completedFuture(false);
        String table = store.table("player_addresses");
        long since = System.currentTimeMillis() - s.days() * DAY;
        return store.query(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + table + " x JOIN " + table
                    + " y ON x.address_hash = y.address_hash WHERE x.player = ? AND y.player = ? AND x.last_seen >= ? AND y.last_seen >= ?")) {
                ps.setString(1, a.toString());
                ps.setString(2, b.toString());
                ps.setLong(3, since);
                ps.setLong(4, since);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    /** Accounts linked to this one within the window. */
    public CompletableFuture<Set<UUID>> linkedTo(UUID player) {
        String table = store.table("player_addresses");
        long since = System.currentTimeMillis() - settings.get().days() * DAY;
        return store.query(c -> {
            Set<UUID> out = new LinkedHashSet<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT y.player FROM " + table + " x JOIN " + table
                    + " y ON x.address_hash = y.address_hash WHERE x.player = ? AND y.player <> ? AND y.last_seen >= ?")) {
                ps.setString(1, player.toString());
                ps.setString(2, player.toString());
                ps.setLong(3, since);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(UUID.fromString(rs.getString(1)));
                }
            }
            return out;
        });
    }

    // ------------------------------------------------------------------ /alts <player>

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (!sender.hasPermission("fadedrun.altwatch")) {
            messages.send(sender, "altwatch.no-permission");
            return;
        }
        if (args.length < 1) {
            messages.send(sender, "altwatch.usage");
            return;
        }
        @SuppressWarnings("deprecation")
        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[0]);
        if (target == null) {
            messages.send(sender, "altwatch.unknown", Messages.text("player", args[0]));
            return;
        }
        linkedTo(target.getUniqueId()).thenAccept(set -> mainThread.execute(() -> {
            if (set.isEmpty()) {
                messages.send(sender, "altwatch.none", Messages.text("player", args[0]));
                return;
            }
            List<String> names = new ArrayList<>();
            for (UUID u : set) {
                OfflinePlayer p = Bukkit.getOfflinePlayer(u);
                names.add(p.getName() == null ? u.toString().substring(0, 8) : p.getName());
            }
            messages.send(sender, "altwatch.list", Messages.text("player", args[0]), Messages.text("others", String.join(", ", names)),
                    Messages.text("days", settings.get().days()));
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Alt watch lookup failed", t);
            return null;
        });
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return List.of();
    }

    @Override
    public String permission() {
        return "fadedrun.altwatch";
    }
}
