#!/usr/bin/env python3
"""Builds Hop's trivia question bank from fetch-trivia.py's raw responses.

  scripts/gamecontent/gen-trivia.py RAWDIR [--out DIR] [--assets DIR]

RAWDIR is what fetch-trivia.py wrote (batch-NNNN.json). No network. The bank
the app ships goes into --assets (default android/app/src/main/assets/games),
under the name content 2 reads:

  trivia-v2.tsv         one question per line, see "Format" below

The rest goes into --out (default scripts/gamecontent/out) and is not packaged:

  trivia-counts.json    counts per category and difficulty, and every drop
  trivia-ATTRIBUTION.txt  the credit CC BY-SA 4.0 asks for

Rerunning on the same RAWDIR gives byte-identical output. Every rule below is
code here; the output is never hand-edited.

The -v2 in the name is a promise: content 2's cards play these bytes, and a
round is picked by index into this file. A different bank is content 3, with
its own file and its own card id, because two phones holding one card have to
agree on the five questions.

Format
  One tab-separated record per line, seven fields:

    difficulty  category  question  correct  wrong1  wrong2  wrong3

  Chosen over a JSON array of objects because the app reads this on a phone:
  a line is a record, so the bank can be indexed by line offset and one
  question parsed with a single split, with no JSON parser, no field name
  repeated 4,000 times, and no object allocated for a question nobody asked
  for. Measured on this output, that is 633,290 B against 1,009,140 B of
  compact JSON, so 63% of the size; gzipped the two are much closer, 249,209 B
  against 279,077 B, because gzip already crushes the repeated field names.
  The lazy parse, not the byte count, is the reason to prefer it. No escaping
  scheme is needed either: tidy() turns any tab or newline into a space before
  a field is written, and the script asserts the file parses back to one
  seven-field record per question, so it is a plain TSV that cut(1) and awk(1)
  read as-is.

Filters, each counted in the sidecar
  shape       not 4 options (1 correct + exactly 3 wrong), or not type
              "multiple". True/false questions go here.
  broken      a blank field, two identical options, the correct answer also
              among the wrong ones, an HTML entity or mojibake left in the
              text, a question over 300 characters or an option over 80.
  stale       wording that depends on when the question is asked, or an age.
  image       a question that needs a picture the app does not bundle.
  blocked     a word from BLOCKED_WORDS in the question or an option.
  duplicate   a question already in the bank, compared on a normalised form.

Every field is run through tidy() before any of that, so whitespace and
invisible characters never reach a filter or the output.

Open Trivia Database data, CC BY-SA 4.0. Hop's own 40 questions, parsed out
of Trivia.kt, are merged in ahead of the downloaded ones.
"""
import argparse
import base64
import binascii
import json
import os
import re
import sys
import unicodedata

SEP = "\t"
FORBIDDEN = ("\t", "\n", "\r", "\x1f")
MAX_QUESTION = 300
MAX_OPTION = 80
OPTIONS = 4  # 1 correct + 3 wrong
# Hop's own 40 questions are general knowledge of the easiest kind; they get
# the upstream spelling of the category so the two sets mix cleanly.
HOP_CATEGORY = "General Knowledge"
HOP_DIFFICULTY = "easy"

# Wording whose answer changes with the calendar, or that asks about an age.
# Matched case-insensitively against the question text only.
STALE_PATTERNS = (
    r"\bcurrently\b", r"\bcurrent\b", r"\bas of\b", r"\btoday\b", r"\bnowadays\b",
    r"\brecently\b", r"\brecent\b", r"\blatest\b", r"\bthis year\b", r"\bthis month\b",
    r"\bupcoming\b", r"\bso far\b", r"\bto date\b", r"\bstill alive\b",
    r"\bmost recent\b", r"\bnewest\b", r"\blast year\b", r"\bhow old is\b",
    r"\bhow old was\b",
)
# Questions that need a picture the app does not bundle.
IMAGE_PATTERNS = (
    r"which of the following.{0,80}\b(pictured|shown|above|below|depicted)\b",
    r"\b(pictured|shown|depicted) (above|below|here)\b",
    r"\bin the (image|picture|photo) (above|below)\b",
)

