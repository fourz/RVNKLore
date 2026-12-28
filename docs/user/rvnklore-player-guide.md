# RVNKLore Player Guide

**Audience**: Players
**Version**: 1.0.0
**Last Updated**: February 1, 2026

## Overview

RVNKLore is a comprehensive lore and history system that brings the stories, landmarks, characters, and events of your server to life. Discover hidden histories, collect unique items, and track your achievements as you explore the world.

## Getting Started

All lore commands begin with `/lore`. Type `/lore` to see available commands based on your permissions.

## Core Features

### 1. Discovering Lore Entries

Lore entries document the history and significance of places, people, items, and events in the world.

**View available lore:**
```
/lore list [type]
```

**Search for specific lore:**
```
/lore search <keyword>
```

**View a specific entry:**
```
/lore get <name>
```

**Lore Types:**
- `LANDMARK` - Notable locations in the world
- `CITY` - Settlements and cities
- `PLAYER` - Player character histories and achievements
- `FACTION` - Groups, factions, and organizations
- `ITEM` - Legendary or special items
- `HEAD` - Decorative head items with lore
- `EVENT` - Historical events
- `PATH` - Notable roads or pathways
- `QUEST` - Adventures and quests
- `ENCHANTMENT` - Special or legendary enchantments
- `SPECIAL_ENTITY` - Named or significant mobs

### 2. Browse GUI

The interactive GUI browser makes it easy to explore lore by category.

**Open the main browser:**
```
/lore browse
```

**Open a specific category:**
```
/lore browse <type>
```
Example: `/lore browse landmark` - View all landmarks

**Browse all entries:**
```
/lore browse all
```

**Features:**
- Click entries to view detailed information
- Paginated browsing for large collections
- Color-coded by lore type
- Filter by category

### 3. Collection System

A collection is a set of lore items. Get every item in the set and the collection is complete,
then claim its rewards.

**How pieces count:** an item counts as soon as you get it: when it is given to you (a reward,
a vote head, a book or item from staff), when you pick it up, or when you close an inventory with
it in your bag. You keep the piece after that, so you can store or trade the item. Items you
already had before collections were switched on count the next time you join.

**View all collections:**
```
/lore collection list
```

**View one collection:**
```
/lore collection view <collection_id>
```
Shows the name, description and every item in the set, with ✓ for the ones you have and ✖ for
the ones you still need.

**Check your progress:**
```
/lore collection progress
```
Shows each collection with how many pieces you have (for example `2/5 (40%)`), the ones you
finished, and the ones with rewards still waiting. A locked collection opens when you complete the
collection that unlocks it.

**Claim collection rewards:**
```
/lore collection claim <collection_id>
```
You must have every piece. Each reward is paid once. If a reward cannot be paid right now (for
example money while the economy is offline), claim again later: only the unpaid rewards are given.

**Rewards** can be items, a lore item, money (wizbucks), a title, an achievement, a permission,
or a new collection to unlock. A title shows with your achievements (badges).

When you complete a collection you get a "Collection Complete!" message (unless you turned
collection messages off with `/lore prefs`), and your first one earns the **Collector**
achievement.

### 4. Achievement System

Track your lore-related accomplishments and earn points.

**List all achievements:**
```
/lore achievement list [page]
```

**Check your progress:**
```
/lore achievement progress
```
Shows:
- Total achievement points earned
- Completed achievements
- In-progress achievements with completion percentages

**Achievement Types:**
- Lore discovery achievements
- Collection completion achievements
- Quest completion achievements
- Exploration achievements

### 5. Lore Books

Physical in-game books containing lore entries that you can read and share.

**List available books:**
```
/lore book list [page]
```

Books can be:
- Given to you by staff
- Found in the world
- Earned as quest rewards
- Claimed from collections

**Book Rarities:**
- Common
- Uncommon
- Rare
- Epic
- Legendary

## What Is Here? (`/lore here`)

