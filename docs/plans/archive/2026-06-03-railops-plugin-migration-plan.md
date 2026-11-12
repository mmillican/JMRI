# RailOps Plugin Migration Plan

Living plan for updating the JMRI RailOps plugin (`java/src/jmri/jmrit/railops/**`)
from the original "v1 / API-key" RailOps service to the current `RailOps API v1`
(spec at `https://localhost:5001/swagger/v1/swagger.json`).

The current plugin pushes the local JMRI Operations roster (cars + locomotives) to
a remote "Collection" via a JSON bulk upsert, authenticated with a static `ApiKey`
header. The new API has reshaped almost every surface the plugin touches: routes,
identifiers, auth, the upsert mechanism, and the data model.

This document covers:

1. **What the plugin does today** — quick snapshot so the diff makes sense.
2. **API surface changes** — endpoint-by-endpoint and field-by-field deltas.
3. **Authentication** — options now that API keys no longer exist.
4. **General improvements** — usability/quality work to bundle with the migration.
5. **Suggested phasing** — an order to execute the work.

---

## 1. Plugin snapshot (current state)

Package: `jmri.jmrit.railops`

| Area | File | Behavior |
|------|------|----------|
| Config | `config/ApiSettings.java` | Stores `_apiUrl` + `_apiKey`; default URL `https://prod-api.railops.app/`. Sends `ApiKey: <key>` header. |
| Config | `config/Roster.java` | Stores `collectionId` (int) + `lastSyncTime` (never displayed). |
| Config | `config/RailOpsXml.java` | Persists `ApiSettings` + `Roster` to `<userfiles>/railops/railops.xml`. |
| HTTP | `services/RailOpsApiService.java` | Thin wrapper around `java.net.http.HttpClient`; `getSingle`, `getList`, `post`. URLs are relative + joined with `ApiSettings.getApiUrl()`. |
| Sync | `services/RosterSyncService.java` | `getCollections`, `getLocomotives`, `getCars`, `upsertLocomotives` (POST `locomotives/bulk`), `upsertCars` (POST `cars/bulk`). |
| Models | `models/{BaseRosterItemModel,CarModel,LocomotiveModel,ModelCollection}.java` | Mirrors old API response shapes (int ids, flat fields). |
| Upsert models | `models/roster/{Upsert*,BulkUpsert*}.java` | Builds the bulk request body with `compareMode` (`Id` or `ReportingMarksAndNumber`). |
| UI | `swing/RailOpsSyncPanel.java` | Tools-menu panel with count summary and a "Sync to RailOps" button. Maps JMRI Engine/Car → Upsert DTOs. |
| UI | `swing/RailOpsSettingsPanel.java` | Settings form: API URL, API key, collection dropdown. |
| UI | `swing/RailOpsSettingsFrame/Action.java` | Hosts the settings panel. |
| UI | `swing/OpenWebAppAction.java` | Opens `Bundle.getMessage("webApp.url")` in a browser. |
| UI | `swing/RailOpsSyncStartUpActionFactory.java` | Registers the Tools menu entry. |
| UI | `swing/ApiUrlWarning.java` | Red banner shown when API URL is non-default. |
| Dead code | `RailOpsSync.java`, `configurexml/RailOpsSyncXml.java` | Stub class persisting a `testval` string. Not referenced by sync flow. |

Notable design facts:

- One-way push only (local JMRI → RailOps). No pull merge.
- Bulk upsert payload chooses match key via `UpsertCompareMode.ReportingMarksAndNumber`.
- Every sync runs on the EDT — UI freezes during the HTTP round trip.
- No retry/backoff, no timeout configuration, no `ProblemDetails` parsing.
- No tests for any of it.

---

## 2. API surface changes

### 2.1 Routes

All useful endpoints now live under `/api/...` (with `/users/...` as a second
top-level segment). The old plugin uses bare paths like `collections`,
`locomotives?collectionId=...`, `cars/bulk`.

