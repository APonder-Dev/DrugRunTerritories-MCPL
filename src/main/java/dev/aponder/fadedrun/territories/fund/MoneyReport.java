/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fund;

import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.storage.DataStore;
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
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

/**
 * Money supply watch: once a day it adds up every known player's balance (total money in circulation, how many
 * accounts hold money, and the share held by the richest 10) and stores a snapshot. {@code /moneyreport} shows the
 * last 8 days with day-on-day and week-on-week change, so inflation shows up early. Each Monday the weekly summary is
 * also written to the console log.
 */
public final class MoneyReport implements BasicCommand {

    record Snapshot(long day, double total, int accounts, double top10Share) {
    }

    private final DataStore store;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;

    public MoneyReport(DataStore store, Supplier<EconomyGateway> economy, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.economy = economy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    /** Takes today's snapshot if there isn't one yet. Main thread (reads balances through Vault). */
    public void snapshotIfDue() {
        EconomyGateway eco = economy.get();
        if (!eco.available()) return;
        long today = LocalDate.now().toEpochDay();
        String table = store.table("economy_snapshots");
        store.query(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + table + " WHERE day = ?")) {
                ps.setLong(1, today);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        }).thenAccept(exists -> {
            if (!exists) mainThread.execute(() -> take(today));
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Money report check failed", t);
            return null;
        });
    }

    private void take(long day) {
        EconomyGateway eco = economy.get();
        List<Double> balances = new ArrayList<>();
        for (OfflinePlayer p : Bukkit.getOfflinePlayers()) {
            double b = eco.balance(p.getUniqueId());
            if (b > 0 && !Double.isInfinite(b)) balances.add(b);
        }
        balances.sort(java.util.Comparator.reverseOrder());
        double total = 0;
        for (double b : balances) total += b;
        double top = 0;
        for (int i = 0; i < Math.min(10, balances.size()); i++) top += balances.get(i);
        Snapshot s = new Snapshot(day, total, balances.size(), total > 0 ? top / total : 0);
        String table = store.table("economy_snapshots");
        store.transaction(c -> {
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + table
                    + " (day, total, accounts, top10_share, created_at) VALUES (?, ?, ?, ?, ?)")) {
                ins.setLong(1, s.day());
                ins.setDouble(2, s.total());
                ins.setInt(3, s.accounts());
                ins.setDouble(4, s.top10Share());
                ins.setLong(5, System.currentTimeMillis());
                ins.executeUpdate();
            }
            return null;
        }).thenRun(() -> {
            if (LocalDate.ofEpochDay(day).getDayOfWeek() == java.time.DayOfWeek.MONDAY) {
                recent(8).thenAccept(rows -> logger.info("[MoneyReport] Money supply " + weekly(rows)));
            }
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not store the money snapshot", t);
            return null;
        });
    }

    private java.util.concurrent.CompletableFuture<List<Snapshot>> recent(int days) {
        String table = store.table("economy_snapshots");
        return store.query(c -> {
            List<Snapshot> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT day, total, accounts, top10_share FROM " + table
                    + " ORDER BY day DESC LIMIT " + days)) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new Snapshot(rs.getLong(1), rs.getDouble(2), rs.getInt(3), rs.getDouble(4)));
                }
            }
            return out;
        });
    }

    /** Percent change from {@code before} to {@code after}; 0 when there is no base. */
    static double change(double before, double after) {
        return before > 0 ? (after - before) / before * 100D : 0D;
    }

    private String weekly(List<Snapshot> rows) {
        if (rows.isEmpty()) return "no snapshots yet";
        Snapshot now = rows.get(0);
        Snapshot weekAgo = rows.size() >= 8 ? rows.get(7) : rows.get(rows.size() - 1);
        return String.format(Locale.ROOT, "%s across %d accounts (top 10 hold %.0f%%), %+.1f%% over %d day(s)",
                economy.get().format(now.total()), now.accounts(), now.top10Share() * 100, change(weekAgo.total(), now.total()),
                now.day() - weekAgo.day());
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (!sender.hasPermission("fadedrun.moneyreport")) {
            messages.send(sender, "moneyreport.no-permission");
            return;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("now")) {
            long today = LocalDate.now().toEpochDay();
            String table = store.table("economy_snapshots");
            store.transaction(c -> {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM " + table + " WHERE day = ?")) {
                    del.setLong(1, today);
                    del.executeUpdate();
                }
                return null;
            }).thenRun(() -> mainThread.execute(() -> {
                take(today);
                messages.send(sender, "moneyreport.taken");
            }));
            return;
        }
        recent(8).thenAccept(rows -> mainThread.execute(() -> {
            if (rows.isEmpty()) {
                messages.send(sender, "moneyreport.none");
                return;
            }
            EconomyGateway eco = economy.get();
            messages.send(sender, "moneyreport.header", Messages.text("summary", weekly(rows)));
            for (int i = 0; i < rows.size(); i++) {
                Snapshot s = rows.get(i);
                double day = i + 1 < rows.size() ? change(rows.get(i + 1).total(), s.total()) : 0;
                messages.send(sender, "moneyreport.line", Messages.text("date", LocalDate.ofEpochDay(s.day()).toString()),
                        Messages.text("total", eco.format(s.total())), Messages.text("accounts", s.accounts()),
                        Messages.text("change", String.format(Locale.ROOT, "%+.1f%%", day)),
                        Messages.text("top", String.format(Locale.ROOT, "%.0f%%", s.top10Share() * 100)));
            }
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Money report failed", t);
            return null;
        });
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return args.length <= 1 ? List.of("now") : List.of();
    }

    @Override
    public String permission() {
        return "fadedrun.moneyreport";
    }
}
