/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedlab.api.event.ContrabandSeizeEvent;
import dev.aponder.fadedlab.api.event.HeatChangeEvent;
import dev.aponder.fadedlab.api.heat.HeatSafehouse;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.season.Contracts;
import dev.aponder.fadedrun.territories.season.FactionBoosts;
import dev.aponder.fadedrun.territories.streets.BountyService;
import dev.aponder.fadedrun.territories.territory.CaptureEvent;
import dev.aponder.fadedrun.territories.territory.CaptureListener;
import dev.aponder.fadedrun.territories.territory.Region;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.territory.TerritoryType;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * FadedLab Heat and turf:
 * <ul>
 *   <li>the crew that cracks a vault (members of the capturing faction standing in the vault's region) gains Heat;</li>
 *   <li>a player's own faction land is a safehouse where Heat cools off faster, faster still with a Safehouse boost;</li>
 *   <li>reaching Most Wanted puts a server-funded bounty on the player (once per cooldown);</li>
 *   <li>weekly contracts: Warden arrests count as {@code ARRESTS}, cooling off from a big chase as {@code HEAT_ESCAPES}.</li>
 * </ul>
 */
final class HeatHooks implements CaptureListener, HeatSafehouse, Listener {

    /** Settings from streets.yml {@code heat}. */
    record Settings(boolean enabled, double vaultRaid, double capture, boolean ownLandSafehouse,
                    int bountyStars, double bountyAmount, long bountyCooldownMs, int escapeMinStars) {
    }

    private final FactionProvider factions;
    private final Supplier<Settings> settings;
    private final Supplier<BountyService> bounties;
    private final Map<UUID, Long> lastBounty = new ConcurrentHashMap<>();
    /** Highest star count reached since the player's Heat was last at zero. */
    private final Map<UUID, Integer> peak = new ConcurrentHashMap<>();

    HeatHooks(FactionProvider factions, Supplier<Settings> settings, Supplier<BountyService> bounties) {
        this.factions = factions;
        this.settings = settings;
        this.bounties = bounties;
    }

    @Override
    public void onCaptureEvent(TerritoryDefinition territory, CaptureEvent event, TerritoryState state) {
        Settings s = settings.get();
        if (!s.enabled() || !(event instanceof CaptureEvent.Completed c)) return;
        boolean vault = territory.type() == TerritoryType.VAULT;
        double amount = vault ? s.vaultRaid() : s.capture();
        if (amount <= 0) return;
        Optional<FactionRef> faction = factions.byId(c.factionId());
        if (faction.isEmpty()) return;
        Region region = territory.region();
        for (Player p : factions.onlineMembers(faction.get())) {
            Location l = p.getLocation();
            if (region != null && !region.contains(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ())) continue;
            FadedLabAPI.addHeat(p, amount, vault ? "vault-raid" : "capture");
        }
    }

    @Override
    public boolean isSafehouse(Player player) {
        Settings s = settings.get();
        if (!s.enabled() || !s.ownLandSafehouse() || !factions.available()) return false;
        Optional<FactionRef> own = factions.factionOf(player.getUniqueId());
        if (own.isEmpty() || !own.get().normal()) return false;
        FactionRef land = factions.factionAt(player.getLocation());
        return land != null && own.get().id().equals(land.id());
    }

    @Override
    public double extraMultiplier(Player player) {
        return FactionBoosts.multiplierFor(player.getUniqueId(), FactionBoosts.Kind.SAFEHOUSE);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHeat(HeatChangeEvent event) {
        Settings s = settings.get();
        if (!s.enabled()) return;
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        // Most Wanted: a bounty from the city, once per cooldown
        if (s.bountyAmount() > 0 && event.getNewStars() >= s.bountyStars() && event.getOldStars() < s.bountyStars()) {
            BountyService b = bounties.get();
            long now = System.currentTimeMillis();
            Long last = lastBounty.get(id);
            if (b != null && (last == null || now - last >= s.bountyCooldownMs())) {
                lastBounty.put(id, now);
                b.addServerBounty(id, p.getName(), s.bountyAmount());
            }
        }
        // Escapes: a chase of escape-min-stars or more that cools all the way down without an arrest
        if ("arrest".equals(event.getReason())) {
            peak.remove(id);
            return;
        }
        if (event.getNewStars() > 0) {
            peak.merge(id, event.getNewStars(), Math::max);
        } else if ("decay".equals(event.getReason())) {
            Integer top = peak.remove(id);
            Contracts c = FadedLabHookListener.contracts;
            if (top != null && top >= s.escapeMinStars() && c != null) {
                c.record(id, Contracts.Type.HEAT_ESCAPES, 1, p.getWorld().getName());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSeize(ContrabandSeizeEvent event) {
        Contracts c = FadedLabHookListener.contracts;
        if (c != null) c.record(event.getOfficer().getUniqueId(), Contracts.Type.ARRESTS, 1, event.getOfficer().getWorld().getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // bounty cooldowns survive a relog; only the chase peak is per session
        peak.remove(event.getPlayer().getUniqueId());
    }
}
