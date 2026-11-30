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
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * The Season Fund: a community goal. Players chip in money ({@code /fund give}), and legacy challenge fees are added
 * by console ({@code /fund add}). When the fund reaches its goal, the completion commands run (server-wide boosts),
 * everyone is told, and the fund starts over. Money put in is a sink: nobody gets it back.
 */
public final class SeasonFund implements BasicCommand {

    /** Settings from {@code fund.yml}. */
    public record Settings(boolean enabled, double goal, double minimum, List<String> onComplete) {
        public static Settings from(ConfigurationSection c) {
            return new Settings(c.getBoolean("enabled", true), Math.max(1, c.getDouble("goal", 5_000_000)),
                    Math.max(1, c.getDouble("minimum", 1000)), c.getStringList("on-complete"));
        }
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final Supplier<EconomyGateway> economy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private volatile double amount;
    private volatile int completions;
    private volatile boolean loaded;

    public SeasonFund(DataStore store, Supplier<Settings> settings, Supplier<EconomyGateway> economy, Messages messages,
                      Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.economy = economy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    public void load() {
        String meta = store.table("family_meta");
        store.query(c -> {
            double[] out = {0, 0};
            try (PreparedStatement ps = c.prepareStatement("SELECT meta_key, meta_value FROM " + meta + " WHERE meta_key IN ('fund', 'fund_completions')");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(1).equals("fund")) out[0] = Double.parseDouble(rs.getString(2));
                    else out[1] = Double.parseDouble(rs.getString(2));
                }
            }
            return out;
        }).thenAccept(v -> mainThread.execute(() -> {
            amount = v[0];
            completions = (int) v[1];
            loaded = true;
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not load the Season Fund", t);
            return null;
        });
    }

    private void save() {
        String meta = store.table("family_meta");
        double a = amount;
        int n = completions;
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + meta + " WHERE meta_key IN ('fund', 'fund_completions')")) {
                del.executeUpdate();
            }
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + meta + " (meta_key, meta_value) VALUES (?, ?)")) {
                ins.setString(1, "fund");
                ins.setString(2, Double.toString(a));
                ins.executeUpdate();
                ins.setString(1, "fund_completions");
                ins.setString(2, Integer.toString(n));
                ins.executeUpdate();
            }
            return null;
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not save the Season Fund", t);
            return null;
        });
    }

    public double amount() {
        return amount;
    }

    public double goal() {
        return settings.get().goal();
    }

    public int completions() {
        return completions;
    }

    /** Adds money that was already taken from someone (or a challenge fee). */
    public void add(double value) {
        if (!loaded || !(value > 0)) return;
        Settings s = settings.get();
        double next = amount + value;
        while (next >= s.goal()) {
            next -= s.goal();
            completions++;
            complete();
        }
        amount = next;
        save();
    }

    private void complete() {
        Bukkit.getServer().sendMessage(messages.get("fund.completed", Messages.text("goal", economy.get().format(settings.get().goal()))));
        for (String raw : settings.get().onComplete()) {
            String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Season Fund command failed: " + cmd, e);
            }
        }
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled() || !loaded) {
            messages.send(sender, "fund.disabled");
            return;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        EconomyGateway eco = economy.get();
        switch (sub) {
            case "give", "donate" -> {
                if (!(sender instanceof Player p)) {
                    messages.send(sender, "fund.players-only");
                    return;
                }
                double value;
                try {
                    value = args.length < 2 ? -1 : Double.parseDouble(args[1].replace(",", ""));
                } catch (NumberFormatException e) {
                    value = -1;
                }
                if (!(value >= s.minimum()) || Double.isInfinite(value)) {
                    messages.send(sender, "fund.usage", Messages.text("minimum", eco.format(s.minimum())));
                    return;
                }
                if (!eco.has(p.getUniqueId(), value) || !eco.withdraw(p.getUniqueId(), value)) {
                    messages.send(sender, "fund.no-money", Messages.text("amount", eco.format(value)));
                    return;
                }
                messages.send(sender, "fund.thanks", Messages.text("amount", eco.format(value)));
                add(value);
            }
            case "add" -> {
                if (!sender.hasPermission("fadedrun.fund.admin")) {
                    messages.send(sender, "fund.no-permission");
                    return;
                }
                try {
                    add(Double.parseDouble(args[1]));
                } catch (RuntimeException e) {
                    messages.send(sender, "fund.usage", Messages.text("minimum", eco.format(s.minimum())));
                }
            }
            default -> messages.send(sender, "fund.status", Messages.text("amount", eco.format(amount)),
                    Messages.text("goal", eco.format(s.goal())), Messages.text("percent", percent()),
                    Messages.text("completions", completions));
        }
    }

    public int percent() {
        return (int) Math.min(100, Math.floor(amount / settings.get().goal() * 100));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return args.length <= 1 ? List.of("status", "give") : List.of();
    }
}
