# Shop stalls

`stalls.yml` turns WorldGuard regions into rentable shop stalls (`/stall`). Each stall region denies build, interact
and chest access to non-members. Renting a stall makes the renter its only member for the paid time, so they can place
chest shops inside.

- `/stall list`: free stalls and prices.
- `/stall rent [stall]`: stand inside a free stall, or name it. You pay one period (default 7 days) up front.
- `/stall extend`: pay another period, up to `max-prepaid-periods` ahead.
- `/stall leave`: give it up (no refund).
- `/stall claim`: get back items from stall containers after a rental ends.

When a rental ends (or the renter leaves), the region membership is removed. The containers inside are emptied, their
items are kept for the former renter (`/stall claim`), and the container blocks are removed, so the next renter starts
clean. Other blocks the renter placed stay.

On start, region membership is re-synced with the rentals. A group's `permission` limits who can rent it
(FadedRun: `fadedrun.stalls.highroller` for the high-roller stalls). Stalls need WorldGuard.

Storage: migration 5 (`stalls`, `stall_returns`).
