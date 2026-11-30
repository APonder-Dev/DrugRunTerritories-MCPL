/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedlab.api.event.PlantHarvestEvent;
import dev.aponder.fadedlab.api.event.ShopTransactionEvent;
import dev.aponder.fadedlab.api.modifier.ModifierProvider;
import dev.aponder.fadedlab.economy.ShopEntry;
import dev.aponder.fadedlab.plant.Plant;
import dev.aponder.fadedlab.stats.Stat;
import dev.aponder.fadedlab.station.Station;
import dev.aponder.fadedlab.station.StationRecipe;
import dev.aponder.fadedrun.territories.season.Contracts;
import dev.aponder.fadedrun.territories.season.FactionBoosts;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Season systems that touch FadedLab: faction boosters (growth and processing through a {@link ModifierProvider}, dealer
 * prices through the sale event, capped at the dealer's buy price) and weekly contract progress for harvests.
 */
final class SeasonFadedLabHooks implements Listener, ModifierProvider {

    private final Supplier<Contracts> contracts;

    SeasonFadedLabHooks(Supplier<Contracts> contracts) {
        this.contracts = contracts;
    }

    @Override
    public double growthMultiplier(Plant plant) {
        if (plant == null || !Bukkit.isPrimaryThread()) return 1;
        return FactionBoosts.multiplierFor(plant.owner(), FactionBoosts.Kind.GROW);
    }

    @Override
    public double processingMultiplier(Station station, StationRecipe recipe) {
        if (station == null || !Bukkit.isPrimaryThread()) return 1;
        return FactionBoosts.multiplierFor(station.owner(), FactionBoosts.Kind.PROCESS);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSale(ShopTransactionEvent event) {
        if (event.getType() != ShopTransactionEvent.Type.SELL || event.getAmount() <= 0) return;
        double price = event.getPrice();
        if (!(price > 0) || Double.isInfinite(price)) return;
        Player player = event.getPlayer();
        double m = FactionBoosts.multiplierFor(player.getUniqueId(), FactionBoosts.Kind.SELL);
        if (m <= 1) return;
        double boosted = price * m;
        ShopEntry entry = event.getEntry();
        if (entry != null && entry.canBuy()) {
            boosted = Math.min(boosted, entry.buyPrice() * event.getAmount() * FadedLabAPI.getMultiplier(player.getUniqueId(), Stat.BUY_PRICE));
        }
        if (boosted > price) event.setPrice(boosted);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHarvest(PlantHarvestEvent event) {
        Contracts c = contracts.get();
        if (c != null && event.isMature()) {
            c.record(event.getPlayer().getUniqueId(), Contracts.Type.HARVEST, 1, event.getPlayer().getWorld().getName());
        }
    }
}
