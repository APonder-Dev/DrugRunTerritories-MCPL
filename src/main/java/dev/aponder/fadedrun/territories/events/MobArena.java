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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.util.BoundingBox;

/**
 * The mob arena ({@code /mobarena}, {@code /ma}): a wave arena players fight in their own gear, losing nothing. A game
 * waits in the lobby until {@code min-players} have joined, counts down, then sends wave after wave from the arena's
 * spawners; every {@code boss-every} waves a boss comes from a boss spawner. A wave is cleared when no hostile mob is
 * left inside the arena box (so MythicMobs bosses count too). A lethal hit takes a player out instead of killing them;
 * when everyone is out, or the last wave is cleared, the game ends. Each cleared wave pays the players still standing
 * ({@code wave-rewards}, with {@code %wave%}), and milestone waves pay extra ({@code milestones}). Best waves are kept in
 * {@code mobarena-records.yml}.
 */
public final class MobArena implements Listener, BasicCommand {

    /** One arena from {@code mobarena.yml}. */
    public record Arena(String id, String name, String world, BoundingBox box, double[] lobby, double[] spawn, double[] leave,
                        List<double[]> spawners, List<double[]> bossSpawners) {
    }

    /** A wave group: from this wave on, these mobs (base amounts) are sent. */
    public record WaveGroup(int from, Map<String, Integer> mobs) {
    }

    public record Settings(boolean enabled, int lobbySeconds, int minPlayers, int maxPlayers, int waveDelaySeconds, int maxWaves,
                           double growthPerWave, double perExtraPlayer, int bossEvery, List<String> bosses, List<WaveGroup> waves,
                           List<String> waveRewards, Map<Integer, List<String>> milestones, List<String> allowedCommands,
                           Map<String, Arena> arenas) {

        public static Settings from(ConfigurationSection c) {
            Map<String, Arena> arenas = new LinkedHashMap<>();
            ConfigurationSection a = c.getConfigurationSection("arenas");
            if (a != null) {
                for (String id : a.getKeys(false)) {
                    ConfigurationSection s = a.getConfigurationSection(id);
                    if (s == null) continue;
                    double[] min = xyz(s, "region.min");
                    double[] max = xyz(s, "region.max");
                    double[] spawn = xyz(s, "spawn");
                    double[] lobby = s.contains("lobby") ? xyz(s, "lobby") : spawn;
                    double[] leave = s.contains("leave") ? xyz(s, "leave") : lobby;
                    arenas.put(id.toLowerCase(Locale.ROOT), new Arena(id.toLowerCase(Locale.ROOT), s.getString("name", id),
                            s.getString("world", "MobArena"), BoundingBox.of(new org.bukkit.util.Vector(min[0], min[1], min[2]),
                                    new org.bukkit.util.Vector(max[0] + 1, max[1] + 1, max[2] + 1)), lobby, spawn, leave,
                            points(s.getList("spawners")), points(s.getList("boss-spawners"))));
                }
            }
            List<WaveGroup> waves = new ArrayList<>();
            for (Map<?, ?> m : c.getMapList("waves")) {
                Map<String, Integer> mobs = new LinkedHashMap<>();
                if (m.get("mobs") instanceof Map<?, ?> mm) {
                    mm.forEach((k, v) -> mobs.put(String.valueOf(k), v instanceof Number n ? n.intValue() : 1));
                }
                waves.add(new WaveGroup(m.get("from") instanceof Number n ? n.intValue() : 1, mobs));
            }
            waves.sort((x, y) -> Integer.compare(x.from(), y.from()));
            Map<Integer, List<String>> milestones = new LinkedHashMap<>();
            ConfigurationSection ms = c.getConfigurationSection("milestones");
            if (ms != null) {
                for (String k : ms.getKeys(false)) {
                    try {
                        milestones.put(Integer.parseInt(k), ms.getStringList(k));
                    } catch (NumberFormatException ignored) {
                        // not a wave number
                    }
                }
            }
            return new Settings(c.getBoolean("enabled", true) && !arenas.isEmpty(), Math.max(5, c.getInt("lobby-seconds", 30)),
                    Math.max(1, c.getInt("min-players", 1)), Math.max(1, c.getInt("max-players", 6)),
                    Math.max(2, c.getInt("wave-delay-seconds", 8)), Math.max(1, c.getInt("max-waves", 25)),
                    Math.max(0, c.getDouble("growth-per-wave", 0.35)), Math.max(0, c.getDouble("per-extra-player", 0.5)),
                    Math.max(0, c.getInt("boss-every", 5)), c.getStringList("bosses"), List.copyOf(waves),
                    c.getStringList("wave-rewards"), milestones, c.getStringList("allowed-commands"), arenas);
        }

        private static double[] xyz(ConfigurationSection s, String path) {
            List<Double> l = s.getDoubleList(path);
            if (l.size() >= 3) return new double[] {l.get(0), l.get(1), l.get(2), l.size() > 3 ? l.get(3) : 0};
            return new double[] {s.getDouble(path + ".x"), s.getDouble(path + ".y"), s.getDouble(path + ".z"), s.getDouble(path + ".yaw")};
        }

        private static List<double[]> points(List<?> raw) {
            List<double[]> out = new ArrayList<>();
            if (raw == null) return out;
            for (Object o : raw) {
                if (o instanceof List<?> l && l.size() >= 3) {
                    out.add(new double[] {num(l.get(0)), num(l.get(1)), num(l.get(2))});
                }
            }
            return out;
        }

        private static double num(Object o) {
            return o instanceof Number n ? n.doubleValue() : 0;
        }
    }