Stand anywhere and type `/lore here` to see:
- the land claim you are standing in, its owner and its size (a subdivision shows its parent claim);
- the settlement that claim belongs to, if any;
- the lore tied to that claim;
- location lore nearby.

`/lore here near [radius]` lists the claims around you (default 64 blocks, at most 256). Trust lists
(who may build or open containers) are shown only to the claim's owner and to staff.

## Settlements

Group land claims under one name with `/settlement`; staff tools under `/settlement admin`. Full guide: [settlements.md](settlements.md).

## Adding Your Own Lore

You can contribute to the server's history by submitting lore entries (if permitted by server staff).

**Add a lore entry:**
```
/lore add <type> <name> <description>
```

Examples:
```
/lore add LANDMARK "Ancient Oak" This massive oak tree has stood since the founding of the server.
/lore add PLAYER "Sir Gallant" A brave knight who defended the realm from the darkness.
/lore add ITEM "Frost Edge" An ancient blade radiating cold energy.
```

**Note:** Depending on server settings, your submission may require staff approval before appearing in the lore database.

## Tips and Tricks

**Quick Discovery:**
- Use `/lore browse` for the fastest way to explore lore
- Press Tab while typing commands for auto-completion
- Use `/lore search` if you know part of a name

**Collection Hunting:**
- Check `/lore collection progress` regularly
- Look for seasonal collections during special events
- Some rare items require special permissions or event participation

**Achievement Progress:**
- Hidden achievements won't show until you unlock them
- Achievement points contribute to server rankings (if enabled)
- Some achievements have progress tracking (e.g., "Discover 10 landmarks")

**Lore Books:**
- Books can be placed in item frames for decoration
- Share interesting books with other players
- Some books contain hints for quests or hidden locations

## Permissions

Most players have access to these basic commands:
- `/lore list` - View available lore entries
- `/lore get` - View specific entries
- `/lore search` - Search for lore
- `/lore browse` - Open GUI browser
- `/lore collection` - View collections
- `/lore achievement` - View achievements

Additional permissions may be granted for:
- Adding new lore entries
- Auto-approving your own submissions
- Creating landmark signs

## Common Questions

**Q: Why can't I see some lore entries?**
A: Some entries may be hidden until discovered, require special permissions, or be pending approval.

**Q: How do I get items for collections?**
A: Collection items are lore items. They come from gameplay, events, quests, voting rewards, and sometimes staff gifts. A piece counts once you have had it in your inventory.

**Q: Can I edit my lore submission?**
A: Contact server staff to modify existing lore entries. Editing directly is not supported.

**Q: What do achievement points do?**
A: Achievement points track your lore engagement. Server staff may use them for rankings or rewards.

**Q: Are seasonal collections available year-round?**
A: No, seasonal collections have limited availability windows (e.g., Winter collection during December-January).

## Getting Help

- Use `/lore` to see all available commands
- Contact server staff for lore-related questions
- Check the wiki or server website for additional guides
- Report bugs or issues to administrators

## Quick Reference

| Command | Description |
|---------|-------------|
| `/lore` | Show all available commands |
| `/lore list [type]` | List lore entries |
| `/lore get <name>` | View specific entry |
| `/lore search <keyword>` | Search for lore |
| `/lore here [near [radius]]` | The claim, settlement and lore where you stand |
| `/lore browse [type]` | Open GUI browser |
| `/lore collection list` | View all collections |
| `/lore collection view <id>` | See the items in a collection and which you have |
| `/lore collection progress` | Your progress in every collection |
| `/lore collection claim <id>` | Claim a completed collection's rewards |
| `/lore achievement list` | List achievements |
| `/lore achievement progress` | Check your achievements |
| `/lore book list` | List available books |
| `/lore add <type> <name> <desc>` | Submit new lore entry |

---

**Related Documentation:**
- [Admin Guide](../admin/rvnklore-admin-guide.md) - For server administrators
- [README.md](../../README.md) - Full feature documentation
