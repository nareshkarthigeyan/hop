# Roadmap

Releases are cut automatically from merged pull requests: `fix:` makes a patch and `feat:` a minor version (see CONTRIBUTING.md). Version numbers aren't reserved for particular features, so the versions below are where work is expected to land, not promises.

| Version | Status | What |
|---|---|---|
| 0.1 | Shipped | Signed feeds, 2-hop replication, invites, posts, replies, likes, DMs, generated avatars and names |
| 0.2 | Shipped | Images and profile photos, folded replies, notification priority, group chats, voice and video calls, pubs anyone can run, in-app updates |
| 0.2.x | Shipped / in progress | Tag people with @, call permission prompts, call audio fixes |
| 0.3 | In review | Group calls, up to 4 people |
| 0.3.x | Planned | Moderation and safety, phases 1–2 (below) |
| 0.4 | Planned | Circles: public and private communities ([plan](V0.3-CIRCLES.md)) |
| Later | Planned | Moderation phases 3–4, circle moderation |

## Moderation and safety

Tracked in [#12](https://github.com/nareshkarthigeyan/hop/issues/12).

Hop has no central server that can delete content, and signed posts can't be removed from phones that already have them. So moderation aims to stop bad content and media from **spreading**, keep it out of view for people who didn't opt in, and give pub operators the tools they need. It doesn't aim to erase anything everywhere.

### Already in place (0.2)
- **2-hop visibility:** strangers can't reach you unless someone you follow follows them.
- **Invites:** new accounts are isolated until someone follows them.
- **Block:** a blocked feed isn't replicated, shown, relayed or allowed to call or message you.
- **Signatures:** no one can impersonate or edit another person's posts. DMs and groups are end-to-end encrypted.
- **Images:** they auto-download only from people you follow; friends-of-friends images load on tap.

### Phase 1: pubs
Pubs are where content is stored and relayed for others, so this is where operators carry legal exposure.
- **Admin commands:** ban a feed (stop relaying it and drop its stored messages), remove dead pubs from the directory, and delete or ban a blob by hash.
- **Rate limits:** messages per feed per hour, a member cap, blob size, and a daily blob quota per feed.
- **Known-bad image matching:** check images against perceptual-hash lists of illegal material (PDQ). A match is refused, the feed is banned on that pub, and the operator gets a log entry.
- **Core:** cap messages per feed per day and message size during replication, so a flood can't fill phones.

### Phase 2: personal controls
- **Mute:** hide someone without the public signal of a block.
- **Friends' blocks:** when 2 or more people you follow block someone, that person's posts and media arrive hidden ("hidden by 2 people you follow, tap to show"). Their reach shrinks without any central judge.
- **`sensitive` flag:** posts with images can carry a signed flag that shows a blurred cover until tapped.
- **Setting:** blur sensitive media always, from people I don't follow (the default), or never.

### Phase 3: on-device media checks
- **When posting:** a small on-device nudity classifier offers "Mark as sensitive?" when you attach an image. No image leaves the phone to be checked.
- **When receiving:** the same check blurs unflagged explicit images and offers Report or Block.
- **No forwarding:** phones only serve images they chose to fetch, so nothing spreads through phones that never looked at it.

### Phase 4: reports and cleanup
- **Reports:** a signed report goes privately to the pubs you use, and later to circle moderators.
- **Tombstones:** when an author or moderator deletes an image, they sign a tombstone with its hash. Honest phones delete the file and stop serving it, and pubs drop it.
- **Invite accountability:** you can block "X and everyone X invited", which makes mass fake accounts costly.

### Circles
Each circle has a moderation log signed by its moderators (remove post, ban member, pin), applied by members' apps. Moderation is scoped to a community, not global.

### Limits we accept
- A phone that already downloaded something keeps it, and a modified client can ignore flags.
- Making keys is free, so fake accounts can't be prevented, but they get no reach until a real person follows them.
