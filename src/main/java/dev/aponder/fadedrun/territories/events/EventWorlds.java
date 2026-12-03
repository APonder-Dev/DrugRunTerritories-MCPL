/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.events;

import dev.aponder.fadedrun.territories.season.Rewards;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Event worlds: worlds players can only enter while they are open. A {@code scheduled} world opens on a weekly window
 * (Abandoned City: Friday evening to Sunday night); a {@code manual} world opens when staff say so (the PvP map for
 * tournaments); a {@code closed} world is never open to walk in, only to plugin teleports (duel and mob arenas).
 * While a world is closed, command and portal teleports into it are refused, and anyone still inside when it closes,
 * or who logs in there, is sent back with {@code kick-commands}. Open worlds can score rival family kills higher and
 * drop supply crates: a chest at a random spot in {@code drops.area} that pays the first player to open it.
 */
public final class EventWorlds implements Listener, BasicCommand {

    public enum Mode { SCHEDULED, MANUAL, CLOSED }

    /** One event world from {@code eventworlds.yml}. */
    public record EventWorld(String id, String name, String world, Mode mode, DayOfWeek openDay, LocalTime openTime,
                             DayOfWeek closeDay, LocalTime closeTime, double x, double y, double z, float yaw,
                             double familyKillMultiplier, List<String> kickCommands, int dropEveryMinutes,
                             int[] dropArea, List<String> dropRewards, String blurb) {
    }

    public record Settings(boolean enabled, ZoneId zone, Map<String, EventWorld> worlds, String joinCommand) {

        public static Settings from(ConfigurationSection c) {
            ZoneId zone;
            try {
                String tz = c.getString("timezone", "");
                zone = tz == null || tz.isBlank() ? ZoneId.systemDefault() : ZoneId.of(tz.trim());
            } catch (RuntimeException e) {
                zone = ZoneId.systemDefault();
            }
            Map<String, EventWorld> map = new LinkedHashMap<>();
            ConfigurationSection w = c.getConfigurationSection("worlds");
            if (w != null) {
                for (String id : w.getKeys(false)) {
                    ConfigurationSection s = w.getConfigurationSection(id);
                    if (s == null) continue;
                    Mode mode;
                    try {
                        mode = Mode.valueOf(s.getString("mode", "manual").trim().toUpperCase(Locale.ROOT));
                    } catch (RuntimeException e) {
                        mode = Mode.MANUAL;
                    }
                    String[] open = s.getString("opens", "FRIDAY 18:00").trim().split("\\s+");
                    String[] close = s.getString("closes", "SUNDAY 23:59").trim().split("\\s+");
                    List<Integer> area = s.getIntegerList("drops.area");
                    int[] box = area.size() == 4 ? new int[] {Math.min(area.get(0), area.get(2)), Math.min(area.get(1), area.get(3)),
                            Math.max(area.get(0), area.get(2)), Math.max(area.get(1), area.get(3))} : null;
                    map.put(id.toLowerCase(Locale.ROOT), new EventWorld(id.toLowerCase(Locale.ROOT), s.getString("name", id),
                            s.getString("world", id), mode, day(open[0], DayOfWeek.FRIDAY), time(open.length > 1 ? open[1] : "", LocalTime.of(18, 0)),
                            day(close[0], DayOfWeek.SUNDAY), time(close.length > 1 ? close[1] : "", LocalTime.of(23, 59)),
                            s.getDouble("spawn.x"), s.getDouble("spawn.y", 64), s.getDouble("spawn.z"), (float) s.getDouble("spawn.yaw"),
                            Math.max(0, s.getDouble("family-kill-multiplier", 1)), s.getStringList("kick-commands"),
                            Math.max(0, s.getInt("drops.every-minutes", 0)), box, s.getStringList("drops.rewards"),
                            s.getString("announcement", "")));
                }
            }
            return new Settings(c.getBoolean("enabled", true), zone, map, c.getString("join-command", "abandoned"));
        }

        private static DayOfWeek day(String s, DayOfWeek fallback) {
            try {
                return DayOfWeek.valueOf(s.toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                return fallback;
            }
        }

        private static LocalTime time(String s, LocalTime fallback) {
            try {
                return LocalTime.parse(s.length() == 4 ? "0" + s : s);
            } catch (RuntimeException e) {
                return fallback;
            }
        }
    }

