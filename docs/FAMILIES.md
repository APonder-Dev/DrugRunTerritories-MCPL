# Family Wars

Every player joins one of the story families for the whole season (`families.yml`). Families score points; each week
(Monday to Sunday, server time) the top family's members are rewarded. The season standing is the sum of every week.

| Points from | Default |
|---|---|
| Dealer sales (DrugLab) | 1 per $1,000 |
| Collected station jobs | 0.5 each |
| Territory capture | 50, shared by the capturing faction's online members (each share goes to that member's own family) |
| Territory defense | 25, shared the same way |
| Vault raid | 100 instead of the capture points |
| Kill on a rival family member | 3. The faction kill policy must allow it, and the same victim counts once per 10 minutes |

- **Joining:** `/family join <id>`. A family can't be joined while it has `balance-margin` more members than the smallest one.
- **Switching:** allowed after `switch-cooldown-days`. Your own contribution starts over; points you already earned stay with the old family.
- **Weekly rewards:** members with at least `min-contribution` points that week get `winner-rewards` (1st) or `runner-up-rewards` (2nd).
  Offline players are paid on their next join.

Commands: `/family` (info and standings), `/family join <id>`, `/family top`. `/family settle` forces the weekly settlement
(`drugrun.family.admin`).

Placeholders (`%drugrun_...%`):
- Your family: `family`, `family_id`, `family_points`, `family_rank`, `family_contribution`.
- Standings: `familytop_<n>_name`, `familytop_<n>_points`.
- Streets: `bounty`, `bounty_raw`, `bountytop_<n>_name`, `bountytop_<n>_amount`, `streak`.

Storage: migration 4 (`family_members`, `family_points`, `family_meta`).
