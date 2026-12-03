/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories;

import dev.aponder.fadedrun.territories.api.ApiImpl;
import dev.aponder.fadedrun.territories.api.FadedTerritoriesApi;
import dev.aponder.fadedrun.territories.api.LootKeyFactionPolicy;
import dev.aponder.fadedrun.territories.audit.AuditLog;
import dev.aponder.fadedrun.territories.bonus.BonusType;
import dev.aponder.fadedrun.territories.command.FadedRunCommand;
import dev.aponder.fadedrun.territories.config.ConfigFiles;
import dev.aponder.fadedrun.territories.config.LocalConfigFiles;
import dev.aponder.fadedrun.territories.config.Settings;
import dev.aponder.fadedrun.territories.config.SettingsLoader;
import dev.aponder.fadedrun.territories.core.CoreFactionBridge;
import dev.aponder.fadedrun.territories.fadedlab.FadedLabIntegration;
import dev.aponder.fadedrun.territories.economy.EconomyGateway;
import dev.aponder.fadedrun.territories.economy.IncomeService;
import dev.aponder.fadedrun.territories.economy.PayoutRepository;
import dev.aponder.fadedrun.territories.economy.VaultEconomyGateway;
import dev.aponder.fadedrun.territories.faction.FactionChangeListener;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionsUuidProvider;
import dev.aponder.fadedrun.territories.hook.TerritoryPlaceholders;
import dev.aponder.fadedrun.territories.hook.WorldGuardHook;
import dev.aponder.fadedrun.territories.lootkey.FactionKillPolicy;
import dev.aponder.fadedrun.territories.progression.CaptureRewardListener;
import dev.aponder.fadedrun.territories.progression.ProgressionRepository;
import dev.aponder.fadedrun.territories.progression.ProgressionService;
import dev.aponder.fadedrun.territories.progression.RewardCommandListener;
import dev.aponder.fadedrun.territories.raid.ArenaProtectionListener;
import dev.aponder.fadedrun.territories.raid.FadedLabBlocks;
import dev.aponder.fadedrun.territories.raid.ExplosionListener;
import dev.aponder.fadedrun.territories.raid.RaidVictoryListener;
import dev.aponder.fadedrun.territories.storage.DataStore;
import dev.aponder.fadedrun.territories.storage.HikariDataStore;
import dev.aponder.fadedrun.territories.storage.Migrations;
import dev.aponder.fadedrun.territories.territory.AfkTracker;
import dev.aponder.fadedrun.territories.territory.BukkitParticipantSource;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinitionCodec;
import dev.aponder.fadedrun.territories.territory.TerritoryEditor;
import dev.aponder.fadedrun.territories.territory.TerritoryRegistry;
import dev.aponder.fadedrun.territories.territory.TerritoryRepository;
import dev.aponder.fadedrun.territories.territory.TerritoryService;
import dev.aponder.fadedrun.territories.ui.Announcer;
import dev.aponder.fadedrun.territories.ui.CaptureDisplay;
import dev.aponder.fadedrun.territories.ui.FactionNames;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.io.IOException;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * FadedTerritories plugin entry point. Wires the services together; gameplay logic lives in the
 * feature packages.
 *
 * <p>Startup reads stored state synchronously, before the server starts ticking, so territories
 * are never evaluated with missing data. After startup every database call is asynchronous.
 */
public final class FadedTerritoriesPlugin extends JavaPlugin implements Listener {

    private static final long STARTUP_DB_TIMEOUT_SECONDS = 30;

    private ConfigFiles files;
    private volatile Settings settings;
    private DataStore dataStore;
    private FactionProvider factions;
    private Messages messages;
    private volatile dev.aponder.fadedrun.territories.streets.StreetsSettings streets;
    private volatile dev.aponder.fadedrun.territories.families.FamilySettings familySettings;
    private volatile dev.aponder.fadedrun.territories.streets.ClaimFlightLock.Settings flightSettings;
    private dev.aponder.fadedrun.territories.families.FamilyService families;
    private volatile dev.aponder.fadedrun.territories.stalls.StallSettings stallSettings;
    private dev.aponder.fadedrun.territories.stalls.StallService stalls;
    private volatile dev.aponder.fadedrun.territories.fund.SeasonFund.Settings fundSettings;
    private volatile dev.aponder.fadedrun.territories.streets.StashHunt.Settings stashSettings;
    private volatile dev.aponder.fadedrun.territories.streets.FoundersService.Settings founderSettings;
    private volatile dev.aponder.fadedrun.territories.streets.AltWatch.Settings altSettings;
    private volatile dev.aponder.fadedrun.territories.streets.ReferralService.Settings referralSettings;
    private volatile dev.aponder.fadedrun.territories.streets.FirstJoinWelcome.Settings firstJoinSettings;
    private dev.aponder.fadedrun.territories.streets.ReferralService referrals;
    private dev.aponder.fadedrun.territories.fund.MoneyReport moneyReport;
    private volatile dev.aponder.fadedrun.territories.season.FactionAlembic.Settings alembicSettings;
    private volatile dev.aponder.fadedrun.territories.fadedlab.WarrantService.Settings warrantSettings;
    private volatile dev.aponder.fadedrun.territories.streets.TransferFee.Settings transferFeeSettings;
    private volatile dev.aponder.fadedrun.territories.season.SeasonRecap.Settings recapSettings;
    private dev.aponder.fadedrun.territories.season.SeasonRecap recap;
    private volatile dev.aponder.fadedrun.territories.fadedlab.InformantService.Settings informantSettings;
    private volatile dev.aponder.fadedrun.territories.season.BossRaid.Settings bossSettings;
    private volatile dev.aponder.fadedrun.territories.streets.DuelService.Settings duelSettings;
    private volatile dev.aponder.fadedrun.territories.streets.ReportService.Settings reportSettings;
    private dev.aponder.fadedrun.territories.season.BossRaid bossRaid;
    private dev.aponder.fadedrun.territories.streets.DuelService duels;
    private volatile dev.aponder.fadedrun.territories.events.EventWorlds.Settings eventWorldSettings;
    private volatile dev.aponder.fadedrun.territories.events.MobArena.Settings mobArenaSettings;
    private dev.aponder.fadedrun.territories.events.EventWorlds eventWorlds;
    private dev.aponder.fadedrun.territories.events.MobArena mobArena;
    private dev.aponder.fadedrun.territories.events.Parkour parkour;
    private dev.aponder.fadedrun.territories.streets.StashHunt stashHunt;
    private dev.aponder.fadedrun.territories.streets.StreetRep streetRep;
    private volatile dev.aponder.fadedrun.territories.streets.StreetRep.Settings repSettings;
    private volatile dev.aponder.fadedrun.territories.raid.RaidAlerts.Settings raidAlertSettings;
    private volatile dev.aponder.fadedrun.territories.season.TurfWars.Settings turfSettings;
    private volatile dev.aponder.fadedrun.territories.season.Contracts.Settings contractSettings;
    private volatile dev.aponder.fadedrun.territories.season.Milestones.Settings milestoneSettings;
    private volatile dev.aponder.fadedrun.territories.season.FactionBoosts.Settings boostSettings;
    private volatile dev.aponder.fadedrun.territories.stalls.MarketBoard.Settings marketSettings;
    private dev.aponder.fadedrun.territories.season.TurfWars turfWars;
    private dev.aponder.fadedrun.territories.season.Contracts contracts;
    private dev.aponder.fadedrun.territories.season.Milestones milestones;
    private TerritoryService territories;
    private ProgressionService progression;
    private IncomeService income;
    private PayoutRepository payouts;
    private CaptureDisplay display;
    private AfkTracker afk;
    private EconomyGateway economy = EconomyGateway.NONE;
    private volatile FadedLabBlocks fadedLabBlocks = FadedLabBlocks.NONE;
    private boolean fadedLabActive;
    private boolean worldGuardActive;
    private boolean placeholdersActive;
    private final List<BukkitTask> tasks = new ArrayList<>();
    private final Executor mainThread = task -> {
        if (isEnabled()) {
            Bukkit.getScheduler().runTask(this, task);
        }
    };

