/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.events;

import dev.aponder.fadedrun.territories.season.Rewards;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;

/**
 * Parkour courses ({@code /parkour}, {@code /pk}). Standing on a course's start point starts (and keeps resetting) the
 * timer, so the run is timed from the moment you leave it. Checkpoints are passed in order; falling more than
 * {@code fall-depth} blocks below your last checkpoint (or the start) puts you back on it, as does
 * {@code /pk checkpoint}. Reaching the finish records your time, pays {@code rewards} at most once per
 * {@code reward-cooldown-hours}, and {@code first-time-rewards} once ever. Flying, creative mode or teleporting by
 * command cancels the run. Admins place points in game with {@code /pk set <course> start|finish|checkpoint}; courses
 * live in {@code parkour.yml}, times in {@code parkour-times.yml}.
 */
public final class Parkour implements Listener, BasicCommand {

    public record Course(String id, String name, Location start, Location finish, List<Location> checkpoints,
                         List<String> rewards, List<String> firstTimeRewards) {

        boolean ready() {
            return start != null && finish != null;
        }
    }

    public record Settings(boolean enabled, double radius, double fallDepth, long rewardCooldownMs, Map<String, Course> courses) {
    }

    private record Run(String course, long started, int nextCheckpoint, Location lastSafe) {
    }

    /** Pure: formats a run time as m:ss.cc. */
    static String format(long ms) {
        long cs = ms / 10;
        return String.format(Locale.ROOT, "%d:%02d.%02d", cs / 6000, cs / 100 % 60, cs % 100);
    }

    private final File coursesFile;
    private final File timesFile;
    private final Supplier<org.bukkit.configuration.file.YamlConfiguration> defaults;
    private final Messages messages;
    private final Logger logger;
    private volatile Settings settings;
    private final Map<UUID, Run> runs = new HashMap<>();
    private final YamlConfiguration times;

    /**
     * @param defaults the bundled parkour.yml (settings and courses are read from the data folder copy)
     */
    public Parkour(File dataFolder, Supplier<YamlConfiguration> defaults, Messages messages, Logger logger) {
        this.coursesFile = new File(dataFolder, "parkour.yml");
        this.timesFile = new File(dataFolder, "parkour-times.yml");
        this.defaults = defaults;
        this.messages = messages;
        this.logger = logger;
        this.times = YamlConfiguration.loadConfiguration(timesFile);
        reload();
    }

    /** Re-reads parkour.yml. Worlds that aren't loaded yet are retried on the next reload. */
    public void reload() {
        YamlConfiguration y = coursesFile.exists() ? YamlConfiguration.loadConfiguration(coursesFile) : defaults.get();
        Map<String, Course> courses = new LinkedHashMap<>();
        ConfigurationSection c = y.getConfigurationSection("courses");
        if (c != null) {
            for (String id : c.getKeys(false)) {
                ConfigurationSection s = c.getConfigurationSection(id);
                if (s == null) continue;
                List<Location> cps = new ArrayList<>();
                for (Map<?, ?> m : s.getMapList("checkpoints")) {
                    Location l = loc(m);
                    if (l != null) cps.add(l);
                }
                courses.put(id.toLowerCase(Locale.ROOT), new Course(id.toLowerCase(Locale.ROOT), s.getString("name", id),
                        loc(s.getConfigurationSection("start")), loc(s.getConfigurationSection("finish")), cps,
                        s.getStringList("rewards"), s.getStringList("first-time-rewards")));
            }
        }
        settings = new Settings(y.getBoolean("enabled", true), Math.max(0.5, y.getDouble("radius", 1.5)),
                Math.max(2, y.getDouble("fall-depth", 8)), (long) (Math.max(0, y.getDouble("reward-cooldown-hours", 24)) * 3_600_000L),
                courses);
    }

    private static Location loc(ConfigurationSection s) {
        return s == null ? null : loc(s.getValues(false));
    }

    private static Location loc(Map<?, ?> m) {
        World w = Bukkit.getWorld(String.valueOf(m.get("world")));
        if (w == null) return null;
        return new Location(w, num(m.get("x")), num(m.get("y")), num(m.get("z")), (float) num(m.get("yaw")), 0);
    }

    private static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    private static boolean near(Location a, Location b, double r) {
        return a.getWorld().equals(b.getWorld()) && a.distanceSquared(b) <= r * r;
    }

