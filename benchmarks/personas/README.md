# Orbit Persona Memory Dataset (GraphRAG)

This folder holds **synthetic, privacy-safe** persona profiles and 30-day episodic timelines for testing and demonstrating **Orbit's offline GraphRAG memory** (on-device Room SQLite `kg_nodes` + `kg_edges`).

It stays cleanly separate from `app/` so teammates can review, iterate, and validate data without merge conflicts.

## 6-Persona Roster (All Connected to `user_abdul_haq`)

| ID | Name | Circle | Role / Relation | Timeline Records | Status |
| :--- | :--- | :--- | :--- | :---: | :--- |
| `p01_pratyush` | **Pratyush** | `hostel_friends` | Hostel roommate; B.Tech IT; working; borrowing/lending & weekend hangouts | 26 | Ready |
| `p02_bhaiya` | **Bhaiya** | `family` | Elder brother in Hyderabad; meal/work/return check-ins; money-request call pattern | 26 | Ready |
| `p03_karthik` | **Karthik** | `startup_events` | Koramangala startup event contact (*FinStack*); weak-tie follow-up & demo feedback | 21 | Ready |
| `p04_hemanth` | **Hemanth** | `project_team` | Orbit project teammate; milestones, standups, latency & shifted deadlines | 21 | Ready |
| `p05_suresh_sir` | **Suresh Sir** | `community_walk` | Mid-40s teacher & MNC professional met on Sunday walks at Agara Lake | 18 | Ready |
| `user_abdul_haq` | **Abdul Haq** | `self_user` | Minimal real-user anchor node (Praxis Tech School, Bangalore) | — (`null`) | Anchor only |

**Total:** 6 profiles (`5` synthetic timelines, `1` real-user anchor node), **112 records** across December 2026 (real calendar weekdays, unique strictly chronological IST timestamps, bursty real-life days).

## Directory Structure

```text
benchmarks/personas/
├── README.md
├── profiles/
│   ├── p01_pratyush.json
│   ├── p02_bhaiya.json
│   ├── p03_karthik.json
│   ├── p04_hemanth.json
│   ├── p05_suresh_sir.json
│   └── p06_abdul_haq.json       # Minimal anchor node (synthetic_data: false)
├── timelines/                   # Append-only JSONL (one event or recall query per line)
│   ├── p01_pratyush_30d.jsonl
│   ├── p02_bhaiya_30d.jsonl
│   ├── p03_karthik_30d.jsonl
│   ├── p04_hemanth_30d.jsonl
│   └── p05_suresh_sir_30d.jsonl
└── scripts/
    └── validate_personas.py     # Pure-Python validator (stdlib only)
```

## Profile Fields (`profiles/*.json`)

- **`role_aliases`:** Natural role/relation phrases that should resolve to this persona node (e.g., `"elder brother"`, `"roommate"`, `"Agara Lake teacher"`).
- **`asr_typos`:** Realistic voice-to-text misspellings (e.g., `"Bhaiyya"`, `"Bhiya"`, `"Pratyoosh"`, `"Kartik"`, `"Surash"`, `"Agra Lake"`).
- **`synthetic_data`:** `true` on synthetic demo personas so Orbit's future demo-seed/wipe action can cleanly remove them before switching to real personal use. `false` on `user_abdul_haq`.
- **`timeline_file`:** Relative path to the `.jsonl` timeline, or `null` for minimal anchor nodes.

## Timeline Record Types (`timelines/*.jsonl`)

1. **`write`** — Casual spoken/typed note extracting GraphRAG `expected_triples` (`subject`, `relation`, `object`).
2. **`update`** — Modifies or resolves an earlier fact with a valid `supersedes_id` (rescheduled plans, returned items, updated dates/status).
3. **`recall`** — A question asked days later (`expected_answer`, `required_facts`, `not_in_memory`) including decoy checks to catch hallucinations.

To expand from 30 days to 60, 90, or 365+ days later, simply **append** new lines with higher `day` numbers and timestamps—existing lines never need rewriting.

## Validation

Run from the repository root (`C:\Orbit`):

```powershell
python benchmarks/personas/scripts/validate_personas.py
```

## Privacy Note

All synthetic timelines, dates, events, amounts, and utterances are **100% fictional** for MVP testing and demonstrations. Do not commit real phone numbers, addresses, bank details, or private information.
