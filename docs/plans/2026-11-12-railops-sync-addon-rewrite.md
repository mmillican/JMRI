# RailOps Sync add-on: Phase 1 rewrite

**Date:** 2026-11-12
**Status:** Proposed. No add-on code written.
**Branch:** `railops-sync`

Rewrite the JMRI add-on in `java/src/jmri/jmrit/railops/` so it does two-way roster sync (cars and
locomotives) against the current RailOps sync API, replacing the 2024 one-way push that targets an
API that no longer exists.

## Goal

A user drops one JAR into their JMRI settings `lib/` folder, enters an API key, and:

- runs a first-time reconcile that matches their JMRI roster to RailOps, with lookups (car types,
  locomotive models, roads) mapped and approved before anything is written;
- from then on, gets field-level two-way sync of operations cars and engines, in the background,
  without the UI freezing;
- never gets duplicates from a retry or a renumber, never loses a value to a silent overwrite, and
  never has anything deleted on either side without saying yes.

Done means the verification list at the end passes against the Aspire stack with a real API key.

## Context

**Source of truth.** The contract is in the RailOps repos, and this plan does not restate it:

- `services-v2/docs/plans/2026-10-09-jmri-plugin-integration.md`: field owners, shadow values,
  conflicts, deletes, offline queue, field mapping tables.
- `services-v2/docs/plans/2026-11-04-jmri-sync-phase-1-backend.md`: endpoints, row resolution, link
  keys, lookup mapping, error codes.
- `app-v2/docs/api-spec.json`: request and response schemas.

**The backend is built.** `services-v2` has shipped the change log and feed (`bb58383`), renumber and
the unique locomotive index (`58360f3`), links, fetch and upsert (`6d35bd1`), 409 on unique
violations (`e7119a1`), and handshake and conflicts (`9ea0957`). The OpenAPI export lists every
`/api/sync/*` route. Phase 1 is now blocked only on the add-on.

**Things the spec does not make obvious:**

- `Optional<T>` fields (`StringOptional`, `GuidOptional`, `Int32NullableOptional` and so on) show up
  in the OpenAPI as `{ value, isSet }` objects. On the wire they are plain values:
  `OptionalJsonConverterFactory` treats an absent property as "unchanged" and an explicit `null` as
  "clear". The Java DTOs must serialize to that, not to the OpenAPI shape.
- `SyncConflictsRecordRequest` carries `installationId` at the top level, like the upserts.
- `LocomotiveApiResponse.weight` and the upsert's `weight` are prototype weight. JMRI's engine
  `weight` is model weight. Do not map them to each other (model weight is a deferred field).

**Current add-on** (about 2,000 lines, last real commit in 2024):

| Area | State | Fate |
|---|---|---|
| `services/RailOpsApiService` | `ApiKey` header, no timeouts, generic GET/POST | Replace |
| `services/RosterSyncService`, `models/**` | Old `cars/bulk` API, int IDs, `compareMode`, collections | Delete |
| `config/Roster` | Int `collectionId`, unused `lastSyncTime` | Delete |
| `config/ApiSettings`, `config/RailOpsXml` | URL and key in `<userfiles>/railops/railops.xml` | Keep the idea, move to profile, add fields |
| `RailOpsSync`, `configurexml/RailOpsSyncXml` | Dead `testval` stub | Delete |
| `swing/RailOpsSyncPanel` | Push-only, runs HTTP on the EDT | Rewrite |
| `swing/RailOpsSettings*`, `ApiUrlWarning`, `OpenWebAppAction`, `RailOpsSyncAction`, `RailOpsSyncStartUpActionFactory` | Small, mostly reusable | Adapt |

The working copy also has an uncommitted change to `ApiSettings` and `Roster` that comments out
`AutoSave.stop()` in their `dispose()`. That call stopped Operations' own autosave whenever the
add-on was disposed, so removing it is correct. Fold it into step 1 (delete the line instead of
commenting it out).

## Approach

### Rewrite, not migrate

Almost nothing in the sync path survives: the API, the IDs, the tenancy model and the direction
have all changed. Keep the package, the `@ServiceProvider` registrations and the small Swing
helpers, and write the rest fresh. Old settings migrate (URL and key only).

### Layers

```
swing/      Preferences pane, Sync window, reconcile and conflict dialogs (EDT only)
engine/     SyncService (background), Reconciler, Merger, PushQueue, LookupMapper
jmri/       Adapters over CarManager / EngineManager / CarTypes / CarRoads / EngineModels
api/        RailOpsClient (HTTP), DTOs, ApiException, ProblemDetails
state/      SyncState store (per profile), SettingsStore
fields/     Declarative field specs per kind (owner, JMRI getter/setter, API getter/setter)
```