# An explicit, auditable list of slurs and sexual, graphic or distressing
# terms. Matched on whole words (case-insensitively) in the question and in
# every option, so a question goes whichever field the word lands in. Open
# Trivia DB is user-contributed and its music and film categories carry
# explicit titles; Hop's trivia round is played in a group chat, so the bar is
# "would this be fine on a shared screen". No third-party profanity package:
# this list is short enough to read and its licence is not in question.
#
# Curated against the real data, because an option is usually a proper name or
# a title and single ambiguous words wreck good questions there. These were
# tried and taken out, with what each cost in brackets: dick (Dick Grayson,
# Moby Dick, Dick Tracy, 9 questions), balls (Dragon Balls, an Anti-Flag
# album, 3), bastard (Ol' Dirty Bastard, 2), damn (the Casablanca quote,
# Kendrick Lamar's "DAMN.", 2), nazi/nazis (Rommel and Heisenberg, ordinary
# History questions, 2), sex/sexy/sexual (Sex on the Beach, "Sexual Healing",
# "Sexy Boy", 4), kinky (Kinky Boots, 1), slag (the Slag Brothers, 1), urine
# (Cat Urine on a Cards Against Humanity card, 1), scat (the jazz singing),
# sperm (sperm whale), tit (the bird). The explicit terms below still cover
# every case those were there for. Kept deliberately despite a cost: suicide
# (6, Suicide Squad among them - a party game should not raise it) and rape
# (1, a Shakespeare title).
BLOCKED_WORDS = frozenset("""
    anal anus arse arsehole ass asses asshole ballsack bdsm
    bellend bitch bitches blowjob bollocks boner boob boobs bukkake bullshit
    cameltoe clit clitoris cock cocks cocksucker coitus condom coon cooter
    crap cum cumshot cunnilingus cunt cunts dago deepthroat dicks
    dildo dog-fucker dominatrix douche douchebag dyke dykes ejaculate
    ejaculation erection erotic erotica faggot faggots fag fags fellatio
    felching fetish fingering fisting foreskin fuck fucked fucker fucking
    fucks gangbang genitalia genitals gook goatse handjob hentai hooker horny
    incest jerkoff jism jizz kike labia masturbate masturbation milf
    molest molested molester muff negro nigga nigger niggers
    nipple nipples nsfw nude nudes nudity orgasm orgy paedophile pedo
    pedophile penetration penis penises piss pissed porn porno pornography
    prick pube pubes pussies pussy queer rape raped rapist rectum retard
    retarded scrotum semen shag shit shits shitty
    slut sluts smegma sodomy spic spunk strapon strip-club stripper
    suicide testicle testicles threesome tits titties titty towelhead
    tranny twat twats upskirt vagina vaginal viagra vulva wank wanker
    whore whores wog wop
""".split())


def tidy(text):
    """Whitespace and invisible characters normalised, wording untouched.

    Upstream text carries soft hyphens (the Welsh place-name questions use
    them as line-break hints), non-breaking spaces and the odd double space.
    They render differently on different phones for no gain, so every space
    separator plus tab, CR and LF becomes a plain space, every format
    character (Cf: soft hyphen, zero-width joiners, BOM) is dropped, and runs
    of spaces collapse. No letter, digit or punctuation mark is changed, so no
    question's wording is altered.
    """
    out = []
    for c in text:
        cat = unicodedata.category(c)
        if cat == "Cf":
            continue
        out.append(" " if cat == "Zs" or c in "\t\n\r" else c)
    return SPACES.sub(" ", "".join(out)).strip()


def decode(value):
    """One base64 field from the API, tidied. Raises on anything not UTF-8."""
    if isinstance(value, list):
        return [decode(v) for v in value]
    if not isinstance(value, str):
        raise ValueError(f"expected a base64 string, got {type(value).__name__}")
    return tidy(base64.b64decode(value, validate=True).decode("utf-8"))


def raw_questions(rawdir):
    """Every result in every batch, decoded, in a fixed (filename, index) order."""
    names = sorted(f for f in os.listdir(rawdir)
                   if re.fullmatch(r"batch-\d+\.json", f))
    if not names:
        sys.exit(f"no batch-*.json in {rawdir}; run fetch-trivia.py first")
    out = []
    for name in names:
        with open(os.path.join(rawdir, name), encoding="utf-8") as f:
            data = json.load(f)
        for i, r in enumerate(data.get("results") or []):
            try:
                out.append({
                    "type": decode(r.get("type", "")),
                    "difficulty": decode(r.get("difficulty", "")),
                    "category": decode(r.get("category", "")),
                    "question": decode(r.get("question", "")),
                    "correct": decode(r.get("correct_answer", "")),
                    "wrong": decode(r.get("incorrect_answers") or []),
                })
            except (ValueError, binascii.Error, UnicodeDecodeError) as e:
                sys.exit(f"{name} result {i} is not base64 UTF-8: {e}")
    return out, names


