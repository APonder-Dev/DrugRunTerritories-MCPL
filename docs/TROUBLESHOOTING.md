# Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `FadedTerritories cannot start: config.yml has errors` | Each problem is listed below the line. Fix them and restart. Nothing was enabled. |
| `FactionsUUID is required and is not enabled` | Install FactionsUUID 4.6+ (`dev.kitteh.factions`). Older 1.6.9.5-U0.x builds use a different API and are not supported. |
| `Territories grant lab bonuses but FadedLab is not enabled` | Install FadedLab, remove the lab bonuses, or set `integrations.fadedlab.required-for-lab-bonuses: false`. |
| `could not load database migration: …` | SQLite: the plugin folder isn't writable. MySQL/MariaDB: wrong host or credentials, or the server is unreachable (timeout `storage.connection-timeout-ms`). |
| `Database schema version N is newer than this plugin supports` | The database was used by a newer FadedTerritories. Update the plugin; downgrading is refused to protect data. |
| Nobody can capture | Territory disabled (`/fadedrun territories` doesn't list it), schedule closed, fewer than `minimum-faction-players`, players AFK or in creative, players lack `fadedrun.territories.capture`, or the faction is at its territory limit. `/fadedrun admin debug` shows live state. |
| Capture never progresses | Another faction's player is in the zone (CONTESTED), or FactionsUUID is unavailable (ticks are skipped; check the console with `general.debug: true`). |
| Can't build in an arena | Intended. Grant `fadedrun.territories.bypass.arena` to builders. |
| Can't claim land near a territory | Intended: claims that touch a territory region are refused. |
| Dealer bonus missing | Seller not in the controlling faction, below `dealer.minimum-rank`, wrong world, the bonus would exceed the buy-back price, or the sale was a BUY. Turn on `general.debug` to log each bonus. |
| Income not paid | No Vault economy (`Vault off` in the startup line), no leader, ownership changed, or the cap was reached. `/fadedrun admin economy audit failed` shows why. |
| Payouts marked UNKNOWN | The server stopped while a payout was in flight. They are never retried. Check the player's balance and pay manually if needed. |
| A FadedLab plant stopped growing | Its next stage would enter another faction's claim or an arena. Growth resumes when that land is unclaimed or the claim owner matches the plant's base. |
| Reload refused | The listed problems must be fixed first. The old configuration stays active. `storage.*` changes always need a restart. |
| `Fluid flowed into arena … another plugin re-allowed the flow` | Arena protection cancelled a fluid flow into an arena, but a later plugin un-cancelled it. Find the plugin that handles `BlockFromToEvent` at HIGH/HIGHEST priority. Set `general.debug: true` to trace every arena-related flow decision. |
| `[missing message: key]` in chat | `messages.yml` lacks the key. It is added on the next start or reload, unless you deleted it on purpose. Set a message to `''` to silence it. |