    /** Pure maths: how many of a mob a wave sends. */
    static int amount(int base, int wave, int players, double growthPerWave, double perExtraPlayer) {
        double n = (base + growthPerWave * base * (wave - 1)) * (1 + perExtraPlayer * Math.max(0, players - 1));
        return Math.max(1, (int) Math.ceil(n));
    }

    /** Pure: the wave group in force at a wave (the last whose {@code from} is at or below it). */
    static WaveGroup groupFor(List<WaveGroup> groups, int wave) {
        WaveGroup best = null;
        for (WaveGroup g : groups) {
            if (g.from() <= wave) best = g;
        }
        return best;
    }

    private enum State { LOBBY, RUNNING, BETWEEN }

    private final class Game {
        final Arena arena;
        final Set<UUID> players = new LinkedHashSet<>();
        final Set<UUID> alive = new LinkedHashSet<>();
        State state = State.LOBBY;
        int countdown;
        int wave;
        int delay;

        Game(Arena arena) {
            this.arena = arena;
        }
    }

    private final Supplier<Settings> settings;
    private final Messages messages;
    private final Logger logger;
    private final File recordsFile;
    private final Map<String, Game> games = new HashMap<>();
    private final Map<UUID, Game> playing = new HashMap<>();
    private final Map<UUID, Location> returnTo = new HashMap<>();
    private final Map<String, Integer> records = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();

    public MobArena(Supplier<Settings> settings, Messages messages, Logger logger, File dataFolder) {
        this.settings = settings;
        this.messages = messages;
        this.logger = logger;
        this.recordsFile = new File(dataFolder, "mobarena-records.yml");
        YamlConfiguration y = YamlConfiguration.loadConfiguration(recordsFile);
        ConfigurationSection r = y.getConfigurationSection("best");
        if (r != null) {
            for (String id : r.getKeys(false)) {
                records.put(id, r.getInt(id + ".wave"));
                names.put(id, r.getString(id + ".name", "?"));
            }
        }
    }

    private Location at(Arena a, double[] p) {
        World w = Bukkit.getWorld(a.world());
        return w == null ? null : new Location(w, p[0], p[1], p[2], p.length > 3 ? (float) p[3] : 0, 0);
    }

