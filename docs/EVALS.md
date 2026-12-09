# Hop evaluations

All numbers below come from `hop sim`, an in-process network of real `HopNode`s
(real iroh QUIC endpoints on 127.0.0.1, real SQLite stores, the production sync
protocol), with relays and DNS discovery disabled and a shared in-memory address
book. Measured on an Apple M5 Pro (15 cores), release build, 2026-12-08.

Reproduce:

```sh
cargo build --release -p hop-cli
./target/release/hop sim --nodes 30 --seed 1 --markdown           # seeds 1-5
./target/release/hop sim --nodes 100 --seed 1 --follows 4 --markdown
./target/release/hop sim --nodes 30 --seed 7 --max-conns 3 --markdown
cargo test -p hop-core --test calls -- --nocapture   # call loss and latency (AUDIO/VIDEO lines)
HOP_SIM_DEBUG=1 ./target/release/hop sim ...   # print what is missing while converging
```

## What a run does

1. Starts N nodes (no follows yet, so nobody dials anyone).
2. **follows + posts**: every node follows ~`--follows` random others (3 by default)
   and publishes `--posts` posts (3 by default) — some quoting.
3. **likes + replies + DMs**: every node likes and replies to followees' posts;
   ~30 % of nodes DM a random feed within their 2-hop reach.
4. **unfollow + block churn**: 20 % of nodes unfollow someone, 10 % block someone
   in reach.

After each phase the harness polls every node (10 ms period) and compares with a
ground-truth model computed independently from the follow/block actions:

- **converged** = every node holds exactly the latest head of every feed in its
  expected replication set (me ∪ hop 1 ∪ hop 2 − blocked), and nothing else.
- **leaked feeds** = feeds a node holds that are *outside* its expected set.
  "max seen" is the worst value seen while converging (transient: after an
  unfollow, a feed stays until the node learns it left the set and prunes it);
  "final" must be 0.
- **DMs delivered** = recipient can decrypt and read the DM; **readable by third
  parties** = any other node can read that DM text (must be 0).
