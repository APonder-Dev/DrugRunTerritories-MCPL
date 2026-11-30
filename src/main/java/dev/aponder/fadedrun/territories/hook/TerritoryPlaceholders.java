/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.hook;

import dev.aponder.fadedrun.territories.faction.FactionLookupException;
import dev.aponder.fadedrun.territories.faction.FactionProvider;
import dev.aponder.fadedrun.territories.faction.FactionRef;
import dev.aponder.fadedrun.territories.progression.FactionProgress;
import dev.aponder.fadedrun.territories.progression.ProgressionService;
import dev.aponder.fadedrun.territories.territory.TerritoryDefinition;
import dev.aponder.fadedrun.territories.territory.TerritoryService;
import dev.aponder.fadedrun.territories.territory.TerritoryState;
import dev.aponder.fadedrun.territories.ui.FactionNames;
import dev.aponder.fadedrun.territories.ui.Messages;
import java.util.Locale;
import java.util.Optional;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * PlaceholderAPI expansion, identifier {@code fadedrun}. Every placeholder listed here is
 * implemented; see COMMANDS.md for the full list.
 *
 * <pre>
 * %fadedrun_territory_name%       territory the player stands in (plain text), "-" when none
 * %fadedrun_territory_owner%      its controlling faction, "-" when none
 * %fadedrun_territory_status%     AVAILABLE, CAPTURING, CONTESTED, CONTROLLED, COOLDOWN
 * %fadedrun_territory_progress%   capture progress 0-100
 * %fadedrun_territory_&lt;id&gt;_name|owner|status|progress%   the same for a named territory
 * %fadedrun_faction_xp%  %fadedrun_faction_level%  %fadedrun_faction_reputation%
 * %fadedrun_faction_territories%  number of territories the player's faction controls
 * %fadedrun_faction_income%       total territory income the faction has received
 * %fadedrun_faction_captures%  %fadedrun_faction_sales% (items sold)  %fadedrun_faction_processed%
 * </pre>
 */
public final class TerritoryPlaceholders extends PlaceholderExpansion {

    private final Plugin plugin;
    private final TerritoryService territories;
    private final ProgressionService progression;
    private final FactionProvider factions;
    private final FactionNames names;

    public TerritoryPlaceholders(Plugin plugin, TerritoryService territories, ProgressionService progression,
                                 FactionProvider factions, FactionNames names) {
        this.plugin = plugin;
        this.territories = territories;
        this.progression = progression;
        this.factions = factions;
        this.names = names;
    }

    @Override
    public String getIdentifier() {
        return "fadedrun";
    }

