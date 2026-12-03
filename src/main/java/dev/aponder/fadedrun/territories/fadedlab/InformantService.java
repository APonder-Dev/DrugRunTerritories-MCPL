/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.streets.AltWatch;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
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
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * Informants ({@code /tip <player>}): standing near an informant spot, a player pays to tip off the Wardens. The target
 * gains Heat and every Warden on duty gets the target's rough position. The price depends on the target's rank (the
 * best matching group in {@code rank-costs}). Anonymous: the target only learns that someone talked. Refused for
 * yourself, your own faction, accounts that share a connection ({@link AltWatch}), staff with
 * {@code fadedlab.heat.exempt} and Wardens on duty. Spots are set in game with {@code /tip setspot} and kept in
 * {@code informants.yml}.
 */
public final class InformantService implements BasicCommand {

    /** Settings from streets.yml {@code informants}. */
    public record Settings(boolean enabled, double range, double heat, int accuracy, long tipperCooldownMs, long targetCooldownMs,
                           double baseCost, Map<String, Double> rankCosts) {
    }

    private final FactionProvider factions;
    private final Supplier<Settings> settings;
    private final Supplier<EconomyGateway> economy;
    private final AltWatch alts;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final File file;
    private final List<Location> spots = new ArrayList<>();
    private final Map<UUID, Long> tipperUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> targetUntil = new ConcurrentHashMap<>();

    InformantService(FactionProvider factions, Supplier<Settings> settings, Supplier<EconomyGateway> economy, AltWatch alts,
                     Messages messages, Executor mainThread, Logger logger, File dataFolder) {
        this.factions = factions;
        this.settings = settings;
        this.economy = economy;
        this.alts = alts;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        this.file = new File(dataFolder, "informants.yml");
        loadSpots();
    }

    // ------------------------------------------------------------------ spots

    private void loadSpots() {
        spots.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (Map<?, ?> m : y.getMapList("spots")) {
            World w = Bukkit.getWorld(String.valueOf(m.get("world")));
            if (w == null) continue;
            spots.add(new Location(w, num(m.get("x")), num(m.get("y")), num(m.get("z"))));
        }
    }

