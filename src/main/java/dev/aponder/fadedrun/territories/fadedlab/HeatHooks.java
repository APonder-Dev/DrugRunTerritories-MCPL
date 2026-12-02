/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedlab.api.heat.HeatSafehouse;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.territory.CaptureEvent;
import dev.aponder.fadedrun.territories.territory.CaptureListener;
import dev.aponder.fadedrun.territories.territory.Region;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.territory.TerritoryType;
import java.util.Optional;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * FadedLab Heat from turf: the crew that cracks a vault (members of the capturing faction standing in the vault's
 * region) gains Heat, and a player's own faction land is a safehouse where Heat cools off faster.
 */
final class HeatHooks implements CaptureListener, HeatSafehouse {

    /** Settings from streets.yml {@code heat}. */
    record Settings(boolean enabled, double vaultRaid, double capture, boolean ownLandSafehouse) {
    }

    private final FactionProvider factions;
    private final Supplier<Settings> settings;

    HeatHooks(FactionProvider factions, Supplier<Settings> settings) {
        this.factions = factions;
        this.settings = settings;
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
}
