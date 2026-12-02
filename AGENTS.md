# repo-hygiene: working rules for every chat (Claude Code and Codex)

<!-- repo-hygiene:start (managed by the repo-hygiene skill; edit the project sections below instead) -->
## Branches, worktrees and merging

GitHub (`sahil4512/glowhome-tv-launcher`) is `origin`, and `main` is the real version. Every change reaches `main` through a pull request.

1. **Start of chat:** read the repo check. Claude Code shows it automatically through the `SessionStart` hook; Codex runs `python3 Tools/git/sweep.py --quiet` itself. If it lists anything under "Ready to clean" or "Needs attention", tell the owner in a line or two before starting new work. Run `python3 Tools/git/sweep.py --apply` only after the owner says yes.
2. **Never work in the main checkout** (`~/Downloads/Aura Tv/public/aura-tv-launcher`). Work in your own worktree branch (Claude Code: tick **Worktree**). `main` only moves by fast-forward to `origin/main`, which `sweep.py` does on its own.
3. **Commit before you stop.** Never end a turn with uncommitted changes in your worktree; use a WIP commit if needed.
4. **Ship through a PR.** Push your branch, then run `gh pr create --base main`. Never merge into `main` locally and never push `main`. The `pre-push` guard blocks it once `sh Tools/git/install-hooks.sh` has been run in the clone.
5. **After merge:** GitHub deletes the remote branch, the app archives the chat, and the next chat's repo check removes the local worktree and branch.
6. **Long-lived branches** that are never merged or cleaned go in `Tools/git/keep.txt`.

## Keep the local folder sorted

The main checkout is a mirror of `origin/main`, so `git status` there should always be empty. Everything you make has one of three homes:

| What | Where | In git? |
|---|---|---|
| Code, assets, docs and evidence worth keeping | its proper folder (see "Where things go" below), committed on your branch | yes |
| Throwaway output: test logs, review renders, screenshots, downloads, temp exports | `.scratch/` inside your worktree | no (ignored; deleted with the worktree) |
| Big files (over ~20 MB), source footage, secrets, keys | outside the repo, or Git LFS by owner decision | never as plain git |

- **Nothing loose in the main checkout.** If the repo check lists untracked files there, tell the owner and let them choose for each: move it to a branch and commit it, move it outside the repo, or delete it.
- **No stray worktrees or clones.** Make worktrees only through the app (or Codex's own location), never by hand in random folders. Never use bare `git stash`; use a WIP commit.
- **Name dated folders `Topic-YYYY-MM-DD`**, so they sort and are easy to find.
- **Before stopping:** commit (or WIP-commit), and if `git status` shows untracked files you didn't mean to keep, move them to `.scratch/`.

## Releases: what shipped, what is waiting, what is in progress

- **A tag marks every release.** When a build is uploaded to a store (or published), tag that exact commit `<track>-X.Y.Z` (for example `ios-1.0.3`, `android-1.0.7`, or `vX.Y.Z` for a single track) and run `git push origin <tag>`. Tracks and the folders they cover are in `Tools/git/tracks.txt`.
- **`python3 Tools/git/status.py`** shows each track's last release, the changes on `main` not released yet, and the open PRs and unfinished branches. Its short form runs at the start of every chat. Run the full form when asked "what's released?" or "what's pending?".
- **`RELEASES.md` holds the notes git can't:** store status, review dates and what changed for players. A PR that changes the product adds a line under **Not released yet**. At release, move those lines under the new version, with its date and status.
<!-- repo-hygiene:end -->

## Where things go

| What | Where |
|---|---|
| The Android app (Kotlin, framework Views) and its unit tests | `app/` |
| Test helper app used by the emulator checks | `testfixture/` |
| Scripts: TV setup, UI/perf/upgrade/redirect checks, TV monitor, keystore | `tools/` |
| Repo check, release status, push guard (the repo-hygiene kit) | `tools/git/` (the kit calls it `Tools/git`; same folder on macOS) |
| README images, promo GIFs, published measurements | `docs/` |
| Published APK checksums (`*.sha256`); the APKs themselves stay local and go on GitHub Releases | `dist/` |
| Release notes per version | `CHANGELOG.md` (full) and `RELEASES.md` (ledger) |
| Personal notes, your own TVs' measurements | `private/`, `reports/` (ignored, never committed) |
| Signing keys, `keystore.properties` | outside git, always |

## Project rules

- **Releases:** bump `versionCode`/`versionName` in `app/build.gradle.kts`, add a `CHANGELOG.md` section, build the signed release APK, publish it on GitHub Releases as `GlowHomeTV.apk` (and `AuraTV.apk` for older links), commit `dist/<apk>.sha256`, and tag the release commit `vX.Y.Z`.
- **This repo is public.** Device lists, IPs, TV measurements of the owner's own TVs stay out of it.
- **Private builds never go to `origin`.** Private branches push only to a private remote.
- **Never install on or launch apps on a real TV** unless the owner asks; test on the emulator. Scripts that touch a TV must stop if it is playing something.
