"""Tunable settings read from config/llm.yml (no secrets live here)."""

import sys
from pathlib import Path

import yaml

CONFIG_PATH = Path(__file__).resolve().parents[2] / "config" / "llm.yml"
DEFAULT_RESUMMARY_PERCENT = 30.0


def resummary_change_percent(path=None):
    """Percent change in changed lines that justifies re-summarizing a PR (default 30)."""
    path = Path(path) if path else CONFIG_PATH
    try:
        data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    except (OSError, yaml.YAMLError):
        print("[settings] cannot read {}; using the default {}%".format(
            path.name, DEFAULT_RESUMMARY_PERCENT), file=sys.stderr)
        return DEFAULT_RESUMMARY_PERCENT
    value = data.get("resummary_change_percent", DEFAULT_RESUMMARY_PERCENT) \
        if isinstance(data, dict) else None
    if isinstance(value, bool) or not isinstance(value, (int, float)) or value < 0:
        print("[settings] resummary_change_percent must be a number >= 0; using the default {}%"
              .format(DEFAULT_RESUMMARY_PERCENT), file=sys.stderr)
        return DEFAULT_RESUMMARY_PERCENT
    return float(value)


def _string_list(value):
    return isinstance(value, list) and all(isinstance(item, str) and item for item in value)


def diff_priority_tiers(path=None):
    """File priority tiers for the LLM diff budget: [{"name", "paths", "exclude"}, ...].

    Highest priority first. A missing or invalid setting yields [] (no tiers: every file is
    in one tier and only the changed-line count orders them) after a warning, rather than
    silently falling back to rules hardcoded here.
    """
    path = Path(path) if path else CONFIG_PATH
    try:
        data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    except (OSError, yaml.YAMLError):
        print("[settings] cannot read {}; diff priority tiers are off".format(path.name),
              file=sys.stderr)
        return []
    raw = data.get("diff_priority_tiers") if isinstance(data, dict) else None
    if raw is None:
        return []
    tiers = []
    for item in raw if isinstance(raw, list) else [None]:
        if not (isinstance(item, dict) and isinstance(item.get("name"), str)
                and _string_list(item.get("paths")) and _string_list(item.get("exclude", []))):
            print("[settings] diff_priority_tiers is invalid; the tiers are off", file=sys.stderr)
            return []
        tiers.append({"name": item["name"], "paths": list(item["paths"]),
                      "exclude": list(item.get("exclude", []))})
    return tiers


DEFAULT_AI_REVIEW_LIMITS = {
    "max_findings": 3, "title_chars": 60, "reason_chars": 200, "evidence_chars": 120,
}


def ai_review_limits(path=None):
    """Output limits for ai_review: {"max_findings", "title_chars", "reason_chars",
    "evidence_chars"}, each a positive integer from config/llm.yml (`ai_review:` section).

    A missing key or a bad value falls back to the default for that key, with a warning.
    """
    path = Path(path) if path else CONFIG_PATH
    try:
        data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    except (OSError, yaml.YAMLError):
        print("[settings] cannot read {}; using the default ai_review limits".format(path.name),
              file=sys.stderr)
        return dict(DEFAULT_AI_REVIEW_LIMITS)
    section = data.get("ai_review") if isinstance(data, dict) else None
    section = section if isinstance(section, dict) else {}
    limits = {}
    for key, default in DEFAULT_AI_REVIEW_LIMITS.items():
        value = section.get(key, default)
        if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
            print("[settings] ai_review.{} must be a positive integer; using {}".format(key, default),
                  file=sys.stderr)
            value = default
        limits[key] = value
    return limits


def diff_filter_globs(path=None):
    """Optional per-repo path filters from config/llm.yml.

    Returns {"exclude_extra": [...], "skip_exempt": [...]}: the lists behind
    `diff_exclude_extra_globs` and `skip_exempt_globs` (fnmatch globs, see diff_priority_tiers).
    A missing key is an empty list. A value that is not a list of non-empty strings, or an
    unreadable file, is ignored with a warning (that key only) and also gives an empty list.
    """
    path = Path(path) if path else CONFIG_PATH
    keys = {"exclude_extra": "diff_exclude_extra_globs", "skip_exempt": "skip_exempt_globs"}
    try:
        data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    except (OSError, yaml.YAMLError):
        print("[settings] cannot read {}; the extra path filters are off".format(path.name),
              file=sys.stderr)
        return {name: [] for name in keys}
    if not isinstance(data, dict):
        return {name: [] for name in keys}
    result = {}
    for name, key in keys.items():
        value = data.get(key)
        if value is None:
            result[name] = []
        elif _string_list(value):
            result[name] = list(value)
        else:
            print("[settings] {} must be a list of non-empty strings; ignoring it".format(key),
                  file=sys.stderr)
            result[name] = []
    return result


def protected_path_globs(path=None):
    """Paths whose existing files must not change, from config/llm.yml (`protected_path_globs`).

    fnmatch globs on the repo path, like the other path settings. A missing key is an empty
    list (the check is off). A value that is not a list of non-empty strings, or an unreadable
    file, also gives an empty list, with a warning.
    """
    path = Path(path) if path else CONFIG_PATH
    try:
        data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    except (OSError, yaml.YAMLError):
        print("[settings] cannot read {}; the protected path check is off".format(path.name),
              file=sys.stderr)
        return []
    value = data.get("protected_path_globs") if isinstance(data, dict) else None
    if value is None:
        return []
    if not _string_list(value):
        print("[settings] protected_path_globs must be a list of non-empty strings; ignoring it",
              file=sys.stderr)
        return []
    return list(value)
