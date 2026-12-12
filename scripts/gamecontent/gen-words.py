#!/usr/bin/env python3
"""Builds Hop Words' two word lists from a SCOWL checkout. No network.

  scripts/gamecontent/gen-words.py SCOWLDIR [--out DIR] [--assets DIR]
                                            [--max-size 80] [--answer-max-size 35]

SCOWLDIR is the unpacked distribution from fetch-scowl.sh (the directory that
holds final/, misc/ and Copyright). The lists the app ships go into --assets
(default android/app/src/main/assets/games), under the names content 2 reads:

  hopwords-valid-v2.txt    every word the game accepts as a guess, one per line
  hopwords-answers-v2.txt  the daily answers, a subset of the valid list

The rest goes into --out (default scripts/gamecontent/out) and is not packaged:

  words-counts.json      counts and the knobs this run used
  words-ATTRIBUTION.txt  the licence text that has to ship with the lists

The -v2 in a name is a promise: content 2's cards play these bytes. Different
lists are content 3, with their own files and their own card id, because two
phones holding one card have to agree on the word. Rerunning this script must
reproduce the committed files exactly; if it would not, it is a new version.

Rerunning on the same SCOWLDIR with the same flags gives byte-identical
output; every rule below is code here, never a hand edit to the output.

Sources inside the distribution
  final/<category>-words.<size> only. SCOWL keeps proper names in separate
  final/*-proper-names.* files, which this never reads, and every name in
  them is capitalised, so the [a-z]{5} filter is a second guarantee. The
  abbreviations, contractions and upper sub-categories are skipped too.
  misc/{offensive,profane}.* are SCOWL's own taboo-word lists, used as part
  of the answer blocklist.

Size knobs
  SCOWL sizes run 10 (the 1000 commonest words) to 95, "larger numbers
  meaning less common words". --max-size 80 is what reaches the 8k-13k valid
  guesses a word game wants; sizes 70 and below total only ~6.7k. Note that
  size 80 is the first size to include the UK Advanced Cryptics Dictionary,
  whose licence asks that its notice be "prominently displayed and the text
  of this document must be included verbatim" - so with --max-size 80 the
  attribution file carries that document and the app has to ship it.
  --max-size 70 drops it (and ~4.7k crossword-obscure guesses) instead.
  --answer-max-size 35 is SCOWL's "recommended small size": common enough
  that every answer is a word a player knows.
"""
import argparse
import json
import os
import re
import sys

# SCOWL spelling categories to read for guesses. english is the shared core;
# american and british (plus british_z's -ize forms, canadian, and the
# variant_N lists of accepted alternative spellings) mean no reasonable guess
# on either side of the Atlantic is rejected.
GUESS_CATEGORIES = ("english", "american", "british", "british_z", "canadian",
                    "variant_1", "variant_2", "variant_3")
# Answers come from the mainstream spellings only. The variant, british_z and
# canadian categories hold accepted alternatives, which is right for a guess
# and wrong for the answer of the day: at size 35 they add 77 five-letter
# words and almost all of them are archaic or dialect spellings (altho, ameba,
# brusk, chapt, clipt, curst, gnawn, sirup, vizor, wooly, zombi) or Latin
# plurals (abaci, celli, croci, aurae, podia, recta). None of the words Hop
# ships today comes only from them.
ANSWER_CATEGORIES = ("english", "american", "british")
SIZES = (10, 20, 35, 40, 50, 55, 60, 70, 80, 95)
LENGTH = 5
# SCOWL's own taboo lists, strongest first. All four are used.
TABOO_LISTS = ("offensive.1", "offensive.2", "profane.1", "profane.3")