    // ------------------------------------------------------------------ runs

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        Location from = event.getFrom();
        if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) return;
        Settings s = settings;
        if (!s.enabled()) return;
        Player p = event.getPlayer();
        Run run = runs.get(p.getUniqueId());
        for (Course c : s.courses().values()) {
            if (c.ready() && near(to, c.start(), s.radius())) {
                if (run == null) messages.send(p, "parkour.started", Messages.text("course", c.name()));
                if (p.isFlying() || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) {
                    if (run == null) messages.send(p, "parkour.no-flying");
                    runs.remove(p.getUniqueId());
                    return;
                }
                runs.put(p.getUniqueId(), new Run(c.id(), System.currentTimeMillis(), 0, c.start()));
                return;
            }
        }
        if (run == null) return;
        Course c = s.courses().get(run.course());
        if (c == null || !c.ready() || !to.getWorld().equals(c.start().getWorld())) {
            runs.remove(p.getUniqueId());
            return;
        }
        if (run.nextCheckpoint() < c.checkpoints().size() && near(to, c.checkpoints().get(run.nextCheckpoint()), s.radius())) {
            Location cp = c.checkpoints().get(run.nextCheckpoint());
            runs.put(p.getUniqueId(), new Run(run.course(), run.started(), run.nextCheckpoint() + 1, cp));
            messages.send(p, "parkour.checkpoint", Messages.text("number", run.nextCheckpoint() + 1),
                    Messages.text("total", c.checkpoints().size()), Messages.text("time", format(System.currentTimeMillis() - run.started())));
            return;
        }
        if (near(to, c.finish(), s.radius())) {
            if (run.nextCheckpoint() < c.checkpoints().size()) {
                messages.send(p, "parkour.missed-checkpoint");
                return;
            }
            runs.remove(p.getUniqueId());
            finish(p, c, System.currentTimeMillis() - run.started());
            return;
        }
        if (to.getY() < run.lastSafe().getY() - s.fallDepth()) {
            p.teleport(run.lastSafe(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        }
    }

    private void finish(Player p, Course c, long ms) {
        String base = "courses." + c.id() + "." + p.getUniqueId();
        long best = times.getLong(base + ".best", 0);
        boolean first = !times.getBoolean(base + ".done", false);
        boolean record = best == 0 || ms < best;
        if (record) {
            times.set(base + ".best", ms);
            times.set(base + ".name", p.getName());
        }
        times.set(base + ".done", true);
        long now = System.currentTimeMillis();
        long last = times.getLong(base + ".rewarded", 0);
        boolean paid = now - last >= settings.rewardCooldownMs();
        if (paid) {
            times.set(base + ".rewarded", now);
            Rewards.run(c.rewards(), p.getName(), logger);
        }
        if (first) Rewards.run(c.firstTimeRewards(), p.getName(), logger);
        save();
        messages.send(p, record ? "parkour.finished-best" : "parkour.finished", Messages.text("course", c.name()),
                Messages.text("time", format(ms)), Messages.text("best", format(record ? ms : best)));
        if (!paid) messages.send(p, "parkour.reward-cooldown");
        if (record) {
            Bukkit.getServer().sendMessage(messages.get("parkour.record-broadcast", Messages.text("player", p.getName()),
                    Messages.text("course", c.name()), Messages.text("time", format(ms))));
        }
    }

    private void save() {
        try {
            times.save(timesFile);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not save parkour-times.yml", e);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFly(PlayerToggleFlightEvent event) {
        if (event.isFlying() && runs.remove(event.getPlayer().getUniqueId()) != null) {
            messages.send(event.getPlayer(), "parkour.cancelled");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause == PlayerTeleportEvent.TeleportCause.PLUGIN || cause == PlayerTeleportEvent.TeleportCause.UNKNOWN) return;
        if (runs.remove(event.getPlayer().getUniqueId()) != null) messages.send(event.getPlayer(), "parkour.cancelled");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        runs.remove(event.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ command

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings;
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        if (!s.enabled() && !sub.equals("set") && !sub.equals("reload")) {
            messages.send(sender, "parkour.disabled");
            return;
        }
        switch (sub) {
            case "list" -> {
                messages.send(sender, "parkour.list-header");
                for (Course c : s.courses().values()) {
                    messages.send(sender, c.ready() ? "parkour.list-line" : "parkour.list-unset", Messages.text("id", c.id()),
                            Messages.text("course", c.name()), Messages.text("checkpoints", c.checkpoints().size()));
                }
            }
            case "join", "go" -> {
                if (!(sender instanceof Player p)) return;
                Course c = args.length > 1 ? s.courses().get(args[1].toLowerCase(Locale.ROOT)) : null;
                if (c == null || !c.ready()) {
                    messages.send(p, "parkour.unknown", Messages.text("id", args.length > 1 ? args[1] : ""));
                    return;
                }
                p.teleport(c.start(), PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
            case "checkpoint", "cp" -> {
                if (!(sender instanceof Player p)) return;
                Run run = runs.get(p.getUniqueId());
                if (run == null) messages.send(p, "parkour.not-running");
                else p.teleport(run.lastSafe(), PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
            case "leave" -> {
                if (sender instanceof Player p && runs.remove(p.getUniqueId()) != null) messages.send(p, "parkour.cancelled");
            }
            case "top" -> {
                Course c = args.length > 1 ? s.courses().get(args[1].toLowerCase(Locale.ROOT)) : null;
                if (c == null) {
                    messages.send(sender, "parkour.unknown", Messages.text("id", args.length > 1 ? args[1] : ""));
                    return;
                }
                ConfigurationSection t = times.getConfigurationSection("courses." + c.id());
                List<Map.Entry<String, Long>> list = new ArrayList<>();
                if (t != null) {
                    for (String id : t.getKeys(false)) {
                        long b = t.getLong(id + ".best", 0);
                        if (b > 0) list.add(Map.entry(t.getString(id + ".name", "?"), b));
                    }
                }
                list.sort(Map.Entry.comparingByValue());
                messages.send(sender, "parkour.top-header", Messages.text("course", c.name()));
                if (list.isEmpty()) messages.send(sender, "parkour.top-empty");
                for (int i = 0; i < Math.min(10, list.size()); i++) {
                    messages.send(sender, "parkour.top-line", Messages.text("place", i + 1), Messages.text("player", list.get(i).getKey()),
                            Messages.text("time", format(list.get(i).getValue())));
                }
            }
            case "set", "clearcheckpoints", "reload" -> admin(sender, sub, args);
            default -> messages.send(sender, "parkour.usage");
        }
    }

    private void admin(CommandSender sender, String sub, String[] args) {
        if (!sender.hasPermission("fadedrun.parkour.admin")) {
            messages.send(sender, "parkour.no-permission");
            return;
        }
        if (sub.equals("reload")) {
            reload();
            messages.send(sender, "parkour.reloaded");
            return;
        }
        if (!(sender instanceof Player p) || args.length < 2 || (sub.equals("set") && args.length < 3)) {
            messages.send(sender, "parkour.admin-usage");
            return;
        }
        YamlConfiguration y = coursesFile.exists() ? YamlConfiguration.loadConfiguration(coursesFile) : defaults.get();
        String id = args[1].toLowerCase(Locale.ROOT);
        String path = "courses." + id;
        if (!y.contains(path + ".name")) y.set(path + ".name", args[1]);
        Location l = p.getLocation();
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("world", l.getWorld().getName());
        point.put("x", l.getBlockX() + 0.5);
        point.put("y", (double) l.getBlockY());
        point.put("z", l.getBlockZ() + 0.5);
        point.put("yaw", (double) Math.round(l.getYaw()));
        if (sub.equals("clearcheckpoints")) {
            y.set(path + ".checkpoints", List.of());
        } else {
            switch (args[2].toLowerCase(Locale.ROOT)) {
                case "start" -> y.createSection(path + ".start", point);
                case "finish" -> y.createSection(path + ".finish", point);
                case "checkpoint" -> {
                    List<Map<?, ?>> cps = new ArrayList<>(y.getMapList(path + ".checkpoints"));
                    cps.add(point);
                    y.set(path + ".checkpoints", cps);
                }
                default -> {
                    messages.send(sender, "parkour.admin-usage");
                    return;
                }
            }
        }
        try {
            y.save(coursesFile);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not save parkour.yml", e);
        }
        reload();
        messages.send(sender, "parkour.saved", Messages.text("id", id));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            List<String> out = new ArrayList<>(List.of("list", "join", "checkpoint", "leave", "top"));
            if (source.getSender().hasPermission("fadedrun.parkour.admin")) out.addAll(List.of("set", "clearcheckpoints", "reload"));
            return out;
        }
        if (args.length == 2) return new ArrayList<>(settings.courses().keySet());
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) return List.of("start", "checkpoint", "finish");
        return List.of();
    }
}
