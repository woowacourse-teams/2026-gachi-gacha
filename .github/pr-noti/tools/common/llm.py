"""The single entry point for LLM calls (Anthropic Messages API over plain requests).

The API key comes from LLM_API_KEY and the model name from LLM_MODEL (never hardcoded).
The key is never logged or put in errors. Output must be a JSON object; anything
that fails to parse or lacks the required keys is discarded (never re-asked: a second
call would cost the tokens again).

Cost controls: every call must pass max_tokens; only transient HTTP errors (429, 5xx) are
retried, once; 4xx errors (bad key, no credit, bad request) fail at once. The input and
output token counts of every response are logged per call and kept in memory (see
usage_records) so the tools can persist them.
"""

import json
import os
import re
import sys

import requests

API_URL = "https://api.anthropic.com/v1/messages"
API_VERSION = "2023-06-01"
TIMEOUT_SECONDS = 120
MAX_ATTEMPTS = 2  # first try + one retry, for transient HTTP errors only
_FENCE_RE = re.compile(r"^```[a-zA-Z0-9_-]*\s*\n?(.*?)\n?```\s*$", re.DOTALL)


class LLMError(Exception):
    """The LLM call failed or produced an unusable response."""


class LLMTruncated(LLMError):
    """The answer hit max_tokens and what was received is not a usable JSON object.

    `text` holds the partial output, so a caller that can use a prefix of it (a list of
    complete objects) may still do so. The text is never part of the exception message.
    """

    def __init__(self, text):
        super().__init__("LLM output was cut off at max_tokens")
        self.text = text


class LLMResult(dict):
    """A parsed JSON object plus whether the model stopped because of max_tokens."""

    truncated = False


class _Retryable(LLMError):
    """A transient HTTP failure (429 or 5xx) worth one more attempt."""


_usage = []


def usage_records():
    """Token usage of every API response received in this process, oldest first.

    Each record is {"model", "input_tokens", "output_tokens", "max_tokens"}.
    """
    return [dict(record) for record in _usage]


def reset_usage():
    del _usage[:]


def _token_count(value):
    return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else 0


def _config():
    api_key = os.environ.get("LLM_API_KEY")
    model = os.environ.get("LLM_MODEL")
    if not api_key:
        raise LLMError("LLM_API_KEY is not set")
    if not model:
        raise LLMError("LLM_MODEL is not set")
    return api_key, model


def _request(api_key, model, system, user, max_tokens):
    body = {
        "model": model,
        "max_tokens": max_tokens,
        "system": system,
        "messages": [{"role": "user", "content": user}],
    }
    headers = {
        "x-api-key": api_key,
        "anthropic-version": API_VERSION,
        "content-type": "application/json",
    }
    try:
        resp = requests.post(API_URL, headers=headers, json=body, timeout=TIMEOUT_SECONDS)
    except requests.RequestException as exc:
        # A timeout may already have been processed (and billed): do not ask again.
        raise LLMError("request failed: " + type(exc).__name__) from None

    if resp.status_code >= 400:
        message = ""
        try:
            error = resp.json().get("error", {})
            message = str(error.get("message", ""))[:200] if isinstance(error, dict) else ""
        except ValueError:
            pass
        text = "HTTP {} from LLM API{}".format(resp.status_code, ": " + message if message else "")
        if resp.status_code == 429 or resp.status_code >= 500:
            raise _Retryable(text)
        raise LLMError(text)  # 4xx (bad key, bad request) will not fix itself

    try:
        data = resp.json()
    except ValueError:
        raise LLMError("LLM API returned a non-JSON response") from None

    usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
    record = {
        "model": model,
        "input_tokens": _token_count(usage.get("input_tokens")),
        "output_tokens": _token_count(usage.get("output_tokens")),
        "max_tokens": max_tokens,
    }
    _usage.append(record)
    stop_reason = data.get("stop_reason")
    if not (isinstance(stop_reason, str) and re.fullmatch(r"[a-z_]{1,30}", stop_reason)):
        stop_reason = "unknown"
    print("[llm] call={} model={} input_tokens={} output_tokens={} max_tokens={} "
          "stop_reason={}".format(len(_usage), model, record["input_tokens"],
                                  record["output_tokens"], max_tokens, stop_reason),
          file=sys.stderr)

    blocks = data.get("content") or []
    return "".join(b.get("text", "") for b in blocks if b.get("type") == "text"), stop_reason


def _parse_json_object(text):
    stripped = text.strip()
    fenced = _FENCE_RE.match(stripped)
    if fenced:
        stripped = fenced.group(1).strip()
    try:
        data = json.loads(stripped)
    except ValueError:
        raise LLMError("response is not valid JSON") from None
    if not isinstance(data, dict):
        raise LLMError("response JSON is not an object")
    return data


def call_json(system, user, required_keys, max_tokens):
    """Call the model and return its JSON object response (an LLMResult, a dict).

    `max_tokens` is required: no call may run without an output cap. A transient HTTP
    error (429, 5xx) is retried once; anything else, including a response that is not a
    JSON object with every key in `required_keys`, raises LLMError immediately.

    If the model stopped because it hit max_tokens: a complete JSON object is returned with
    `.truncated = True`; anything unusable raises LLMTruncated (an LLMError) carrying the
    partial text. Input/output token counts and the stop reason of every response are
    written to stderr; the counts are also recorded (usage_records).
    """
    if not isinstance(max_tokens, int) or isinstance(max_tokens, bool) or max_tokens <= 0:
        raise LLMError("max_tokens must be a positive integer")
    api_key, model = _config()
    last_error = None
    for _ in range(MAX_ATTEMPTS):
        try:
            text, stop_reason = _request(api_key, model, system, user, max_tokens)
        except _Retryable as exc:
            last_error = exc
            continue
        cut = stop_reason == "max_tokens"
        try:
            data = _parse_json_object(text)
        except LLMError:
            if cut:
                raise LLMTruncated(text) from None
            raise
        missing = [key for key in required_keys if key not in data]
        if missing:
            if cut:
                raise LLMTruncated(text)
            raise LLMError("response is missing keys: " + ", ".join(missing))
        result = LLMResult(data)
        result.truncated = cut
        return result
    raise LLMError("LLM call failed after {} attempts: {}".format(MAX_ATTEMPTS, last_error))
