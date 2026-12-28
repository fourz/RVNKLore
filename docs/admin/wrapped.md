# Ravenkraft Wrapped

An end-of-year stats book for each player (Ravenkaft-Dev#2871). RVNKLore takes one snapshot of
the numbers at the cutoff. Each player who played 1 hour or more gets a written book
**Ravenkraft Wrapped** by **Ravenkraft Archive** at their first join from `give-from`.

Production only. On every other server keep `enabled: false`; Dev turns it on for tests.

## Timeline (production, America/Chicago)

| When | What happens |
|------|--------------|
| `since` 2026-12-20 00:00 | The new world opened. Lore finds, badges, stamps and trades count from here. |
| `cutoff` 2026-12-31 23:59 | The snapshot runs once (checked every 20 s). Online players are read live. |
| `give-from` 2027-01-01 00:00 | At each player's first join from here, the book is given once. |
| `copies-until` 2027-01-31 23:59 | `/lore wrapped` gives a copy until here. |

A restart after the cutoff does not run the snapshot again: the snapshot row in the database
says it is taken. If the server was down at the cutoff, the snapshot runs at the first check
after the start.

## Config

Existing servers keep their `config.yml`, so every key has a code default (the values below).
Add only the keys that change. Quote the times. `/lore reload` applies a change.

```yaml
wrapped:
  enabled: false                    # true on production only
  zone: "America/Chicago"
  since: "2026-12-20T00:00"
  cutoff: "2026-12-31T23:59"
  give-from: "2027-01-01T00:00"
  copies-until: "2027-01-31T23:59"
  min-play-hours: 1
  stats-dir: ""                     # empty = <main level>/players/stats
```

- Times are ISO local date-times read in `zone`. A full ISO time with an offset
  (`2027-01-01T05:59:00Z`) works too. A bad value logs a warning and uses the default.
- **The season is the cutoff.** A new cutoff starts a new season: a new snapshot runs at it and
  books are given from its rows. This is how a Dev test runs again.

## Commands

| Command | Who | What |
|---------|-----|------|
| `/lore wrapped` | players (`rvnklore.wrapped`, default true) | A copy of your book, from `give-from` to `copies-until`. Hidden from help and tab complete outside that window. |
| `/lore wrapped status` | staff (`rvnklore.admin`) | Config times, the season, the stats folder, and the snapshot state. |
| `/lore wrapped snapshot [force]` | staff | Take the snapshot now instead of at the cutoff. `force` takes it again; books already given stay given. Needs `enabled: true`. |
| `/lore wrapped preview <player>` | staff | Print the book pages. From the snapshot when it is taken, else a dry run (nothing saved). |
| `/lore wrapped give <player>` | staff | Give a copy to an online player, at any time. |
| `/lore wrapped reset <player\|all>` | staff | Clear "given", so the join book is given again at the next join. |

All staff commands run from the console (without the `/`).

## Where each number comes from

| Line | Source |
|------|--------|
| play time, mined, placed, top block, favourite tool, mobs, deaths, top killer, distances, fish | Vanilla stats: `<level>/players/stats/<uuid>.json` (offline players), the Bukkit API (online players). Placed = `minecraft:used` over block items. Foot = walk + sprint + crouch; rail = minecart; wing = elytra; the total adds every `*_one_cm` stat except falling. |
| votes in December, best vote streak | RVNKCore `IVoteService.getStats`: `monthTotal`, `bestDayStreak` |
| lore found | `rvnklore_lore_discovery` (this server), distinct entries since `since` |
| badges | `rvnklore_player_achievement` (cluster pool), completed since `since` |
| charter stamps | `rvnk_charter_stamp` (RVNKCore database), not revoked, not a title, since `since` |
| trades | `barter_trade_records` (RVNKCore database), completed, as buyer or seller, since `since` |
| settlement | RVNKCore `ISettlementStore.listForPlayer`, a non-estate one first |
| top percent, server totals | Over the qualifying players only. No names. |

A missing service or table leaves only that line out (one warning in the log). A line with a
zero value is left out. Vanilla stats count mob killers only, so "Most often by" names a mob
(or "another player"), never a cause such as a fall.

## Storage

One table in RVNKLore's per-server database (not cluster-shared):

```sql
CREATE TABLE IF NOT EXISTS rvnklore_wrapped_snapshot (
  season VARCHAR(32) NOT NULL,
  player_uuid VARCHAR(36) NOT NULL,      -- 'server' = the server-totals row
  stats_json TEXT NOT NULL,
  taken_at BIGINT NOT NULL,
  given_at BIGINT NOT NULL DEFAULT 0,    -- 0 = join book not given yet
  PRIMARY KEY (season, player_uuid))
```

## Test on Dev

1. Deploy the jar (stop, upload, start). `version RVNKLore` shows the new version.
2. In Dev's `plugins/RVNKLore/config.yml`, add a cutoff a few minutes ahead (Chicago time) and a
   give-from a few minutes after it:
   ```yaml
   wrapped:
     enabled: true
     cutoff: "2026-12-28T14:05"
     give-from: "2026-12-28T14:08"
     copies-until: "2026-12-31T23:59"
     min-play-hours: 0        # only if the test player has under 1 hour on Dev
   ```
3. `lore reload`, then `lore wrapped status`: cutoff "(ahead)", the season, the stats folder.
4. Optional, before the cutoff: `lore wrapped preview wizardofire` prints a dry run.
5. After the cutoff (up to 20 s later) the log shows
   `Wrapped snapshot saved (season 2026-12-28T14:05): N of M players qualify`.
   `lore wrapped snapshot` runs it at once instead.
6. After give-from, the player joins (or rejoins): about 3 s later the book arrives with
   "The Ravenkraft Archive left you a book". A full inventory drops it at the feet.
7. Read the pages back: `lore wrapped preview wizardofire` (the stored snapshot), or
   `data get entity wizardofire Inventory` and find the `minecraft:written_book` with title
   `Ravenkraft Wrapped`.
8. Rejoin: no second book. `lore wrapped status` shows 1 book given. `lore wrapped reset wizardofire`
   to give it again.
9. Restart Dev: `lore wrapped status` shows the same "taken" time (no second snapshot).
10. As the player, `/lore wrapped` gives a copy.

Set `enabled: false` (or remove the section) on Dev after the test.


**Players online when `give-from` passes** get their book then (the timer checks every 20 s), not at their next join (Derek, 2026-12-27). The table still allows one book per player.