    /**
     * Pure: whether a weekly window is open at {@code now}. The window runs from the open day and time to the close day
     * and time, and may wrap over the end of the week (Saturday to Monday).
     */
    static boolean inWindow(DayOfWeek openDay, LocalTime openTime, DayOfWeek closeDay, LocalTime closeTime, ZonedDateTime now) {
        int open = (openDay.getValue() - 1) * 1440 + openTime.getHour() * 60 + openTime.getMinute();
        int close = (closeDay.getValue() - 1) * 1440 + closeTime.getHour() * 60 + closeTime.getMinute();
        int at = (now.getDayOfWeek().getValue() - 1) * 1440 + now.getHour() * 60 + now.getMinute();
        if (open == close) return false;
        return open < close ? at >= open && at < close : at >= open || at < close;
    }

    /** Pure: the next time a weekly moment comes round, at or after {@code now}. */
    static ZonedDateTime next(DayOfWeek day, LocalTime time, ZonedDateTime now) {
        ZonedDateTime c = now.with(TemporalAdjusters.nextOrSame(day)).with(time).truncatedTo(ChronoUnit.MINUTES);
        if (c.isBefore(now)) c = c.plusWeeks(1);
        return c;
    }

    private final Supplier<Settings> settings;
    private final Messages messages;
    private final Logger logger;
    private final Map<String, Boolean> forced = new HashMap<>();
    private final Map<String, Boolean> lastOpen = new HashMap<>();
    private final Map<String, Boolean> lastSchedule = new HashMap<>();
    private final Map<String, Long> nextDrop = new HashMap<>();
    private final Map<Location, String> crates = new HashMap<>();
    private final Set<String> warned = new java.util.HashSet<>();

    public EventWorlds(Supplier<Settings> settings, Messages messages, Logger logger) {
        this.settings = settings;
        this.messages = messages;
        this.logger = logger;
    }

    // ------------------------------------------------------------------ state

    public boolean isOpen(EventWorld w) {
        Boolean f = forced.get(w.id());
        if (f != null) return f;
        return switch (w.mode()) {
            case SCHEDULED -> inWindow(w.openDay(), w.openTime(), w.closeDay(), w.closeTime(), ZonedDateTime.now(settings.get().zone()));
            case MANUAL, CLOSED -> false;
        };
    }

    private EventWorld byWorld(World world) {
        if (world == null) return null;
        for (EventWorld w : settings.get().worlds().values()) {
            if (w.world().equalsIgnoreCase(world.getName())) return w;
        }
        return null;
    }

    /** The family kill multiplier at a place: an open event world's, otherwise 1. */
    /** Whether this world is one of the event worlds (Abandoned City, PvP Map, Arenas, Mob Arena). */
    public boolean isEventWorld(String worldName) {
        Settings s = settings.get();
        if (s == null || worldName == null) return false;
        for (EventWorld w : s.worlds().values()) {
            if (worldName.equalsIgnoreCase(w.world())) return true;
        }
        return false;
    }

    public double killMultiplier(Location l) {
        if (!settings.get().enabled() || l == null) return 1;
        EventWorld w = byWorld(l.getWorld());
        return w != null && isOpen(w) ? w.familyKillMultiplier() : 1;
    }

    /** Every 20 seconds: open and close broadcasts, the closing warning, and supply crates. */
    public void tick() {
        Settings s = settings.get();
        if (!s.enabled()) return;
        long now = System.currentTimeMillis();
        for (EventWorld w : s.worlds().values()) {
            if (w.mode() == Mode.CLOSED) continue;
            if (w.mode() == Mode.SCHEDULED) {
                boolean sched = inWindow(w.openDay(), w.openTime(), w.closeDay(), w.closeTime(), ZonedDateTime.now(s.zone()));
                Boolean before = lastSchedule.put(w.id(), sched);
                if (before != null && before != sched) forced.remove(w.id()); // the weekly schedule takes over again
            }
            boolean open = isOpen(w);
            Boolean was = lastOpen.put(w.id(), open);
            if (was != null && was != open) {
                if (open) {
                    Bukkit.getServer().sendMessage(messages.get("eventworld.opened", Messages.text("world", w.name()),
                            Messages.text("about", w.blurb()), Messages.text("id", w.id())));
                    nextDrop.put(w.id(), now + w.dropEveryMinutes() * 60_000L);
                } else {
                    closeOut(w);
                }
            }
            if (open && w.mode() == Mode.SCHEDULED) {
                ZonedDateTime z = ZonedDateTime.now(s.zone());
                long left = ChronoUnit.MINUTES.between(z, next(w.closeDay(), w.closeTime(), z));
                String key = w.id() + "@" + z.toLocalDate();
                if (left <= 10 && warned.add(key)) {
                    Bukkit.getServer().sendMessage(messages.get("eventworld.closing-soon", Messages.text("world", w.name()),
                            Messages.text("minutes", Math.max(1, left))));
                }
                if (warned.size() > 50) warned.clear();
            }
            if (open && w.dropEveryMinutes() > 0 && w.dropArea() != null && now >= nextDrop.getOrDefault(w.id(), 0L)) {
                nextDrop.put(w.id(), now + w.dropEveryMinutes() * 60_000L);
                dropCrate(w);
            }
        }
    }

