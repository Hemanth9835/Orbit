# Phase C Evaluation — Specialist Domain Agents & Offline Calendar Clash Shield

## Scope
Phase C: `PeopleAgent`, `FinanceCAAgent`, `LegalAgent`, and read-only `ExternalCalendarConflictReader` (`CalendarContract.Instances`).

## Implemented Artifacts
- `PeopleAgent.kt`: Tracks people, birthdays, gifts/interactions, and 6-month catch-up nudges.
- `FinanceCAAgent.kt`: Integer minor-unit (`Long` paise/cents) expense & CA bill tracking.
- `LegalAgent.kt`: Tracks contracts, advocate notes, and compliance deadlines.
- `ExternalCalendarConflictReader.kt`: Read-only offline clash detection against synced Google/Office `CalendarContract.Instances`.
- `PhaseCSpecialistAgentsTest.kt`: Unit test verifying minor-unit financial parsing.