    public boolean inGame(Player p) {
        return playing.containsKey(p.getUniqueId());
    }

    // ------------------------------------------------------------------ joining and leaving

    private void join(Player p, Arena a) {
        Settings s = settings.get();
        if (playing.containsKey(p.getUniqueId())) {
            messages.send(p, "mobarena.already");
            return;
        }
        Game g = games.computeIfAbsent(a.id(), k -> new Game(a));
        if (g.state != State.LOBBY) {
            messages.send(p, "mobarena.running", Messages.text("arena", a.name()), Messages.text("wave", g.wave));
            return;
        }
        if (g.players.size() >= s.maxPlayers()) {
            messages.send(p, "mobarena.full", Messages.text("arena", a.name()));
            return;
        }
        Location lobby = at(a, a.lobby());
        if (lobby == null) {
            messages.send(p, "mobarena.unknown", Messages.text("arena", a.id()));
            return;
        }
        returnTo.put(p.getUniqueId(), p.getLocation());
        g.players.add(p.getUniqueId());
        playing.put(p.getUniqueId(), g);
        p.teleport(lobby, PlayerTeleportEvent.TeleportCause.PLUGIN);
        for (UUID id : g.players) {
            Player o = Bukkit.getPlayer(id);
            if (o != null) messages.send(o, "mobarena.joined", Messages.text("player", p.getName()), Messages.text("arena", a.name()),
                    Messages.text("count", g.players.size()), Messages.text("min", s.minPlayers()));
        }
        if (g.players.size() >= s.minPlayers() && g.countdown <= 0) g.countdown = s.lobbySeconds();
    }

    private void leave(Player p, boolean announce) {
        Game g = playing.remove(p.getUniqueId());
        if (g == null) return;
        g.players.remove(p.getUniqueId());
        g.alive.remove(p.getUniqueId());
        Location back = returnTo.remove(p.getUniqueId());
        if (back != null && p.isOnline()) p.teleport(back, PlayerTeleportEvent.TeleportCause.PLUGIN);
        if (announce) messages.send(p, "mobarena.left", Messages.text("arena", g.arena.name()));
        if (g.players.isEmpty()) {
            end(g, false);
        } else if (g.state != State.LOBBY && g.alive.isEmpty()) {
            end(g, false);
        }
    }

    // ------------------------------------------------------------------ the game

    /** Every second. */
    public void tick() {
        Settings s = settings.get();
        for (Game g : List.copyOf(games.values())) {
            switch (g.state) {
                case LOBBY -> {
                    if (g.players.size() < s.minPlayers()) {
                        g.countdown = 0;
                        continue;
                    }
                    if (g.countdown <= 0) continue;
                    g.countdown--;
                    if (g.countdown == 10 || g.countdown == 5 || (g.countdown <= 3 && g.countdown > 0)) {
                        tell(g, "mobarena.starting", Messages.text("seconds", g.countdown));
                    }
                    if (g.countdown == 0) start(g);
                }
                case BETWEEN -> {
                    if (--g.delay <= 0) sendWave(g, s);
                }
                case RUNNING -> {
                    if (++g.delay >= 3 && hostilesLeft(g) == 0) waveCleared(g, s); // MythicMobs spawn a tick late
                }
            }
        }
    }

