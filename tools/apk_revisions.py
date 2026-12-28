"""Plan independent APK builds from the push, never from a moving branch tip."""

import json
import os
from pathlib import Path
import re
import subprocess


ZERO = "0" * 40


def sha(value):
    if not re.fullmatch(r"[0-9a-f]{40}", value) or value == ZERO:
        raise ValueError("Expected a nonzero commit SHA")
    return value


def revisions(event, head):
    if event.get("deleted"):
        return []
    if not event.get("ref", "").startswith("refs/heads/"):
        return [sha(head)]
    if sha(event["after"]) != sha(head):
        raise ValueError("Push does not match checkout")
    before = event["before"]
    pushed = [sha(commit["id"]) for commit in event.get("commits", [])]
    if before == ZERO:
        # GitHub reports the new commits, not the whole ancestry of a new ref.
        # A branch pointing at an existing commit can have an empty list.
        if pushed and len(pushed) < 2048:
            return list(dict.fromkeys([*pushed, head]))
        branch = event["ref"].removeprefix("refs/heads/")
        args = [head, "--not", f"--exclude=origin/{branch}", "--remotes=origin"]
    else:
        args = [f"{sha(before)}..{head}"]
    result = subprocess.run(["git", "rev-list", "--reverse", *args], capture_output=True, text=True)
    if result.returncode:
        # A force push may have removed the old tip from the checkout.
        if not event.get("forced") or not pushed or len(pushed) >= 2048:
            raise RuntimeError("Cannot enumerate pushed history")
        return list(dict.fromkeys([*pushed, head]))
    return [sha(line) for line in result.stdout.splitlines()] or [head]


def api(path):
    return json.loads(subprocess.check_output(["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/{path}"]))


def existing(revision, repo_id):
    name = f"open-action-debug-{revision}"
    try:
        for item in api(f"artifacts?name={name}")["artifacts"]:
            source = item.get("workflow_run")
            if item["expired"] or item["name"] != name or not source or source["head_repository_id"] != repo_id:
                continue
            run_id = source["id"]
            run = api(f"runs/{run_id}")
            if run["event"] != "push" or run["path"] != ".github/workflows/test.yml":
                continue
            # A successful sibling can be reused even when the overall run failed.
            page = 1
            while True:
                jobs = api(f"runs/{run_id}/jobs?per_page=100&page={page}")["jobs"]
                if any(job["name"] == f"Build {revision}" and job["conclusion"] == "success" for job in jobs):
                    return f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{run_id}/artifacts/{item['id']}"
                if len(jobs) < 100:
                    break
                page += 1
    except subprocess.CalledProcessError:
        print("::warning::Artifact lookup unavailable; building the requested revision")
    return None


def main():
    push = os.environ["GITHUB_EVENT_NAME"] == "push"
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text()) if push else {}
    missing = []
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        for revision in revisions(event, os.environ["GITHUB_SHA"]):
            url = existing(revision, event["repository"]["id"]) if push else None
            if url:
                print(f"- [{revision}]({url}) — verified APK reused", file=summary)
            else:
                missing.append(revision)
                print(f"- `{revision}` — see build job below", file=summary)
    if len(missing) > 256:
        raise RuntimeError("More than 256 missing builds exceed the Actions matrix limit; split the push")
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        print("revisions=" + json.dumps(missing, separators=(",", ":")), file=output)


if __name__ == "__main__":
    main()
