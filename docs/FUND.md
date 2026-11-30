# Season Fund

`fund.yml` sets a server-wide goal.

- Players chip in with `/fund give <amount>` (at least `minimum`). That money is gone: it's a sink.
- Staff or menus add money with `/fund add <amount>` (`fadedrun.fund.admin`). FadedRun's legacy challenge fees go in this way.
- When the fund reaches `goal`, the `on-complete` console commands run, everyone is told, and the fund starts over (any extra money carries into the next round).
- The amount is stored in the `family_meta` table.

Placeholders: `%fadedrun_fund%`, `%fadedrun_fund_goal%`, `%fadedrun_fund_percent%`, `%fadedrun_fund_completions%`.
