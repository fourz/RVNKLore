# Settlements

**Since RVNKLore 1.0.162** (needs RVNKCore 1.5.174+ and GriefPrevention). Issue #2722, epic #2717.
Map pin, icons and points of interest: **RVNKLore 1.0.171, needs RVNKCore 1.5.176+** (#2878). RVNKLore
1.0.171 turns settlements off on an older RVNKCore, so update RVNKCore first.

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
| `/settlement pin` | Founder: put the map pin where you stand. Only inside the settlement's own claims |
| `/settlement pin reset [name]` | Founder: the pin goes back to automatic (the centre of the largest claim). The icon stays |
| `/settlement pin icon <icon> [name]` | Founder: the pin's icon, one of the 12 below (tab completes) |
| `/settlement poi add <name> [icon]` | Founder: a named point of interest where you stand, inside the claims. Makes a pending LANDMARK lore page |
| `/settlement poi remove <name> [settlement]` | Founder: remove it. A still-pending lore page is archived; an approved one stays in the lore |
| `/settlement poi list [settlement]` | The points of interest, their icons and lore page state (anyone) |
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

**Map pin and points of interest (#2878):**

- **Icons:** `house` (default), `bighouse`, `tower`, `church`, `temple`, `anchor`, `lighthouse`,
  `beer` (tavern), `bank`, `factory`, `minecart` (station), `portal`.
- **Who:** the founder. Staff do the same for any settlement with `/settlement admin pin` and
  `/settlement admin poi`. Members and stewards cannot.
- **Where:** the spot must be inside one of the settlement's own claims, refused anywhere else.
- **How many points of interest:** estate 0, village 0, town 1, city 2. A faction (set by staff)
  counts by its members with the same thresholds: below `town-from` 0, from `town-from` 1, from
  `city-from` 2 (defaults 5 and 10). When a settlement shrinks, the points it already has stay;
  it cannot add more until it is under its limit.
- **Names:** 3-32 letters, digits, spaces or hyphens (spaces typed as `_`), unique within the
  settlement (any case). Another settlement may use the same name.
- **Lore:** each point of interest makes a pending **LANDMARK** lore entry at its spot, tagged with
  `settlement_id`, `settlement_server` and `settlement_poi_id`. Its name is the point's name, or
  "Name (Settlement)" when a lore entry already has that name. Once staff approve it
  (`/lore approve <id>`), a player who comes near the spot discovers it (counts for badges).
  Entering the claim alone does not discover it.
- **When land leaves:** when a claim leaves the settlement (removed, its owner leaves, deleted or
  transferred in GriefPrevention), or a claim is resized so a spot is no longer on it, a pin on it
  goes back to automatic and a point of interest on it is removed, its pending lore page archived.
  The founder is told. Dissolving a settlement archives the pending pages of all its points.
- `/settlement info` shows whether the pin is automatic or placed, its icon, and the points of
  interest by name.

**Privacy:** players see settlement names, members and claim owners. Trust lists stay with the
owner and staff.

## Map layer

Where Dynmap runs (Dev and production; Event has no map), the map has a **Settlements** layer
(marker set `rvnklore_settlements`, #2723):

- Each member claim is a rectangle. All claims of one settlement have the same colour, made from
  the settlement id, so the colour does not change between redraws.
- One label marker per settlement: "Name (Kind, N members)", with the settlement's icon. It stands
  at the founder's pin, or at the centre of the largest claim when there is none (or the pin's
  claim is not drawn).
- Each point of interest is its own marker, with its name and icon. Its popup names it, its
  settlement and kind, and its lore page once approved. Its LANDMARK entry gets no marker in the
  lore layers, so no popup shows its coordinates.
- The popup shows the name, the kind and the member count. When staff have approved the
  settlement's CITY lore page, the popup also names that page. It shows no trust lists, no member
  names and no player positions.
- A claim is not drawn when GriefPrevention no longer has it, or its world is not loaded on this
  server or has no Dynmap map. A settlement with no claim left to draw has no markers.
- The layer redraws a few seconds after any settlement change, and every `map-refresh-minutes`.
  A lore approval or a world that loads later shows up on the next timed redraw.

Marker ids: `rvnklore_settlement_<id>` (label), `rvnklore_settlement_<id>_claim_<claimId>` (area) and
`rvnklore_settlement_<id>_poi_<poiId>` (point of interest).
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
| `/settlement admin pin <name> [reset \| icon <icon>]` | The pin of any settlement: where you stand (inside its claims), back to automatic, or its icon |
| `/settlement admin poi <name> add <poi> [icon] \| remove <poi> \| list` | Points of interest of any settlement; the limit by kind still applies (lock the kind to raise it) |

Console can run `info`, `list`, every `admin` subcommand that takes a claim id, and
`admin pin <name> reset|icon`, `admin poi <name> remove|list`. Putting a pin or a point of
interest needs a player standing at the spot.

### The reconcile (land check)

| Case | What happens |
|---|---|
| A claim was deleted | It leaves the settlement |
| A claim was resized | It keeps its id and stays; a pin or point of interest no longer on it is released (pin to automatic, point removed) |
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
`rvnk_settlement_invites`, `rvnk_estate_stewards`, `rvnk_settlement_pois`), per server. Read-only REST from RVNKCore:
`GET /v1/settlements`, `GET /v1/settlements?player=<uuid>`, `GET /v1/settlements/<id or name>`.

Since RVNKCore 1.5.176 every settlement in these answers carries `pin` and `pois` (#2878):

```json
"pin": {"automatic": false, "world": "world", "x": 105, "z": -7, "icon": "tower", "iconAutomatic": false},
"pois": [{"id": 7, "name": "Old Mill", "icon": "factory", "world": "world", "x": 110, "z": 3,
          "loreEntryId": "<uuid>", "createdAt": 1766900000000}]
```

With `automatic: true`, `world/x/z` is where the map last drew the automatic pin (left out until
the map has drawn it). Null fields are left out. The website uses the spot to open the map; it
prints no coordinates.
