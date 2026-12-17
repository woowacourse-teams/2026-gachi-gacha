"""GitHub REST/GraphQL client plus PR state storage in a single PR comment.

The token is read from GITHUB_TOKEN at call time and is only ever sent in the
Authorization header to api.github.com. It is never logged or put in errors.
"""

import json
import os
import re
import sys
import time

import requests

API_ROOT = "https://api.github.com"
GRAPHQL_URL = API_ROOT + "/graphql"
TIMEOUT_SECONDS = 30
MAX_RETRIES = 2  # retries after the first attempt
MAX_WAIT_SECONDS = 60
PER_PAGE = 100

STATE_HEADER = "🔗 Slack 스레드 연결됨"
STATE_MARKER = "<!-- gh-noti:state"
STATE_AUTHOR_ENV = "PR_NOTI_STATE_AUTHOR"
DEFAULT_STATE_AUTHOR = "github-actions[bot]"
STATE_KEYS = frozenset({"channel", "thread_ts", "last_sha", "summarized_sha", "summarized_lines", "followup_sha"})
USAGE_MARKER = "<!-- gh-noti:usage:"
USAGE_HEADER = "📊 AI 사용량 기록"
_USAGE_RE = re.compile(r"<!-- gh-noti:usage:([a-z_]+) (\{.*?\}) -->", re.DOTALL)
_STATE_RE = re.compile(r"<!-- gh-noti:state (\{.*?\}) -->", re.DOTALL)


class GitHubError(Exception):
    """A failed GitHub call. `body` holds the parsed error response, if any."""

    def __init__(self, message, status_code=None, body=None):
        super().__init__(message)
        self.status_code = status_code
        self.body = body


# --------------------------------------------------------------------------
# HTTP layer
# --------------------------------------------------------------------------

def _token():
    token = os.environ.get("GITHUB_TOKEN")
    if not token:
        raise GitHubError("GITHUB_TOKEN is not set")
    return token


def _resolve_url(path_or_url):
    if path_or_url.startswith("/"):
        return API_ROOT + path_or_url
    if path_or_url.startswith(API_ROOT + "/"):
        return path_or_url
    # Never send the token anywhere except the GitHub API (e.g. a tampered Link header).
    raise GitHubError("refusing to call a non-GitHub URL")


def _is_retryable(resp):
    if resp.status_code == 429 or resp.status_code >= 500:
        return True
    if resp.status_code == 403:
        return resp.headers.get("X-RateLimit-Remaining") == "0" or "Retry-After" in resp.headers
    return False


def _retry_delay(resp, attempt):
    retry_after = resp.headers.get("Retry-After") if resp is not None else None
    if retry_after:
        try:
            return min(max(float(retry_after), 0.0), MAX_WAIT_SECONDS)
        except ValueError:
            pass
    if resp is not None and resp.headers.get("X-RateLimit-Remaining") == "0":
        reset = resp.headers.get("X-RateLimit-Reset", "")
        if reset.isdigit():
            return min(max(int(reset) - time.time(), 1.0), MAX_WAIT_SECONDS)
    return min(2.0 ** attempt, MAX_WAIT_SECONDS)


def _error_from(method, url, resp):
    try:
        body = resp.json()
    except ValueError:
        body = (resp.text or "")[:500]
    message = body.get("message") if isinstance(body, dict) else body
    path = url[len(API_ROOT):] if url.startswith(API_ROOT) else url
    return GitHubError(
        "{} {} -> HTTP {}: {}".format(method, path.split("?")[0], resp.status_code, message),
        status_code=resp.status_code,
        body=body,
    )