    private void closeOut(EventWorld w) {
        Bukkit.getServer().sendMessage(messages.get("eventworld.closed", Messages.text("world", w.name())));
        World world = Bukkit.getWorld(w.world());
        if (world != null) {
            for (Player p : List.copyOf(world.getPlayers())) {
                if (p.hasPermission("fadedrun.eventworld.bypass")) continue;
                Rewards.run(w.kickCommands(), p.getName(), logger);
            }
        }
        crates.entrySet().removeIf(e -> {
            if (!e.getValue().equals(w.id())) return false;
            Block b = e.getKey().getBlock();
            if (b.getType() == Material.CHEST) b.setType(Material.AIR);
            return true;
        });
    }

    private void dropCrate(EventWorld w) {
        World world = Bukkit.getWorld(w.world());
        if (world == null) return;
        int[] a = w.dropArea();
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 12; attempt++) {
            int x = r.nextInt(a[0], a[2] + 1);
            int z = r.nextInt(a[1], a[3] + 1);
            Block top = world.getHighestBlockAt(x, z);
            if (top.isLiquid() || top.getType().isAir()) continue;
            Block b = top.getRelative(0, 1, 0);
            if (!b.getType().isAir()) continue;
            b.setType(Material.CHEST);
            crates.put(b.getLocation(), w.id());
            Bukkit.getServer().sendMessage(messages.get("eventworld.crate", Messages.text("world", w.name()),
                    Messages.text("x", x), Messages.text("z", z)));
            return;
        }
    }

    // ------------------------------------------------------------------ listeners

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrate(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Location l = event.getClickedBlock().getLocation();
        String id = crates.remove(l);
        if (id == null) return;
        event.setCancelled(true);
        event.getClickedBlock().setType(Material.AIR);
        EventWorld w = settings.get().worlds().get(id);
        if (w == null) return;
        Rewards.run(w.dropRewards(), event.getPlayer().getName(), logger);
        Bukkit.getServer().sendMessage(messages.get("eventworld.crate-taken", Messages.text("player", event.getPlayer().getName()),
                Messages.text("world", w.name())));
    }