| Old call | New equivalent | Notes |
|---|---|---|
| `GET collections` | `GET /api/model-railroads` (workspaces) **or** `GET /users/current/accounts` (tenants) | The old "Collection" concept collapsed into two layers: **Account** (tenant) and **Model Railroad** (workspace within an account). See §2.3. |
| `GET locomotives?collectionId={id}` | `GET /api/locomotives?RailroadId={uuid}&Page=&PageSize=` | Account is selected via `X-Account-Id` header, not query string. Filter on the **owning Railroad** (the reporting mark / road), not the workspace. |
| `GET cars?collectionId={id}` | `GET /api/cars?RailroadId={uuid}&Page=&PageSize=` | Same. |
| `POST locomotives/bulk` | **Removed.** Use `POST /api/locomotives/import` (multipart CSV) **or** loop `POST /api/locomotives`. | See §2.5 for the trade-off. |
| `POST cars/bulk` | **Removed.** Use `POST /api/cars/import` (multipart CSV) **or** loop `POST /api/cars`. | Same. |
| `n/a` | `POST /api/locomotives/{id}/decoder` | Decoder is a sub-resource — separate call after locomotive create/lookup. |

New endpoints the plugin should learn about:

- `GET /api/roster/stats` — server-side counts; cheaper than paging full lists.
- `GET /api/roster/suggestions/{car,locomotive}?railroadId=&roadNumber=` — server-side enrichment (suggested length, weight, type, etc.) keyed by the railroad's reporting mark and the road number. Big win for JMRI rosters that are sparsely filled in.
- `GET /api/car-types`, `GET /api/locomotive-models`, `GET /api/model-manufacturers`, `GET /api/railroads` — lookups required to resolve the UUIDs that car/loco POSTs now demand.
- `GET /api/accounts/current`, `GET /users/current`, `GET /users/current/accounts` — used during sign-in flow to pick a tenant.

### 2.2 IDs

Every resource ID is now a **UUID string** (`uuid` format), not an `int`. This
propagates through every model class:

- `BaseRosterItemModel._id` (int) → `String id` (UUID)
- `BaseRosterItemModel._collectionId` (int) → drop (no longer addressable per item; tenant via header)
- `ModelCollection._id` (int) → `ModelRailroad.id` (UUID)
- `Roster.collectionId` (int field in `railops.xml`) → `accountId` + `modelRailroadId` (UUIDs in `railops.xml`)
- All callers of `Integer.parseInt(...)` for collection IDs go away.

### 2.3 Tenancy ("Collection" is gone)

The old API's "Collection" was effectively a tenant. The new API splits this:

- **Account** = tenant. Selected per-request via `X-Account-Id: <uuid>` header.
  A user can belong to multiple accounts (see `GET /users/current/accounts`).
- **Model Railroad** = a workspace within the account (multiple model railroads
  per account possible — `GET /api/model-railroads`). Holds catalog data like
  scale, logo, locations, sessions, etc.

Implication for the plugin's settings UI:

- Replace the single "Collection" combobox with a **Model Railroad** picker
  filled from `GET /api/model-railroads`. No Account picker is needed because
  the account-scoped PAT (see §3.2) already identifies the tenant.
- The car/loco roster currently lives at the **Account** level — the
  `RailroadId` query parameter on `GET /api/cars` / `/api/locomotives` is for
  filtering by the **prototype railroad** (BNSF, UP, etc.), not by workspace.
  So syncing the JMRI roster doesn't technically need a Model Railroad either;
  the picker is needed once we start syncing locations/trains/sessions (out of
  scope for v1).

### 2.4 Cars and locomotives — field-by-field

#### `LocomotiveApiResponse` vs current `LocomotiveModel`