def _send(method, path_or_url, *, params=None, json_body=None):
    """Send one request with up to MAX_RETRIES retries on 5xx and rate limits."""
    url = _resolve_url(path_or_url)
    headers = {
        "Authorization": "Bearer " + _token(),
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
    }
    attempt = 0
    while True:
        try:
            resp = requests.request(
                method, url, headers=headers, params=params, json=json_body,
                timeout=TIMEOUT_SECONDS,
            )
        except requests.RequestException as exc:
            if attempt >= MAX_RETRIES:
                raise GitHubError(
                    "{} request failed: {}".format(method, type(exc).__name__)
                ) from None
            delay = _retry_delay(None, attempt)
        else:
            if resp.status_code < 400:
                return resp
            if not _is_retryable(resp) or attempt >= MAX_RETRIES:
                raise _error_from(method, url, resp)
            delay = _retry_delay(resp, attempt)
        print(
            "[github] transient failure, retrying in {:.0f}s (retry {}/{})".format(
                delay, attempt + 1, MAX_RETRIES
            ),
            file=sys.stderr,
        )
        time.sleep(delay)
        attempt += 1


def request(method, path, *, params=None, json_body=None):
    """Generic call returning parsed JSON (None for empty responses)."""
    resp = _send(method, path, params=params, json_body=json_body)
    if resp.status_code == 204 or not resp.text:
        return None
    return resp.json()


def _pages(path, params=None):
    """Yield each page's response, following the Link header's rel="next"."""
    url = path
    page_params = {"per_page": PER_PAGE, **(params or {})}
    while url:
        resp = _send("GET", url, params=page_params)
        yield resp
        url = resp.links.get("next", {}).get("url")
        page_params = None  # the next URL already carries its query string


def iter_pages(path, params=None):
    """Yield each page of a list endpoint as a list, so callers can stop early."""
    for resp in _pages(path, params):
        data = resp.json()
        if not isinstance(data, list):
            raise GitHubError("expected a JSON list from " + path.split("?")[0])
        yield data


def paginate(path, params=None):
    items = []
    for resp in _pages(path, params):
        data = resp.json()
        if not isinstance(data, list):
            raise GitHubError("expected a JSON list from " + path.split("?")[0])
        items.extend(data)
    return items


# --------------------------------------------------------------------------
# Read endpoints
# --------------------------------------------------------------------------

def get_pr(repo, pr):
    return request("GET", "/repos/{}/pulls/{}".format(repo, pr))


def list_pr_files(repo, pr):
    """Changed files, including each file's `patch` (missing for binary/huge files)."""
    return paginate("/repos/{}/pulls/{}/files".format(repo, pr))


def list_commits(repo, pr):
    return paginate("/repos/{}/pulls/{}/commits".format(repo, pr))


def compare(repo, base, head):
    """Compare two refs; `commits` and `files` are merged across result pages."""
    result = None
    for resp in _pages("/repos/{}/compare/{}...{}".format(repo, base, head)):
        data = resp.json()
        if result is None:
            result = data
            result["commits"] = list(data.get("commits", []))
            result["files"] = list(data.get("files", []))
        else:
            result["commits"].extend(data.get("commits", []))
            result["files"].extend(data.get("files", []))
    return result


def list_issue_comments(repo, pr):
    return paginate("/repos/{}/issues/{}/comments".format(repo, pr))


def list_review_comments(repo, pr):
    """Inline review comments of every author (humans and bots)."""
    return paginate("/repos/{}/pulls/{}/comments".format(repo, pr))


def list_recent_commits(repo, sha, limit=10):
    """The `limit` newest commits reachable from `sha`, newest first (one request, no paging)."""
    return request("GET", "/repos/{}/commits".format(repo),
                   params={"sha": sha, "per_page": limit}) or []


def list_timeline(repo, pr):
    """Timeline events of a PR (reviewed, review_requested, committed, ready_for_review, ...)."""
    return paginate("/repos/{}/issues/{}/timeline".format(repo, pr))


def list_reviews(repo, pr):
    return paginate("/repos/{}/pulls/{}/reviews".format(repo, pr))


