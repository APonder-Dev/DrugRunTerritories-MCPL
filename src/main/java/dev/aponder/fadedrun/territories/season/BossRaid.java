/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;

/**
 * The weekly boss raid: at a set day and time a raid boss (a MythicMobs mob) is spawned at the boss spot, with warnings
 * before. Damage is counted per player and added up per faction. When the boss dies, the factions are ranked by damage
 * and each faction's members who hit it at least {@code min-damage} get that place's rewards, plus Heat. If nobody kills
 * it within {@code time-limit-minutes} it leaves. {@code /bossraid} shows the next raid; admins can start or stop one.
 */
public final class BossRaid implements Listener, BasicCommand {

    /** Settings from {@code bossraid.yml}. */
    public record Settings(boolean enabled, ZoneId zone, DayOfWeek day, LocalTime time, List<Integer> warnMinutes,
                           String mob, String bossName, String world, double x, double y, double z, int timeLimitMinutes,
                           double minDamage, double heat, List<List<String>> placeRewards, List<String> everyoneRewards) {
    }

    /** Pure maths: the next start at or after {@code now}. */
    static ZonedDateTime nextStart(DayOfWeek day, LocalTime time, ZonedDateTime now) {
        ZonedDateTime c = now.with(TemporalAdjusters.nextOrSame(day)).with(time).truncatedTo(ChronoUnit.MINUTES);
        if (c.isBefore(now.truncatedTo(ChronoUnit.MINUTES))) c = c.plusWeeks(1);
        return c;
    }

    /** Pure maths: factions ranked by summed damage, best first. Players without a faction rank alone under their id. */
    static List<Map.Entry<String, Double>> rank(Map<UUID, Double> damage, Map<UUID, String> factionOf) {
        Map<String, Double> sums = new LinkedHashMap<>();
        for (Map.Entry<UUID, Double> e : damage.entrySet()) {
            String key = factionOf.getOrDefault(e.getKey(), "player:" + e.getKey());
            sums.merge(key, e.getValue(), Double::sum);
        }
        List<Map.Entry<String, Double>> out = new ArrayList<>(sums.entrySet());
        out.sort(Map.Entry.<String, Double>comparingByValue().reversed());
        return out;
    }

    private final Supplier<Settings> settings;
    private final FactionProvider factions;
    private final Messages messages;
    private final Logger logger;
    private final BiConsumer<Player, Double> addHeat;
    private final Map<UUID, Double> damage = new ConcurrentHashMap<>();
    private final Set<String> announced = new HashSet<>();
    private volatile LivingEntity boss;
    private static final long SPAWN_WAIT_MS = 10_000L;
    private final List<org.bukkit.Chunk> heldChunks = new ArrayList<>();
    private volatile Location expectingAt;
    private volatile CommandSender expectingBy;
    private volatile long expectUntil;
    private volatile long endsAt;

    /** @param addHeat adds FadedLab Heat to a player (no-op without FadedLab) */
    public BossRaid(Supplier<Settings> settings, FactionProvider factions, Messages messages, Logger logger,
                    BiConsumer<Player, Double> addHeat) {
        this.settings = settings;
        this.factions = factions;
        this.messages = messages;
        this.logger = logger;
        this.addHeat = addHeat;
    }

    public boolean active() {
        LivingEntity b = boss;
        return b != null && b.isValid() && !b.isDead();
    }

    /** Where the raid boss is now, or null when no raid is running. */
    public org.bukkit.Location bossLocation() {
        LivingEntity b = boss;
        return b != null && b.isValid() && !b.isDead() ? b.getLocation() : null;
    }

    /** Runs every 20 seconds: warnings, the scheduled start, and the time limit. */
    public void tick() {
        Settings s = settings.get();
        if (expectingAt != null && System.currentTimeMillis() > expectUntil) spawnFailed(s);
        if (active() && System.currentTimeMillis() >= endsAt) {
            boss.remove();
            boss = null;
            releaseChunks();
            damage.clear();
            Bukkit.getServer().sendMessage(messages.get("bossraid.escaped", Messages.text("boss", s.bossName())));
            return;
        }
        if (!s.enabled() || active()) return;
        ZonedDateTime now = ZonedDateTime.now(s.zone());
        ZonedDateTime next = nextStart(s.day(), s.time(), now);
        long minutesLeft = ChronoUnit.MINUTES.between(now.truncatedTo(ChronoUnit.MINUTES), next);
        String key = next.toLocalDate() + "@" + next.toLocalTime();
        if (minutesLeft == 0) {
            if (announced.add(key + ":start")) start(null);
            return;
        }
        for (int w : s.warnMinutes()) {
            if (minutesLeft == w && announced.add(key + ":" + w)) {
                Bukkit.getServer().sendMessage(messages.get("bossraid.soon", Messages.text("boss", s.bossName()),
                        Messages.text("minutes", w)));
            }
        }
        if (announced.size() > 200) announced.clear();
    }

