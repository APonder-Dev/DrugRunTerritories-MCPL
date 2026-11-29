# Streets: bounties and daily streaks

Configured in `streets.yml` (created with defaults on first start, reloaded with `/drugrun admin reload`).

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