def graphql(query, variables=None):
    """Run a read-only GraphQL query. Mutations are refused: GraphQL is always sent
    as POST, so this guard keeps "read-only" experiments genuinely read-only."""
    if re.match(r"\s*mutation\b", query):
        raise GitHubError("refusing to send a GraphQL mutation")
    resp =_send("POST", GRAPHQL_URL, json_body={"query": query, "variables": variables or {}})
    payload = resp.json()
    if payload.get("errors"):
        messages = "; ".join(str(err.get("message", "unknown")) for err in payload["errors"])
        raise GitHubError("GraphQL error: " + messages, body=payload)
    return payload.get("data", {})


# --------------------------------------------------------------------------
# Write endpoints
# --------------------------------------------------------------------------

def create_review(repo, pr, commit_id, body, comments):
    """Submit ONE review made of inline comments. The event is always COMMENT: there is
    deliberately no parameter for it, so this client cannot approve or request changes.

    `comments` items: {"path", "line", "side", "body"}. `commit_id` pins the comments to
    the commit they were written against.
    """
    return request("POST", "/repos/{}/pulls/{}/reviews".format(repo, pr), json_body={
        "commit_id": commit_id,
        "body": body,
        "event": "COMMENT",
        "comments": comments,
    })


# --------------------------------------------------------------------------
# PR state, stored in one PR comment
# --------------------------------------------------------------------------
# Body format:
#   🔗 Slack 스레드 연결됨
#   <!-- gh-noti:state {JSON} -->
#
# Only comments written by github-actions[bot] are read as state (override for local
# testing with PR_NOTI_STATE_AUTHOR=<your login>; a PAT-created comment has your login).
# TODO: two concurrent runs could both create the comment. The per-PR workflow
# concurrency group (cancel-in-progress: false) serializes runs, so this is not
# handled here.

def build_state_body(state):
    # ">" is escaped so a value containing "-->" can never close the HTML comment early.
    payload = json.dumps(state, separators=(",", ":"), sort_keys=True).replace(">", "\\u003e")
    return "{}\n{} {} -->".format(STATE_HEADER, STATE_MARKER, payload)


def parse_state_body(body):
    """Return the state dict in a comment body, or None if absent/corrupt."""
    match = _STATE_RE.search(body or "")
    if not match:
        return None
    try:
        state = json.loads(match.group(1))
    except ValueError:
        return None
    return state if isinstance(state, dict) else None


def trusted_author():
    """Login whose comments and reviews are trusted (default: the Actions bot)."""
    configured = (os.environ.get(STATE_AUTHOR_ENV) or "").strip()
    return (configured or DEFAULT_STATE_AUTHOR).casefold()


def _find_state_comment(repo, pr):
    """Return (comment_id, state) of the oldest state comment written by the trusted
    author, or (None, {}). Marked comments from anyone else are ignored, so a forged
    comment can neither suppress notifications nor inject state."""
    trusted = trusted_author()
    for comment in list_issue_comments(repo, pr):
        if STATE_MARKER in (comment.get("body") or ""):
            author = ((comment.get("user") or {}).get("login") or "").casefold()
            if author != trusted:
                print("[github] ignoring a state-marked comment from an untrusted author",
                      file=sys.stderr)
                continue
            state = parse_state_body(comment["body"])
            if state is None:
                print("[github] state comment has unreadable JSON; treating as empty",
                      file=sys.stderr)
                state = {}
            return comment["id"], state
    return None, {}


def get_state(repo, pr):
    """Return the stored PR state ({} if there is none)."""
    return _find_state_comment(repo, pr)[1]


def set_state(repo, pr, **kv):
    """Merge `kv` into the stored state (only the given keys are overwritten).

    Creates the state comment if missing, otherwise PATCHes it. Returns the merged state.
    """
    unknown = set(kv) - STATE_KEYS
    if unknown:
        raise ValueError("unknown state keys: " + ", ".join(sorted(unknown)))
    comment_id, state = _find_state_comment(repo, pr)
    state = {**state, **kv}
    body = build_state_body(state)
    if comment_id is None:
        request("POST", "/repos/{}/issues/{}/comments".format(repo, pr), json_body={"body": body})
    else:
        request("PATCH", "/repos/{}/issues/comments/{}".format(repo, comment_id),
                json_body={"body": body})
    return state