    /**
     * Asks MythicMobs to spawn the boss. MythicMobs adds the mob on a later tick, so the raid begins when
     * {@link #watchForBoss} finds it (within {@link #SPAWN_WAIT_MS}), or reports a spawn that never came.
     * Returns false when it could not even ask (world not loaded, already waiting).
     */
    public boolean start(CommandSender by) {
        Settings s = settings.get();
        World w = Bukkit.getWorld(s.world());
        if (w == null) {
            logger.warning("Boss raid: world '" + s.world() + "' is not loaded");
            return false;
        }
        if (expectingAt != null && System.currentTimeMillis() < expectUntil) return false;
        damage.clear();
        expectingBy = by;
        expectUntil = System.currentTimeMillis() + SPAWN_WAIT_MS;
        Location at = new Location(w, s.x(), s.y(), s.z());
        Set<UUID> alreadyThere = new HashSet<>();
        w.getNearbyLivingEntities(at, 6).forEach(e -> alreadyThere.add(e.getUniqueId()));
        expectingAt = at;
        String cmd = spawnCommand(s, w);
        try {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Boss raid spawn failed: " + cmd, e);
            spawnFailed(s);
            return false;
        }
        watchForBoss(alreadyThere);
        return true;
    }

    private static String spawnCommand(Settings s, World w) {
        return "mm mobs spawn " + s.mob() + " 1 " + w.getName() + "," + s.x() + "," + s.y() + "," + s.z();
    }

    private void spawnFailed(Settings s) {
        CommandSender by = expectingBy;
        expectingAt = null;
        expectingBy = null;
        logger.warning("Boss raid: the MythicMobs mob '" + s.mob() + "' did not appear at the boss spot. Is it defined?");
        if (by != null) messages.send(by, "bossraid.spawn-failed", Messages.text("mob", s.mob()));
    }

    /** Whether a spawned mob's name matches the configured boss name (colours and case ignored). */
    static boolean nameMatches(String plainName, String bossName) {
        if (bossName == null || bossName.isBlank()) return true;
        if (plainName == null) return false;
        String want = bossName.replaceAll("<[^>]*>", "").replaceAll("[&§][0-9a-fk-orA-FK-OR]", "").trim().toLowerCase(Locale.ROOT);
        return plainName.toLowerCase(Locale.ROOT).contains(want);
    }

