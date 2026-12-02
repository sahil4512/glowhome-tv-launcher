#!/usr/bin/env python3
"""Release status: what has shipped, what is merged but not released, what is still in progress.

Usage:
  python3 Tools/git/status.py           full report
  python3 Tools/git/status.py --short   a few lines (the SessionStart hook runs this)

Where the facts come from (git and GitHub are the truth; RELEASES.md holds the notes):
  Shipped      the newest release tag of each track: <track>-X.Y.Z (ios-1.0.3, android-1.0.7)
               or vX.Y.Z when the project has a single track. A tag is made when a build is
               uploaded to a store / published, so "tagged" = "released".
  Not released commits on origin/<trunk> that are not in that tag's build (merges skipped; an
               identical cherry-pick counts as released). Tracks can be limited to folders in
               Tools/git/tracks.txt ("ios: ForestFriends/ Packages/"), so a commit counts only for
               the platforms it touches.
  In progress  open pull requests, and local branches with commits that are in no PR.
Every external command has a time limit; it never changes anything.
"""
import json, os, re, subprocess, sys
from pathlib import Path

GIT_TIMEOUT, NET_TIMEOUT = 20, 25
TAG = re.compile(r"^(?:(?P<track>[a-z][a-z0-9_]*)-|v)(?P<ver>\d+(?:\.\d+)*)$")


def run(args, cwd, timeout=GIT_TIMEOUT):
    try:
        p = subprocess.run(args, cwd=cwd, capture_output=True, text=True, timeout=timeout)
    except (subprocess.TimeoutExpired, FileNotFoundError):
        return None
    return p.stdout.strip() if p.returncode == 0 else None


def git(*a, cwd):
    return run(["git", *a], cwd)


def trunk_of(root):
    ref = git("symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD", cwd=root)
    if ref and "/" in ref:
        return ref.split("/", 1)[1]
    for b in ("main", "master"):
        if git("rev-parse", "--verify", "--quiet", f"refs/heads/{b}", cwd=root):
            return b
    return "main"


def tracks_config(here):
    cfg = {}
    f = Path(here) / "Tools/git/tracks.txt"
    if f.exists():
        for line in f.read_text().splitlines():
            line = line.split("#", 1)[0].strip()
            if ":" in line:
                name, paths = line.split(":", 1)
                cfg[name.strip()] = paths.split()
    return cfg


def latest_tags(root):
    """{track: (tag, version tuple, date, commit)} for the newest tag of each track."""
    out = git("for-each-ref", "--format=%(refname:short)\t%(*objectname)%(objectname)\t%(creatordate:short)",
              "refs/tags", cwd=root) or ""
    best = {}
    for line in out.splitlines():
        name, oids, date = line.split("\t")
        m = TAG.match(name)
        if not m:
            continue
        track = m["track"] or "release"
        ver = tuple(int(x) for x in m["ver"].split("."))
        commit = git("rev-parse", f"{name}^{{commit}}", cwd=root)
        if track not in best or ver > best[track][1]:
            best[track] = (name, ver, date, commit)
    return best


def pr_titles(root):
    fake = os.environ.get("SWEEP_PRS_JSON")  # tests only
    if fake:
        return json.loads(Path(fake).read_text())
    out = run(["gh", "pr", "list", "--state", "all", "--limit", "300", "--json",
               "number,title,state,headRefName,isDraft,url,mergedAt"], root, NET_TIMEOUT)
    return json.loads(out) if out else None


def main():
    short = "--short" in sys.argv
    here = git("rev-parse", "--show-toplevel", cwd=os.getcwd())
    if not here:
        return
    root = str(Path(git("rev-parse", "--path-format=absolute", "--git-common-dir", cwd=here)).parent)
    trunk = trunk_of(root)
    base = f"origin/{trunk}" if git("rev-parse", "--verify", "--quiet", f"origin/{trunk}", cwd=root) else trunk
    cfg = tracks_config(here)
    tags = latest_tags(root)
    for t in cfg:  # configured tracks with no tag yet still show
        tags.setdefault(t, None)
    prs = pr_titles(root)

    out = ["Release status (Tools/git/status.py):"]
    if not tags:
        out.append("  No release tags yet. Tag each store upload: git tag -a <track>-X.Y.Z -m '…' && git push origin <tag>")
    for track in sorted(tags):
        t = tags[track]
        paths = cfg.get(track, [])
        if t is None:
            out.append(f"  {track}: nothing released (no {track}-X.Y.Z tag)")
            continue
        name, _, date, commit = t
        on_trunk = git("merge-base", "--is-ancestor", commit, base, cwd=root) is not None
        # Commits on trunk that are not in the tagged build; an identical cherry-pick counts as in.
        log = git("log", "--right-only", "--cherry-pick", "--no-merges", "--format=%h %s",
                  f"{commit}...{base}", "--", *paths, cwd=root) or ""
        lines = [l for l in log.splitlines() if l]
        note = "" if on_trunk else f" (tag is not on {trunk} yet)"
        out.append(f"  {track}: released {name} on {date}{note}; {len(lines)} change(s) on {trunk} not released")
        if not short:
            out += [f"      {l[:100]}" for l in lines[:15]]
            if len(lines) > 15:
                out.append(f"      … {len(lines) - 15} more")

    open_prs = [p for p in prs or [] if p["state"] == "OPEN"]
    pr_heads = {p["headRefName"] for p in prs or []}
    keep = {trunk}
    for kf in {Path(root) / "Tools/git/keep.txt", Path(here) / "Tools/git/keep.txt"}:
        if kf.exists():
            keep |= {l.strip() for l in kf.read_text().splitlines() if l.strip() and not l.startswith("#")}
    local = []
    for b in (git("for-each-ref", "--format=%(refname:short)", "refs/heads", cwd=root) or "").split():
        if b in keep or b in pr_heads:
            continue
        ahead = int(git("rev-list", "--count", f"{base}..{b}", cwd=root) or 0)
        if ahead:
            local.append((b, ahead))
    if prs is None:
        out.append("  In progress: GitHub PR list unavailable (gh offline or signed out)")
    out.append(f"  In progress: {len(open_prs)} open PR(s), {len(local)} branch(es) with commits but no PR")
    if not short:
        out += [f"      PR #{p['number']}{' (draft)' if p.get('isDraft') else ''}: {p.get('title', '')}  [{p['headRefName']}]"
                for p in open_prs]
        out += [f"      {b}: {n} commit(s), no PR" for b, n in local]
        out.append("  Notes per release: RELEASES.md")
    print("\n".join(out))


if __name__ == "__main__":
    try:
        main()
    except Exception as e:  # never break session start
        print(f"Release status failed: {e}")
