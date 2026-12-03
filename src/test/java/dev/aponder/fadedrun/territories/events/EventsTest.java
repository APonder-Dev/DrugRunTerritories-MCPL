/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EventsTest {

    private static final ZoneId CT = ZoneId.of("America/Chicago");

    private static ZonedDateTime at(int day, int hour, int minute) {
        // 2026-12-07 is a Monday
        return ZonedDateTime.of(2026, 12, 6 + day, hour, minute, 0, 0, CT);
    }

    @Test
    void weekendWindowOpensFridayEveningAndClosesSundayNight() {
        DayOfWeek fri = DayOfWeek.FRIDAY;
        DayOfWeek sun = DayOfWeek.SUNDAY;
        LocalTime open = LocalTime.of(18, 0);
        LocalTime close = LocalTime.of(23, 59);
        assertFalse(EventWorlds.inWindow(fri, open, sun, close, at(5, 17, 59)));
        assertTrue(EventWorlds.inWindow(fri, open, sun, close, at(5, 18, 0)));
        assertTrue(EventWorlds.inWindow(fri, open, sun, close, at(6, 3, 0)));
        assertTrue(EventWorlds.inWindow(fri, open, sun, close, at(7, 23, 58)));
        assertFalse(EventWorlds.inWindow(fri, open, sun, close, at(7, 23, 59)));
        assertFalse(EventWorlds.inWindow(fri, open, sun, close, at(3, 12, 0)));
    }

    @Test
    void windowCanWrapOverTheEndOfTheWeek() {
        assertTrue(EventWorlds.inWindow(DayOfWeek.SATURDAY, LocalTime.NOON, DayOfWeek.MONDAY, LocalTime.NOON, at(1, 9, 0)));
        assertFalse(EventWorlds.inWindow(DayOfWeek.SATURDAY, LocalTime.NOON, DayOfWeek.MONDAY, LocalTime.NOON, at(2, 9, 0)));
    }

    @Test
    void nextOpeningIsLaterThisWeekOrNext() {
        assertEquals(at(5, 18, 0), EventWorlds.next(DayOfWeek.FRIDAY, LocalTime.of(18, 0), at(3, 10, 0)));
        assertEquals(at(12, 18, 0), EventWorlds.next(DayOfWeek.FRIDAY, LocalTime.of(18, 0), at(5, 19, 0)));
    }

    @Test
    void waveSizeGrowsWithWavesAndPlayers() {
        assertEquals(3, MobArena.amount(3, 1, 1, 0.15, 0.5));
        assertEquals(5, MobArena.amount(3, 5, 1, 0.15, 0.5));
        assertEquals(8, MobArena.amount(3, 5, 2, 0.15, 0.5));
        assertEquals(1, MobArena.amount(0, 1, 1, 0.15, 0.5));
    }

    @Test
    void waveGroupIsTheLastThatHasStarted() {
        List<MobArena.WaveGroup> groups = List.of(new MobArena.WaveGroup(1, Map.of("ZOMBIE", 3)),
                new MobArena.WaveGroup(6, Map.of("SKELETON", 2)));
        assertEquals(1, MobArena.groupFor(groups, 5).from());
        assertEquals(6, MobArena.groupFor(groups, 6).from());
        assertEquals(6, MobArena.groupFor(groups, 30).from());
    }

    @Test
    void parkourTimesReadAsMinutesSecondsHundredths() {
        assertEquals("0:05.25", Parkour.format(5_250));
        assertEquals("1:02.07", Parkour.format(62_070));
    }
}
