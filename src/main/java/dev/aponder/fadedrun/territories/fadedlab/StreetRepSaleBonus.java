/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedlab.api.event.ContrabandSeizeEvent;
import dev.aponder.fadedlab.api.event.ShopTransactionEvent;
import dev.aponder.fadedlab.economy.ShopEntry;
import dev.aponder.fadedlab.stats.Stat;
import dev.aponder.fadedrun.territories.streets.StreetRep;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Street Rep and FadedLab: a higher rep tier raises what dealers pay (never above the dealer's own buy-back price, the
 * same ceiling FadedLab and the territory bonus use), and a police seizure costs the suspect rep.
 */
final class StreetRepSaleBonus implements Listener {

    private final Supplier<StreetRep> rep;

    StreetRepSaleBonus(Supplier<StreetRep> rep) {
        this.rep = rep;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTransaction(ShopTransactionEvent event) {
        StreetRep r = rep.get();
        if (r == null || event.getType() != ShopTransactionEvent.Type.SELL || event.getAmount() <= 0) {
            return;
        }
        double price = event.getPrice();
        if (!(price > 0) || Double.isInfinite(price)) {
            return;
        }
        Player player = event.getPlayer();
        double multiplier = r.sellMultiplier(player.getUniqueId());
        if (multiplier <= 1) {
            return;
        }
        double boosted = price * multiplier;
        ShopEntry entry = event.getEntry();
        if (entry != null && entry.canBuy()) {
            boosted = Math.min(boosted, entry.buyPrice() * event.getAmount() * FadedLabAPI.getMultiplier(player.getUniqueId(), Stat.BUY_PRICE));
        }
        if (boosted > price) {
            event.setPrice(boosted);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSeize(ContrabandSeizeEvent event) {
        StreetRep r = rep.get();
        if (r != null && event.getSuspect() != null) {
            r.onSeized(event.getSuspect().getUniqueId());
        }
    }
}