| Current field (plugin) | New field (API) | Change |
|---|---|---|
| `id` (int) | `id` (uuid) | type change |
| `collectionId` (int) | — | dropped (tenant via header) |
| `roadName` (string, free text) | `railroad.reportingMark` (lookup against `/api/railroads`) | **Must resolve to a `RailroadApiResponse.id` UUID** before POST. See §2.6. |
| `roadNumber` | `roadNumber` | same |
| `scale` | — | moved to `ModelRailroad.scale` — no per-item scale |
| `acquiredOn` (string) | `acquiredOn` (`date` format `YYYY-MM-DD`) | tighten format |
| `purchasePrice` (double) | `purchasePrice` (double, nullable) | same |
| `value` (double) | — | dropped |
| `length` (int) | `length` (int, nullable) | same |
| `modelManufacturer` (string) | `manufacturer.name` via `/api/model-manufacturers` | must resolve to `manufacturerId` UUID |
| `weight` (double tons) | `weight` (int tons, nullable) | type tightened to int |
| `owner` | — | dropped (no per-item owner field) |
| `notes` | `notes` | same |
| `model` (string, free) | `model.name` via `/api/locomotive-models` | must resolve to `modelId` UUID |
| `engineType` (string) | `model.type` (DC / DCC etc., on the model lookup) | now on the cataloged model, not the loco |
| — | `horsePower` (int, nullable) | new |
| `decoderFamily`, `decoderModel`, `decoderComments`, `longAddress`, `shortAddress` (on `UpsertLocomotiveModel`) | `POST /api/locomotives/{id}/decoder` with `{address, manufacturer, modelNumber, description}` | **single combined `address` string** (no long/short split); sub-resource POST. |

#### `CarApiResponse` vs current `CarModel`

| Current field | New field | Change |
|---|---|---|
| `id` (int) | `id` (uuid) | type change |
| `collectionId` | — | dropped |
| `roadName` | `railroad.reportingMark` → `railroadId` (uuid) | resolve via `/api/railroads` |
| `roadNumber` | `roadNumber` | same |
| `scale` | — | dropped (lives on `ModelRailroad`) |
| `acquiredOn` | `acquiredOn` (`date`) | tighten format |
| `purchasePrice` | `purchasePrice` (nullable) | same |
| `value` | — | dropped |
| `length` | `length` (nullable) | same |
| `modelManufacturer` | `manufacturer.name` → `manufacturerId` (uuid) | resolve via `/api/model-manufacturers` |
| `weight` (double) | `emptyWeight` + `loadedWeight` (int tons each) | split + type tightened. JMRI exposes `getAdjustedWeightTons()`; map to one or both — recommend setting both equal until JMRI gains separate fields. |
| `owner`, `notes` | `notes` only | owner dropped; consider prefixing into `notes` |
| `type` (string, free) | `carType.name` via `/api/car-types` → `carTypeId` (uuid) | must resolve |
| `color` | `color` | same |
| `isPassenger`, `isCaboose`, `hasFRED`, `isUtility`, `isHazardous` | — | **Not in API.** Options: (a) encode into `notes` as a tag string, (b) request the API team to add a `flags`/`attributes` field, (c) drop. Current draft: (a). |
| — | `capacity`, `buildDate`, `rebuildDate` | new — surface optionally |

### 2.5 Bulk upsert — choosing a replacement

The old `cars/bulk` / `locomotives/bulk` JSON endpoint with `compareMode` is
gone. Two replacements:

1. **`POST /api/cars/import` and `POST /api/locomotives/import`** (multipart
   CSV) — server-side batch with `upsertMode` (0/1/2 — meaning TBD from server
   docs, presumed Insert / Upsert / Replace) and `batchSize`.
   - Pros: one HTTP call for all rows; transactional batches; server handles
     enrichment via reporting marks (`/api/roster/suggestions/*`) automatically.
   - Cons: CSV column contract is not in the OpenAPI body — need to confirm
     header names with the RailOps team. JMRI-side car flags can't be expressed.
