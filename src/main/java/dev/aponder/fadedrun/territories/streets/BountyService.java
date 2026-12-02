/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.api.KillDecision;
import dev.aponder.fadedrun.territories.api.LootKeyFactionPolicy;
import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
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
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

/**
 * Player bounties: {@code /bounty set <player> <amount>} puts money on someone's head (a tax is taken off the top as a
 * money sink). The next valid kill pays the whole bounty to the killer. A kill is valid when the Loot Key faction policy
 * allows it, so same-faction and allied kills never cash a bounty. Bounties above the outlaw threshold are announced.
 */
public final class BountyService implements Listener, BasicCommand {

    private final DataStore store;
    private final Supplier<EconomyGateway> economy;
    private final Supplier<StreetsSettings> settings;
    private final LootKeyFactionPolicy policy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final Map<UUID, Double> bounties = new ConcurrentHashMap<>();
    /** Called with the killer when a bounty is claimed (contract progress). */
    private volatile java.util.function.Consumer<UUID> onClaim = id -> { };

    public BountyService(DataStore store, Supplier<EconomyGateway> economy, Supplier<StreetsSettings> settings,
                         LootKeyFactionPolicy policy, Messages messages, Executor mainThread, Logger logger) {
        this.store = store;
        this.economy = economy;
        this.settings = settings;
        this.policy = policy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
    }

