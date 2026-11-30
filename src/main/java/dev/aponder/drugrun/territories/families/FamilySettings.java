/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.families;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Settings from {@code families.yml}: the story families players join for the season-long Family Wars.
 *
 * @param families        by id, in config order
 * @param balanceMargin   a family can't be joined while it has this many more members than the smallest one (0 = off)
 * @param switchCooldownDays days before a player may switch families again
 * @param weeklyRewards   console commands for members of the week's winning family (%player%, %family%)
 * @param minContribution weekly points a member needs to share the weekly reward
 * @param season          season-end rewards and the winners' monument
 */
public record FamilySettings(boolean enabled, Map<String, Family> families, int balanceMargin, int switchCooldownDays,
                             double pointsPer1000Sold, double pointsPerProcess, double pointsCapture, double pointsDefense,
                             double pointsVault, double pointsKill, long killRepeatSeconds,
                             List<String> weeklyRewards, List<String> runnerUpRewards, double minContribution, Season season) {

    /** A story family. */
    public record Family(String id, String name, String motto) {
    }

    /**
     * Season end. {@code monumentWorld} empty = no monument hologram. Commands get %family%, %points%, %mvp%, %season%.
     */
    public record Season(String name, List<String> winnerRewards, List<String> runnerUpRewards, double minContribution,
                         String monumentWorld, double monumentX, double monumentY, double monumentZ, List<String> commands) {
    }

    public FamilySettings {
        families = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(families));
        weeklyRewards = List.copyOf(weeklyRewards);
        runnerUpRewards = List.copyOf(runnerUpRewards);
    }

    /** Families in config order. */
    public List<Family> ordered() {
        return List.copyOf(families.values());
    }

    public static FamilySettings from(ConfigurationSection root) {
        Map<String, Family> fams = new LinkedHashMap<>();
        ConfigurationSection f = root.getConfigurationSection("families");
        if (f != null) {
            for (String id : f.getKeys(false)) {
                ConfigurationSection s = f.getConfigurationSection(id);
                String key = id.toLowerCase(Locale.ROOT);
                fams.put(key, new Family(key, s == null ? id : s.getString("name", id), s == null ? "" : s.getString("motto", "")));
            }
        }
        ConfigurationSection p = root.getConfigurationSection("points");
        ConfigurationSection w = root.getConfigurationSection("weekly");
        ConfigurationSection se = root.getConfigurationSection("season");
        Season season = new Season(
                se == null ? "Season 5" : se.getString("name", "Season 5"),
                se == null ? List.of() : List.copyOf(se.getStringList("winner-rewards")),
                se == null ? List.of() : List.copyOf(se.getStringList("runner-up-rewards")),
                se == null ? 100 : Math.max(0, se.getDouble("min-contribution", 100)),
                se == null ? "" : se.getString("monument.world", ""),
                se == null ? 0 : se.getDouble("monument.x"), se == null ? 0 : se.getDouble("monument.y"),
                se == null ? 0 : se.getDouble("monument.z"),
                se == null ? List.of() : List.copyOf(se.getStringList("commands")));
        return new FamilySettings(
                root.getBoolean("enabled", true) && !fams.isEmpty(),
                fams,
                Math.max(0, root.getInt("join.balance-margin", 3)),
                Math.max(0, root.getInt("join.switch-cooldown-days", 14)),
                p == null ? 1 : p.getDouble("per-1000-sold", 1),
                p == null ? 0.5 : p.getDouble("per-station-job", 0.5),
                p == null ? 50 : p.getDouble("capture", 50),
                p == null ? 25 : p.getDouble("defense", 25),
                p == null ? 100 : p.getDouble("vault-raid", 100),
                p == null ? 3 : p.getDouble("rival-kill", 3),
                p == null ? 600 : Math.max(0, p.getLong("same-victim-seconds", 600)),
                w == null ? List.of() : w.getStringList("winner-rewards"),
                w == null ? List.of() : w.getStringList("runner-up-rewards"),
                w == null ? 10 : Math.max(0, w.getDouble("min-contribution", 10)),
                season);
    }
}
