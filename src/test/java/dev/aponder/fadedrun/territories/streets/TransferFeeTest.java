/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.streets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TransferFeeTest {

    @Test
    void parsesAmountsWithSuffixes() {
        assertEquals(2500, TransferFee.parseAmount("2500"));
        assertEquals(2500, TransferFee.parseAmount("2,500"));
        assertEquals(2500, TransferFee.parseAmount("2.5k"));
        assertEquals(1_000_000, TransferFee.parseAmount("1M"));
        assertEquals(-1, TransferFee.parseAmount("abc"));
        assertEquals(-1, TransferFee.parseAmount("-5"));
        assertEquals(-1, TransferFee.parseAmount(""));
    }

    @Test
    void feeOnlyAtOrAboveTheMinimum() {
        assertEquals(0, TransferFee.feeFor(49_999, 50_000, 0.02));
        assertEquals(1000, TransferFee.feeFor(50_000, 50_000, 0.02));
        assertEquals(0, TransferFee.feeFor(100_000, 50_000, 0));
        assertEquals(20.01, TransferFee.feeFor(1000.5, 0, 0.02), 1e-9);
    }
}
