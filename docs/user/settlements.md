# Settlements

**Since RVNKLore 1.0.162** (needs RVNKCore 1.5.174+ and GriefPrevention). Issue #2722, epic #2717.

A settlement is the land claims of one or more players under one name. Each claim joins only
when **its owner confirms it**. Settlements are per server: claims on Event and on production are
different claims.

## For players

| Command | What it does |
|---|---|
| `/settlement create <name>` | Found a settlement from the claim you stand in (it must be yours, not a subdivision). One owner alone makes an **estate**. |
| `/settlement info [name]` | The settlement you stand in, or one by name: kind, founder, members, claims, lore page |
| `/settlement list` | Every settlement on this server |
| `/settlement invites` | Your open invites (and those of owners you steward) |
| `/settlement invite <name>` | Founder: invite the claim you stand in; its owner gets the invite |
| `/settlement invite <name> owner <player>` | Founder: invite a player, who chooses which of their claims to bring |
| `/settlement accept <name>` | Bring the claim you stand in (yours, or one you steward) |
| `/settlement decline <name>` | Say no to an invite |
| `/settlement remove <name>` | Take the claim you stand in out |
| `/settlement leave <name>` | Take all your claims out and leave |
| `/settlement successor <player> [name]` | Founder: hand the settlement to another member |
| `/estate steward add\|remove\|list [player]` | A steward can accept settlement invites and add or remove **your** claims for you |

Type spaces in names as underscores: `/settlement info Willis_Landing`. A name is 3-32 letters,
digits, spaces or hyphens, and is unique on the server.

**Kind** follows the number of members: estate (1), village (2-4), town (5-9), city (10+). Staff
can set a kind, including **faction**, which only staff can set.

**Founder:** if the founder leaves, the member who joined first takes over. A settlement whose
last claim leaves is dissolved.

**Lore page:** founding makes a pending CITY lore entry with the settlement's name. When staff
approve it, players who walk into any of the settlement's claims find it (a discovery, which
counts for badges). On a server in quiet mode the find is recorded without a popup.

**Enter notice:** where the server turns it on (`settlements.enter-notice`; on for Event and production since 2026-12-27), the action bar shows
"Entering <name>" once per visit. Turn it off for yourself with the `settlement_enter`
notification preference (`/pref`).

**Leave notice:** where the server turns it on (`settlements.exit-notice`, off by default), the action
bar shows "Leaving <name>" when you walk out of a settlement into land that is in no settlement. Going
straight into another settlement shows only "Entering" the new one. The same `settlement_enter`
preference turns both notices off for you.

**Privacy:** players see settlement names, members and claim owners. Trust lists stay with the
owner and staff.

## Map layer

Where Dynmap runs (Dev and production; Event has no map), the map has a **Settlements** layer
(marker set `rvnklore_settlements`, #2723):

- Each member claim is a rectangle. All claims of one settlement have the same colour, made from
  the settlement id, so the colour does not change between redraws.
- One label marker per settlement, at the centre of its largest claim: "Name (Kind, N members)".
- The popup shows the name, the kind and the member count. When staff have approved the
  settlement's CITY lore page, the popup also names that page. It shows no trust lists, no member
  names and no player positions.
- A claim is not drawn when GriefPrevention no longer has it, or its world is not loaded on this
  server or has no Dynmap map. A settlement with no claim left to draw has no markers.
- The layer redraws a few seconds after any settlement change, and every `map-refresh-minutes`.
  A lore approval or a world that loads later shows up on the next timed redraw.

Marker ids: `rvnklore_settlement_<id>` (label) and `rvnklore_settlement_<id>_claim_<claimId>` (area).
Console check: `dmarker list set:rvnklore_settlements` and `dmarker listareas set:rvnklore_settlements`.

## For staff (`rvnklore.settlement.admin`)

| Command | What it does |
|---|---|
| `/settlement admin rename <name> <new name>` | Rename (the lore page follows) |
| `/settlement admin dissolve <name>` | Dissolve; the lore page stays, with no claims |
| `/settlement admin kind <name> <estate\|village\|town\|city\|faction\|auto>` | Set and lock the kind; `auto` unlocks it |
| `/settlement admin founder <name> <player>` | Make a member the founder |
| `/settlement admin add <name> [claimId]` | Admin claims join at once. A player's claim gets an **invite**: the owner still confirms |
| `/settlement admin remove [claimId]` | Take a claim out (the one you stand in, or by id) |
| `/settlement admin radius <name> <blocks> [owner <player>] [confirm]` | Claims within the radius of you that are in no settlement, optionally of one owner. Without `confirm` it lists them (preview); with `confirm`, it adds them as `admin add` does |
| `/settlement admin reconcile` | Run the land check now (it also runs every `reconcile-minutes`) |

Console can run `info`, `list` and every `admin` subcommand that takes a claim id.

### The reconcile (land check)

| Case | What happens |
|---|---|
| A claim was deleted | It leaves the settlement |
| A claim was resized | It keeps its id and stays |
| A claim was transferred | It leaves; the new owner gets an invite for it |
| A founder was banned | The member who joined first and is not banned becomes founder; the banned player's claims stay until staff or GriefPrevention remove them |
| A member owns no claim there any more | They leave (the founder stays) |
| No claims left | The settlement is dissolved |

### Config (`settlements:` in config.yml)

Every key has the same default in code, so a server without the section works.

```yaml
settlements:
  enter-notice: false     # code default; Event and production both set it to true (Derek, 2026-12-27)
  exit-notice: false      # "Leaving <name>" (#2862)
  kind: {village-from: 2, town-from: 5, city-from: 10}
  invite-days: 7
  reconcile-minutes: 30
  map-layer: true         # the Dynmap "Settlements" layer (#2723); false removes it
  map-refresh-minutes: 10 # redraw timer, read at enable; changes also redraw at once
```

### Retired

`/lore registerfaction` and `/lore faction ...` are retired: they now point here. There were no
faction entries on any server (checked 2026-12-27).

### Data and REST

The tables are RVNKCore's (`rvnk_settlements`, `rvnk_settlement_members`, `rvnk_settlement_claims`,
`rvnk_settlement_invites`, `rvnk_estate_stewards`), per server. Read-only REST from RVNKCore:
`GET /v1/settlements`, `GET /v1/settlements?player=<uuid>`, `GET /v1/settlements/<id or name>`.
