# CLAUDE.md: RailOps Sync add-on (JMRI fork)

This repo is a fork of upstream JMRI (`mmillican/JMRI`). The only RailOps work here is the RailOps
Sync add-on on the `railops-sync` branch. Everything else is upstream JMRI code.

For general JMRI build, test and CI guidance, see [`.github/copilot-instructions.md`](.github/copilot-instructions.md)
(upstream's file, not ours).

## Scope

- Add-on code lives in `java/src/jmri/jmrit/railops/`. Tests go in `java/test/jmri/jmrit/railops/`
  (none exist yet).
- Keep changes inside that package. Touch upstream files only when there is no other way (for
  example menu or startup registration), and keep those edits minimal so upstream merges stay easy.
- `master` tracks `JMRI/JMRI`. Merge upstream into `railops-sync`; never rebase it.
- Use JMRI's own managers in process (`InstanceManager.getDefault(CarManager.class)`,
  `EngineManager`, `Roster.getDefault()`), not JMRI's JSON server.

## The backend contract

The server side lives in the sibling repos under `C:/_dev/RailOps/`:

| What | Where |
|---|---|
| Overall design (field owners, conflicts, deletes, phases) | `services-v2/docs/plans/2026-10-09-jmri-plugin-integration.md` |
| Phase 1 sync contract (endpoints, row resolution, links, conflicts) | `services-v2/docs/plans/2026-11-04-jmri-sync-phase-1-backend.md` |
| API keys | `services-v2/docs/plans/archive/2026-06-03-api-keys.md` |
| OpenAPI export | `app-v2/docs/api-spec.json`, or `https://localhost:5001/swagger/v1/swagger.json` from the Aspire stack |

Treat those as the source of truth and don't guess endpoint shapes. If the add-on needs something
the API lacks, write it down for the backend rather than working around it.

Key facts:

- **Auth:** send the key in an `X-Api-Key` header. The key is bound to one account, so don't send
  `X-Account-Id`. The key cannot reach `/users/current` or `/api/api-keys`, so use the handshake
  for Test Connection.
- **Sync routes** are under `/api/sync`: `handshake`, `changes`, `cars|locomotives/fetch`,
  `cars|locomotives/upsert`, `links` and `conflicts`. Lookups (`/api/car-types`,
  `/api/locomotive-models`, `/api/railroads`, `/api/model-manufacturers`) use their normal endpoints.
- **Protocol version** is `1`. Call the handshake before every sync and stop if `compatible` is false.
- **Installation ID:** one GUID per JMRI profile, generated once and stored with the add-on's state.
  Links and cursors are per installation, and profiles must never share them.
- **IDs:** RailOps IDs are UUID strings. JMRI cars and engines have no stable ID, so the
  `sync_link` external ID is what survives a JMRI renumber.

## Current state of the add-on

The add-on dates from 2024 and targets the old RailOps API. It does not work against the current one.

- `services/RailOpsApiService.java` sends an `ApiKey` header and has no timeouts.
- `services/RosterSyncService.java` and `models/roster/*` call the old `cars/bulk` and
  `locomotives/bulk` endpoints with int IDs and `compareMode`. Replace them with the sync upserts.
- `config/Roster.java` stores an int `collectionId`. Collections no longer exist.
- Sync runs on the EDT, so the UI freezes during HTTP calls.
- `RailOpsSync.java` and `configurexml/RailOpsSyncXml.java` are a dead `testval` stub.
- The old migration plan is archived at
  `docs/plans/archive/2026-06-03-railops-plugin-migration-plan.md`. It predates API keys and the
  sync endpoints, so most of its API sections are wrong. Its field-by-field mapping and its "General
  improvements" list are still useful.

## Conventions

- Java 11 language level (CI runs JDK 11 and 25). Follow `checkstyle.xml`.
- Put user-facing strings in `RailOps.properties` and read them through `Bundle.getMessage(...)`.
- New files use LF line endings. Some existing add-on files are CRLF in the working copy because of
  `core.autocrlf`; don't convert files you aren't otherwise changing.
- Run the compile (`mvn antrun:run -Danttarget=debug -DskipTests`) and the add-on's tests before
  calling work done.
- Plans go in `docs/plans/yyyy-mm-dd-<slug>.md`.
