"""Slack chat.postMessage / chat.update wrapper.

The bot token is read from SLACK_BOT_TOKEN at call time and never logged or put in errors.
"""

import json
import os
import sys
import time

import requests

POST_MESSAGE_URL = "https://slack.com/api/chat.postMessage"
UPDATE_MESSAGE_URL = "https://slack.com/api/chat.update"
TIMEOUT_SECONDS = 30
MAX_RETRIES = 3  # retries after a 429
MAX_WAIT_SECONDS = 60
DRY_RUN_TS = "dry-run"


class SlackError(Exception):
    """A failed Slack call. `error` is Slack's error code (e.g. channel_not_found) if known."""

    def __init__(self, message, error=None):
        super().__init__(message)
        self.error = error


def escape_mrkdwn(text):
    """Escape the characters Slack treats as markup (prevents @channel and link injection)."""
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _retry_wait(resp):
    try:
        wait = float(resp.headers.get("Retry-After", "1"))
    except ValueError:
        wait = 1.0
    return min(max(wait, 0.0), MAX_WAIT_SECONDS)


def _send(url, method_name, payload, dry_run):
    """POST `payload` to a Slack Web API method and return the response `ts`.

    On HTTP 429, waits Retry-After seconds and retries (up to MAX_RETRIES).
    On ok=false, raises SlackError carrying Slack's error code.
    With dry_run=True nothing is sent: the payload is printed and "dry-run" is returned.
    """
    if dry_run:
        print("[dry-run] " + method_name)
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return DRY_RUN_TS

    token = os.environ.get("SLACK_BOT_TOKEN")
    if not token:
        raise SlackError("SLACK_BOT_TOKEN is not set")
    headers = {
        "Authorization": "Bearer " + token,
        "Content-Type": "application/json; charset=utf-8",
    }

    attempt = 0
    while True:
        try:
            resp = requests.post(url, headers=headers, json=payload, timeout=TIMEOUT_SECONDS)
        except requests.RequestException as exc:
            raise SlackError("request failed: " + type(exc).__name__) from None
        if resp.status_code != 429:
            break
        if attempt >= MAX_RETRIES:
            raise SlackError("rate limited (HTTP 429) after retries", error="ratelimited")
        wait = _retry_wait(resp)
        print("[slack] rate limited, retrying in {:.0f}s (retry {}/{})".format(
            wait, attempt + 1, MAX_RETRIES), file=sys.stderr)
        time.sleep(wait)
        attempt += 1

    if resp.status_code >= 400:
        raise SlackError("HTTP {} from Slack".format(resp.status_code))
    try:
        data = resp.json()
    except ValueError:
        raise SlackError("Slack returned a non-JSON response") from None
    if not data.get("ok"):
        code = data.get("error", "unknown_error")
        raise SlackError("Slack API error: " + str(code), error=code)
    return data["ts"]


def post_message(channel, text, blocks=None, thread_ts=None, dry_run=False):
    """Post a message and return its `ts` (see _send for retry, error and dry-run behaviour)."""
    payload = {"channel": channel, "text": text}
    if blocks:
        payload["blocks"] = blocks
    if thread_ts:
        payload["thread_ts"] = thread_ts
    return _send(POST_MESSAGE_URL, "chat.postMessage", payload, dry_run)


def update_message(channel, ts, text, blocks=None, dry_run=False):
    """Replace the text and blocks of an existing message (chat.update) and return its `ts`.

    `blocks` is always sent (even empty) because chat.update keeps the old blocks when the
    field is omitted.
    """
    payload = {"channel": channel, "ts": ts, "text": text, "blocks": blocks or []}
    return _send(UPDATE_MESSAGE_URL, "chat.update", payload, dry_run)
