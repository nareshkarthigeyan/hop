# Game content

The data behind Hop's two chat games, and the scripts that build it. Nothing
here is hand-written: every file in `out/` comes from a generator, and every
filtering rule is code in that generator, so a reviewer can rerun it and get
the same bytes.

Fetching needs the network; generating never does. Raw downloads are untrusted
data, so they go in their own directory outside the repo and are passed in as
an argument.

    RAW=/tmp/hop-gamecontent          # anywhere outside the repo

    # Trivia: one slow walk of the Open Trivia DB API (about 9 minutes;
    # the API allows one call every 5 seconds). Run once and keep $RAW.
    scripts/gamecontent/fetch-trivia.py "$RAW/opentdb"
    python3 -I scripts/gamecontent/gen-trivia.py "$RAW/opentdb"

    # Hop Words
    scripts/gamecontent/fetch-scowl.sh "$RAW/scowl"
    python3 -I scripts/gamecontent/gen-words.py "$RAW/scowl/scowl-2020.12.07"

Each generator prints its counts, asserts its own invariants and writes a
`*-counts.json` sidecar with the per-category, per-difficulty and per-filter
numbers. `python3 -I` keeps a file planted next to the download off
`sys.path`.

## What the generators write

The lists the app plays go straight into the APK's assets, under the names
content 2 reads. The rest stays here and is not packaged.

| File | What |
| --- | --- |
| `android/app/src/main/assets/games/trivia-v2.tsv` | 4,494 questions. Tab-separated: difficulty, category, question, correct answer, three wrong answers. |
| `android/app/src/main/assets/games/hopwords-valid-v2.txt` | 11,423 words Hop Words accepts as a guess, sorted, one per line. |
| `android/app/src/main/assets/games/hopwords-answers-v2.txt` | 2,035 daily answers, a subset of the valid list. |
| `out/trivia-counts.json` | Counts per category and difficulty, and what each filter dropped. |
| `out/trivia-ATTRIBUTION.txt` | The CC BY-SA 4.0 credit the questions need. |
| `out/words-counts.json` | The knobs each run used and what each filter dropped. |
| `out/words-ATTRIBUTION.txt` | SCOWL's copyright and permission notice, verbatim, and the UKACD notice its size-80 lists pull in. |

## The `-v2` in a name is a promise

A card says which content set it plays, in the id it goes on the wire as
(`words2`, `trivia2`), so two phones holding one card always agree on the word
and the five questions. That only holds while the bytes behind a version never
move: a round is picked by index into `trivia-v2.tsv`, and the word of the day
is an index into `hopwords-answers-v2.txt`.

So these three files are frozen. A test pins each one's SHA-256, and it is
meant to fail: new content is a new version, with its own files, its own card
id and its own entry in `WIRES` (`android/.../data/Games.kt`). Rerunning a
generator with different flags, or on a newer upstream release, writes content
3 — never an edit to content 2.

## Sources and licences

**Open Trivia Database**, <https://opentdb.com/>, by PIXELTAIL GAMES LLC.
CC BY-SA 4.0, confirmed on <https://opentdb.com/api_config.php>: "All data
provided by the API is available under the Creative Commons
Attribution-ShareAlike 4.0 International License." ShareAlike is viral, so
`trivia.tsv` and anything derived from it stay CC BY-SA 4.0 whatever the rest
of the app is licensed as. The credit to ship is in
`out/trivia-ATTRIBUTION.txt`.

**SCOWL** release 2020.12.07, <http://wordlist.aspell.net/>, by Kevin
Atkinson. A BSD-style notice that asks only that the copyright and permission
notice travel with the lists; `fetch-scowl.sh` pins the tarball's SHA-256 and
`gen-words.py` copies the notice into `out/words-ATTRIBUTION.txt`.

One catch worth knowing about: SCOWL size 80 is the first size that includes
the UK Advanced Cryptics Dictionary, whose licence asks that its notice be
"prominently displayed" and its document "included verbatim". Size 80 is also
what takes the guess list from about 6,700 words to 11,423, so the default
uses it and the attribution file carries the UKACD document. Rerunning
`gen-words.py --max-size 70` drops both the obligation and about 4,700
crossword-obscure guesses. Answers never come from above size 35, so no UKACD
word is ever the word of the day.