    /**
     * Looks around the boss spot every few ticks while we wait. The first new mob carrying the boss name becomes the raid
     * boss; the name check keeps the regular Enforcer spawner at the same spot from being taken for it. MythicMobs names
     * the mob after it is added, so a spawn event is too early to tell.
     */
    private void watchForBoss(Set<UUID> alreadyThere) {
        org.bukkit.plugin.Plugin plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(BossRaid.class);
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            Location want = expectingAt;
            if (want == null || active()) {
                task.cancel();
                return;
            }
            if (System.currentTimeMillis() > expectUntil) {
                task.cancel();
                spawnFailed(settings.get());
                return;
            }
            Settings s = settings.get();
            for (LivingEntity e : want.getWorld().getNearbyLivingEntities(want, 6)) {
                if (e instanceof Player || alreadyThere.contains(e.getUniqueId()) || !nameMatches(plainName(e), s.bossName())) continue;
                task.cancel();
                began(e, s);
                return;
            }
        }, 1L, 5L);
    }

    private static String plainName(LivingEntity e) {
        return e.customName() == null ? null
                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(e.customName());
    }

    /** Keeps the chunks around the boss loaded for the raid, so it doesn't vanish when nobody is near yet. */
    private void holdChunks(Location at) {
        releaseChunks();
        org.bukkit.plugin.Plugin plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(BossRaid.class);
        int cx = at.getBlockX() >> 4;
        int cz = at.getBlockZ() >> 4;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                org.bukkit.Chunk c = at.getWorld().getChunkAt(cx + dx, cz + dz);
                if (c.addPluginChunkTicket(plugin)) heldChunks.add(c);
            }
        }
    }

    private void releaseChunks() {
        if (heldChunks.isEmpty()) return;
        org.bukkit.plugin.Plugin plugin = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(BossRaid.class);
        heldChunks.forEach(c -> c.removePluginChunkTicket(plugin));
        heldChunks.clear();
    }

    private void began(LivingEntity e, Settings s) {
        CommandSender by = expectingBy;
        boss = e;
        holdChunks(e.getLocation());
        expectingAt = null;
        expectingBy = null;
        endsAt = System.currentTimeMillis() + s.timeLimitMinutes() * 60_000L;
        Bukkit.getServer().sendMessage(messages.get("bossraid.started", Messages.text("boss", s.bossName()),
                Messages.text("minutes", s.timeLimitMinutes())));
        if (by != null) messages.send(by, "bossraid.forced");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        LivingEntity b = boss;
        if (b == null || !event.getEntity().equals(b)) return;
        Player p = attacker(event.getDamager());
        if (p == null) return;
        double dealt = Math.min(event.getFinalDamage(), Math.max(0, b.getHealth()));
        if (dealt > 0) damage.merge(p.getUniqueId(), dealt, Double::sum);
    }

    private static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity b = boss;
        if (b == null || !event.getEntity().equals(b)) return;
        boss = null;
        releaseChunks();
        Settings s = settings.get();
        Map<UUID, Double> dealt = new HashMap<>(damage);
        damage.clear();
        Map<UUID, String> factionOf = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (UUID id : dealt.keySet()) {
            try {
                Optional<FactionRef> f = factions.available() ? factions.factionOf(id) : Optional.empty();
                if (f.isPresent() && f.get().normal()) {
                    factionOf.put(id, f.get().id());
                    names.put(f.get().id(), f.get().name());
                }
            } catch (RuntimeException ignored) {
                // no faction answer: ranks alone
            }
        }
        List<Map.Entry<String, Double>> ranking = rank(dealt, factionOf);
        Bukkit.getServer().sendMessage(messages.get("bossraid.killed", Messages.text("boss", s.bossName())));
        for (int i = 0; i < ranking.size(); i++) {
            String key = ranking.get(i).getKey();
            String shown = key.startsWith("player:") ? nameOf(UUID.fromString(key.substring(7))) : names.getOrDefault(key, key);
            if (i < 3) {
                Bukkit.getServer().sendMessage(messages.get("bossraid.place", Messages.text("place", i + 1), Messages.text("who", shown),
                        Messages.text("damage", Math.round(ranking.get(i).getValue()))));
            }
            List<String> rewards = i < s.placeRewards().size() ? s.placeRewards().get(i) : List.of();
            for (Map.Entry<UUID, Double> d : dealt.entrySet()) {
                String mine = factionOf.getOrDefault(d.getKey(), "player:" + d.getKey());
                if (!mine.equals(key) || d.getValue() < s.minDamage()) continue;
                Player p = Bukkit.getPlayer(d.getKey());
                if (p == null) continue;
                Rewards.run(rewards, p.getName(), Map.of("place", String.valueOf(i + 1)), logger);
                Rewards.run(s.everyoneRewards(), p.getName(), logger);
                if (s.heat() > 0) addHeat.accept(p, s.heat());
                messages.send(p, "bossraid.your-share", Messages.text("damage", Math.round(d.getValue())), Messages.text("place", i + 1));
            }
        }
    }

    private static String nameOf(UUID id) {
        String n = Bukkit.getOfflinePlayer(id).getName();
        return n == null ? "?" : n;
    }

    /** Removes a running boss (shutdown, /bossraid stop). */
    public void stop() {
        LivingEntity b = boss;
        boss = null;
        releaseChunks();
        expectingAt = null;
        expectingBy = null;
        damage.clear();
        if (b != null && b.isValid()) b.remove();
    }

    // ------------------------------------------------------------------ /bossraid

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        Settings s = settings.get();
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("start") || sub.equals("stop")) {
            if (!sender.hasPermission("fadedrun.bossraid.admin")) {
                messages.send(sender, "bossraid.no-permission");
                return;
            }
            if (sub.equals("stop")) {
                boolean was = active();
                stop();
                messages.send(sender, was ? "bossraid.stopped" : "bossraid.none");
                return;
            }
            if (active() || expectingAt != null) {
                messages.send(sender, "bossraid.already");
                return;
            }
            if (!start(sender)) messages.send(sender, "bossraid.spawn-failed", Messages.text("mob", s.mob()));
            return;
        }
        if (active()) {
            long left = Math.max(0, endsAt - System.currentTimeMillis()) / 60_000L;
            messages.send(sender, "bossraid.status-active", Messages.text("boss", s.bossName()), Messages.text("minutes", left));
            return;
        }
        if (!s.enabled()) {
            messages.send(sender, "bossraid.disabled");
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(s.zone());
        ZonedDateTime next = nextStart(s.day(), s.time(), now);
        long mins = ChronoUnit.MINUTES.between(now, next);
        String in = mins >= 1440 ? (mins / 1440) + "d " + (mins % 1440 / 60) + "h" : mins >= 60 ? (mins / 60) + "h " + (mins % 60) + "m" : mins + "m";
        String day = s.day().name().charAt(0) + s.day().name().substring(1).toLowerCase(Locale.ROOT);
        messages.send(sender, "bossraid.status", Messages.text("boss", s.bossName()), Messages.text("day", day),
                Messages.text("time", s.time().toString()), Messages.text("in", in));
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return args.length <= 1 && source.getSender().hasPermission("fadedrun.bossraid.admin") ? List.of("start", "stop") : List.of();
    }
}
