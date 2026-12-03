# Permissions

| Node | Default | Grants |
|---|---|---|
| `fadedrun.territories.*` | op | Everything below |
| `fadedrun.territories.player` | everyone | All player commands and `capture` |
| `fadedrun.territories.capture` | everyone | Counting towards territory captures. Remove it from staff or alt groups |
| `fadedrun.territories.command.help` | everyone | `/fadedrun help` |
| `fadedrun.territories.command.territories` | everyone | `/fadedrun territories` |
| `fadedrun.territories.command.info` | everyone | `/fadedrun territory info` |
| `fadedrun.territories.command.map` | everyone | `/fadedrun territory map` |
| `fadedrun.territories.command.leaderboard` | everyone | `/fadedrun territory leaderboard` |
| `fadedrun.territories.command.faction.stats` | everyone | `/fadedrun faction stats` |
| `fadedrun.territories.command.faction.progression` | everyone | `/fadedrun faction progression` |
| `fadedrun.territories.command.faction.upgrades` | everyone | `/fadedrun faction upgrades` |
| `fadedrun.territories.admin` | op | All admin commands below |
| `fadedrun.territories.admin.reload` | op | `/fadedrun admin reload` |
| `fadedrun.territories.admin.debug` | op | `/fadedrun admin debug` |
| `fadedrun.territories.admin.territory.create` | op | `create`, `enable`, `disable` |
| `fadedrun.territories.admin.territory.delete` | op | `delete` |
| `fadedrun.territories.admin.territory.setcapture` | op | `setcapture` |
| `fadedrun.territories.admin.territory.setregion` | op | `setregion` |
| `fadedrun.territories.admin.territory.reset` | op | `reset` |
| `fadedrun.territories.admin.territory.forcecapture` | op | `forcecapture` |
| `fadedrun.territories.admin.faction.resetstats` | op | `faction resetstats` |
| `fadedrun.territories.admin.economy.audit` | op | `economy audit` |
| `fadedrun.territories.bypass.arena` | **false** | Build, break, bucket and ignite inside protected arenas. Not granted to ops by default, so admins do not grief arenas by accident |
| `fadedrun.reports` | op | See and handle the report and appeal queue (`/reports`) |
| `fadedrun.informants.admin` | op | Place and remove informant spots |
| `fadedrun.bossraid.admin` | op | Start and stop the boss raid |
| `fadedrun.duel.admin` | op | Set up duel arenas |
| `fadedrun.duel.bypass` | op | Use any command during a duel |
| `fadedrun.eventworld.admin` | op | Open and close event worlds |
| `fadedrun.eventworld.bypass` | op | Enter closed event worlds and stay when they close |
| `fadedrun.mobarena.admin` | op | Start and stop mob arena games |
| `fadedrun.mobarena.bypass` | false | Use any command in the mob arena |
| `fadedrun.parkour.admin` | op | Set up parkour courses |

Notes:
- FactionsUUID's admin bypass (`/f bypass`) also counts for FadedLab plant and station checks, because those checks ask FactionsUUID.
- Permission checks run server-side for every command. Tab completion only hides what you can't use.