    private static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    private void saveSpots() {
        YamlConfiguration y = new YamlConfiguration();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Location l : spots) {
            list.add(Map.of("world", l.getWorld().getName(), "x", l.getBlockX() + 0.5, "y", (double) l.getBlockY(), "z", l.getBlockZ() + 0.5));
        }
        y.set("spots", list);
        try {
            y.save(file);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not save informants.yml", e);
        }
    }

    private boolean nearSpot(Player p, double range) {
        if (spots.isEmpty()) loadSpots(); // worlds may load after us
        Location at = p.getLocation();
        for (Location s : spots) {
            if (s.getWorld().equals(at.getWorld()) && s.distanceSquared(at) <= range * range) return true;
        }
        return false;
    }

    /** The tip price against this target: the best matching group in rank-costs, otherwise the base cost. */
    double costFor(Player target, Settings s) {
        double best = -1;
        for (Map.Entry<String, Double> e : s.rankCosts().entrySet()) {
            if (e.getValue() > best && target.hasPermission("group." + e.getKey())) best = e.getValue();
        }
        return best < 0 ? s.baseCost() : best;
    }

    // ------------------------------------------------------------------ /tip

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (args.length >= 1 && (args[0].equalsIgnoreCase("setspot") || args[0].equalsIgnoreCase("removespot"))) {
            admin(sender, args[0].toLowerCase(Locale.ROOT));
            return;
        }
        if (!s.enabled()) {
            messages.send(sender, "informant.disabled");
            return;
        }
        if (!(sender instanceof Player tipper)) {
            messages.send(sender, "informant.players-only");
            return;
        }
        if (args.length < 1) {
            messages.send(tipper, "informant.usage");
            return;
        }
        if (!nearSpot(tipper, s.range())) {
            messages.send(tipper, "informant.no-informant");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            messages.send(tipper, "informant.not-online", Messages.text("player", args[0]));
            return;
        }
        if (target.equals(tipper)) {
            messages.send(tipper, "informant.self");
            return;
        }
        if (target.hasPermission("fadedlab.heat.exempt") || FadedLabAPI.isOnDuty(target)) {
            messages.send(tipper, "informant.untouchable", Messages.text("player", target.getName()));
            return;
        }
        Optional<FactionRef> mine = factions.factionOf(tipper.getUniqueId());
        Optional<FactionRef> theirs = factions.factionOf(target.getUniqueId());
        if (mine.isPresent() && theirs.isPresent() && mine.get().normal() && mine.get().id().equals(theirs.get().id())) {
            messages.send(tipper, "informant.own-faction");
            return;
        }
        long now = System.currentTimeMillis();
        Long tu = tipperUntil.get(tipper.getUniqueId());
        if (tu != null && tu > now) {
            messages.send(tipper, "informant.cooldown", Messages.text("time", minutes(tu - now)));
            return;
        }
        Long gu = targetUntil.get(target.getUniqueId());
        if (gu != null && gu > now) {
            messages.send(tipper, "informant.target-cooldown", Messages.text("player", target.getName()), Messages.text("time", minutes(gu - now)));
            return;
        }
        EconomyGateway eco = economy.get();
        double cost = costFor(target, s);
        if (eco == null || !eco.available() || !eco.has(tipper.getUniqueId(), cost)) {
            messages.send(tipper, "informant.no-money", Messages.text("price", eco == null ? String.valueOf(cost) : eco.format(cost)));
            return;
        }
        UUID tipperId = tipper.getUniqueId();
        UUID targetId = target.getUniqueId();
        alts.linked(tipperId, targetId).thenAccept(linked -> mainThread.execute(() -> {
            Player t = Bukkit.getPlayer(targetId);
            Player p = Bukkit.getPlayer(tipperId);
            if (p == null) return;
            if (linked) {
                messages.send(p, "informant.same-connection");
                return;
            }
            if (t == null) {
                messages.send(p, "informant.not-online", Messages.text("player", args[0]));
                return;
            }
            if (!eco.withdraw(tipperId, cost)) {
                messages.send(p, "informant.no-money", Messages.text("price", eco.format(cost)));
                return;
            }
            long at = System.currentTimeMillis();
            tipperUntil.put(tipperId, at + s.tipperCooldownMs());
            targetUntil.put(targetId, at + s.targetCooldownMs());
            FadedLabAPI.addHeat(t, s.heat(), "tip-off");
            messages.send(p, "informant.done", Messages.text("player", t.getName()), Messages.text("price", eco.format(cost)));
            messages.send(t, "informant.target");
            Location l = t.getLocation();
            int acc = Math.max(1, s.accuracy());
            String x = String.valueOf(Math.round(l.getX() / acc) * acc);
            String z = String.valueOf(Math.round(l.getZ() / acc) * acc);
            boolean anyWarden = false;
            for (Player w : Bukkit.getOnlinePlayers()) {
                if (FadedLabAPI.isOnDuty(w)) {
                    anyWarden = true;
                    messages.send(w, "informant.warden", Messages.text("player", t.getName()), Messages.text("x", x),
                            Messages.text("z", z), Messages.text("world", l.getWorld().getName()));
                }
            }
            if (!anyWarden) {
                try {
                    FadedLabAPI.dispatchPatrol(t, "tip"); // no Warden on duty: an NPC patrol answers the tip
                } catch (LinkageError ignored) {
                    // older FadedLab without patrols
                }
            }
        })).exceptionally(e -> {
            logger.log(Level.WARNING, "Tip-off failed", e);
            return null;
        });
    }

    private void admin(CommandSender sender, String sub) {
        if (!sender.hasPermission("fadedrun.informants.admin")) {
            messages.send(sender, "informant.no-permission");
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "informant.players-only");
            return;
        }
        if (sub.equals("setspot")) {
            spots.add(p.getLocation());
            saveSpots();
            messages.send(p, "informant.spot-set", Messages.text("count", spots.size()));
            return;
        }
        boolean removed = spots.removeIf(l -> l.getWorld().equals(p.getWorld()) && l.distanceSquared(p.getLocation()) <= 25);
        if (removed) saveSpots();
        messages.send(p, removed ? "informant.spot-removed" : "informant.spot-none", Messages.text("count", spots.size()));
    }

    private static String minutes(long ms) {
        long m = Math.max(1, (ms + 59_999) / 60_000);
        return m + "m";
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length > 1) return List.of();
        List<String> out = new ArrayList<>();
        Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        if (source.getSender().hasPermission("fadedrun.informants.admin")) {
            out.add("setspot");
            out.add("removespot");
        }
        return out;
    }
}
