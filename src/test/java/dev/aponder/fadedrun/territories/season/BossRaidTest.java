/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.season;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BossRaidTest {

    private static final ZoneId Z = ZoneId.of("UTC");

    @Test
    void nextStartIsThisWeekUntilTheMinutePasses() {
        // 2026-12-06 is a Sunday
        LocalTime seven = LocalTime.of(19, 0);
        assertEquals(ZonedDateTime.of(2026, 12, 6, 19, 0, 0, 0, Z),
                BossRaid.nextStart(DayOfWeek.SUNDAY, seven, ZonedDateTime.of(2026, 12, 3, 12, 0, 0, 0, Z)));
        assertEquals(ZonedDateTime.of(2026, 12, 6, 19, 0, 0, 0, Z),
                BossRaid.nextStart(DayOfWeek.SUNDAY, seven, ZonedDateTime.of(2026, 12, 6, 19, 0, 40, 0, Z)));
        assertEquals(ZonedDateTime.of(2026, 12, 13, 19, 0, 0, 0, Z),
                BossRaid.nextStart(DayOfWeek.SUNDAY, seven, ZonedDateTime.of(2026, 12, 6, 19, 1, 0, 0, Z)));
    }

    @Test
    void factionsRankBySummedDamage() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        UUID b1 = UUID.randomUUID();
        UUID solo = UUID.randomUUID();
        Map<UUID, Double> damage = Map.of(a1, 300D, a2, 300D, b1, 500D, solo, 550D);
        List<Map.Entry<String, Double>> r = BossRaid.rank(damage, Map.of(a1, "A", a2, "A", b1, "B"));
        assertEquals("A", r.get(0).getKey());
        assertEquals(600D, r.get(0).getValue());
        assertEquals("player:" + solo, r.get(1).getKey());
        assertEquals("B", r.get(2).getKey());
    }

    @Test
    void bossIsMatchedByNameNotByAnyNearbyMob() {
        org.junit.jupiter.api.Assertions.assertTrue(BossRaid.nameMatches("The Savior Warlord", "The Savior Warlord"));
        org.junit.jupiter.api.Assertions.assertTrue(BossRaid.nameMatches("the savior warlord", "<red>&4The Savior Warlord"));
        org.junit.jupiter.api.Assertions.assertFalse(BossRaid.nameMatches("Savior Enforcer", "The Savior Warlord"));
        org.junit.jupiter.api.Assertions.assertFalse(BossRaid.nameMatches(null, "The Savior Warlord"));
        org.junit.jupiter.api.Assertions.assertTrue(BossRaid.nameMatches(null, ""));
    }
}