`engine/` depends on interfaces for `api/` and `jmri/`, so the merge and reconcile logic is tested
without HTTP or a JMRI profile.

### Key design choices

1. **One background thread.** `SyncService` owns a single-thread executor. Every sync run, timer
   tick and "Sync now" goes through it, so runs never overlap. Writes to JMRI managers go through
   `jmri.util.ThreadingUtil.runOnLayout` (verify this is right for operations managers in step 6);
   UI updates through `runOnGUI`. Nothing touches HTTP on the EDT.
2. **Per-profile state in one JSON file.** `<profile>/railops/sync-state.json` (from
   `FileUtil.getProfilePath()`), written atomically (temp file, then rename). It holds the
   installation ID, cursor, the local mirror of links, per-entity shadow values, the push queue
   and unsent conflicts. Settings (URL, key, toggles) stay in `railops.xml` next to it. JSON over
   SQLite: Jackson is already on JMRI's classpath and the data is small. Profiles never share
   either file.
3. **Declarative field specs.** Each synced field is one entry: name, owner (`RailOps`, `JMRI`,
   `Negotiated`), how to read and write it in JMRI, how to read it from the API response, how to set
   it on the upsert row, and a normalizer (trim; `Unknown` and blank become "absent"). The merger,
   the fingerprint, the shadow store and the conflict log all iterate the specs, so adding a field is
   one line. The mapping comes from the parent plan's tables, restricted to fields RailOps has today:

   | Kind | Synced in Phase 1 |
   |---|---|
   | Car | road, number, type, length, color, built (year), comment (off by default) |
   | Engine | road, number, model, length, hp (per JMRI model), comment (off by default) |
   | Not synced, never cleared | owner, model weight, car flags, engine built, kernel, moves, value, rfid, division |

4. **Three-way merge per field.** For each linked entity, compare JMRI's current value, RailOps'
   current value and the shadow. One side changed: copy it across. Both changed to different
   values: the owner wins, the loser goes to the conflict log. `Negotiated` (comment): never
   auto-merge; hold the field and ask. A pure function, unit tested exhaustively.
5. **Pull, then push, in every run.** Pull applies RailOps changes into JMRI and updates shadows.
   Push sends anything still dirty on the JMRI side. Our own upserts come back through the feed; the
   fetched values equal the shadow, so they are no-ops. The cursor advances only after the pulled
   changes are applied and the state file is saved.
6. **Identity.** `externalId` is the JMRI operations ID (`road + number`). Links are mirrored from
   the server (`GET /api/sync/links`) and the server copy wins on startup, so a rebuilt profile with
   the same installation ID recovers. A renumber seen live (property change on the rolling stock)
   repoints the link with `POST /api/sync/links`, then sends the upsert by `id`. A renumber made
   while the add-on was off looks like a delete plus a create; it goes to the reconcile screen, with
   the fingerprint used to suggest the pairing. Never auto-applied.
7. **Lookups map many-to-one, and unmapped values hold the row.** Fetch car types, locomotive
   models, railroads and manufacturers on every run (manufacturers are global and not in the feed).
   Map JMRI text to RailOps IDs through lookup links. A row whose type, model or road has no mapping
   is held for the mapping screen; the rest of the batch goes. When RailOps assigns a lookup that has
   no link, register its name in JMRI (`CarTypes`, `CarRoads`, `EngineModels`) and link it as
   primary. When the JMRI value already maps to the RailOps lookup, leave it alone.
8. **Deletes ask.** A RailOps tombstone lists the JMRI item as "deleted in RailOps" in the Sync
   window, with "Delete in JMRI" or "Unlink" (default). A linked JMRI item that disappears is
   unlinked and reported; RailOps is never told to delete. Missing with no tombstone (for example
   after a `410`) is "unknown", never a delete.
9. **First run is a reconcile, not a push.** Record `headSequence`, page the full roster from the
   list endpoints, propose matches by natural key, show match/create/skip for user approval, write,
   then replay the feed from the recorded sequence.

### Rejected

- **Patching the old services.** Every method targets removed endpoints.
- **JMRI's JSON server.** Per `CLAUDE.md` and the parent plan.
- **Auto-sync on first run.** Hundreds of duplicates on an existing roster.
- **Storing the RailOps ID in an operations car field** (`rfid`, `value`). They are user fields.

## Implementation steps

Each step ends compiling (`mvn antrun:run -Danttarget=debug -DskipTests`) with its tests passing.
Steps 1 to 4 can land without any user-visible sync.

### 1. Clean out and lay the foundation

1. Delete `RailOpsSync`, `configurexml/RailOpsSyncXml`, `config/Roster`, `services/RosterSyncService`
   and everything under `models/`. Remove their references from `RailOpsXml` and the panels.
