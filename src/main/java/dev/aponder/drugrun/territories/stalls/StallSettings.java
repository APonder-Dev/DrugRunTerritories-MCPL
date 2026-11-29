/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.stalls;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Settings from {@code stalls.yml}: rentable shop stalls (WorldGuard regions whose build, interact and chest flags are
 * denied to non-members). Renting a stall makes the renter a member of the region for the paid time.
 *
 * @param stalls by region id, in config order
 */
public record StallSettings(boolean enabled, String world, int maxPerPlayer, long periodMillis, int maxPrepaidPeriods,
                            Map<String, Stall> stalls) {

    /** One rentable region. */
    public record Stall(String region, String group, double rent, String permission) {
    }

    public StallSettings {
        stalls = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(stalls));
    }

    public static StallSettings from(ConfigurationSection root) {
        Map<String, Stall> stalls = new LinkedHashMap<>();
        ConfigurationSection groups = root.getConfigurationSection("groups");
        if (groups != null) {
            for (String g : groups.getKeys(false)) {
                ConfigurationSection s = groups.getConfigurationSection(g);
                if (s == null) continue;
                double rent = Math.max(0, s.getDouble("rent", 10000));
                String perm = s.getString("permission", "");
                List<String> regions = s.getStringList("regions");
                for (String r : regions) {
                    String id = r.toLowerCase(Locale.ROOT);
                    stalls.put(id, new Stall(id, g, rent, perm == null ? "" : perm));
                }
            }
        }
        return new StallSettings(
                root.getBoolean("enabled", true) && !stalls.isEmpty(),
                root.getString("world", "Amsterdam"),
                Math.max(1, root.getInt("max-per-player", 1)),
                Math.max(1, root.getLong("period-days", 7)) * 86_400_000L,
                Math.max(1, root.getInt("max-prepaid-periods", 4)),
                stalls);
    }
}
