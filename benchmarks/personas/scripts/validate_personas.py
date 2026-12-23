#!/usr/bin/env python3
"""
Validator for Orbit Persona Memory Datasets (GraphRAG).
Checks profile JSON files (including minimal anchor nodes with timeline_file=null),
append-only timeline JSONL files, unique chronological IST timestamps,
supersedes_id references, and GraphRAG triple integrity.
"""

from __future__ import annotations

import datetime
import json
import sys
from pathlib import Path
from typing import Any

REQUIRED_PROFILE_FIELDS = {
    "id",
    "name",
    "circle",
    "connected_to",
    "relation_to_user",
    "timeline_file",
    "window_days",
}
VALID_RECORD_TYPES = {"write", "update", "recall"}
REQUIRED_TRIPLE_FIELDS = {"subject", "relation", "object"}


def load_jsonl(path: Path) -> list[dict[str, Any]]:
    records: list[dict[str, Any]] = []
    for line_no, line in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), start=1):
        stripped = line.strip()
        if not stripped:
            continue
        try:
            obj = json.loads(stripped)
        except json.JSONDecodeError as exc:
            raise ValueError(f"{path.name}:{line_no}: invalid JSON: {exc}") from exc
        if not isinstance(obj, dict):
            raise ValueError(f"{path.name}:{line_no}: expected JSON object")
        records.append(obj)
    return records


