/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.families;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class FamilyTest {

    @Test
    void weeksStartOnMonday() {
        long sunday = FamilyService.weekOf(LocalDate.of(2026, 11, 29));
        long monday = FamilyService.weekOf(LocalDate.of(2026, 11, 30));
        long nextSunday = FamilyService.weekOf(LocalDate.of(2026, 12, 6));
        assertEquals(sunday + 1, monday);
        assertEquals(monday, nextSunday);
        assertEquals(FamilyService.weekOf(LocalDate.of(2026, 11, 23)), sunday);
    }

    @Test
    void settingsKeepFamilyOrder() throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString("families:\n  b: {name: B}\n  a: {name: A}\npoints: {rival-kill: 7}\n");
        FamilySettings s = FamilySettings.from(y);
        assertTrue(s.enabled());
        assertEquals("b", s.ordered().get(0).id());
        assertEquals("a", s.ordered().get(1).id());
        assertEquals(7, s.pointsKill());
    }

    @Test
    void noFamiliesMeansDisabled() {
        assertFalse(FamilySettings.from(new YamlConfiguration()).enabled());
    }
}