    @EventHandler(ignoreCancelled = true)
    public void onCrateBreak(BlockBreakEvent event) {
        if (crates.containsKey(event.getBlock().getLocation())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!settings.get().enabled() || event.getTo() == null) return;
        EventWorld w = byWorld(event.getTo().getWorld());
        if (w == null || event.getFrom().getWorld().equals(event.getTo().getWorld())) return;
        if (event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN && w.mode() == Mode.CLOSED) return; // duels, arenas
        if (isOpen(w) || event.getPlayer().hasPermission("fadedrun.eventworld.bypass")) return;
        if (event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN && joining == event.getPlayer()) return;
        event.setCancelled(true);
        messages.send(event.getPlayer(), "eventworld.is-closed", Messages.text("world", w.name()), Messages.text("when", when(w)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        EventWorld w = byWorld(p.getWorld());
        if (w == null || w.mode() == Mode.CLOSED || isOpen(w) || p.hasPermission("fadedrun.eventworld.bypass")) return;
        Rewards.run(w.kickCommands(), p.getName(), logger);
    }

    // ------------------------------------------------------------------ command

    private Player joining;

    private String when(EventWorld w) {
        if (w.mode() != Mode.SCHEDULED) return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(messages.get("eventworld.when-staff"));
        ZonedDateTime now = ZonedDateTime.now(settings.get().zone());
        long mins = ChronoUnit.MINUTES.between(now, next(w.openDay(), w.openTime(), now));
        String in = mins >= 1440 ? (mins / 1440) + "d " + (mins % 1440 / 60) + "h" : mins >= 60 ? (mins / 60) + "h " + (mins % 60) + "m" : mins + "m";
        String d = w.openDay().name().charAt(0) + w.openDay().name().substring(1).toLowerCase(Locale.ROOT);
        return d + " " + w.openTime() + " (in " + in + ")";
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "eventworld.disabled");
            return;
        }
        String sub = args.length == 0 ? "join" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            messages.send(sender, "eventworld.list-header");
            for (EventWorld w : s.worlds().values()) {
                if (w.mode() == Mode.CLOSED) continue;
                messages.send(sender, isOpen(w) ? "eventworld.list-open" : "eventworld.list-closed", Messages.text("id", w.id()),
                        Messages.text("world", w.name()), Messages.text("when", when(w)));
            }
            return;
        }
        if (sub.equals("open") || sub.equals("close") || sub.equals("auto")) {
            if (!sender.hasPermission("fadedrun.eventworld.admin")) {
                messages.send(sender, "eventworld.no-permission");
                return;
            }
            EventWorld w = args.length > 1 ? s.worlds().get(args[1].toLowerCase(Locale.ROOT)) : null;
            if (w == null || w.mode() == Mode.CLOSED) {
                messages.send(sender, "eventworld.unknown", Messages.text("id", args.length > 1 ? args[1] : ""));
                return;
            }
            if (sub.equals("auto")) forced.remove(w.id());
            else forced.put(w.id(), sub.equals("open"));
            tick();
            messages.send(sender, "eventworld.set", Messages.text("world", w.name()), Messages.text("state", isOpen(w) ? "open" : "closed"));
            return;
        }
        if (!(sender instanceof Player p)) {
            messages.send(sender, "eventworld.players-only");
            return;
        }
        EventWorld w;
        if (sub.equals("join")) {
            w = args.length > 1 ? s.worlds().get(args[1].toLowerCase(Locale.ROOT)) : s.worlds().values().stream()
                    .filter(x -> x.mode() == Mode.SCHEDULED).findFirst().orElse(null);
        } else {
            w = s.worlds().get(sub);
        }
        if (w == null || w.mode() == Mode.CLOSED) {
            messages.send(sender, "eventworld.unknown", Messages.text("id", sub));
            return;
        }
        if (!isOpen(w) && !p.hasPermission("fadedrun.eventworld.bypass")) {
            messages.send(p, "eventworld.is-closed", Messages.text("world", w.name()), Messages.text("when", when(w)));
            return;
        }
        World world = Bukkit.getWorld(w.world());
        if (world == null) {
            messages.send(p, "eventworld.unknown", Messages.text("id", w.id()));
            return;
        }
        joining = p;
        try {
            Location to = new Location(world, w.x(), w.y(), w.z(), w.yaw(), 0);
            if (!hasFloor(to)) to.setY(world.getHighestBlockYAt(to.getBlockX(), to.getBlockZ()) + 1); // never drop players
            p.teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN);
        } finally {
            joining = null;
        }
        messages.send(p, "eventworld.joined", Messages.text("world", w.name()));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length <= 1) {
            out.add("list");
            out.add("join");
            if (source.getSender().hasPermission("fadedrun.eventworld.admin")) {
                out.add("open");
                out.add("close");
                out.add("auto");
            }
        } else if (args.length == 2) {
            settings.get().worlds().values().stream().filter(w -> w.mode() != Mode.CLOSED).forEach(w -> out.add(w.id()));
        }
        return out;
    }

    private static boolean hasFloor(Location l) {
        for (int dy = 1; dy <= 3; dy++) {
            if (l.clone().subtract(0, dy, 0).getBlock().getType().isSolid()) return true;
        }
        return false;
    }

    /** {@code /abandoned}: joins the first scheduled event world, or says when it opens. */
    public BasicCommand joinShortcut() {
        return (source, args) -> execute(source, new String[] {"join"});
    }
}
