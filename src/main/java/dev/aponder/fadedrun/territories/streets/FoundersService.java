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
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Season Founders: staff open the window at launch ({@code /founders start}); for the next {@code window-days} days,
 * everyone who joins gets the {@code grant} commands once (FadedRun: the founder LuckPerms group, with its tag and
 * cosmetics). Players already holding {@code fadedrun.founder} are skipped. The start time is stored, so restarts keep
 * the window.
 */
public final class FoundersService implements Listener, BasicCommand {

    /** Settings from {@code streets.yml} {@code founders}. */
    public record Settings(boolean enabled, int windowDays, List<String> grant) {
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private volatile long startedAt;

    public FoundersService(DataStore store, Supplier<Settings> settings, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    public void load() {
        String meta = store.table("family_meta");
        store.query(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT meta_value FROM " + meta + " WHERE meta_key = 'founders_start'");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Long.parseLong(rs.getString(1)) : 0L;
            }
        }).thenAccept(v -> mainThread.execute(() -> startedAt = v)).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not load the founders window", t);
            return null;
        });
    }

    private void save(long value) {
        String meta = store.table("family_meta");
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + meta + " WHERE meta_key = 'founders_start'")) {
                del.executeUpdate();
            }
            if (value > 0) {
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + meta + " (meta_key, meta_value) VALUES ('founders_start', ?)")) {
                    ins.setString(1, Long.toString(value));
                    ins.executeUpdate();
                }
            }
            return null;
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not save the founders window", t);
            return null;
        });
    }

    private long endsAt() {
        return startedAt <= 0 ? 0 : startedAt + settings.get().windowDays() * 86_400_000L;
    }

    /** Whether the founders window is open right now. */
    public boolean open() {
        long now = System.currentTimeMillis();
        return settings.get().enabled() && startedAt > 0 && now >= startedAt && now < endsAt();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        grant(event.getPlayer());
    }

    private void grant(Player p) {
        if (!open() || p.hasPermission("fadedrun.founder")) return;
        for (String raw : settings.get().grant()) {
            String cmd = raw.replace("%player%", p.getName());
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Founder command failed: " + cmd, e);
            }
        }
        messages.send(p, "founders.welcome");
    }

    private static String date(long ms) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms));
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        if (!sub.equals("status") && !sender.hasPermission("fadedrun.founders.admin")) {
            messages.send(sender, "founders.no-permission");
            return;
        }
        switch (sub) {
            case "start" -> {
                startedAt = System.currentTimeMillis();
                save(startedAt);
                messages.send(sender, "founders.started", Messages.text("until", date(endsAt())));
                for (Player p : Bukkit.getOnlinePlayers()) {
                    grant(p);
                }
            }
            case "stop" -> {
                startedAt = 0;
                save(0);
                messages.send(sender, "founders.stopped");
            }
            default -> {
                if (open()) {
                    messages.send(sender, "founders.open", Messages.text("until", date(endsAt())));
                } else if (startedAt > 0) {
                    messages.send(sender, "founders.closed", Messages.text("until", date(endsAt())));
                } else {
                    messages.send(sender, "founders.not-started");
                }
            }
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return args.length <= 1 ? List.of("status", "start", "stop") : List.of();
    }
}
