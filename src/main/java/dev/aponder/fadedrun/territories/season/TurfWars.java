/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.territory.CaptureEvent;
import dev.aponder.fadedrun.territories.territory.CaptureListener;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.territory.TerritoryType;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Turf Wars: scheduled windows (the Season 4 clash feel) when territory fights count for more. During a war, captures,
 * defences and kills in the war worlds score points for the faction; captures pay extra rewards and count double for
 * Street Rep and Family Wars. When the window ends, the top three factions' online members and every player who took
 * part are rewarded. A war that is running when the server stops simply ends without rewards.
 */
public final class TurfWars implements Listener, BasicCommand, CaptureListener {

    /** Settings from turfwars.yml. */
    public record Settings(boolean enabled, ZoneId zone, List<LocalTime> times, int minutes, List<String> worlds,
                           double capturePoints, double defensePoints, double killPoints, double captureMultiplier,
                           List<String> captureBonus, List<List<String>> placeRewards, List<String> participation,
                           double participationMin, List<String> startCommands, List<String> endCommands) {

        public static Settings from(ConfigurationSection c) {
            List<LocalTime> times = new ArrayList<>();
            for (String t : c.getStringList("times")) {
                try {
                    times.add(LocalTime.parse(t.length() == 4 ? "0" + t : t));
                } catch (RuntimeException ignored) {
                    // bad time: skipped
                }
            }
            times.sort(null);
            ZoneId zone;
            try {
                String z = c.getString("timezone", "");
                zone = z == null || z.isBlank() ? ZoneId.systemDefault() : ZoneId.of(z);
            } catch (RuntimeException e) {
                zone = ZoneId.systemDefault();
            }
            List<List<String>> places = new ArrayList<>();
            for (String k : List.of("first", "second", "third")) places.add(List.copyOf(c.getStringList("rewards." + k)));
            return new Settings(c.getBoolean("enabled", true), zone, List.copyOf(times), Math.max(5, c.getInt("duration-minutes", 30)),
                    List.copyOf(c.getStringList("worlds")), c.getDouble("points.capture", 10), c.getDouble("points.defense", 5),
                    c.getDouble("points.kill", 1), Math.max(1, c.getDouble("capture-multiplier", 2)),
                    List.copyOf(c.getStringList("capture-bonus")), List.copyOf(places),
                    List.copyOf(c.getStringList("rewards.participation")), Math.max(0, c.getDouble("rewards.participation-min-points", 1)),
                    List.copyOf(c.getStringList("start-commands")), List.copyOf(c.getStringList("end-commands")));
        }
    }

    private static volatile TurfWars instance;

    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Messages messages;
    private final Logger logger;
    private final Map<String, Double> factionPoints = new ConcurrentHashMap<>();
    private final Map<UUID, Double> playerPoints = new ConcurrentHashMap<>();
    private final Map<String, Long> lastKill = new HashMap<>();
    private volatile long endsAt;     // 0 = no war
    private volatile long lastStartKey = -1;
    private BossBar bar;

    public TurfWars(Supplier<Settings> settings, FactionProvider factions, Messages messages, Logger logger) {
        this.settings = settings;
        this.factions = factions;
        this.messages = messages;
        this.logger = logger;
        instance = this;
    }

    /** Multiplier for capture rewards in other systems (Street Rep, Family Wars): 1 outside a war. */
    public static double captureMultiplier() {
        TurfWars t = instance;
        return t != null && t.active() ? t.settings.get().captureMultiplier() : 1;
    }

    public boolean active() {
        return endsAt > System.currentTimeMillis();
    }

    /** Runs the end commands once at startup so war-only NPCs start hidden. */
    public void startup() {
        Settings s = settings.get();
        if (s.enabled()) Rewards.run(s.endCommands(), null, logger);
    }

