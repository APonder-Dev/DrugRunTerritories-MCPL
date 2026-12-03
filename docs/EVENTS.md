# Event worlds, the mob arena and parkour

These bring the old Season 3 and 4 side worlds into Season 5. The worlds (AbandonedCity, Arenas, MobArena, PVPMap)
are Multiverse worlds; FadedTerritories decides who may enter them and runs what happens inside.

## Event worlds (`eventworlds.yml`)

Each world has a mode:

| Mode | Who can walk in | Used for |
|---|---|---|
| `scheduled` | Everyone, between `opens` and `closes` each week (`timezone`) | Abandoned City, Friday 18:00 to Sunday 23:59 |
| `manual` | Everyone, while staff have it open (`/eventworld open <id>`) | PvP Map tournaments |
| `closed` | Nobody; only plugin teleports (duels, the mob arena) | Arenas, MobArena |

While a world is closed, command and portal teleports into it are refused. When it closes, and when someone logs in
inside a closed world, `kick-commands` run for them (`spawn %player%`). `fadedrun.eventworld.bypass` ignores all of
this. Opening and closing are announced with the world's `announcement`; a scheduled world warns 10 minutes before it
closes.

While open, a world can:

- score rival family kills higher (`family-kill-multiplier`; Abandoned City 2x);
- drop supply crates every `drops.every-minutes` at a random spot inside `drops.area` (x1, z1, x2, z2). The first
  player to open the chest gets `drops.rewards`; crates can't be broken and vanish when the world closes.

Quarantine mutants roam Abandoned City through MythicMobs random spawns (`RandomSpawns/FadedRun.yml`) and pay their
normal death rewards.

Commands: `/abandoned` (also `/acity`, `/abandonedcity`) joins Abandoned City or says when it opens; `/eventworld`
(`/ew`) `list | join <id>`; staff (`fadedrun.eventworld.admin`) `open | close | auto <id>`, where `auto` hands a world
back to its schedule. A staff override also ends by itself the next time the schedule changes.

## Mob arena (`mobarena.yml`)

`/mobarena` (`/ma`) `join [arena] | leave | list | top`. Players fight in their own gear and lose nothing: a lethal hit
takes them out of the game to the arena's `leave` point. A game waits in the lobby until `min-players` (1) are in, counts
down `lobby-seconds`, then sends waves from the arena's spawners. Wave size follows the `waves` group in force, grown by
`growth-per-wave` and `per-extra-player`. Every `boss-every` waves a boss from `bosses` comes from a boss spawner. Types
are vanilla entity names or `mythic:<MobName>`. A wave is cleared when no hostile mob is left in the arena box, so
MythicMobs mobs count too.

Each cleared wave pays the players still standing (`wave-rewards`, `%money%` = 250 x the wave, `%wave%`), and the
`milestones` waves pay extra; frontier ingredients (Mutagen Glands, Abyssal Pearls) come from there. Arena mobs drop
nothing, and the arena uses reward-free MythicMobs copies (ArenaWalker, ArenaCrawler, ArenaGuard, ArenaEnforcer), so it
can't be farmed. Players can't hurt each other, and commands other than `allowed-commands` are blocked
(`fadedrun.mobarena.bypass`). Best waves are kept in `mobarena-records.yml`. Staff (`fadedrun.mobarena.admin`):
`/ma start <arena>` skips the lobby countdown, `/ma stop <arena>` ends a game.

The four arenas are Season 3's BlackMarket, Riot, Sandstorm and Sphinx, converted from AdvancedMobArena.

## Parkour (`parkour.yml`)

`/parkour` (`/pk`) `list | join <course> | checkpoint | leave | top <course>`. Standing on a course's start keeps
resetting the timer, so a run is timed from the moment you leave it. Checkpoints must be passed in order; falling
`fall-depth` blocks below the last one (or the start) puts you back on it. Reaching the finish records your time
(`parkour-times.yml`), pays `rewards` at most once per `reward-cooldown-hours` and `first-time-rewards` once ever.
Flying, creative mode or a command teleport cancels the run.

Staff (`fadedrun.parkour.admin`) place points where they stand: `/pk set <course> start|checkpoint|finish`,
`/pk clearcheckpoints <course>`, `/pk reload`. A new course name in `set` creates the course. Space Parkour is set up;
Jailbreak Parkour still needs its finish.

## Duel arenas

The Arenas world brings nine Season 4 duel arenas (A1-A4, arena1-arena5), written into `duel-arenas.yml` for `/duel`. A5 is not in the imported world. A duel skips any arena with no floor under its spawns, and `/fadedrun admin reload` re-reads the arena file.
