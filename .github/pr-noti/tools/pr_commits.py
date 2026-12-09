"""Reply in the PR's Slack thread with the commits added since the last notification.

Usage: python -m tools.pr_commits --repo OWNER/NAME --pr N [--dry-run]

No LLM. The work is driven by the stored state (`last_sha`), not by the event
payload: every run sends *all* commits between `last_sha` and the PR's current
head, then moves `last_sha` forward. If an earlier run was cancelled, the next
run therefore sends the commits it missed too.
"""

import argparse
import sys

from tools.common import github, slack
from tools.common.github import GitHubError
from tools.common.slack import SlackError, escape_mrkdwn

MAX_COMMITS_BEFORE_FOLDING = 20
FOLDED_SHOWN = 10
REWRITTEN_SHOWN = 10
MAX_MESSAGE_CHARS = 100


def _is_history_rewritten(comparison):
    # "diverged": last_sha is no longer an ancestor of head; "behind": head moved backwards.
    return comparison.get("status") in ("diverged", "behind")


def fetch_new_commits(repo, pr_number, last_sha, head_sha):
    """Return (commits, rewritten). `rewritten` is True after a force push / history rewrite."""
    try:
        comparison = github.compare(repo, last_sha, head_sha)
    except GitHubError as exc:
        if exc.status_code in (404, 422):  # last_sha no longer exists in the repository
            comparison = None
        else:
            raise  # transient failure: last_sha stays put, the next run catches up
    if comparison is None or _is_history_rewritten(comparison):
        return github.list_commits(repo, pr_number)[-REWRITTEN_SHOWN:], True
    return comparison.get("commits", []), False


def format_commit(commit):
    sha = commit["sha"][:7]
    link = "<{}|`{}`>".format(commit["html_url"], sha) if commit.get("html_url") else "`{}`".format(sha)
    git_commit = commit.get("commit") or {}
    first_line = (git_commit.get("message") or "").split("\n", 1)[0].strip()[:MAX_MESSAGE_CHARS]
    author = (git_commit.get("author") or {}).get("name") \
        or (commit.get("author") or {}).get("login") or "unknown"
    return "• {} {} — {}".format(link, escape_mrkdwn(first_line), escape_mrkdwn(author))


def build_message(pr_number, commits, rewritten):
    """Return (fallback_text, blocks). All user-facing strings are Korean."""
    total = len(commits)
    shown = commits if total <= MAX_COMMITS_BEFORE_FOLDING else commits[:FOLDED_SHOWN]
    lines = [format_commit(c) for c in shown]
    if len(shown) < total:
        lines.append("… 외 {}개".format(total - len(shown)))

    if rewritten:
        header = ":warning: 히스토리가 다시 쓰였습니다. 현재 head 기준 최근 커밋 {}개입니다.".format(total)
    else:
        header = "*새 커밋 {}개*".format(total)
    blocks = [{"type": "section", "text": {"type": "mrkdwn", "text": header + "\n" + "\n".join(lines)}}]
    fallback = "PR #{}에 히스토리 재작성 후 커밋 {}개".format(pr_number, total) if rewritten \
        else "PR #{}에 새 커밋 {}개".format(pr_number, total)
    return fallback, blocks


def run(repo, pr_number, dry_run=False):
    pr = github.get_pr(repo, pr_number)
    if pr.get("draft"):
        print("[pr_commits] PR #{} is a draft; nothing to do".format(pr_number))
        return 0

    state = github.get_state(repo, pr_number)
    channel, thread_ts, last_sha = state.get("channel"), state.get("thread_ts"), state.get("last_sha")
    if not (channel and thread_ts and last_sha):
        print("[pr_commits] PR #{} has no Slack thread state yet; skipping".format(pr_number))
        return 0

    head_sha = pr["head"]["sha"]
    if head_sha == last_sha:
        print("[pr_commits] PR #{} head {} already notified; skipping".format(pr_number, head_sha[:7]))
        return 0

    commits, rewritten = fetch_new_commits(repo, pr_number, last_sha, head_sha)
    if not commits:
        print("[pr_commits] no commits found between {} and {}; skipping".format(
            last_sha[:7], head_sha[:7]))
        return 0

    text, blocks = build_message(pr_number, commits, rewritten)
    ts = slack.post_message(channel, text, blocks=blocks, thread_ts=thread_ts, dry_run=dry_run)
    if dry_run:
        print("[dry-run] would save PR state: last_sha={}".format(head_sha))
        return 0

    # Only after a successful post: a failure above leaves last_sha unchanged,
    # so the next run sends the same commits again instead of losing them.
    try:
        github.set_state(repo, pr_number, last_sha=head_sha)
    except GitHubError:
        print("[pr_commits] Slack reply was posted (ts={}) but saving last_sha failed; "
              "a re-run would post the same commits again".format(ts), file=sys.stderr)
        raise
    print("[pr_commits] posted {} commit(s) for PR #{}".format(len(commits), pr_number))
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(description="Reply in the PR's Slack thread with new commits.")
    parser.add_argument("--repo", required=True, help="OWNER/NAME")
    parser.add_argument("--pr", required=True, type=int, help="pull request number")
    parser.add_argument("--dry-run", action="store_true",
                        help="print the Slack payload; do not post or save state")
    args = parser.parse_args(argv)
    try:
        return run(args.repo, args.pr, dry_run=args.dry_run)
    except (GitHubError, SlackError) as exc:
        print("error: {}".format(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