# Answers are a cheerful daily puzzle, so anything grim, clinical, violent or
# crude is out even when it is a perfectly common word. Every entry is a
# 5-letter word this script refuses to use as the answer of the day, grouped
# by why, so the rule is auditable by reading it. These stay legal guesses;
# only the answer list is filtered. SCOWL's own misc/{offensive,profane}.*
# lists cover slurs and swearing and are applied on top of this.
BLOCKED_ANSWERS = frozenset("""
    ashes bleed bones burnt crypt drown dying grave grief mourn slain tombs
    choke wreck death skull noose widow ghoul dirge corps smote
    abuse armed arson blade blast bombs brawl brute clash crush fatal feuds
    fight gangs knife lynch punch raids rifle shoot shots slash smash spear
    stabs sword troop whips wound beats bully siege slave slurs shell
    smite wreak unman abhor abort snarl spurn venom junta lurid
    ached aches acute boils burns colic cough cramp cysts fever fetus feces
    germs gouty hurts leech lumps mange nasal palsy polio pukes rabid rehab
    scabs scars slime sores spasm stung swell toxic toxin tumor ulcer vomit
    warts fatty obese virus worms drugs opium dopes detox crack
    enema leper retch sinus uteri polyp mangy serum udder fetid acrid
    louse lousy
    bowel butts colon groin mucus penis pubes sperm spunk sweat thigh urine
    vulva wombs bosom belch burps farts gonad labia navel ovary piles poops
    snots stool turds arses boobs loins
    balls bimbo booty cocks dicks dildo erect harem horny kinky lusts lusty
    mated nudes porno pubic randy sexed sexes sluts studs titty tramp twats
    whore naked groom semen pussy raped taint bawdy buxom prick flesh
    bigot nazis sissy bitch dyked fagot macho
    agony angst booze bribe crime cruel curse demon devil dread drunk fraud
    gross guilt hates hells idiot jails liars loser lying moron nasty pains
    pimps rapes satan scams scare scorn shame slums sneer spite steal stink
    stole swear theft thief trash trial upset wrath wrong dumps crazy creep
    filth fears freak shady sorry tears weird worst cheat booed jeers preys
    crone hobos spook tryst pagan junky queer panic
    felon filch shrew prude scowl scold scoff slosh murky madam psych
    booby dunce ninny yokel fogey pokey dwarf
""".split())
# Real words that make a poor daily puzzle rather than an unpleasant one:
# slang contractions, archaic or dialect forms, inflections of three-letter
# stems that no one thinks of as words, and the three words a player reads as
# a name (harry, peter, roman) even though SCOWL lists them as common nouns.
# Kept separate from BLOCKED_ANSWERS so the two judgements can be argued with
# separately. Still legal guesses.
AWKWARD_ANSWERS = frozenset("""
    dunno gimme gonna kinda lemme sorta wanna mamma momma miaow
    appal baulk payed trued weest tepee whirr whizz haler halon
    genii radii maria fungi larva algae cacti
    unsay upend sunup offed outed viced sizer liker dimer edger rared
    acing aping awing axing cuing eking eying owing ruing suing vying
    bayed cawed cooed egged ebbed guyed gybed hayed jawed jibed gibed
    mooed oared payer towed toyed wooed wowed sewed sowed lowed cowed
    apter baser barer coyer gayer muter nuder rifer sorer viler rawer
    shyer slier slyer wryer laxer sizer gaged duded
    slily drily gayly hotly aptly amply nobly
    ashed fiche letup multi pends bused
    harry peter roman
""".split())
# An entry of the wrong length would silently never match anything.
_BAD = sorted(w for w in BLOCKED_ANSWERS | AWKWARD_ANSWERS
              if not re.fullmatch(r"[a-z]{%d}" % LENGTH, w))
assert not _BAD, f"blocklist entries must be 5 lowercase letters: {_BAD}"


def read_list(path):
    """One SCOWL file. They are Latin-1; accented forms exist and get filtered."""
    with open(path, encoding="iso-8859-1") as f:
        return [line.strip() for line in f]


def scowl_words(final_dir, categories, max_size, length):
    """Every <category>-words.<size <= max_size> entry of exactly `length` a-z."""
    pat = re.compile(r"[a-z]{%d}" % length)
    out = set()
    seen_files = []
    for cat in categories:
        for size in SIZES:
            if size > max_size:
                continue
            path = os.path.join(final_dir, f"{cat}-words.{size}")
            if not os.path.exists(path):
                continue
            seen_files.append(os.path.basename(path))
            out.update(w for w in read_list(path) if pat.fullmatch(w))
    if not seen_files:
        sys.exit(f"no <category>-words.<size> files in {final_dir}; wrong directory?")
    return out, sorted(seen_files)