2. Remove the `AutoSave` calls from `ApiSettings.dispose()` (replaces the pending commented-out
   version).
3. Move settings to `<profile>/railops/railops.xml`. On first load, if the old
   `<userfiles>/railops/railops.xml` exists, copy the URL and key across and leave the old file.
4. Add `state/SyncState` and its store: atomic write, schema version field, generate the
   installation ID (GUID) on first load and never regenerate it.
5. Move all user-facing strings to `RailOps.properties` as they are touched.
6. Add the first tests under `java/test/jmri/jmrit/railops/`: settings migration, state round trip,
   installation ID stability. Use JMRI's `JUnitUtil.setUp()` and a temporary profile.

### 2. API client

1. `api/RailOpsClient` on `java.net.http.HttpClient`: `X-Api-Key` header, connect timeout 10 s,
   request timeout 30 s, `User-Agent: RailOps-Sync-JMRI/<Version>`. One shared `ObjectMapper`
   (ignore unknown properties).
2. DTOs for the sync schemas and the four lookup lists, written from `api-spec.json`. Upsert rows
   serialize optional fields with three states: absent, null, value. Use a small `Patch<T>` holder
   plus a Jackson serializer or `@JsonInclude(NON_ABSENT)` with a custom filter; test the JSON.
3. Error mapping: parse `ProblemDetails`; 401 and 403 stop the service and show "key rejected" in
   the preferences pane, with no retries; 409 retries the batch once; 410 triggers a full
   reconcile; network errors and 5xx back off exponentially with jitter (cap about 15 min).
4. Paging helper for `X-Pagination-*` headers (links, conflicts, list endpoints).
5. Tests against the JDK's `com.sun.net.httpserver.HttpServer` with canned responses captured from
   the Aspire stack.

### 3. Settings pane and Test Connection

1. Register a `PreferencesPanel` ("RailOps Sync") in place of the separate settings frame: API key
   (masked), base URL under an "Advanced" section (keep `ApiUrlWarning`), comment sync toggle (off),
   sync interval, and a Test Connection button.
2. Test Connection calls the handshake with `protocolVersion=1` and shows `accountName`, or the
   incompatibility or auth error. Runs off the EDT.
   Local dev uses the Aspire stack's plain HTTP endpoint, `http://localhost:5000/`, which answers
   without redirecting to HTTPS (checked 2026-11-12). Java does not trust the .NET dev certificate
   on `https://localhost:5001`, so the client does no special trust-store handling.
3. Drop `RailOpsSettingsFrame` and `RailOpsSettingsAction` once the pane works, or keep the action
   as a shortcut that opens the preferences window at this pane.
   Done 2026-11-12: the frame and old panel are gone; `RailOpsSettingsAction` now extends
   `apps.gui3.tabbedpreferences.TabbedPreferencesAction` and opens the pane. That is the add-on's
   one dependency on the `apps` package; no architecture rule forbids it.

### 4. JMRI adapters and field specs

1. `jmri/` adapters that read and write operations cars and engines, and register values in
   `CarTypes`, `CarRoads`, `CarColors`, `CarLengths` and `EngineModels`. Read through the managers,
   write on the layout thread.
2. `fields/CarFields` and `fields/EngineFields` per the table in "Approach". Confirm in a scratch
   profile: length units (scale feet, integer), what `built` holds (year string, sometimes `MM-YY`),
   and engine hp living on the model. Record the findings in the spec comments.
3. Fingerprint: SHA-256 over the normalized synced JMRI values, hex.
4. Tests with `JUnitUtil.initOperations…` style setup (find the current helper names in
   `java/test/jmri/jmrit/operations/`): read and write each field, `Unknown` maps to absent, JMRI-only
   fields are untouched after a write.

   Done 2026-11-12 (`fields/`, `jmri/OperationsRoster`). Findings from JMRI source, the Mill Valley
   profile and the local API:
   - Car length is a whole-number string in the profile's unit (feet there; meters are converted,
     lossily, so the merger must compare each side in its own form).
   - JMRI `built` is free text documented as `YYYY`, `MM-YY` (1900s) or `MM-YYYY`. RailOps accepts
     `YYYY` and `MM/YYYY` and silently stores anything else as unknown, so other text is held.
   - **Engine length lives on the model too**, not just hp. Both are flagged `onModel`.
   - The API returns null for unknown length, hp and build date, and `""` or null for empty notes.
   - Renaming road or number into an ID another item holds makes JMRI dispose one of them. The
     adapter refuses that, and orders the two setters so the intermediate ID is free.
   - The fingerprint leaves out road, number (a renumber changes them) and comment (a setting).

### 5. Lookup mapping

