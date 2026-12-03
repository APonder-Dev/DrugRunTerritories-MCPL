/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.season.Rewards;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.ui.Messages;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.io.File;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;

/**
 * Duels ({@code /duel <player>}, {@code /duel accept}). Both players fight in an arena with their own gear and lose
 * nothing: a hit that would kill ends the duel instead, so there is no death (no drops, Loot Keys, bounties, Heat or kill
 * stats). Afterwards both are healed and sent back to where they were. Leaving mid-duel is a loss; running out of time is
 * a draw. Ranked: each player has an Elo rating ({@code /duel top}, {@code /duel stats}); accounts that share a
 * connection, and the same pair again within {@code pair-cooldown}, don't change ratings. Arenas are set in game with
 * {@code /duel arena set <name> a|b} and kept in {@code duel-arenas.yml}. At season end the top players get the season
 * rewards and ratings start over.
 */
public final class DuelService implements Listener, BasicCommand {

    /** Settings from streets.yml {@code duels}. */
    public record Settings(boolean enabled, int requestSeconds, int countdownSeconds, int maxMinutes, int startRating, int kFactor,
                           long pairCooldownMs, List<String> allowedCommands, List<List<String>> seasonRewards) {
    }

    record Arena(String name, Location a, Location b) {
        boolean ready() {
            return a != null && b != null;
        }
    }

    static final class Duel {
        final UUID p1;
        final UUID p2;
        final Arena arena;
        final Location back1;
        final Location back2;
        final boolean ranked;
        volatile boolean fighting;
        final long endsAt;

        Duel(UUID p1, UUID p2, Arena arena, Location back1, Location back2, boolean ranked, long endsAt) {
            this.p1 = p1;
            this.p2 = p2;
            this.arena = arena;
            this.back1 = back1;
            this.back2 = back2;
            this.ranked = ranked;
            this.endsAt = endsAt;
        }

        UUID other(UUID id) {
            return id.equals(p1) ? p2 : p1;
        }
    }

    record Rating(int rating, int wins, int losses) {
    }

    /** Pure Elo: the winner's gain (the loser loses the same). */
    static int eloGain(int winner, int loser, int k) {
        double expected = 1D / (1D + Math.pow(10D, (loser - winner) / 400D));
        return (int) Math.max(1, Math.round(k * (1D - expected)));
    }

    private final Plugin plugin;
    private final DataStore store;
    private final Supplier<Settings> settings;
    private final AltWatch alts;
    private final Predicate<Player> busy;
    private final Messages messages;
    private final Executor mainThread;
    private final Logger logger;
    private final File arenaFile;
    private final Map<String, Arena> arenas = new LinkedHashMap<>();
    /** target -> (challenger -> expires at) */
    private final Map<UUID, Map<UUID, Long>> requests = new ConcurrentHashMap<>();
    private final Map<UUID, Duel> duels = new ConcurrentHashMap<>();
    private final Map<String, Long> lastRankedPair = new ConcurrentHashMap<>();
    private final Map<UUID, Rating> ratings = new ConcurrentHashMap<>();

    /** @param busy players who can't duel right now (jailed, in a chase...) */
    public DuelService(Plugin plugin, DataStore store, Supplier<Settings> settings, AltWatch alts, Predicate<Player> busy,
                       Messages messages, Executor mainThread, Logger logger) {
        this.plugin = plugin;
        this.store = store;
        this.settings = settings;
        this.alts = alts;
        this.busy = busy;
        this.messages = messages;
        this.mainThread = mainThread;
        this.logger = logger;
        this.arenaFile = new File(plugin.getDataFolder(), "duel-arenas.yml");
        loadArenas();
    }

    // ------------------------------------------------------------------ arenas

    private void loadArenas() {
        arenas.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(arenaFile);
        var root = y.getConfigurationSection("arenas");
        if (root == null) return;
        for (String name : root.getKeys(false)) {
            arenas.put(name, new Arena(name, read(y, "arenas." + name + ".a"), read(y, "arenas." + name + ".b")));
        }
    }

    private static Location read(YamlConfiguration y, String path) {
        World w = Bukkit.getWorld(y.getString(path + ".world", ""));
        if (w == null) return null;
        return new Location(w, y.getDouble(path + ".x"), y.getDouble(path + ".y"), y.getDouble(path + ".z"),
                (float) y.getDouble(path + ".yaw"), (float) y.getDouble(path + ".pitch"));
    }

