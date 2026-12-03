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
import java.sql.Statement;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Player reports and appeals, with a staff queue.
 * <ul>
 *   <li>{@code /report <player> <reason>}: files a report (with where the reporter stood). Staff online with
 *       {@code fadedrun.reports} are told at once; staff who join see how many are open.</li>
 *   <li>{@code /appeal <message>}: asks staff to look at a punishment (a mute, a jail, a warning). Banned players can't
 *       join, so ban appeals belong on Discord or the website.</li>
 *   <li>{@code /reports [list|info|claim|close|tp]}: the staff queue. Closing tells the player who filed it, at once or
 *       on their next join.</li>
 * </ul>
 */
public final class ReportService implements Listener {

    /** Settings from streets.yml {@code reports}. */
    public record Settings(boolean enabled, long cooldownMs, int maxOpenPerPlayer, int minReasonLength) {
    }

    record Ticket(long id, String type, UUID reporter, UUID target, String reason, long created, String status, UUID staff,
                  String note, String world, double x, double y, double z) {
    }

    private static final String STAFF = "fadedrun.reports";

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final Map<UUID, Long> lastFiled = new ConcurrentHashMap<>();

    public ReportService(DataStore store, Supplier<Settings> settings, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    private String table() {
        return store.table("reports");
    }

    private static String nameOf(UUID id) {
        if (id == null) return "-";
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? id.toString().substring(0, 8) : n;
    }

    private void staffAlert(String key, Object... pairs) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.hasPermission(STAFF)) continue;
            List<net.kyori.adventure.text.minimessage.tag.resolver.TagResolver> r = new ArrayList<>();
            for (int i = 0; i + 1 < pairs.length; i += 2) r.add(Messages.text(String.valueOf(pairs[i]), pairs[i + 1]));
            messages.send(p, key, r.toArray(new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0]));
        }
    }

    // ------------------------------------------------------------------ filing

    /** The /report command. */
    public BasicCommand reportCommand() {
        return new BasicCommand() {
            @Override
            public void execute(CommandSourceStack source, String[] args) {
                CommandSender sender = source.getSender();
                if (!(sender instanceof Player p)) {
                    messages.send(sender, "report.players-only");
                    return;
                }
                if (args.length < 2) {
                    messages.send(p, "report.usage");
                    return;
                }
                @SuppressWarnings("deprecation")
                OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[0]);
                if (target == null) {
                    messages.send(p, "report.unknown", Messages.text("player", args[0]));
                    return;
                }
                if (target.getUniqueId().equals(p.getUniqueId())) {
                    messages.send(p, "report.self");
                    return;
                }
                file(p, "REPORT", target.getUniqueId(), String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)));
            }

            @Override
            public Collection<String> suggest(CommandSourceStack source, String[] args) {
                return args.length <= 1 ? Bukkit.getOnlinePlayers().stream().map(Player::getName).toList() : List.of();
            }
        };
    }

    /** The /appeal command. */
    public BasicCommand appealCommand() {
        return (source, args) -> {
            CommandSender sender = source.getSender();
            if (!(sender instanceof Player p)) {
                messages.send(sender, "report.players-only");
                return;
            }
            if (args.length < 1) {
                messages.send(p, "report.appeal-usage");
                return;
            }
            file(p, "APPEAL", null, String.join(" ", args));
        };
    }

    private void file(Player p, String type, UUID target, String reason) {
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(p, "report.disabled");
            return;
        }
        if (reason.trim().length() < s.minReasonLength()) {
            messages.send(p, "report.too-short", Messages.text("min", s.minReasonLength()));
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastFiled.get(p.getUniqueId());
        if (last != null && now - last < s.cooldownMs() && !p.hasPermission(STAFF)) {
            messages.send(p, "report.cooldown", Messages.text("seconds", (s.cooldownMs() - (now - last) + 999) / 1000));
            return;
        }
        String clean = reason.length() > 500 ? reason.substring(0, 500) : reason;
        Location l = p.getLocation();
        UUID id = p.getUniqueId();
        String t = table();
        store.transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + t + " WHERE reporter = ? AND status <> 'CLOSED'")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getInt(1) >= s.maxOpenPerPlayer()) return -1L;
                }
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + t + " (type, reporter, target, reason, created_at, status,"
                    + " world, x, y, z, notified) VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, 0)", Statement.RETURN_GENERATED_KEYS)) {
                ins.setString(1, type);
                ins.setString(2, id.toString());
                ins.setString(3, target == null ? null : target.toString());
                ins.setString(4, clean);
                ins.setLong(5, now);
                ins.setString(6, l.getWorld().getName());
                ins.setDouble(7, l.getX());
                ins.setDouble(8, l.getY());
                ins.setDouble(9, l.getZ());
                ins.executeUpdate();
                try (ResultSet keys = ins.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : 0L;
                }
            }
        }).thenAccept(ticket -> mainThread.execute(() -> {
            if (ticket < 0) {
                messages.send(p, "report.too-many", Messages.text("max", s.maxOpenPerPlayer()));
                return;
            }
            lastFiled.put(id, now);
            messages.send(p, type.equals("APPEAL") ? "report.appeal-filed" : "report.filed", Messages.text("id", ticket));
            if (type.equals("APPEAL")) {
                staffAlert("report.staff-new-appeal", "id", ticket, "player", p.getName(), "reason", clean);
            } else {
                staffAlert("report.staff-new", "id", ticket, "player", p.getName(), "target", nameOf(target), "reason", clean);
            }
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not file a report", e);
            mainThread.execute(() -> messages.send(p, "report.failed"));
            return null;
        });
    }

    // ------------------------------------------------------------------ the staff queue

    /** The /reports command. */
    public BasicCommand staffCommand() {
        return new BasicCommand() {
            @Override
            public void execute(CommandSourceStack source, String[] args) {
                CommandSender sender = source.getSender();
                String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
                long id = -1;
                if (args.length >= 2) {
                    try {
                        id = Long.parseLong(args[1].replace("#", ""));
                    } catch (NumberFormatException ignored) {
                        // stays -1
                    }
                }
                switch (sub) {
                    case "list", "open" -> list(sender);
                    case "info" -> withTicket(sender, id, t -> info(sender, t));
                    case "claim" -> withTicket(sender, id, t -> claim(sender, t));
                    case "close" -> withTicket(sender, id, t -> close(sender, t,
                            args.length >= 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)) : ""));
                    case "tp" -> withTicket(sender, id, t -> {
                        World w = Bukkit.getWorld(t.world() == null ? "" : t.world());
                        if (!(sender instanceof Player p) || w == null) {
                            messages.send(sender, "report.no-location");
                            return;
                        }
                        p.teleport(new Location(w, t.x(), t.y(), t.z()));
                        messages.send(p, "report.teleported", Messages.text("id", t.id()));
                    });
                    default -> messages.send(sender, "report.staff-usage");
                }
            }

            @Override
            public Collection<String> suggest(CommandSourceStack source, String[] args) {
                return args.length <= 1 ? List.of("list", "info", "claim", "close", "tp") : List.of();
            }

            @Override
            public String permission() {
                return STAFF;
            }
        };
    }

    private void withTicket(CommandSender sender, long id, java.util.function.Consumer<Ticket> then) {
        if (id < 0) {
            messages.send(sender, "report.staff-usage");
            return;
        }
        String t = table();
        store.query(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT id, type, reporter, target, reason, created_at, status, staff, note,"
                    + " world, x, y, z FROM " + t + " WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? read(rs) : null;
                }
            }
        }).thenAccept(ticket -> mainThread.execute(() -> {
            if (ticket == null) messages.send(sender, "report.not-found", Messages.text("id", id));
            else then.accept(ticket);
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Report lookup failed", e);
            return null;
        });
    }

    private static Ticket read(ResultSet rs) throws java.sql.SQLException {
        String target = rs.getString(4);
        String staff = rs.getString(8);
        return new Ticket(rs.getLong(1), rs.getString(2), UUID.fromString(rs.getString(3)), target == null ? null : UUID.fromString(target),
                rs.getString(5), rs.getLong(6), rs.getString(7), staff == null ? null : UUID.fromString(staff), rs.getString(9),
                rs.getString(10), rs.getDouble(11), rs.getDouble(12), rs.getDouble(13));
    }

    private void list(CommandSender sender) {
        String t = table();
        store.query(c -> {
            List<Ticket> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, type, reporter, target, reason, created_at, status, staff, note,"
                    + " world, x, y, z FROM " + t + " WHERE status <> 'CLOSED' ORDER BY id LIMIT 15")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(read(rs));
                }
            }
            return out;
        }).thenAccept(open -> mainThread.execute(() -> {
            if (open.isEmpty()) {
                messages.send(sender, "report.queue-empty");
                return;
            }
            messages.send(sender, "report.queue-header", Messages.text("count", open.size()));
            for (Ticket k : open) {
                String who = k.type().equals("APPEAL") ? "appeal" : nameOf(k.target());
                String state = k.staff() == null ? "open" : "claimed by " + nameOf(k.staff());
                messages.send(sender, "report.queue-line", Messages.text("id", k.id()), Messages.text("reporter", nameOf(k.reporter())),
                        Messages.text("target", who), Messages.text("reason", shorten(k.reason())), Messages.text("state", state));
            }
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Report list failed", e);
            return null;
        });
    }

    private static String shorten(String s) {
        return s.length() > 40 ? s.substring(0, 39) + "…" : s;
    }

    private void info(CommandSender sender, Ticket k) {
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(k.created()));
        messages.send(sender, "report.info", Messages.text("id", k.id()), Messages.text("type", k.type().toLowerCase(Locale.ROOT)),
                Messages.text("reporter", nameOf(k.reporter())), Messages.text("target", k.target() == null ? "-" : nameOf(k.target())),
                Messages.text("reason", k.reason()), Messages.text("when", when), Messages.text("status", k.status().toLowerCase(Locale.ROOT)),
                Messages.text("staff", nameOf(k.staff())), Messages.text("note", k.note() == null ? "-" : k.note()));
    }

    private void claim(CommandSender sender, Ticket k) {
        if (!(sender instanceof Player p)) {
            messages.send(sender, "report.players-only");
            return;
        }
        if (k.status().equals("CLOSED")) {
            messages.send(p, "report.already-closed", Messages.text("id", k.id()));
            return;
        }
        update(k.id(), "CLAIMED", p.getUniqueId(), null, false, () -> {
            messages.send(p, "report.claimed", Messages.text("id", k.id()));
            staffAlert("report.staff-claimed", "id", k.id(), "staff", p.getName());
        });
    }

    private void close(CommandSender sender, Ticket k, String note) {
        if (k.status().equals("CLOSED")) {
            messages.send(sender, "report.already-closed", Messages.text("id", k.id()));
            return;
        }
        UUID staff = sender instanceof Player p ? p.getUniqueId() : k.staff();
        Player reporter = Bukkit.getPlayer(k.reporter());
        update(k.id(), "CLOSED", staff, note.isBlank() ? null : note, reporter != null, () -> {
            messages.send(sender, "report.closed", Messages.text("id", k.id()));
            if (reporter != null) tellClosed(reporter, k.id(), note);
        });
    }

    private void update(long id, String status, UUID staff, String note, boolean notified, Runnable after) {
        String t = table();
        store.transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE " + t + " SET status = ?, staff = ?, note = COALESCE(?, note),"
                    + " closed_at = ?, notified = ? WHERE id = ?")) {
                ps.setString(1, status);
                ps.setString(2, staff == null ? null : staff.toString());
                ps.setString(3, note);
                ps.setLong(4, status.equals("CLOSED") ? System.currentTimeMillis() : 0L);
                ps.setInt(5, notified || !status.equals("CLOSED") ? 1 : 0);
                ps.setLong(6, id);
                ps.executeUpdate();
            }
            return null;
        }).thenRun(() -> mainThread.execute(after)).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not update report #" + id, e);
            return null;
        });
    }

    private void tellClosed(Player p, long id, String note) {
        messages.send(p, note == null || note.isBlank() ? "report.your-closed" : "report.your-closed-note",
                Messages.text("id", id), Messages.text("note", note == null ? "" : note));
    }

    // ------------------------------------------------------------------ joins

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!settings.get().enabled()) return;
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        boolean staff = p.hasPermission(STAFF);
        String t = table();
        store.transaction(c -> {
            List<Object[]> closed = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, note FROM " + t + " WHERE reporter = ? AND status = 'CLOSED' AND notified = 0")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) closed.add(new Object[] {rs.getLong(1), rs.getString(2)});
                }
            }
            if (!closed.isEmpty()) {
                try (PreparedStatement up = c.prepareStatement("UPDATE " + t + " SET notified = 1 WHERE reporter = ? AND status = 'CLOSED'")) {
                    up.setString(1, id.toString());
                    up.executeUpdate();
                }
            }
            int open = 0;
            if (staff) {
                try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + t + " WHERE status <> 'CLOSED'");
                     ResultSet rs = ps.executeQuery()) {
                    open = rs.next() ? rs.getInt(1) : 0;
                }
            }
            return new Object[] {closed, open};
        }).thenAccept(r -> mainThread.execute(() -> {
            if (!p.isOnline()) return;
            @SuppressWarnings("unchecked") List<Object[]> closed = (List<Object[]>) r[0];
            for (Object[] c : closed) tellClosed(p, (Long) c[0], (String) c[1]);
            int open = (Integer) r[1];
            if (open > 0) messages.send(p, "report.staff-join", Messages.text("count", open));
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Report check on join failed", e);
            return null;
        });
    }
}