    /** Call every second. */
    public void tick() {
        Settings s = settings.get();
        long now = System.currentTimeMillis();
        if (endsAt > 0 && now >= endsAt) {
            finish();
            return;
        }
        if (active()) {
            updateBar(now);
            return;
        }
        if (!s.enabled() || s.times().isEmpty()) return;
        ZonedDateTime z = ZonedDateTime.now(s.zone());
        LocalTime t = z.toLocalTime().withSecond(0).withNano(0);
        if (s.times().contains(t)) {
            long key = z.toLocalDate().toEpochDay() * 1440 + t.getHour() * 60L + t.getMinute();
            if (key != lastStartKey) {
                lastStartKey = key;
                start(s.minutes());
            }
        }
    }

    /** Starts a war now (also used by /turfwar start). */
    public void start(int minutes) {
        if (active()) return;
        Settings s = settings.get();
        factionPoints.clear();
        playerPoints.clear();
        lastKill.clear();
        endsAt = System.currentTimeMillis() + minutes * 60_000L;
        Rewards.run(s.startCommands(), null, logger);
        Bukkit.getServer().sendMessage(messages.get("turfwar.start", Messages.text("minutes", minutes),
                Messages.text("multiplier", fmt(s.captureMultiplier()))));
        for (Player p : Bukkit.getOnlinePlayers()) p.playSound(p.getLocation(), org.bukkit.Sound.EVENT_RAID_HORN, 1f, 1f);
        bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        updateBar(System.currentTimeMillis());
        for (Player p : Bukkit.getOnlinePlayers()) p.showBossBar(bar);
    }

