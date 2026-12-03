package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.heat.PatrolZones;
import dev.aponder.fadedrun.territories.events.EventWorlds;
import dev.aponder.fadedrun.territories.events.MobArena;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.season.BossRaid;
import dev.aponder.fadedrun.territories.season.TurfWars;
import dev.aponder.fadedrun.territories.streets.DuelService;
import dev.aponder.fadedrun.territories.territory.TerritoryService;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Keeps FadedLab's NPC Warden patrols away from FadedTerritories' own fights: players in a duel, the mob arena, an event
 * world, near a running boss raid, or standing in a territory during a Turf War are shielded. No unit spawns in faction
 * land, a safe zone, or a territory during a Turf War. Any of the services may be null (that feature is off).
 */
final class PatrolZoneHooks implements PatrolZones {

    private static final double BOSS_RANGE = 48;

    private final FactionProvider factions;
    private final TerritoryService territories;
    private final TurfWars turfWars;
    private final BossRaid bossRaid;
    private final DuelService duels;
    private final MobArena mobArena;
    private final EventWorlds eventWorlds;

    PatrolZoneHooks(FactionProvider factions, TerritoryService territories, TurfWars turfWars, BossRaid bossRaid,
                    DuelService duels, MobArena mobArena, EventWorlds eventWorlds) {
        this.factions = factions;
        this.territories = territories;
        this.turfWars = turfWars;
        this.bossRaid = bossRaid;
        this.duels = duels;
        this.mobArena = mobArena;
        this.eventWorlds = eventWorlds;
    }

    @Override
    public boolean shields(Player player) {
        if (duels != null && duels.inDuel(player)) return true;
        if (mobArena != null && mobArena.inGame(player)) return true;
        if (eventWorlds != null && eventWorlds.isEventWorld(player.getWorld().getName())) return true;
        if (bossRaid != null) {
            Location boss = bossRaid.bossLocation();
            if (boss != null && boss.getWorld().equals(player.getWorld())
                    && boss.distanceSquared(player.getLocation()) <= BOSS_RANGE * BOSS_RANGE) return true;
        }
        return inWarTerritory(player.getLocation());
    }

    @Override
    public boolean blocksSpawn(Location location) {
        if (factions != null) {
            FactionRef owner = factions.factionAt(location);
            if (owner != null && (owner.normal() || owner.kind() == FactionRef.Kind.SAFEZONE)) return true;
        }
        return inWarTerritory(location);
    }

    private boolean inWarTerritory(Location l) {
        if (turfWars == null || territories == null || !turfWars.active() || l.getWorld() == null) return false;
        return territories.registry().at(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ()).isPresent();
    }
}
