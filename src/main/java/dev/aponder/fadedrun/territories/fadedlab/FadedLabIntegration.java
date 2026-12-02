/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedrun.territories.config.Settings;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.progression.ProgressionService;
import dev.aponder.fadedrun.territories.raid.FadedLabBlocks;
import dev.aponder.fadedrun.territories.territory.TerritoryRegistry;
import dev.aponder.fadedrun.territories.territory.TerritoryService;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.util.function.BiPredicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import dev.aponder.fadedlab.api.modifier.ModifierProvider;

/**
 * Entry point for the FadedLab integration. This is the only class outside this package that
 * mentions FadedLab, and it only touches FadedLab classes after confirming FadedLab is enabled, so
 * FadedTerritories loads fine without FadedLab installed.
 */
public final class FadedLabIntegration {

    private FadedLabIntegration() {
    }

    /** @return whether the FadedLab plugin is installed and enabled */
    public static boolean present() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FadedLab");
        return plugin != null && plugin.isEnabled();
    }

    /**
     * @return whether the installed FadedLab has the hooks added after 1.0.0 (ModifierProvider,
     *         PlantDestroyEvent, ShopTransactionCompleteEvent, StationProcessCompleteEvent)
     */
    /** Lets dealer sales and station jobs score Family Wars points. */
    public static void setFamilies(dev.aponder.fadedrun.territories.families.FamilyService families) {
        FadedLabHookListener.families = families;
    }

    /** Lets dealer sales, station jobs and seizures change Street Rep, and rep raise dealer prices. */
    public static void setStreetRep(Plugin owner, dev.aponder.fadedrun.territories.streets.StreetRep rep) {
        FadedLabHookListener.rep = rep;
        Bukkit.getPluginManager().registerEvents(new StreetRepSaleBonus(() -> FadedLabHookListener.rep), owner);
    }

    /** Faction boosters (growth, processing, sale prices) and contract progress for sales, station jobs and harvests. */
    public static void setSeason(Plugin owner, dev.aponder.fadedrun.territories.season.Contracts contracts) {
        FadedLabHookListener.contracts = contracts;
        SeasonFadedLabHooks hooks = new SeasonFadedLabHooks(() -> FadedLabHookListener.contracts);
        Bukkit.getPluginManager().registerEvents(hooks, owner);
        Bukkit.getServicesManager().register(ModifierProvider.class, hooks, owner, ServicePriority.Normal);
    }

    private static volatile HeatHooks.Settings heatSettings = new HeatHooks.Settings(true, 30, 0, true);

    /** @return whether the installed FadedLab has Heat (the HeatSafehouse API and FadedLabAPI.addHeat) */
    public static boolean hasHeatApi() {
        try {
            Class.forName("dev.aponder.fadedlab.api.heat.HeatSafehouse", false, FadedLabIntegration.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Heat from turf: vault raids (and optionally captures) add Heat to the crew in the region, and a player's own
     * faction land is a safehouse. Settings come from streets.yml {@code heat}; call {@link #reloadHeat} on reload.
     */
    public static void setHeat(Plugin owner, FactionProvider factions, TerritoryService territories,
                               org.bukkit.configuration.ConfigurationSection section) {
        reloadHeat(section);
        HeatHooks hooks = new HeatHooks(factions, () -> heatSettings);
        territories.addListener(hooks);
        Bukkit.getServicesManager().register(dev.aponder.fadedlab.api.heat.HeatSafehouse.class, hooks, owner, ServicePriority.Normal);
    }

    public static void reloadHeat(org.bukkit.configuration.ConfigurationSection s) {
        heatSettings = s == null ? new HeatHooks.Settings(true, 30, 0, true)
                : new HeatHooks.Settings(s.getBoolean("enabled", true), s.getDouble("vault-raid", 30),
                        s.getDouble("capture", 0), s.getBoolean("own-land-safehouse", true));
    }

    public static boolean hasExtendedApi() {
        ClassLoader loader = FadedLabIntegration.class.getClassLoader();
        for (String name : new String[] {"dev.aponder.fadedlab.api.modifier.ModifierProvider",
                "dev.aponder.fadedlab.api.event.PlantDestroyEvent", "dev.aponder.fadedlab.api.event.ShopTransactionCompleteEvent",
                "dev.aponder.fadedlab.api.event.StationProcessCompleteEvent"}) {
            try {
                Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        }
        return true;
    }

    /**
     * Registers FadedLab listeners, and with a FadedLab that has the extended API also the growth and
     * processing bonus provider and the sale/processing statistics listener.
     *
     * @param extraBuildCheck additional build permission (WorldGuard) applied to plant footprints
     *
     * @return block lookups for the raid layer
     */
    public static FadedLabBlocks register(Plugin owner, FactionProvider factions, TerritoryService territories,
                                         Supplier<Settings> settings, Supplier<TerritoryRegistry> registry, Messages messages,
                                         ProgressionService progression, Logger logger,
                                         BiPredicate<Player, Location> extraBuildCheck) {
        Bukkit.getPluginManager().registerEvents(
                new PlantAuthorizationListener(factions, settings, registry, messages, progression, logger, extraBuildCheck), owner);
        Bukkit.getPluginManager().registerEvents(new StationAccessListener(factions, settings, messages), owner);
        Bukkit.getPluginManager().registerEvents(new DealerBonusListener(factions, territories, settings, logger), owner);
        if (hasExtendedApi()) {
            Bukkit.getPluginManager().registerEvents(new FadedLabHookListener(factions, progression, settings), owner);
            Bukkit.getServicesManager().register(ModifierProvider.class,
                    new TerritoryModifierProvider(factions, territories, Bukkit::isPrimaryThread), owner, ServicePriority.Normal);
        } else {
            logger.warning("This FadedLab build has no ModifierProvider/PlantDestroyEvent API: growth and processing bonuses and"
                    + " sale/processing statistics are inactive. Update FadedLab to enable them.");
        }
        return new FadedLabBlocksAdapter();
    }
}
