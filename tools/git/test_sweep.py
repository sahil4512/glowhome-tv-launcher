#!/usr/bin/env python3
"""Tests for sweep.py and the pre-push guard, on throwaway repos in a temp folder.

Run: python3 Tools/git/test_sweep.py   (whole run is capped at 120 s; every command at 30 s)
"""
import json, os, signal, subprocess, sys, tempfile, time, unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SWEEP, HOOKS, STATUS = HERE / "sweep.py", HERE / "hooks", HERE / "status.py"
signal.signal(signal.SIGALRM, lambda *_: (print("watchdog: test run exceeded 120 s"), os._exit(2)))
signal.alarm(120)


def sh(*args, cwd, env=None, ok=True):
    p = subprocess.run(args, cwd=cwd, capture_output=True, text=True, timeout=30,
                       env={**os.environ, **(env or {})})
    if ok and p.returncode != 0:
        raise AssertionError(f"{args} failed: {p.stderr}")
    return p


class Fixture:
    def __init__(self):
        self.tmp = tempfile.TemporaryDirectory()
        t = Path(self.tmp.name)
        self.origin, self.root, self.wts = t / "origin.git", t / "repo", t / "wts"
        self.wts.mkdir()
        sh("git", "init", "-q", "--bare", "-b", "main", str(self.origin), cwd=t)
        sh("git", "init", "-q", "-b", "main", str(self.root), cwd=t)
        for k, v in [("user.name", "t"), ("user.email", "t@example.com"), ("commit.gpgsign", "false")]:
            self.git("config", k, v)
        self.git("remote", "add", "origin", str(self.origin))
        (self.root / "Tools/git").mkdir(parents=True)
        (self.root / "Tools/git/keep.txt").write_text("# long-lived branches\nsocial-media\n")
        self.commit("base")
        self.old_main = self.git("rev-parse", "HEAD")
        self.commit("second")
        self.git("push", "-q", "origin", "main")
        self.prs = []

    def git(self, *a, cwd=None):
        return sh("git", *a, cwd=cwd or self.root).stdout.strip()

    def commit(self, msg, cwd=None):
        cwd = cwd or self.root
        (Path(cwd) / f"{msg}.txt").write_text(msg)
        self.git("add", "-A", cwd=cwd)
        self.git("commit", "-q", "-m", msg, cwd=cwd)
        return self.git("rev-parse", "HEAD", cwd=cwd)

    def worktree(self, branch, start="main"):
        path = self.wts / branch.replace("/", "-")
        self.git("worktree", "add", "-q", "-b", branch, str(path), start)
        return path

    def age(self, path, days):
        t = time.time() - days * 86400
        gitdir = Path(self.git("rev-parse", "--absolute-git-dir", cwd=path))
        for p in [gitdir / "HEAD", gitdir / "index", gitdir / "logs/HEAD", Path(path)]:
            if p.exists():
                os.utime(p, (t, t))

    def pr(self, branch, state, oid, n):
        self.prs.append({"headRefName": branch, "state": state, "number": n,
                         "url": f"https://example.invalid/pull/{n}", "headRefOid": oid})

    def sweep(self, *args, cwd):
        f = Path(self.tmp.name) / "prs.json"
        f.write_text(json.dumps(self.prs))
        return sh(sys.executable, str(SWEEP), *args, cwd=cwd, env={"SWEEP_PRS_JSON": str(f)}).stdout

    def branches(self):
        return set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").split())


