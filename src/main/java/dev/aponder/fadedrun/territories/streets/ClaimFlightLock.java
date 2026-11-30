/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import dev.aponder.fadedrun.territories.faction.FactionLookupException;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;

/**
 * Claim-only flight: survival players may only fly inside land owned by their own faction (optionally allies).
 * Works with any flight plugin (FadedRun uses TempFly for fly time): flight is switched off when a player leaves their
 * land, and switching it on elsewhere is refused. Players with {@code fadedrun.fly.bypass} (staff) and creative or
 * spectator players are never touched. A player who loses flight is spared the fall damage.
 */
public final class ClaimFlightLock implements Listener {

    /** Settings from {@code streets.yml} {@code claim-flight}. */
    public record Settings(boolean enabled, boolean allowAllies, Set<String> worlds) {
    }

    private final FactionProvider factions;
    private final Supplier<Settings> settings;
    private final Supplier<Messages> messages;
    private final Map<UUID, Long> noFallUntil = new ConcurrentHashMap<>();

    public ClaimFlightLock(FactionProvider factions, Supplier<Settings> settings, Supplier<Messages> messages) {
        this.factions = factions;
        this.settings = settings;
        this.messages = messages;
    }

    private boolean exempt(Player p) {
        GameMode m = p.getGameMode();
        return m == GameMode.CREATIVE || m == GameMode.SPECTATOR || p.hasPermission("fadedrun.fly.bypass");
    }

    /** Whether the player may fly at the location. */
    boolean mayFly(Player p, Location at) {
        Settings s = settings.get();
        if (!s.enabled() || exempt(p)) return true;
        if (!s.worlds().isEmpty() && !s.worlds().contains(at.getWorld().getName())) return true;
        try {
            Optional<FactionRef> own = factions.factionOf(p.getUniqueId());
            if (own.isEmpty() || !own.get().normal()) return false;
            FactionRef land = factions.factionAt(at);
            if (land == null || !land.normal()) return false;
            if (land.id().equals(own.get().id())) return true;
            return s.allowAllies() && factions.relation(own.get(), land) == dev.aponder.fadedrun.territories.api.FactionRelation.ALLY;
        } catch (FactionLookupException e) {
            return false;
        }
    }

    private void ground(Player p) {
        if (!p.getAllowFlight() && !p.isFlying()) return;
        p.setFlying(false);
        p.setAllowFlight(false);
        noFallUntil.put(p.getUniqueId(), System.currentTimeMillis() + 10_000L);
        messages.get().send(p, "flight.left-claim");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onToggle(PlayerToggleFlightEvent event) {
        if (event.isFlying() && !mayFly(event.getPlayer(), event.getPlayer().getLocation())) {
            event.setCancelled(true);
            event.getPlayer().setAllowFlight(false);
            messages.get().send(event.getPlayer(), "flight.not-here");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        if (to.getBlockX() == event.getFrom().getBlockX() && to.getBlockZ() == event.getFrom().getBlockZ()
                && to.getWorld() == event.getFrom().getWorld()) {
            return;
        }
        Player p = event.getPlayer();
        if ((p.isFlying() || p.getAllowFlight()) && !mayFly(p, to)) ground(p);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player p = event.getPlayer();
        Location to = event.getTo();
        // after the teleport has happened
        Bukkit.getScheduler().runTask(Bukkit.getPluginManager().getPlugin("FadedTerritories"), () -> {
            if (p.isOnline() && (p.isFlying() || p.getAllowFlight()) && !mayFly(p, p.getLocation())) ground(p);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onFall(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.FALL || !(event.getEntity() instanceof Player p)) return;
        Long until = noFallUntil.get(p.getUniqueId());
        if (until != null) {
            if (until >= System.currentTimeMillis()) event.setCancelled(true);
            noFallUntil.remove(p.getUniqueId());
        }
    }
}
