/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.streets;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Settings from {@code streets.yml}: bounties and the daily login streak.
 *
 * @param dailyRewards one list of console commands per streak day; the streak wraps after the last day
 */
public record StreetsSettings(boolean bountiesEnabled, double bountyMinimum, double bountyTax, double outlawThreshold,
                              boolean dailyEnabled, List<List<String>> dailyRewards) {

    public StreetsSettings {
        if (bountyTax < 0 || bountyTax >= 1) {
            throw new IllegalArgumentException("bounties.tax must be between 0 and 0.99");
        }
        dailyRewards = dailyRewards.stream().map(List::copyOf).toList();
    }

    public static StreetsSettings from(ConfigurationSection root) {
        ConfigurationSection b = root.getConfigurationSection("bounties");
        ConfigurationSection d = root.getConfigurationSection("daily");
        List<List<String>> days = new ArrayList<>();
        if (d != null && d.isConfigurationSection("rewards")) {
            ConfigurationSection r = d.getConfigurationSection("rewards");
            for (String key : r.getKeys(false).stream().sorted((x, y) -> Integer.compare(parse(x), parse(y))).toList()) {
                days.add(r.getStringList(key));
            }
        }
        return new StreetsSettings(
                b == null || b.getBoolean("enabled", true),
                b == null ? 1000 : Math.max(1, b.getDouble("minimum", 1000)),
                b == null ? 0.1 : b.getDouble("tax", 0.1),
                b == null ? 50000 : Math.max(0, b.getDouble("outlaw-threshold", 50000)),
                d == null || d.getBoolean("enabled", true),
                days);
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s.replaceAll("\\D", ""));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }
}