1. `engine/LookupMapper`: load RailOps lookups and lookup links, build JMRI text to RailOps ID maps
   per kind, propose matches by normalized name (case, spaces and punctuation ignored).
2. Mapping dialog: one tab each for car types, models and roads. Per JMRI value: matched lookup,
   proposed match, or "create in RailOps". Creating calls `POST /api/car-types`,
   `/api/locomotive-models` or `/api/railroads` (check each create request's required fields in the
   spec; railroads need more than a mark), then links it. Save links in one `POST /api/sync/links`.
3. Primary handling as in the backend plan's "Lookup mapping": first link is primary, pushing does
   not collapse values, RailOps assignments write the primary value.
4. Tests: normalization, proposal, the "leave a mapped value alone" rule.

   Done 2026-11-12: `engine/LookupMapper`, `engine/LookupMappingService`, `swing/LookupMappingFrame`
   (opened from the Sync window). Choices:
   - Only JMRI values in use (plus values that already have a link) are listed, not every name in
     JMRI's lists.
   - Unmatched values default to "not mapped". Nothing is created in RailOps unless the user picks
     "Create in RailOps" (or "Create All Unmatched") and confirms.
   - Creating a road uses the JMRI road as both name and reporting mark; roads over 10 characters
     must be mapped to an existing railroad. A model is created with JMRI's type (Diesel, Electric
     or Steam, otherwise Unknown) and hp.
   - `isPrimary` is left to the server (first link primary). No UI to change the primary yet.
   - Against the Mill Valley profile and local data: 56 of 71 roads, 12 of 20 car types and all 12
     models get a suggested match.

### 6. First-run reconcile

1. `engine/Reconciler`: handshake (stop if not compatible), record `headSequence`, page cars and
   locomotives from the list endpoints, load links.
2. Classify every JMRI item and every RailOps item: linked, natural-key match, JMRI-only, RailOps-only,
   held (unmapped lookup).
3. Reconcile dialog: a table per kind with match/create/skip per row and "apply to all" for each
   group. For matched pairs that differ, show the fields and which side will win under the owner
   rules.
4. Apply: upsert approved JMRI-side rows in batches of 200 (`matchNaturalKey: true` for approved
   matches, `externalId` always, fingerprint included), create approved RailOps-only items in JMRI,
   seed shadows from the returned `item`, save state, then replay the feed from the recorded
   sequence.
5. Run cars first, end to end, then locomotives. Progress bar with counts and a Cancel that stops
   between batches.

   Done 2026-11-12: `engine/Reconciler`, `engine/ReconcileItem`, `engine/RosterKind`,
   `swing/ReconcileFrame` (opened from the Sync window with "Match Cars and Engines..."), and
   `state/TrackedItem` for the per-item shadows. Choices and findings:
   - Approved matches are sent by `id` rather than `matchNaturalKey`. The server writes the link
     for any resolved row (`SyncRowResolver.WriteLink`), and `id` pins the exact pair the user
     approved. Natural keys compare the road number exactly (the server uses ordinal comparison).
   - RailOps-only items created in JMRI are linked with a no-change upsert by `id`, so every link
     goes through one path and returns the `item` for the shadow.
   - Defaults: pairs are linked; JMRI-only and RailOps-only items are skipped unless the user
     picks "Create" (per row or "Create All"). Already linked items are counted, not listed.
   - First-run field rules: equal values agree; an empty side is filled from the other; otherwise
     RailOps wins (it owns every Phase 1 field). A comment that differs, and engine length and hp
     (on the JMRI model), are left as they are and get no shadow, so the incremental sync treats
     them as undecided. Length and hp are written to a model only when it has no value.
   - Held: unmapped road, type or model; a built date RailOps cannot store; a JMRI item with no
     car type or model (RailOps requires one to create); a natural key whose RailOps item is linked
     to another JMRI ID; a RailOps item whose road and number JMRI already has.
   - A RailOps lookup with no JMRI link is registered under its own name and linked when an
     approved item needs it. A name already linked to another lookup is not reused.
   - The head sequence is recorded at the first load and kept across cancelled runs. It becomes
     the cursor when a run finishes both kinds; the replay itself is step 7's first pull.
   - `ThreadingUtil.runOnLayout` is `runOnGUI` in JMRI 5.x, so operations writes already run on
     the EDT (resolves that risk).
   - Not done here: skipped items are not remembered, so they show again next time; step 7 must
     ignore unlinked RailOps items in the feed. Not yet run against live data.

### 7. Incremental sync engine

1. Pull: page `GET /api/sync/changes` from the cursor until `hasMore` is false. Group IDs by type;
   fetch roster rows in batches of 500; reload lookups if any lookup changed. Merge each row with
   `Merger`, apply to JMRI, update shadows. Handle tombstones per "Deletes ask".