def scowl_taboo(misc_dir):
    """SCOWL's own slur and profanity lists, lowercased."""
    out = set()
    for name in TABOO_LISTS:
        path = os.path.join(misc_dir, name)
        if not os.path.exists(path):
            sys.exit(f"{path} missing; SCOWL's taboo lists are part of the blocklist")
        out.update(w.lower() for w in read_list(path) if w)
    return out


def kotlin_answers(path):
    """The words in HopWords.ANSWERS_V1, content 1's frozen list."""
    src = open(path, encoding="utf-8").read()
    m = re.search(r'val ANSWERS_V1\s*:\s*List<String>\s*=\s*"""(.*?)"""', src, re.S)
    if not m:
        sys.exit(f"could not find the ANSWERS_V1 \"\"\"...\"\"\" block in {path}")
    pat = re.compile(r"[a-z]{%d}" % LENGTH)
    words = [w for w in m.group(1).split() if pat.fullmatch(w)]
    return list(dict.fromkeys(words))


def is_inflection(word, stems):
    """True for a plural or third-person verb form of a shorter word.

    `stems` maps length to the set of SCOWL words of that length. -ss endings
    (chess, grass, press) are not plurals and never match.
      walks -> walk,  boxes -> box,  flies -> fly
    """
    if word.endswith("ss"):
        return False
    if word.endswith("ies") and word[:-3] + "y" in stems[len(word) - 2]:
        return True
    if word.endswith("es") and word[:-2] in stems[len(word) - 2]:
        return True
    if word.endswith("s") and word[:-1] in stems[len(word) - 1]:
        return True
    return False


