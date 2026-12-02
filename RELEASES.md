# Releases: what has shipped, what is waiting, what is in progress

The live picture comes from git and GitHub: `python3 Tools/git/status.py`. It also runs (short form) at the start of every chat. This file holds the notes git can't: store status, review dates and the user-facing summary.

GlowHome TV ships as a signed APK on GitHub Releases (sideloaded; not on any app store). The full notes for each version are in `CHANGELOG.md`; the published APK checksums are in `dist/*.sha256`.

**How to keep it current (every chat):**
1. A PR that changes the product adds a line under **Not released yet**.
2. When a build is uploaded or published: move those lines under a new version heading with the date and status, tag the commit (`<track>-X.Y.Z` or `vX.Y.Z`) and run `git push origin <tag>`.
3. When the store status changes (in review → approved → live), update that version's **Status**.

## Not released yet

- (nothing yet)

## Released

| Version | Date | Tag | Status | What changed |
|---|---|---|---|---|
| 0.8.3 | 2026-12-02 | v0.8.3 | GitHub Release (latest) | Video clips in the screensaver, fresher photos, Back fix for remapped buttons |
| 0.8.2 | 2026-11-29 | v0.8.2 | GitHub Release | Home button fix for Fire OS 8 (needs overlay access) |
| 0.8.1 | 2026-11-27 | v0.8.1 | GitHub Release | Hide Amazon Home while switching |
| 0.8.0 | 2026-11-27 | v0.8.0 | GitHub Release | Kids mode and Remote Buttons |
| 0.7.0 | 2026-11-24 | v0.7.0 | GitHub Release | Aura TV renamed GlowHome TV |
| 0.6.7 | 2026-11-23 | v0.6.7 | GitHub Release | Asks to become your home screen |
| 0.6.6 | 2026-11-23 (changelog: 2026-11-08) | v0.6.6 | GitHub Release | Simpler settings, TV settings one press away, per-TV tuning; first public release |
| 0.3.1 – 0.6.5 | 2026-10-14 to 2026-11-08 | none | unknown: built before the public repo, never published here | See `CHANGELOG.md` |
