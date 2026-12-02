#!/usr/bin/env python3
"""Start-of-chat repo check: find merged, stale and unfinished branches/worktrees.

Usage:
  python3 Tools/git/sweep.py            full report
  python3 Tools/git/sweep.py --quiet    short report, silent when there is nothing to do
                                        (the SessionStart hook runs this)
  python3 Tools/git/sweep.py --apply    remove Done worktrees/branches and stale Empty ones

Buckets for every local branch (and its worktree, if any):
  Done             its PR merged on GitHub (and nothing was added after), or it was merged
                   into main some other way; worktree clean.            --apply removes it.
  Empty            no commits of its own and no PR (a chat that hasn't committed yet).
                   --apply removes it only when the worktree is untouched for STALE_DAYS.
  Needs attention  uncommitted changes, commits not in main without a merged PR, an open PR,
                   or a PR closed without merging. Never touched.
  Keep             the default branch (main/master) and Tools/git/keep.txt. Never touched.

Safety: never --force, never reset/stash; the worktree this runs in is never removed;
`git branch -D` only for a branch whose merged PR head equals the branch tip (squash merges).
Every external command has a time limit.
"""
import json, os, subprocess, sys, time
from pathlib import Path

STALE_DAYS = 3
GIT_TIMEOUT, NET_TIMEOUT = 20, 25


def run(args, cwd=None, timeout=GIT_TIMEOUT, check=False):
    try:
        p = subprocess.run(args, cwd=cwd, capture_output=True, text=True, timeout=timeout)
    except (subprocess.TimeoutExpired, FileNotFoundError) as e:
        if check:
            raise RuntimeError(f"{' '.join(args)}: {e}")
        return None
    if check and p.returncode != 0:
        raise RuntimeError(f"{' '.join(args)}: {p.stderr.strip()}")
    return p


def git(*args, cwd, **kw):
    p = run(["git", *args], cwd=cwd, **kw)
    return p.stdout.strip() if p and p.returncode == 0 else None


def default_branch(root):
    """origin's default branch if known, else main, else master."""
    ref = git("symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD", cwd=root)
    if ref and "/" in ref:
        return ref.split("/", 1)[1]
    for b in ("main", "master"):
        if git("rev-parse", "--verify", "--quiet", f"refs/heads/{b}", cwd=root):
            return b
    return "main"


def main_checkout(start):
    common = git("rev-parse", "--path-format=absolute", "--git-common-dir", cwd=start)
    if not common:
        sys.exit(0)  # not a git repo: nothing to say
    return str(Path(common).parent)


def worktrees(root):
    out, cur = [], {}
    for line in (git("worktree", "list", "--porcelain", cwd=root) or "").splitlines() + [""]:
        if not line:
            if cur:
                out.append(cur)
            cur = {}
        elif line.startswith("worktree "):
            cur["path"] = line[9:]
        elif line.startswith("branch refs/heads/"):
            cur["branch"] = line[18:]
        elif line == "detached":
            cur["detached"] = True
        elif line.startswith("prunable"):
            cur["prunable"] = True
    return out


def pull_requests(root):
    """Latest PR per head branch: {branch: {state, number, url, headRefOid}}; None if unknown."""
    fake = os.environ.get("SWEEP_PRS_JSON")  # tests only
    if fake:
        data = json.loads(Path(fake).read_text())
    else:
        p = run(["gh", "pr", "list", "--state", "all", "--limit", "300", "--json",
                 "headRefName,state,number,url,headRefOid"], cwd=root, timeout=NET_TIMEOUT)
        if not p or p.returncode != 0:
            return None
        data = json.loads(p.stdout or "[]")
    prs = {}
    for pr in sorted(data, key=lambda x: x["number"]):
        prs[pr["headRefName"]] = pr  # highest number wins
    return prs


def age_days(path):
    """Days since anything in the worktree's own git dir or top level changed."""
    gitdir = git("rev-parse", "--absolute-git-dir", cwd=path)
    stamps = []
    for p in [Path(gitdir or path) / n for n in ("HEAD", "index", "logs/HEAD")] + [Path(path)]:
        try:
            stamps.append(p.stat().st_mtime)
        except OSError:
            pass
    return (time.time() - max(stamps)) / 86400 if stamps else 0


