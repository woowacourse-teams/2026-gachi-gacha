"""Leave one PR comment line per protected file that a PR deletes, modifies or renames.

Usage: python -m tools.protected_paths --repo OWNER/NAME --pr N [--dry-run]

Deterministic, no LLM: the paths come from `protected_path_globs` in config/llm.yml (for
example applied database migrations) and the decision uses only the `status` that the
GitHub files API reports. A protected file that already exists must not change, so:
  removed, modified, changed  -> flagged by its path
  renamed                     -> flagged when the OLD path is protected
  added, copied, unchanged    -> never flagged (the existing file is untouched)
This also covers what the AI review cannot see: a file deleted in full has no added line.

Each flagged file is reported once per PR. The comment carries a marker with a short hash
of every path it reported, and only marker comments by the trusted author count, so a
forged marker cannot hide a file. With no globs configured the tool does nothing.
"""

import argparse
import hashlib
import re
import sys
from fnmatch import fnmatchcase

from tools.common import github, settings
from tools.common.github import GitHubError

MARKER = "<!-- gh-noti:protected"
# Only the marker that ends the body counts: the listed paths come from the PR and could
# carry marker-like text, but this tool always writes its own marker last.
_MARKER_RE = re.compile(r"<!-- gh-noti:protected ([0-9a-f,]*) -->\s*\Z")
HEADER = "🔒 보호 경로 변경 확인 필요"
FOOTER = ("기존 파일을 수정하거나 삭제하면 안 되는 경로입니다(config/llm.yml의 protected_path_globs). "
          "의도한 변경인지 확인해 주세요.")
MAX_LISTED = 30
HASH_CHARS = 12

_STATUS_TEXT = {"removed": "삭제", "modified": "수정", "changed": "변경", "renamed": "이름 변경"}


def path_key(path):
    return hashlib.sha256(path.encode("utf-8")).hexdigest()[:HASH_CHARS]


def matches(path, globs):
    return bool(path) and any(fnmatchcase(path, pattern) for pattern in globs)


def flagged_files(files, globs):
    """[{"path", "status", "new_path"}] for protected files the PR changes, in API order.

    `path` is the protected (old) path; `new_path` is set only for a rename.
    """
    found = []
    for entry in files:
        status = entry.get("status")
        name = entry.get("filename") or ""
        if status in ("removed", "modified", "changed") and matches(name, globs):
            found.append({"path": name, "status": status, "new_path": None})
        elif status == "renamed" and matches(entry.get("previous_filename") or "", globs):
            found.append({"path": entry["previous_filename"], "status": status, "new_path": name})
    return found


def reported_keys(comments):
    """Hashes of every path already reported by the trusted author on this PR."""
    trusted = github.trusted_author()
    keys = set()
    for comment in comments:
        body = comment.get("body") or ""
        if MARKER not in body:
            continue
        if ((comment.get("user") or {}).get("login") or "").casefold() != trusted:
            print("[protected_paths] ignoring a marked comment from an untrusted author",
                  file=sys.stderr)
            continue
        match = _MARKER_RE.search(body)
        if match:
            keys.update(k for k in match.group(1).split(",") if k)
    return keys


def code_span(text):
    """Inline code that survives backticks inside the path."""
    fence = "`" * (max((len(r) for r in re.findall(r"`+", text)), default=0) + 1)
    return "{0} {1} {0}".format(fence, text) if "`" in text else "{0}{1}{0}".format(fence, text)


def line_for(item):
    status = _STATUS_TEXT[item["status"]]
    if item["new_path"]:
        return "- {} → {} {}".format(code_span(item["path"]), code_span(item["new_path"]), status)
    return "- {} {}".format(code_span(item["path"]), status)


def build_body(items):
    lines = [HEADER] + [line_for(item) for item in items[:MAX_LISTED]]
    if len(items) > MAX_LISTED:
        lines.append("- 외 {}개 파일".format(len(items) - MAX_LISTED))
    keys = ",".join(path_key(item["path"]) for item in items)
    return "\n".join(lines + ["", FOOTER, "{} {} -->".format(MARKER, keys)])


def run(repo, pr_number, dry_run=False):
    globs = settings.protected_path_globs()
    if not globs:
        print("[protected_paths] no protected_path_globs configured; nothing to check")
        return 0
    flagged = flagged_files(github.list_pr_files(repo, pr_number), globs)
    if not flagged:
        print("[protected_paths] PR #{}: no protected file changed".format(pr_number))
        return 0
    seen = reported_keys(github.list_issue_comments(repo, pr_number))
    new = [item for item in flagged if path_key(item["path"]) not in seen]
    if not new:
        print("[protected_paths] PR #{}: {} protected file(s) already reported".format(
            pr_number, len(flagged)))
        return 0
    body = build_body(new)
    if dry_run:
        print("[dry-run] would POST a comment on PR #{} (not sent):".format(pr_number))
        print(body)
        return 0
    github.request("POST", "/repos/{}/issues/{}/comments".format(repo, pr_number),
                   json_body={"body": body})
    print("[protected_paths] PR #{}: reported {} protected file(s)".format(pr_number, len(new)))
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Comment on a PR that deletes, modifies or renames a protected file.")
    parser.add_argument("--repo", required=True, help="OWNER/NAME")
    parser.add_argument("--pr", required=True, type=int, help="pull request number")
    parser.add_argument("--dry-run", action="store_true",
                        help="print the comment; write nothing to GitHub")
    args = parser.parse_args(argv)
    try:
        return run(args.repo, args.pr, dry_run=args.dry_run)
    except (GitHubError, OSError) as exc:
        print("error: {}".format(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
