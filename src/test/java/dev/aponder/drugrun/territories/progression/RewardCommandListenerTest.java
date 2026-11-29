/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.progression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RewardCommandListenerTest {

    @Test
    void expandsNamedPlaceholders() {
        assertEquals("cr give to Steve epic 1 square Cartel",
                RewardCommandListener.expand("cr give to %player% epic 1 %territory% %faction%", "Steve", "Cartel", "square"));
    }

    @Test
    void randomStaysInRange() {
        for (int i = 0; i < 200; i++) {
            long v = Long.parseLong(RewardCommandListener.expand("%random_2000_20000%", "p", "f", "t"));
            assertTrue(v >= 2000 && v <= 20000, "out of range: " + v);
        }
        assertEquals("5", RewardCommandListener.expand("%random_5_5%", "p", "f", "t"));
    }
}
