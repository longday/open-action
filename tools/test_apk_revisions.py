import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import apk_revisions as planner


class RevisionTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.addCleanup(os.chdir, Path.cwd())
        os.chdir(tmp.name)
        self.git("init", "-q")
        self.base = self.revision("base")
        self.git("update-ref", "refs/remotes/origin/main", self.base)
        self.first = self.revision("intermediate")
        self.tip = self.revision("tip")
        self.git("update-ref", "refs/remotes/origin/feature", self.tip)

    def git(self, *args):
        return subprocess.check_output(["git", *args], text=True).strip()

    def revision(self, message):
        tree = self.git("write-tree")
        args = ["commit-tree", tree, "-m", message]
        if hasattr(self, "parent"):
            args.extend(["-p", self.parent])
        self.parent = self.git("-c", "user.name=CI", "-c", "user.email=ci@example.invalid", *args)
        return self.parent

    def pushed(self, before, **event):
        return planner.revisions(dict(ref="refs/heads/feature", before=before, after=self.tip, **event), self.tip)

    def test_single_and_double_push(self):
        self.assertEqual([self.tip], self.pushed(self.first))
        self.assertEqual([self.first, self.tip], self.pushed(self.base))

    def test_new_branch_excludes_shared_history(self):
        self.assertEqual([self.first, self.tip], self.pushed(planner.ZERO))
        self.assertEqual([self.tip], self.pushed(planner.ZERO, commits=[dict(id=self.tip)]))

    def test_force_push_with_unreachable_before(self):
        commits = [dict(id=self.first), dict(id=self.tip)]
        self.assertEqual([self.first, self.tip], self.pushed("1" * 40, forced=True, commits=commits))
        with self.assertRaises(RuntimeError):
            self.pushed("1" * 40, forced=True)

    def test_deleted_branch_and_non_push(self):
        self.assertEqual([], self.pushed(self.first, deleted=True))
        self.assertEqual([self.tip], planner.revisions({}, self.tip))


class ReuseTest(unittest.TestCase):
    def lookup(self, event="push", conclusion="success", expired=False, repo=1, suffix=None):
        revision = "a" * 40
        artifact = dict(id=123, expired=expired, name="open-action-debug-" + (suffix or revision),
                        workflow_run=dict(id=42, head_repository_id=repo))
        replies = [dict(artifacts=[artifact]), dict(event=event, path=".github/workflows/test.yml"),
                   dict(jobs=[dict(name="Build " + revision, conclusion=conclusion)])]
        with patch.object(planner, "api", side_effect=replies), patch.dict(
            os.environ, GITHUB_REPOSITORY="org/app", GITHUB_SERVER_URL="https://github.com"
        ):
            return planner.existing(revision, 1)

    def test_reuse_only_verified_exact_push_artifacts(self):
        self.assertEqual("https://github.com/org/app/actions/runs/42/artifacts/123", self.lookup())
        for params in [dict(expired=True), dict(repo=2), dict(event="pull_request"),
                       dict(conclusion="failure"), dict(suffix="b" * 40)]:
            with self.subTest(params=params):
                self.assertIsNone(self.lookup(**params))


if __name__ == "__main__":
    unittest.main()