- Time is measured from the start of the phase's actions until convergence.
- Traffic counters come from the nodes' own network stats: messages sent, newly
  stored, duplicates (already held), rejected (e.g. gaps), unwanted (outside the
  receiver's set, dropped unindexed), bytes sent, dials.

A run fails (non-zero exit) on non-convergence within the timeout, any final
leak, any undelivered DM, or any DM readable by a third party.

## Summary

| network | seeds | result | phase 1 (cold start) | phase 2 | phase 3 | final leaks | DMs delivered / leaked |
|---|---|---|---|---|---|---|---|
| 30 nodes, 3 follows, 8 conns | 1–5 | 5/5 pass | 0.17–0.24 s | 0.10–0.16 s | 0.02–0.05 s | 0 | 47/47 / 0 |
| 100 nodes, 4 follows, 8 conns | 1–3 | 3/3 pass | 1.2–3.3 s | 0.39–0.51 s | 0.10–0.14 s | 0 | 89/89 / 0 |
| 30 nodes, 3 follows, **3 conns** | 7 | pass | 0.14 s | 7.2 s | 5.1 s | 0 | 10/10 / 0 |

Live propagation (from the integration tests, two and three nodes on localhost):
a post reaches a direct follower in ~58 ms and a 2-hop reader in ~60 ms.

Observations:

- **Zero leakage** in every run: nodes never stored or were sent a feed outside
  their replication set ("unwanted" counts are messages that were in flight when
  the receiver's set shrank during churn; they were dropped, not stored).
- **Redundancy**: messages sent ≈ 2.5–7× messages newly stored. Each node is
  connected to up to 8 peers that replicate overlapping feeds, and all of them
  answer a Hello or push a new message at the same moment, so the extra copies
  arrive as duplicates. Bytes stay small (≈ 1–2.5 MiB per phase for 30 nodes,
  ≈ 4–11 MiB for 100) because messages are tiny, but see "Known limitations".
- **Connection limits** dominate latency when they bind: with 3 outbound
  connections a node often has no connected peer holding a feed it needs and
  waits for rotation (here every 5 s; 120 s in production), so phases 2–3 take
  5–7 s instead of 0.1–0.5 s.
- Before coverage-aware dialing and debounced re-Hellos (see `PROTOCOL.md`) the same
  100-node runs took 5 s / 25 s / 10 s per phase; prioritising feeds no
  connected peer replicates, and dialing one's own followers when nobody
  replicates one's feed, cut that to the numbers above.

## Known limitations

- Duplicate suppression is naive (no per-feed "who sends me this" choice as in
  SSB's epidemic broadcast trees). An EBT-style request/notify split per feed
  would bring sent/new close to 1.
- The simulation runs on one machine: no packet loss, NAT, relays or mobile
  sleep. Real-world latency is bounded below by QUIC handshakes over relays
  (typically 100–500 ms) and above by rotation and catch-up intervals.

## Full results

### seed 1 — 30 nodes, 98 follow edges, 287 messages authored

Replication set per node: avg 11.2, min 3, max 19 (of 30 nodes). DMs delivered 13/13, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.24s | 0 / 0 | 0 | 12363 | 2150 | 10207 | 0 | 0 | 2471.7 | 212/0 |
| likes + replies + DMs | yes | 0.16s | 0 / 0 | 0 | 7207 | 1014 | 6193 | 0 | 0 | 1509.0 | 0/0 |
| unfollow + block churn | yes | 0.04s | 0 / 0 | 0 | 855 | 122 | 704 | 0 | 29 | 280.8 | 0/0 |

### seed 2 — 30 nodes, 94 follow edges, 267 messages authored

Replication set per node: avg 11.7, min 4, max 18 (of 30 nodes). DMs delivered 9/9, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.22s | 0 / 0 | 0 | 10278 | 2109 | 8106 | 0 | 0 | 2106.5 | 221/0 |
| likes + replies + DMs | yes | 0.14s | 0 / 0 | 0 | 6622 | 970 | 5652 | 0 | 0 | 1351.1 | 2/0 |
| unfollow + block churn | yes | 0.02s | 0 / 0 | 0 | 463 | 49 | 403 | 0 | 11 | 163.9 | 0/0 |

### seed 3 — 30 nodes, 91 follow edges, 273 messages authored

Replication set per node: avg 9.5, min 1, max 17 (of 30 nodes). DMs delivered 7/7, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.18s | 0 / 0 | 0 | 7361 | 1744 | 5617 | 0 | 0 | 1549.0 | 209/0 |
| likes + replies + DMs | yes | 0.12s | 0 / 0 | 0 | 5511 | 878 | 4633 | 0 | 0 | 1144.0 | 0/0 |
| unfollow + block churn | yes | 0.04s | 0 / 0 | 0 | 618 | 94 | 498 | 1 | 25 | 222.6 | 0/0 |

### seed 4 — 30 nodes, 85 follow edges, 266 messages authored

Replication set per node: avg 8.7, min 1, max 19 (of 30 nodes). DMs delivered 9/9, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.18s | 0 / 0 | 0 | 5619 | 1512 | 4103 | 0 | 0 | 1222.5 | 192/0 |
| likes + replies + DMs | yes | 0.10s | 0 / 0 | 0 | 3644 | 764 | 2880 | 0 | 0 | 805.6 | 1/0 |
| unfollow + block churn | yes | 0.03s | 0 / 0 | 0 | 467 | 82 | 365 | 0 | 20 | 170.7 | 0/0 |

### seed 5 — 30 nodes, 81 follow edges, 274 messages authored

Replication set per node: avg 8.5, min 1, max 17 (of 30 nodes). DMs delivered 9/9, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.17s | 0 / 0 | 0 | 6806 | 1525 | 5233 | 0 | 0 | 1381.6 | 196/0 |
| likes + replies + DMs | yes | 0.13s | 0 / 0 | 0 | 5039 | 878 | 4161 | 0 | 0 | 1053.1 | 0/0 |
| unfollow + block churn | yes | 0.05s | 0 / 0 | 0 | 683 | 117 | 562 | 0 | 4 | 205.7 | 0/0 |

### seed 1 — 100 nodes, 398 follow edges, 1015 messages authored

Replication set per node: avg 16.7, min 1, max 35 (of 100 nodes). DMs delivered 30/30, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 1.20s | 0 / 0 | 0 | 37750 | 11642 | 26077 | 0 | 0 | 9285.8 | 757/0 |
| likes + replies + DMs | yes | 0.50s | 0 / 0 | 0 | 18673 | 5140 | 13531 | 0 | 0 | 4060.5 | 14/0 |
| unfollow + block churn | yes | 0.12s | 0 / 0 | 0 | 2187 | 574 | 1596 | 0 | 17 | 1225.2 | 0/0 |

### seed 2 — 100 nodes, 344 follow edges, 955 messages authored

Replication set per node: avg 13.4, min 1, max 33 (of 100 nodes). DMs delivered 33/33, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 1.90s | 0 / 0 | 0 | 24414 | 8660 | 15733 | 0 | 0 | 6288.2 | 708/0 |
| likes + replies + DMs | yes | 0.39s | 0 / 0 | 0 | 13796 | 4013 | 9781 | 0 | 0 | 3106.9 | 11/0 |
| unfollow + block churn | yes | 0.10s | 0 / 0 | 0 | 1604 | 432 | 1165 | 0 | 7 | 929.5 | 0/0 |

### seed 3 — 100 nodes, 392 follow edges, 996 messages authored

Replication set per node: avg 17.6, min 1, max 37 (of 100 nodes). DMs delivered 26/26, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 3.25s | 0 / 0 | 0 | 43703 | 12723 | 30929 | 0 | 0 | 10972.4 | 768/0 |
| likes + replies + DMs | yes | 0.51s | 0 / 0 | 0 | 19937 | 5103 | 14832 | 0 | 0 | 4230.5 | 14/0 |
| unfollow + block churn | yes | 0.14s | 0 / 0 | 0 | 2604 | 615 | 1959 | 2 | 27 | 1262.4 | 25/0 |

### seed 7 — 30 nodes, 91 follow edges, 283 messages authored

Replication set per node: avg 8.6, min 1, max 15 (of 30 nodes). DMs delivered 10/10, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.14s | 0 / 0 | 0 | 4201 | 1638 | 2563 | 0 | 0 | 859.9 | 102/0 |
| likes + replies + DMs | yes | 7.19s | 0 / 0 | 0 | 2800 | 909 | 1891 | 0 | 0 | 619.0 | 33/0 |
| unfollow + block churn | yes | 5.07s | 2 / 0 | 0 | 301 | 122 | 179 | 0 | 0 | 124.4 | 32/0 |


## 0.2: images, group chats and calls

Same harness (`hop sim`, release build, same machine, 2026-12-08), with a new
step between phase 2 and the churn phase:

- **images**: `--image-percent` (30 %) of nodes post one image (60–180 KiB of
  incompressible bytes, so sizes are honest). The core's fetch policy is
  checked against the model: every hop-1 follower of the author must
  auto-download it (byte-identical, verified), and no hop-2 reader may.
  Reported: time until every expected download landed, blob bytes served by
  all nodes vs. the bytes that had to move (1.00× = no image was transferred
  twice), and image storage per node.
- **groups**: one group per 10 nodes (`--groups`), created by a random node
  with 2–5 of its followees; once every member knows the group, every member
  sends one message. Checked: every member reads every message, and no
  non-member sees the group at all. The model adds group co-members to each
  member's replication set (they are replicated like DM correspondents), so
  the churn phase still checks zero leakage exactly.

The original three phases are unchanged; their timings are within run-to-run
noise of the 0.1 numbers above (the machine was shared with other work, and
100-node cold starts varied between 1 and 6 s across runs for both the 0.1 and
the 0.2 build).

| network | seeds | result | images: auto-downloads | time | bytes moved / needed | hop-2 auto-downloads | image storage per node avg / max | groups: reads | from creation | seen by non-members |
|---|---|---|---|---|---|---|---|---|---|---|
| 30 nodes, 3 follows, 8 conns | 1–5 | 5/5 pass | 128/128 | 0.18–0.21 s | 1.00× | 0 | 93–219 KiB / 348–502 KiB | 193/193 | 0.04–0.12 s | 0 |
| 100 nodes, 4 follows, 8 conns | 1–3 | 3/3 pass | 328/328 | 0.12–0.17 s | 1.00× | 0 | 149–205 KiB / 563–691 KiB | 467/467 | 0.17–5.85 s | 0 |
| 30 nodes, 3 follows, **3 conns** | 7 | pass | 33/33 | 0.21 s | 1.00× | 0 | 176 / 416 KiB | 41/41 | 0.05 s | 0 |

Observations:

- Images arrive about as fast as the posts that reference them: the fetcher
  asks the author when connected, else peers that replicate the author (they
  fetched it too), else dials the author. An earlier version tried up to six
  connected peers before the author, could exhaust its per-round budget on
  peers that did not have the image yet and then backed off for 30 s:
  100-node image phases took 5–12 s. Keeping the author within the budget and
  retrying after 2 s brought that to 0.1–0.2 s.
- No image moved twice (bytes served = bytes needed, to the KiB) and no hop-2
  reader downloaded anything automatically.
- Group messages are as fast as DMs. In one 100-node run (seed 1) a member
  took 5.5 s to learn of its group: it had no connection to the creator and
  did not replicate it yet, so the direct-delivery hint waited for a dial slot
  (the same path a DM to a non-replicating recipient takes).
- 0.6: members behind on a group are dialed with priority, and any member
  introduces people added to a group. The same run (seed 1, 100 nodes) now
  has every member in its group in 0.05 s (one run of seed 3 took 5.7 s
  for the last read once; rerun 0.37 s: rotation timing).
- 0.6 **added later**: after the messages, each group's founder adds one of
  its followees who is not in yet and writes again; the newcomer must become
  a member (from the `Welcome`, as it cannot open the `Create`) and read that
  message. A run fails otherwise. Seeds 1-5 (30 nodes): 2/2, 0/0, 1/1, 1/1,
  1/1; seeds 1-3 (100 nodes): 6/6, 2/2, 6/6; seed 7 `--max-conns 3`: 0/0;
  all within 0.05 s. Before 0.6 none of them would ever see the group.

### Calls on localhost

From `crates/hop-core/tests/calls.rs` (`full_call_audio_video_mute_end`, debug
build, two nodes over real iroh QUIC on 127.0.0.1, three consecutive runs):
5 s of a 440 Hz tone in 0.5 s bursts, paced at 20 ms like a capture device.

| metric | result |
|---|---|
| audio packets sent / received / played | 250 / 250 / 250 (loss 0.00 %) |
| send → playout latency (burst onset, includes Opus and the jitter buffer) | 22–28 ms (run means 23.0, 27.8, 23.7 ms) |
| RTT (signalling ping) | 0–1 ms; path direct |
| jitter (RFC 3550 estimate) | 1.5–1.8 ms |
| audio bitrate | ~21 kbps received (Opus 24 kbps VOIP with FEC) |
| video frames delivered | 60/60, in order, first one a keyframe |
| keyframe request reaches the sender's encoder | yes |
| bitrate hints during the call | 662 → 729 → 804 → 886 kbps (ramping up on a clean link) |
| concealment after the stream stops | 5 frames, never louder than the last real frame |

Lossy-path behaviour is covered by unit tests in `hop-media` (jitter buffer
with reordering, duplicates, loss bursts and sequence wrap-around; FEC
recovery; rate controller backing off to 300 kbps at 20 % loss and
recovering), not by a network emulator: the simulation has no packet loss.
The call test found and fixed one real defect: the translated libopus PLC
produced full-scale noise when concealing after digital silence; concealment
output is now sanitised and capped.

### 0.2 full results

### seed 1 — 30 nodes, 98 follow edges, 313 messages authored

Replication set per node: avg 12.1, min 2, max 19 (of 30 nodes). DMs delivered 13/13, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.33s | 0 / 0 | 0 | 12853 | 2150 | 10703 | 0 | 0 | 2538.3 | 214/0 |
| likes + replies + DMs | yes | 0.18s | 0 / 0 | 0 | 7331 | 1014 | 6317 | 0 | 0 | 1539.6 | 1/0 |
| unfollow + block churn | yes | 0.03s | 0 / 0 | 0 | 645 | 92 | 552 | 0 | 1 | 199.3 | 0/0 |

Images: 13 posted (1537 KiB); hop 0-1 auto-downloads 43/43 in 0.20s; hop-2 auto-downloads 0; blob bytes served 5026 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 219 KiB, max 502 KiB.

Groups: 3 groups, 12 messages; all members joined in 0.02s; member reads 50/50 in 0.09s (from creation); visible to non-members: 0.

### seed 2 — 30 nodes, 94 follow edges, 292 messages authored

Replication set per node: avg 10.9, min 1, max 18 (of 30 nodes). DMs delivered 9/9, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.26s | 0 / 0 | 0 | 10166 | 2109 | 8057 | 0 | 0 | 2082.0 | 218/0 |
| likes + replies + DMs | yes | 0.15s | 0 / 0 | 0 | 6463 | 970 | 5493 | 0 | 0 | 1317.4 | 2/0 |
| unfollow + block churn | yes | 0.05s | 0 / 0 | 0 | 1068 | 146 | 908 | 0 | 14 | 347.6 | 0/0 |

Images: 7 posted (739 KiB); hop 0-1 auto-downloads 17/17 in 0.18s; hop-2 auto-downloads 0; blob bytes served 2064 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 93 KiB, max 393 KiB.

Groups: 2 groups, 6 messages; all members joined in 0.01s; member reads 18/18 in 0.04s (from creation); visible to non-members: 0.

### seed 3 — 30 nodes, 91 follow edges, 299 messages authored

Replication set per node: avg 11.2, min 1, max 19 (of 30 nodes). DMs delivered 7/7, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.21s | 0 / 0 | 0 | 6781 | 1744 | 5037 | 0 | 0 | 1437.9 | 209/0 |
| likes + replies + DMs | yes | 0.12s | 0 / 0 | 0 | 5335 | 878 | 4457 | 0 | 0 | 1109.3 | 0/0 |
| unfollow + block churn | yes | 0.03s | 0 / 0 | 0 | 698 | 98 | 599 | 0 | 1 | 186.6 | 0/0 |

Images: 9 posted (1049 KiB); hop 0-1 auto-downloads 28/28 in 0.21s; hop-2 auto-downloads 0; blob bytes served 3102 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 138 KiB, max 411 KiB.

Groups: 3 groups, 14 messages; all members joined in 0.03s; member reads 66/66 in 0.12s (from creation); visible to non-members: 0.

### seed 4 — 30 nodes, 85 follow edges, 279 messages authored

Replication set per node: avg 10.0, min 1, max 19 (of 30 nodes). DMs delivered 9/9, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.21s | 0 / 0 | 0 | 5479 | 1512 | 3961 | 0 | 0 | 1223.0 | 193/0 |
| likes + replies + DMs | yes | 0.11s | 0 / 0 | 0 | 3713 | 764 | 2949 | 0 | 0 | 820.0 | 1/0 |
| unfollow + block churn | yes | 0.02s | 0 / 0 | 0 | 341 | 62 | 278 | 0 | 1 | 106.0 | 0/0 |

Images: 6 posted (832 KiB); hop 0-1 auto-downloads 20/20 in 0.19s; hop-2 auto-downloads 0; blob bytes served 2612 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 115 KiB, max 364 KiB.

Groups: 2 groups, 8 messages; all members joined in 0.01s; member reads 34/34 in 0.04s (from creation); visible to non-members: 0.

### seed 5 — 30 nodes, 81 follow edges, 288 messages authored

Replication set per node: avg 9.2, min 1, max 17 (of 30 nodes). DMs delivered 9/9, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.19s | 0 / 0 | 0 | 6279 | 1525 | 4728 | 0 | 0 | 1284.4 | 195/0 |
| likes + replies + DMs | yes | 0.11s | 0 / 0 | 0 | 5150 | 878 | 4272 | 0 | 0 | 1072.9 | 0/0 |
| unfollow + block churn | yes | 0.02s | 0 / 0 | 0 | 289 | 56 | 230 | 0 | 3 | 120.3 | 0/0 |

Images: 7 posted (801 KiB); hop 0-1 auto-downloads 20/20 in 0.18s; hop-2 auto-downloads 0; blob bytes served 2320 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 104 KiB, max 348 KiB.

Groups: 2 groups, 7 messages; all members joined in 0.01s; member reads 25/25 in 0.04s (from creation); visible to non-members: 0.

### seed 1 — 100 nodes, 398 follow edges, 1097 messages authored

Replication set per node: avg 18.0, min 1, max 39 (of 100 nodes). DMs delivered 30/30, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 2.38s | 0 / 0 | 0 | 35334 | 11642 | 23474 | 0 | 0 | 8996.2 | 784/0 |
| likes + replies + DMs | yes | 0.56s | 0 / 0 | 0 | 18507 | 5140 | 13365 | 0 | 0 | 4037.3 | 15/0 |
| unfollow + block churn | yes | 2.25s | 2 / 0 | 0 | 1991 | 521 | 1462 | 0 | 8 | 1263.7 | 24/0 |

Images: 31 posted (3718 KiB); hop 0-1 auto-downloads 111/111 in 0.12s; hop-2 auto-downloads 0; blob bytes served 13273 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 170 KiB, max 563 KiB.

Groups: 10 groups, 44 messages; all members joined in 5.51s; member reads 204/204 in 5.85s (from creation); visible to non-members: 0.

### seed 2 — 100 nodes, 344 follow edges, 1028 messages authored

Replication set per node: avg 13.9, min 1, max 32 (of 100 nodes). DMs delivered 33/33, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 1.85s | 0 / 0 | 0 | 24371 | 8660 | 15633 | 0 | 0 | 6346.2 | 714/0 |
| likes + replies + DMs | yes | 0.44s | 0 / 0 | 0 | 13391 | 4013 | 9378 | 0 | 0 | 3031.5 | 11/0 |
| unfollow + block churn | yes | 0.12s | 0 / 0 | 0 | 1642 | 467 | 1162 | 0 | 13 | 948.2 | 13/0 |

Images: 39 posted (5032 KiB); hop 0-1 auto-downloads 115/115 in 0.17s; hop-2 auto-downloads 0; blob bytes served 15446 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 205 KiB, max 691 KiB.

Groups: 6 groups, 25 messages; all members joined in 0.03s; member reads 111/111 in 0.17s (from creation); visible to non-members: 0.

### seed 3 — 100 nodes, 392 follow edges, 1068 messages authored

Replication set per node: avg 18.1, min 1, max 40 (of 100 nodes). DMs delivered 26/26, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 3.43s | 0 / 0 | 0 | 42943 | 12723 | 30106 | 0 | 0 | 10452.9 | 785/0 |
| likes + replies + DMs | yes | 0.65s | 0 / 0 | 0 | 20049 | 5103 | 14946 | 0 | 0 | 4284.8 | 30/0 |
| unfollow + block churn | yes | 0.15s | 0 / 0 | 0 | 2000 | 520 | 1457 | 1 | 21 | 1141.6 | 5/0 |

Images: 26 posted (3045 KiB); hop 0-1 auto-downloads 102/102 in 0.17s; hop-2 auto-downloads 0; blob bytes served 11870 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 149 KiB, max 567 KiB.

Groups: 9 groups, 36 messages; all members joined in 0.04s; member reads 152/152 in 0.29s (from creation); visible to non-members: 0.

### seed 7 — 30 nodes, 91 follow edges, 298 messages authored

Replication set per node: avg 10.2, min 4, max 18 (of 30 nodes). DMs delivered 10/10, readable by third parties: 0.

| phase | converged | time | leaked feeds (max seen / final) | missing at end | msgs sent | new | dup | rejected | unwanted | KiB sent | dials ok/failed |
|---|---|---|---|---|---|---|---|---|---|---|---|
| follows + posts | yes | 0.17s | 0 / 0 | 0 | 4160 | 1638 | 2522 | 0 | 0 | 855.0 | 102/0 |
| likes + replies + DMs | yes | 7.12s | 0 / 0 | 0 | 2830 | 909 | 1921 | 0 | 0 | 622.2 | 33/0 |
| unfollow + block churn | yes | 0.08s | 0 / 0 | 0 | 205 | 65 | 140 | 0 | 0 | 78.2 | 1/0 |

Images: 9 posted (1075 KiB); hop 0-1 auto-downloads 33/33 in 0.21s; hop-2 auto-downloads 0; blob bytes served 4217 KiB (1.00× the bytes needed), failed fetch attempts 0; image storage per node avg 176 KiB, max 416 KiB.

Groups: 3 groups, 11 messages; all members joined in 0.02s; member reads 41/41 in 0.05s (from creation); visible to non-members: 0.