def hop_questions(path):
    """The 40 questions in Trivia.kt's BANK_V1, written answer-first."""
    out = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            if not re.match(r"\s*q\(", line):
                continue
            fields = re.findall(r'"((?:[^"\\]|\\.)*)"', line)
            if len(fields) != 1 + OPTIONS - 1 + 1:  # question + correct + 3 wrong
                sys.exit(f"{path}: a q(...) entry has {len(fields)} strings, not 5: {line!r}")
            out.append({
                "type": "multiple",
                "difficulty": HOP_DIFFICULTY,
                "category": HOP_CATEGORY,
                "question": tidy(fields[0]),
                "correct": tidy(fields[1]),
                "wrong": [tidy(w) for w in fields[2:]],
            })
    if not out:
        sys.exit(f"{path}: found no q(...) entries; did BANK_V1's shape change?")
    return out


# Entities and the classic double-encoded-UTF-8 pairs. Base64 responses should
# carry neither, so either one means the text is damaged upstream.
ENTITY = re.compile(r"&(?:[A-Za-z][A-Za-z0-9]{1,9}|#\d{1,6}|#[xX][0-9A-Fa-f]{1,5});")
MOJIBAKE = ("�", "â€", "Ã©", "Ã¨", "Ã¤", "Ã¶", "Ã¼", "Ã±", "Â°", "Â£", "Ã§")


def broken_reason(q):
    """Why this question is unusable, or None."""
    fields = [q["difficulty"], q["category"], q["question"], q["correct"], *q["wrong"]]
    if any(not f.strip() for f in fields):
        return "blank field"
    if any(c in f for f in fields for c in FORBIDDEN):
        return "tab, newline or control character in a field"
    options = [q["correct"], *q["wrong"]]
    if len(set(options)) != len(options):
        return "duplicate options"
    if len(q["question"]) > MAX_QUESTION:
        return f"question over {MAX_QUESTION} chars"
    if any(len(o) > MAX_OPTION for o in options):
        return f"option over {MAX_OPTION} chars"
    for f in fields:
        if ENTITY.search(f):
            return "HTML entity in the text"
        if any(m in f for m in MOJIBAKE):
            return "mojibake in the text"
    return None


NON_WORD = re.compile(r"[^a-z0-9 ]+")
SPACES = re.compile(r"\s+")


def normalise(question):
    """Lowercase, punctuation stripped, whitespace collapsed: the dedupe key."""
    return SPACES.sub(" ", NON_WORD.sub(" ", question.lower())).strip()


WORDS = re.compile(r"[a-z]+(?:[-'][a-z]+)*")


