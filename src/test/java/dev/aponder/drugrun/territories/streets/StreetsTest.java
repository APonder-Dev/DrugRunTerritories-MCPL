/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.streets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class StreetsTest {

    @Test
    void streakGrowsOnConsecutiveDaysAndResetsOtherwise() {
        assertEquals(1, DailyStreakService.nextStreak(Long.MIN_VALUE, 0, 100));
        assertEquals(4, DailyStreakService.nextStreak(99, 3, 100));
        assertEquals(1, DailyStreakService.nextStreak(97, 3, 100));
        assertEquals(-1, DailyStreakService.nextStreak(100, 3, 100));
    }

    @Test
    void settingsReadDaysInNumericOrder() throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString("bounties: {tax: 0.2}\ndaily:\n  rewards:\n    day10: [c]\n    day2: [b]\n    day1: [a]\n");
        StreetsSettings s = StreetsSettings.from(y);
        assertEquals("a", s.dailyRewards().get(0).get(0));
        assertEquals("b", s.dailyRewards().get(1).get(0));
        assertEquals("c", s.dailyRewards().get(2).get(0));
        assertEquals(0.2, s.bountyTax());
    }

    @Test
    void taxMustBeBelowOne() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("bounties.tax", 1.0);
        assertThrows(IllegalArgumentException.class, () -> StreetsSettings.from(y));
    }
}
