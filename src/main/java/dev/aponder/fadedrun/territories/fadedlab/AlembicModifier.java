/*
 * FadedTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.fadedrun.territories.fadedlab;

import dev.aponder.fadedlab.api.modifier.ModifierProvider;
import dev.aponder.fadedlab.station.Station;
import dev.aponder.fadedlab.station.StationRecipe;
import dev.aponder.fadedrun.territories.season.FactionAlembic;
import org.bukkit.Bukkit;

/** The faction Alembic's effect on FadedLab stations: faster jobs and a chance to refine the output a tier. */
final class AlembicModifier implements ModifierProvider {

    @Override
    public double processingMultiplier(Station station, StationRecipe recipe) {
        if (station == null || !Bukkit.isPrimaryThread()) return 1;
        return FactionAlembic.levelFor(station.owner()).map(FactionAlembic.Level::speed).orElse(1D);
    }

    @Override
    public double refineBonus(Station station, StationRecipe recipe) {
        if (station == null || !Bukkit.isPrimaryThread()) return 0;
        return FactionAlembic.levelFor(station.owner()).map(FactionAlembic.Level::refineBonus).orElse(0D);
    }
}
