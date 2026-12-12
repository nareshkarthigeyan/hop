#!/usr/bin/env python3
"""Downloads every multiple-choice question from the Open Trivia Database.

  scripts/gamecontent/fetch-trivia.py RAWDIR [--max-calls N]

RAWDIR must be an empty (or absent) directory outside the repo; the raw API
responses are untrusted data, so they are never committed. Each response is
written verbatim as batch-NNNN.json, plus a meta.json with the fetch log, so
gen-trivia.py can rebuild the data files without the network.

Open Trivia DB data is CC BY-SA 4.0 ("All data provided by the API is
available under the Creative Commons Attribution-ShareAlike 4.0 International
License", https://opentdb.com/api_config.php). No API key is needed.

The API gives one IP a call every 5 seconds (response_code 5 means too fast),
so this sleeps SLEEP seconds between calls and backs off on a 5. A session
token stops the API repeating questions; response_code 4 means the token has
returned every question for the query and the walk is done. Near the end the
API answers "no results" (code 1) rather than a short batch, so the request
size steps down 50 -> 25 -> 10 -> 5 -> 1 before giving up.
"""
import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request

API = "https://opentdb.com/api.php"
TOKEN_API = "https://opentdb.com/api_token.php?command=request"
AMOUNTS = (50, 25, 10, 5, 1)
SLEEP = 5.5  # the published limit is one call per 5 seconds
BACKOFF = 15.0  # after a rate-limit response
RETRIES = 4


def get(url, redact=None):
    """One GET, decoded as JSON. `redact` is replaced in error messages."""
    safe = url.replace(redact, "TOKEN") if redact else url
    for attempt in range(RETRIES):
        try:
            with urllib.request.urlopen(url, timeout=60) as r:
                body = r.read()
            return json.loads(body.decode("utf-8")), body
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as e:
            if attempt == RETRIES - 1:
                raise RuntimeError(f"{safe} failed: {e}") from e
            time.sleep(BACKOFF)
    raise AssertionError("unreachable")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("rawdir", help="directory for the raw responses (outside the repo)")
    ap.add_argument("--max-calls", type=int, default=150,
                    help="stop after this many API calls (default 150)")
    args = ap.parse_args()

    os.makedirs(args.rawdir, exist_ok=True)
    if any(f.startswith("batch-") for f in os.listdir(args.rawdir)):
        sys.exit(f"{args.rawdir} already holds batch-*.json; use an empty directory")

    tok, _ = get(TOKEN_API)
    if tok.get("response_code") != 0 or not tok.get("token"):
        sys.exit(f"token request failed: {tok}")
    token = tok["token"]
    print(f"token acquired, walking up to {args.max_calls} calls", flush=True)

    log = []
    calls = 0
    batches = 0
    questions = 0
    size = 0  # index into AMOUNTS
    while calls < args.max_calls and size < len(AMOUNTS):
        amount = AMOUNTS[size]
        url = f"{API}?amount={amount}&type=multiple&encode=base64&token={token}"
        time.sleep(SLEEP)
        data, body = get(url, redact=token)
        calls += 1
        code = data.get("response_code")
        log.append({"call": calls, "amount": amount, "response_code": code,
                    "results": len(data.get("results") or [])})
        if code == 0:
            batches += 1
            got = len(data["results"])
            questions += got
            path = os.path.join(args.rawdir, f"batch-{batches:04d}.json")
            with open(path, "wb") as f:
                f.write(body)
            print(f"call {calls}: {got} questions (total {questions})", flush=True)
            continue
        if code == 5:  # too fast: wait longer and retry the same size
            print(f"call {calls}: rate limited, backing off {BACKOFF}s", flush=True)
            time.sleep(BACKOFF)
            continue
        if code == 1:  # fewer than `amount` left for this token
            print(f"call {calls}: no results at amount={amount}, stepping down", flush=True)
            size += 1
            continue
        if code == 4:  # token exhausted: every question for the query was returned
            print(f"call {calls}: token exhausted", flush=True)
            break
        sys.exit(f"call {calls}: unexpected response_code {code}: {data}")

    meta = {
        "source": "Open Trivia Database (https://opentdb.com/)",
        "licence": "CC BY-SA 4.0 (https://creativecommons.org/licenses/by-sa/4.0/)",
        "licence_confirmed_at": "https://opentdb.com/api_config.php",
        "query": "amount=<see log>&type=multiple&encode=base64&token=<session token>",
        "fetched_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "calls": calls,
        "batches": batches,
        "questions": questions,
        "log": log,
    }
    with open(os.path.join(args.rawdir, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, indent=2, sort_keys=True)
        f.write("\n")
    print(f"done: {questions} questions in {batches} batches, {calls} calls", flush=True)


if __name__ == "__main__":
    main()