    private void saveArena(String name, String side, Location l) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(arenaFile);
        String p = "arenas." + name + "." + side;
        y.set(p + ".world", l.getWorld().getName());
        y.set(p + ".x", l.getX());
        y.set(p + ".y", l.getY());
        y.set(p + ".z", l.getZ());
        y.set(p + ".yaw", l.getYaw());
        y.set(p + ".pitch", l.getPitch());
        try {
            y.save(arenaFile);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not save duel-arenas.yml", e);
        }
        loadArenas();
    }

    /** Re-reads duel-arenas.yml (on /fadedrun admin reload). */
    public void reloadArenas() {
        loadArenas();
    }

    /** Whether there is ground within 6 blocks under a spawn, so a missing arena can't drop players into the void. */
    private static boolean hasFloor(Location l) {
        for (int dy = 1; dy <= 6; dy++) {
            if (l.clone().subtract(0, dy, 0).getBlock().getType().isSolid()) return true;
        }
        return false;
    }

    private Arena freeArena() {
        if (arenas.values().stream().noneMatch(Arena::ready)) loadArenas(); // worlds may load after us
        for (Arena a : arenas.values()) {
            if (!a.ready() || !hasFloor(a.a()) || !hasFloor(a.b())) continue;
            boolean used = duels.values().stream().anyMatch(d -> d.arena.name().equals(a.name()));
            if (!used) return a;
        }
        return null;
    }

    // ------------------------------------------------------------------ ratings

    public void load() {
        String t = store.table("duel_ratings");
        store.query(c -> {
            Map<UUID, Rating> rows = new HashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT player, rating, wins, losses FROM " + t);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.put(UUID.fromString(rs.getString(1)), new Rating(rs.getInt(2), rs.getInt(3), rs.getInt(4)));
            }
            return rows;
        }).thenAccept(rows -> mainThread.execute(() -> rows.forEach(ratings::putIfAbsent))).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not load duel ratings", e);
            return null;
        });
    }

    private Rating rating(UUID id) {
        return ratings.getOrDefault(id, new Rating(settings.get().startRating(), 0, 0));
    }

    private void saveRating(UUID id, Rating r) {
        ratings.put(id, r);
        String t = store.table("duel_ratings");
        store.transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement(store.dialect().upsert(t, List.of("player"),
                    List.of("player", "rating", "wins", "losses", "updated_at")))) {
                ps.setString(1, id.toString());
                ps.setInt(2, r.rating());
                ps.setInt(3, r.wins());
                ps.setInt(4, r.losses());
                ps.setLong(5, System.currentTimeMillis());
                ps.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not save a duel rating", e);
            return null;
        });
    }

    List<Map.Entry<UUID, Rating>> top(int n) {
        List<Map.Entry<UUID, Rating>> all = new ArrayList<>();
        for (Map.Entry<UUID, Rating> e : ratings.entrySet()) {
            if (e.getValue().wins() + e.getValue().losses() > 0) all.add(e);
        }
        all.sort((x, y) -> Integer.compare(y.getValue().rating(), x.getValue().rating()));
        return all.size() > n ? all.subList(0, n) : all;
    }

    /** Season end: the top players get their place's rewards, then every rating starts over. */
    public void endSeason(String season) {
        List<List<String>> rewards = settings.get().seasonRewards();
        List<Map.Entry<UUID, Rating>> best = top(rewards.size());
        for (int i = 0; i < best.size(); i++) {
            String name = Bukkit.getOfflinePlayer(best.get(i).getKey()).getName();
            if (name == null) continue;
            Rewards.run(rewards.get(i), name, Map.of("place", String.valueOf(i + 1), "season", season), logger);
        }
        ratings.clear();
        String t = store.table("duel_ratings");
        store.transaction(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + t)) {
                ps.executeUpdate();
            }
            return null;
        }).exceptionally(e -> {
            logger.log(Level.WARNING, "Could not reset duel ratings", e);
            return null;
        });
    }

    // ------------------------------------------------------------------ requests and starting

    public boolean inDuel(Player p) {
        return duels.containsKey(p.getUniqueId());
    }

    private void challenge(Player from, String targetName) {
        Settings s = settings.get();
        Player to = Bukkit.getPlayerExact(targetName);
        if (to == null) {
            messages.send(from, "duel.not-online", Messages.text("player", targetName));
            return;
        }
        if (to.equals(from)) {
            messages.send(from, "duel.self");
            return;
        }
        if (inDuel(from) || inDuel(to)) {
            messages.send(from, "duel.busy", Messages.text("player", inDuel(from) ? from.getName() : to.getName()));
            return;
        }
        if (busy.test(from) || busy.test(to)) {
            messages.send(from, "duel.cant-now");
            return;
        }
        requests.computeIfAbsent(to.getUniqueId(), k -> new ConcurrentHashMap<>())
                .put(from.getUniqueId(), System.currentTimeMillis() + s.requestSeconds() * 1000L);
        messages.send(from, "duel.sent", Messages.text("player", to.getName()), Messages.text("seconds", s.requestSeconds()));
        messages.send(to, "duel.request", Messages.text("player", from.getName()), Messages.text("seconds", s.requestSeconds()));
    }

    private void accept(Player to, String fromName) {
        Map<UUID, Long> mine = requests.getOrDefault(to.getUniqueId(), Map.of());
        long now = System.currentTimeMillis();
        UUID fromId = null;
        for (Map.Entry<UUID, Long> e : mine.entrySet()) {
            if (e.getValue() < now) continue;
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null) continue;
            if (fromName == null || p.getName().equalsIgnoreCase(fromName)) {
                fromId = e.getKey();
                break;
            }
        }
        if (fromId == null) {
            messages.send(to, "duel.no-request");
            return;
        }
        mine.remove(fromId);
        Player from = Bukkit.getPlayer(fromId);
        if (from == null || inDuel(from) || inDuel(to) || busy.test(from) || busy.test(to)) {
            messages.send(to, "duel.cant-now");
            return;
        }
        Arena arena = freeArena();
        if (arena == null) {
            messages.send(to, "duel.no-arena");
            messages.send(from, "duel.no-arena");
            return;
        }
        final UUID a = fromId;
        final UUID b = to.getUniqueId();
        String pair = a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
        Long last = lastRankedPair.get(pair);
        boolean pairOk = last == null || now - last >= settings.get().pairCooldownMs();
        alts.linked(a, b).thenAccept(linked -> mainThread.execute(() -> begin(a, b, arena, pairOk && !linked, pair)));
    }

    private void begin(UUID a, UUID b, Arena arena, boolean ranked, String pair) {
        Player pa = Bukkit.getPlayer(a);
        Player pb = Bukkit.getPlayer(b);
        if (pa == null || pb == null || inDuel(pa) || inDuel(pb)) return;
        if (duels.values().stream().anyMatch(x -> x.arena.name().equals(arena.name()))) {
            messages.send(pa, "duel.no-arena");
            messages.send(pb, "duel.no-arena");
            return;
        }
        Settings s = settings.get();
        if (ranked) lastRankedPair.put(pair, System.currentTimeMillis());
        Duel d = new Duel(a, b, arena, pa.getLocation(), pb.getLocation(), ranked,
                System.currentTimeMillis() + (s.countdownSeconds() + s.maxMinutes() * 60L) * 1000L);
        duels.put(a, d);
        duels.put(b, d);
        prepare(pa);
        prepare(pb);
        pa.teleport(arena.a(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        pb.teleport(arena.b(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        for (Player p : List.of(pa, pb)) {
            messages.send(p, ranked ? "duel.starting-ranked" : "duel.starting-unranked",
                    Messages.text("player", p.equals(pa) ? pb.getName() : pa.getName()), Messages.text("seconds", s.countdownSeconds()));
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (duels.get(a) != d) return;
            d.fighting = true;
            for (UUID id : List.of(a, b)) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) messages.send(p, "duel.fight");
            }
        }, Math.max(1, s.countdownSeconds()) * 20L);
    }

    private static void prepare(Player p) {
        p.setGameMode(p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR ? GameMode.SURVIVAL : p.getGameMode());
        p.setFlying(false);
        p.setAllowFlight(false);
        heal(p);
    }

    private static void heal(Player p) {
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        p.setHealth(max == null ? 20 : max.getValue());
        p.setFoodLevel(20);
        p.setSaturation(10);
        p.setFireTicks(0);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
    }

    // ------------------------------------------------------------------ ending

    /** Ends a duel. {@code winner} null = draw. */
    private void end(Duel d, UUID winner, String how) {
        if (duels.get(d.p1) != d) return;
        duels.remove(d.p1);
        duels.remove(d.p2);
        Player a = Bukkit.getPlayer(d.p1);
        Player b = Bukkit.getPlayer(d.p2);
        for (Player p : new Player[] {a, b}) {
            if (p == null) continue;
            heal(p);
            p.teleport(p.getUniqueId().equals(d.p1) ? d.back1 : d.back2, PlayerTeleportEvent.TeleportCause.PLUGIN);
        }
        if (winner == null) {
            for (Player p : new Player[] {a, b}) if (p != null) messages.send(p, "duel.draw");
            return;
        }
        UUID loser = d.other(winner);
        String wName = nameOf(winner);
        String lName = nameOf(loser);
        int gain = 0;
        if (d.ranked) {
            Settings s = settings.get();
            Rating w = rating(winner);
            Rating l = rating(loser);
            gain = eloGain(w.rating(), l.rating(), s.kFactor());
            saveRating(winner, new Rating(w.rating() + gain, w.wins() + 1, w.losses()));
            saveRating(loser, new Rating(Math.max(0, l.rating() - gain), l.wins(), l.losses() + 1));
        }
        Bukkit.getServer().sendMessage(messages.get(d.ranked ? "duel.result-ranked" : "duel.result", Messages.text("winner", wName),
                Messages.text("loser", lName), Messages.text("how", how), Messages.text("points", gain)));
    }

    private static String nameOf(UUID id) {
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? "?" : n;
    }

    /** Runs every second: time limits and expired requests. */
    public void tick() {
        long now = System.currentTimeMillis();
        for (Duel d : new ArrayList<>(new java.util.HashSet<>(duels.values()))) {
            if (now >= d.endsAt) end(d, null, "time");
        }
        requests.values().forEach(m -> m.values().removeIf(t -> t < now));
    }

    /** Shutdown: every running duel ends as a draw and players are sent back. */
    public void stopAll() {
        for (Duel d : new ArrayList<>(new java.util.HashSet<>(duels.values()))) end(d, null, "restart");
    }

    // ------------------------------------------------------------------ the fight

    private static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    /**
     * One last-word handler for all damage to duelists (MONITOR, so other plugins' PvP blocks can't undo it):
     * <ul>
     *   <li>the two duelists can hit each other once the fight starts, whatever other plugins decided;</li>
     *   <li>outsiders can't hit duelists and duelists can't hit outsiders;</li>
     *   <li>nothing hurts a duelist during the countdown;</li>
     *   <li>a blow that would kill ends the duel instead, so nobody dies.</li>
     * </ul>
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDamage(EntityDamageEvent event) {
        Player hitter = event instanceof EntityDamageByEntityEvent ee ? attacker(ee.getDamager()) : null;
        Duel dh = hitter == null ? null : duels.get(hitter.getUniqueId());
        if (!(event.getEntity() instanceof Player victim)) {
            if (dh != null) event.setCancelled(true); // duelists don't fight anything else
            return;
        }
        Duel dv = duels.get(victim.getUniqueId());
        if (dv == null) {
            if (dh != null) event.setCancelled(true);
            return;
        }
        if (hitter != null && dh != dv) {
            event.setCancelled(true);
            return;
        }
        if (!dv.fighting) {
            event.setCancelled(true);
            return;
        }
        if (hitter != null) event.setCancelled(false);
        if (event.isCancelled()) return;
        if (event.getFinalDamage() >= victim.getHealth()) {
            event.setCancelled(true);
            end(dv, dv.other(victim.getUniqueId()), "knockout");
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onQuit(PlayerQuitEvent event) {
        Duel d = duels.get(event.getPlayer().getUniqueId());
        if (d != null) end(d, d.other(event.getPlayer().getUniqueId()), "forfeit");
        requests.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player p = event.getPlayer();
        if (!inDuel(p) || p.hasPermission("fadedrun.duel.bypass")) return;
        String label = event.getMessage().length() < 2 ? "" : event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (label.contains(":")) label = label.substring(label.indexOf(':') + 1);
        if (label.equals("duel") || settings.get().allowedCommands().contains(label)) return;
        event.setCancelled(true);
        messages.send(p, "duel.no-commands");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Duel d = duels.get(event.getPlayer().getUniqueId());
        if (d == null || event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN
                || event.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL) return;
        event.setCancelled(true);
    }

    // ------------------------------------------------------------------ /duel

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("arena")) {
            arenaCommand(sender, args);
            return;
        }
        if (!s.enabled()) {
            messages.send(sender, "duel.disabled");
            return;
        }
        switch (sub) {
            case "top" -> {
                List<Map.Entry<UUID, Rating>> best = top(10);
                messages.send(sender, "duel.top-header");
                if (best.isEmpty()) messages.send(sender, "duel.top-empty");
                for (int i = 0; i < best.size(); i++) {
                    Rating r = best.get(i).getValue();
                    messages.send(sender, "duel.top-line", Messages.text("place", i + 1), Messages.text("player", nameOf(best.get(i).getKey())),
                            Messages.text("rating", r.rating()), Messages.text("wins", r.wins()), Messages.text("losses", r.losses()));
                }
            }
            case "stats" -> {
                UUID id;
                String name;
                if (args.length >= 2) {
                    @SuppressWarnings("deprecation")
                    var op = Bukkit.getOfflinePlayerIfCached(args[1]);
                    if (op == null) {
                        messages.send(sender, "duel.not-online", Messages.text("player", args[1]));
                        return;
                    }
                    id = op.getUniqueId();
                    name = args[1];
                } else if (sender instanceof Player p) {
                    id = p.getUniqueId();
                    name = p.getName();
                } else {
                    messages.send(sender, "duel.players-only");
                    return;
                }
                Rating r = rating(id);
                messages.send(sender, "duel.stats", Messages.text("player", name), Messages.text("rating", r.rating()),
                        Messages.text("wins", r.wins()), Messages.text("losses", r.losses()));
            }
            default -> {
                if (!(sender instanceof Player p)) {
                    messages.send(sender, "duel.players-only");
                    return;
                }
                if (sub.isEmpty()) {
                    messages.send(p, "duel.usage");
                } else if (sub.equals("accept")) {
                    accept(p, args.length >= 2 ? args[1] : null);
                } else if (sub.equals("deny")) {
                    Map<UUID, Long> m = requests.remove(p.getUniqueId());
                    messages.send(p, m == null || m.isEmpty() ? "duel.no-request" : "duel.denied");
                } else if (sub.equals("leave") || sub.equals("forfeit")) {
                    Duel d = duels.get(p.getUniqueId());
                    if (d == null) messages.send(p, "duel.not-in-duel");
                    else end(d, d.other(p.getUniqueId()), "forfeit");
                } else {
                    challenge(p, args[0]);
                }
            }
        }
    }

    private void arenaCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fadedrun.duel.admin")) {
            messages.send(sender, "duel.no-permission");
            return;
        }
        if (args.length >= 4 && args[1].equalsIgnoreCase("set") && sender instanceof Player p
                && (args[3].equalsIgnoreCase("a") || args[3].equalsIgnoreCase("b"))) {
            String name = args[2].toLowerCase(Locale.ROOT);
            saveArena(name, args[3].toLowerCase(Locale.ROOT), p.getLocation());
            Arena a = arenas.get(name);
            messages.send(p, "duel.arena-set", Messages.text("arena", name), Messages.text("side", args[3].toUpperCase(Locale.ROOT)),
                    Messages.text("ready", a != null && a.ready() ? "ready" : "needs the other side"));
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("list")) {
            if (arenas.isEmpty()) messages.send(sender, "duel.arena-none");
            for (Arena a : arenas.values()) {
                messages.send(sender, "duel.arena-line", Messages.text("arena", a.name()),
                        Messages.text("ready", a.ready() ? "ready" : "needs both sides"));
            }
            return;
        }
        messages.send(sender, "duel.arena-usage");
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        CommandSender s = source.getSender();
        if (args.length <= 1) {
            List<String> out = new ArrayList<>(List.of("accept", "deny", "leave", "top", "stats"));
            if (s.hasPermission("fadedrun.duel.admin")) out.add("arena");
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
            return out;
        }
        if (args[0].equalsIgnoreCase("arena") && s.hasPermission("fadedrun.duel.admin")) {
            if (args.length == 2) return List.of("set", "list");
            if (args.length == 3) return new ArrayList<>(arenas.keySet());
            if (args.length == 4) return List.of("a", "b");
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("stats") || args[0].equalsIgnoreCase("accept"))) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        }
        return List.of();
    }
}