    @Override
    public String getAuthor() {
        return "Anthony Ponder / APonder.dev";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    private static volatile dev.aponder.fadedrun.territories.families.FamilyService families;
    private static volatile dev.aponder.fadedrun.territories.streets.BountyService bounties;
    private static volatile dev.aponder.fadedrun.territories.streets.DailyStreakService streaks;
    private static volatile java.util.function.Function<Double, String> money = v -> String.format(Locale.ROOT, "%,.0f", v);

    /** Hooks the street and family services into the placeholders (any may be null). */
    public static void hook(dev.aponder.fadedrun.territories.families.FamilyService f,
                            dev.aponder.fadedrun.territories.streets.BountyService b,
                            dev.aponder.fadedrun.territories.streets.DailyStreakService d,
                            java.util.function.Function<Double, String> format) {
        families = f;
        bounties = b;
        streaks = d;
        if (format != null) money = format;
    }

    private static volatile dev.aponder.fadedrun.territories.fund.SeasonFund fund;
    private static volatile dev.aponder.fadedrun.territories.streets.StashHunt stashes;
    private static volatile java.util.function.ToDoubleFunction<java.util.UUID> balance = id -> 0;

    /** Hooks the stash hunt and balances (net worth) into the placeholders. */
    public static void hookExtras(dev.aponder.fadedrun.territories.streets.StashHunt s, java.util.function.ToDoubleFunction<java.util.UUID> b) {
        stashes = s;
        if (b != null) balance = b;
    }

    private static volatile dev.aponder.fadedrun.territories.streets.StreetRep rep;

    private static volatile dev.aponder.fadedrun.territories.season.TurfWars turf;
    private static volatile dev.aponder.fadedrun.territories.season.Contracts contracts;
    private static volatile dev.aponder.fadedrun.territories.season.Milestones milestones;
    private static volatile dev.aponder.fadedrun.territories.season.FactionBoosts boosts;
    private static volatile dev.aponder.fadedrun.territories.faction.FactionProvider factionLookup;
    private static volatile dev.aponder.fadedrun.territories.stalls.MarketBoard market;
    private static volatile dev.aponder.fadedrun.territories.stalls.StallService stallService;

    /** Hooks turf wars, contracts, milestones and faction boosts into the placeholders. */
    public static void hookSeason(dev.aponder.fadedrun.territories.season.TurfWars t, dev.aponder.fadedrun.territories.season.Contracts c,
                                  dev.aponder.fadedrun.territories.season.Milestones m, dev.aponder.fadedrun.territories.season.FactionBoosts b,
                                  dev.aponder.fadedrun.territories.faction.FactionProvider f) {
        turf = t;
        contracts = c;
        milestones = m;
        boosts = b;
        factionLookup = f;
    }

    /** Hooks the market board into the placeholders. */
    public static void hookMarket(dev.aponder.fadedrun.territories.stalls.MarketBoard m, dev.aponder.fadedrun.territories.stalls.StallService s) {
        market = m;
        stallService = s;
    }

    /** Hooks Street Rep into the placeholders. */
    public static void hookRep(dev.aponder.fadedrun.territories.streets.StreetRep r) {
        rep = r;
    }

    /** Hooks the Season Fund into the placeholders. */
    public static void hookFund(dev.aponder.fadedrun.territories.fund.SeasonFund f) {
        fund = f;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        String p = params.toLowerCase(Locale.ROOT);
        if (p.startsWith("turfwar")) {
            var t = turf;
            if (t == null) return p.equals("turfwar_active") ? "no" : "";
            if (p.equals("turfwar")) return t.status();
            if (p.equals("turfwar_active")) return t.active() ? "yes" : "no";
            String[] parts = p.split("_");
            if (parts.length == 4 && parts[1].equals("top")) {
                try {
                    return t.top(Integer.parseInt(parts[2]), parts[3].equals("name"));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            return null;
        }
        if (p.equals("contracts")) {
            var c = contracts;
            return c == null || player == null ? "0/0" : c.summary(player.getUniqueId());
        }
        if (p.equals("milestones")) {
            var m = milestones;
            return m == null || player == null ? "0/0" : m.doneCount(player.getUniqueId()) + "/" + m.total();
        }
        if (p.startsWith("fboost_")) {
            var b = boosts;
            var f = factionLookup;
            if (b == null || f == null || player == null) return "0";
            try {
                var kind = dev.aponder.fadedrun.territories.season.FactionBoosts.Kind.valueOf(p.substring(7).toUpperCase(Locale.ROOT));
                return f.factionOf(player.getUniqueId()).map(x -> String.valueOf(b.remainingMs(x.id(), kind) / 60_000L)).orElse("0");
            } catch (RuntimeException e) {
                return "0";
            }
        }
        if (p.startsWith("featured_")) {
            var m = market;
            var s = stallService;
            String[] parts = p.split("_");
            if (m == null || s == null || parts.length != 3) return "";
            int n;
            try {
                n = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            var list = m.featuredStalls();
            if (n < 1 || n > list.size()) return parts[2].equals("stall") ? "-" : "";
            String stall = list.get(n - 1);
            if (parts[2].equals("stall")) return stall;
            return s.renterOf(stall).map(id -> {
                String name = org.bukkit.Bukkit.getOfflinePlayer(id).getName();
                return name == null ? "?" : name;
            }).orElse("");
        }
        if (p.startsWith("streetrep")) {
            var r = rep;
            if (r == null || player == null) return p.equals("streetrep_tier") ? "" : "0";
            java.util.UUID id = player.getUniqueId();
            return switch (p) {
                case "streetrep" -> String.format(Locale.ROOT, "%,.0f", r.rep(id));
                case "streetrep_raw" -> String.format(Locale.ROOT, "%.0f", r.rep(id));
                case "streetrep_tier" -> {
                    var t = r.tier(id);
                    yield t == null ? "Unknown" : Messages.plain(t.name());
                }
                case "streetrep_next" -> {
                    var n = r.next(id);
                    yield n == null ? "0" : String.format(Locale.ROOT, "%,.0f", Math.max(0, n.rep() - r.rep(id)));
                }
                case "streetrep_bonus" -> {
                    var t = r.tier(id);
                    yield String.valueOf(t == null ? 0 : Math.round(t.sellBonus() * 100));
                }
                default -> null;
            };
        }
        if (p.equals("stashes_found")) {
            return stashes == null || player == null ? "0" : String.valueOf(stashes.foundBy(player.getUniqueId()));
        }
        if (p.equals("stashes_total")) {
            return stashes == null ? "0" : String.valueOf(stashes.total());
        }
        if (p.equals("networth")) {
            return player == null ? "0" : money.apply(balance.applyAsDouble(player.getUniqueId()));
        }
        if (p.equals("networth_raw")) {
            return player == null ? "0" : String.format(Locale.ROOT, "%.0f", balance.applyAsDouble(player.getUniqueId()));
        }
        if (p.startsWith("familywealth_")) {
            String[] parts = p.split("_");
            var f = families;
            if (parts.length != 3 || f == null) return null;
            int n;
            try {
                n = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            var r = f.netWorthRanking();
            if (n < 1 || n > r.size()) return parts[2].equals("name") ? "-" : "0";
            return parts[2].equals("name") ? Messages.plain(f.name(r.get(n - 1).getKey())) : money.apply(r.get(n - 1).getValue());
        }
        if (p.startsWith("fund")) {
            var f = fund;
            if (f == null) return "0";
            return switch (p) {
                case "fund" -> money.apply(f.amount());
                case "fund_goal" -> money.apply(f.goal());
                case "fund_percent" -> String.valueOf(f.percent());
                case "fund_completions" -> String.valueOf(f.completions());
                default -> null;
            };
        }
        if (p.equals("bounty")) {
            return bounties == null || player == null ? "0" : money.apply(bounties.bountyOn(player.getUniqueId()));
        }
        if (p.equals("bounty_raw")) {
            return bounties == null || player == null ? "0" : String.format(Locale.ROOT, "%.0f", bounties.bountyOn(player.getUniqueId()));
        }
        if (p.equals("streak")) {
            return streaks == null || player == null ? "0" : String.valueOf(streaks.streakOf(player.getUniqueId()));
        }
        if (p.startsWith("familytop_") || p.startsWith("bountytop_")) {
            return top(p);
        }
        if (p.startsWith("family")) {
            return family(player, p);
        }
        if (p.startsWith("faction_")) {
            return faction(player, p.substring("faction_".length()));
        }
        if (p.startsWith("territory_")) {
            String rest = p.substring("territory_".length());
            if (rest.equals("name") || rest.equals("owner") || rest.equals("status") || rest.equals("progress")) {
                Optional<TerritoryDefinition> here = player instanceof Player online ? at(online.getLocation()) : Optional.empty();
                return here.map(def -> territory(def, rest)).orElse("-");
            }
            int split = rest.lastIndexOf('_');
            if (split > 0) {
                String id = rest.substring(0, split);
                String field = rest.substring(split + 1);
                return territories.registry().get(id).map(def -> territory(def, field)).orElse(null);
            }
        }
        return null;
    }

    private String territory(TerritoryDefinition def, String field) {
        TerritoryState s = territories.state(def.id()).orElse(TerritoryState.available(def.id()));
        return switch (field) {
            case "name" -> Messages.plain(def.displayName());
            case "owner" -> names.name(s.ownerFactionId());
            case "status" -> s.state().name();
            case "progress" -> String.valueOf(FactionNames.percent(s.progressSeconds(),
                    def.rules(territories.settings().capture()).durationSeconds()));
            default -> null;
        };
    }

    private String faction(OfflinePlayer player, String field) {
        Optional<FactionRef> faction;
        try {
            faction = factions.factionOf(player.getUniqueId());
        } catch (FactionLookupException e) {
            return "?";
        }
        if (faction.isEmpty()) {
            return field.equals("territories") || field.equals("xp") || field.equals("reputation") || field.equals("captures")
                    || field.equals("sales") || field.equals("processed") ? "0"
                    : "-";
        }
        String id = faction.get().id();
        FactionProgress progress = progression.get(id);
        return switch (field) {
            case "xp" -> String.valueOf(progress.xp());
            case "level" -> String.valueOf(progression.level(id).number());
            case "reputation" -> String.valueOf(progress.reputation());
            case "territories" -> String.valueOf(territories.ownedBy(id).size());
            case "income" -> String.format(Locale.ROOT, "%.2f", progress.incomeEarned());
            case "captures" -> String.valueOf(progress.captures());
            case "sales" -> String.valueOf(progress.itemsSold());
            case "processed" -> String.valueOf(progress.jobsProcessed());
            default -> null;
        };
    }

    /** familytop_<n>_<name|points> and bountytop_<n>_<name|amount>. */
    private String top(String p) {
        String[] parts = p.split("_");
        if (parts.length != 3) return null;
        int n;
        try {
            n = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (parts[0].equals("familytop")) {
            var f = families;
            if (f == null) return parts[2].equals("name") ? "-" : "0";
            var r = f.weekRanking();
            if (n < 1 || n > r.size()) return parts[2].equals("name") ? "-" : "0";
            return parts[2].equals("name") ? Messages.plain(f.name(r.get(n - 1).getKey()))
                    : String.format(Locale.ROOT, "%,.0f", r.get(n - 1).getValue());
        }
        var b = bounties;
        var e = b == null ? null : b.top(n);
        if (e == null) return parts[2].equals("name") ? "-" : "0";
        if (parts[2].equals("name")) {
            String name = org.bukkit.Bukkit.getOfflinePlayer(e.getKey()).getName();
            return name == null ? "?" : name;
        }
        return money.apply(e.getValue());
    }

    private String family(OfflinePlayer player, String p) {
        var f = families;
        if (f == null || player == null) {
            return p.equals("family_points") || p.equals("family_rank") || p.equals("family_contribution") ? "0" : "-";
        }
        Optional<String> fam = f.familyOf(player.getUniqueId());
        return switch (p) {
            case "family", "family_name" -> fam.map(id -> Messages.plain(f.name(id))).orElse("-");
            case "family_id" -> fam.orElse("-");
            case "family_points" -> fam.map(id -> String.format(Locale.ROOT, "%,.0f", f.weekPoints(id))).orElse("0");
            case "family_rank" -> fam.map(id -> String.valueOf(f.rank(id))).orElse("0");
            case "family_contribution" -> String.format(Locale.ROOT, "%,.0f", f.contribution(player.getUniqueId()));
            default -> null;
        };
    }

    private Optional<TerritoryDefinition> at(Location l) {
        return territories.registry().at(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }
}
