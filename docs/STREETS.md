# Streets: bounties and daily streaks

Configured in `streets.yml` (created with defaults on first start, reloaded with `/fadedrun admin reload`).

## Bounties
- `/bounty set <player> <amount>` puts money on a player's head. `bounties.tax` (default 10%) is taken off the top as a
  money sink; the rest is added to the target's total. `bounties.minimum` is the smallest bounty.
- The next **valid** kill pays the whole bounty to the killer. Validity uses the Loot Key faction policy: same-faction
  and allied kills (and anything the policy denies) never cash a bounty.
- Crossing `bounties.outlaw-threshold` announces the player as an outlaw.
- `/bounty list` shows the ten biggest bounties, `/bounty check <player>` one player. Bounties persist in the database.

## Daily login streak
- The first join of each server day runs that streak day's `daily.rewards` commands (`%player%`).
- Joining on consecutive days raises the streak; missing a day restarts at day 1. After the last day the rewards wrap.
- No randomness, so it is not a gambling mechanic.

## Claim-only flight

With `claim-flight.enabled: true` in `streets.yml`, survival players can only fly in land owned by their own faction.
It works with any flight plugin. FadedRun uses TempFly fly time, because TempFly's own FactionsUUID hook doesn't
support FactionsUUID 4.7.2.

- Leaving your land switches flight off. You take no fall damage from that drop.
- Turning flight on outside your land is refused.
- `allow-allies: true` also allows allied factions' land.
- `worlds` limits the lock to some worlds (empty means every world).
- Creative and spectator players, and anyone with `fadedrun.fly.bypass` (staff), are never affected.

## Hidden stashes (stashes.yml, /stashes)

`stashes.yml` lists fixed points (`id: {area, world, x, y, z}`).

- **Finding:** walking within `radius` of a stash finds it, once per player. Players within `hint-radius` who haven't found it see a faint sparkle.
- **Rewards:**
  - Every find runs `rewards.per-find`.
  - Every `milestone-every` finds runs `rewards.milestone`.
  - Finding all of them runs `rewards.complete`.
- **Command:** `/stashes` shows progress per area.
- **Placeholders:** `%fadedrun_stashes_found%` and `%fadedrun_stashes_total%`.
- **Storage:** migration 6 (`stash_finds`).

## Season founders (streets.yml founders, /founders)

- `/founders start` (`fadedrun.founders.admin`) opens a `window-days` window. Run it at launch.
- Everyone who joins during the window gets the `grant` console commands once. Players with `fadedrun.founder` are skipped.
- `/founders status` shows the window; `/founders stop` closes it.
- The start time is stored, so restarts keep the window.

## Street Rep (streets.yml reputation, /rep)

A personal reputation for the street game, separate from faction reputation.

- **Gains:** dealer sales (per $1,000), collected station jobs, territory captures, defences and vault raids (every
  online member of the faction), and PvP kills in `kill-worlds`. Killing the same player again within
  `same-victim-seconds` earns nothing.
- **Losses:** police seizures and deaths.
- **Decay:** rep fades by `weekly-decay` each week (weeks start on Monday). Offline weeks are applied when the player
  next joins.
- **Tiers:** each tier's `commands` run once, the first time a player reaches it (stored as `best_tier`, so dropping
  and climbing back doesn't pay twice). `sell-bonus` raises dealer prices, never above the dealer's own buy price.
  Tiers with `broadcast: true` announce the player.
- **Placeholders:** `%fadedrun_streetrep%`, `_raw` (for leaderboards), `_tier`, `_next` (rep to the next
  tier), `_bonus` (sell bonus %).
- Only online players gain or lose rep. Data is in the `street_rep` table (migration 7).

## Raid alerts (streets.yml raid-alerts)

When an explosion actually breaks blocks in a faction claim (after every protection plugin has had its say), the
faction's online members get a chat alert with the location and a bell sound. Alerts are limited to one per
faction every `cooldown-seconds`.

## Heat (streets.yml heat)

