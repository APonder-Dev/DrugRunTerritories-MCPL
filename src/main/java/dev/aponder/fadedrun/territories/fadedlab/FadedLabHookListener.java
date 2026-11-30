/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.event.PlantDestroyEvent;
import dev.aponder.fadedlab.api.event.ShopTransactionCompleteEvent;
import dev.aponder.fadedlab.api.event.ShopTransactionEvent;
import dev.aponder.fadedlab.api.event.StationProcessCompleteEvent;
import dev.aponder.fadedrun.territories.config.Settings;
import dev.aponder.fadedrun.territories.faction.FactionLookupException;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.progression.ProgressionService;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Listeners for the FadedLab hooks added after FadedLab 1.0.0 ({@code PlantDestroyEvent},
 * {@code ShopTransactionCompleteEvent}, {@code StationProcessCompleteEvent}). Registered only when
 * the installed FadedLab has them; see {@link FadedLabIntegration#hasExtendedApi()}.
 */
final class FadedLabHookListener implements Listener {

    /** Family Wars scoring; set by the plugin when families are on. */
    static volatile dev.aponder.fadedrun.territories.families.FamilyService families;

    /** Street Rep; set by the plugin when it is on. */
    static volatile dev.aponder.fadedrun.territories.streets.StreetRep rep;

    /** Weekly contracts; set by the plugin. */
    static volatile dev.aponder.fadedrun.territories.season.Contracts contracts;

    private final FactionProvider factions;
    private final ProgressionService progression;
    private final Supplier<Settings> settings;

    FadedLabHookListener(FactionProvider factions, ProgressionService progression, Supplier<Settings> settings) {
        this.factions = factions;
        this.progression = progression;
        this.settings = settings;
    }

    /** Explosion drops follow {@code raiding.plant-explosion-drops}. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDestroy(PlantDestroyEvent event) {
        if (event.getCause() == PlantDestroyEvent.Cause.EXPLOSION) {
            event.setExperience(PlantAuthorizationListener.applyExplosionDrops(event.getDrops(), event.getExperience(),
                    settings.get().raiding()));
        }
    }

    /** Paid dealer sales count towards faction sale statistics and milestones. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onSaleCompleted(ShopTransactionCompleteEvent event) {
        if (event.getType() != ShopTransactionEvent.Type.SELL || event.getAmount() <= 0 || !(event.getPrice() >= 0)) {
            return;
        }
        if (families != null) {
            families.onSale(event.getPlayer().getUniqueId(), event.getPrice());
        }
        if (rep != null) {
            rep.onSale(event.getPlayer().getUniqueId(), event.getPrice());
        }
        if (contracts != null) {
            contracts.record(event.getPlayer().getUniqueId(), dev.aponder.fadedrun.territories.season.Contracts.Type.SELL_MONEY,
                    event.getPrice(), event.getPlayer().getWorld().getName());
        }
        try {
            factions.factionOf(event.getPlayer().getUniqueId())
                    .ifPresent(f -> progression.recordSale(f.id(), event.getAmount(), event.getPrice()));
        } catch (FactionLookupException e) {
            // No faction data, no statistic.
        }
    }

    /** Collected processing jobs count towards faction processing statistics. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onProcessed(StationProcessCompleteEvent event) {
        Player collector = event.getCollector();
        if (collector == null) {
            return;
        }
        if (families != null) {
            families.onStationJob(collector.getUniqueId());
        }
        if (rep != null) {
            rep.onStationJob(collector.getUniqueId());
        }
        if (contracts != null) {
            contracts.record(collector.getUniqueId(), dev.aponder.fadedrun.territories.season.Contracts.Type.STATION_JOBS, 1,
                    collector.getWorld().getName());
        }
        try {
            factions.factionOf(collector.getUniqueId()).ifPresent(f -> progression.recordProcessing(f.id()));
        } catch (FactionLookupException e) {
            // No faction data, no statistic.
        }
    }
}
