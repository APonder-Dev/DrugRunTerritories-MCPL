/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.bonus;

/**
 * Kinds of bonus a territory can grant its controlling faction. Adding a type here and handling
 * it in a consumer is all a new territory kind needs; the capture engine does not change.
 */
public enum BonusType {
    /** Multiplies FadedLab dealer sale prices. Applied through {@code ShopTransactionEvent}. */
    DEALER_SELL,
    /** Multiplies FadedLab processing speed through FadedLab's {@code ModifierProvider} hook. */
    PROCESSING_SPEED,
    /** Multiplies FadedLab crop growth speed through FadedLab's {@code ModifierProvider} hook. */
    CROP_GROWTH
}
