# Commands and placeholders

The only root command is `/fadedrun`, with no aliases, so nothing clashes with FactionsUUID's `/f`. Every sub-command checks its permission ([PERMISSIONS.md](PERMISSIONS.md)), validates input, and tab-completes. Administrative actions are written to the audit log (database table `ft_audit_log` and the server log).

## Player commands

| Command | Description |
|---|---|
| `/fadedrun help` | Lists commands (admin commands too, for admins) |
| `/fadedrun territories` | All enabled territories with status and owner |
| `/fadedrun territory info [id]` | Details of a territory; without an id, the one you stand in |
| `/fadedrun territory map` | Distance and compass direction to each territory |
| `/fadedrun territory leaderboard [xp\|reputation\|captures\|income]` | Top 10 factions |
| `/fadedrun faction stats` | Your faction's territories and statistics |
| `/fadedrun faction progression` | Level, XP, reputation, territory limit |
| `/fadedrun faction upgrades` | FadedRun level unlocks (FactionsUUID's own upgrades stay under `/f upgrades`) |

## Administrator commands

| Command | Description |
|---|---|
| `/fadedrun admin reload` | Reloads config, messages and territories. Refused, with the reasons listed, if anything is invalid |
| `/fadedrun admin debug` | Integration status, storage, and every territory's live state |
| `/fadedrun admin territory create <id> [type]` | New territory centred on you: a 49x49 region for the full world height, capture point at your feet, radius 8 |
| `/fadedrun admin territory setregion <id> pos1\|pos2` | Moves one region corner to your position |
| `/fadedrun admin territory setcapture <id> [radius]` | Moves the capture point to your position (radius 1-64) |
| `/fadedrun admin territory enable\|disable <id>` | Turns a territory on or off |
| `/fadedrun admin territory reset <id>` | Clears owner, capture and cooldown |
| `/fadedrun admin territory forcecapture <id> <faction>` | Gives the territory to a faction now (a full ownership period) |
| `/fadedrun admin territory delete <id> confirm` | Deletes the definition and its stored state |
| `/fadedrun admin faction resetstats <faction> confirm` | Clears a faction's progression |
| `/fadedrun admin economy audit [all\|paid\|failed\|unknown]` | Recent payouts; defaults to UNKNOWN (interrupted) ones |

Edits are validated (no overlapping regions, capture point inside the region, at most 16,384 chunks per region) before `territories.yml` is written atomically.

## PlaceholderAPI (`fadedrun` expansion)

Only these placeholders exist:

| Placeholder | Value |
|---|---|
| `%fadedrun_territory_name%` | Territory you stand in (plain text), `-` when none |
| `%fadedrun_territory_owner%` | Its owner, `-` when none |
| `%fadedrun_territory_status%` | AVAILABLE, CAPTURING, CONTESTED, CONTROLLED, COOLDOWN |
| `%fadedrun_territory_progress%` | Capture progress 0-100 |
| `%fadedrun_territory_<id>_name%` / `_owner%` / `_status%` / `_progress%` | The same for a named territory, e.g. `%fadedrun_territory_docks_owner%` |
| `%fadedrun_faction_xp%` | Your faction's XP |
| `%fadedrun_faction_level%` | Your faction's level |
| `%fadedrun_faction_reputation%` | Your faction's reputation |
| `%fadedrun_faction_territories%` | Territories your faction controls |
| `%fadedrun_faction_income%` | Territory income your faction has received |
| `%fadedrun_faction_captures%` | Captures by your faction |
| `%fadedrun_faction_sales%` | Items your faction's members sold to FadedLab dealers |
| `%fadedrun_faction_processed%` | FadedLab processing jobs your faction collected |

A DeluxeMenus example using these is in `examples/deluxemenus-territories.yml`.

## Informants, duels, reports and the boss raid

| Command | Permission | What it does |
|---|---|---|
| `/tip <player>` | - | Pay an informant to tip off the Wardens (near an informant spot); with no Warden on duty an NPC patrol responds |
| `/tip setspot`, `/tip removespot` | `fadedrun.informants.admin` | Place or remove an informant spot |
| `/duel <player>`, `/duel accept\|deny\|leave` | - | Ranked 1v1 duels, nothing lost |
| `/duel top`, `/duel stats [player]` | - | Duel ladder and ratings |
| `/duel arena set <name> a\|b`, `/duel arena list` | `fadedrun.duel.admin` | Set up duel arenas |
| `/report <player> <reason>`, `/appeal <message>` | - | Open a ticket for staff |
| `/reports [info\|claim\|tp\|close <id>]` | `fadedrun.reports` | The staff ticket queue |
| `/bossraid` | - | When the next boss raid is |
| `/bossraid start\|stop` | `fadedrun.bossraid.admin` | Start or stop a raid now |

## Event worlds, mob arena and parkour

| Command | Permission | What it does |
|---|---|---|
| `/abandoned` | - | Go to Abandoned City while it's open, or see when it opens |
| `/eventworld list`, `/eventworld join <id>` | - | Event worlds and joining them |
| `/eventworld open\|close\|auto <id>` | `fadedrun.eventworld.admin` | Open or close an event world, or hand it back to its schedule |
| `/ma join [arena]`, `/ma leave`, `/ma list`, `/ma top` | - | The mob arena |
| `/ma start\|stop <arena>` | `fadedrun.mobarena.admin` | Skip the lobby countdown or end a game |
| `/pk list`, `/pk join <course>`, `/pk checkpoint`, `/pk leave`, `/pk top <course>` | - | Parkour |
| `/pk set <course> start\|checkpoint\|finish`, `/pk clearcheckpoints <course>`, `/pk reload` | `fadedrun.parkour.admin` | Set up parkour courses |
