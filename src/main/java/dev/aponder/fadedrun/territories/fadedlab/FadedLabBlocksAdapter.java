/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.FadedLabAPI;
import dev.aponder.fadedlab.plant.Plant;
import dev.aponder.fadedlab.station.Station;
import dev.aponder.fadedrun.territories.raid.FadedLabBlocks;
import org.bukkit.Location;
import org.bukkit.block.Block;

/** {@link FadedLabBlocks} using FadedLab's public API ({@code FadedLabAPI.getPlant}, {@code getStation}). */
final class FadedLabBlocksAdapter implements FadedLabBlocks {

    @Override
    public Location ownerBase(Block block) {
        if (!FadedLabAPI.isEnabled()) {
            return null;
        }
        Plant plant = FadedLabAPI.getPlant(block);
        if (plant != null) {
            Block base = plant.base().block();
            return base != null ? base.getLocation() : block.getLocation();
        }
        Station station = FadedLabAPI.getStation(block);
        return station != null ? block.getLocation() : null;
    }
}