    private void start(Game g) {
        Location spawn = at(g.arena, g.arena.spawn());
        if (spawn == null) {
            end(g, false);
            return;
        }
        clearMobs(g);
        g.alive.addAll(g.players);
        for (UUID id : g.players) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.teleport(spawn, PlayerTeleportEvent.TeleportCause.PLUGIN);
        }
        g.wave = 0;
        g.state = State.BETWEEN;
        g.delay = 3;
        tell(g, "mobarena.started", Messages.text("arena", g.arena.name()));
    }

    private void sendWave(Game g, Settings s) {
        g.wave++;
        World w = Bukkit.getWorld(g.arena.world());
        if (w == null || g.arena.spawners().isEmpty()) {
            end(g, false);
            return;
        }
        int players = Math.max(1, g.alive.size());
        boolean boss = s.bossEvery() > 0 && g.wave % s.bossEvery() == 0 && !s.bosses().isEmpty();
        WaveGroup group = groupFor(s.waves(), g.wave);
        int i = 0;
        if (group != null) {
            for (Map.Entry<String, Integer> e : group.mobs().entrySet()) {
                int n = amount(e.getValue(), g.wave, players, s.growthPerWave(), s.perExtraPlayer());
                if (boss) n = Math.max(1, n / 2);
                for (int k = 0; k < n; k++) {
                    double[] sp = g.arena.spawners().get(i++ % g.arena.spawners().size());
                    spawn(w, e.getKey(), sp, g.wave);
                }
            }
        }
        if (boss) {
            String type = s.bosses().get((g.wave / s.bossEvery() - 1) % s.bosses().size());
            List<double[]> spots = g.arena.bossSpawners().isEmpty() ? g.arena.spawners() : g.arena.bossSpawners();
            spawn(w, type, spots.get(0), g.wave);
            tell(g, "mobarena.boss-wave", Messages.text("wave", g.wave));
        } else {
            tell(g, "mobarena.wave", Messages.text("wave", g.wave));
        }
        g.state = State.RUNNING;
        g.delay = 0;
    }

    private void spawn(World w, String type, double[] p, int wave) {
        Location l = new Location(w, p[0], p[1], p[2]);
        if (type.toLowerCase(Locale.ROOT).startsWith("mythic:")) {
            String mob = type.substring(7);
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "mm mobs spawn " + mob + " 1 " + w.getName() + "," + p[0] + "," + p[1] + "," + p[2]);
            return;
        }
        EntityType et;
        try {
            et = EntityType.valueOf(type.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            logger.warning("Mob arena: unknown mob type '" + type + "'");
            return;
        }
        Entity e = w.spawnEntity(l, et);
        if (e instanceof Mob m) {
            m.setRemoveWhenFarAway(false);
            var hp = m.getAttribute(Attribute.MAX_HEALTH);
            if (hp != null && wave > 5) {
                hp.setBaseValue(hp.getBaseValue() * (1 + 0.05 * (wave - 5)));
                m.setHealth(hp.getValue());
            }
        }
    }

    private int hostilesLeft(Game g) {
        World w = Bukkit.getWorld(g.arena.world());
        if (w == null) return 0;
        int n = 0;
        for (Entity e : w.getNearbyEntities(g.arena.box())) {
            if (e instanceof Enemy && e instanceof LivingEntity le && !le.isDead()) n++;
        }
        return n;
    }

    private void clearMobs(Game g) {
        World w = Bukkit.getWorld(g.arena.world());
        if (w == null) return;
        for (Entity e : w.getNearbyEntities(g.arena.box())) {
            if (e instanceof Enemy && !(e instanceof Player)) e.remove();
        }
    }

    private void waveCleared(Game g, Settings s) {
        tell(g, "mobarena.cleared", Messages.text("wave", g.wave));
        for (UUID id : g.alive) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            Map<String, String> extra = Map.of("wave", String.valueOf(g.wave), "money", String.valueOf(g.wave * 250));
            Rewards.run(s.waveRewards(), p.getName(), extra, logger);
            List<String> ms = s.milestones().get(g.wave);
            if (ms != null) {
                Rewards.run(ms, p.getName(), extra, logger);
                messages.send(p, "mobarena.milestone", Messages.text("wave", g.wave));
            }
            record(p, g.wave);
        }
        if (g.wave >= s.maxWaves()) {
            Bukkit.getServer().sendMessage(messages.get("mobarena.victory", Messages.text("arena", g.arena.name()),
                    Messages.text("wave", g.wave), Messages.text("players", names(g.alive))));
            end(g, true);
            return;
        }
        g.state = State.BETWEEN;
        g.delay = s.waveDelaySeconds();
        tell(g, "mobarena.next", Messages.text("seconds", g.delay));
    }

    private void end(Game g, boolean won) {
        games.remove(g.arena.id());
        clearMobs(g);
        if (!won && g.wave > 0) {
            tell(g, "mobarena.over", Messages.text("wave", g.wave));
        }
        for (UUID id : List.copyOf(g.players)) {
            playing.remove(id);
            Player p = Bukkit.getPlayer(id);
            Location back = returnTo.remove(id);
            if (p != null && back != null) p.teleport(back, PlayerTeleportEvent.TeleportCause.PLUGIN);
        }
        g.players.clear();
        g.alive.clear();
        saveRecords();
    }

    /** Ends every game (on disable). */
    public void stopAll() {
        List.copyOf(games.values()).forEach(g -> end(g, false));
    }

    private void tell(Game g, String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... r) {
        for (UUID id : g.players) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) messages.send(p, key, r);
        }
    }

    private static String names(Collection<UUID> ids) {
        List<String> out = new ArrayList<>();
        for (UUID id : ids) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) out.add(p.getName());
        }
        return String.join(", ", out);
    }

    private void record(Player p, int wave) {
        String id = p.getUniqueId().toString();
        if (wave > records.getOrDefault(id, 0)) {
            records.put(id, wave);
            names.put(id, p.getName());
        }
    }

    private void saveRecords() {
        YamlConfiguration y = new YamlConfiguration();
        records.forEach((id, w) -> {
            y.set("best." + id + ".wave", w);
            y.set("best." + id + ".name", names.getOrDefault(id, "?"));
        });
        try {
            y.save(recordsFile);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not save mobarena-records.yml", e);
        }
    }

    // ------------------------------------------------------------------ listeners

    /** A lethal hit takes the player out of the game; players in a game can't hurt each other. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player p)) return;
        Game g = playing.get(p.getUniqueId());
        if (g == null) return;
        if (g.state == State.LOBBY || !g.alive.contains(p.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (event instanceof EntityDamageByEntityEvent by && attacker(by.getDamager()) != null) {
            event.setCancelled(true);
            return;
        }
        if (event.getFinalDamage() < p.getHealth()) return;
        event.setCancelled(true);
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        p.setHealth(max == null ? 20 : max.getValue());
        p.setFireTicks(0);
        g.alive.remove(p.getUniqueId());
        Location out = at(g.arena, g.arena.leave());
        if (out != null) p.teleport(out, PlayerTeleportEvent.TeleportCause.PLUGIN);
        tell(g, "mobarena.down", Messages.text("player", p.getName()), Messages.text("wave", g.wave),
                Messages.text("left", g.alive.size()));
        if (g.alive.isEmpty()) end(g, false);
    }

    private static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    /** Arena mobs drop nothing, so the arena can't be farmed for loot or XP. */
    @EventHandler
    public void onMobDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof Player) return;
        for (Game g : games.values()) {
            if (g.arena.world().equalsIgnoreCase(event.getEntity().getWorld().getName())
                    && g.arena.box().contains(event.getEntity().getLocation().toVector())) {
                event.getDrops().clear();
                event.setDroppedExp(0);
                return;
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        leave(event.getPlayer(), false);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player p = event.getPlayer();
        if (!playing.containsKey(p.getUniqueId()) || p.hasPermission("fadedrun.mobarena.bypass")) return;
        String label = event.getMessage().substring(1).split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (label.contains(":")) label = label.substring(label.indexOf(':') + 1);
        if (label.equals("mobarena") || label.equals("ma") || settings.get().allowedCommands().contains(label)) return;
        event.setCancelled(true);
        messages.send(p, "mobarena.no-commands");
    }

    /** Leaving the arena world by any other way than the game takes you out of it. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player p = event.getPlayer();
        Game g = playing.get(p.getUniqueId());
        if (g == null || event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN) return;
        if (event.getTo() != null && !event.getTo().getWorld().getName().equalsIgnoreCase(g.arena.world())) {
            playing.remove(p.getUniqueId());
            g.players.remove(p.getUniqueId());
            g.alive.remove(p.getUniqueId());
            returnTo.remove(p.getUniqueId());
            if (g.players.isEmpty() || (g.state != State.LOBBY && g.alive.isEmpty())) end(g, false);
        }
    }

    // ------------------------------------------------------------------ command

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        if (!s.enabled()) {
            messages.send(sender, "mobarena.disabled");
            return;
        }
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> {
                messages.send(sender, "mobarena.list-header");
                for (Arena a : s.arenas().values()) {
                    Game g = games.get(a.id());
                    String state = g == null ? "open" : g.state == State.LOBBY ? "lobby " + g.players.size() + "/" + s.maxPlayers() : "wave " + g.wave;
                    messages.send(sender, "mobarena.list-line", Messages.text("id", a.id()), Messages.text("arena", a.name()),
                            Messages.text("state", state));
                }
            }
            case "top" -> {
                messages.send(sender, "mobarena.top-header");
                List<Map.Entry<String, Integer>> list = new ArrayList<>(records.entrySet());
                list.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
                if (list.isEmpty()) messages.send(sender, "mobarena.top-empty");
                for (int i = 0; i < Math.min(10, list.size()); i++) {
                    messages.send(sender, "mobarena.top-line", Messages.text("place", i + 1),
                            Messages.text("player", names.getOrDefault(list.get(i).getKey(), "?")), Messages.text("wave", list.get(i).getValue()));
                }
            }
            case "leave" -> {
                if (sender instanceof Player p) {
                    if (!playing.containsKey(p.getUniqueId())) messages.send(p, "mobarena.not-in-game");
                    else leave(p, true);
                }
            }
            case "join" -> {
                if (!(sender instanceof Player p)) {
                    messages.send(sender, "mobarena.players-only");
                    return;
                }
                Arena a = args.length > 1 ? s.arenas().get(args[1].toLowerCase(Locale.ROOT)) : pickArena(s);
                if (a == null) {
                    messages.send(p, "mobarena.unknown", Messages.text("arena", args.length > 1 ? args[1] : ""));
                    return;
                }
                join(p, a);
            }
            case "start" -> {
                if (!sender.hasPermission("fadedrun.mobarena.admin")) {
                    messages.send(sender, "mobarena.no-permission");
                    return;
                }
                Game g = args.length > 1 ? games.get(args[1].toLowerCase(Locale.ROOT)) : null;
                if (g == null || g.state != State.LOBBY || g.players.isEmpty()) {
                    messages.send(sender, "mobarena.nothing-to-start");
                    return;
                }
                g.countdown = 1;
            }
            case "stop" -> {
                if (!sender.hasPermission("fadedrun.mobarena.admin")) {
                    messages.send(sender, "mobarena.no-permission");
                    return;
                }
                Game g = args.length > 1 ? games.get(args[1].toLowerCase(Locale.ROOT)) : null;
                if (g != null) end(g, false);
                messages.send(sender, "mobarena.stopped");
            }
            default -> messages.send(sender, "mobarena.usage");
        }
    }

    /** The arena with a lobby already filling, otherwise the first free one. */
    private Arena pickArena(Settings s) {
        for (Game g : games.values()) {
            if (g.state == State.LOBBY && g.players.size() < s.maxPlayers()) return g.arena;
        }
        for (Arena a : s.arenas().values()) {
            if (!games.containsKey(a.id())) return a;
        }
        return null;
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
            List<String> out = new ArrayList<>(List.of("join", "leave", "list", "top"));
            if (source.getSender().hasPermission("fadedrun.mobarena.admin")) {
                out.add("start");
                out.add("stop");
            }
            return out;
        }
        if (args.length == 2) return new ArrayList<>(settings.get().arenas().keySet());
        return List.of();
    }
}
