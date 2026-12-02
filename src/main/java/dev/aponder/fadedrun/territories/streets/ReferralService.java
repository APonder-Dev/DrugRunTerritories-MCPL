/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.season.Rewards;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Referrals: a new player names who invited them with {@code /refer <player>} during their first
 * {@code max-hours-to-refer} hours. When the new player has played {@code hours-needed} hours, both get rewards: the new
 * player at once, the referrer at once if online, otherwise on their next join. Accounts that share a connection
 * ({@link AltWatch}) can't refer each other. {@code /referrals} shows how many players you brought in.
 */
public final class ReferralService implements Listener, BasicCommand {

    /** Settings from streets.yml {@code referrals}. */
    public record Settings(boolean enabled, double maxHoursToRefer, double hoursNeeded, List<String> newPlayerCommands,
                           List<String> referrerCommands) {
    }

    private final DataStore store;
    private final Supplier<Settings> settings;
    private final AltWatch alts;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;

    public ReferralService(DataStore store, Supplier<Settings> settings, AltWatch alts, Messages messages,
                           Executor mainThread, Logger logger) {
        this.store = store;
        this.settings = settings;
        this.alts = alts;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    static double hoursPlayed(Player p) {
        return p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20D / 3600D;
    }

    // ------------------------------------------------------------------ /refer, /referrals

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "referral.disabled");
            return;
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "referral.players-only");
            return;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("list") || args[0].equalsIgnoreCase("stats")) {
            stats(player);
            return;
        }
        refer(player, args[0], s);
    }

    private void refer(Player player, String name, Settings s) {
        if (hoursPlayed(player) > s.maxHoursToRefer()) {
            messages.send(player, "referral.too-late", Messages.text("hours", fmt(s.maxHoursToRefer())));
            return;
        }
        @SuppressWarnings("deprecation")
        OfflinePlayer referrer = Bukkit.getOfflinePlayerIfCached(name);
        if (referrer == null || (!referrer.hasPlayedBefore() && !referrer.isOnline())) {
            messages.send(player, "referral.unknown", Messages.text("player", name));
            return;
        }
        UUID newId = player.getUniqueId();
        UUID refId = referrer.getUniqueId();
        if (refId.equals(newId)) {
            messages.send(player, "referral.self");
            return;
        }
        String refName = referrer.getName() == null ? name : referrer.getName();
        alts.linked(newId, refId).thenCompose(linked -> {
            if (linked) return java.util.concurrent.CompletableFuture.completedFuture("alt");
            String table = store.table("referrals");
            return store.transaction(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + table + " WHERE referred = ?")) {
                    ps.setString(1, newId.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return "already";
                    }
                }
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + table
                        + " (referred, referrer, created_at, new_rewarded, referrer_rewarded) VALUES (?, ?, ?, 0, 0)")) {
                    ins.setString(1, newId.toString());
                    ins.setString(2, refId.toString());
                    ins.setLong(3, System.currentTimeMillis());
                    ins.executeUpdate();
                }
                return "ok";
            });
        }).thenAccept(result -> mainThread.execute(() -> {
            switch (result) {
                case "alt" -> messages.send(player, "referral.same-connection");
                case "already" -> messages.send(player, "referral.already");
                default -> {
                    messages.send(player, "referral.done", Messages.text("player", refName), Messages.text("hours", fmt(s.hoursNeeded())));
                    Player online = Bukkit.getPlayer(refId);
                    if (online != null) {
                        messages.send(online, "referral.named", Messages.text("player", player.getName()), Messages.text("hours", fmt(s.hoursNeeded())));
                    }
                }
            }
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Referral by " + player.getName() + " failed", t);
            return null;
        });
    }

    private void stats(Player player) {
        String table = store.table("referrals");
        UUID id = player.getUniqueId();
        store.query(c -> {
            int[] counts = new int[2];
            try (PreparedStatement ps = c.prepareStatement("SELECT new_rewarded FROM " + table + " WHERE referrer = ?")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) counts[rs.getInt(1) == 1 ? 0 : 1]++;
                }
            }
            return counts;
        }).thenAccept(counts -> mainThread.execute(() -> messages.send(player, "referral.stats",
                Messages.text("done", counts[0]), Messages.text("pending", counts[1]),
                Messages.text("hours", fmt(settings.get().hoursNeeded()))))).exceptionally(t -> {
            logger.log(Level.WARNING, "Referral stats failed", t);
            return null;
        });
    }

    // ------------------------------------------------------------------ rewards

    /** Runs every minute: pays referrals whose new player has played long enough. */
    public void tick() {
        Settings s = settings.get();
        if (!s.enabled()) return;
        List<UUID> ready = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (hoursPlayed(p) >= s.hoursNeeded()) ready.add(p.getUniqueId());
        }
        if (ready.isEmpty()) return;
        String table = store.table("referrals");
        store.transaction(c -> {
            List<UUID[]> paid = new ArrayList<>();
            for (UUID id : ready) {
                String referrer = null;
                try (PreparedStatement ps = c.prepareStatement("SELECT referrer FROM " + table + " WHERE referred = ? AND new_rewarded = 0")) {
                    ps.setString(1, id.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) referrer = rs.getString(1);
                    }
                }
                if (referrer == null) continue;
                try (PreparedStatement up = c.prepareStatement("UPDATE " + table + " SET new_rewarded = 1 WHERE referred = ?")) {
                    up.setString(1, id.toString());
                    up.executeUpdate();
                }
                paid.add(new UUID[] {id, UUID.fromString(referrer)});
            }
            return paid;
        }).thenAccept(paid -> mainThread.execute(() -> {
            for (UUID[] pair : paid) {
                Player np = Bukkit.getPlayer(pair[0]);
                OfflinePlayer ref = Bukkit.getOfflinePlayer(pair[1]);
                String refName = ref.getName() == null ? "?" : ref.getName();
                if (np != null) {
                    Rewards.run(s.newPlayerCommands(), np.getName(), logger);
                    messages.send(np, "referral.rewarded-new", Messages.text("player", refName));
                }
                Player online = Bukkit.getPlayer(pair[1]);
                if (online != null) payReferrer(online, np == null ? "?" : np.getName(), pair[0]);
            }
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Referral rewards failed", t);
            return null;
        });
    }

    /** Referrers who were offline when their referral finished get paid on their next join. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!settings.get().enabled()) return;
        Player player = event.getPlayer();
        String table = store.table("referrals");
        UUID id = player.getUniqueId();
        store.query(c -> {
            List<UUID> waiting = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT referred FROM " + table
                    + " WHERE referrer = ? AND new_rewarded = 1 AND referrer_rewarded = 0")) {
                ps.setString(1, id.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) waiting.add(UUID.fromString(rs.getString(1)));
                }
            }
            return waiting;
        }).thenAccept(waiting -> mainThread.execute(() -> {
            for (UUID referred : waiting) {
                OfflinePlayer np = Bukkit.getOfflinePlayer(referred);
                payReferrer(player, np.getName() == null ? "?" : np.getName(), referred);
            }
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Referral check for " + player.getName() + " failed", t);
            return null;
        });
    }

    private void payReferrer(Player referrer, String newName, UUID referred) {
        String table = store.table("referrals");
        store.transaction(c -> {
            try (PreparedStatement up = c.prepareStatement("UPDATE " + table
                    + " SET referrer_rewarded = 1 WHERE referred = ? AND referrer_rewarded = 0")) {
                up.setString(1, referred.toString());
                return up.executeUpdate();
            }
        }).thenAccept(changed -> mainThread.execute(() -> {
            if (changed == null || changed == 0 || !referrer.isOnline()) return;
            Rewards.run(settings.get().referrerCommands(), referrer.getName(), logger);
            messages.send(referrer, "referral.rewarded-referrer", Messages.text("player", newName));
        })).exceptionally(t -> {
            logger.log(Level.WARNING, "Referrer reward failed", t);
            return null;
        });
    }

    private static String fmt(double hours) {
        return hours == Math.rint(hours) ? String.valueOf((long) hours) : String.format(Locale.ROOT, "%.1f", hours);
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            List<String> out = new ArrayList<>(List.of("stats"));
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
            return out;
        }
        return List.of();
    }
}