2. **Per-item loop** with `POST /api/cars` and `POST /api/locomotives` (then
   `POST /api/locomotives/{id}/decoder`).
   - Pros: precise control, structured DTOs already in the spec, easier to
     report per-row errors, no CSV column negotiation.
   - Cons: chatty — for a 200-car roster, 200+ HTTP round trips. Need
     concurrency / batching client-side.

**Recommendation:** use **CSV import** as the primary path because it matches
the "sync the whole roster" UX, and fall back to per-item POSTs for items the
CSV column set can't represent (e.g. decoder details). Build the CSV in memory
from JMRI's `EngineManager`/`CarManager`, POST it, then for each new locomotive
that has decoder info issue a follow-up `POST /api/locomotives/{id}/decoder`.

> **Open question for RailOps maintainers:** the OpenAPI spec lists the multipart
> form fields but not the CSV column contract or the meaning of `ImportUpsertMode`
> values 0/1/2. We need that contract documented before implementation.

### 2.6 Catalog resolution (CarType, LocomotiveModel, Manufacturer, Railroad)

Cars and locomotives now reference cataloged entities by UUID, not free text.
JMRI Operations stores these as free strings (`Car.getTypeName()`,
`Engine.getModel()`, `RosterEntry.getMfg()`, `Car.getRoadName()`).

Strategy:

1. On sync start, pull the catalog lists once:
   - `GET /api/car-types`
   - `GET /api/locomotive-models`
   - `GET /api/model-manufacturers`
   - `GET /api/railroads`
2. Build case-insensitive lookup maps (name → uuid, reportingMark → uuid).
3. For each JMRI item, resolve the strings against the maps. On a miss:
   - **Auto-create** via the corresponding `POST /api/{car-types,...}` endpoint
     (config option, default on).
   - Or record a warning and skip the field (config option for cautious users).
4. Cache the resolved maps inside the sync session and persist a JMRI-string →
   UUID lookup to disk so subsequent syncs don't re-query (invalidate on demand).

### 2.7 Error handling

Every error response uses RFC 7807 `ProblemDetails`. The plugin currently
catches `Exception` and shows a static message. It should:

- Deserialize 4xx bodies into `ProblemDetails` and surface `.title` / `.detail`.
- Distinguish 401 (auth expired — prompt re-login) from 403 (account/permission
  problem) from 4xx validation errors.

---

## 3. Authentication

### 3.1 What the new API supports today

From `components.securitySchemes`:

| Scheme | Type | How |
|---|---|---|
| `OAuth2` | `oauth2` implicit flow | AWS Cognito at `https://dev-auth.railops.app/oauth2/authorize`; scopes `openid email profile`. |
| `Bearer` | `http` bearer (JWT) | `Authorization: Bearer <jwt>` |
| `AccountId` | `apiKey` in header | `X-Account-Id: <uuid>` — selects the tenant |

Every protected endpoint lists those three as the security requirement. There
is **no API-key scheme yet** — confirmed by inspecting every `securityScheme`
in the spec. The old `ApiKey: <static>` header will not authenticate any call,
so this is the part of the migration that requires backend work before the
plugin can ship anything useful.

### 3.2 Chosen approach: account-scoped Personal Access Tokens

Add a Personal Access Token (PAT) scheme to RailOps. UX mirrors the old
plugin's experience exactly:

1. User signs into the RailOps web app.
2. Goes to **Account → API Keys**, clicks **Create key**, names it (e.g.
   "JMRI on desktop"), copies the opaque token.
3. Pastes it into JMRI's RailOps Settings panel. Done.

Keys are **account-scoped**: each key belongs to exactly one account, and the
token itself identifies the tenant. The plugin sends only:

```
Authorization: Bearer <pat>
```

and does **not** send `X-Account-Id`. This keeps the Settings panel to a single
field — same UX as today, just a different header name and a server-issued
opaque token instead of the legacy `ApiKey`.