def write_lines(path, words):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for w in words:
            f.write(w + "\n")
    return os.path.getsize(path)


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    ap = argparse.ArgumentParser()
    ap.add_argument("scowldir", help="unpacked SCOWL (holds final/, misc/, Copyright)")
    ap.add_argument("--out", default=os.path.join(here, "out"))
    ap.add_argument("--assets", default=os.path.join(
        here, "..", "..", "android", "app", "src", "main", "assets", "games"),
        help="where the shipped lists go")
    ap.add_argument("--max-size", type=int, default=80, help="largest SCOWL size for guesses")
    ap.add_argument("--answer-max-size", type=int, default=35, help="largest SCOWL size for answers")
    ap.add_argument("--kotlin", default=os.path.join(
        here, "..", "..", "android", "shared", "src", "commonMain", "kotlin",
        "social", "hop", "data", "HopWords.kt"))
    args = ap.parse_args()

    final_dir = os.path.join(args.scowldir, "final")
    misc_dir = os.path.join(args.scowldir, "misc")
    os.makedirs(args.out, exist_ok=True)
    version = open(os.path.join(args.scowldir, "VERSION"), encoding="utf-8").read().strip()

    valid, files = scowl_words(final_dir, GUESS_CATEGORIES, args.max_size, LENGTH)
    upstream_valid = len(valid)

    # The words Hop ships today are the floor: every one stays an answer, so
    # every one has to be a legal guess too, even if SCOWL lacks it.
    existing = kotlin_answers(os.path.abspath(args.kotlin))
    missing_from_upstream = sorted(w for w in existing if w not in valid)
    valid |= set(existing)

    # Stems for the plural rule, from every size and category so "walks" is
    # caught even when "walk" is commoner than the answer cutoff.
    stems = {n: scowl_words(final_dir, GUESS_CATEGORIES, max(SIZES), n)[0]
             for n in (3, 4)}

    candidates, _ = scowl_words(final_dir, ANSWER_CATEGORIES, args.answer_max_size, LENGTH)
    taboo = scowl_taboo(misc_dir)
    rest = set(candidates)
    drop_inflection = {w for w in rest if is_inflection(w, stems)}
    rest -= drop_inflection
    drop_taboo = {w for w in rest if w in taboo}
    rest -= drop_taboo
    drop_blocked = {w for w in rest if w in BLOCKED_ANSWERS}
    rest -= drop_blocked
    drop_awkward = {w for w in rest if w in AWKWARD_ANSWERS}
    answers = rest - drop_awkward

    # Hop's current answers survive whatever the filters say, but a clash
    # between a filter and the shipped list is a thing to look at.
    clash = sorted(set(existing)
                   & (drop_taboo | drop_blocked | drop_awkward | drop_inflection))
    answers |= set(existing)

    valid = sorted(valid)
    answers = sorted(answers)
    pat = re.compile(r"[a-z]{%d}" % LENGTH)
    assert all(pat.fullmatch(w) for w in valid), "a valid word is not 5 lowercase letters"
    assert all(pat.fullmatch(w) for w in answers), "an answer is not 5 lowercase letters"
    assert set(answers) <= set(valid), "an answer is not in the valid list"
    assert len(set(valid)) == len(valid) and len(set(answers)) == len(answers), "duplicates"
    assert all(w in answers for w in existing), "an answer Hop ships today was dropped"

    os.makedirs(args.assets, exist_ok=True)
    valid_path = os.path.join(args.assets, "hopwords-valid-v2.txt")
    answers_path = os.path.join(args.assets, "hopwords-answers-v2.txt")
    counts = {
        "source": f"SCOWL {version} (http://wordlist.aspell.net/), Kevin Atkinson",
        "licence": "BSD-style; see words-ATTRIBUTION.txt",
        "guess_categories": list(GUESS_CATEGORIES),
        "answer_categories": list(ANSWER_CATEGORIES),
        "files_read": files,
        "max_size": args.max_size,
        "answer_max_size": args.answer_max_size,
        "valid": len(valid),
        "valid_from_upstream": upstream_valid,
        "valid_bytes": write_lines(valid_path, valid),
        "answers": len(answers),
        "answer_candidates": len(candidates),
        "answers_bytes": write_lines(answers_path, answers),
        "dropped_inflection": len(drop_inflection),
        "dropped_scowl_taboo": len(drop_taboo),
        "dropped_blocklist": len(drop_blocked),
        "dropped_awkward": len(drop_awkward),
        "existing_answers": len(existing),
        "existing_missing_from_upstream": missing_from_upstream,
        "existing_clashing_with_a_filter": clash,
    }
    with open(os.path.join(args.out, "words-counts.json"), "w", encoding="utf-8") as f:
        json.dump(counts, f, indent=2, sort_keys=True)
        f.write("\n")

    # Everything the licences ask to travel with the lists, verbatim.
    att = os.path.join(args.out, "words-ATTRIBUTION.txt")
    with open(att, "w", encoding="utf-8", newline="\n") as f:
        f.write("Hop Words' word lists are built from SCOWL (Spell Checker Oriented\n"
                f"Word Lists) release {version} by Kevin Atkinson,\n"
                "http://wordlist.aspell.net/. SCOWL's own copyright and permission\n"
                "notice follows verbatim and has to ship with the lists.\n"
                "\n" + "=" * 70 + "\n\n")
        with open(os.path.join(args.scowldir, "Copyright"), encoding="iso-8859-1") as c:
            f.write(c.read())
        if args.max_size >= 80:
            ukacd = os.path.join(args.scowldir, "r", "ukacd", "readme.txt")
            f.write("\n" + "=" * 70 + "\n\n"
                    "SCOWL size 80 includes the UK Advanced Cryptics Dictionary, whose\n"
                    "licence asks that its notice be prominently displayed and that the\n"
                    "text of its document be included verbatim. It follows. Rerun this\n"
                    "script with --max-size 70 to build lists that do not use it.\n"
                    "\n" + "=" * 70 + "\n\n")
            with open(ukacd, encoding="iso-8859-1") as c:
                f.write(c.read())

    print(f"valid   {len(valid):>6}  {counts['valid_bytes']:>8} B  {valid_path}")
    print(f"answers {len(answers):>6}  {counts['answers_bytes']:>8} B  {answers_path}")
    print(f"dropped from {len(candidates)} candidates: inflection {len(drop_inflection)}, "
          f"SCOWL taboo {len(drop_taboo)}, blocklist {len(drop_blocked)}, "
          f"awkward {len(drop_awkward)}")
    print(f"Hop's {len(existing)} shipped answers all kept; "
          f"{len(missing_from_upstream)} were missing from SCOWL: {missing_from_upstream}")
    if clash:
        print(f"shipped answers a filter would have dropped: {clash}")
    print(f"attribution: {att} ({os.path.getsize(att)} B)")


if __name__ == "__main__":
    main()
