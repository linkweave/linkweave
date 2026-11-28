---
name: babysit-mr
description: Land a Gitea merge request in the linkweave repo end to end — branch from main, run the pre-push gates, open the MR with tea, watch the in-place pi-code-review comment, answer findings, merge on a clean review, and check the Gitea Actions runs. Use when the user asks to babysit, watch, land or merge an MR, or to check an MR's review or CI.
---

# Babysit an MR (linkweave)

Gitea lives at `git.markushofstetter.com`, repo `dividbzero/linkweave`. Use `tea` and the REST API through `tea api`. Do not use `gh`.

Everything below is what it took to land MR #133 (session-expiry fix). Each step lists the mistake that step guards against.

## 1. Branch from main

- Create the branch from `main`, not from the checked-out branch. A feature branch carries its unrelated commits into the MR. Check with `git log --oneline main..HEAD` before pushing; the MR should contain only your commits.
- `git checkout -b <type>/<slug> main` keeps uncommitted changes, but it removes tracked files that exist only on the old branch. If the dev stack runs from this checkout, tell the user first.

## 2. Gates before pushing

Frontend (`frontend/`):
- `pnpm run check` (type-check, lint, fallow dead-code). Must pass.
- `pnpm exec vitest run` (full unit suite).
- `pnpm run build`.
- E2E: `pnpm exec playwright test <specs> --project=chromium`. Needs the backend on 8443 and Vite on 5173. Install the browser once with `pnpm exec playwright install chromium`.

API (`api/`):
- `./mvnw -o test-compile`, then `./mvnw -o test -Dtest=<Class>`, then `./mvnw -o package -DskipTests`.

Rules:
- Assume the dev servers are running (CLAUDE.md). Do not start them yourself. If they are down, say so, and treat CI as the e2e source of truth (step 8).
- For a regression test, check that it fails without the fix: revert the fix in place, run the test, then restore the file from a copy you kept in the scratchpad.
- fallow's `private-type-leaks` rule requires exporting any type that an exported function's signature uses. Export the type rather than trying to hide it.
- `pnpm exec` can realign `node_modules` to the `package.json` pins. After running it, `git status` should show only the files you meant to change.

## 3. Commit and push

- Stage explicit paths. Never `git add .`. Untracked files that the change did not create, such as `.claude/skills/hermes-*`, are not part of the MR; check `git status` before staging. `.playwright-mcp/` is gitignored.
- End the commit message with the `Co-Authored-By:` line that the session's attribution rule gives. Do not copy a model name from an earlier commit.
- `git push -u origin <branch>`.

## 4. Open the MR

- Write the description to a file, then run `tea pulls create --head <branch> --base main --title "<conventional title>" --description-file <file>`.
- End the description with `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
- Sections that worked: Summary, Changes, Not changed, Testing. Under Testing, say what was not verified and why. A reviewer reads that section first.
- To change the description afterwards: build `{"body": ...}` as JSON with Python, then `tea api -X PATCH repos/dividbzero/linkweave/pulls/<n> -d @<file>`.

## 5. Watch the review

- The reviewer is the `pi-code-review` bot. It posts ONE issue comment, marked `<!-- pi-code-review -->`, and EDITS that comment on every run. It does not post new comments.
- Lesson: a watcher that only looks for new comment ids missed the updated review for about 40 minutes. Use the bundled script instead:
  - `python3 .claude/skills/babysit-mr/scripts/poll_review.py <n> --once` prints the current state.
  - `python3 .claude/skills/babysit-mr/scripts/poll_review.py <n>` blocks until the review changes, then prints one `REVIEW id=… verdict=… updated=…` line. Run it with the Monitor tool and `timeout_ms` 1800000. When the monitor expires, check the MR once by hand and re-arm.
- The verdict is in the body as `Verdict: Approve` or `**Request Changes**`. Read the findings above the `<details>` block.
- The review reflects the head it was run on. Compare its `updated_at` with your last push before acting on a finding. A review of an older head can describe bugs you have already fixed. Lesson: MR #133's first review described the race I had already fixed in the next commit.

## 6. Answer the findings

Reviews are input, not orders. You may push back on any finding, and you should when the finding is wrong, stale, or conflicts with a gate or the design.

For each finding, pick one:
- **Fix it.** Use this for real defects and cheap, low-risk findings. Add a test if the behaviour changes, run the gates, then push.
- **Push back.** Use this when the finding is wrong, already fixed in a later commit, based on an old head, or would break a gate. Example: a suggestion to un-export a type that fallow requires. Give the reason and the evidence (file, line, gate output) in the reply.
- **Ask the user.** Use this when you are very uncertain whether the finding is correct, or when the fix is a design decision that belongs to the user. Post your question to the user first, and reply on the MR only after they answer.
- **Skip a nitpick.** Style-only and cosmetic findings are at your discretion. Skip them without a fix, and say in the status reply that you skipped them.

Then:
- After pushing, post one status comment that lists every finding and its status: fixed, pushed back (with reason), asked, or skipped. Use `tea comments <n> "$(cat <file>)"`.
- Say which checks were not re-run, and why.

## 7. Merge rule

- Merge when the latest review has no critical findings and no actionable warnings. Suggestions do not block a merge.
- A finding you pushed back on counts as resolved once your reply gives a reason. Do not hold the merge for the reviewer to agree.
- A finding you are unsure about blocks the merge until the user has answered.
- Before merging, check the MR state with `tea api repos/dividbzero/linkweave/pulls/<n>`. You need `state` open, `mergeable` true, and `head.sha` equal to the commit you reviewed.
- Merge with `tea api -X POST repos/dividbzero/linkweave/pulls/<n>/merge -d '{"Do":"merge"}'`. Confirm `merged: true` afterwards.
- Stop the poller once the MR is merged.
- Only merge without a green e2e run if the user has said to. Otherwise wait for it or ask.

## 8. Check CI

- CI is Gitea Actions, in `.gitea/workflows/`. `.github/` holds only `build-desktop.yml`.
- List runs with `tea api "repos/dividbzero/linkweave/actions/runs?limit=12"`. Each run has `path`, such as `e2e.yml@refs/pull/<n>/head` for PR runs or `e2e.yml@refs/heads/main` for pushes, plus `head_sha` and `status`/`conclusion`.
- Look at the jobs with `tea api repos/dividbzero/linkweave/actions/runs/<id>/jobs`. For e2e, check the step named "Run e2e (Chromium)", not just the run status.
- A run on a superseded head is `cancelled`. Only the run for the head you merged is the one that counts.
- Lesson: I told the user the e2e suite had not run, but it had run in Gitea Actions. Check CI before you report a verification gap.
- After a merge, watch the `main` runs and report any that fail.

## 9. Report to the user

Include:
- The MR number and link, and the review verdict.
- Each CI workflow's result, with run ids.
- Anything not verified, and why.
- The state of the local checkout (which branch it is on).

## Reference: landing MR #133

The flow ran in this order: branch from main, gates, MR, a review that described a race the next commit had already fixed, a status reply, a polling watcher that missed the in-place edit, an Approve verdict, a description update, a merge, and CI results that were already green on the PR head.