The alternative — user-scoped keys with `X-Account-Id` — would force the plugin
to keep an account-picker combobox. For a desktop tool that almost always syncs
one JMRI install to one account, account-scoped is the right trade-off.

Backend requirements for the PAT scheme:

- **Scope:** account-bound. Server resolves `account_id` from the token.
- **Lifetime:** no expiry by default; revocable from the web app.
- **Permissions:** at minimum, the same roster read/write rights the user has
  on that account. Eventually consider scopes (`roster.read`, `roster.write`,
  `catalog.write`) but not required for v1.
- **Format:** opaque string, prefixed so it's recognizable in logs (e.g.
  `ro_live_<random>` / `ro_test_<random>`). Avoid embedding the account UUID
  in a way that leaks it.
- **Storage:** hashed at rest; show the full value once at creation only.
- **Header:** `Authorization: Bearer <token>` (recommended) or `X-Api-Key:
  <token>`. Either works for the plugin; Bearer is more idiomatic and lets the
  server keep one auth code path for both PATs and JWTs.
- **Spec:** add an `ApiKey` securityScheme (`type: http, scheme: bearer`) so
  the OpenAPI doc reflects the new option.

### 3.3 OAuth2 (Cognito) is still useful, but not in the plugin

The existing OAuth2 flow stays as-is for the web app and any first-party
client. The plugin doesn't need it: PATs cover the desktop-integration use
case cleanly, and we avoid shipping a localhost callback listener, refresh
token storage, or a Cognito public-client `client_id` inside JMRI.

### 3.4 Files to change for auth

- `config/ApiSettings.java`
  - Rename `_apiKey` → `_apiToken` (or keep `_apiKey` — they look the same on
    disk, so this is just a label change in the settings UI).
  - Change the header name in `RailOpsApiService` from `ApiKey` to
    `Authorization: Bearer <token>`.
  - One-shot migration: existing `railops.xml` files with the legacy key keep
    loading, but on first authenticated call the server rejects them with 401.
    The plugin should detect that case and surface "Your old RailOps key is no
    longer valid — create a new key at railops.app and paste it here."
- `services/RailOpsApiService.java`
  - Replace the `ApiKey` header with `Authorization: Bearer <token>`.
  - Centralize URL building so `/api/` is added once; allow absolute paths for
    `/users/...`.
  - On 401, fire an event so the UI can prompt for a new token.
- `swing/RailOpsSettingsPanel.java`
  - Relabel "API Key" → "API Token" (or keep "API Key" — same UX either way).
  - Replace the "Collection" combobox with a "Model Railroad" combobox driven
    by `GET /api/model-railroads` (no account picker — token identifies the
    account). See §2.3.
  - Update the signup instructions to point at the new key-creation page.

---

## 4. General improvements

These are independent of the API migration but should be bundled because the
plugin needs a near-rewrite anyway.

### 4.1 Threading / responsiveness

- Move every network call off the EDT. Use `SwingWorker<Void, ProgressEvent>`
  for the sync flow; publish per-batch progress.
- Add a determinate `JProgressBar` to `RailOpsSyncPanel` showing
  "Uploading cars: 47 / 200". Today the panel just shows a wait cursor.
- Cancel button that aborts the in-flight request via `HttpRequest`'s
  `BodyPublisher` / `HttpClient.shutdown` (Java 21+) or a held `CompletableFuture`.

### 4.2 Reporting and observability

- Parse `ProblemDetails` and show `title + detail`, not a generic "error".
- Show per-row failures from the CSV import response (need column contract).
- Persist and display `lastSyncTime` in the panel header (the field already
  exists in `Roster.java` but is never rendered).
- Add a "View last log" button that points at the JMRI log file for the user.

### 4.3 Data fidelity