def validate_profile(profile_path: Path, base_dir: Path) -> list[str]:
    errors: list[str] = []
    try:
        profile = json.loads(profile_path.read_text(encoding="utf-8-sig"))
    except json.JSONDecodeError as exc:
        return [f"{profile_path.name}: invalid JSON: {exc}"]

    missing = REQUIRED_PROFILE_FIELDS - set(profile.keys())
    if missing:
        errors.append(f"{profile_path.name}: missing profile fields: {sorted(missing)}")
        return errors

    for opt_list in ("role_aliases", "asr_typos"):
        if opt_list in profile and not isinstance(profile[opt_list], list):
            errors.append(f"{profile_path.name}: '{opt_list}' must be a list")

    timeline_file = profile["timeline_file"]
    if timeline_file is None:
        print(f"[OK] {profile['id']} ({profile['name']}): minimal anchor node (no synthetic timeline)")
        return errors

    timeline_path = base_dir / timeline_file
    if not timeline_path.exists():
        errors.append(f"{profile_path.name}: timeline file not found: {timeline_path}")
        return errors

    records = load_jsonl(timeline_path)
    if not records:
        errors.append(f"{timeline_path.name}: timeline is empty")
        return errors

    seen_ids: set[str] = set()
    seen_timestamps: set[str] = set()
    last_dt: datetime.datetime | None = None
    last_day = 0
    window_days = profile["window_days"]
    counts = {"write": 0, "update": 0, "recall": 0, "decoy": 0, "asr_noise": 0}

    for idx, rec in enumerate(records, start=1):
        rec_id = rec.get("id")
        if not isinstance(rec_id, str) or not rec_id.strip():
            errors.append(f"{timeline_path.name}[{idx}]: missing or empty 'id'")
            continue
        if rec_id in seen_ids:
            errors.append(f"{timeline_path.name}[{idx}]: duplicate id '{rec_id}'")
        seen_ids.add(rec_id)

        if rec.get("persona_id") != profile["id"]:
            errors.append(f"{timeline_path.name} ({rec_id}): persona_id mismatch")

        day = rec.get("day")
        if not isinstance(day, int) or day < 1 or day > window_days:
            errors.append(f"{timeline_path.name} ({rec_id}): day {day!r} out of range 1..{window_days}")
        elif day < last_day:
            errors.append(f"{timeline_path.name} ({rec_id}): day {day} is before previous day {last_day}")
        else:
            last_day = day

        ts = rec.get("timestamp")
        if not isinstance(ts, str) or not ts.strip():
            errors.append(f"{timeline_path.name} ({rec_id}): missing 'timestamp'")
        else:
            if ts in seen_timestamps:
                errors.append(f"{timeline_path.name} ({rec_id}): duplicate timestamp '{ts}'")
            seen_timestamps.add(ts)
            try:
                dt = datetime.datetime.fromisoformat(ts)
            except ValueError as exc:
                errors.append(f"{timeline_path.name} ({rec_id}): invalid ISO timestamp '{ts}': {exc}")
            else:
                if last_dt is not None and dt <= last_dt:
                    errors.append(
                        f"{timeline_path.name} ({rec_id}): timestamp '{ts}' is not strictly after '{last_dt.isoformat()}'"
                    )
                last_dt = dt
                if isinstance(day, int) and dt.day != day:
                    errors.append(
                        f"{timeline_path.name} ({rec_id}): timestamp day {dt.day} does not match record day {day}"
                    )

        rec_type = rec.get("type")
        if rec_type not in VALID_RECORD_TYPES:
            errors.append(f"{timeline_path.name} ({rec_id}): invalid type {rec_type!r}")
            continue
        counts[rec_type] += 1

        if rec.get("asr_noise") is True:
            counts["asr_noise"] += 1

        if rec_type in {"write", "update"}:
            if not isinstance(rec.get("utterance"), str) or not rec["utterance"].strip():
                errors.append(f"{timeline_path.name} ({rec_id}): missing 'utterance'")
            triples = rec.get("expected_triples")
            if not isinstance(triples, list) or not triples:
                errors.append(f"{timeline_path.name} ({rec_id}): missing or empty 'expected_triples'")
            else:
                for t_idx, triple in enumerate(triples, start=1):
                    if not isinstance(triple, dict):
                        errors.append(f"{timeline_path.name} ({rec_id}): triple #{t_idx} is not an object")
                        continue
                    t_missing = REQUIRED_TRIPLE_FIELDS - set(triple.keys())
                    if t_missing:
                        errors.append(
                            f"{timeline_path.name} ({rec_id}): triple #{t_idx} missing {sorted(t_missing)}"
                        )
            if rec_type == "update":
                sup = rec.get("supersedes_id")
                if not isinstance(sup, str) or sup not in seen_ids:
                    errors.append(
                        f"{timeline_path.name} ({rec_id}): supersedes_id {sup!r} not found in earlier records"
                    )
        else:
            if not isinstance(rec.get("query"), str) or not rec["query"].strip():
                errors.append(f"{timeline_path.name} ({rec_id}): missing 'query'")
            if not isinstance(rec.get("expected_answer"), str) or not rec["expected_answer"].strip():
                errors.append(f"{timeline_path.name} ({rec_id}): missing 'expected_answer'")
            if not isinstance(rec.get("required_facts"), list):
                errors.append(f"{timeline_path.name} ({rec_id}): 'required_facts' must be a list")
            if rec.get("not_in_memory") is True:
                counts["decoy"] += 1

    print(
        f"[OK] {profile['id']} ({profile['name']}): {len(records)} records "
        f"(write={counts['write']}, update={counts['update']}, recall={counts['recall']}, "
        f"decoy={counts['decoy']}, asr_noise={counts['asr_noise']})"
    )
    return errors


def main() -> int:
    base_dir = Path(__file__).resolve().parent.parent
    profiles_dir = base_dir / "profiles"
    if not profiles_dir.exists():
        print(f"[ERROR] profiles directory not found: {profiles_dir}")
        return 1

    profile_files = sorted(profiles_dir.glob("*.json"))
    if not profile_files:
        print(f"[ERROR] no profile JSON files found in {profiles_dir}")
        return 1

    all_errors: list[str] = []
    for profile_path in profile_files:
        all_errors.extend(validate_profile(profile_path, base_dir))

    if all_errors:
        print("\nValidation FAILED:")
        for err in all_errors:
            print(f"  - {err}")
        return 1

    print(f"\nValidation PASSED ({len(profile_files)} persona profile(s)).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
