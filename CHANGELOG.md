# Changelog

All notable changes to FadedTerritories. Versions follow [Semantic Versioning](https://semver.org).

## [0.1.0-SNAPSHOT] - 2026-11-24

### Added (Season 5)
- NPC Warden patrol zones: FadedLab patrols leave players alone in duels, the mob arena, event worlds, near a running
  boss raid and in territories during a Turf War, and never spawn in faction land or safe zones. An informant tip sends
  a patrol when no Warden is on duty.
- Event worlds, mob arena and parkour (docs/EVENTS.md): Abandoned City opens every weekend as a PvP loot zone with
  supply crates, roaming mutants and double family kill points (`/abandoned`); the PvP Map opens for tournaments
  (`/eventworld`); a wave-based mob arena on the four Season 3 arenas (`/ma`) paying per wave and frontier
  ingredients at milestones; parkour courses with best times and daily rewards (`/pk`); ten Season 4 duel arenas.
- Informants, duels, reports and the weekly boss raid (docs/STREETS.md, docs/SEASON.md): `/tip <player>` at an
  informant spot pays to give a rival Heat and tell Wardens on duty where they are; `/duel <player>` ranked 1v1s in your
  own gear with nothing lost, an Elo ladder (`/duel top`) and season rewards; `/report` and `/appeal` tickets with a
  staff queue (`/reports`); a Sunday boss raid (`bossraid.yml`, `/bossraid`) with rewards by faction damage. Migration 11.
- New players and integrity (docs/STREETS.md): first-join commands, referrals (`/refer`), alt watch (`/alts`, salted
  address hashes; no bounties, daily rewards or referrals between linked accounts) and the daily money report
  (`/moneyreport`). Migration 9.
- Heat round 2: Most Wanted city bounty, `ARRESTS` and `HEAT_ESCAPES` contracts, a `safehouse` faction booster.
- Faction Alembic (`/alembic`, alembic.yml, docs/SEASON.md): a lab upgrade bought with Alembic Fittings from the turf.
- FadedLab Heat (streets.yml `heat`, docs/STREETS.md): vault raids add Heat to the crew in the vault, and your own
  faction land is a Heat safehouse.
- Season systems (docs/SEASON.md): Turf Wars (`/turfwar`, scheduled capture windows with top-3 rewards and a
  capture multiplier for Street Rep and Family Wars), weekly contracts (`/contracts`), lifetime milestones
  (`/milestones`), faction boosters (`/fboost`) and the market board (`/market`, featured stalls and the cheapest
  QuickShop listings). Storage migration 8.
- Street Rep (`reputation` in streets.yml, `/rep`): personal reputation from sales, station jobs, captures, defences,
  vault raids and kills, lost to seizures and deaths, fading weekly. Tiers pay one-time rewards and raise dealer
  prices (capped at the dealer's buy price). Placeholders `%fadedrun_streetrep%` (+ `_raw`, `_tier`, `_next`,
  `_bonus`). Storage migration 7.
- Raid alerts (`raid-alerts` in streets.yml): online members hear when an explosion breaks blocks in their claim.
- Hidden stashes (`stashes.yml`, `/stashes`), season founders (`/founders`), Family Wars season end
  (`/family season end confirm`: rewards, hall of fame, monument) and net worth placeholders. Storage migration 6.
- Claim-only flight (`claim-flight` in streets.yml): flight works only in your own faction's land. See docs/STREETS.md.
- Season Fund (`fund.yml`, `/fund`): a community money goal that runs commands when it fills. See docs/FUND.md.
- Family Wars (`families.yml`, `/family`): four story families score points from sales, station jobs, captures,
  defenses, vault raids and rival kills; weekly winner and runner-up rewards. See docs/FAMILIES.md.
- Shop stall rentals (`stalls.yml`, `/stall`) on WorldGuard regions. See docs/STALLS.md.
- Placeholders for families, family/bounty top lists, bounty and login streak.
- Storage migrations 4 and 5.

First development build.

### Added (2026-12-02)
- Lab warrants (`/warrant`, `warrants` in streets.yml): Wardens on duty open a warrant on a faction with enough Heat stars
  online and confiscate the jobs in its lab stations for a reward; the faction is warned.
- Transfer fee (`transfer-fee` in streets.yml): large `/pay` transfers cost a percentage on top, refunded if the payment
  fails. Bypass `fadedrun.transferfee.bypass`.
- Season recap (`/recap`, `/recap last`, `recap` in streets.yml) with server ranks, faction rank and a Hall of Fame
  hologram built at season end. Database migration 10.

### Added (2026-11-29)
- Bounties (`/bounty`) paid on valid kills, with a tax and outlaw announcements, and a daily login streak. Both
  configured in `streets.yml`; database migration 3 adds their tables. See docs/STREETS.md.

### Added (2026-11-28)
- `rewards.commands` run console commands for each online member of the capturing faction (`%player%`, `%faction%`,
  `%territory%`, `%random_MIN_MAX%`). Useful for timed clashes that hand out crate keys.
- `type: VAULT` territories for raids: they may sit inside a district, and with `rewards.escape-seconds` only crew members who
  survive and leave the vault region in time are rewarded.
- When FadedCore is enabled, FadedTerritories registers FadedCore's `FactionProvider` service. Loot Keys can then
  skip same-faction and allied kills. FadedCore is not a compile-time dependency: its interface is loaded from its own
  class loader and implemented with a proxy. Lookup failures answer `UNKNOWN`, which FadedCore treats as deny. The
  startup line says whether the provider was registered.

### Fixed (QA pass, 2026-11-27)
- The last income period of an ownership was usually lost: ownership expired (or changed hands) up to 30 seconds before the
  income check saw that period. Periods that finished before an ownership ended are now settled when it ends.
- `recipient: ONLINE_MEMBERS` lost the payout when no member was online; it now pays the leader instead.
- Players hovering at a zone edge could make start/fail and contested messages repeat every second. They now repeat at most
  once per `announcements.repeat-cooldown-seconds` (default 30) per territory. The contested sound plays only inside that territory.
- After a restart, a capture in progress drained or failed before its players could reconnect. It is now held for
  `territories.capture.restart-grace-seconds` (default 120). Only captures that were running at shutdown get the grace.
- Progression wrote one database row per harvest, sale and job. Writes are now merged per faction and flushed every
  5 seconds and on shutdown, with failed writes retried.
- A capture duration equal to or longer than the ownership duration is rejected at load.
- HikariCP's routine startup and shutdown messages are hidden; the console shows only the plugin's own "Database ready" line.
  Pool warnings and errors still show.

### Added (FadedLab hooks)
- CROP_GROWTH and PROCESSING_SPEED territory bonuses now apply through FadedLab's new `ModifierProvider` service.
- Explosion drop modes use FadedLab's new `PlantDestroyEvent`.
- Faction sale statistics and sale-milestone XP from `ShopTransactionCompleteEvent` (paid sales only); processing statistics and
  milestone XP from `StationProcessCompleteEvent`. New placeholders `%fadedrun_faction_sales%`, `%fadedrun_faction_processed%`.
- Database migration 2 adds `items_sold`, `sales_value`, `jobs_processed`.
- These features switch off automatically, with a startup warning, on FadedLab 1.0.0.

### Added
- Territory capture system: four districts (Docks, Industrial, Greenhouse, Downtown), a six-state capture machine with documented legal transitions, contested PAUSE/DECAY, abandonment decay, challenges and defences, ownership expiry, cooldowns, per-faction limits, capture schedules, AFK/spectator/creative/vanish exclusion, and lag-capped progress.
- FactionsUUID 4.6.0 adapter (`dev.kitteh.factions`): membership, ranks, land ownership, relations, raid states (grace, shield, peaceful, raidable), build/break/container access, claim blocking inside territories, and disband handling with a missed-disband safety net.
- Bonus framework with HIGHEST, ADDITIVE and CAPPED_MULTIPLICATIVE stacking and a hard cap; FadedLab dealer sale bonus with a per-transaction cap and a buy-back ceiling.
- Downtown income and capture money rewards on an idempotent, claim-first payout ledger with restart recovery (PENDING → UNKNOWN, never retried) and full auditing.
- Raid coordination: explosion filtering that never adds destruction, arena protection against players, fluids, pistons, fire, entities, dispensers, structure growth and hanging entities, and per-territory PvP denial.
- FadedLab integration: full-footprint planting checks, growth freezing at claim borders, harvest/fertilizer/station access, explosion drop modes, and production statistics.
- Loot Key faction policy (`LootKeyFactionPolicy`) for FadedCore, registered as a Bukkit service; fail-closed `UNAVAILABLE` outcome.
- Faction progression: XP, reputation, levels unlocking territory slots, capture/defence/raid-victory/harvest/control-time statistics, validated raid victories with a per-pair cooldown, and leaderboards.
- `/fadedrun` command tree with permissions, validation, tab completion and audit logging.
- BossBars, ActionBars, MiniMessage announcements, sounds and particles; PlaceholderAPI expansion `fadedrun`.
- Built-in stand-ins for FadedCore's Files and Databases APIs: atomic YAML files with default merging and backups; HikariCP SQLite/MySQL/MariaDB storage with a bounded executor and versioned migrations.
- Public `FadedTerritoriesApi` service.
- Maven build, GitHub Actions CI, and 136 automated tests.

### Known limitations
- FadedCore is not released; the plugin runs on its own config and storage stand-ins.
- Growth/processing bonuses and sale/processing statistics need the patched FadedLab (not yet released as a new FadedLab version).
- Not yet run on a live Paper 26.3 server (see `docs/TESTING.md`).