def classify(root, here, keep, prs, base):
    wts = worktrees(root)
    by_branch = {w["branch"]: w for w in wts if "branch" in w}
    first_parent = set((git("rev-list", "--first-parent", base, cwd=root) or "").split())
    rows = []
    for b in (git("for-each-ref", "--format=%(refname:short)", "refs/heads", cwd=root) or "").split():
        wt = by_branch.get(b)
        r = {"branch": b, "wt": wt["path"] if wt else None, "why": ""}
        tip = git("rev-parse", b, cwd=root)
        r["tip"] = tip
        r["current"] = bool(wt and Path(wt["path"]).resolve() == Path(here).resolve())
        # Measure age first: `git status` below refreshes the index and would reset it.
        wt_age = age_days(wt["path"]) if wt and not wt.get("prunable") else None
        dirty = 0
        if wt and not wt.get("prunable"):
            st = git("status", "--porcelain", cwd=wt["path"])
            dirty = len(st.splitlines()) if st else 0
        r["dirty"] = dirty
        ahead = int(git("rev-list", "--count", f"{base}..{b}", cwd=root) or 0)
        r["ahead"] = ahead
        pr = (prs or {}).get(b)
        r["pr"] = pr
        if b in keep:
            r["bucket"] = "keep"
            if dirty and not (wt and Path(wt["path"]).resolve() == Path(root).resolve()):
                # still never cleaned, but unsaved work is worth a mention (the main
                # checkout has its own line below)
                r["bucket"], r["why"] = "attention", f"kept branch with {dirty} uncommitted file(s)"
        elif dirty:
            r["bucket"], r["why"] = "attention", f"{dirty} uncommitted file(s)"
        elif pr and pr["state"] == "MERGED" and pr["headRefOid"] == tip:
            r["bucket"], r["why"] = "done", f"PR #{pr['number']} merged"
        elif pr and pr["state"] == "OPEN":
            r["bucket"], r["why"] = "attention", f"PR #{pr['number']} open"
        elif ahead:
            if pr and pr["state"] == "MERGED":
                r["bucket"], r["why"] = "attention", f"{ahead} commit(s) added after PR #{pr['number']} merged"
            elif pr and pr["state"] == "CLOSED":
                r["bucket"], r["why"] = "attention", f"PR #{pr['number']} closed without merging"
            else:
                r["bucket"], r["why"] = "attention", f"{ahead} commit(s) not in main, no PR"
        elif tip in first_parent:
            # Points at a main commit: a chat that hasn't committed (or a fast-forward).
            r["bucket"] = "empty"
            if wt:
                r["age"] = wt_age or 0
                r["why"] = f"no commits, untouched {r['age']:.1f} days"
            else:
                r["age"], r["why"] = 999, "no commits, no worktree"
        else:
            r["bucket"], r["why"] = "done", "merged into main"
        rows.append(r)
    extra = [w for w in wts if w.get("detached") or w.get("prunable")]
    return rows, extra


def main_state(root, base, trunk):
    st = git("status", "--porcelain", cwd=root) or ""
    lines = st.splitlines()
    untracked = [l[3:] for l in lines if l.startswith("??")]
    modified = [l[3:] for l in lines if not l.startswith("??")]
    branch = git("branch", "--show-current", cwd=root)
    behind = int(git("rev-list", "--count", f"{trunk}..{base}", cwd=root) or 0) if base != trunk else 0
    return {"branch": branch, "untracked": untracked, "modified": modified, "behind": behind}


def apply(root, here, rows, extra, keep):
    did = []
    for r in rows:
        b = r["branch"]
        if b in keep:
            continue
        removable = r["bucket"] == "done" or (r["bucket"] == "empty" and r.get("age", 0) >= STALE_DAYS)
        if not removable or r["current"]:
            continue
        if r["wt"]:
            p = run(["git", "worktree", "remove", r["wt"]], cwd=root)
            if not p or p.returncode != 0:
                did.append(f"skipped {b}: worktree remove failed ({(p.stderr if p else 'timeout').strip()})")
                continue
        squash = r["pr"] and r["pr"]["state"] == "MERGED" and r["pr"]["headRefOid"] == r["tip"]
        p = run(["git", "branch", "-D" if squash else "-d", b], cwd=root)
        ok = p and p.returncode == 0
        did.append(f"removed {b}" + (f" and {r['wt']}" if r["wt"] else "") if ok
                   else f"skipped branch {b}: {(p.stderr if p else 'timeout').strip()}")
    if any(w.get("prunable") for w in extra):
        run(["git", "worktree", "prune"], cwd=root)
        did.append("pruned missing worktree entries")
    return did


