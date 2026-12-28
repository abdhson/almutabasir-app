#!/usr/bin/env python3
"""Verify the audit coverage ledger against git ls-files.

The verifier is intentionally strict: inventory rows are not equivalent to review.
Any PENDING row, missing file, empty note, or uncovered source line fails with exit 1.
"""
from __future__ import annotations

import csv
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LEDGER = ROOT / "docs/audit-zero/COVERAGE_LEDGER.tsv"
EXCLUDED = ROOT / "docs/audit-zero/EXCLUDED_BINARIES.md"
REQUIRED = {
    "file_path", "category", "total_lines", "sha256_short", "batch_id",
    "lines_reviewed", "status", "findings_ids", "review_note",
}
ALLOWED_STATUS = {"PENDING", "AUDITED_OK", "FINDINGS", "EXCLUDED_BINARY_DOC"}


def tracked_files() -> list[str]:
    out = subprocess.check_output(["git", "-C", str(ROOT), "ls-files", "-z"])
    return [x.decode("utf-8") for x in out.split(b"\0") if x]


def excluded_paths() -> set[str]:
    if not EXCLUDED.exists():
        return set()
    result: set[str] = set()
    rx = re.compile(r'^\|\s*`([^`]+)`\s*\|')
    for line in EXCLUDED.read_text(encoding="utf-8").splitlines():
        match = rx.match(line)
        if match and match.group(1) != "file_path":
            result.add(match.group(1))
    return result


def parse_range(value: str) -> tuple[int, int]:
    if not re.fullmatch(r"\d+-\d+", value):
        raise ValueError(f"invalid line range: {value!r}")
    a, b = map(int, value.split("-"))
    if (a, b) == (0, 0):
        return a, b
    if a < 1 or b < a:
        raise ValueError(f"invalid line range: {value!r}")
    return a, b


def main() -> int:
    files = tracked_files()
    if not LEDGER.exists():
        print("ERROR: missing COVERAGE_LEDGER.tsv")
        return 1
    rows = list(csv.DictReader(LEDGER.open(encoding="utf-8"), delimiter="\t"))
    errors: list[str] = []
    if not rows:
        errors.append("ledger is empty")
    if rows and set(rows[0]) != REQUIRED:
        errors.append(f"ledger columns mismatch: {set(rows[0])}")

    by_path: dict[str, list[dict[str, str]]] = {}
    for row in rows:
        path = row.get("file_path", "")
        by_path.setdefault(path, []).append(row)
        status = row.get("status", "")
        note = row.get("review_note", "")
        if status not in ALLOWED_STATUS:
            errors.append(f"{path}: invalid status {status!r}")
        if not note.strip():
            errors.append(f"{path}: empty review_note")
        if status == "PENDING":
            errors.append(f"{path}: PENDING")
        try:
            start, end = parse_range(row.get("lines_reviewed", ""))
            total = int(row.get("total_lines", "-1"))
            if end > total:
                errors.append(f"{path}: reviewed range {start}-{end} exceeds {total}")
        except (ValueError, TypeError) as exc:
            errors.append(f"{path}: {exc}")

    excluded = excluded_paths()
    missing = [p for p in files if p not in by_path and p not in excluded]
    unknown = [p for p in by_path if p not in files]
    if missing:
        errors.append(f"missing tracked files: {len(missing)}")
    if unknown:
        errors.append(f"ledger contains untracked paths: {len(unknown)}")
    overlap = sorted(set(by_path) & excluded)
    if overlap:
        errors.append(f"paths both audited and excluded: {len(overlap)}")

    audited_files = set()
    audited_lines = 0
    total_lines = 0
    for path in files:
        if path in excluded:
            continue
        file_path = ROOT / path
        try:
            line_count = len(file_path.read_text(encoding="utf-8").splitlines())
        except (UnicodeDecodeError, OSError):
            errors.append(f"{path}: ledger-listed file is not readable text")
            continue
        total_lines += line_count
        if line_count == 0:
            if not any(row.get("lines_reviewed") == "0-0" for row in by_path.get(path, [])):
                errors.append(f"{path}: empty file must use 0-0 coverage")
            if not any(row["status"] == "PENDING" for row in by_path.get(path, [])):
                audited_lines += line_count
            continue
        intervals: list[tuple[int, int]] = []
        for row in by_path.get(path, []):
            try:
                intervals.append(parse_range(row["lines_reviewed"]))
            except ValueError:
                continue
            if row["status"] in {"AUDITED_OK", "FINDINGS"}:
                audited_files.add(path)
        intervals.sort()
        cursor = 1
        for start, end in intervals:
            if start != cursor:
                errors.append(f"{path}: coverage gap/overlap before {start}, expected {cursor}")
                break
            cursor = end + 1
        if cursor != line_count + 1:
            errors.append(f"{path}: coverage ends at {cursor - 1}, expected {line_count}")
        if not any(row["status"] == "PENDING" for row in by_path.get(path, [])):
            audited_lines += line_count

    excluded_missing = excluded - set(files)
    if excluded_missing:
        errors.append(f"excluded paths are not tracked: {len(excluded_missing)}")

    file_pct = 100.0 * len(audited_files) / max(1, len(files) - len(excluded))
    line_pct = 100.0 * audited_lines / max(1, total_lines)
    print(f"Files Audited / Total = {len(audited_files)} / {len(files) - len(excluded)} = {file_pct:.1f}%")
    print(f"Lines Audited / Total = {audited_lines} / {total_lines} = {line_pct:.1f}%")
    if errors:
        print(f"VERIFY FAILED: {len(errors)} issue(s)")
        for error in errors[:80]:
            print(f"- {error}")
        if len(errors) > 80:
            print(f"- ... {len(errors) - 80} more")
        return 1
    print("VERIFY PASSED: every tracked text line is covered and reviewed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
