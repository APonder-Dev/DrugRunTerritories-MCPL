# FadedLab integration

FadedTerritories integrates with FadedLab-MCPL through FadedLab's **public API and events only**. It never edits FadedLab files or data. Four small, backward-compatible API additions were made to FadedLab for this integration (see "FadedLab API additions" below; FadedLab `CHANGELOG.md`, section Unreleased). FadedTerritories also works with FadedLab 1.0.0, without the features that need them. Everything lives in `dev.aponder.fadedrun.territories.fadedlab`. That is the only package that references FadedLab classes, so FadedTerritories also runs without FadedLab installed.

## Verified FadedLab API used

| FadedLab API | Used for |
|---|---|
| `PlantPlaceEvent` (cancellable, player, plant type, base, rotation) | Full-footprint planting authorization |
| `PlantGrowEvent` (cancellable, plant, next stage) | Re-check new blocks before each stage |
| `PlantHarvestEvent` (cancellable, player or `null`, plant, mature, mutable drops, XP) | Harvest authorization, explosion drop modes, production stats |
| `FertilizerUseEvent` (cancellable) | Fertilizer authorization |
| `ShopTransactionEvent` (cancellable, `setPrice`) | Dealer sale bonus |
| `ModifierProvider`, `PlantDestroyEvent`, `ShopTransactionCompleteEvent`, `StationProcessCompleteEvent` (added, see below) | Growth/processing bonuses, explosion drops, sale and processing statistics |
| `Plant#blocksOf(GrowthStage)`, `Plant#soil()`, `PlantType#stages()` | Exact footprint, including rotation |
| `FadedLabAPI.getPlant/getStation/getPlantType/getMultiplier/isEnabled` | Block lookups, buy-back ceiling |
| `PlayerInteractEvent#useInteractedBlock() == DENY` (FadedLab's `StationListener` honours it) | Station access |

## What works today

- **Faction-aware planting:** every block the plant will occupy in any stage, plus its soil, must be buildable by the planter under FactionsUUID and WorldGuard, and outside territory arenas. Planting is refused before anything is placed, so a structure is never partly placed across a boundary.
- **Growth boundary protection:** before each stage change, the blocks the new stage *adds* must be in the same land as the plant's base, or in wilderness, and not in an arena. If a claim changed since planting, growth **freezes**: nothing is placed and nothing is destroyed. Growth resumes when the land allows it.
- **Harvest and fertilizer:** need FactionsUUID break or build access at the plant's base.
- **Stations:** opening a station needs FactionsUUID container access. The listener runs before FadedLab's and denies the interaction, so the input and output inventories are never shown to an unauthorized player.
- **Explosions:** FadedLab plant and station blocks in claims that are not raidable are removed from explosion lists *before* FadedLab sees them, so they can't be blown up or TNT-harvested. When FadedLab's `explosions-break-plants` is on and a plant is legitimately destroyed, drops follow `raiding.plant-explosion-drops` (NORMAL, REDUCED or NONE), through `PlantDestroyEvent` (or, on FadedLab 1.0.0, its null-player `PlantHarvestEvent`). Drops are only edited, never added, so nothing is duplicated.
- **Dealer bonus (Docks):** the bonus multiplies FadedLab's *finished* sale price, which already includes quality, demand, the daily request and boosters. FadedLab still makes the single Vault deposit. The bonus is capped per transaction and by the stacking hard cap, and never exceeds the dealer's buy-back price.
- **Production statistics:** mature harvests by faction members count, read at MONITOR on non-cancelled events.

## FadedLab API additions

These were added to FadedLab (uncommitted in the FadedLab working tree, under `Unreleased` in its changelog). FadedTerritories detects them at startup (`FadedLabIntegration.hasExtendedApi()`). With FadedLab 1.0.0 the features below stay off and a warning is logged; everything else keeps working.

| Addition (FadedLab) | What FadedTerritories does with it |
|---|---|
| `api.modifier.ModifierProvider` service; `PlantManager.speedMultiplier` and `StationManager.start` consult it, capped by FadedLab's `modifiers.max-growth-multiplier` / `max-processing-multiplier` (1.5) | `TerritoryModifierProvider` returns the owning faction's CROP_GROWTH / PROCESSING_SPEED territory multiplier, checked live on every call |
| `api.event.PlantDestroyEvent` (no player; cause EXPLOSION or PLUGIN). Explosions no longer fire `PlantHarvestEvent` with a `null` player | Explosion drops follow `raiding.plant-explosion-drops` |
| `api.event.ShopTransactionCompleteEvent`, fired after the economy confirmed the payment | Faction sale statistics and `sale-milestone` XP. Unpaid or cancelled sales never count |
| `api.event.StationProcessCompleteEvent`, fired when a finished job is collected | Faction processing statistics and `processing-milestone` XP |

Safety properties of the growth and processing hook (enforced in FadedLab):
- Multipliers only speed things up (values below 1.0, NaN or infinite are ignored) and are capped.
- Growth conditions (light, water, biome, soil, weather, world) are checked before growth progresses, so they are never bypassed. Offline catch-up stays limited by `plants.max-offline-growth`.
- Processing time is fixed when a job starts: recipes and ingredient checks are unchanged, outputs are not duplicated, and restarting or changing ownership mid-job has no effect on a running job.
- On Paper, growth is asked on the main thread. FadedTerritories returns 1.0 off the main thread, so it never reads faction state from the wrong thread.

FadedLab regression tests: `ApiHookTest` (combining and capping, duration scaling, neutral defaults, event contracts). Full event dispatch (fired once, cancel keeps the plant) needs a running server: run FadedLab's `/fadedlab selftest` on a test server.

To release: bump FadedLab's version (for example 1.1.0), then point `fadedlab.version` in this project's `pom.xml` at it.

## Configuration

```yaml
integrations:
  fadedlab:
    enabled: true
    required-for-lab-bonuses: true   # refuse to start without FadedLab when territories grant lab bonuses
fadedlab:
  plants: { check-full-footprint: true, freeze-on-unauthorized-growth: true,
            require-access-to-harvest: true, require-access-to-fertilize: true }
  stations: { require-container-access: true }
```
