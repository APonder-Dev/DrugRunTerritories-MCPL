/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.raid;

import org.bukkit.Location;
import org.bukkit.block.Block;

/** Identifies FadedLab blocks without the raid code depending on FadedLab classes. */
@FunctionalInterface
public interface FadedLabBlocks {

    /**
     * @return the base location of the FadedLab plant or station this block belongs to (including a
     *         plant's soil block), or {@code null} when it is not a FadedLab block
     */
    Location ownerBase(Block block);

    /** Used when FadedLab is not installed or its integration is disabled. */
    FadedLabBlocks NONE = block -> null;
}