    /** Ends the war now and pays the rewards. */
    public void finish() {
        if (endsAt == 0) return;
        endsAt = 0;
        Settings s = settings.get();
        if (bar != null) {
            for (Player p : Bukkit.getOnlinePlayers()) p.hideBossBar(bar);
            bar = null;
        }
        Rewards.run(s.endCommands(), null, logger);
        List<Map.Entry<String, Double>> top = ranking();
        if (top.isEmpty()) {
            Bukkit.getServer().sendMessage(messages.get("turfwar.end-empty"));
            return;
        }
        Bukkit.getServer().sendMessage(messages.get("turfwar.end"));
        for (int i = 0; i < Math.min(3, top.size()); i++) {
            Map.Entry<String, Double> e = top.get(i);
            Optional<FactionRef> f = factions.byId(e.getKey());
            String name = f.map(FactionRef::name).orElse(e.getKey());
            Bukkit.getServer().sendMessage(messages.get("turfwar.place", Messages.text("place", i + 1),
                    Messages.text("faction", name), Messages.text("points", fmt(e.getValue()))));
            if (f.isPresent()) {
                for (Player p : factions.onlineMembers(f.get())) {
                    Rewards.run(s.placeRewards().get(i), p.getName(), Map.of("faction", name, "place", String.valueOf(i + 1)), logger);
                }
            }
        }
        for (Map.Entry<UUID, Double> e : playerPoints.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null && e.getValue() >= s.participationMin()) {
                Rewards.run(s.participation(), p.getName(), logger);
                messages.send(p, "turfwar.thanks", Messages.text("points", fmt(e.getValue())));
            }
        }
    }

    private List<Map.Entry<String, Double>> ranking() {
        List<Map.Entry<String, Double>> list = new ArrayList<>(factionPoints.entrySet());
        list.removeIf(e -> e.getValue() <= 0);
        list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        return list;
    }

    private void updateBar(long now) {
        if (bar == null) return;
        Settings s = settings.get();
        long left = Math.max(0, endsAt - now);
        bar.name(messages.get("turfwar.bar", Messages.text("time", clock(left))));
        bar.progress(Math.max(0f, Math.min(1f, left / (float) (s.minutes() * 60_000L))));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (active() && bar != null) event.getPlayer().showBossBar(bar);
    }

    // ------------------------------------------------------------------ scoring

    private void score(UUID player, double points) {
        Optional<FactionRef> f = factions.factionOf(player);
        if (f.isEmpty() || !f.get().normal()) return;
        factionPoints.merge(f.get().id(), points, Double::sum);
        playerPoints.merge(player, points, Double::sum);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (!active()) return;
        Settings s = settings.get();
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        if (!s.worlds().isEmpty() && !s.worlds().contains(victim.getWorld().getName())) return;
        String key = killer.getUniqueId() + ">" + victim.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastKill.get(key);
        if (last != null && now - last < 120_000L) return;
        lastKill.put(key, now);
        try {
            if (factions.relation(killer.getUniqueId(), victim.getUniqueId()) == dev.aponder.fadedrun.territories.api.FactionRelation.SAME_FACTION) return;
        } catch (RuntimeException e) {
            return;
        }
        score(killer.getUniqueId(), s.killPoints());
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        if (!active() || territory.type() == TerritoryType.VAULT) return;
        Settings s = settings.get();
        switch (event) {
            case CaptureEvent.Completed c -> {
                Optional<FactionRef> f = factions.byId(c.factionId());
                if (f.isEmpty()) return;
                List<Player> online = factions.onlineMembers(f.get());
                factionPoints.merge(f.get().id(), s.capturePoints(), Double::sum);
                for (Player p : online) {
                    playerPoints.merge(p.getUniqueId(), s.capturePoints() / Math.max(1, online.size()), Double::sum);
                    Rewards.run(s.captureBonus(), p.getName(), Map.of("territory", Messages.plain(territory.displayName())), logger);
                }
            }
            case CaptureEvent.Defended d -> {
                Optional<FactionRef> f = factions.byId(d.ownerFactionId());
                if (f.isEmpty()) return;
                List<Player> online = factions.onlineMembers(f.get());
                factionPoints.merge(f.get().id(), s.defensePoints(), Double::sum);
                for (Player p : online) playerPoints.merge(p.getUniqueId(), s.defensePoints() / Math.max(1, online.size()), Double::sum);
            }
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ queries and /turfwar

    /** Status line: time left during a war, otherwise the next start time. */
    public String status() {
        Settings s = settings.get();
        if (active()) return "Live: " + clock(endsAt - System.currentTimeMillis()) + " left";
        if (!s.enabled() || s.times().isEmpty()) return "Off";
        LocalTime now = ZonedDateTime.now(s.zone()).toLocalTime();
        for (LocalTime t : s.times()) if (t.isAfter(now)) return "Next at " + t;
        return "Next at " + s.times().get(0);
    }

    /** n-th faction this war (1-based): name or points, "-" / "0" when none. */
    public String top(int n, boolean name) {
        List<Map.Entry<String, Double>> r = ranking();
        if (n < 1 || n > r.size()) return name ? "-" : "0";
        Map.Entry<String, Double> e = r.get(n - 1);
        return name ? factions.byId(e.getKey()).map(FactionRef::name).orElse(e.getKey()) : fmt(e.getValue());
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if ((sub.equals("start") || sub.equals("stop")) && sender.hasPermission("fadedrun.turfwar.admin")) {
            if (sub.equals("start")) {
                int minutes = settings.get().minutes();
                if (args.length >= 2) {
                    try {
                        minutes = Math.max(1, Integer.parseInt(args[1]));
                    } catch (NumberFormatException ignored) {
                        // keep the default
                    }
                }
                start(minutes);
            } else {
                finish();
            }
            return;
        }
        messages.send(sender, "turfwar.status", Messages.text("status", status()));
        if (active()) {
            for (int i = 1; i <= 3; i++) {
                if (top(i, true).equals("-")) break;
                messages.send(sender, "turfwar.place", Messages.text("place", i), Messages.text("faction", top(i, true)),
                        Messages.text("points", top(i, false)));
            }
        } else {
            Settings s = settings.get();
            List<String> times = new ArrayList<>();
            for (LocalTime t : s.times()) times.add(t.toString());
            messages.send(sender, "turfwar.schedule", Messages.text("times", String.join(", ", times)),
                    Messages.text("minutes", s.minutes()));
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return source.getSender().hasPermission("fadedrun.turfwar.admin") && args.length <= 1 ? List.of("start", "stop") : List.of();
    }

    static String clock(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
    }

    static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.1f", v);
    }

    /** Unmodifiable snapshot used by tests. */
    Map<String, Double> points() {
        return new LinkedHashMap<>(factionPoints);
    }
}
