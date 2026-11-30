/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.season;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class SeasonTest {

    private static YamlConfiguration yaml(String s) throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(s);
        return y;
    }

    @Test
    void contractsAreTheSameForEveryoneAndChangeWeekly() throws Exception {
        Contracts.Settings s = Contracts.Settings.from(yaml("""
                per-week: 2
                pool:
                  a: {type: SELL_MONEY, goal: 10}
                  b: {type: KILLS, goal: 5, worlds: [gta]}
                  c: {type: HARVEST, goal: 3}
                  d: {type: nonsense, goal: 3}
                  e: {type: STASHES, goal: 1}
                """));
        assertEquals(4, s.pool().size(), "unknown types are skipped");
        List<Contracts.Contract> w1 = Contracts.draw(s.pool(), s.perWeek(), 100);
        assertEquals(w1, Contracts.draw(s.pool(), s.perWeek(), 100));
        assertEquals(2, w1.size());
        boolean differs = false;
        for (long w = 101; w < 110; w++) differs |= !Contracts.draw(s.pool(), 2, w).equals(w1);
        assertTrue(differs);
        assertEquals(List.of("gta"), s.pool().get(1).worlds());
    }

    @Test
    void contractWeeksStartOnMonday() {
        LocalDate monday = LocalDate.of(2026, 11, 30);
        assertEquals(Contracts.week(monday), Contracts.week(monday.plusDays(6)));
        assertEquals(Contracts.week(monday) + 1, Contracts.week(monday.plusDays(7)));
    }

    @Test
    void turfWarSettingsParseTimesAndRewards() throws Exception {
        TurfWars.Settings s = TurfWars.Settings.from(yaml("""
                times: ["21:00", "9:30", "bad"]
                duration-minutes: 2
                rewards: {first: [a], second: [b]}
                """));
        assertEquals(List.of(LocalTime.of(9, 30), LocalTime.of(21, 0)), s.times());
        assertEquals(5, s.minutes(), "at least five minutes");
        assertEquals(List.of("a"), s.placeRewards().get(0));
        assertEquals(List.of(), s.placeRewards().get(2));
        assertEquals("1:05", TurfWars.clock(65_000));
    }

    @Test
    void milestoneValuesIgnoreFormatting() {
        assertEquals(12500, Milestones.parse("$12,500"));
        assertEquals(3.5, Milestones.parse("3.5"));
        assertTrue(Double.isNaN(Milestones.parse("")));
        assertTrue(Double.isNaN(Milestones.parse("Novice")));
    }

    @Test
    void boostSettingsClampAndSkipUnknownKinds() throws Exception {
        FactionBoosts.Settings s = FactionBoosts.Settings.from(yaml("""
                min-rank: leader
                boosts:
                  grow: {multiplier: 9, minutes: 30, cost: 10}
                  fly: {multiplier: 2}
                """));
        assertTrue(s.enabled());
        assertEquals(1, s.boosts().size());
        assertEquals(3.0, s.boosts().get(FactionBoosts.Kind.GROW).multiplier());
        assertEquals(dev.aponder.drugrun.territories.faction.FactionRank.LEADER, s.minRank());
        assertFalse(FactionBoosts.Settings.from(yaml("enabled: true")).enabled());
    }
}