def blocked_word(q):
    """The first blocklisted word in any field, or None."""
    for field in (q["question"], q["correct"], *q["wrong"]):
        for word in WORDS.findall(field.lower()):
            if word in BLOCKED_WORDS:
                return word
    return None


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    ap = argparse.ArgumentParser()
    ap.add_argument("rawdir", help="directory fetch-trivia.py wrote")
    ap.add_argument("--out", default=os.path.join(here, "out"))
    ap.add_argument("--assets", default=os.path.join(
        here, "..", "..", "android", "app", "src", "main", "assets", "games"),
        help="where the shipped bank goes")
    ap.add_argument("--kotlin", default=os.path.join(
        here, "..", "..", "android", "shared", "src", "commonMain", "kotlin",
        "social", "hop", "data", "Trivia.kt"))
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    stale = re.compile("|".join(STALE_PATTERNS), re.I)
    needs_image = re.compile("|".join(IMAGE_PATTERNS), re.I)

    hop = hop_questions(os.path.abspath(args.kotlin))
    upstream, batches = raw_questions(args.rawdir)
    # Hop's own first, so an upstream copy of the same question is the one
    # dropped as a duplicate and Hop's wording survives.
    incoming = [("hop", q) for q in hop] + [("opentdb", q) for q in upstream]

    drops = {"shape": 0, "broken": 0, "stale": 0, "image": 0, "blocked": 0, "duplicate": 0}
    broken_why, stale_hits, blocked_hits = {}, {}, {}
    kept, seen, hop_kept = [], set(), []
    for origin, q in incoming:
        if q["type"] != "multiple" or len(q["wrong"]) != OPTIONS - 1:
            drops["shape"] += 1
            continue
        if q["correct"] in q["wrong"]:
            drops["broken"] += 1
            broken_why["correct answer also wrong"] = broken_why.get("correct answer also wrong", 0) + 1
            continue
        why = broken_reason(q)
        if why:
            drops["broken"] += 1
            broken_why[why] = broken_why.get(why, 0) + 1
            continue
        m = stale.search(q["question"])
        if m:
            drops["stale"] += 1
            hit = m.group(0).lower()
            stale_hits[hit] = stale_hits.get(hit, 0) + 1
            continue
        if needs_image.search(q["question"]):
            drops["image"] += 1
            continue
        word = blocked_word(q)
        if word:
            drops["blocked"] += 1
            blocked_hits[word] = blocked_hits.get(word, 0) + 1
            continue
        key = normalise(q["question"])
        if key in seen:
            drops["duplicate"] += 1
            continue
        seen.add(key)
        kept.append(q)
        if origin == "hop":
            hop_kept.append(q["question"])

    assert len(hop_kept) == len(hop), (
        f"only {len(hop_kept)} of Hop's {len(hop)} questions survived; "
        "a filter is catching one of them")

    os.makedirs(args.assets, exist_ok=True)
    path = os.path.join(args.assets, "trivia-v2.tsv")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for q in kept:
            row = [q["difficulty"], q["category"], q["question"], q["correct"], *q["wrong"]]
            assert len(row) == 3 + OPTIONS, row
            f.write(SEP.join(row) + "\n")
    size = os.path.getsize(path)
    # The file has to parse back into exactly what went in.
    with open(path, encoding="utf-8") as f:
        rows = [line.rstrip("\n").split(SEP) for line in f]
    assert len(rows) == len(kept) and all(len(r) == 3 + OPTIONS for r in rows), \
        "trivia-v2.tsv does not parse back to one 7-field record per question"

    by_cat, by_diff = {}, {}
    for q in kept:
        by_cat[q["category"]] = by_cat.get(q["category"], 0) + 1
        by_diff[q["difficulty"]] = by_diff.get(q["difficulty"], 0) + 1
    counts = {
        "source": "Open Trivia Database (https://opentdb.com/)",
        "licence": "CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/)",
        "licence_confirmed_at": "https://opentdb.com/api_config.php",
        "raw_batches": len(batches),
        "upstream_questions": len(upstream),
        "hop_questions": len(hop),
        "questions": len(kept),
        "bytes": size,
        "separator": "tab",
        "fields": ["difficulty", "category", "question", "correct", "wrong1", "wrong2", "wrong3"],
        "by_difficulty": dict(sorted(by_diff.items())),
        "by_category": dict(sorted(by_cat.items())),
        "dropped": dict(sorted(drops.items())),
        "dropped_broken_by_reason": dict(sorted(broken_why.items())),
        "dropped_stale_by_phrase": dict(sorted(stale_hits.items())),
        "dropped_blocked_by_word": dict(sorted(blocked_hits.items())),
    }
    with open(os.path.join(args.out, "trivia-counts.json"), "w", encoding="utf-8") as f:
        json.dump(counts, f, indent=2, sort_keys=True, ensure_ascii=False)
        f.write("\n")

    att = os.path.join(args.out, "trivia-ATTRIBUTION.txt")
    with open(att, "w", encoding="utf-8", newline="\n") as f:
        f.write(
            "trivia-v2.tsv holds questions from the Open Trivia Database,\n"
            "https://opentdb.com/, created and maintained by PIXELTAIL GAMES LLC.\n"
            "\n"
            'The site states: "All data provided by the API is available under the\n'
            'Creative Commons Attribution-ShareAlike 4.0 International License."\n'
            "(https://opentdb.com/api_config.php)\n"
            "\n"
            "Licence: CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/\n"
            "\n"
            "The questions were filtered and reformatted by\n"
            "scripts/gamecontent/gen-trivia.py; no question's wording was changed.\n"
            "ShareAlike means this file and any further adaptation of it stay under\n"
            "CC BY-SA 4.0, whatever licence the rest of the app carries.\n"
            "\n"
            "Hop's own 40 questions, from Trivia.kt, are part of the same file and\n"
            "are the app's own work under the app's licence.\n")

    print(f"questions {len(kept):>6}  {size:>9} B  {path}")
    print(f"  from {len(batches)} batches ({len(upstream)} upstream) plus Hop's {len(hop)}")
    print(f"  dropped: " + ", ".join(f"{k} {v}" for k, v in sorted(drops.items())))
    print(f"  difficulty: " + ", ".join(f"{k} {v}" for k, v in sorted(by_diff.items())))
    print(f"  categories: {len(by_cat)}")
    print(f"  all {len(hop)} of Hop's own questions kept")
    print(f"attribution: {att} ({os.path.getsize(att)} B)")


if __name__ == "__main__":
    main()