    @Override
    public void onEnable() {
        try {
            start();
        } catch (StartupException e) {
            getLogger().severe("FadedTerritories cannot start: " + e.getMessage());
            for (String detail : e.details) {
                getLogger().severe(" - " + detail);
            }
            shutdownStorage();
            getServer().getPluginManager().disablePlugin(this);
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "FadedTerritories failed to start", e);
            shutdownStorage();
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void start() {
        files = new LocalConfigFiles(getDataFolder().toPath(), this::getResource, getLogger());

        // 1. Configuration.
        Settings loaded = loadSettings();
        settings = loaded;
        messages = new Messages();
        messages.load(loadYaml("messages.yml", true));
        List<TerritoryDefinition> definitions = loadDefinitions();

        // 2. Required plugins.
        Plugin fuuid = getServer().getPluginManager().getPlugin("FactionsUUID");
        if (fuuid == null || !fuuid.isEnabled()) {
            throw new StartupException("FactionsUUID is required and is not enabled");
        }
        Plugin core = getServer().getPluginManager().getPlugin("FadedCore");
        boolean coreActive = core != null && core.isEnabled();
        if (loaded.integrations().fadedCoreRequired() && !coreActive) {
            throw new StartupException("integrations.fadedcore.required is true but FadedCore is not enabled");
        }
        checkFadedLabRequirement(loaded, definitions);

        // 3. Storage.
        dataStore = new HikariDataStore(loaded.storage(), getDataFolder().toPath(), loaded.performance().asyncThreads(),
                loaded.performance().asyncQueueSize(), getLogger());
        int schema = await(dataStore.transaction(c -> Migrations.migrate(c, dataStore, getLogger())), "database migration");
        getLogger().info("Database ready (" + loaded.storage() + ", schema " + schema + ")");

        // 4. Services.
        factions = new FactionsUuidProvider(fuuid::isEnabled);
        FactionNames names = new FactionNames(factions);
        ProgressionRepository progressionRepo = new ProgressionRepository(dataStore);
        progression = new ProgressionService(progressionRepo, loaded.progression(), loaded.capture().maximumPerFaction(), getLogger());
        progression.enableBatching();
        long raidWindow = System.currentTimeMillis() - loaded.progression().raidVictoryCooldown().toMillis();
        progression.load(await(progressionRepo.loadAll(), "progression"), await(progressionRepo.raidVictoriesSince(raidWindow), "raid history"));

        afk = new AfkTracker();
        TerritoryRepository territoryRepo = new TerritoryRepository(dataStore);
        territories = new TerritoryService(loaded, new TerritoryRegistry(definitions), territoryRepo, factions, progression,
                new BukkitParticipantSource(factions, afk, () -> settings.capture()), mainThread, System::currentTimeMillis,
                LocalTime::now, getLogger());
        territories.initialize(await(territoryRepo.loadAll(), "territory state"));

        AuditLog audit = new AuditLog(dataStore, getLogger());
        payouts = new PayoutRepository(dataStore);
        int interrupted = await(payouts.markPendingUnknown(), "payout recovery");
        if (interrupted > 0) {
            getLogger().warning(interrupted + " payout(s) were interrupted by the last shutdown and are marked UNKNOWN."
                    + " They will not be retried. Review them with /fadedrun admin economy audit unknown");
            audit.record("SYSTEM", "economy.recovery", null, interrupted + " pending payout(s) marked UNKNOWN");
        }
        economy = hookEconomy(loaded);
        income = new IncomeService(territories, factions, progression, payouts, audit, economy, loaded.income(), mainThread,
                System::currentTimeMillis, getLogger());
        income.initialize(await(payouts.claimedPeriods(), "payout ledger"));
        territories.addOwnershipEndListener(income::ownershipEnded);

        // 5. Listeners.
        territories.addListener(new CaptureRewardListener(progression, income, territoryRepo, System::currentTimeMillis, getLogger()));
        territories.addListener(new Announcer(messages, names, () -> settings, getLogger()));
        RewardCommandListener rewardCommands = new RewardCommandListener(this, factions, () -> messages, getLogger());
        territories.addListener(rewardCommands);
        var pm = getServer().getPluginManager();
        pm.registerEvents(this, this);
        pm.registerEvents(rewardCommands, this);
        pm.registerEvents(new ExplosionListener(territories::registry, () -> settings, factions, () -> fadedLabBlocks), this);
        pm.registerEvents(new ArenaProtectionListener(territories::registry, () -> settings, getLogger()), this);
        pm.registerEvents(new FactionChangeListener(territories, id -> getLogger().info("Faction " + id
                + " disbanded; its territories were released.")), this);
        pm.registerEvents(new RaidVictoryListener(this, factions, progression, () -> settings, messages, System::currentTimeMillis), this);

        BiPredicate<Player, Location> worldGuardBuild = (p, l) -> true;
        Plugin wg = pm.getPlugin("WorldGuard");
        if (loaded.integrations().worldGuard() && loaded.protection().respectWorldGuard() && wg != null && wg.isEnabled()) {
            WorldGuardHook hook = new WorldGuardHook();
            worldGuardBuild = hook::canBuild;
            worldGuardActive = true;
        }
        if (loaded.integrations().fadedLabEnabled() && FadedLabIntegration.present()) {
            fadedLabBlocks = FadedLabIntegration.register(this, factions, territories, () -> settings, territories::registry, messages,
                    progression, getLogger(), worldGuardBuild);
            fadedLabActive = true;
        }

        // 6. Public API for FadedCore and other plugins.
        FactionKillPolicy policy = new FactionKillPolicy(factions, () -> settings.killPolicy(), territories::registry);
        getServer().getServicesManager().register(LootKeyFactionPolicy.class, policy, this, ServicePriority.Normal);
        streets = dev.aponder.fadedrun.territories.streets.StreetsSettings.from(loadYaml("streets.yml", true));
        dev.aponder.fadedrun.territories.streets.BountyService bountyService = new dev.aponder.fadedrun.territories.streets.BountyService(
                dataStore, () -> economy, () -> streets, policy, messages, mainThread, getLogger());
        bountyService.load();
        if (streets.bountiesEnabled()) {
            pm.registerEvents(bountyService, this);
            registerCommand("bounty", "Put money on a player's head", List.of("bounties"), bountyService);
        }
        dev.aponder.fadedrun.territories.streets.DailyStreakService dailyStreaks = new dev.aponder.fadedrun.territories.streets.DailyStreakService(dataStore, () -> streets, messages, mainThread, getLogger());
        pm.registerEvents(dailyStreaks, this);
        flightSettings = flightSettings(loadYaml("streets.yml", true));
        pm.registerEvents(new dev.aponder.fadedrun.territories.streets.ClaimFlightLock(factions, () -> flightSettings, () -> messages), this);
        familySettings = dev.aponder.fadedrun.territories.families.FamilySettings.from(loadYaml("families.yml", true));
        families = new dev.aponder.fadedrun.territories.families.FamilyService(dataStore, () -> familySettings, factions, policy,
                messages, mainThread, getLogger());
        families.load();
        pm.registerEvents(families, this);
        territories.addListener(families);
        registerCommand("family", "Family Wars: join a story family and fight for it", List.of("families", "fw"), families);
        if (fadedLabActive && FadedLabIntegration.hasExtendedApi()) {
            FadedLabIntegration.setFamilies(families);
        }
        stallSettings = dev.aponder.fadedrun.territories.stalls.StallSettings.from(loadYaml("stalls.yml", true));
        if (worldGuardActive) {
            stalls = new dev.aponder.fadedrun.territories.stalls.StallService(dataStore, () -> stallSettings, () -> economy, messages,
                    mainThread, getLogger());
            stalls.load();
            pm.registerEvents(stalls, this);
            registerCommand("stall", "Rent a shop stall", List.of("stalls"), stalls);
            marketSettings = dev.aponder.fadedrun.territories.stalls.MarketBoard.Settings.from(loadYaml("stalls.yml", true));
            dev.aponder.fadedrun.territories.stalls.MarketBoard market = new dev.aponder.fadedrun.territories.stalls.MarketBoard(
                    dataStore, () -> marketSettings, stalls, () -> economy, messages, mainThread, getLogger());
            market.load();
            registerCommand("market", "Featured stalls and the cheapest player shops", List.of("markets"), market);
            TerritoryPlaceholders.hookMarket(market, stalls);
        }
        fundSettings = dev.aponder.fadedrun.territories.fund.SeasonFund.Settings.from(loadYaml("fund.yml", true));
        dev.aponder.fadedrun.territories.fund.SeasonFund fund = new dev.aponder.fadedrun.territories.fund.SeasonFund(dataStore,
                () -> fundSettings, () -> economy, messages, mainThread, getLogger());
        fund.load();
        registerCommand("fund", "The Season Fund: a server-wide goal", List.of("seasonfund"), fund);
        TerritoryPlaceholders.hookFund(fund);
        stashSettings = dev.aponder.fadedrun.territories.streets.StashHunt.Settings.from(loadYaml("stashes.yml", true));
        stashHunt = new dev.aponder.fadedrun.territories.streets.StashHunt(dataStore, () -> stashSettings, messages, mainThread, getLogger());
        pm.registerEvents(stashHunt, this);
        stashHunt.loadOnline();
        registerCommand("stashes", "Hidden stashes you have found", List.of("stash"), stashHunt);
        raidAlertSettings = dev.aponder.fadedrun.territories.raid.RaidAlerts.Settings.from(loadYaml("streets.yml", true));
        pm.registerEvents(new dev.aponder.fadedrun.territories.raid.RaidAlerts(factions, () -> raidAlertSettings, () -> messages), this);
        repSettings = dev.aponder.fadedrun.territories.streets.StreetRep.Settings.from(loadYaml("streets.yml", true));
        streetRep = new dev.aponder.fadedrun.territories.streets.StreetRep(dataStore, () -> repSettings, factions, messages, mainThread, getLogger());
        pm.registerEvents(streetRep, this);
        territories.addListener(streetRep);
        streetRep.loadOnline();
        registerCommand("rep", "Your Street Rep", List.of("streetrep", "reputation"), streetRep);
        if (fadedLabActive && FadedLabIntegration.hasExtendedApi()) {
            FadedLabIntegration.setStreetRep(this, streetRep);
        }
        if (fadedLabActive && FadedLabIntegration.hasHeatApi()) {
            FadedLabIntegration.setHeat(this, factions, territories, loadYaml("streets.yml", true).getConfigurationSection("heat"),
                    streets.bountiesEnabled() ? bountyService : null);
        }
        TerritoryPlaceholders.hookRep(streetRep);
        turfSettings = dev.aponder.fadedrun.territories.season.TurfWars.Settings.from(loadYaml("turfwars.yml", true));
        turfWars = new dev.aponder.fadedrun.territories.season.TurfWars(() -> turfSettings, factions, messages, getLogger());
        pm.registerEvents(turfWars, this);
        territories.addListener(turfWars);
        registerCommand("turfwar", "Turf Wars: scheduled territory fights", List.of("turfwars", "clash"), turfWars);
        getServer().getScheduler().runTaskLater(this, turfWars::startup, 100L);
        contractSettings = dev.aponder.fadedrun.territories.season.Contracts.Settings.from(loadYaml("contracts.yml", true));
        contracts = new dev.aponder.fadedrun.territories.season.Contracts(dataStore, () -> contractSettings, factions, messages, mainThread, getLogger());
        pm.registerEvents(contracts, this);
        territories.addListener(contracts);
        contracts.loadOnline();
        final dev.aponder.fadedrun.territories.season.Contracts bountyContracts = contracts;
        bountyService.onClaim(killer -> bountyContracts.record(killer, dev.aponder.fadedrun.territories.season.Contracts.Type.ARRESTS, 1, null));
        registerCommand("contracts", "This week's contracts", List.of("contract", "weekly"), contracts);
        final dev.aponder.fadedrun.territories.season.Contracts contractsRef = contracts;
        stashHunt.onFind(id -> contractsRef.record(id, dev.aponder.fadedrun.territories.season.Contracts.Type.STASHES, 1, null));
        milestoneSettings = dev.aponder.fadedrun.territories.season.Milestones.Settings.from(loadYaml("milestones.yml", true));
        milestones = new dev.aponder.fadedrun.territories.season.Milestones(dataStore, () -> milestoneSettings, messages, mainThread, getLogger());
        pm.registerEvents(milestones, this);
        milestones.loadOnline();
        registerCommand("milestones", "Your milestones and the tags they unlock", List.of("achievements"), milestones);
        boostSettings = dev.aponder.fadedrun.territories.season.FactionBoosts.Settings.from(loadYaml("boosts.yml", true));
        dev.aponder.fadedrun.territories.season.FactionBoosts boosts = new dev.aponder.fadedrun.territories.season.FactionBoosts(
                dataStore, () -> boostSettings, factions, () -> economy, messages, mainThread, getLogger());
        boosts.load();
        registerCommand("fboost", "Faction boosters", List.of("factionboost", "boosts"), boosts);
        if (fadedLabActive && FadedLabIntegration.hasExtendedApi()) {
            FadedLabIntegration.setSeason(this, contracts);
        }
        TerritoryPlaceholders.hookSeason(turfWars, contracts, milestones, boosts, factions);
        founderSettings = founderSettings(loadYaml("streets.yml", true));
        dev.aponder.fadedrun.territories.streets.FoundersService founders = new dev.aponder.fadedrun.territories.streets.FoundersService(
                dataStore, () -> founderSettings, messages, mainThread, getLogger());
        founders.load();
        pm.registerEvents(founders, this);
        registerCommand("founders", "Season founders window", List.of(), founders);
        // New players, referrals, alt watch and the money supply report
        YamlConfiguration streetsYaml = loadYaml("streets.yml", true);
        altSettings = altSettings(streetsYaml);
        referralSettings = referralSettings(streetsYaml);
        firstJoinSettings = firstJoinSettings(streetsYaml);
        dev.aponder.fadedrun.territories.streets.AltWatch altWatch = new dev.aponder.fadedrun.territories.streets.AltWatch(
                dataStore, () -> altSettings, factions, messages, mainThread, getLogger(), getDataFolder().toPath());
        pm.registerEvents(altWatch, this);
        registerCommand("alts", "Accounts that share a connection (staff)", List.of(), altWatch);
        dailyStreaks.altWatch(altWatch);
        referrals = new dev.aponder.fadedrun.territories.streets.ReferralService(dataStore, () -> referralSettings, altWatch,
                messages, mainThread, getLogger());
        pm.registerEvents(referrals, this);
        registerCommand("refer", "Name the player who invited you", List.of("referrals", "invite"), referrals);
        pm.registerEvents(new dev.aponder.fadedrun.territories.streets.FirstJoinWelcome(this, () -> firstJoinSettings, getLogger()), this);
        moneyReport = new dev.aponder.fadedrun.territories.fund.MoneyReport(dataStore, () -> economy, messages, mainThread, getLogger());
        registerCommand("moneyreport", "Money supply over the last week (staff)", List.of(), moneyReport);
        if (fadedLabActive && FadedLabIntegration.hasRefineApi()) {
            alembicSettings = dev.aponder.fadedrun.territories.season.FactionAlembic.Settings.from(loadYaml("alembic.yml", true));
            dev.aponder.fadedrun.territories.season.FactionAlembic alembic = new dev.aponder.fadedrun.territories.season.FactionAlembic(
                    dataStore, () -> alembicSettings, factions, () -> economy, FadedLabIntegration::itemId, messages, mainThread, getLogger());
            alembic.load();
            registerCommand("alembic", "Your faction's Alembic lab upgrade", List.of(), alembic);
            FadedLabIntegration.setAlembic(this);
        }
        // Lab warrants, the transfer fee and the season recap
        warrantSettings = warrantSettings(streetsYaml);
        if (fadedLabActive && FadedLabIntegration.hasWarrantApi()) {
            registerCommand("warrant", "Lab warrants: Wardens raid a hot faction's labs", List.of("warrants"),
                    FadedLabIntegration.setWarrants(this, factions, () -> warrantSettings, () -> economy, messages));
        }
        transferFeeSettings = transferFeeSettings(streetsYaml);
        pm.registerEvents(new dev.aponder.fadedrun.territories.streets.TransferFee(this, () -> transferFeeSettings, () -> economy, messages), this);
        recapSettings = recapSettings(streetsYaml);
        recap = new dev.aponder.fadedrun.territories.season.SeasonRecap(dataStore, () -> recapSettings, factions, progression::rankOf,
                () -> economy, messages, mainThread, getLogger(), getDataFolder());
        recap.load();
        pm.registerEvents(recap, this);
        territories.addListener(recap);
        registerCommand("recap", "Your season so far, or last season's (/recap last)", List.of(), recap);
        if (fadedLabActive && FadedLabIntegration.hasExtendedApi() && FadedLabIntegration.hasHeatApi()) {
            FadedLabIntegration.setRecap(this, recap);
        }
        // Informants, the weekly boss raid, duels and reports
        informantSettings = informantSettings(streetsYaml);
        if (fadedLabActive && FadedLabIntegration.hasWarrantApi()) {
            registerCommand("tip", "Tip off the Wardens about a player (at an informant)", List.of("informant", "snitch"),
                    FadedLabIntegration.informants(factions, () -> informantSettings, () -> economy, altWatch, messages, mainThread,
                            getLogger(), getDataFolder()));
        }
        bossSettings = bossSettings(loadYaml("bossraid.yml", true));
        final boolean heatHooks = fadedLabActive && FadedLabIntegration.hasHeatApi();
        bossRaid = new dev.aponder.fadedrun.territories.season.BossRaid(() -> bossSettings, factions, messages, getLogger(),
                (p, amount) -> {
                    if (heatHooks) FadedLabIntegration.addHeat(p, amount, "boss-raid");
                });
        pm.registerEvents(bossRaid, this);
        registerCommand("bossraid", "The weekly boss raid", List.of("raidboss"), bossRaid);
        duelSettings = duelSettings(streetsYaml);
        duels = new dev.aponder.fadedrun.territories.streets.DuelService(this, dataStore, () -> duelSettings, altWatch,
                fadedLabActive && FadedLabIntegration.hasWarrantApi() ? FadedLabIntegration.duelBusy() : p -> false,
                messages, mainThread, getLogger());
        duels.load();
        pm.registerEvents(duels, this);
        registerCommand("duel", "Challenge a player to a duel", List.of("duels", "1v1"), duels);
        reportSettings = reportSettings(streetsYaml);
        dev.aponder.fadedrun.territories.streets.ReportService reports = new dev.aponder.fadedrun.territories.streets.ReportService(
                dataStore, () -> reportSettings, messages, mainThread, getLogger());
        pm.registerEvents(reports, this);
        registerCommand("report", "Report a player to staff", List.of(), reports.reportCommand());
        registerCommand("appeal", "Ask staff to look at a punishment", List.of(), reports.appealCommand());
        registerCommand("reports", "Staff report queue", List.of("tickets"), reports.staffCommand());
        eventWorldSettings = dev.aponder.fadedrun.territories.events.EventWorlds.Settings.from(loadYaml("eventworlds.yml", true));
        eventWorlds = new dev.aponder.fadedrun.territories.events.EventWorlds(() -> eventWorldSettings, messages, getLogger());
        pm.registerEvents(eventWorlds, this);
        registerCommand("eventworld", "Event worlds: Abandoned City weekends and tournaments", List.of("eventworlds", "ew"), eventWorlds);
        registerCommand(eventWorldSettings.joinCommand(), "Go to the Abandoned City while it's open", List.of("abandonedcity", "acity"),
                eventWorlds.joinShortcut());
        families.setKillMultiplier(eventWorlds::killMultiplier);
        mobArenaSettings = dev.aponder.fadedrun.territories.events.MobArena.Settings.from(loadYaml("mobarena.yml", true));
        mobArena = new dev.aponder.fadedrun.territories.events.MobArena(() -> mobArenaSettings, messages, getLogger(), getDataFolder());
        pm.registerEvents(mobArena, this);
        registerCommand("mobarena", "The mob arena: survive the waves", List.of("ma"), mobArena);
        if (fadedLabActive && FadedLabIntegration.hasPatrolApi()) {
            FadedLabIntegration.setPatrolZones(this, factions, territories, turfWars, bossRaid, duels, mobArena, eventWorlds);
        }
        loadYaml("parkour.yml", false); // writes the bundled courses on first run; players' edits are kept after that
        parkour = new dev.aponder.fadedrun.territories.events.Parkour(getDataFolder(), () -> loadYaml("parkour.yml", false), messages, getLogger());
        pm.registerEvents(parkour, this);
        registerCommand("parkour", "Parkour courses and best times", List.of("pk"), parkour);
        final dev.aponder.fadedrun.territories.streets.DuelService duelsRef = duels;
        families.onSeasonEnd(name -> {
            recap.endSeason(name);
            duelsRef.endSeason(name);
        });
        families.setBalances(id -> economy == null ? 0 : economy.balance(id));
        TerritoryPlaceholders.hookExtras(stashHunt, id -> economy == null ? 0 : economy.balance(id));
        TerritoryPlaceholders.hook(families, streets.bountiesEnabled() ? bountyService : null, dailyStreaks,
                v -> economy == null ? String.format(java.util.Locale.ROOT, "%,.0f", v) : economy.format(v));
        getServer().getServicesManager().register(FadedTerritoriesApi.class, new ApiImpl(territories, progression, factions, policy),
                this, ServicePriority.Normal);
        boolean coreBridge = coreActive && CoreFactionBridge.register(this, core, factions, getLogger());

        // 7. Commands, placeholders, display.
        TerritoryEditor editor = new TerritoryEditor(files, territories);
        registerCommand("fadedrun", "FadedRun territories and faction progression", List.of(),
                new FadedRunCommand(territories, editor, progression, factions, names, messages, audit, payouts, this::reload,
                        this::diagnostics, mainThread, () -> settings, getLogger()));
        display = new CaptureDisplay(territories, messages, names, System::currentTimeMillis);
        Plugin papi = pm.getPlugin("PlaceholderAPI");
        if (loaded.integrations().placeholderApi() && papi != null && papi.isEnabled()) {
            placeholdersActive = new TerritoryPlaceholders(this, territories, progression, factions, names).register();
        }

        scheduleTasks(loaded);
        getLogger().info("Enabled with " + territories.registry().enabled().size() + " active territories"
                + " | FadedLab " + (fadedLabActive ? (FadedLabIntegration.hasExtendedApi() ? "on (with bonus hooks)" : "on (1.0.0 API)") : "off") + " | Vault " + (economy.available() ? "on" : "off")
                + " | WorldGuard " + (worldGuardActive ? "on" : "off") + " | PlaceholderAPI " + (placeholdersActive ? "on" : "off")
                + " | FadedCore " + (coreActive ? (coreBridge ? "present (Loot Key faction provider registered)" : "present (faction provider not registered)")
                        : "not installed; using built-in storage"));
    }

    private void scheduleTasks(Settings cfg) {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        int interval = cfg.tickIntervalTicks();
        tasks.add(getServer().getScheduler().runTaskTimer(this, () -> {
            territories.tick();
            display.update();
        }, interval, interval));
        tasks.add(getServer().getScheduler().runTaskTimer(this, income::tick, 20L * 30, 20L * 30));
        if (referrals != null) tasks.add(getServer().getScheduler().runTaskTimer(this, referrals::tick, 20L * 60, 20L * 60));
        if (duels != null) tasks.add(getServer().getScheduler().runTaskTimer(this, duels::tick, 20L, 20L));
        if (bossRaid != null) tasks.add(getServer().getScheduler().runTaskTimer(this, bossRaid::tick, 20L * 20, 20L * 20));
        if (eventWorlds != null) tasks.add(getServer().getScheduler().runTaskTimer(this, eventWorlds::tick, 20L * 10, 20L * 20));
        if (mobArena != null) tasks.add(getServer().getScheduler().runTaskTimer(this, mobArena::tick, 20L, 20L));
        if (recap != null) tasks.add(getServer().getScheduler().runTaskTimer(this, recap::flush, 20L * 60, 20L * 60));
        if (moneyReport != null) tasks.add(getServer().getScheduler().runTaskTimer(this, moneyReport::snapshotIfDue, 20L * 90, 20L * 60 * 30));
        tasks.add(getServer().getScheduler().runTaskTimer(this, progression::flush, 20L * 5, 20L * 5));
        if (families != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, () -> {
                families.tick();
                families.flush();
            }, 20L * 60, 20L * 60));
        }
        if (stalls != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, stalls::tick, 20L * 60, 20L * 60));
        }
        if (stashHunt != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, stashHunt::tick, 40L, 20L));
        }
        if (streetRep != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, streetRep::flush, 20L * 60, 20L * 60));
        }
        if (turfWars != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, turfWars::tick, 20L, 20L));
        }
        if (contracts != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, () -> {
                contracts.tickPlaytime();
                contracts.flush();
            }, 20L * 60, 20L * 60));
        }
        if (milestones != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, milestones::check, 20L * 30, 20L * 60));
        }
        if (families != null) {
            tasks.add(getServer().getScheduler().runTaskTimer(this, families::refreshNetWorth, 20L * 30, 20L * 300));
        }
    }

    @Override
    public void onDisable() {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        if (mobArena != null) mobArena.stopAll();
        if (families != null) {
            families.flush();
        }
        if (streetRep != null) {
            streetRep.flush();
        }
        if (contracts != null) {
            contracts.flush();
        }
        if (recap != null) {
            recap.flush();
        }
        if (duels != null) {
            duels.stopAll();
        }
        if (bossRaid != null) {
            bossRaid.stop();
        }
        if (turfWars != null && turfWars.active()) {
            turfWars.finish();
        }
        getServer().getServicesManager().unregisterAll(this);
        if (display != null) {
            display.clear();
        }
        if (afk != null) {
            afk.clear();
        }
        if (territories != null) {
            try {
                territories.saveAll().get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "Could not save every territory on shutdown", e);
            }
        }
        if (progression != null) {
            try {
                progression.flush().get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "Could not save faction progression on shutdown", e);
            }
        }
        shutdownStorage();
    }

    private void shutdownStorage() {
        if (dataStore != null) {
            dataStore.close();
            dataStore = null;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        afk.forget(event.getPlayer().getUniqueId());
        display.forget(event.getPlayer());
    }

    // ---- reload -------------------------------------------------------------------------------

    /**
     * Reloads config, messages and territory definitions. Everything is validated first; on any
     * problem nothing changes and the problems are returned. Storage settings and integration
     * switches need a restart.
     */
    public List<String> reload() {
        List<String> problems = new ArrayList<>();
        Settings next;
        List<TerritoryDefinition> defs;
        YamlConfiguration msgs;
        try {
            SettingsLoader.Result result = SettingsLoader.load(files.load("config.yml"));
            problems.addAll(result.errors());
            next = result.settings();
            TerritoryDefinitionCodec.Result t = TerritoryDefinitionCodec.read(files.load(TerritoryEditor.FILE, false));
            problems.addAll(t.errors());
            defs = t.definitions();
            msgs = files.load("messages.yml");
        } catch (IOException e) {
            return List.of(e.getMessage());
        }
        if (!problems.isEmpty()) {
            return problems;
        }
        if (!next.storage().equals(settings.storage())) {
            getLogger().warning("Storage settings changed; they take effect after a restart.");
        }
        settings = next;
        messages.load(msgs);
        territories.reconfigure(next);
        territories.replaceDefinitions(new TerritoryRegistry(defs));
        progression.reconfigure(next.progression(), next.capture().maximumPerFaction());
        streets = dev.aponder.fadedrun.territories.streets.StreetsSettings.from(loadYaml("streets.yml", true));
        flightSettings = flightSettings(loadYaml("streets.yml", true));
        familySettings = dev.aponder.fadedrun.territories.families.FamilySettings.from(loadYaml("families.yml", true));
        stallSettings = dev.aponder.fadedrun.territories.stalls.StallSettings.from(loadYaml("stalls.yml", true));
        fundSettings = dev.aponder.fadedrun.territories.fund.SeasonFund.Settings.from(loadYaml("fund.yml", true));
        stashSettings = dev.aponder.fadedrun.territories.streets.StashHunt.Settings.from(loadYaml("stashes.yml", true));
        founderSettings = founderSettings(loadYaml("streets.yml", true));
        altSettings = altSettings(loadYaml("streets.yml", true));
        referralSettings = referralSettings(loadYaml("streets.yml", true));
        firstJoinSettings = firstJoinSettings(loadYaml("streets.yml", true));
        warrantSettings = warrantSettings(loadYaml("streets.yml", true));
        transferFeeSettings = transferFeeSettings(loadYaml("streets.yml", true));
        recapSettings = recapSettings(loadYaml("streets.yml", true));
        informantSettings = informantSettings(loadYaml("streets.yml", true));
        duelSettings = duelSettings(loadYaml("streets.yml", true));
        reportSettings = reportSettings(loadYaml("streets.yml", true));
        bossSettings = bossSettings(loadYaml("bossraid.yml", true));
        eventWorldSettings = dev.aponder.fadedrun.territories.events.EventWorlds.Settings.from(loadYaml("eventworlds.yml", true));
        mobArenaSettings = dev.aponder.fadedrun.territories.events.MobArena.Settings.from(loadYaml("mobarena.yml", true));
        if (parkour != null) parkour.reload();
        if (duels != null) duels.reloadArenas();
        if (alembicSettings != null) {
            alembicSettings = dev.aponder.fadedrun.territories.season.FactionAlembic.Settings.from(loadYaml("alembic.yml", true));
        }
        repSettings = dev.aponder.fadedrun.territories.streets.StreetRep.Settings.from(loadYaml("streets.yml", true));
        raidAlertSettings = dev.aponder.fadedrun.territories.raid.RaidAlerts.Settings.from(loadYaml("streets.yml", true));
        if (fadedLabActive && FadedLabIntegration.hasHeatApi()) {
            FadedLabIntegration.reloadHeat(loadYaml("streets.yml", true).getConfigurationSection("heat"));
        }
        turfSettings = dev.aponder.fadedrun.territories.season.TurfWars.Settings.from(loadYaml("turfwars.yml", true));
        contractSettings = dev.aponder.fadedrun.territories.season.Contracts.Settings.from(loadYaml("contracts.yml", true));
        milestoneSettings = dev.aponder.fadedrun.territories.season.Milestones.Settings.from(loadYaml("milestones.yml", true));
        boostSettings = dev.aponder.fadedrun.territories.season.FactionBoosts.Settings.from(loadYaml("boosts.yml", true));
        marketSettings = dev.aponder.fadedrun.territories.stalls.MarketBoard.Settings.from(loadYaml("stalls.yml", true));
        economy = hookEconomy(next);
        income.reconfigure(next.income(), economy);
        display.clear();
        scheduleTasks(next);
        return List.of();
    }

    private List<String> diagnostics() {
        List<String> lines = new ArrayList<>();
        lines.add("§6FadedTerritories " + getPluginMeta().getVersion());
        lines.add("§7FactionsUUID: " + (factions.available() ? "§aenabled" : "§cdisabled (fail-closed)"));
        lines.add("§7FadedLab: " + (fadedLabActive ? "§aactive" : "§7inactive") + " §7Vault: " + (economy.available() ? "§aactive" : "§7inactive")
                + " §7WorldGuard: " + (worldGuardActive ? "§aactive" : "§7inactive") + " §7PlaceholderAPI: "
                + (placeholdersActive ? "§aactive" : "§7inactive"));
        lines.add("§7Storage: " + settings.storage());
        for (TerritoryDefinition def : territories.registry().all()) {
            territories.state(def.id()).ifPresent(s -> lines.add("§7- " + def.id() + (def.enabled() ? "" : " (disabled)") + ": " + s.state()
                    + " owner=" + s.ownerFactionId() + " capturing=" + s.capturingFactionId()
                    + String.format(java.util.Locale.ROOT, " progress=%.1fs", s.progressSeconds())));
        }
        return lines;
    }

    // ---- startup helpers ----------------------------------------------------------------------

    private Settings loadSettings() {
        SettingsLoader.Result result = SettingsLoader.load(loadYaml("config.yml", true));
        if (!result.ok()) {
            throw new StartupException("config.yml has errors", result.errors());
        }
        return result.settings();
    }

    private List<TerritoryDefinition> loadDefinitions() {
        TerritoryDefinitionCodec.Result result = TerritoryDefinitionCodec.read(loadYaml(TerritoryEditor.FILE, false));
        if (!result.ok()) {
            throw new StartupException("territories.yml has errors", result.errors());
        }
        for (TerritoryDefinition def : result.definitions()) {
            if (def.enabled() && Bukkit.getWorld(def.world()) == null) {
                getLogger().warning("Territory " + def.id() + " is in world '" + def.world() + "', which is not loaded.");
            }
        }
        return result.definitions();
    }

    private static dev.aponder.fadedrun.territories.streets.ClaimFlightLock.Settings flightSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.streets.ClaimFlightLock.Settings(
                y.getBoolean("claim-flight.enabled", false), y.getBoolean("claim-flight.allow-allies", false),
                java.util.Set.copyOf(y.getStringList("claim-flight.worlds")));
    }

    private static long durationMs(String text, long fallback) {
        if (text == null || text.isBlank()) return fallback;
        try {
            return java.time.Duration.parse("PT" + text.trim().toUpperCase(java.util.Locale.ROOT)).toMillis();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static dev.aponder.fadedrun.territories.fadedlab.WarrantService.Settings warrantSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.fadedlab.WarrantService.Settings(y.getBoolean("warrants.enabled", true),
                Math.max(1, y.getInt("warrants.min-faction-stars", 6)), Math.max(60_000L, durationMs(y.getString("warrants.duration"), 600_000L)),
                Math.max(0L, durationMs(y.getString("warrants.cooldown"), 7_200_000L)), Math.max(0, y.getDouble("warrants.reward-per-item", 250)));
    }

    private static dev.aponder.fadedrun.territories.streets.TransferFee.Settings transferFeeSettings(YamlConfiguration y) {
        List<String> cmds = new java.util.ArrayList<>();
        for (String c : y.getStringList("transfer-fee.commands")) cmds.add(c.toLowerCase(java.util.Locale.ROOT).replace("/", ""));
        if (cmds.isEmpty()) cmds = List.of("pay", "epay", "essentials:pay", "essentials:epay");
        return new dev.aponder.fadedrun.territories.streets.TransferFee.Settings(y.getBoolean("transfer-fee.enabled", true), List.copyOf(cmds),
                Math.max(0, y.getDouble("transfer-fee.min-amount", 50_000)), Math.max(0, Math.min(0.5, y.getDouble("transfer-fee.percent", 0.02))));
    }

    private static java.util.Map<String, Double> doubles(org.bukkit.configuration.ConfigurationSection c) {
        java.util.Map<String, Double> out = new java.util.LinkedHashMap<>();
        if (c != null) for (String k : c.getKeys(false)) out.put(k.toLowerCase(java.util.Locale.ROOT), c.getDouble(k));
        return out;
    }

    private static List<List<String>> commandLists(org.bukkit.configuration.ConfigurationSection c) {
        List<List<String>> out = new java.util.ArrayList<>();
        if (c == null) return out;
        for (int i = 1; c.isList(String.valueOf(i)); i++) out.add(c.getStringList(String.valueOf(i)));
        return out;
    }

    private static dev.aponder.fadedrun.territories.fadedlab.InformantService.Settings informantSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.fadedlab.InformantService.Settings(y.getBoolean("informants.enabled", true),
                Math.max(1, y.getDouble("informants.range", 6)), Math.max(0, y.getDouble("informants.heat", 20)),
                Math.max(1, y.getInt("informants.location-accuracy", 100)),
                Math.max(0L, durationMs(y.getString("informants.tipper-cooldown"), 600_000L)),
                Math.max(0L, durationMs(y.getString("informants.target-cooldown"), 900_000L)),
                Math.max(0, y.getDouble("informants.base-cost", 2500)), doubles(y.getConfigurationSection("informants.rank-costs")));
    }

    private static dev.aponder.fadedrun.territories.streets.DuelService.Settings duelSettings(YamlConfiguration y) {
        List<String> allowed = new java.util.ArrayList<>();
        for (String c : y.getStringList("duels.allowed-commands")) allowed.add(c.toLowerCase(java.util.Locale.ROOT).replace("/", ""));
        return new dev.aponder.fadedrun.territories.streets.DuelService.Settings(y.getBoolean("duels.enabled", true),
                Math.max(10, y.getInt("duels.request-seconds", 60)), Math.max(0, y.getInt("duels.countdown-seconds", 5)),
                Math.max(1, y.getInt("duels.max-minutes", 5)), Math.max(0, y.getInt("duels.start-rating", 1000)),
                Math.max(1, y.getInt("duels.k-factor", 32)), Math.max(0L, durationMs(y.getString("duels.pair-cooldown"), 1_800_000L)),
                List.copyOf(allowed), commandLists(y.getConfigurationSection("duels.season-rewards")));
    }

    private static dev.aponder.fadedrun.territories.streets.ReportService.Settings reportSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.streets.ReportService.Settings(y.getBoolean("reports.enabled", true),
                Math.max(0L, durationMs(y.getString("reports.cooldown"), 60_000L)), Math.max(1, y.getInt("reports.max-open-per-player", 3)),
                Math.max(0, y.getInt("reports.min-reason-length", 5)));
    }

    private static dev.aponder.fadedrun.territories.season.BossRaid.Settings bossSettings(YamlConfiguration y) {
        java.time.ZoneId zone;
        try {
            String tz = y.getString("timezone", "");
            zone = tz == null || tz.isBlank() ? java.time.ZoneId.systemDefault() : java.time.ZoneId.of(tz.trim());
        } catch (RuntimeException e) {
            zone = java.time.ZoneId.systemDefault();
        }
        java.time.DayOfWeek day;
        try {
            day = java.time.DayOfWeek.valueOf(y.getString("day", "SUNDAY").trim().toUpperCase(java.util.Locale.ROOT));
        } catch (RuntimeException e) {
            day = java.time.DayOfWeek.SUNDAY;
        }
        java.time.LocalTime time;
        try {
            String t = y.getString("time", "19:00").trim();
            time = java.time.LocalTime.parse(t.length() == 4 ? "0" + t : t);
        } catch (RuntimeException e) {
            time = java.time.LocalTime.of(19, 0);
        }
        List<Integer> warn = new java.util.ArrayList<>(y.getIntegerList("warn-minutes"));
        if (warn.isEmpty()) warn = List.of(30, 10, 1);
        return new dev.aponder.fadedrun.territories.season.BossRaid.Settings(y.getBoolean("enabled", true), zone, day, time, List.copyOf(warn),
                y.getString("mob", "SaviorWarlord"), y.getString("boss-name", "The Savior Warlord"), y.getString("location.world", "gta"),
                y.getDouble("location.x", 713.5), y.getDouble("location.y", 43), y.getDouble("location.z", -2196.5),
                Math.max(1, y.getInt("time-limit-minutes", 20)), Math.max(0, y.getDouble("min-damage", 50)),
                Math.max(0, y.getDouble("heat", 15)), commandLists(y.getConfigurationSection("place-rewards")),
                y.getStringList("everyone-rewards"));
    }

    private static dev.aponder.fadedrun.territories.season.SeasonRecap.Settings recapSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.season.SeasonRecap.Settings(y.getBoolean("recap.enabled", true),
                y.getString("recap.hall-of-fame.world", ""), y.getDouble("recap.hall-of-fame.x"), y.getDouble("recap.hall-of-fame.y"),
                y.getDouble("recap.hall-of-fame.z"));
    }

    private static dev.aponder.fadedrun.territories.streets.AltWatch.Settings altSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.streets.AltWatch.Settings(y.getBoolean("alt-watch.enabled", true),
                Math.max(1, y.getInt("alt-watch.days", 30)), y.getBoolean("alt-watch.alert-staff", true));
    }

    private static dev.aponder.fadedrun.territories.streets.ReferralService.Settings referralSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.streets.ReferralService.Settings(y.getBoolean("referrals.enabled", true),
                Math.max(0.1, y.getDouble("referrals.max-hours-to-refer", 2)), Math.max(0.1, y.getDouble("referrals.hours-needed", 5)),
                y.getStringList("referrals.new-player-commands"), y.getStringList("referrals.referrer-commands"));
    }

    private static dev.aponder.fadedrun.territories.streets.FirstJoinWelcome.Settings firstJoinSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.streets.FirstJoinWelcome.Settings(y.getBoolean("first-join.enabled", true),
                y.getInt("first-join.delay-seconds", 3), y.getStringList("first-join.commands"));
    }

    private static dev.aponder.fadedrun.territories.streets.FoundersService.Settings founderSettings(YamlConfiguration y) {
        return new dev.aponder.fadedrun.territories.streets.FoundersService.Settings(y.getBoolean("founders.enabled", false),
                Math.max(1, y.getInt("founders.window-days", 14)), y.getStringList("founders.grant"));
    }

    private YamlConfiguration loadYaml(String name, boolean merge) {
        try {
            return files.load(name, merge);
        } catch (IOException e) {
            throw new StartupException(e.getMessage());
        }
    }

    /**
     * Lab bonuses need FadedLab. With {@code required-for-lab-bonuses: true}, a configuration that
     * grants lab bonuses refuses to start without FadedLab, instead of silently granting nothing.
     */
    private void checkFadedLabRequirement(Settings cfg, List<TerritoryDefinition> definitions) {
        boolean labBonuses = definitions.stream().filter(TerritoryDefinition::enabled)
                .anyMatch(d -> d.bonuses().keySet().stream().anyMatch(t -> t == BonusType.DEALER_SELL || t == BonusType.PROCESSING_SPEED
                        || t == BonusType.CROP_GROWTH));
        if (!labBonuses || !cfg.integrations().fadedLabRequiredForBonuses()) {
            return;
        }
        if (!cfg.integrations().fadedLabEnabled()) {
            throw new StartupException("Territories grant lab bonuses but integrations.fadedlab.enabled is false."
                    + " Enable it, or set integrations.fadedlab.required-for-lab-bonuses to false.");
        }
        if (!FadedLabIntegration.present()) {
            throw new StartupException("Territories grant lab bonuses but FadedLab is not enabled."
                    + " Install FadedLab, or set integrations.fadedlab.required-for-lab-bonuses to false.");
        }
    }

    private EconomyGateway hookEconomy(Settings cfg) {
        Plugin vault = getServer().getPluginManager().getPlugin("Vault");
        if (!cfg.integrations().vault() || vault == null || !vault.isEnabled()) {
            return EconomyGateway.NONE;
        }
        VaultEconomyGateway gateway = new VaultEconomyGateway();
        if (!gateway.hook()) {
            getLogger().warning("Vault is installed but no economy plugin is registered; territory income is paused.");
            return EconomyGateway.NONE;
        }
        return gateway;
    }

    private <T> T await(CompletableFuture<T> future, String what) {
        try {
            return future.get(STARTUP_DB_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StartupException("interrupted while loading " + what);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new StartupException("could not load " + what + ": " + cause.getMessage());
        }
    }

    /** Startup problem with a readable message. */
    private static final class StartupException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient List<String> details;

        StartupException(String message) {
            this(message, List.of());
        }

        StartupException(String message, List<String> details) {
            super(message);
            this.details = details;
        }
    }

    /** @return the live settings snapshot */
    public Settings settings() {
        return settings;
    }
}