def main():
    args = set(sys.argv[1:])
    quiet, do_apply = "--quiet" in args, "--apply" in args
    here = git("rev-parse", "--show-toplevel", cwd=os.getcwd()) or os.getcwd()
    root = main_checkout(here)
    trunk = default_branch(root)
    keep = {trunk}
    for kf in {Path(root) / "Tools/git/keep.txt", Path(here) / "Tools/git/keep.txt"}:  # main + this branch
        if kf.exists():
            keep |= {l.strip() for l in kf.read_text().splitlines() if l.strip() and not l.startswith("#")}

    has_remote = bool(git("remote", "get-url", "origin", cwd=root))
    base, notes = trunk, []
    if has_remote:
        if run(["git", "fetch", "--prune", "--quiet", "origin"], cwd=root, timeout=NET_TIMEOUT) is None:
            notes.append(f"fetch timed out; using the last known origin/{trunk}")
        if git("rev-parse", "--verify", "--quiet", f"origin/{trunk}", cwd=root):
            base = f"origin/{trunk}"
    prs = pull_requests(root) if has_remote else {}
    if prs is None:
        notes.append("GitHub PR list unavailable (gh offline or signed out); PR-merged branches may show as attention")

    ms = main_state(root, base, trunk)
    # Keep the main checkout current: fast-forward only, only when on main with no tracked edits.
    if ms["behind"] and ms["branch"] == trunk and not ms["modified"]:
        p = run(["git", "merge", "--ff-only", "--quiet", base], cwd=root)
        if p and p.returncode == 0:
            notes.append(f"{trunk} fast-forwarded {ms['behind']} commit(s) to {base}")
            ms["behind"] = 0

    if not (git("config", "--get", "core.hooksPath", cwd=here) or "").rstrip("/").endswith("Tools/git/hooks"):
        notes.append(f"{trunk} push guard not installed: run sh Tools/git/install-hooks.sh")

    rows, extra = classify(root, here, keep, prs, base)
    did = apply(root, here, rows, extra, keep) if do_apply else []
    if do_apply:
        rows, extra = classify(root, here, keep, prs, base)

    done = [r for r in rows if r["bucket"] == "done" and not r["current"]]
    stale = [r for r in rows if r["bucket"] == "empty" and not r["current"] and r.get("age", 0) >= STALE_DAYS]
    attention = [r for r in rows if r["bucket"] == "attention"]
    main_dirty = ms["untracked"] or ms["modified"] or ms["branch"] != trunk or ms["behind"]

    if quiet and not (done or stale or attention or main_dirty or did or extra):
        return
    out = ["Repo check (Tools/git/sweep.py):"]
    out += [f"  {d}" for d in did]
    out += [f"  note: {n}" for n in notes]
    if done or stale:
        out.append(f"  Ready to clean ({len(done) + len(stale)}):")
        out += [f"    - {r['branch']}: {r['why']}" + (f" [{r['wt']}]" if r["wt"] else "") for r in done + stale]
    if attention:
        out.append(f"  Needs attention ({len(attention)}), never touched automatically:")
        for r in attention:
            pr = f" {r['pr']['url']}" if r["pr"] else ""
            here_mark = " (this chat)" if r["current"] else ""
            out.append(f"    - {r['branch']}{here_mark}: {r['why']}{pr}" + (f" [{r['wt']}]" if r["wt"] else ""))
    for w in extra:
        out.append(f"  worktree {w['path']}: {'missing on disk' if w.get('prunable') else 'detached HEAD'}")
    if main_dirty:
        bits = []
        if ms["branch"] != trunk:
            bits.append(f"on branch {ms['branch']}, not {trunk}")
        if ms["modified"]:
            bits.append(f"{len(ms['modified'])} modified tracked file(s)")
        if ms["untracked"]:
            bits.append(f"{len(ms['untracked'])} untracked: " + ", ".join(ms["untracked"][:6]) + (" …" if len(ms["untracked"]) > 6 else ""))
        if ms["behind"]:
            bits.append(f"{ms['behind']} commit(s) behind {base}")
        out.append(f"  Main checkout {root}: " + "; ".join(bits))
    if (done or stale) and not do_apply:
        out.append("  Ask the owner before cleaning; then run: python3 Tools/git/sweep.py --apply")
    if not quiet:
        kept = [r["branch"] for r in rows if r["branch"] in keep]
        fresh = [r["branch"] + (" (this chat)" if r["current"] else "") for r in rows
                 if r["bucket"] == "empty" and (r["current"] or r.get("age", 0) < STALE_DAYS)]
        out.append(f"  Keep: {', '.join(kept) or '-'}")
        out.append(f"  Fresh (left alone): {', '.join(fresh) or '-'}")
    print("\n".join(out))


if __name__ == "__main__":
    try:
        main()
    except Exception as e:  # never break session start
        print(f"Repo check failed: {e}")