Needs a FadedLab with Heat. When a vault is cracked, members of the capturing faction standing in its region gain
`vault-raid` Heat (30); `capture` adds Heat for ordinary captures (0 = off). With `own-land-safehouse`, a player's own
faction land is a safehouse where Heat cools off faster (FadedLab `heat.decay.safehouse-multiplier`).

### More Heat (streets.yml heat)

- `most-wanted-bounty`: reaching `stars` (5) puts a `amount` ($25,000) city bounty on the player, at most once per
  `cooldown` (12h). It is not taxed and nobody pays for it.
- `escape-min-stars` (3): cooling all the way off from a chase of at least this many stars, without an arrest, counts
  for `HEAT_ESCAPES` contracts.
- A faction `safehouse` booster (boosts.yml) makes Heat cool faster on the faction's land.

## First join (streets.yml first-join)

Console `commands` run `delay-seconds` after a player's very first join (FadedRun opens the starter guide). New-player
PvP protection is PvPManager's newbie protection; the first-hour reward is the `first_hour` milestone.

## Referrals (streets.yml referrals, /refer)

`/refer <player>` during your first `max-hours-to-refer` hours names who invited you. When you have played
`hours-needed` hours, `new-player-commands` run for you and `referrer-commands` for them (on their next join if
offline). Accounts that share a connection can't refer each other. `/refer stats` (or `/referrals`) shows your count.

## Alt watch (streets.yml alt-watch, /alts)

Remembers which accounts connect from the same address, as a salted SHA-256 hash (the address is never stored; the salt
is `plugins/FadedTerritories/altwatch.salt`). Staff with `fadedrun.altwatch` are told when someone joins from a
connection another account used in the last `days` days, flagged red when they share a faction; `/alts <player>` lists
linked accounts. Bounties aren't paid between linked accounts on one connection, only one account per connection gets
the daily streak reward each day, and linked accounts can't refer each other.

## Money report (/moneyreport)

Once a day the plugin adds up every known player's balance and stores a snapshot (total, accounts holding money, share
held by the richest 10). `/moneyreport` (`fadedrun.moneyreport`) shows the last 8 days with day-on-day change;
`/moneyreport now` retakes today's snapshot. Each Monday the weekly change is written to the console.

## Informants

`/tip <player>` (aliases `/informant`, `/snitch`) works within `informants.range` blocks of an informant spot. The
tipper pays (the target's best `rank-costs` group, otherwise `base-cost`), the target gains `heat` Heat and is told
someone talked, and every Warden on duty gets the target's position rounded to `location-accuracy` blocks. Refused for
yourself, your own faction, linked accounts (alt watch), Wardens on duty and players with `fadedlab.heat.exempt`. Each
tipper and each target has a cooldown. Admins (`fadedrun.informants.admin`) place spots with `/tip setspot` and remove
the nearest with `/tip removespot`; they are kept in `informants.yml`.

## Duels

`/duel <player>` sends a request; `/duel accept|deny`, `/duel leave` (forfeit), `/duel top`, `/duel stats [player]`.
Both players are taken to a free arena (`/duel arena set <name> a|b`, `/duel arena list`, `fadedrun.duel.admin`; kept
in `duel-arenas.yml`) and fight in their own gear. A lethal hit ends the duel instead of killing, so nothing drops and no
bounty, Loot Key or Heat is involved; players go back where they were. Outsiders can't hit duelists, commands other than
`allowed-commands` are blocked (`fadedrun.duel.bypass`), and a duel that runs past `max-minutes` is a draw. Ranked
duels change Elo (`start-rating`, `k-factor`); the same pair within `pair-cooldown`, or linked accounts, fight unranked.
Jailed, wanted or on-duty players can't duel. At season end `season-rewards` go to the top places and ratings reset.

## Reports and appeals

`/report <player> <reason>` and `/appeal <message>` open a ticket (cooldown, `max-open-per-player`,
`min-reason-length`). Staff with `fadedrun.reports` are told at once and on join; `/reports` (alias `/tickets`) lists
the queue, `/reports info|claim|tp <id>` and `/reports close <id> [note]`. The player hears the outcome, and the note,
next time they are online. Bans can't be appealed in game; `/appeal` is for mutes, jail and warnings.
