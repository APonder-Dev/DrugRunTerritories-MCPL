/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DuelEloTest {

    @Test
    void evenPlayersSplitTheKFactor() {
        assertEquals(16, DuelService.eloGain(1000, 1000, 32));
    }

    @Test
    void upsetsPayMoreThanExpectedWins() {
        int upset = DuelService.eloGain(1000, 1400, 32);
        int expected = DuelService.eloGain(1400, 1000, 32);
        assertTrue(upset > 25, "upset gain " + upset);
        assertTrue(expected < 7, "expected gain " + expected);
        assertEquals(32, upset + expected);
    }

    @Test
    void alwaysAtLeastOnePoint() {
        assertEquals(1, DuelService.eloGain(3000, 100, 32));
    }
}