class SweepTests(unittest.TestCase):
    def setUp(self):
        f = self.f = Fixture()
        # Merged locally (merge commit), no worktree -> done
        f.git("checkout", "-q", "-b", "feat-merged")
        f.commit("merged-work")
        f.git("checkout", "-q", "main")
        f.git("merge", "-q", "--no-ff", "-m", "merge feat-merged", "feat-merged")
        # Squash-merged on GitHub, worktree clean -> done (needs -D)
        wt = f.worktree("feat-squash")
        tip = f.commit("squash-work", cwd=wt)
        f.pr("feat-squash", "MERGED", tip, 1)
        f.commit("squash of feat-squash")
        # Uncommitted work -> attention, untouched even when old
        self.dirty = f.worktree("feat-dirty")
        f.commit("dirty-base", cwd=self.dirty)
        f.pr("feat-dirty", "MERGED", f.git("rev-parse", "HEAD", cwd=self.dirty), 2)
        (self.dirty / "wip.txt").write_text("unsaved")
        f.age(self.dirty, 10)
        # Open PR -> attention
        wt = f.worktree("feat-open")
        f.pr("feat-open", "OPEN", f.commit("open-work", cwd=wt), 3)
        # Commits, no PR -> attention
        f.commit("nopr-work", cwd=f.worktree("feat-nopr"))
        # Commit added after the PR merged -> attention
        wt = f.worktree("feat-after")
        f.pr("feat-after", "MERGED", f.commit("after-1", cwd=wt), 4)
        f.commit("after-2", cwd=wt)
        # Closed without merging -> attention
        wt = f.worktree("feat-closed")
        f.pr("feat-closed", "CLOSED", f.commit("closed-work", cwd=wt), 5)
        # Fresh chats: new (kept), old (removed), and the one running the sweep (never removed)
        self.fresh_new = f.worktree("chat-new")
        self.fresh_old = f.worktree("chat-old", f.old_main)
        f.age(self.fresh_old, 5)
        self.current = f.worktree("chat-current", f.old_main)
        f.age(self.current, 9)
        # Keep list
        self.reels = f.worktree("social-media")
        f.commit("reel", cwd=self.reels)
        (self.reels / "draft-reel.mp4").write_text("unsaved")
        # Main checkout: an untracked file, and origin/main one commit ahead
        f.git("push", "-q", "origin", "main")
        other = Path(f.tmp.name) / "other"
        sh("git", "clone", "-q", str(f.origin), str(other), cwd=f.tmp.name)
        for k, v in [("user.name", "t"), ("user.email", "t@example.com")]:
            sh("git", "config", k, v, cwd=other)
        f.commit("remote-only", cwd=other)
        sh("git", "push", "-q", "origin", "main", cwd=other)
        (f.root / "loose.png").write_text("x")

    def tearDown(self):
        self.f.tmp.cleanup()

    def test_report_changes_nothing_but_fast_forward(self):
        before = self.f.branches()
        out = self.f.sweep(cwd=self.current)
        self.assertEqual(self.f.branches(), before)
        self.assertIn("main fast-forwarded 1 commit(s)", out)
        self.assertTrue((self.f.root / "remote-only.txt").exists())
        for b, why in [("feat-merged", "merged into main"), ("feat-squash", "PR #1 merged"),
                       ("chat-old", "no commits, untouched"), ("feat-dirty", "1 uncommitted"),
                       ("feat-open", "PR #3 open"), ("feat-nopr", "not in main, no PR"),
                       ("feat-after", "added after PR #4 merged"), ("feat-closed", "closed without merging"),
                       ("social-media", "kept branch with 1 uncommitted")]:
            line = next((l for l in out.splitlines() if f"- {b}" in l), "")
            self.assertIn(why, line, f"{b}: {out}")
        self.assertIn("loose.png", out)
        self.assertIn("Keep: main, social-media", out)
        self.assertIn("chat-current (this chat)", out)
        self.assertIn("chat-new", out.split("Fresh (left alone):")[1])

    def test_apply_removes_only_safe_items(self):
        out = self.f.sweep("--apply", cwd=self.current)
        left = self.f.branches()
        self.assertEqual(left, {"main", "social-media", "feat-dirty", "feat-open", "feat-nopr",
                                "feat-after", "feat-closed", "chat-new", "chat-current"}, out)
        self.assertTrue((self.dirty / "wip.txt").exists())
        self.assertTrue((self.reels / "draft-reel.mp4").exists())
        self.assertTrue(self.current.exists() and self.fresh_new.exists())
        self.assertFalse(self.fresh_old.exists())
        self.assertFalse((self.f.wts / "feat-squash").exists())
        self.assertTrue((self.f.root / "loose.png").exists())

    def test_quiet_is_silent_when_clean(self):
        f = Fixture()
        try:
            f.git("config", "core.hooksPath", "Tools/git/hooks")
            self.assertEqual(f.sweep("--quiet", cwd=f.root), "")
        finally:
            f.tmp.cleanup()

    def test_no_remote_and_no_gh(self):
        f = Fixture()
        try:
            f.git("remote", "remove", "origin")
            out = sh(sys.executable, str(SWEEP), cwd=f.root).stdout
            self.assertIn("Keep: main", out)
        finally:
            f.tmp.cleanup()

    def test_pre_push_blocks_main_only(self):
        f = self.f
        f.git("config", "core.hooksPath", str(HOOKS))
        f.git("fetch", "-q", "origin")
        f.git("merge", "-q", "--ff-only", "origin/main")
        f.commit("direct")
        p = sh("git", "push", "origin", "main", cwd=f.root, ok=False)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("pushing to main is blocked", p.stderr)
        self.assertEqual(sh("git", "push", "-q", "origin", "feat-nopr", cwd=f.root, ok=False).returncode, 0)
        self.assertEqual(sh("git", "push", "-q", "origin", "main", cwd=f.root,
                            env={"ALLOW_MAIN_PUSH": "1"}, ok=False).returncode, 0)


class StatusTests(unittest.TestCase):
    def test_released_unreleased_and_in_progress(self):
        f = Fixture()
        try:
            (f.root / "Tools/git/tracks.txt").write_text("ios: app/ shared/\nandroid: android/ shared/\n")
            for d in ("app", "android", "shared"):
                (f.root / d).mkdir()
            (f.root / "app/a.txt").write_text("1"); f.commit("ios 1.0")
            f.git("tag", "-a", "ios-1.0.0", "-m", "ios")
            (f.root / "android/b.txt").write_text("1"); f.commit("android 1.0")
            f.git("tag", "-a", "android-1.0.0", "-m", "android")
            (f.root / "app/a.txt").write_text("2"); f.commit("ios change")
            (f.root / "shared/s.txt").write_text("1"); f.commit("shared change")
            f.git("push", "-q", "origin", "main")
            f.git("tag", "-a", "ios-0.9.0", "-m", "older", "HEAD~3")
            wt = f.worktree("feat-x"); f.commit("x", cwd=wt)
            f.pr("feat-open", "OPEN", "0" * 40, 7)
            f.sweep(cwd=f.root)  # writes the fake PR list
            out = sh(sys.executable, str(STATUS), cwd=f.root,
                     env={"SWEEP_PRS_JSON": str(Path(f.tmp.name) / "prs.json")}).stdout
            self.assertIn("ios: released ios-1.0.0", out)        # newest version, not newest tag
            self.assertIn("android: released android-1.0.0", out)
            ios = out.split("ios:")[1]
            self.assertIn("2 change(s) on main not released", ios)   # ios change + shared change
            self.assertIn("1 change(s) on main not released", out.split("android:")[1].split("ios:")[0])
            self.assertIn("1 open PR(s), 1 branch(es) with commits but no PR", out)
            self.assertIn("feat-x: 1 commit(s), no PR", out)
        finally:
            f.tmp.cleanup()


if __name__ == "__main__":
    unittest.main(verbosity=1)
