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

    private static volatile HeatHooks.Settings heatSettings = heatSettings(null);

    /** @return whether the installed FadedLab has NPC Warden patrols (the PatrolZones API and FadedLabAPI.dispatchPatrol) */
    public static boolean hasPatrolApi() {
        try {
            Class.forName("dev.aponder.fadedlab.api.heat.PatrolZones", false, FadedLabIntegration.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** Keeps NPC patrols out of duels, the mob arena, event worlds, boss raids and Turf War territories. */
    public static void setPatrolZones(Plugin owner, FactionProvider factions, TerritoryService territories,
                                      dev.aponder.fadedrun.territories.season.TurfWars turfWars,
                                      dev.aponder.fadedrun.territories.season.BossRaid bossRaid,
                                      dev.aponder.fadedrun.territories.streets.DuelService duels,
                                      dev.aponder.fadedrun.territories.events.MobArena mobArena,
                                      dev.aponder.fadedrun.territories.events.EventWorlds eventWorlds) {
        Bukkit.getServicesManager().register(dev.aponder.fadedlab.api.heat.PatrolZones.class,
                new PatrolZoneHooks(factions, territories, turfWars, bossRaid, duels, mobArena, eventWorlds),
                owner, ServicePriority.Normal);
    }

    /** @return whether the installed FadedLab has Heat (the HeatSafehouse API and FadedLabAPI.addHeat) */
    public static boolean hasHeatApi() {
        try {
            Class.forName("dev.aponder.fadedlab.api.heat.HeatSafehouse", false, FadedLabIntegration.class.getClassLoader());
            Class.forName("dev.aponder.fadedlab.api.event.HeatChangeEvent", false, FadedLabIntegration.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Heat and turf: vault raids add Heat to the crew in the vault, a player's own faction land is a safehouse (faster
     * with a Safehouse boost), Most Wanted puts a server bounty on the player, and arrests and chase escapes count for
     * weekly contracts. Settings come from streets.yml {@code heat}; call {@link #reloadHeat} on reload.
     *
     * @param bounties the bounty service, or null when bounties are off
     */
    public static void setHeat(Plugin owner, FactionProvider factions, TerritoryService territories,
                               org.bukkit.configuration.ConfigurationSection section,
                               dev.aponder.fadedrun.territories.streets.BountyService bounties) {
        reloadHeat(section);
        HeatHooks hooks = new HeatHooks(factions, () -> heatSettings, () -> bounties);
        territories.addListener(hooks);
        Bukkit.getPluginManager().registerEvents(hooks, owner);
        Bukkit.getServicesManager().register(dev.aponder.fadedlab.api.heat.HeatSafehouse.class, hooks, owner, ServicePriority.Normal);
    }

    public static void reloadHeat(org.bukkit.configuration.ConfigurationSection s) {
        heatSettings = heatSettings(s);
    }

    private static HeatHooks.Settings heatSettings(org.bukkit.configuration.ConfigurationSection s) {
        if (s == null) return new HeatHooks.Settings(true, 30, 0, true, 5, 25_000, 12 * 3_600_000L, 3);
        long cooldown;
        try {
            cooldown = java.time.Duration.parse("PT" + s.getString("most-wanted-bounty.cooldown", "12h").toUpperCase(java.util.Locale.ROOT)).toMillis();
        } catch (RuntimeException e) {
            cooldown = 12 * 3_600_000L;
        }
        return new HeatHooks.Settings(s.getBoolean("enabled", true), s.getDouble("vault-raid", 30), s.getDouble("capture", 0),
                s.getBoolean("own-land-safehouse", true), s.getInt("most-wanted-bounty.stars", 5),
                s.getDouble("most-wanted-bounty.amount", 25_000), cooldown, s.getInt("escape-min-stars", 3));
    }

    /** @return whether the installed FadedLab can take a refine bonus from providers (Alembic) */
    public static boolean hasRefineApi() {
        try {
            dev.aponder.fadedlab.api.modifier.ModifierProvider.class.getMethod("refineBonus",
                    dev.aponder.fadedlab.station.Station.class, dev.aponder.fadedlab.station.StationRecipe.class);
            return true;
        } catch (NoSuchMethodException | LinkageError e) {
            return false;
        }
    }

    /** Registers the faction Alembic's station effects. */
    public static void setAlembic(Plugin owner) {
        Bukkit.getServicesManager().register(ModifierProvider.class, new AlembicModifier(), owner, ServicePriority.Normal);
    }

    /** @return whether the installed FadedLab can confiscate station jobs and report Wardens on duty (lab warrants) */
    public static boolean hasWarrantApi() {
        try {
            dev.aponder.fadedlab.api.FadedLabAPI.class.getMethod("confiscateStation", org.bukkit.block.Block.class, Player.class);
            dev.aponder.fadedlab.api.FadedLabAPI.class.getMethod("isOnDuty", Player.class);
            return true;
        } catch (NoSuchMethodException | LinkageError e) {
            return false;
        }
    }

    /** Lab warrants ({@code /warrant}). Returns the command to register. */
    public static io.papermc.paper.command.brigadier.BasicCommand setWarrants(Plugin owner, FactionProvider factions,
            Supplier<WarrantService.Settings> settings, Supplier<dev.aponder.fadedrun.territories.economy.EconomyGateway> economy,
            Messages messages) {
        WarrantService w = new WarrantService(factions, settings, economy, messages);
        Bukkit.getPluginManager().registerEvents(w, owner);
        return w;
    }

    /** Informants ({@code /tip}). Returns the command to register. */
    public static io.papermc.paper.command.brigadier.BasicCommand informants(FactionProvider factions,
            Supplier<InformantService.Settings> settings, Supplier<dev.aponder.fadedrun.territories.economy.EconomyGateway> economy,
            dev.aponder.fadedrun.territories.streets.AltWatch alts, Messages messages, java.util.concurrent.Executor mainThread,
            Logger logger, java.io.File dataFolder) {
        return new InformantService(factions, settings, economy, alts, messages, mainThread, logger, dataFolder);
    }

    /** Adds FadedLab Heat (boss raid rewards). */
    public static void addHeat(Player player, double amount, String reason) {
        dev.aponder.fadedlab.api.FadedLabAPI.addHeat(player, amount, reason);
    }

    /** Players who can't start a duel: jailed, wanted (in a chase), or a Warden on duty. */
    public static java.util.function.Predicate<Player> duelBusy() {
        return p -> {
            try {
                return dev.aponder.fadedlab.api.FadedLabAPI.isJailed(p) || dev.aponder.fadedlab.api.FadedLabAPI.getHeatStars(p) > 0
                        || dev.aponder.fadedlab.api.FadedLabAPI.isOnDuty(p);
            } catch (LinkageError | RuntimeException e) {
                return false;
            }
        };
    }

    /** Feeds dealer money, arrests, peak Heat and lab jobs into the season recap. */
    public static void setRecap(Plugin owner, dev.aponder.fadedrun.territories.season.SeasonRecap recap) {
        Bukkit.getPluginManager().registerEvents(new RecapHooks(recap), owner);
    }

    /** FadedLab item id of a stack, or null. */
    public static String itemId(org.bukkit.inventory.ItemStack stack) {
        return dev.aponder.fadedlab.api.FadedLabAPI.getItemId(stack);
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