2. Push: compute dirty JMRI items (current values against shadows), queue them with their shadows,
   upsert in batches of 200. Per-row `Failed` stays in the queue with its error code shown in the
   Sync window; `Sync.RowLinkedItemDeleted` becomes a delete prompt; `Sync.RowRoadNumberInUse` on a
   swap goes through a temporary number.
3. Conflicts: write each owner-resolved conflict locally, then `POST /api/sync/conflicts` with
   client-generated IDs; retries are safe. Negotiated fields wait for the user and are sent when
   resolved.
4. Save state after each phase of a run; a crash mid-run resumes from the queue and the last saved
   cursor.
5. Tests: `Merger` truth table, echo suppression, cursor only advancing after apply, retry of a
   dropped upsert response yielding `Unchanged`, 410 falling back to reconcile.

   Done 2026-11-12: `engine/Merger`, `engine/SyncEngine`, `state/ConflictRecord`, and a Sync Now
   button in the Sync window (the full window is step 9). Choices and findings:
   - No separate push queue. Dirty items are worked out each run from JMRI's current values and
     the shadows, which are already durable, so offline edits and a crash mid-run are both
     covered. A failed row keeps its old shadow and is sent again next run; the problem is kept
     on the tracked item for the Sync window.
   - A run merges every linked item that is in the feed, is dirty in JMRI, or was marked for a
     recheck, and fetches each of them, so a push always merges against RailOps' current values.
     Our own upserts come back through the feed and merge as no-ops.
   - JMRI is written before the upsert. A RailOps renumber renumbers JMRI, and the row carries the
     new `externalId`, so the server repoints the link. If that row fails, the item is marked
     `linkPending` and retried.
   - A field with no agreed value (no shadow, from step 6's "left as is") that differs, and a
     comment changed on both sides, open a conflict for the user. `resolveConflict` sets the
     shadow to the losing value and marks the item for a recheck, so the next run copies the
     winner across. An open conflict that the sides later agree on is dropped.
   - Engine hp and length follow the decision under "Risks": RailOps values reach the JMRI model
     only when every linked locomotive of that model agrees (engines waiting on that are merged
     again when another engine of the model is); otherwise a `MODEL` conflict opens. When an
     engine's model changes, its hp and length agree only if the new model already matches.
   - Owner-resolved conflicts are sent with `winningSide`. Open conflicts stay local and are sent
     once resolved (see "Backend gaps"). The last 500 sent conflicts are kept for display.
   - Tombstones mark the item `deletedInRailOps`; `settleDeleted` unlinks it, optionally deleting
     the JMRI item. `Sync.RowLinkedItemDeleted` does the same. Missing from a fetch with no
     tombstone is reported, never treated as a delete.
   - A 410 merges every linked item and sets the cursor to the handshake's `headSequence`. RailOps
     items that are not linked are counted and left to the reconcile window.
   - Lookups are fetched every run. A RailOps lookup with no JMRI link is registered and linked as
     in step 6.
   - Not done here: the swap through a temporary number (`Sync.RowRoadNumberInUse`) needs JMRI
     renumbers, which step 8 tracks; a linked JMRI item that is gone is flagged `missingInJmri`
     and kept linked for step 8's renumber check. Nothing stops Sync Now and the reconcile window
     running at once until step 9's single executor. Not yet run against live data.

### 8. Live change tracking

1. Listen to `CarManager` and `EngineManager` for adds and removes, and to each rolling stock for
   property changes. Find the property names that fire on road, number and type changes in
   `RollingStock` rather than assuming them.
2. On a road or number change: record old and new IDs in state, repoint the link, mark dirty.
3. Debounce JMRI changes (about 30 s) and schedule a run.
4. On a linked item removed: unlink and report.
5. Detect offline renumbers on startup (link whose `externalId` is gone plus an unlinked item with
   the same fingerprint) and send them to the reconcile screen.

   Done 2026-11-12: `engine/ChangeTracker`, swap handling in `SyncEngine`, fingerprint pairing in
   `Reconciler`. Choices and findings:
   - JMRI renumbers in place: `RollingStockEditFrame.save` calls `setRoadName` then `setNumber` on
     the same object, and each fires `id` with the old and new IDs (`Xml.ID`), plus
     `rolling stock road` or `rolling stock number`. A delete (`deregister`, `deleteAll`) fires only
     the manager's `RollingStockListLength`, with no item, so the tracker compares the objects it
     watches with the manager's list once per burst of list events.
   - Events are queued in order and applied under a run lock on `SyncStateStore` (sync runs, the
     reconcile window and the tracker all take it). The tracker only `tryLock`s on the EDT and
     retries a second later, because a run holds the lock while it writes to JMRI on the EDT.
     `resolveConflict` and `settleDeleted` must be called off the EDT for the same reason.
   - A renumber moves the tracked item to the new ID and records the ID RailOps' link still has
     (`linkedAs`, which replaces `linkPending`), so a chain of renumbers or a swap through a spare
     number ends at the right link. The next run sends the new `externalId` and number; the
     separate `POST /api/sync/links` from design choice 6 is not needed, because the upsert row
     repoints the link. Renumbers the engine itself makes are not queued.
   - A linked item deleted in JMRI is marked, and the next run deletes its link and stops
     tracking it. RailOps keeps the item. The summary counts them.
   - Swaps: two rows that swap road numbers fail with `Sync.RowLinkMismatch` (each external ID is
     still linked to the other item) or `Sync.RowRoadNumberInUse`. Refused rows are sent once more,
     which settles a chain (A to B, B to C). Rows still blocked only by each other are moved to a
     temporary road number and external ID (`railops-swap-<id>`), then sent again. The item is
     marked `parked` before that call, so if the run stops halfway the next run treats RailOps'
     road and number as unchanged and sends the real ones; the temporary number never reaches
     JMRI. A number held by an unlinked RailOps item is reported, not parked.
   - Offline renumbers: in the reconcile window, a link whose JMRI ID is gone is paired with an
     unlinked JMRI item that has the fingerprint the link recorded. The pair is shown as a match
     with a note and changes nothing until Apply; applying sends JMRI's new number to RailOps and
     repoints the link. Identical cars (same fingerprint) are paired only if the road tells them
     apart; otherwise nothing is guessed.
   - Debounce: the tracker fires `SETTLED` after 30 s without changes to a synced field. Nothing
     listens yet; step 9's scheduler starts a run on it. The tracker starts when the Sync window
     opens (a TODO for step 9 to start it with JMRI), so a renumber made before that is an offline
     one.
   - Not handled: two items that swap numbers while the add-on is not running look like two
     linked items whose values changed, not a renumber, and are merged as such. Not yet run against
     live data.

### 9. Sync window (manual sync only)

Automatic syncs are tabled (decided 2026-11-12): no timer and no sync on JMRI changes for now. A
sync runs only when the user clicks Sync Now. See "Deferred" under "Out of scope".

1. Start `ChangeTracker` with JMRI from the existing `StartupActionFactory` registration (or a
   `PreferencesManager` if that loads earlier), when a key is set and the first reconcile is done,
   so renumbers and deletes are seen even before the Sync window opens. It only records; it never
   syncs. Its `SETTLED` event stays unused.
2. Run Sync Now, conflict choices and delete choices on one background thread, so they never
   overlap and nothing blocks the EDT (`resolveConflict` and `settleDeleted` wait for the run lock).
3. Rewrite `RailOpsSyncPanel` as the Sync window: status line (last sync, account), Sync Now,
   pending items (held rows, delete prompts, failed rows, missing in JMRI), open conflicts with a
   choice of side, recent conflicts, and the mapping and reconcile buttons. Keep "Open RailOps"
   from `OpenWebAppAction`.
4. On JMRI shutdown (`ShutDownManager` task), let a running sync finish its current batch.

   Done 2026-11-12: `engine/SyncService`, `engine/SyncStatus`, `engine/TrackerStartup`, and the
   rewritten `swing/RailOpsSyncPanel`. Choices and findings:
   - `TrackerStartup` is a `PreferencesManager`, so JMRI calls it for every profile load without
     the user adding a startup action. It starts the tracker on the GUI thread after startup, and
     only for a profile with a key and a finished first reconcile, because watching cars loads
     the operations roster.
   - `SyncService` is one daemon thread. Sync Now, conflict choices, delete choices and the
     window's status read all queue on it, so the window never reads state a run is changing
     and nothing waits on the run lock on the EDT. On shutdown it waits up to 30 s, then
     interrupts; per-batch saves and the end-of-run cursor make that safe.
   - The window: a status line (last sync time and account, saved in the state; linked counts;
     the last result or choice in this session), a "Needs Attention" table (open conflicts,
     deleted in RailOps, missing in JMRI, deleted in JMRI and waiting to unlink, items that did
     not sync) with Keep JMRI Value, Keep RailOps Value, Delete in JMRI and Keep in JMRI, Unlink
     for the selected rows, a "Recent Conflicts" table (newest 200), and the three action rows.
     The roster count box and Refresh Counts are gone; the linked counts replace them. The
     problems dialog after a sync is replaced by the table.
   - A conflict choice is saved at once and applied by the next Sync Now; the window says so.
   - The preferences pane no longer shows the sync interval (the setting is kept for later).
   - Not done: "missing in JMRI" has no action in the window; the note points to Match Cars and
     Engines, which pairs renumbers. Not yet run against live data.

### 10. Packaging and release

1. Build a separate add-on JAR containing only `jmri/jmrit/railops/**`, its properties files and
   the generated `META-INF/services` entries for its `@ServiceProvider` classes, compiled against
   the matching `jmri.jar`. The build script lives in a new top-level `railops-addon/` folder with
   its own Ant or Maven file, so upstream merges stay clean.
2. Declare JMRI 5.7.1 as the minimum (settings `lib/` folder), and test against the oldest and
   newest supported releases.
3. Bump `version.*` in `RailOps.properties`; show the version in the preferences pane and the
   `User-Agent`.
4. Write user-facing install and first-sync docs (where they live is a decision for later).

**Done 2026-11-17 (1 to 3).**

- `railops-addon/build.xml` compiles only `jmri/jmrit/railops/**` against an installed JMRI
  (`jmri.home`), with an empty source path so no JMRI class comes from this repo's sources. The
  ServiceProvider processor writes services files listing only the add-on's four providers. The JAR
  is `build/railops-sync-<version>.jar`. The old `jar-railops` target in the upstream `build.xml`
  (which copied JMRI's whole services files) is removed, so `build.xml` matches upstream again.
- `ant linkcheck` (`railops-addon/LinkCheck.java`) checks every class, method and field the JAR uses
  from JMRI and the libraries JMRI ships against another install. The JAR built against JMRI 5.16
  links cleanly against 5.7.1 (the release archive's `jmri.jar` and `lib`), 5.16 and this repo's
  5.17 development build.
- Building against 5.16 found two breaks, both fixed: `JsonNode.properties()` is Jackson 2.15 and
  JMRI 5.7.1 to 5.16 ship 2.13 (now `fieldNames()`), and JMRI renamed `Car.getColor`/`setColor` to
  `getColorName`/`setColorName` after 5.16 with no alias (now `fields/CarColor`, which finds
  whichever pair the running JMRI has).
- Version is 2.0.0.0. The preferences pane and the `User-Agent` already showed it.
- `railops-addon/README.md` covers building, checking and installing. Item 4 (user docs) is still
  open.
- Not done: verification item 11 (install the JAR into a stock JMRI and see the menu, pane and
  startup action) needs a running JMRI.

### 11. DecoderPro roster (follow-on within Phase 1)

The parent plan wants locomotives synced to both the DecoderPro roster and operations engines, with
the add-on owning their correspondence by road and number. Do this after steps 1 to 10 work for
operations engines: match `RosterEntry` by road and number, stash the RailOps ID in
`attributepairs` under `railops.id`, sync `roadName`, `roadNumber`, `model`, `mfg` and `comment`,
and define the winner when the roster entry and the engine disagree.

## Verification

Against the Aspire stack (`http://localhost:5000`), a real API key and a scratch JMRI profile:

1. Test Connection shows the account name; a bad key shows "key rejected"; a forced
   `protocolVersion` mismatch shows incompatible and stops sync.
2. First run on a 50-car, 10-engine profile with an existing overlapping RailOps roster: matches
   are proposed, no writes happen before approval, and after approval there are no duplicates on
   either side.
3. Unmapped car type: that car is held, the rest sync; mapping it releases the car on the next run.
4. Edit a car's color in RailOps: it appears in JMRI within one run. Edit its length in JMRI: it
   appears in RailOps. Edit the type on both sides: RailOps wins and a conflict shows in the Sync
   window and in `GET /api/sync/conflicts`.
5. Renumber a car in JMRI while running: the RailOps car keeps its ID and the link is repointed.
   Renumber one with JMRI closed: it shows in the reconcile screen, paired by fingerprint.
6. Delete in RailOps: JMRI asks, and "Unlink" keeps the JMRI car. Delete in JMRI: RailOps still has
   the car and the link is gone.
7. Kill the network mid-push, restore it: no duplicates, retried rows come back `Unchanged`.
8. Owner, weight and car flags in JMRI are unchanged after every scenario above.
9. The UI stays responsive throughout; JMRI shuts down cleanly during a sync.
10. Two profiles with different keys sync independently and have different installation IDs.
11. The add-on JAR alone, dropped into a stock JMRI 5.7.1 install's settings `lib/`, registers its
    menu, pane and startup action.

**Run 2026-11-17.** Items 1 to 8 and 10 are automated in `java/test/jmri/jmrit/railops/engine/LiveSyncTest.java`,
which skips itself unless `RAILOPS_LIVE_KEY_FILE` names a file holding a key for a throwaway account.
It seeds both sides with per-run road numbers, drives the add-on's own classes against the API and
deletes what it created (the conflicts it records stay, since the API cannot delete them). Item 10
also runs when `RAILOPS_LIVE_KEY_FILE_2` names a key for a second account; it touches only cars it
creates there and skips that account's existing roster at reconcile. All 9 passed against the local
Aspire stack. Notes:

- Item 1 checks the incompatible case two ways: the server answers `compatible: false` for
  `protocolVersion=999`, and a sync whose handshake says incompatible stops before sending a
  pending JMRI edit.
- Item 3 also covers a car held at reconcile: once its type is mapped, reconciling again offers it.
- Item 7 simulates the response being lost after the server applied the rows; the retry comes back
  `Unchanged` for each row and creates nothing.
- Item 5 found a bug, now fixed: link fingerprints went stale whenever RailOps values were written
  to a JMRI item (at the reconcile match, and on any later sync where only RailOps changed), so a
  renumber made while JMRI was closed was offered as a new car instead of being paired. The match
  now records the fingerprint the item has after the RailOps values are written; each tracked item
  keeps the fingerprint last sent, and a sync sends a row to refresh the link whenever it changes.
  Existing profiles have no stored fingerprint, so their first sync after this change sends every
  linked item once (each comes back `Unchanged`).
- Item 9 (UI responsiveness, clean shutdown during a sync) was checked by hand in a running JMRI on
  2026-11-17 and works. Item 11 waits for step 10.
- Item 10 runs a second profile (its own state file, roster and key) in the same JVM: the two
  installation IDs differ, nothing either profile does shows up in the other account or the other
  profile's state, and a RailOps edit in the second account reaches only the second profile.

## Risks / open questions

- **Packaging location (decided 2026-11-12).** A new top-level `railops-addon/` folder holds the
  add-on JAR build. It sits outside the package but touches no upstream files.
- **Engine hp and length live on the JMRI model (decided 2026-11-12).** RailOps keeps them per
  locomotive; no backend change. Two RailOps locomotives of the same model with different values
  cannot both be represented in JMRI, so step 7 applies:
  - JMRI to RailOps: a change to a model's hp or length is sent to every linked engine of that
    model.
  - RailOps to JMRI: a value is written to the model only when every linked RailOps locomotive of
    that model agrees. Otherwise the model is left as it is and a conflict is logged for each
    locomotive that differs.
  - First run (step 6) is unchanged: differing values are left alone with no shadow.
- **Car `built` format (resolved 2026-11-12).** RailOps accepts `YYYY` and `MM/YYYY`; JMRI's
  documented forms are converted and anything else is held, not sent. See step 4.
- **API key at rest.** The key sits in plain text in `railops.xml`, as it does today. Acceptable for
  a hobby desktop app, but note it in the user docs.
- **JMRI threading for operations writes (resolved 2026-11-12).** `runOnLayout` delegates to
  `runOnGUI` in JMRI 5.x, so writes run on the EDT, where operations frames listen.
- **Rolling stock property names (resolved 2026-11-12).** `id`, `rolling stock road` and
  `rolling stock number` on the item for renumbers; the manager's `RollingStockListLength` for adds
  and deletes. See step 8.
- **Backend gaps to raise, not work around.** Anything found during steps 2 to 7 goes in a note to
  `services-v2`, per `CLAUDE.md`. So far:
  - `POST /api/car-types`, `/api/locomotive-models` and `/api/railroads` return `400` with a bare
    domain error (`{code, name}`) rather than problem details, and a duplicate name or reporting
    mark is a `400`, not a `409`. The add-on reads both shapes, but the error contract should be
    consistent.
  - An open conflict (no `winningSide`) has no unambiguous place for the two values: the request
    only has `winningValue` and `losingValue`, and resolving it later cannot change them. The
    add-on keeps open conflicts local and sends them once resolved. Fix: add side-named values
    (`railOpsValue`, `externalValue`), or let a resolution set the values.

## Out of scope

- **Deferred: automatic syncs** (tabled 2026-11-12). The original step 9 had a `SyncService` that
  ran every 15 minutes, on `ChangeTracker`'s `SETTLED` event (30 s after the last JMRI edit) and
  on Sync Now, and paused when the key was rejected or the protocol incompatible. The pieces it
  needs are in place: the run lock, the tracker and its debounce.

- JMRI-only roster fields (owner, model weight, car flags, engine built). Blocked on the backend
  follow-up; the add-on only promises not to clear them.
- `Idempotency-Key` (backend follow-up; Phase 1 upserts are idempotent without it).
- Decoder data (Phase 2), locations and tracks (Phase 3), trains (Phase 4).
- A web UI for conflicts.
- Faster polling while a RailOps operating session is active (needs a server signal that does not
  exist yet).