    /** Loads stored bounties in the background. */
    public void load() {
        String table = store.table("bounties");
        store.query(c -> {
            Map<UUID, Double> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT target, amount FROM " + table);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.put(UUID.fromString(rs.getString(1)), rs.getDouble(2));
                }
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> bounties.putAll(rows))).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not load bounties", t);
            return null;
        });
    }

    /** The {@code n}-th highest bounty (1-based), or {@code null}. */
    public Map.Entry<UUID, Double> top(int n) {
        List<Map.Entry<UUID, Double>> all = new ArrayList<>(bounties.entrySet());
        all.sort(Map.Entry.<UUID, Double>comparingByValue(Comparator.reverseOrder()));
        return n >= 1 && n <= all.size() ? all.get(n - 1) : null;
    }

    public void onClaim(java.util.function.Consumer<UUID> callback) {
        this.onClaim = callback == null ? id -> { } : callback;
    }

    /**
     * Adds a server-funded bounty (no tax, nobody pays), for example when a player reaches Most Wanted, and announces
     * it. The amount adds to any bounty already on the player.
     */
    public void addServerBounty(UUID target, String name, double amount) {
        if (!(amount > 0) || Double.isInfinite(amount)) return;
        double total = bountyOn(target) + amount;
        bounties.put(target, total);
        save(target, total);
        EconomyGateway eco = economy.get();
        Bukkit.getServer().sendMessage(messages.get("bounty.most-wanted", Messages.text("player", name),
                Messages.text("amount", eco.format(amount)), Messages.text("total", eco.format(total))));
    }

    /** Whether two players connect from the same address (an alt): such kills never cash a bounty. */
    static boolean sameAddress(Player a, Player b) {
        java.net.InetSocketAddress x = a.getAddress();
        java.net.InetSocketAddress y = b.getAddress();
        return x != null && y != null && x.getAddress() != null && x.getAddress().equals(y.getAddress());
    }

    public double bountyOn(UUID player) {
        return bounties.getOrDefault(player, 0D);
    }

    private void save(UUID target, double amount) {
        String table = store.table("bounties");
        store.transaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM " + table + " WHERE target = ?")) {
                del.setString(1, target.toString());
                del.executeUpdate();
            }
            if (amount > 0) {
                try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + table + " (target, amount, updated_at) VALUES (?, ?, ?)")) {
                    ins.setString(1, target.toString());
                    ins.setDouble(2, amount);
                    ins.setLong(3, System.currentTimeMillis());
                    ins.executeUpdate();
                }
            }
            return null;
        }).exceptionally(t -> {
            logger.log(Level.WARNING, "Could not save the bounty on " + target, t);
            return null;
        });
    }

    // ------------------------------------------------------------------ kills

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        double amount = bountyOn(victim.getUniqueId());
        if (killer == null || killer.equals(victim) || amount <= 0) {
            return;
        }
        KillDecision decision = policy.evaluate(killer.getUniqueId(), victim.getUniqueId(), victim.getLocation());
        if (!decision.allowed()) {
            return;
        }
        if (sameAddress(killer, victim)) {
            messages.send(killer, "bounty.same-address");
            logger.info("Bounty on " + victim.getName() + " not paid to " + killer.getName() + ": same IP address");
            return;
        }
        if (!economy.get().deposit(killer.getUniqueId(), amount)) {
            logger.warning("Could not pay the bounty on " + victim.getName() + " to " + killer.getName() + "; it stays open");
            return;
        }
        bounties.remove(victim.getUniqueId());
        save(victim.getUniqueId(), 0);
        onClaim.accept(killer.getUniqueId());
        String money = economy.get().format(amount);
        Bukkit.getServer().sendMessage(messages.get("bounty.claimed", Messages.text("killer", killer.getName()),
                Messages.text("victim", victim.getName()), Messages.text("amount", money)));
    }

    // ------------------------------------------------------------------ command

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "set", "add", "place" -> place(sender, args);
            case "check" -> check(sender, args);
            default -> list(sender);
        }
    }

    private void place(CommandSender sender, String[] args) {
        if (!(sender instanceof Player payer)) {
            messages.send(sender, "bounty.players-only");
            return;
        }
        if (args.length < 3) {
            messages.send(sender, "bounty.usage");
            return;
        }
        @SuppressWarnings("deprecation")
        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
        if (target == null || (!target.hasPlayedBefore() && !target.isOnline())) {
            messages.send(sender, "bounty.unknown-player", Messages.text("player", args[1]));
            return;
        }
        if (target.getUniqueId().equals(payer.getUniqueId())) {
            messages.send(sender, "bounty.self");
            return;
        }
        double amount;
        try {
            amount = Double.parseDouble(args[2].replace(",", ""));
        } catch (NumberFormatException e) {
            messages.send(sender, "bounty.usage");
            return;
        }
        StreetsSettings s = settings.get();
        EconomyGateway eco = economy.get();
        if (!(amount >= s.bountyMinimum()) || Double.isInfinite(amount)) {
            messages.send(sender, "bounty.too-small", Messages.text("amount", eco.format(s.bountyMinimum())));
            return;
        }
        if (!eco.has(payer.getUniqueId(), amount) || !eco.withdraw(payer.getUniqueId(), amount)) {
            messages.send(sender, "bounty.no-money", Messages.text("amount", eco.format(amount)));
            return;
        }
        double added = amount * (1D - s.bountyTax());
        double total = bountyOn(target.getUniqueId()) + added;
        bounties.put(target.getUniqueId(), total);
        save(target.getUniqueId(), total);
        String name = target.getName() == null ? args[1] : target.getName();
        messages.send(sender, "bounty.placed", Messages.text("player", name), Messages.text("amount", eco.format(added)),
                Messages.text("total", eco.format(total)));
        if (total >= s.outlawThreshold() && total - added < s.outlawThreshold()) {
            Bukkit.getServer().sendMessage(messages.get("bounty.outlaw", Messages.text("player", name), Messages.text("total", eco.format(total))));
        }
    }

    private void check(CommandSender sender, String[] args) {
        if (args.length < 2) {
            messages.send(sender, "bounty.usage");
            return;
        }
        @SuppressWarnings("deprecation")
        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
        double amount = target == null ? 0 : bountyOn(target.getUniqueId());
        messages.send(sender, "bounty.check", Messages.text("player", args[1]), Messages.text("amount", economy.get().format(amount)));
    }

    private void list(CommandSender sender) {
        List<Map.Entry<UUID, Double>> top = new ArrayList<>(bounties.entrySet());
        top.sort(Map.Entry.<UUID, Double>comparingByValue(Comparator.reverseOrder()));
        if (top.isEmpty()) {
            messages.send(sender, "bounty.none");
            return;
        }
        messages.send(sender, "bounty.header");
        for (int i = 0; i < Math.min(10, top.size()); i++) {
            OfflinePlayer p = Bukkit.getOfflinePlayer(top.get(i).getKey());
            messages.send(sender, "bounty.line", Messages.text("rank", i + 1), Messages.text("player", p.getName() == null ? "?" : p.getName()),
                    Messages.text("amount", economy.get().format(top.get(i).getValue())));
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            return List.of("list", "set", "check");
        }
        if (args.length == 2) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        }
        return List.of();
    }
}
