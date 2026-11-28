#!/usr/bin/env python3
"""Watch a Gitea merge request for the automated review.

The pi-code-review bot edits ONE issue comment in place on every run, so a new
comment id never appears. The signal is a change to the marked comment's
updated_at (or a new marked comment). Watching only for new ids misses every
update after the first review.

Usage:
  poll_review.py <pr-number> --once          print the current review state and exit
  poll_review.py <pr-number> [--interval 60] block until the review changes, then print one line and exit

Output (one line, then exit 0):
  REVIEW id=<id> verdict=<Approve|Request Changes|Comment|unknown> updated=<timestamp>

Requires `tea` logged in to the repo's Gitea. Stdlib only.
"""

import argparse
import json
import re
import subprocess
import sys
import time

REPO = "repos/dividbzero/linkweave"
MARKER = "pi-code-review"
VERDICT = re.compile(r"verdict\W*(approve|request changes|comment)", re.IGNORECASE)


def comments(pr: int) -> list[dict]:
    out = subprocess.run(
        ["tea", "api", f"{REPO}/issues/{pr}/comments"],
        capture_output=True,
        text=True,
        check=True,
    ).stdout
    return json.loads(out or "[]")


def review_state(pr: int) -> dict[int, tuple[str, str]]:
    """Map id -> (updated_at, verdict) for every review comment on the PR."""
    state = {}
    for c in comments(pr):
        if MARKER not in c["body"]:
            continue
        m = VERDICT.search(c["body"])
        verdict = m.group(1).title() if m else "unknown"
        state[c["id"]] = (c["updated_at"], verdict)
    return state


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("pr", type=int)
    ap.add_argument("--once", action="store_true")
    ap.add_argument("--interval", type=int, default=60)
    args = ap.parse_args()

    if args.once:
        for cid, (updated, verdict) in sorted(review_state(args.pr).items()):
            print(f"REVIEW id={cid} verdict={verdict} updated={updated}")
        return 0

    baseline = review_state(args.pr)
    while True:
        time.sleep(args.interval)
        try:
            current = review_state(args.pr)
        except (subprocess.CalledProcessError, json.JSONDecodeError) as e:
            print(f"poll error (retrying): {e}", file=sys.stderr, flush=True)
            continue
        for cid, (updated, verdict) in sorted(current.items()):
            if baseline.get(cid, (None, None))[0] != updated:
                print(f"REVIEW id={cid} verdict={verdict} updated={updated}", flush=True)
                return 0


if __name__ == "__main__":
    sys.exit(main())
