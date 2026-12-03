# Season systems

Five systems that give players weekly and lifetime goals. Each has its own config file, which is created from the
plugin's defaults on first start. Data is stored in storage migration 8.

## Turf Wars (turfwars.yml, /turfwar)
Turf Wars are scheduled windows (`times`, `duration-minutes`, `timezone`) when territory fights count for more.

**Scoring during a war**
- Captures, defences and kills in `worlds` score `points` for the player's faction.
- Repeat kills on the same victim within 2 minutes don't count, and same-faction kills never count.
- Every online member of a capturing faction receives `capture-bonus`.
- Street Rep and Family Wars capture rewards are multiplied by `capture-multiplier`.

**When it ends**
- Online members of the top three factions get `rewards.first`, `rewards.second` and `rewards.third`.
- Every player with at least `participation-min-points` gets `rewards.participation`.
- A war that is running when the server stops ends without rewards.

**Commands, placeholders and display**
- `start-commands` and `end-commands` run when a war starts and ends. The end commands also run at startup, so the
  clash dealer NPC starts hidden.
- Admins can start or stop a war now: `/turfwar start [minutes]` and `/turfwar stop` (`fadedrun.turfwar.admin`).
- Placeholders: `%fadedrun_turfwar%`, `%fadedrun_turfwar_active%` (yes/no) and
  `%fadedrun_turfwar_top_<n>_name|points%`.
- Players see a boss bar during a war.

## Weekly contracts (contracts.yml, /contracts)
Every Monday, `per-week` contracts are drawn from `pool`. Everyone gets the same ones, because the week number is
used as the seed.

- **Types:** SELL_MONEY, STATION_JOBS, HARVEST, KILLS, CAPTURES, VAULT_RAIDS, STASHES and PLAYTIME_MINUTES.
- **Worlds:** the optional `worlds` list limits where progress counts.
- **Rewards:** finishing a contract pays its `commands` once, and finishing all of them pays `all-done`.
- **What counts:** only online play. Repeat kills on the same victim within 10 minutes don't count.
- **Placeholder:** `%fadedrun_contracts%` (done/total).

## Milestones (milestones.yml, /milestones)
Milestones are lifetime goals checked every minute. Each one runs its commands once, usually a chat tag in every
colour.

**Sources**
- `playtime-hours`
- `statistic:<BUKKIT_STATISTIC>`: an untyped statistic such as PLAYER_KILLS or DEATHS.
- `placeholder:<papi>`: any numeric PlaceholderAPI value. Commas and symbols are ignored.

Placeholder: `%fadedrun_milestones%` (done/total).

## Faction boosters (boosts.yml, /fboost)
A faction member of `min-rank` or above pays in-game money for a faction-wide boost:
- `grow`: plant growth.
- `process`: station speed.
- `sell`: dealer prices, capped at the dealer's buy price.

Buying again extends an active boost, up to `max-minutes`. FadedLab's `modifiers.max-*` caps still apply.

Placeholder: `%fadedrun_fboost_<grow|process|sell>%` (minutes left).

## Market board (stalls.yml market, /market)
- **`/market`** lists the featured stalls.
- **`/market <item>`** or **`/market hand`** lists the cheapest QuickShop-Hikari shops selling that item.
  - Stock is shown only for shops in loaded chunks; others show "?".
  - QuickShop is optional and is read through its public API interfaces.
- **`/market feature`**: a stall renter pays `feature-cost` to list their stall for `feature-hours`, up to
  `max-featured` stalls at once.

Placeholders: `%fadedrun_featured_<n>_stall|owner%`.

## Faction Alembic (alembic.yml, /alembic)

A shared lab upgrade, levels 1-5, for every member's FadedLab stations: each level adds a chance to refine a job's output
one quality tier (on top of Lab Mastery) and speeds jobs up. FadedLab caps both (`modifiers.max-refine-bonus`,
`modifiers.max-processing-multiplier`). Upgrades (`/alembic upgrade`, faction `min-rank` and up) cost money plus
Alembic Fittings (`fadedlab:alembic_fitting`), which FadedRun hands out only on the turf: vault raids, Turf Wars top 3
and the raid and clash crates. Needs a FadedLab with `ModifierProvider.refineBonus`.

## New contract types

`ARRESTS` counts Warden arrests (FadedLab searches that seize contraband) and bounty claims; `HEAT_ESCAPES` counts
cooling off from a chase of `heat.escape-min-stars` (streets.yml) or more.

## Weekly boss raid

`bossraid.yml` sets the day and time (`zone`), warnings before, the MythicMobs `mob` and `boss-name`, the spawn spot,
`time-limit-minutes`, `min-damage` and the rewards. At the start time the mob is spawned with `mm mobs spawn` and the
chunks around it are kept loaded for the raid. Damage is counted per player and summed per faction; when the boss dies
the factions are ranked and members with at least `min-damage` get that place's `place-rewards` (players without a
faction rank alone), everyone who hit it gets `everyone-rewards`, and fighters gain `heat` Heat. If nobody kills it in
time it leaves. `/bossraid` (alias `/raidboss`) shows the next raid; `fadedrun.bossraid.admin` can `start` or `stop` one.
