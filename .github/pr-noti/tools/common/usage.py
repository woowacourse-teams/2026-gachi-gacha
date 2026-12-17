"""LLM cost bookkeeping: skipped calls, and persisting per-PR usage.

Token usage of calls that happened is collected by tools.common.llm (usage_records); this
module counts what was *not* sent (with the reason) and, at the end of a tool run, adds
both to a per-tool comment on the PR (github.add_usage) so the weekly report can read it.
Nothing here holds a token or key.
"""

import sys

from tools.common import github, llm
from tools.common.github import GitHubError

_skips = []
_notes = {}


def record_skip(tool, reason):
    """Remember (and log) that `tool` skipped an LLM call for `reason` (a short code)."""
    _skips.append({"tool": tool, "reason": reason})
    print("[{}] LLM call skipped: {}".format(tool, reason), file=sys.stderr)


def skip_records():
    return [dict(item) for item in _skips]


def note_head(head_sha):
    """Remember the head SHA this run analysed (stored with the usage, see flush)."""
    _notes["head_sha"] = head_sha


def forget_head():
    """Do not store a head SHA for this run (it failed, so the same head must be retried)."""
    _notes.pop("head_sha", None)


def reset():
    del _skips[:]
    _notes.clear()


def flush(repo, pr, tool, dry_run=False):
    """Log this run's LLM usage and add it to the PR's usage comment for `tool`.

    Best effort: bookkeeping must never fail a run, so GitHub errors are only reported.
    Does nothing when the run made no LLM call and skipped nothing. Resets the counters.
    """
    records = llm.usage_records()
    skips = [r["reason"] for r in _skips if r["tool"] == tool]
    head_sha = _notes.get("head_sha")
    llm.reset_usage()
    reset()
    if not (records or skips or head_sha):
        return None
    reasons = {}
    for reason in skips:
        reasons[reason] = reasons.get(reason, 0) + 1
    totals = {
        "calls": len(records),
        "input_tokens": sum(r["input_tokens"] for r in records),
        "output_tokens": sum(r["output_tokens"] for r in records),
    }
    print("[usage] {} calls={} input_tokens={} output_tokens={} skipped={}".format(
        tool, totals["calls"], totals["input_tokens"], totals["output_tokens"], len(skips)),
        file=sys.stderr)
    if dry_run:
        print("[dry-run] would record usage for {} on PR #{}".format(tool, pr))
        return totals
    try:
        github.add_usage(repo, pr, tool, skips=reasons, head_sha=head_sha, **totals)
    except GitHubError as exc:
        print("[usage] could not record usage: {}".format(exc), file=sys.stderr)
    return totals


def is_bot_author(pr):
    """True when the PR was opened by a bot account (Dependabot, Renovate, ...)."""
    user = pr.get("user") or {}
    return user.get("type") == "Bot" or (user.get("login") or "").lower().endswith("[bot]")