- **Decoder sync**: after each locomotive create, call
  `POST /api/locomotives/{id}/decoder` with the combined address. Use
  `RosterEntry.getDccAddress()` regardless of long/short flag — the new schema
  takes a single address string.
- **Car flags**: until API exposes flags, pack `isCaboose`, `hasFRED`, etc.
  into a structured `notes` prefix like `[FLAGS:caboose,fred] <original notes>`
  so a round-trip can reconstruct them. Document this convention.
- **Roster suggestions**: for items where the JMRI record is sparse (missing
  length, weight, type), call `GET /api/roster/suggestions/{car,locomotive}` to
  fill gaps from the RailOps catalog before POST. This is one of the bigger
  user-visible wins.
- **Pull-and-merge mode**: today's plugin only pushes. Add a "Pull from RailOps"
  button that imports cars/locos missing locally into the JMRI Operations
  managers, behind a clear confirmation dialog. Stage as a v2 feature.

### 4.4 Catalog management

- Settings panel needs a "Catalog" tab listing CarTypes, LocomotiveModels,
  Manufacturers, Railroads with create/rename. Right now any name mismatch
  between JMRI and RailOps silently creates a duplicate on the server side.
- Add a "Map JMRI types to RailOps types" reconciliation screen that surfaces
  mismatches before the first sync.

### 4.5 Code hygiene

- Delete `RailOpsSync.java` and `configurexml/RailOpsSyncXml.java` — the
  `testval` round-trip is dead and confusing.
- Remove the legacy `compareMode` enum and `BulkUpsertRosterRequest/Response`
  classes after the import-CSV path lands.
- Replace the homemade `@JsonIgnoreProperties` getters with Lombok or records
  where JMRI's style guide allows (check `JMRI-code-standards`).
- Replace hardcoded UI strings with `Bundle.getMessage(...)` keys in
  `RailOps.properties`. Currently only `webApp.url` is bundled.
- Add unit tests:
  - DTO (de)serialization round-trip against fixtures captured from the live API.
  - Catalog resolver: name → UUID, including auto-create branch.
  - Settings XML migration: legacy `apiKey` → `bearerToken` carry-over.
- Connection timeouts on `HttpClient` (currently unbounded — a hung server
  freezes the EDT-blocking sync indefinitely).
- Single `ObjectMapper` (already configured for Jackson) registered as an
  `InstanceManager` default; today both `RailOpsApiService` and
  `RosterSyncService` instantiate their own.
- Fix `RailOpsSettingsPanel.saveCollection` setting `-1` as a sentinel for "no
  selection" — should be empty UUID string or `null`.

### 4.6 Settings UX

- Add a **Test Connection** button that calls `GET /users/current` and reports
  identity + account list. Today users discover bad config by clicking Sync
  and waiting for a failure.
- Default API URL: keep `https://prod-api.railops.app/` but also remember the
  last-used non-default URL. Add a "Use staging" preset.
- Hide the API URL behind an "Advanced" expander to discourage casual edits
  (the `ApiUrlWarning` banner exists precisely because users get this wrong).
- Show the resolved Account name next to the dropdown, not just its UUID.

### 4.7 Distribution / startup

- The startup action `RailOpsSyncStartUpActionFactory` registers an entry titled
  "Open RailOps Sync". Verify the action shows up under Tools menu after the
  package refactor.
- `RailOpsSyncAction#makePanel()` calls `initComponents()` on the panel after
  construction — verify EDT semantics; today it happens to work because the
  whole flow is on the EDT.

---

## 5. Suggested phasing

A single PR that does all of this will be hard to review. Proposed order:

1. **PR 0 (server) — PAT scheme.**
   Backend work: add account-scoped Personal Access Tokens, an "API Keys"
   management page in the web app, and `Authorization: Bearer <token>` support
   on every `/api/*` endpoint. Reflect in the OpenAPI spec. **Blocks PR 1.**