# --------------------------------------------------------------------------
# LLM usage, one PR comment per tool
# --------------------------------------------------------------------------
# Body format:
#   📊 AI 사용량 기록
#   <!-- gh-noti:usage:TOOL {JSON} -->
#
# Counters only (calls, tokens, skips) plus the head SHA the tool last analysed. Each tool
# owns its own comment, so tools running in parallel never overwrite each other's numbers
# and the PR state comment is not touched. Read with the same trusted-author rule as state.

def _count(value):
    return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else 0


def _clean_usage(data):
    """Coerce a stored usage dict to known keys and safe types (it is read back from a comment)."""
    reasons = data.get("skip_reasons") if isinstance(data.get("skip_reasons"), dict) else {}
    clean = {
        "calls": _count(data.get("calls")),
        "input_tokens": _count(data.get("input_tokens")),
        "output_tokens": _count(data.get("output_tokens")),
        "skipped": _count(data.get("skipped")),
        "skip_reasons": {str(k)[:40]: _count(v) for k, v in reasons.items()},
    }
    if isinstance(data.get("head_sha"), str) and re.fullmatch(r"[0-9a-f]{7,64}", data["head_sha"]):
        clean["head_sha"] = data["head_sha"]
    return clean


def _usage_comments(repo, pr):
    """[(comment_id, tool, cleaned data)] for usage comments by the trusted author."""
    trusted = trusted_author()
    found = []
    for comment in list_issue_comments(repo, pr):
        if USAGE_MARKER not in (comment.get("body") or ""):
            continue
        if ((comment.get("user") or {}).get("login") or "").casefold() != trusted:
            continue
        match = _USAGE_RE.search(comment["body"])
        if not match:
            continue
        try:
            data = json.loads(match.group(2))
        except ValueError:
            continue
        if isinstance(data, dict):
            found.append((comment["id"], match.group(1), _clean_usage(data)))
    return found


def get_usage(repo, pr):
    """Return {tool: usage dict} stored on the PR ({} if none)."""
    result = {}
    for _, tool, data in _usage_comments(repo, pr):
        result.setdefault(tool, data)  # the oldest comment of a tool wins, like state
    return result


def add_usage(repo, pr, tool, calls=0, input_tokens=0, output_tokens=0, skips=None, head_sha=None):
    """Add to the PR's usage counters of `tool` (creating the comment if needed).

    `skips` maps a skip reason to a count. `head_sha`, if given, replaces the stored one.
    Returns the merged usage dict.
    """
    if not re.fullmatch(r"[a-z_]+", tool):
        raise ValueError("invalid tool name")
    existing = next(((cid, data) for cid, name, data in _usage_comments(repo, pr) if name == tool),
                    (None, _clean_usage({})))
    comment_id, data = existing
    data["calls"] += _count(calls)
    data["input_tokens"] += _count(input_tokens)
    data["output_tokens"] += _count(output_tokens)
    for reason, n in (skips or {}).items():
        data["skipped"] += _count(n)
        data["skip_reasons"][reason] = data["skip_reasons"].get(reason, 0) + _count(n)
    if head_sha:
        data["head_sha"] = head_sha
    payload = json.dumps(data, separators=(",", ":"), sort_keys=True).replace(">", "\\u003e")
    body = "{}\n{}{} {} -->".format(USAGE_HEADER, USAGE_MARKER, tool, payload)
    if comment_id is None:
        request("POST", "/repos/{}/issues/{}/comments".format(repo, pr), json_body={"body": body})
    else:
        request("PATCH", "/repos/{}/issues/comments/{}".format(repo, comment_id),
                json_body={"body": body})
    return data
