/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.streets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class StreetRepTest {

    @Test
    void weeksStartOnMonday() {
        LocalDate monday = LocalDate.of(2026, 11, 30);
        assertEquals(StreetRep.week(monday), StreetRep.week(monday.plusDays(6)));
        assertEquals(StreetRep.week(monday) + 1, StreetRep.week(monday.plusDays(7)));
        assertEquals(StreetRep.week(monday) - 1, StreetRep.week(monday.minusDays(1)));
    }

    @Test
    void decayCompoundsPerWeekAndNeverGrows() {
        assertEquals(1000, StreetRep.decay(1000, 0.05, 0), 1e-9);
        assertEquals(950, StreetRep.decay(1000, 0.05, 1), 1e-9);
        assertEquals(902.5, StreetRep.decay(1000, 0.05, 2), 1e-9);
        assertEquals(1000, StreetRep.decay(1000, 0.05, -3), 1e-9);
    }

    @Test
    void settingsSortTiersAndClampBonuses() throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString("""
                reputation:
                  tiers:
                    high: {name: High, rep: 500, sell-bonus: 3}
                    low: {name: Low, rep: 50, sell-bonus: 0.02}
                """);
        StreetRep.Settings s = StreetRep.Settings.from(y);
        assertTrue(s.enabled());
        assertEquals("low", s.tiers().get(0).id());
        assertEquals(1.0, s.tiers().get(1).sellBonus());
        assertEquals(-1, StreetRep.tierIndex(s.tiers(), 10));
        assertEquals(0, StreetRep.tierIndex(s.tiers(), 50));
        assertEquals(1, StreetRep.tierIndex(s.tiers(), 9999));
    }

    @Test
    void missingSectionIsOff() {
        assertFalse(StreetRep.Settings.from(new YamlConfiguration()).enabled());
    }
}