2. **PR 1 — Auth swap + URL/tenancy plumbing.**
   Swap the `ApiKey` request header for `Authorization: Bearer <pat>`. Relabel
   the Settings field. Prefix all routes with `/api/`. Replace the integer
   "Collection" picker with a UUID-based **Model Railroad** picker driven by
   `GET /api/model-railroads`. Migrate `railops.xml` (int collectionId →
   modelRailroadId UUID; legacy key carried over but flagged as needing
   replacement on first 401). Add a **Test Connection** button using
   `GET /users/current`. Delete `RailOpsSync` / `RailOpsSyncXml` dead code.
   Sync button stays disabled with "Coming soon" until PR 2.

3. **PR 2 — Per-item sync path (correctness over speed).**
   Replace `RosterSyncService.upsertLocomotives/Cars` with the catalog-resolve
   + per-item POST loop (`/api/cars`, `/api/locomotives`,
   `/api/locomotives/{id}/decoder`). Includes catalog lookup endpoints, UUID
   migration of models, `ProblemDetails` parsing, SwingWorker, progress bar.
   This is enough to ship and is fully spec-supported.

4. **PR 3 — CSV import path.**
   Once the CSV column contract is documented, add the `/api/{cars,locos}/import`
   path as the default for large rosters, with the per-item path retained as a
   fallback (and for decoder follow-ups).

5. **PR 4 — Roster suggestions enrichment + pull-from-RailOps.**
   Use `/api/roster/suggestions/*` to fill blanks before push. Add a
   one-direction "Pull" button. Add the catalog reconciliation UI.

6. **PR 5 — i18n + tests + polish.**
   Bundle keys, unit tests around DTOs/catalog resolution, timeouts,
   single shared ObjectMapper. Can interleave with earlier PRs as time allows.

---

## 6. Open questions for the RailOps team

1. **PAT header name** — `Authorization: Bearer <token>` or `X-Api-Key:
   <token>`? Bearer is recommended (§3.2) but either works for the plugin.
2. **CSV import column contract** — what columns does `POST /api/cars/import`
   and `/api/locomotives/import` accept? What does `ImportUpsertMode` 0/1/2 mean?
3. **Car flags** — should JMRI's per-car booleans (caboose, FRED, passenger,
   utility, hazardous) become first-class API fields, or stay encoded in `notes`?
4. **Weight model** — `CarApiResponse` exposes `emptyWeight` + `loadedWeight`
   as int tons; JMRI provides `getAdjustedWeightTons()` (double). Confirm
   rounding rules and which value JMRI's single weight should map to.
5. **Catalog auto-create** — is it OK for the sync to create new `CarType` /
   `LocomotiveModel` / `Manufacturer` / `Railroad` rows on demand, or should
   that require an explicit user gesture?

---

## Appendix A: New endpoints the plugin will (eventually) call

```
GET    /users/current
GET    /users/current/accounts
GET    /api/accounts/current

GET    /api/model-railroads
GET    /api/railroads
POST   /api/railroads
GET    /api/car-types
POST   /api/car-types
GET    /api/locomotive-models
POST   /api/locomotive-models
GET    /api/model-manufacturers
POST   /api/model-manufacturers

GET    /api/cars?RailroadId=&Page=&PageSize=
POST   /api/cars
POST   /api/cars/import          (multipart CSV)
GET    /api/locomotives?RailroadId=&Page=&PageSize=
POST   /api/locomotives
POST   /api/locomotives/import   (multipart CSV)
POST   /api/locomotives/{id}/decoder

GET    /api/roster/stats
GET    /api/roster/suggestions/car?railroadId=&roadNumber=
GET    /api/roster/suggestions/locomotive?railroadId=&roadNumber=
```

## Appendix B: Headers on every authenticated request

```
Authorization: Bearer <pat>
Accept:        application/json
Content-Type:  application/json     (or multipart/form-data for /import)
```

The account is identified by the PAT itself — no `X-Account-Id` header is
required from the plugin.
