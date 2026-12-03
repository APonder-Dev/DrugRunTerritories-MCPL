/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.event.ContrabandSeizeEvent;
import dev.aponder.fadedlab.api.event.HeatChangeEvent;
import dev.aponder.fadedlab.api.event.ShopTransactionCompleteEvent;
import dev.aponder.fadedlab.api.event.ShopTransactionEvent;
import dev.aponder.fadedlab.api.event.StationProcessCompleteEvent;
import dev.aponder.fadedrun.territories.season.SeasonRecap;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/** Feeds FadedLab activity into the season recap: dealer money, Warden arrests, peak Heat stars and lab jobs. */
final class RecapHooks implements Listener {

    private final SeasonRecap recap;

    RecapHooks(SeasonRecap recap) {
        this.recap = recap;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSale(ShopTransactionCompleteEvent event) {
        if (event.getType() == ShopTransactionEvent.Type.SELL) {
            recap.add(event.getPlayer().getUniqueId(), SeasonRecap.Stat.EARNED, event.getPrice());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSeize(ContrabandSeizeEvent event) {
        recap.add(event.getOfficer().getUniqueId(), SeasonRecap.Stat.ARRESTS, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHeat(HeatChangeEvent event) {
        if (event.getNewStars() > 0) recap.add(event.getPlayer().getUniqueId(), SeasonRecap.Stat.PEAK_HEAT, event.getNewStars());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJob(StationProcessCompleteEvent event) {
        if (event.getCollector() != null) recap.add(event.getCollector().getUniqueId(), SeasonRecap.Stat.LAB_JOBS, 1);
    }
}
